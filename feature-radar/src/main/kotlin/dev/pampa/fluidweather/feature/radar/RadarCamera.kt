package dev.pampa.fluidweather.feature.radar

import androidx.compose.ui.geometry.Offset
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapProjector

/**
 * Ondata 2c-1 · La camera del radar su `engine-map`: dove guarda all'apertura e come centra un punto fra i tasti in alto e
 * la barra del tempo in basso. MapLibre lo faceva col `padding` della camera; la camera di `engine-map`
 * ([FluidMapCamera]) non ha padding, quindi il centro si sposta di meta' della differenza fra le due fasce. Pura.
 */
internal object RadarCamera {

  /** Sull'Italia, finche' la localita' non e' nota: lo stesso punto del radar di prima. */
  val Italy: FluidGeoPoint = FluidGeoPoint(42.5, 12.5)

  /** Lo zoom «Google» dell'apertura (vedi [RadarMapCatalog.zoom]). */
  const val INITIAL_GOOGLE_ZOOM: Double = 5.0

  /**
   * La camera che mette [target] al centro della parte che si vede, fra [topPx] e [bottomPx] di una superficie di
   * [widthPx] per [heightPx] pixel, a [zoom] (di MapLibre) e col nord in alto. Senza misure (la superficie non c'e'
   * ancora) [target] sta al centro della camera.
   */
  fun centered(
    target: FluidGeoPoint,
    zoom: Double,
    widthPx: Int,
    heightPx: Int,
    density: Float,
    topPx: Int,
    bottomPx: Int,
  ): FluidMapCamera {
    val camera = FluidMapCamera(target, zoom)
    if (widthPx <= 0 || heightPx <= 0 || density <= 0f) return camera
    val projector = FluidMapProjector(camera, widthPx.toFloat(), heightPx.toFloat(), density)
    // Trascinare la mappa di meta' della differenza fra le due fasce porta il punto al centro della parte libera.
    return projector.panned(Offset(0f, (topPx - bottomPx) / 2f))
  }
}
