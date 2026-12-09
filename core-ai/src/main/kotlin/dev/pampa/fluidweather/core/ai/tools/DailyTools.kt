package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolFreshness
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.pampa.fluidweather.core.model.DailyAggregate
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject

/** I prossimi giorni, uno per riga: l'aggregato condiviso con la pagina del giornaliero. */
class DailyForecastTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "previsione_giorni"
  override val group = ToolGroup.DAILY
  override val description = "I prossimi giorni (max 10): condizione prevalente, minima, massima, probabilita' e quantita' di pioggia, vento massimo, alba e tramonto."
  override val parameters = Schema.obj(Schema.placeParams("giorni" to Schema.int("quanti giorni (1-10)", 1, 10)))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return ToolOutput(ToolPhrases.NO_DATA)
    val ctx = ctx.atPlace(place, snapshot)
    val days = (args.int("giorni") ?: 7).coerceIn(1, 10)
    val today = Instant.ofEpochMilli(ctx.nowMillis).atZone(ctx.zone).toLocalDate()
    val summaries = DailyAggregate.of(snapshot.fused.hours, ctx.zone, place.latitude, place.longitude, today, days)
    if (summaries.isEmpty()) return ToolOutput(ToolPhrases.NO_DATA)
    val u = ctx.units
    val text = ToolText.build {
      line(ToolPhrases.header(ctx, place, snapshot))
      summaries.forEach { day ->
        val parts = mutableListOf<String>()
        parts += TimeFormats.shortDate(day.date, ctx.locale) + (if (day.date == today) " (oggi)" else if (day.date == today.plusDays(1)) " (domani)" else "")
        parts += ctx.kindLabel(day.kind)
        val temperatures = day.hours.mapNotNull { it.value(FusionVariables.TEMPERATURE) }
        if (temperatures.isNotEmpty()) parts += "min ${u.temperature(temperatures.min())} max ${u.temperature(temperatures.max())} (available samples)"
        day.precipitationProbabilityMaxPercent?.let { parts += "pioggia fino a ${it.roundToInt()}%" }
        day.hours.mapNotNull { it.value(FusionVariables.PRECIPITATION) }.takeIf { it.isNotEmpty() }?.let {
          parts += "somma dei soli campioni disponibili (${it.size}/${day.hours.size}): ${u.precipitation(it.sum())}"
        }
        day.windMaxKmh?.let { parts += "vento max ${u.wind(it)}" }
        val sunrise = day.sunriseMillis
        val sunset = day.sunsetMillis
        if (sunrise != null && sunset != null) parts += "sole ${ctx.timeLabel(sunrise)}-${ctx.timeLabel(sunset)}"
        if (day.hours.size < 20) parts += "(${day.hours.size} ore di dati)"
        line(parts.joinToString(" · "))
      }
    }
    val freshness = snapshotFreshness(snapshot, ctx.nowMillis)
    val card = if (freshness.stale == true) {
      null
    } else if (summaries.size == 1) {
      val only = summaries.single()
      val temps = only.hours.mapNotNull { it.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite) }
      WeatherToolCards.weatherDay(
        place = place.label,
        date = only.date,
        condition = ctx.kindLabel(only.kind),
        kind = only.kind,
        minC = temps.minOrNull(),
        maxC = temps.maxOrNull(),
        rainProbabilityPercent = only.precipitationProbabilityMaxPercent,
        open = WeatherCardLinks.open(WeatherCardPage.DAILY, place),
      )
    } else {
      WeatherToolCards.weatherWeek(place.label, summaries, open = WeatherCardLinks.open(WeatherCardPage.DAILY, place)) { kind ->
        ctx.kindLabel(kind)
      }
    }
    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = ToolOutcome.COMPLETED,
        freshness = freshness,
        card = card,
      ),
    )
  }
}

