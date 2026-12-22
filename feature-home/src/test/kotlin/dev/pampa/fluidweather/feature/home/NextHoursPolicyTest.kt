package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.core.weather.NextHoursState.DRY
import dev.pampa.fluidweather.core.weather.NextHoursState.UNCERTAIN
import dev.pampa.fluidweather.core.weather.NextHoursState.WET
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Una verita' sola nel riquadro della pioggia: quando c'e' la timeline «prossime 2 ore», il suo primo tratto e il titolo
 * dicono la stessa cosa su adesso, qualunque cosa vedano le fonti di qui e qualunque cosa dicano le ore.
 */
class NextHoursPolicyTest {

  private val now = 1_788_330_000_000L

  private fun timeline(probability: (Int) -> Double): NextHoursTimeline = NextHoursTimelineModel.of(
    (0..120 step 5).map {
      ShortRangeRainStep(now + it * 60_000L, it, probability(it), null, null, ShortRangeSourceWeights(0.0, 0.0, 1.0), setOf(WeatherEvidenceType.MODEL))
    },
  )!!

  private fun brief(state: PrecipitationState, vararg types: WeatherEvidenceType, conflict: Boolean = false): WeatherBrief {
    val evidence = types.map { WeatherEvidence("fonte", it, precipitationState = state.takeIf { s -> s != PrecipitationState.UNAVAILABLE && s != PrecipitationState.UNCERTAIN }) }
    val limits = buildSet {
      if (types.toList() == listOf(WeatherEvidenceType.MODEL)) add(WeatherEvidenceLimit.MODEL_ONLY)
      if (conflict) add(WeatherEvidenceLimit.CONFLICTING_SIGNALS)
    }
    val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY)
    return WeatherBrief(LocalPrecipitationAssessment(state, now, evidence = evidence, limits = limits), timeline =
      listOf(PrecipitationPeriod(WeatherInterval(now, now + 3_600_000L), PrecipitationState.DRY, 0.0, 3.0, listOf(model), PrecipitationPeriodRole.FORECAST)))
  }

  private val model = WeatherEvidenceType.MODEL
  private val radar = WeatherEvidenceType.RADAR_ESTIMATE

  @Test
  fun `senza una previsione del brief la timeline non compare, neanche se sembra tutto asciutto`() {
    assertNull(NextHoursRainPolicy.shown(null, now, timeline { 5.0 }))
    assertNull(NextHoursRainPolicy.shown(brief(PrecipitationState.DRY, model).copy(timeline = emptyList()), now, timeline { 5.0 }))
    assertNull(NextHoursRainPolicy.shown(brief(PrecipitationState.DRY, model), now, null))
  }

  @Test
  fun `se il brief e le ore sono d'accordo non si tocca niente`() {
    val dry = timeline { if (it < 90) 10.0 else 80.0 }
    assertSame(dry, NextHoursRainPolicy.shown(brief(PrecipitationState.DRY, model), now, dry))
    val wet = timeline { 80.0 }
    assertSame(wet, NextHoursRainPolicy.shown(brief(PrecipitationState.WET, model), now, wet))
  }

  @Test
  fun `titolo e primo tratto dicono la stessa cosa in ogni combinazione`() {
    val briefs = listOf(
      brief(PrecipitationState.DRY, model), brief(PrecipitationState.WET, model), brief(PrecipitationState.DRY, radar), brief(PrecipitationState.WET, radar),
      brief(PrecipitationState.DRY, model, radar), brief(PrecipitationState.WET, model, radar), brief(PrecipitationState.UNAVAILABLE),
      brief(PrecipitationState.UNCERTAIN, model), brief(PrecipitationState.UNCERTAIN, model, radar, conflict = true),
    )
    var checked = 0
    for (b in briefs) for (first in listOf(10.0, 45.0, 80.0)) for (then in listOf(10.0, 45.0, 80.0)) {
      val shown = NextHoursRainPolicy.shown(b, now, timeline { if (it < 40) first else then })!!
      val headline = WeatherBriefPresentation.headline(NextHoursRainPolicy.agreed(b, shown))
      val where = "${b.precipitation.state} ${b.precipitation.evidence.map { it.type }} $first $then: $headline, ${shown.now}, ${shown.outlook}"
      assertEquals(where, when {
        headline.isWet -> WET
        headline.isDry -> DRY
        else -> UNCERTAIN
      }, shown.now)
      assertTrue(where, headline != BriefRainHeadline.UNAVAILABLE && headline != BriefRainHeadline.UNCERTAIN)
      // La frase su due ore non smentisce adesso.
      val allowed = when (shown.outlook) {
        NextHoursOutlook.ALL_DRY -> setOf(DRY)
        NextHoursOutlook.ALL_WET, NextHoursOutlook.RAIN_NOW -> setOf(WET)
        NextHoursOutlook.RAIN_LATER -> setOf(DRY, UNCERTAIN)
        NextHoursOutlook.DRY_WINDOW, NextHoursOutlook.UNCERTAIN -> setOf(DRY, UNCERTAIN, WET)
      }
      assertTrue(where, shown.now in allowed)
      // Le percentuali restano quelle delle ore: si mette d'accordo la parola, non il numero.
      assertEquals(where, first, shown.steps.first().probabilityPercent, 0.0)
      checked++
    }
    assertEquals(81, checked)
  }

  @Test
  fun `in disaccordo e' possibile, ma la pioggia vista dal radar e' pioggia`() {
    fun now(b: WeatherBrief, percent: Double) = NextHoursRainPolicy.shown(b, now, timeline { percent })!!.now
    assertEquals(UNCERTAIN, now(brief(PrecipitationState.DRY, model), 45.0))
    assertEquals(UNCERTAIN, now(brief(PrecipitationState.DRY, model), 80.0))
    assertEquals(UNCERTAIN, now(brief(PrecipitationState.WET, model), 15.0))
    assertEquals(WET, now(brief(PrecipitationState.WET, radar), 15.0))
    assertEquals(DRY, now(brief(PrecipitationState.UNAVAILABLE), 15.0))
  }
}
