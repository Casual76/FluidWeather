package dev.pampa.fluidweather.feature.home

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.strings.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
      .let { it.atTime(now, NextHoursTimelineModel.build(now, it.fusedHours, it.dataAtMillis, null, null, 0.0)) }
  }

  private fun dryBrief(now: Long): WeatherBrief {
    val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY)
    return WeatherBrief(
      LocalPrecipitationAssessment(PrecipitationState.DRY, now, evidence = listOf(model), limits = setOf(WeatherEvidenceLimit.MODEL_ONLY)),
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
    assertEquals(listOf(DecisionChipSpec.RainNow), chips(at(14, 20), *(14..20).map { it to if (it == 14) 90.0 else 40.0 }.toTypedArray()))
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
  fun `se il brief e le ore non vanno d'accordo la pioggia e' possibile, non probabile`() {
    val now = at(14)
    val state = HomeUiState(dataAtMillis = now, fusedHours = (0..24).map { h -> fused(at(h), if (h == 14) 80.0 else 5.0) }, weatherBrief = dryBrief(now))
    assertEquals(listOf(DecisionChipSpec.RainPossible(null)), HomeDecisionChips.evaluate(state.atTime(now, NextHoursTimelineModel.build(now, state.fusedHours, now, null, null, 0.0)), now, rome))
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

  @Test
  fun `titolo, frase e percentuale del riquadro raccontano la stessa pioggia, senza legenda di buchi che non ci sono`() {
    val now = at(16, 11)
    val state = uncertain(now)
    assertEquals(45.0, state.nextHours!!.peakPercent, 1e-9)
    show { HomeRainOverview(state.weatherBrief, "Bologna", nowMillis = now, showCurrent = false, nextHours = state.nextHours) }
    compose.onNodeWithTag("home_rain_headline").assertTextContains(string(R.string.home_rain_model_dry))
    compose.onNodeWithTag("home_next_hours_summary").assertContentDescriptionContains(string(R.string.next_hours_uncertain), substring = true)
    compose.onNodeWithTag("home_rain_probability").assertContentDescriptionContains("45%", substring = true)
    compose.onNodeWithTag("home_rain_gap_key").assertDoesNotExist()
  }

  @Test
  fun `la legenda dei buchi compare con la barra che li disegna`() {
    val now = at(16, 11)
    val partial = dryBrief(now).let { it.copy(timeline = it.timeline.drop(1)) }
    show { HomeRainOverview(partial, "Bologna", nowMillis = now, showCurrent = false) }
    compose.onNodeWithTag("home_rain_gap_key").assertExists()
  }

  @Test
  fun `dopo mezzanotte il giornaliero della Home comincia da oggi, con un trattino dove il giorno non e' coperto`() {
    val today = Instant.now().atZone(ZoneId.systemDefault()).toLocalDate()
    val start = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val hours = (-5..60).map { fused(start + it * hour, temp = 10.0 + Math.floorMod(it, 24) / 2.0) }
    show { WidgetTileContent(HomeWidget.DAILY, HomeUiState(loading = false, fusedHours = hours)) }
    compose.onNodeWithTag("daily_row_${today.minusDays(1)}").assertDoesNotExist()
    compose.onNodeWithTag("daily_row_$today").assertTextContains("22°", substring = true)
    compose.onNodeWithTag("daily_row_${today.plusDays(2)}").assertTextContains("—", substring = true)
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
