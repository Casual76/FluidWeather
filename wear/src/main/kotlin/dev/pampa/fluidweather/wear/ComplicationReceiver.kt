package dev.pampa.fluidweather.wear

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ComplicationReceiver internal constructor(
  private val request: (Context) -> Job = ::redraw,
  private val waitMillis: Long = 8_000,
) : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    CoroutineScope(Dispatchers.Default).launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        val update = request(context.applicationContext)
        if (withTimeoutOrNull(waitMillis) { update.join() } == null) update.cancel()
      } finally {
        pending.finish()
      }
    }
  }
}

private fun redraw(context: Context) = CoroutineScope(Dispatchers.IO).launch {
  val store = (context as WatchApplication).store
  if (Build.VERSION.SDK_INT < 36) store.redraw() else redrawAndWait(context, store)
}

internal suspend fun redrawAndWait(
  context: Context,
  store: WeatherStore,
  update: suspend (Context, WeatherStore) -> Unit = ::updateWearSlots,
) {
  store.schedule()
  try {
    update(context, store)
  } catch (failure: Throwable) {
    currentCoroutineContext().ensureActive()
    Log.w("FluidWeather", "Aggiornamento diretto delle complicazioni non riuscito", failure)
    // AndroidX chiede lo stesso aggiornamento senza dire quando finisce. Meglio di un quadrante fermo.
    refreshComplications(context)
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
