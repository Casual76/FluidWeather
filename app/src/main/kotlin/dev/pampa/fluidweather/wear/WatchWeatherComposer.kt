package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.cycle.ResolvedPoint
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.WeatherGlanceSummary
import dev.pampa.fluidweather.wear.contract.*
import java.time.Instant
import java.time.ZoneId

/**
 * Dal giro GPS del telefono al polso. Chi chiama [compose] passa la decisione del ciclo,
 * i dati relativi a quel punto e il nome della località risolto dal telefono.
 * Qui non si leggono sensori, archivi o l'orologio di sistema.
 */
object WatchWeatherComposer {
  fun compose(
    snapshot: WeatherSnapshot?,
    nowcast: NowcastSnapshot?,
    alerts: WatchAlerts,
    units: UnitPreferences,
    locationName: String?,
    nowMillis: Long,
    deviceZone: ZoneId,
    languageTag: String,
    point: ResolvedPoint?,
    brief: WeatherBrief?,
    /** Da dove viene un'allerta e quando e' stata emessa, nella lingua del telefono. */
    alertSource: (OfficialAlert, ZoneId) -> String = { alert, _ -> listOfNotNull(alert.source.label, alert.sender).joinToString(" · ") },
  ): WatchWeather {
    val gps = snapshot?.takeIf { it.placeKey == WeatherSnapshot.GPS_KEY }
    val result = WatchWeather(nowMillis, gps?.fetchedAtMillis, units, languageTag, location = null,
      staleAfterMillis = gps?.fetchedAtMillis?.plus(DataAge.STALE_AFTER_MILLIS))
    if (point == null || point.placeKey != WeatherSnapshot.GPS_KEY ||
      point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) return result.limited()
    if (snapshot != null && (gps == null || gps.latitude !in -90.0..90.0 ||
      gps.longitude !in -180.0..180.0)) return result.limited()
    // La posizione resta valida anche quando l'ultima previsione GPS riguarda un altro posto.
    if (gps != null && gps.distanceKmTo(point.latitude, point.longitude) > 2.0) {
      return compose(null, null, WatchAlerts.Unavailable, units, locationName, nowMillis, deviceZone,
        languageTag, point, null)
    }

    val zone = WeatherZones.resolve(null, gps?.zoneId ?: gps?.context?.zoneId, deviceZone).zoneId
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val hours = gps?.hoursAt(nowMillis).orEmpty()
    val days = DailyAggregate.of(hours, zone, gps?.latitude, gps?.longitude, today, WatchWeather.MAX_DAYS, gps?.context?.current)
    val checked = alerts as? WatchAlerts.Checked
    // Un avviso malformato non deve diventare una conferma di assenza di pericolo.
    val active = checked?.alerts.orEmpty().filter { it.isActive(nowMillis) }
    val complete = active.none { it.event.isBlank() }
    val location = WatchLocation(
      name = locationName,
      zoneId = zone.id,
      current = gps?.current(nowMillis, zone, brief),
      hours = gps?.upcomingHours(nowMillis).orEmpty(),
      days = days.map {
        WatchDay(it.date, it.kind, it.minC.finite(), it.maxC.finite(), it.precipitationProbabilityMaxPercent.finite())
      },
      nowcast = nowcast?.toWatch(nowMillis),
      alertsStatus = when (alerts) {
        is WatchAlerts.Checked -> if (complete) WatchAlertsStatus.OK else WatchAlertsStatus.UNAVAILABLE
        WatchAlerts.Unavailable -> WatchAlertsStatus.UNAVAILABLE
        WatchAlerts.NotCovered -> WatchAlertsStatus.NOT_COVERED
        WatchAlerts.Off -> WatchAlertsStatus.OFF
      },
      alertsCheckedAtMillis = checked?.atMillis?.takeIf { complete },
      alertsValidUntilMillis = checked?.validUntilMillis?.takeIf { complete },
      alerts = if (complete) active.map { it.toWatch(alertSource(it, zone)) }.forWatch(nowMillis) else emptyList(),
    )
    return result.copy(location = location).limited()
  }

