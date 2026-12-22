package dev.pampa.fluidweather

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationReferenceSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import org.robolectric.annotation.Config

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
  ): CalibrationController {
    val engine = idleSamplingEngine()
    fun sample(at: Long, msl: Double?) = msl?.let { CalibrationReferenceSample(at, it, 15.0, 43.8, 11.2) }
    val reference: suspend (Long?) -> CalibrationReferenceSample? = { sample(now, present) }
    val scope = CoroutineScope(Dispatchers.Unconfined)
    return if (past == null) CalibrationController(app, engine, samples, store, reference, scope)
    else CalibrationController(app, engine, samples, store, reference, scope) { _, at -> asked += at; sample(at, past(at)) }
  }

  @Test fun laRitaraturaSenzaReteAggiornaQuellaDiSeiMesiFa() = runBlocking {
    store.save(saved(now - 180L * 24 * 60 * minute))
    assertTrue(controller().retryPendingEstimate())
    assertEquals(1.0, store.current()!!.biasHpa, 0.2)
    assertNull(store.pendingBurst.first())
    assertEquals(CalibrationOutcome.OK, store.lastOutcome.first())
  }

  @Test fun seNelFrattempoSiETaratoDiNuovoLaRafficaVecchiaSiScarta() = runBlocking {
    store.save(saved(now))
    assertFalse(controller().retryPendingEstimate())
    assertEquals(3.0, store.current()!!.biasHpa, 0.0)
    assertNull(store.pendingBurst.first())
  }

  /** La taratura della raffica porta la data della raffica: e' quella che dice se una piu' nuova la supera. */
  @Test fun laTaraturaRiuscitaSaQuandoSiEMisurato() = runBlocking {
    assertTrue(controller().retryPendingEstimate())
    assertEquals(burst.endedAtMillis, store.current()!!.measuredAtMillis)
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
    assertEquals(listOf(burst.endedAtMillis), asked)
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
