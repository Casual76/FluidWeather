package dev.pampa.fluidweather.core.ai.summary

import dev.pampa.fluidweather.core.model.WeatherSummaryDocument
import dev.pampa.fluidweather.core.model.WeatherSummaryGateway
import dev.pampa.fluidweather.core.model.WeatherSummaryResult
import dev.pampa.fluidweather.core.model.WeatherSummaryStatus

/**
 * Riepilogo meteo deterministico locale (D-01): seleziona sempre i fatti canonici verificati dal
 * motore locale senza chiamare provider BYOK ne' rete.
 */
class DeterministicWeatherSummaryGateway(
  private val clock: () -> Long = System::currentTimeMillis,
) : WeatherSummaryGateway {
  override suspend fun summarize(document: WeatherSummaryDocument): WeatherSummaryResult {
    if (clock() >= document.validUntilMillis) {
      return WeatherSummaryResult(document.contextKey, WeatherSummaryStatus.INVALIDATED)
    }
    return WeatherSummaryResult(
      contextKey = document.contextKey,
      status = WeatherSummaryStatus.READY,
      factIds = document.defaultFactIds,
      provider = "local",
      fromCache = true,
    )
  }
}
