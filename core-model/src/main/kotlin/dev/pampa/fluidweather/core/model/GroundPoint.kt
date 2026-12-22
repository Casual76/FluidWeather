package dev.pampa.fluidweather.core.model

import kotlin.math.cos
import kotlin.math.hypot

/**
 * La quota del terreno in un punto: arriva con la previsione di quel punto, senza una richiesta in piu' (Open-Meteo la legge
 * dal Copernicus DEM a 90 metri, alle coordinate chieste). E' sul livello del mare; quella del GPS sull'ellissoide, in
 * Italia 40-50 metri sopra: le due non si mescolano mai, dal terreno si prendono solo i dislivelli.
 */
data class GroundPoint(
  val latitude: Double,
  val longitude: Double,
  val elevationMeters: Double,
  /** Quanto puo' sbagliare la posizione per cui e' stata chiesta: in montagna un chilometro vale cento metri di quota. */
  val errorMeters: Double,
) {
  /** Se la posizione basta: con le sole celle, in un paese in salita, il terreno potrebbe essere quello di fronte. */
  val isPrecise: Boolean get() = errorMeters <= SPOT_METERS

  /** Entro trecento metri e' lo stesso punto. */
  fun isNear(latitude: Double, longitude: Double): Boolean {
    val north = (latitude - this.latitude) * METERS_PER_DEGREE
    val east = (longitude - this.longitude) * METERS_PER_DEGREE * cos(Math.toRadians(latitude))
    return hypot(north, east) <= SPOT_METERS
  }

  companion object {
    const val SPOT_METERS = 300.0
    private const val METERS_PER_DEGREE = 111_195.0
  }
}
