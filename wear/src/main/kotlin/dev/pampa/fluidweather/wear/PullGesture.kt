package dev.pampa.fluidweather.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/** Il dito fornisce solo la corsa che la lista non ha consumato. Tre scatti per una ghiera. */
internal class PullGesture(private val threshold: Float, private val lowRes: Boolean) {
  private var startedAtTop: Boolean? = null
  private var distance by mutableFloatStateOf(0f)
  val progress get() = (distance / threshold).coerceIn(0f, 1f)

  fun drag(delta: Float): Float {
    if (!delta.isFinite()) return 0f
    val old = distance
    distance = (distance + delta).coerceIn(0f, threshold)
    return distance - old
  }

  fun rotate(delta: Float, atTop: Boolean): Boolean {
    // Una rotazione cominciata nel mezzo della lista resta di scorrimento fino alla pausa.
    if (startedAtTop == null) startedAtTop = atTop
    if (startedAtTop != true || !atTop || !delta.isFinite() || delta >= 0f) {
      startedAtTop = false
      distance = 0f
      return false
    }
    drag(if (lowRes) threshold / 3 else -delta)
    return true
  }

  fun cancel() {
    distance = 0f
    startedAtTop = null
  }

  fun release(): Boolean {
    val armed = distance >= threshold
    cancel()
    return armed
  }
}
