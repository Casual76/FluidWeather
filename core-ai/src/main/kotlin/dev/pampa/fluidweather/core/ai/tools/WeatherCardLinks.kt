package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.model.Place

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

  /** La posizione attuale nella forma canonica (R38, FW-16): la pagina si apre sul posto della scheda, non su quello scelto. */
  private const val GPS_QUERY = "?placeId=${ToolCard.WEATHER_PLACE_GPS}"

  fun open(page: WeatherCardPage, place: ResolvedPlace?): String? {
    place ?: return null
    val id = place.placeId
    val address = PREFIX + page.id
    return when {
      place.isGps -> address + GPS_QUERY
      place.isSaved && id != null && id != 0L -> "$address?placeId=${Place.linkId(id)}"
      else -> null // Un posto cercato al volo non ha una pagina nell'app.
    }
  }

  /**
   * FW-23 · La scheda per un cliente che non conosce `placeId=gps`: R36 e R37 scartano la scheda intera, quindi ricevono la
   * sola pagina, che si apre sul posto scelto nell'app. Gli altri indirizzi restano come sono.
   */
  fun withoutGps(card: ToolCard): ToolCard {
    val open = card.open ?: return card
    return if (open.endsWith(GPS_QUERY)) card.copy(open = open.removeSuffix(GPS_QUERY)) else card
  }
}
