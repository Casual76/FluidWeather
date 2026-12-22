package dev.pampa.fluidweather.wear

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType.SHORT_TEXT
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.google.android.gms.wearable.DataItemBuffer
import com.google.android.gms.common.api.Status
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import dev.antigravity.fluidengine.wear.sync.*
import dev.pampa.fluidweather.wear.contract.*
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WeatherStoreTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store = (context as WatchApplication).store

  private val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now }, newId = { "ev-7" })
  private val path = FluidWearPaths.status(WatchProtocol.STATUS_KEY)
  private val deletes = mutableListOf<String>()
  private val client = mockk<DataClient> {
    // La variante senza filtro di deleteDataItems usa il percorso letterale.
    every { deleteDataItems(any()) } answers {
      val uri = firstArg<Uri>()
      deletes += uri.toString()
      if (uri.host.isNullOrEmpty() || uri.path == path) {
        store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
      }
      Tasks.forResult(1)
    }
  }
  private val layer = FluidWearDataLayer(client, sync)
  private val cleanup = ReceiptCleanup()
  private suspend fun forget(id: String) = cleanup.forget(layer, id)

  private fun pull(vararg items: DataItem, code: Int = 0, into: WeatherStore = store, duringRead: () -> Unit = {}) {
    val result = mockk<DataItemBuffer> {
      every { status } returns Status(code)
      every { count } returns items.size
      every { iterator() } answers { items.toMutableList().iterator() }
      every { release() } returns Unit
    }
    every { client.getDataItems(any(), any()) } answers {
      duringRead()
      Tasks.forResult(result)
    }
    runBlocking { into.pull { client } }
    verify(exactly = 1) { result.release() }
  }

  @Test fun startupAndExpiryAddressOnlyTheStatusPrefixAndLiteralPair() = runBlocking {
    pull()
    verify(exactly = 1) { client.getDataItems(Uri.parse("wear://*/fluid-wear/status/"), DataClient.FILTER_PREFIX) }
    forget("ev-9")
    assertEquals(listOf("wear://*/fluid-wear/event/ev-9", "wear://*/fluid-wear/receipt/ev-9"), deletes)
  }

  @Test fun routedReceiptDeletesOnlyItsOwnPairAndNeverWeather() = runBlocking {
    store.receive(listOf(Event(item())))
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    val received = Event(Item(request.uri, request.data))
    cleanup.receive(layer, listOf(Event(item()), received, received))
    assertEquals(FluidWearDeliveryState.Registered, sync.outbox.get(event.id)?.state)
    assertEquals(listOf("wear://*/fluid-wear/event/ev-7", "wear://*/fluid-wear/receipt/ev-7"), deletes)
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
    assertTrue(FluidWearListenerService::class.java.isAssignableFrom(WatchBridge::class.java))
  }

  @Test fun resumeAfterReceiptRetriesOnlyTheTwoLiteralDeletes() = runBlocking {
    store.receive(listOf(Event(item())))
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now))
    coroutineScope {
      RefreshController(this, sync, store.weather, flush = { fail() }, forget = ::forget).resume()
    }
    assertEquals(listOf("wear://*/fluid-wear/event/ev-7", "wear://*/fluid-wear/receipt/ev-7"), deletes)
    assertEquals(weather, store.weather.value)
  }

  @Test fun resumeRetriesFailedDeletesAndRemembersSuccessInThisProcess() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now))
    val receipt = Uri.parse("wear://*/fluid-wear/receipt/ev-7")
    every { client.deleteDataItems(receipt) } returnsMany listOf(
      Tasks.forException(IllegalStateException("offline")), Tasks.forResult(1))
    repeat(3) { attempt ->
      coroutineScope {
        RefreshController(this, sync, store.weather, flush = { fail() }, forget = ::forget).resume()
      }
      val calls = if (attempt == 0) 1 else 2
      verify(exactly = calls) { client.deleteDataItems(Uri.parse("wear://*/fluid-wear/event/ev-7")) }
      verify(exactly = calls) { client.deleteDataItems(receipt) }
    }
  }

  @Test fun aLateReceiptAfterLocalCleanupStillDeletesTheNewPair() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    forget(event.id)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    cleanup.receive(layer, listOf(Event(Item(request.uri, request.data))))
    assertEquals(4, deletes.size)
    forget(event.id)
    assertEquals(4, deletes.size)
  }

  /** Il telefono era avanti di un anno: per la data quel meteo vincerebbe su tutti i prossimi, anche dopo un riavvio. */
  @Test fun aWeatherFromTomorrowGivesWayToTheOneOfNow() {
    var phone = now
    val tomorrow = weather.copy(generatedAtMillis = now + 365L * 24 * 3_600_000L)
    val next = weather.copy(generatedAtMillis = now + 60_000L)
    for (arrives in listOf<(WeatherStore, WatchWeather) -> Unit>({ into, value -> into.receive(listOf(Event(item(value)))) }, { into, value -> pull(item(value), into = into) })) {
      phone = tomorrow.generatedAtMillis
      WeatherStore(context) { phone }.also { arrives(it, tomorrow) }.let { assertEquals(tomorrow, it.weather.value) }
      phone = now
      val back = WeatherStore(context) { phone }
      assertEquals("finche' non arriva altro si vede quello", tomorrow, back.weather.value)
      arrives(back, weather)
      assertEquals(weather, back.weather.value)
      // Da qui in poi l'ordine e' quello di sempre: un avviso vecchio arrivato dopo non torna indietro.
      arrives(back, next)
      back.receive(listOf(Event(item(weather))))
      assertEquals(next, back.weather.value)
      assertEquals(next, WeatherStore(context) { phone }.weather.value)
      back.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    }
  }

  @Test fun ignoresDeletedCorruptAndUnrelatedReceipts() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    cleanup.receive(layer, listOf(Event(Item(request.uri, request.data), DataEvent.TYPE_DELETED),
      Event(Item(request.uri, byteArrayOf(1, 2))),
      Event(Item(Uri.parse("wear://phone/fluid-wear/receipt/extra/ev-7"), request.data)),
      Event(Item(Uri.parse("wear://phone/fluid-wear/receipt/other"), request.data))))
    assertEquals(FluidWearDeliveryState.Queued, sync.outbox.get(event.id)?.state)
    assertTrue(deletes.isEmpty())
  }

  private val alarms get() = shadowOf(context.getSystemService(AlarmManager::class.java))
  private val operation get() = requireNotNull(PendingIntent.getBroadcast(context, 0,
    Intent(context, ComplicationReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE))
  private val start = System.currentTimeMillis() / 60_000 * 60_000
  private val sample = weather.copy(generatedAtMillis = start, fetchedAtMillis = start, staleAfterMillis = start + 299_999,
    location = place.copy(hours = emptyList(), nowcast = null, alertsCheckedAtMillis = start,
      alertsValidUntilMillis = start + 600_000))
  private val alerts by lazy { Robolectric.buildService(AlertComplicationService::class.java).create().get() }
  private val current by lazy { Robolectric.buildService(CurrentComplicationService::class.java).create().get() }

  @Test fun schedulesOnlyTheNextVisibleExpiryAndCancelsOnWithdrawal() {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    alerts.onComplicationActivated(10, SHORT_TEXT)
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    val alarm = alarms.scheduledAlarms.singleOrNull()
    assertEquals(start + 240_000, alarm?.triggerAtMs)
    assertEquals(AlarmManager.RTC_WAKEUP, alarm!!.getType())
    assertTrue(alarm.isAllowWhileIdle)
    assertEquals("Un allarme approssimato può lasciare «Nessuna» scritto fino a un'ora", 0L, alarm.windowLengthMs)
    assertTrue(operation.isImmutable)
    store.receive(listOf(Event(item(sample.copy(generatedAtMillis = start + 1, staleAfterMillis = start + 660_000)))))
    assertEquals(start + 600_000, alarms.scheduledAlarms.single().triggerAtMs)
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertTrue(alarms.scheduledAlarms.isEmpty())
  }

  @Test fun onlyActiveSourcesDetermineTheAlarm() {
    alerts.onComplicationActivated(10, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    assertEquals(start + 600_000, alarms.scheduledAlarms.single().triggerAtMs)
    current.onComplicationActivated(1, SHORT_TEXT)
    assertEquals(start + 240_000, alarms.scheduledAlarms.single().triggerAtMs)
    current.onComplicationDeactivated(1)
    assertEquals(start + 600_000, alarms.scheduledAlarms.single().triggerAtMs)
  }

  @Test fun withoutExactAlarmsTheRedrawIsStillScheduled() {
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    val alarm = alarms.scheduledAlarms.single()
    assertEquals(start + 240_000, alarm.triggerAtMs)
    assertTrue(alarm.isAllowWhileIdle)
    assertNotEquals(0L, alarm.windowLengthMs)
  }

  @Test fun noWakeupsUntilActiveAndNoneAfterTheLastSlotIsRemoved() = runBlocking {
    store.receive(listOf(Event(item(sample))))
    assertTrue(alarms.scheduledAlarms.isEmpty())
    current.onComplicationActivated(1, SHORT_TEXT)
    current.onComplicationRequest(ComplicationRequest(2, SHORT_TEXT, false))
    current.onComplicationDeactivated(1)
    assertEquals(start + 240_000, alarms.scheduledAlarms.single().triggerAtMs)
    current.onComplicationDeactivated(2)
    assertTrue(alarms.scheduledAlarms.isEmpty())
  }

  @Test fun lateRequestCannotReactivateARemovedSlot() = runBlocking {
    store.receive(listOf(Event(item(sample))))
    current.onComplicationActivated(1, SHORT_TEXT)
    current.onComplicationDeactivated(1)
    current.onComplicationRequest(ComplicationRequest(1, SHORT_TEXT, false))
    WeatherStore(context).redraw()
    assertTrue(alarms.scheduledAlarms.isEmpty())
    current.onComplicationActivated(1, SHORT_TEXT)
    assertEquals(start + 240_000, alarms.scheduledAlarms.single().triggerAtMs)
  }

  private fun broadcast(receiver: ComplicationReceiver, intent: Intent): Future<*> {
    // Robolectric non avvia i receiver del manifest. La consegna ordinata crea il PendingResult di goAsync.
    context.sendOrderedBroadcast(intent, null, receiver, null, 0, null, null)
    shadowOf(Looper.getMainLooper()).idle()
    val pending = requireNotNull(shadowOf(receiver).originalPendingResult)
    return shadowOf(pending).future
  }

  private fun deliver(intent: Intent) {
    broadcast(ComplicationReceiver(), intent).get(10, TimeUnit.SECONDS)
  }

  @Test @Config(sdk = [36])
  fun receiverWaitsForTheLastAsyncUpdate() {
    val update = Job()
    val first = Job(update)
    val last = Job(update)
    update.complete()
    first.complete()
    val pending = broadcast(ComplicationReceiver({ _, _ -> update }), Intent(Intent.ACTION_TIME_CHANGED))
    try {
      assertThrows(TimeoutException::class.java) { pending.get(150, TimeUnit.MILLISECONDS) }
    } finally {
      last.complete()
    }
    pending.get(2, TimeUnit.SECONDS)
  }

  @Test @Config(sdk = [36])
  fun receiverStopsWaitingForAnUnresponsiveProvider() {
    val update = Job()
    val pending = broadcast(ComplicationReceiver({ _, _ -> update }, 100), Intent(Intent.ACTION_TIME_CHANGED))
    pending.get(2, TimeUnit.SECONDS)
    assertTrue("Una risposta tardiva deve poter ancora ridisegnare", update.isActive)
  }

  @Test fun alarmRedrawsAllThreeWhileClosedAndRearmsUntilNothingIsLeft() {
    alerts.onComplicationActivated(10, SHORT_TEXT)
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    val app = shadowOf(context as Application)
    fun redrawCount() = app.broadcastIntents.count { it.action?.endsWith("ACTION_REQUEST_UPDATE_ALL") == true }
    val before = redrawCount()
    deliver(shadowOf(operation).savedIntent)
    assertEquals(before + 3, redrawCount())
    assertEquals(start + 240_000, alarms.scheduledAlarms.single().triggerAtMs)
    WeatherStore(context) { start + 240_000 }.redraw()
    assertEquals(start + 600_000, alarms.scheduledAlarms.single().triggerAtMs)
    WeatherStore(context) { start + 600_000 }.redraw()
    assertEquals(before + 9, redrawCount())
    assertTrue(alarms.scheduledAlarms.isEmpty())
  }

  @Test fun bootClockZoneAndUpgradeRestoreTheAlarmFromDisk() {
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
      Intent.ACTION_MY_PACKAGE_REPLACED)) {
      context.getSystemService(AlarmManager::class.java)!!.cancel(operation)
      assertTrue(alarms.scheduledAlarms.isEmpty())
      deliver(Intent(action))
      assertEquals(action, start + 240_000, alarms.scheduledAlarms.singleOrNull()?.triggerAtMs)
    }
  }

  @Test fun acceptedPayloadAndWithdrawalRefreshAllThreeProviders() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val prefix = "android.support.wearable.complications."
    fun requests() = shadowOf(app).broadcastIntents.filter { it.action == prefix + "ACTION_REQUEST_UPDATE_ALL" }
      .map { it.getParcelableExtra(prefix + "EXTRA_PROVIDER_COMPONENT", ComponentName::class.java)!!.className.substringAfterLast('.') }
    val providers = setOf("CurrentComplicationService", "RainComplicationService", "AlertComplicationService")
    store.receive(listOf(Event(item())))
    assertEquals(providers, requests().toSet())
    store.receive(listOf(Event(item()), Event(item(payload = "{}")), Event(item(weather.copy(generatedAtMillis = now - 1)))))
    assertEquals(3, requests().size)
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertEquals(providers, requests().drop(3).toSet())
    pull(item())
    pull()
    pull() // apertura successiva senza dati
    assertEquals(12, requests().size)
  }

  @Test fun corruptedFileAtStartupShowsEmptyState() {
    store.receive(listOf(Event(item())))
    context.noBackupFilesDir.resolve(FluidWearSync.DirectoryName).listFiles()!!.single().writeText("corrotto")
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun changesPersistOutsideBackupAndDeleteEvenWithoutData() {
    store.receive(listOf(Event(item())))
    assertEquals(weather, store.weather.value)
    assertEquals(weather.status(), context.savedStatuses().get(WatchProtocol.STATUS_KEY))
    assertFalse(context.noBackupFilesDir.resolve("meteo-v1.json").exists())
    assertEquals(weather, WeatherStore(context).weather.value)
    store.receive(listOf(Event(item().setData(null), DataEvent.TYPE_DELETED)))
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
    assertNull(context.savedStatuses().get(WatchProtocol.STATUS_KEY))
  }

  @Test fun upgradeDropsTheOldFileAndItsAtomicBackup() {
    val legacy = context.noBackupFilesDir.resolve("meteo-v1.json")
    val files = listOf(legacy, legacy.resolveSibling("meteo-v1.json.bak"), legacy.resolveSibling("meteo-v1.json.new"))
    files.forEach { it.writeBytes(WatchWeatherCodec.encode(weather)) }
    assertNull(WeatherStore(context).weather.value)
    assertTrue(files.none { it.exists() })
  }

  @Test fun wrongPathMalformedDataFutureVersionAndOldEventsCannotReplaceLastGoodValue() {
    store.receive(listOf(Event(item())))
    store.receive(listOf(Event(item(path = path + "/other"), DataEvent.TYPE_DELETED),
      Event(item().setData(byteArrayOf(1, 2))), Event(item(payload = "{")), Event(item(payload = """{"version":2}""")),
      Event(item(weather.copy(generatedAtMillis = now - 1)))))
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
  }

  @Test fun startupReadsExistingItemAndOnlyClearsAfterSuccessfulEmptyRead() {
    pull(item())
    assertEquals(weather, store.weather.value)
    every { client.getDataItems(any(), any()) } returns Tasks.forException(IllegalStateException("offline"))
    runBlocking { store.pull { client } }
    assertEquals(weather, store.weather.value)
    pull(code = 8)
    pull(item(payload = "{}"))
    pull(item(payload = """{"version":2}"""))
    pull(item(payload = null))
    pull(item(weather.copy(generatedAtMillis = now - 1)))
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
    pull()
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun slowReadCannotUndoALiveChangeOrResurrectDeletedData() {
    pull { store.receive(listOf(Event(item()))) }
    assertEquals(weather, store.weather.value)
    pull(item()) { store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED))) }
    assertNull(store.weather.value)
    pull(item()) { store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED))) }
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun aNewerEnvelopeCannotSmuggleAnOlderForecast() {
    store.receive(listOf(Event(item())))
    val older = weather.copy(generatedAtMillis = now - 1)
    val discordant = item(weather.copy(generatedAtMillis = now + 1), payload = older.status().payload)
    store.receive(listOf(Event(discordant)))
    assertEquals(weather, store.weather.value)
    pull(discordant)
    assertEquals(weather, WeatherStore(context).weather.value)
  }

  private val saved get() = context.noBackupFilesDir.resolve(FluidWearSync.DirectoryName)

  @Test fun anInterruptedFirstWriteLeavesNothingBehindAfterReopening() {
    store.receive(listOf(Event(item())))
    // Com'è il disco dopo fsync, prima dello spostamento.
    val temporary = saved.resolve("stati.fws.nuovo")
    assertTrue(saved.resolve("stati.fws").renameTo(temporary))
    assertTrue(temporary.readText().contains("Forlì"))
    val reopened = WeatherStore(context)
    assertFalse(temporary.exists())
    assertNull(reopened.weather.value)
  }

  @Test fun aWithdrawalCountsEvenIfTheDiskRefusesTheRewrite() {
    store.receive(listOf(Event(item())))
    // Al posto del file provvisorio c'è una cartella: ogni scrittura fallisce.
    assertTrue(saved.resolve("stati.fws.nuovo").mkdir())
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  /** Una cartella piena al posto del file non si toglie, e ferma la scrittura. */
  private fun block(name: String) = saved.resolve(name).also { assertTrue(it.resolve("pieno").mkdirs()) }

  @Test fun aFailedWriteLeavesNoTrace() {
    // Ferma lo spostamento, dopo fsync.
    block("stati.fws")
    store.receive(listOf(Event(item())))
    assertEquals(listOf("stati.fws"), saved.list()!!.toList())
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun aNewWeatherReplacesTheOldOneEvenIfTheDiskRefusesIt() {
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item())))
    val blocked = block("stati.fws.nuovo")
    val before = shadowOf(context as Application).broadcastIntents.size
    val away = weather.copy(generatedAtMillis = now + 1, location = null)
    store.receive(listOf(Event(item(away))))
    assertEquals(away, store.weather.value)
    assertEquals(3, shadowOf(context).broadcastIntents.size - before)
    assertFalse("resta il posto di prima", saved.resolve("stati.fws").exists())
    store.receive(listOf(Event(item())))
    assertEquals("una notifica vecchia", away, store.weather.value)
    blocked.deleteRecursively()
    // Alla riapertura si rilegge il Data Layer.
    val reopened = WeatherStore(context)
    assertNull(reopened.weather.value)
    reopened.receive(listOf(Event(item(away))))
    assertEquals(away, WeatherStore(context).weather.value)
  }

  /** Il meteo mostrato era solo in memoria: alla riapertura non c'è un file che dica di svuotare il quadrante. */
  @Test fun reopeningWithoutWeatherClearsTheWatchFace() {
    current.onComplicationActivated(1, SHORT_TEXT)
    val app = shadowOf(context as Application)
    val before = app.broadcastIntents.size
    assertNull(WeatherStore(context).weather.value)
    assertEquals(3, app.broadcastIntents.size - before)
    current.onComplicationDeactivated(1)
    assertNull(WeatherStore(context).weather.value)
    assertEquals("senza spazi nostri", 3, app.broadcastIntents.size - before)
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item())))
    val full = app.broadcastIntents.size
    assertEquals(weather, WeatherStore(context).weather.value)
    assertEquals("col meteo", full, app.broadcastIntents.size)
  }

  @Test fun theRoomOfTheOldWeatherIsEnoughForTheNewOne() {
    store.receive(listOf(Event(item())))
    // Una cartella vuota si toglie, come la copia vecchia a disco pieno.
    assertTrue(saved.resolve("stati.fws.nuovo").mkdir())
    val next = weather.copy(generatedAtMillis = now + 1)
    store.receive(listOf(Event(item(next))))
    assertEquals(next, store.weather.value)
    assertEquals(next, WeatherStore(context).weather.value)
  }

  @Test fun anInterruptedWriteIsEmptiedIfItCannotBeRemoved() {
    val event = store.sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    store.receive(listOf(Event(item())))
    val temporary = saved.resolve("stati.fws.nuovo")
    assertTrue(saved.resolve("stati.fws").renameTo(temporary))
    assertTrue(saved.setWritable(false, false))
    try {
      val reopened = WeatherStore(context)
      assertNull(reopened.weather.value)
      assertEquals(listOf(event.id), reopened.sync.outbox.due(true).map { it.event.id })
      assertFalse(temporary.exists() && temporary.readText().contains("Forlì"))
    } finally {
      assertTrue(saved.setWritable(true))
    }
  }

  /** Il quadrante si ridisegna prima di togliere il file: chi riapre dopo un arresto ha ancora qualcosa da ritirare. */
  @Test fun aWithdrawalInterruptedHalfwayIsRedoneByTheNextReading() {
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item())))
    val stopped = context.noBackupFilesDir.resolve("arresto")
    val withdrawing = WeatherStore(context) {
      // Il disco com'è mentre si calcola il ridisegno, prima di chiederlo.
      if (!stopped.exists()) saved.copyRecursively(stopped)
      now
    }
    withdrawing.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertFalse(saved.resolve("stati.fws").exists())
    saved.deleteRecursively()
    assertTrue(stopped.renameTo(saved))
    val before = shadowOf(context as Application).broadcastIntents.size
    val reopened = WeatherStore(context)
    pull(into = reopened)
    assertNull(reopened.weather.value)
    assertFalse(saved.resolve("stati.fws").exists())
    assertEquals(3, shadowOf(context).broadcastIntents.size - before)
  }

  @Test fun aWithdrawalAlsoTakesAnInterruptedWrite() {
    store.receive(listOf(Event(item())))
    saved.resolve("stati.fws").copyTo(saved.resolve("stati.fws.nuovo"))
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertEquals(emptyList<String>(), saved.list()!!.toList())
  }

  @Test fun aFileThatCannotBeUsedIsRemovedAndTheWatchFaceCleared() {
    val file = saved.resolve("stati.fws")
    val broken = FluidWearStatus(WatchProtocol.STATUS_KEY, "Fluid Weather", "", updatedAtMillis = now, payload = """{"name":"Forlì"""")
    val cases = mapOf<String, () -> Unit>(
      "versione" to { file.writeBytes(file.readBytes().also { it[0] = 77 }) },
      "JSON" to { assertTrue(file.delete()); FluidWearStatusStore(FluidWearFileStore(saved)).put(broken) },
      "permessi" to { assertTrue(file.setReadable(false, false)) },
    )
    for ((name, damage) in cases) {
      WeatherStore(context).receive(listOf(Event(item())))
      damage()
      val before = shadowOf(context as Application).broadcastIntents.size
      assertNull(name, WeatherStore(context).weather.value)
      assertFalse(name, file.exists())
      assertEquals(name, 3, shadowOf(context as Application).broadcastIntents.size - before)
    }
  }

  @Test fun anUnreadableFileIsNotKeptAndAWithdrawalRemovesIt() {
    fun damage() = saved.resolve("stati.fws").also { it.writeBytes(it.readBytes().also { bytes -> bytes[0] = 77 }) }
    store.receive(listOf(Event(item())))
    val file = damage()
    assertNull(WeatherStore(context).weather.value)
    assertFalse("alla riapertura", file.exists())
    store.receive(listOf(Event(item(weather.copy(generatedAtMillis = now + 1)))))
    damage()
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    assertFalse("al ritiro", file.exists())
  }

  @Test fun aWithdrawalEmptiesAFileItCannotRemove() {
    store.receive(listOf(Event(item())))
    assertTrue(saved.setWritable(false, false))
    try {
      store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
      assertNull(store.weather.value)
    } finally {
      assertTrue(saved.setWritable(true))
    }
    assertFalse(saved.resolve("stati.fws").let { it.exists() && it.readText().contains("Forlì") })
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun afterAWithdrawalTheClockStartsOverAndTheQueueStays() {
    val event = store.sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    store.receive(listOf(Event(item())))
    val blocked = saved.resolve("stati.fws.nuovo")
    assertTrue(blocked.mkdir())
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    blocked.delete()
    // L'ora del telefono è stata corretta all'indietro.
    val corrected = weather.copy(generatedAtMillis = now - 1, location = place.copy(name = "Pisa"))
    store.receive(listOf(Event(item(corrected))))
    assertEquals(corrected, store.weather.value)
    val reopened = WeatherStore(context)
    assertEquals(corrected, reopened.weather.value)
    assertEquals(listOf(event.id), reopened.sync.outbox.due(true).map { it.event.id })
  }

  @Test fun aNewWeatherLostByTheDiskStillCancelsAnOlderReading() {
    val next = weather.copy(generatedAtMillis = now + 1)
    store.receive(listOf(Event(item())))
    pull {
      val blocked = block("stati.fws.nuovo")
      store.receive(listOf(Event(item(next))))
      blocked.deleteRecursively()
    }
    assertEquals(next, store.weather.value)
  }

  @Test fun anOldOrRepeatedNotificationDoesNotCancelTheReading() {
    store.receive(listOf(Event(item())))
    pull(item(weather.copy(generatedAtMillis = now + 1))) { store.receive(listOf(Event(item()))) }
    assertEquals(now + 1, store.weather.value?.generatedAtMillis)
    pull { store.receive(listOf(Event(item(weather.copy(generatedAtMillis = now - 1))))) }
    assertNull(store.weather.value)
  }

  @Test fun aReceiptFasterThanTheSentMarkIsStillCleanedUpAfterRestart() = runBlocking {
    val event = store.sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    store.sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, System.currentTimeMillis()))
    store.sync.outbox.markSent(event.id)
    val reopened = WeatherStore(context)
    coroutineScope {
      RefreshController(this, reopened.sync, reopened.weather, flush = { fail() }, forget = ::forget).resume()
    }
    assertEquals(2, deletes.size)
  }

  private fun item(value: WatchWeather = weather, path: String = this.path,
    payload: String? = WatchWeatherCodec.encode(value).decodeToString()): DataItem {
    val request = FluidWearDataLayer.requestFor(path, FluidWearFormat.encode(value.status(payload)))
    return Item(request.uri, request.data)
  }

  private class Item(private val uri: Uri, private var bytes: ByteArray?) : DataItem {
    override fun getUri() = uri
    override fun getData() = bytes
    override fun getAssets(): Map<String, DataItemAsset> = emptyMap()
    override fun setData(data: ByteArray?): DataItem = apply { bytes = data }
    override fun freeze(): DataItem = this
    override fun isDataValid() = true
  }

  private class Event(private val item: DataItem, private val type: Int = DataEvent.TYPE_CHANGED) : DataEvent {
    override fun getType() = type
    override fun getDataItem() = item
    override fun freeze(): DataEvent = this
    override fun isDataValid() = true
  }
}
