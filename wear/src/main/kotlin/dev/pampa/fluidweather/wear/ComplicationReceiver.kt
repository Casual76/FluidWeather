package dev.pampa.fluidweather.wear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ComplicationReceiver internal constructor(
  private val request: (Context, Int) -> Job = ::redraw,
  private val waitMillis: Long = 8_000,
) : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        val update = request(context.applicationContext, intent.getIntExtra(Attempt, 0))
        // Oltre il limite Android chiude il processo. Una risposta tardiva resta buona e la riprova è già armata.
        withTimeoutOrNull(waitMillis) { update.join() }
      } finally {
        pending.finish()
      }
    }
  }
}

private fun redraw(context: Context, attempt: Int) = CoroutineScope(Dispatchers.IO).launch {
  val store = (context as WatchApplication).store
  var job = store.redraw(attempt)
  // Un dato appena arrivato può sostituire il ridisegno. Il processo resta vivo per quello nuovo.
  while (job != null) {
    job.join()
    job = store.running.takeIf { it !== job }
  }
}

private const val Attempt = "attempt"
private const val MaxWaitMillis = 15 * 60_000L

/** La prossima scadenza visibile sul quadrante, o nessuna. */
internal fun Context.scheduleComplications(next: Long?) = setAlarm(0, AlarmManager.RTC_WAKEUP, next)

/**
 * Riprova dopo 1, 2, 4 e 8 minuti, poi ogni quarto d'ora: a telefono lontano nessun altro toglierebbe dal
 * quadrante una voce scaduta. [failed] conta i tentativi andati a vuoto ed è null quando non serve più.
 */
internal fun Context.scheduleRetry(failed: Int?) {
  val wait = failed?.let { minOf(60_000L shl minOf(it, 4), MaxWaitMillis) }
  setAlarm(1, AlarmManager.ELAPSED_REALTIME_WAKEUP, wait?.let { SystemClock.elapsedRealtime() + it }, (failed ?: 0) + 1)
}

private fun Context.setAlarm(id: Int, type: Int, time: Long?, attempt: Int = 0) {
  val alarms = getSystemService(AlarmManager::class.java) ?: return
  val intent = Intent(this, ComplicationReceiver::class.java).putExtra(Attempt, attempt)
  val flags = PendingIntent.FLAG_IMMUTABLE or
    (if (time == null) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT)
  val operation = PendingIntent.getBroadcast(this, id, intent, flags) ?: return
  // La stessa identità sostituisce sempre l'allarme precedente, anche a processo freddo.
  when {
    time == null -> alarms.cancel(operation)
    // Un allarme approssimato può slittare di un'ora. «Nessuna» allerta non può restare scritto così a lungo.
    alarms.canScheduleExactAlarms() -> alarms.setExactAndAllowWhileIdle(type, time, operation)
    else -> alarms.setAndAllowWhileIdle(type, time, operation)
  }
}
