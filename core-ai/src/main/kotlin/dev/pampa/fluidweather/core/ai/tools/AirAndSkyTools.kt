package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.Twilight
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject

/** Qualita' dell'aria e pollini, adesso e nelle prossime ore. */
class AirQualityTool(private val resolver: PlaceResolver) : WeatherTool() {
  override val name = "qualita_aria"
  override val group = ToolGroup.AIR
  override val description = "Qualita' dell'aria (indice europeo EAQI): fascia, inquinante dominante, inquinanti con sotto-indice, pollini (Europa), andamento nelle prossime ore."
  override val parameters = Schema.obj(Schema.placeParams())

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolPhrases.PLACE_NOT_FOUND
    val air = runCatching { ctx.sources.airQualityClient.now(place.latitude, place.longitude) }.getOrNull()
      ?: return "qualita' dell'aria non disponibile per ${place.label}"
    val local = resolver.contextAt(place, ctx)
    return ToolText.build {
      line("luogo", place.label)
      line("fuso orario", local.zone.id)
      line("indice EAQI", "${air.europeanAqi} (${ctx.string(air.band.labelRes())})")
      line("inquinante dominante", air.dominantPollutant?.let { d -> "$d" + (air.dominantValue?.let { " ${"%.0f".format(ctx.locale, it)} µg/m³" } ?: "") })
      if (air.pollutants.isNotEmpty()) {
        line("inquinanti", air.pollutants.joinToString(", ") { "${it.name} ${"%.0f".format(ctx.locale, it.valueUgm3)} µg/m³ (indice ${it.subIndex.roundToInt()}, ${ctx.string(it.band.labelRes())})" })
      }
      air.pollen?.takeIf { it.any }?.let { pollen ->
        val parts = listOfNotNull(
          pollen.alder?.let { "ontano ${it.roundToInt()}" },
          pollen.birch?.let { "betulla ${it.roundToInt()}" },
          pollen.grass?.let { "graminacee ${it.roundToInt()}" },
          pollen.olive?.let { "olivo ${it.roundToInt()}" },
          pollen.ragweed?.let { "ambrosia ${it.roundToInt()}" },
        )
        line("pollini (granuli/m³)", parts.joinToString(", "))
      } ?: line("pollini", "non disponibili qui (solo Europa)")
      val forecast = air.forecast.filter { it.timestampMillis > ctx.nowMillis }.take(12)
      if (forecast.isNotEmpty()) {
        val worst = forecast.maxBy { it.europeanAqi }
        val best = forecast.minBy { it.europeanAqi }
        line("prossime 12 ore", "da ${best.europeanAqi} (${local.timeLabel(best.timestampMillis)}) a ${worst.europeanAqi} (${local.timeLabel(worst.timestampMillis)})")
      }
    }
  }
}

private fun ToolContext.parseDate(raw: String?): LocalDate? {
  val today = today()
  return when (raw?.lowercase()) {
    null, "", "oggi", "today" -> today
    "domani", "tomorrow" -> today.plusDays(1)
    "ieri", "yesterday" -> today.minusDays(1)
    else -> try { LocalDate.parse(raw) } catch (e: DateTimeParseException) { null }
  }
}

