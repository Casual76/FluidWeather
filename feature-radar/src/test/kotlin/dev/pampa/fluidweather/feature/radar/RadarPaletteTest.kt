package dev.pampa.fluidweather.feature.radar

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.ui.WeatherAccent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * La tavolozza del radar deriva dal vero `FluidTheme` con `WeatherAccent` (chiaro, scuro, AMOLED)
 * e dagli swatch dello stile `FluidMapStyles.Essential`, verificando il contrasto reale del
 * pannello compositato sopra lo sfondo della mappa.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadarPaletteTest {

  @get:Rule
  val compose = createComposeRule()

  private fun capturePalettes(): List<Triple<ThemeMode, Boolean, RadarPalette>> {
    val collected = mutableListOf<Triple<ThemeMode, Boolean, RadarPalette>>()
    compose.setContent {
      for (mode in listOf(ThemeMode.LIGHT, ThemeMode.DARK, ThemeMode.AMOLED)) {
        val dark = mode != ThemeMode.LIGHT
        val amoled = mode == ThemeMode.AMOLED
        FluidTheme(
          settings = EngineSettings(
            themeMode = mode,
            accentMode = AccentMode.BRAND,
            dynamicColorEnabled = false,
          ),
          brand = WeatherAccent.presetFor(null, if (dark) DayPhase.NIGHT else DayPhase.DAY),
          systemBars = false,
        ) {
          val scheme: ColorScheme = MaterialTheme.colorScheme
          val palette = RadarPalette.fromTheme(scheme, dark = dark, amoled = amoled)
          if (collected.none { it.first == mode }) {
            collected += Triple(mode, dark, palette)
          }
        }
      }
    }
    compose.waitForIdle()
    return collected
  }

  @Test
  fun `testo e accento si staccano dal pannello compositato in chiaro, scuro e AMOLED`() {
    val palettes = capturePalettes()
    assertEquals(3, palettes.size)
    for ((mode, _, palette) in palettes) {
      val renderedPanel = palette.panel.compositeOver(palette.ink)
      val textDelta = abs(palette.onPanel.luminance() - renderedPanel.luminance())
      val accentDelta = abs(palette.accent.luminance() - renderedPanel.luminance())
      assertTrue("tema $mode: stacco testo $textDelta troppo poco", textDelta > 0.4f)
      assertTrue("tema $mode: stacco accento $accentDelta troppo poco", accentDelta > 0.15f)
    }
    val light = palettes.first { it.first == ThemeMode.LIGHT }.third
    val dark = palettes.first { it.first == ThemeMode.DARK }.third
    val amoled = palettes.first { it.first == ThemeMode.AMOLED }.third
    assertTrue(light.ink.luminance() > 0.6f)
    assertTrue(dark.ink.luminance() < 0.05f)
    assertEquals(Color.Black, amoled.ink)
  }

  @Test
  fun `la scala dell'attribuzione si ferma a 1,3x come FluidMapAttributionChip`() {
    assertEquals(1.0f, radarAttributionDensity(Density(3f, 1.0f)).fontScale, 1e-6f)
    assertEquals(1.3f, radarAttributionDensity(Density(3f, 1.3f)).fontScale, 1e-6f)
    assertEquals(1.3f, radarAttributionDensity(Density(3f, 2.0f)).fontScale, 1e-6f)
    assertEquals(3.0f, radarAttributionDensity(Density(3f, 2.0f)).density, 1e-6f)
  }
}
