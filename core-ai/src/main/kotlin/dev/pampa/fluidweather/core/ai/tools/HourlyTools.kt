package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolFreshness
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.grounding.SharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.ai.grounding.sharedWeatherFactsOutcome
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.list
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.compassPoint
import dev.pampa.fluidweather.strings.dewPointLabelRes
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.uvLabelRes
import dev.pampa.fluidweather.strings.visibilityLabelRes
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject

/** Le frasi comuni ai tool sulle ore fuse: "il posto non c'e'", "i provider non hanno risposto". */
internal object ToolPhrases {
  const val PLACE_NOT_FOUND = "errore: localita' non trovata"
  const val NO_DATA = "nessun dato: i servizi meteo non hanno ancora risposto per questo posto"

  fun header(ctx: ToolContext, place: dev.pampa.fluidweather.core.ai.data.ResolvedPlace, snapshot: WeatherSnapshot): String {
    val ageMin = ((ctx.nowMillis - snapshot.fetchedAtMillis) / 60_000.0).roundToInt().coerceAtLeast(0)
    val providers = snapshot.fetches.filter { it.ok }.joinToString { it.providerId }
    return if (ctx.locale.language == "it") "Luogo: ${place.label}; dati di $ageMin min fa; fonti: $providers. Campioni del MODELLO, non misure; risoluzione sorgente sconosciuta, campioni mancanti sconosciuti; fuso ${ctx.zone.id}."
    else "Place: ${place.label}; data $ageMin min old; sources: $providers. MODEL samples, not measurements; unknown source resolution, missing samples unknown; zone ${ctx.zone.id}."
  }
}

internal fun FusedHour.value(variable: String): Double? = values[variable]?.value

internal fun ToolContext.kindLabel(kind: dev.pampa.fluidweather.core.model.WeatherKind?): String =
  kind?.labelRes()?.let { res ->
    kotlin.runCatching { string(res) }.getOrElse { kind.name.lowercase().replace('_', ' ') }
  } ?: "—"

internal fun ToolContext.timeLabel(millis: Long): String = TimeFormats.time(millis, zone, locale)
internal fun ToolContext.dayTimeLabel(millis: Long): String = TimeFormats.dayTime(millis, zone, locale)