/** Un giorno nelle sue quattro fasce, piu' le ore salienti. */
class DayDetailTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "giorno_dettaglio"
  override val group = ToolGroup.DAILY
  override val description = "Il dettaglio di un giorno (data AAAA-MM-GG, 'oggi' o 'domani'): notte, mattina, pomeriggio, sera, con temperature, pioggia e vento per fascia."
  override val parameters = Schema.obj(Schema.placeParams("data" to Schema.str("AAAA-MM-GG, oppure oggi / domani")), required = listOf("data"))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return ToolOutput(ToolPhrases.NO_DATA)
    val ctx = ctx.atPlace(place, snapshot)
    val today = Instant.ofEpochMilli(ctx.nowMillis).atZone(ctx.zone).toLocalDate()
    val date = when (val raw = args.str("data")?.lowercase()) {
      null, "oggi", "today" -> today
      "domani", "tomorrow" -> today.plusDays(1)
      "dopodomani" -> today.plusDays(2)
      else -> try { LocalDate.parse(raw) } catch (e: DateTimeParseException) { return ToolOutput(ToolFailure.INVALID_DATE.text(ctx)) }
    }
    val day = DailyAggregate.of(snapshot.fused.hours, ctx.zone, place.latitude, place.longitude, date, 1).firstOrNull { it.date == date }
      ?: return ToolOutput("nessun dato per il ${TimeFormats.shortDate(date, ctx.locale)}: fuori dall'orizzonte dei servizi")
    val u = ctx.units
    val temperatures = day.hours.mapNotNull { it.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite) }
    val conditionText = ctx.kindLabel(day.kind)
    val text = ToolText.build {
      line(ToolPhrases.header(ctx, place, snapshot))
      line("giorno", TimeFormats.longDate(date, ctx.locale))
      line("prevalente", conditionText)
      if (temperatures.isNotEmpty()) line("minima / massima dei campioni", "${u.temperature(temperatures.min())} / ${u.temperature(temperatures.max())}")
      DailyAggregate.parts(day, ctx.zone).forEach { part ->
        val label = when (part.part) {
          DailyAggregate.DayPart.NIGHT -> "notte (0-6)"
          DailyAggregate.DayPart.MORNING -> "mattina (6-12)"
          DailyAggregate.DayPart.AFTERNOON -> "pomeriggio (12-18)"
          DailyAggregate.DayPart.EVENING -> "sera (18-24)"
        }
        val bits = mutableListOf<String>()
        bits += ctx.kindLabel(part.kind)
        val partMin = part.minC
        val partMax = part.maxC
        if (partMin != null && partMax != null) bits += "${u.temperature(partMin)}-${u.temperature(partMax)}"
        part.precipitationProbabilityMaxPercent?.let { bits += "pioggia ${it.roundToInt()}%" }
        // No manufactured part total: DailyAggregate may fold missing amounts into zero.
        part.windMaxKmh?.let { bits += "vento ${u.wind(it)}" }
        line(label, bits.joinToString(" · "))
      }
      val wettest = day.hours.maxByOrNull { it.value(FusionVariables.PRECIP_PROBABILITY) ?: 0.0 }
      wettest?.value(FusionVariables.PRECIP_PROBABILITY)?.takeIf { it >= 30 }?.let {
        line("ora piu' a rischio pioggia", "${ctx.timeLabel(wettest.timestampMillis)} (${it.roundToInt()}%)")
      }
      val windiest = day.hours.maxByOrNull { it.value(FusionVariables.WIND_SPEED) ?: 0.0 }
      windiest?.value(FusionVariables.WIND_SPEED)?.let { line("ora piu' ventosa", "${ctx.timeLabel(windiest.timestampMillis)} (${u.wind(it)})") }
      val sunrise = day.sunriseMillis
      val sunset = day.sunsetMillis
      if (sunrise != null && sunset != null) line("alba / tramonto", "${ctx.timeLabel(sunrise)} / ${ctx.timeLabel(sunset)}")
    }
    val freshness = snapshotFreshness(snapshot, ctx.nowMillis)
    val card = if (freshness.stale == true) {
      null
    } else {
      WeatherToolCards.weatherDay(
        place = place.label,
        date = date,
        condition = conditionText,
        kind = day.kind,
        minC = temperatures.minOrNull(),
        maxC = temperatures.maxOrNull(),
        rainProbabilityPercent = day.precipitationProbabilityMaxPercent,
        open = WeatherCardLinks.open(WeatherCardPage.DAILY, place),
      )
    }
    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = ToolOutcome.COMPLETED,
        freshness = freshness,
        card = card,
      ),
    )
  }
}
