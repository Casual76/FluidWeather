package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.data.LatestActivity
import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.android.gms.common.ConnectionResult
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.WatchHomeEffect
import dev.pampa.fluidweather.freshRecomposer
import dev.pampa.fluidweather.core.cycle.GpsCycle
import dev.pampa.fluidweather.core.cycle.PointSource
import dev.pampa.fluidweather.core.cycle.ResolvedPoint
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.pampai.StorageGuardToken
import dev.pampa.fluidweather.wear.contract.WatchAlertsStatus
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.test.TestScope
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchPhoneTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val now = 1_800_000_000_000L
  @Volatile private var clock = now
  private val graph = AppGraph(app, null) { clock }
  private val sender = FakeWatchTransport()
  private val scope = TestScope()
  // La pausa fra i giri a vuoto non segue l'ora di sistema.
  @Volatile private var uptime = 0L
  private val point = ResolvedPoint("gps", 43.8, 11.2, PointSource.LAST_FIX)
  private var valid = true
  @Volatile private var rounds = 0
  private var onRound: suspend () -> Unit = {}
  private var onManualWait: suspend () -> Unit = {}
  private var onCapture: suspend () -> Unit = {}
  // Un cambio di account chiude l'archivio. Una sincronizzazione ne cambia la sequenza.
  @Volatile private var closed = false
  @Volatile private var sequence = 0L
  private fun cycle() = GpsCycle(graph.wipeGuard.generation(), point, "Firenze",
    alerts = CapResolution(emptyList(), coverage = AlertCoverage.COVERED, downloadedAtMillis = clock),
    cadenceMillis = 900_000L, startedAtMillis = clock)

  private fun phone(transport: WatchPayloadTransport = sender, jobs: CoroutineScope = scope) =
    WatchPhone(app, graph, transport, { clock }, jobs, captureToken = {
      onCapture()
      if (closed) null else StorageGuardToken(null, graph.wipeGuard.generation(), 0, sequence)
    }, validToken = { valid && !closed && it.combinedProvisionalSeq == sequence }, manual = { reuse ->
      onManualWait()
      graph.backgroundCycle.manualGps {
        reuse() ?: cycle().also {
          rounds++
          onRound()
        }
      }
    }, uptime = { uptime })

  private fun decoded() = (WatchWeatherCodec.decode(sender.sent.last().encodeToByteArray()) as WatchWeatherCodec.Ok).value

  @Before fun init() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    graph.onboardingStore.setDone(true)
    graph.lastFixStore.record(LastFix(point.latitude, point.longitude, now))
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true))
    graph.unitsStore.setTemperature(TemperatureUnit.CELSIUS)
  }

  @After fun close() {
    scope.cancel()
    graph.applicationScope.cancel()
  }

  private suspend fun download(length: Int = 1) {
    val hours = (0 until length).map {
      FusedHour(clock + it * 3_600_000L, mapOf(FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList())), WeatherKind.CLOUDY)
    }
    graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, point.latitude, point.longitude,
      clock, emptyList(), FusedForecast(hours, emptyMap()), null))
  }

  private suspend fun awaitFirstDelivery(phone: WatchPhone) {
    // Il callback di publish precede il salvataggio dell’impronta e il rilascio del mutex.
    val publisher = WatchPublisher(phone.archive, sender)
    val delivered = withTimeoutOrNull(5_000) {
      while (!publisher.hasDeliveredWeather()) delay(10)
      true
    }
    assertEquals("Stato ${phone.status.value}, ricerche ${sender.searches}, giri $rounds, invii ${sender.sent.size}",
      true, delivered)
    assertTrue(decoded().location!!.weatherAvailable)
  }

  @Test fun aggiornamentoRitiraAncheUnPutInterrottoSenzaPolsoCollegato() = runBlocking {
    val directory = app.noBackupFilesDir.resolve(FluidWearSync.DirectoryName).apply { mkdirs() }
    val legacy = directory.resolve("impronta").apply { createNewFile() }
    sender.available = false
    val phone = phone(jobs = graph.applicationScope)
    phone.install()
    withTimeout(5_000) { while (legacy.exists()) delay(10) }
    assertEquals(1, sender.deletes)
    assertTrue(sender.sent.isEmpty())
  }

  /** Il lavoro che sta finendo è ancora in corso per WorkManager, e con KEEP non ne lascia accodare un altro. */
  @Test fun unInvioTardivoSiRitiraSubitoSenzaAspettareUnLavoro() = runBlocking {
    val phone = phone()
    phone.detect()
    sender.onPublish = { throw java.util.concurrent.TimeoutException() }
    phone.update(cycle())
    graph.wipeGuard.wipe { phone.clear() }
    assertTrue(phone.retryWithdrawal())
    assertEquals(1, sender.deletes)
    sender.latePut(true)
    withTimeout(5_000) { while (phone.archive.needsWithdrawal()) delay(10) }
    assertEquals(2, sender.deletes)
  }

  @Test fun leAllerteRiacceseDopoUnInvioRiuscitoTardiArrivanoAlPolso() = runBlocking {
    val phone = phone()
    phone.detect()
    download()
    phone.update(cycle())
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
    clock += 1_000
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = false))
    sender.onPublish = { throw java.util.concurrent.TimeoutException() }
    phone.update()
    // Le allerte spente sono arrivate dopo il minuto.
    sender.latePut(true)
    sender.onPublish = {}
    clock += 65_000
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true))
    phone.update()
    assertEquals(2, sender.sent.size)
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
  }

  /** Il suo ritiro è finito bene, ma per WorkManager è ancora in corso. */
  class LeavingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
      running.complete(Unit)
      awaitCancellation()
    }

    companion object {
      val running = CompletableDeferred<Unit>()
    }
  }

  @Test fun seAncheIlRitiroSubitoFallisceRestaUnLavoroSoloENuovo() = runBlocking {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    val manager = WorkManager.getInstance(app)
    fun works() = manager.getWorkInfosForUniqueWork("watch-withdraw").get().map { it.id }
    suspend fun until(ready: () -> Boolean) = withTimeout(5_000) {
      while (!ready()) {
        shadowOf(Looper.getMainLooper()).idle()
        delay(10)
      }
    }
    val phone = phone(jobs = graph.applicationScope)
    phone.detect()
    sender.onPublish = { throw java.util.concurrent.TimeoutException() }
    val late = List(3) {
      phone.update(cycle(), force = true)
      sender.latePut
    }
    graph.wipeGuard.wipe { phone.clear() }
    assertTrue(phone.retryWithdrawal())
    val leaving = OneTimeWorkRequestBuilder<LeavingWorker>().build()
    manager.enqueueUniqueWork("watch-withdraw", ExistingWorkPolicy.KEEP, leaving)
    until { LeavingWorker.running.isCompleted }
    sender.fail = true
    late.forEachIndexed { index, callback ->
      callback(true)
      until { sender.deletes == index + 2 }
    }
    assertTrue(phone.archive.needsWithdrawal())
    until { leaving.id !in works() }
    assertEquals(1, works().size)
  }

  @Test fun lAvvioDopoUnWipeRipeteIlRitiroGiaRiuscito() = runBlocking {
    val before = phone()
    before.archive.remember(true)
    graph.wipeGuard.wipe { before.clear() }
    assertFalse("il ritiro risulta già fatto", before.archive.needsWithdrawal())
    phone(jobs = graph.applicationScope).install()
    withTimeout(5_000) { while (sender.deletes == 0) delay(10) }
    assertEquals(1, sender.deletes)
  }

  @Test fun installSegueLaHomeAncheSeOnboardingFinisceInPrimoPiano() = runBlocking {
    val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val host = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    // A parte: per finire gli serve il filo principale, che qui sotto aspetta gli altri.
    val ui = Job()
    fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    try {
      val phone = phone(jobs = jobs)
      val done = mutableStateOf(false)
      onRound = { download() }
      phone.install()
      host.get().setContent(freshRecomposer(ui)) { WatchHomeEffect(done.value, phone) }
      frame()
      assertEquals(0, sender.searches)
      done.value = true
      // Qui il filo principale e' dentro runBlocking: avvisiamo il ricompositore prima del fotogramma.
      Snapshot.sendApplyNotifications()
      frame()
      awaitFirstDelivery(phone)
      assertEquals(1, rounds)
      assertEquals(1, sender.searches)
    } finally {
      host.pause().stop().destroy()
      ui.cancel()
      frame()
      jobs.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test fun laHomeCercaUnaVoltaEInviaIlPrimoMeteoAncheDopoIlWipe() = runBlocking {
    val phone = phone()
    onRound = { download() }
    phone.foreground()
    assertEquals(1, sender.searches)
    assertEquals(1, rounds)
    assertTrue(decoded().location!!.weatherAvailable)
    phone.foreground()
    phone().foreground()
    assertEquals(1, sender.searches)
    assertEquals(1, rounds)
    graph.wipeGuard.wipe {
      phone.clear()
      graph.weatherSnapshotStore.clear()
    }
    clock += 1_000
    phone.foreground()
    assertEquals(1, sender.deletes)
    assertEquals(2, rounds)
    assertEquals(2, sender.sent.size)
    assertTrue(decoded().location!!.weatherAvailable)
  }

  @Test fun senzaPermessoNessunaRicercaPoiUnaSolaSeAssente() = runBlocking {
    val phone = phone()
    sender.available = false
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    phone.foreground()
    assertEquals(0, sender.searches)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    repeat(4) { phone.foreground() }
    assertEquals(1, sender.searches)
    assertEquals(0, rounds)
    assertTrue(sender.sent.isEmpty())
    sender.available = true
    phone.detect()
    phone.foreground()
    assertEquals(1, rounds)
  }

  /** C1 · Dopo tre ore senza fix il ciclo porta un punto nullo: il meteo al polso resta fino alla sua scadenza. */
  @Test fun unGiroSenzaPosizioneNonTogliIlMeteoDalPolso() = runBlocking {
    val phone = phone()
    phone.detect()
    download()
    phone.update(cycle())
    val sent = sender.sent.size
    clock += 4 * 3_600_000L
    phone.update(GpsCycle(graph.wipeGuard.generation()))
    phone.update()
    assertEquals(sent, sender.sent.size)
    assertTrue(decoded().location!!.weatherAvailable)
  }

  /** In auto la posizione si perde e qualcuno tocca «Aggiorna»: l'allerta gia' controllata vale ancora, con la sua ora. */
  @Test fun aggiornaSenzaPosizioneNonToglieUnAllertaInVigore() = runBlocking {
    val phone = phone()
    phone.detect()
    download(length = 24)
    val red = OfficialAlert(
      "r", OfficialAlertSource.METEOALARM, "Red Wind Warning", "Extreme", "Red Wind Warning issued for Italy - Toscana", null, null, "Toscana",
      null, clock, clock + 6 * 3_600_000L, null, sentMillis = clock - 3_600_000L,
    )
    val checked = cycle().copy(alerts = CapResolution(listOf(red), coverage = AlertCoverage.COVERED, downloadedAtMillis = clock))
    phone.rememberGps(checked)
    phone.update(checked)
    val before = decoded().location!!.alerts.single()
    assertTrue("fonte ed emissione anche al polso: ${before.source}", before.source.startsWith("EUMETNET – MeteoAlarm · Issued: "))
    clock += 11 * 60_000L
    graph.latestActivityStore.store(LatestActivity(ActivityKind.IN_VEHICLE, 85, clock - 60_000L), inTransit = true)
    // Il ciclo segna anche i giri a vuoto, prima di rispondere.
    val lost = GpsCycle(graph.wipeGuard.generation())
    phone.rememberGps(lost)
    phone.update(lost, force = true)
    assertTrue(decoded().positionMissed)
    assertEquals(listOf(before), decoded().location!!.alerts)
    // Passata la validita' del controllo non si tiene per buona.
    clock += 60 * 60_000L
    phone.update(lost, force = true)
    assertTrue("${decoded().location!!.alertsValidUntilMillis}", (decoded().location!!.alertsValidUntilMillis ?: 0L) < clock)
    graph.latestActivityStore.clear()
  }

  /** Chi tocca «Aggiorna» aspetta una risposta anche quando la posizione non si trova: lo stesso meteo, e il perché. */
  @Test fun aggiornaSenzaPosizioneRispondeConLUltimoMeteoELoDice() = runBlocking {
    val phone = phone()
    phone.detect()
    download(length = 24)
    phone.update(cycle())
    val before = decoded()
    val sent = sender.sent.size
    clock += 4 * 3_600_000L
    phone.update(GpsCycle(graph.wipeGuard.generation()), force = true)
    assertEquals(sent + 1, sender.sent.size)
    assertTrue(decoded().positionMissed)
    assertTrue(decoded().generatedAtMillis > before.generatedAtMillis)
    assertEquals("l'ora del meteo resta la sua", before.fetchedAtMillis, decoded().fetchedAtMillis)
    assertTrue(decoded().location!!.weatherAvailable)
    // Il giro dopo, con la posizione, torna tutto normale: subito, quella risposta non era un giro.
    clock += 60_000L
    download()
    phone.update(cycle())
    assertFalse(decoded().positionMissed)
  }

  @Test fun ilPermessoToltoSvuotaSubitoIlPolso() = runBlocking {
    val phone = phone()
    phone.detect()
    download()
    phone.update(cycle())
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    phone.update(cycle())
    assertFalse(decoded().locationAvailable)
  }

  @Test fun senzaPiuUnaPosizioneInArchivioIlPolsoSiSvuota() = runBlocking {
    val phone = phone()
    phone.detect()
    download()
    phone.update(cycle())
    graph.lastFixStore.clear()
    phone.update(GpsCycle(graph.wipeGuard.generation()))
    assertFalse(decoded().locationAvailable)
  }

  @Test fun senzaPlayServicesIProssimiIngressiNonRipetonoLaRicerca() = runBlocking {
    var attempts = 0
    val phone = phone(DataLayerWatchTransport(app, dataClient = { throw AssertionError("DataClient") },
      available = {
        attempts++
        false
      }))
    repeat(4) { phone.foreground() }
    assertEquals(1, attempts)
    assertEquals(0, rounds)
    assertEquals(WatchStatus.NONE, phone.status.value)
  }

  @Test fun playServicesInAggiornamentoNonEquivaleAlPacchettoAssente() = runBlocking {
    var attempts = 0
    val phone = phone(DataLayerWatchTransport(app, available = {
      attempts++
      usablePlayServices(if (attempts == 1) ConnectionResult.SERVICE_UPDATING else ConnectionResult.SERVICE_MISSING)
    }))
    repeat(4) { phone.foreground() }
    assertEquals(2, attempts)
    assertEquals(0, rounds)
  }

  @Test fun alRientroIlGiroOfflineDopoIlWipeNonValeComePrimoMeteo() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    sender.available = false
    phone.detect(announced = false)
    graph.wipeGuard.wipe { phone.clear() }
    clock += 1_000
    phone.rememberGps(cycle())
    sender.available = true
    phone.detect()
    phone.update()
    assertEquals(1, sender.deletes)
    assertFalse(decoded().location!!.weatherAvailable)
    val searches = sender.searches
    clock += 61_000
    onRound = { download() }
    phone.foreground()
    assertEquals(1, rounds)
    assertEquals(searches, sender.searches)
    assertTrue(decoded().location!!.weatherAvailable)
  }

  @Test fun senzaReteNessunGiroFincheLaHomeRiceveIlRitornoDellaRete() = runBlocking {
    val jobs = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val previous = FluidDeviceConditions.measured
    try {
      FluidDeviceConditions.publish(FluidConditions(online = false, connected = false))
      val phone = phone(jobs = jobs)
      onRound = { download() }
      phone.install()
      repeat(5) { phone.foreground() }
      assertEquals(0, rounds)
      FluidDeviceConditions.publish(FluidConditions())
      awaitFirstDelivery(phone)
      assertEquals(1, rounds)
      assertEquals(1, sender.searches)
    } finally {
      jobs.coroutineContext.job.cancelAndJoin()
      FluidDeviceConditions.publish(previous)
    }
  }

  @Test fun ilWipeConHomeSempreApertaFaRipartireIlPrimoContatto() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    onRound = {
      graph.lastFixStore.record(LastFix(point.latitude, point.longitude, clock))
      download()
    }
    phone.install()
    phone.foreground()
    awaitFirstDelivery(phone)
    clock += 1_000
    graph.wipeGuard.wipe {
      phone.clear()
      graph.weatherSnapshotStore.clear()
      graph.lastFixStore.clear()
    }
    phone.afterWipe()
    awaitFirstDelivery(phone)
    assertEquals(2, rounds)
    assertEquals(2, sender.sent.size)
    assertEquals(1, sender.deletes)
    assertTrue(phone.archive.canPublish())
  }

  @Test fun lArchivioCheSiRiapreDopoIlWipeNonPerdeIlPrimoInvio() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    onRound = { download() }
    phone.install()
    phone.foreground()
    awaitFirstDelivery(phone)
    closed = true
    graph.wipeGuard.wipe {
      phone.clear()
      graph.weatherSnapshotStore.clear()
    }
    phone.afterWipe()
    delay(300)
    assertEquals(1, sender.sent.size)
    closed = false
    awaitFirstDelivery(phone)
    assertEquals(2, sender.sent.size)
  }

  /** Solo la Home, senza altri segnali che rimedino. */
  @Test fun leSincronizzazioniDuranteLaRicercaEIlGiroNonPerdonoLInvio() = runBlocking {
    val phone = phone()
    sender.onSearch = { sequence += 2 }
    onRound = {
      download()
      phone.rememberGps(cycle())
      sequence += 2
    }
    phone.foreground()
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
  }

  @Test fun laSincronizzazioneMentreSiComponeNonPerdeLInvio() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    onRound = {
      download()
      phone.rememberGps(cycle())
      onCapture = {
        onCapture = {}
        closed = true
        launch(Dispatchers.Default) {
          delay(150)
          sequence += 2
          closed = false
        }
      }
    }
    phone.foreground()
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
  }

  @Test fun conLArchivioChiusoDuranteLaRicercaNonParteNessunGiro() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    sender.onSearch = { closed = true }
    val home = launch { phone.foreground() }
    delay(1_000)
    home.cancelAndJoin()
    assertEquals(1, sender.searches)
    assertEquals(0, rounds)
  }

  private suspend fun awaitRounds(count: Int) = assertNotNull("Giri $rounds, attesi $count",
    withTimeoutOrNull(5_000) { while (rounds < count) delay(10); true })

  @Test fun conIlServerFermoUnAvvioCostaUnSoloGiroEIlSuccessivoAspetta() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    phone.archive.remember(true)
    phone.install()
    val home = launch { phone.foreground() }
    awaitRounds(1)
    delay(500)
    assertEquals(1, rounds)
    home.cancelAndJoin()
    // Nemmeno l'ora di sistema che torna indietro sposta la pausa.
    clock -= 3_600_000
    uptime += 59_800
    val entries = List(5) { launch { phone.foreground() } }
    delay(100)
    assertEquals(1, rounds)
    uptime += 200
    awaitRounds(2)
    assertNotNull("Chi aspettava continua a fare giri", withTimeoutOrNull(2_000) { entries.joinAll() })
    assertEquals(2, rounds)
    uptime += 120_000
    onRound = { download() }
    phone.foreground()
    assertEquals(3, rounds)
    assertEquals(true, decoded().location?.weatherAvailable)
  }

  @Test fun laPausaCresceFinoAUnQuartoDOra() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    phone.foreground()
    for ((index, minutes) in listOf(1, 2, 4, 8, 15, 15).withIndex()) {
      uptime += minutes * 60_000L - 100
      val home = launch { phone.foreground() }
      delay(50)
      assertEquals("Prima di $minutes minuti", index + 1, rounds)
      uptime += 100
      home.join()
      assertEquals("Dopo $minutes minuti", index + 2, rounds)
    }
  }

  @Test fun ilWipeDuranteLaPausaRiparteSubito() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    phone.archive.remember(true)
    phone.install()
    awaitRounds(1)
    delay(300)
    onRound = { download() }
    graph.wipeGuard.wipe { phone.clear() }
    phone.afterWipe()
    awaitFirstDelivery(phone)
    assertEquals(2, rounds)
  }

  @Test fun laReteCheVaEVieneNonRipeteIlGiro() = runBlocking {
    val previous = FluidDeviceConditions.measured
    try {
      val phone = phone(jobs = graph.applicationScope)
      phone.archive.remember(true)
      phone.install()
      awaitRounds(1)
      repeat(10) {
        FluidDeviceConditions.publish(FluidConditions(online = false, connected = false))
        delay(50)
        FluidDeviceConditions.publish(FluidConditions())
        delay(50)
      }
      assertEquals(1, rounds)
    } finally {
      FluidDeviceConditions.publish(previous)
    }
  }

  @Test fun unInvioFallitoSiRipeteSenzaUnAltroGiro() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    onRound = { download() }
    sender.fail = true
    phone.foreground()
    assertEquals(1, rounds)
    assertTrue(sender.sent.isEmpty())
    sender.fail = false
    phone.foreground()
    awaitFirstDelivery(phone)
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
  }

  @Test fun lEventoConUnPolsoValeAncheSeLaRicercaScade() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    onRound = { download() }
    sender.onSearch = { throw java.util.concurrent.TimeoutException() }
    phone.install()
    phone.detect(announced = true)
    awaitFirstDelivery(phone)
    assertTrue(phone.archive.known())
    assertEquals(WatchStatus.INSTALLED, phone.status.value)
    assertEquals(1, sender.searches)
  }

  @Test fun unPermessoToltoDuranteLaRicercaFermaIlGiro() = runBlocking {
    val phone = phone()
    sender.onSearch = { shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION) }
    phone.foreground()
    assertEquals(1, sender.searches)
    assertEquals(0, rounds)
  }

  @Test fun ilPrimoContattoRiusaIlGiroFinitoDuranteLAttesa() = runBlocking {
    val phone = phone()
    download()
    onManualWait = {
      onManualWait = {}
      phone.rememberGps(cycle())
    }
    phone.foreground()
    assertEquals(0, rounds)
    assertTrue(decoded().location!!.weatherAvailable)
  }

  @Test fun ilPrimoContattoSopravviveAllUscitaEAccorpaGliIngressi() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    val started = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    onRound = {
      started.complete(Unit)
      resume.await()
      download()
    }
    phone.install()
    val activity = launch { phone.foreground() }
    withTimeout(5_000) { started.await() }
    activity.cancelAndJoin()
    val second = launch(start = CoroutineStart.UNDISPATCHED) { phone.foreground() }
    resume.complete(Unit)
    second.join()
    awaitFirstDelivery(phone)
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
  }

  @Test fun unTimeoutDiPlayServicesNonMemorizzaUnAssenza() = runBlocking {
    val phone = phone()
    sender.onSearch = { if (sender.searches == 1) throw java.util.concurrent.TimeoutException() }
    onRound = { download() }
    repeat(5) { phone.foreground() }
    assertEquals(2, sender.searches)
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
  }

  @Test fun ilPolsoNotoAlRiavvioInSfondoRiceveIlGiroDopoIlWipe() = runBlocking {
    val first = phone()
    first.detect()
    first.update(cycle())
    graph.wipeGuard.wipe { first.clear() }
    assertTrue(first.retryWithdrawal())
    sender.sent.clear()
    val cold = phone(jobs = graph.applicationScope)
    onRound = { download() }
    cold.install()
    awaitFirstDelivery(cold)
    assertTrue(cold.archive.canPublish())
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
  }

  @Test fun alRiavvioIlPolsoNotoPuoTornareDopoLaPrimaRicercaVuota() = runBlocking {
    val phone = phone(jobs = graph.applicationScope)
    phone.archive.remember(true)
    sender.available = false
    val searched = CompletableDeferred<Unit>()
    sender.onSearch = { searched.complete(Unit) }
    onRound = { download() }
    phone.install()
    withTimeout(5_000) { searched.await() }
    phone.detect()
    assertEquals(0, rounds)
    sender.available = true
    phone.detect()
    awaitFirstDelivery(phone)
    assertEquals(1, rounds)
  }

  @Test fun laCapabilityInSfondoCompletaAncheLeAllertePrimaDelPrimoInvio() = runBlocking {
    download()
    val phone = phone(jobs = graph.applicationScope)
    phone.install()
    phone.detect()
    awaitFirstDelivery(phone)
    assertEquals(1, rounds)
    assertEquals(1, sender.sent.size)
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
  }

  @Test fun unPolsoNotoNonAvviaUnGiroPrimaDellOnboarding() = runBlocking {
    graph.onboardingStore.setDone(false)
    val phone = phone(jobs = graph.applicationScope)
    phone.archive.remember(true)
    download()
    phone.rememberGps(cycle())
    phone.install()
    phone.foreground()
    delay(300)
    assertEquals(0, sender.searches)
    assertEquals(0, rounds)
    assertTrue(sender.sent.isEmpty())
  }

  @Test fun ilWipeDuranteIlPrimoGiroLasciaChiusoIlBlocco() = runBlocking {
    val phone = phone()
    onManualWait = { graph.wipeGuard.wipe { phone.clear() } }
    phone.foreground()
    assertEquals(1, sender.searches)
    assertFalse(phone.archive.canPublish())
    assertTrue(sender.sent.isEmpty())
  }

  @Test fun avvioAFreddoNonSostituisceIlControlloValidoConDatiParziali() = runBlocking {
    val first = phone()
    first.detect()
    first.update(cycle())
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
    clock += 2_000
    val next = phone()
    next.detect()
    next.update()
    assertEquals(1, sender.sent.size)
    graph.lastFixStore.clear()
    next.update()
    assertEquals(2, sender.sent.size)
    assertFalse(decoded().locationAvailable)
  }

  @Test fun primaInstallazionePuoInviareAnchePrimaDelGiro() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update()
    assertTrue(decoded().locationAvailable)
  }

  @Test fun wipeTraGiroETokenNonApreIlBloccoNeInviaLaVecchiaPosizione() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    val old = cycle()
    onCapture = {
      graph.wipeGuard.wipe { phone.clear() }
    }
    phone.update(old)
    assertFalse(phone.archive.canPublish())
    assertEquals(1, sender.sent.size)
  }

  @Test fun unGiroPrecedenteConsegnatoDopoIlWipeNonRiapreGliInvii() = runBlocking {
    val phone = phone()
    phone.detect()
    val old = cycle()
    phone.update(old)
    graph.wipeGuard.wipe { phone.clear() }
    assertTrue(phone.retryWithdrawal())
    assertFalse(phone.archive.canPublish())
    assertNotEquals(old.generation, graph.wipeGuard.generation())
    sender.sent.clear()
    // La consegna parte con token e generazione dell'archivio già nuovi.
    phone.update(old)
    assertTrue(sender.sent.isEmpty())
    assertFalse(phone.archive.canPublish())
    phone.update(cycle())
    assertTrue(phone.archive.canPublish())
    assertEquals(1, sender.sent.size)
  }

  @Test fun alRitornoSiUsaLUltimoGiroAncheSeIlPolsoEraAssente() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    sender.available = false
    phone.detect(announced = false)
    val checks = sender.checks
    clock += 1_800_000
    onCapture = { throw AssertionError("lavoro a polso assente") }
    phone.rememberGps(cycle().copy(locality = "Prato"))
    assertEquals(checks, sender.checks)
    assertEquals(1, sender.sent.size)
    sender.available = true
    onCapture = {}
    phone.detect()
    phone.update()
    assertEquals(2, sender.sent.size)
    assertEquals("Prato", decoded().location!!.name)
    assertEquals(clock, decoded().location!!.alertsCheckedAtMillis)
  }

  @Test fun ilWipeDimenticaAncheIlGiroRicevutoAPolsoAssente() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    sender.available = false
    phone.detect(announced = false)
    val old = cycle()
    phone.rememberGps(old)
    graph.wipeGuard.wipe { phone.clear() }
    assertTrue(phone.retryWithdrawal())
    phone.rememberGps(old)
    sender.available = true
    phone.detect()
    phone.update()
    assertEquals(1, sender.sent.size)
    assertFalse(phone.archive.canPublish())
    phone.rememberGps(cycle())
    phone.update()
    assertTrue(phone.archive.canPublish())
    assertEquals(2, sender.sent.size)
  }

  @Test fun ilTiroRiusaIlGiroTerminatoDuranteLAttesa() = runBlocking {
    val phone = phone()
    phone.detect()
    val event = FluidWearEvent("id-attesa", "aggiorna", "", clock, clock + 60_000)
    phone.archive.accept(event, clock) { _, _ -> }
    val waiting = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val running = async(start = CoroutineStart.UNDISPATCHED) {
      graph.backgroundCycle.manualGps {
        release.await()
        cycle().also(phone::rememberGps)
      }
    }
    onManualWait = { waiting.complete(Unit) }
    val request = launch { phone.refresh(event.id) }
    try {
      withTimeout(5_000) { waiting.await() }
      assertTrue(graph.backgroundCycle.running)
      assertFalse(request.isCompleted)
    } finally {
      release.complete(Unit)
    }
    running.await()
    request.join()
    assertEquals(0, rounds)
    assertEquals(1, sender.sent.size)
    assertEquals("Firenze", decoded().location!!.name)
  }

  @Test fun laScomparsaConfermataDimenticaIlNodoAncheAlRiavvio() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    assertTrue(phone.archive.known())
    sender.available = false
    phone.detect(announced = false)
    assertFalse(WatchArchive(app.noBackupFilesDir).known())
    assertEquals(WatchStatus.NONE, phone.status.value)
    // L'impronta serve ancora per il ritiro se l'utente cancella i dati a orologio assente.
    phone.clear()
    assertFalse(phone.archive.canPublish())
  }

  @Test fun ilTokenInvalidatoNonAutorizzaLaPubblicazione() = runBlocking {
    val phone = phone()
    phone.detect()
    valid = false
    phone.update(cycle())
    assertTrue(sender.sent.isEmpty())
    valid = true
    phone.update(cycle())
    assertEquals(1, sender.sent.size)
  }

  @Test fun unNodoTemporaneamenteIrraggiungibileNonFermaGliInviiSuccessivi() = runBlocking {
    val phone = phone()
    phone.detect()
    sender.available = false
    phone.update(cycle())
    assertEquals(WatchStatus.INSTALLED, phone.status.value)
    sender.available = true
    phone.update(cycle())
    assertEquals(1, sender.sent.size)
  }

  @Test fun composizioneFallitaMantieneAttesaECancellazioneLaFerma() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    graph.unitsStore.setTemperature(TemperatureUnit.FAHRENHEIT)
    clock += 1_000
    phone.update()
    val waiting = scope.coroutineContext.job.children.single()
    assertTrue(waiting.isActive)
    valid = false
    phone.update()
    assertTrue(waiting.isActive)
    phone.clear()
    assertTrue(waiting.isCancelled)
  }

  @Test fun unGiroRecenteRispondeSubitoEDopoTreMinutiSiRifa() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    suspend fun pull(id: String) {
      phone.archive.accept(FluidWearEvent(id, "aggiorna", "", clock, clock + 60_000), clock) { _, _ -> }
      phone.refresh(id)
    }
    clock += 179_999
    pull("uno")
    assertEquals(0, rounds)
    assertEquals(2, sender.sent.size)
    clock++
    pull("due")
    assertEquals(1, rounds)
    assertEquals(3, sender.sent.size)
    clock++
    pull("tre")
    assertEquals(1, rounds)
    assertEquals(4, sender.sent.size)
  }
}