/** Le condizioni di adesso, tutte insieme: l'equivalente della testata piu' il widget dei dettagli. */
class NowTool internal constructor(
  private val resolver: WeatherPlaceResolver,
  private val sharedFacts: suspend (ResolvedPlace, ToolContext) -> SharedWeatherFactsOutcome,
) : WeatherTool() {
  constructor(resolver: WeatherPlaceResolver) : this(
    resolver = resolver,
    sharedFacts = { place, ctx -> sharedWeatherFactsOutcome(place, resolver, ctx) },
  )

  override val name = "adesso"
  override val group = ToolGroup.HOURLY
  override val description = "Le condizioni di adesso: temperatura, percepita, umidita', vento, pressione, nuvole, UV, visibilita', pioggia prevista in quest'ora."
  override val parameters = Schema.obj(Schema.placeParams())

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return ToolOutput(ToolPhrases.NO_DATA)
    val ctx = ctx.atPlace(place, snapshot)
    val shared = sharedFacts(place, ctx)
    if (shared.invalidated) {
      return ToolOutput(
        text = shared.text,
        result = ToolResultDetails(outcome = ToolOutcome.UNCERTAIN),
      )
    }
    val hour = snapshot.fused.nearestHour(ctx.nowMillis)?.first
      ?.takeIf { abs(it.timestampMillis - ctx.nowMillis) <= 90 * 60_000L } ?: return ToolOutput(ToolPhrases.NO_DATA)
    val u = ctx.units
    val t = hour.value(FusionVariables.TEMPERATURE)
    val rh = hour.value(FusionVariables.HUMIDITY)
    val wind = hour.value(FusionVariables.WIND_SPEED)
    val dew = hour.value(FusionVariables.DEW_POINT)
    val feelsLike = if (t != null && rh != null && wind != null) ApparentTemperature.celsius(t, rh, wind) else null
    // Pioggia, condizione, raffiche e UV valgono per l'ora in corso, le altre variabili per l'istante piu' vicino.
    val rainHour = snapshot.hoursAt(ctx.nowMillis).hourContaining(ctx.nowMillis)
    val rainProb = rainHour?.value(FusionVariables.PRECIP_PROBABILITY)
    val conditionText = ctx.kindLabel(rainHour?.kind)
    val text = ToolText.build {
      line(ToolPhrases.header(ctx, place, snapshot))
      if (shared.text.isNotBlank()) line(shared.text)
      line("ora di riferimento del modello (non misura attuale)", ctx.timeLabel(hour.timestampMillis))
      line("condizione", conditionText)
      line("temperatura", t?.let { u.temperature(it) })
      if (feelsLike != null) line("percepita", u.temperature(feelsLike))
      line("umidita'", rh?.let { "${it.roundToInt()}%" })
      line("punto di rugiada", dew?.let { "${u.temperature(it)} (${ctx.string(dewPointLabelRes(it))})" })
      val direction = hour.windDirectionDeg
      line(
        "vento",
        wind?.let { w ->
          val from = direction?.let { " da ${compassPoint(ctx.resources, it)} (${it.roundToInt()}°)" } ?: ""
          val gust = rainHour?.value(FusionVariables.WIND_GUST)?.let { ", raffiche ${u.wind(it)}" } ?: ""
          "${u.wind(w)}$from$gust"
        },
      )
      line("pressione (livello del mare)", hour.value(FusionVariables.PRESSURE_MSL)?.let { u.pressure(it, 1) })
      line("nuvole", hour.value(FusionVariables.CLOUD_COVER)?.let { "${it.roundToInt()}%" })
      line("indice UV", rainHour?.value(FusionVariables.UV_INDEX)?.let { "${it.roundToInt()} (${ctx.string(uvLabelRes(it))})" })
      line("visibilita'", hour.value(FusionVariables.VISIBILITY)?.let { "${u.visibilityMeters(it)} (${ctx.string(visibilityLabelRes(it))})" })
      line("probabilita' di pioggia in quest'ora", rainProb?.let { "${it.roundToInt()}%" })
      line("pioggia prevista in quest'ora", rainHour?.value(FusionVariables.PRECIPITATION)?.let { u.precipitation(it) })
      val weights = snapshot.fused.providerWeights.entries.sortedByDescending { it.value }.take(3)
      if (weights.isNotEmpty()) line("servizi con piu' peso", weights.joinToString(", ") { "${it.key} ${(it.value * 100).roundToInt()}%" })
    }
    val freshness = snapshotFreshness(snapshot, ctx.nowMillis)
    val card = if (freshness.stale == true) {
      null
    } else {
      WeatherToolCards.weatherNow(
        place = place.label,
        condition = conditionText,
        kind = rainHour?.kind,
        temperatureC = t,
        observedAtMillis = hour.timestampMillis,
        zone = ctx.zone,
        feelsLikeC = feelsLike,
        rainProbabilityPercent = rainProb,
        // R36 · FW-05: «adesso» e' la testata della Home.
        open = WeatherCardLinks.open(WeatherCardPage.HOME, place),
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

/** Ora per ora: le variabili chieste, sulle prossime ore, con passo che cresce se la finestra e' lunga. */
class HourlyForecastTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "previsione_oraria"
  override val group = ToolGroup.HOURLY
  override val description = "Previsione ora per ora da 'da_ore' a 'a_ore' ore da adesso (max 48): condizione, temperatura, pioggia, vento; altre variabili su richiesta."
  override val parameters = Schema.obj(
    Schema.placeParams(
      "da_ore" to Schema.int("prima ora (0 = adesso)", 0, 240),
      "a_ore" to Schema.int("ultima ora inclusa", 1, 240),
      "variabili" to Schema.strArray("variabili extra", VARIABLES.keys.toList()),
    ),
  )

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return ToolOutput(ToolPhrases.NO_DATA)
    val ctx = ctx.atPlace(place, snapshot)
    val from = (args.int("da_ore") ?: 0).coerceIn(0, 240)
    val to = (args.int("a_ore") ?: (from + 12)).coerceIn(from + 1, 240)
    val extra = args.list("variabili").mapNotNull { VARIABLES[it] }
    val start = ctx.nowMillis + from * 3_600_000L
    val end = ctx.nowMillis + to * 3_600_000L
    val hours = snapshot.hoursAt(ctx.nowMillis).overlapping(start, end).sortedBy { it.timestampMillis }
    if (hours.isEmpty()) return ToolOutput("nessuna ora fusa nell'intervallo (orizzonte dei servizi: ${(snapshot.fused.hours.maxOfOrNull { it.timestampMillis }?.let { (it - ctx.nowMillis) / 3_600_000 } ?: 0)} h)")
    val step = when {
      hours.size <= 24 -> 1
      hours.size <= 48 -> 2
      else -> 3
    }
    val sampled = hours.filterIndexed { index, _ -> index % step == 0 }
    val u = ctx.units
    val text = ToolText.build {
      line(ToolPhrases.header(ctx, place, snapshot))
      if (step > 1) line("(una riga ogni $step ore)")
      sampled.forEach { hour ->
        val parts = mutableListOf<String>()
        parts += ctx.dayTimeLabel(hour.timestampMillis)
        parts += ctx.kindLabel(hour.kind)
        hour.value(FusionVariables.TEMPERATURE)?.let { parts += u.temperature(it) }
        hour.value(FusionVariables.PRECIP_PROBABILITY)?.let { parts += "pioggia ${it.roundToInt()}%" }
        hour.value(FusionVariables.PRECIPITATION)?.takeIf { it >= 0.05 }?.let { parts += u.precipitation(it) }
        hour.value(FusionVariables.WIND_SPEED)?.let { w ->
          val dir = hour.windDirectionDeg?.let { " ${compassPoint(ctx.resources, it)}" } ?: ""
          parts += "vento ${u.wind(w)}$dir"
        }
        extra.forEach { variable ->
          hour.value(variable)?.let { value -> parts += "${labelOf(variable)} ${format(ctx, variable, value)}" }
        }
        line(parts.joinToString(" · "))
      }
    }
    val freshness = snapshotFreshness(snapshot, ctx.nowMillis)
    val card = if (freshness.stale == true) {
      null
    } else {
      WeatherToolCards.weatherHours(place.label, sampled, ctx.zone, open = WeatherCardLinks.open(WeatherCardPage.HOURLY, place))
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

  private fun labelOf(variable: String): String = VARIABLES.entries.first { it.value == variable }.key

  private fun format(ctx: ToolContext, variable: String, value: Double): String = when (variable) {
    FusionVariables.HUMIDITY, FusionVariables.CLOUD_COVER -> "${value.roundToInt()}%"
    FusionVariables.DEW_POINT -> ctx.units.temperature(value)
    FusionVariables.PRESSURE_MSL -> ctx.units.pressure(value, 1)
    FusionVariables.UV_INDEX -> value.roundToInt().toString()
    FusionVariables.VISIBILITY -> ctx.units.visibilityMeters(value)
    FusionVariables.WIND_GUST -> ctx.units.wind(value)
    else -> value.toString()
  }

  companion object {
    val VARIABLES = linkedMapOf(
      "umidita" to FusionVariables.HUMIDITY,
      "rugiada" to FusionVariables.DEW_POINT,
      "pressione" to FusionVariables.PRESSURE_MSL,
      "nuvole" to FusionVariables.CLOUD_COVER,
      "uv" to FusionVariables.UV_INDEX,
      "visibilita" to FusionVariables.VISIBILITY,
      "raffiche" to FusionVariables.WIND_GUST,
    )
  }
}
