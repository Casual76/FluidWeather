package dev.pampa.fluidweather.feature.assistant

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistChat
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStart
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatusLine
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTicket
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHome
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTags
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ai.AriaAssistSession
import dev.pampa.fluidweather.core.ai.AriaAssistTransport
import dev.pampa.fluidweather.core.ai.AriaPreferences
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-4b · R36 FW-07 · Il collegamento vero della superficie «Chiedi ad Aria» (`AriaAskOverlayContent`): con una
 * PampAI che apre chat di testo, dopo una risposta la capsula «Continua in PampAI» c'e', e il tocco apre una chat di
 * testo con la sola conversazione. Se la superficie smettesse di passare `onContinue`, questo test lo vedrebbe.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriaAskOverlayWiringTest {

  @get:Rule
  val compose = createComposeRule()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

  @After fun tearDown() = scope.cancel()

  private class FakeTransport(private val status: AiAssistStatus) : AriaAssistTransport {
    val started = mutableListOf<AiAssistRequest>()
    override suspend fun check(): AiAssistStatus = status
    override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> =
      flowOf(AiAssistProgress(text = "No, resta asciutto fino a sera.", done = true))
    override suspend fun start(request: AiAssistRequest): AiAssistStart {
      started += request
      return AiAssistStart.Started(AiAssistTicket("send-1", "req-1", "chat-1"))
    }
    override fun observe(ticket: AiAssistTicket): Flow<AiAssistProgress> =
      flowOf(AiAssistProgress(status = AiAssistStatusLine("Ci ragiono")))
  }

  /** Nessuna PampAI e nessuno Store da aprire: l'esito arriva come frase nel foglio. */
  private val noActivities = object : AriaAskIntents {
    val chats = mutableListOf<String>()
    override fun installIntent(): Intent? = null
    override fun openIntent(): Intent? = null
    override fun openChatIntent(chatId: String): Intent? = null.also { chats += chatId }
    override fun consentIntent(page: Boolean): Intent? = null
  }

  private fun settle(ms: Long = 600L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  private fun answer(status: AiAssistStatus): Pair<FakeTransport, () -> String?> {
    val transport = FakeTransport(status)
    val session = AriaAssistSession(scope = scope, transport = transport)
    val ariaState = FluidAskAriaState()
    var hint: String? = null
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize()) {
          FluidAskAriaHome(state = ariaState, backdrop = backdrop, unavailable = null)
          AriaAskOverlayContent(
            session = session,
            preferences = flowOf(AriaPreferences()),
            intents = noActivities,
            ariaState = ariaState,
            pageTitle = null,
            pageProvider = { null },
            backdrop = backdrop,
            onInstallHint = { hint = it },
          )
        }
      }
    }
    settle()
    compose.onNodeWithTag(FluidAskAriaTags.Home).performClick()
    settle()
    compose.onNodeWithTag(FluidAskAriaTags.suggestion(0)).performClick()
    // La risposta arriva dalla coroutine della sessione mentre si aspetta l'inattivita': poi servono i fotogrammi.
    settle(100L)
    settle(1_000L)
    compose.onNodeWithTag(FluidAskAriaTags.AnswerText).assertIsDisplayed()
    return transport to { hint }
  }

  @Test fun `la superficie passa la capsula e il tocco apre una chat con la sola conversazione`() {
    val (transport, hint) = answer(AiAssistStatus(ready = true, tools = true, page = true, protocol = 5, history = true, chats = true))
    compose.onNodeWithTag(FluidAskAriaTags.Continue).assertIsDisplayed().performClick()
    settle(1_000L)
    val request = transport.started.single()
    assertEquals(AiAssistRequest.HistoryFull, request.history)
    assertEquals(AiAssistChat.New, request.chat)
    assertNull(request.page)
    assertFalse(request.untrusted)
    assertEquals(listOf("chat-1"), noActivities.chats)
    // Senza PampAI da aprire (qui finta) si dice, invece di non fare niente.
    assertEquals(RuntimeEnvironment.getApplication().getString(R.string.aria_continue_failed), hint())
  }

  @Test fun `con una PampAI senza chat di testo la superficie non mostra la capsula`() {
    answer(AiAssistStatus(ready = true, tools = true, page = true, protocol = 3))
    compose.onNodeWithTag(FluidAskAriaTags.Continue).assertDoesNotExist()
  }
}
