package dev.pampa.fluidweather.core.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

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

  /**
   * Se il terreno basta a dire il dislivello da [anchor]. Quanto sbaglia: il piano a cui si sta, piu' una parte del dislivello
   * che cresce con l'errore della posizione. Misurato su 170 paesi italiani (Open-Meteo, 22/12/2026): con una posizione buona
   * copre nove casi su dieci. Lo chiedono il motore, per crederci, e la posizione, per lasciare spento il GPS.
   */
  fun reachesFrom(anchor: GroundPoint): Boolean {
    val rise = abs(elevationMeters - anchor.elevationMeters)
    return FLOOR_METERS + rise * (SLOPE_SHARE + max(errorMeters, anchor.errorMeters) / SLOPE_REACH_METERS) <= MAX_ERROR_METERS
  }

  companion object {
    /** Entro qui e' lo stesso punto, e una posizione che sbaglia di piu' non dice in quale si e'. */
    const val SPOT_METERS = 300.0

    /** Una quota presa piu' in la' vale per chi passa di li', ma puo' essere del posto accanto: non dice quella di qui. */
    const val OWN_METERS = 150.0

    /** Un GPS che dichiara di sbagliare la quota di piu' non la dice. */
    const val MAX_VERTICAL_ERROR_METERS = 25.0
    private const val METERS_PER_DEGREE = 111_195.0

    private const val FLOOR_METERS = 10.0
    private const val SLOPE_SHARE = 0.1
    private const val SLOPE_REACH_METERS = 2_500.0

    /** Oltre, cinque hPa, il terreno non dice piu' niente. */
    private const val MAX_ERROR_METERS = 40.0

    /** Se due posizioni lontane [meters] possono essere lo stesso punto. Android dichiara l'errore di due volte su tre: al doppio ci si puo' credere. */
    fun mayBeSameSpot(meters: Double, errorMeters: Double, otherErrorMeters: Double): Boolean =
      meters <= max(SPOT_METERS, 2 * (errorMeters + otherErrorMeters))

    /** Su distanze da citta' la Terra e' piatta. */
    fun distanceMeters(latitude: Double, longitude: Double, otherLatitude: Double, otherLongitude: Double): Double = hypot(
      (latitude - otherLatitude) * METERS_PER_DEGREE,
      (longitude - otherLongitude) * METERS_PER_DEGREE * cos(Math.toRadians(latitude)),
    )
  }
}
