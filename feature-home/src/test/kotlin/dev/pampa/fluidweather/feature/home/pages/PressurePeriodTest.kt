package dev.pampa.fluidweather.feature.home.pages

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w411dp-h2400dp-mdpi")
class PressurePeriodTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val hour = 3_600_000L

  private fun open(cleaning: CleaningResult) {
    val state = HomeUiState(loading = false, cleaning = cleaning)
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
          PressurePage(state) { _, _ -> error("Le 24 ore sono gia' in Home") }
        }
      }
    }
  }

  @Test fun ilPeriodoValeAnchePerTalkBackEPerGliScarti() {
    val now = System.currentTimeMillis()
    // Un punto ogni quarto d'ora, lontano dai due estremi della finestra.
    val points = List(96) { PressureSample(now - 300_000L - it * hour / 4, 1011.0, SampleSource.PERIODIC) }
    val rejected = List(4) { PressureSample(now - 18 * hour + it * 1000L, 1010.0 + it, SampleSource.MANUAL_BURST, burstId = "b") }
    val day = CleaningPipeline().process(points + rejected)
    // Entrambi gli estremi sono nella meta' piu' vecchia.
    open(day.copy(filtered = day.filtered.map {
      it.copy(levelHpa = when {
        it.timestampMillis < now - 18 * hour -> 995.0
        it.timestampMillis < now - 12 * hour -> 1040.0
        else -> 1011.0
      })
    }))
    fun label(id: Int) = compose.activity.getString(id)
    compose.onNodeWithText(label(R.string.quality_pressure_signal)).performClick()
    fun checkPeriod(points: Int, fullDay: Boolean) {
      val summary = compose.onNodeWithContentDescription(label(R.string.pressure_clean_msl), substring = true)
        .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
      assertTrue(summary, "1011" in summary)
      for (extreme in listOf("995", "1040")) assertEquals(summary, fullDay, extreme in summary)
      compose.onNodeWithText(compose.activity.getString(R.string.pressure_of_aggregates, points)).assertExists()
      compose.onNodeWithText(label(if (fullDay) R.string.pressure_stage_1 else R.string.pressure_rejected_none)).assertExists()
    }
    checkPeriod(48, false)
    compose.onNodeWithText(label(R.string.period_24h)).performClick()
    checkPeriod(96, true)
    compose.onNodeWithText(label(R.string.period_12h)).performClick()
    checkPeriod(48, false)
  }

  /** Le 12 ore sono del grafico: la tessera in Home mostra l'ultima lettura, e la pagina deve dire la stessa cosa. */
  @Test fun adessoNonDipendeDalPeriodo() {
    val now = System.currentTimeMillis()
    open(CleaningPipeline().process(listOf(18, 15, 13).map { PressureSample(now - it * hour, 1011.0, SampleSource.PERIODIC) }))
    compose.onNodeWithText(compose.activity.getString(R.string.pressure_not_enough_12h)).assertExists()
    compose.onNodeWithText(compose.activity.getString(R.string.pressure_no_series)).assertDoesNotExist()
  }

  @Test fun dodiciOreDaAdessoAncheQuandoIlSensoreSiEInterrotto() {
    val now = System.currentTimeMillis()
    open(CleaningPipeline().process(listOf(18, 15, 11).map { PressureSample(now - it * hour, 1011.0, SampleSource.PERIODIC) }))
    compose.onNodeWithText(compose.activity.getString(R.string.pressure_not_enough_12h)).assertExists()
  }
}
