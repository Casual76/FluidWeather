package dev.pampa.fluidweather.wear.contract

/** Indirizzi condivisi con l'app Wear. In R39 il JSON diventa il payload dello stato «meteo-dati». */
object WatchProtocol {
  const val CAPABILITY = "fluidweather_wear"
  const val PATH = "/fluidweather/watch/v1/meteo"
  const val FIELD = "payload"
  const val REFRESH = "aggiorna"
  const val REFRESH_TTL_MILLIS = 60_000L
}
