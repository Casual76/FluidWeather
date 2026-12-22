package dev.pampa.fluidweather.cycle

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.sensor.ActivityRecognizer
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SurveillanceController
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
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

  /** Le domande fatte ad Android, provider per provider. */
  private val asked = mutableListOf<String>()
  private var networkAnswers = true
  private val provider = LocationProvider(app, lastFix, clock = { now }, request = { name ->
    asked += name
    if (name == LocationManager.NETWORK_PROVIDER && networkAnswers) LocationSnapshot(43.8, 11.2, null, fixedAtMillis = now) else null
  })

  @Before fun setUp() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    runBlocking { forget() }
  }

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
        provider.routineFix(activity.stillSinceMillis(now, 10 * minute))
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

  /** La domanda fallita si ricorda anche se il processo nel frattempo e' morto. */
  @Test fun unProcessoNuovoNonRicominciaDaCapo() = runBlocking {
    networkAnswers = false
    assertNull(provider.routineFix(null))
    val before = asked.size
    now += minute
    LocationProvider(app, LastFixStore(app), clock = { now }, request = { asked += it; null }).routineFix(null)
    assertEquals(before, asked.size)
  }

  @Test fun chiAspettaLaPosizioneLaRiceveNuova() = runBlocking {
    provider.routineFix(null)
    now += minute
    assertEquals(now, provider.snapshot()?.fixedAtMillis)
  }

  @Test fun unaPosizioneRiusataInMovimentoNonPortaLaQuotaDiPrima() = runBlocking {
    val climbing = LocationProvider(app, lastFix, clock = { now }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(43.8, 11.2, 300.0, now, speedMetersPerSecond = 20.0) else null
    })
    assertEquals(300.0, climbing.routineFix(null)!!.altitudeMeters!!, 0.0)
    now += 3 * minute
    val later = climbing.routineFix(null)!!
    assertNull("la quota di tre minuti fa, in strada, e' falsa", later.altitudeMeters)
    assertEquals("ancora in viaggio", 20.0, later.speedMetersPerSecond!!, 0.0)
    // Fermo dal fix in poi: la quota e' ancora quella, la velocita' no.
    now += 3 * minute
    val parked = climbing.routineFix(null)!!
    now += 20 * minute
    val still = climbing.routineFix(stillSinceMillis = parked.fixedAtMillis)!!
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
    assertNotNull(guarded.routineFix(null))
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    assertNull("permesso tolto mentre l'app gira", guarded.routineFix(null))
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    assertNotNull(guarded.routineFix(null))

    networkAnswers = false
    guard.wipe { lastFix.clear() }
    assertNull("dati cancellati", guarded.routineFix(null))
    assertNull("un giro cominciato prima non riscrive niente", guarded.routineFix(null, observedWipeGeneration = before))
    assertNull(lastFix.current())
  }

  /** Dopo un'ora fermi si parte: la velocita' media si conta da quando si era ancora li', non dal vecchio fix. */
  @Test fun laPrimaPosizioneInViaggioSaDiEssereInViaggio() = runBlocking {
    var latitude = 43.8
    val moving = LocationProvider(app, lastFix, clock = { now }, request = { name ->
      if (name == LocationManager.NETWORK_PROVIDER) LocationSnapshot(latitude, 11.2, null, now) else null
    })
    val home = moving.routineFix(null)!!
    now += 45 * minute
    moving.routineFix(stillSinceMillis = home.fixedAtMillis)
    now += 10 * minute
    latitude += 0.09 // dieci chilometri in dieci minuti
    assertEquals(16.7, moving.routineFix(null)!!.speedMetersPerSecond!!, 1.0)
  }

  // --- la passata vera: accelerometro, barometro, posizione ---

  @After fun close() = db.close()

  private val db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()

  private fun pass(shaking: Boolean): Unit = runBlocking {
    now = System.currentTimeMillis()
    val sensors = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    val accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
    val pressure = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE)
    shadowOf(sensors).addSensor(accelerometer)
    shadowOf(sensors).addSensor(pressure)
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
        shadowOf(sensors).sendSensorEventToListeners(
          SensorEventBuilder.newBuilder().setSensor(pressure).setValues(floatArrayOf(1_013f)).build(),
        )
        shadowOf(android.os.Looper.getMainLooper()).idle()
        delay(50)
      }
    }
    assertEquals(1, engine.collect(SampleSource.SURVEILLANCE, durationSeconds = 0))
    events.cancel()
  }

  @Test fun laPassataATelefonoFermoNonChiedeLaPosizione() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = false)
    assertTrue("$asked", asked.isEmpty())
    val sample = runBlocking { PressureRepository(db.pressureDao()).samplesSince(0L) }.single()
    assertEquals("il campione sa comunque dov'e' nato", 43.8, sample.latitude!!, 1e-6)
  }

  @Test fun laPassataInMovimentoLaChiedeUnaVolta() {
    runBlocking { lastFix.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 30 * minute)) }
    pass(shaking = true)
    assertEquals(listOf(LocationManager.NETWORK_PROVIDER), asked)
  }
}
