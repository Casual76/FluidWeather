package dev.pampa.fluidweather.feature.radar

import androidx.compose.ui.geometry.Offset
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapProjector
import dev.antigravity.fluidengine.map.FluidMapState

/**
 * FW-15 · FluidMapState.show centra i voli fra le due fasce. All'apertura e prima di attach serve
 * un salto immediato anche con le animazioni attive. moveTo non applica i margini e shiftedForSheet
 * e' interno all'engine, quindi per questi salti e per la sonda di TalkBack calcoliamo lo scarto.
 */
internal object RadarCamera {

  /** Sull'Italia, finche' la localita' non e' nota: lo stesso punto del radar di prima. */
  val Italy: FluidGeoPoint = FluidGeoPoint(42.5, 12.5)

  /** Lo zoom «Google» dell'apertura (vedi [RadarMapCatalog.zoom]). */
  const val INITIAL_GOOGLE_ZOOM: Double = 5.0

  fun centerShiftPx(state: FluidMapState): Float {
    val top = state.topObscured.value
    val bottom = state.bottomObscured.value
    if (top + bottom >= state.sizePx.height / state.density) return 0f
    return (top - bottom) * state.density / 2f
  }

  fun centered(state: FluidMapState, target: FluidMapCamera): FluidMapCamera {
    val size = state.sizePx
    val shift = centerShiftPx(state)
    if (size.width <= 0 || shift == 0f) return target
    return FluidMapProjector(target, size.width.toFloat(), size.height.toFloat(), state.density)
      .panned(Offset(0f, shift))
  }
}
