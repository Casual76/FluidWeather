package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Args.double
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolFreshness
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.PlaceSearchException
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FUSED_HOUR_MILLIS
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Tool Aria v2.1 (`meteo_agenda`): valuta fino a 8 impegni di calendario in una sola chiamata,
 * deduplicando gli scaricamenti per luogo e dichiarando onestamente lacune o finestre fuori orizzonte.
 */
class AgendaWeatherTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "meteo_agenda"
  override val group = ToolGroup.HOURLY
  override val description = "Valuta il meteo previsto per una lista di impegni in agenda (fino a 8) in una sola chiamata: per ogni evento indica condizione, temperatura, pioggia e vento, deduplicando le richieste per luogo."
  override val parameters = Schema.obj(
    mapOf(
      "eventi" to buildJsonObject {
        put("type", "array")
        put("description", "lista di impegni (max 8) con inizio_iso (ISO-8601), fine_iso opzionale, titolo opzionale, e luogo o lat/lon opzionali")
        put(
          "items",
          Schema.obj(
            mapOf(
              "titolo" to Schema.str("nome breve dell'impegno"),
              "luogo" to Schema.place,
              "lat" to Schema.latitude,
              "lon" to Schema.longitude,
              "inizio_iso" to Schema.str("orario inizio ISO-8601 (es. 2026-06-15T18:00+02:00 o 2026-06-15T18:00)"),
              "fine_iso" to Schema.str("orario fine ISO-8601 opzionale (default +1 ora)"),
            ),
            required = listOf("inizio_iso"),
          ),
        )
      },
    ),
    required = listOf("eventi"),
  )

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val allRawEvents = (args["eventi"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    val rawEvents = allRawEvents.take(MAX_EVENTS)
    if (rawEvents.isEmpty()) {
      return ToolOutput.error("servono uno o piu' impegni nell'array 'eventi'")
    }
    val droppedCount = (allRawEvents.size - rawEvents.size).coerceAtLeast(0)

    val placeCache = LinkedHashMap<String, Pair<ResolvedPlace, WeatherSnapshot?>>()
    var oldestObservedAt: Long? = null
    var anyStale = false
    var succeededCount = 0
    var failedCount = 0

    val lines = mutableListOf<String>()
    lines += "Campioni del MODELLO (non misure); lacune o finestre oltre orizzonte restano sconosciute."

    rawEvents.forEachIndexed { idx, eventObj ->
      val title = sanitizeInlineText(eventObj.str("titolo"), MAX_TITLE_CODE_POINTS) ?: "Impegno ${idx + 1}"
      val startRaw = eventObj.str("inizio_iso")
      if (startRaw == null) {
        lines += "- $title: orario inizio mancante"
        failedCount++
        return@forEachIndexed
      }
      if (parseIsoMillis(startRaw, ctx.zone) == null) {
        val safeStart = sanitizeInlineText(startRaw, 40) ?: "—"
        lines += "- $title: orario non riconosciuto ($safeStart)"
        failedCount++
        return@forEachIndexed
      }
      val placeKey = placeCacheKey(eventObj)
      val cachedEntry = placeCache[placeKey] ?: run {
        val resolved = try {
          resolver.resolveFromArgs(eventObj, ctx.selected)
        } catch (unreachable: PlaceSearchException) {
          lines += "- $title: ${ToolFailure.of(unreachable).text(ctx)}"
          failedCount++
          return@forEachIndexed
        }
        val pair = resolved?.let { it to resolver.snapshot(it) }
        if (pair != null) {
          placeCache[placeKey] = pair
        }
        pair
      }
      if (cachedEntry == null) {
        lines += "- $title: ${ToolPhrases.PLACE_NOT_FOUND}"
        failedCount++
        return@forEachIndexed
      }
      val (place, snapshot) = cachedEntry
      if (snapshot == null) {
        lines += "- $title (${place.label}): ${ToolPhrases.NO_DATA}"
        failedCount++
        return@forEachIndexed
      }
      val localCtx = ctx.atPlace(place, snapshot)
      val startMillis = parseIsoMillis(startRaw, localCtx.zone)
      if (startMillis == null) {
        val safeStart = sanitizeInlineText(startRaw, 40) ?: "—"
        lines += "- $title (${place.label}): orario non riconosciuto ($safeStart)"
        failedCount++
        return@forEachIndexed
      }
      val parsedEnd = eventObj.str("fine_iso")?.let { parseIsoMillis(it, localCtx.zone) }
      val endMillis = if (parsedEnd != null && parsedEnd > startMillis) parsedEnd else startMillis + HOUR_MILLIS

      oldestObservedAt = oldestObservedAt?.let { minOf(it, snapshot.fetchedAtMillis) } ?: snapshot.fetchedAtMillis
      if (DataAge.of(snapshot.fetchedAtMillis, localCtx.nowMillis) != DataFreshness.FRESH) {
        anyStale = true
      }

      val windowHours = snapshot.hoursAt(localCtx.nowMillis).overlapping(startMillis, endMillis).sortedBy { it.timestampMillis }
      val timeSpan = "${localCtx.dayTimeLabel(startMillis)}–${localCtx.timeLabel(endMillis)}"
      if (windowHours.isEmpty()) {
        lines += "- $title · $timeSpan · ${place.label}: nessun dato nell'intervallo (fuori orizzonte)"
        failedCount++
        return@forEachIndexed
      }
      lines += formatEventLine(title, timeSpan, place.label, windowHours, localCtx)
      succeededCount++
    }

    if (droppedCount > 0) {
      lines += "Nota: mostrati i primi $MAX_EVENTS impegni su ${allRawEvents.size} ($droppedCount ignorati)."
    }

    val freshness = oldestObservedAt?.let { ToolFreshness(observedAtMillis = it, stale = anyStale) }
    val outcome = when {
      succeededCount == 0 -> ToolOutcome.ERROR
      failedCount > 0 || droppedCount > 0 -> ToolOutcome.PARTIAL
      else -> ToolOutcome.COMPLETED
    }
    return ToolOutput(
      text = ToolText.limit(lines.joinToString("\n")),
      result = ToolResultDetails(
        outcome = outcome,
        freshness = freshness,
      ),
    )
  }

  private fun formatEventLine(
    title: String,
    timeSpan: String,
    placeLabel: String,
    hours: List<FusedHour>,
    ctx: ToolContext,
  ): String {
    val u = ctx.units
    val temps = hours.mapNotNull { it.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite) }
    val pops = hours.mapNotNull { it.value(FusionVariables.PRECIP_PROBABILITY)?.takeIf(Double::isFinite) }
    val mms = hours.mapNotNull { it.value(FusionVariables.PRECIPITATION)?.takeIf(Double::isFinite) }
    val winds = hours.mapNotNull { it.value(FusionVariables.WIND_SPEED)?.takeIf(Double::isFinite) }
    val dominantKind = hours.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key

    val parts = mutableListOf<String>()
    if (dominantKind != null) parts += ctx.kindLabel(dominantKind)
    if (temps.isNotEmpty()) {
      val minT = temps.min()
      val maxT = temps.max()
      parts += if (maxT - minT >= 1.5) "${u.temperature(minT)}–${u.temperature(maxT)}" else u.temperature(temps.average())
    }
    val maxPop = pops.maxOrNull()
    val sumMm = mms.takeIf { it.isNotEmpty() }?.sum()
    when {
      maxPop != null && sumMm != null && sumMm >= 0.1 -> parts += "pioggia fino a ${maxPop.roundToInt()}% (~${u.precipitation(sumMm)})"
      maxPop != null -> parts += "pioggia max ${maxPop.roundToInt()}%"
      sumMm != null -> parts += "pioggia ~${u.precipitation(sumMm)}"
      else -> parts += "pioggia sconosciuta"
    }
    winds.maxOrNull()?.let { parts += "vento max ${u.wind(it)}" }
    return "- $title · $timeSpan · $placeLabel: ${parts.joinToString(" · ")}"
  }

  companion object {
    const val MAX_EVENTS: Int = 8

    /**
     * La chiave di un luogo dentro una chiamata: le stesse coordinate (a 4 decimali) o lo stesso nome si cercano e si
     * scaricano una volta sola. La usa anche `meteo_viaggio` (2c-4b), con lo stesso budget di luoghi per chiamata.
     */
    internal fun placeCacheKey(eventObj: JsonObject): String {
      val hasLat = "lat" in eventObj
      val hasLon = "lon" in eventObj
      if (hasLat || hasLon) {
        val lat = eventObj.double("lat")
        val lon = eventObj.double("lon")
        if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) {
          return "coord:%.4f:%.4f".format(java.util.Locale.ROOT, lat, lon)
        }
        return "coord-raw:${eventObj["lat"]}:${eventObj["lon"]}:${eventObj.str("luogo")?.lowercase().orEmpty()}"
      }
      return "q:${eventObj.str("luogo")?.lowercase().orEmpty()}"
    }

    private const val MAX_TITLE_CODE_POINTS: Int = 60
    private const val HOUR_MILLIS: Long = 3_600_000L
    private val CONTROL_AND_FORMAT = Regex("[\\p{Cc}\\p{Cf}]")
    private val LINE_WHITESPACE = Regex("[\\r\\n\\t]+")
    private val MULTI_SPACE = Regex("\\s+")

    internal fun sanitizeInlineText(raw: String?, maxCodePoints: Int): String? {
      if (raw == null) return null
      val cleaned = raw
        .replace(LINE_WHITESPACE, " ")
        .replace(CONTROL_AND_FORMAT, "")
        .replace(MULTI_SPACE, " ")
        .trim()
      if (cleaned.isEmpty()) return null
      if (cleaned.codePointCount(0, cleaned.length) <= maxCodePoints) return cleaned
      val endOffset = cleaned.offsetByCodePoints(0, maxCodePoints)
      return cleaned.substring(0, endOffset).trimEnd()
    }

    internal fun parseIsoMillis(raw: String, zone: ZoneId): Long? {
      val clean = raw.trim()
      if (clean.isEmpty()) return null
      runCatching { return Instant.parse(clean).toEpochMilli() }
      runCatching { return OffsetDateTime.parse(clean).toInstant().toEpochMilli() }
      runCatching { return LocalDateTime.parse(clean).atZone(zone).toInstant().toEpochMilli() }
      return null
    }
  }
}

