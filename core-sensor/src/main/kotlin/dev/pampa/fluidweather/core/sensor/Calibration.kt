package dev.pampa.fluidweather.core.sensor

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.antigravity.fluidengine.foundation.live.FluidLiveAction
import dev.antigravity.fluidengine.foundation.live.FluidLiveKind
import dev.antigravity.fluidengine.foundation.live.FluidLiveOrigin
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLiveTime
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.model.CalibrationBurst
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationMath
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationReferenceSample
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationSegment
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationSegments
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.strings.R

/**
 * La taratura iniziale: una raffica a 1 Hz in un foreground service, cosi' l'utente puo'
 * andarsene dalla schermata (e dall'app) mentre il sensore lavora; poi i **tratti fermi** della
 * raffica, ciascuno ridotto al mare con la propria quota e confrontato col riferimento dei
 * provider piu' vicino nel tempo e nello spazio, votano il bias.
 *
 * Non e' come funzionava prima, e la differenza e' il motivo per cui e' stata riscritta: c'era una
 * mediana sola, una quota sola (la mediana di tutte) e un riferimento solo, chiesto a raffica
 * finita. Chi in quei dieci minuti passava per tre paesi a quote diverse veniva confrontato con
 * l'ultimo, e il bias che ne usciva non descriveva nessuno dei tre — dieci metri di quota valgono
 * circa 1,2 hPa, e la taratura intera vale qualche decimo.
 *
 * Il progresso e' osservabile: la home lo mostra come barra, la notifica pure.
 */
