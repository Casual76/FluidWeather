package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.model.OfficialAlert

/** Solo un controllo riuscito su un posto coperto può confermare che non ci sono allerte. */
sealed interface WatchAlerts {
  data class Checked(val alerts: List<OfficialAlert>, val atMillis: Long, val validUntilMillis: Long) : WatchAlerts
  data object Unavailable : WatchAlerts
  data object NotCovered : WatchAlerts
  data object Off : WatchAlerts

  companion object {
    fun from(result: CapResolution, cadenceMillis: Long): WatchAlerts = when (result.coverage) {
      AlertCoverage.OFF -> Off
      AlertCoverage.UNKNOWN -> Unavailable
      AlertCoverage.NOT_COVERED -> NotCovered
      AlertCoverage.COVERED -> result.downloadedAtMillis?.let { downloaded ->
        // Il controllo può avere già tutta l'età della cache quando inizia il giro.
        val next = maxOf(cadenceMillis, WATCH_INTERVAL_MILLIS)
        Checked(result.active, downloaded, downloaded + OfficialAlertsClient.ALERTS_TTL_MILLIS + next)
      } ?: Unavailable
    }
  }
}

internal const val WATCH_INTERVAL_MILLIS = 15 * 60_000L
