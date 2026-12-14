package dev.pampa.fluidweather.core.ui

import dev.antigravity.fluidengine.ui.fluid.GlassTintMode
import dev.antigravity.fluidengine.ui.fluid.forContrast
import dev.pampa.fluidweather.core.model.GlassLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contratti puri del vetro liquido 4.0 senza throttling su Home e delle curve d'animazione delle
 * icone meteo personalizzate (`AnimatedWeatherIcon`).
 */
class AnimatedWeatherIconTest {

  @Test
  fun glassTileAdaptsResolutionAndResamplingBetweenFullAndReducedLevels() {
    assertEquals(0L, WeatherTileResampleIntervalMillis)
    assertEquals(1f, WeatherTileOptics.backdropResolution, 1e-4f)
    assertEquals(50L, WeatherTileReducedResampleIntervalMillis)
    assertEquals(0.5f, WeatherTileReducedOptics.backdropResolution, 1e-4f)
    assertEquals(GlassTintMode.Neutral, WeatherTileTint.mode)
    // Su contrasto elevato di sistema Android 14+ la tinta passa a Fixed per garantire leggibilita'.
    assertEquals(GlassTintMode.Fixed, WeatherTileTint.forContrast(0.5f).mode)
    // `layerBlock` in R37 forza `backdropScale = 1f`: deve restare null sotto GlassLevel.FULL.
    assertTrue(weatherTileUsesLayerBlock(GlassLevel.FULL, interactive = true))
    assertFalse(weatherTileUsesLayerBlock(GlassLevel.FULL, interactive = false))
    assertFalse(weatherTileUsesLayerBlock(GlassLevel.REDUCED, interactive = true))
    assertFalse(weatherTileUsesLayerBlock(GlassLevel.OFF, interactive = true))
    assertTrue(WeatherTileOptics.pressedDepthBoost > 0f)
    assertTrue(WeatherTileReducedOptics.pressedDepthBoost > 0f)
  }

  @Test
  fun rainFadeEnvelopeFadesInHoldsPlateauAndFadesOutCleanly() {
    assertEquals(0f, rainFadeEnvelope(0f), 1e-4f)
    assertEquals(0f, rainFadeEnvelope(-0.5f), 1e-4f)
    assertTrue(rainFadeEnvelope(0.09f) in 0.45f..0.55f)
    assertEquals(1f, rainFadeEnvelope(0.18f), 1e-4f)
    assertEquals(1f, rainFadeEnvelope(0.50f), 1e-4f)
    assertEquals(1f, rainFadeEnvelope(0.78f), 1e-4f)
    assertTrue(rainFadeEnvelope(0.89f) in 0.45f..0.55f)
    assertEquals(0f, rainFadeEnvelope(1f), 1e-4f)
    assertEquals(0f, rainFadeEnvelope(1.5f), 1e-4f)
  }

  @Test
  fun lightningIntensityProducesBoundedMultiPulseCycle() {
    assertEquals(0f, lightningIntensity(0.0f), 1e-4f)
    assertEquals(1f, lightningIntensity(0.18f), 1e-4f)
    assertEquals(0f, lightningIntensity(0.27f), 1e-4f)
    assertEquals(0.85f, lightningIntensity(0.31f), 1e-4f)
    assertEquals(0f, lightningIntensity(0.50f), 1e-4f)
    assertEquals(0.70f, lightningIntensity(0.69f), 1e-4f)
    assertEquals(0f, lightningIntensity(0.95f), 1e-4f)
    // Wrap-around e fase negativa restano sempre nel dominio [0, 1].
    for (step in -20..120) {
      val v = lightningIntensity(step / 100f)
      assertTrue("Out of bounds lightning intensity $v at step $step", v in 0f..1f)
    }
  }

  @Test
  fun staticPhaseStaysInsideUnitCycle() {
    assertTrue(WEATHER_ICON_STATIC_PHASE in 0f..1f)
  }
}