/** Il sole di un giorno: alba, tramonto, mezzogiorno, crepuscoli, durata e differenza con ieri. */
class SunTool(private val resolver: PlaceResolver) : WeatherTool() {
  override val name = "sole"
  override val group = ToolGroup.SKY
  override val description = "Alba, tramonto, mezzogiorno solare, crepuscoli civile/nautico/astronomico, durata del giorno e differenza con ieri, altezza del sole adesso. Data AAAA-MM-GG, oggi o domani."
  override val parameters = Schema.obj(Schema.placeParams("data" to Schema.str("AAAA-MM-GG, oggi, domani")))

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolPhrases.PLACE_NOT_FOUND
    val local = resolver.contextAt(place, ctx)
    val date = local.parseDate(args.str("data")) ?: return "errore: data non capita"
    fun sun(day: LocalDate, horizon: Double = SunTimes.HORIZON_DEGREES) =
      SunTimes.forDay(day, local.zone, place.latitude, place.longitude, horizon)
    val times = sun(date)
    val civil = sun(date, Twilight.CIVIL)
    val nautical = sun(date, Twilight.NAUTICAL)
    val astronomical = sun(date, Twilight.ASTRONOMICAL)
    fun t(millis: Long?): String = millis?.let { local.timeLabel(it) } ?: "—"
    return ToolText.build {
      line("luogo", place.label)
      line("fuso orario", local.zone.id)
      line("giorno", TimeFormats.longDate(date, ctx.locale))
      line("alba / tramonto", "${t(times.sunriseMillis)} / ${t(times.sunsetMillis)}")
      if (times.sunriseMillis == null && times.sunsetMillis == null) {
        line("nota", "il sole resta ${if (times.lengthMillis > 0) "sopra" else "sotto"} l'orizzonte tutto il giorno")
      }
      line("mezzogiorno solare", "${t(times.noonMillis)} (altezza ${times.noonElevationDegrees.roundToInt()}°)")
      line("crepuscolo civile", "${t(civil.sunriseMillis)} / ${t(civil.sunsetMillis)}")
      line("crepuscolo nautico", "${t(nautical.sunriseMillis)} / ${t(nautical.sunsetMillis)}")
      line("crepuscolo astronomico", "${t(astronomical.sunriseMillis)} / ${t(astronomical.sunsetMillis)}")
      val length = times.lengthMillis
      val delta = (length - sun(date.minusDays(1)).lengthMillis) / 60_000.0
      line(
        "durata del giorno",
        "${length / 3_600_000} h ${(length % 3_600_000) / 60_000} min " +
          "(${if (delta >= 0) "+" else "−"}${"%.1f".format(ctx.locale, abs(delta))} min rispetto al giorno prima)",
      )
      val elevationNow = SolarEphemeris.elevationDegrees(ctx.nowMillis, place.latitude, place.longitude)
      line("altezza del sole adesso", "${elevationNow.roundToInt()}° (${if (elevationNow > 0) "sopra" else "sotto"} l'orizzonte)")
    }
  }
}

/** La luna: fase, illuminazione, sorgere e tramontare, distanza, prossime piena e nuova. */
class MoonTool(private val resolver: PlaceResolver) : WeatherTool() {
  override val name = "luna"
  override val group = ToolGroup.SKY
  override val description = "Fase lunare, illuminazione, eta', sorgere e tramontare, distanza (perigeo/apogeo), prossima luna piena e nuova. Data AAAA-MM-GG, oggi o domani."
  override val parameters = Schema.obj(Schema.placeParams("data" to Schema.str("AAAA-MM-GG, oggi, domani")))

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val place = resolver.resolveFromArgs(args, ctx.selected) ?: return ToolPhrases.PLACE_NOT_FOUND
    val local = resolver.contextAt(place, ctx)
    val date = local.parseDate(args.str("data")) ?: return "errore: data non capita"
    val isToday = date == local.today()
    val at = if (isToday) local.nowMillis else date.atTime(12, 0).atZone(local.zone).toInstant().toEpochMilli()
    val phase = Moon.phase(at)
    val illumination = Moon.illuminatedFraction(at)
    val age = Moon.ageDays(at)
    val riseSet = MoonEphemeris.riseSet(date, local.zone, place.latitude, place.longitude)
    val distance = MoonEphemeris.distanceKm(at)
    val nextFull = Moon.nextFullMoonMillis(at)
    val nextNew = at + ((Moon.SYNODIC_MONTH_DAYS - age) * 86_400_000L).toLong()
    val u = ctx.units
    return ToolText.build {
      line("luogo", place.label)
      line("fuso orario", local.zone.id)
      line("giorno", TimeFormats.longDate(date, ctx.locale))
      line("fase", "${ctx.string(phase.labelRes())}, illuminata al ${(illumination * 100).roundToInt()}%, eta' ${"%.1f".format(ctx.locale, age)} giorni")
      line("sorge / tramonta", "${riseSet.riseMillis?.let { local.timeLabel(it) } ?: "—"} / ${riseSet.setMillis?.let { local.timeLabel(it) } ?: "—"}")
      val where = when {
        distance < (MoonEphemeris.PERIGEE_KM + MoonEphemeris.APOGEE_KM) / 2 - 10_000 -> "vicina al perigeo"
        distance > (MoonEphemeris.PERIGEE_KM + MoonEphemeris.APOGEE_KM) / 2 + 10_000 -> "vicina all'apogeo"
        else -> "a meta' strada fra perigeo e apogeo"
      }
      line("distanza", "${u.distanceGrouped(distance)} ($where)")
      line("prossima luna piena", local.dayTimeLabel(nextFull))
      line("prossima luna nuova", local.dayTimeLabel(nextNew))
      val altitude = MoonEphemeris.altitudeDegrees(at, place.latitude, place.longitude)
      line("altezza della luna ${if (isToday) "adesso" else "a mezzogiorno"}", "${altitude.roundToInt()}°")
    }
  }
}
