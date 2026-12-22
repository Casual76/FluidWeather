package dev.pampa.fluidweather.feature.appwidget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import dev.pampa.fluidweather.core.model.ProviderCurrent
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.LocalPrecipitationAssessment
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationPeriod
import dev.pampa.fluidweather.core.model.PrecipitationPeriodRole
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherEvidence
import dev.pampa.fluidweather.core.model.WeatherInterval
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.weather.LocalPrecipitationEvaluator
import dev.pampa.fluidweather.core.weather.NextHoursOutlook
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleanPoint
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.cleaning.FilteredPoint
import dev.pampa.fluidweather.nowcast.tide.TidalSummary
import dev.pampa.fluidweather.nowcast.tide.TideSource
import dev.pampa.fluidweather.strings.R
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-3 · I modelli puri della famiglia Widget 4.0: le barre della pioggia (5 e 10 minuti), la finestra asciutta,
 * la frase della Home, l'eta' dichiarata, la risposta «sì/no», il barometro con le soglie della pagina Pressione, il
 * verdetto riletto dallo storico, le taglie della vetrina e il budget verticale.
 */
class WidgetFamilyModelsTest {

  private val now = 1_788_330_000_000L
  private val zone = ZoneId.of("Europe/Rome")

  private fun step(lead: Int, probability: Double, rate: Double? = null) = ShortRangeRainStep(
    timestampMillis = now + lead * 60_000L,
    leadMinutes = lead,
    probabilityPercent = probability,
    rateMmPerHour = rate,
    rateBandMmPerHour = null,
    weights = ShortRangeSourceWeights(0.5, 0.0, 0.5),
    evidence = setOf(WeatherEvidenceType.RADAR_ESTIMATE, WeatherEvidenceType.MODEL),
  )

  private val point = GeoPoint(43.8, 11.2)
  private val place = Place(7, "Firenze", null, point.latitude, point.longitude, "Europe/Rome")

  private fun evidence(type: WeatherEvidenceType, state: PrecipitationState) = WeatherEvidence(
    sourceId = type.name, type = type, downloadedAtMillis = now - 60_000, sourceTimestampMillis = now - 120_000,
    precipitationState = state,
  )

  /** Un brief vero: lo stato di adesso dal radar e i periodi previsti della prossima ora. */
  private fun brief(nowState: PrecipitationState, forecast: List<PrecipitationPeriod>) = WeatherBrief(
    precipitation = LocalPrecipitationAssessment(
      nowState, now, place, point, listOf(evidence(WeatherEvidenceType.RADAR_ESTIMATE, nowState)),
      horizon = WeatherInterval(now, now + 600_000),
    ),
    timeline = forecast,
  )

  private fun period(fromMinutes: Int, toMinutes: Int, state: PrecipitationState) = PrecipitationPeriod(
    interval = WeatherInterval(now + fromMinutes * 60_000L, now + toMinutes * 60_000L),
    state = state,
    evidence = listOf(evidence(WeatherEvidenceType.MODEL, state)),
    role = PrecipitationPeriodRole.FORECAST,
  )

  private fun timeline(upTo: Int = 120, probability: (Int) -> Double): NextHoursTimeline =
    NextHoursTimelineModel.of((0..upTo step 5).map { step(it, probability(it), if (probability(it) >= 50) 1.0 + it / 100.0 else null) })!!

  // ------------------------------------------------------------------------------------------------ barre

  @Test
  fun `l'ora a 5 minuti sono dodici barre, una per passo, coi passi veri`() {
    val t = timeline { if (it < 40) 5.0 else 70.0 }
    val bars = RainWidgetModels.bars(t, RainBarSpan.NEXT_HOUR)
    assertEquals(12, bars.size)
    assertEquals((0 until 60 step 5).toList(), bars.map { it.leadMinutes })
    assertEquals(now + 35 * 60_000L, bars[7].timestampMillis)
    assertEquals(NextHoursState.DRY, bars[7].state)
    assertEquals(NextHoursState.WET, bars[8].state)
    assertEquals(0.7f, bars[8].heightFraction, 1e-6f)
    // Un passo asciutto resta un segno basso, non un buco.
    assertEquals(RainWidgetModels.MIN_BAR_FRACTION, bars[0].heightFraction, 1e-6f)
  }

  @Test
  fun `le 2 ore a 10 minuti prendono il passo piu' piovoso di ogni barra`() {
    val t = timeline { if (it == 45) 90.0 else 5.0 }
    val bars = RainWidgetModels.bars(t, RainBarSpan.NEXT_TWO_HOURS)
    assertEquals(12, bars.size)
    assertEquals((0 until 120 step 10).toList(), bars.map { it.leadMinutes })
    // La barra 40-50 vede il 90% del passo 45, ma comincia all'istante del passo 40.
    assertEquals(90.0, bars[4].probabilityPercent, 1e-9)
    assertEquals(now + 40 * 60_000L, bars[4].timestampMillis)
    assertEquals(NextHoursState.WET, bars[4].state)
    assertEquals(1.45, bars[4].rateMmPerHour!!, 1e-9)
    assertEquals(NextHoursState.DRY, bars[3].state)
  }

