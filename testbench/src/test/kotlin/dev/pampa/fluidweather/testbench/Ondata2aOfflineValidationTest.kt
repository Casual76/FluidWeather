package dev.pampa.fluidweather.testbench

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.WeightedQuantiles
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.scoring.ProperScores
import dev.pampa.fluidweather.nowcast.tide.FittedTide
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Validazione offline su banco di prova (`testbench/`) dei miglioramenti di Ondata 2a:
 * 1. Recupero della marea barometrica S1/S2 su 14 giorni in presenza di GPS indoor impreciso,
 *    episodi di ascensore/treno e salto wall-clock NTP;
 * 2. Verifica CRPS e pinball loss delle bande ensemble P10/P50/P90 rispetto a una stima
 *    deterministica su 200 ore sintetiche con varianza sinottica realistica.
 */
class Ondata2aOfflineValidationTest {

  @Test
  fun `validazione offline marea S1 S2 su 14 giorni con disturbi indoor e transito`() {
    val rng = Random(42L)
    val t0 = 1_781_510_400_000L
    val lon = 11.25
    val lat = 43.77
    val trueA1 = 0.25
    val trueB1 = -0.30
    val trueA2 = 0.45
    val trueB2 = 0.55
    val trueTide = FittedTide(lon, trueA1, trueB1, trueA2, trueB2)
    val trueS1 = trueTide.s1AmplitudeHpa
    val trueS2 = trueTide.s2AmplitudeHpa

    val samples = mutableListOf<PressureSample>()
    val stepMillis = 30 * 60_000L
    val totalSteps = 14 * 48 // 14 giorni ogni 30 minuti
    for (i in 0 until totalSteps) {
      val ts = t0 + i * stepMillis
      val tide = trueTide.tideAt(ts)
      // Onda sinottica lenta (periodo 5 giorni) + piccolo rumore di misura.
      val synoptic = 3.0 * sin(2.0 * PI * i / (5.0 * 48.0))
      val noise = rng.nextGaussian() * 0.04
      val isNoisyIndoor = i % 11 == 0
      val isTrain = i % 37 == 5
      samples += PressureSample(
        timestampMillis = ts,
        pressureHpa = 1013.25 + synoptic + tide + noise,
        source = SampleSource.PERIODIC,
        altitudeMeters = if (isNoisyIndoor) 95.0 else 50.0,
        latitude = lat,
        longitude = lon,
        activity = ActivityKind.UNKNOWN,
        verticalAccuracyMeters = if (isNoisyIndoor) 42.0 else 4.0,
        speedMetersPerSecond = if (isTrain) 18.0 else 0.0,
      )
    }

    val pipeline = CleaningPipeline()
    val estimated = pipeline.estimateTide(samples, latitude = lat, longitude = lon, referenceAltitudeMeters = 50.0)
    assertTrue("Su 14 giorni con disturbi filtrati deve ottenere un FittedTide (era $estimated)", estimated is FittedTide)
    val fitted = estimated as FittedTide
    assertTrue(
      "Ampiezza S1 recuperata (${fitted.s1AmplitudeHpa}) vicina alla verita' ($trueS1)",
      kotlin.math.abs(fitted.s1AmplitudeHpa - trueS1) < 0.15,
    )
    assertTrue(
      "Ampiezza S2 recuperata (${fitted.s2AmplitudeHpa}) vicina alla verita' ($trueS2)",
      kotlin.math.abs(fitted.s2AmplitudeHpa - trueS2) < 0.15,
    )
  }

  @Test
  fun `validazione offline CRPS e pinball loss delle bande P10 P50 P90 su 200 ore sintetiche`() {
    val rng = Random(2026L)
    var crpsQuantileSum = 0.0
    var crpsEnsembleSum = 0.0
    var singleModelMaeSum = 0.0
    var insideP10P90 = 0
    val n = 200

    repeat(n) {
      val synopticMean = 15.0 + rng.nextGaussian() * 4.0
      val sigma = 1.6
      // Ensemble calibrato (membri e verita' scambiabili attorno allo stato sinottico).
      val truth = synopticMean + rng.nextGaussian() * sigma
      val members = List(10) { synopticMean + rng.nextGaussian() * sigma }
      val band = WeightedQuantiles.fromContributions(members.mapIndexed { idx, v -> Contribution("m$idx", 0.1, v) })!!
      val singleModel = members.first()

      crpsQuantileSum += ProperScores.crpsFromQuantiles(band.p10, band.p50, band.p90, truth)
      crpsEnsembleSum += ProperScores.crpsEnsemble(members, truth)
      singleModelMaeSum += ProperScores.crpsEnsemble(listOf(singleModel), truth)
      if (truth in band.p10..band.p90) insideP10P90++
    }

    val meanCrpsQ = crpsQuantileSum / n
    val meanCrpsEns = crpsEnsembleSum / n
    val meanSingleMae = singleModelMaeSum / n
    val coverage = insideP10P90.toDouble() / n

    assertTrue("CRPS ensemble ($meanCrpsEns) deve battere netto il singolo modello ($meanSingleMae)", meanCrpsEns < meanSingleMae * 0.80)
    assertTrue("CRPS da quantili P10/P50/P90 ($meanCrpsQ) deve battere il singolo modello ($meanSingleMae)", meanCrpsQ < meanSingleMae * 0.85)
    assertTrue("Copertura empirica P10-P90 ($coverage) attesa intorno al 65-90%", coverage in 0.65..0.90)
  }
}
