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
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.LastFix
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
  private var asks = 0

  /**
   * [ground]: la quota del terreno secondo la previsione; [indoor]: li' il GPS non risponde; [error]: quanto sbaglia la rete, se no
   * cambia da una domanda all'altra.
   */
  private data class Spot(
    val latitude: Double, val altitude: Double, val ground: Double = altitude, val indoor: Boolean = false, val driving: Boolean = false, val walking: Boolean = false, val error: Double? = null,
  )

  private lateinit var here: Spot
  /** Alle ore dall'inizio del giro: la rete non risponde; il telefono ha messo a riposo l'app. */
  private var silent: (Double) -> Boolean = { false }
  private var asleep: (Double) -> Boolean = { false }
  private var hourOfLife = 0.0
  private var networkAltitude = false
  private val provider = LocationProvider(
    app, lastFix, clock = { now },
    altitudeNear = { latitude, longitude, radius -> repository.altitudeNear(latitude, longitude, radius, known = baseline.current()) },
    groundNear = { latitude, longitude -> baseline.current().knowsGroundAt(latitude, longitude) },
    request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) {
        // Wi-Fi, qualche volta una rete lontana, qualche volta le sole celle; e mai due volte lo stesso punto.
        val error = here.error ?: listOf(30.0, 45.0, 25.0, 220.0, 30.0, 700.0, 35.0)[asks % 7]
        val off = error / 2 * (if (asks++ % 2 == 0) 1 else -1) / 111_195
        LocationSnapshot(
          here.latitude + off, 11.2, here.altitude.takeIf { networkAltitude }, now, speedMetersPerSecond = 15.0.takeIf { here.driving }, verticalAccuracyMeters = 10.0.takeIf { networkAltitude },
          accuracyMeters = error,
        ).takeUnless { silent(hourOfLife) }
      } else {
        gps++
        LocationSnapshot(here.latitude, 11.2, here.altitude, now, verticalAccuracyMeters = 8.0, accuracyMeters = 10.0).takeUnless { here.indoor }
      }
    },
  )
  private var forecast: WeatherSnapshot? = null
  private var online = true

  private suspend fun forget() {
    lastFix.clear()
    baseline.clear()
    repository.clear()
    CalibrationStore(app).clear()
    forecast = null
    movedAt = Long.MIN_VALUE
    lastPressure = null
  }

  @Before fun setUp() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    forget()
  }

  @After fun close() = db.close()

  private fun sample(altitude: Double, latitude: Double, written: Double? = altitude, atMillis: Long = now) = PressureSample(
    atMillis, 1_013.0 / SeaLevel.reduce(1.0, altitude), SampleSource.PERIODIC, altitudeMeters = written, latitude = latitude, longitude = 11.2,
    activity = ActivityKind.STILL, activityConfidence = 85, verticalAccuracyMeters = written?.let { 8.0 },
  )

  private var movedAt = Long.MIN_VALUE
  private var lastPressure: Double? = null

  /**
   * Una passata ogni quarto d'ora per [hours] ore, mai allo stesso minuto, col giro del meteo ogni ora o tre chilometri. Come
   * `SamplingEngine`: il movimento lo si vede solo se c'e' una passata in quel momento, o se la pressione e' saltata dall'ultima.
   */
  private suspend fun live(hours: Int, where: (Double) -> Spot): List<Pair<Double, NowcastSnapshot>> {
    val start = now
    return (0..hours * 4).filterNot { asleep(it / 4.0) }.map { pass ->
      now = start + pass * hour / 4 + listOf(0, 3, 1, 4, 2)[pass % 5] * 60_000L
      hourOfLife = (now - start) / hour.toDouble()
      here = where(hourOfLife)
      val moving = here.driving || here.walking
      val pressure = 1_013.0 / SeaLevel.reduce(1.0, here.altitude) + if (pass % 2 == 0) 0.02 else -0.02
      val jumped = lastPressure?.let { abs(it - pressure) >= 2.0 } == true
      lastPressure = pressure
      if (jumped) movedAt = now
      val fix = provider.routineFix(Movement(stillSinceMillis = movedAt.takeUnless { moving || jumped }, inTransitMillis = now.takeIf { here.driving }, movedMillis = movedAt))
      if (moving) movedAt = now + 5_000
      val signed = fix?.takeIf { it.isHereAt(now) }
      repository.record(listOf(PressureSample(
        now, pressure, SampleSource.PERIODIC, altitudeMeters = fix?.altitudeMeters, latitude = signed?.latitude, longitude = signed?.longitude,
        activity = if (here.driving) ActivityKind.IN_VEHICLE else if (here.walking) ActivityKind.WALKING else ActivityKind.STILL, activityConfidence = 85,
        verticalAccuracyMeters = fix?.verticalAccuracyMeters, horizontalAccuracyMeters = signed?.errorAt(now),
      )))
      val last = forecast
      if (online && signed != null && (last == null || now - last.fetchedAtMillis >= hour || abs(last.latitude - signed.latitude) * 111.195 > 3)) {
        forecast = forecastOf(signed.latitude, here.ground)
      }
      pass / 4.0 to nowcast.evaluate(forecast, now)
    }
  }

  private fun forecastOf(latitude: Double, elevation: Double, placeKey: String = WeatherSnapshot.GPS_KEY, hPa: Double = 1_015.0): WeatherSnapshot {
    val bundle = ForecastBundle(
      "open-meteo", now, latitude, 11.2, (-24..48).map { HourlyPoint((now / hour + it) * hour, pressureMslHpa = hPa) }, elevationMeters = elevation,
    )
    return WeatherSnapshot(placeKey, latitude, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), bundle)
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

  /** Una mattina sola va storta, e il viaggio non lo vede nessuno. Poi tutto funziona: la quota di casa non resta scritta sull'ufficio. */
  @Test fun unaMattinaStortaNonAvvelenaLUfficio() = runBlocking {
    for (label in listOf("la rete tace proprio all'arrivo", "l'app a riposo per un'ora e mezza")) for (office in listOf(hillside, Spot(43.818, 20.0))) {
      forget()
      measuredAt(home)
      if (label.startsWith("la rete")) silent = { it in 9.2..9.4 } else asleep = { it in 8.75..10.25 }
      for ((hour, snapshot) in live(24) { if (it in 9.2..18.2) office else home }) assertNotEquals("$label, ore $hour", AlertLevel.ALLERTA, snapshot.verdict?.level)
      silent = { false }
      asleep = { false }
      val start = now
      for ((hour, snapshot) in live(48, commuter(home, office))) {
        val cleaning = snapshot.cleaning!!
        val altitude = if ((cleaning.cleaned.last().timestampMillis - start) / 3_600_000.0 % 24 in 9.0..18.0) office.altitude else home.altitude
        if (cleaning.altitudeSource == AltitudeSource.MEASURED) assertEquals("$label: detta misurata, ore $hour", altitude, cleaning.reductionAltitudeMeters, 15.0)
        cleaning.calibrationPoint?.let { assertEquals("$label: si tara, ore $hour", 1_013.0, it.seaLevelPressureHpa, 0.5) }
      }
      assertEquals("$label: la memoria", setOf(100.0, null), baseline.current().grounds.map { it.altitudeMeters }.toSet())
      assertEquals(100.0, baseline.current().referenceAltitudeMeters!!, 1.0)
      assertEquals("$label: casa e' ancora casa", 43.8, baseline.current().referencePlace!!.first, 0.002)
    }
  }

  /** La quota di casa copiata su dieci letture dell'ufficio, comunque ci sia arrivata: non e' una misura, e non insegna niente. */
  @Test fun unaQuotaCopiataNonEntraNellaMemoria() = runBlocking {
    baseline.observeAltitude(100.0, 43.8 to 11.2)
    lastFix.record(LastFix(43.818, 11.2, now, accuracyMeters = 30.0))
    repository.record((0..40).map { sample(180.0, 43.818, written = 100.0, atMillis = now - it * hour / 4).copy(verticalAccuracyMeters = null, horizontalAccuracyMeters = 30.0) })
    nowcast.evaluate(forecastOf(43.818, 135.0), now)
    assertEquals(listOf(null), baseline.current().grounds.map { it.altitudeMeters })
    assertEquals(43.8 to 11.2, baseline.current().referencePlace)
    // Due misure del GPS, li', bastano: anche se in memoria ce n'era una sbagliata.
    baseline.observeGround(GroundPoint(43.818, 11.2, 135.0, 30.0, 100.0, now), now)
    now += hour / 4
    repository.record(listOf(sample(179.0, 43.818, atMillis = now - 60_000L), sample(181.0, 43.818)))
    nowcast.evaluate(forecastOf(43.818, 135.0), now)
    assertEquals(listOf(180.0), baseline.current().grounds.map { it.altitudeMeters })
    assertEquals(180.0 to (43.818 to 11.2), baseline.current().referenceAltitudeMeters to baseline.current().referencePlace)
  }

  /** Una sera il GPS, in casa, sbaglia di quarantacinque metri, e le letture lo ripetono per un'ora: casa resta la mediana delle volte. */
  @Test fun unaMisuraStortaNonSpostaCasa() = runBlocking {
    for (wrong in listOf(145.0, 130.0, 55.0)) {
      forget()
      now += 40 * day
      baseline.observeAltitude(100.0, 43.8 to 11.2)
      baseline.observeGround(GroundPoint(43.8, 11.2, 55.0, 30.0, 100.0, now), now)
      lastFix.record(LastFix(43.8, 11.2, now, accuracyMeters = 30.0))
      fun measure(altitude: Double, latitude: Double, atMillis: Long, error: Double = 20.0) = sample(altitude, latitude, atMillis = atMillis).copy(horizontalAccuracyMeters = error)
      repository.record(listOf(98.0, 101.0, 100.0, 99.0, 102.0).mapIndexed { i, altitude -> measure(altitude, 43.8, now - (i + 2) * day) })
      // Il vicino, duecentocinquanta metri piu' in la' e trenta piu' su; e una posizione di sole celle, chissa' dove.
      repository.record((1..20).flatMap { listOf(measure(130.0, 43.80225, now - 2 * day - it * hour), measure(130.0, 43.8, now - 2 * day - it * hour, error = 900.0)) })
      repository.record((5..40).map { sample(100.0, 43.8, atMillis = now - it * hour / 4).copy(verticalAccuracyMeters = null, horizontalAccuracyMeters = 20.0) })
      repository.record((0 until 150).map { measure(100.0, 43.8, now - it / 30 * hour / 4 - it % 30 * 1_000L).copy(altitudeMeters = wrong) })
      nowcast.evaluate(forecastOf(43.8, 55.0), now)
      assertEquals("storta di ${wrong - 100}", 100.0, baseline.current().referenceAltitudeMeters!!, 1.0)
      assertEquals("storta di ${wrong - 100}", 100.0, baseline.current().altitudeAt(43.8, 11.2)!!, 1.5)
      // Un mese dopo quelle buone sono scadute, e in archivio resta solo lei: casa non cambia lo stesso.
      repository.clear()
      now += 6 * hour
      repository.record((0..40).map { measure(100.0, 43.8, now - it * hour / 4).copy(altitudeMeters = wrong) })
      nowcast.evaluate(forecastOf(43.8, 55.0), now)
      assertEquals("rimasta sola, ${wrong - 100}", 100.0, baseline.current().referenceAltitudeMeters!!, 1.0)
      assertEquals("rimasta sola, ${wrong - 100}", 100.0, baseline.current().altitudeAt(43.8, 11.2)!!, 1.5)
    }
  }

  /** L'ultima lettura per strada, sessanta metri sopra casa, con una posizione cosi' cosi': da li' in poi si e' a casa. */
  @Test fun tornandoInSalitaCasaRestaCasa() = runBlocking {
    measuredAt(home)
    val road = Spot(43.8063, 160.0, walking = true, error = 350.0)
    for ((hour, snapshot) in live(28) { if (it in 9.0..9.2) road.copy(altitude = 110.0) else if (it in 9.2..18.0) Spot(43.818, 100.0) else if (it in 18.0..18.2) road else home }) {
      assertNotEquals("ore $hour", AlertLevel.ALLERTA, snapshot.verdict?.level)
      if (hour < 18.5) continue
      assertEquals("a casa, ore $hour", AltitudeSource.MEASURED, snapshot.cleaning!!.altitudeSource)
      assertEquals("a casa, ore $hour", 1_013.0, snapshot.cleaning!!.latest!!.levelHpa, 1.6)
    }
  }

  /** In ufficio la prima ora ha una posizione di sole celle, che potrebbe essere casa: poi il Wi-Fi dice dov'e'. */
  @Test fun unaPosizioneDiSoleCelleNonFaDellUfficioCasa() = runBlocking {
    measuredAt(home)
    val office = Spot(43.8135, 40.0, error = 30.0)
    val day: (Double) -> Spot = {
      when (it % 24) {
        in 9.0..9.2 -> Spot(43.806, 70.0, walking = true)
        in 9.2..10.2 -> office.copy(walking = true, error = 1_600.0)
        in 10.2..18.0 -> office
        else -> home
      }
    }
    for ((hour, snapshot) in live(47, day)) {
      val cleaning = snapshot.cleaning!!
      assertNotEquals("ore $hour", AlertLevel.ALLERTA, snapshot.verdict?.level)
      if (hour < 24 || hour % 24 in 9.0..10.25 || hour % 24 in 18.0..18.5) continue
      if (cleaning.altitudeSource == AltitudeSource.MEASURED) assertEquals("detta misurata, ore $hour", day(hour).altitude, cleaning.reductionAltitudeMeters, 15.0)
      assertEquals("ore $hour", 1_013.0, cleaning.latest!!.levelHpa, 2.0)
    }
  }

  /** Trenta metri fra casa e ufficio, e una rete che la quota la da' da sola: la quota di casa non diventa la media dei due. */
  @Test fun casaEUfficioATrentaMetriRestanoDuePosti() = runBlocking {
    measuredAt(home)
    val days = commuter(home, Spot(43.818, 130.0))
    networkAltitude = true
    live(24 * 5, days)
    networkAltitude = false
    for ((hour, snapshot) in live(48, days)) snapshot.cleaning!!.calibrationPoint?.let { assertEquals("si tara, ore $hour", 1_013.0, it.seaLevelPressureHpa, 0.8) }
    assertEquals(100.0, baseline.current().altitudeAt(43.8, 11.2)!!, 1.0)
    assertEquals(130.0, baseline.current().altitudeAt(43.818, 11.2)!!, 1.0)
  }

  /** L'ufficio a mezzo chilometro, a piedi, e il giro del meteo che ogni mattina cade a meta' strada: fra i due la quota non passa. */
  @Test fun aMezzoChilometroLaQuotaDiCasaNonArrivaInUfficio() = runBlocking {
    measuredAt(home)
    val start = now
    val day: (Double) -> Spot = {
      when (it % 24) {
        in 9.0..9.2, in 18.0..18.2 -> Spot(43.80225, 125.0, walking = true, error = 12.0)
        in 9.2..18.0 -> Spot(43.8045, 150.0, error = 40.0, indoor = true)
        else -> home.copy(error = 45.0)
      }
    }
    for ((hour, snapshot) in live(24 * 4, day)) {
      val cleaning = snapshot.cleaning!!
      val spot = day((cleaning.cleaned.last().timestampMillis - start) / 3_600_000.0)
      if (cleaning.altitudeSource == AltitudeSource.MEASURED && !spot.walking) assertEquals("detta misurata, ore $hour", spot.altitude, cleaning.reductionAltitudeMeters, 15.0)
      cleaning.calibrationPoint?.let { assertEquals("si tara, ore $hour", 1_013.0, it.seaLevelPressureHpa, 0.8) }
      assertNotEquals("ore $hour", AlertLevel.ALLERTA, snapshot.verdict?.level)
    }
    assertNull(baseline.current().altitudeAt(43.8045, 11.2))
    assertEquals(100.0, baseline.current().altitudeAt(43.8, 11.2)!!, 1.0)
  }

  /** A millequattrocento metri il motore al terreno non crede: la quota si misura, e una volta sola. */
  @Test fun inMontagnaLaQuotaSiMisura() = runBlocking {
    measuredAt(home)
    live(6) { home }
    assertEquals(0, gps)
    now += 2 * hour
    val days = live(48) { Spot(44.2, 1_400.0) }
    assertEquals(AltitudeSource.MEASURED, days.at(2.0).cleaning!!.altitudeSource)
    assertEquals(1_400.0, days.last().second.cleaning!!.calibrationPoint!!.reductionAltitudeMeters, 1.0)
    assertEquals(1, gps)
  }

  /** Un giorno senza quote, come lo lascia la 2.1.3: un pezzo uguale per posto, dal piu' recente. Null: non si sa dov'era. */
  private fun yesterday(vararg spots: Spot?) = spots.flatMapIndexed { part, spot ->
    (0 until 96 / spots.size).map {
      sample((spot ?: home).altitude, (spot ?: home).latitude, written = null, atMillis = now - (part * 96 / spots.size + it + 1) * hour / 4)
        .let { sample -> if (spot == null) sample.copy(latitude = null, longitude = null) else sample }
    }
  }

  /** Dalla 2.1.3: la quota della taratura non dice dov'e' stata presa. E' di dove il telefono sta di solito, non di dov'e' adesso. */
  @Test fun laQuotaDellaTaraturaTrovaIlSuoPosto() = runBlocking {
    baseline.observeAltitude(100.0, null)
    // Aggiornata in ufficio, dopo una notte a casa. La previsione arriva dopo qualche ora, e fino ad allora non si sa.
    repository.record(yesterday(hillside, home, home))
    nowcast.evaluate(null, now)
    assertNull("senza previsione", baseline.current().referencePlace)
    now += 2 * hour
    nowcast.evaluate(forecastOf(43.818, 135.0), now)
    assertEquals(100.0 to (43.8 to 11.2), baseline.current().referenceAltitudeMeters to baseline.current().referencePlace)
    for ((hour, snapshot) in live(8) { home.copy(indoor = true) }) if (hour >= 1) {
      assertEquals("a casa, ore $hour", AltitudeSource.MEASURED, snapshot.cleaning!!.altitudeSource)
      assertNull("il posto e' un'ipotesi: non insegna", snapshot.cleaning!!.calibrationPoint)
    }
    // La prima misura del GPS, in casa, sbaglia di quarantacinque metri: da sola non scavalca la quota di casa, nemmeno in memoria.
    repository.record(listOf(sample(100.0, 43.8).copy(altitudeMeters = 145.0)))
    repository.record((1..12).map { sample(100.0, 43.8, written = 145.0, atMillis = now - it * 60_000L).copy(verticalAccuracyMeters = null) })
    nowcast.evaluate(forecastOf(43.8, 55.0), now)
    assertEquals(100.0 to 100.0, baseline.current().referenceAltitudeMeters to baseline.current().altitudeAt(43.8, 11.2))
  }

  /** E' di quel posto solo se li' torna con la previsione; se no resta da trovare, e si riprova. */
  @Test fun laQuotaDellaTaraturaNonVaAUnAltroPosto() = runBlocking {
    val mountain = Spot(44.2, 1_400.0)
    val upstairs = Spot(43.818, 120.0)
    suspend fun placeAfter(samples: List<PressureSample>, here: WeatherSnapshot): Pair<Double, Double>? {
      forget()
      baseline.observeAltitude(100.0, null)
      repository.record(samples)
      nowcast.evaluate(here, now)
      return baseline.current().referencePlace
    }
    assertNull("in vacanza", placeAfter(yesterday(mountain), forecastOf(44.2, 1_355.0)))
    assertNull("un turno di sedici ore", placeAfter(yesterday(hillside, hillside, home), forecastOf(43.818, 135.0)))
    assertNull("per mezza giornata non si sa dov'era", placeAfter(yesterday(home, null, null), forecastOf(43.8, 55.0)))
    assertNull("meta' e meta'", placeAfter(yesterday(home, upstairs), forecastOf(43.8, 55.0)))
    // Le letture non sono tempo: due ore di sorveglianza, una al minuto, non battono venti ore a casa.
    val watching = (1..120).map { sample(120.0, 43.818, written = null, atMillis = now - it * 60_000L) }
    assertEquals(43.8 to 11.2, placeAfter(watching + yesterday(home).drop(8), forecastOf(43.818, 75.0)))
    // A casa, ma quel giorno la previsione sbaglia di sei hPa: si aspetta. Il giorno dopo sbaglia di uno.
    assertNull(placeAfter(yesterday(home), forecastOf(43.8, 55.0, hPa = 1_019.0)))
    now += day
    repository.record(yesterday(home))
    nowcast.evaluate(forecastOf(43.8, 55.0, hPa = 1_014.0), now)
    assertEquals(43.8 to 11.2, baseline.current().referencePlace)
    // Una previsione di ieri non dice che tempo fa oggi.
    assertNull(placeAfter(emptyList(), forecastOf(43.8, 55.0)))
    now += day
    repository.record(yesterday(home))
    nowcast.evaluate(null, now + 2 * hour)
    assertNull("offline da ieri", baseline.current().referencePlace)
    // Tarata in ufficio, ottanta metri sopra casa, col GPS che a casa tace: quella quota non e' di casa.
    forget()
    CalibrationStore(app).save(CalibrationRecord(0.0, 0.9, now, 600, 1_013.0, 1_013.0, altitudeMeters = 180.0))
    repository.record(yesterday(home))
    nowcast.evaluate(forecastOf(43.8, 55.0), now)
    assertNull("tarata altrove", baseline.current().referencePlace)
    // Un sensore che legge otto hPa in piu', e la taratura lo sa: casa si trova lo stesso.
    forget()
    CalibrationStore(app).save(CalibrationRecord(8.0, 0.9, now, 600, 1_013.0, 1_013.0, altitudeMeters = 100.0))
    repository.record(yesterday(home).map { it.copy(pressureHpa = it.pressureHpa + 8.0) })
    nowcast.evaluate(forecastOf(43.8, 55.0), now)
    assertEquals("sensore che sbaglia", 43.8 to 11.2, baseline.current().referencePlace)
  }

  /** Aggiorna in vacanza, dove il GPS tace, e il giorno dopo torna a casa: in montagna nessun allarme, e casa si ritrova. */
  @Test fun chiAggiornaInVacanzaRitrovaCasa() = runBlocking {
    val mountain = Spot(44.2, 1_400.0, indoor = true)
    baseline.observeAltitude(100.0, null)
    repository.record(yesterday(mountain))
    val days = live(54) { if (it < 24) mountain else home.copy(indoor = true) }
    for ((hour, snapshot) in days) {
      assertNotEquals("ore $hour", AlertLevel.ALLERTA, snapshot.verdict?.level)
      val cleaning = snapshot.cleaning!!
      if (cleaning.altitudeSource == AltitudeSource.MEASURED) assertEquals("detta misurata, ore $hour", 1_013.0, cleaning.latest!!.levelHpa, 3.0)
    }
    assertEquals(43.8, baseline.current().referencePlace!!.first, 0.005)
    assertEquals(AltitudeSource.MEASURED, days.last().second.cleaning!!.altitudeSource)
  }

  /** La previsione di una localita' salvata non e' quella di qui: ne' il terreno, ne' la pressione. */
  @Test fun laPrevisioneDiUnaLocalitaSalvataNonEQuellaDiQui() = runBlocking {
    measuredAt(home)
    nowcast.evaluate(forecastOf(45.46, 122.0, WeatherSnapshot.keyFor(7)), now)
    assertEquals(emptyList<GroundPoint>(), baseline.current().grounds)
    assertNull(baseline.current().forecast.at(now))
    nowcast.evaluate(forecastOf(43.8, 55.0), now)
    assertEquals(listOf(55.0), baseline.current().grounds.map { it.elevationMeters })
    assertNotNull(baseline.current().forecast.at(now))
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
      if (pass < 12) sample(listOf(64.0, 63.0, 65.0)[pass % 3], 43.8, atMillis = now - pass * hour / 4) else sample(900.0, 44.2, atMillis = now - pass * hour / 4 - hour)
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
