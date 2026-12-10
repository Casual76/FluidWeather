package dev.pampa.fluidweather.feature.radar

import androidx.annotation.StringRes
import dev.antigravity.fluidengine.map.FluidMapStyle
import dev.antigravity.fluidengine.map.FluidMapStyles
import dev.pampa.fluidweather.strings.R

/**
 * I quattro livelli del piano. Senza chiave OpenWeatherMap (decisione 2026-09-02) solo le
 * precipitazioni sono servite, dal radar RainViewer; temperatura e vento arrivano come tile
 * di OWM quando la chiave e' nell'app; la qualita' dell'aria nessun servizio gratuito la serve
 * come mappa, e il selettore lo dice invece di fingere.
 */
enum class RadarLayer(@param:StringRes val labelRes: Int, val owmLayer: String?) {
  PRECIPITATION(R.string.radar_layer_precipitation, null),
  TEMPERATURE(R.string.radar_layer_temperature, "temp_new"),
  AIR_QUALITY(R.string.radar_layer_air, null),
  WIND(R.string.radar_layer_wind, "wind_new");

  fun available(hasOwmKey: Boolean): Boolean = when (this) {
    PRECIPITATION -> true
    TEMPERATURE, WIND -> hasOwmKey
    AIR_QUALITY -> false
  }

  /** Perche' non e' disponibile, quando non lo e': null se lo e' sempre. */
  @StringRes
  fun unavailableNoteRes(): Int? = when (this) {
    PRECIPITATION -> null
    TEMPERATURE, WIND -> R.string.radar_layer_owm_key
    AIR_QUALITY -> R.string.radar_layer_no_service
  }

  /** Badge corto di stato quando il livello non e' attivo: null se sempre disponibile. */
  @StringRes
  fun statusBadgeRes(): Int? = when (this) {
    PRECIPITATION -> null
    TEMPERATURE, WIND -> R.string.radar_layer_badge_api_key
    AIR_QUALITY -> R.string.radar_layer_badge_unavailable
  }
}

/**
 * Da dove viene ogni pezzo della mappa del radar, in un posto solo.
 *
 * La base cartografica era Google Maps SDK: proprietario, quindi fuori da un'app GPL-3.0 (l'engine
 * 3.0 lo e', decisione di Alessio). Ora e' MapLibre Native (BSD-2-Clause) con i tile vettoriali di
 * OpenFreeMap: niente chiave, niente registrazione, uso da app permesso anche commerciale, a una
 * condizione, l'attribuzione ("© OpenMapTiles", "Data from OpenStreetMap"), che la schermata
 * scrive sotto la barra del tempo. tile.openstreetmap.org no: la sua policy vieta l'uso pesante da
 * un'app. OpenFreeMap e' infrastruttura di altri, a donazioni e senza garanzie: il giorno in cui
 * andasse cambiata, si cambia qui.
 *
 * Dalla Ondata 2c-1 la mappa e gli strati del radar li tiene `engine-map` (FW-02): le scritte nella lingua dell'app e il
 * limite dei fotogrammi sono del motore, gli strati raster sono in [RadarRasterLayers].
 */
internal object RadarMapCatalog {

  /**
   * Lo stile della superficie di `engine-map`: `FluidMapStyles.Essential` (`positron` chiaro, `dark` scuro), cosi' il
   * radar resta silenzioso sotto i colori della pioggia e non duplica gli URL OpenFreeMap dell'engine.
   */
  val STYLE: FluidMapStyle = FluidMapStyles.Essential

  /**
   * Fase 8 · 429 · Le tessere radar di RainViewer da 512 px: la documentazione le offre accanto alle 256 («`{size}` -
   * image size, can be 256 or 512», rainviewer.com/api/weather-maps-api.html) e ne servono da meta' a meno di un terzo
   * (sul tablet 13 invece di 26 per fotogramma sulla localita', 7 invece di 26 sull'Italia). Prima erano da 256, come
   * quelle che Google chiedeva.
   */
  const val RAINVIEWER_TILE_SIZE = 512

  /**
   * Il WMS del DPC (GeoWebCache) accetta solo le tessere della sua griglia EPSG:900913 da 256 px: a 512 risponde 400
   * (provato il 2026-12-10).
   */
  const val DPC_TILE_SIZE = 256

