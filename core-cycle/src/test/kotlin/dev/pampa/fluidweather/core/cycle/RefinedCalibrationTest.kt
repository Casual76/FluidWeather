package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.DeviceCalibration
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.cleaning.SeaLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** La taratura si lima solo con letture ridotte alla quota giusta: in montagna inseguirebbe decine di hPa che non sono suoi. */
class RefinedCalibrationTest {
  private val now = 1_781_517_600_000L
  private val record = CalibrationRecord(
    biasHpa = 0.0, confidence = 0.35, calibratedAtMillis = 0L, sampleCount = 600, localMslHpa = 1013.0, referenceMslHpa = 1013.0, altitudeMeters = 60.0,
  )

  private fun day(altitudeUpThere: Double?, there: Double = 900.0): List<PressureSample> = (0..24).map { i ->
    val up = i > 12
    PressureSample(
      timestampMillis = now - (24 - i) * 15 * 60_000L, pressureHpa = 1013.0 / SeaLevel.reduce(1.0, if (up) there else 60.0),
      source = SampleSource.PERIODIC, altitudeMeters = if (up) altitudeUpThere else 60.0, latitude = if (up) 44.2 else 43.8, longitude = 11.2,
      activity = ActivityKind.STILL, activityConfidence = 90,
    )
  }

  private fun refined(samples: List<PressureSample>, at: Long = now) =
    BackgroundCycle.refinedCalibration(record, CleaningPipeline().process(samples, referenceAltitudeMeters = 60.0), 1013.0, at)

  @Test fun `senza la quota del posto la taratura non si tocca`() {
    assertNull(refined(day(null)))
    assertEquals(0.0, refined(day(900.0))!!.biasHpa, 0.05)
    assertNull("ne' con una lettura vecchia", refined(day(900.0), now + 3_600_000L))
    assertNull(BackgroundCycle.refinedCalibration(record, null, 1013.0, now))
    // Una taratura fatta senza quota la prende tutta la prima volta: sette hPa di bias erano i sessanta metri di casa.
    val blind = record.copy(biasHpa = -7.2, altitudeMeters = null)
    val known = BackgroundCycle.refinedCalibration(blind, CleaningPipeline().process(day(60.0).take(13), DeviceCalibration(-7.2), referenceAltitudeMeters = 60.0), 1013.0, now - 3 * 3_600_000L)!!
    assertEquals(60.0, known.altitudeMeters!!, 0.0)
    assertEquals(0.0, known.biasHpa, 0.5)
  }
  /** Il terreno dice la strada e non il piano: la quota si conosce, il numero si mostra, ma la taratura non impara. */
  @Test fun `col terreno la taratura non si tocca`() {
    val terrain = CleaningPipeline().process(
      day(null, there = 120.0), referenceAltitudeMeters = 60.0, referencePlace = 43.8 to 11.2,
      grounds = listOf(GroundPoint(43.8, 11.2, 15.0, 30.0), GroundPoint(44.2, 11.2, 75.0, 30.0)),
    )
    assertEquals(AltitudeSource.TERRAIN, terrain.altitudeSource)
    assertNull(BackgroundCycle.refinedCalibration(record, terrain, 1013.0, now))
  }
}
