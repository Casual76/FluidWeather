package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.account.FluidWeatherSyncWork
import dev.pampa.fluidweather.account.SyncClockReceiver
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.RadarAroundTool
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.cycle.CycleRuntime
import dev.pampa.fluidweather.core.cycle.DailySummaryAlarm
import dev.pampa.fluidweather.core.cycle.DailySummaryWorker
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ArchivedHour
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.sensor.Movement
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import dev.pampa.fluidweather.strings.UnitFormatter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock

/** Il lavoro del riepilogo sul grafo vero: di tutta l'app gli serve solo questo. */
internal class SummaryApplication : Application(), CycleRuntime {
  var phone = System.currentTimeMillis()
  val graph by lazy { AppGraph(this, null, clock = { phone }) }
  override val backgroundCycle get() = graph.backgroundCycle
  override suspend fun rescheduleDailySummary(recoverToday: Boolean) = Unit
}

/** Taratura, pulizia, riepilogo e radar attaccati davvero all'app: i pezzi si provano altrove, qui si vede che si parlano. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DataWiringTest {
  private val now = System.currentTimeMillis()
  private val hour = 3_600_000L
  private val day = 24 * hour
  private lateinit var graph: AppGraph

  private val crashHandler = Thread.getDefaultUncaughtExceptionHandler()

  @After fun stop() {
    graph.applicationScope.cancel()
    // L'app vera le legge dal telefono e le lascia a tutto il processo: «senza rete» varrebbe anche per le altre prove.
    FluidDeviceConditions.publish(FluidConditions.Unknown)
    Thread.setDefaultUncaughtExceptionHandler(crashHandler)
  }

  private fun reading(at: Long) = PressureSample(at, 1010.0, SampleSource.PERIODIC)

  /** La pressione scende di otto decimi l'ora: il confronto con quella di adesso darebbe quattro hPa di errore. */
  @Test fun laRafficaInSospesoSiConfrontaConLaPressioneDiAllora() = runBlocking {
    graph = AppGraph(ApplicationProvider.getApplicationContext())
    val hours = (-24..24).map { FusedHour(now + it * hour, mapOf(FusionVariables.PRESSURE_MSL to FusedValue(1013.0 + it * 0.8, emptyList())), null) }
    graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(hours, emptyMap()), null))
    val burst = PendingCalibrationBurst("nuova", now - 5 * hour - 10 * 60_000L, now - 5 * hour)
    graph.pressureRepository.record((0 until 600).map {
      PressureSample(burst.startedAtMillis + it * 1_000L, 1010.0, SampleSource.CALIBRATION, burst.burstId, altitudeMeters = 0.0,
        latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 90)
    })
    graph.calibrationStore.save(CalibrationRecord(biasHpa = 6.0, confidence = 0.9, calibratedAtMillis = now - 180 * day, sampleCount = 600,
      localMslHpa = 1019.0, referenceMslHpa = 1013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1))
    graph.calibrationStore.setPendingBurst(burst)
    assertTrue(graph.calibrationController.retryPendingEstimate())
    assertEquals(1.0, graph.calibrationStore.current()!!.biasHpa, 0.3)
  }

  @Test fun ilRiarmoDistingueLaSceltaAppenaFattaDaQuellaDiIeri() = runBlocking {
    val zone = ZoneOffset.UTC
    val at = Instant.parse("2026-06-15T07:30:00Z").toEpochMilli()
    var phone = at - hour
    graph = withBarometer { phone }
    val store = graph.notificationSettingsStore
    val kind = dev.pampa.fluidweather.core.model.NotificationChannelKind.DAILY_SUMMARY
    store.replace(NotificationSettings())
    store.setEnabled(kind, true)
    phone = at + hour
    store.setSummaryTime(7, 30)
    assertEquals(at, DailySummaryAlarm.dueToday(store.summaryChoice(), null, phone, zone))
    store.setEnabled(kind, false)
    store.setEnabled(kind, true)
    assertNull(DailySummaryAlarm.dueToday(store.summaryChoice(), null, phone, zone))
    store.setSummaryTime(9, 0)
    phone = at + 2 * hour
    assertEquals(at + 90 * 60_000L, DailySummaryAlarm.dueToday(store.summaryChoice(), null, phone, zone))
    store.setSummaryTime(8, 0)
    assertNull(DailySummaryAlarm.dueToday(store.summaryChoice(), null, phone, zone))
  }

  @Test @Config(application = SummaryApplication::class)
  fun unLavoroVecchioOBloccatoNonFaGirareIlMeteo() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<SummaryApplication>()
    graph = app.graph
    val zone = ZoneId.systemDefault()
    val local = Instant.ofEpochMilli(now).atZone(zone).withSecond(0).withNano(0)
    val at = local.toLocalDateTime().atZone(zone).toInstant().toEpochMilli()
    app.phone = at - 60_000L
    graph.notificationSettingsStore.replace(NotificationSettings(dailySummary = true, summaryHour = local.hour, summaryMinute = local.minute))
    graph.notificationLedgerStore.update { NotificationLedger() }
    app.phone = now
    suspend fun wake(time: Long, zoneId: String) = TestListenableWorkerBuilder<DailySummaryWorker>(app)
      .setInputData(androidx.work.workDataOf("scheduled_at_millis" to time, "zone" to zoneId))
      .setRunAttemptCount(1)
      .build().doWork()

    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    assertEquals(ListenableWorker.Result.success(), wake(at - 60_000L, zone.id))
    assertEquals(ListenableWorker.Result.success(), wake(at, "altro"))
    assertNull(graph.notificationLedgerStore.current().summaryBlockedAtMillis)
    assertEquals(ListenableWorker.Result.success(), wake(at, zone.id))
    val waiting = graph.notificationLedgerStore.current()
    assertEquals(at, waiting.summaryBlockedAtMillis)
    assertNull(waiting.lastCycleAtMillis)
    assertNull(waiting.summaryEpochDay)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    // Manca ancora la posizione: adesso ha senso riprovare.
    assertEquals(ListenableWorker.Result.retry(), wake(at, zone.id))
    assertNotNull(graph.notificationLedgerStore.current().lastCycleAtMillis)
  }

  @Test fun ilPermessoTornatoInFasciaAccodaUnSoloRecupero() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    val zone = ZoneId.systemDefault()
    val at = java.time.LocalDate.of(2026, 6, 15).atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
    var phone = at - hour
    graph = withBarometer { phone }
    graph.notificationSettingsStore.replace(NotificationSettings(
      dailySummary = true, quietHoursEnabled = true, quietStartHour = 7, quietEndHour = 9,
    ))
    graph.notificationLedgerStore.update { NotificationLedger(summaryBlockedAtMillis = at) }
    phone = at + hour / 2
    fun queued() = WorkManager.getInstance(app).getWorkInfosByTag(DailySummaryWorker::class.java.name).get()
      .filter { !it.state.isFinished }
    shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    graph.rescheduleDailySummary()
    assertTrue(queued().isEmpty())
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    graph.retryBlockedSummary()
    val id = queued().single().id
    graph.rescheduleDailySummary()
    graph.retryBlockedSummary()
    assertEquals(id, queued().single().id)
  }

  @Test @Config(application = SummaryApplication::class)
  fun senzaDatiIlLavoroDelRiepilogoSiRiprova() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<SummaryApplication>()
    graph = app.graph
    graph.notificationSettingsStore.replace(NotificationSettings(dailySummary = true))
    graph.notificationLedgerStore.update { NotificationLedger() }
    val worker = TestListenableWorkerBuilder<DailySummaryWorker>(app).build()
    assertEquals(ListenableWorker.Result.retry(), worker.doWork())
    graph.notificationSettingsStore.replace(NotificationSettings(dailySummary = false))
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
  }

  @Test @Config(application = FluidWeatherApp::class)
  fun allAvvioIlFondoDaSoloAspettaAlMassimoDueSecondi() {
    val app = ApplicationProvider.getApplicationContext<FluidWeatherApp>()
    graph = app.graph
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    // Prima di attaccare Compose alla finestra nessuna pagina puo' essere pronta.
    val activity = Robolectric.buildActivity(MainActivity::class.java).create()
    try {
      val observer = activity.get().window.decorView.viewTreeObserver
      assertTrue("il primo disegno va rimandato", observer.dispatchOnPreDraw())
      ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
      assertFalse("a tempo scaduto si vede quello che c'e'", observer.dispatchOnPreDraw())
      activity.recreate()
      assertFalse("dopo una rotazione non si aspetta", activity.get().window.decorView.viewTreeObserver.dispatchOnPreDraw())
    } finally {
      activity.destroy()
    }
  }

  /** Senza barometro il ciclo in background puo' non passare mai: chi apre l'app pulisce comunque. */
  @Test @Config(application = FluidWeatherApp::class)
  fun aprireLAppPulisceGliArchivi() {
    val app = ApplicationProvider.getApplicationContext<FluidWeatherApp>()
    graph = app.graph
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    graph.provenClock.heard(now)
    runBlocking {
      // Nessun giro puo' passare: se si pulisce, l'ha chiesto l'apertura.
      val held = CompletableDeferred<Unit>()
      graph.applicationScope.launch { graph.backgroundCycle.manualGps { held.complete(Unit); awaitCancellation() } }
      held.await()
      graph.notificationLedgerStore.update { NotificationLedger() }
      graph.pressureRepository.record(listOf(reading(now - 40 * day), reading(now - hour)))
    }
    val activity = Robolectric.buildActivity(MainActivity::class.java).create().start()
    val until = System.currentTimeMillis() + 30_000L
    while (runBlocking { graph.pressureRepository.samplesSince(0L).size } > 1 && System.currentTimeMillis() < until) {
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
      Thread.sleep(20)
    }
    activity.stop().destroy()
    assertEquals(listOf(now - hour), runBlocking { graph.pressureRepository.samplesSince(0L).map { it.timestampMillis } })
  }

  /**
   * WorkManager non fa partire un lavoro periodico prima dell'ora che si e' segnato: dopo una passata col telefono avanti di un
   * anno, il barometro resterebbe fermo un anno anche ad app chiusa. Il cambio dell'ora lo fa ripartire da capo.
   */
  @Test @Config(application = FluidWeatherApp::class)
  fun quandoLOraCambiaIlCampionamentoRiparteDaCapo() {
    val app = ApplicationProvider.getApplicationContext<FluidWeatherApp>()
    graph = app.graph
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    fun armed() = WorkManager.getInstance(app).getWorkInfosForUniqueWork("pressure-sampling").get().filter { !it.state.isFinished }.map { it.id }
    fun told(action: String, done: () -> Boolean) {
      app.sendBroadcast(Intent(action).setPackage(app.packageName))
      val until = System.currentTimeMillis() + 10_000L
      while (!done() && System.currentTimeMillis() < until) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        Thread.sleep(20)
      }
    }
    told(Intent.ACTION_BOOT_COMPLETED) { armed().isNotEmpty() }
    val before = armed().single()
    told(Intent.ACTION_TIME_CHANGED) { armed().any { it != before } }
    assertTrue(armed().single() != before)
  }

  /** Un servizio solo per tutta l'app, che dice l'ora che vuole [service]. */
  private open inner class Service(var time: Long) : EngineHttp() {
    override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
      val body = when {
        "api.open-meteo.com/v1/forecast" in url && "models=" !in url -> {
          val times = (-3..24).map { (now / hour + it) * hour / 1_000 }
          """{"timezone":"Europe/Rome","utc_offset_seconds":7200,"hourly":{"time":$times,"temperature_2m":${times.map { 20.0 }}}}"""
        }
        "rainviewer.com" in url -> {
          val frames = (3 downTo 0).joinToString { """{"time":${time / 1_000 - it * 600},"path":"/f$it"}""" }
          """{"host":"https://tessere","generated":${time / 1_000},"radar":{"past":[$frames],"nowcast":[]}}"""
        }
        else -> "{}"
      }
      val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC))
      return EngineHttpResponse(200, mapOf("Date" to listOf(date)), body, null, null, false)
    }
    override suspend fun readText(url: String, headers: Map<String, String>): String = throw IOException("senza rete")
    override suspend fun download(url: String, target: File, expectedBytes: Long, headers: Map<String, String>, onProgress: (Float, Long, Long) -> Unit): File =
      throw IOException("senza rete")
  }

  /**
   * Il telefono e' venti giorni avanti (l'ora del telefono qui e' quella vera, quindi e' il servizio a stare indietro): per
   * nessuno degli archivi e delle cartelle e' passato quel tempo. Poi il servizio conferma, e il vecchio esce.
   */
  @Test fun tuttiGliArchiviAspettanoLOraDeiServizi() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val service = Service(now - 20 * day)
    graph = AppGraph(app, null, service)
    graph.notificationLedgerStore.update { NotificationLedger() }
    val cached = File(app.cacheDir, "providers/vecchia.json").apply { parentFile!!.mkdirs(); writeText("{}"); setLastModified(now - 8 * day) }
    val tile = File(app.cacheDir, "radar-tiles/vecchia.png").apply { parentFile!!.mkdirs(); writeText("x"); setLastModified(now - 4 * hour) }
    val seen = ArchivedHour((now / hour) * hour - 4 * day, 18.0, 0.0)
    graph.weatherSnapshotStore.write(WeatherSnapshot("place-1", 43.8, 11.2, now - 2 * hour, emptyList(), FusedForecast(emptyList(), emptyMap()), null,
      dayArchive = DayArchive(43.8, 11.2, listOf(seen))))
    graph.pressureRepository.record(listOf(reading(now - 40 * day), reading(now - hour)))
    val waiting = PendingPrediction(ProviderRegistry.OPEN_METEO, FusionVariables.PRESSURE_MSL, now - day, 1_010.0, now - day - hour, 43.8, 11.2)
    graph.verificationStore.addPending(listOf(waiting))
    graph.rainEventStore.addPending(listOf(RainEventPending("gps", 43.8, 11.2, now - 9 * day, RainBoardIds.BAROMETER, "0-1h", now - 9 * day, 0.4, ModelVersions.TAG, "FRESH")))
    suspend fun work() {
      graph.snapshotRefresher.refresh("place-1", 43.8, 11.2)
      graph.truthPanelSettler.settle()
      graph.backgroundCycle.pruneArchivesIfDue()
      graph.radarTiles.prune()
    }
    suspend fun left() = mapOf(
      "letture" to graph.pressureRepository.samplesSince(0L).size,
      "verifiche in attesa" to graph.verificationStore.duePending(now).count { it.targetTimestampMillis == waiting.targetTimestampMillis },
      "pioggia in attesa" to graph.rainEventStore.pendingCount(),
      "ore passate" to graph.weatherSnapshotStore.read("place-1")!!.dayArchive!!.hours.count { it == seen },
      "tessere" to listOf(tile).count { it.exists() },
    )

    work()
    assertEquals(mapOf("letture" to 2, "verifiche in attesa" to 1, "pioggia in attesa" to 1, "ore passate" to 1, "tessere" to 1), left())
    assertTrue("le risposte in cache", cached.exists())

    service.time = now
    // La stessa domanda dopo il tempo di validita': la risposta nuova porta l'ora nuova.
    File(app.cacheDir, "providers").listFiles()!!.filter { it != cached }.forEach { it.delete() }
    work()
    assertEquals(mapOf("letture" to 1, "verifiche in attesa" to 0, "pioggia in attesa" to 0, "ore passate" to 0, "tessere" to 0), left())
  }

  /** Il radar si dice vecchio o di adesso con l'ora di RainViewer, sia nella schermata sia dove si legge se piove. */
  @Test fun lEtaDelRadarESecondoIlServizio() = runBlocking {
    graph = AppGraph(ApplicationProvider.getApplicationContext(), null, Service(now - 3 * hour))
    assertNotNull(graph.rainViewerClient.frames())
    assertTrue(abs(graph.radarDependencies().serviceNow()!! - (now - 3 * hour)) < 60_000L)
    val sample = graph.radarSampler.sample(43.8, 11.2) as RadarSample.Unavailable
    assertFalse("i fotogrammi sono appena usciti: ${sample.reason}", "20 minuti" in sample.reason)
  }

  /**
   * P2-2 · Le intestazioni vere di api.met.no per Roma il 22/12/2026: `Date` di adesso e accanto `Age: 1724`. E un altro servizio
   * sbaglia proprio l'ora: nessuno dei due deve invecchiare un radar appena uscito.
   */
  @Test fun leOreDegliAltriServiziNonInvecchianoIlRadar() = runBlocking {
    val wrong = object : Service(now) {
      override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
        val answer = super.get(url, headers, ifNoneMatch, ifModifiedSince)
        fun with(name: String, value: String) = EngineHttpResponse(200, answer.headers + (name to listOf(value)), answer.body, null, null, false)
        return when {
          "met.no" in url -> with("Age", "1724")
          "open-meteo" in url -> with("Date", DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now + 40 * 60_000L).atOffset(ZoneOffset.UTC)))
          else -> answer
        }
      }
    }
    graph = AppGraph(ApplicationProvider.getApplicationContext(), null, wrong)
    assertNotNull(graph.rainViewerClient.frames())
    graph.weatherRepository.fetchAll(41.892, 12.511)
    assertTrue(abs(graph.radarDependencies().serviceNow()!! - now) < 60_000L)
    val sample = graph.radarSampler.sample(41.892, 12.511) as RadarSample.Unavailable
    assertFalse(sample.reason, "20 minuti" in sample.reason)
  }

  /**
   * Il telefono sbaglia di qualche minuto da sempre, o di un giorno: il giro si iscrive lo stesso, con l'ora dei servizi. Con la
   * sua si giudicherebbe con la pioggia di un altro momento.
   */
  @Test fun colTelefonoSbagliatoIlGiroSiIscriveConLOraDeiServizi() = runBlocking {
    val service = object : Service(now) {
      override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
        val answer = super.get(url, headers, ifNoneMatch, ifModifiedSince)
        return EngineHttpResponse(200, answer.headers, answer.body!!.replace("\"temperature_2m\"", "\"precipitation_probability\""), null, null, false)
      }
    }
    var phone = now
    graph = AppGraph(ApplicationProvider.getApplicationContext(), null, service) { phone }
    for (minutes in listOf(0, 4, 11, 20, -11, 60, 24 * 60)) {
      graph.rainEventStore.clear()
      phone = now + minutes * 60_000L
      graph.snapshotRefresher.refresh(WeatherSnapshot.GPS_KEY, 43.8, 11.2, registerPredictions = true)
      val rows = graph.rainEventStore.pendingIssuedBefore(Long.MAX_VALUE)
      assertTrue("$minutes", rows.isNotEmpty())
      assertTrue("$minutes: ${rows.first().roundId - now}", rows.all { abs(it.roundId - now) <= 60_000L })
    }
  }

  /** Piove ovunque, e il telefono sbaglia l'ora: chi annuncia la pioggia e Aria il radar lo vedono lo stesso. */
  @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun colTelefonoSbagliatoIlRadarEntraLoStessoNellaPioggia() = runBlocking {
    fun png(argb: Int) = ByteArrayOutputStream().also { out ->
      Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }.compress(Bitmap.CompressFormat.PNG, 100, out)
    }.toByteArray()
    val rain = RainViewerPalette.universalBlue.last { it.dbz <= 40 }.argb.toInt()
    for (minutes in listOf(0, 12, 30, -12, -30, 24 * 60)) {
      val service = object : Service(now - minutes * 60_000L) {
        override suspend fun download(url: String, target: File, expectedBytes: Long, headers: Map<String, String>, onProgress: (Float, Long, Long) -> Unit): File =
          target.apply { writeBytes(png(if ("/coverage/" in url) 0 else rain)) }
      }
      graph = AppGraph(ApplicationProvider.getApplicationContext(), null, service)
      graph.wipeAllData()
      val reading = (graph.weatherBriefService.radarSample(43.8, 11.2) as RadarSample.Ok).reading
      assertTrue("$minutes: ${(System.currentTimeMillis() - reading.frameTimeMillis) / 60_000}", reading.isUsableAt(System.currentTimeMillis()))
      assertTrue(reading.rainingNow)
      val place = ResolvedPlace("Prato", null, 43.8, 11.2, "ai-1", null, isSelected = false, isSaved = false, isGps = false)
      val units = UnitFormatter(ApplicationProvider.getApplicationContext<Application>().resources, UnitPreferences.METRIC, Locale.ITALIAN)
      val context = ToolContext({ graph.aiAssistant.dataSources }, { units }, { ApplicationProvider.getApplicationContext<Application>().resources },
        Locale.ITALIAN, ZoneId.of("Europe/Rome"), System.currentTimeMillis(), place, false, ActionSink.Disabled)
      val said = RadarAroundTool(graph.aiAssistant.resolver).run(JsonObject(emptyMap()), context).text
      assertTrue("$minutes: $said", "sul punto" in said)
      graph.applicationScope.cancel()
    }
  }

  // --- Quello che il grafo deve attaccare ---

  /** Fatta col telefono avanti e senza rete per saperlo, una segnalazione non si vede: nel backup pero' ci va. */
  @Test fun ilBackupPortaAncheLeSegnalazioniDiDomani() = runBlocking {
    graph = AppGraph(ApplicationProvider.getApplicationContext())
    graph.observationRepository.clear()
    graph.observationRepository.mergeAll(listOf(now - hour, now + day).map { Observation(0, it, ObservedCondition.RAIN, null, null, null) })
    assertEquals(1, graph.observationRepository.since(0L).size)
    assertEquals(listOf(now - hour, now + day), graph.backupGateway.readObservations().map { it.timestampMillis })
  }

  /** La segnalazione prende l'ora dei servizi anche nell'app vera. */
  @Test fun laSegnalazioneColTelefonoAvantiPortaLOraDeiServizi() = runBlocking {
    graph = AppGraph(ApplicationProvider.getApplicationContext())
    graph.observationRepository.clear()
    graph.provenClock.heard(now - day)
    assertEquals(now - day, graph.observationRepository.record(ObservedCondition.RAIN, now, null, null, null).timestampMillis)
  }

  private fun withBarometer(clock: () -> Long = System::currentTimeMillis): AppGraph {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
    return AppGraph(app, null, clock = clock)
  }

  /** La raffica in sospeso ha la data dell'anno prossimo: prima di riprovarci il grafo rimette a posto le letture. */
  @Test fun laTaraturaRidataLaRafficaAncheSenzaUnCiclo() = runBlocking {
    ShadowSystemClock.advanceBy(Duration.ofHours(10))
    var phone = now
    graph = withBarometer { phone }
    val bootedAt = now - SystemClock.elapsedRealtime()
    val year = 365 * day
    val hours = (-24..24).map { FusedHour(now + it * hour, mapOf(FusionVariables.PRESSURE_MSL to FusedValue(1013.0, emptyList())), null) }
    graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(hours, emptyMap()), null))
    val burst = PendingCalibrationBurst("avanti", now + year - 5 * hour - 10 * 60_000L, now + year - 5 * hour)
    graph.pressureRepository.record((0 until 600).map {
      val at = burst.startedAtMillis - year + it * 1_000L
      PressureSample(at + year, 1014.0, SampleSource.CALIBRATION, burst.burstId, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2,
        activity = ActivityKind.STILL, activityConfidence = 90, elapsedRealtimeNanos = (at - bootedAt) * 1_000_000L, bootCount = 7)
    } + reading(now + year))
    graph.nowcastHistoryStore.record(NowcastVerdictRecord(now + year, 0.9, 0.9, 0.9, "ALLERTA"))
    graph.calibrationStore.clear()
    graph.calibrationStore.setPendingBurst(burst)
    graph.provenClock.heard(now)
    assertTrue(graph.calibrationController.retryPendingEstimate())
    assertEquals(1.0, graph.calibrationStore.current()!!.biasHpa, 0.3)
    // Quello che resta «di domani» non si sa piu' di quando sia, e con l'ora confermata esce.
    assertFalse(graph.pressureRepository.hasFutureSamples())
    assertEquals(600, graph.pressureRepository.allSamples().size)
    phone = now + 2 * year
    assertEquals(emptyList<NowcastVerdictRecord>(), graph.nowcastHistoryStore.since(now + hour))
  }

  /** Finche' nessuno conferma l'ora, «di domani» potrebbe essere il telefono di adesso: non si toglie niente. */
  @Test fun senzaUnServizioCheConfermiLeLettureDiDomaniRestano() = runBlocking {
    graph = withBarometer()
    graph.pressureRepository.record(listOf(reading(now + day)))
    graph.provenClock.heard(now - 2 * day)
    graph.calibrationStore.setPendingBurst(PendingCalibrationBurst("niente", now - hour, now - hour))
    graph.calibrationController.retryPendingEstimate()
    assertEquals(1, graph.pressureRepository.allSamples().size)
  }

  /** La quota misurata qui la volta scorsa basta: senza, il barometro la chiederebbe al GPS. */
  @Test fun laPosizioneSaLaQuotaGiaMisurataLi() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    graph = withBarometer()
    val locations = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    locations.allProviders.forEach { shadowOf(locations).setProviderEnabled(it, false) }
    graph.lastFixStore.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 5 * 60_000L))
    graph.pressureRepository.record(List(5) { reading(now - it * hour).copy(altitudeMeters = 60.0, verticalAccuracyMeters = 8.0, latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL) })
    assertEquals(60.0, graph.locationProvider.routineFix(Movement(stillSinceMillis = now - day))!!.altitudeMeters!!, 0.0)
  }

  /**
   * WorkManager non fa partire un lavoro prima dell'ora che si e' segnato: quello messo in attesa col telefono avanti di un anno
   * aspetterebbe un anno, e chiederlo di nuovo non lo sblocca.
   */
  @Test @Config(application = FluidWeatherApp::class)
  fun quandoLOraCambiaLaSincronizzazioneRiparteDaCapo() {
    val app = ApplicationProvider.getApplicationContext<FluidWeatherApp>()
    graph = app.graph
    var phone = now + 365 * day
    val inline = SynchronousExecutor()
    WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setClock { phone }.setExecutor(inline).setTaskExecutor(inline).build())
    fun waiting(name: String) = WorkManager.getInstance(app).getWorkInfosForUniqueWork(name).get().filter { !it.state.isFinished }
    fun settle(done: () -> Boolean = { false }) {
      repeat(60) { if (!done()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); Thread.sleep(20) } }
    }
    val names = listOf(FluidWeatherSyncWork.PERIODIC_NAME, FluidWeatherSyncWork.UNIQUE_NAME, FluidWeatherSyncWork.FOLLOWUP_NAME, FluidWeatherSyncWork.RETRY_AFTER_NAME)
    fun hoursLeft() = names.map { (waiting(it).single().nextScheduleTimeMillis - phone) / hour }
    // Senza un account l'app all'avvio toglie quello che trova: si aspetta che abbia finito.
    do {
      FluidWeatherSyncWork.schedulePeriodic(app)
      FluidWeatherSyncWork.request(app)
      FluidWeatherSyncWork.requestFollowup(app)
      FluidWeatherSyncWork.scheduleRetryAfter(app, 60_000L)
      settle()
    } while (names.any { waiting(it).isEmpty() })
    phone = now
    FluidWeatherSyncWork.schedulePeriodic(app)
    FluidWeatherSyncWork.request(app)
    assertEquals("chiederlo di nuovo non basta", List(4) { 365 * 24L }, hoursLeft())

    val changed = Intent(Intent.ACTION_TIME_CHANGED).setPackage(app.packageName)
    assertTrue(app.packageManager.queryBroadcastReceivers(changed, 0).any { it.activityInfo.name == SyncClockReceiver::class.java.name })
    // Robolectric fa partire da solo soltanto i ricevitori dei moduli, non quelli dell'app.
    app.registerReceiver(SyncClockReceiver(), IntentFilter(Intent.ACTION_TIME_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    app.sendBroadcast(changed)
    settle { hoursLeft().max() <= 1 }
    assertEquals("chi doveva aspettare il server aspetta ancora un'ora", listOf(0L, 0L, 0L, 1L), hoursLeft())
    // Chi non ha un account non ha niente in attesa, e il cambio dell'ora non glielo mette.
    FluidWeatherSyncWork.cancelAll(app)
    app.sendBroadcast(changed)
    settle()
    assertTrue(names.all { waiting(it).isEmpty() })
  }

  /** P3-5 · Il ritardo della sveglia non e' un nuovo tentativo: lo e' solo il lavoro che riparte. */
  @Test @Config(application = SummaryApplication::class)
  fun ilRiepilogoSceltoNelSilenzioEsceAlPrimoScattoENonAiSuccessivi() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<SummaryApplication>()
    graph = app.graph
    val hours = (-12..30).map { FusedHour(now / hour * hour + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList())), WeatherKind.CLOUDY) }
    graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.keyFor(7), 45.46, 9.19, now, emptyList(), FusedForecast(hours, emptyMap()), null))
    graph.savedLocationsRepository.save(Place(7, "Milano", null, 45.46, 9.19, "Europe/Rome"))
    // Silenzio tutto il giorno, e un'ora scelta che non e' questa.
    val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
    graph.notificationSettingsStore.replace(NotificationSettings(precipitation = false, dailySummary = true, quietHoursEnabled = true,
      quietStartHour = local.hour, quietEndHour = local.plusHours(2).hour, summaryHour = local.minusHours(1).hour, summaryMinute = 0))
    graph.appVisibility.set(true)
    val host = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { graph.inAppAlerts.listen { true } }
    suspend fun wake(attempt: Int): ListenableWorker.Result {
      graph.notificationLedgerStore.update { NotificationLedger() }
      return TestListenableWorkerBuilder<DailySummaryWorker>(app).setRunAttemptCount(attempt).build().doWork()
    }
    assertEquals(ListenableWorker.Result.retry(), wake(attempt = 1))
    assertNull(graph.notificationLedgerStore.current().summaryEpochDay)
    assertEquals(ListenableWorker.Result.success(), wake(attempt = 0))
    assertNotNull(graph.notificationLedgerStore.current().summaryEpochDay)
    host.cancel()
  }
}
