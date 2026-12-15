package dev.pampa.fluidweather.core.ui

import android.net.Uri
import dev.pampa.fluidweather.core.model.Place

/**
 * Le schermate dell'app raggiungibili da fuori. I widget della home stanno in [HomeWidget]: qui
 * ci sono solo le rotte vere, quelle che aprono una pagina invece di una tessera.
 *
 * Gli id sono stringhe stabili come quelli di [HomeWidget], per la stessa ragione: finiscono
 * dentro `PendingIntent` gia' consegnati al launcher e dentro le richieste di un'altra app.
 */
enum class AppScreen(val id: String) {
  RADAR("radar"),
  BENCHMARK("benchmark"),
  REPORT("report"),
  SETTINGS("settings"),
  AI_SETTINGS("settings-ai"),
  ENGINE("settings-engine"),
  ;

  companion object {
    fun fromId(id: String?): AppScreen? = entries.firstOrNull { it.id == id }
  }
}

/** Dove porta una richiesta arrivata da fuori: una tessera della home o una pagina. */
sealed interface AppDestination {
  data class Home(val placeId: Long? = null) : AppDestination
  data class Widget(val widget: HomeWidget, val placeId: Long? = null) : AppDestination
  data class Screen(val screen: AppScreen) : AppDestination
}

/**
 * Una destinazione chiesta, con il suo numero di serie.
 *
 * Il numero non e' burocrazia: chi la consuma la osserva con un `LaunchedEffect`, che riparte solo
 * quando il valore **cambia**. Senza, toccare due volte di fila lo stesso bersaglio del widget
 * scriverebbe lo stesso valore e la seconda volta non succederebbe niente — un widget che sembra
 * rotto.
 */
data class AppRequest(val destination: AppDestination, val nonce: Long)

/**
 * L'unico vocabolario dei collegamenti che entrano nell'app: il widget di sistema, l'assistente
 * federato (PampAI/Aria), e domani chiunque altro.
 *
 * Prima ce n'erano due che non si conoscevano — il widget scriveva `.../widget/nowcast`, il ponte
 * dell'assistente `.../open/orario` — e [dev.pampa.fluidweather.core.ui.HomeWidget] ne capiva
 * due parole in tutto: ogni "apri" dell'assistente tranne il nowcast finiva sulla home nuda.
 * Un vocabolario solo, scritto e letto dalla stessa funzione, non puo' divergere.
 *
 * **I bersagli si distinguono per Uri, non per extra**: l'uguaglianza dei `PendingIntent` ignora
 * gli extra, quindi due destinazioni che differissero solo per quelli collasserebbero in una e il
 * sistema consegnerebbe sempre la prima registrata.
 */
object AppDeepLink {

  const val SCHEME: String = "fluidweather"

  const val HOST: String = "open"

  // FW-16 · Leggiamo sia "gps" sia il -1 dei PendingIntent gia' sul launcher.
  private const val GPS = "gps"

  private fun parsePlaceId(value: String?): Long? =
    if (value == GPS) Place.GPS_ID else value?.toLongOrNull()

  /** AiAssistPage invia a PampAI l'indirizzo della pagina corrente nel formato numerico precedente alla R38. */
  fun ariaPageAddress(destination: AppDestination): String = buildUri(destination, Place.GPS_ID.toString()).toString()

  /** Intent diretti a FluidWeather, compresi quelli di widget e tile. */
  fun uri(destination: AppDestination): Uri = buildUri(destination, GPS)

  private fun buildUri(destination: AppDestination, gpsValue: String): Uri =
    Uri.parse("$SCHEME://$HOST/${idOf(destination)}").buildUpon().apply {
      val placeId = when (destination) {
        is AppDestination.Home -> destination.placeId
        is AppDestination.Widget -> destination.placeId
        is AppDestination.Screen -> null
      }
      placeId?.let { appendQueryParameter("placeId", if (it == Place.GPS_ID) gpsValue else it.toString()) }
    }.build()

  fun idOf(destination: AppDestination): String = when (destination) {
    is AppDestination.Home -> "home"
    is AppDestination.Widget -> destination.widget.id
    is AppDestination.Screen -> destination.screen.id
  }

  /**
   * Cosa chiede questo Uri, se chiede qualcosa.
   *
   * Si guarda l'ultimo segmento e non l'intero percorso perche' il vecchio widget scriveva
   * `fluidweather://widget/<id>`: le sue destinazioni sono gia' in mano al launcher, e continuano
   * a funzionare finche' il sistema non le rigenera.
   */
  fun parse(uri: Uri?): AppDestination? {
    if (uri == null) return null
    val placeId = if (uri.isHierarchical) parsePlaceId(uri.getQueryParameter("placeId")) else null
    return resolve(uri.scheme, uri.lastPathSegment, placeId)
  }

  /**
   * Variante pura su stringa URI che condivide [resolve] con [parse]; utile dove non si istanzia
   * `android.net.Uri` (per esempio nei test JVM).
   */
  fun parseUrl(raw: String?): AppDestination? {
    val parsed = raw?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { java.net.URI(it) }.getOrNull() }
      ?: return null
    val segment = parsed.path
      ?.split('/')
      ?.lastOrNull { it.isNotBlank() }
    val placeId = parsed.rawQuery
      ?.split('&')
      ?.firstNotNullOfOrNull { pair ->
        val parts = pair.split('=', limit = 2)
        if (parts.size == 2 && parts[0] == "placeId") parsePlaceId(parts[1]) else null
      }
    return resolve(parsed.scheme, segment, placeId)
  }

  /**
   * Un deep link dell'Intent iniziale va consumato solo al primo avvio vero, mai su ricreazione
   * (rotazione, cambio tema/lingua) o riapertura da Recenti (`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`).
   */
  fun shouldConsumeLaunchIntent(isFreshCreate: Boolean, intentFlags: Int): Boolean =
    isFreshCreate && (intentFlags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

  internal fun resolve(scheme: String?, rawSegment: String?, placeId: Long?): AppDestination? {
    if (scheme != null && scheme != SCHEME) return null
    val id = rawSegment?.trim()?.lowercase() ?: return null
    if (id == "home") return AppDestination.Home(placeId)
    HomeWidget.entries.firstOrNull { it.id == id }?.let {
      return AppDestination.Widget(it, placeId)
    }
    AppScreen.fromId(id)?.let { return AppDestination.Screen(it) }
    return null
  }
}
