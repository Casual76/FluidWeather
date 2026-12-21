package dev.pampa.fluidweather.wear

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.wear.contract.WatchSeverity

/** Il quadrante può usare direttamente la stessa risorsa di Android con una tinta monocromatica. */
internal data class Condition(
  val code: String,
  @param:StringRes val label: Int,
  @param:DrawableRes val day: Int,
  @param:DrawableRes val night: Int,
) {
  @DrawableRes fun icon(atNight: Boolean) = if (atNight) night else day
}

private val conditions = WeatherKind.entries.associateWith { kind ->
  when (kind) {
    WeatherKind.CLEAR -> Condition("clear", R.string.kind_clear,
      R.drawable.weather_clear_day, R.drawable.weather_clear_night)
    WeatherKind.MOSTLY_CLEAR -> Condition("mostly-clear", R.string.kind_mostly_clear,
      R.drawable.weather_mostly_clear_day, R.drawable.weather_mostly_clear_night)
    WeatherKind.PARTLY_CLOUDY -> Condition("partly-cloudy", R.string.kind_partly_cloudy,
      R.drawable.weather_partly_cloudy_day, R.drawable.weather_partly_cloudy_night)
    WeatherKind.CLOUDY -> Condition("cloudy", R.string.kind_cloudy,
      R.drawable.weather_cloudy_day, R.drawable.weather_cloudy_night)
    WeatherKind.FOG -> Condition("fog", R.string.kind_fog,
      R.drawable.weather_fog_day, R.drawable.weather_fog_night)
    WeatherKind.DRIZZLE -> Condition("drizzle", R.string.kind_drizzle,
      R.drawable.weather_drizzle_day, R.drawable.weather_drizzle_night)
    WeatherKind.RAIN -> Condition("rain", R.string.kind_rain,
      R.drawable.weather_rain_day, R.drawable.weather_rain_night)
    WeatherKind.HEAVY_RAIN -> Condition("heavy-rain", R.string.kind_heavy_rain,
      R.drawable.weather_heavy_rain_day, R.drawable.weather_heavy_rain_night)
    WeatherKind.SLEET -> Condition("sleet", R.string.kind_sleet,
      R.drawable.weather_sleet_day, R.drawable.weather_sleet_night)
    WeatherKind.SNOW -> Condition("snow", R.string.kind_snow,
      R.drawable.weather_snow_day, R.drawable.weather_snow_night)
    WeatherKind.HEAVY_SNOW -> Condition("heavy-snow", R.string.kind_heavy_snow,
      R.drawable.weather_heavy_snow_day, R.drawable.weather_heavy_snow_night)
    WeatherKind.THUNDERSTORM -> Condition("thunderstorm", R.string.kind_thunderstorm,
      R.drawable.weather_thunderstorm_day, R.drawable.weather_thunderstorm_night)
    WeatherKind.UNKNOWN -> Condition("unknown", R.string.kind_unknown,
      R.drawable.weather_unknown_day, R.drawable.weather_unknown_night)
  }
}

internal fun conditionFor(kind: WeatherKind?) = conditions.getValue(kind ?: WeatherKind.UNKNOWN)

@DrawableRes internal fun weatherIcon(iconCode: String): Int {
  val code = iconCode.removeSuffix("-day").removeSuffix("-night")
  val symbol = conditions.values.firstOrNull { it.code == code } ?: conditionFor(null)
  return symbol.icon(iconCode.endsWith("-night"))
}

@StringRes internal fun severityLabel(level: WatchSeverity) = when (level) {
  WatchSeverity.UNKNOWN -> R.string.severity_unknown
  WatchSeverity.MINOR -> R.string.severity_minor
  WatchSeverity.MODERATE -> R.string.severity_moderate
  WatchSeverity.SEVERE -> R.string.severity_severe
  WatchSeverity.EXTREME -> R.string.severity_extreme
}

/** Gli stessi colori del telefono ([OfficialAlertLevel]): giallo, arancione, rosso. Anche «minore» e «livello non indicato» usano il giallo. Testo nero. */
internal fun severityColor(level: WatchSeverity?) = when (level) {
  WatchSeverity.EXTREME -> Color(OfficialAlertLevel.RED.argb)
  WatchSeverity.SEVERE -> Color(OfficialAlertLevel.ORANGE.argb)
  else -> Color(OfficialAlertLevel.YELLOW.argb)
}