  /**
   * OpenWeatherMap serve solo immagini da 256 px; Fase 8 · 429 · revisione: la sorgente le dichiara da 512, cosi' MapLibre
   * chiede le tessere di un livello in meno e le stende sul doppio. Ne servono da meta' a un quarto (sul tablet 13 invece
   * di 26 sulla localita'), al prezzo di meta' nitidezza: temperatura e vento sono campi lisci di modello, a griglia di
   * decine di chilometri, e alle scale del radar la differenza non si legge (non ci sono scritte ne' linee nelle tessere).
   */
  const val OWM_TILE_SIZE = 512

  /**
   * Fin dove RainViewer disegna davvero. Il codice di prima chiedeva fino al 12: dal vivo
   * (2026-11-02) oltre il 7 il servizio risponde 200 con un'immagine grigia "Zoom Level Not
   * Supported", e la mappa la incollava sopra l'Italia. MapLibre ingrandisce da se' il tile del
   * livello massimo di una sorgente (`maxzoom`): e' quello che faceva a mano
   * l'OverzoomTileProvider, senza scaricare niente di piu'.
   */
  const val RAINVIEWER_MAX_ZOOM = dev.pampa.fluidweather.core.weather.RadarFrames.MAX_ZOOM.toFloat()

  /** Le mappe meteo di OWM sono a griglia larga: oltre il 10 non c'e' piu' niente da vedere. */
  const val OWM_MAX_ZOOM = 10f

  /** Le opacita' di prima: `transparency` 0,15 per la pioggia e 0,1 per OWM. */
  const val PRECIPITATION_OPACITY = 0.85f
  const val OWM_OPACITY = 0.9f

  /**
   * Ritmo «sosta e fusione» del loop radar 4.0: 340 ms nitido fermo + 110 ms di dissolvenza rapida
   * (= 450 ms per passo), cosi' la pioggia scorre fluida senza mai creare i bordi doppi dei vecchi
   * 300 ms di transizione MapLibre. Durante lo scrub col dito o con movimento ridotto torna a 0 ms.
   */
  const val HOLD_MILLIS: Long = 340L
  const val BLEND_MILLIS: Long = 110L
  const val NOW_HOLD_MILLIS: Long = 1_500L

  fun transitionDurationMillis(smoothTransition: Boolean): Long =
    if (smoothTransition) BLEND_MILLIS else 0L

  /**
   * I tile di OpenWeatherMap, con la chiave dell'utente: temperatura e vento lisci. Ondata 2c-1 · La chiave si codifica
   * (percent-encoding come `Uri.encode`: uno spazio diventa `%20`, `+`, `&`, `=` e `/` le loro sequenze): una chiave
   * incollata con uno spazio dentro non deve rompere l'indirizzo che la mappa accetta.
   */
  fun owmTemplate(layer: String, apiKey: String): String =
    "https://tile.openweathermap.org/map/$layer/{z}/{x}/{y}.png?appid=${encodeQueryValue(apiKey)}"

  /**
   * Un valore di query codificato come `android.net.Uri.encode`. Si usa `URLEncoder` (con `%20` al posto del `+` dei
   * moduli) perche' resta puro: il catalogo si prova sul computer senza Android.
   */
  private fun encodeQueryValue(value: String): String =
    java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

  /**
   * Lo zoom di MapLibre per lo zoom che il radar usava con Google. MapLibre misura il mondo in
   * tile da 512 punti, Google da 256: a parita' di numero MapLibre e' un livello piu' vicino. I
   * numeri del radar (Italia a 5, la localita' a 7, "dove sono" a 8) restano quelli decisi, e
   * l'inquadratura resta la stessa.
   */
  fun zoom(googleZoom: Double): Double = googleZoom - 1.0

  /** Da 3 a 16 come prima: lontano quanto basta per un continente, vicino quanto una citta'. */
  val MIN_ZOOM: Double = zoom(3.0)
  val MAX_ZOOM: Double = zoom(16.0)

  /** Un solo fotogramma si vede; gli altri restano montati, trasparenti. */
  fun frameOpacity(index: Int, shown: Int, precipitation: Boolean): Float =
    if (precipitation && index == shown) PRECIPITATION_OPACITY else 0f
}