class CalibrationController(
  private val context: Context,
  private val engine: SamplingEngine,
  private val repository: PressureRepository,
  private val store: CalibrationStore,
  /** La pressione al mare dei provider **qui e adesso**, con il suo quando, il suo dove e la generazione wipe. */
  private val reference: suspend (observedWipeGeneration: Long?) -> CalibrationReferenceSample?,
  private val scope: CoroutineScope,
  private val wipeGuard: DataWipeGuard? = null,
  /** Come [reference], ma per un momento gia' passato; null quando i provider non lo coprono piu'. */
  private val pastReference: suspend (observedWipeGeneration: Long?, atMillis: Long) -> CalibrationReferenceSample? =
    { observed, _ -> reference(observed) },
) {

  data class Progress(
    val completedSeconds: Int,
    val totalSeconds: Int,
    /**
     * La raffica nominale e' finita ma il tempo *fermo* non basta ancora: si sta aspettando che il
     * telefono stia un po' tranquillo, invece di stimare su un tratto preso in autostrada.
     */
    val waitingForStillness: Boolean = false,
  )

  private val _progress = MutableStateFlow<Progress?>(null)

  /** null = nessuna taratura in corso. */
  val progress: StateFlow<Progress?> = _progress.asStateFlow()

  /**
   * Com'e' finita l'ultima raffica.
   *
   * Viene **dal disco**: prima era un `MutableStateFlow` in memoria, e chi riapriva l'app dopo una
   * taratura fallita non poteva piu' sapere ne' che era fallita ne' perche'. Un errore che si
   * dimentica al riavvio e' un errore che nessuno riesce a segnalare.
   */
  val lastOutcome: StateFlow<CalibrationOutcome?> =
    store.lastOutcome.stateIn(scope, SharingStarted.Eagerly, null)

  private data class PendingStartAuth(
    val token: String,
    val expectedWipeGeneration: Long?,
    val validate: () -> Boolean,
  )

  private val pendingStartAuth = AtomicReference<PendingStartAuth?>(null)

  /** Avvia il servizio; se una raffica e' gia' in corso, non fa niente. */
  fun start(
    expectedWipeGeneration: Long? = null,
    validateBeforeStart: () -> Boolean = { true },
  ): Boolean {
    if (_progress.value != null) return true
    if (!validateBeforeStart()) return false
    val guard = wipeGuard
    if (guard != null && expectedWipeGeneration != null && guard.generation() != expectedWipeGeneration) {
      return false
    }
    if (!engine.barometerAvailable) {
      scope.launch {
        if (!validateBeforeStart()) return@launch
        if (guard != null && expectedWipeGeneration != null) {
          runCatching { guard.writeIfUnchanged(expectedWipeGeneration) { store.setOutcome(CalibrationOutcome.NO_BAROMETER) } }
        } else {
          runCatching { store.setOutcome(CalibrationOutcome.NO_BAROMETER) }
        }
      }
      return true
    }
    val token = UUID.randomUUID().toString()
    val auth = PendingStartAuth(token, expectedWipeGeneration, validateBeforeStart)
    pendingStartAuth.set(auth)
    val intent = Intent(context, CalibrationService::class.java).apply {
      putExtra(CalibrationService.EXTRA_AUTH_TOKEN, token)
      if (expectedWipeGeneration != null) {
        putExtra(CalibrationService.EXTRA_EXPECTED_WIPE_GEN, expectedWipeGeneration)
      }
    }
    return runCatching {
      ContextCompat.startForegroundService(context, intent)
      true
    }.getOrElse {
      pendingStartAuth.compareAndSet(auth, null)
      scope.launch {
        if (!validateBeforeStart()) return@launch
        if (guard != null && expectedWipeGeneration != null) {
          runCatching { guard.writeIfUnchanged(expectedWipeGeneration) { store.setOutcome(CalibrationOutcome.START_FAILED) } }
        } else {
          runCatching { store.setOutcome(CalibrationOutcome.START_FAILED) }
        }
      }
      false
    }
  }

  fun cancel() {
    pendingStartAuth.set(null)
    context.stopService(Intent(context, CalibrationService::class.java))
  }

  /** Il lavoro vero, eseguito dal servizio: la raffica intera, poi la stima. */
  suspend fun run(
    expectedWipeGeneration: Long? = null,
    authToken: String? = null,
  ): CalibrationOutcome? {
    if (_progress.value != null) return null
    val guard = wipeGuard
    val pendingAuth = if (authToken != null) {
      pendingStartAuth.getAndSet(null)?.takeIf { it.token == authToken }
    } else {
      null
    }
    if (authToken != null && expectedWipeGeneration != null && pendingAuth == null) {
      // Autorizzazione gia' consumata o annullata da un wipe/switch concorrente: non avviare mai sotto un altro account.
      return null
    }
    if (pendingAuth != null && !pendingAuth.validate()) {
      return null
    }
    val observed = expectedWipeGeneration ?: pendingAuth?.expectedWipeGeneration ?: guard?.snapshotGeneration()
    if (guard != null && observed != null && guard.generation() != observed) {
      return null
    }
    val burstId = UUID.randomUUID().toString()
    val startedAt = System.currentTimeMillis()
    _progress.value = Progress(0, CalibrationBurst.DURATION_SECONDS)
    suspend fun writeStore(block: suspend () -> Unit): Boolean = try {
      if (guard != null && observed != null) {
        guard.writeIfUnchanged(observed) { block(); true } != null
      } else {
        block()
        true
      }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      false
    }
    try {
      writeStore { store.setOutcome(null) }
      val references = mutableListOf<CalibrationReferenceSample>()
      // Un riferimento **prima** di cominciare, non solo alla fine: se la rete c'e' adesso e fra
      // dieci minuti no, dieci minuti di campioni non si buttano per quello.
      runCatching { reference(observed) }.getOrNull()?.let { references += it }

      var elapsedSeconds = 0
      var stored = 0
      var segments = emptyList<CalibrationSegment>()

      while (true) {
        if (guard != null && observed != null && guard.generation() != observed) return null
        val chunk = if (elapsedSeconds == 0) {
          CalibrationBurst.DURATION_SECONDS
        } else {
          minOf(EXTENSION_SECONDS, CalibrationBurst.MAX_DURATION_SECONDS - elapsedSeconds)
        }
        if (chunk <= 0) break
        val extending = elapsedSeconds > 0
        val usefulBefore = CalibrationSegments.usefulSeconds(segments)
        stored += engine.collect(
          source = SampleSource.CALIBRATION,
          durationSeconds = chunk,
          // Un id solo per tutte le tranche: la raffica e' una, e deve poter essere ritrovata con
          // una query sola sia dalla stima sia dal ritentativo.
          burstId = burstId,
          contextRefreshSeconds = CalibrationBurst.CONTEXT_REFRESH_SECONDS,
          expectedWipeGeneration = observed,
        ) { completed, total ->
          _progress.value = if (extending) {
            // Da qui in poi il progresso conta i secondi **utili**, non quelli passati: dire a chi
            // sta camminando che manca poco quando non e' vero e' peggio che dire che si aspetta.
            Progress(usefulBefore, CalibrationBurst.MIN_STABLE_SECONDS, waitingForStillness = true)
          } else {
            Progress(completed, total)
          }
        }
        if (guard != null && observed != null && guard.generation() != observed) return null
        elapsedSeconds += chunk
        runCatching { reference(observed) }.getOrNull()?.let { references += it }
        segments = CalibrationSegments.of(
          runCatching { repository.samplesOfBurst(burstId) }.getOrDefault(emptyList()),
        )
        if (CalibrationSegments.usefulSeconds(segments) >= CalibrationBurst.MIN_STABLE_SECONDS) break
        if (elapsedSeconds >= CalibrationBurst.MAX_DURATION_SECONDS) break
      }

      if (guard != null && observed != null && guard.generation() != observed) return null
      if (stored == 0) {
        writeStore { store.setOutcome(CalibrationOutcome.NO_READINGS) }
        return CalibrationOutcome.NO_READINGS
      }
      if (segments.isEmpty()) {
        // Mezz'ora e nemmeno un minuto fermo: una stima si potrebbe anche fare, ma sarebbe la
        // pressione di una cabina spacciata per quella di un posto.
        writeStore { store.setOutcome(CalibrationOutcome.TOO_MUCH_MOVEMENT) }
        return CalibrationOutcome.TOO_MUCH_MOVEMENT
      }
      if (references.isEmpty()) {
        // La raffica resta in archivio e in sospeso: la stima si ritenta appena i provider
        // rispondono, senza chiedere altri dieci minuti a nessuno.
        writeStore {
          store.setPendingBurst(
            PendingCalibrationBurst(burstId, startedAt, System.currentTimeMillis()),
          )
          store.setOutcome(CalibrationOutcome.NO_REFERENCE)
        }
        return CalibrationOutcome.NO_REFERENCE
      }
      val endedAt = System.currentTimeMillis()
      val record = CalibrationMath.estimateSegments(segments, references, endedAt)?.copy(measuredAtMillis = endedAt)
      if (record == null) {
        writeStore { store.setOutcome(CalibrationOutcome.TOO_FEW) }
        return CalibrationOutcome.TOO_FEW
      }
      val saved = writeStore {
        store.save(record)
        store.setPendingBurst(null)
        store.setOutcome(CalibrationOutcome.OK)
      }
      return if (saved) CalibrationOutcome.OK else null
    } finally {
      _progress.value = null
    }
  }

  /**
   * Ritenta la stima su una raffica **gia' in archivio**, senza rifare i dieci minuti.
   *
   * La frase che l'utente legge quando manca il riferimento ("la raffica e' in archivio, riprova
   * la stima") prometteva questo da sempre, e questo non esisteva: `run()` ripartiva ogni volta da
   * capo. Adesso la chiamano l'avvio dell'app e il tasto delle impostazioni.
   *
   * Vero se la taratura e' stata salvata adesso.
   */
  suspend fun retryPendingEstimate(): Boolean {
    if (_progress.value != null) return false
    val guard = wipeGuard
    val observed = guard?.snapshotGeneration()
    val pending = runCatching { store.pendingBurst.first() }.getOrNull() ?: return false
    // Una taratura misurata dopo questa raffica la supera: non c'e' piu' niente da ritentare. Una piu' vecchia e' proprio
    // quella che l'utente ha voluto rifare, anche se intanto un giro in background l'ha ritoccata; e se non si sa quando e'
    // stata misurata, o la data e' nel futuro (telefono allora avanti), vince la raffica.
    val saved = runCatching { store.current() }.getOrNull()
    if (saved?.measuredAtMillis?.let { it in pending.endedAtMillis..System.currentTimeMillis() } == true) {
      if (guard != null && observed != null) {
        guard.writeIfUnchanged(observed) { runCatching { store.setPendingBurst(null) } }
      } else {
        runCatching { store.setPendingBurst(null) }
      }
      return false
    }
    val samples = runCatching { repository.samplesOfBurst(pending.burstId) }.getOrDefault(emptyList())
    if (samples.isEmpty()) {
      // La potatura dell'archivio se l'e' portata via: non tornera'.
      if (guard != null && observed != null) {
        guard.writeIfUnchanged(observed) { runCatching { store.setPendingBurst(null) } }
      } else {
        runCatching { store.setPendingBurst(null) }
      }
      return false
    }
    val segments = CalibrationSegments.of(samples)
    if (segments.isEmpty()) {
      val clearPending: suspend () -> Unit = {
        store.setPendingBurst(null)
        store.setOutcome(CalibrationOutcome.TOO_MUCH_MOVEMENT)
      }
      if (guard != null && observed != null) {
        guard.writeIfUnchanged(observed) { runCatching { clearPending() } }
      } else {
        runCatching { clearPending() }
      }
      return false
    }
    // Il riferimento giusto e' la pressione di quando si e' misurato. Quella di adesso puo' distare diversi hPa: meglio di
    // niente se una taratura non c'e', mai al posto di una buona.
    val target = runCatching { pastReference(observed, pending.endedAtMillis) }.getOrNull()
      ?: (if (saved == null) runCatching { reference(observed) }.getOrNull() else null)
      ?: return false
    val record = CalibrationMath.estimateSegments(segments, listOf(target), System.currentTimeMillis())
      ?.copy(measuredAtMillis = pending.endedAtMillis)
      ?: return false
    val writeRecord: suspend () -> Boolean = {
      try {
        store.save(record)
        store.setPendingBurst(null)
        store.setOutcome(CalibrationOutcome.OK)
        true
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        false
      }
    }
    return if (guard != null && observed != null) {
      guard.writeIfUnchanged(observed) { writeRecord() } == true
    } else {
      writeRecord()
    }
  }

  private companion object {
    /**
     * Di quanto si allunga la raffica per volta quando il tempo fermo non basta.
     *
     * Due minuti: abbastanza da poter contenere un tratto valido (il minimo e' un minuto), poco
     * abbastanza da accorgersi presto che l'utente si e' fermato e chiudere.
     */
    const val EXTENSION_SECONDS = 120
  }
}

