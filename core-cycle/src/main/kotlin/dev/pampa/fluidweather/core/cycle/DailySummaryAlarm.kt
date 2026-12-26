package dev.pampa.fluidweather.core.cycle

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dev.pampa.fluidweather.core.data.SummaryChoice
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.strings.labelRes
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Quello che i receiver e i worker, istanziati dal sistema, devono poter raggiungere: il ciclo e la
 * riprogrammazione del riepilogo. L'Application lo implementa, come [dev.pampa.fluidweather.core.sensor.SensorRuntime].
 */
interface CycleRuntime {
  val backgroundCycle: BackgroundCycle

  /** Rilegge l'impostazione e programma (o cancella) il prossimo riepilogo. */
  suspend fun rescheduleDailySummary(recoverToday: Boolean = true)

  /** Risolve eventuali WAL di ripristino provvisorio o wipe interrotti prima di leggere gli store. */
  suspend fun ensureStorageRecovered(): Boolean = true
}

fun Context.cycleRuntime(): CycleRuntime = applicationContext as CycleRuntime

/**
 * Il riepilogo giornaliero all'ora scelta: un allarme INESATTO che puo' partire anche in Doze
 * (`setAndAllowWhileIdle`), riprogrammato a ogni scatto e a ogni riavvio. Non serve
 * l'esattezza al secondo di MASSIMA: "verso le 7:30" e' la promessa.
 */
object DailySummaryAlarm {

  const val EXTRA_SCHEDULED_AT_MILLIS = "dev.pampa.fluidweather.EXTRA_SCHEDULED_AT_MILLIS"

  internal const val EXTRA_ZONE = "dev.pampa.fluidweather.EXTRA_SUMMARY_ZONE"

  fun schedule(context: Context, hour: Int, minute: Int, zone: ZoneId = ZoneId.systemDefault(), nowMillis: Long = System.currentTimeMillis()) {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val trigger = nextTriggerMillis(nowMillis, hour, minute, zone)
    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, pendingIntent(context, trigger, zone.id))
  }

  fun cancel(context: Context) {
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    alarmManager.cancel(pendingIntent(context, scheduledAtMillis = null))
  }

  /** La prossima occorrenza di hh:mm nel fuso: oggi se deve ancora venire, altrimenti domani. */
  fun nextTriggerMillis(nowMillis: Long, hour: Int, minute: Int, zone: ZoneId): Long {
    val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
    var candidate = now.toLocalDate().atTime(time).atZone(zone)
    if (!candidate.isAfter(now)) candidate = now.toLocalDate().plusDays(1).atTime(time).atZone(zone)
    return candidate.toInstant().toEpochMilli()
  }

  /** Lo scatto di oggi e' recuperabile solo se allora era gia' in programma. */
  fun dueToday(choice: SummaryChoice, sentDay: Long?, nowMillis: Long, zone: ZoneId): Long? {
    val settings = choice.settings
    val day = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    if (!settings.dailySummary || day.toEpochDay() == sentDay) return null
    val trigger = day.atTime(settings.summaryHour.coerceIn(0, 23), settings.summaryMinute.coerceIn(0, 59))
      .atZone(zone).toInstant().toEpochMilli()
    val since = choice.sinceMillis
    if (since != null && since in (trigger + 1)..nowMillis) return null
    return trigger.takeUnless { DailySummaryWorker.isStaleRun(it, nowMillis, zone) }
  }

  /** Un solo risveglio a fine fascia, se allora il riepilogo servira' ancora. */
  fun retryDelay(choice: SummaryChoice, due: Long, now: Long, zone: ZoneId): Long? {
    if (!choice.settings.isQuietHour(Instant.ofEpochMilli(now).atZone(zone).hour)) return 0L
    val end = nextTriggerMillis(now, choice.settings.quietEndHour, 0, zone)
    return (end - now).takeIf { dueToday(choice, null, end, zone) == due }
  }

  private fun pendingIntent(context: Context, scheduledAtMillis: Long?, zoneId: String? = null): PendingIntent {
    val intent = Intent(context, DailySummaryReceiver::class.java).apply {
      if (scheduledAtMillis != null && scheduledAtMillis > 0L) {
        putExtra(EXTRA_SCHEDULED_AT_MILLIS, scheduledAtMillis)
        putExtra(EXTRA_ZONE, zoneId)
      }
    }
    return PendingIntent.getBroadcast(
      context,
      1,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }
}

