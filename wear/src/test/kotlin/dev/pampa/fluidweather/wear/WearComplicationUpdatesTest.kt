package dev.pampa.fluidweather.wear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.ComplicationType.*
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import com.google.wear.Sdk
import com.google.wear.services.complications.*
import dev.pampa.fluidweather.wear.contract.*
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.ALERT_KEY
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** La strada di Wear OS 6, con un gestore di sistema che può rifiutare o non rispondere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "it-rIT")
class WearComplicationUpdatesTest {
  private val app = ApplicationProvider.getApplicationContext<WatchApplication>()
  private val manager = ComplicationsManager()
  private val uncaught = CopyOnWriteArrayList<Throwable>()
  private var handler: Thread.UncaughtExceptionHandler? = null

  @Before fun init() {
    Sdk.manager = manager
    Sdk.missing = null
    shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_WATCH, true)
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    handler = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, failure -> uncaught += failure }
  }

  @After fun close() = Thread.setDefaultUncaughtExceptionHandler(handler)

  private fun slot(id: Int, type: Int, service: Class<*>) =
    ActiveComplicationConfig(ComplicationSlotConfig(id, type, ComponentName(app, service)))

  private val alertSlot = slot(4, ShortTextType, AlertComplicationService::class.java)
  private val allSlots = listOf(
    slot(1, ShortTextType, CurrentComplicationService::class.java),
    slot(2, RangedValueType, RainComplicationService::class.java),
    slot(3, ShortTextType, RainComplicationService::class.java), alertSlot,
  )

  /** L'aggiornamento legge l'ora vera: si sposta il dato, di minuti interi come sul quadrante. */
  private val start = System.currentTimeMillis() / 60_000 * 60_000
  private fun WatchWeather.moved(by: Long) = copy(
    generatedAtMillis = generatedAtMillis + by, fetchedAtMillis = fetchedAtMillis?.plus(by), staleAfterMillis = staleAfterMillis?.plus(by),
    location = location?.run {
      copy(current = current?.let { it.copy(staleAfterMillis = it.staleAfterMillis?.plus(by)) },
        hours = hours.map { it.copy(timestampMillis = it.timestampMillis + by) },
        nowcast = nowcast?.let {
          it.copy(atMillis = it.atMillis + by, arrivalAtMillis = it.arrivalAtMillis?.plus(by), endAtMillis = it.endAtMillis?.plus(by))
        },
        alerts = alerts.map { it.copy(onsetMillis = it.onsetMillis?.plus(by), expiresMillis = it.expiresMillis?.plus(by)) },
        alertsCheckedAtMillis = alertsCheckedAtMillis?.plus(by), alertsValidUntilMillis = alertsValidUntilMillis?.plus(by))
    })
  private val live = weather.moved(start - now)

  private fun store(data: WatchWeather?, clock: () -> Long = System::currentTimeMillis): WeatherStore {
    val file = app.noBackupFilesDir.resolve("meteo-v1.json")
    if (data == null) file.delete() else file.writeBytes(WatchWeatherCodec.encode(data))
    return WeatherStore(app, clock)
  }

  private fun WeatherStore.redrawNow() = runBlocking { withTimeout(5_000) { redraw()!!.join() } }

  private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
  private val expiry get() = alarms.singleOrNull { it.getType() == AlarmManager.RTC_WAKEUP }
  private val retry get() = alarms.singleOrNull { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }

  /** Consegna l'allarme come farebbe il sistema e attende che il receiver lasci andare il processo. */
  private fun deliver(intent: Intent, store: WeatherStore, waitMillis: Long = 5_000) {
    val receiver = ComplicationReceiver({ _, attempt -> requireNotNull(store.redraw(attempt)) }, waitMillis)
    app.sendOrderedBroadcast(intent, null, receiver, null, 0, null, null)
    shadowOf(Looper.getMainLooper()).idle()
    shadowOf(shadowOf(receiver).originalPendingResult).future.get(10, TimeUnit.SECONDS)
  }

  private fun ring(alarm: ShadowAlarmManager.ScheduledAlarm, store: WeatherStore, waitMillis: Long = 5_000) {
    val operation: PendingIntent = requireNotNull(alarm.operation)
    app.getSystemService(AlarmManager::class.java).cancel(operation)
    deliver(shadowOf(operation).savedIntent, store, waitMillis)
  }

  private fun await(message: String, condition: () -> Boolean) {
    val limit = System.nanoTime() + 5_000_000_000
    while (!condition()) {
      assertTrue(message, System.nanoTime() < limit)
      Thread.sleep(10)
    }
  }

  @Test fun aRefusingOrMissingManagerIsRetriedWithoutCrashing() {
    manager.active = allSlots
    val store = store(live)
    manager.refuseList = IllegalStateException("rifiutato")
    store.redrawNow()
    assertNotNull(retry)
    manager.refuseList = null
    Sdk.missing = NoClassDefFoundError("com.google.wear.Sdk")
    store.redrawNow()
    Thread.sleep(300)
    assertTrue("Il processo cade: $uncaught", uncaught.isEmpty())
    assertTrue(manager.sent.isEmpty())
    val again = requireNotNull(retry)
    assertTrue(again.isAllowWhileIdle)
    assertEquals(0L, again.windowLengthMs)
    Sdk.missing = null
    ring(again, store)
    assertEquals(setOf(1, 2, 3, 4), manager.sent.keys)
    assertNull("Riuscito: non serve svegliare ancora l'orologio", retry)
  }

  @Test fun theRetriesSlowDownAndStop() {
    manager.active = allSlots
    manager.refuseList = IllegalStateException("rifiutato")
    val store = store(live)
    store.redrawNow()
    val waits = mutableListOf<Long>()
    while (waits.size < 10) {
      val alarm = retry ?: break
      waits += (alarm.triggerAtMs - SystemClock.elapsedRealtime()) / 60_000
      ring(alarm, store)
    }
    assertEquals(listOf(1L, 2L, 4L, 8L), waits)
    store.redrawNow()
    assertEquals("Un dato nuovo ricomincia da capo", 1L, (retry!!.triggerAtMs - SystemClock.elapsedRealtime()) / 60_000)
  }

  /** Solo le allerte sul quadrante, telefono lontano: alla scadenza il gestore non risponde. */
  @Test fun noneDoesNotStayAfterASilentExpiry() {
    manager.active = listOf(alertSlot)
    var clock = System.currentTimeMillis()
    val store = store(live) { clock }
    store.setActive(ALERT_KEY, 4, true)
    store.redrawNow()
    assertEquals(1, manager.sent.getValue(4).size)
    assertNull(retry)
    val alarm = requireNotNull(expiry)
    clock = alarm.triggerAtMs
    manager.silent = true
    ring(alarm, store, waitMillis = 100)
    assertEquals(1, manager.sent.getValue(4).size)
    val again = requireNotNull(retry)
    manager.silent = false
    ring(again, store)
    assertEquals(2, manager.sent.getValue(4).size)
    assertNull(retry)
  }

  @Test fun anAnswerAfterTheLimitStillRedraws() {
    manager.active = listOf(alertSlot)
    manager.silent = true
    val store = store(live)
    deliver(Intent(Intent.ACTION_TIME_CHANGED), store, waitMillis = 100)
    assertTrue(manager.sent.isEmpty())
    assertNotNull(retry)
    manager.answerLate()
    await("La risposta tardiva non ridisegna") { manager.sent.size == 1 && retry == null }
  }

  @Test fun anOldAnswerDoesNotCancelTheRetryOfTheLastRedraw() {
    manager.active = listOf(alertSlot)
    val store = store(live)
    manager.silent = true
    val first = store.redraw()!!
    await("Prima richiesta") { manager.asked == 1 }
    val last = store.redraw()!!
    await("Seconda richiesta") { manager.asked == 2 }
    last.cancel()
    manager.answerLate()
    runBlocking { withTimeout(5_000) { first.join() } }
    assertNotNull(retry)
  }

  @Test fun oneRefusedSlotDoesNotStopTheOthersAndIsRetried() {
    manager.active = allSlots
    manager.refused += 1
    val store = store(live)
    store.redrawNow()
    assertEquals(setOf(2, 3, 4), manager.sent.keys)
    manager.refused.clear()
    ring(requireNotNull(retry), store)
    assertEquals(setOf(1, 2, 3, 4), manager.sent.keys)
  }

  @Test fun aSlotTheSystemReportsActiveIsScheduledEvenAfterAnOldRemoval() {
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    store.setActive(ALERT_KEY, 4, false)
    assertNull(expiry)
    manager.active = listOf(alertSlot)
    store.redrawNow()
    assertNotNull(expiry)
  }

  @Test fun aRemovalWhileTheListIsReadWins() {
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    manager.active = listOf(alertSlot)
    manager.beforeList = Runnable { store.setActive(ALERT_KEY, 4, false) }
    store.redrawNow()
    assertNull(expiry)
  }

  /** Gli stessi campi, lo stesso tocco e le stesse scadenze che invierebbe AndroidX. */
  @Test fun theSystemReceivesTheSameDataAsFromAndroidX() {
    manager.active = allSlots
    val services = mapOf(
      1 to (CurrentComplicationService::class.java to SHORT_TEXT), 2 to (RainComplicationService::class.java to RANGED_VALUE),
      3 to (RainComplicationService::class.java to SHORT_TEXT), 4 to (AlertComplicationService::class.java to SHORT_TEXT),
    ).mapValues { (_, slot) -> Robolectric.buildService(slot.first).create().get() to slot.second }
    val busy = weather.copy(staleAfterMillis = now + 499_999, location = place.copy(
      alerts = listOf(alert.copy(onsetMillis = now + 60_001, expiresMillis = now + 239_999)), alertsValidUntilMillis = now + 315_001,
      hours = listOf(place.hours.first().copy(timestampMillis = now + 360_000, night = true))))
    val samples = listOf(weather, busy, null, weather.copy(location = null),
      weather.copy(location = place.copy(nowcast = null, alertsStatus = WatchAlertsStatus.OFF)))
    var timed = 0
    for ((index, sample) in samples.withIndex()) for (minute in listOf(-1, 0, 1, 3, 5, 6, 60)) {
      val shown = sample?.moved(start - now - minute * 60_000L)
      store(shown).redrawNow()
      for ((id, service) in services) {
        val ours = plain(manager.sent.getValue(id).last())
        if ("inizio" in ours) timed++
        assertEquals("campione $index, minuto $minute, spazio $id", plain(fromAndroidX(service.first, service.second, shown)), ours)
      }
    }
    assertTrue("$timed confronti con voci a termine", timed > 30)
  }

  private fun fromAndroidX(service: WeatherComplicationService, type: ComplicationType, data: WatchWeather?): Any {
    val convert = MethodHandles.publicLookup().findVirtual(ComplicationDataTimeline::class.java,
      "asWearSdkComplicationData\$watchface_complications_data_source", MethodType.methodType(ComplicationData::class.java))
    return convert.invokeWithArguments(service.timeline(type, data, System.currentTimeMillis()))
  }

  /** Senza i valori che AndroidX scrive anche quando sono quelli predefiniti, e senza l'istante di inizio. */
  private fun plain(data: Any) = listOf("DisplayPolicy=0; ", "PersistencePolicy=0; ", "Extras=PersistableBundle[{}]; ", "RangedValueType=0; ")
    .fold(data.toString().replace(Regex("PendingIntent\\{[^}]*\\}"), "tocco")
      .replace(Regex("TimelineStartEpochSecond=\\d+"), "inizio")) { text, drop -> text.replace(drop, "") }
}
