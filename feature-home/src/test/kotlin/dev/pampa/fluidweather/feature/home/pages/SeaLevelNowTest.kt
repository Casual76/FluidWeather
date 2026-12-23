package dev.pampa.fluidweather.feature.home.pages

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Un valore al livello del mare senza la quota misurata qui lo dice, nella pagina Pressione e nei Dettagli. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h2400dp-mdpi")
class SeaLevelNowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** Otto letture a casa, a quota misurata, e otto a dieci chilometri. */
  private fun at(altitudeThere: Double?, grounds: List<GroundPoint> = emptyList()): HomeUiState {
    val start = System.currentTimeMillis() - 15 * 900_000L
    val cleaning = CleaningPipeline().process(
      List(16) {
        val away = it >= 8
        PressureSample(
          start + it * 900_000L, 1_005.8, SampleSource.PERIODIC,
          altitudeMeters = if (away) altitudeThere else 60.0, latitude = if (away) 43.9 else 43.8, longitude = 11.2,
        )
      },
      grounds = grounds,
    )
    val hours = (0..3).map { FusedHour(start + (4 + it) * 3_600_000L, mapOf(FusionVariables.PRESSURE_MSL to FusedValue(1_013.0, emptyList())), WeatherKind.CLOUDY) }
    return HomeUiState(loading = false, cleaning = cleaning, latestRawPressureHpa = 1_005.8, latitude = 43.9, longitude = 11.2, fusedHours = hours)
  }

  @Test fun laQuotaIgnotaOPresaDalTerrenoSiDice() {
    var state by mutableStateOf(at(null))
    var details by mutableStateOf(false)
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) { if (details) DetailsPage(state) else PressurePage(state) { _, _ -> state.cleaning } }
      }
    }
    fun count(text: Int) = compose.onAllNodesWithText(compose.activity.getString(text)).fetchSemanticsNodes().size
    fun assertNotes(unknown: Int, terrain: Int) = listOf(false, true).forEach {
      details = it
      compose.waitForIdle()
      assertEquals("ignota, dettagli: $it", unknown, count(R.string.pressure_altitude_unknown))
      assertEquals("terreno, dettagli: $it", terrain, count(R.string.pressure_altitude_terrain))
    }
    assertNotes(unknown = 1, terrain = 0)
    state = at(null, listOf(GroundPoint(43.8, 11.2, 15.0, 50.0), GroundPoint(43.9, 11.2, 40.0, 50.0)))
    assertNotes(unknown = 0, terrain = 1)
    state = at(60.0)
    assertNotes(unknown = 0, terrain = 0)
  }

  /** Anche dove il numero sta in un riquadro da aprire; e una quota che non si sa non e' «usata», tanto meno «dal GPS». */
  @Test fun ancheIRiquadriDaAprireLoDicono() {
    var shown by mutableStateOf(true to at(null))
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          key(shown) { shown.let { (nowcast, state) -> if (nowcast) NowcastPage(state) else PressurePage(state) { _, _ -> state.cleaning } } }
        }
      }
    }
    fun text(id: Int) = compose.activity.getString(id)
    val grounds = listOf(GroundPoint(43.8, 11.2, 15.0, 50.0), GroundPoint(43.9, 11.2, 40.0, 50.0))
    for ((note, state) in listOf(R.string.pressure_altitude_unknown to at(null), R.string.pressure_altitude_terrain to at(null, grounds), null to at(60.0))) {
      shown = true to state
      compose.onNodeWithText(text(R.string.quality_signal_history)).performClick()
      for (id in listOf(R.string.pressure_altitude_unknown, R.string.pressure_altitude_terrain)) {
        assertEquals(text(id), if (id == note) 1 else 0, compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().size)
      }
      shown = false to state
      compose.onNodeWithText(text(R.string.quality_pressure_signal)).performClick()
      assertEquals(if (note == R.string.pressure_altitude_unknown) 0 else 1, compose.onAllNodesWithText(text(R.string.pressure_altitude_used)).fetchSemanticsNodes().size)
    }
  }
}
