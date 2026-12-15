package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolCard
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

/**
 * FW-05/16 · L'indirizzo canonico di una scheda meteo: `fluidweather://open/<id>?placeId=<n|gps>`, lo stesso che
 * `AppDeepLink.uri` scrive e `AppDeepLink.parse` legge (lo prova `AriaCardLinksTest` in `:app`). Toccando la scheda in
 * PampAI si apre FluidWeather su quella pagina e su quel posto.
 */
object WeatherCardLinks {

  const val PREFIX: String = "fluidweather://open/"

  /**
   * Nel ponte v2 e' FluidWeather a dichiarare le viste e i prefissi ammessi. Ogni scheda meteo
   * porta il posto esatto anche se la selezione cambia prima del tocco. Un posto cercato al volo
   * non ha una pagina nell'app, quindi la scheda resta senza `open`.
   */
  fun open(page: WeatherCardPage, place: ResolvedPlace?): String? {
    place ?: return null
    val id = place.placeId
    val value = when {
      place.isGps -> ToolCard.WEATHER_PLACE_GPS
      place.isSaved && id != null && id > 0L -> id.toString()
      else -> return null
    }
    return "$PREFIX${page.id}?placeId=$value"
  }
}
