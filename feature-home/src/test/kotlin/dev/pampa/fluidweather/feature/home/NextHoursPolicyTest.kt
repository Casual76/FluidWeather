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

  private fun level(percent: Double) = when { percent >= 60.0 -> WET; percent >= 25.0 -> UNCERTAIN; else -> DRY }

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
      val headline = WeatherBriefPresentation.headline(NextHoursRainPolicy.agreed(b, now, shown, emptyList()))
      val where = "${b.precipitation.state} ${b.precipitation.evidence.map { it.type }} $first $then: $headline, ${shown.now}, ${shown.outlook}"
      assertEquals(where, when {
        headline.isWet -> WET
        headline.isDry -> DRY
        else -> UNCERTAIN
      }, shown.now)
      assertTrue(where, headline != BriefRainHeadline.UNAVAILABLE && headline != BriefRainHeadline.UNCERTAIN)
      // Il quarto d'ora puo' togliere «asciutto», mai «probabile»: livello, inizio e frase sono quelli delle ore.
      val doubt = b.precipitation.state == PrecipitationState.WET || b.precipitation.state == PrecipitationState.UNCERTAIN
      assertEquals(where, if (level(first) == DRY && doubt) UNCERTAIN else level(first), shown.now)
      assertEquals(where, if (level(first) == WET) 0 else if (level(then) == WET) 8 else null, shown.firstWetIndex)
      assertEquals(where, when (shown.now to if (then == first) shown.now else level(then)) {
        DRY to DRY -> NextHoursOutlook.ALL_DRY
        WET to WET -> NextHoursOutlook.ALL_WET
        DRY to WET, UNCERTAIN to WET -> NextHoursOutlook.RAIN_LATER
        WET to UNCERTAIN -> NextHoursOutlook.RAIN_NOW
        // Una finestra che dura piu' del grafico non ha una fine da dire.
        UNCERTAIN to UNCERTAIN, UNCERTAIN to DRY -> NextHoursOutlook.UNCERTAIN
        WET to DRY -> NextHoursOutlook.RAIN_UNTIL
        else -> NextHoursOutlook.DRY_WINDOW
      }, shown.outlook)
      // Le percentuali restano quelle delle ore: si mette d'accordo la parola, non il numero.
      assertEquals(where, first, shown.steps.first().probabilityPercent, 0.0)
      checked++
    }
    assertEquals(81, checked)
  }

  @Test
  fun `la condizione di adesso va d'accordo col titolo, nei due versi`() {
    fun condition(current: WeatherKind?, hour: WeatherKind, percent: Double): WeatherKind? {
      val b = brief(PrecipitationState.DRY, model).copy(current = CurrentWeatherSummary(current, 12.0, listOf(WeatherEvidence("open-meteo", model))))
      return NextHoursRainPolicy.agreed(b, now, timeline { percent }, listOf(FusedHour(now - Math.floorMod(now, 3_600_000L), emptyMap(), hour)))!!.current!!.kind
    }
    assertEquals("asciutto non sta sopra l'icona della pioggia", WeatherKind.CLOUDY, condition(WeatherKind.RAIN, WeatherKind.RAIN, 5.0))
    assertEquals(WeatherKind.PARTLY_CLOUDY, condition(WeatherKind.RAIN, WeatherKind.PARTLY_CLOUDY, 5.0))
    assertEquals(WeatherKind.RAIN, condition(WeatherKind.CLOUDY, WeatherKind.CLOUDY, 95.0))
    assertEquals(WeatherKind.THUNDERSTORM, condition(null, WeatherKind.THUNDERSTORM, 95.0))
  }

  @Test
  fun `il titolo dice chi vede la pioggia, e che i segnali discordano solo dove restano incerti`() {
    fun title(b: WeatherBrief, percent: Double) = WeatherBriefPresentation.headline(NextHoursRainPolicy.agreed(b, now, timeline { percent }, emptyList()))
    val conflict = brief(PrecipitationState.UNCERTAIN, model, radar, conflict = true)
    val radarSees = conflict.copy(precipitation = conflict.precipitation.copy(evidence = listOf(
      WeatherEvidence("open-meteo", model, precipitationState = PrecipitationState.DRY), WeatherEvidence("radar", radar, precipitationState = PrecipitationState.WET))))
    assertEquals(BriefRainHeadline.RADAR_WET, title(radarSees, 71.0))
    assertEquals(BriefRainHeadline.CONFLICT, title(radarSees, 45.0))
    assertEquals(BriefRainHeadline.MODEL_WET, title(brief(PrecipitationState.DRY, model), 95.0))
    assertEquals(BriefRainHeadline.WET, title(brief(PrecipitationState.WET, model, radar), 95.0))
    assertEquals(BriefRainHeadline.POSSIBLE, title(brief(PrecipitationState.WET, model), 15.0))
    assertEquals(BriefRainHeadline.POSSIBLE, title(brief(PrecipitationState.DRY, model), 45.0))
    // Senza un quarto d'ora le ore bastano per la pioggia, non per l'asciutto.
    val nothing = brief(PrecipitationState.UNAVAILABLE).copy(timeline = emptyList())
    assertEquals(BriefRainHeadline.MODEL_WET, title(nothing, 95.0))
    assertEquals(BriefRainHeadline.POSSIBLE, title(nothing, 45.0))
    assertEquals(BriefRainHeadline.UNAVAILABLE, title(nothing, 15.0))
  }
}
