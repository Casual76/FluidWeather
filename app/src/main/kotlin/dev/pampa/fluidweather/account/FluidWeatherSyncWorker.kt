package dev.pampa.fluidweather.account

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.antigravity.fluidengine.sync.FluidSyncWork
import dev.pampa.fluidweather.FluidWeatherApp
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Worker di sincronizzazione multi-dispositivo di FluidWeather:
 * - esegue sempre prima `backupService.recoverOnStartup()` per non toccare mai dati provvisori o
 *   wipe interrotti al risveglio a freddo;
 * - esegue fino a [MAX_ROUNDS] giri di `syncService.runSync()` quando emergono modifiche locali
 *   concorrenti o coda residua (`needsFollowupSync`), e se resta lavoro pendente accoda un job di
 *   follow-up dedicato (`FOLLOWUP_NAME`) usando `APPEND_OR_REPLACE` ogniqualvolta un worker di
 *   follow-up e' attivo (mai auto-cancellazione ne' perdita per `KEEP`);
 * - rispetta esattamente `Retry-After` su `429` (`SyncRunOutcome.RetryableLater`) programmando un
 *   job dedicato con `initialDelay = afterMillis`;
 * - ritenta con backoff esponenziale su rete assente e righe illeggibili (`RetryableUnreadable`),
 *   e NON genera mai retry-storm su `PendingStoreGrant` / `SignedOut` / `NoStore` / `NoE2e`.
 */
class FluidWeatherSyncWorker(
  context: Context,
  params: WorkerParameters,
) : CoroutineWorker(context, params) {

  override suspend fun doWork(): Result {
    val isFollowup = FluidWeatherSyncWork.TAG_FOLLOWUP in tags
    val isRetryAfter = FluidWeatherSyncWork.TAG_RETRY_AFTER in tags
    if (isFollowup) activeFollowupWorkers.incrementAndGet()
    if (isRetryAfter) activeRetryAfterWorkers.incrementAndGet()
    try {
      val override = testRunner
      if (override != null) {
        return execute(
          recover = override.recover,
          runSync = override.runSync,
          consumePendingFollowup = override.consumePendingFollowup,
          scheduleFollowup = {
            FluidWeatherSyncWork.requestFollowup(
              context = applicationContext,
              fromFollowupWorker = isFollowup || activeFollowupWorkers.get() > 0,
            )
          },
          scheduleRetryAfter = { delayMs ->
            FluidWeatherSyncWork.scheduleRetryAfter(
              context = applicationContext,
              delayMillis = delayMs,
              fromRetryWorker = isRetryAfter || activeRetryAfterWorkers.get() > 0,
            )
          },
          cancelRetryAfter = {
            if (!isRetryAfter) FluidWeatherSyncWork.cancelRetryAfter(applicationContext)
          },
          isRetryAfterWorker = isRetryAfter,
        )
      }
      val app = applicationContext as? FluidWeatherApp ?: return Result.failure()
      return execute(
        recover = { app.graph.recoverStorageOnStartup() },
        runSync = { app.graph.syncService.runSync(refreshAccount = true) },
        consumePendingFollowup = { app.graph.syncService.consumePendingFollowup() },
        scheduleFollowup = {
          FluidWeatherSyncWork.requestFollowup(
            context = applicationContext,
            fromFollowupWorker = isFollowup || activeFollowupWorkers.get() > 0,
          )
        },
        scheduleRetryAfter = { delayMs ->
          FluidWeatherSyncWork.scheduleRetryAfter(
            context = applicationContext,
            delayMillis = delayMs,
            fromRetryWorker = isRetryAfter || activeRetryAfterWorkers.get() > 0,
          )
        },
        cancelRetryAfter = {
          if (!isRetryAfter) FluidWeatherSyncWork.cancelRetryAfter(applicationContext)
        },
        isRetryAfterWorker = isRetryAfter,
      )
    } finally {
      if (isFollowup) activeFollowupWorkers.decrementAndGet()
      if (isRetryAfter) activeRetryAfterWorkers.decrementAndGet()
    }
  }

  internal data class TestRunner(
    val recover: suspend () -> Boolean,
    val runSync: suspend () -> SyncRunOutcome,
    val consumePendingFollowup: () -> Boolean = { false },
  )

  internal companion object {
    const val MAX_ROUNDS = 3

    internal val activeFollowupWorkers = AtomicInteger(0)
    internal val activeRetryAfterWorkers = AtomicInteger(0)

    @Volatile
    internal var testRunner: TestRunner? = null

    internal suspend fun execute(
      recover: suspend () -> Boolean,
      runSync: suspend () -> SyncRunOutcome,
      consumePendingFollowup: () -> Boolean,
      scheduleFollowup: () -> Unit,
      scheduleRetryAfter: (Long) -> Unit,
      cancelRetryAfter: () -> Unit,
      isRetryAfterWorker: Boolean = false,
    ): Result {
      if (!recover()) {
        return Result.retry()
      }
      repeat(MAX_ROUNDS) { roundIndex ->
        when (val outcome = runSync()) {
          is SyncRunOutcome.Synced -> {
            if (!isRetryAfterWorker) cancelRetryAfter()
            val more = outcome.needsFollowupSync || consumePendingFollowup()
            if (!more) return Result.success()
            if (roundIndex == MAX_ROUNDS - 1) {
              scheduleFollowup()
              return Result.success()
            }
          }
          SyncRunOutcome.RetryableOffline,
          SyncRunOutcome.RetryableUnreadable,
          SyncRunOutcome.RetryableStorageIo,
          SyncRunOutcome.ProvisionalOrRecovering -> return Result.retry()
          is SyncRunOutcome.RetryableLater -> {
            if (!outcome.alreadyScheduled) {
              scheduleRetryAfter(outcome.afterMillis)
            }
            return Result.success()
          }
          SyncRunOutcome.PendingStoreGrant,
          SyncRunOutcome.NoStore,
          SyncRunOutcome.StoreTooOld,
          SyncRunOutcome.SignedOut,
          SyncRunOutcome.NoE2e,
          SyncRunOutcome.Locked,
          SyncRunOutcome.WipedOrSwitched,
          is SyncRunOutcome.Rejected -> return Result.success()
        }
      }
      return Result.success()
    }
  }
}

