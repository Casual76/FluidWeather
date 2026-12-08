package dev.pampa.fluidweather.feature.assistant

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistReceipt
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatusLine
import dev.antigravity.fluidengine.ai.tools.AiStatusPhrases
import dev.antigravity.fluidengine.ai.tools.AiStatusStep
import dev.antigravity.fluidengine.aiui.aria.FluidAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.pampa.fluidweather.core.ai.AriaTurnSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AriaTurnMapperTest {

  @Test
  fun `maps receipts outcomes, steps, workMillis and page note on done`() {
    val snapshot = AriaTurnSnapshot(
      id = "t-1",
      question = "Salva Torino",
      progress = AiAssistProgress(
        text = "Ho salvato Torino.",
        done = true,
        workMillis = 2_400L,
        steps = listOf(AiStatusStep(AiStatusPhrases.KindTool, "Salvo Torino")),
        receipts = listOf(
          AiAssistReceipt("Torino salvata", outcome = AiAssistReceipt.OutcomeDone),
          AiAssistReceipt("Verifica osservazione", outcome = AiAssistReceipt.OutcomeUncertain),
          AiAssistReceipt("Raffica fallita", outcome = AiAssistReceipt.OutcomeFailed),
        ),
      ),
      sentPageTitle = "Roma · 14°",
      sentPageChars = 180,
    )

    val turn = AriaTurnMapper.toFluidTurn(snapshot, "it", "Aspetto la tua conferma") { title, chars ->
      "Contesto inviato: $title ($chars car.)"
    }

    assertEquals("t-1", turn.id)
    assertEquals(FluidAriaState.Done, turn.state)
    assertEquals(2_400L, turn.workMillis)
    assertEquals(1, turn.steps.size)
    assertEquals(4, turn.notes.size)
    assertEquals(FluidAskAriaNoteKind.Done, turn.notes[0].kind)
    assertEquals(FluidAskAriaNoteKind.Uncertain, turn.notes[1].kind)
    assertEquals(FluidAskAriaNoteKind.Failed, turn.notes[2].kind)
    assertEquals(FluidAskAriaNoteKind.Info, turn.notes[3].kind)
    assertEquals("Contesto inviato: Roma · 14° (180 car.)", turn.notes[3].text)
  }

  @Test
  fun `maps awaitingConfirmation status and respects non-retryable after write receipt`() {
    val waiting = AriaTurnSnapshot(
      id = "t-2",
      question = "Avvia la raffica",
      progress = AiAssistProgress(
        status = AiAssistStatusLine("Uso strumento", kind = AiStatusPhrases.KindTool),
        awaitingConfirmation = true,
      ),
    )

    val itTurn = AriaTurnMapper.toFluidTurn(waiting, "it-IT", "Aspetto la tua conferma") { _, _ -> "" }
    val enTurn = AriaTurnMapper.toFluidTurn(waiting, "en-US", "Waiting for your confirmation") { _, _ -> "" }
    assertEquals(FluidAriaState.UsingTools, itTurn.state)
    assertEquals("Aspetto la tua conferma", itTurn.status)
    assertEquals("Waiting for your confirmation", enTurn.status)

    val failedAfterWrite = AriaTurnSnapshot(
      id = "t-3",
      question = "Salva Roma",
      progress = AiAssistProgress(
        error = AiAssistError(AiAssistError.Timeout),
        receipts = listOf(AiAssistReceipt("Roma salvata", outcome = AiAssistReceipt.OutcomeUncertain)),
      ),
    )
    val errTurn = AriaTurnMapper.toFluidTurn(failedAfterWrite, "it", "Aspetto la tua conferma") { _, _ -> "" }
    assertEquals(FluidAriaState.Error, errTurn.state)
    assertFalse("Must never allow retry after non-failed write receipt", errTurn.retryable)

    val failedReadOnly = AriaTurnSnapshot(
      id = "t-4",
      question = "Piove?",
      progress = AiAssistProgress(error = AiAssistError(AiAssistError.Timeout)),
    )
    assertTrue(AriaTurnMapper.toFluidTurn(failedReadOnly, "it", "Aspetto la tua conferma") { _, _ -> "" }.retryable)
  }

  @Test
  fun `ariaUnavailableFor maps all PampAI status states and hides action on NotAuthorized`() {
    val checking = ariaUnavailableFor(null, "it", "Controllo…", "Non disponibile") {}
    assertNotNull(checking)
    assertEquals("Controllo…", checking!!.note)
    assertNull(checking.actionLabel)
    assertNull(checking.onAction)

    val ready = ariaUnavailableFor(
      AiAssistStatus(ready = true, tools = true, page = true),
      "it", "Controllo…", "Non disponibile",
    ) {}
    assertNull(ready)

    var triggered: String? = null
    val notInstalled = ariaUnavailableFor(
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotInstalled)),
      "it", "Controllo…", "Non disponibile",
    ) { triggered = it }
    assertNotNull(notInstalled?.actionLabel)
    notInstalled!!.onAction!!.invoke()
    assertEquals(AiAssistEntry.ActionInstall, triggered)

    triggered = null
    val needsUpdate = ariaUnavailableFor(
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NeedsUpdate)),
      "it", "Controllo…", "Non disponibile",
    ) { triggered = it }
    assertNotNull(needsUpdate?.actionLabel)
    needsUpdate!!.onAction!!.invoke()
    assertEquals(AiAssistEntry.ActionUpdate, triggered)

    triggered = null
    val notReady = ariaUnavailableFor(
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotReady)),
      "it", "Controllo…", "Non disponibile",
    ) { triggered = it }
    assertNotNull(notReady?.actionLabel)
    notReady!!.onAction!!.invoke()
    assertEquals(AiAssistEntry.ActionOpen, triggered)

    // F9.17: NotAuthorized must NOT expose any action button.
    val notAuthorized = ariaUnavailableFor(
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotAuthorized)),
      "it", "Controllo…", "Non disponibile",
    ) { triggered = it }
    assertNotNull(notAuthorized)
    assertNull("NotAuthorized must not offer actionLabel", notAuthorized!!.actionLabel)
    assertNull("NotAuthorized must not offer onAction", notAuthorized.onAction)
  }
}
