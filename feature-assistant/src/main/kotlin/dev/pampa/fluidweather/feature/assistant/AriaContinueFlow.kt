package dev.pampa.fluidweather.feature.assistant

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNote
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTurn
import dev.pampa.fluidweather.core.ai.AriaContinue
import dev.pampa.fluidweather.core.ai.AriaContinueResult
import dev.pampa.fluidweather.core.ai.AriaTurnSnapshot

/**
 * Ondata 2c-4b · R36 FW-07 · Il passo dopo il tocco su «Continua in PampAI», deciso senza Android cosi' si prova da
 * solo: aprire la chat, portare a Pampa Store per installare o aggiornare PampAI, dire una frase, o niente.
 */
internal sealed interface AriaContinueStep {
  /** La chat di testo c'e': si apre con `AiAssistClient.openChatIntent` (l'Activity di passaggio di PampAI). */
  data class OpenChat(val chatId: String) : AriaContinueStep

  /** PampAI manca o e' vecchia, e Pampa Store c'e': la sua pagina (uno Store vecchio si apre sulla prima pagina). */
  data object OpenStore : AriaContinueStep

  /** Una frase nel foglio di «Aria e PampAI»: senza Store, «installa PampAI da Pampa Store»; altrimenti l'errore. */
  data class ShowNote(val text: String) : AriaContinueStep

  /** PampAI chiede il si' per quest'app: il suo foglio del consenso, e dopo il si' si riprova. */
  data object AskConsent : AriaContinueStep

  /** Un tocco ripetuto, o una risposta che non c'e' piu'. */
  data object Nothing : AriaContinueStep
}

/**
 * Dall'esito di `AriaAssistSession.continueInPampai` al passo: PampAI assente o senza il protocollo 5 porta a Pampa
 * Store se c'e' ([storeAvailable]), altrimenti alla frase di serie dell'engine; il consenso mancante apre il foglio del
 * consenso di PampAI; gli altri rifiuti si dicono con le parole di PampAI ([AiAssistError.message]), nella lingua
 * [languageTag].
 */
internal fun ariaContinueStep(
  result: AriaContinueResult,
  storeAvailable: Boolean,
  languageTag: String,
): AriaContinueStep = when (result) {
  is AriaContinueResult.Open -> AriaContinueStep.OpenChat(result.chatId)
  is AriaContinueResult.Refused -> when (result.error.code) {
    AiAssistError.ConsentRequired -> AriaContinueStep.AskConsent
    AiAssistError.NeedsUpdate, AiAssistError.NotInstalled ->
      if (storeAvailable) AriaContinueStep.OpenStore else AriaContinueStep.ShowNote(AiAssistTexts.installHint(languageTag))
    else -> AriaContinueStep.ShowNote(result.error.message(languageTag))
  }
  AriaContinueResult.Busy, AriaContinueResult.Unavailable -> AriaContinueStep.Nothing
}

/**
 * L'azione della capsula «PampAI ↗» di `FluidAskAria`: [onTap] quando si puo' continuare ([AriaContinue.available]),
 * altrimenti null, e la capsula non si disegna (F9.16: senza una chat in PampAI non c'e' niente da continuare).
 */
internal fun ariaOnContinue(
  status: AiAssistStatus?,
  turn: AriaTurnSnapshot?,
  onTap: () -> Unit,
): (() -> Unit)? = if (AriaContinue.available(status, turn)) onTap else null

/**
 * La risposta mentre «Continua in PampAI» lavora: la stessa, con una nota in fondo («Apro la conversazione in PampAI…»),
 * cosi' chi ha toccato vede che succede qualcosa durante l'attesa della chat. Senza nota, la risposta com'e'.
 */
internal fun ariaContinuingTurn(turn: FluidAskAriaTurn?, note: String?): FluidAskAriaTurn? {
  if (turn == null || note == null) return turn
  return turn.copy(notes = turn.notes + FluidAskAriaNote(note, FluidAskAriaNoteKind.Info))
}
