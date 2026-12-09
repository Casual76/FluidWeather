package dev.pampa.fluidweather.core.ai

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistChat
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClient
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistOrigin
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStart
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTicket
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTask
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** Astrazione testabile del ponte `AiAssistClient` verso PampAI/Aria. */
interface AriaAssistTransport {
  suspend fun check(): AiAssistStatus
  fun ask(request: AiAssistRequest): Flow<AiAssistProgress>

  /**
   * R36 · FW-07 · Avvia una domanda con una chat (`AiAssistClient.start`): per «Continua in PampAI», una chat di testo
   * del protocollo 5. Di serie (un trasporto che non la sa) rifiuta come una PampAI senza il 5.
   */
  suspend fun start(request: AiAssistRequest): AiAssistStart =
    AiAssistStart.Refused(AiAssistError(AiAssistError.NeedsUpdate, needs = setOf(AiAssistError.NeedsHistory)))

  /** R36 · FW-07 · Segue una domanda avviata con [start] (`AiAssistClient.observe`); smettere di seguirla non la ferma. */
  fun observe(ticket: AiAssistTicket): Flow<AiAssistProgress> = emptyFlow()

  companion object {
    fun of(client: AiAssistClient): AriaAssistTransport = object : AriaAssistTransport {
      override suspend fun check(): AiAssistStatus = client.check()
      override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = client.ask(request)
      override suspend fun start(request: AiAssistRequest): AiAssistStart = client.start(request)
      override fun observe(ticket: AiAssistTicket): Flow<AiAssistProgress> = client.observe(ticket)
    }
  }
}

/** Stato immutabile di una domanda in corso o conclusa con Aria (sopravvive alle rotazioni). */
data class AriaTurnSnapshot(
  val id: String,
  val question: String,
  val progress: AiAssistProgress,
  val sentPageTitle: String? = null,
  val sentPageChars: Int? = null,
)

/** Richiesta di consenso pendente restituita da PampAI (`consent_required`). */
data class AriaConsentPrompt(
  val requestId: String,
  val question: String,
  val page: AiAssistPage?,
  val needs: Set<String>,
)

/** R36 · FW-07 · Com'e' andato il tocco su «Continua in PampAI». */
sealed interface AriaContinueResult {
  /** La chat di testo c'e' (nuova o gia' aperta per questa risposta): l'app la apre con `openChatIntent`. */
  data class Open(val chatId: String) : AriaContinueResult

  /** PampAI ha detto di no, con il suo errore (PampAI vecchia, assente, occupata…). */
  data class Refused(val error: AiAssistError) : AriaContinueResult

  /** Un tocco mentre il precedente lavora ancora: non si apre una seconda chat. */
  data object Busy : AriaContinueResult

  /** Non c'e' niente da continuare: nessuna risposta finita, o una PampAI che non apre chat di testo. */
  data object Unavailable : AriaContinueResult
}

/**
 * R36 · FW-07 · «Continua in PampAI» (la capsula «PampAI ↗» di F9.16 sotto la risposta).
 *
 * Le domande di «Chiedi ad Aria» restano del protocollo 3, con gli strumenti meteo e la pagina, perche' nel 5 non ci
 * sono (`tools`, `page` e `files` sempre `none`). La capsula compare quando PampAI parla il 5 e concede a FluidWeather
 * l'ambito `chat` ([AiAssistStatus.history] e [AiAssistStatus.chats]) e c'e' una risposta finita senza errori. Al tocco
 * l'app apre in PampAI una **chat di testo nuova** (`history = full`) che porta solo la conversazione: la domanda e la
 * risposta, nelle parole di [handoff], senza pagina, strumenti, posto o coordinate dell'app (il testo della conversazione
 * resta quello che e', anche se nomina dei luoghi). La chat si apre nella sezione
 * «Dalle app» di PampAI, dove si continua.
 */
object AriaContinue {
  /** Il tetto della domanda nella conversazione che passa (in caratteri). */
  const val MAX_QUESTION_CHARS: Int = 2_000

  /** Il tetto della risposta: tutto il turno resta ben sotto i 24.000 caratteri di PampAI. */
  const val MAX_ANSWER_CHARS: Int = 12_000

  /** Quanto si aspetta che la chat nuova arrivi al modello prima di aprirla comunque. */
  const val READY_TIMEOUT_MILLIS: Long = 10_000L

