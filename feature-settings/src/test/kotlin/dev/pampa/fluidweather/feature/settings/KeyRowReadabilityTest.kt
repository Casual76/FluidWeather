package dev.pampa.fluidweather.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Una chiave salvata ha accanto «Rimuovi»: il resto della pagina lo guarda `SettingsReadabilityTest`, in app, senza chiavi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyRowReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun reads() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
          Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer)) {
            for (saved in listOf(true, false)) KeyRow("OpenWeatherMap", "un'opinione globale in più, con la chiave dell'utente", saved, onSave = {}, onRequestRemove = {})
          }
        }
      }
    }
    compose.waitForIdle()
    compose.activity.shoot("impostazioni-chiave-it-${(compose.activity.resources.configuration.fontScale * 100).toInt()}")
    assertEquals("Scritte che non si leggono intere", "", (compose.unreadableTexts() + compose.badlySpoken()).joinToString("\n"))
  }

  @Test fun `una chiave salvata si legge intera`() = reads()
  @Test @Config(fontScale = 1.15f) fun `anche col testo appena piu' grande`() = reads()
  @Test @Config(fontScale = 1.3f) fun `anche col testo grande`() = reads()
  @Test @Config(fontScale = 2f) fun `anche col testo doppio`() = reads()
}
