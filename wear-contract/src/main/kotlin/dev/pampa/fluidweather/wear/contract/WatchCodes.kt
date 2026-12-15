package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.*

/** Una tabella sola per scrivere e leggere. Né il nome né l'ordine degli enum vanno sul filo. */
internal class WireCodes<T>(vararg pairs: Pair<T, String>) {
  private val codes = pairs.toMap()
  private val values = pairs.associate { (value, code) -> code to value }

  fun encode(value: T): String = codes.getValue(value)
  fun decode(code: String): T? = values[code]
}

internal object WatchCodes {
  val kind = WireCodes(
    WeatherKind.CLEAR to "clear",
    WeatherKind.MOSTLY_CLEAR to "mostly-clear",
    WeatherKind.PARTLY_CLOUDY to "partly-cloudy",
    WeatherKind.CLOUDY to "cloudy",
    WeatherKind.FOG to "fog",
    WeatherKind.DRIZZLE to "drizzle",
    WeatherKind.RAIN to "rain",
    WeatherKind.HEAVY_RAIN to "heavy-rain",
    WeatherKind.SLEET to "sleet",
    WeatherKind.SNOW to "snow",
    WeatherKind.HEAVY_SNOW to "heavy-snow",
    WeatherKind.THUNDERSTORM to "thunderstorm",
    WeatherKind.UNKNOWN to "unknown",
  )
  val alertsStatus = WireCodes(
    WatchAlertsStatus.OK to "ok",
    WatchAlertsStatus.UNAVAILABLE to "unavailable",
    WatchAlertsStatus.NOT_COVERED to "not-covered",
    WatchAlertsStatus.OFF to "off",
  )
  val severity = WireCodes(
    WatchSeverity.UNKNOWN to "unknown",
    WatchSeverity.MINOR to "minor",
    WatchSeverity.MODERATE to "moderate",
    WatchSeverity.SEVERE to "severe",
    WatchSeverity.EXTREME to "extreme",
  )
  val temperature = WireCodes(TemperatureUnit.CELSIUS to "c", TemperatureUnit.FAHRENHEIT to "f")
  val wind = WireCodes(
    WindUnit.KMH to "kmh", WindUnit.MS to "ms", WindUnit.MPH to "mph",
    WindUnit.KNOTS to "kt", WindUnit.BEAUFORT to "bft",
  )
  val pressure = WireCodes(
    PressureUnit.HPA to "hpa", PressureUnit.MBAR to "mbar",
    PressureUnit.MMHG to "mmhg", PressureUnit.INHG to "inhg",
  )
  val precipitation = WireCodes(PrecipitationUnit.MM to "mm", PrecipitationUnit.INCH to "in")
  val distance = WireCodes(DistanceUnit.KM to "km", DistanceUnit.MILES to "mi")
}
