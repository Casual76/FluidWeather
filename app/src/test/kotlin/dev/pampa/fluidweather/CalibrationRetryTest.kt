package dev.pampa.fluidweather

import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.os.SystemClock
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.PressureDao
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.PressureSampleEntity
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SurveillanceController
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationReferenceSample
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowSystemClock

/** Un motore che non misura niente: qui le raffiche sono gia' in archivio. */
internal fun idleSamplingEngine(): SamplingEngine {
  val type = Class.forName("sun.misc.Unsafe")
  val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
  return type.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SamplingEngine::class.java) as SamplingEngine
}

/** B1 · Una ritaratura fatta senza rete (dieci minuti fermo) non si butta: aspetta il riferimento. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CalibrationRetryTest {

  private val app: Application = ApplicationProvider.getApplicationContext()
  private val db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()
  private val samples = PressureRepository(db.pressureDao())
  private val store = CalibrationStore(app)
  private val now = System.currentTimeMillis()
  private val minute = 60_000L
  private val year = 365L * 24 * 60 * minute
  private val burst = PendingCalibrationBurst("nuova", now - 11 * minute, now - minute)

  @Before fun setUp() = runBlocking {
    store.clear()
    samples.record((0 until 600).map {
      PressureSample(burst.startedAtMillis + it * 1000L, 1010.0, SampleSource.CALIBRATION, burst.burstId, altitudeMeters = 0.0,
        latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 90)
    })
    store.setPendingBurst(burst)
    store.setOutcome(CalibrationOutcome.NO_REFERENCE)
  }

  @After fun close() = db.close()

  private fun saved(at: Long) = CalibrationRecord(biasHpa = 3.0, confidence = 0.9, calibratedAtMillis = at, sampleCount = 600,
    localMslHpa = 1016.0, referenceMslHpa = 1013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1, measuredAtMillis = at)

  private val asked = mutableListOf<Long>()

  private fun controller(
    present: Double? = 1009.0,
    past: ((Long) -> Double?)? = null,
    redate: suspend () -> Unit = {},
  ): CalibrationController {
    val engine = idleSamplingEngine()
    fun sample(at: Long, msl: Double?) = msl?.let { CalibrationReferenceSample(at, it, 15.0, 43.8, 11.2) }
    val reference: suspend (Long?) -> CalibrationReferenceSample? = { sample(now, present) }
    val scope = CoroutineScope(Dispatchers.Unconfined)
    return if (past == null) CalibrationController(app, engine, samples, store, reference, scope)
    else CalibrationController(app, engine, samples, store, reference, scope, redateReadings = redate) { _, at -> asked += at; sample(at, past(at)) }
  }

  @Test fun laRitaraturaSenzaReteAggiornaQuellaDiSeiMesiFa() = runBlocking {
    store.save(saved(now - 180L * 24 * 60 * minute))
    assertTrue(controller().retryPendingEstimate())
    assertEquals(1.0, store.current()!!.biasHpa, 0.2)
    assertNull(store.pendingBurst.first())
    assertEquals(CalibrationOutcome.OK, store.lastOutcome.first())
  }

  /** La supera chi e' stato misurato dopo, e lo dice la raffica tolta insieme alla taratura: le date le puo' sbagliare il telefono. */
  @Test fun seNelFrattempoSiETaratoDiNuovoLaRafficaVecchiaSiScarta() = runBlocking {
    for (at in listOf(now, now - year, now + year)) {
      store.setPendingBurst(burst)
      store.saveMeasured(saved(at))
      assertNull(store.pendingBurst.first())
      assertFalse(controller().retryPendingEstimate())
      assertEquals(3.0, store.current()!!.biasHpa, 0.0)
    }
  }

  /** Una raffica intera, dal sensore. Qui l'ora del telefono e' quella vera, che per dieci minuti non passa: la segna l'archivio. */
  @Test fun ancheLaTaraturaFattaConLaReteSegnaQuandoSiEMisurato() = runBlocking {
    val sensors = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Suppress("DEPRECATION")
    val pressure = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE).also { shadowOf(sensors).addSensor(it) }
    val written = AtomicInteger()
    val real = db.pressureDao()
    val archive = PressureRepository(object : PressureDao by real {
      override suspend fun insertAll(samples: List<PressureSampleEntity>) =
        real.insertAll(samples.map { it.copy(timestampMillis = burst.startedAtMillis + written.getAndIncrement() * 1_000L) })
    })
    val engine = SamplingEngine(Barometer(app), LocationProvider(app), LatestActivityStore(app), repository = archive, settingsStore = SamplingSettingsStore(app),
      surveillance = SurveillanceController(app), cleaningPipeline = CleaningPipeline())
    val controller = CalibrationController(app, engine, archive, store, { CalibrationReferenceSample(now, 1009.0, 15.0, 43.8, 11.2) }, CoroutineScope(Dispatchers.Unconfined))
    val outcome = async(Dispatchers.Default) { controller.run() }
    var sent = 0
    while (!outcome.isCompleted) {
      shadowOf(Looper.getMainLooper()).idle()
      if (written.get() < sent || shadowOf(sensors).listeners.isEmpty()) { Thread.sleep(1); continue }
      ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
      @Suppress("DEPRECATION")
      shadowOf(sensors).sendSensorEventToListeners(
        SensorEventBuilder.newBuilder().setSensor(pressure).setValues(floatArrayOf(1010f)).setTimestamp(SystemClock.elapsedRealtimeNanos()).build(),
      )
      sent++
    }
    assertEquals(CalibrationOutcome.OK, outcome.await())
    assertTrue("${store.current()}", store.current()!!.measuredAtMillis!! in now..System.currentTimeMillis())
    assertNull("la raffica in sospeso era piu' vecchia", store.pendingBurst.first())
  }

  private val lastReading = burst.startedAtMillis + 599_000L

  /** La taratura della raffica porta la data della raffica: e' quella che si mostra. */
  @Test fun laTaraturaRiuscitaSaQuandoSiEMisurato() = runBlocking {
    assertTrue(controller().retryPendingEstimate())
    assertEquals(lastReading, store.current()!!.measuredAtMillis)
  }

  /**
   * P3-8 · Raffica fatta col telefono indietro o avanti di un anno: rimessa l'ora le sue letture tornano al loro posto, e il
   * confronto e' con la pressione di allora. Prima si buttava senza dirlo.
   */
  @Test fun unaRafficaPresaConLOraSbagliataSiConfrontaConIlMomentoGiusto() = runBlocking {
    for (jump in listOf(-year, year)) {
      store.clear()
      store.save(saved(now - 180L * 24 * 60 * minute))
      val id = "salto$jump"
      val bootedAt = now - 60 * minute
      samples.record((0 until 600).map {
        val at = burst.startedAtMillis + it * 1000L
        PressureSample(at + jump, 1010.0, SampleSource.CALIBRATION, id, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2,
          activity = ActivityKind.STILL, activityConfidence = 90, elapsedRealtimeNanos = (at - bootedAt) * 1_000_000L, bootCount = 7)
      })
      store.setPendingBurst(PendingCalibrationBurst(id, burst.startedAtMillis + jump, burst.endedAtMillis + jump))
      asked.clear()
      val back = controller(past = { at -> 1009.0.takeIf { at == lastReading } }, redate = { samples.redate(bootedAt, 7) })
      assertTrue("$jump", back.retryPendingEstimate())
      assertEquals(listOf(lastReading), asked)
      assertEquals(1.0, store.current()!!.biasHpa, 0.2)
      assertEquals(lastReading, store.current()!!.measuredAtMillis)
    }
  }

  @Test fun senzaReteLaRafficaRestaInSospesoELaTaraturaVecchiaAlSuoPosto() = runBlocking {
    store.save(saved(now - 180L * 24 * 60 * minute))
    assertFalse(controller(present = null).retryPendingEstimate())
    assertEquals(burst, store.pendingBurst.first())
    assertEquals(3.0, store.current()!!.biasHpa, 0.0)
  }

  @Test fun ilConfrontoEConLaPressioneDiAlloraENonConQuellaDiAdesso() = runBlocking {
    store.save(saved(now - 180L * 24 * 60 * minute))
    // Nel frattempo e' passato un fronte: adesso ci sono venti hPa in meno.
    assertTrue(controller(present = 989.0, past = { 1009.0 }).retryPendingEstimate())
    assertEquals(listOf(lastReading), asked)
    assertEquals(1.0, store.current()!!.biasHpa, 0.2)
  }

  @Test fun unaTaraturaBuonaNonSiCambiaConUnConfrontoFuoriTempoMaLaPrimaSi() = runBlocking {
    store.save(saved(now - 180L * 24 * 60 * minute))
    assertFalse(controller(past = { null }).retryPendingEstimate())
    assertEquals(3.0, store.current()!!.biasHpa, 0.0)
    assertEquals("resta li', non si butta", burst, store.pendingBurst.first())

    store.clear()
    store.setPendingBurst(burst)
    assertTrue(controller(past = { null }).retryPendingEstimate())
    assertEquals(1.0, store.current()!!.biasHpa, 0.2)
  }
}
