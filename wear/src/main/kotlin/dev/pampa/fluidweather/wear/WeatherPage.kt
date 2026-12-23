package dev.pampa.fluidweather.wear

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.antigravity.fluidengine.wear.components.FluidWearListStatus
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.wear.contract.*
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Un'ora vale fino alla fine: alle 17:40 la pioggia delle 17 cade ancora. */
internal const val HourSpanMillis = 3_600_000L

internal enum class LineStyle { Section, Place, Current, Notice, Emphasis, Detail, Forecast, Warning, Body }

internal data class WeatherLine(
  val key: String,
  val text: String,
  val style: LineStyle = LineStyle.Detail,
  val speech: String = text,
  @param:DrawableRes val icon: Int? = null,
  val detail: String? = null,
  val severity: WatchSeverity? = null,
)

internal data class WeatherPage(
  val status: FluidWearListStatus,
  val rows: List<WeatherLine>,
  val refreshLabel: String,
  val feedback: String?,
  val alreadyQueued: String?,
  val timePattern: String,
  val watchTime: String,
  val sky: WatchSky?,
)

internal fun Context.weatherContext(data: WatchWeather?): Context {
  val locale = data?.let { Locale.forLanguageTag(it.languageTag) } ?: resources.configuration.locales[0]
  return createConfigurationContext(Configuration(resources.configuration).apply {
    setLocale(if (locale.language in setOf("it", "en")) locale else Locale.ENGLISH)
  })
}

/** Anche i formati del calendario e dei numeri seguono la lingua del telefono. */
internal fun weatherPage(
  context: Context,
  data: WatchWeather?,
  at: Long,
  refresh: RefreshState = RefreshState.Idle,
): WeatherPage {
  val local = context.weatherContext(data)
  val message = when (refresh) {
    RefreshState.Idle -> null
    RefreshState.Queued -> R.string.queued
    RefreshState.Updated -> R.string.updated
    RefreshState.NoPosition -> R.string.no_position
    RefreshState.Failed -> R.string.failed
  }
  val text = WeatherText(local, data, at)
  val status = text.status()
  return WeatherPage(
    status, text.lines(status), local.getString(R.string.refresh), message?.let(local::getString),
    if (refresh == RefreshState.Queued) local.getString(R.string.already_queued) else null,
    text.timePattern, text.watchTime,
    if (status == FluidWearListStatus.Ready) data?.let { watchSky(it, at) } else null,
  )
}

internal fun ZonedDateTime.watchDateTime(formatter: DateTimeFormatter): String {
  val text = format(formatter)
  return if (formatter.locale.language == "it") text.lowercase(formatter.locale) else text
}

internal fun WatchLocation?.watchZone(): ZoneId = try {
  this?.zoneId?.let(ZoneId::of) ?: ZoneId.systemDefault()
} catch (_: DateTimeException) {
  ZoneId.systemDefault()
}

