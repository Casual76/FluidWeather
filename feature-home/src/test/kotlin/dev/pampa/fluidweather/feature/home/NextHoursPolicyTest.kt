package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.weather.RainForecastPresentation

import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * Ondata 2c-1 · Una verita' sola nel riquadro della pioggia: la timeline «prossime 2 ore» compare solo se il brief ha una
 * previsione e se, nella prima ora (quella del brief), dice la stessa cosa. Altrimenti resta la barra del brief.
 */
class NextHoursPolicyTest {

  private val now = 1_788_330_000_000L

  private fun timeline(probability: (Int) -> Double): NextHoursTimeline = NextHoursTimelineModel.of(
    (0..120 step 5).map {
      ShortRangeRainStep(now + it * 60_000L, it, probability(it), null, null, ShortRangeSourceWeights(0.0, 0.0, 1.0), setOf(WeatherEvidenceType.MODEL))
    },
  )!!

  private fun forecast(kind: RainForecastKind) = RainForecastPresentation(
    kind = kind,
    knownDurationMillis = 3_600_000L,
    hasGaps = false,
    totalAmountMm = null,
    maximumProbabilityPercent = null,
    resolutionMillis = null,
  )

  @Test
  fun `senza una previsione del brief la timeline non compare, neanche se sembra tutto asciutto`() {
    assertNull(HomeRainPresentation.nextHours(forecast(RainForecastKind.NONE), timeline { 5.0 }))
    assertNull(HomeRainPresentation.nextHours(forecast(RainForecastKind.DRY), null))
  }

  @Test
  fun `brief asciutto e timeline asciutta nella prima ora vanno d'accordo`() {
    val dryFirstHour = timeline { if (it < 90) 10.0 else 80.0 }
    assertSame(dryFirstHour, HomeRainPresentation.nextHours(forecast(RainForecastKind.DRY), dryFirstHour))
  }

  @Test
  fun `brief asciutto e pioggia nella prima ora della timeline si contraddicono`() {
    assertNull(HomeRainPresentation.nextHours(forecast(RainForecastKind.DRY), timeline { if (it < 30) 10.0 else 80.0 }))
  }

  @Test
  fun `brief con pioggia vuole pioggia nella prima ora della timeline`() {
    assertNull(HomeRainPresentation.nextHours(forecast(RainForecastKind.WET), timeline { 10.0 }))
    val wet = timeline { if (it in 20..50) 80.0 else 10.0 }
    assertSame(wet, HomeRainPresentation.nextHours(forecast(RainForecastKind.WET), wet))
  }

  @Test
  fun `brief incerto non sta con una timeline tutta asciutta nella prima ora`() {
    assertNull(HomeRainPresentation.nextHours(forecast(RainForecastKind.UNCERTAIN), timeline { 10.0 }))
    val doubtful = timeline { if (it in 10..20) 40.0 else 10.0 }
    assertSame(doubtful, HomeRainPresentation.nextHours(forecast(RainForecastKind.UNCERTAIN), doubtful))
  }
}
