package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.data.BarometerBaseline
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.sensor.ActivityRecognizer
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.sensor.MotionFeatures
import dev.pampa.fluidweather.core.sensor.Movement
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SurveillanceController
import dev.pampa.fluidweather.core.sensor.movement
import dev.pampa.fluidweather.core.cycle.resolveStoredGps
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.features.FeatureExtractorV3
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

/** Quante volte al giorno l'app chiede dov'e' il telefono quando nessuno la sta guardando, contate sul codice vero. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocationCostTest {
  private val app: Application = ApplicationProvider.getApplicationContext()
  private val lastFix = LastFixStore(app)
  private val activity = LatestActivityStore(app)
  private val minute = 60_000L
  private var now = 1_781_517_600_000L

  private val moving = Movement()

  /** Le domande fatte ad Android, provider per provider. */
  private val asked = mutableListOf<String>()
  private var networkAnswers = true
  /** La quota di qui la si sa gia': queste prove contano la posizione, quelle della quota sono piu' sotto. */
  private val provider = LocationProvider(app, lastFix, clock = { now }, altitudeNear = { _, _, _ -> 60.0 }, request = { name ->
    asked += name
    if (name == LocationManager.NETWORK_PROVIDER && networkAnswers) LocationSnapshot(43.8, 11.2, null, fixedAtMillis = now) else null
  })

  @Before fun setUp() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    runBlocking { forget() }
  }

  private fun motion(steps: Int = 0, shake: Double? = 0.0) = MotionFeatures(steps, 4.0, hasStepSensor = true, accelStdDev = shake, speedMetersPerSecond = null)

  private suspend fun forget() {
    lastFix.clear()
    activity.clear()
    asked.clear()
  }

  /**
   * Un giorno di passate ogni [everyMinutes]: ognuna chiede la posizione due volte, il campione e poi il ciclo del meteo,
   * come fanno `SamplingEngine` e `BackgroundCycle`. [still] dice se in quel minuto il telefono e' fermo.
   */
  private fun day(everyMinutes: Int, still: (minuteOfDay: Int) -> Boolean): Int = runBlocking {
    forget()
    val start = now
    for (passed in 0 until 24 * 60 step everyMinutes) {
      now = start + passed * minute
      val fermo = still(passed)
      activity.store(LatestActivity(if (fermo) ActivityKind.STILL else ActivityKind.UNKNOWN, if (fermo) 85 else 0, now))
      repeat(2) {
        provider.routineFix(activity.movement(now))
        now += 20_000L
      }
    }
    asked.size
  }

  /** Prima erano due a passata: 192 al giorno ogni quarto d'ora, 2.880 in sorveglianza. */
  @Test fun leDomandeDiUnaGiornata() {
    assertEquals("ogni quarto d'ora, sempre fermo", 24, day(15) { true })
    assertEquals("ogni quarto d'ora, sempre in giro", 96, day(15) { false })
    // Otto ore in movimento sparse nella giornata, sedici sul tavolo.
    val mixed = day(15) { it / 60 % 3 != 0 }
    assertTrue("giornata mista: $mixed", mixed in 40..75)
    assertEquals("sorveglianza da fermo", 24, day(1) { true })
    val moving = day(1) { false }
    assertTrue("sorveglianza in movimento: $moving", moving in 200..288)
    assertEquals("col telefono raggiunto dalla rete il GPS non serve mai", setOf(LocationManager.NETWORK_PROVIDER), asked.toSet())
  }

  @Test fun seLaReteTaceIlGpsSiAccendeAlMassimoUnaVoltaLOra() {
    networkAnswers = false
    day(1) { false }
    val gps = asked.count { it == LocationManager.GPS_PROVIDER }
    assertTrue("GPS: $gps", gps in 1..24)
    assertTrue("rete: ${asked.size - gps}", asked.size - gps <= 288)
  }

  /**
   * Un viaggio di [minutes] minuti dove la rete non da' la posizione. Come nell'app: la passata chiede, poi segna il
   * movimento con la velocita' del fix, poi il ciclo guarda dov'e'.
   */
  private fun tripWithoutNetwork(minutes: Int, everyMinutes: Int): List<Boolean> = runBlocking {
    networkAnswers = false
    var km = 0.0
    val car = LocationProvider(app, lastFix, clock = { now }, request = { name ->
      asked += name
      if (name == LocationManager.GPS_PROVIDER) LocationSnapshot(43.8 + km / 111, 11.2, 100.0, now, speedMetersPerSecond = 25.0) else null
    })
    val recognizer = ActivityRecognizer(app, activity, clock = { now })
    (0 until minutes step everyMinutes).map {
      val fix = car.routineFix(activity.movement(now))
      now += 1_000L
      recognizer.record(motion(shake = 0.5), fix?.speedMetersPerSecond)
      now += 30_000L
      val here = resolveStoredGps(now, true, lastFix.current(), activity.lastInTransitMillis()) != null
      now += everyMinutes * minute - 31_000L
      km += everyMinutes * 1.5
      here
    }
  }

  @Test fun inViaggioSenzaReteGliAvvisiRestanoConChiViaggia() {
    assertTrue("due ore, un giro ogni quarto d'ora", tripWithoutNetwork(120, 15).all { it })
    assertEquals(8, asked.count { it == LocationManager.GPS_PROVIDER })
    runBlocking { forget() }
    assertTrue("e in modalita' massima", tripWithoutNetwork(120, 5).all { it })
  }

  @Test fun ancheChiViaggiaTuttoIlGiornoStaNelTettoDelGps() {
    tripWithoutNetwork(24 * 60, 5)
    val gps = asked.count { it == LocationManager.GPS_PROVIDER }
    assertTrue("GPS: $gps", gps in 20..24)
  }

  /** Senza permesso dell'attivita' o coi sensori muti (Android 9 li spegne ad app in sfondo) parlano le posizioni. */
  @Test fun coiSensoriMutiIlTelefonoFermoSiRiconosceDallePosizioni() = runBlocking {
    val recognizer = ActivityRecognizer(app, activity, clock = { now })
    val start = now
    repeat(96) {
      now = start + it * 15 * minute
      assertNull("muti non vuol dire mossi", recognizer.record(motion(shake = null), null))
      provider.routineFix(activity.movement(now))
    }
    assertNull(activity.lastMovedMillis())
    assertTrue("domande in un giorno: ${asked.size}", asked.size in 24..52)
    // La velocita' del fix invece dice di essere in viaggio anche senza sensori.
    recognizer.record(motion(shake = null), 25.0)
    assertEquals(now, activity.lastInTransitMillis())
  }

  /** Mosso e' anche chi cammina: due passi in un altro quartiere e poi fermo non e' piu' dov'era. */
  @Test fun chiCamminaEPoiSiFermaRichiedeLaPosizione() = runBlocking {
    val recognizer = ActivityRecognizer(app, activity, clock = { now })
    provider.routineFix(moving)
    now += 10 * minute
    recognizer.record(motion(steps = 7), null)
    now += 10 * minute
    recognizer.record(motion(), null)
    assertEquals(ActivityKind.STILL, activity.current()!!.kind)
    asked.clear()
    assertEquals(now, provider.routineFix(activity.movement(now))?.fixedAtMillis)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
    now += 30 * minute
    recognizer.record(motion(), null)
    provider.routineFix(activity.movement(now))
    assertEquals("fermo da allora", 1, asked.size)
  }

  /** In auto un'altra app ha appena chiesto la rete: la posizione e' gratis, e deve sapere di essere in viaggio. */
  @Test fun laPosizioneDiUnAltraAppPortaLaVelocita() = runBlocking {
    now = System.currentTimeMillis()
    lastFix.record(LastFix(43.8, 11.2, now - 15 * minute))
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, android.location.Location(LocationManager.NETWORK_PROVIDER).apply {
      latitude = 43.98; longitude = 11.2; time = now - 2 * minute; accuracy = 30f
      elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
    })
    val fix = provider.routineFix(moving)!!
    assertEquals(43.98, fix.latitude, 1e-6)
    assertTrue("$asked", asked.isEmpty())
    assertEquals("venti chilometri in tredici minuti", 25.7, fix.speedMetersPerSecond!!, 1.0)
  }

  // --- la quota ---

  private val altitudes = mutableListOf<Pair<Double, Double>>()
  /** I posti di cui la previsione ha gia' dato il terreno. */
  private val grounds = mutableListOf<Double>()
  private var gpsAnswers = true
  private val measuring = LocationProvider(
    app, lastFix, clock = { now },
    altitudeNear = { latitude, _, _ -> altitudes.firstOrNull { kotlin.math.abs(it.first - latitude) < 0.003 }?.second },
    groundNear = { latitude, _ -> grounds.any { kotlin.math.abs(it - latitude) < 0.003 } },
    request = { name ->
      asked += name
      when {
        name == LocationManager.NETWORK_PROVIDER -> LocationSnapshot(spot, 11.2, null, now)
        gpsAnswers -> LocationSnapshot(spot, 11.2, 900.0, now, verticalAccuracyMeters = 8.0)
        else -> null
      }
    },
  )
  private var spot = 43.8

  /** La rete non promette la quota: basta il terreno, che arriva con la previsione. Il GPS solo se non arriva. */
  @Test fun inUnPostoNuovoSenzaTerrenoLaQuotaSiChiedeAlGpsUnaVoltaSola() = runBlocking {
    altitudes += 43.8 to 60.0
    assertEquals("a casa si sa gia'", 60.0, measuring.routineFix(moving)!!.altitudeMeters!!, 0.0)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
    // In montagna: la previsione di lassu' e' appena stata chiesta.
    spot = 44.1
    now += 90 * minute
    asked.clear()
    assertNull(measuring.routineFix(moving)!!.altitudeMeters)
    grounds += 44.1
    repeat(8) {
      now += 15 * minute
      assertNull(measuring.routineFix(moving)!!.altitudeMeters)
    }
    assertEquals("col terreno il GPS non si accende", setOf(LocationManager.NETWORK_PROVIDER), asked.toSet())
    // Senza rete la previsione non arriva, e neanche il terreno.
    grounds.clear()
    asked.clear()
    now += 15 * minute
    val arrived = measuring.routineFix(moving)!!
    assertEquals(900.0, arrived.altitudeMeters!!, 0.0)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER), asked)
    // Fermo, a processo nuovo: la quota si ritrova dai campioni senza chiedere niente.
    altitudes += 44.1 to 900.0
    now += 30 * minute
    val again = LocationProvider(app, lastFix, clock = { now }, altitudeNear = { _, _, _ -> 900.0 }, request = { asked += it; null })
    assertEquals(900.0, again.routineFix(Movement(stillSinceMillis = arrived.fixedAtMillis))!!.altitudeMeters!!, 0.0)
    assertEquals(2, asked.size)
  }

  @Test fun seIlGpsNonRispondeLaQuotaRestaIgnotaESiRiprovaPiano() = runBlocking {
    gpsAnswers = false
    val start = now
    repeat(24 * 4) {
      now = start + it * 15 * minute
      assertNull(measuring.routineFix(Movement(stillSinceMillis = start))!!.altitudeMeters)
    }
    val gps = asked.count { it == LocationManager.GPS_PROVIDER }
    assertTrue("fermi al chiuso: $gps", gps in 6..9)
    // Senza barometro non serve a nessuno.
    forget()
    LocationProvider(app, lastFix, clock = { now }, request = { asked += it; LocationSnapshot(spot, 11.2, null, now) }).routineFix(moving)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
    // In viaggio non serve: quei campioni si scartano.
    forget()
    lastFix.record(LastFix(spot, 11.2, now))
    spot += 0.2
    now += 15 * minute
    assertTrue(measuring.routineFix(moving)!!.speedMetersPerSecond!! > 20.0)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }

  /** Chi gira tutto il giorno, un posto nuovo ogni ora e mezza: quante volte si accende il GPS per la quota. */
  @Test fun ogniPostoNuovoColTerrenoNonAccendeIlGps() = runBlocking {
    suspend fun round(terrain: Boolean): Int {
      forget()
      val start = now
      for (pass in 0 until 24 * 4) {
        now = start + pass * 15 * minute
        spot = 43.8 + pass / 6 * 0.1
        measuring.routineFix(moving)
        if (terrain) grounds += spot
      }
      grounds.clear()
      return asked.count { it == LocationManager.GPS_PROVIDER }
    }
    assertEquals("con la rete", 0, round(terrain = true))
    assertEquals("senza", 16, round(terrain = false))
  }

  /** Con le sole celle il terreno non basta: a telefono fermo la quota si misura una volta, e si tiene finche' non si muove. */
  @Test fun fermoConLeSoleCelleIlGpsMisuraUnaVolta() = runBlocking {
    val cells = LocationProvider(app, lastFix, clock = { now }, altitudeNear = { _, _, _ -> null }, request = { name ->
      asked += name
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.81, 11.2, null, now, accuracyMeters = 1_500.0)
      else LocationSnapshot(43.8, 11.2, 60.0, now, verticalAccuracyMeters = 8.0, accuracyMeters = 10.0)
    })
    val start = now
    val altitudes = (0 until 24 * 4).map {
      now = start + it * 15 * minute
      cells.routineFix(Movement(stillSinceMillis = start))!!.altitudeMeters
    }
    assertEquals(1, asked.count { it == LocationManager.GPS_PROVIDER })
    assertEquals("dalla misura in poi", listOf(null, 60.0), altitudes.distinct())
    // Due passi e di nuovo fermo: con le sole celle puo' essere un altro posto, la quota di prima non basta.
    asked.clear()
    now += 90 * minute
    cells.routineFix(Movement(stillSinceMillis = now - 10 * minute))
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER), asked)
  }

  /** Un GPS spento da ore ci mette venti secondi. */
  @Test fun ilGpsHaIlTempoDiPartire() = runTest {
    val cold = LocationProvider(app, clock = { now }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) null else LocationSnapshot(43.8, 11.2, 60.0, now).also { delay(20_000L) }
    })
    assertEquals(60.0, cold.routineFix(moving)!!.altitudeMeters!!, 0.0)
  }

  /** Con le sole celle la quota si copiava al paese accanto, e da li' al prossimo: lassu' sono novecento metri. */
  @Test fun laQuotaNonSiCopiaDiPaeseInPaese() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    fun sample(altitude: Double?, latitude: Double, error: Double? = null) = PressureSample(
      now, 1_005.8, SampleSource.PERIODIC, altitudeMeters = altitude, latitude = latitude, longitude = 11.2, activity = ActivityKind.STILL,
      activityConfidence = 85, verticalAccuracyMeters = error,
    )
    repository.record(listOf(sample(60.0, 43.8, error = 8.0)))
    suspend fun climb(positionError: Double, step: Double) = (1..4).map {
      spot = 43.8 + it * step
      now += 90 * minute
      LocationProvider(app, lastFix, clock = { now }, altitudeNear = repository::altitudeNear, request = { name ->
        if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(spot, 11.2, null, now, accuracyMeters = positionError) else null
      }).routineFix(moving)!!.altitudeMeters.also { altitude -> repository.record(listOf(sample(altitude, spot))) }
    }
    assertEquals("sole celle", listOf(null, null, null, null), climb(positionError = 1_500.0, step = 0.0126))
    assertNull("una cella vicino a casa non e' casa", climb(positionError = 1_500.0, step = 0.0018).first())
    assertEquals("a passi di duecento metri vale solo il primo", listOf(60.0, null, null, null), climb(positionError = 20.0, step = 0.0018))
  }

  /** La memoria della quota sono i campioni gia' in archivio: niente dati di posizione in piu'. */
  @Test fun laQuotaSiRitrovaDaiCampioniPresiLi() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    fun sample(altitude: Double?, latitude: Double = 43.8, error: Double? = 8.0, kind: ActivityKind = ActivityKind.STILL) = PressureSample(
      now, 1_013.0, SampleSource.PERIODIC, altitudeMeters = altitude, latitude = latitude, longitude = 11.2, activity = kind, activityConfidence = 85,
      verticalAccuracyMeters = error,
    )
    val known = BarometerBaseline(grounds = listOf(GroundPoint(43.8, 11.2, 0.0, 30.0, 45.0)))
    assertNull(repository.altitudeNear(43.8, 11.2, 300.0))
    assertEquals("quella tenuta da parte", 45.0, repository.altitudeNear(43.8, 11.2, 300.0, known = known)!!, 0.0)
    repository.record(listOf(sample(58.0), sample(60.0), sample(63.0), sample(null), sample(250.0, error = 40.0), sample(400.0, kind = ActivityKind.IN_VEHICLE)))
    assertEquals(60.0, repository.altitudeNear(43.801, 11.2, 300.0)!!, 3.0)
    assertEquals("si e' cambiato piano: valgono le misure di adesso", 60.0, repository.altitudeNear(43.8, 11.2, 300.0, known = known)!!, 3.0)
    assertNull("a un chilometro e' un altro posto", repository.altitudeNear(43.809, 11.2, 300.0))
    // Una misura sola: di un posto nuovo vale, dove una quota la si sa gia' no, e accanto si aspetta la seconda.
    repository.record(listOf(sample(150.0, latitude = 43.82)))
    assertEquals(150.0, repository.altitudeNear(43.82, 11.2, 300.0, known = known)!!, 0.0)
    assertEquals(45.0, repository.altitudeNear(43.82, 11.2, 300.0, known = known.copy(referenceAltitudeMeters = 45.0, referencePlace = 43.8191 to 11.2))!!, 0.0)
    assertNull(repository.altitudeNear(43.82, 11.2, 300.0, known = known.copy(referenceAltitudeMeters = 45.0, referencePlace = 43.8178 to 11.2)))
    // In un paese in salita le quote non vanno d'accordo: meglio non sapere.
    repository.record(List(4) { sample(180.0, latitude = 43.801) })
    assertNull(repository.altitudeNear(43.8, 11.2, 300.0))
  }

  /** Le preferenze sopravvivono da una classe all'altra: la taratura di un'altra prova sposterebbe la pressione di casa. */
  private suspend fun nowcast(repository: PressureRepository): NowcastUseCase {
    val baseline = BarometerBaselineStore(app)
    baseline.clear()
    baseline.observeAltitude(60.0, 43.8 to 11.2)
    baseline.saveNormal(1_013.0, now)
    CalibrationStore(app).clear()
    return NowcastUseCase(
      repository, CleaningPipeline(), CalibrationStore(app), LearningRepository(db.learningDao()), LearningStore(app),
      NowcastHistoryStore(db.nowcastHistoryDao()), baseline, lastFix = lastFix::current,
    )
  }

  /** In treno in pianura mentre la pressione crolla: il terreno delle due previsioni basta, nel verdetto e nel grafico. */
  @Test fun ilTerrenoDellePrevisioniArrivaAlMotore() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    val nowcast = nowcast(repository)
    val baseline = BarometerBaselineStore(app)
    baseline.clear()
    repository.clear()
    fun samples(range: IntRange, latitude: Double, altitude: Double?) = range.map {
      PressureSample(
        now - (72 - it) * 15 * minute, 1_005.8 - 0.5 * (it - 60).coerceAtLeast(0), SampleSource.PERIODIC, altitudeMeters = altitude, latitude = latitude,
        longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85, verticalAccuracyMeters = altitude?.let { 8.0 },
      )
    }
    suspend fun arrive(latitude: Double, elevation: Double): NowcastSnapshot {
      lastFix.clear()
      lastFix.record(LastFix(latitude, 11.2, now, accuracyMeters = 30.0))
      val forecast = ForecastBundle("open-meteo", now, latitude, 11.2, emptyList(), elevationMeters = elevation)
      return nowcast.evaluate(WeatherSnapshot(WeatherSnapshot.GPS_KEY, latitude, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), forecast), now)
    }
    repository.record(samples(0..63, 43.8, 60.0))
    arrive(43.8, 15.0)
    assertEquals("la quota di casa sa dov'e' casa", 43.8 to 11.2, baseline.current().referencePlace)
    repository.record(samples(66..72, 43.92, null))
    val there = arrive(43.92, 17.0).cleaning!!
    for (cleaning in listOf(there, nowcast.clean(now - 24 * 60 * minute)!!)) {
      assertEquals(AltitudeSource.TERRAIN, cleaning.altitudeSource)
      assertEquals(62.0, cleaning.reductionAltitudeMeters, 1.0)
      assertTrue("${cleaning.latest}", cleaning.latest!!.trendHpaPerHour < -1.0)
    }
  }

  /** Casa a quota nota, ufficio sessanta metri piu' in basso a quota ignota: la sera, a casa, non e' cambiato niente. */
  @Test fun ilRitornoACasaNonAnnunciaLaPioggia() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    val nowcast = nowcast(repository)
    suspend fun verdict(office: Boolean): NowcastSnapshot {
      repository.clear()
      // Tre giri in auto all'andata e tre al ritorno: la pulizia li scarta.
      repository.record((0..96).filter { !office || (it !in 49..51 && it !in 89..91) }.map {
        val down = office && it in 52..88
        PressureSample(
          now - (96 - it) * 15 * minute, if (down) 1_013.0 else 1_005.8, SampleSource.PERIODIC, altitudeMeters = 60.0.takeUnless { down },
          latitude = if (down) 43.92 else 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85,
        )
      })
      return nowcast.evaluate(null, now)
    }
    val home = verdict(office = false)
    val back = verdict(office = true)
    assertEquals(home.verdict!!.level, back.verdict!!.level)
    back.verdict!!.windows.zip(home.verdict!!.windows).forEach { (after, there) -> assertEquals("$there", there.probability, after.probability, 0.1) }
    assertEquals(0.0, back.cleaning!!.filtered.last().levelHpa - back.cleaning!!.filtered.first().levelHpa, 1.5)
  }

  /** Arrivati in montagna senza saperne la quota: ottocento metri non devono sembrare un crollo che annuncia la pioggia. */
  @Test fun unaSalitaSenzaQuotaNonAnnunciaLaPioggia() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    val nowcast = nowcast(repository)
    suspend fun verdict(climb: Boolean): NowcastSnapshot {
      repository.clear()
      repository.record((0..80).filter { !climb || it !in 66..69 }.map {
        val up = climb && it >= 70
        PressureSample(
          now - (80 - it) * 15 * minute, if (up) 911.0 else 1_005.8, SampleSource.PERIODIC, altitudeMeters = 60.0.takeUnless { up },
          latitude = if (up) 44.2 else 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85,
        )
      })
      return nowcast.evaluate(null, now)
    }
    fun NowcastSnapshot.rain() = verdict!!.windows.map { it.probability }
    val home = verdict(climb = false)
    val mountain = verdict(climb = true)
    mountain.rain().zip(home.rain()).forEach { (up, there) -> assertEquals("${home.rain()}", there, up, 0.1) }
    // Il livello del mare e la distanza dalla normale di casa qui non vogliono dire niente: il modello lo sa.
    assertEquals(1_013.0 - FeatureExtractorV3.STANDARD_SEA_LEVEL_HPA, home.features!![FeatureExtractorV3.SEA_LEVEL], 1.5)
    assertEquals(0.0, home.features!![FeatureExtractorV3.NORMAL_MISSING], 0.0)
    assertTrue(mountain.features!![FeatureExtractorV3.SEA_LEVEL].isNaN())
    assertEquals(1.0, mountain.features!![FeatureExtractorV3.NORMAL_MISSING], 0.0)
  }

  /** Un mese a sessanta metri e tre giorni a novecento, misurati: la normale e' di casa, e lassu' non c'e' nessuna anomalia. */
  @Test fun laNormaleDelMeseNonSiRiduceConLaQuotaDiAdesso() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    suspend fun normal(climb: Boolean): Double {
      val nowcast = nowcast(repository)
      BarometerBaselineStore(app).saveNormal(0.0, 0L) // da rifare
      repository.clear()
      repository.record((0 until 25 * 48).map {
        val up = climb && it < 3 * 48
        PressureSample(
          now - it * 30 * minute, if (up) 911.0 else 1_005.8, SampleSource.PERIODIC, altitudeMeters = if (up) 900.0 else 60.0,
          latitude = if (up) 44.2 else 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85, verticalAccuracyMeters = 8.0,
        )
      })
      nowcast.evaluate(null, now)
      return BarometerBaselineStore(app).current().normalHpa!!
    }
    val home = normal(climb = false)
    assertEquals(1_013.0, home, 0.5)
    assertEquals(home, normal(climb = true), 0.1)
  }

  /** Ad app aperta, coi provider muti, il telefono ripiega sull'ultima posizione che ha: da allora ci si puo' essere mossi. */
  @Test fun unaPosizioneVecchiaNonFirmaLaLetturaAdAppAperta() {
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for ((minutes, latitude) in listOf(40 to null, 5 to 43.8)) {
      shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, android.location.Location(LocationManager.NETWORK_PROVIDER).apply {
        this.latitude = 43.8; longitude = 11.2; accuracy = 30f; verticalAccuracyMeters = 8f; time = System.currentTimeMillis() - minutes * minute
        elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
      })
      pass(shaking = false, source = SampleSource.MANUAL_BURST, provider = LocationProvider(app, lastFix, request = { null }))
      val sample = runBlocking { PressureRepository(db.pressureDao()).latest(1).first() }.single()
      assertEquals("di $minutes minuti fa", latitude, sample.latitude)
      assertNull("l'errore di una quota che non c'e'", sample.verticalAccuracyMeters)
    }
  }

  /** Taratura e raffica manuale: la quota la si misura davvero, anche se la rete risponde per prima. */
  @Test fun chiTaraIlBarometroAspettaLaQuota() = runBlocking {
    altitudes += 43.8 to 60.0
    assertEquals(900.0, measuring.snapshot(altitude = true)!!.altitudeMeters!!, 0.0)
    gpsAnswers = false
    assertEquals("al chiuso vale quella gia' misurata", 60.0, measuring.snapshot(altitude = true)!!.altitudeMeters!!, 0.0)
    asked.clear()
    assertNull("la Home non accende il GPS per questo", measuring.snapshot()!!.altitudeMeters)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }

  /** La domanda fallita si ricorda anche se il processo nel frattempo e' morto. */
  @Test fun unProcessoNuovoNonRicominciaDaCapo() = runBlocking {
    networkAnswers = false
    assertNull(provider.routineFix(moving))
    val before = asked.size
    now += minute
    LocationProvider(app, LastFixStore(app), clock = { now }, request = { asked += it; null }).routineFix(moving)
    assertEquals(before, asked.size)
  }

  @Test fun chiAspettaLaPosizioneLaRiceveNuova() = runBlocking {
    provider.routineFix(moving)
    now += minute
    assertEquals(now, provider.snapshot()?.fixedAtMillis)
  }

  @Test fun unaPosizioneRiusataInMovimentoNonPortaLaQuotaDiPrima() = runBlocking {
    val climbing = LocationProvider(app, lastFix, clock = { now }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.8, 11.2, 300.0, now, speedMetersPerSecond = 20.0) else null
    })
    assertEquals(300.0, climbing.routineFix(moving)!!.altitudeMeters!!, 0.0)
    now += 3 * minute
    val later = climbing.routineFix(moving)!!
    assertNull("la quota di tre minuti fa, in strada, e' falsa", later.altitudeMeters)
    assertEquals("ancora in viaggio", 20.0, later.speedMetersPerSecond!!, 0.0)
    // Fermo dal fix in poi: la quota e' ancora quella, la velocita' no.
    now += 3 * minute
    val parked = climbing.routineFix(moving)!!
    now += 20 * minute
    val still = climbing.routineFix(Movement(stillSinceMillis = parked.fixedAtMillis))!!
    assertEquals(parked.fixedAtMillis, still.fixedAtMillis)
    assertEquals(300.0, still.altitudeMeters!!, 0.0)
    assertNull(still.speedMetersPerSecond)
  }

  /** Il riuso tiene la posizione in memoria: chi toglie il permesso o cancella i dati non la deve ritrovare. */
  @Test fun senzaPermessoODopoLaCancellazioneNonSiRiusaNiente() = runBlocking {
    val guard = DataWipeGuard()
    val guarded = LocationProvider(app, lastFix, clock = { now }, wipeGuard = guard, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER && networkAnswers) LocationSnapshot(43.8, 11.2, null, now) else null
    })
    val before = guard.snapshotGeneration()
    assertNotNull(guarded.routineFix(moving))
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    assertNull("permesso tolto mentre l'app gira", guarded.routineFix(moving))
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    assertNotNull(guarded.routineFix(moving))

    networkAnswers = false
    guard.wipe { lastFix.clear() }
    assertNull("dati cancellati", guarded.routineFix(moving))
    assertNull("un giro cominciato prima non riscrive niente", guarded.routineFix(moving, observedWipeGeneration = before))
    assertNull(lastFix.current())
  }

  /** Dopo un'ora fermi si parte: la velocita' media si conta da quando si era ancora li', non dal vecchio fix. */
  @Test fun laPrimaPosizioneInViaggioSaDiEssereInViaggio() = runBlocking {
    var latitude = 43.8
    val travelling = LocationProvider(app, lastFix, clock = { now }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(latitude, 11.2, null, now) else null
    })
    val home = travelling.routineFix(moving)!!
    now += 45 * minute
    travelling.routineFix(Movement(stillSinceMillis = home.fixedAtMillis))
    now += 10 * minute
    latitude += 0.09 // dieci chilometri in dieci minuti
    assertEquals(16.7, travelling.routineFix(moving)!!.speedMetersPerSecond!!, 1.0)
  }

  // --- la passata vera: accelerometro, barometro, posizione ---

  @After fun close() = db.close()

  private val db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()

  private val sensors = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
  private val accelerometer: Sensor by lazy { ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER).also { shadowOf(sensors).addSensor(it) } }
  private val barometerSensor: Sensor by lazy { ShadowSensor.newInstance(Sensor.TYPE_PRESSURE).also { shadowOf(sensors).addSensor(it) } }

  /** [shaking] null: l'accelerometro tace; [source]: chi la chiede; [pressure] falso = telefono senza barometro, col giro programmato intero. */
  private fun pass(
    shaking: Boolean?, source: SampleSource = SampleSource.SURVEILLANCE, pressure: Boolean = true, provider: LocationProvider = this.provider, seconds: Int = 0, hPa: Float = 1_013f,
  ): Unit = runBlocking {
    now = System.currentTimeMillis()
    val barometer = if (pressure) barometerSensor else null
    accelerometer
    val engine = SamplingEngine(
      barometer = Barometer(app), locationProvider = provider, activityStore = activity,
      activityRecognizer = ActivityRecognizer(app, activity), repository = PressureRepository(db.pressureDao()),
      settingsStore = SamplingSettingsStore(app), surveillance = SurveillanceController(app), cleaningPipeline = CleaningPipeline(),
    )
    // Robolectric manda ogni evento a chiunque ascolti: il barometro leggerebbe l'accelerometro.
    fun emit(sensor: Sensor, vararg values: Float) = shadowOf(sensors).let { shadow ->
      val event = SensorEventBuilder.newBuilder().setSensor(sensor).setValues(values).build()
      shadow.listeners.filter { shadow.hasListener(it, sensor) }.forEach { it.onSensorChanged(event) }
    }
    val events = launch {
      var tick = 0
      while (true) {
        val z = 9.81f + if (shaking == true) (tick++ % 2) * 2f else 0f
        if (shaking != null) emit(accelerometer, 0f, 0f, z)
        if (barometer != null) emit(barometer, hPa)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        delay(50)
      }
    }
    when {
      !pressure -> engine.runScheduledPass()
      seconds > 0 -> assertTrue(engine.collect(source, seconds, contextRefreshSeconds = 1) > 1)
      else -> assertEquals(1, engine.collect(source, durationSeconds = 0))
    }
    events.cancel()
  }

  @Test fun laPassataATelefonoFermoNonChiedeLaPosizione() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = false)
    assertTrue("$asked", asked.isEmpty())
    val sample = runBlocking { PressureRepository(db.pressureDao()).samplesSince(0L) }.single()
    assertEquals("il campione sa comunque dov'e' nato", 43.8, sample.latitude!!, 1e-6)
  }

  /** In ufficio in dieci minuti, fra due passate: il telefono sembra fermo da ieri, ma dieci hPa in meno sono ottanta metri. */
  @Test fun unSaltoDiPressioneFaRichiedereLaPosizione() {
    val repository = PressureRepository(db.pressureDao())
    fun office(answers: Boolean) = LocationProvider(app, lastFix, clock = { now }, altitudeNear = { _, _, _ -> null }, request = { name ->
      asked += name
      if (answers && name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.818, 11.2, null, System.currentTimeMillis(), accuracyMeters = 25.0) else null
    })
    /** A casa da un'ora e mezza, l'ultima posizione di venti minuti fa e l'ultima lettura di [minutes]. */
    fun home(minutes: Int) = runBlocking {
      forget()
      repository.clear()
      for (ago in listOf(90, 20)) lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - ago * minute, accuracyMeters = 25.0))
      repository.record(listOf(PressureSample(System.currentTimeMillis() - minutes * minute, 1_013.0, SampleSource.PERIODIC, latitude = 43.8, longitude = 11.2)))
    }
    fun last() = runBlocking { repository.latest(1).first() }.single()
    // Il telefono puo' mettere a riposo l'app: fra una passata e l'altra anche piu' di un'ora. E i sensori possono tacere.
    // Trenta metri piu' giu' contano quanto ottanta piu' su.
    for ((minutes, hPa) in listOf(15 to 1_003f, 75 to 1_016f)) for (shaking in listOf(false, null)) for (answers in listOf(true, false)) {
      val label = "$minutes min, sensori muti: ${shaking == null}, la rete risponde: $answers"
      home(minutes)
      pass(shaking, provider = office(answers), hPa = hPa)
      assertTrue(label, asked.isNotEmpty())
      assertEquals(label, if (answers) 43.818 else null, last().latitude)
      assertEquals("quanto puo' sbagliare: $label", if (answers) 25.0 else null, last().horizontalAccuracyMeters)
      // La passata dopo la pressione e' ferma, ma dove si e' ancora non si sa: la posizione di prima non torna buona.
      pass(shaking, provider = office(answers), hPa = hPa)
      assertEquals("la passata dopo: $label", if (answers) 43.818 else null, last().latitude)
    }
    home(15)
    pass(shaking = false, provider = office(true), hPa = 1_012f)
    assertTrue("un hPa e' tempo: $asked", asked.isEmpty())
    assertEquals(43.8, last().latitude!!, 0.0)
  }

  /** Ottanta minuti senza passate, e adesso il telefono e' sulla scrivania: la quota di casa non e' quella di li'. */
  @Test fun laQuotaDiCasaNonSiScriveInUfficio() {
    val repository = PressureRepository(db.pressureDao())
    var latitude = 43.8
    val office = LocationProvider(app, lastFix, clock = { now }, altitudeNear = repository::altitudeNear, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(latitude, 11.2, null, now, accuracyMeters = 25.0) else null
    })
    // Ottanta metri piu' su; e una mattina in cui il tempo ha fatto il contrario della salita, e il barometro non vede niente.
    for (hPa in listOf(991.6f, 1_001f)) runBlocking {
      forget()
      repository.clear()
      latitude = 43.8
      now = System.currentTimeMillis() - 80 * minute
      repository.record(listOf(PressureSample(now, 1_001.1, SampleSource.PERIODIC, altitudeMeters = 100.0, latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL,
        activityConfidence = 85, verticalAccuracyMeters = 8.0, horizontalAccuracyMeters = 25.0)))
      assertEquals("a casa si sa", 100.0, office.routineFix(Movement(stillSinceMillis = Long.MIN_VALUE))!!.altitudeMeters!!, 0.0)
      latitude = 43.818
      pass(shaking = false, provider = office, hPa = hPa)
      val sample = repository.latest(1).first().single()
      assertEquals("$hPa: la rete dice bene dov'e'", 43.818, sample.latitude!!, 1e-6)
      assertNull("$hPa", sample.altitudeMeters)
    }
  }

  /** Mossi dopo l'ultima posizione: per il meteo va ancora bene, per dire dove si e' letta la pressione no. */
  @Test fun unaPosizioneSuperataNonFirmaLeLetture() = runBlocking {
    val fresh = provider.routineFix(moving)!!
    assertTrue("appena presa", fresh.isHereAt(now) && !fresh.outdated)
    networkAnswers = false
    now += 4 * minute
    val walking = provider.routineFix(moving)!!
    assertTrue("di quattro minuti fa", walking.isHereAt(now))
    assertEquals("chi cammina ne fa trecentosessanta in quattro minuti", 30.0 + 360.0, walking.copy(accuracyMeters = 30.0).errorAt(now)!!, 1.0)
    now += 20 * minute
    val lost = provider.routineFix(moving)!!
    assertEquals("per il meteo resta", 43.8, lost.latitude, 0.0)
    assertTrue(!lost.isHereAt(now))
    val still = provider.routineFix(Movement(stillSinceMillis = fresh.fixedAtMillis))!!
    assertTrue("fermo da allora", still.isHereAt(now))
    // I sensori tacciono, ma le posizioni dicono da un'ora lo stesso punto.
    forget()
    networkAnswers = true
    repeat(6) { provider.routineFix(moving); now += 15 * minute }
    networkAnswers = false
    provider.routineFix(moving)
    assertTrue(provider.routineFix(Movement(unknown = true))!!.isHereAt(now))
  }

  /** La precisione serve dopo: dice se due posti vicini sono due posti, e quanto fidarsi del terreno. */
  @Test fun laPrecisioneDellaPosizioneSiScrive() = runBlocking {
    for (guard in listOf(null, DataWipeGuard())) {
      forget()
      LocationProvider(app, lastFix, clock = { now }, wipeGuard = guard, request = { name ->
        if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.8, 11.2, null, now, accuracyMeters = 25.0) else null
      }).routineFix(moving)
      assertEquals("$guard", 25.0, lastFix.current()!!.accuracyMeters!!, 0.0)
    }
  }

  @Test fun senzaBarometroIlTelefonoFermoSiRiconosceLoStesso() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = false, pressure = false)
    assertTrue("$asked", asked.isEmpty())
    val movement = runBlocking { activity.movement(System.currentTimeMillis()) }
    assertNotNull("il ciclo che segue sa che e' fermo", movement.stillSinceMillis)
    pass(shaking = true, pressure = false)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
    val later = runBlocking { activity.movement(System.currentTimeMillis() + 60 * minute) }
    assertTrue("i sensori tacciono, ma che si e' mosso resta scritto", later.unknown && later.movedMillis != null)
  }

  /** In auto: la passata prende la posizione e un istante dopo scrive «in viaggio». Il widget resta qui. */
  @Test fun inAutoIlWidgetRestaQui() = runBlocking {
    lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 15 * minute))
    val car = LocationProvider(app, lastFix, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(44.5, 11.3, null, System.currentTimeMillis(), speedMetersPerSecond = 25.0) else null
    })
    pass(shaking = true, provider = car)
    val after = System.currentTimeMillis()
    assertEquals(ActivityKind.IN_VEHICLE, activity.current()!!.kind)
    assertNotNull(resolveStoredGps(after, true, lastFix.current(), activity.lastInTransitMillis()))
    assertNull("se poi nessuno lo ritrova non e' piu' qui", resolveStoredGps(after + 11 * minute, true, lastFix.current(), activity.lastInTransitMillis()))
  }

  @Test fun laRafficaManualeChiedeUnaPosizioneNuovaConLaQuota() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - minute)) }
    pass(shaking = false, source = SampleSource.MANUAL_BURST, provider = measuring)
    val sample = runBlocking { PressureRepository(db.pressureDao()).samplesSince(0L) }.single()
    assertEquals(900.0, sample.altitudeMeters!!, 0.0)
  }

  /** I dieci minuti della taratura camminando in salita: ogni campione porta la quota di dov'e' nato. */
  @Test fun laTaraturaRileggeAncheLaQuota() {
    var climbed = 850.0
    val climbing = LocationProvider(app, lastFix, clock = { now }, altitudeNear = { _, _, _ -> null }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.8, 11.2, null, now) else {
        climbed += 50.0
        LocationSnapshot(43.8, 11.2, climbed, now, verticalAccuracyMeters = 8.0)
      }
    })
    pass(shaking = true, source = SampleSource.MANUAL_BURST, provider = climbing, seconds = 12)
    val seen = runBlocking { PressureRepository(db.pressureDao()).samplesSince(0L) }.map { it.altitudeMeters }.distinct()
    assertTrue("$seen", seen.size > 1 && null !in seen)
  }

  @Test fun laPassataInMovimentoLaChiedeUnaVolta() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = true)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }
}
