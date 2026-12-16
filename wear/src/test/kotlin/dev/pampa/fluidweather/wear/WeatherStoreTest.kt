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
import com.google.android.gms.wearable.PutDataMapRequest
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
  private val reads = mutableListOf<Pair<String, Int>>()
  private val deletes = mutableListOf<Pair<String, Int>>()
  private val layer = WatchDataLayer(sync,
    read = { uri, filter ->
      reads += uri.toString() to filter
      Tasks.forException(IllegalStateException("offline"))
    },
    delete = { uri, filter ->
      deletes += uri.toString() to filter
      // Un host assente simulerebbe la perdita del filtro sul percorso.
      if (uri.host.isNullOrEmpty() || uri.path == WatchProtocol.PATH) {
        store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
      }
      Tasks.forResult(1)
    })

  @Test fun startupAndExpiryAddressOnlyLiteralPaths() = runBlocking {
    layer.pull(store)
    assertEquals(listOf("wear://*/fluidweather/watch/v1/meteo" to DataClient.FILTER_LITERAL), reads)
    layer.forget("ev-9")
    assertEquals(listOf("wear://*/fluid-wear/event/ev-9" to DataClient.FILTER_LITERAL,
      "wear://*/fluid-wear/receipt/ev-9" to DataClient.FILTER_LITERAL), deletes)
  }

  @Test fun routedReceiptDeletesOnlyItsOwnPairAndNeverWeather() = runBlocking {
    store.receive(listOf(Event(item())))
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    val received = Event(Item(request.uri, request.data))
    layer.receive(listOf(Event(item()), received, received))
    assertEquals(FluidWearDeliveryState.Registered, sync.outbox.get(event.id)?.state)
    assertEquals(listOf("wear://*/fluid-wear/event/ev-7" to DataClient.FILTER_LITERAL,
      "wear://*/fluid-wear/receipt/ev-7" to DataClient.FILTER_LITERAL), deletes)
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
    assertFalse(FluidWearListenerService::class.java.isAssignableFrom(WatchBridge::class.java))
  }

  @Test fun resumeAfterReceiptRetriesOnlyTheTwoLiteralDeletes() = runBlocking {
    store.receive(listOf(Event(item())))
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now))
    coroutineScope {
      RefreshController(this, sync, store.weather, flush = { fail() }, forget = layer::forget).resume()
    }
    assertEquals(listOf("wear://*/fluid-wear/event/ev-7" to DataClient.FILTER_LITERAL,
      "wear://*/fluid-wear/receipt/ev-7" to DataClient.FILTER_LITERAL), deletes)
    assertEquals(weather, store.weather.value)
  }

  @Test fun resumeRetriesFailedDeletesAndRemembersSuccessInThisProcess() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now))
    var calls = 0
    val flaky = WatchDataLayer(sync, read = { _, _ -> error("read") }, delete = { _, _ ->
      calls++
      if (calls == 1) Tasks.forException(IllegalStateException("offline")) else Tasks.forResult(1)
    })
    repeat(3) { attempt ->
      coroutineScope {
        RefreshController(this, sync, store.weather, flush = { fail() }, forget = flaky::forget).resume()
      }
      assertEquals(if (attempt == 0) 2 else 4, calls)
    }
  }

  @Test fun aLateReceiptAfterLocalCleanupStillDeletesTheNewPair() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
    sync.outbox.markSent(event.id)
    layer.forget(event.id)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    layer.receive(listOf(Event(Item(request.uri, request.data))))
    assertEquals(4, deletes.size)
    layer.forget(event.id)
    assertEquals(4, deletes.size)
  }

  @Test fun ignoresDeletedCorruptAndUnrelatedReceipts() = runBlocking {
    val event = sync.outbox.enqueue(WatchProtocol.REFRESH)
    val receipt = FluidWearReceipt(event.id, FluidWearReceiptOutcome.Refused, now)
    val request = FluidWearDataLayer.requestFor(FluidWearPaths.receipt(event.id), FluidWearFormat.encode(receipt))
    layer.receive(listOf(Event(Item(request.uri, request.data), DataEvent.TYPE_DELETED),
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
    val pending = broadcast(ComplicationReceiver({ update }), Intent(Intent.ACTION_TIME_CHANGED))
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
    val pending = broadcast(ComplicationReceiver({ update }, 100), Intent(Intent.ACTION_TIME_CHANGED))
    pending.get(2, TimeUnit.SECONDS)
    assertTrue(update.isCancelled)
  }

  /** La libreria di Wear OS è facoltativa e il gestore può rifiutare: il quadrante non deve restare fermo. */
  @Test fun aFailingWearManagerFallsBackToTheUsualRequest() = runBlocking {
    current.onComplicationActivated(1, SHORT_TEXT)
    store.receive(listOf(Event(item(sample))))
    val app = shadowOf(context as Application)
    for (failure in listOf(NoClassDefFoundError("com.google.wear.Sdk"), IllegalStateException("rifiutato"))) {
      val before = app.broadcastIntents.count { it.action?.endsWith("ACTION_REQUEST_UPDATE_ALL") == true }
      redrawAndWait(context, store) { _, _ -> throw failure }
      assertEquals("$failure", before + 3,
        app.broadcastIntents.count { it.action?.endsWith("ACTION_REQUEST_UPDATE_ALL") == true })
    }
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
    store.reconcile(store.beginRead(), listOf(item()))
    store.reconcile(store.beginRead(), emptyList())
    store.reconcile(store.beginRead(), emptyList()) // apertura successiva senza dati
    assertEquals(12, requests().size)
  }

  @Test fun corruptedFileAtStartupShowsEmptyState() {
    store.receive(listOf(Event(item())))
    context.noBackupFilesDir.resolve("meteo-v1.json").writeText("corrotto")
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun changesPersistOutsideBackupAndDeleteEvenWithoutData() {
    store.receive(listOf(Event(item())))
    assertEquals(weather, store.weather.value)
    assertTrue(context.noBackupFilesDir.listFiles()!!.any { it.isFile })
    assertEquals(weather, WeatherStore(context).weather.value)
    store.receive(listOf(Event(item().setData(null), DataEvent.TYPE_DELETED)))
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun wrongPathMalformedDataFutureVersionAndOldEventsCannotReplaceLastGoodValue() {
    store.receive(listOf(Event(item())))
    store.receive(listOf(Event(item(path = WatchProtocol.PATH + "/other"), DataEvent.TYPE_DELETED),
      Event(item().setData(byteArrayOf(1, 2))), Event(item(payload = "{")), Event(item(payload = """{"version":2}""")),
      Event(item(weather.copy(generatedAtMillis = now - 1)))))
    assertEquals(weather, store.weather.value)
    assertEquals(weather, WeatherStore(context).weather.value)
  }

  @Test fun startupReadsExistingItemAndOnlyClearsAfterSuccessfulEmptyRead() {
    store.reconcile(store.beginRead(), listOf(item()))
    assertEquals(weather, store.weather.value)
    store.reconcile(store.beginRead(), null)
    store.reconcile(store.beginRead(), listOf(item(payload = "{}")))
    assertEquals(weather, store.weather.value)
    store.reconcile(store.beginRead(), emptyList())
    assertNull(store.weather.value)
    assertNull(WeatherStore(context).weather.value)
  }

  @Test fun slowReadCannotUndoALiveChangeOrResurrectDeletedData() {
    val first = store.beginRead()
    store.receive(listOf(Event(item())))
    store.reconcile(first, emptyList())
    assertEquals(weather, store.weather.value)
    val second = store.beginRead()
    store.receive(listOf(Event(item(), DataEvent.TYPE_DELETED)))
    store.reconcile(second, listOf(item()))
    assertNull(store.weather.value)
  }

  private fun item(value: WatchWeather = weather, path: String = WatchProtocol.PATH,
    payload: String = WatchWeatherCodec.encode(value).decodeToString()): DataItem {
    val request = PutDataMapRequest.create(path).apply {
      dataMap.putString(WatchProtocol.FIELD, payload)
    }.asPutDataRequest().setUrgent()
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
