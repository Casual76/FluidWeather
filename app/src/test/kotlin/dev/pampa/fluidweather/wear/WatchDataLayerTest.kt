package dev.pampa.fluidweather.wear

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.google.android.gms.common.api.GoogleApi
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.CapabilityClient
import kotlinx.coroutines.*
import dev.pampa.fluidweather.strings.R
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMap
import dev.antigravity.fluidengine.wear.sync.FluidWearDecoded
import dev.antigravity.fluidengine.wear.sync.FluidWearFormat
import dev.antigravity.fluidengine.wear.sync.FluidWearStatus
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.BuildConfig
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchDataLayerTest {
  @Test fun ilManifestRiceveSoloGliEventiDelPonteELaCapabilityGiusta() {
    assumeTrue("il servizio c'e' solo con l'orologio", System.getProperty("fluidweather.orologio").toBoolean())
    val context = ApplicationProvider.getApplicationContext<Application>()
    fun handles(action: String, path: String): Boolean {
      val intent = Intent(action, Uri.parse("wear://nodo$path")).setPackage(context.packageName)
      @Suppress("DEPRECATION")
      return context.packageManager.queryIntentServices(intent, 0).any {
        it.serviceInfo.exported && it.serviceInfo.name == WatchPhoneService::class.java.name
      }
    }
    assertTrue(handles(DataClient.ACTION_DATA_CHANGED, "/fluid-wear/event/123"))
    assertFalse(handles(DataClient.ACTION_DATA_CHANGED, "/fluid-wear/receipt/123"))
    assertFalse(handles(DataClient.ACTION_DATA_CHANGED, "/fluidweather/watch/v1/meteo"))
    assertFalse(handles(DataClient.ACTION_DATA_CHANGED, "/fluid-wear/status/meteo-dati"))
    assertTrue(handles(CapabilityClient.ACTION_CAPABILITY_CHANGED, "/${WatchProtocol.CAPABILITY}"))
    assertFalse(handles(CapabilityClient.ACTION_CAPABILITY_CHANGED, "/pampa_store_wear"))
  }

  private val paths = listOf("wear://*/fluid-wear/status/meteo-dati", "wear://*/fluidweather/watch/v1/meteo")
    .map { it to DataClient.FILTER_LITERAL }
  private val weather = WatchWeather(123, null, UnitPreferences.METRIC, "it", null, null)
  private val status = FluidWearStatus("meteo-dati", "Fluid Weather", "", updatedAtMillis = 123,
    payload = WatchWeatherCodec.encode(weather).decodeToString())

  @Test fun ilJsonV1ViaggiaIntattoNelloStatoUrgente() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val client = RecordingClient(app)
    val layer = DataLayerWatchTransport(app, { client }, { true })
    val sender = object : WatchPayloadTransport by layer {
      override suspend fun reachable() = true
    }
    client.put.setResult(null)
    WatchPublisher(WatchArchive(app.noBackupFilesDir), sender).update(true) { weather }
    val request = client.sent
    assertEquals("/fluid-wear/status/meteo-dati", request.uri.path)
    assertTrue(request.isUrgent)
    val map = DataMap.fromByteArray(request.data!!)
    assertEquals(setOf("fws"), map.keySet())
    assertEquals(status, (FluidWearFormat.decode(map.getByteArray("fws")!!) as FluidWearDecoded.Status).status)
  }

  @Test fun ritiroSuiNodiConFiltroLetterale() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val client = RecordingClient(app)
    DataLayerWatchTransport(app, { client }, { true }).withdraw()
    assertEquals(paths, client.deleted)
  }

  @Test fun aggiornamentoRitiraIlVecchioElementoAncheDopoUnErroreEUnRiavvio() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val client = RecordingClient(app)
    val transport = DataLayerWatchTransport(app, { client }, { true })
    val legacy = app.noBackupFilesDir.resolve(FluidWearSync.DirectoryName).apply { mkdirs() }.resolve("impronta")
    legacy.writeText("100 content urgent place true")
    fun restart() = WatchPublisher(WatchArchive(app.noBackupFilesDir), transport)
    assertFalse(restart().hasDeliveredWeather())
    client.failLegacy = true
    assertFalse(restart().retryWithdrawal())
    assertEquals(paths, client.deleted)
    client.failLegacy = false
    repeat(2) { assertTrue(restart().retryWithdrawal()) }
    assertFalse(legacy.exists())
    assertEquals(paths + paths, client.deleted)
  }

  @Test fun senzaPlayServicesNonSiCreaAlcunClient() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    var creations = 0
    val transport = DataLayerWatchTransport(app, { creations++; error("DataClient") }, { false })
    assertEquals(WatchStatus.NONE, transport.status())
    assertFalse(transport.reachable())
    assertTrue(runCatching { transport.publish(status) }.isFailure)
    assertTrue(runCatching { transport.withdraw() }.isFailure)
    assertEquals(0, creations)
  }

  @Test fun laRigaSenzaOrologioNonOccupaSpazio() {
    assertNull(watchSubtitle(WatchStatus.NONE))
    assertNull(watchSubtitle(WatchStatus.MISSING))
    assertNull(watchSubtitle(WatchStatus.NONE, storeEnabled = true))
    assertEquals(R.string.settings_watch_missing, watchSubtitle(WatchStatus.MISSING, storeEnabled = true))
    assertEquals(R.string.settings_watch_installed, watchSubtitle(WatchStatus.INSTALLED, storeEnabled = true))
    assertEquals(R.string.settings_watch_installed, watchSubtitle(WatchStatus.INSTALLED))
  }

  @Test fun unPutOltreDieciSecondiDeveTerminarePrimaDelRitiro() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val client = RecordingClient(app)
    val transport = DataLayerWatchTransport(app, { client }, { true })
    val put = async(Dispatchers.IO) { runCatching { transport.publish(status) } }
    val failure = IllegalStateException("fine richiesta")
    try {
      withTimeout(5_000) { client.started.await() }
      assertNull(withTimeoutOrNull(10_300) { put.await() })
    } finally {
      client.put.setException(failure)
    }
    val causes = generateSequence(put.await().exceptionOrNull()) { it.cause }
    assertTrue(causes.any { it === failure })
  }

  @Test fun ilPutTardivoDiUnAltraGenerazioneRichiedeUnNuovoRitiro() = runBlocking {
    checkLatePut(success = true)
  }

  @Test fun dopoIlWipeSiRitiraAncheSeIlPutTerminaConUnErroreTardivo() = runBlocking {
    checkLatePut(success = false)
  }

  private suspend fun checkLatePut(success: Boolean) = coroutineScope {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val archive = WatchArchive(app.noBackupFilesDir)
    val client = RecordingClient(app)
    val layer = DataLayerWatchTransport(app, { client }, { true }, mutationTimeoutMillis = 50)
    val sender = object : WatchPayloadTransport by layer {
      override suspend fun reachable() = true
    }
    val scheduled = CompletableDeferred<Unit>()
    val publisher = WatchPublisher(archive, sender) { scheduled.complete(Unit) }
    val job = launch(Dispatchers.IO) {
      publisher.update(true) { WatchWeather(123, null, UnitPreferences.METRIC, "it", null, null) }
    }
    try {
      withTimeout(5_000) { client.started.await() }
      assertEquals(Unit, withTimeoutOrNull(1_500) { job.join() })
      archive.clear()
      assertTrue(publisher.retryWithdrawal())
      assertFalse(archive.needsWithdrawal())
    } finally {
      if (success) client.put.setResult(null) else client.put.setException(IllegalStateException("ritardo"))
    }
    withTimeout(5_000) { scheduled.await() }
    assertTrue(archive.needsWithdrawal())
    assertTrue(publisher.retryWithdrawal())
    assertEquals(paths + paths, client.deleted)
  }

  private val fresh = weather.copy(fetchedAtMillis = 123, staleAfterMillis = 1_000, location = WatchLocation("Pisa", "Europe/Rome",
    WatchCurrent(15.0, null, null, false, null, null, null, null), emptyList(), emptyList(), null, emptyList(),
    WatchAlertsStatus.OK, 123, 1_000))

  /** Dopo un wipe: quante cancellazioni in più fa l'avvio dopo un invio finito così. */
  private suspend fun deletesAfterRestart(cancel: Boolean, finish: TaskCompletionSource<DataItem>.() -> Unit) = coroutineScope {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val archive = WatchArchive(app.noBackupFilesDir)
    val client = RecordingClient(app)
    val layer = DataLayerWatchTransport(app, { client }, { true }, mutationTimeoutMillis = if (cancel) 5_000 else 50)
    val late = CompletableDeferred<Unit>()
    val sender = object : WatchPayloadTransport by layer {
      override suspend fun reachable() = true
      override suspend fun publish(status: FluidWearStatus, onLateCompletion: (Boolean) -> Unit) =
        layer.publish(status) { onLateCompletion(it); late.complete(Unit) }
    }
    val publisher = WatchPublisher(archive, sender)
    archive.bridge().inbox.confirm("prima")
    archive.clear()
    assertTrue(publisher.retryWithdrawal())
    val put = launch(Dispatchers.Default) { publisher.update(true, newCycle = true) { fresh } }
    withTimeout(5_000) { client.started.await() }
    if (cancel) put.cancel() else put.join()
    client.put.finish()
    put.join()
    if (!cancel) withTimeout(5_000) { late.await() }
    val before = client.deleted.size
    assertTrue(WatchPublisher(WatchArchive(app.noBackupFilesDir), sender).retryWithdrawal())
    client.deleted.size - before
  }

  @Test fun unMeteoNuovoConsegnatoInRitardoNonSiRitiraAlRiavvio() = runBlocking {
    assertEquals(0, deletesAfterRestart(cancel = false) { setResult(null) })
  }

  @Test fun unMeteoNuovoConsegnatoAChiamataAnnullataNonSiRitiraAlRiavvio() = runBlocking {
    assertEquals(0, deletesAfterRestart(cancel = true) { setResult(null) })
  }

  @Test fun unInvioFallitoInRitardoNonProvaCheIlVecchioMeteoSiaSparito() = runBlocking {
    assertEquals(2, deletesAfterRestart(cancel = false) { setException(IllegalStateException()) })
  }

  /** Conta solo una cancellazione tardiva che può aver tolto il meteo dal percorso attuale. */
  @Test fun soloLaCancellazioneTardivaDelMeteoAttualeLoFaRipartire() = runBlocking {
    val status = "/fluid-wear/status/meteo-dati"
    val legacy = "/fluidweather/watch/v1/meteo"
    suspend fun late(path: String, finish: TaskCompletionSource<Int>.() -> Unit): Boolean {
      val app = ApplicationProvider.getApplicationContext<Application>()
      val client = RecordingClient(app)
      val task = TaskCompletionSource<Int>().also { client.slow[path] = it }
      val removed = CompletableDeferred<Unit>()
      val transport = DataLayerWatchTransport(app, { client }, { true }, mutationTimeoutMillis = 50)
      assertTrue(runCatching { transport.withdraw { removed.complete(Unit) } }.isFailure)
      task.finish()
      return withTimeoutOrNull(300) { removed.await() } != null
    }
    assertFalse("il solo percorso vecchio", late(legacy) { setResult(1) })
    assertFalse("non c'era niente da togliere", late(status) { setResult(0) })
    assertTrue("tolto", late(status) { setResult(1) })
    assertTrue("un errore non esclude che sia sparito", late(status) { setException(IllegalStateException()) })
  }

  private class RecordingClient(context: Context) : DataClient(context, GoogleApi.Settings.DEFAULT_SETTINGS) {
    val deleted = mutableListOf<Pair<String, Int>>()
    lateinit var sent: PutDataRequest
    var failLegacy = false
    /** Le cancellazioni ancora in corso, per percorso. */
    val slow = mutableMapOf<String, TaskCompletionSource<Int>>()
    val started = CompletableDeferred<Unit>()
    val put = TaskCompletionSource<DataItem>()
    override fun putDataItem(request: PutDataRequest): Task<DataItem> {
      sent = request
      started.complete(Unit)
      return put.task
    }
    override fun deleteDataItems(uri: Uri, filter: Int): Task<Int> {
      deleted += uri.toString() to filter
      slow[uri.path]?.let { return it.task }
      if (failLegacy && uri.path == "/fluidweather/watch/v1/meteo") return Tasks.forException(IllegalStateException())
      return Tasks.forResult(1)
    }
    override fun deleteDataItems(uri: Uri) = error("filtro")
    override fun getDataItem(uri: Uri) = error("get")
    override fun getDataItems() = error("get")
    override fun getDataItems(uri: Uri) = error("get")
    override fun getDataItems(uri: Uri, filter: Int) = error("get")
    override fun getFdForAsset(asset: Asset) = error("asset")
    override fun getFdForAsset(asset: DataItemAsset) = error("asset")
    override fun addListener(listener: OnDataChangedListener) = error("listener")
    override fun addListener(listener: OnDataChangedListener, uri: Uri, filter: Int) = error("listener")
    override fun removeListener(listener: OnDataChangedListener) = error("listener")
  }

  @Test fun senzaNodiConLaCapabilityNessunInvio() {
    assertEquals(WatchStatus.NONE, watchStatus(emptySet(), emptySet()))
    assertEquals(WatchStatus.MISSING, watchStatus(setOf("a"), setOf("b")))
    assertEquals(WatchStatus.INSTALLED, watchStatus(setOf("a", "b"), setOf("b")))
  }

  @Test fun storeDellaVarianteAncheInStagingNonDebuggabile() {
    val store = when (BuildConfig.BUILD_TYPE) {
      "debug", "staging" -> "com.pampa.store.debug"
      "release" -> "com.pampa.store"
      else -> error(BuildConfig.BUILD_TYPE)
    }
    openWatchStore {
      assertEquals(store, it.`package`)
      assertEquals("pampastore://watch/${BuildConfig.APPLICATION_ID}", it.dataString)
    }
  }

  @Test fun collegamentiStoreDebugEReleaseConRipiegoLibero() {
    assertFalse(WATCH_STORE_ENABLED)
    for (debug in listOf(false, true)) {
      val suffix = if (debug) ".debug" else ""
      val intents = mutableListOf<Intent>()
      openWatchStore("dev.pampa.fluidweather$suffix") {
        intents += it
        if (intents.size == 1) throw ActivityNotFoundException()
      }
      assertEquals(2, intents.size)
      assertTrue(intents.all { it.action == Intent.ACTION_VIEW })
      assertEquals("com.pampa.store$suffix", intents.first().`package`)
      assertEquals("pampastore://watch/dev.pampa.fluidweather$suffix", intents.first().dataString)
      assertEquals("https://github.com/Casual76/Pampa-store/releases/latest", intents.last().dataString)
      assertNull(intents.last().`package`)
    }
    openWatchStore { assertEquals("pampastore://watch/${BuildConfig.APPLICATION_ID}", it.dataString) }
  }
}
