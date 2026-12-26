package dev.pampa.fluidweather.core.sensor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.SamplingMode
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Traduce la modalita' scelta nel meccanismo giusto: WorkManager per le cadenze dai 15 minuti in
 * su, una catena di allarmi esatti per MASSIMA (che sta sotto il minimo periodico di WorkManager).
 * Se il permesso per gli allarmi esatti manca, MASSIMA degrada a 15 minuti — la diagnostica lo
 * dice invece di fingere.
 */
class SamplingScheduler(
  private val context: Context,
  private val settingsStore: SamplingSettingsStore,
) {

  suspend fun applyCurrentMode(restart: Boolean = false, resetMaxima: Boolean = false) =
    apply(settingsStore.current().mode, restart, resetMaxima)

  /**
   * [restart] = true rimette in coda il lavoro periodico da capo invece di aggiornarlo.
   *
   * `UPDATE` tiene il calendario del lavoro esistente, ed e' giusto finche' il lavoro gira. Ma un
   * lavoro rinviato all'infinito — l'app "in sospensione" su Samsung, il bucket RESTRICTED — resta
   * ENQUEUED: aggiornarlo non cambia niente, e il cane da guardia lo riarmava senza effetto
   * (2026-09-26). Ripartire da capo, ad app aperta, fa ripartire anche il periodo da adesso.
   */
  fun apply(mode: SamplingMode, restart: Boolean = false, resetMaxima: Boolean = false) {
    val workManager = WorkManager.getInstance(context)
    if (mode == SamplingMode.MASSIMA && MaximaAlarm.canSchedule(context)) {
      workManager.cancelUniqueWork(WORK_NAME)
      MaximaAlarm.scheduleNext(context, mode.cadenceMinutes, resetMaxima)
    } else {
      MaximaAlarm.cancel(context)
      val cadenceMinutes = maxOf(mode.cadenceMinutes, MIN_PERIODIC_MINUTES).toLong()
      workManager.enqueueUniquePeriodicWork(
        WORK_NAME,
        if (restart) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.UPDATE,
        PeriodicWorkRequestBuilder<PressureSamplingWorker>(cadenceMinutes, TimeUnit.MINUTES).build(),
      )
    }
  }

  /**
   * Una passata subito, una volta sola. La chiede il cane da guardia quando l'app si apre dopo un
   * silenzio: l'archivio ricomincia a riempirsi adesso, non alla prossima cadenza.
   */
  fun passNow() {
    WorkManager.getInstance(context).enqueueUniqueWork(
      PASS_NOW_WORK,
      ExistingWorkPolicy.KEEP,
      OneTimeWorkRequestBuilder<MaximaPassWorker>().build(),
    )
  }

  companion object {
    /** Il nome unico del lavoro periodico: [SamplingHealth] lo interroga per sapere se c'e' ancora. */
    internal const val WORK_NAME = "pressure-sampling"

    private const val PASS_NOW_WORK = "pressure-sampling-now"

    private const val MIN_PERIODIC_MINUTES = 15
  }
}

class PressureSamplingWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  /** Failed attempts request WorkManager backoff; cancellation remains owned by WorkManager. */
  override suspend fun doWork(): Result {
    val runtime = applicationContext.sensorRuntime()
    if (!runtime.ensureStorageRecovered()) return Result.retry()
    runtime.samplingHealth.check()
    return runPass { runtime.samplingEngine.runScheduledPass() }
  }
}

/**
 * Il lavoro di una passata di MASSIMA, fuori dal receiver che l'ha svegliata.
 *
 * Una passata dura fino a cinquanta secondi — dieci di GPS, trenta di raffica, dieci di grazia —
 * e dopo di essa parte il ciclo in background con le sue chiamate di rete. Farla dentro
 * `goAsync()` di un BroadcastReceiver vuol dire sforare il budget del receiver e vedersi
 * troncare la raffica a meta': i punti che sopravvivono hanno meno di quattro campioni, quindi
 * saltano il controllo del MAD e finiscono nel filtro come se fossero buoni. Un Worker ha il suo
 * wakelock e il suo tempo, e la catena di allarmi resta compito del receiver.
 */
class MaximaPassWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result {
    val runtime = applicationContext.sensorRuntime()
    if (!runtime.ensureStorageRecovered()) return Result.retry()
    // Stesso ragionamento di PressureSamplingWorker: qui il lavoro e' uno solo e non periodico,
    // ma la catena di allarmi la riaggancia il receiver, quindi un'eccezione che sale non
    // riporterebbe niente a nessuno.
    return runPass { runtime.samplingEngine.runScheduledPass() }
  }
}

/**
 * Una passata come la vuole WorkManager: ogni errore diventa `retry()`, **tranne la cancellazione**.
 *
 * `runCatching` prende anche la `CancellationException` con cui WorkManager ferma un lavoro (tempo
 * scaduto, vincoli, quota del bucket), e rispondergli "riprova" dentro una coroutine gia'
 * cancellata e' rispondere a nessuno: la cancellazione deve salire.
 */
