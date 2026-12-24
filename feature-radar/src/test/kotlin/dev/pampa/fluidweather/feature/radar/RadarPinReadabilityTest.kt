package dev.pampa.fluidweather.feature.radar

import android.graphics.PointF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.weather.PointNow
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.testing.pixels
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le etichette dei posti sul radar, nei due temi: gradi nell'inchiostro del nome, e un'icona della pioggia che si vede. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadarPinReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private object PaperMap : RadarMapRenderer {
    private val controller = object : RadarMapSurfaceController {
      override val cameraTick: IntState = mutableIntStateOf(0)
      override fun screenPoint(latitude: Double, longitude: Double) = PointF(360f, (latitude * 10).toFloat())
      override fun flyTo(latitude: Double, longitude: Double, googleZoom: Double) = Unit
    }
    @Composable override fun rememberController(): RadarMapSurfaceController = remember { controller }
    @Composable override fun Surface(
      controller: RadarMapSurfaceController, scene: RadarMapScene, loadColor: Color, onFrameRendered: () -> Unit,
      onLoadFailed: (FluidMapLoadFailure) -> Unit, modifier: Modifier, onLongPress: (Double, Double) -> Unit,
    ) { Box(modifier.background(loadColor)) }
  }

  private fun show(theme: ThemeMode, kind: WeatherKind = WeatherKind.THUNDERSTORM) {
    val base = 1_788_330_000_000L
    val source = RadarDataSource(
      places = MutableStateFlow(listOf(Place(1, "Gelo", "", 42.0, 14.0), Place(2, "Caldo", "", 60.0, 13.0))), selectedId = MutableStateFlow(1L), owmKey = MutableStateFlow("chiave"),
      hasLocationPermission = { true }, locationSnapshot = { null },
      loadFrames = { RadarFrames("https://tilecache.rainviewer.com", base + 1_800_000L, (0 until 4).map { RadarFrame(base + it * 600_000L, "/v2/radar/$it") }, emptyList()) },
      loadPointWeather = { points -> points.map { (lat, lon) -> PointNow(lat, lon, if (lat < 50) -12.0 else 38.0, kind) } },
      probePoint = { _, _ -> RadarSample.Unavailable("") }, loadTimelineProfile = { _, _, _ -> emptyList() }, nowMillis = { base + 1_800_000L },
    )
    compose.mainClock.autoAdvance = false
    val settings = EngineSettings(themeMode = theme, reducedMotion = true)
    compose.setContent {
      CompositionLocalProvider(LocalWeatherEngineSettings provides settings, LocalRadarMapRenderer provides PaperMap) {
        FluidTheme(settings = settings, systemBars = false) { RadarScreenContent(dataSource = source, onBack = {}) }
      }
    }
    repeat(3) { compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }
  }

  private fun ink(text: String): Color {
    val out = mutableListOf<TextLayoutResult>()
    val node = compose.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode()
    node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
    return out.first().layoutInput.style.color
  }

  /** D-26: una scala sola per i gradi, quindi un colore solo diverso da quello del nome direbbe una temperatura che non c'e'. */
  @Test fun iGradiHannoLInchiostroDelNome() {
    show(ThemeMode.DARK)
    for (degrees in listOf("-12°", "38°")) assertEquals(degrees, ink("Gelo"), ink(degrees))
  }

  private fun ratio(a: Float, b: Float) = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)

  private fun badge(theme: ThemeMode, kind: WeatherKind = WeatherKind.THUNDERSTORM): Float {
    show(theme, kind)
    val box = compose.onNodeWithTag(RadarTags.pinRainBadge("Gelo"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val image = compose.activity.pixels()
    val inside = (box.top.toInt() until box.bottom.toInt()).flatMap { y -> (box.left.toInt() until box.right.toInt()).map { x -> Color(image.getPixel(x, y)).luminance() } }
    val panel = Color(image.getPixel(box.left.toInt() - 4, box.center.y.toInt())).luminance()
    return inside.maxOf { ratio(it, panel) }
  }

  @Test fun ilTemporaleSiVedeColTemaChiaro() = badge(ThemeMode.LIGHT).let { assertTrue("$it", it >= 3f) }
  @Test fun ilTemporaleSiVedeColTemaScuro() = badge(ThemeMode.DARK).let { assertTrue("$it", it >= 3f) }
  @Test fun laPioggiaSiVedeColTemaChiaro() = badge(ThemeMode.LIGHT, WeatherKind.RAIN).let { assertTrue("$it", it >= 3f) }
  @Test fun laNeveSiVedeColTemaChiaro() = badge(ThemeMode.LIGHT, WeatherKind.SNOW).let { assertTrue("$it", it >= 3f) }
}
