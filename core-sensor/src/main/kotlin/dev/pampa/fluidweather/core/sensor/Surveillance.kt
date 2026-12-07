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
import dev.antigravity.fluidengine.foundation.live.FluidLiveTime
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.pampa.fluidweather.core.model.PressureTrend
import dev.pampa.fluidweather.core.model.SampleSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.strings.R

internal const val SURVEILLANCE_LIVE_ID: String = "surveillance"
internal const val SURVEILLANCE_LIVE_KIND: String = "barometer-surveillance"
internal const val SURVEILLANCE_OPEN_URI: String = "fluidweather://open/nowcast"

/**
 * Modello puro della notifica di sorveglianza barometrica.
 *
 * Parte automaticamente dal background al calo di pressione (`FluidLiveOrigin.Others`,
 * `promotable = false`): rispetta la regola Android 16 di non promuovere mai attivita' non avviate
 * direttamente dall'utente, pur condividendo icona, cronometro e azione di chiusura dell'engine.
 */
internal fun buildSurveillanceLiveUpdate(
  startedAtElapsedMillis: Long,
  title: String,
  text: String,
  stopLabel: String,
  onStop: () -> Unit,
): FluidLiveUpdate = FluidLiveUpdate(
  id = SURVEILLANCE_LIVE_ID,
  kind = FluidLiveKind.custom(SURVEILLANCE_LIVE_KIND, promotable = false),
  title = title,
  text = text,
  time = FluidLiveTime.since(startedAtElapsedMillis),
  actions = listOf(
    FluidLiveAction(
      label = stopLabel,
      onClick = onStop,
      key = "stop",
    ),
  ),
  open = SURVEILLANCE_OPEN_URI,
  origin = FluidLiveOrigin.Others,
)

/**
 * Pausa esplicita della sorveglianza chiesta dall'utente dalla notifica: evita che la passata
 * periodica successiva la riaccenda subito mentre la pressione continua a scendere.
 */
internal object SurveillanceSnooze {
  private const val PREFS_NAME = "surveillance_snooze"
  private const val KEY_UNTIL = "snoozed_until_millis"
  const val DEFAULT_DURATION_MILLIS: Long = 2 * 60 * 60_000L

  fun snooze(context: Context, nowMillis: Long = System.currentTimeMillis(), durationMillis: Long = DEFAULT_DURATION_MILLIS) {
    runCatching {
      context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putLong(KEY_UNTIL, nowMillis + durationMillis)
        .apply()
    }
  }

  fun isSnoozed(context: Context, nowMillis: Long = System.currentTimeMillis()): Boolean {
    val until = runCatching {
      context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getLong(KEY_UNTIL, 0L)
    }.getOrDefault(0L)
    return isSnoozedUntil(until, nowMillis)
  }

  internal fun isSnoozedUntil(untilMillis: Long, nowMillis: Long): Boolean = untilMillis > nowMillis
}

/**
 * Accende e spegne la marcia di sorveglianza. Su Android 12+ un avvio dal background puo' essere
 * rifiutato dal sistema: in quel caso si rinuncia in silenzio — il giro periodico continua, e
 * l'esenzione batteria (chiesta in diagnostica) toglie il limite.
 */
class SurveillanceController(private val context: Context) {

  fun start() {
    if (SurveillanceSnooze.isSnoozed(context)) return
    runCatching {
      ContextCompat.startForegroundService(context, Intent(context, SurveillanceService::class.java))
    }
  }

  fun stop() {
    context.stopService(Intent(context, SurveillanceService::class.java))
  }
}

/**
 * La seconda marcia: una lettura al minuto finche' la pressione si muove. Foreground service con
 * tipo specialUse (Android 14+), notifica a bassa importanza tramite `engine-notify` (`fluid.live`,
 * non promossa a Live Update perche' avviata automaticamente).
 */
class SurveillanceService : Service() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val loop = SurveillanceLoop(scope)
  private var latestStartId = 0
  private var startedAtElapsedMillis = 0L

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (startedAtElapsedMillis == 0L) {
      startedAtElapsedMillis = SystemClock.elapsedRealtime()
    }
    startInForeground()
    latestStartId = startId
    loop.start(onFinished = {
      FluidNotify.get(this).liveUpdates.remove(SURVEILLANCE_LIVE_ID)
      ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
      stopSelfResult(latestStartId)
    }) { withContext(Dispatchers.Default) { watch() } }
    return START_STICKY
  }

  override fun onDestroy() {
    FluidNotify.get(this).liveUpdates.remove(SURVEILLANCE_LIVE_ID)
    scope.cancel()
    super.onDestroy()
  }

  private suspend fun watch() {
    val engine = sensorRuntime().samplingEngine
    val startedAt = System.currentTimeMillis()
    var quietMinutes = 0
    while (scope.isActive) {
      // Missing hardware and an empty attempt both end this session without a minute retry loop.
      if (engine.collect(source = SampleSource.SURVEILLANCE, durationSeconds = 0) == 0) return
      engine.notifyPassCompleted(SampleSource.SURVEILLANCE)
      val calm = !PressureTrend.callsForSurveillance(engine.currentTrend())
      quietMinutes = if (calm) quietMinutes + 1 else 0
      val expired = System.currentTimeMillis() - startedAt > MAX_RUNTIME_MILLIS
      if (quietMinutes >= QUIET_MINUTES_TO_STOP || expired) {
        return
      }
      delay(SAMPLE_INTERVAL_MILLIS)
    }
  }

  private fun startInForeground() {
    val notification = FluidNotify.get(this).liveUpdates.foreground(
      buildSurveillanceLiveUpdate(
        startedAtElapsedMillis = startedAtElapsedMillis,
        title = getString(R.string.surv_title),
        text = getString(R.string.surv_text),
        stopLabel = getString(R.string.surv_stop_now),
        onStop = {
          SurveillanceSnooze.snooze(this)
          stopSelf()
        },
      ),
      NOTIFICATION_ID,
    )
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
    } else {
      0
    }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
  }

  private companion object {
    const val NOTIFICATION_ID = 41
    const val SAMPLE_INTERVAL_MILLIS = 60_000L

    /** Tanti minuti consecutivi di quiete, e la marcia si spegne da sola. */
    const val QUIET_MINUTES_TO_STOP = 15

    /** Comunque mai piu' di due ore di fila: al giro periodico successivo puo' riaccendersi. */
    const val MAX_RUNTIME_MILLIS = 2 * 60 * 60_000L
  }
}
