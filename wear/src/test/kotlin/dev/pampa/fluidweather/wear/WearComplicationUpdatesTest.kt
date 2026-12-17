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
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.wear.Sdk
import com.google.wear.services.complications.*
import dev.pampa.fluidweather.wear.contract.*
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.ALERT_KEY
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.CURRENT_KEY
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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

  private fun event(data: WatchWeather): DataEvent {
    val request = PutDataMapRequest.create(WatchProtocol.PATH).apply {
      dataMap.putString(WatchProtocol.FIELD, WatchWeatherCodec.encode(data).decodeToString())
    }.asPutDataRequest()
    val item = object : DataItem {
      override fun getUri() = request.uri
      override fun getData() = request.data
      override fun getAssets(): Map<String, DataItemAsset> = emptyMap()
      override fun setData(data: ByteArray?): DataItem = this
      override fun freeze(): DataItem = this
      override fun isDataValid() = true
    }
    return object : DataEvent {
      override fun getType() = DataEvent.TYPE_CHANGED
      override fun getDataItem() = item
      override fun freeze(): DataEvent = this
      override fun isDataValid() = true
    }
  }

  private fun WeatherStore.redrawNow() = runBlocking { withTimeout(5_000) { redraw()!!.join() } }

  private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
  private val expiry get() = alarms.singleOrNull { it.getType() == AlarmManager.RTC_WAKEUP }
  private val retry get() = alarms.singleOrNull { it.getType() == AlarmManager.ELAPSED_REALTIME_WAKEUP }

  /** Consegna l'allarme come farebbe il sistema e attende che il receiver lasci andare il processo. */
  private fun send(intent: Intent, receiver: ComplicationReceiver): Future<*> {
    app.sendOrderedBroadcast(intent, null, receiver, null, 0, null, null)
    shadowOf(Looper.getMainLooper()).idle()
    return shadowOf(shadowOf(receiver).originalPendingResult).future
  }

  private fun ring(alarm: ShadowAlarmManager.ScheduledAlarm, receiver: ComplicationReceiver) {
    val operation: PendingIntent = requireNotNull(alarm.operation)
    app.getSystemService(AlarmManager::class.java).cancel(operation)
    send(shadowOf(operation).savedIntent, receiver).get(10, TimeUnit.SECONDS)
  }

  private fun receiver(store: WeatherStore, waitMillis: Long = 5_000) =
    ComplicationReceiver({ _, attempt -> requireNotNull(store.redraw(attempt)) }, waitMillis)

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
    store.setActive(ALERT_KEY, 4, true)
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
    ring(again, receiver(store))
    assertEquals(setOf(1, 2, 3, 4), manager.sent.keys)
    assertNull("Riuscito: non serve svegliare ancora l'orologio", retry)
  }

  /** Con il receiver del manifest: il numero del tentativo viaggia nell'allarme, anche a processo ucciso. */
  @Test fun theRetriesSlowDownToOneEveryQuarterOfAnHour() {
    app.noBackupFilesDir.resolve("meteo-v1.json").writeBytes(WatchWeatherCodec.encode(live))
    manager.active = listOf(alertSlot)
    manager.refuseList = IllegalStateException("rifiutato")
    app.store.setActive(ALERT_KEY, 4, true)
    app.store.redrawNow()
    fun wait() = (retry!!.triggerAtMs - SystemClock.elapsedRealtime()) / 60_000
    val waits = List(6) { wait().also { ring(retry!!, ComplicationReceiver()) } }
    assertEquals(listOf(1L, 2L, 4L, 8L, 15L, 15L), waits)
    app.scheduleRetry(64)
    assertEquals("Dopo un giorno di rifiuti", 15L, wait())
    ring(requireNotNull(expiry), ComplicationReceiver())
    assertEquals("Una scadenza nuova ricomincia da capo", 1L, wait())
    manager.refuseList = null
    ring(requireNotNull(retry), ComplicationReceiver())
    assertEquals(1, manager.sent.getValue(4).size)
    assertNull(retry)
  }

  @Test fun theRealReceiverKeepsTheProcessUntilTheSystemAnswers() {
    app.noBackupFilesDir.resolve("meteo-v1.json").writeBytes(WatchWeatherCodec.encode(live))
    manager.active = listOf(alertSlot)
    manager.silent = true
    val pending = send(Intent(Intent.ACTION_TIME_CHANGED), ComplicationReceiver())
    assertThrows(TimeoutException::class.java) { pending.get(300, TimeUnit.MILLISECONDS) }
    manager.answerLate()
    pending.get(5, TimeUnit.SECONDS)
    assertEquals(1, manager.sent.getValue(4).size)
  }

  @Test fun withoutOurSlotsNothingWakesTheWatch() {
    Sdk.missing = NoClassDefFoundError("com.google.wear.Sdk")
    val store = store(live)
    store.redrawNow()
    assertTrue(alarms.isEmpty())
    store.setActive(ALERT_KEY, 4, true)
    store.redrawNow()
    assertNotNull(retry)
    store.setActive(ALERT_KEY, 4, false)
    assertTrue("Tolto l'ultimo spazio", alarms.isEmpty())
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
    ring(alarm, receiver(store, waitMillis = 100))
    assertEquals(1, manager.sent.getValue(4).size)
    val again = requireNotNull(retry)
    manager.silent = false
    ring(again, receiver(store))
    assertEquals(2, manager.sent.getValue(4).size)
    assertNull(retry)
  }

  @Test fun anAnswerAfterTheLimitStillRedraws() {
    manager.active = listOf(alertSlot)
    manager.silent = true
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    send(Intent(Intent.ACTION_TIME_CHANGED), receiver(store, waitMillis = 100)).get(10, TimeUnit.SECONDS)
    assertTrue(manager.sent.isEmpty())
    assertNotNull(retry)
    manager.answerLate()
    await("La risposta tardiva non ridisegna") { manager.sent.size == 1 && retry == null }
  }

  @Test fun redrawsWaitingForASilentManagerDoNotPileUp() {
    manager.active = listOf(alertSlot)
    manager.silent = true
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    val jobs = List(20) { store.redraw()!! }
    assertEquals(listOf(jobs.last()), jobs.filter { it.isActive })
    await("Ultima richiesta") { manager.asked > 0 }
    Thread.sleep(100)
    assertNotNull(retry)
    manager.answerLate()
    runBlocking { withTimeout(5_000) { jobs.joinAll() } }
    assertEquals(1, manager.sent.getValue(4).size)
    assertNull(retry)
  }

  @Test fun aSlowDeliveryDoesNotCoverANewerPayload() {
    manager.active = listOf(alertSlot)
    val store = store(live)
    val sending = CountDownLatch(1)
    manager.beforeSend = Runnable {
      if (sending.count == 1L) {
        sending.countDown()
        Thread.sleep(400)
      }
    }
    store.redraw()
    assertTrue(sending.await(5, TimeUnit.SECONDS))
    store.receive(listOf(event(live.copy(generatedAtMillis = live.generatedAtMillis + 1,
      location = live.location!!.copy(alertsStatus = WatchAlertsStatus.OFF)))))
    await("Seconda consegna") { manager.sent[4]?.size == 2 }
    assertTrue("Spente" in manager.sent.getValue(4).last().toString())
  }

  @Test fun oneRefusedSlotDoesNotStopTheOthersAndIsRetried() {
    manager.active = allSlots
    manager.refused += 1
    val store = store(live)
    store.redrawNow()
    assertEquals(setOf(2, 3, 4), manager.sent.keys)
    manager.refused.clear()
    ring(requireNotNull(retry), receiver(store))
    assertEquals(setOf(1, 2, 3, 4), manager.sent.keys)
  }

  @Test fun aSlotTheSystemReportsActiveIsScheduledEvenAfterAnOldRemoval() {
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    store.setActive(ALERT_KEY, 4, false)
    assertNull(expiry)
    manager.active = listOf(alertSlot)
    // Intanto si attiva un altro spazio: non c'entra con questo.
    manager.beforeList = Runnable { store.setActive(CURRENT_KEY, 1, true) }
    store.redrawNow()
    store.setActive(CURRENT_KEY, 1, false)
    assertNotNull(expiry)
  }

  /** Come dopo un aggiornamento dell'app: registro vuoto, dato già scaduto e nessun altro allarme. */
  @Test fun aSlotFoundOnlyInTheListIsRetriedToo() {
    manager.active = listOf(alertSlot)
    manager.refused += 4
    val store = store(live.moved(-24 * 3_600_000L))
    store.redrawNow()
    assertNull(expiry)
    manager.refused.clear()
    ring(requireNotNull(retry), receiver(store))
    assertEquals(1, manager.sent.getValue(4).size)
    assertNull(retry)
  }

  /** Venti volte, perché il ricevitore può rileggere il ridisegno proprio mentre viene sostituito. */
  @Test fun theReceiverWaitsForTheRedrawThatReplacesItsOwn() {
    app.noBackupFilesDir.resolve("meteo-v1.json").writeBytes(WatchWeatherCodec.encode(live))
    manager.active = listOf(alertSlot)
    repeat(20) {
      manager.silent = true
      val asked = manager.asked
      val pending = send(Intent(Intent.ACTION_TIME_CHANGED), ComplicationReceiver())
      await("Richiesta") { manager.asked > asked }
      val last = requireNotNull(app.store.redraw())
      Thread.sleep(20)
      assertFalse("Processo lasciato andare con un ridisegno in corso", pending.isDone)
      manager.answerLate()
      pending.get(5, TimeUnit.SECONDS)
      assertTrue(last.isCompleted)
    }
  }

  /** Il ridisegno vecchio ha finito, ma non ha ancora annullato la riprova quando ne parte uno nuovo che fallisce. */
  @Test fun aReplacedRedrawDoesNotCancelTheRetryOfTheNewOne() {
    manager.active = listOf(alertSlot)
    val store = store(live)
    store.setActive(ALERT_KEY, 4, true)
    val sending = CountDownLatch(1)
    val go = CountDownLatch(1)
    manager.beforeSend = Runnable {
      sending.countDown()
      go.await(5, TimeUnit.SECONDS)
    }
    store.redraw()
    assertTrue(sending.await(5, TimeUnit.SECONDS))
    val last = synchronized(store) {
      go.countDown()
      Thread.sleep(400)
      manager.refuseList = IllegalStateException("rifiutato")
      requireNotNull(store.redraw())
    }
    runBlocking { withTimeout(5_000) { last.join() } }
    Thread.sleep(200)
    assertNotNull(retry)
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