  @Test
  fun `le barre si fermano dove finisce la timeline, senza inventare`() {
    val t = timeline(upTo = 30) { 10.0 }
    assertEquals(listOf(0, 5, 10, 15, 20, 25, 30), RainWidgetModels.bars(t, RainBarSpan.NEXT_HOUR).map { it.leadMinutes })
    assertEquals(listOf(0, 10, 20, 30), RainWidgetModels.bars(t, RainBarSpan.NEXT_TWO_HOURS).map { it.leadMinutes })
  }

  @Test
  fun `una barra e' nella finestra asciutta solo se lo sono tutti i suoi passi`() {
    // Pioggia adesso, poi asciutto da 30 a 75, poi di nuovo pioggia: la finestra e' 30-75.
    val t = timeline { if (it in 30..75) 10.0 else 80.0 }
    assertEquals(NextHoursOutlook.DRY_WINDOW, t.outlook)
    val five = RainWidgetModels.bars(t, RainBarSpan.NEXT_HOUR)
    assertEquals((30 until 60 step 5).toList(), five.filter { it.inDryWindow }.map { it.leadMinutes })
    val ten = RainWidgetModels.bars(t, RainBarSpan.NEXT_TWO_HOURS)
    assertEquals(listOf(30, 40, 50, 60, 70), ten.filter { it.inDryWindow }.map { it.leadMinutes })
    assertFalse(ten.first { it.leadMinutes == 20 }.inDryWindow)
  }

  @Test
  fun `la scelta delle barre dipende dalla larghezza della cella`() {
    assertEquals(RainBarSpan.NEXT_HOUR, RainBarSpan.forWidth(110f))
    assertEquals(RainBarSpan.NEXT_HOUR, RainBarSpan.forWidth(219f))
    assertEquals(RainBarSpan.NEXT_TWO_HOURS, RainBarSpan.forWidth(250f))
  }

  // ------------------------------------------------------------------------------------------------ frase

  @Test
  fun `la frase e' quella della Home per ogni riassunto`() {
    fun line(t: NextHoursTimeline) = RainWidgetModels.summary(t)
    assertEquals(WidgetLine(R.string.next_hours_all_dry), line(timeline { 5.0 }).first)
    assertEquals(WidgetLine(R.string.next_hours_dry_until, listOf(now + 60 * 60_000L)), line(timeline(upTo = 60) { 5.0 }).first)
    assertEquals(WidgetLine(R.string.next_hours_all_wet), line(timeline { 80.0 }).first)
    assertEquals(WidgetLine(R.string.next_hours_rain_now), line(timeline { if (it < 40) 80.0 else 40.0 }).first)
    assertEquals(
      WidgetLine(R.string.next_hours_rain_later, listOf(now + 35 * 60_000L)),
      line(timeline { if (it < 35) 10.0 else 70.0 }).first,
    )
    assertEquals(WidgetLine(R.string.next_hours_uncertain), line(timeline { 40.0 }).first)
    // La finestra finisce quando ricomincia la pioggia (80), non all'ultimo passo asciutto.
    val window = line(timeline { if (it in 30..75) 10.0 else 80.0 })
    assertEquals(WidgetLine(R.string.next_hours_dry_window, listOf(now + 30 * 60_000L, now + 80 * 60_000L)), window.first)
    assertEquals(WidgetLine(R.string.next_hours_dry_window_a11y, listOf(now + 30 * 60_000L, now + 80 * 60_000L)), window.second)
  }

  @Test
  fun `senza timeline parla il brief, o si dice che non ci sono dati`() {
    val none = RainWidgetModels.of(null, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.UNAVAILABLE, null, now)
    assertFalse(none.available)
    assertEquals(WidgetLine(R.string.widget_rain_no_data), none.line)
    assertNull(none.headline)
    assertFalse("senza dati non c'e' un'eta' da dichiarare", none.stale)

    val brief = RainWidgetModels.of(null, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.MODEL_WET, now - 10 * 60_000L, now)
    assertEquals(BriefRainHeadline.MODEL_WET, brief.headline)
    assertEquals(WidgetLine(R.string.widget_rain_brief_only), brief.line)
  }

  @Test
  fun `l'eta' della pioggia si dichiara da mezz'ora`() {
    val t = timeline { 5.0 }
    assertFalse(RainWidgetModels.of(t, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now - 29 * 60_000L, now).stale)
    val old = RainWidgetModels.of(t, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now - 30 * 60_000L, now)
    assertTrue(old.stale)
    assertEquals(30L, old.ageMinutes)
    // Un istante nel futuro (orologio spostato) non e' un'eta': si dichiara, perche' non si sa.
    assertTrue(RainWidgetModels.of(t, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now + 60_000L, now).stale)
  }

  // ------------------------------------------------------------------------------------------- sì/no

