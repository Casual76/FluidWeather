package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.fluidweather.core.ui.icons.AcUnit
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.BlurOn
import dev.pampa.fluidweather.core.ui.icons.Dehaze
import dev.pampa.fluidweather.core.ui.icons.FilterDrama
import dev.pampa.fluidweather.core.ui.icons.Grain
import dev.pampa.fluidweather.core.ui.icons.Hail
import dev.pampa.fluidweather.core.ui.icons.Help
import dev.pampa.fluidweather.core.ui.icons.Navigation
import dev.pampa.fluidweather.core.ui.icons.NightsStay
import dev.pampa.fluidweather.core.ui.icons.PartlyCloudyDay
import dev.pampa.fluidweather.core.ui.icons.Radar
import dev.pampa.fluidweather.core.ui.icons.RateReview
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.Thunderstorm
import dev.pampa.fluidweather.core.ui.icons.Umbrella
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.icons.WbTwilight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherIconsTest {

  @Test
  fun `tutte le 18 icone meteo peso 500 hanno viewport 24x24, tracciati validi e cache stabile`() {
    val icons = listOf(
      FluidIcons::AcUnit,
      FluidIcons::Air,
      FluidIcons::BlurOn,
      FluidIcons::Dehaze,
      FluidIcons::FilterDrama,
      FluidIcons::Grain,
      FluidIcons::Hail,
      FluidIcons::Help,
      FluidIcons::Navigation,
      FluidIcons::NightsStay,
      FluidIcons::PartlyCloudyDay,
      FluidIcons::Radar,
      FluidIcons::RateReview,
      FluidIcons::Thermostat,
      FluidIcons::Thunderstorm,
      FluidIcons::Umbrella,
      FluidIcons::WaterDrop,
      FluidIcons::WbTwilight,
    )
    assertEquals(18, icons.size)
    icons.forEach { getter ->
      val first = getter.get()
      val second = getter.get()
      assertSame("${first.name} deve essere cachata", first, second)
      assertEquals(24.dp, first.defaultWidth)
      assertEquals(24.dp, first.defaultHeight)
      assertEquals(24f, first.viewportWidth, 0f)
      assertEquals(24f, first.viewportHeight, 0f)
      assertTrue("${first.name} deve contenere almeno un tracciato", first.root.size > 0)
    }
  }
}
