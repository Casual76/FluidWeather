package dev.pampa.fluidweather.readability

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.StartupHeld
import dev.pampa.fluidweather.StartupHeldScreen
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

/** 2.2.1 · La pagina che dice perche' l'app non si apre ancora, al posto di quella vuota. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StartupHeldReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun reads(held: StartupHeld) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true), systemBars = false) {
        StartupHeldScreen(held, onOpenStore = {})
      }
    }
    compose.waitForIdle()
    compose.activity.shoot("avvio-fermo-${held.name.lowercase()}-${(compose.activity.resources.configuration.fontScale * 100).toInt()}")
    assertEquals("", (compose.unreadableTexts() + compose.badlySpoken()).joinToString("\n"))
  }

  @Test fun `l'uscita da remoto si legge intera`() = reads(StartupHeld.RemoteExit)
  @Test @Config(fontScale = 2f) fun `anche col testo doppio`() = reads(StartupHeld.RemoteExit)
  @Test fun `il disco che non risponde si legge intero`() = reads(StartupHeld.Storage)
}