internal const val CALIBRATION_LIVE_ID: String = "calibration"
internal const val CALIBRATION_LIVE_KIND: String = "barometer-calibration"
internal const val CALIBRATION_OPEN_URI: String = "fluidweather://open/settings-engine"

/** Modello puro del Live Update di taratura, verificabile nei test JVM. */
internal fun buildCalibrationLiveUpdate(
  progress: CalibrationController.Progress?,
  nowElapsedMillis: Long,
  title: String,
  runningText: String,
  waitingText: String,
  cancelLabel: String,
  onCancel: () -> Unit,
): FluidLiveUpdate {
  val total = (progress?.totalSeconds ?: CalibrationBurst.DURATION_SECONDS).coerceAtLeast(1)
  val done = (progress?.completedSeconds ?: 0).coerceIn(0, total)
  val waiting = progress?.waitingForStillness == true
  val remainingSeconds = (total - done).coerceAtLeast(0)
  // L'ancora del conto alla rovescia si riallinea al progresso vero e si spegne quando i campioni
  // sono finiti (`remainingSeconds == 0`, fase di stima/rete), cosi' il chip non scende mai sotto 0:00.
  val time = if (waiting || remainingSeconds == 0) {
    null
  } else {
    FluidLiveTime.until(nowElapsedMillis + remainingSeconds * 1000L)
  }
  return FluidLiveUpdate(
    id = CALIBRATION_LIVE_ID,
    kind = FluidLiveKind.custom(CALIBRATION_LIVE_KIND, promotable = true),
    title = title,
    text = if (waiting) waitingText else runningText,
    progress = if (waiting) null else (done.toFloat() / total.toFloat()).coerceIn(0f, 1f),
    time = time,
    actions = listOf(
      FluidLiveAction(
        label = cancelLabel,
        onClick = onCancel,
        destructive = true,
        key = "cancel",
      ),
    ),
    open = CALIBRATION_OPEN_URI,
    origin = FluidLiveOrigin.User,
  )
}

