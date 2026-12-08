package dev.pampa.fluidweather.nowcast

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.acquisition.AggregatedPoint
import dev.pampa.fluidweather.nowcast.cleaning.BarometricDynamics
import dev.pampa.fluidweather.nowcast.cleaning.BarometricRegime
import dev.pampa.fluidweather.nowcast.cleaning.CleanPoint
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.cleaning.MonotonicTime
import dev.pampa.fluidweather.nowcast.cleaning.OrographicForcing
import dev.pampa.fluidweather.nowcast.cleaning.RejectionReason
import dev.pampa.fluidweather.nowcast.cleaning.SampleScreener
import dev.pampa.fluidweather.nowcast.scoring.ProperScores
import dev.pampa.fluidweather.nowcast.tide.TideSource
import dev.pampa.fluidweather.nowcast.tide.ZeroTide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata2aBarometerAndScoresTest {

  private val t0 = 1_781_510_400_000L
  private val min = 60_000L
  private val hour = 3_600_000L

  @Test
  fun `MonotonicTime protegge dt da salti wall-clock NTP e distingue sempre un riavvio`() {
    val mono0 = 30 * 60 * 1_000_000_000L // 30 min dal boot
    val mono1 = mono0 + 15 * 60 * 1_000_000_000L // +15 min reali (45 min dal boot)

    // Stesso boot (bootCount=5) + salto NTP in avanti di +1h -> dt effettivo deve restare 15 min!
    val dtSameBoot = MonotonicTime.effectiveDeltaMillis(
      previousWallMillis = t0,
      currentWallMillis = t0 + 75 * min,
      previousMonoNanos = mono0,
      currentMonoNanos = mono1,
      previousBootCount = 5,
      currentBootCount = 5,
    )
    assertEquals(15 * min, dtSameBoot)

    // Caso P1-1: telefono spento 2 h e riacceso (bootCount 5 -> 6), nuovo uptime 45 min > vecchio 30 min!
    // Non deve MAI comprimere 2h45m a 15 min.
    val dtPowerOffReboot = MonotonicTime.effectiveDeltaMillis(
      previousWallMillis = t0,
      currentWallMillis = t0 + 165 * min,
      previousMonoNanos = mono0,
      currentMonoNanos = mono1,
      previousBootCount = 5,
      currentBootCount = 6,
    )
    assertEquals(165 * min, dtPowerOffReboot)

    // Anche senza bootCount (dati legacy), se il boot stimato del nuovo campione cade dopo il precedente -> wallDelta.
    val dtPowerOffNoBootCount = MonotonicTime.effectiveDeltaMillis(
      previousWallMillis = t0,
      currentWallMillis = t0 + 165 * min,
      previousMonoNanos = mono0,
      currentMonoNanos = mono1,
      previousBootCount = null,
      currentBootCount = null,
    )
    assertEquals(165 * min, dtPowerOffNoBootCount)

    // Riavvio con mono1 < mono0: ripiega sul delta wall-clock.
    val dtReboot = MonotonicTime.effectiveDeltaMillis(
      previousWallMillis = t0,
      currentWallMillis = t0 + 30 * min,
      previousMonoNanos = mono1,
      currentMonoNanos = 5_000_000_000L,
    )
    assertEquals(30 * min, dtReboot)
  }

  @Test
  fun `SampleScreener ignora GPS indoor e jitter vAcc, ma blocca ascensore preciso e treno`() {
    val screener = SampleScreener()
    val pts = listOf(
      AggregatedPoint(t0, 1013.0, 0.02, 10, altitudeMeters = 50.0, latitude = 43.77, longitude = 11.25, activity = ActivityKind.STILL, activityConfidence = 90, source = SampleSource.PERIODIC, verticalAccuracyMeters = 4.0),
      // Fix indoor rumoroso (+45 m ma errore verticale dichiarato 40 m): NON deve causare falso scarto ne' accecare lo screener!
      AggregatedPoint(t0 + 5_000L, 1013.0, 0.02, 10, altitudeMeters = 95.0, latitude = 43.77, longitude = 11.25, activity = ActivityKind.STILL, activityConfidence = 90, source = SampleSource.PERIODIC, verticalAccuracyMeters = 40.0),
      // Jitter GPS (+10 m in 10 s con vAcc=12 m -> 2*sigma = ~25 m): NON deve scattare come falso ascensore!
      AggregatedPoint(t0 + 10_000L, 1013.0, 0.02, 10, altitudeMeters = 60.0, latitude = 43.77, longitude = 11.25, activity = ActivityKind.STILL, activityConfidence = 90, source = SampleSource.PERIODIC, verticalAccuracyMeters = 12.0),
      // Nuovo fix preciso a 52 m (vAcc=3 m) 60 s dopo, seguito da ascensore vero (+18 m in 15 s, vAcc=3 m -> 2*sigma=8.5 m): scartato!
      AggregatedPoint(t0 + 70_000L, 1013.0, 0.02, 10, altitudeMeters = 52.0, latitude = 43.77, longitude = 11.25, activity = ActivityKind.STILL, activityConfidence = 90, source = SampleSource.PERIODIC, verticalAccuracyMeters = 3.0),
      AggregatedPoint(t0 + 85_000L, 1011.0, 0.02, 10, altitudeMeters = 70.0, latitude = 43.77, longitude = 11.25, activity = ActivityKind.STILL, activityConfidence = 90, source = SampleSource.PERIODIC, verticalAccuracyMeters = 3.0),
      // Treno senza ActivityRecognition (UNKNOWN ma velocita' 15 m/s = 54 km/h): scartato come VEHICLE!
      AggregatedPoint(t0 + 5 * min, 1012.8, 0.02, 10, altitudeMeters = 53.0, latitude = 43.78, longitude = 11.26, activity = ActivityKind.UNKNOWN, activityConfidence = null, source = SampleSource.PERIODIC, verticalAccuracyMeters = 5.0, speedMetersPerSecond = 15.0),
    )

    val result = screener.screen(pts)
    assertEquals(4, result.accepted.size)
    assertEquals(2, result.rejected.size)
    assertEquals(RejectionReason.ALTITUDE_CHANGE, result.rejected[0].reason)
    assertEquals(RejectionReason.VEHICLE, result.rejected[1].reason)
  }

  @Test
  fun `CleaningPipeline mantiene la pendenza corretta su salto NTP e rispetta allowWindowTideFit=false`() {
    val pipeline = CleaningPipeline()
    val monoBase = 500_000_000_000L
    // Calo lineare di -1.0 hPa/h su 4 ore (ogni 15 min), ma a meta' il wall-clock salta in avanti di +1 ora nello stesso boot!
    val samples = (0..16).map { idx ->
      val realMinutes = idx * 15L
      val wallJump = if (idx >= 8) 60L * min else 0L
      val pressure = 1015.0 - 1.0 * (realMinutes / 60.0)
      PressureSample(
        timestampMillis = t0 + realMinutes * min + wallJump,
        pressureHpa = pressure,
        source = SampleSource.PERIODIC,
        altitudeMeters = 50.0,
        latitude = 43.77,
        longitude = 11.25,
        elapsedRealtimeNanos = monoBase + realMinutes * 60L * 1_000_000_000L,
        bootCount = 7,
        verticalAccuracyMeters = 4.0,
      )
    }
    val res = pipeline.process(samples, allowWindowTideFit = false)
    assertNotNull(res.dynamics)
    assertTrue("Deve aver rilevato e corretto almeno 1 salto wall-clock", res.dynamics!!.clockJumpCorrectedCount >= 1)
    // Con la correzione monotona, la pendenza 3h e' vicina a -1.0 hPa/h (invece di schiacciarsi per l'ora finta).
    assertEquals(-1.0, res.dynamics!!.slope3hHpaPerHour!!, 0.35)
    assertEquals(TideSource.CLIMATOLOGICAL, res.tide.source)
  }

  @Test
  fun `BarometricDynamics riconosce fronte in accelerazione, passaggio minimo e isola i levelStep`() {
    // Curva parabolica verso il basso: P(t) = 1015 - 0.1*t - 0.35*t^2 su 4 ore -> pendenza negativa crescente -> ACCELERATING_FALL.
    val accelPoints = (0..16).map { i ->
      val h = i * 0.25
      CleanPoint(
        timestampMillis = t0 + (h * hour).toLong(),
        stationPressureHpa = 1015.0 - 0.1 * h - 0.35 * h * h,
        seaLevelPressureHpa = 1015.0 - 0.1 * h - 0.35 * h * h,
        noiseSigmaHpa = 0.05,
        altitudeMeters = 0.0,
        latitude = 43.77,
        longitude = 11.25,
      )
    }
    val accelDyn = BarometricDynamics.compute(accelPoints, ZeroTide)!!
    assertTrue("Curvatura deve essere fortemente negativa (era ${accelDyn.curvatureHpaPerHour2})", accelDyn.curvatureHpaPerHour2!! < -0.35)
    assertEquals(BarometricRegime.ACCELERATING_FALL, accelDyn.regime)

    // Un gradino di +6 hPa a meta' serie (cambio piano) non deve sporcare le pendenze del segmento nuovo (stabile).
    val steppedPoints = (0..16).map { i ->
      val h = i * 0.25
      val isStep = i == 8
      val p = if (i < 8) 1008.0 else 1014.0
      CleanPoint(
        timestampMillis = t0 + (h * hour).toLong(),
        stationPressureHpa = p,
        seaLevelPressureHpa = p,
        noiseSigmaHpa = 0.05,
        altitudeMeters = 0.0,
        latitude = 43.77,
        longitude = 11.25,
        levelStep = isStep,
      )
    }
    val steppedDyn = BarometricDynamics.compute(steppedPoints, ZeroTide)!!
    assertEquals(9, steppedDyn.segmentPointCount)
    assertEquals(0.0, steppedDyn.slopeShortHpaPerHour!!, 1e-6)
    assertEquals(BarometricRegime.STEADY, steppedDyn.regime)

    // Orografia: vento da Sud-Ovest (225°) contro versante esposto a Sud-Ovest (225°) -> sollevamento positivo;
    // vento da Nord-Est (45°) sullo stesso versante -> subsidenza negativa (foehn).
    val upslope = OrographicForcing.verticalVelocityMps(36.0, 225.0, 225.0, 0.10)!!
    val downslope = OrographicForcing.verticalVelocityMps(36.0, 45.0, 225.0, 0.10)!!
    assertEquals(1.0, upslope, 1e-6)
    assertEquals(-1.0, downslope, 1e-6)
  }

  @Test
  fun `ProperScores pinballLoss e CRPS premiano bande calibrate rispetto a stime sbilanciate`() {
    assertEquals(0.0, ProperScores.pinballLoss(0.5, 10.0, 10.0), 1e-9)
    // Sottostimare P90 costa 0.9 * errore, sovrastimarlo solo 0.1 * errore.
    assertEquals(0.9, ProperScores.pinballLoss(0.9, 9.0, 10.0), 1e-9)
    assertEquals(0.1, ProperScores.pinballLoss(0.9, 11.0, 10.0), 1e-9)

    // CRPS ensemble con 1 membro coincide esattamente col MAE.
    assertEquals(2.5, ProperScores.crpsEnsemble(listOf(12.5), 10.0), 1e-9)

    // Un ensemble calibrato attorno alla verita' batte una previsione deterministica sbagliata.
    val ensembleCrps = ProperScores.crpsEnsemble(listOf(9.0, 10.0, 11.0, 12.0), 10.5)
    val detCrps = ProperScores.crpsEnsemble(listOf(13.0), 10.5)
    assertTrue("Ensemble ($ensembleCrps) deve battere deterministico sbagliato ($detCrps)", ensembleCrps < detCrps)

    val qGood = ProperScores.crpsFromQuantiles(8.0, 10.0, 12.0, 10.2)
    val qBad = ProperScores.crpsFromQuantiles(14.0, 16.0, 18.0, 10.2)
    assertTrue(qGood < qBad)
  }
}
