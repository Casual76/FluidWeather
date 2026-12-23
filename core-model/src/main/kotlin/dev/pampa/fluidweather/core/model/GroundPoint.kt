package dev.pampa.fluidweather.core.model

import kotlin.math.cos
import kotlin.math.hypot

/**
 * Cio' che si sa della quota di un posto dove il telefono e' stato. Il terreno arriva con la previsione di quel punto, senza
 * una richiesta in piu' (Open-Meteo lo legge dal Copernicus DEM a 90 metri, alle coordinate chieste). E' sul livello del mare;
 * la quota del GPS sull'ellissoide, in Italia 40-50 metri sopra: le due non si mescolano mai, dal terreno si prendono solo i
 * dislivelli.
 */
data class GroundPoint(
  val latitude: Double,
  val longitude: Double,
  /** Il terreno, sul livello del mare. */
  val elevationMeters: Double,
  /** Quanto puo' sbagliare la posizione per cui e' stato chiesto: in montagna un chilometro vale cento metri di quota. */
  val errorMeters: Double,
  /** La quota misurata li' dal GPS; null se non c'e' mai riuscito. Resta finche' ci si torna, anche a campioni scaduti. */
  val altitudeMeters: Double? = null,
  /** L'ultima volta che ci si e' stati. */
  val seenAtMillis: Long = 0L,
) {
  /** Se la posizione basta: con le sole celle, in un paese in salita, il terreno potrebbe essere quello di fronte. */
  val isPrecise: Boolean get() = errorMeters <= SPOT_METERS

  /** Entro trecento metri e' lo stesso punto. */
  fun isNear(latitude: Double, longitude: Double): Boolean = metersFrom(latitude, longitude) <= SPOT_METERS

  fun metersFrom(latitude: Double, longitude: Double): Double = distanceMeters(this.latitude, this.longitude, latitude, longitude)

  companion object {
    /** Entro qui e' lo stesso punto, e una posizione che sbaglia di piu' non dice in quale si e'. */
    const val SPOT_METERS = 300.0

    /** Una quota presa piu' in la' vale per chi passa di li', ma puo' essere del posto accanto: non dice quella di qui. */
    const val OWN_METERS = 150.0
    private const val METERS_PER_DEGREE = 111_195.0

    /** Su distanze da citta' la Terra e' piatta. */
    fun distanceMeters(latitude: Double, longitude: Double, otherLatitude: Double, otherLongitude: Double): Double = hypot(
      (latitude - otherLatitude) * METERS_PER_DEGREE,
      (longitude - otherLongitude) * METERS_PER_DEGREE * cos(Math.toRadians(latitude)),
    )
  }
}