/**
 * Il servizio che tiene vivo il processo per i dieci minuti della raffica, pubblicato come
 * Live Update Android 16 (e notifica progressiva sotto API 36) tramite `engine-notify`.
 */
class CalibrationService : Service() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var runJob: Job? = null
  private var finished = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    val runtime = sensorRuntime()
    val controller = runtime.calibrationController
    startInForeground(controller, controller.progress.value)
    if (runJob?.isActive == true) return START_NOT_STICKY

    val collector = scope.launch {
      var lastWaiting: Boolean? = null
      var lastBucket = -1
      var lastFinishedBurst = false
      controller.progress.collect { progress ->
        if (progress == null) return@collect
        val bucket = progress.completedSeconds / PROGRESS_UPDATE_STEP_SECONDS
        val stateChanged = progress.waitingForStillness != lastWaiting
        val reachedEnd = progress.completedSeconds >= progress.totalSeconds
        if (stateChanged || bucket != lastBucket || (reachedEnd && !lastFinishedBurst)) {
          lastWaiting = progress.waitingForStillness
          lastBucket = bucket
          lastFinishedBurst = reachedEnd
          FluidNotify.get(this@CalibrationService).liveUpdates.publish(
            liveUpdate(controller, progress),
          )
        }
      }
    }
    val authToken = intent?.getStringExtra(EXTRA_AUTH_TOKEN)
    val expectedWipeGen = if (intent?.hasExtra(EXTRA_EXPECTED_WIPE_GEN) == true) {
      intent.getLongExtra(EXTRA_EXPECTED_WIPE_GEN, -1L)
    } else {
      null
    }
    runJob = scope.launch {
      var outcome: CalibrationOutcome? = null
      try {
        if (!withContext(Dispatchers.Default) { runtime.ensureStorageRecovered() }) {
          return@launch
        }
        outcome = withContext(Dispatchers.Default) {
          controller.run(expectedWipeGeneration = expectedWipeGen, authToken = authToken)
        }
      } finally {
        collector.cancel()
        val live = FluidNotify.get(this@CalibrationService).liveUpdates
        val liveOutcome = outcome?.let(::toLiveOutcome)
        if (liveOutcome != null) {
          finished = true
          live.finish(CALIBRATION_LIVE_ID, liveOutcome)
        } else {
          live.remove(CALIBRATION_LIVE_ID)
        }
        ServiceCompat.stopForeground(this@CalibrationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
      }
    }
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    if (!finished) {
      FluidNotify.get(this).liveUpdates.remove(CALIBRATION_LIVE_ID)
    }
    scope.cancel()
    super.onDestroy()
  }

  private fun startInForeground(controller: CalibrationController, progress: CalibrationController.Progress?) {
    val notification = FluidNotify.get(this).liveUpdates.foreground(
      liveUpdate(controller, progress),
      NOTIFICATION_ID,
    )
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    } else {
      0
    }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
  }

  private fun liveUpdate(controller: CalibrationController, progress: CalibrationController.Progress?): FluidLiveUpdate {
    val total = progress?.totalSeconds ?: CalibrationBurst.DURATION_SECONDS
    val done = progress?.completedSeconds ?: 0
    // Quando si aspetta la calma, dire "4:30 di 10:00" sarebbe una bugia: quei minuti sono passati
    // ma non contano, e chi legge deve sapere che tocca a lui fermarsi un attimo.
    val runningText = getString(
      R.string.calib_running_text,
      "${done / 60}:${String.format(Locale.getDefault(), "%02d", done % 60)}",
      "${total / 60}:00",
    )
    return buildCalibrationLiveUpdate(
      progress = progress,
      nowElapsedMillis = SystemClock.elapsedRealtime(),
      title = getString(R.string.calib_running_title),
      runningText = runningText,
      waitingText = getString(R.string.calib_waiting_still),
      cancelLabel = getString(R.string.common_cancel),
      onCancel = { controller.cancel() },
    )
  }

  private fun toLiveOutcome(outcome: CalibrationOutcome): FluidLiveOutcome = when (outcome) {
    CalibrationOutcome.OK -> FluidLiveOutcome.succeeded(getString(R.string.calib_done_text))
    CalibrationOutcome.NO_BAROMETER -> FluidLiveOutcome.failed(getString(R.string.calib_no_barometer))
    CalibrationOutcome.NO_READINGS -> FluidLiveOutcome.failed(getString(R.string.calib_no_readings))
    CalibrationOutcome.TOO_MUCH_MOVEMENT -> FluidLiveOutcome.failed(getString(R.string.calib_too_much_movement))
    CalibrationOutcome.NO_REFERENCE -> FluidLiveOutcome.failed(getString(R.string.calib_no_reference))
    CalibrationOutcome.TOO_FEW -> FluidLiveOutcome.failed(getString(R.string.calib_too_few))
    CalibrationOutcome.START_FAILED -> FluidLiveOutcome.failed(getString(R.string.calib_start_failed_short))
  }

  internal companion object {
    const val EXTRA_AUTH_TOKEN = "dev.pampa.fluidweather.calib.AUTH_TOKEN"
    const val EXTRA_EXPECTED_WIPE_GEN = "dev.pampa.fluidweather.calib.EXPECTED_WIPE_GEN"
    private const val NOTIFICATION_ID = 42
    private const val PROGRESS_UPDATE_STEP_SECONDS = 15
  }
}
