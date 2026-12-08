package dev.pampa.fluidweather.core.sensor

import dev.pampa.fluidweather.core.model.ManualBurst
import dev.pampa.fluidweather.core.model.SampleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * La raffica manuale: 5 minuti a 1 Hz. Vive nello scope dell'applicazione, non della schermata:
 * ruotare il telefono o navigare altrove non butta via i minuti gia' raccolti — e annullarla
 * conserva comunque i campioni gia' archiviati, perche' il motore inserisce lettura per lettura.
 */
class ManualBurstController internal constructor(
  private val isWipeGenCurrent: (Long) -> Boolean,
  private val collectBurst: suspend (
    expectedWipeGeneration: Long?,
    onProgress: (Int, Int) -> Unit,
  ) -> Unit,
  private val scope: CoroutineScope,
) {

  constructor(
    engine: SamplingEngine,
    scope: CoroutineScope,
  ) : this(
    isWipeGenCurrent = { expected -> engine.isWipeGenerationCurrent(expected) },
    collectBurst = { expectedGen, onProgress ->
      engine.collect(
        source = SampleSource.MANUAL_BURST,
        durationSeconds = ManualBurst.DURATION_SECONDS,
        expectedWipeGeneration = expectedGen,
        onProgress = onProgress,
      )
    },
    scope = scope,
  )

  data class Progress(val completedSeconds: Int, val totalSeconds: Int)

  private val _progress = MutableStateFlow<Progress?>(null)

  /** null = nessuna raffica in corso. */
  val progress: StateFlow<Progress?> = _progress.asStateFlow()

  private var job: Job? = null

  /**
   * Avvia una raffica manuale di 5 minuti a 1 Hz; se [expectedWipeGeneration] o [validateBeforeStart]
   * sono forniti (es. da PampAI), riverifica la sessione prima di iniziare e propaga la generazione
   * al [SamplingEngine] cosi' un cambio account o wipe interrompe subito la raccolta.
   */
  fun start(
    expectedWipeGeneration: Long? = null,
    validateBeforeStart: () -> Boolean = { true },
  ): Boolean {
    if (!validateBeforeStart()) return false
    if (expectedWipeGeneration != null && !isWipeGenCurrent(expectedWipeGeneration)) {
      return false
    }
    if (job?.isActive == true) return true
    job = scope.launch {
      if (!validateBeforeStart()) return@launch
      if (expectedWipeGeneration != null && !isWipeGenCurrent(expectedWipeGeneration)) {
        return@launch
      }
      _progress.value = Progress(0, ManualBurst.DURATION_SECONDS)
      try {
        collectBurst(expectedWipeGeneration) { completed, total ->
          _progress.value = Progress(completed, total)
        }
      } finally {
        _progress.value = null
      }
    }
    return true
  }

  fun cancel() {
    job?.cancel()
  }
}