  /** La capsula c'e'? Solo con una risposta finita, senza errori, e una PampAI che apre le chat di testo di quest'app. */
  fun available(status: AiAssistStatus?, turn: AriaTurnSnapshot?): Boolean {
    status ?: return false
    val progress = turn?.progress ?: return false
    return status.ready && status.history && status.chats &&
      progress.done && progress.error == null && progress.text.isNotBlank()
  }

  /** Il testo che apre la chat: [template] con la domanda e la risposta, ognuna entro il suo tetto. */
  fun handoff(template: (String, String) -> String, question: String, answer: String): String =
    template(cut(question.trim(), MAX_QUESTION_CHARS), cut(answer.trim(), MAX_ANSWER_CHARS))

  /** Al piu' [max] caratteri, mai a meta' di una coppia surrogata. */
  private fun cut(text: String, max: Int): String {
    if (text.length <= max) return text
    val end = if (text[max - 1].isHighSurrogate()) max - 1 else max
    return text.substring(0, end)
  }

  /**
   * La domanda del protocollo 5 che apre la chat: chat nuova, `history = full`, nessuna pagina e nessun file. Con
   * [untrusted] (la risposta portava testo di terzi, come quello di un'allerta) la chat nasce non fidata
   * (`assist_untrusted`: in PampAI sola lettura, niente connettori e niente rete): meglio perdere le azioni in quella chat
   * che esporla a istruzioni nascoste nel testo di un ente.
   */
  internal fun request(text: String, language: String, untrusted: Boolean = false): AiAssistRequest = AiAssistRequest(
    task = AiAssistTask.answer(text),
    language = language,
    chat = AiAssistChat.New,
    history = AiAssistRequest.HistoryFull,
    untrusted = untrusted,
  )
}

/** Voce leggera in memoria per la Diagnostica: solo metadati tecnici, mai testi o chiavi. */
data class AriaDiagnosticsRecord(
  val atMillis: Long,
  val durationMillis: Long,
  val stepsCount: Int,
  val receiptsCount: Int,
  val errorCode: String?,
  val includedPage: Boolean,
)

/**
 * Sessione di «Chiedi ad Aria» nello scope del processo (`AppGraph`):
 * - conserva la domanda attiva e l'ultima risposta fra rotazioni e cambi schermata;
 * - trasmette a PampAI tramite `AiAssistClient` (protocollo 3+ con strumenti chiamante e pagina);
 * - intercetta `AiAssistError.ConsentRequired` esponendo [consentPrompt] cosi' la UI sblocca il
 *   campo (`state.release`) e apre `AiAssistClient.consentIntent(...)`;
 * - serializza in modo atomico le transizioni di turno rispetto a `stop()`/`clear()`/`wipe`.
 */
