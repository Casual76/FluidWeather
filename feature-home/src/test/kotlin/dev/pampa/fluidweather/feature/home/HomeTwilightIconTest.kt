package dev.pampa.fluidweather.feature.home

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.testing.pixels
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La tessera Orario disegnata davvero, all'ora del tramonto: il temporale si vede, e il crepuscolo solo se e' asciutto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeTwilightIconTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val before = TimeZone.getDefault()
  private val rome = ZoneId.of("Europe/Rome")
  @After fun back() = TimeZone.setDefault(before)

  private fun show(content: @Composable () -> Unit) {
    compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) { Column(Modifier.fillMaxSize().background(Color(0xFF26354D)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) { content() } } } }
    compose.waitForIdle()
  }

  private fun state(kind: WeatherKind, visibility: Double): HomeUiState {
    TimeZone.setDefault(TimeZone.getTimeZone(rome))
    val now = LocalDateTime.parse("2026-06-24T18:10").atZone(rome).toInstant().toEpochMilli(); SystemClock.setCurrentTimeMillis(now)
    val hour = 3_600_000L; val floor = now - Math.floorMod(now, hour)
    val hours = (-2..24).map { FusedHour(floor + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(24.0 - it / 3.0, emptyList()), FusionVariables.VISIBILITY to FusedValue(visibility, emptyList()), FusionVariables.PRECIP_PROBABILITY to FusedValue(if (kind.isPrecipitation) 95.0 else 3.0, emptyList())), kind) }
    return HomeUiState(fusedHours = hours, loading = false, latitude = 43.77, longitude = 11.25, sunTimesToday = SunTimes.forDay(java.time.LocalDate.parse("2026-06-24"), rome, 43.77, 11.25))
  }

  private fun orario(kind: WeatherKind) { val s = state(kind, 400.0); show { WidgetTileContent(HomeWidget.HOURLY, s) } }

  /** L'icona delle 21 (tramonto alle 21:03) contro quella delle 20: quanti punti cambiano, su cento. */
  private fun diversa(kind: WeatherKind): Float {
    val boxes = compose.onAllNodes(SemanticsMatcher("icona") { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(if (kind == WeatherKind.CLOUDY) "Nuvoloso" else "Temporale") == true }, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }.filter { it.width > 20 }.sortedBy { it.left }
    val image = compose.activity.pixels(); val (a, b) = boxes[2] to boxes[3]; val w = a.width.toInt(); val h = a.height.toInt()
    return (0 until h).sumOf { y -> (0 until w).count { x -> val p = image.getPixel(a.left.toInt() + x, a.top.toInt() + y); val q = image.getPixel(b.left.toInt() + x, b.top.toInt() + y); listOf(0, 8, 16).any { kotlin.math.abs((p shr it and 255) - (q shr it and 255)) > 24 } } } * 100f / (w * h)
  }
  @Test fun ilTemporaleAlTramontoSiVedeNellaTessera() { orario(WeatherKind.THUNDERSTORM); diversa(WeatherKind.THUNDERSTORM).let { assertTrue("all'ora del tramonto un'altra icona copre il temporale: $it", it < 5f) } }
  @Test fun alTramontoSerenoIlCrepuscolo() { orario(WeatherKind.CLOUDY); diversa(WeatherKind.CLOUDY).let { assertTrue("il crepuscolo manca: $it", it > 20f) } }
}
