package dev.pampa.fluidweather.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.strings.R
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** L4 · «Cancella tutti i dati»: se qualcosa resta sul telefono si dice, e si puo' riprovare da li'. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class DeleteAllDataTest {
  @get:Rule val compose = createComposeRule()

  private var broken = false
  private var wipes = 0
  private var finished = 0

  private fun scene() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        Box(Modifier.fillMaxSize()) {
          DeleteAllData(wipeAll = { wipes++; if (broken) throw IOException("disco pieno") }, onFinished = { finished++ })
        }
      }
    }
  }

  private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
  private fun reads(id: Int) = compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
  /** L'ultimo con quella scritta: «Cancella» sta sia nella riga sia nella conferma, che le sta sopra. */
  private fun press(id: Int) { compose.onAllNodesWithText(text(id)).onLast().performClick(); compose.waitForIdle() }

  @Test fun `se la cancellazione non riesce lo dice, e Riprova la rifa'`() {
    broken = true
    scene()
    press(R.string.data_delete)
    compose.onNodeWithText(text(R.string.data_delete_confirm)).assertIsDisplayed()
    assertEquals("prima si chiede", 0, wipes)
    press(R.string.data_delete)
    compose.onNodeWithText(text(R.string.data_delete_failed)).assertIsDisplayed()
    compose.onNodeWithText(text(R.string.data_delete_failed_desc)).assertIsDisplayed()
    assertEquals(1, wipes)

    broken = false
    press(R.string.common_retry)
    assertEquals(2, wipes)
    assertTrue(!reads(R.string.data_delete_failed) && !reads(R.string.data_delete_confirm))
    assertEquals("la pagina si rilegge ogni volta: qualcosa puo' essere gia' andato via", 2, finished)
  }

  private var onScreen by mutableStateOf(true)
  private val slow = CompletableDeferred<Unit>()

  private fun rotatingScene(wipe: suspend () -> Unit) = compose.setContent {
    val holder = rememberSaveableStateHolder()
    FluidTheme(settings = EngineSettings(), systemBars = false) {
      if (onScreen) holder.SaveableStateProvider("dati") {
        Box(Modifier.fillMaxSize()) { DeleteAllData(wipeAll = { wipes++; wipe() }, onFinished = { finished++ }) }
      }
    }
  }
  private fun rotate() {
    for (on in listOf(false, true)) {
      onScreen = on
      compose.waitForIdle()
    }
  }

  @Test fun `l'errore resta dopo una rotazione`() {
    rotatingScene { throw IOException("disco pieno") }
    press(R.string.data_delete)
    press(R.string.data_delete)
    rotate()
    assertTrue(reads(R.string.data_delete_failed))
    assertEquals(1, wipes)
  }

  @Test fun `ruotare mentre cancella non ricomincia, e l'esito si vede`() {
    rotatingScene { slow.await(); throw IOException("disco pieno") }
    press(R.string.data_delete)
    press(R.string.data_delete)
    rotate()
    assertTrue("ancora in corso", !reads(R.string.data_delete_failed))
    compose.onAllNodesWithText(text(R.string.data_delete)).onLast().assertIsNotEnabled()
    slow.complete(Unit)
    compose.waitForIdle()
    assertTrue(reads(R.string.data_delete_failed))
    assertEquals("una cancellazione sola", 1, wipes)
    assertEquals(1, finished)
  }

  @Test fun `annullare la conferma non cancella niente`() {
    scene()
    press(R.string.data_delete)
    press(R.string.common_cancel)
    assertEquals(0, wipes)
    assertTrue(!reads(R.string.data_delete_confirm))
  }
}
