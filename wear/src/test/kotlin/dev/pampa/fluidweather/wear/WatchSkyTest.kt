package dev.pampa.fluidweather.wear

import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.*
import dev.pampa.fluidweather.wear.contract.WatchHour
import org.junit.Assert.*
import org.junit.Test

class WatchSkyTest {
  private fun sky(kind: WeatherKind?, night: Boolean, hours: List<WatchHour> = emptyList()) =
    watchSky(weather.copy(location = place.copy(current = place.current!!.copy(kind = kind, night = night), hours = hours)), now)

  private fun hour(offset: Int, night: Boolean) =
    WatchHour(now + offset * 3_600_000L, WeatherKind.THUNDERSTORM, night, null, 100.0)

  @Test fun missingOrUnknownConditionDoesNotInventClearSkies() {
    assertNull(watchSky(weather.copy(location = place.copy(current = null)), now))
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
      val top = now - (if (night) 14 else 2) * 3_600_000L - 1_800_000L
      val body = watchSky(weather.copy(generatedAtMillis = top, location = place.copy(
        current = place.current!!.copy(kind = WeatherKind.CLEAR, night = night), hours = emptyList())), top)!!.body
      assertTrue(body.x < 0.26f || body.x > 0.74f)
      assertTrue(body.y in 0.17f..0.23f)
      assertTrue(kotlin.math.hypot(body.x - 0.5f, body.y - 0.5f) + 0.046f < 0.5f)
    }
  }

  @Test fun blueDaylightStaysBrightAndNightStaysAsItIs() {
    val day = sky(WeatherKind.CLEAR, false)!!
    val raw = SkyPalette.sky(day.state).stops[1].second
    val blue = watchSkyScrim(day).first { it.first >= 0.3f }.second.compositeOver(raw)
    // A un terzo del cielo si conserva almeno metà della luce del blu originale e la sua saturazione.
    assertTrue("$blue", blue.luminance() >= raw.luminance() * 0.5f)
    assertTrue((blue.blue - blue.red) / blue.blue >= 0.65f)
    assertTrue(watchSkyScrim(sky(WeatherKind.CLEAR, true)!!).all { it.second.alpha < 0.05f })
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
}
