package dev.pampa.fluidweather.core.ai

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistChat
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStart
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatusLine
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTask
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTicket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4b · R36 FW-07 · «Continua in PampAI». Le domande di «Chiedi ad Aria» restano del protocollo 3 (con gli
 * strumenti meteo e la pagina); al tocco sulla capsula l'app apre in PampAI una chat di testo del protocollo 5
 * (`history = full`, ambito `chat`) con **la sola conversazione**: la domanda e la risposta, niente pagina, niente
 * strumenti, niente coordinate. Senza il 5 o senza l'ambito la capsula non c'e'.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AriaContinueInPampaiTest {

  private val ready = AiAssistStatus(ready = true, tools = true, page = true, protocol = 5, history = true, chats = true)

  private class FakeTransport(
    var status: AiAssistStatus,
    var startResult: AiAssistStart = AiAssistStart.Started(AiAssistTicket("send-1", "req-1", "chat-1")),
    var observed: Flow<AiAssistProgress> = flowOf(
      AiAssistProgress(),
      AiAssistProgress(status = AiAssistStatusLine("Ci ragiono")),
    ),
  ) : AriaAssistTransport {
    val started = mutableListOf<AiAssistRequest>()
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun check(): AiAssistStatus = status

    override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = flowOf(
      AiAssistProgress(text = "Domani dalle 9 alle 12.", done = true),
    )

    override suspend fun start(request: AiAssistRequest): AiAssistStart {
      started += request
      gate?.await()
      return startResult
    }

    override fun observe(ticket: AiAssistTicket): Flow<AiAssistProgress> = observed
  }

  private suspend fun TestScope.answered(transport: FakeTransport): AriaAssistSession {
    val session = AriaAssistSession(scope = this, transport = transport)
    session.refreshStatus()
    val page = AriaPageBuilder.build(AriaPageSnapshot(placeLabel = "Roma", temperatureText = "14°"))
    session.ask(id = "t1", question = "Quando conviene andare in bici?", page = page)
    advanceUntilIdle()
    return session
  }

  private val template: (String, String) -> String = { q, a -> "Q=$q|A=$a" }

  @Test fun `la capsula c'e' solo con una risposta finita e un PampAI che apre le chat di testo`() {
    val done = AriaTurnSnapshot("t1", "Piove?", AiAssistProgress(text = "No.", done = true))
    assertTrue(AriaContinue.available(ready, done))
    assertFalse("PampAI senza il 5", AriaContinue.available(ready.copy(history = false, chats = false), done))
    assertFalse("senza l'ambito chat", AriaContinue.available(ready.copy(chats = false), done))
    assertFalse("PampAI non pronta", AriaContinue.available(ready.copy(ready = false), done))
    assertFalse("stato sconosciuto", AriaContinue.available(null, done))
    assertFalse("nessuna risposta", AriaContinue.available(ready, null))
    assertFalse("ancora in corso", AriaContinue.available(ready, done.copy(progress = AiAssistProgress(text = "No"))))
    assertFalse("risposta vuota", AriaContinue.available(ready, done.copy(progress = AiAssistProgress(text = "  ", done = true))))
    assertFalse(
      "finita con un errore",
      AriaContinue.available(ready, done.copy(progress = AiAssistProgress(text = "No.", done = true, error = AiAssistError(AiAssistError.Failed)))),
    )
  }

  @Test fun `continua apre una chat di testo con la sola conversazione`() = runTest {
    val transport = FakeTransport(ready)
    val session = answered(transport)

    val result = session.continueInPampai("t1", "it", template)

    assertEquals(AriaContinueResult.Open("chat-1"), result)
    val request = transport.started.single()
    assertEquals(AiAssistRequest.HistoryFull, request.history)
    assertEquals(AiAssistChat.New, request.chat)
    assertNull("niente pagina", request.page)
    assertNull("niente file", request.file)
    assertEquals(AiAssistTask.KindAnswer, request.task.kind)
    assertEquals("it", request.language)
    assertEquals("Q=Quando conviene andare in bici?|A=Domani dalle 9 alle 12.", request.task.text)
    assertFalse("la pagina non passa", request.task.text.contains("Roma"))
    // Un secondo tocco riapre la stessa chat, senza una domanda nuova.
    assertEquals(AriaContinueResult.Open("chat-1"), session.continueInPampai("t1", "it", template))
    assertEquals(1, transport.started.size)
  }

  @Test fun `senza capsula o con un turno diverso non parte niente`() = runTest {
    val old = FakeTransport(ready.copy(history = false, chats = false))
    val session = answered(old)
    assertEquals(AriaContinueResult.Unavailable, session.continueInPampai("t1", "it", template))
    assertTrue(old.started.isEmpty())

    val transport = FakeTransport(ready)
    val other = answered(transport)
    assertEquals(AriaContinueResult.Unavailable, other.continueInPampai("altro", "it", template))
    other.clear()
    assertEquals(AriaContinueResult.Unavailable, other.continueInPampai("t1", "it", template))
    assertTrue(transport.started.isEmpty())
  }

  @Test fun `un rifiuto di PampAI torna all'app con il suo errore`() = runTest {
    val update = AiAssistError(AiAssistError.NeedsUpdate, needs = setOf(AiAssistError.NeedsHistory))
    val transport = FakeTransport(ready, startResult = AiAssistStart.Refused(update))
    val session = answered(transport)
    assertEquals(AriaContinueResult.Refused(update), session.continueInPampai("t1", "it", template))

    // Partita, ma finita in errore prima di un qualsiasi segno di lavoro: torna l'errore. PampAI toglie una chat nata con
    // una domanda mai arrivata al modello, quindi il tocco dopo ne apre una nuova invece di riaprire quella.
    transport.startResult = AiAssistStart.Started(AiAssistTicket("send-2", "req-2", "chat-2"))
    transport.observed = flowOf(AiAssistProgress(), AiAssistProgress(done = false, error = AiAssistError(AiAssistError.Busy)))
    val busy = session.continueInPampai("t1", "it", template)
    assertEquals(AiAssistError.Busy, (busy as AriaContinueResult.Refused).error.code)

    // Un biglietto senza chat non si puo' aprire.
    transport.startResult = AiAssistStart.Started(AiAssistTicket("send-3", "req-3", null))
    val noChat = session.continueInPampai("t1", "it", template)
    assertEquals(AiAssistError.Failed, (noChat as AriaContinueResult.Refused).error.code)

    transport.startResult = AiAssistStart.Started(AiAssistTicket("send-4", "req-4", "chat-4"))
    transport.observed = flowOf(AiAssistProgress(status = AiAssistStatusLine("Ci ragiono")))
    assertEquals(AriaContinueResult.Open("chat-4"), session.continueInPampai("t1", "it", template))
    assertEquals(4, transport.started.size)
  }

  @Test fun `un tocco annullato durante l'attesa non fa nascere una seconda chat`() = runTest {
    val transport = FakeTransport(ready, observed = flow { emit(AiAssistProgress()); awaitCancellation() })
    val session = answered(transport)
    // La superficie esce di composizione mentre si aspetta la chat: il suo lavoro si ferma, quello della sessione no.
    val tap = launch { session.continueInPampai("t1", "it", template) }
    runCurrent()
    tap.cancel()
    assertEquals("ancora al lavoro: un tocco ora non apre un'altra chat", AriaContinueResult.Busy, session.continueInPampai("t1", "it", template))
    advanceUntilIdle()
    assertEquals(AriaContinueResult.Open("chat-1"), session.continueInPampai("t1", "it", template))
    assertEquals(1, transport.started.size)
  }

  @Test fun `un start che lancia diventa un rifiuto`() = runTest {
    val transport = object : AriaAssistTransport {
      override suspend fun check() = ready
      override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = flowOf(AiAssistProgress(text = "Si'.", done = true))
      override suspend fun start(request: AiAssistRequest): AiAssistStart = throw IllegalStateException("Binder morto")
    }
    val session = AriaAssistSession(scope = this, transport = transport)
    session.refreshStatus()
    session.ask("t1", "Piove?", page = null)
    advanceUntilIdle()
    val result = session.continueInPampai("t1", "it", template)
    assertEquals(AiAssistError.Failed, (result as AriaContinueResult.Refused).error.code)
  }

  @Test fun `una risposta con il testo di un'allerta apre una chat non fidata`() = runTest {
    val gate = CompletableDeferred<Unit>()
    val transport = object : AriaAssistTransport {
      val started = mutableListOf<AiAssistRequest>()
      override suspend fun check() = ready
      override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = flow {
        emit(AiAssistProgress(text = "C'e' un'allerta"))
        gate.await()
        emit(AiAssistProgress(text = "C'e' un'allerta gialla per vento.", done = true))
      }
      override suspend fun start(request: AiAssistRequest): AiAssistStart {
        started += request
        return AiAssistStart.Started(AiAssistTicket("s-${started.size}", "r-${started.size}", "chat-${started.size}"))
      }
      override fun observe(ticket: AiAssistTicket): Flow<AiAssistProgress> = flowOf(AiAssistProgress(status = AiAssistStatusLine("Ci ragiono")))
    }
    val session = AriaAssistSession(scope = this, transport = transport)
    session.refreshStatus()
    // Senza una domanda in corso il segno non vale per nessuno.
    session.noteThirdPartyText()
    session.ask("t1", "Ci sono allerte?", page = null)
    runCurrent()
    session.noteThirdPartyText() // `allerte_ufficiali` ha risposto mentre Aria lavorava a t1
    gate.complete(Unit)
    advanceUntilIdle()
    session.continueInPampai("t1", "it", template)
    assertTrue("testo di terzi: sola lettura in PampAI", transport.started.single().untrusted)

    session.ask("t2", "E domani?", page = null)
    advanceUntilIdle()
    session.continueInPampai("t2", "it", template)
    assertFalse("una risposta senza allerte resta fidata", transport.started[1].untrusted)
  }

  @Test fun `se la chat tarda si apre lo stesso dopo l'attesa`() = runTest {
    val transport = FakeTransport(ready, observed = flow { emit(AiAssistProgress()); awaitCancellation() })
    val session = answered(transport)
    assertEquals(AriaContinueResult.Open("chat-1"), session.continueInPampai("t1", "it", template, readyTimeoutMillis = 2_000L))
  }

  @Test fun `un secondo tocco mentre il primo lavora non fa una seconda chat`() = runTest {
    val transport = FakeTransport(ready).apply { gate = CompletableDeferred() }
    val session = answered(transport)
    val first = async { session.continueInPampai("t1", "it", template) }
    runCurrent()
    assertEquals(AriaContinueResult.Busy, session.continueInPampai("t1", "it", template))
    transport.gate!!.complete(Unit)
    assertEquals(AriaContinueResult.Open("chat-1"), first.await())
    assertEquals(1, transport.started.size)
  }

  @Test fun `la conversazione passa tagliata ai suoi tetti`() {
    val text = AriaContinue.handoff(template, "q".repeat(5_000), "a".repeat(50_000))
    assertEquals("Q=${"q".repeat(AriaContinue.MAX_QUESTION_CHARS)}|A=${"a".repeat(AriaContinue.MAX_ANSWER_CHARS)}", text)
    // Mai mezza coppia surrogata al taglio.
    val emoji = "🌧".repeat(AriaContinue.MAX_QUESTION_CHARS)
    val cut = AriaContinue.handoff(template, emoji, "a")
    assertFalse(cut.removePrefix("Q=").substringBefore("|A=").last().isHighSurrogate())
  }
}
