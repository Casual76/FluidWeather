package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.Place

/** Resolve only repository identities. Missing/deleted targets fall back explicitly to GPS. */
object WidgetPlaceTarget {
  fun resolve(requestedId: Long?, places: List<Place>): Long? {
    if (requestedId == null) return null // Legacy/assistant links preserve the session selection.
    val saved = places.filter { !it.isGps }
    // I widget portano il numero vero, le schede di Aria quello senza segno.
    val place = saved.firstOrNull { it.id == requestedId } ?: saved.firstOrNull { Place.linkId(it.id) == requestedId }
    return place?.id ?: Place.GPS_ID
  }
}
