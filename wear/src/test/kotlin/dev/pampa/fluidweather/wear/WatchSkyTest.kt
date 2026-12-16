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

  @Test fun noonAndMidnightLeaveRoomForTimeAndHeading() {
    for (night in listOf(false, true)) {
      val body = sky(WeatherKind.CLEAR, night)!!.body
      assertTrue(body.x < 0.26f || body.x > 0.74f)
      assertTrue(body.y in 0.17f..0.23f)
      assertTrue(kotlin.math.hypot(body.x - 0.5f, body.y - 0.5f) + 0.046f < 0.5f)
    }
  }

  @Test fun blueDaylightStaysBrightAndNightNeedsNoVeil() {
    val day = sky(WeatherKind.CLEAR, false)!!.state
    val raw = SkyPalette.sky(day).stops[1].second
    val blue = watchSkyScrim(day).first().second.compositeOver(raw)
    // A un terzo del cielo si conserva almeno metà della luce del blu originale e la sua saturazione.
    assertTrue("$blue", blue.luminance() >= raw.luminance() * 0.5f)
    assertTrue((blue.blue - blue.red) / blue.blue >= 0.65f)
    assertTrue(watchSkyScrim(sky(WeatherKind.CLEAR, true)!!.state).all { it.second.alpha == 0f })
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

  @Test fun contrastAcrossAllSkiesAndPhases() {
    val base = fluidWearColorScheme(fluidColorScheme(FluidWearDefaults.settings, isDark = true))
    val colors = watchSkyColors(base)
    val ink = listOf(colors.primary, colors.onSurface, colors.onSurfaceVariant, colors.onBackground, colors.error)
    val failures = mutableListOf<String>()
    for (kind in WeatherKind.entries - WeatherKind.UNKNOWN) {
      for (phase in DayPhase.entries) {
        val state = SkyState(phase, kind, null)
        val sky = SkyPalette.sky(state)
        val rain = LiveSkyPrecipitationPolicy.forScene(state)
        val tint = LiveSkyTinting.of(sky, state, rain)
        val veil = watchSkyScrim(state)
        var minimum = Float.MAX_VALUE
        var worst = ""
        fun check(y: Float, color: Color, alpha: Float) {
          val background = Color.Black.copy(alpha = alpha).compositeOver(color)
          val opacity = if (y >= 0.85f) 0.53f else 1f
          for (text in ink + colors.onSurfaceVariant.copy(alpha = opacity)) {
            val ratio = (text.compositeOver(background).luminance() + 0.05f) / (background.luminance() + 0.05f)
            if (ratio < minimum) {
              minimum = ratio
              worst = "$y $color ${text.alpha}"
            }
          }
        }
        for (i in 0..100) {
          val y = i / 100f
          val index = sky.stops.indexOfLast { it.first <= y }.coerceAtMost(3)
          val (lo, a) = sky.stops[index]
          val (hi, b) = sky.stops[index + 1]
          fun mix(x: Float, z: Float) = x + (z - x) * ((y - lo) / (hi - lo))
          val gradient = Color(mix(a.red, b.red), mix(a.green, b.green), mix(a.blue, b.blue))
          val below = veil.firstOrNull { it.first >= y } ?: veil.last()
          val above = veil.lastOrNull { it.first <= y } ?: veil.first()
          val t = if (below == above) 0f else (y - above.first) / (below.first - above.first)
          val alpha = above.second.alpha + (below.second.alpha - above.second.alpha) * t
          val backgrounds = mutableListOf(gradient)
          if (kind == WeatherKind.FOG) backgrounds += tint.haze
          else if (kind != WeatherKind.CLEAR && y < 0.64f) {
            val factor = LiveSkyTinting.headerCloudPeak(tint) / LiveSkyTinting.canvasHeaderCloudPeak(sky)
            val lit = tint.cloudLit
            backgrounds += listOf(sky.cloudShadow, lit, Color(lit.red * factor, lit.green * factor, lit.blue * factor))
          }
          for (source in backgrounds) {
            check(y, source, alpha)
            if (rain.intensity > 0f) {
              var wet = tint.haze.copy(alpha = 1.25f * tint.hazeAmount).compositeOver(source)
              if (rain.snow < 1f) wet = tint.drop.copy(alpha = 0.20f).compositeOver(wet)
              if (rain.snow > 0f) wet = Color.White.copy(alpha = 0.35f).compositeOver(wet)
              check(y, wet, alpha)
            }
          }
        }
        println("Cielo $kind $phase $minimum $worst")
        if (minimum < 4.5f) failures += "$kind $phase $minimum $worst"
      }
    }
    assertTrue(failures.joinToString("\n"), failures.isEmpty())
  }
}