  @Test
  fun `la risposta si o no viene dalla stessa timeline`() {
    val now0 = RainWidgetModels.compact(timeline { if (it < 20) 80.0 else 10.0 }, RainForecastHint.None, BriefRainHeadline.MODEL_WET, now, now)
    assertEquals(RainAnswer.YES, now0.answer)
    assertNull(now0.atMillis)
    // La stessa frase della Home: dalla timeline futura non si deduce che piove adesso, si dice «probabile».
    assertEquals(WidgetLine(R.string.next_hours_rain_now), now0.line)

    val later = RainWidgetModels.compact(timeline { if (it < 35) 10.0 else 70.0 }, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now, now)
    assertEquals(RainAnswer.YES, later.answer)
    assertEquals(now + 35 * 60_000L, later.atMillis)
    assertEquals(WidgetLine(R.string.widget_rain_yes_at, listOf(now + 35 * 60_000L)), later.line)
    assertEquals(WidgetLine(R.string.next_hours_rain_later, listOf(now + 35 * 60_000L)), later.detail)

    val dry = RainWidgetModels.compact(timeline { 5.0 }, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now, now)
    assertEquals(RainAnswer.NO, dry.answer)
    assertEquals(WidgetLine(R.string.widget_rain_no_until, listOf(now + 120 * 60_000L)), dry.line)

    assertEquals(RainAnswer.MAYBE, RainWidgetModels.compact(timeline { 40.0 }, RainForecastHint.None, BriefRainHeadline.UNCERTAIN, now, now).answer)
  }

  @Test
  fun `senza timeline e senza previsione il brief parla solo di adesso, mai di quello che e' in vista`() {
    fun compact(h: BriefRainHeadline) = RainWidgetModels.compact(null, RainForecastHint.None, h, now, now)
    // R1-3 della review: «asciutto adesso» non e' «niente pioggia in vista».
    val dryNow = compact(BriefRainHeadline.RADAR_NO_ECHO)
    assertEquals(RainAnswer.NO, dryNow.answer)
    assertNull(dryNow.atMillis)
    assertEquals(WidgetLine(R.string.widget_rain_not_now), dryNow.line)
    val wetNow = compact(BriefRainHeadline.RADAR_WET)
    assertEquals(RainAnswer.YES, wetNow.answer)
    // La stessa frase del widget grande, che dice «piove adesso» solo se qualcuno la vede.
    assertEquals(WidgetLine(0, headline = BriefRainHeadline.RADAR_WET), wetNow.line)
    assertEquals(wetNow.line.headline, RainWidgetModels.of(null, RainBarSpan.NEXT_HOUR, RainForecastHint.None, BriefRainHeadline.RADAR_WET, now, now).headline)
    val conflict = compact(BriefRainHeadline.CONFLICT)
    assertEquals(RainAnswer.MAYBE, conflict.answer)
    assertEquals(WidgetLine(0, headline = BriefRainHeadline.CONFLICT), conflict.line)
    val unknown = RainWidgetModels.compact(null, RainForecastHint.None, BriefRainHeadline.UNAVAILABLE, null, now)
    assertEquals(RainAnswer.UNKNOWN, unknown.answer)
    assertEquals(WidgetLine(R.string.widget_rain_unknown), unknown.line)
  }