/** L'ora del telefono e' cambiata: la sincronizzazione che aspetta conta ancora con quella di prima. */
class SyncClockReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Intent.ACTION_TIME_CHANGED) return
    val pending = goAsync()
    CoroutineScope(Dispatchers.Default).launch {
      try { FluidWeatherSyncWork.restart(context) } finally { pending.finish() }
    }
  }
}

/** Programmazione e cancellazione dei job WorkManager della sincronizzazione multi-dispositivo. */
internal object FluidWeatherSyncWork {
  const val UNIQUE_NAME: String = "fluidweather-sync"
  const val FOLLOWUP_NAME: String = "fluidweather-sync-followup"
  const val RETRY_AFTER_NAME: String = "fluidweather-sync-retry-after"
  const val PERIODIC_NAME: String = "fluidweather-sync-periodic"
  const val TAG_FOLLOWUP: String = "fluidweather-sync-tag-followup"
  const val TAG_RETRY_AFTER: String = "fluidweather-sync-tag-retry-after"
  private const val DEBOUNCE_MILLIS: Long = 2_000L
  private const val MIN_RETRY_AFTER_MILLIS: Long = 1_000L
  private const val MAX_RETRY_AFTER_MILLIS: Long = 3_600_000L

  private val constraints: Constraints = Constraints.Builder()
    .setRequiredNetworkType(NetworkType.CONNECTED)
    .build()

  /**
   * WorkManager non fa partire un lavoro prima dell'ora che si e' segnato: dopo un giro col telefono avanti di un anno il prossimo
   * sarebbe fra un anno, e chiederlo di nuovo (`KEEP`) non lo sblocca. Quello che aspetta riparte da capo.
   */
  suspend fun restart(context: Context) {
    val manager = WorkManager.getInstance(context.applicationContext)
    suspend fun waits(name: String) = manager.getWorkInfosForUniqueWorkFlow(name).first().any { it.state == WorkInfo.State.ENQUEUED }
    if (waits(PERIODIC_NAME)) schedulePeriodic(context, policy = ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE)
    if (waits(UNIQUE_NAME)) request(context, policy = ExistingWorkPolicy.REPLACE)
    if (waits(FOLLOWUP_NAME)) requestFollowup(context)
    // Quanto mancava davvero non si sa piu': l'attesa piu' lunga che un server puo' chiedere.
    if (waits(RETRY_AFTER_NAME)) scheduleRetryAfter(context, MAX_RETRY_AFTER_MILLIS)
  }

