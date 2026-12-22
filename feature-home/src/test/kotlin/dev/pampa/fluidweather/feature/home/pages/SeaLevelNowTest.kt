package dev.pampa.fluidweather.feature.home.pages

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Un valore al livello del mare senza la quota di qui lo dice, invece di sembrare buono. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
class SeaLevelNowTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun cleaned(altitude: Double?) = CleaningPipeline().process(
    List(8) { PressureSample(1_781_517_600_000L + it * 900_000L, 1_005.8, SampleSource.PERIODIC, altitudeMeters = altitude) },
  )

  @Test fun laQuotaIgnotaSiDice() {
    var cleaning by mutableStateOf(cleaned(null))
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) { Column { SeaLevelNow(cleaning, 1_005.8) } }
    }
    fun notes() = compose.onAllNodesWithText(compose.activity.getString(R.string.pressure_altitude_unknown)).fetchSemanticsNodes().size
    assertEquals(1, notes())
    cleaning = cleaned(60.0)
    compose.waitForIdle()
    assertEquals("quota misurata: il numero e' buono", 0, notes())
  }
}
