package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.core.data.DataWipeGuard
import java.net.URI
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Un valore scaricato e l'istante in cui e' arrivato **dalla rete**: per un colpo di cache e'
 * l'istante del download originale, non quello della lettura.
 */
data class Downloaded<T>(val value: T, val downloadedAtMillis: Long)

/**
 * Il giro comune di ogni client: cache prima, rete poi, cache aggiornata dopo. Il TTL e' del
 * chiamante perche' e' un fatto del dato, non della rete.
 *
 * Le versioni "Timed" dicono anche quando il dato e' stato scaricato davvero. E' cio' che finisce
 * in `ForecastBundle.fetchedAtMillis`: un bundle servito dalla cache dopo venticinque minuti ha
 * venticinque minuti, e chi decide se un contesto e' fresco, o se una verita' e' definitiva, deve
 * saperlo.
 */
class ProviderHttp(
  private val http: EngineHttp,
  private val cache: UrlCache,
  private val clock: () -> Long = System::currentTimeMillis,
  private val wipeGuard: DataWipeGuard? = null,
  /** Quale servizio ha risposto e la sua ora: non dipende dal quadrante del telefono. */
  private val onServiceTime: (host: String, serviceMillis: Long) -> Unit = { _, _ -> },
  /**
   * FW-10 (R36): usa `EngineHttp.get` con `If-None-Match` / `If-Modified-Since` e gestisce
   * `304 Not Modified` senza riscaricare il corpo. Abilitato in produzione (`AppGraph`), spento
   * di serie nei costruttori a 3/4 argomenti per compatibilita' con i test double che overridano
   * solo `EngineHttp.readText`.
   */
  private val conditionalRequests: Boolean = false,
) {
  constructor(http: EngineHttp, cache: UrlCache, clock: () -> Long) : this(http, cache, clock, null)

  suspend fun readText(url: String, maxAgeMillis: Long, headers: Map<String, String> = emptyMap()): String =
    readTextTimed(url, maxAgeMillis, headers).value

  suspend fun readJson(url: String, maxAgeMillis: Long, headers: Map<String, String> = emptyMap()): JsonElement =
    readJsonTimed(url, maxAgeMillis, headers).value

  /**
   * Il corpo e l'istante del download. [useCache] = false va sempre in rete e non scrive niente:
   * serve a chi giudica (la verita' del pannello), per cui una risposta di prima — scaricata quando
   * le ore da giudicare erano ancora previsioni — sarebbe un giudizio falso con l'aria di uno vero.
   */
  suspend fun readTextTimed(
    url: String,
    maxAgeMillis: Long,
    headers: Map<String, String> = emptyMap(),
    useCache: Boolean = true,
  ): Downloaded<String> {
    val epoch = weatherWipeEpoch(wipeGuard)
    epoch?.checkCurrent()
    val cachedEntry = if (useCache) cache.readEntry(url) else null
    // Una risposta "scaricata domani" viene da quando il telefono era avanti: non e' fresca, resterebbe fresca per sempre.
    if (cachedEntry != null && clock() - cachedEntry.writtenAtMillis in -WeatherSnapshotRefresher.CLOCK_SKEW_MILLIS..maxAgeMillis) {
      currentCoroutineContext().ensureActive()
      epoch?.checkCurrent()
      return Downloaded(cachedEntry.text, cachedEntry.writtenAtMillis)
    }
    if (conditionalRequests && useCache) {
      val response = http.get(
        url = url,
        headers = headers,
        ifNoneMatch = cachedEntry?.etag,
        ifModifiedSince = cachedEntry?.lastModified,
      )
      response.serviceTimeMillis()?.let { onServiceTime(URI(url).host, it) }
      currentCoroutineContext().ensureActive()
      epoch?.checkCurrent()
      if (response.notModified && cachedEntry != null) {
        val refreshedAt = if (epoch == null) {
          cache.touch(url, response.etag, response.lastModified)
        } else {
          epoch.write { cache.touch(url, response.etag, response.lastModified) }
        }
        return Downloaded(cachedEntry.text, refreshedAt)
      }
      val body = response.body ?: error("Risposta vuota senza copia in cache (HTTP ${response.statusCode})")
      val downloadedAt = if (epoch == null) {
        cache.write(url, body, response.etag, response.lastModified)
      } else {
        epoch.write { cache.write(url, body, response.etag, response.lastModified) }
      }
      return Downloaded(body, downloadedAt)
    }
    val body = http.readText(url, headers)
    currentCoroutineContext().ensureActive()
    epoch?.checkCurrent()
    val downloadedAt = if (!useCache) clock() else if (epoch == null) cache.write(url, body)
      else epoch.write { cache.write(url, body) }
    return Downloaded(body, downloadedAt)
  }

  suspend fun readJsonTimed(
    url: String,
    maxAgeMillis: Long,
    headers: Map<String, String> = emptyMap(),
    useCache: Boolean = true,
  ): Downloaded<JsonElement> {
    val text = readTextTimed(url, maxAgeMillis, headers, useCache)
    return Downloaded(Json.parseToJsonElement(text.value), text.downloadedAtMillis)
  }
}

/**
 * L'ora del servizio, se la risposta arriva da lui. Una copia tenuta per strada (`Age` maggiore di zero) non dice che ore sono:
 * `Date` puo' essere di quando e' nata, o di adesso come fa MET Norway.
 */
private fun EngineHttpResponse.serviceTimeMillis(): Long? = runCatching {
  if ((headers["Age"]?.firstOrNull()?.toLongOrNull() ?: 0L) > 0L) return null
  ZonedDateTime.parse(headers["Date"]!!.first(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
}.getOrNull()

// --- Navigazione JSON senza modelli: ogni campo mancante e' una decisione esplicita. ---

operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)

fun JsonElement?.at(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)

fun JsonElement?.asArray(): List<JsonElement> = (this as? JsonArray)?.toList() ?: emptyList()

fun JsonElement?.double(): Double? = (this as? JsonPrimitive)?.doubleOrNull

fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.contentOrNull

/** m/s -> km/h: la valuta canonica del vento e' il km/h. */
internal fun Double.metersPerSecondToKmh(): Double = this * 3.6

internal fun Double.mphToKmh(): Double = this * 1.609344
