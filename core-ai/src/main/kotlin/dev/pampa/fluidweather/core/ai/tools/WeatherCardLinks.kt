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

/**
 * R36 · FW-05 · L'indirizzo canonico F8.12 di una scheda meteo: `fluidweather://open/<id>[?placeId=<n>]`, lo stesso che
 * `AppDeepLink.uri` scrive e `AppDeepLink.parse` legge (lo prova `AriaCardLinksTest` in `:app`). Toccando la scheda in
 * PampAI si apre FluidWeather su quella pagina e su quel posto.
 */
object WeatherCardLinks {

  const val PREFIX: String = "fluidweather://open/"

  /**
   * Il punto unico che decide se le schede meteo portano `open`. Con la R36 sempre: l'engine ha risposto che nessuna
   * PampAI precedente alla R36 uscira' (le app escono tutte insieme con l'engine finale) e che nella R36 non c'e' un segnale
   * affidabile della versione dell'host (protocollo invariato, nessuna capability). Con la R38 il ponte avra' una
   * capability con le viste e le destinazioni `open` ammesse: allora questo valore verra' da li', per chiamata.
   */
  const val HOST_ACCEPTS_OPEN: Boolean = true

  /**
   * L'indirizzo di [page] per il posto [place]:
   * - un posto salvato porta il suo `placeId` (positivo, come vuole la forma canonica): il tocco lo seleziona;
   * - la posizione attuale ha l'id `-1`, che la forma canonica non ammette: resta la sola pagina, che si apre sul posto
   *   selezionato nell'app (di solito proprio la posizione attuale, l'unico caso in cui gli strumenti la usano);
   * - un posto cercato al volo non ha una pagina in FluidWeather: null, cosi' il tocco non apre un altro posto;
   * - con un host che non accetta `open` ([hostAcceptsOpen] falso) null, cosi' la scheda non viene scartata intera.
   */
  fun open(page: WeatherCardPage, place: ResolvedPlace?, hostAcceptsOpen: Boolean = HOST_ACCEPTS_OPEN): String? {
    if (!hostAcceptsOpen) return null
    place ?: return null
    val id = place.placeId
    return when {
      place.isGps -> PREFIX + page.id
      place.isSaved && id != null && id > 0L -> "$PREFIX${page.id}?placeId=$id"
      else -> null
    }
  }
}
