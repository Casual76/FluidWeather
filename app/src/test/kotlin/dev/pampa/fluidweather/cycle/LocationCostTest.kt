package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.features.FeatureExtractorV3
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
  private var gpsAnswers = true
  private val measuring = LocationProvider(
    app, lastFix, clock = { now },
    altitudeNear = { latitude, _, _ -> altitudes.firstOrNull { kotlin.math.abs(it.first - latitude) < 0.003 }?.second },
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

  /** La rete non promette la quota, e senza il barometro ridurrebbe al mare con quella di un altro posto. */
  @Test fun inUnPostoNuovoLaQuotaSiChiedeAlGpsUnaVoltaSola() = runBlocking {
    altitudes += 43.8 to 60.0
    assertEquals("a casa si sa gia'", 60.0, measuring.routineFix(moving)!!.altitudeMeters!!, 0.0)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
    // In montagna.
    spot = 44.1
    now += 90 * minute
    asked.clear()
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

  /** La memoria della quota sono i campioni gia' in archivio: niente dati di posizione in piu'. */
  @Test fun laQuotaSiRitrovaDaiCampioniPresiLi() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    fun sample(altitude: Double?, latitude: Double = 43.8, error: Double? = 8.0, kind: ActivityKind = ActivityKind.STILL) = PressureSample(
      now, 1_013.0, SampleSource.PERIODIC, altitudeMeters = altitude, latitude = latitude, longitude = 11.2, activity = kind, activityConfidence = 85,
      verticalAccuracyMeters = error,
    )
    assertNull(repository.altitudeNear(43.8, 11.2, 300.0))
    repository.record(listOf(sample(58.0), sample(60.0), sample(63.0), sample(null), sample(250.0, error = 40.0), sample(400.0, kind = ActivityKind.IN_VEHICLE)))
    assertEquals(60.0, repository.altitudeNear(43.801, 11.2, 300.0)!!, 3.0)
    assertNull("a un chilometro e' un altro posto", repository.altitudeNear(43.809, 11.2, 300.0))
    // In un paese in salita le quote non vanno d'accordo: meglio non sapere.
    repository.record(List(4) { sample(180.0, latitude = 43.801) })
    assertNull(repository.altitudeNear(43.8, 11.2, 300.0))
  }

  /** Arrivati in montagna senza saperne la quota: ottocento metri non devono sembrare un crollo che annuncia la pioggia. */
  @Test fun unaSalitaSenzaQuotaNonAnnunciaLaPioggia() = runBlocking {
    val repository = PressureRepository(db.pressureDao())
    val baseline = BarometerBaselineStore(app)
    baseline.observeAltitude(60.0)
    baseline.saveNormal(1_013.0, now)
    // Le preferenze sopravvivono da una classe all'altra: la taratura di un'altra prova sposterebbe la pressione di casa.
    CalibrationStore(app).clear()
    val nowcast = NowcastUseCase(
      repository, CleaningPipeline(), CalibrationStore(app), LearningRepository(db.learningDao()), LearningStore(app),
      NowcastHistoryStore(db.nowcastHistoryDao()), baseline,
    )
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

  /** [source]: chi la chiede; [pressure] falso = telefono senza barometro, col giro programmato intero. */
  private fun pass(shaking: Boolean, source: SampleSource = SampleSource.SURVEILLANCE, pressure: Boolean = true, provider: LocationProvider = this.provider): Unit = runBlocking {
    now = System.currentTimeMillis()
    val barometer = if (pressure) barometerSensor else null
    accelerometer
    val engine = SamplingEngine(
      barometer = Barometer(app), locationProvider = provider, activityStore = activity,
      activityRecognizer = ActivityRecognizer(app, activity), repository = PressureRepository(db.pressureDao()),
      settingsStore = SamplingSettingsStore(app), surveillance = SurveillanceController(app), cleaningPipeline = CleaningPipeline(),
    )
    val events = launch {
      var tick = 0
      while (true) {
        val z = 9.81f + if (shaking) (tick++ % 2) * 2f else 0f
        shadowOf(sensors).sendSensorEventToListeners(
          SensorEventBuilder.newBuilder().setSensor(accelerometer).setValues(floatArrayOf(0f, 0f, z)).build(),
        )
        if (barometer != null) shadowOf(sensors).sendSensorEventToListeners(
          SensorEventBuilder.newBuilder().setSensor(barometer).setValues(floatArrayOf(1_013f)).build(),
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        delay(50)
      }
    }
    if (pressure) assertEquals(1, engine.collect(source, durationSeconds = 0)) else engine.runScheduledPass()
    events.cancel()
  }

  @Test fun laPassataATelefonoFermoNonChiedeLaPosizione() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = false)
    assertTrue("$asked", asked.isEmpty())
    val sample = runBlocking { PressureRepository(db.pressureDao()).samplesSince(0L) }.single()
    assertEquals("il campione sa comunque dov'e' nato", 43.8, sample.latitude!!, 1e-6)
  }

  @Test fun senzaBarometroIlTelefonoFermoSiRiconosceLoStesso() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = false, pressure = false)
    assertTrue("$asked", asked.isEmpty())
    val movement = runBlocking { activity.movement(System.currentTimeMillis()) }
    assertNotNull("il ciclo che segue sa che e' fermo", movement.stillSinceMillis)
    pass(shaking = true, pressure = false)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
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

  @Test fun laPassataInMovimentoLaChiedeUnaVolta() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = true)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }
}