  @Test
  fun `a timeline nascosta la risposta segue la previsione del brief, come la Home`() {
    fun compact(hint: RainForecastHint, h: BriefRainHeadline = BriefRainHeadline.RADAR_NO_ECHO) =
      RainWidgetModels.compact(null, hint, h, now, now)
    val later = compact(RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L))
    assertEquals(RainAnswer.YES, later.answer)
    assertEquals(now + 25 * 60_000L, later.atMillis)
    assertEquals(WidgetLine(R.string.widget_rain_yes_at, listOf(now + 25 * 60_000L)), later.line)
    val already = compact(RainForecastHint(RainForecastKind.WET, now, now + 60 * 60_000L), BriefRainHeadline.MODEL_WET)
    assertEquals(RainAnswer.YES, already.answer)
    assertNull(already.atMillis)
    assertEquals(WidgetLine(0, headline = BriefRainHeadline.MODEL_WET), already.line)
    val maybe = compact(RainForecastHint(RainForecastKind.UNCERTAIN, null, now + 60 * 60_000L))
    assertEquals(RainAnswer.MAYBE, maybe.answer)
    // «No» solo fino a dove la previsione arriva davvero.
    val dry = compact(RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L))
    assertEquals(RainAnswer.NO, dry.answer)
    assertEquals(now + 60 * 60_000L, dry.atMillis)
    assertEquals(WidgetLine(R.string.widget_rain_no_until, listOf(now + 60 * 60_000L)), dry.line)
    // Asciutto con buchi: la frase della Home, «Niente pioggia nei periodi coperti».
    val gap = compact(RainForecastHint(RainForecastKind.DRY, null, null))
    assertEquals(RainAnswer.NO, gap.answer)
    assertEquals(WidgetLine(R.string.rain_quality_forecast_partial_dry), gap.line)
  }

  @Test
  fun `la pioggia osservata adesso vince sulla previsione, e l'incertezza di adesso sull'asciutto previsto`() {
    // R2-1 · Piove adesso e la previsione dice «pioggia piu' tardi» o «incerto»: si risponde «adesso», non «dalle 14:15».
    for (wet in listOf(BriefRainHeadline.WET, BriefRainHeadline.MODEL_WET, BriefRainHeadline.RADAR_WET)) {
      for (hint in listOf(
        RainForecastHint(RainForecastKind.WET, now + 10 * 60_000L, now + 60 * 60_000L),
        RainForecastHint(RainForecastKind.UNCERTAIN, null, now + 60 * 60_000L),
        RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L),
        RainForecastHint.None,
      )) {
        val model = RainWidgetModels.compact(null, hint, wet, now, now)
        assertEquals("$wet $hint", RainAnswer.YES, model.answer)
        assertNull("$wet $hint", model.atMillis)
        assertEquals("$wet $hint", WidgetLine(0, headline = wet), model.line)
      }
    }
    val unsure = RainWidgetModels.compact(null, RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L), BriefRainHeadline.CONFLICT, now, now)
    assertEquals(RainAnswer.MAYBE, unsure.answer)
  }

  @Test
  fun `il widget della pioggia a timeline nascosta dice la previsione del brief`() {
    fun rain(hint: RainForecastHint, h: BriefRainHeadline = BriefRainHeadline.RADAR_NO_ECHO) =
      RainWidgetModels.of(null, RainBarSpan.NEXT_HOUR, hint, h, now - 5 * 60_000L, now)
    val later = rain(RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L))
    assertFalse(later.available)
    assertNull(later.headline)
    assertEquals(WidgetLine(R.string.next_hours_rain_later, listOf(now + 25 * 60_000L)), later.line)
    assertEquals(WidgetLine(R.string.next_hours_rain_now), rain(RainForecastHint(RainForecastKind.WET, now, now + 60 * 60_000L)).line)
    assertEquals(WidgetLine(R.string.next_hours_uncertain), rain(RainForecastHint(RainForecastKind.UNCERTAIN, null, now + 60 * 60_000L)).line)
    assertEquals(
      WidgetLine(R.string.next_hours_dry_until, listOf(now + 60 * 60_000L)),
      rain(RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L)).line,
    )
    assertEquals(WidgetLine(R.string.rain_quality_forecast_partial_dry), rain(RainForecastHint(RainForecastKind.DRY, null, null), BriefRainHeadline.UNAVAILABLE).line)
    // Piove adesso: parla il brief di adesso, non «pioggia dalle 14:15».
    val wetNow = rain(RainForecastHint(RainForecastKind.WET, now + 10 * 60_000L, now + 60 * 60_000L), BriefRainHeadline.RADAR_WET)
    assertEquals(BriefRainHeadline.RADAR_WET, wetNow.headline)
    assertEquals(WidgetLine(R.string.widget_rain_brief_only), wetNow.line)
  }

  @Test
  fun `la previsione del brief si legge dai suoi periodi della prossima ora`() {
    assertEquals(RainForecastHint.None, RainForecastHint.of(null, now))
    val wet = RainForecastHint.of(brief(PrecipitationState.DRY, listOf(period(0, 25, PrecipitationState.DRY), period(25, 60, PrecipitationState.WET))), now)
    assertEquals(RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L), wet)
    val dry = RainForecastHint.of(brief(PrecipitationState.DRY, listOf(period(0, 60, PrecipitationState.DRY))), now)
    assertEquals(RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L), dry)
    // Il pezzo fino al prossimo quarto d'ora e' sempre un buco (l'evaluator non riparte un quarto): si salta.
    val boundary = RainForecastHint.of(brief(PrecipitationState.DRY, listOf(period(10, 60, PrecipitationState.DRY))), now)
    assertEquals(RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L), boundary)
    // Un buco piu' lungo di un quarto d'ora all'inizio non e' un bordo: non si sa fino a quando.
    val gap = RainForecastHint.of(brief(PrecipitationState.DRY, listOf(period(20, 60, PrecipitationState.DRY))), now)
    assertEquals(RainForecastHint(RainForecastKind.DRY, null, null), gap)
  }

  // -------------------------------------------------------------------------------------------- barometro

  private fun filtered(minutesAgo: Int, level: Double) = FilteredPoint(
    timestampMillis = now - minutesAgo * 60_000L,
    levelHpa = level,
    trendHpaPerHour = 0.0,
    levelSigmaHpa = 0.1,
    trendSigmaHpaPerHour = 0.05,
  )

  private fun cleaning(vararg points: FilteredPoint, altitude: AltitudeSource = AltitudeSource.MEASURED) = CleaningResult(
    cleaned = points.map { CleanPoint(it.timestampMillis, it.levelHpa, it.levelHpa, 0.05, null, latitude = null, longitude = null, altitudeSource = altitude) }
      .sortedBy { it.timestampMillis },
    filtered = points.sortedBy { it.timestampMillis },
    rejected = emptyList(),
    discardedBursts = emptyList(),
    tide = TidalSummary(TideSource.NONE, 0.0, 0.0, 0.0),
  )

  @Test
  fun `il barometro dice il livello e la differenza con tre ore prima, con le soglie della pagina Pressione`() {
    fun model(delta: Double) = BarometerWidgetModels.fromSensor(
      cleaning(filtered(185, 1016.0 - delta), filtered(60, 1015.0), filtered(5, 1016.0)),
      now,
    )!!
    val calm = model(-0.3)
    assertEquals(PressureSource.SENSOR, calm.source)
    assertEquals(1016.0, calm.pressureHpa!!, 1e-9)
    assertEquals(-0.3, calm.delta3hHpa!!, 1e-9)
    assertEquals(PressureDirection.STEADY, calm.direction)
    assertEquals(PressureTendency.NORMAL, calm.tendency)
    assertEquals(PressureDirection.FALLING, model(-1.0).direction)
    assertEquals(PressureTendency.NORMAL, model(-1.0).tendency)
    assertEquals(PressureTendency.CHANGE, model(-1.7).tendency)
    assertEquals(PressureTendency.STORM, model(-3.1).tendency)
    assertEquals(PressureDirection.RISING, model(0.5).direction)
    assertFalse(calm.stale)
  }

  @Test
  fun `senza un punto vicino a tre ore fa la tendenza non si inventa`() {
    val model = BarometerWidgetModels.fromSensor(cleaning(filtered(100, 1015.0), filtered(5, 1016.0)), now)!!
    assertNull(model.delta3hHpa)
    assertNull(model.direction)
    assertNull(model.tendency)
    assertNull(BarometerWidgetModels.fromSensor(cleaning(), now))
  }

  @Test
  fun `una misura del barometro di novanta minuti fa e' vecchia`() {
    assertTrue(BarometerWidgetModels.fromSensor(cleaning(filtered(90, 1016.0)), now)!!.stale)
    assertFalse(BarometerWidgetModels.fromSensor(cleaning(filtered(89, 1016.0)), now)!!.stale)
  }

  private fun hour(offsetMinutes: Int, pressure: Double?) = FusedHour(
    timestampMillis = now + offsetMinutes * 60_000L,
    values = pressure?.let { mapOf(FusionVariables.PRESSURE_MSL to FusedValue(it, emptyList())) }.orEmpty(),
    kind = null,
  )

  @Test
  fun `fuori casa la pressione e' quella dei provider, mai mescolata col sensore`() {
    val hours = listOf(hour(-180, 1012.0), hour(-60, 1011.0), hour(0, 1010.0))
    val providers = BarometerWidgetModels.of(false, cleaning(filtered(5, 1020.0)), hours, now - 10 * 60_000L, now)
    assertEquals(PressureSource.PROVIDERS, providers.source)
    assertEquals(1010.0, providers.pressureHpa!!, 1e-9)
    assertEquals(-2.0, providers.delta3hHpa!!, 1e-9)
    assertEquals(PressureTendency.CHANGE, providers.tendency)
    // Dove vale, il sensore vince.
    assertEquals(PressureSource.SENSOR, BarometerWidgetModels.of(true, cleaning(filtered(5, 1020.0)), hours, now, now).source)
    // Il sensore senza storia lascia il posto ai provider; senza niente il widget e' vuoto.
    assertEquals(PressureSource.PROVIDERS, BarometerWidgetModels.of(true, null, hours, now, now).source)
    assertTrue(BarometerWidgetModels.of(true, null, emptyList(), null, now).isEmpty)
  }

  // --------------------------------------------------------------------------------- adesso

  @Test
  fun `il widget Adesso dichiara i dati vecchi e la previsione al posto dell'osservazione`() {
    val snapshot = WeatherSnapshot(
      WeatherSnapshot.GPS_KEY, 45.46, 9.19, now - 95 * 60_000L, emptyList(),
      FusedForecast(listOf(FusedHour(now + 10 * 60_000L, mapOf(FusionVariables.TEMPERATURE to FusedValue(18.0, emptyList())), null)), emptyMap()),
      null,
    )
    val main = AppWidgetModelBuilder.of(snapshot, "Milano", null, now, AppWidgetTier.SMALL, zone)
    val compact = CompactNowModels.of(main, now)
    assertEquals(18.0, compact.temperatureC!!, 1e-9)
    assertEquals(now + 10 * 60_000L, compact.forecastAtMillis)
    assertTrue(compact.stale)
    assertEquals(95L, compact.ageMinutes)
    val fresh = CompactNowModels.of(AppWidgetModelBuilder.of(snapshot.copy(fetchedAtMillis = now - 89 * 60_000L), "Milano", null, now, AppWidgetTier.SMALL, zone), now)
    assertFalse(fresh.stale)
  }

  // ----------------------------------------------------------------------- dati della famiglia, insieme

  @Test
  fun `fuori casa il barometro non entra nella pioggia, e senza istantanea non c'e' niente`() {
    val empty = WidgetFamily.models(WidgetFamilyInputs.empty(now, zone)).first
    assertFalse(empty.rain.getValue(RainBarSpan.NEXT_HOUR).available)
    assertEquals(RainAnswer.UNKNOWN, empty.compactRain.answer)
    assertTrue(empty.compactNow.isEmpty)
    assertTrue(empty.barometer.isEmpty)

    val hours = (0..3).map { FusedHour(now + it * 3_600_000L, mapOf(FusionVariables.PRESSURE_MSL to FusedValue(1010.0, emptyList())), null) }
    val snapshot = WeatherSnapshot("place-7", 43.8, 11.2, now - 5 * 60_000L, emptyList(), FusedForecast(hours, emptyMap()), null)
    val inputs = WidgetFamilyInputs.empty(now, zone).copy(
      placeName = "Firenze",
      placeId = 7L,
      snapshot = snapshot,
      cleaning = cleaning(filtered(5, 1030.0)),
      barometerApplies = false,
    )
    val models = WidgetFamily.models(inputs).first
    assertEquals(PressureSource.PROVIDERS, models.barometer.source)
    assertEquals(1010.0, models.barometer.pressureHpa!!, 1e-9)
    assertEquals("Firenze", models.placeName)
  }

  // ---------------------------------------------------------------------------- taglie e budget verticale

  @Test
  fun `la vetrina mostra la taglia che il launcher sceglierebbe`() {
    assertEquals(WidgetFamilySizes.SquareBroad, WidgetFamilySizes.bucketFor(DpSize(158.dp, 158.dp), WidgetFamilySizes.Rain))
    assertEquals(WidgetFamilySizes.Square, WidgetFamilySizes.bucketFor(DpSize(134.dp, 158.dp), WidgetFamilySizes.Rain))
    assertEquals(WidgetFamilySizes.Wide, WidgetFamilySizes.bucketFor(DpSize(338.dp, 158.dp), WidgetFamilySizes.Rain))
    assertEquals(WidgetFamilySizes.WideTall, WidgetFamilySizes.bucketFor(DpSize(338.dp, 354.dp), WidgetFamilySizes.Rain))
    assertEquals(WidgetFamilySizes.Cell, WidgetFamilySizes.bucketFor(DpSize(73.dp, 73.dp), WidgetFamilySizes.Now))
    assertEquals(WidgetFamilySizes.Strip, WidgetFamilySizes.bucketFor(DpSize(158.dp, 73.dp), WidgetFamilySizes.Now))
    assertEquals(WidgetFamilySizes.StripBroad, WidgetFamilySizes.bucketFor(DpSize(158.dp, 73.dp), WidgetFamilySizes.RainAnswer))
    assertEquals(WidgetFamilySizes.StripTall, WidgetFamilySizes.bucketFor(DpSize(134.dp, 73.dp), WidgetFamilySizes.RainAnswer))
    assertEquals(WidgetFamilySizes.Tiny, WidgetFamilySizes.bucketFor(DpSize(73.dp, 73.dp), WidgetFamilySizes.RainAnswer))
    // Piu' piccola di tutte: la piu' piccola, come AOSP.
    assertEquals(WidgetFamilySizes.Tiny, WidgetFamilySizes.bucketFor(DpSize(20.dp, 20.dp), WidgetFamilySizes.Now))
    assertEquals(setOf(AppWidgetTier.SMALL, AppWidgetTier.MEDIUM, AppWidgetTier.LARGE), WidgetFamilySizes.tiersOf(WidgetFamilySizes.Rain))
    assertEquals(setOf(AppWidgetTier.SMALL), WidgetFamilySizes.tiersOf(WidgetFamilySizes.Now))
  }

  @Test
  fun `le barre hanno sempre un'altezza, e col carattere grande cedono il posto ai testi`() {
    val normal = RainWidgetLayout.plan(110f, 110f, 1f, stale = false).trackDp
    val large = RainWidgetLayout.plan(110f, 110f, 1.3f, stale = false).trackDp
    assertTrue("$large < $normal", large < normal)
    assertTrue(large >= RainWidgetLayout.MIN_TRACK_DP)
    assertEquals(RainWidgetLayout.MAX_TRACK_DP, RainWidgetLayout.plan(250f, 400f, 1f, stale = false).trackDp, 0f)
    assertEquals(RainWidgetLayout.MIN_TRACK_DP, RainWidgetLayout.plan(250f, 40f, 2f, stale = true).trackDp, 0f)
  }

  @Test
  fun `un barometro fermo da oltre novanta minuti lascia il posto ai provider freschi, e lo dice`() {
    val fresh = listOf(hour(-180, 1012.0), hour(0, 1010.0))
    val providers = BarometerWidgetModels.of(true, cleaning(filtered(95, 1020.0)), fresh, now - 5 * 60_000L, now)
    assertEquals(PressureSource.PROVIDERS, providers.source)
    assertEquals(1010.0, providers.pressureHpa!!, 1e-9)
    assertFalse(providers.stale)
    // Se anche i provider sono vecchi, resta il sensore, vecchio e dichiarato.
    val bothOld = BarometerWidgetModels.of(true, cleaning(filtered(95, 1020.0)), fresh, now - 120 * 60_000L, now)
    assertEquals(PressureSource.SENSOR, bothOld.source)
    assertTrue(bothOld.stale)
    assertEquals(PressureSource.SENSOR, BarometerWidgetModels.of(true, cleaning(filtered(95, 1020.0)), emptyList(), null, now).source)
  }

  /** Senza la quota del posto il valore al livello del mare puo' sbagliare di decine di hPa. */
  @Test
  fun `un barometro che non sa la quota lascia il posto ai provider, e senza di loro lo dice`() {
    val hours = listOf(hour(-180, 1012.0), hour(0, 1010.0))
    val blind = cleaning(filtered(185, 1052.0), filtered(5, 1050.0), altitude = AltitudeSource.UNKNOWN)
    assertEquals(PressureSource.PROVIDERS, BarometerWidgetModels.of(true, blind, hours, now, now).source)
    val alone = BarometerWidgetModels.of(true, blind, emptyList(), null, now)
    assertEquals(PressureSource.SENSOR, alone.source)
    assertTrue(alone.altitudeUnknown)
    assertEquals("la tendenza vale lo stesso", -2.0, alone.delta3hHpa!!, 1e-9)
    val ground = cleaning(filtered(5, 1015.0), altitude = AltitudeSource.TERRAIN)
    assertFalse(BarometerWidgetModels.of(true, ground, hours, now, now).altitudeUnknown)
    assertEquals(PressureSource.SENSOR, BarometerWidgetModels.of(true, ground, hours, now, now).source)
  }

  @Test
  fun `i widget della pioggia aprono la pagina della pioggia, il barometro la pressione`() {
    assertEquals(HomeWidget.PRECIPITATION, familyTapTarget(FamilyWidget.RAIN))
    assertEquals(HomeWidget.PRECIPITATION, familyTapTarget(FamilyWidget.RAIN_ANSWER))
    assertEquals(HomeWidget.PRESSURE, familyTapTarget(FamilyWidget.BAROMETER))
    assertNull(familyTapTarget(FamilyWidget.NOW))
  }

  @Test
  fun `il piano della pioggia sta nella cella a ogni grandezza del carattere, fino al 200 per cento`() {
    for (size in WidgetFamilySizes.Rain) {
      for (scale in listOf(1f, 1.3f, 2f)) {
        for (stale in listOf(false, true)) {
          val plan = RainWidgetLayout.plan(size.width.value, size.height.value, scale, stale)
          val where = "${size.width.value}x${size.height.value} $scale stale=$stale"
          assertTrue("$where: ${plan.estimatedHeightDp} > ${size.height.value}", plan.estimatedHeightDp <= size.height.value)
          assertTrue(where, plan.summaryLines >= 1)
          assertTrue(where, plan.trackDp >= RainWidgetLayout.MIN_TRACK_DP)
          if (stale) assertTrue("$where: l'eta' deve restare in vista", plan.header || plan.ageRow)
        }
      }
    }
    val roomy = RainWidgetLayout.plan(250f, 110f, 1f, stale = false)
    assertTrue(roomy.header && roomy.axis)
  }

  // Un brief vero, dall'evaluator dell'app, con «adesso» a 7 minuti dal quarto d'ora: il primo pezzo della prossima ora
  // e' un buco, come sul telefono.
  private val quarter = LocalPrecipitationEvaluator.QUARTER
  private val evalNow = (now / quarter) * quarter + 7 * 60_000L

  private fun evaluated(currentMm: Double?, quarters: List<Double>, fusedProbability: Double?): WidgetFamilyInputs {
    val base = (evalNow / quarter) * quarter
    val bundle = ForecastBundle(
      providerId = "open-meteo",
      fetchedAtMillis = evalNow - 2 * 60_000L,
      latitude = point.latitude,
      longitude = point.longitude,
      hourly = emptyList(),
      // L'indice 0 e' il quarto che finisce fra 8 minuti (gia' cominciato: l'evaluator lo salta), poi uno ogni quarto.
      minutely = quarters.mapIndexed { i, mm -> MinutePoint(base + (i + 1) * quarter, mm) },
      current = currentMm?.let {
        ProviderCurrent(evalNow - 5 * 60_000L, 12.0, if (it > 0) WeatherKind.RAIN else WeatherKind.CLOUDY, it, quarter, evalNow - 2 * 60_000L, true)
      },
      minutelyPrecipitation = PrecipitationAccumulation(quarter, AccumulationAnchor.PRECEDING),
      minutelyPossiblyInterpolated = true,
    )
    val hours = fusedProbability?.let { p ->
      (0..3).map { FusedHour(evalNow + it * 3_600_000L, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(p, emptyList())), null) }
    }.orEmpty()
    val snapshot = WeatherSnapshot("place-7", point.latitude, point.longitude, evalNow - 2 * 60_000L, emptyList(), FusedForecast(hours, emptyMap()), bundle)
    val brief = LocalPrecipitationEvaluator().evaluate(place, point, snapshot, null, evalNow)
    return WidgetFamilyInputs.empty(evalNow, zone).copy(placeName = "Firenze", placeId = 7L, snapshot = snapshot, brief = brief)
  }

  @Test
  fun `con un brief vero che vede la pioggia fra 23 minuti widget e riquadro non dicono «niente pioggia»`() {
    // Le ore dei modelli dicono asciutto (10%), il brief prevede pioggia dal quarto delle 12:30: da li' e' «possibile», come
    // nella Home, e la risposta non e' ne' un si' ne' un no.
    val inputs = evaluated(currentMm = 0.0, quarters = listOf(0.0, 0.0, 1.0, 1.0), fusedProbability = 10.0)
    val rainAt = (evalNow / quarter) * quarter + 2 * quarter
    assertEquals(RainForecastHint(RainForecastKind.WET, rainAt, (evalNow / quarter) * quarter + 4 * quarter), RainForecastHint.of(inputs.brief, evalNow))
    val models = WidgetFamily.models(inputs).first
    assertEquals(RainAnswer.MAYBE, models.compactRain.answer)
    val rain = models.rain.getValue(RainBarSpan.NEXT_HOUR)
    assertEquals(WidgetLine(R.string.next_hours_dry_window, listOf((evalNow / 300_000L) * 300_000L, rainAt)), rain.line)
    assertEquals(NextHoursState.UNCERTAIN, rain.bars.first { it.timestampMillis >= rainAt }.state)
    // Senza le ore dei modelli parla il brief da solo.
    val alone = WidgetFamily.models(evaluated(currentMm = 0.0, quarters = listOf(0.0, 0.0, 1.0, 1.0), fusedProbability = null)).first
    assertEquals(RainAnswer.YES, alone.compactRain.answer)
    assertEquals(rainAt, alone.compactRain.atMillis)
    assertEquals(WidgetLine(R.string.next_hours_rain_later, listOf(rainAt)), alone.rain.getValue(RainBarSpan.NEXT_HOUR).line)
  }

  @Test
  fun `con un brief vero che piove adesso e piu' tardi la risposta e' «adesso»`() {
    val inputs = evaluated(currentMm = 1.0, quarters = listOf(1.0, 0.0, 1.0, 1.0), fusedProbability = null)
    val models = WidgetFamily.models(inputs).first
    assertEquals(RainAnswer.YES, models.compactRain.answer)
    assertNull(models.compactRain.atMillis)
    val rain = models.rain.getValue(RainBarSpan.NEXT_HOUR)
    // Il piccolo dice quello che dice il grande.
    assertEquals(WidgetLine(0, headline = rain.headline), models.compactRain.line)
    assertTrue("${rain.headline}", rain.headline in setOf(BriefRainHeadline.WET, BriefRainHeadline.MODEL_WET, BriefRainHeadline.RADAR_WET))
    // Con le ore d'accordo la risposta e' la stessa; se danno asciutto (10%) nessuno dice «piove adesso» sopra «10%».
    fun with(percent: Double) = WidgetFamily.models(evaluated(currentMm = 1.0, quarters = listOf(1.0, 0.0, 1.0, 1.0), fusedProbability = percent)).first.compactRain
    assertEquals(RainAnswer.YES to null, with(80.0).let { it.answer to it.atMillis })
    assertEquals(RainAnswer.MAYBE, with(10.0).answer)
  }

  @Test
  fun `con un brief vero senza dati di adesso e la previsione asciutta il widget non dice «non so»`() {
    // Niente osservazione di adesso, niente ore fuse: resta la previsione del brief, asciutta, come la Home.
    val inputs = evaluated(currentMm = null, quarters = listOf(0.0, 0.0, 0.0, 0.0), fusedProbability = null)
    val until = (evalNow / quarter) * quarter + 4 * quarter
    val models = WidgetFamily.models(inputs).first
    assertEquals(RainAnswer.NO, models.compactRain.answer)
    assertEquals(until, models.compactRain.atMillis)
    assertEquals(WidgetLine(R.string.widget_rain_no_until, listOf(until)), models.compactRain.line)
    assertEquals(WidgetLine(R.string.next_hours_dry_until, listOf(until)), models.rain.getValue(RainBarSpan.NEXT_HOUR).line)
  }

  @Test
  fun `con un brief vero d'accordo con le ore la timeline si mostra e la risposta va fino in fondo`() {
    val agreed = WidgetFamily.models(evaluated(currentMm = 0.0, quarters = listOf(0.0, 0.0, 0.0, 0.0), fusedProbability = 10.0)).first
    assertTrue(agreed.rain.getValue(RainBarSpan.NEXT_HOUR).available)
    assertEquals(RainAnswer.NO, agreed.compactRain.answer)
    // I passi stanno sui cinque minuti dell'orologio: «fino alle 14:05», non «14:07».
    assertEquals(evalNow / 300_000L * 300_000L + 120 * 60_000L, agreed.compactRain.atMillis)
  }

  @Test
  fun `i modelli d'esempio della vetrina sono pieni e coerenti`() {
    val sample = WidgetFamilyShowcaseSample.models("Milano", now)
    assertTrue(sample.rain.values.all { it.available && it.bars.size == RainWidgetModels.BAR_COUNT })
    assertEquals(RainAnswer.YES, sample.compactRain.answer)
    assertNotNull(sample.compactRain.atMillis)
    assertFalse(sample.compactNow.isEmpty)
    assertFalse(sample.barometer.isEmpty)
  }
}