  /** Dall'ora in corso, fino alla fine: alle 17:40 la pioggia delle 17 cade ancora. */
  private fun WeatherSnapshot.upcomingHours(nowMillis: Long): List<WatchHour> = hoursAt(nowMillis).overlapping(nowMillis).asSequence()
    .filter { it.value(FusionVariables.TEMPERATURE) != null }
    .distinctBy { it.timestampMillis }.sortedBy { it.timestampMillis }.take(WatchWeather.MAX_HOURS)
    .map {
      WatchHour(it.timestampMillis, it.kind, night(it.timestampMillis),
        it.value(FusionVariables.TEMPERATURE), it.value(FusionVariables.PRECIP_PROBABILITY))
    }.toList()

  /** Cinque avvisi futuri non devono nascondere l'unico già in vigore sul quadrante. */
  private fun List<WatchAlert>.forWatch(nowMillis: Long): List<WatchAlert> {
    val ordered = sortedByDescending { it.severity.rank }
    val first = ordered.take(WatchWeather.MAX_ALERTS)
    if (first.any { it.inForce(nowMillis) }) return first
    val current = ordered.firstOrNull { it.inForce(nowMillis) } ?: return first
    return first.dropLast(1) + current
  }

  private fun Double?.finite() = this?.takeIf { it.isFinite() }
  private fun FusedHour.value(variable: String) = values[variable]?.value.finite()

  private fun WeatherSnapshot.night(atMillis: Long) =
    SolarEphemeris.phaseAt(atMillis, latitude, longitude) == DayPhase.NIGHT

  /** La testata usa il riepilogo GPS. La percepita della tessera Dettagli rimane quella delle ore fuse. */
  private fun WeatherSnapshot.current(nowMillis: Long, zone: ZoneId, brief: WeatherBrief?): WatchCurrent? {
    val matched = brief?.takeIf {
      it.precipitation.place?.isGps == true && it.precipitation.coordinates == GeoPoint(latitude, longitude)
    }
    val hours = hoursAt(nowMillis)
    val agreed = NextHoursRainPolicy.agreed(matched, nowMillis, nextHoursAt(nowMillis), hours)
    val current = WeatherGlanceSummary.current(agreed, nowMillis)
    if (current == null && hours.isEmpty()) return null
    val forecast = WeatherGlanceSummary.forecastHour(hours, nowMillis, zone)
    val hour = fused.nearestHour(nowMillis)?.first
    val temperature = hour?.value(FusionVariables.TEMPERATURE)
    val wind = hour?.value(FusionVariables.WIND_SPEED)
    val humidity = hour?.value(FusionVariables.HUMIDITY)
    val apparent = if (temperature != null && humidity != null && wind != null) {
      ApparentTemperature.celsius(temperature, humidity, wind).finite()
    } else null
    val (min, max) = hours.todayRange(nowMillis, zone, context?.current)
    return WatchCurrent(
      current?.temperatureC ?: forecast?.value(FusionVariables.TEMPERATURE), apparent,
      current?.kind ?: NextHoursRainPolicy.conditionNow(agreed, WeatherGlanceSummary.forecastKind(hours, nowMillis, zone)),
      night(nowMillis), min.finite(), max.finite(), wind, humidity,
      staleAfterMillis = if (current != null && matched != null) WeatherGlanceSummary.currentExpiryMillis(matched) else null,
    )
  }

  /** Le finestre del verdetto finale della Home, dopo ricalibrazione e osservazioni. */
  private fun NowcastSnapshot.toWatch(nowMillis: Long): WatchNowcast? {
    if (nowMillis - this.nowMillis !in 0L until WatchNowcast.VALID_MILLIS) return null
    val detail = explanation ?: return null
    val seen = detail.observation
    val arrival = seen?.radarArrivalAtMillis?.takeIf { it > nowMillis }
    val end = seen?.radarEndAtMillis?.takeIf { it > nowMillis }
    return WatchNowcast(
      atMillis = this.nowMillis,
      percent01 = detail.verdict.forWindow("0-1h")?.displayPercent,
      percent13 = detail.verdict.forWindow("1-3h")?.displayPercent,
      percent36 = detail.verdict.forWindow("3-6h")?.displayPercent,
      observed = detail.observed.isNotEmpty() || seen?.rainingNow == true || arrival != null || end != null,
      arrivalAtMillis = arrival,
      endAtMillis = end,
    )
  }

  private fun OfficialAlert.toWatch(source: String) = WatchAlert(
    event = event,
    severity = WatchSeverity.fromRank(severityRank()),
    onsetMillis = onsetMillis,
    expiresMillis = expiresMillis,
    area = areaDescription,
    source = source,
    description = description,
    instruction = instruction,
  )
}
