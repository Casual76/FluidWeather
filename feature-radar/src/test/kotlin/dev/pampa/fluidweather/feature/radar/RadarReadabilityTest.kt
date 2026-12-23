package dev.pampa.fluidweather.feature.radar

import android.graphics.PointF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.net.UnknownHostException
import java.util.Locale
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val IT = "it-rIT-w360dp-h800dp-xhdpi"
private const val EN = "en-rUS-w360dp-h800dp-xhdpi"

/** Il radar a 360 dp, livello per livello e quando qualcosa non va: come `HomeReadabilityTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = IT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadarReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val language = Locale.getDefault()
  @After fun restore() = Locale.setDefault(language)

  /** Una mappa finta, chiara o scura come quella vera, coi posti in fila sotto i tasti. */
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

  private val base = 1_788_330_000_000L
  private val frames = RadarFrames("https://tilecache.rainviewer.com", base + 1_800_000L, (0 until 4).map { RadarFrame(base + it * 600_000L, "/v2/radar/$it") }, emptyList())
  private val places = listOf(
    Place(1, "Castellammare di Stabia", "Campania", 42.0, 14.0), Place(2, "San Benedetto del Tronto e Porto d'Ascoli", "Marche", 60.0, 13.0),
  )

  private fun source(now: Long = frames.generatedMillis, load: suspend () -> RadarFrames? = { frames }) = RadarDataSource(
    places = MutableStateFlow(places), selectedId = MutableStateFlow(1L), owmKey = MutableStateFlow("chiave"),
    hasLocationPermission = { true }, locationSnapshot = { null }, loadFrames = load,
    loadPointWeather = { points -> points.map { (lat, lon) -> PointNow(lat, lon, -12.0, WeatherKind.THUNDERSTORM) } },
    probePoint = { _, _ -> RadarSample.Unavailable("") }, loadTimelineProfile = { _, _, _ -> emptyList() }, nowMillis = { now },
  )

  private class Scene(val name: String, val source: RadarDataSource, val layer: RadarLayer = RadarLayer.PRECIPITATION, val theme: ThemeMode = ThemeMode.DARK)

  private val scenes = listOf(
    Scene("pioggia", source()), Scene("pioggia-chiaro", source(), theme = ThemeMode.LIGHT),
    Scene("temperatura", source(), RadarLayer.TEMPERATURE), Scene("temperatura-chiaro", source(), RadarLayer.TEMPERATURE, ThemeMode.LIGHT),
    Scene("vento", source(), RadarLayer.WIND), Scene("vento-chiaro", source(), RadarLayer.WIND, ThemeMode.LIGHT),
    Scene("attesa", source(load = { awaitCancellation() })),
    Scene("senza-rete", source(load = { throw UnknownHostException() })),
    Scene("servizio", source(load = { null })),
    Scene("vecchio", source(now = base + 30 * 3_600_000L)),
  )

  private fun settle(ms: Long = 900L) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

  private fun everythingReads(locale: Locale) {
    Locale.setDefault(locale)
    val scale = compose.activity.resources.configuration.fontScale
    compose.mainClock.autoAdvance = false
    var shown by mutableStateOf(scenes.first())
    compose.setContent {
      key(shown.name) {
        val settings = EngineSettings(themeMode = shown.theme, reducedMotion = true)
        CompositionLocalProvider(
          LocalWeatherEngineSettings provides settings, LocalRadarMapRenderer provides PaperMap,
          LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
        ) { FluidTheme(settings = settings, systemBars = false) { RadarScreenContent(dataSource = shown.source, onBack = {}) } }
      }
    }
    val problems = scenes.flatMap { scene ->
      shown = scene
      settle()
      if (scene.layer != RadarLayer.PRECIPITATION) {
        compose.onNodeWithTag(RadarTags.LayersButton).performClick()
        settle()
        compose.onNodeWithTag(RadarTags.layerOption(scene.layer)).performClick()
        settle()
      }
      compose.activity.shoot("radar-${scene.name}-${locale.language}-${(scale * 100).toInt()}")
      // I nomi lasciano vedere la mappa: mai piu' larghi di due terzi dello schermo.
      val wide = places.filter { place ->
        compose.onAllNodesWithText(place.name, useUnmergedTree = true).fetchSemanticsNodes().any { it.size.width > compose.activity.window.decorView.width * 2 / 3 }
      }
      // Un nome di posto lunghissimo sulla mappa puo' finire coi puntini: coprirebbe la mappa.
      (compose.unreadableTexts(mayCut = { it == places[1].name }) + compose.badlySpoken() + wide.map { "«${it.name}» copre la mappa" }).map { "${scene.name}: $it" }
    }
    assertEquals("Scritte che non si leggono intere", "", problems.joinToString("\n"))
  }

  @Test fun `in italiano`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.15f) fun `in italiano, testo appena piu' grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `in italiano, testo grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `in italiano, testo doppio`() = everythingReads(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `in inglese`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 1.3f) fun `in inglese, testo grande`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `in inglese, testo doppio`() = everythingReads(Locale.US)
}
