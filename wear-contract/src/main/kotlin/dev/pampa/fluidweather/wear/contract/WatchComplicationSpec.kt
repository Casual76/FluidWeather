package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.WeatherKind

/**
 * Il telefono aggiunge le parole di core-strings quando pubblica lo stato. [number] è
 * già nell'unità scelta sul telefono o in percentuale. L'icona meteo unisce il codice
 * della condizione e il suffisso "-day" o "-night".
 */
data class WatchComplicationSpec(
  val key: String,
  val staleAfterMillis: Long?,
  val number: Double? = null,
  val code: String? = null,
  val iconCode: String? = null,
  val progress: Float? = null,
) {
  companion object {
    const val CURRENT_KEY = "meteo-adesso"
    const val RAIN_KEY = "meteo-pioggia"
    const val ALERT_KEY = "meteo-allerta"
  }
}

/** "none" conferma che non ci sono allerte. "unavailable" non dice nulla sul tempo. */
fun WatchWeather.complications(): List<WatchComplicationSpec> {
  val current = location?.current
  val temperature = current?.temperatureC?.let { UnitMath.temperature(it, units.temperature) }?.takeIf { it.isFinite() }
  val icon = current?.let {
    WatchCodes.kind.encode(it.kind ?: WeatherKind.UNKNOWN) + if (it.night) "-night" else "-day"
  }
  val rain = location?.nowcast
  // Come nel banner della Home, conta la finestra con la probabilità più alta.
  val percent = rain?.run { listOfNotNull(percent01, percent13, percent36).maxOrNull()?.coerceIn(0, 100) }
  val alert = location?.alerts?.firstOrNull()
  val severity = when {
    location == null -> "unavailable"
    alert == null -> "none"
    else -> WatchCodes.severity.encode(alert.severity)
  }
  return listOf(
    WatchComplicationSpec(WatchComplicationSpec.CURRENT_KEY, staleAfterMillis, number = temperature,
      code = if (temperature == null) "unavailable" else null, iconCode = icon),
    WatchComplicationSpec(WatchComplicationSpec.RAIN_KEY, listOfNotNull(staleAfterMillis,
      rain?.atMillis?.plus(WatchWeather.MAX_AGE_MILLIS)).minOrNull(), number = percent?.toDouble(),
      code = if (percent == null) "unavailable" else null, iconCode = "rain", progress = percent?.div(100f)),
    WatchComplicationSpec(WatchComplicationSpec.ALERT_KEY, listOfNotNull(staleAfterMillis, alert?.expiresMillis).minOrNull(),
      code = severity, iconCode = "alert-$severity"),
  )
}
