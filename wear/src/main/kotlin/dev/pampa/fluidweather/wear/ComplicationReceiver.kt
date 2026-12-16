package dev.pampa.fluidweather.wear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ComplicationReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
      try {
        (context.applicationContext as WatchApplication).store.redraw()
      } finally {
        pending.finish()
      }
    }
  }
}

internal fun Context.scheduleComplications(next: Long?) {
  val alarms = getSystemService(AlarmManager::class.java) ?: return
  val intent = Intent(this, ComplicationReceiver::class.java)
  val flags = PendingIntent.FLAG_IMMUTABLE or (if (next == null) PendingIntent.FLAG_NO_CREATE else 0)
  val operation = PendingIntent.getBroadcast(this, 0, intent, flags) ?: return
  // La stessa identità sostituisce sempre la scadenza precedente, anche a processo freddo.
  when {
    next == null -> alarms.cancel(operation)
    // Un allarme approssimato può slittare di un'ora. «Nessuna» allerta non può restare scritto così a lungo.
    alarms.canScheduleExactAlarms() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
    else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
  }
}
