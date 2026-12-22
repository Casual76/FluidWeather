package dev.pampa.fluidweather.feature.home

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.core.weather.radar.Eta
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.Motion
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Una risposta sola sulla pioggia nella Home: titolo, frase, percentuale, chip, tessera e ore vengono dalla stessa fonte e
 * con le stesse soglie. E il giornaliero comincia da oggi, con gli estremi del giorno intero.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "it-rIT-w360dp-h1600dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeOneRainAnswerTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val midnight = LocalDate.of(2026, 7, 10).atStartOfDay(rome).toInstant().toEpochMilli()
  private fun at(h: Int, minute: Int = 0) = midnight + h * hour + minute * 60_000L

  private fun fused(t: Long, pop: Double = 5.0, mm: Double = 0.0, kind: WeatherKind = WeatherKind.PARTLY_CLOUDY, temp: Double = 20.0) = FusedHour(t, mapOf(
    FusionVariables.TEMPERATURE to FusedValue(temp, emptyList()),
    FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList()),
    FusionVariables.PRECIPITATION to FusedValue(mm, emptyList()),
  ), kind)

  /** Il caso della review: 45, 41 e 35% dalle 16 alle 19, poi pioggia; il quarto d'ora di Open-Meteo dice 3%. */
  private fun uncertain(now: Long): HomeUiState {
    val pops = mapOf(16 to 45.0, 17 to 41.0, 18 to 35.0, 19 to 66.0, 20 to 80.0)
    val hours = (-8..30).map { h -> fused(at(h), pops[h] ?: 4.0, if (h in 19..20) 1.0 else 0.0, if (h in 18..20) WeatherKind.RAIN else WeatherKind.PARTLY_CLOUDY) }
    return HomeUiState(loading = false, dataAtMillis = now - 60_000L, fusedHours = hours, snapshotZoneId = rome.id, weatherBrief = dryBrief(now))
      .atTime(now)
  }

  private fun dryBrief(now: Long) = brief(now, PrecipitationState.DRY)

  /** Com'e' adesso per il quarto d'ora del modello; la previsione della prossima ora resta asciutta. */
  private fun brief(now: Long, state: PrecipitationState): WeatherBrief {
    val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY)
    return WeatherBrief(
      LocalPrecipitationAssessment(state, now, evidence = listOf(model), limits = setOf(WeatherEvidenceLimit.MODEL_ONLY)),
      CurrentWeatherSummary(WeatherKind.PARTLY_CLOUDY, 20.0, listOf(model)),
      timeline = (0..3).map { PrecipitationPeriod(WeatherInterval(now + it * 900_000L, now + (it + 1) * 900_000L), PrecipitationState.DRY, 0.0, 3.0, listOf(model), PrecipitationPeriodRole.FORECAST) },
    )
  }

  @Test
  fun `la finestra asciutta c'e' solo dove e' asciutto davvero`() {
    val now = at(16, 11)
    assertEquals(listOf(DecisionChipSpec.UmbrellaFrom(at(19))), HomeDecisionChips.evaluate(uncertain(now), now, rome))
    // Alle 13 l'asciutto e' vero, e finisce dove comincia la pioggia possibile e non dove diventa probabile.
    assertEquals(listOf(DecisionChipSpec.UmbrellaFrom(at(19)), DecisionChipSpec.DryWindow(at(13, 30), at(16))),
      HomeDecisionChips.evaluate(uncertain(at(13, 30)), at(13, 30), rome))
  }

  @Test
  fun `nella zona intermedia il chip dice pioggia possibile, adesso o da quando`() {
    fun chips(now: Long, vararg pops: Pair<Int, Double>) = HomeDecisionChips.evaluate(
      HomeUiState(dataAtMillis = now, fusedHours = (0..24).map { h -> fused(at(h), pops.toMap()[h] ?: 5.0) }), now, rome)
    assertEquals(listOf(DecisionChipSpec.RainPossible(null)), chips(at(14, 20), 14 to 45.0, 15 to 45.0))
    assertEquals(listOf(DecisionChipSpec.RainPossible(at(17)), DecisionChipSpec.DryWindow(at(14, 20), at(17))), chips(at(14, 20), 17 to 40.0))
    assertEquals(emptyList<DecisionChipSpec>(), chips(at(14, 20), 17 to 24.0))
    // Piove adesso e dopo e' solo possibile: niente finestra asciutta.
    assertEquals(listOf(DecisionChipSpec.RainNow()), chips(at(14, 20), *(14..20).map { it to if (it == 14) 90.0 else 40.0 }.toTypedArray()))
  }

  @Test
  fun `la finestra asciutta non copre l'ora in cui piove`() {
    // Piove fra le 14 e le 15: l'ora fusa delle 14 lo dice, qualunque riga usasse il fornitore.
    val bundle = ForecastBundle(ProviderRegistry.OPEN_METEO, at(12), 43.8, 11.2, (0..30).map {
      HourlyPoint(at(it), temperatureC = 20.0, precipitationMm = if (it == 15) 4.0 else 0.0, precipitationProbabilityPercent = if (it == 15) 90.0 else 5.0)
    }, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING))
    val fused = kotlinx.coroutines.runBlocking {
      ForecastFusion(ProviderScoreboard(NoVerifications)).fuse(listOf(ProviderFetch(ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }, bundle, null)), 43.8, 11.2, at(12))
    }
    assertEquals(listOf(DecisionChipSpec.UmbrellaFrom(at(14)), DecisionChipSpec.DryWindow(at(12), at(14))),
      HomeDecisionChips.evaluate(HomeUiState(dataAtMillis = at(12), fusedHours = fused.hours), at(12), rome))
  }

  @Test
  fun `un quarto d'ora a zero non smentisce le ore, e «piove adesso» lo dice solo chi la vede`() {
    val now = at(14)
    val state = HomeUiState(dataAtMillis = now, fusedHours = (0..24).map { h -> fused(at(h), if (h == 14) 80.0 else 5.0) }, weatherBrief = dryBrief(now))
    fun first(s: HomeUiState) = HomeDecisionChips.evaluate(s.atTime(now), now, rome).first()
    assertEquals(DecisionChipSpec.RainNow(seen = false), first(state))
    val radar = WeatherEvidence("radar", WeatherEvidenceType.RADAR_ESTIMATE, precipitationState = PrecipitationState.WET)
    val seen = dryBrief(now).let { it.copy(precipitation = it.precipitation.copy(state = PrecipitationState.WET, evidence = listOf(radar), limits = emptySet())) }
    assertEquals(DecisionChipSpec.RainNow(seen = true), first(state.copy(weatherBrief = seen)))
  }

  @Test
  fun `la condizione della testata e' dell'ora in corso, la temperatura della piu' vicina`() {
    val state = HomeUiState(fusedHours = listOf(fused(at(14), kind = WeatherKind.RAIN, temp = 22.0), fused(at(15), kind = WeatherKind.CLEAR, temp = 26.0)), snapshotZoneId = rome.id)
    assertEquals(HomeHeaderWeather(26.0, WeatherKind.RAIN), state.headerWeather(at(14, 45)))
  }

  @Test
  fun `nessuna icona inventata senza dati, e di notte quella notturna`() {
    assertNull(HomeRainPresentation.icon(null, wet = false, at(12), rome))
    assertNull(HomeRainPresentation.icon(dryBrief(at(12)).copy(current = null), wet = false, at(12), rome))
    assertEquals(RainIcon(WeatherKind.PARTLY_CLOUDY, night = false), HomeRainPresentation.icon(dryBrief(at(12)), wet = false, at(12), rome))
    assertEquals(RainIcon(WeatherKind.PARTLY_CLOUDY, night = true), HomeRainPresentation.icon(dryBrief(at(23)), wet = false, at(23), rome))
    assertEquals(RainIcon(WeatherKind.RAIN, night = true), HomeRainPresentation.icon(null, wet = true, at(23), rome))
  }

  // ------------------------------------------------------------------------------ in scena

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) { Column(Modifier.width(360.dp)) { content() } }
  }
  private fun string(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

  /** Le frasi del riquadro in quest'ordine: titolo, riassunto delle due ore (se c'e'). */
  private fun box(state: HomeUiState, now: Long): List<String?> {
    show { HomeRainOverview(state.weatherBrief, "Bologna", nowMillis = now, showCurrent = false, nextHours = state.nextHours) }
    fun text(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.config
      ?.let { it.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } ?: it.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() }
    return listOf(text("home_rain_headline"), text("home_next_hours_summary"))
  }

  @Test
  fun `il caso della review, 45 per cento adesso e il quarto d'ora asciutto, si dice possibile una volta sola`() {
    val now = at(16, 11)
    val state = uncertain(now)
    assertEquals(45.0, state.nextHours!!.peakPercent!!, 1e-9)
    val (title, summary) = box(state, now)
    assertEquals(string(R.string.home_rain_model_possible), title)
    // «Pioggia possibile» sotto «Pioggia possibile adesso» era la stessa riga due volte.
    assertNull(summary)
    compose.onNodeWithTag("home_next_hours_bars").assertExists()
    compose.onNodeWithTag("home_rain_probability").assertContentDescriptionContains("45%", substring = true)
    compose.onNodeWithTag("home_rain_gap_key").assertDoesNotExist()
  }

  /** Tutti i modelli 95% e 2 mm dalle 14 alle 19; l'ultimo quarto d'ora di Open-Meteo dice zero. */
  @Test
  fun `una pioggia certa non diventa possibile perche' manca il quarto d'ora`() {
    fun state(now: Long) = HomeUiState(loading = false, dataAtMillis = now - 60_000L, snapshotZoneId = rome.id, weatherBrief = dryBrief(now),
      fusedHours = (0..30).map { h -> if (h in 14..18) fused(at(h), 95.0, 2.0, WeatherKind.RAIN) else fused(at(h)) }).atTime(now)
    // Un'ora prima l'app dice da quando.
    val before = state(at(13, 20))
    assertEquals(at(14), before.nextHours!!.steps[before.nextHours.firstWetIndex!!].timestampMillis)
    assertEquals(DecisionChipSpec.UmbrellaFrom(at(14)), HomeDecisionChips.evaluate(before, at(13, 20), rome).first())
    // E quando ci si arriva non se lo rimangia.
    val now = at(14, 20)
    val home = state(now)
    val (title, summary) = box(home, now)
    assertEquals(string(R.string.home_rain_model_wet), title)
    assertTrue("$summary", summary!!.startsWith(string(R.string.next_hours_all_wet)))
    assertEquals(NextHoursState.WET to 95.0, home.nextHours!!.steps.first().let { it.state to it.probabilityPercent })
    assertEquals(DecisionChipSpec.RainNow(seen = false), HomeDecisionChips.evaluate(home, now, rome).first())
  }

  private val spot = GeoPoint(43.77, 11.25)
  private fun barometer(now: Long, p: Double) = RainCorrection(now, spot).withBarometer(now, NowcastVerdict(
    listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, p, p, p, emptyList()) }, AlertLevel.QUIETE), 24.0)

  /** Pioviggine al 65% adesso, temporale al 95% e 9 mm dalle 15: il barometro contrario abbassa la prima, non il secondo. */
  @Test
  fun `un temporale fra quaranta minuti si dice, qualunque cosa pensi il barometro di adesso`() {
    val now = at(14, 20)
    val hours = (0..30).map { h -> when (h) { 14 -> fused(at(h), 65.0, 0.3, WeatherKind.DRIZZLE); in 15..17 -> fused(at(h), 95.0, 9.0, WeatherKind.THUNDERSTORM); else -> fused(at(h)) } }
    val homes = listOf(0.05, 0.3).map { p -> HomeUiState(loading = false, dataAtMillis = now - 60_000L, snapshotZoneId = rome.id, weatherBrief = dryBrief(now), fusedHours = hours,
      rain = barometer(now, p)).atTime(now) }
    for (home in homes) {
      assertEquals(BriefRainHeadline.POSSIBLE, HomeRainPresentation.headline(home.weatherBrief))
      assertEquals(DecisionChipSpec.UmbrellaFrom(at(15)), HomeDecisionChips.evaluate(home, now, rome).first())
    }
    val (title, summary) = box(homes.first(), now)
    assertEquals(string(R.string.home_rain_model_possible), title)
    // Senza un posto nel brief le ore si scrivono nel fuso del telefono.
    assertTrue("$summary", java.time.Instant.ofEpochMilli(at(15)).atZone(ZoneId.systemDefault()).toLocalTime().toString() in summary!!)
  }

  @Test
  fun `la condizione della testata va d'accordo col titolo della pioggia`() {
    val now = at(14, 20)
    // Il «tempo attuale» del fornitore non sente ne' le ore ne' il radar: dice parzialmente nuvoloso, col quarto d'ora a zero.
    fun header(pop: Double, mm: Double, kind: WeatherKind, current: WeatherKind) = HomeUiState(loading = false, dataAtMillis = now - 60_000L, snapshotZoneId = rome.id,
      weatherBrief = dryBrief(now).let { it.copy(current = it.current!!.copy(kind = current)) },
      fusedHours = (0..30).map { h -> if (h in 14..17) fused(at(h), pop, mm, kind) else fused(at(h)) }).atTime(now).let { HomeRainPresentation.headline(it.weatherBrief) to it.headerWeather(now) }
    val (wet, raining) = header(95.0, 2.0, WeatherKind.HEAVY_RAIN, WeatherKind.CLOUDY)
    assertTrue(wet.isWet)
    assertEquals("la condizione e' quella dell'ora, la temperatura quella di adesso", HomeHeaderWeather(20.0, WeatherKind.HEAVY_RAIN), raining)
    assertEquals("anche se l'ora ha solo la percentuale", WeatherKind.RAIN, header(95.0, 2.0, WeatherKind.CLOUDY, WeatherKind.CLOUDY).second.kind)
    val (dry, clear) = header(5.0, 0.0, WeatherKind.PARTLY_CLOUDY, WeatherKind.DRIZZLE)
    assertTrue(dry.isDry)
    assertEquals(WeatherKind.PARTLY_CLOUDY, clear.kind)
    // Dove vanno d'accordo, o non si sa, resta la sua.
    assertEquals(WeatherKind.THUNDERSTORM, header(95.0, 2.0, WeatherKind.RAIN, WeatherKind.THUNDERSTORM).second.kind)
    assertEquals(WeatherKind.CLOUDY, header(45.0, 0.1, WeatherKind.RAIN, WeatherKind.CLOUDY).second.kind)
  }

  @Test
  fun `la frase dice fino a quando piove, non una finestra asciutta che finisce col grafico`() {
    val now = at(14, 20)
    val home = HomeUiState(loading = false, dataAtMillis = now - 60_000L, snapshotZoneId = rome.id, weatherBrief = dryBrief(now),
      fusedHours = (0..30).map { h -> if (h == 14) fused(at(h), 95.0, 2.0, WeatherKind.RAIN) else fused(at(h)) }).atTime(now)
    val summary = box(home, now)[1]!!
    assertTrue(summary, summary.startsWith(string(R.string.next_hours_wet_until, TimeFormats.time(at(15), ZoneId.systemDefault()))))
    assertEquals(DecisionChipSpec.DryWindow(at(15), at(21)), HomeDecisionChips.evaluate(home, now, rome).last())
  }

  @Test
  fun `l'arrivo visto dal radar si dice una volta, con l'ora del grafico`() {
    val now = at(14, 5)
    val moving = Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0)
    val reading = RadarReading(frameTimeMillis = now - 5 * 60_000L, frameAgeMin = 5, boxKm = 30, atPointDbz = 0, nearest = NearestEcho(20.0, 270, 38), searchedKm = 30.0,
      areaRainingPct = 20, maxDbz = 40, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = moving, eta = Eta(arrivesInMin = 40, expectedDbz = 38, endsInMin = null, horizonMin = 60),
      nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(), geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = now, complete = true)
    val spot = GeoPoint(44.49, 11.34)
    val bundle = ForecastBundle(ProviderRegistry.OPEN_METEO, now, spot.latitude, spot.longitude, emptyList(), zoneId = rome.id,
      minutely = (-4..12).map { MinutePoint(at(14) + it * 900_000L, 0.0) }, minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING))
    val snapshot = WeatherSnapshot("place-7", spot.latitude, spot.longitude, now, emptyList(), FusedForecast((0..30).map { fused(at(it)) }, emptyMap()), bundle, zoneId = rome.id,
      rain = RainCorrection(now, spot).withRadar(now, reading))
    val brief = LocalPrecipitationEvaluator().evaluate(Place(7L, "Bologna", null, spot.latitude, spot.longitude, rome.id), spot, snapshot, RadarSample.Ok(reading), now)
    assertEquals(at(14, 40), brief.precipitation.arrivalAtMillis)
    val home = HomeUiState(loading = false, weatherBrief = brief).withSnapshot(snapshot, now).atTime(now)
    val summary = box(home, now)[1]!!
    assertTrue(summary, summary.startsWith(string(R.string.next_hours_rain_later, "14:40")))
    compose.onNodeWithTag("home_rain_transition").assertDoesNotExist()
    assertEquals(DecisionChipSpec.UmbrellaFrom(at(14, 40)), HomeDecisionChips.evaluate(home, now, rome).first())
  }

  @Test
  fun `il quarto d'ora bagnato sopra un'ora al 15 per cento non dice ne' piove ne' asciutto`() {
    val now = at(14, 40)
    val state = HomeUiState(loading = false, dataAtMillis = now, snapshotZoneId = rome.id, weatherBrief = brief(now, PrecipitationState.WET),
      fusedHours = (0..30).map { h -> fused(at(h), if (h in 15..16) 40.0 else 15.0) }).atTime(now)
    assertEquals(string(R.string.home_rain_model_possible), box(state, now).first())
    assertEquals(NextHoursState.UNCERTAIN, state.nextHours!!.now)
    assertEquals(listOf(DecisionChipSpec.RainPossible(null)), HomeDecisionChips.evaluate(state, now, rome))
  }

  @Test
  fun `un quarto d'ora bagnato piu' avanti non sta dentro una finestra asciutta`() {
    val now = at(14, 5)
    val brief = dryBrief(now).let { b -> b.copy(timeline = b.timeline.mapIndexed { i, p -> if (i == 2) p.copy(state = PrecipitationState.WET, amountMm = 0.4, probabilityPercent = 70.0) else p }) }
    val state = HomeUiState(loading = false, dataAtMillis = now, snapshotZoneId = rome.id, weatherBrief = brief, fusedHours = (0..30).map { fused(at(it)) }).atTime(now)
    val wet = state.nextHours!!.steps.first { it.timestampMillis == at(14, 40) }
    assertEquals(NextHoursState.UNCERTAIN, wet.state)
    val dry = HomeDecisionChips.evaluate(state, now, rome).filterIsInstance<DecisionChipSpec.DryWindow>()
    assertTrue("$dry", dry.none { at(14, 40) in it.startMillis until it.endMillis })
  }

  /** Per ogni livello di adesso, di dopo e del quarto d'ora: titolo, chip e primo tratto stanno dalla stessa parte. */
  @Test
  fun `titolo, chip e grafico vanno d'accordo in ogni combinazione`() {
    val now = at(14, 20)
    var checked = 0
    for (state in PrecipitationState.entries) for (first in listOf(5.0, 45.0, 85.0)) for (then in listOf(5.0, 45.0, 85.0)) {
      val home = HomeUiState(loading = false, dataAtMillis = now, snapshotZoneId = rome.id, weatherBrief = brief(now, state),
        fusedHours = (0..30).map { h -> fused(at(h), if (h == 14) first else if (h in 15..18) then else 5.0) }).atTime(now)
      val level = home.nextHours!!.now
      val headline = HomeRainPresentation.headline(home.weatherBrief)
      val chips = HomeDecisionChips.evaluate(home, now, rome)
      val where = "$state $first $then: $headline, $level, $chips"
      assertEquals(where, when (level) { NextHoursState.WET -> true; else -> false }, headline.isWet)
      assertEquals(where, when (level) { NextHoursState.DRY -> true; else -> false }, headline.isDry)
      // «Piove adesso» solo sotto un titolo bagnato, «finestra asciutta» da adesso solo sotto uno asciutto.
      assertEquals(where, level == NextHoursState.WET, chips.any { it is DecisionChipSpec.RainNow })
      // Il livello e l'inizio sono quelli delle ore, qualunque cosa dica il quarto d'ora: puo' solo togliere l'asciutto.
      assertEquals(where, first >= 60.0, level == NextHoursState.WET)
      assertEquals(where, if (first < 60.0 && then >= 60.0) at(15) else null, chips.filterIsInstance<DecisionChipSpec.UmbrellaFrom>().singleOrNull()?.atMillis)
      assertEquals(where, if (first >= 60.0) at(14, 20) else if (then >= 60.0) at(15) else null, home.nextHours.firstWetIndex?.let { home.nextHours.steps[it].timestampMillis })
      if (chips.any { it is DecisionChipSpec.DryWindow && it.startMillis <= now }) assertEquals(where, NextHoursState.DRY, level)
      if (DecisionChipSpec.RainPossible(null) in chips) assertEquals(where, NextHoursState.UNCERTAIN, level)
      checked++
    }
    assertEquals(36, checked)
  }

  /** Il modello dice 80% dalle 15 alle 21, il barometro di qui non vede niente: l'inizio e' alle 15, a qualunque ora lo si guardi. */
  @Test
  fun `l'ora dell'ombrello non si allontana col passare del tempo`() {
    val hours = (0..40).map { h -> fused(at(h), if (h in 15..21) 80.0 else 5.0, if (h in 15..21) 0.3 else 0.0, WeatherKind.CLOUDY) }
    fun window(label: String, p: Double) = WindowVerdict(label, p, p, p, emptyList())
    val verdict = NowcastVerdict(listOf(window("0-1h", 0.05), window("1-3h", 0.10), window("3-6h", 0.10)), AlertLevel.QUIETE)
    val seen = (12..17).map { h ->
      val now = at(h, 20)
      val home = HomeUiState(dataAtMillis = now, fusedHours = hours, snapshotZoneId = rome.id, weatherBrief = dryBrief(now),
        rain = RainCorrection(now, GeoPoint(44.5, 11.3)).withBarometer(now, verdict, 24.0)).atTime(now)
      val shown = home.fusedHours.first { it.timestampMillis == at(15) }.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
      if (h in 14..15) assertTrue("alle $h il barometro abbassa le 15: $shown", shown < 60.0)
      // Il grafico e' fatto delle stesse ore, non di quelle dei modelli.
      home.nextHours!!.steps.groupBy { it.hourMillis }.forEach { (start, steps) ->
        val own = home.fusedHours.first { it.timestampMillis == start }.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
        assertEquals("alle $h", own, steps.maxOf { it.probabilityPercent }, 1e-9)
      }
      HomeDecisionChips.evaluate(home, now, rome).first()
    }
    // Quando il barometro la abbassa la parola cambia, l'ora no.
    assertEquals(List(2) { DecisionChipSpec.UmbrellaFrom(at(15)) } + DecisionChipSpec.RainPossible(at(15)) + List(3) { DecisionChipSpec.RainPossible(null) }, seen)
  }

  @Test
  fun `la legenda dei buchi compare con la barra che li disegna`() {
    val now = at(16, 11)
    val partial = dryBrief(now).let { it.copy(timeline = it.timeline.drop(1)) }
    show { HomeRainOverview(partial, "Bologna", nowMillis = now, showCurrent = false) }
    compose.onNodeWithTag("home_rain_gap_key").assertExists()
  }

  @Test
  fun `dopo mezzanotte il giornaliero della Home comincia da oggi e finisce con l'ultimo giorno intero`() {
    val today = Instant.now().atZone(ZoneId.systemDefault()).toLocalDate()
    val start = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val hours = (-5..60).map { fused(start + it * hour, temp = 10.0 + Math.floorMod(it, 24) / 2.0) }
    show { WidgetTileContent(HomeWidget.DAILY, HomeUiState(loading = false, fusedHours = hours)) }
    compose.onNodeWithTag("daily_row_${today.minusDays(1)}").assertDoesNotExist()
    compose.onNodeWithTag("daily_row_$today").assertTextContains("22°", substring = true)
    // La previsione finisce a mezzogiorno di dopodomani: un giorno senza massima non chiude l'elenco.
    compose.onNodeWithTag("daily_row_${today.plusDays(1)}").assertTextContains("22°", substring = true)
    compose.onNodeWithTag("daily_row_${today.plusDays(2)}").assertDoesNotExist()
  }

  private object NoVerifications : VerificationStore {
    override suspend fun addPending(predictions: List<PendingPrediction>) = Unit
    override suspend fun duePending(nowMillis: Long) = emptyList<PendingPrediction>()
    override suspend fun removePending(predictions: List<PendingPrediction>) = Unit
    override suspend fun addVerifications(verifications: List<ForecastVerification>) = Unit
    override suspend fun verificationsFor(variable: String, bucket: HorizonBucket) = emptyList<ForecastVerification>()
    override suspend fun allVerifications(sinceMillis: Long) = emptyList<ForecastVerification>()
  }
}
