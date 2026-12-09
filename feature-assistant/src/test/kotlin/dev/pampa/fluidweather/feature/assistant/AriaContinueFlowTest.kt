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
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAskAria
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHome
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNote
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTags
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTurn
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ai.AriaContinueResult
import dev.pampa.fluidweather.core.ai.AriaTurnSnapshot
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-4b · R36 FW-07 · «Continua in PampAI» nella superficie «Chiedi ad Aria»: quando la capsula compare e cosa
 * succede dopo il tocco, con PampAI aggiornata, vecchia o assente e con o senza Pampa Store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriaContinueFlowTest {

  @get:Rule
  val compose = createComposeRule()

  private val chats = AiAssistStatus(ready = true, tools = true, page = true, protocol = 5, history = true, chats = true)
  private val old = AiAssistStatus(ready = true, tools = true, page = true, protocol = 3)
  private val done = AriaTurnSnapshot("t1", "Piove stasera?", AiAssistProgress(text = "No, resta asciutto.", done = true))

  // ── dopo il tocco ──────────────────────────────────────────────────────────────────────────────────────

  @Test fun `una chat pronta si apre in PampAI`() {
    assertEquals(AriaContinueStep.OpenChat("chat-1"), ariaContinueStep(AriaContinueResult.Open("chat-1"), storeAvailable = true, languageTag = "it"))
  }

  @Test fun `PampAI vecchia o assente porta allo Store, e senza Store lo dice`() {
    val update = AriaContinueResult.Refused(AiAssistError(AiAssistError.NeedsUpdate, needs = setOf(AiAssistError.NeedsHistory)))
    val missing = AriaContinueResult.Refused(AiAssistError(AiAssistError.NotInstalled))
    assertEquals(AriaContinueStep.OpenStore, ariaContinueStep(update, storeAvailable = true, languageTag = "it"))
    assertEquals(AriaContinueStep.OpenStore, ariaContinueStep(missing, storeAvailable = true, languageTag = "it"))
    assertEquals(AriaContinueStep.ShowNote(AiAssistTexts.installHint("it")), ariaContinueStep(update, storeAvailable = false, languageTag = "it"))
    assertEquals(AriaContinueStep.ShowNote(AiAssistTexts.installHint("en")), ariaContinueStep(missing, storeAvailable = false, languageTag = "en"))
  }

  @Test fun `gli altri rifiuti si dicono con le parole di PampAI, senza Store`() {
    for (code in listOf(AiAssistError.NotAuthorized, AiAssistError.Busy, AiAssistError.Failed, AiAssistError.ChatNotFound)) {
      val error = AiAssistError(code)
      assertEquals(
        code,
        AriaContinueStep.ShowNote(error.message("it")),
        ariaContinueStep(AriaContinueResult.Refused(error), storeAvailable = true, languageTag = "it"),
      )
    }
  }

  @Test fun `il consenso richiesto porta al foglio del consenso di PampAI`() {
    val consent = AriaContinueResult.Refused(AiAssistError(AiAssistError.ConsentRequired))
    assertEquals(AriaContinueStep.AskConsent, ariaContinueStep(consent, storeAvailable = true, languageTag = "it"))
    assertEquals(AriaContinueStep.AskConsent, ariaContinueStep(consent, storeAvailable = false, languageTag = "it"))
  }

  @Test fun `mentre si apre la chat la risposta lo dice`() {
    val turn = AriaTurnMapper.toFluidTurn(done, "it", "Aspetto la tua conferma") { _, _ -> "" }
    val busy = ariaContinuingTurn(turn, "Apro la conversazione in PampAI…")!!
    assertEquals(turn.notes + FluidAskAriaNote("Apro la conversazione in PampAI…", FluidAskAriaNoteKind.Info), busy.notes)
    assertEquals(turn.answer, busy.answer)
    assertSame(turn, ariaContinuingTurn(turn, null))
    assertNull(ariaContinuingTurn(null, "Apro…"))
  }

  @Test fun `nella chat di PampAI la domanda viene prima della cornice`() {
    val app = RuntimeEnvironment.getApplication()
    assertTrue(app.getString(R.string.aria_continue_handoff, "QQ?", "AA.").startsWith("QQ?"))
    RuntimeEnvironment.setQualifiers("it")
    val italian = RuntimeEnvironment.getApplication().getString(R.string.aria_continue_handoff, "QQ?", "AA.")
    assertTrue(italian, italian.startsWith("QQ?") && italian.contains("AA.") && italian.contains("FluidWeather"))
  }

  @Test fun `un tocco ripetuto o una risposta che non c'e' piu' non fanno niente`() {
    assertEquals(AriaContinueStep.Nothing, ariaContinueStep(AriaContinueResult.Busy, storeAvailable = true, languageTag = "it"))
    assertEquals(AriaContinueStep.Nothing, ariaContinueStep(AriaContinueResult.Unavailable, storeAvailable = false, languageTag = "it"))
  }

  @Test fun `la capsula si offre solo quando PampAI puo' continuare`() {
    assertNotNull(ariaOnContinue(chats, done) {})
    assertNull("PampAI senza il protocollo 5", ariaOnContinue(old, done) {})
    assertNull("senza l'ambito chat", ariaOnContinue(chats.copy(chats = false), done) {})
    assertNull("risposta non finita", ariaOnContinue(chats, done.copy(progress = AiAssistProgress(text = "No"))) {})
    assertNull("nessuna risposta", ariaOnContinue(chats, null) {})
  }

  // ── nella superficie ───────────────────────────────────────────────────────────────────────────────────

  private fun settle(ms: Long = 600L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  private fun showAnswer(status: AiAssistStatus): () -> Int {
    val ariaState = FluidAskAriaState()
    var sentId: String? = null
    var turnState by mutableStateOf<FluidAskAriaTurn?>(null)
    var snapshot by mutableStateOf<AriaTurnSnapshot?>(null)
    var taps = 0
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
            onContinue = ariaOnContinue(status, snapshot) { taps++ },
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
    val answered = done.copy(id = sentId!!)
    compose.runOnUiThread {
      snapshot = answered
      turnState = AriaTurnMapper.toFluidTurn(answered, "it", "Aspetto la tua conferma") { _, _ -> "" }
    }
    settle(1_000L)
    compose.onNodeWithTag(FluidAskAriaTags.AnswerText).assertIsDisplayed()
    return { taps }
  }

  @Test fun `con PampAI che apre le chat la capsula c'e' e il tocco arriva`() {
    val taps = showAnswer(chats)
    compose.onNodeWithTag(FluidAskAriaTags.Continue).assertIsDisplayed().performClick()
    settle()
    assertEquals(1, taps())
  }

  @Test fun `con una PampAI vecchia la capsula non c'e'`() {
    showAnswer(old)
    compose.onNodeWithTag(FluidAskAriaTags.Continue).assertDoesNotExist()
  }
}
