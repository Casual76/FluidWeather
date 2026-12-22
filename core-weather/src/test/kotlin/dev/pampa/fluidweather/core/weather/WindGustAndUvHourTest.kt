package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * La documentazione di Open-Meteo: `wind_gusts_10m` «preceding hour max», `uv_index` «preceding hour mean». La riga delle 15
 * parla delle 14-15, come la pioggia: letta all'istante, la raffica del temporale finiva un'ora dopo la sua pioggia.
 */
class WindGustAndUvHourTest {

  private val hour = 3_600_000L
  private val noon = 1_781_524_800_000L

  private suspend fun fuse(bundle: ForecastBundle) = ForecastFusion(ProviderScoreboard(InMemoryVerificationStore(), clock = { noon })).fuse(
    listOf(ProviderFetch(ProviderRegistry.all.first { it.id == bundle.providerId }, bundle, null)), 43.8, 11.2, noon,
  )

  /** Nella riga delle 15 la raffica del temporale e il picco dell'UV; il vento medio e' sempre dell'istante. */
  private fun bundle(provider: String, precipitation: PrecipitationAccumulation?) = ForecastBundle(provider, noon, 43.8, 11.2, (0..6).map { h ->
    HourlyPoint(noon + h * hour, temperatureC = 25.0, precipitationMm = if (h == 3) 4.0 else 0.0,
      windSpeedKmh = if (h == 3) 30.0 else 10.0, windGustKmh = if (h == 3) 70.0 else 15.0, uvIndex = if (h == 3) 8.0 else 3.0)
  }, hourlyPrecipitation = precipitation)

  private fun FusedForecast.hourOf(variable: String, value: Double): Int =
    ((hours.single { it.values[variable]?.value == value }.timestampMillis - noon) / hour).toInt()

  @Test fun `raffica e UV di Open-Meteo stanno nell'ora della loro pioggia`() = runTest {
    val fused = fuse(bundle(ProviderRegistry.OPEN_METEO, PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING)))
    assertEquals(2, fused.hourOf(FusionVariables.PRECIPITATION, 4.0))
    assertEquals(2, fused.hourOf(FusionVariables.WIND_GUST, 70.0))
    assertEquals(2, fused.hourOf(FusionVariables.UV_INDEX, 8.0))
    assertEquals("il vento medio e' dell'istante", 3, fused.hourOf(FusionVariables.WIND_SPEED, 30.0))
  }

  @Test fun `chi non lo dice resta all'istante`() = runTest {
    // OpenWeatherMap: la pioggia e' delle tre ore prima, la raffica non e' dichiarata.
    val fused = fuse(bundle(ProviderRegistry.OPENWEATHERMAP, PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING)))
    assertEquals(3, fused.hourOf(FusionVariables.WIND_GUST, 70.0))
    assertEquals(3, fused.hourOf(FusionVariables.UV_INDEX, 8.0))
  }
}