  fun request(context: Context, delayMillis: Long = DEBOUNCE_MILLIS, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
    val work = OneTimeWorkRequestBuilder<FluidWeatherSyncWorker>()
      .setConstraints(constraints)
      .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    WorkManager.getInstance(context.applicationContext)
      .enqueueUniqueWork(UNIQUE_NAME, policy, work)
  }

  /**
   * Accoda un giro di follow-up su una coda dedicata (`FOLLOWUP_NAME`):
   * - se un worker `FOLLOWUP_NAME` e' in esecuzione (`fromFollowupWorker || activeFollowupWorkers > 0`),
   *   usa `APPEND_OR_REPLACE` per non auto-cancellarsi mai;
   * - altrimenti usa `REPLACE` (non tocca mai `UNIQUE_NAME`).
   */
  fun requestFollowup(
    context: Context,
    delayMillis: Long = DEBOUNCE_MILLIS,
    fromFollowupWorker: Boolean = FluidWeatherSyncWorker.activeFollowupWorkers.get() > 0,
  ) {
    val work = OneTimeWorkRequestBuilder<FluidWeatherSyncWorker>()
      .setConstraints(constraints)
      .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .addTag(TAG_FOLLOWUP)
      .build()
    val policy = if (fromFollowupWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
    WorkManager.getInstance(context.applicationContext)
      .enqueueUniqueWork(FOLLOWUP_NAME, policy, work)
  }

  /** Programma il retry esattamente dopo `Retry-After` ricevuto dal relay (HTTP 429). */
  fun scheduleRetryAfter(
    context: Context,
    delayMillis: Long,
    fromRetryWorker: Boolean = FluidWeatherSyncWorker.activeRetryAfterWorkers.get() > 0,
  ) {
    val bounded = delayMillis.coerceIn(MIN_RETRY_AFTER_MILLIS, MAX_RETRY_AFTER_MILLIS)
    val work = OneTimeWorkRequestBuilder<FluidWeatherSyncWorker>()
      .setConstraints(constraints)
      .setInitialDelay(bounded, TimeUnit.MILLISECONDS)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .addTag(TAG_RETRY_AFTER)
      .build()
    val policy = if (fromRetryWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
    WorkManager.getInstance(context.applicationContext)
      .enqueueUniqueWork(RETRY_AFTER_NAME, policy, work)
  }

  fun cancelRetryAfter(context: Context) {
    // Non cancellare mai `RETRY_AFTER_NAME` mentre il worker stesso e' attivo (evita auto-cancellazione
    // fra un giro riuscito e il giro successivo di un backlog multi-round).
    if (FluidWeatherSyncWorker.activeRetryAfterWorkers.get() > 0) return
    WorkManager.getInstance(context.applicationContext).cancelUniqueWork(RETRY_AFTER_NAME)
  }

  fun schedulePeriodic(context: Context, hours: Long = 6L, policy: ExistingPeriodicWorkPolicy = ExistingPeriodicWorkPolicy.KEEP) {
    val work = PeriodicWorkRequestBuilder<FluidWeatherSyncWorker>(hours, TimeUnit.HOURS)
      .setConstraints(constraints)
      .build()
    WorkManager.getInstance(context.applicationContext)
      .enqueueUniquePeriodicWork(PERIODIC_NAME, policy, work)
  }

  fun cancelAll(context: Context) {
    val wm = WorkManager.getInstance(context.applicationContext)
    wm.cancelUniqueWork(UNIQUE_NAME)
    wm.cancelUniqueWork(FOLLOWUP_NAME)
    wm.cancelUniqueWork(RETRY_AFTER_NAME)
    wm.cancelUniqueWork(PERIODIC_NAME)
    wm.cancelUniqueWork(FluidSyncWork.UniqueName)
    wm.cancelUniqueWork(FluidSyncWork.PeriodicName)
  }
}
