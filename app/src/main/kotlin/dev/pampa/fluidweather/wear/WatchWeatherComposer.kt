package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.wear.contract.*
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Dal giro GPS del telefono al polso. Chi chiama [compose] passa solo dati dello stesso posto
 * e il nome risolto da [dev.pampa.fluidweather.feature.home.resolveGpsLocationName].
 * Qui non si leggono sensori, archivi o l'orologio di sistema.
 */
object WatchWeatherComposer {
  fun compose(
    snapshot: WeatherSnapshot?,
    nowcast: NowcastSnapshot?,
    alerts: List<OfficialAlert>,
    units: UnitPreferences,
    locationName: String?,
    nowMillis: Long,
    zone: ZoneId,
    languageTag: String,
  ): WatchWeather {
    val gps = snapshot?.takeIf { it.placeKey == WeatherSnapshot.GPS_KEY }
    val result = WatchWeather(nowMillis, gps?.fetchedAtMillis, units, languageTag, location = null)
    if (gps == null || gps.ageMillis(nowMillis) !in 0L until WatchWeather.MAX_AGE_MILLIS ||
      gps.latitude !in -90.0..90.0 || gps.longitude !in -180.0..180.0) return result.limited()

    val localTime = Instant.ofEpochMilli(nowMillis).atZone(zone)
    val hourStart = localTime.truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
    val hours = gps.fused.hours
    val days = DailyAggregate.of(hours, zone, gps.latitude, gps.longitude, localTime.toLocalDate(), WatchWeather.MAX_DAYS)
    val location = WatchLocation(
      name = locationName,
      zoneId = zone.id,
      current = gps.current(nowMillis, zone),
      hours = hours.asSequence().filter { it.timestampMillis >= hourStart }.take(WatchWeather.MAX_HOURS).map {
        WatchHour(it.timestampMillis, it.kind, gps.night(it.timestampMillis),
          it.value(FusionVariables.TEMPERATURE), it.value(FusionVariables.PRECIP_PROBABILITY))
      }.toList(),
      days = days.map {
        WatchDay(it.date, it.kind, it.minC.finite(), it.maxC.finite(), it.precipitationProbabilityMaxPercent.finite())
      },
      nowcast = nowcast?.toWatch(nowMillis),
      alerts = alerts.filter { it.isActive(nowMillis) }.sortedByDescending { it.severityRank() }
        .take(WatchWeather.MAX_ALERTS).map { it.toWatch() },
    )
    return result.copy(location = location).limited()
  }

  private fun Double?.finite() = this?.takeIf { it.isFinite() }
  private fun FusedHour.value(variable: String) = values[variable]?.value.finite()

  private fun WeatherSnapshot.night(atMillis: Long) =
    SolarEphemeris.phaseAt(atMillis, latitude, longitude) == DayPhase.NIGHT

  /** Come applySnapshot e la tessera Dettagli, anche quando l'ora più vicina è la prossima. */
  private fun WeatherSnapshot.current(nowMillis: Long, zone: ZoneId): WatchCurrent {
    val hour = fused.nearestHour(nowMillis)?.first
    val temperature = hour?.value(FusionVariables.TEMPERATURE)
    val wind = hour?.value(FusionVariables.WIND_SPEED)
    val humidity = hour?.value(FusionVariables.HUMIDITY)
    val apparent = if (temperature != null && humidity != null && wind != null) {
      ApparentTemperature.celsius(temperature, humidity, wind).finite()
    } else null
    val (min, max) = fused.todayRange(nowMillis, zone)
    return WatchCurrent(temperature, apparent, hour?.kind, night(nowMillis), min.finite(), max.finite(), wind, humidity)
  }

  /** Le finestre del verdetto finale della Home, dopo ricalibrazione e osservazioni. */
  private fun NowcastSnapshot.toWatch(atMillis: Long): WatchNowcast? {
    if (atMillis - nowMillis !in 0L until WatchWeather.MAX_AGE_MILLIS) return null
    val detail = explanation ?: return null
    val seen = detail.observation
    val arrival = seen?.radarArrivalAtMillis?.takeIf { it > atMillis }
    val end = seen?.radarEndAtMillis?.takeIf { it > atMillis }
    return WatchNowcast(
      atMillis = nowMillis,
      percent01 = detail.verdict.forWindow("0-1h")?.displayPercent,
      percent13 = detail.verdict.forWindow("1-3h")?.displayPercent,
      percent36 = detail.verdict.forWindow("3-6h")?.displayPercent,
      observed = detail.observed.isNotEmpty() || seen?.rainingNow == true || arrival != null || end != null,
      arrivalAtMillis = arrival,
      endAtMillis = end,
    )
  }

  private fun OfficialAlert.toWatch() = WatchAlert(
    event = event,
    severity = WatchSeverity.fromRank(severityRank()),
    onsetMillis = onsetMillis,
    expiresMillis = expiresMillis,
    area = areaDescription,
    source = source.label + (sender?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
    description = description,
    instruction = instruction,
  )
}
