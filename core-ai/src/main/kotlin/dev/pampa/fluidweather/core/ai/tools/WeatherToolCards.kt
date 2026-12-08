package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.pampa.fluidweather.core.model.DaySummary
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.WeatherKind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Costruttori puri e validati delle 6 schede `ToolCard` v1 esposte da FluidWeather ad Aria
 * (`weather/now`, `weather/hours`, `weather/day`, `weather/week`, `weather/alert`, `places/place`).
 *
 * Ogni scheda passa sempre da [ToolCard.validated]: se manca un dato obbligatorio o un valore e'
 * fuori intervallo la proposta viene omessa (`null`) e resta il testo dello strumento.
 */
object WeatherToolCards {

  private val TIME_HH_MM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
  private val ISO_DATE: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
  private val ISO_OFFSET_DT: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
  private val CONTROL_AND_FORMAT_CHARS = Regex("[\\p{Cc}\\p{Cf}]+")
  private val MULTI_SPACE = Regex("\\s+")

  /** Traduce [WeatherKind] nel vocabolario canonico `conditionCode` di `ToolCard` v1. */
  fun conditionCode(kind: WeatherKind?): String? = when (kind) {
    WeatherKind.CLEAR, WeatherKind.MOSTLY_CLEAR -> "clear"
    WeatherKind.PARTLY_CLOUDY -> "partly_cloudy"
    WeatherKind.CLOUDY -> "cloudy"
    WeatherKind.FOG -> "fog"
    WeatherKind.DRIZZLE -> "drizzle"
    WeatherKind.RAIN -> "rain"
    WeatherKind.HEAVY_RAIN -> "heavy_rain"
    WeatherKind.SLEET -> "sleet"
    WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> "snow"
    WeatherKind.THUNDERSTORM -> "thunderstorm"
    WeatherKind.UNKNOWN, null -> null
  }

  /** Normalizza severita' NWS / Meteoalarm / CAP nel vocabolario `ToolCard` v1 (`minor|moderate|severe|extreme`). */
  fun alertSeverity(raw: String?): String? {
    val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
    return when {
      value == "extreme" || value == "red" || value == "rosso" || value == "4" -> "extreme"
      value == "severe" || value == "orange" || value == "arancione" || value == "3" -> "severe"
      value == "moderate" || value == "yellow" || value == "giallo" || value == "2" -> "moderate"
      value == "minor" || value == "green" || value == "verde" || value == "1" -> "minor"
      else -> null
    }
  }

  private fun severityRank(canonical: String): Int = when (canonical) {
    "extreme" -> 4
    "severe" -> 3
    "moderate" -> 2
    "minor" -> 1
    else -> 0
  }

  internal fun cleanText(raw: String?, maxChars: Int): String? {
    if (raw == null || maxChars <= 0) return null
    val cleaned = raw.replace(CONTROL_AND_FORMAT_CHARS, " ").replace(MULTI_SPACE, " ").trim()
    if (cleaned.isEmpty()) return null
    if (cleaned.length <= maxChars) return cleaned
    var end = maxChars
    if (end > 0 && cleaned[end - 1].isHighSurrogate()) end--
    if (end <= 0) return null
    return cleaned.substring(0, end).trimEnd().takeIf { it.isNotEmpty() }
  }

  private fun validTemp(value: Double?): Double? =
    value?.takeIf { it.isFinite() && it in -100.0..70.0 }?.let { (it * 10.0).roundToInt() / 10.0 }

  private fun validRainProb(value: Double?): Int? =
    value?.takeIf { it.isFinite() }?.roundToInt()?.takeIf { it in 0..100 }