/**
 * Worker durevole ed expedited per il riepilogo giornaliero e il riarmo post-boot/cambio ora:
 * - sposta recovery, rete, mutex e riarmo fuori dal timeout di 10 s di `BroadcastReceiver.goAsync()`;
 * - usa `setExpedited(RUN_AS_NON_EXPEDITED_WORK_REQUEST)` + [getForegroundInfo] (API 26–30) cosi'
 *   il riepilogo mattutino non resta bloccato ore in Doze;
 * - cattura anche eccezioni di `ensureStorageRecovered()` e ritenta con backoff limitato;
 * - se a quell'ora mancano i dati (niente rete e niente previsione per oggi) riprova per un paio d'ore, invece di saltare
 *   il giorno;
 * - se uno scatto ritarda oltre [MAX_SUMMARY_DELAY_MILLIS] o scavalca la mezzanotte, salta l'invio
 *   fuori tempo (cosi' non brucia `summaryEpochDay` del giorno nuovo) ma riarma sempre il prossimo allarme;
 * - garantisce sempre `rescheduleDailySummary()` nel blocco `finally` sotto `NonCancellable`.
 */
class DailySummaryWorker(
  context: Context,
  params: WorkerParameters,
) : CoroutineWorker(context, params) {

  override suspend fun getForegroundInfo(): ForegroundInfo {
    NotificationChannels.ensure(applicationContext)
    val notification = NotificationCompat.Builder(applicationContext, NotificationChannelKind.DAILY_SUMMARY.id)
      .setSmallIcon(R.drawable.ic_notification)
      .setContentTitle(applicationContext.getString(NotificationChannelKind.DAILY_SUMMARY.labelRes()))
      .setOngoing(true)
      .setSilent(true)
      .build()
    return ForegroundInfo(AlertPolicy.SUMMARY_ID + 1, notification)
  }

  override suspend fun doWork(): Result {
    val mode = inputData.getString(KEY_MODE) ?: MODE_RUN
    val scheduledAtMillis = inputData.getLong(KEY_SCHEDULED_AT_MILLIS, 0L)
    val runtime = applicationContext as? CycleRuntime ?: return Result.failure()
    val slot = SummarySlot(scheduledAtMillis, inputData.getString(KEY_ZONE))
    var summaryMissing = false
    return execute(
      mode = mode,
      scheduledAtMillis = scheduledAtMillis,
      nowMillis = System.currentTimeMillis(),
      zone = ZoneId.systemDefault(),
      runAttemptCount = runAttemptCount,
      ensureRecovered = { runtime.ensureStorageRecovered() },
      runSummary = {
        val retry = runAttemptCount > 0 || inputData.getBoolean(KEY_DEFERRED, false)
        summaryMissing = runtime.backgroundCycle.runScheduledSummary(slot, retry) { delay ->
          DailySummaryWork.enqueueRun(applicationContext, scheduledAtMillis, slot.zoneId, delay).await()
        }
      },
      summaryMissing = { summaryMissing },
      reschedule = { runtime.rescheduleDailySummary(recoverToday = mode == MODE_RESCHEDULE) },
      rescheduleStorageFree = {
        // Ondata 0 P2-1: se tutti i retry di recovery storage falliscono, riarma comunque l'allarme
        // di domani senza toccare DataStore/Room usando l'orario gia' portato dallo scatto (o 7:30).
        val fallbackZone = ZoneId.systemDefault()
        val (hour, minute) = if (scheduledAtMillis > 0L) {
          val zoned = Instant.ofEpochMilli(scheduledAtMillis).atZone(fallbackZone)
          zoned.hour to zoned.minute
        } else {
          7 to 30
        }
        runCatching { DailySummaryAlarm.schedule(applicationContext, hour, minute, fallbackZone) }
      },
    )
  }

  internal companion object {
    const val KEY_MODE = "mode"
    const val KEY_ZONE = "zone"
    const val KEY_DEFERRED = "deferred"
    const val KEY_SCHEDULED_AT_MILLIS = "scheduled_at_millis"
    const val MODE_RUN = "run"
    const val MODE_RESCHEDULE = "reschedule"

    /** Oltre 4 ore dallo scatto (o se ha scavalcato la mezzanotte) il riepilogo e' stantio: si salta ma si riarma. */
    const val MAX_SUMMARY_DELAY_MILLIS: Long = 4 * 3_600_000L
    const val MAX_RETRY_ATTEMPTS: Int = 8

    internal fun isStaleRun(scheduledAtMillis: Long, nowMillis: Long, zone: ZoneId): Boolean {
      if (scheduledAtMillis <= 0L) return false
      if (nowMillis - scheduledAtMillis !in 0..MAX_SUMMARY_DELAY_MILLIS) return true
      val scheduledDay = Instant.ofEpochMilli(scheduledAtMillis).atZone(zone).toLocalDate()
      val currentDay = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
      return currentDay.isAfter(scheduledDay)
    }

    internal suspend fun execute(
      mode: String,
      scheduledAtMillis: Long = 0L,
      nowMillis: Long = System.currentTimeMillis(),
      zone: ZoneId = ZoneId.systemDefault(),
      runAttemptCount: Int = 0,
      ensureRecovered: suspend () -> Boolean,
      runSummary: suspend () -> Unit,
      reschedule: suspend () -> Unit,
      rescheduleStorageFree: () -> Unit = {},
      /** Dopo [runSummary]: i dati non c'erano, e conviene ritentare. */
      summaryMissing: () -> Boolean = { false },
    ): Result {
      val recovered = try {
        ensureRecovered()
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        false
      }
      if (!recovered) {
        if (runAttemptCount < MAX_RETRY_ATTEMPTS) return Result.retry()
        // Retry esauriti: riarma l'allarme senza toccare lo storage cosi' la catena non muore.
        rescheduleStorageFree()
        return Result.failure()
      }
      if (mode == MODE_RESCHEDULE) {
        return try {
          reschedule()
          Result.success()
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }
      }
      var rescheduleFailed = false
      val stale = isStaleRun(scheduledAtMillis, nowMillis, zone)
      try {
        if (!stale) {
          try {
            runSummary()
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            // Un errore del giro riepilogo non deve mai impedire il riarmo dell'allarme di domani.
          }
        }
      } finally {
        withContext(NonCancellable) {
          try {
            reschedule()
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            rescheduleFailed = true
          }
        }
      }
      return when {
        (rescheduleFailed || (!stale && summaryMissing())) && runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
        rescheduleFailed -> Result.failure()
        else -> Result.success()
      }
    }
  }
}

