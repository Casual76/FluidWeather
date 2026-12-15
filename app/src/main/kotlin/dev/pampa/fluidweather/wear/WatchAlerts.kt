package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import kotlinx.coroutines.CancellationException

/** Solo un controllo riuscito su un posto coperto può confermare che non ci sono allerte. */
sealed interface WatchAlerts {
  data class Checked(val alerts: List<OfficialAlert>, val atMillis: Long) : WatchAlerts
  data object Unavailable : WatchAlerts
  data object NotCovered : WatchAlerts
  data object Off : WatchAlerts

  companion object {
    /** L'interruttore spento esclude anche la lettura del servizio. */
    suspend fun check(enabled: Boolean, atMillis: Long, resolve: suspend () -> CapResolution): WatchAlerts {
      if (!enabled) return Off
      val result = try {
        resolve()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return Unavailable
      }
      return when (result.coverage) {
        AlertCoverage.UNKNOWN -> Unavailable
        AlertCoverage.NOT_COVERED -> NotCovered
        AlertCoverage.COVERED -> Checked(result.active, atMillis)
      }
    }
  }
}