  private fun formatTime(millis: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(TIME_HH_MM)

  private fun formatOffsetDateTime(millis: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(millis).atZone(zone).toOffsetDateTime()
      .truncatedTo(ChronoUnit.MINUTES)
      .format(ISO_OFFSET_DT)

  /** Scheda `weather/now` v1 per `adesso`. */
  fun weatherNow(
    place: String,
    condition: String,
    kind: WeatherKind?,
    temperatureC: Double?,
    observedAtMillis: Long,
    zone: ZoneId,
    feelsLikeC: Double? = null,
    rainProbabilityPercent: Double? = null,
  ): ToolCard? {
    val cleanPlace = cleanText(place, 120) ?: return null
    val cleanCond = cleanText(condition, 80) ?: return null
    val code = conditionCode(kind) ?: return null
    val temp = validTemp(temperatureC) ?: return null
    val observedAt = formatTime(observedAtMillis, zone)
    val feels = validTemp(feelsLikeC)
    val rain = validRainProb(rainProbabilityPercent)
    return ToolCard(
      domain = "weather",
      view = "now",
      version = 1,
      fields = buildJsonObject {
        put("place", cleanPlace)
        put("condition", cleanCond)
        put("conditionCode", code)
        put("temperatureC", temp)
        put("observedAt", observedAt)
        if (feels != null) put("feelsLikeC", feels)
        if (rain != null) put("rainProbability", rain)
      },
      open = null,
    ).validated()
  }

  /** Scheda `weather/hours` v1 per `previsione_oraria` e `pioggia_prossime_ore`. */
  fun weatherHours(
    place: String,
    hours: List<FusedHour>,
    zone: ZoneId,
  ): ToolCard? {
    val cleanPlace = cleanText(place, 120) ?: return null
    val entries = hours.mapNotNull { hour ->
      val code = conditionCode(hour.kind) ?: return@mapNotNull null
      val temp = validTemp(hour.value(FusionVariables.TEMPERATURE)) ?: return@mapNotNull null
      val rain = validRainProb(hour.value(FusionVariables.PRECIP_PROBABILITY))
      buildJsonObject {
        put("time", formatTime(hour.timestampMillis, zone))
        put("conditionCode", code)
        put("temperatureC", temp)
        if (rain != null) put("rainProbability", rain)
      }
    }.take(24)
    if (entries.size < 2) return null
    return ToolCard(
      domain = "weather",
      view = "hours",
      version = 1,
      fields = buildJsonObject {
        put("place", cleanPlace)
        put("hours", buildJsonArray { entries.forEach { add(it) } })
      },
      open = null,
    ).validated()
  }

  /** Scheda `weather/day` v1 per `giorno_dettaglio` e `previsione_giorni` (1 giorno). */
  fun weatherDay(
    place: String,
    date: LocalDate,
    condition: String,
    kind: WeatherKind?,
    minC: Double?,
    maxC: Double?,
    rainProbabilityPercent: Double?,
  ): ToolCard? {
    val cleanPlace = cleanText(place, 120) ?: return null
    val cleanCond = cleanText(condition, 80) ?: return null
    if (date.year !in 1..9999) return null
    val code = conditionCode(kind)
    val lo = validTemp(minC)
    val hi = validTemp(maxC)
    val rain = validRainProb(rainProbabilityPercent)
    return ToolCard(
      domain = "weather",
      view = "day",
      version = 1,
      fields = buildJsonObject {
        put("place", cleanPlace)
        put("date", date.format(ISO_DATE))
        put("condition", cleanCond)
        if (code != null) put("conditionCode", code)
        if (lo != null && hi != null && lo <= hi) {
          put("minC", lo)
          put("maxC", hi)
        } else {
          if (lo != null && hi == null) put("minC", lo)
          if (hi != null && lo == null) put("maxC", hi)
        }
        if (rain != null) put("rainProbability", rain)
      },
      open = null,
    ).validated()
  }

  /** Scheda `weather/week` v1 per `previsione_giorni` (2..10 giorni). */
  fun weatherWeek(
    place: String,
    days: List<DaySummary>,
    conditionLabel: (WeatherKind?) -> String,
  ): ToolCard? {
    val cleanPlace = cleanText(place, 120) ?: return null
    val entries = days.mapNotNull { day ->
      if (day.date.year !in 1..9999) return@mapNotNull null
      val code = conditionCode(day.kind) ?: return@mapNotNull null
      val cond = cleanText(conditionLabel(day.kind), 80) ?: return@mapNotNull null
      val lo = validTemp(day.minC) ?: return@mapNotNull null
      val hi = validTemp(day.maxC) ?: return@mapNotNull null
      if (lo > hi) return@mapNotNull null
      val rain = validRainProb(day.precipitationProbabilityMaxPercent)
      buildJsonObject {
        put("date", day.date.format(ISO_DATE))
        put("condition", cond)
        put("conditionCode", code)
        put("minC", lo)
        put("maxC", hi)
        if (rain != null) put("rainProbability", rain)
      }
    }.take(10)
    if (entries.size < 2) return null
    return ToolCard(
      domain = "weather",
      view = "week",
      version = 1,
      fields = buildJsonObject {
        put("place", cleanPlace)
        put("days", buildJsonArray { entries.forEach { add(it) } })
      },
      open = null,
    ).validated()
  }

  /** Scheda `weather/alert` v1 per `allerte_ufficiali` (sceglie l'allerta attiva piu' grave). */
  fun weatherAlert(
    place: String,
    alerts: List<OfficialAlert>,
    zone: ZoneId,
  ): ToolCard? {
    val cleanPlace = cleanText(place, 120) ?: return null
    val ranked = alerts.mapNotNull { alert ->
      val severity = alertSeverity(alert.severity) ?: return@mapNotNull null
      val event = cleanText(alert.event, 160) ?: return@mapNotNull null
      val source = cleanText(alert.sender?.takeIf { it.isNotBlank() }?.let { "${alert.source.label} · $it" } ?: alert.source.label, 120)
        ?: return@mapNotNull null
      Triple(severityRank(severity), alert, Triple(event, severity, source))
    }.maxByOrNull { it.first } ?: return null
    val (_, alert, core) = ranked
    val (event, severity, source) = core
    val area = cleanText(alert.areaDescription, 160)
    val from = alert.onsetMillis?.let { formatOffsetDateTime(it, zone) }
    val to = alert.expiresMillis?.let { formatOffsetDateTime(it, zone) }
    return ToolCard(
      domain = "weather",
      view = "alert",
      version = 1,
      fields = buildJsonObject {
        put("place", cleanPlace)
        put("event", event)
        put("severity", severity)
        put("source", source)
        if (from != null) put("from", from)
        if (to != null) put("to", to)
        if (area != null) put("area", area)
      },
      open = null,
    ).validated()
  }

  /** Scheda `places/place` v1 per `cerca_luogo` e `salva_luogo` (coordinate grezze prima del testo). */
  fun placesPlace(
    name: String,
    latitude: Double,
    longitude: Double,
    region: String? = null,
  ): ToolCard? {
    val cleanName = cleanText(name, 120) ?: return null
    if (!latitude.isFinite() || latitude !in -90.0..90.0) return null
    if (!longitude.isFinite() || longitude !in -180.0..180.0) return null
    val cleanRegion = cleanText(region, 120)
    return ToolCard(
      domain = "places",
      view = "place",
      version = 1,
      fields = buildJsonObject {
        put("name", cleanName)
        put("latitude", latitude)
        put("longitude", longitude)
        if (cleanRegion != null) put("region", cleanRegion)
      },
      open = null,
    ).validated()
  }
}
