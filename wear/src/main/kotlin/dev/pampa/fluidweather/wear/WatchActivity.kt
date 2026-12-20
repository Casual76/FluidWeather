package dev.pampa.fluidweather.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.wear.ambient.rememberFluidAmbientState
import dev.pampa.fluidweather.wear.contract.WatchNowcast
import dev.pampa.fluidweather.wear.contract.WatchWeather
import kotlinx.coroutines.*

class WatchActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val app = application as WatchApplication
    lifecycleScope.launch {
      val store = withContext(Dispatchers.IO) { app.store }
      launch(Dispatchers.IO) { store.pull() }
      val refresh = app.refresh
      refresh.resume()
      setContent {
        val ambient = rememberFluidAmbientState(this@WatchActivity)
        val context = LocalContext.current
        val page = if (ambient.isAmbient) {
          // Un solo campione per tick di Wear. Niente timer, animazioni o raccolta dei flussi.
          remember(ambient.updateTick) { weatherPage(context, store.weather.value, System.currentTimeMillis()) }
        } else {
          val data by store.weather.collectAsStateWithLifecycle()
          val result by refresh.state.collectAsStateWithLifecycle()
          val now = rememberWatchTime(data)
          remember(context, data, now, result) { weatherPage(context, data, now, result) }
        }
        WatchScreen(page, ambient) { InteractivePage(page, refresh::request) }
      }
    }
  }
}

@Composable
private fun rememberWatchTime(data: WatchWeather?): Long {
  val owner = LocalLifecycleOwner.current
  val now by produceState(System.currentTimeMillis(), data, owner) {
    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (isActive) {
        val at = System.currentTimeMillis()
        value = at
        delay(nextChange(data, at) - at)
      }
    }
  }
  return now
}

/** Oltre al minuto, rispetta anche i confini esatti dell'osservazione, delle finestre e del CAP. */
internal fun nextChange(data: WatchWeather?, at: Long): Long {
  var next = at + (60_000 - at % 60_000)
  fun consider(value: Long?) { if (value != null && value > at && value < next) next = value }
  consider(data?.staleAfterMillis)
  data?.location?.run {
    consider(current?.staleAfterMillis)
    consider(alertsCheckedAtMillis)
    consider(alertsValidUntilMillis)
    alerts.forEach {
      consider(it.onsetMillis)
      consider(it.expiresMillis)
    }
    hours.forEach { consider(it.timestampMillis + HourGraceMillis + 1) }
    nowcast?.let {
      consider(it.atMillis)
      consider(it.atMillis + WatchNowcast.VALID_MILLIS)
      consider(it.arrivalAtMillis)
      consider(it.endAtMillis)
    }
  }
  return next
}
