package dev.pampa.fluidweather.core.model

/**
 * Un posto per cui l'app fa il meteo. [GPS_ID] e' la voce speciale "posizione attuale": non e'
 * una riga salvata, e' il telefono — e sta sempre in cima all'elenco.
 */
data class Place(
  val id: Long,
  val name: String,
  val region: String?,
  val latitude: Double,
  val longitude: Double,
  /** IANA zone from the provider, null for legacy/unknown places. */
  val zoneId: String? = null,
) {
  val isGps: Boolean get() = id == GPS_ID

  companion object {
    const val GPS_ID: Long = -1L

    /** Il posto in un indirizzo «apri»: il numero li' non puo' avere il segno, e quelli dei luoghi Pampa ce l'hanno. */
    fun linkId(id: Long): Long = id and Long.MAX_VALUE

    /** Il nome lo mette chi lo mostra, nella sua lingua: qui e' vuoto per contratto. */
    fun gps(): Place = Place(GPS_ID, "", null, Double.NaN, Double.NaN)
  }
}

/**
 * Le coordinate che escono dal telefono, arrotondate al millesimo di grado (~100 m): lo promettono i testi sulla privacy, e
 * vale per ogni servizio, geocoder di sistema compreso. In piu' un fix GPS che balla di qualche metro non vale un URL
 * nuovo: la cache per-URL vive di questo.
 */
object WeatherPoint {
  fun round(latitude: Double, longitude: Double): Pair<Double, Double> =
    Math.round(latitude * 1000.0) / 1000.0 to Math.round(longitude * 1000.0) / 1000.0
}

/** Il giro della pillola: swipe avanti/indietro nell'elenco [gps, salvate...], ad anello. */
object PlaceCycle {

  fun next(places: List<Place>, currentId: Long): Place? = step(places, currentId, +1)

  fun previous(places: List<Place>, currentId: Long): Place? = step(places, currentId, -1)

  private fun step(places: List<Place>, currentId: Long, delta: Int): Place? {
    if (places.isEmpty()) return null
    val index = places.indexOfFirst { it.id == currentId }.takeIf { it >= 0 } ?: 0
    return places[(index + delta + places.size) % places.size]
  }
}
