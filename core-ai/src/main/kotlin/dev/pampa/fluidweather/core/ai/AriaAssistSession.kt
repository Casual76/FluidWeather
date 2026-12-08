package dev.pampa.fluidweather.core.ai

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClient
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistOrigin
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTask
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Astrazione testabile del ponte `AiAssistClient` verso PampAI/Aria. */
interface AriaAssistTransport {
  suspend fun check(): AiAssistStatus
  fun ask(request: AiAssistRequest): Flow<AiAssistProgress>

  companion object {
    fun of(client: AiAssistClient): AriaAssistTransport = object : AriaAssistTransport {
      override suspend fun check(): AiAssistStatus = client.check()
      override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = client.ask(request)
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
