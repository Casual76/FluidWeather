package dev.pampa.fluidweather.wear

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue

internal class PullGesture(private val threshold: Float) {
  private var distance by mutableFloatStateOf(0f)
  val progress get() = (distance / threshold).coerceIn(0f, 1f)

  fun drag(delta: Float): Float {
    if (!delta.isFinite()) return 0f
    val old = distance
    distance = (distance + delta).coerceIn(0f, threshold)
    return distance - old
  }

  fun cancel() {
    distance = 0f
  }

  fun release(): Boolean {
    val armed = distance >= threshold
    cancel()
    return armed
  }
}
