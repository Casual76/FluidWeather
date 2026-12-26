package dev.pampa.fluidweather.feature.home.pages

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.HomeDetailPane
import dev.pampa.fluidweather.feature.home.HomeScenes
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.LocalPrecipitationDetail
import dev.pampa.fluidweather.feature.home.rememberPrecipitationDetail
import dev.pampa.fluidweather.feature.home.LocalDailyDay
import dev.pampa.fluidweather.feature.home.rememberDetailDay
import dev.pampa.fluidweather.feature.home.WidgetTileContent
import java.time.Instant
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * «Oggi» e' lo stesso giorno, con gli stessi numeri, in tessere e pagine: il giorno intero dove si parla del giorno, da
 * adesso in poi dove si elencano le ore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "it-rIT-w360dp-h2400dp-mdpi")
class TodayOnPagesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val hour = 3_600_000L
  /** Se sta per scattare un'ora nuova si aspetta che cominci: le pagine leggono l'orologio vero. */
  private val now = (hour - Math.floorMod(System.currentTimeMillis(), hour)).let { if (it < 20_000L) Thread.sleep(it) }.let { System.currentTimeMillis() }

  /** Il fuso in cui adesso sono passate le due del pomeriggio. */
  private val zone = (-11..12).map { ZoneId.of(if (it > 0) "Etc/GMT-$it" else if (it < 0) "Etc/GMT+${-it}" else "Etc/GMT") }
    .first { Instant.ofEpochMilli(now).atZone(it).hour == 14 }
  private val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  private val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()

  /** Stamattina alle 9 pioveva al 77%; adesso 33%, stasera 12%. La previsione si ferma dopodomani alle 11. */
  private val hours = (0..59).map { h ->
    FusedHour(midnight + h * hour, mapOf(
      FusionVariables.TEMPERATURE to FusedValue(18.0 + (h % 24) / 2.0, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(if (h == 9) 77.0 else if (h == 14) 33.0 else 12.0, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(if (h == 9) 1.5 else 0.0, emptyList()),
    ), WeatherKind.CLOUDY)
  }
  private val state = HomeUiState(loading = false, fusedHours = hours, dataAtMillis = now, snapshotZoneId = zone.id, latitude = 43.77, longitude = 11.25)

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
  }

  @Test
  fun `il giornaliero della Home mette la temperatura attuale dentro la massima di oggi`() {
    show { WidgetTileContent(HomeWidget.DAILY, state.copy(providerCurrent = ProviderCurrent(now - 60_000L, temperatureC = 34.6))) }
    compose.onNodeWithTag("daily_row_$today").assertTextContains("35°", substring = true)
    compose.onNodeWithTag("daily_row_${today.plusDays(1)}").assertTextContains("30°", substring = true)
  }

  @Test
  fun `la tessera delle ore comincia da adesso`() {
    show { WidgetTileContent(HomeWidget.HOURLY, state) }
    compose.onAllNodesWithText("33%").assertCountEquals(1)
    compose.onAllNodesWithText("77%").assertCountEquals(0)
  }

  @Test fun ilGiornoApertoRestaDopoUnaRotazioneAncheSeLeOreArrivanoDopo() {
    var visible by mutableStateOf(true)
    var data by mutableStateOf(state)
    var place by mutableStateOf(7L)
    show {
      val saved = rememberSaveableStateHolder()
      if (visible) saved.SaveableStateProvider("activity") {
        CompositionLocalProvider(LocalDailyDay provides rememberDetailDay(place)) { DailyPage(data) }
      }
    }
    compose.onNodeWithText("pioggia 77%", substring = true).performClick()
    compose.mainClock.advanceTimeBy(1_000L)
    visible = false
    compose.waitForIdle()
    data = HomeUiState()
    visible = true
    compose.waitForIdle()
    data = state
    compose.mainClock.advanceTimeBy(1_000L)
    compose.onAllNodesWithText("33%").assertCountEquals(1)
    place = 8L
    compose.mainClock.advanceTimeBy(1_000L)
    compose.onAllNodesWithText("33%").assertCountEquals(0)
  }

  @Test
  fun `la pagina dei giorni racconta oggi intero ed elenca le ore da adesso`() {
    show { DailyPage(state) }
    val row = compose.onNodeWithText("pioggia 77%", substring = true).assertExists()
    row.performClick()
    compose.mainClock.advanceTimeBy(1_000L)
    compose.onAllNodesWithText("33%").assertCountEquals(1)
    compose.onAllNodesWithText("77%").assertCountEquals(0)
  }

  @Test fun laPioggiaRitrovaGiornoFasciaESezioniFraFoglioEPannelloSoloNelloStessoPosto() {
    val brief = checkNotNull(HomeScenes.state.weatherBrief)
    val weather = state.copy(weatherBrief = brief.copy(precipitation = brief.precipitation.copy(place = null)))
    var place by mutableStateOf(7L)
    var pane by mutableStateOf(false)
    var sheet by mutableStateOf(true)
    var data by mutableStateOf(weather)
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalPrecipitationDetail provides rememberPrecipitationDetail(place)) {
          if (pane) HomeDetailPane(HomeWidget.PRECIPITATION, data, HomeScenes.deps, onSkyHour = {})
          else if (sheet) Column(Modifier.verticalScroll(rememberScrollState())) { PrecipitationPage(data) }
        }
      }
    }
    fun click(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick() }
    fun checkDetail() {
      compose.onNodeWithTag("precip_forecast_peak").assertTextEquals("77%")
      compose.onNodeWithTag("precip_hour_3").assertContentDescriptionContains("77%", substring = true)
      compose.onNodeWithTag("precip_sources_details").assertExists()
      compose.onNodeWithTag("home_rain_sources_details").assertExists()
    }
    click("precip_day_0")
    click("precip_earlier")
    click("home_rain_sources_toggle")
    click("precip_hours_toggle")
    click("precip_sources_toggle")
    checkDetail()
    sheet = false
    pane = true
    data = HomeUiState()
    compose.waitForIdle()
    data = weather
    checkDetail()
    pane = false
    compose.onNodeWithTag("precip_forecast_peak").assertDoesNotExist()
    sheet = true
    checkDetail()
    place = 8L
    compose.onNodeWithTag("precip_forecast_peak").assertTextEquals("33%")
    compose.onNodeWithTag("precip_hour_table").assertDoesNotExist()
    compose.onNodeWithTag("precip_sources_details").assertDoesNotExist()
    compose.onNodeWithTag("home_rain_sources_details").assertDoesNotExist()
  }

  @Test
  fun `oggi nella pagina della pioggia e' lo stesso oggi della pagina dei giorni`() {
    show { PrecipitationForecastSamples(state) }
    // Le prossime sei ore sono un'altra cosa, e hanno il loro nome.
    compose.onNodeWithTag("precip_forecast_peak").assertTextEquals("33%")
    compose.onNodeWithTag("precip_day_0").performScrollTo().performClick()
    compose.onNodeWithTag("precip_forecast_peak").assertTextEquals("77%")
    // Si apre sulla finestra di adesso, 12–17; il mattino e' una pagina indietro.
    compose.onNodeWithTag("precip_bar_value_2", useUnmergedTree = true).assertTextEquals("33%")
    compose.onNodeWithTag("precip_earlier").performClick()
    compose.onNodeWithTag("precip_bar_value_3", useUnmergedTree = true).assertTextEquals("77%")
    // L'ultimo giorno, che si ferma alle 11, non c'e' ne' qui ne' nella pagina dei giorni.
    compose.onNodeWithTag("precip_day_1").assertExists()
    compose.onNodeWithTag("precip_day_2").assertDoesNotExist()
  }
}