private class WeatherText(private val context: Context, private val data: WatchWeather?, private val now: Long) {
  private val locale = context.resources.configuration.locales[0]
  private val place = data?.location
  private val zone = place.watchZone()
  private val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val timePattern: String = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
    null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale)
  private val clock = DateTimeFormatter.ofPattern(timePattern, locale)
  // Anche in ambient basta il campione dell’ultimo tick, nel fuso dell’orologio.
  val watchTime: String = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).format(clock)
  private val dateTime = DateTimeFormatter.ofPattern("d MMM, $timePattern", locale)
  private val day = DateTimeFormatter.ofPattern("EEE d", locale)
  private val spokenDay = DateTimeFormatter.ofPattern("EEEE d MMMM", locale)
  private val temperatureUnit = data?.units?.temperature ?: TemperatureUnit.CELSIUS
  private val specs = data?.complications(now).orEmpty().associateBy { it.key }
  private val alertCode = specs[WatchComplicationSpec.ALERT_KEY]?.code
  // A elenco pieno "unavailable" riguarda l'assenza di allerte adesso.
  // Se il controllo ha ancora una scadenza, i singoli avvisi futuri restano leggibili.
  private val checked = specs[WatchComplicationSpec.ALERT_KEY]?.staleAfterMillis != null
  private val missing = string(R.string.missing)

  private fun string(@StringRes id: Int, vararg args: Any) = context.getString(id, *args)

  private fun time(instant: Long): String {
    val local = Instant.ofEpochMilli(instant).atZone(zone)
    return if (local.toLocalDate() == today) local.format(clock) else local.watchDateTime(dateTime)
  }

  private fun stamp(at: Long, stale: Boolean = false): String {
    val sameDay = Instant.ofEpochMilli(at).atZone(zone).toLocalDate() == today
    val format = when {
      stale -> if (sameDay) R.string.stale else R.string.stale_date
      sameDay -> R.string.data_time
      else -> R.string.data_date
    }
    return string(format, time(at))
  }

  private fun temperature(value: Double?, unit: Boolean = false): String {
    if (value == null) return "—"
    val degrees = UnitMath.temperature(value, temperatureUnit).roundToInt()
    val scale = if (!unit) "" else if (temperatureUnit == TemperatureUnit.CELSIUS) "C" else "F"
    return "$degrees°$scale"
  }

  private fun wind(kmh: Double, unit: WindUnit): String {
    val suffix = when (unit) {
      WindUnit.KMH -> "km/h"
      WindUnit.MS -> "m/s"
      WindUnit.MPH -> "mph"
      WindUnit.KNOTS -> "kn"
      WindUnit.BEAUFORT -> "Bft"
    }
    val precision = UnitMath.windDecimals(unit, 0)
    return String.format(locale, "%.${precision}f %s", UnitMath.wind(kmh, unit), suffix)
  }

  private fun percent(value: Number?) = value?.let { "${it.toDouble().roundToInt().coerceIn(0, 100)}%" } ?: "—"

  private fun range(min: Double?, max: Double?) = "↑\u00A0${temperature(max)}   ↓\u00A0${temperature(min)}"
  private fun spoken(value: String) = if (value == "—") missing else value
  private fun spokenRange(min: Double?, max: Double?) = string(R.string.range,
    spoken(temperature(max, true)), spoken(temperature(min, true)))

  fun status(): FluidWearListStatus {
    val fetched = data?.fetchedAtMillis
    val expires = specs[WatchComplicationSpec.CURRENT_KEY]?.staleAfterMillis
    val notice = when {
      data == null -> R.string.empty
      place == null -> R.string.no_location
      !place.weatherAvailable -> R.string.no_weather
      expires != null && now >= expires -> R.string.stale
      else -> return FluidWearListStatus.Ready
    }
    val text = when {
      fetched == null -> string(notice)
      notice == R.string.stale -> stamp(fetched, stale = true)
      else -> string(notice) + "\n" + stamp(fetched)
    }
    return FluidWearListStatus.Notice(text)
  }

  fun lines(status: FluidWearListStatus): List<WeatherLine> = buildList {
    if (place == null || data == null) return@buildList
    add(WeatherLine("now", string(R.string.now), LineStyle.Section))
    place.name?.takeIf { it.isNotBlank() }?.let {
      add(WeatherLine("place", it, LineStyle.Place, string(R.string.location, it)))
    }
    val current = place.current
    if (current != null) {
      val icon = conditionFor(current.kind)
      add(WeatherLine("temperature", temperature(current.temperatureC), LineStyle.Current,
        string(R.string.temperature, spoken(temperature(current.temperatureC, unit = true))), icon.icon(data.nightAt(now))))
    }
    // La colonna mantiene al centro la temperatura quando si aggiorna. Una riga inserita
    // prima del titolo all'istante della scadenza finirebbe fuori schermo.
    if (status is FluidWearListStatus.Notice) {
      add(WeatherLine("notice", status.text, LineStyle.Notice))
    }
    if (checked) place.alerts.firstOrNull { it.inForce(now) }?.let {
      val severity = string(severityLabel(it.severity))
      add(WeatherLine("highlight", "$severity · ${it.event}", LineStyle.Warning,
        string(R.string.alert_level, severity, it.event), detail = string(R.string.alert_short, severity), severity = it.severity))
    }
    if (current != null) {
      current.apparentC?.let {
        add(WeatherLine("feels", string(R.string.feels, temperature(it)), LineStyle.Emphasis,
          string(R.string.feels, temperature(it, true))))
      }
      add(WeatherLine("condition", string(conditionFor(current.kind).label)))
      add(WeatherLine("range", range(current.minC, current.maxC), speech = spokenRange(current.minC, current.maxC)))
      val speed = current.windKmh?.let { wind(it, data.units.wind) } ?: "—"
      add(WeatherLine("wind", string(R.string.wind, speed), speech = string(R.string.wind, spoken(speed))))
      val humidity = percent(current.humidityPercent)
      add(WeatherLine("humidity", string(R.string.humidity, humidity), speech = string(R.string.humidity, spoken(humidity))))
      data.fetchedAtMillis?.let { add(WeatherLine("time", stamp(it))) }
    }
    rain(place)
    forecast(place)
    alerts(place)
  }

  private fun MutableList<WeatherLine>.rain(location: WatchLocation) {
    val cast = location.nowcast
    add(WeatherLine("rain", string(R.string.rain), LineStyle.Section))
    if (cast == null || now - cast.atMillis !in 0L until WatchNowcast.VALID_MILLIS) {
      // Le ore qui sotto hanno la loro percentuale: manca solo la stima fresca delle prossime ore.
      val hourly = location.hours.any { it.timestampMillis + HourSpanMillis > now && it.rainPercent != null }
      add(WeatherLine("rain-status", string(if (hourly) R.string.no_rain_detail else R.string.no_rain)))
      return
    }
    fun window(start: Int, end: Int, probability: Int?) {
      val value = percent(probability)
      val speech = if (start == 0) string(R.string.within_hour, spoken(value))
        else string(R.string.window, start, end, spoken(value))
      add(WeatherLine("window-$start", "$start–$end h    $value", LineStyle.Emphasis, speech))
    }
    window(0, 1, cast.percent01)
    window(1, 3, cast.percent13)
    window(3, 6, cast.percent36)
    cast.arrivalAtMillis?.takeIf { it > now }?.let { add(WeatherLine("arrival", string(R.string.starts, time(it)))) }
    cast.endAtMillis?.takeIf { it > now }?.let { add(WeatherLine("end", string(R.string.ends, time(it)))) }
    val source = string(if (cast.observed) R.string.observation else R.string.barometer)
    add(WeatherLine("rain-source", "$source · ${time(cast.atMillis)}",
      speech = string(R.string.source, source) + ". " + stamp(cast.atMillis)))
  }

  private fun MutableList<WeatherLine>.forecast(location: WatchLocation) {
    add(WeatherLine("hours", string(R.string.hours), LineStyle.Section))
    val hours = location.hours.filter { it.timestampMillis + HourSpanMillis > now }.take(12)
    if (hours.isEmpty()) add(WeatherLine("hours-status", string(R.string.no_forecast)))
    for (hour in hours) {
      val icon = conditionFor(hour.kind)
      val title = time(hour.timestampMillis)
      val chance = percent(hour.rainPercent)
      val conditions = string(R.string.current, string(icon.label), spoken(temperature(hour.temperatureC, true)))
      add(WeatherLine("hour-${hour.timestampMillis}", "$title   ${temperature(hour.temperatureC)}", LineStyle.Forecast,
        "$title. $conditions. " + string(R.string.chance, spoken(chance)), icon.icon(hour.night), string(R.string.rain) + " $chance"))
    }
    add(WeatherLine("days", string(R.string.days), LineStyle.Section))
    val days = location.days.filter { !it.date.isBefore(today) }
    if (days.isEmpty()) add(WeatherLine("days-status", string(R.string.no_forecast)))
    for (entry in days) {
      val icon = conditionFor(entry.kind)
      val title = entry.date.format(day)
      val chance = percent(entry.rainPercent)
      val speech = "${entry.date.format(spokenDay)}. ${string(icon.label)}. ${spokenRange(entry.minC, entry.maxC)}. " +
        string(R.string.chance, spoken(chance))
      add(WeatherLine("day-${entry.date}", "$title   ${range(entry.minC, entry.maxC)}", LineStyle.Forecast, speech, icon.day, string(R.string.rain) + " $chance"))
    }
  }

  private fun MutableList<WeatherLine>.alerts(location: WatchLocation) {
    add(WeatherLine("alerts", string(R.string.alerts), LineStyle.Section))
    val relevant = location.alerts.filter { it.expiresMillis?.let { end -> end > now } != false }
    if (!checked || relevant.isEmpty()) {
      val message = when (alertCode) {
        "off" -> R.string.alerts_off
        "not-covered" -> R.string.alerts_uncovered
        "none" -> R.string.alerts_none
        else -> R.string.alerts_unavailable
      }
      add(WeatherLine("alerts-status", string(message)))
      return
    }
    for ((index, alert) in relevant.withIndex()) {
      val key = "alert-$index"
      val severity = string(severityLabel(alert.severity))
      add(WeatherLine(key, "$severity · ${alert.event}", LineStyle.Warning, string(R.string.alert_level, severity, alert.event),
        severity = alert.severity))
      alert.onsetMillis?.let { add(WeatherLine("$key-start", string(R.string.from_time, time(it)))) }
      alert.expiresMillis?.let { add(WeatherLine("$key-end", string(R.string.to_time, time(it)))) }
      alert.area?.let { add(WeatherLine("$key-area", it, LineStyle.Body, string(R.string.area, it))) }
      add(WeatherLine("$key-source", string(R.string.source, alert.source), LineStyle.Body))
      alert.description?.let { add(WeatherLine("$key-description", it, LineStyle.Body)) }
      alert.instruction?.let { add(WeatherLine("$key-instruction", it, LineStyle.Body)) }
    }
  }
}
