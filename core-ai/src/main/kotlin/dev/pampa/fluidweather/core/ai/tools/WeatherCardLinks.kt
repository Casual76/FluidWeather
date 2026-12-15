package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace

/**
 * R36 · FW-05 · Le pagine della Home che le schede meteo aprono al tocco in PampAI. Gli [id] sono quelli di
 * `AppDeepLink` (`core-ui`): la Home, le pagine dei widget e (per ora nessuna) le schermate. Sono un sottoinsieme delle
 * 16 pagine che `ToolCard.open` ammette per le viste `weather/…`.
 */
enum class WeatherCardPage(val id: String) {
  HOME("home"),
  HOURLY("hourly"),
  DAILY("daily"),
  PRECIPITATION("precipitation"),
  SUN("sun"),
  MOON("moon"),
}

/** FW-05 · Gli indirizzi di apertura delle schede meteo inviate a PampAI. */
object WeatherCardLinks {

  const val PREFIX: String = "fluidweather://open/"

  /**
   * R36/R37 scartano l'intera scheda con `placeId=gps`, quindi per il GPS apriamo la sola pagina sulla
   * selezione corrente.
   * TODO(FW-23) Con la R39 scegliere per chiamata da `RemoteCall.clientCapabilities`
   * (`card_views` → `placeId=gps`, altrimenti la pagina senza query).
   */
  private const val GPS_QUERY = ""

  fun open(page: WeatherCardPage, place: ResolvedPlace?): String? {
    place ?: return null
    val id = place.placeId
    val address = PREFIX + page.id
    return when {
      place.isGps -> address + GPS_QUERY
      place.isSaved && id != null && id > 0L -> "$address?placeId=$id"
      else -> null // Un posto cercato al volo non ha una pagina nell'app.
    }
  }
}