internal suspend fun runPass(pass: suspend () -> Unit): ListenableWorker.Result = try {
  pass()
  ListenableWorker.Result.success()
} catch (cancelled: CancellationException) {
  throw cancelled
} catch (_: Throwable) {
  ListenableWorker.Result.retry()
}

/** La catena di allarmi esatti che regge MASSIMA: ogni scatto campiona e riprogramma il prossimo. */
object MaximaAlarm {

  fun canSchedule(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    return alarmManager.canScheduleExactAlarms()
  }

  private const val PREFS = "maxima_alarm"
  private const val DEADLINE = "elapsed"
  private const val BOOT = "boot"

  @Synchronized
  fun scheduleNext(context: Context, minutes: Int, reset: Boolean = false) {
    if (!canSchedule(context)) return
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val boot = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    val now = SystemClock.elapsedRealtime()
    val period = minutes * 60_000L
    val saved = prefs.getLong(DEADLINE, 0L)
    // Riarmiamo anche a parita' di scadenza: dopo un aggiornamento la sveglia puo' non esserci piu'. Se e' gia' passata, la
    // passata e' in ritardo e parte subito.
    val reuse = !reset && prefs.getInt(BOOT, -1) == boot && saved > 0L && saved <= now + period
    val trigger = if (reuse) saved else now + period
    alarmManager.setExactAndAllowWhileIdle(
      // Dal tempo passato, non dall'ora: rimessa indietro l'ora, la passata dopo sarebbe «fra un anno».
      AlarmManager.ELAPSED_REALTIME_WAKEUP,
      trigger,
      pendingIntent(context),
    )
    if (!reuse) prefs.edit().putLong(DEADLINE, trigger).putInt(BOOT, boot).apply()
  }

  @Synchronized
  fun cancel(context: Context) {
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    if (prefs.contains(DEADLINE)) prefs.edit().clear().apply()
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    alarmManager.cancel(pendingIntent(context))
  }

  private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
    context,
    0,
    Intent(context, MaximaAlarmReceiver::class.java),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
  )
}

class MaximaAlarmReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    // Il receiver fa due cose e nessuna delle due e' lunga: mette in coda la passata, e riaggancia
    // la catena. Il campionamento vero e proprio vive nel Worker, dove c'e' tempo per farlo intero.
    WorkManager.getInstance(context).enqueueUniqueWork(
      MAXIMA_PASS_WORK,
      ExistingWorkPolicy.KEEP,
      OneTimeWorkRequestBuilder<MaximaPassWorker>().build(),
    )
    val pending = goAsync()
    val runtime = context.sensorRuntime()
    CoroutineScope(Dispatchers.Default).launch {
      try {
        if (!runtime.ensureStorageRecovered()) return@launch
        // Riapplicare la modalita' corrente e' anche il riaggancio della catena: se nel frattempo
        // l'utente ha cambiato modalita', qui la catena muore e subentra il lavoro periodico.
        // Un'eccezione qui spezzerebbe la catena per sempre, senza dirlo a nessuno.
        try {
          runtime.samplingScheduler.applyCurrentMode(resetMaxima = true)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          android.util.Log.e("SamplingScheduler", "Could not rearm sampling; health check recovery required", failure)
        }
      } finally {
        pending.finish()
      }
    }
  }

  private companion object {
    const val MAXIMA_PASS_WORK = "pressure-sampling-massima"
  }
}

/**
 * WorkManager sopravvive al riavvio da solo; la catena di allarmi esatti no (ne' a un aggiornamento dell'app). E all'ora
 * cambiata non sopravvive nemmeno lui: conta la prossima passata da quella di prima, e dopo un giro col telefono avanti di un
 * anno la aspetterebbe un anno. Si riparte da capo.
 */
class BootReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    if (!isRearmAction(intent.action)) return
    val pending = goAsync()
    val runtime = context.sensorRuntime()
    CoroutineScope(Dispatchers.Default).launch {
      try {
        if (!runtime.ensureStorageRecovered()) return@launch
        try {
          // Anche sui telefoni che non espongono BOOT_COUNT il tempo trascorso riparte da zero.
          runtime.samplingScheduler.applyCurrentMode(
            restart = intent.action == Intent.ACTION_TIME_CHANGED,
            resetMaxima = intent.action == Intent.ACTION_BOOT_COMPLETED,
          )
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (failure: Exception) {
          android.util.Log.e("SamplingScheduler", "Could not rearm sampling; health check recovery required", failure)
        }
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    private const val ACTION_EXACT_ALARM_CHANGED = "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

    fun isRearmAction(action: String?): Boolean = action == Intent.ACTION_BOOT_COMPLETED ||
      action == Intent.ACTION_MY_PACKAGE_REPLACED ||
      action == Intent.ACTION_TIME_CHANGED ||
      action == ACTION_EXACT_ALARM_CHANGED
  }
}
