package dev.pampa.fluidweather.account

import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.leadOfficialAlert
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Payload JSON compatto per la condivisione meteo tramite `PampaPeople` (`ShareKind.COPY`).
 *
 * Privacy per costruzione:
 * - coordinate sempre arrotondate a 2 decimali (~1 km, mai GPS grezzo);
 * - testi sanitizzati e limitati in lunghezza;
 * - decodifica fail-closed: un JSON malformato o con campi fuori scala restituisce `null`.
 */
internal enum class SharedWeatherType(val wire: String) {
  FORECAST("forecast"),
  RAIN_WINDOW("rain_window"),
  ALERT("alert"),
  ;

  companion object {
    fun of(wire: String?): SharedWeatherType? = entries.firstOrNull { it.wire == wire }
  }
}

internal data class SharedWeatherPayload(
  val version: Int = CURRENT_VERSION,
  val type: SharedWeatherType,
  val place: String,
  val lat: Double?,
  val lon: Double?,
  val atMillis: Long,
  val tempC: Double? = null,
  val minC: Double? = null,
  val maxC: Double? = null,
  val kind: WeatherKind? = null,
  val summary: String? = null,
  val precipPct: Int? = null,
  val alertSeverity: String? = null,
  /** Fonte ed emissione dell'allerta in [summary]: i termini di MeteoAlarm le chiedono in ogni ridistribuzione. */
  val alertSource: String? = null,
  val alertSentMillis: Long? = null,
) {

  fun encode(): String {
    val cleanPlace = sanitizeText(place, MAX_PLACE_CHARS).ifEmpty { "—" }
    val cleanSummary = summary?.let { sanitizeText(it, MAX_SUMMARY_CHARS) }?.takeIf { it.isNotEmpty() }
    val cleanSeverity = alertSeverity?.let { sanitizeText(it, MAX_SEVERITY_CHARS) }?.takeIf { it.isNotEmpty() }
    val rLat = lat?.takeIf { it.isFinite() && it in -90.0..90.0 }?.let(::round2)
    val rLon = lon?.takeIf { it.isFinite() && it in -180.0..180.0 }?.let(::round2)
    val hasCoords = rLat != null && rLon != null && !(rLat == 0.0 && rLon == 0.0)
    return buildJsonObject {
      put("v", version)
      put("type", type.wire)
      put("place", cleanPlace)
      if (hasCoords) {
        put("lat", rLat!!)
        put("lon", rLon!!)
      }
      put("at", atMillis)
      tempC?.takeIf { it.isFinite() }?.let { put("tempC", round1(it)) }
      minC?.takeIf { it.isFinite() }?.let { put("minC", round1(it)) }
      maxC?.takeIf { it.isFinite() }?.let { put("maxC", round1(it)) }
      kind?.let { put("kind", it.name) }
      cleanSummary?.let { put("summary", it) }
      precipPct?.let { put("precipPct", it.coerceIn(0, 100)) }
      cleanSeverity?.let { put("alertSeverity", it) }
      alertSource?.let { sanitizeText(it, MAX_SOURCE_CHARS) }?.takeIf { it.isNotEmpty() }?.let { put("alertSource", it) }
      alertSentMillis?.let { put("alertSent", it) }
    }.toString()
  }

  companion object {
    const val CURRENT_VERSION: Int = 1
    private const val MAX_JSON_CHARS: Int = 4_096
    private const val MAX_PLACE_CHARS: Int = 80
    private const val MAX_SUMMARY_CHARS: Int = 240
    private const val MAX_SEVERITY_CHARS: Int = 24
    private const val MAX_SOURCE_CHARS: Int = 60
    internal const val MAX_FUTURE_SKEW_MILLIS: Long = 24L * 60 * 60 * 1000L
    private val LINE_WHITESPACE = Regex("[\\r\\n\\t]+")
    private val CONTROL_AND_FORMAT = Regex("[\\p{Cc}\\p{Cf}]")
    private val MULTI_SPACE = Regex("\\s+")

    fun round2(value: Double): Double = round(value * 100.0) / 100.0
    fun round1(value: Double): Double = round(value * 10.0) / 10.0

    fun sanitizeText(raw: String, maxChars: Int): String {
      val cleaned = raw
        .replace(LINE_WHITESPACE, " ")
        .replace(CONTROL_AND_FORMAT, "")
        .replace(MULTI_SPACE, " ")
        .trim()
      if (cleaned.codePointCount(0, cleaned.length) <= maxChars) return cleaned
      val endOffset = cleaned.offsetByCodePoints(0, maxChars)
      return cleaned.substring(0, endOffset).trimEnd()
    }

    fun decode(raw: String, nowMillis: Long = System.currentTimeMillis()): SharedWeatherPayload? {
      if (raw.isBlank() || raw.length > MAX_JSON_CHARS) return null
      val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
      val version = obj.int("v") ?: return null
      if (version != CURRENT_VERSION) return null
      val type = SharedWeatherType.of(obj.str("type")) ?: return null
      val place = obj.str("place")?.let { sanitizeText(it, MAX_PLACE_CHARS) }?.takeIf { it.isNotEmpty() } ?: return null
      val maxAllowedAt = nowMillis + MAX_FUTURE_SKEW_MILLIS
      val at = obj.long("at")?.takeIf { it in 1L..maxAllowedAt } ?: return null

      val rawLat = obj.double("lat")
      val rawLon = obj.double("lon")
      val (lat, lon) = if (rawLat != null || rawLon != null) {
        if (rawLat == null || rawLon == null) return null
        if (!rawLat.isFinite() || !rawLon.isFinite()) return null
        if (rawLat !in -90.0..90.0 || rawLon !in -180.0..180.0) return null
        if (rawLat == 0.0 && rawLon == 0.0) null to null else round2(rawLat) to round2(rawLon)
      } else {
        null to null
      }

      val tempC = obj.double("tempC")?.takeIf { it.isFinite() && it in -100.0..70.0 }
      val minC = obj.double("minC")?.takeIf { it.isFinite() && it in -100.0..70.0 }
      val maxC = obj.double("maxC")?.takeIf { it.isFinite() && it in -100.0..70.0 }
      val kind = obj.str("kind")?.let { name -> WeatherKind.entries.firstOrNull { it.name == name } }
      val summary = obj.str("summary")?.let { sanitizeText(it, MAX_SUMMARY_CHARS) }?.takeIf { it.isNotEmpty() }
      val precipPct = obj.int("precipPct")?.coerceIn(0, 100)
      val severity = obj.str("alertSeverity")?.let { sanitizeText(it, MAX_SEVERITY_CHARS) }?.takeIf { it.isNotEmpty() }

      return SharedWeatherPayload(
        version = version,
        type = type,
        place = place,
        lat = lat,
        lon = lon,
        atMillis = at,
        tempC = tempC,
        minC = minC,
        maxC = maxC,
        kind = kind,
        summary = summary,
        precipPct = precipPct,
        alertSeverity = severity,
        alertSource = obj.str("alertSource")?.let { sanitizeText(it, MAX_SOURCE_CHARS) }?.takeIf { it.isNotEmpty() },
        alertSentMillis = obj.long("alertSent")?.takeIf { it in 1L..maxAllowedAt },
      )
    }

    /** Costruisce il payload compatto dallo stato attuale della Home (coordinate a 2 decimali). */
    fun fromHomeState(
      state: HomeUiState,
      place: Place,
      placeLabel: String,
      summary: String?,
      nowMillis: Long,
    ): SharedWeatherPayload {
      val leadAlert = state.leadOfficialAlert(nowMillis)
      val hour = state.fusedHours.hourContaining(nowMillis)
      val pop = hour?.values?.get(FusionVariables.PRECIP_PROBABILITY)?.value
        ?.takeIf { it.isFinite() }
        ?.roundToInt()
        ?.coerceIn(0, 100)
      val type = when {
        leadAlert != null -> SharedWeatherType.ALERT
        hour?.rainLevel == RainLevel.LIKELY -> SharedWeatherType.RAIN_WINDOW
        else -> SharedWeatherType.FORECAST
      }
      // Privacy GPS: se la previsione condivisa viene dalla posizione GPS corrente, omettiamo
      // le coordinate nel payload JSON (solo le localita' salvate esplicitamente portano lat/lon a 2 decimali).
      val lat = if (place.isGps) {
        null
      } else {
        (state.latitude ?: place.latitude)
          .takeIf { it.isFinite() && it in -90.0..90.0 }
          ?.let(::round2)
      }
      val lon = if (place.isGps) {
        null
      } else {
        (state.longitude ?: place.longitude)
          .takeIf { it.isFinite() && it in -180.0..180.0 }
          ?.let(::round2)
      }
      val validCoords = lat != null && lon != null && !(lat == 0.0 && lon == 0.0)
      return SharedWeatherPayload(
        type = type,
        place = sanitizeText(placeLabel, MAX_PLACE_CHARS).ifEmpty { "—" },
        lat = if (validCoords) lat else null,
        lon = if (validCoords) lon else null,
        atMillis = state.dataAtMillis ?: nowMillis,
        tempC = (state.weatherBrief?.current?.temperatureC ?: state.temperatureC)?.takeIf { it.isFinite() }?.let(::round1),
        minC = state.minC?.takeIf { it.isFinite() }?.let(::round1),
        maxC = state.maxC?.takeIf { it.isFinite() }?.let(::round1),
        kind = state.weatherBrief?.current?.kind ?: state.kind,
        summary = (leadAlert?.headline ?: leadAlert?.event ?: summary)
          ?.let { sanitizeText(it, MAX_SUMMARY_CHARS) }
          ?.takeIf { it.isNotEmpty() },
        precipPct = pop,
        alertSeverity = leadAlert?.severity?.let { sanitizeText(it, MAX_SEVERITY_CHARS) },
        alertSource = leadAlert?.source?.label,
        alertSentMillis = leadAlert?.sentMillis,
      )
    }

    private fun JsonObject.str(key: String): String? =
      (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content

    private fun JsonObject.int(key: String): Int? =
      (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

    private fun JsonObject.long(key: String): Long? =
      (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull

    private fun JsonObject.double(key: String): Double? =
      (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
  }
}