/** Il fuso distingue anche due orari che oggi hanno lo stesso scarto da UTC. */
internal data class SummarySlot(val atMillis: Long, val zoneId: String?) {
  fun matches(choice: SummaryChoice, sentDay: Long?, now: Long, zone: ZoneId): Boolean =
    (zoneId == null || zoneId == zone.id) && DailySummaryAlarm.dueToday(choice, sentDay, now, zone) == atMillis
}

object DailySummaryWork {
  const val UNIQUE_RUN_NAME = "fluidweather-daily-summary-run"
  const val UNIQUE_RESCHEDULE_NAME = "fluidweather-daily-summary-reschedule"

  fun enqueueRun(
    context: Context,
    scheduledAtMillis: Long,
    zoneId: String?,
    delayMillis: Long = 0L,
    resumed: Boolean = false,
  ): Operation {
    val queue = if (delayMillis > 0L) "quiet" else if (resumed) "resumed" else "alarm"
    val input = Data.Builder()
      .putString(DailySummaryWorker.KEY_MODE, DailySummaryWorker.MODE_RUN)
      .putString(DailySummaryWorker.KEY_ZONE, zoneId)
      .putBoolean(DailySummaryWorker.KEY_DEFERRED, resumed || delayMillis > 0L)
      .apply { if (scheduledAtMillis > 0L) putLong(DailySummaryWorker.KEY_SCHEDULED_AT_MILLIS, scheduledAtMillis) }
      .build()
    val request = OneTimeWorkRequestBuilder<DailySummaryWorker>()
      .setInputData(input)
      .apply {
        if (delayMillis > 0L) setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        else setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      }
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    return WorkManager.getInstance(context.applicationContext)
      // Lo scatto e il recupero possono arrivare insieme. Un orario nuovo ha una coda sua.
      .enqueueUniqueWork("$UNIQUE_RUN_NAME:$scheduledAtMillis:$zoneId:$queue", ExistingWorkPolicy.KEEP, request)
  }

