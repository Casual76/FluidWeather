package dev.pampa.fluidweather.core.ui

import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import androidx.compose.ui.graphics.Color
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata1aCoreUiTest {

  @Test
  fun `SceneBudgetPolicy scala 30 a 20 a 15 fps fino a statico in base a calore, batteria e moto ridotto`() {
    val auto = AppearanceSettings(autoGlass = true, reduceOnPowerSave = true)

    val nominal = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, FluidConditions(known = true))
    assertEquals(SceneQuality.FULL, nominal.quality)
    assertEquals(SceneBudgetPolicy.FPS_30_MILLIS, nominal.frameIntervalMillis)
    assertEquals(SceneThrottleReason.NONE, nominal.reason)
    assertEquals(GlassLevel.FULL, nominal.glassLevel)

    val fair = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, FluidConditions(thermal = FluidThermal.Fair, known = true))
    assertEquals(SceneBudgetPolicy.FPS_20_MILLIS, fair.frameIntervalMillis)
    assertEquals(SceneThrottleReason.THERMAL_FAIR, fair.reason)

    val serious = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, FluidConditions(thermal = FluidThermal.Serious, known = true))
    assertEquals(SceneQuality.REDUCED, serious.quality)
    assertEquals(SceneBudgetPolicy.FPS_15_MILLIS, serious.frameIntervalMillis)
    assertEquals(GlassLevel.REDUCED, serious.glassLevel)
    assertEquals(SceneThrottleReason.THERMAL_SERIOUS, serious.reason)

    val critical = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, FluidConditions(thermal = FluidThermal.Critical, known = true))
    assertEquals(SceneQuality.STATIC, critical.quality)
    assertEquals(0L, critical.frameIntervalMillis)
    assertEquals(GlassLevel.OFF, critical.glassLevel)
    assertEquals(SceneThrottleReason.THERMAL_CRITICAL, critical.reason)

    val powerSave = SceneBudgetPolicy.resolve(auto, GlassLevel.FULL, FluidConditions(powerSave = true, charging = true, known = true))
    assertEquals(SceneQuality.REDUCED, powerSave.quality)
    assertEquals(SceneBudgetPolicy.FPS_15_MILLIS, powerSave.frameIntervalMillis)
    assertEquals(GlassLevel.REDUCED, powerSave.glassLevel)
    assertEquals(SceneThrottleReason.POWER_SAVE, powerSave.reason)

    val reducedMotion = SceneBudgetPolicy.resolve(
      auto,
      GlassLevel.FULL,
      FluidConditions(known = true),
      decorativeMotionAllowed = false,
    )
    assertEquals(SceneQuality.FULL, reducedMotion.quality)
    assertEquals(0L, reducedMotion.frameIntervalMillis)
    assertEquals(0, reducedMotion.targetFps)
    assertEquals(GlassLevel.FULL, reducedMotion.glassLevel)
    assertEquals(SceneThrottleReason.REDUCED_MOTION, reducedMotion.reason)

    // Con condizioni ancora sconosciute, rispetta il fallback di sistema per il risparmio energetico.
    val unknownPowerSave = SceneBudgetPolicy.resolve(
      auto,
      GlassLevel.FULL,
      FluidConditions.Unknown,
      fallbackPowerSave = true,
    )
    assertEquals(SceneThrottleReason.POWER_SAVE, unknownPowerSave.reason)
    assertEquals(SceneBudgetPolicy.FPS_15_MILLIS, unknownPowerSave.frameIntervalMillis)
  }

  @Test
  fun `SkyPalette atAltitude transisce con continuita' da notte a ora blu, cintura di Venere, ora d'oro e giorno`() {
    val night = SkyPalette.atAltitude(-15.0, WeatherKind.CLEAR, 5.0)
    val blueHour = SkyPalette.atAltitude(-6.0, WeatherKind.CLEAR, 5.0)
    val beltDusk = SkyPalette.atAltitude(-1.0, WeatherKind.CLEAR, 5.0, morning = false)
    val beltDawn = SkyPalette.atAltitude(-1.0, WeatherKind.CLEAR, 5.0, morning = true)
    val goldenHour = SkyPalette.atAltitude(5.0, WeatherKind.CLEAR, 5.0)
    val noon = SkyPalette.atAltitude(45.0, WeatherKind.CLEAR, 5.0)

    assertEquals(DayPhase.NIGHT, night.phase)
    assertEquals(DayPhase.DAY, noon.phase)
    assertTrue("Stelle piene di notte", night.starAlpha > blueHour.starAlpha)
    assertTrue("Prime stelle presenti nell'ora blu", blueHour.starAlpha > 0.05f)
    assertEquals(0f, goldenHour.starAlpha, 1e-6f)
    assertEquals(0f, noon.starAlpha, 1e-6f)
    assertNotEquals("Alba e tramonto hanno sfumature distinte", beltDawn.stops.last().second, beltDusk.stops.last().second)

    // Continuita' attorno all'orizzonte (0°): nessun salto cromatico brusco fra -0.5° e +0.5°.
    val below = SkyPalette.atAltitude(-0.5, WeatherKind.CLEAR, 5.0)
    val above = SkyPalette.atAltitude(0.5, WeatherKind.CLEAR, 5.0)
    for (i in below.stops.indices) {
      val a = below.stops[i].second
      val b = above.stops[i].second
      assertTrue(abs(a.red - b.red) < 0.15f)
      assertTrue(abs(a.green - b.green) < 0.15f)
      assertTrue(abs(a.blue - b.blue) < 0.15f)
    }

    // SkyState con sunAltitudeDegrees instrada correttamente su atAltitude().
    val fromState = SkyPalette.sky(SkyState(DayPhase.DAY, WeatherKind.CLEAR, 5.0, sunAltitudeDegrees = 5.0, solarMorning = false))
    assertEquals(goldenHour.stops, fromState.stops)

    // NaN non deve mai rompere il cielo.
    val nanSafe = SkyPalette.atAltitude(Double.NaN, WeatherKind.CLEAR, 5.0)
    assertEquals(noon.stops, nanSafe.stops)
  }

  @Test
  fun `monotoneCubicTangents di Fritsch-Carlson impedisce rimbalzi su gradini e pianerottoli`() {
    val xs = floatArrayOf(0f, 10f, 20f, 30f, 40f, 50f)
    val ys = floatArrayOf(100f, 100f, 20f, 20f, 20f, 80f)
    val m = Charts.monotoneCubicTangents(xs, ys)

    // Sui segmenti piatti (0..1, 2..3, 3..4) entrambe le tangenti devono essere zero -> zero overshoot!
    assertEquals(0f, m[0], 1e-5f)
    assertEquals(0f, m[1], 1e-5f)
    assertEquals(0f, m[2], 1e-5f)
    assertEquals(0f, m[3], 1e-5f)
    assertEquals(0f, m[4], 1e-5f)

    // Su qualunque segmento non piatto, norma (alpha, beta) <= 3.0 garantisce monotonia cubica.
    for (i in 0 until xs.size - 1) {
      val d = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i])
      if (abs(d) > 1e-6f) {
        assertTrue(hypot(m[i] / d, m[i + 1] / d) <= 3.0001f)
      }
    }
  }

  @Test
  fun `WeatherColors copre tutte le bande AQI, UV e allerte senza eccezioni`() {
    AqiBand.entries.forEach { band -> assertTrue(WeatherColors.aqi(band).alpha == 1f) }
    assertEquals(WeatherColors.Positive, WeatherColors.uv(1.0))
    assertEquals(WeatherColors.Warning, WeatherColors.uv(4.0))
    assertEquals(WeatherColors.AlertHigh, WeatherColors.uv(7.0))
    assertEquals(WeatherColors.Danger, WeatherColors.uv(9.0))
    assertEquals(WeatherColors.Extreme, WeatherColors.uv(11.5))
    assertEquals(WeatherColors.Positive, WeatherColors.uv(Double.NaN))
    // Giallo, arancione e rosso di Meteoalarm: prima la rossa era magenta, l'arancione rossa e chi non diceva
    // la gravita' azzurro pioggia.
    assertEquals(Color(0xFFFF6961), WeatherColors.alertLevel(OfficialAlertLevel.RED))
    assertEquals(Color(0xFFFF9F0A), WeatherColors.alertLevel(OfficialAlertLevel.ORANGE))
    assertEquals(Color(0xFFFFD60A), WeatherColors.alertLevel(OfficialAlertLevel.YELLOW))
  }
}