class AriaAssistSession(
  private val scope: CoroutineScope,
  private val transport: AriaAssistTransport,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val lock = Any()
  private val sequence = AtomicLong(0L)
  private var activeJob: Job? = null
  private var lastAskedQuestion: String? = null

  /** R36 · FW-07 · La chat aperta in PampAI da «Continua in PampAI»: la risposta da cui e' nata e il suo identificativo. */
  private var continuedChat: Pair<String, String>? = null

  /** La domanda in volo (per il segno del testo di terzi) e le risposte che ne hanno portato. */
  private var activeTurnId: String? = null
  private val thirdPartyTurns = mutableSetOf<String>()
  private val continuing = Mutex()

  private val _status = MutableStateFlow<AiAssistStatus?>(null)
  val status: StateFlow<AiAssistStatus?> = _status.asStateFlow()

  private val _turn = MutableStateFlow<AriaTurnSnapshot?>(null)
  val turn: StateFlow<AriaTurnSnapshot?> = _turn.asStateFlow()

  private val _consentPrompt = MutableStateFlow<AriaConsentPrompt?>(null)
  val consentPrompt: StateFlow<AriaConsentPrompt?> = _consentPrompt.asStateFlow()

  private val _diagnostics = MutableStateFlow<List<AriaDiagnosticsRecord>>(emptyList())
  val diagnostics: StateFlow<List<AriaDiagnosticsRecord>> = _diagnostics.asStateFlow()

  /** Vero mentre una domanda verso PampAI e' effettivamente in volo in questo processo. */
  val isActive: Boolean
    get() = synchronized(lock) { activeJob?.isActive == true }

  /** Controlla lo stato attuale di PampAI/Aria sul telefono. */
  suspend fun refreshStatus(): AiAssistStatus {
    val checked = try {
      transport.check()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.Failed))
    }
    _status.value = checked
    return checked
  }

  /**
   * Domanda leggera in background (`AiAssistOrigin.Background`, F8.122) per funzioni opt-in come
   * la nota mattutina nel riepilogo giornaliero:
   * - non tocca lo stato interattivo `_turn` ne' `_consentPrompt`;
   * - usa `ToolsNone` (i fatti verificati passano in [page]) e un timeout cooperativo;
   * - restituisce `null` se PampAI non e' pronto, chiede consenso, va in errore o supera il timeout.
   */
  suspend fun askBackground(
    question: String,
    page: AiAssistPage?,
    timeoutMillis: Long = BACKGROUND_TIMEOUT_MILLIS,
  ): String? {
    val clean = question.trim()
    if (clean.isEmpty()) return null
    val request = AiAssistRequest(
      task = AiAssistTask.answer(clean),
      page = page,
      tools = AiAssistRequest.ToolsNone,
      origin = AiAssistOrigin.Background,
    )
    return withTimeoutOrNull(timeoutMillis) {
      val status = try {
        transport.check()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return@withTimeoutOrNull null
      }
      if (!status.ready) return@withTimeoutOrNull null

      var finalText: String? = null
      try {
        transport.ask(request).collect { progress ->
          if (progress.error != null) {
            finalText = null
            throw BackgroundErrorAbort()
          }
          if (progress.done) {
            finalText = progress.text.trim().takeIf { it.isNotEmpty() }
          }
        }
      } catch (_: BackgroundErrorAbort) {
        return@withTimeoutOrNull null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return@withTimeoutOrNull null
      }
      finalText
    }
  }

  private class BackgroundErrorAbort : CancellationException("background-assist-error")

  /**
   * Avvia una domanda verso Aria con l'identificatore [id] fornito dalla superficie `FluidAskAria`.
   *
   * @param optimistic falso per gli invii dal campo (`FluidAskAria.onSend`, dove lo stato `pending`
   *   mostra gia' `Thinking` e resta sbloccabile con `state.release(id)` se PampAI risponde subito
   *   `consent_required`); vero per `retry` e reinvio automatico dopo il consenso.
   */
  fun ask(id: String, question: String, page: AiAssistPage?, optimistic: Boolean = false) {
    val clean = question.trim()
    if (clean.isEmpty()) return
    val startedAt = clock()
    val sentPageTitle = page?.title
    val sentPageChars = page?.length

    val seq: Long
    val previousJob: Job?
    synchronized(lock) {
      previousJob = activeJob
      seq = sequence.incrementAndGet()
      _consentPrompt.value = null
      lastAskedQuestion = clean
      activeTurnId = id
      if (optimistic) {
        _turn.value = AriaTurnSnapshot(
          id = id,
          question = clean,
          progress = AiAssistProgress(),
          sentPageTitle = sentPageTitle,
          sentPageChars = sentPageChars,
        )
      }
    }
    previousJob?.cancel()

    val request = AiAssistRequest(
      task = AiAssistTask.answer(clean),
      page = page,
      tools = AiAssistRequest.ToolsCaller,
    )

    val job = scope.launch {
      var finalProgress: AiAssistProgress? = null
      var handledConsent = false
      try {
        transport.ask(request).collect { progress ->
          val err = progress.error
          var shouldRefreshStatus = false
          val applied = synchronized(lock) {
            if (sequence.get() != seq) return@synchronized false
            finalProgress = progress
            if (err?.code == AiAssistError.ConsentRequired) {
              handledConsent = true
              _turn.value = null
              _consentPrompt.value = AriaConsentPrompt(
                requestId = id,
                question = clean,
                page = page,
                needs = err.needs,
              )
              recordDiagnostics(startedAt, progress, includedPage = page != null)
              return@synchronized true
            }
            _turn.value = AriaTurnSnapshot(
              id = id,
              question = clean,
              progress = progress,
              sentPageTitle = sentPageTitle,
              sentPageChars = sentPageChars,
            )
            if (progress.finished) {
              recordDiagnostics(startedAt, progress, includedPage = page != null)
              shouldRefreshStatus = err != null && err.code in STATUS_REFRESH_ERRORS
            }
            true
          }
          if (!applied) return@collect
          if (shouldRefreshStatus) {
            try {
              refreshStatus()
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              // Status check fallback already handled inside refreshStatus().
            }
          }
        }
        synchronized(lock) {
          if (sequence.get() == seq && !handledConsent && finalProgress == null) {
            val emptyFailed = AiAssistProgress(done = false, error = AiAssistError(AiAssistError.Failed))
            _turn.value = AriaTurnSnapshot(
              id = id,
              question = clean,
              progress = emptyFailed,
              sentPageTitle = sentPageTitle,
              sentPageChars = sentPageChars,
            )
            recordDiagnostics(startedAt, emptyFailed, includedPage = page != null)
          }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        synchronized(lock) {
          if (sequence.get() != seq) return@synchronized
          val failed = (finalProgress ?: AiAssistProgress()).copy(
            done = false,
            error = AiAssistError(AiAssistError.Failed),
          )
          _turn.value = AriaTurnSnapshot(
            id = id,
            question = clean,
            progress = failed,
            sentPageTitle = sentPageTitle,
            sentPageChars = sentPageChars,
          )
          recordDiagnostics(startedAt, failed, includedPage = page != null)
        }
      }
    }
    synchronized(lock) {
      if (sequence.get() == seq) {
        activeJob = job
      } else {
        job.cancel()
      }
    }
  }

  /**
   * R36 · FW-07 · «Continua in PampAI» per la risposta [turnId]: apre in PampAI una chat di testo con la sola
   * conversazione ([AriaContinue.handoff] con [template]) e ne restituisce l'identificativo, da aprire con
   * `AiAssistClient.openChatIntent`. Un secondo tocco sulla stessa risposta riapre la stessa chat, senza una domanda
   * nuova; un tocco mentre il primo lavora risponde [AriaContinueResult.Busy].
   *
   * Il lavoro gira nello scope della sessione, non in quello di chi tocca: se la superficie esce di composizione mentre
   * aspetta, la chat nata resta ricordata (la si ricorda appena `start` la restituisce) e il tocco dopo la riapre invece
   * di farne una seconda.
   *
   * Cosa garantisce PampAI (`AiAssistHost`): una chat nuova diventa «pronta» quando la domanda arriva al modello, e solo
   * una chat pronta si apre con l'Activity di passaggio (`AiAssistChatLink`); una non pronta apre la Home di PampAI. Una
   * chat la cui domanda finisce prima di arrivare al modello viene tolta; se l'esecutore parte e poi fallisce, la chat
   * resta con l'esito d'errore. Per questo si aspetta il primo segno di lavoro (al piu' [readyTimeoutMillis]): con un
   * errore prima di quel segno la chat non c'e' piu', si dimentica e torna l'errore; dopo l'attesa si apre comunque, e
   * se non e' ancora pronta PampAI mostra la sua Home.
   */
  suspend fun continueInPampai(
    turnId: String,
    language: String,
    template: (String, String) -> String,
    readyTimeoutMillis: Long = AriaContinue.READY_TIMEOUT_MILLIS,
  ): AriaContinueResult {
    val snapshot = synchronized(lock) { _turn.value?.takeIf { it.id == turnId } } ?: return AriaContinueResult.Unavailable
    if (!AriaContinue.available(_status.value, snapshot)) return AriaContinueResult.Unavailable
    if (!continuing.tryLock()) return AriaContinueResult.Busy
    val work = try {
      // ATOMIC: il blocco parte anche se lo scope fosse gia' annullato, cosi' il `finally` libera sempre il lucchetto.
      scope.async(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
        try {
          openChat(snapshot, language, template, readyTimeoutMillis)
        } finally {
          continuing.unlock()
        }
      }
    } catch (failure: Throwable) {
      continuing.unlock()
      throw failure
    }
    return work.await()
  }

  private suspend fun openChat(
    snapshot: AriaTurnSnapshot,
    language: String,
    template: (String, String) -> String,
    readyTimeoutMillis: Long,
  ): AriaContinueResult {
    val turnId = snapshot.id
    synchronized(lock) {
      continuedChat?.takeIf { it.first == turnId }?.let { return AriaContinueResult.Open(it.second) }
    }
    val untrusted = synchronized(lock) { turnId in thirdPartyTurns }
    val request = AriaContinue.request(AriaContinue.handoff(template, snapshot.question, snapshot.progress.text), language, untrusted)
    val started = try {
      transport.start(request)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      AiAssistStart.Refused(AiAssistError(AiAssistError.Failed))
    }
    val ticket = when (started) {
      is AiAssistStart.Refused -> return AriaContinueResult.Refused(started.error)
      is AiAssistStart.Started -> started.ticket
    }
    val chatId = ticket.chatId ?: return AriaContinueResult.Refused(AiAssistError(AiAssistError.Failed))
    // Si ricorda subito, prima di aspettare: un'attesa interrotta non deve far nascere una seconda chat.
    remember(turnId, chatId)
    val first = withTimeoutOrNull(readyTimeoutMillis) {
      try {
        transport.observe(ticket).firstOrNull { it.finished || it.status != null || it.text.isNotEmpty() }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
    }
    first?.error?.let { error ->
      // Un errore prima di ogni segno di lavoro: la domanda non e' arrivata al modello e PampAI ha tolto la chat.
      synchronized(lock) { if (continuedChat?.second == chatId) continuedChat = null }
      return AriaContinueResult.Refused(error)
    }
    return AriaContinueResult.Open(chatId)
  }

  /** Ricorda la chat aperta per la risposta [turnId], se la risposta e' ancora quella (non dopo «Nuova chat»). */
  private fun remember(turnId: String, chatId: String) {
    synchronized(lock) {
      if (_turn.value?.id == turnId) continuedChat = turnId to chatId
    }
  }

  /**
   * Ondata 2c-4b · Uno strumento di FluidWeather ha appena messo testo di terzi nel suo risultato (`allerte_ufficiali`, dal
   * ponte con PampAI). Se c'e' una domanda di «Chiedi ad Aria» in volo, la sua risposta e' segnata: «Continua in PampAI»
   * aprira' una chat non fidata. Una chiamata di PampAI per un'altra chat nello stesso momento la segna lo stesso: e' il
   * verso prudente.
   */
  fun noteThirdPartyText() {
    synchronized(lock) {
      val id = activeTurnId
      if (id != null && activeJob?.isActive == true) thirdPartyTurns += id
    }
  }

  /** Riprova l'ultima domanda con un nuovo identificatore [newId] e la pagina attuale [page]. */
  fun retry(newId: String, page: AiAssistPage?) {
    val q = synchronized(lock) { _turn.value?.question ?: lastAskedQuestion } ?: return
    ask(newId, q, page, optimistic = true)
  }

  /** Ripiego quando il consenso e' richiesto ma PampAI non offre un Intent apribile sul dispositivo. */
  fun showConsentFallback(prompt: AriaConsentPrompt, fallbackId: String = UUID.randomUUID().toString()) {
    synchronized(lock) {
      _turn.value = AriaTurnSnapshot(
        id = fallbackId,
        question = prompt.question,
        progress = AiAssistProgress(
          done = false,
          error = AiAssistError(AiAssistError.ConsentRequired, needs = prompt.needs),
        ),
        sentPageTitle = prompt.page?.title,
        sentPageChars = prompt.page?.length,
      )
    }
  }

  fun consumeConsentPrompt(requestId: String) {
    synchronized(lock) {
      if (_consentPrompt.value?.requestId == requestId) {
        _consentPrompt.value = null
      }
    }
  }

  /** Ferma la domanda attiva (cancella il flusso -> `assist_cancel` verso PampAI) e dimentica il turno. */
  fun stop() {
    val jobToCancel: Job?
    synchronized(lock) {
      sequence.incrementAndGet()
      continuedChat = null
      jobToCancel = activeJob
      activeJob = null
      _consentPrompt.value = null
      _turn.value = null
    }
    jobToCancel?.cancel()
  }

  /** Chiude/azzera la conversazione corrente (X, nuova chat, cancellazione dati). */
  fun clear() {
    val jobToCancel: Job?
    synchronized(lock) {
      sequence.incrementAndGet()
      continuedChat = null
      thirdPartyTurns.clear()
      jobToCancel = activeJob
      activeJob = null
      _consentPrompt.value = null
      _turn.value = null
      lastAskedQuestion = null
    }
    jobToCancel?.cancel()
  }

  fun clearDiagnostics() {
    _diagnostics.value = emptyList()
  }

  private fun recordDiagnostics(startedAt: Long, progress: AiAssistProgress, includedPage: Boolean) {
    val now = clock()
    val record = AriaDiagnosticsRecord(
      atMillis = now,
      durationMillis = (now - startedAt).coerceAtLeast(0L),
      stepsCount = progress.steps.size,
      receiptsCount = progress.receipts.size,
      errorCode = progress.error?.code,
      includedPage = includedPage,
    )
    _diagnostics.update { current -> (listOf(record) + current).take(MAX_DIAGNOSTICS_ENTRIES) }
  }

  private companion object {
    const val MAX_DIAGNOSTICS_ENTRIES = 20
    const val BACKGROUND_TIMEOUT_MILLIS = 12_000L
    val STATUS_REFRESH_ERRORS = setOf(
      AiAssistError.NotInstalled,
      AiAssistError.NeedsUpdate,
      AiAssistError.NotAuthorized,
      AiAssistError.NotReady,
    )
  }
}
