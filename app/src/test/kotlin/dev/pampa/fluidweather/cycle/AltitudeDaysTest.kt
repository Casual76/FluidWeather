package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.sensor.Movement
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.cleaning.SeaLevel
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Giornate intere coi pezzi veri: posizione, archivio, memoria dei posti, verdetto. La pressione al mare e' sempre 1013. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AltitudeDaysTest {
  private val app: Application = ApplicationProvider.getApplicationContext()
  private val hour = 3_600_000L
  private val day = 24 * hour
  private var now = 1_781_517_600_000L
  private val db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()
  private val lastFix = LastFixStore(app) { now }
  private val repository = PressureRepository(db.pressureDao()) { now }
  private val baseline = BarometerBaselineStore(app)
  private val nowcast = NowcastUseCase(
    repository, CleaningPipeline(), CalibrationStore(app) { now }, LearningRepository(db.learningDao()) { now }, LearningStore(app),
    NowcastHistoryStore(db.nowcastHistoryDao()) { now }, baseline, lastFix = lastFix::current,
  )
  private var gps = 0

  /** [ground]: la quota del terreno secondo la previsione; [indoor]: li' il GPS non risponde. */
  private data class Spot(val latitude: Double, val altitude: Double, val ground: Double = altitude, val indoor: Boolean = false, val driving: Boolean = false)

  private lateinit var here: Spot
  private val provider = LocationProvider(
    app, lastFix, clock = { now },
    altitudeNear = { latitude, longitude, radius -> repository.altitudeNear(latitude, longitude, radius, remembered = baseline.current().altitudeAt(latitude, longitude)) },
    groundNear = { latitude, longitude -> baseline.current().knowsGroundAt(latitude, longitude) },
    request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) {
        LocationSnapshot(here.latitude, 11.2, null, now, speedMetersPerSecond = 15.0.takeIf { here.driving }, accuracyMeters = 30.0)
      } else {
        gps++
        LocationSnapshot(here.latitude, 11.2, here.altitude, now, verticalAccuracyMeters = 8.0, accuracyMeters = 10.0).takeUnless { here.indoor }
      }
    },
  )
  private var forecast: WeatherSnapshot? = null
  private var online = true

  @Before fun setUp() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    lastFix.clear()
    baseline.clear()
    CalibrationStore(app).clear()
  }

  @After fun close() = db.close()

  private fun sample(altitude: Double, latitude: Double, written: Double? = altitude, atMillis: Long = now) = PressureSample(
    atMillis, 1_013.0 / SeaLevel.reduce(1.0, altitude), SampleSource.PERIODIC, altitudeMeters = written, latitude = latitude, longitude = 11.2,
    activity = ActivityKind.STILL, activityConfidence = 85, verticalAccuracyMeters = written?.let { 8.0 },
  )

  /** Una passata ogni quarto d'ora per [hours] ore, col giro del meteo ogni ora o tre chilometri. */
  private suspend fun live(hours: Int, where: (Double) -> Spot): List<Pair<Double, NowcastSnapshot>> {
    val start = now
    var stillSince = now
    var before = where(0.0)
    return (0..hours * 4).map { pass ->
      now = start + pass * hour / 4
      here = where(pass / 4.0)
      if (here.latitude != before.latitude) stillSince = now
      before = here
      val fix = provider.routineFix(Movement(stillSinceMillis = stillSince.takeUnless { here.driving }, inTransitMillis = now.takeIf { here.driving }))!!
      repository.record(listOf(sample(here.altitude, fix.latitude, fix.altitudeMeters).copy(
        pressureHpa = 1_013.0 / SeaLevel.reduce(1.0, here.altitude) + if (pass % 2 == 0) 0.02 else -0.02,
        activity = if (here.driving) ActivityKind.IN_VEHICLE else ActivityKind.STILL,
        verticalAccuracyMeters = fix.verticalAccuracyMeters, horizontalAccuracyMeters = fix.errorAt(now),
      )))
      val last = forecast
      if (online && (last == null || now - last.fetchedAtMillis >= hour || abs(last.latitude - here.latitude) * 111.195 > 3)) {
        val bundle = ForecastBundle(
          "open-meteo", now, here.latitude, 11.2, (-24..48).map { HourlyPoint((now / hour + it) * hour, pressureMslHpa = 1_015.0) }, elevationMeters = here.ground,
        )
        forecast = WeatherSnapshot(WeatherSnapshot.GPS_KEY, here.latitude, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), bundle)
      }
      pass / 4.0 to nowcast.evaluate(forecast, now)
    }
  }

  private fun List<Pair<Double, NowcastSnapshot>>.at(hour: Double) = first { it.first == hour }.second

  private suspend fun measuredAt(spot: Spot) = repository.record((1..20).map { sample(spot.altitude, spot.latitude, atMillis = now - it * hour / 4) })

  /** Dalle nove alle diciotto in ufficio, un quarto d'ora di strada. */
  private fun commuter(home: Spot, office: Spot): (Double) -> Spot = {
    val clock = it % 24
    when {
      clock in 9.0..9.2 || clock in 18.0..18.2 -> Spot((home.latitude + office.latitude) / 2, (home.altitude + office.altitude) / 2, driving = true)
      clock in 9.0..18.0 -> office
      else -> home
    }
  }

  private fun assertCalm(snapshot: NowcastSnapshot, label: String) {
    val cleaning = snapshot.cleaning!!
    val levels = cleaning.filtered.map { it.levelHpa }
    // Due hPa e mezzo li fa la marea che la pulizia toglie, e qui nella pressione non c'e'; ottanta metri sono dieci.
    assertTrue("$label: da ${levels.min()} a ${levels.max()}, ${cleaning.altitudeSource}", levels.max() - levels.min() < 3.0)
    assertNotEquals(label, AlertLevel.ALLERTA, snapshot.verdict?.level)
  }

  private val home = Spot(43.8, 100.0)
  private val hillside = Spot(43.818, 180.0)

  /** Citta' in collina: l'ufficio e' a due chilometri, ottanta metri piu' su. */
  @Test fun aDueChilometriOttantaMetriNonSonoUnCrollo() = runBlocking {
    measuredAt(home)
    val start = now
    val hours = live(24, commuter(home, hillside))
    for ((hour, snapshot) in hours) {
      assertCalm(snapshot, "ore $hour")
      val cleaning = snapshot.cleaning!!
      // Le letture in auto si scartano: conta dove si era all'ultima buona.
      val altitude = if ((cleaning.cleaned.last().timestampMillis - start) / 3_600_000.0 in 9.0..18.0) 180.0 else 100.0
      if (cleaning.altitudeSource == AltitudeSource.MEASURED) assertEquals("detta misurata, ore $hour", altitude, cleaning.reductionAltitudeMeters, 15.0)
      cleaning.calibrationPoint?.let { assertEquals("si tara, ore $hour", 1_013.0, it.seaLevelPressureHpa, 0.5) }
    }
    assertEquals(AltitudeSource.TERRAIN, hours.at(14.0).cleaning!!.altitudeSource)
    assertEquals("a casa si tara ancora", 100.0, hours.at(24.0).cleaning!!.calibrationPoint!!.reductionAltitudeMeters, 1.0)
  }

  /** Trenta giorni dopo i campioni di allora non ci sono piu', e il GPS non si riaccende: la quota la ricorda il posto. */
  @Test fun unMeseDopoLaQuotaMisurataSiRicordaESiTaraAncora() = runBlocking {
    measuredAt(home)
    baseline.observeGround(GroundPoint(43.818, 11.2, 180.0, 30.0, 180.0, now), now)
    live(24, commuter(home, hillside))
    for (week in 1..5) {
      now += 6 * day
      live(24, commuter(home, hillside))
      while (repository.prune(now) > 0) Unit
    }
    assertEquals(0, gps)
    now += 6 * day
    val hours = live(24, commuter(home, hillside))
    for (hour in listOf(8.0, 14.0, 22.0)) {
      val cleaning = hours.at(hour).cleaning!!
      assertEquals("ore $hour", AltitudeSource.MEASURED, cleaning.altitudeSource)
      assertEquals(if (hour == 14.0) 180.0 else 100.0, cleaning.reductionAltitudeMeters, 1.0)
      assertNotNull("ore $hour", cleaning.calibrationPoint)
      assertCalm(hours.at(hour), "ore $hour")
    }
  }

  /** Taratura fatta al chiuso: finche' nessun posto ha una quota il terreno non basta, e il GPS si chiede. */
  @Test fun laQuotaMaiMisurataPrimaOPoiSiMisura() = runBlocking {
    val hours = live(48, commuter(home, Spot(43.9, 140.0)))
    assertEquals(AltitudeSource.MEASURED, hours.last().second.cleaning!!.altitudeSource)
    assertTrue("$gps", gps in 1..4)
  }

  /** Il terreno dice la strada, l'ufficio e' settanta metri sopra. */
  @Test fun alVentesimoPianoNonEUnCrollo() = runBlocking {
    measuredAt(home)
    live(24, commuter(home, Spot(43.91, 170.0, ground = 100.0, indoor = true))).forEach { (hour, snapshot) -> assertCalm(snapshot, "ore $hour") }
  }

  /** Tre giorni in un rifugio senza rete e senza quota: il numero resta quello del mare, non diventa la pressione di lassu'. */
  @Test fun inUnPostoIgnotoIlNumeroNonSalta() = runBlocking {
    measuredAt(home)
    live(6) { home }
    online = false
    repeat(3) { day ->
      now += hour
      live(23) { Spot(44.2, 1_400.0, indoor = true) }.forEach { (hour, snapshot) ->
        val cleaning = snapshot.cleaning!!
        assertEquals("giorno $day ore $hour", 1_014.0, cleaning.latest!!.levelHpa, 1.6)
        assertEquals(AltitudeSource.UNKNOWN, cleaning.altitudeSource)
        assertNull(cleaning.calibrationPoint)
      }
      assertEquals("anche nel grafico, giorno $day", 1_014.0, nowcast.clean(now - 20 * hour)!!.latest!!.levelHpa, 1.6)
    }
    // Ridiscesi in un posto col terreno, e con la rete: ne' su ne' giu'.
    online = true
    now += 2 * hour
    live(4) { Spot(44.0, 160.0) }.forEach { (hour, snapshot) -> assertCalm(snapshot, "al lago, ore $hour") }
  }

  /** Il verdetto deve sapere dov'e' casa: a dieci chilometri la quota di casa non vale. */
  @Test fun laQuotaDiCasaNonValeAltrove() = runBlocking {
    baseline.observeAltitude(60.0, 43.8 to 11.2)
    repository.record((0..90).map { sample(60.0, 43.9, written = null, atMillis = now - it * hour / 4) })
    assertEquals(AltitudeSource.UNKNOWN, nowcast.evaluate(null, now).cleaning!!.altitudeSource)
    repository.clear()
    repository.record((0..90).map { sample(60.0, 43.8, written = null, atMillis = now - it * hour / 4) })
    assertEquals(AltitudeSource.MEASURED, nowcast.evaluate(null, now).cleaning!!.altitudeSource)
  }

  /** Una giornata a novecento metri e il ritorno: la quota di casa la insegnano solo le misure di casa. */
  @Test fun laQuotaDiCasaSiImparaSoloDoveSiE() = runBlocking {
    baseline.observeAltitude(60.0, 43.8 to 11.2)
    repository.record((0..90).map { pass ->
      if (pass < 12) sample(64.0, 43.8, atMillis = now - pass * hour / 4) else sample(900.0, 44.2, atMillis = now - pass * hour / 4 - hour)
    })
    nowcast.evaluate(null, now)
    assertEquals(60.4, baseline.current().referenceAltitudeMeters!!, 0.01)
    assertEquals(43.8 to 11.2, baseline.current().referencePlace)
  }

  private suspend fun normal(samples: List<PressureSample>): Double {
    repository.clear()
    baseline.clear()
    baseline.observeAltitude(60.0, 43.8 to 11.2)
    repository.record(samples)
    nowcast.evaluate(null, now)
    return baseline.current().normalHpa!!
  }

  private fun halfHours(days: Int, up: (Double) -> Boolean, written: Boolean) = (0 until days * 48).map {
    val at = now - it * hour / 2
    if (up(it / 48.0)) sample(900.0, 44.2, written = 900.0.takeIf { written }, atMillis = at) else sample(60.0, 43.8, atMillis = at)
  }

  @Test fun laNormaleEDiUnPostoSoloEMaiUnNumeroCheNonEsiste() = runBlocking {
    val alone = normal(halfHours(29, { false }, true))
    assertEquals(1_013.0, alone, 0.5)
    assertEquals("meta' del mese altrove", 1_013.0, normal(halfHours(26, { it < 13 }, true)), 0.5)
    for (days in listOf(2, 3, 7)) assertEquals("$days giorni in montagna col GPS muto", alone, normal(halfHours(29, { it in 1.0..1.0 + days }, false)), 0.2)
  }

  /** Il dislivello fra casa e ufficio, ogni giorno alla stessa ora, sembra una marea di sei hPa. */
  @Test fun laMareaNonEIlPendolarismo() = runBlocking {
    baseline.observeAltitude(100.0, 43.8 to 11.2)
    repository.record((0 until 20 * 48).map {
      val at = now - it * hour / 2
      val clock = (at / hour) % 24
      if (clock in 9..17 && it / 48 % 7 < 5) sample(130.0, 43.9, written = null, atMillis = at) else sample(100.0, 43.8, atMillis = at)
    })
    val tide = nowcast.evaluate(null, now).cleaning!!.tide
    assertTrue("S1 ${tide.s1AmplitudeHpa}, S2 ${tide.s2AmplitudeHpa}", tide.s1AmplitudeHpa < 1.0 && tide.s2AmplitudeHpa < 1.5)
  }
}
