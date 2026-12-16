package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.WeatherKind

/**
 * L'orologio aggiunge le parole di core-strings quando disegna il dato. [number] è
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
fun WatchWeather.complications(nowMillis: Long = generatedAtMillis): List<WatchComplicationSpec> {
  val current = location?.current
  val temperature = current?.temperatureC?.let { UnitMath.temperature(it, units.temperature) }?.takeIf { it.isFinite() }
  val icon = current?.let {
    WatchCodes.kind.encode(it.kind ?: WeatherKind.UNKNOWN) + if (it.night) "-night" else "-day"
  }
  val rain = location?.nowcast?.takeIf { nowMillis - it.atMillis in 0L until WatchNowcast.VALID_MILLIS }
  // Come nel banner della Home, conta la finestra con la probabilità più alta.
  val percent = rain?.run { listOfNotNull(percent01, percent13, percent36).maxOrNull()?.coerceIn(0, 100) }
  return listOf(
    WatchComplicationSpec(WatchComplicationSpec.CURRENT_KEY,
      listOfNotNull(staleAfterMillis, current?.staleAfterMillis).minOrNull(), number = temperature,
      code = if (temperature == null) "unavailable" else null, iconCode = icon),
    WatchComplicationSpec(WatchComplicationSpec.RAIN_KEY, rain?.atMillis?.plus(WatchNowcast.VALID_MILLIS),
      number = percent?.toDouble(), code = if (percent == null) "unavailable" else null,
      iconCode = "rain", progress = percent?.div(100f)),
    location.alertSpec(nowMillis),
  )
}

/** Controllo del feed e transizioni CAP hanno tempi propri, indipendenti dal giro meteo. */
private fun WatchLocation?.alertSpec(nowMillis: Long): WatchComplicationSpec {
  val checked = this?.alertsCheckedAtMillis
  val expiryMillis = this?.alertsValidUntilMillis
  if (this == null || alertsStatus != WatchAlertsStatus.OK || checked == null || expiryMillis == null ||
    nowMillis !in checked until expiryMillis) {
    val code = when (this?.alertsStatus) {
      WatchAlertsStatus.OFF -> "off"
      WatchAlertsStatus.NOT_COVERED -> "not-covered"
      else -> "unavailable"
    }
    return WatchComplicationSpec(WatchComplicationSpec.ALERT_KEY, null, code = code, iconCode = "alert-$code")
  }
  val active = alerts.filter { it.inForce(nowMillis) }.maxByOrNull { it.severity.rank }
  // A elenco pieno un avviso in vigore potrebbe essere rimasto sul telefono.
  // Mantieni il prossimo cambio anche nei vuoti, per poter mostrare gli avvisi futuri.
  val code = when {
    active != null -> WatchCodes.severity.encode(active.severity)
    alerts.size >= WatchWeather.MAX_ALERTS -> "unavailable"
    else -> "none"
  }
  val expiry = alerts.flatMap { listOfNotNull(it.onsetMillis, it.expiresMillis) }
    .filter { it > nowMillis }.fold(expiryMillis, ::minOf)
  return WatchComplicationSpec(WatchComplicationSpec.ALERT_KEY, expiry, code = code, iconCode = "alert-$code")
}
