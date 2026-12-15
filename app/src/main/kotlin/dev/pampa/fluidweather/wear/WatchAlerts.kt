package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.weather.AlertCoverage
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
        // Il primo fra due giri può cadere nel limite di invio. Cinque minuti di margine
        // sul passo più lento tra invio e campionamento, sempre dal vero download.
        Checked(result.active, downloaded, downloaded + maxOf(cadenceMillis, WATCH_INTERVAL_MILLIS) + 5 * 60_000L)
      } ?: Unavailable
    }
  }
}

internal const val WATCH_INTERVAL_MILLIS = 15 * 60_000L
