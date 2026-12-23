package dev.pampa.fluidweather.feature.home

import android.content.res.Resources
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.DailyAggregate
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.feature.home.pages.SunPage
import dev.pampa.fluidweather.feature.home.pages.hourlyPage
import dev.pampa.fluidweather.feature.home.pages.rememberHourlyModel
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.formatNumber
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.LocalDate
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val IT = "it-rIT-w360dp-h5000dp-hdpi"
private const val EN = "en-rUS-w360dp-h5000dp-hdpi"

/**
 * La Home e le sue pagine si leggono intere su un telefono largo 360 dp, col testo normale e col doppio, in italiano e in
 * inglese, coi dati piu' lunghi che possono capitare. Con `FLUIDWEATHER_SHOTS` salva anche le immagini.
 */
@RunWith(RobolectricTestRunner::class)
// L'app legge l'orologio vero: con le sue classi strumentate legge quello di Robolectric, fermo.
@Config(sdk = [35], qualifiers = IT, instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeReadabilityTest {
  @get:Rule(order = 0) val stopped = object : ExternalResource() {
    private val locale = Locale.getDefault()
    private val zone = TimeZone.getDefault()
    override fun before() {
      TimeZone.setDefault(TimeZone.getTimeZone(HomeScenes.zone))
      SystemClock.setCurrentTimeMillis(HomeScenes.now)
      TimeFormats.invalidate()
    }
    override fun after() {
      TimeZone.setDefault(zone)
      Locale.setDefault(locale)
      TimeFormats.invalidate()
    }
  }
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  @Test fun `in italiano`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.15f) fun `in italiano, testo appena piu' grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `in italiano, testo grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `in italiano, testo doppio`() = everythingReads(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `in inglese`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 1.15f) fun `in inglese, testo appena piu' grande`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 1.3f) fun `in inglese, testo grande`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `in inglese, testo doppio`() = everythingReads(Locale.US)

  /** [says]: quello che la scena deve dire, a schermo o a voce, perche' ogni numero abbia il nome giusto. */
  private class Scene(val name: String, val says: (Resources, UnitFormatter) -> List<String> = { _, _ -> emptyList() }, val content: @Composable () -> Unit)

  private val state = HomeScenes.state
  private val deps = HomeScenes.deps

  private val scenes = listOf(
    Scene("home") { OnSky { Grid(state) } },
    Scene("home-altrove") { OnSky { Grid(state.copy(barometerApplies = false, verdict = null, officialAlerts = state.officialAlerts.take(1))) } },
    Scene("home-momenti") { OnSky { Column { HomeRoutineWindows(HomeScenes.manyMoments.weatherBrief!!.routines) {} } } },
    Scene("home-momenti-errore") { OnSky { Column { HomeRoutineWindows(emptyList(), readFailed = true) {} } } },
    Scene("home-momenti-vuoti") { OnSky { Column { HomeRoutineWindows(emptyList()) {} } } },
    Scene("home-laboratorio") { OnSky { Lab() } },
    Scene("home-avvisi") {
      OnSky {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
          OfficialAlertBanner(listOf(HomeScenes.alert("Yellow", "Wind", 19.0, 27.0)), HomeScenes.zone) {}
          OfficialAlertBanner(listOf(HomeScenes.alert("Orange", "Rain-flood", -1.0, 4.2), HomeScenes.alert("Yellow", "Wind", 1.0, 9.0)), HomeScenes.zone) {}
          OfficialAlertBanner(listOf(HomeScenes.alert("Red", "high-temperature", 60.0, 90.0)), HomeScenes.zone) {}
          OfficialAlertsUnverifiedRow("meteoalarm.org")
          AlwaysLocationCard({}, {})
        }
      }
    },
    Scene("home-barra") {
      OnSky {
        val backdrop = rememberGlassBackdrop()
        HomeFloatingBar(
          locationName = "Bologna", isGps = true, backdrop = backdrop, menuState = rememberFluidMorphMenuState(), locationExpanded = false,
          onLocationBounds = {}, onLocationTap = {}, onLocationSwipe = {}, onOpenRadar = {}, onOpenReport = {}, onOpenBenchmark = {},
          onOpenSettings = {}, assistant = null,
        )
      }
    },
    Scene("pagina-orario", says = { res, units ->
      // Senza la tabella i millimetri portano la loro unita'.
      if (res.configuration.fontScale > 1.15f) listOf(UnitMath.precipitation(12.4, units.units.precipitation)).map {
        formatNumber(it, UnitMath.precipitationDecimals(units.units.precipitation, 1), Locale.getDefault()) + " " + units.precipitationSymbol()
      } else emptyList()
    }) {
      val model = rememberHourlyModel(state)
      LazyColumn(Modifier.fillMaxSize().background(BlackSheetColor).padding(horizontal = 20.dp)) { hourlyPage(model) }
    },
  ) + HomeWidget.entries.filter { it != HomeWidget.HOURLY }.map { widget ->
    Scene("pagina-${widget.id}", says = { res, units ->
      when (widget) {
        HomeWidget.DAILY -> DailyAggregate.of(state.fusedHours, HomeScenes.zone, state.latitude, state.longitude, LocalDate.of(2026, 12, 22), 10).flatMap {
          listOf(res.getString(R.string.accessibility_minimum, dayDegrees(units, it.minC)), res.getString(R.string.accessibility_maximum, dayDegrees(units, it.maxC)))
        }
        HomeWidget.AIR_QUALITY -> listOf(0 to AqiBand.GOOD, 41 to AqiBand.MODERATE, 101 to AqiBand.EXTREMELY_POOR).map { (from, band) -> "$from ${res.getString(band.labelRes())}" }
        HomeWidget.SUN -> listOf(res.getString(R.string.sun_longest), res.getString(R.string.sun_shortest))
        else -> emptyList()
      }
    }) {
      // L'anno del sole si calcola subito: in sottofondo la pagina a volte era finita e a volte no.
      Page { if (widget == HomeWidget.SUN) SunPage(state, work = Dispatchers.Unconfined) else WidgetPageBody(widget, state, deps) }
    }
  } + Scene("pagina-pressure-altrove") { Page { WidgetPageBody(HomeWidget.PRESSURE, state.copy(barometerApplies = false), deps) } } +
    Scene("foglio-allerte") {
      OnSky {
        OfficialAlertsSheet(visible = true, state = state.copy(officialAlertsUnverified = true), onDetentChange = {}, onDismiss = {})
      }
    }

  @Composable
  private fun Page(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().background(BlackSheetColor).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) { content() }

  @Composable
  private fun OnSky(content: @Composable () -> Unit) {
    val sky = rememberGlassBackdrop()
    val host = rememberFluidGlassModalHostState()
    Box(Modifier.fillMaxSize()) {
      Box(Modifier.fillMaxSize().glassBackdropSource(sky).background(Brush.verticalGradient(listOf(Color(0xFF1D5CBF), Color(0xFF6DA3E3)))))
      CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalFluidCanvasBackdrop provides sky, LocalGlassBackdrop provides sky, LocalFluidGlassModalHostState provides host,
      ) {
        content()
        FluidGlassModalHost(state = host, backdrop = sky)
      }
    }
  }

  @Composable
  private fun Lab() = LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(14.dp)) {
    homeLabSection(HomeLabPage.entries, HomeScenes.lab, selected = HomeLabPage.WELLBEING, twoPane = true) {}
  }

  @Composable
  private fun Grid(state: HomeUiState) {
    val grid = rememberLazyGridState()
    HomeGrid(
      state = state, headerWeather = state.headerWeather(HomeScenes.now), onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {},
      sharedWithYou = null, gridState = grid, quality = rememberFluidGlassQuality(), collapse = remember { HeaderCollapseState() },
      flingBehavior = ScrollableDefaults.flingBehavior(), order = HomeWidget.entries.map { it.id },
      overscroll = remember { FluidEdgeOverscrollState(reducedMotion = true) { false } },
      drag = remember { GridDragController(grid) { emptySet() } }, onMove = { _, _ -> }, onDrop = {}, onOpenWidget = {},
    )
  }

  private fun everythingReads(locale: Locale) {
    Locale.setDefault(locale)
    val scale = compose.activity.resources.configuration.fontScale
    var shown by mutableStateOf<Scene?>(null)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(
          LocalUnits provides UnitPreferences.forCountry(locale.country),
          // Da Android 14 il testo doppio cresce meno sui titoli: qui cresce tutto, come sui telefoni di prima.
          LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
        ) { shown?.let { key(it.name) { it.content() } } }
      }
    }
    val problems = scenes.flatMap { scene ->
      shown = scene
      compose.waitForIdle()
      compose.activity.shoot("${scene.name}-${locale.language}-${(scale * 100).toInt()}")
      val said = compose.onAllNodes(SemanticsMatcher("ogni nodo") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
      }.toSet()
      val resources = compose.activity.resources
      val silent = scene.says(resources, UnitFormatter(resources, UnitPreferences.forCountry(locale.country))).filterNot(said::contains).map { "manca «$it»" }
      (compose.unreadableTexts() + compose.badlySpoken() + silent).map { "${scene.name}: $it" }
    }
    assertEquals("Scritte che non si leggono intere", "", problems.joinToString("\n"))
  }
}
