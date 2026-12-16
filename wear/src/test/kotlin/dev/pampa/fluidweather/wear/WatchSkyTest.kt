package dev.pampa.fluidweather.wear

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.antigravity.fluidengine.ui.theme.fluidColorScheme
import dev.antigravity.fluidengine.wear.theme.FluidWearDefaults
import dev.antigravity.fluidengine.wear.theme.fluidWearColorScheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.*
import dev.pampa.fluidweather.wear.contract.WatchHour
import org.junit.Assert.*
import org.junit.Test

class WatchSkyTest {
  private fun sky(kind: WeatherKind?, night: Boolean, hours: List<WatchHour> = emptyList()) =
    watchSky(place.copy(current = place.current!!.copy(kind = kind, night = night), hours = hours), now)

  private fun hour(offset: Int, night: Boolean) =
    WatchHour(now + offset * 3_600_000L, WeatherKind.THUNDERSTORM, night, null, 100.0)

  @Test fun missingOrUnknownConditionDoesNotInventClearSkies() {
    assertNull(watchSky(place.copy(current = null), now))
    assertNull(sky(null, true))
    assertNull(sky(WeatherKind.UNKNOWN, false))
  }

  @Test fun currentWinsEvenWhenTheHourlyForecastOrClockDisagrees() {
    for (night in listOf(false, true)) {
      for (kind in WeatherKind.entries - WeatherKind.UNKNOWN) {
        for (hours in listOf(emptyList(), listOf(hour(0, !night)), listOf(hour(1, !night)))) {
          val sky = requireNotNull(sky(kind, night, hours))
          assertEquals(kind, sky.state.forRendering().kind)
          assertNull(sky.state.latitude)
          assertNull(sky.state.longitude)
          assertEquals(night, sky.state.phase == DayPhase.NIGHT)
          assertEquals(if (night) CelestialBody.Kind.MOON else CelestialBody.Kind.SUN, sky.body.kind)
        }
      }
    }
  }

  @Test fun hourlyLightChangesPlaceTheSunLowOnTheCorrectSide() {
    fun day(vararg hours: WatchHour) = sky(WeatherKind.CLEAR, false, hours.toList())!!
    val dawn = day(hour(-1, true), hour(0, false))
    val noon = day(hour(5, false), hour(6, true))
    val dusk = day(hour(0, false), hour(1, true))
    assertEquals(DayPhase.DAWN, dawn.state.phase)
    assertEquals(DayPhase.DAY, noon.state.phase)
    assertEquals(DayPhase.DUSK, dusk.state.phase)
    assertTrue(dawn.body.x < noon.body.x && noon.body.x < dusk.body.x)
    assertTrue(dawn.body.y > noon.body.y && dusk.body.y > noon.body.y)
  }

  @Test fun onlyPrecipitationGetsThirtyFramesAndClearSkiesStayStill() {
    val nominal = FluidConditions()
    for (kind in WeatherKind.entries - WeatherKind.UNKNOWN) {
      val state = sky(kind, false)!!.state
      val expected = when (kind) {
        WeatherKind.CLEAR -> 0L
        WeatherKind.MOSTLY_CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY,
        WeatherKind.FOG -> SceneBudgetPolicy.FPS_15_MILLIS
        else -> SceneBudgetPolicy.FPS_30_MILLIS
      }
      assertEquals(kind.name, expected, watchFrameMillis(state, nominal, true, true))
      assertEquals(0L, watchFrameMillis(state, nominal, false, true))
      assertEquals(0L, watchFrameMillis(state, nominal, true, false))
      for (stop in listOf(FluidConditions.Unknown, nominal.copy(powerSave = true, charging = true),
        nominal.copy(thermal = FluidThermal.Serious), nominal.copy(thermal = FluidThermal.Critical))) {
        assertEquals(0L, watchFrameMillis(state, stop, true, true))
      }
    }
    assertEquals(SceneBudgetPolicy.FPS_20_MILLIS,
      watchFrameMillis(sky(WeatherKind.RAIN, true)!!.state, nominal.copy(thermal = FluidThermal.Fair), true, true))
  }

  @Test fun textContrastEvenUnderTheSunOrAWaterDrop() {
    val base = fluidWearColorScheme(fluidColorScheme(FluidWearDefaults.settings, isDark = true))
    val overSky = watchSkyColors(base)
    var minimum = Float.MAX_VALUE
    var worst = ""
    for (kind in WeatherKind.entries) {
      val colors = if (kind == WeatherKind.UNKNOWN) base else overSky
      val ink = mapOf("onSurface" to colors.onSurface, "onBackground" to colors.onBackground,
        "onSurfaceVariant" to colors.onSurfaceVariant, "primary" to colors.primary, "error" to colors.error)
      for (phase in DayPhase.entries) {
        val state = SkyState(phase, kind, null)
        val sky = SkyPalette.sky(state)
        val tint = LiveSkyTinting.of(sky, state, LiveSkyPrecipitationPolicy.forScene(state))
        // Il bianco limita anche le somme additive della corona, le stelle e i fiocchi.
        val backgrounds = sky.stops.map { it.second } + listOf(tint.cloudLit, tint.cloudShadow,
          tint.haze, tint.drop, SkyPalette.SunCoreHigh, SkyPalette.MoonColor, Color.White)
        for (source in backgrounds) {
          val background = if (kind == WeatherKind.UNKNOWN) base.background else WatchSkyScrim.compositeOver(source)
          fun check(role: String, color: Color, under: Color) {
            val ratio = (color.compositeOver(under).luminance() + 0.05f) / (under.luminance() + 0.05f)
            if (ratio < minimum) {
              minimum = ratio
              worst = "$role $kind $phase $source"
            }
          }
          for ((role, color) in ink) check(role, color, background)
          // Opacità di «Adesso» a 225 dp e della condizione a 192 dp misurate negli scatti R38.
          if (kind != WeatherKind.UNKNOWN) {
            check("primary 225 dp", colors.primary.copy(alpha = 0.74f), background)
            check("onSurfaceVariant 192 dp", colors.onSurfaceVariant.copy(alpha = 0.53f),
              WatchSkyScrim.compositeOver(background))
          }
        }
      }
    }
    println("Contrasto minimo $minimum ($worst)")
    assertTrue("$minimum ($worst)", minimum >= 4.5f)
  }
}
