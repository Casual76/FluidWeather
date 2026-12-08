package dev.pampa.fluidweather.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata2aPhysicsAndQuantilesTest {

  @Test
  fun `WetBulbTemperature Stull riproduce i punti psicrometrici di riferimento`() {
    // Aria satura (100% RH): Tw ≈ T entro 0.3 °C e mai Tw > T.
    val sat10 = WetBulbTemperature.celsius(10.0, 100.0)!!
    assertEquals(10.0, sat10, 0.35)
    assertTrue("Tw non deve mai superare T a 100% RH", sat10 <= 10.0)
    val satCold = WetBulbTemperature.celsius(0.0, 100.0)!!
    assertTrue("Tw <= T anche a 0 °C 100% RH", satCold <= 0.0)

    // Aria secca fredda (+2 °C, 40% RH): raffreddamento evaporativo porta Tw sotto zero -> neve!
    val drySnow = WetBulbTemperature.celsius(2.0, 40.0)!!
    assertTrue("A +2 °C e 40% RH il bulbo umido deve essere sotto 0 °C (era $drySnow)", drySnow < 0.0)

    // Caldo afoso (30 °C, 80% RH): Tw ~ 27.1 °C.
    val muggy = WetBulbTemperature.celsius(30.0, 80.0)!!
    assertEquals(27.1, muggy, 0.6)

    // Input non finiti -> null fail-closed.
    assertNull(WetBulbTemperature.celsius(Double.NaN, 50.0))
    assertNull(WetBulbTemperature.celsius(15.0, Double.POSITIVE_INFINITY))
  }

  @Test
  fun `SnowLineEstimator distingue quota zero termico da quota neve e fase al suolo`() {
    // Aria secca a 500 m, +2 °C, 40% RH: Tw < 0 °C -> neve umida/secca al suolo e quota neve piu' bassa dello zero termico.
    val dryEst = SnowLineEstimator.estimate(
      temperatureC = 2.0,
      relativeHumidityPercent = 40.0,
      stationAltitudeMeters = 500.0,
      modelFreezingLevelMeters = 900.0,
    )!!
    assertTrue(dryEst.fromModelFreezingLevel)
    assertEquals(900.0, dryEst.freezingLevelMeters, 1e-6)
    assertTrue("Quota neve deve essere significativamente sotto lo zero termico in aria secca", dryEst.snowLineMeters < 600.0)
    assertTrue(dryEst.phaseAtPoint == PrecipitationPhase.WET_SNOW || dryEst.phaseAtPoint == PrecipitationPhase.DRY_SNOW)

    // Aria satura (100% RH): fascia di fusione piu' stretta (~250 m) rispetto ad aria secca.
    val wetEst = SnowLineEstimator.estimate(
      temperatureC = 2.0,
      relativeHumidityPercent = 100.0,
      stationAltitudeMeters = 500.0,
      modelFreezingLevelMeters = 900.0,
    )!!
    assertTrue("In aria satura la quota neve e' piu' alta che in aria secca a parita' di zero termico", wetEst.snowLineMeters > dryEst.snowLineMeters)
    assertEquals(PrecipitationPhase.RAIN, wetEst.phaseAtPoint)

    // Senza zero termico NWP: fallback onesto sul gradiente 6.5 °C/km.
    val fallback = SnowLineEstimator.estimate(
      temperatureC = 13.0,
      relativeHumidityPercent = 70.0,
      stationAltitudeMeters = 100.0,
    )!!
    assertFalse(fallback.fromModelFreezingLevel)
    assertEquals(2100.0, fallback.freezingLevelMeters, 5.0)

    // Inversione termica al suolo sotto zero con strato caldo NWP in quota -> rischio gelicidio.
    assertEquals(
      PrecipitationPhase.FREEZING_RAIN_RISK,
      SnowLineEstimator.classifyPhase(-1.0, -1.5, modelFreezingLevelMeters = 900.0, stationAltitudeMeters = 200.0),
    )
    // Senza strato caldo in quota, -1 °C / Tw -1.5 °C e' neve secca, mai gelicidio.
    assertEquals(
      PrecipitationPhase.DRY_SNOW,
      SnowLineEstimator.classifyPhase(-1.0, -1.5, modelFreezingLevelMeters = 100.0, stationAltitudeMeters = 200.0),
    )
  }

  @Test
  fun `WeightedQuantiles calcola bande P10 P50 P90 ordinate e coerenti con i pesi`() {
    assertNull(WeightedQuantiles.fromMembers(listOf(10.0)))

    val uniform = WeightedQuantiles.fromMembers(listOf(10.0, 12.0, 14.0, 16.0, 18.0))
    assertNotNull(uniform)
    assertEquals(5, uniform!!.sourceCount)
    assertEquals(14.0, uniform.p50, 1e-6)
    assertTrue(uniform.p10 < uniform.p50 && uniform.p50 < uniform.p90)
    assertEquals(uniform.p90 - uniform.p10, uniform.spread, 1e-6)

    // Un modello con peso dominante 0.85 sposta P50 verso il proprio valore.
    val weighted = WeightedQuantiles.fromContributions(
      listOf(
        Contribution("strong", weight = 0.85, value = 20.0),
        Contribution("weak", weight = 0.15, value = 10.0),
      ),
    )!!
    assertTrue("P50 deve avvicinarsi al modello dominante", weighted.p50 > 18.0)
    assertTrue(weighted.p10 <= weighted.p50 && weighted.p50 <= weighted.p90)
  }
}
