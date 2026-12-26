package dev.pampa.fluidweather.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import dev.pampa.fluidweather.core.data.ProviderKeysStatus
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

  private fun reads(name: String = "impostazioni-chiave", content: @Composable () -> Unit = { keyRows() }) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
          // Il margine della pagina (`FluidScreen`): nell'app righe e avvisi sono larghi cosi'.
          Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 20.dp)) {
            content()
          }
        }
      }
    }
    compose.waitForIdle()
    compose.activity.shoot("$name-it-${(compose.activity.resources.configuration.fontScale * 100).toInt()}")
    assertEquals("Scritte che non si leggono intere", "", (compose.unreadableTexts() + compose.badlySpoken()).joinToString("\n"))
  }

  @Composable
  private fun keyRows() {
    for (saved in listOf(true, false)) KeyRow("OpenWeatherMap", "un'opinione globale in più, con la chiave dell'utente", saved, onSave = {}, onRequestRemove = {})
  }

  /** 2.2.1 · Le chiavi che non si aprono e quelle rovinate, una sotto l'altra. */
  private fun troubleReads() {
    reads("impostazioni-chiavi-guasto") {
      for (status in listOf(ProviderKeysStatus.Unreadable, ProviderKeysStatus.Unwritable, ProviderKeysStatus.Damaged)) {
        KeysTroubleGroup(status, onRetry = {}, onRemoveAll = {}, onUnderstood = {})
      }
      KeyRow("OpenWeatherMap", "un'opinione globale in più, con la chiave dell'utente", saved = false, onSave = {}, onRequestRemove = {},
        unknown = compose.activity.getString(R.string.prov_key_unreadable))
    }
    // I tasti ci sono tutti, e ognuno sta sotto la spiegazione del suo avviso.
    fun written(id: Int) = compose.onAllNodesWithText(compose.activity.getString(id), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
    val (closed, refused, lost) = listOf(R.string.prov_keys_closed_desc, R.string.prov_keys_refused_desc, R.string.prov_keys_lost_desc).map { written(it).single() }
    val retry = written(R.string.common_retry)
    val remove = written(R.string.prov_keys_closed_remove)
    val understood = written(R.string.tut_ok)
    assertEquals(listOf(2, 2, 1), listOf(retry.size, remove.size, understood.size))
    for ((text, button) in listOf(closed to retry[0], closed to remove[0], refused to retry[1], refused to remove[1], lost to understood[0])) {
      assertTrue("un tasto a ${button.top} sta sopra la spiegazione, che finisce a ${text.bottom}", button.top >= text.bottom)
    }
  }

  @Test fun `una chiave salvata si legge intera`() = reads()
  @Test @Config(fontScale = 1.15f) fun `anche col testo appena piu' grande`() = reads()
  @Test @Config(fontScale = 1.3f) fun `anche col testo grande`() = reads()
  @Test @Config(fontScale = 2f) fun `anche col testo doppio`() = reads()

  // Uno sotto l'altro non ci stanno in uno schermo: qui e' piu' alto, nell'app la pagina scorre.
  @Test @Config(qualifiers = TALL) fun `gli avvisi sulle chiavi si leggono interi`() = troubleReads()
  @Test @Config(qualifiers = TALL, fontScale = 1.3f) fun `gli avvisi anche col testo grande`() = troubleReads()
  @Test @Config(qualifiers = TALL, fontScale = 2f) fun `gli avvisi anche col testo doppio`() = troubleReads()

  private companion object {
    const val TALL = "it-rIT-w360dp-h2600dp-xhdpi"
  }
}