  fun enqueueReschedule(context: Context): Operation {
    val request = OneTimeWorkRequestBuilder<DailySummaryWorker>()
      .setInputData(Data.Builder().putString(DailySummaryWorker.KEY_MODE, DailySummaryWorker.MODE_RESCHEDULE).build())
      .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
      .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
      .build()
    return WorkManager.getInstance(context.applicationContext)
      .enqueueUniqueWork(UNIQUE_RESCHEDULE_NAME, ExistingWorkPolicy.REPLACE, request)
  }
}

/**
 * Un giro vero appena l'app e' aggiornata e c'e' rete. Quello che ha salvato la versione di prima puo' non bastare a questa: la
 * 2.1.3 teneva le ore da adesso in poi, la massima e la minima vogliono la giornata intera, e il widget resterebbe a «—» finche'
 * l'istantanea non invecchia.
 */
class AppUpdatedWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

  override suspend fun doWork(): Result {
    val runtime = applicationContext as? CycleRuntime ?: return Result.failure()
    val started = System.currentTimeMillis()
    val done = try {
      // Se il posto c'e', si riprova anche quando i servizi tacciono e non c'era una vecchia istantanea.
      runtime.ensureStorageRecovered() && runtime.backgroundCycle.run(CycleTrigger.MANUAL).let { outcome ->
        outcome.snapshot?.let { it.fetchedAtMillis >= started } ?: !outcome.hasPlace
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      false
    }
    return when {
      done -> Result.success()
      runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
      // Ci pensa il giro di sempre, un po' dopo.
      else -> Result.failure()
    }
  }

  companion object {
    const val UNIQUE_NAME = "fluidweather-app-updated"
    private const val MAX_RETRY_ATTEMPTS = 3

    fun enqueue(context: Context): Operation {
      val request = OneTimeWorkRequestBuilder<AppUpdatedWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
      return WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.REPLACE, request)
    }
  }
}

class DailySummaryReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    // Mantiene vivo il broadcast (e il wakelock dell'allarme) fino al commit su disco dell'enqueue
    // WorkManager, cosi' Doze o la chiusura del processo non perdono mai la catena degli allarmi.
    val pending = goAsync()
    val scheduledAt = intent.getLongExtra(DailySummaryAlarm.EXTRA_SCHEDULED_AT_MILLIS, 0L)
    try {
      val op = if (scheduledAt > 0L) {
        DailySummaryWork.enqueueRun(context, scheduledAt, intent.getStringExtra(DailySummaryAlarm.EXTRA_ZONE))
      } else {
        DailySummaryWork.enqueueReschedule(context)
      }
      op.result.addListener({ pending?.finish() }, Executor { it.run() })
    } catch (t: Throwable) {
      pending?.finish()
      throw t
    }
  }
}

/** Gli allarmi muoiono col riavvio e si spostano con cambio d'ora o fuso; si ricontrollano anche dopo un aggiornamento app, che chiede pure il meteo. */
class CycleBootReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    if (!isRescheduleAction(intent.action)) return
    if (intent.action == NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED &&
      intent.getStringExtra(NotificationManager.EXTRA_NOTIFICATION_CHANNEL_ID) != NotificationChannelKind.DAILY_SUMMARY.id) return
    if (intent.getBooleanExtra(NotificationManager.EXTRA_BLOCKED_STATE, false)) return
    val pending = goAsync()
    try {
      if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) AppUpdatedWorker.enqueue(context)
      val op = DailySummaryWork.enqueueReschedule(context)
      op.result.addListener({ pending?.finish() }, Executor { it.run() })
    } catch (t: Throwable) {
      pending?.finish()
      throw t
    }
  }

  companion object {
    fun isRescheduleAction(action: String?): Boolean = action == Intent.ACTION_BOOT_COMPLETED ||
      action == NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED ||
      action == NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED ||
      action == Intent.ACTION_TIME_CHANGED ||
      action == Intent.ACTION_TIMEZONE_CHANGED ||
      action == Intent.ACTION_MY_PACKAGE_REPLACED
  }
}
