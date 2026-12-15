package dev.pampa.fluidweather.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

/** Il dito fornisce solo la corsa che la lista non ha consumato. Tre scatti per una ghiera. */
internal class PullGesture(private val threshold: Float, private val lowRes: Boolean) {
  private var distance by mutableFloatStateOf(0f)
  val progress get() = (distance / threshold).coerceIn(0f, 1f)

  fun drag(delta: Float): Float {
    if (!delta.isFinite()) return 0f
    val old = distance
    distance = (distance + delta).coerceIn(0f, threshold)
    return distance - old
  }

  fun rotate(delta: Float, atTop: Boolean): Boolean {
    if (!atTop || !delta.isFinite() || delta >= 0f) {
      cancel()
      return false
    }
    drag(if (lowRes) threshold / 3 else -delta)
    return true
  }

  fun cancel() { distance = 0f }

  fun release(): Boolean {
    val armed = progress >= 1f
    cancel()
    return armed
  }
}
