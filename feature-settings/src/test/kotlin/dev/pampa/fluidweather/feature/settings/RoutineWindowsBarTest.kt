package dev.pampa.fluidweather.feature.settings

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.strings.R
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le azioni delle fasce stanno solo nella barra: si salva da li', e un errore si vede anche dal fondo della pagina. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoutineWindowsBarTest {
  @get:Rule val compose = createComposeRule()

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store = RoutineWindowStore(context)
  private val window =
    RoutineWindow("sera", "Passeggiata", setOf(DayOfWeek.MONDAY), LocalTime.of(20, 0), LocalTime.of(21, 0))

  private fun label(id: Int) = context.getString(id)

  private fun advance(ms: Long) {
    var left = ms
    while (left > 0) {
      compose.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      left -= 16
    }
  }

  private fun until(condition: () -> Boolean) {
    repeat(200) {
      if (condition()) return
      advance(32)
      Thread.sleep(5)
    }
    assertTrue("condizione mai vera", condition())
  }

  private fun scene(fontScale: Float = 1f, vararg saved: RoutineWindow) {
    runBlocking {
      store.clear()
      saved.forEach { store.upsert(it) }
    }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
          RoutineWindowsScreen(store, onBack = {})
        }
      }
    }
  }

  private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  /** Schermo diviso a meta' e testo al 200%: dal fondo il campo del nome non si vede piu'. */
  @Config(qualifiers = "w360dp-h420dp-xhdpi")
  @Test fun savingAnIncompleteMomentFromTheBottomShowsTheProblemAtTheTop() {
    scene(fontScale = 2f)
    until { shown(label(R.string.routines_add)) }
    compose.onNodeWithText(label(R.string.routines_add)).performClick()
    advance(800)
    compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
    advance(1_000)
    compose.onNode(hasSetTextAction()).assertIsNotDisplayed()

    compose.onNodeWithContentDescription(label(R.string.routines_save)).performClick()
    advance(1_500)
    compose.onNodeWithText(label(R.string.routines_invalid)).assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    assertEquals(emptyList<RoutineWindow>(), runBlocking { store.current() })
  }

  @Test fun theBarSavesAndDeletesAndThePageDoesNotRepeatItsButtons() {
    scene(saved = arrayOf(window))
    until { shown("Passeggiata") }
    // Con almeno una fascia l'aggiunta sta solo nella barra.
    compose.onAllNodesWithText(label(R.string.routines_add)).assertCountEquals(0)
    compose.onNodeWithText("Passeggiata").performClick()
    advance(800)
    compose.onAllNodesWithText(label(R.string.routines_save)).assertCountEquals(0)
    compose.onNode(hasSetTextAction()).performTextReplacement("Rientro")
    advance(100)
    compose.onNodeWithContentDescription(label(R.string.routines_save)).performClick()
    until { runBlocking { store.current().singleOrNull()?.name == "Rientro" } }
    until { shown("Rientro") && !shown(label(R.string.routines_days)) }

    compose.onNodeWithText("Rientro").performClick()
    advance(800)
    compose.onNodeWithContentDescription(label(R.string.routines_delete)).performClick()
    advance(800)
    assertEquals("chiede conferma", 1, runBlocking { store.current().size })
    compose.onNodeWithText(label(R.string.routines_delete)).performClick()
    until { runBlocking { store.current().isEmpty() } }
    until { shown(label(R.string.routines_empty)) }
  }
}