/**
 * Tool deterministico Aria v2.1 (`cosa_porto`): lista oggettiva di cosa portare/indossare su una
 * finestra oraria o un giorno, usando le stesse soglie dei chip decisionali della Home (zero
 * invenzioni su variabili mancanti).
 */
class WhatToPackTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "cosa_porto"
  override val group = ToolGroup.HOURLY
  override val description = "Consigli deterministici su cosa portare e come vestirsi (ombrello, strati, antivento, protezione UV, afa) per le prossime ore o un giorno."
  override val parameters = Schema.obj(
    Schema.placeParams(
      "ore" to Schema.int("orizzonte in ore da adesso (1-48, default 12; ignorato se 'data' e' specificata)", 1, 48),
      "data" to Schema.str("giorno opzionale: 'oggi', 'domani' o AAAA-MM-GG"),
    ),
  )

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected)
      ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return ToolOutput(ToolPhrases.NO_DATA)
    val localCtx = ctx.atPlace(place, snapshot)

    val today = Instant.ofEpochMilli(localCtx.nowMillis).atZone(localCtx.zone).toLocalDate()
    val dateArg = args.str("data")
    val hours: List<FusedHour>
    val windowDescription: String
    if (dateArg != null) {
      val targetDate = when (dateArg.lowercase()) {
        "oggi", "today" -> today
        "domani", "tomorrow" -> today.plusDays(1)
        "dopodomani" -> today.plusDays(2)
        else -> try {
          LocalDate.parse(dateArg)
        } catch (_: DateTimeParseException) {
          return ToolOutput.error(ToolFailure.INVALID_DATE.text(localCtx))
        }
      }
      hours = snapshot.hoursAt(localCtx.nowMillis).filter {
        val sameDay = Instant.ofEpochMilli(it.timestampMillis).atZone(localCtx.zone).toLocalDate() == targetDate
        if (targetDate == today) sameDay && it.timestampMillis + FUSED_HOUR_MILLIS > localCtx.nowMillis else sameDay
      }.sortedBy { it.timestampMillis }
      windowDescription = targetDate.toString()
    } else {
      val horizon = (args.int("ore") ?: 12).coerceIn(1, 48)
      val end = localCtx.nowMillis + horizon * 3_600_000L
      hours = snapshot.hoursAt(localCtx.nowMillis).overlapping(localCtx.nowMillis, end).sortedBy { it.timestampMillis }
      windowDescription = "prossime $horizon ore"
    }

    if (hours.isEmpty()) return ToolOutput(ToolPhrases.NO_DATA)

    val u = localCtx.units
    val checklist = evaluateChecklist(hours, u.units.temperature)
    val text = ToolText.build {
      line(ToolPhrases.header(localCtx, place, snapshot))
      line("finestra", "$windowDescription (${hours.size} ore di campioni)")
      if (checklist.minApparentC != null && checklist.maxApparentC != null) {
        val tempLabel = if (checklist.usedRawTempFallback) "temperatura (percepita non disponibile in tutte le ore)" else "temperatura percepita"
        line(tempLabel, "${u.temperature(checklist.minApparentC)} – ${u.temperature(checklist.maxApparentC)}")
      }
      checklist.maxPop?.let { line("pioggia max", "${it.roundToInt()}%") }
      checklist.maxGustKmh?.let { line("raffiche max", u.wind(it)) }
      checklist.maxUv?.let { line("UV max", "${it.roundToInt()}") }
      if (checklist.items.isEmpty()) {
        line("da portare", "niente di particolare: condizioni miti e asciutte nei campioni disponibili")
      } else {
        line("da portare", checklist.items.joinToString("; "))
      }
      if (checklist.missingNotes.isNotEmpty()) {
        line("dati assenti", checklist.missingNotes.joinToString(", "))
      }
    }

    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = if (checklist.missingNotes.isNotEmpty()) ToolOutcome.PARTIAL else ToolOutcome.COMPLETED,
        freshness = snapshotFreshness(snapshot, localCtx.nowMillis),
      ),
    )
  }

  internal data class PackingChecklist(
    val items: List<String>,
    val missingNotes: List<String>,
    val minApparentC: Double?,
    val maxApparentC: Double?,
    val usedRawTempFallback: Boolean,
    val maxPop: Double?,
    val maxGustKmh: Double?,
    val maxUv: Double?,
  )

  companion object {
    internal fun evaluateChecklist(
      hours: List<FusedHour>,
      tempUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
    ): PackingChecklist {
      val items = mutableListOf<String>()
      val missing = mutableListOf<String>()

      val pops = hours.mapNotNull { it.value(FusionVariables.PRECIP_PROBABILITY)?.takeIf(Double::isFinite) }
      val maxPop = pops.maxOrNull()
      val rain = hours.map { it.rainLevel }
      when {
        RainLevel.LIKELY in rain -> items += "ombrello o giacca antipioggia"
        RainLevel.POSSIBLE in rain -> items += "ombrello pieghevole di scorta (pioggia possibile)"
        rain.all { it == RainLevel.UNKNOWN } -> missing += "precipitazioni"
      }

      var usedRawFallback = false
      val apparents = hours.mapNotNull { h ->
        val t = h.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite) ?: return@mapNotNull null
        val rh = h.value(FusionVariables.HUMIDITY)?.takeIf(Double::isFinite)
        val w = h.value(FusionVariables.WIND_SPEED)?.takeIf(Double::isFinite)
        val apparent = if (rh != null && w != null) ApparentTemperature.celsius(t, rh, w).takeIf(Double::isFinite) else null
        if (apparent != null) {
          apparent
        } else {
          usedRawFallback = true
          t
        }
      }
      val minApp = apparents.minOrNull()
      val maxApp = apparents.maxOrNull()
      if (minApp != null && maxApp != null) {
        when {
          minApp <= 5.0 -> items += "cappotto pesante"
          minApp <= 10.0 -> items += "giacca calda"
          minApp <= 16.0 -> items += "giacca leggera o felpa"
        }
        val swingC = maxApp - minApp
        if (swingC >= 8.0) {
          val swingValue = if (tempUnit == TemperatureUnit.FAHRENHEIT) (swingC * 9.0 / 5.0).roundToInt() else swingC.roundToInt()
          val swingSymbol = if (tempUnit == TemperatureUnit.FAHRENHEIT) "°F" else "°C"
          items += "abbigliamento a strati (escursione $swingValue$swingSymbol)"
        }
        if (maxApp >= 31.0) {
          items += "acqua e abiti leggeri traspiranti (afa)"
        }
      } else {
        missing += "temperatura"
      }

      val winds = hours.mapNotNull { it.value(FusionVariables.WIND_SPEED)?.takeIf(Double::isFinite) }
      val gusts = hours.mapNotNull { it.value(FusionVariables.WIND_GUST)?.takeIf(Double::isFinite) }
      val maxWind = winds.maxOrNull()
      val maxGust = gusts.maxOrNull()
      when {
        (maxGust != null && maxGust >= 45.0) || (maxWind != null && maxWind >= 30.0) -> items += "giacca antivento"
        maxWind == null && maxGust == null -> missing += "vento"
      }

      val uvs = hours.mapNotNull { it.value(FusionVariables.UV_INDEX)?.takeIf { it.isFinite() && it >= 0.0 } }
      val maxUv = uvs.maxOrNull()
      when {
        maxUv != null && maxUv >= 6.0 -> items += "crema solare e occhiali da sole (UV alto)"
        maxUv != null && maxUv >= 3.0 -> items += "occhiali da sole"
        maxUv == null -> missing += "indice UV"
      }

      return PackingChecklist(
        items = items,
        missingNotes = missing,
        minApparentC = minApp,
        maxApparentC = maxApp,
        usedRawTempFallback = usedRawFallback,
        maxPop = maxPop,
        maxGustKmh = maxGust,
        maxUv = maxUv,
      )
    }
  }
}
