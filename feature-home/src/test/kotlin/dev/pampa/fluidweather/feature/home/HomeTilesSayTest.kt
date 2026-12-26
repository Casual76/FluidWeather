package dev.pampa.fluidweather.feature.home

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.pages.DailyPage
import dev.pampa.fluidweather.feature.home.pages.DetailsPage
import dev.pampa.fluidweather.feature.home.pages.ProviderPressurePage
import dev.pampa.fluidweather.feature.home.pages.hourlyPage
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Le tessere dicono quello che dicono le loro pagine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
class HomeTilesSayTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val hour = 3_600_000L

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) { content() }
  }

  @Test fun suTessereEPagineLAttesaFinisceColTentativo() {
    var state by mutableStateOf(HomeUiState(barometerApplies = false))
    show {
      Column {
        for (widget in listOf(HomeWidget.HOURLY, HomeWidget.DAILY, HomeWidget.PRESSURE, HomeWidget.DETAILS)) {
          WidgetTileContent(widget, state)
        }
        DailyPage(state)
        DetailsPage(state)
        ProviderPressurePage(state)
        LazyColumn { hourlyPage(null, emptyMessage = state.providerMessageRes) }
      }
    }
    fun count(message: Int, expected: Int) {
      compose.onAllNodesWithText(compose.activity.getString(message)).assertCountEquals(expected)
    }
    count(R.string.common_waiting_providers, 8)
    state = state.finishLoad(null, online = false)
    count(R.string.common_waiting_providers, 0)
    count(R.string.radar_trouble_network, 8)
    state = state.finishLoad(null, online = true)
    count(R.string.common_providers_unavailable, 8)
  }

  /** Quattrocento metri di nebbia non sono «0 km». */
  @Test fun laNebbiaFittaNonEZeroKm() {
    val now = System.currentTimeMillis()
    val hours = (-2..12).map {
      FusedHour(now + it * hour, mapOf(FusionVariables.VISIBILITY to FusedValue(400.0, emptyList()), FusionVariables.TEMPERATURE to FusedValue(4.0, emptyList())), WeatherKind.FOG)
    }
    show { WidgetTileContent(HomeWidget.DETAILS, HomeUiState(fusedHours = hours, loading = false)) }
    val read = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
      .map { it.config[SemanticsProperties.Text].joinToString("").replace('\u00a0', ' ') }
    assertTrue("$read", "0,4 km" in read)
  }

  /** Coi gradi corti, uno a sinistra e uno a destra della barra, TalkBack dice quale e' la minima. */
  @Test fun ilGiornalieroDiceMinimaEMassimaAVoce() {
    show { DailyForecastRows(listOf(DailyForecastRow("a", "lun", -11.0, 5.0, WeatherKind.RAIN)), -15.0, 12.0, compact = true) }
    val said = compose.onNodeWithTag("daily_row_a").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    for ((id, degrees) in listOf(R.string.accessibility_minimum to "-11°", R.string.accessibility_maximum to "5°")) {
      assertTrue("$said", compose.activity.getString(id, degrees) in said)
    }
  }

  /** L'icona del tramonto dura un'ora sola, e non copre il temporale. */
  @Test fun ilTramontoNonNascondeLaPioggia() {
    val sunset = 1_788_330_000_000L
    fun shown(kind: WeatherKind?) = (-3..3).filter { showsTwilight(FusedHour(sunset + 10 * 60_000L + it * hour, emptyMap(), kind), sunset - 12 * hour, sunset) }
    for (dry in listOf(WeatherKind.CLEAR, WeatherKind.CLOUDY, null)) assertEquals("$dry", listOf(0), shown(dry))
    for (wet in WeatherKind.entries.filter { it.isPrecipitation }) assertEquals("$wet", emptyList<Int>(), shown(wet))
  }
}
