package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock

/**
 * P1 · Venti minuti col telefono avanti di un anno, e ritorno. L'app e' quella vera: gli stessi due giorni di pressione e di
 * servizi si vivono due volte, con e senza il salto, e alla fine tutto quello che l'app sa e dice dev'essere uguale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT")
class PhoneClockJumpTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val hour = 3_600_000L
  private val day = 24 * hour

  /** L'ora vera, e di quanto la sbaglia il telefono. */
  private var now = System.currentTimeMillis() / hour * hour
  private var skew = 0L
  private val phone get() = now + skew
  /** Quando la pressione comincia a scendere, di 1,8 hPa l'ora, e quando comincia a piovere. */
  private var fallsAt = 0L
  private var rainAt = 0L
  /** La pressione al mare di quel momento: la dicono i servizi, e il barometro con un hPa di troppo. */
  private fun seaLevel(at: Long) = 1_013.0 - (at - fallsAt).coerceAtLeast(0L) * 1.8 / hour

  private val service = object : EngineHttp() {
    override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
      val times = (-24..36).map { now / hour * hour + it * hour }
      fun row(value: (Long) -> Any) = times.map(value)
      val body = if ("api.open-meteo.com/v1/forecast" in url && "models=" !in url) {
        """{"timezone":"Europe/Rome","utc_offset_seconds":3600,"hourly":{"time":${row { it / 1_000 }},"temperature_2m":${row { 12.0 }},
          "pressure_msl":${row { seaLevel(it) }},"precipitation":${row { if (it >= rainAt) 2.0 else 0.0 }},
          "precipitation_probability":${row { if (it >= rainAt) 95.0 else 2.0 }},"weather_code":${row { if (it >= rainAt) 63 else 3 }}}}"""
      } else {
        "{}"
      }
      val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC))
      return EngineHttpResponse(200, mapOf("Date" to listOf(date)), body, null, null, false)
    }
    override suspend fun readText(url: String, headers: Map<String, String>): String = throw IOException("senza rete")
    override suspend fun download(url: String, target: File, expectedBytes: Long, headers: Map<String, String>, onProgress: (Float, Long, Long) -> Unit): File =
      throw IOException("senza rete")
  }

  private val graph: AppGraph

  init {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
    val locations = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    locations.allProviders.forEach { shadowOf(locations).setProviderEnabled(it, false) }
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
    graph = AppGraph(app, null, service) { phone }
  }

  @After fun stop() = graph.applicationScope.cancel()

  private val delivered = mutableListOf<Pair<Long, String>>()

  private suspend fun pass(cycle: Boolean) {
    graph.lastFixStore.record(LastFix(43.8, 11.2, phone))
    graph.latestActivityStore.store(LatestActivity(ActivityKind.STILL, 90, phone))
    graph.pressureRepository.record(listOf(PressureSample(phone, seaLevel(now) + 1.0, SampleSource.PERIODIC, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2,
      activity = ActivityKind.STILL, activityConfidence = 90, elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos(), bootCount = 7)))
    if (cycle) graph.backgroundCycle.run(CycleTrigger.SAMPLING_PASS).delivered.forEach { delivered += now to it.title }
  }

  private suspend fun saw(condition: ObservedCondition) { graph.observationRepository.record(condition, phone, 43.8, 11.2, null) }

  /** Un giorno e un quarto di calma, venti minuti ([jump]: col telefono avanti), mezza giornata di calma, poi la tempesta. */
  private suspend fun live(jump: Long): Map<String, Any?> {
    val start = now
    fallsAt = start + 42 * hour
    rainAt = start + 48 * hour
    delivered.clear()
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = false))
    graph.calibrationStore.saveMeasured(CalibrationRecord(biasHpa = 1.0, confidence = 0.5, calibratedAtMillis = now, sampleCount = 600,
      localMslHpa = 1_014.0, referenceMslHpa = 1_013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1, measuredAtMillis = now))
    suspend fun passes(count: Int, everyPass: Boolean = false) = repeat(count) {
      pass(cycle = everyPass || it % 6 == 0)
      now += hour / 6
      ShadowSystemClock.advanceBy(Duration.ofMillis(hour / 6))
    }
    passes(30 * 6)
    skew = jump
    saw(ObservedCondition.CLEAR)
    passes(2, everyPass = true)
    skew = 0L
    passes(17 * 6 - 1)
    saw(ObservedCondition.RAIN)
    // Dal secondo giro dopo il ritorno: il primo parte subito, invece che un'ora dopo quello di prima.
    return whatItKnows(since = start + 30 * hour + 30 * 60_000L)
  }

  /** Fra una vita e l'altra passano due giorni, e il sole (la marea atmosferica) si sposta di un niente. */
  private fun Double?.short(digits: Int = 1) = this?.let { "%.${digits}f".format(Locale.ROOT, it) }
  private fun Long?.ago() = this?.let { it - now }

  /** Tutto cio' che l'app direbbe adesso; le ore sono contate da adesso. Le righe sono quelle da [since] in poi. */
  private suspend fun whatItKnows(since: Long): Map<String, Any?> {
    val seen = graph.nowcastUseCase.evaluate(graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY), now, record = false,
      pointLatitude = 43.8, pointLongitude = 11.2)
    val latest = seen.cleaning!!.latest!!
    val ready = graph.nowcastUseCase.readiness(now, null)
    val health = graph.samplingHealth.check(now)
    val tuning = graph.calibrationStore.current()!!
    val snapshot = graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)!!
    val ledger = graph.notificationLedgerStore.current()
    return linkedMapOf(
      "letture delle ultime 24 ore" to seen.samples.map { it.timestampMillis.ago() },
      "pressione" to listOf(seen.latestRawPressureHpa.short(), latest.timestampMillis.ago(), latest.levelHpa.short(), latest.trendHpaPerHour.short()),
      "verdetto" to seen.verdict!!.let { v -> v.level to v.windows.map { it.window } },
      "probabilita'" to seen.verdict!!.windows.map { it.probability },
      "contesto" to (seen.tier to seen.normalHpa.short()),
      "barometro pronto" to (ready.stage to ready.samplingBlocked),
      "campionamento" to (health.silent to health.lastSampleAtMillis.ago()),
      "ultime letture" to graph.pressureRepository.latest(3).first().map { it.timestampMillis.ago() },
      "storia dei verdetti" to graph.nowcastHistoryStore.since(since).map { it.timestampMillis.ago() },
      "archivio da cui si impara" to graph.learningRepository.issuesSince(since).map { it.issuedAtMillis.ago() },
      "giudizi sui servizi" to graph.verificationStore.allVerifications(since).map { listOf(it.providerId, it.variable, it.verifiedAtMillis.ago()) },
      "avvisi" to delivered.filter { it.first >= since }.map { (at, title) -> at.ago() to title },
      "registro" to listOf(ledger.lastCycleAtMillis, ledger.nowcastAlertAtMillis, ledger.precipitationOnsetMillis, ledger.archivesPrunedAtMillis).map { it.ago() },
      "taratura" to listOf(tuning.biasHpa.short(), tuning.calibratedAtMillis.ago(), tuning.measuredAtMillis.ago()),
      "posizione" to listOf(graph.lastFixStore.current()?.fixedAtMillis.ago(), graph.storedGps()?.source),
      "attivita'" to graph.latestActivityStore.current()?.observedAtMillis.ago(),
      "ultima segnalazione" to graph.observationRepository.recent(1).first().map { it.condition to it.timestampMillis.ago() },
      "segnalazioni di adesso" to graph.observationRepository.since(now - hour).map { it.condition },
      "previsione" to (snapshot.fetchedAtMillis.ago() to DataAge.of(snapshot.fetchedAtMillis, now)),
    )
  }

  @Test fun dopoUnSaltoAvantiEIlRitornoLAppSiComportaComeSenzaSalto() = runBlocking {
    val start = now
    val calm = live(jump = 0L)
    assertTrue("la prova vede davvero la tempesta: $calm", (calm["avvisi"] as List<*>).isNotEmpty())
    graph.wipeAllData()
    // Due giorni dopo, alla stessa ora.
    ShadowSystemClock.advanceBy(Duration.ofMillis(start + 2 * day - now))
    now = start + 2 * day
    val jumped = live(jump = 365 * day)
    for ((what, expected) in calm) {
      if (what != "probabilita'") { assertEquals(what, expected, jumped[what]); continue }
      // Il sole di due giorni dopo le sposta di qualche decimillesimo: arrotondate, a volte cambiano cifra.
      (expected as List<*>).zip(jumped[what] as List<*>).forEach { (a, b) -> assertEquals(what, a as Double, b as Double, 0.005) }
    }
  }
}
