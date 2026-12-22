package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.feature.home.pages.DetailsPage
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Chi guarda Tokyo da Firenze: le ore del tempo sono di Tokyo, ma quella dello scaricamento e' del telefono, che ha
 * scaricato. Nell'ora di Tokyo dei dati vecchi di sette ore sembrerebbero di fra un'ora.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h2400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadHourTest {
  @get:Rule val compose = createComposeRule()

  private val zone = TimeZone.getDefault()
  @Before fun phoneInItaly() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
  @After fun back() = TimeZone.setDefault(zone)

  private val hour = 3_600_000L
  private val now = System.currentTimeMillis()
  private val downloaded = now - 7 * hour
  private val state = HomeUiState(
    locationName = "Tokyo", loading = false, temperatureC = 20.0, snapshotZoneId = "Asia/Tokyo", dataAtMillis = downloaded,
    fusedHours = (0..12).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList())), null) },
  )

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
  }
  private fun text(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)

  @Test fun inTestata() {
    show { HomeWeatherHero(state, HomeHeaderWeather(20.0, null), rememberLazyGridState(), remember { HeaderCollapseState() }) }
    val rome = ZoneId.of("Europe/Rome")
    val sameDay = TimeFormats.shortDate(downloaded, rome) == TimeFormats.shortDate(now, rome)
    val at = if (sameDay) TimeFormats.time(downloaded, rome) else TimeFormats.dayTime(downloaded, rome)
    compose.onNodeWithText(text(R.string.home_age_at, at)).assertExists()
  }

  @Test fun neiDettagli() {
    show { DetailsPage(state, now) }
    compose.onNodeWithText(text(R.string.quality_method_sources)).performClick()
    compose.waitForIdle()
    compose.onNodeWithText(text(R.string.quality_downloaded, TimeFormats.dayTime(downloaded, ZoneId.of("Europe/Rome")))).assertExists()
  }
}
