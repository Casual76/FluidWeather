package dev.pampa.fluidweather.feature.benchmark

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.weather.DailyError
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La curva dell'errore di una fonte: un errore quasi uguale tutti i giorni deve sembrare uguale, non un'altalena. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ErrorCurveTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun startsFromZero() {
    val language = Locale.getDefault()
    Locale.setDefault(Locale.ITALY)
    try {
      val errors = listOf(1.1, 1.2, 1.1, 1.3, 1.2, 1.2, 1.1, 1.2, 1.3, 1.2, 1.1, 1.2)
      compose.setContent {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
          CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
            Column(Modifier.fillMaxSize().background(BlackSheetColor).padding(20.dp)) {
              // Due giorni senza verifiche, in mezzo.
              ErrorCurve(errors.mapIndexed { i, mae -> DailyError(20_800L + if (i < 6) i else i + 2, mae, 40) }, FusionVariables.TEMPERATURE, "Open-Meteo, temperatura")
            }
          }
        }
      }
      compose.waitForIdle()
      compose.activity.shoot("fonti-${(compose.activity.resources.configuration.fontScale * 100).toInt()}")
      assertTrue("l'asse comincia da zero", compose.onAllNodesWithText("0,0°", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
      assertEquals("", compose.unreadableTexts().joinToString("\n"))
    } finally {
      Locale.setDefault(language)
    }
  }

  @Test fun `parte da zero`() = startsFromZero()
  @Test @Config(fontScale = 2f) fun `parte da zero, testo doppio`() = startsFromZero()
}
