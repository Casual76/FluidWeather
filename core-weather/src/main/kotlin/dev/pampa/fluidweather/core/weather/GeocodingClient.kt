package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.Place
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonElement

/** Un posto trovato: [isMajor] distingue una citta' vera dal paesino che porta per caso lo stesso nome. */
data class FoundPlace(val place: Place, val isMajor: Boolean)

private val DIACRITICS = Regex("\\p{M}+")
private val NOT_A_WORD = Regex("[^\\p{L}\\p{N}]+")

/** Le parole di un nome, senza maiuscole, accenti ne' punteggiatura: «Forlì» e «forli» sono la stessa. */
fun placeWords(text: String): List<String> =
  Normalizer.normalize(text, Normalizer.Form.NFD).replace(DIACRITICS, "").lowercase(Locale.ROOT)
    .split(NOT_A_WORD).filter { it.isNotEmpty() }

/**
 * La ricerca dei posti: geocoding Open-Meteo, keyless, in lingua. I risultati diventano [Place]
 * con id proprio del geocoder (stabile: due ricerche dello stesso posto non creano doppioni).
 */
class GeocodingClient(private val http: ProviderHttp) {

  /** La lingua del telefono, poi l'inglese: in italiano «Reggio Emilia» non c'e', c'e' solo «Reggio nell'Emilia». */
  val languages: List<String> get() = listOf(Locale.getDefault().language, "en").distinct()

  /** I posti con quel nome, i piu' probabili per primi. In inglese si riprova solo se nell'altra lingua non c'e' niente. */
  suspend fun search(query: String): List<Place> {
    for (language in languages) find(query, language).ifEmpty { null }?.let { found -> return found.map { it.place } }
    return emptyList()
  }

  suspend fun find(query: String, language: String): List<FoundPlace> {
    // «Bolzano/Bozen»: due nomi dello stesso posto, il servizio li vuole uno alla volta.
    val name = query.substringBefore('/').trim()
    val asked = placeWords(name)
    if (asked.isEmpty()) return emptyList()
    val url = "https://geocoding-api.open-meteo.com/v1/search" +
      "?name=${URLEncoder.encode(name, Charsets.UTF_8.name())}&count=$ASKED_RESULTS&language=$language&format=json"
    val results = http.readJson(url, maxAgeMillis = 24 * 3_600_000L)["results"].asArray()
    return results.withIndex().sortedByDescending { (index, result) -> weight(result, asked, isFirst = index == 0) }
      .mapNotNull { (_, result) -> found(result) }.take(SHOWN_RESULTS)
  }

  /**
   * Quanto un risultato merita di stare davanti: a parita' di nome conta la grandezza, perche' il servizio mette per primo
   * un «Reggio» di 19 abitanti e Cortina d'Ampezzo diciassettesima. Vale di piu' chi si chiama proprio cosi', chi e' nel
   * paese del telefono (Lodi non e' quella della California) e chi il servizio mette per primo. Chi pesa zero resta
   * nell'ordine del servizio.
   */
  private fun weight(result: JsonElement, asked: List<String>, isFirst: Boolean): Double {
    val name = placeWords(result["name"].string().orEmpty())
    val trust = when {
      asked in name.windowed(asked.size) -> (if (name == asked) 4 else 1) * (if (isFirst) 4 else 1)
      // Il primo puo' avere un altro nome: «Bozen» e' Bolzano, «London» e' Londra. Gli altri cominciano solo uguale.
      isFirst -> 1
      else -> 0
    }
    return inhabitants(result) * trust * (if (result["country_code"].string() == Locale.getDefault().country) 8 else 1)
  }

  /** Quanta gente ci vive; zero per i quartieri, i parchi e gli aeroporti. */
  private fun inhabitants(result: JsonElement): Double {
    val people = result["population"].double() ?: return 0.0
    val kind = result["feature_code"].string().orEmpty()
    return when {
      kind == "PPLX" -> 0.0
      kind.startsWith("PPL") || kind.startsWith("ISL") -> people
      // Uno Stato e' un posto solo per modo di dire: di Lussemburgo si vuole la citta'.
      kind.startsWith("PCL") -> people / 50
      else -> 0.0
    }
  }

  private fun found(result: JsonElement): FoundPlace? {
    val id = result["id"].double()?.toLong() ?: return null
    val name = result["name"].string() ?: return null
    val latitude = result["latitude"].double() ?: return null
    val longitude = result["longitude"].double() ?: return null
    val region = listOfNotNull(result["admin1"].string(), result["country"].string())
      .joinToString(", ")
      .ifBlank { null }
    val place = Place(id = id, name = name, region = region, latitude = latitude, longitude = longitude,
      zoneId = WeatherZones.validId(result["timezone"].string()))
    return FoundPlace(place, isMajor = inhabitants(result) >= MAJOR_INHABITANTS)
  }

  private companion object {
    /** Il massimo del servizio: con otto Monaco di Baviera non arriva. */
    const val ASKED_RESULTS = 100
    const val SHOWN_RESULTS = 8
    const val MAJOR_INHABITANTS = 20_000
  }
}
