package dev.pampa.fluidweather.wear.contract

/** Chiavi condivise con l’app Wear. */
object WatchProtocol {
  const val CAPABILITY = "fluidweather_wear"
  const val STATUS_KEY = "meteo-dati"
  const val PATH = "/fluidweather/watch/v1/meteo"
  const val FIELD = "payload"
  const val REFRESH = "aggiorna"
  const val REFRESH_TTL_MILLIS = 60_000L
}
