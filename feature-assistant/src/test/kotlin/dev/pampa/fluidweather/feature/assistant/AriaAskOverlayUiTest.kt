package dev.pampa.fluidweather.feature.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.aiui.aria.FluidAskAria
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHome
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTags
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTurn
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ai.AriaTurnSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose Robolectric UI tests for FluidWeather's «Chiedi ad Aria» surface integration:
 * F9.17 unavailable bar (Install action vs NotAuthorized without action), consent release restoring
 * draft, and M4 verification that Continue in PampAI is omitted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriaAskOverlayUiTest {

  @get:Rule
  val compose = createComposeRule()

  private fun settle(ms: Long = 600L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  @Test
  fun notInstalledShowsUnavailableBarAndTriggersInstallAction() {
    val ariaState = FluidAskAriaState()
    var actionTriggered: String? = null
    val unavailable = ariaUnavailableFor(
      status = AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotInstalled)),
      languageTag = "it",
      checkingNote = "Controllo…",
      fallbackNote = "Non disponibile",
    ) { actionTriggered = it }

    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize()) {
          FluidAskAriaHome(state = ariaState, backdrop = backdrop, unavailable = unavailable)
          FluidAskAria(
            state = ariaState,
            turn = null,
            backdrop = backdrop,
            onSend = {},
            onContinue = null,
            strings = FluidAskAriaStrings(),
          )
        }
      }
    }
    settle()

    compose.onNodeWithTag(FluidAskAriaTags.Home).performClick()
    settle()
    compose.onNodeWithTag(FluidAskAriaTags.Unavailable).assertIsDisplayed()
    compose.onNodeWithTag(FluidAskAriaTags.UnavailableAction).assertIsDisplayed().performClick()
    settle()
    assertEquals(AiAssistEntry.ActionInstall, actionTriggered)
  }

  @Test
  fun notAuthorizedShowsUnavailableBarWithoutActionButton() {
    val ariaState = FluidAskAriaState()
    val unavailable = ariaUnavailableFor(
      status = AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotAuthorized)),
      languageTag = "it",
      checkingNote = "Controllo…",
      fallbackNote = "Non disponibile",
    ) {}

    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize()) {
          FluidAskAriaHome(state = ariaState, backdrop = backdrop, unavailable = unavailable)
          FluidAskAria(
            state = ariaState,
            turn = null,
            backdrop = backdrop,
            onSend = {},
            onContinue = null,
            strings = FluidAskAriaStrings(),
          )
        }
      }
    }
    settle()

    compose.onNodeWithTag(FluidAskAriaTags.Home).performClick()
    settle()
    compose.onNodeWithTag(FluidAskAriaTags.Unavailable).assertIsDisplayed()
    compose.onNodeWithTag(FluidAskAriaTags.UnavailableAction).assertDoesNotExist()
  }

  @Test
  fun consentRequiredReleaseRestoresDraftAndCompletedTurnHasNoContinueCapsule() {
    val ariaState = FluidAskAriaState()
    var sentId: String? = null
    var turnState by mutableStateOf<FluidAskAriaTurn?>(null)

    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize()) {
          FluidAskAriaHome(state = ariaState, backdrop = backdrop, unavailable = null)
          FluidAskAria(
            state = ariaState,
            turn = turnState,
            backdrop = backdrop,
            onSend = { req -> sentId = req.id },
            suggestions = listOf("Piove stasera?"),
            onContinue = null,
            strings = FluidAskAriaStrings(),
          )
        }
      }
    }
    settle()

    compose.onNodeWithTag(FluidAskAriaTags.Home).performClick()
    settle()
    compose.onNodeWithTag(FluidAskAriaTags.suggestion(0)).performClick()
    settle(100L)

    assertNotNull(sentId)
    assertNotNull("Pending request must exist before first non-consent progress", ariaState.pending)
    // Simulate ConsentRequired -> release() unlocks field and restores draft.
    compose.runOnUiThread { ariaState.release(sentId!!, restoreDraft = true) }
    settle()
    assertNull(ariaState.pending)
    assertEquals("Piove stasera?", ariaState.draft)

    // Completed answer without ScopeChat / HistoryFull must NOT show Continue in PampAI.
    val doneTurn = AriaTurnMapper.toFluidTurn(
      snapshot = AriaTurnSnapshot(
        id = "fresh-post-consent-id",
        question = "Piove stasera?",
        progress = AiAssistProgress(text = "No, resta asciutto.", done = true),
      ),
      languageTag = "it",
      waitingConfirmLine = "Aspetto la tua conferma",
    ) { _, _ -> "" }
    compose.runOnUiThread { turnState = doneTurn }
    settle(1_000L)
    compose.onNodeWithTag(FluidAskAriaTags.AnswerText).assertIsDisplayed()
    compose.onNodeWithTag(FluidAskAriaTags.Continue).assertDoesNotExist()
  }
}
