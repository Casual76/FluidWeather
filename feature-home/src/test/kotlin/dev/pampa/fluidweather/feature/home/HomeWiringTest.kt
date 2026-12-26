package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.AqiPoint
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.QuantileBand
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.feature.home.pages.hourlyPage
import dev.pampa.fluidweather.feature.home.pages.rememberHourlyModel
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.WeatherBriefFormatter
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.sunPoints
import dev.pampa.fluidweather.testing.textContrasts
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** I colori, le scale e i valori giusti arrivano davvero alle schermate: ogni pezzo e' provato altrove, qui si prova il filo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h2000dp-xhdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeWiringTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun text(id: Int) = compose.activity.getString(id)

  private fun show(units: UnitPreferences = UnitPreferences.METRIC, content: @Composable () -> Unit) {
    SystemClock.setCurrentTimeMillis(HomeScenes.now)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(
          LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalUnits provides units,
          LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
        ) {
          Box(Modifier.fillMaxSize().background(BlackSheetColor)) { content() }
        }
      }
    }
    compose.waitForIdle()
  }

  /** Le ore di [HomeScenes] col cielo coperto e un valore solo per tutte. */
  private fun steady(variable: String, value: Double) = HomeScenes.state.copy(
    fusedHours = HomeScenes.state.fusedHours.map { it.copy(values = it.values + (variable to FusedValue(value, emptyList())), kind = WeatherKind.CLOUDY) },
  )

  private fun hue(color: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(color.toArgb(), it) }

  /** Quanti punti di [box] hanno la tinta di [color]: velata o piena e' sempre quella. */
  private fun Bitmap.count(color: Color, box: Rect = Rect(0f, 0f, width.toFloat(), height.toFloat())): Int {
    val wanted = hue(color)[0]
    val points = (box.top.toInt() until minOf(box.bottom.toInt(), height)).asSequence().flatMap { y -> (box.left.toInt() until minOf(box.right.toInt(), width)).asSequence().map { x -> getPixel(x, y) } }
    return points.count { argb -> hue(Color(argb)).let { (h, s, v) -> s > 0.35f && v > 0.35f && kotlin.math.abs((h - wanted + 540f) % 360f - 180f) < 9f } }
  }

  private fun box(title: String) = compose.onNode(hasContentDescription(title, substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode().boundsInRoot

  /** I numeri scritti accanto a un grafico. */
  private fun ticks(title: String): List<Double> =
    compose.onAllNodes(hasAnyAncestor(hasContentDescription(title, substring = true)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
      .fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }.groupBy { it.boundsInRoot.right.toInt() }.values.maxBy { it.size }
      .mapNotNull { node -> node.config[SemanticsProperties.Text].joinToString("").trim('°', '%').replace(".", "").replace(',', '.').toDoubleOrNull() }

  /** 12 gradi sono verdi, e 53,6 °F sono gli stessi 12 gradi. */
  @Test fun `la striscia oraria e la pagina Orario hanno il colore dei gradi, non dei numeri scritti`() {
    val state = steady(FusionVariables.TEMPERATURE, 12.0)
    var page by mutableStateOf(false)
    show(UnitPreferences.METRIC.copy(temperature = TemperatureUnit.FAHRENHEIT)) {
      if (page) {
        val model = rememberHourlyModel(state)
        LazyColumn { hourlyPage(model) }
      } else {
        Column { WidgetTileContent(HomeWidget.HOURLY, state) }
      }
    }
    val green = TemperatureColors.at(12.0)
    compose.activity.pixels().let { assertTrue("striscia: ${it.count(green)}", it.count(green) > 1_000) }
    page = true
    compose.waitForIdle()
    val chart = compose.activity.pixels()
    val at = box(text(R.string.hourly_chart_title))
    assertTrue("pagina: ${chart.count(green, at)}", chart.count(green, at) > 1_000)
    // Quasi ferma, sembra ferma: sei gradi almeno, che in Fahrenheit sono undici.
    ticks(text(R.string.hourly_chart_title)).let { assertTrue("$it", it.size >= 3 && it.toSet().size == it.size && it.max() - it.min() >= 10) }
  }

  /** Le ore di [HomeScenes] tutte serene, dalla corrente alle cinque dopo, in un altro posto. */
  private fun clearAt(point: GeoPoint, zone: String) = HomeScenes.state.copy(
    weatherBrief = null, latitude = point.latitude, longitude = point.longitude, snapshotZoneId = zone,
    sunTimesToday = SunTimes.around(HomeScenes.now, point.latitude, point.longitude),
    fusedHours = HomeScenes.state.fusedHours.filter { it.timestampMillis in HomeScenes.now - 3_600_000L..HomeScenes.now + 5 * 3_600_000L }
      .map { it.copy(values = it.values + (FusionVariables.PRECIPITATION to FusedValue(0.0, emptyList())) + (FusionVariables.PRECIP_PROBABILITY to FusedValue(0.0, emptyList())), kind = WeatherKind.CLEAR) },
  )

  /** Il riepilogo rapido con un cielo sereno in [point], alle [now]. */
  @Composable
  private fun Summary(point: GeoPoint, now: Long) {
    val brief = HomeScenes.state.weatherBrief!!.let { base ->
      val model = base.current!!.evidence.first().copy(sourceTimestampMillis = now - 20 * 60_000L, downloadedAtMillis = now - 9 * 60_000L)
      base.copy(
        precipitation = base.precipitation.copy(evaluatedAtMillis = now, coordinates = point, evidence = listOf(model)),
        current = base.current!!.copy(kind = WeatherKind.CLEAR, evidence = listOf(model)), routines = emptyList(), timeline = emptyList(),
      )
    }
    val resources = compose.activity.resources
    Column(Modifier.padding(20.dp)) {
      HomeGlanceSummaryContent(WeatherBriefFormatter.document(resources, brief, "Bologna", UnitFormatter(resources, UnitPreferences.METRIC), Locale.ITALY, now), brief, "Bologna", null, now)
    }
  }

  /** Alle 14:20 di Bologna a Tokyo sono le 22:20: le icone guardano il posto, non il telefono. */
  @Test fun `dove e' notte le icone hanno la luna`() {
    val (bologna, tokyo) = GeoPoint(44.5, 11.34) to GeoPoint(35.68, 139.69)
    val places = listOf("Bologna" to clearAt(bologna, "Europe/Rome"), "Tokyo" to clearAt(tokyo, "Asia/Tokyo"))
    val scenes: Map<String, @Composable (HomeUiState) -> Unit> = mapOf(
      "striscia" to { WidgetTileContent(HomeWidget.HOURLY, it) },
      "pagina" to { state -> rememberHourlyModel(state).let { model -> LazyColumn { hourlyPage(model) } } },
      "riepilogo" to { Summary(GeoPoint(it.latitude!!, it.longitude!!), HomeScenes.now) },
      "riepilogo-di-sera" to { Summary(GeoPoint(it.latitude!!, it.longitude!!), HomeScenes.now + 9 * 3_600_000L) },
    )
    var shown by mutableStateOf(scenes.values.first() to places.first().second)
    show { key(shown) { shown.first(shown.second) } }
    val seen = scenes.flatMap { (name, scene) -> places.map { (place, state) ->
      shown = scene to state
      compose.waitForIdle()
      compose.activity.shoot("notte/$name-$place", height = 900)
      "$name, $place" to compose.activity.pixels().sunPoints()
    } }.toMap()
    val sunny = setOf("striscia, Bologna", "pagina, Bologna", "riepilogo, Bologna", "riepilogo-di-sera, Tokyo")
    assertEquals("$seen", seen.keys.associateWith { it in sunny }, seen.mapValues { it.value > 500 })
  }

  @Test fun `senza pioggia l'azzurro della pioggia non c'e'`() {
    val dry = steady(FusionVariables.PRECIPITATION, 0.0).copy(cleaning = HomeScenes.cleaning(true))
    var tiles by mutableStateOf(listOf(HomeWidget.PRECIPITATION))
    show { Column { tiles.forEach { WidgetTileContent(it, if (it == HomeWidget.PRECIPITATION) HomeScenes.state else dry) } } }
    assertTrue("la prova riconosce la pioggia", compose.activity.pixels().count(WeatherColors.Rain) > 100)
    tiles = listOf(HomeWidget.DETAILS, HomeWidget.PRESSURE)
    compose.waitForIdle()
    assertEquals(0, compose.activity.pixels().count(WeatherColors.Rain))
  }

  @Test fun lAriaDiPrimaDiceLaDataEIlPeggioInArrivoEscludeLeOrePassate() {
    val now = HomeScenes.now
    val air = HomeScenes.state.airQuality!!.copy(
      observedAtMillis = now - 4 * 3_600_000L,
      forecast = listOf(AqiPoint(now - 3_600_000L, 121), AqiPoint(now, 110), AqiPoint(now + 3_600_000L, 23)),
    )
    val state = HomeScenes.state.copy(airQuality = air)
    show {
      CompositionLocalProvider(LocalHomeNow provides now) {
        Column { WidgetPageBody(HomeWidget.AIR_QUALITY, state, HomeScenes.deps) }
      }
    }
    compose.onNodeWithText(TimeFormats.dayTime(air.observedAtMillis, state.placeZone), substring = true).assertExists()
    compose.onNodeWithText(text(R.string.aq_pollutants_now).uppercase()).assertDoesNotExist()
    compose.onNodeWithText("23 ·", substring = true).assertExists()
  }

  @Test fun `l'aria ha il colore della sua fascia nell'etichetta e nella curva`() {
    val base = HomeScenes.now - HomeScenes.now.mod(3_600_000L)
    var index by mutableStateOf(90)
    show {
      val state = HomeScenes.state.copy(
        airQuality = HomeScenes.state.airQuality!!.copy(europeanAqi = index, band = AqiBand.of(index), forecast = (0 until 48).map { AqiPoint(base + it * 3_600_000L, index) }),
      )
      Column {
        HomeDecisionChipRow(listOf(DecisionChipSpec.PoorAir(index, AqiBand.of(index))), {}, HomeScenes.zone)
        WidgetPageBody(HomeWidget.AIR_QUALITY, state, HomeScenes.deps)
      }
    }
    for (next in listOf(90, 110)) {
      index = next
      compose.waitForIdle()
      val image = compose.activity.pixels()
      val color = WeatherColors.aqi(AqiBand.of(next))
      val chip = compose.onNodeWithTag("decision_chip_aqi").fetchSemanticsNode().boundsInRoot
      assertTrue("$next nell'etichetta: ${image.count(color, chip)}", image.count(color, chip) > 20)
      val chart = box(text(R.string.aq_forecast))
      assertTrue("$next nella curva: ${image.count(color, chart)}", image.count(color, chart) > 500)
    }
  }

  @Test fun `gli assi coprono il loro tratto nell'unita' di chi guarda`() {
    val calm = steady(FusionVariables.WIND_SPEED, 7.0).let { state ->
      state.copy(barometerApplies = false, fusedHours = state.fusedHours.mapIndexed { i, hour ->
        hour.copy(values = hour.values + (FusionVariables.HUMIDITY to FusedValue(87.0, emptyList())) + (FusionVariables.PRESSURE_MSL to FusedValue(1013.0 + i % 3 * 0.4, emptyList())))
      })
    }
    var page by mutableStateOf(HomeWidget.DETAILS)
    show(UnitPreferences.METRIC.copy(wind = WindUnit.MS)) { Column { key(page) { WidgetPageBody(page, calm, HomeScenes.deps) } } }
    ticks(text(R.string.common_humidity)).let { assertEquals("umidita': $it", 0.0 to 100.0, it.min() to it.max()) }
    // Venti chilometri all'ora sono cinque metri al secondo e mezzo.
    ticks(text(R.string.common_wind)).let { assertTrue("vento in m/s: $it", it.min() == 0.0 && it.max() in 5.0..10.0) }
    page = HomeWidget.PRESSURE
    compose.waitForIdle()
    ticks(text(R.string.pressure_provider_series)).let { assertTrue("pressione: $it", it.max() - it.min() >= 10) }
  }

  @Test fun `la nebbia fitta non diventa «0 km»`() {
    show { Column { WidgetPageBody(HomeWidget.DETAILS, steady(FusionVariables.VISIBILITY, 300.0), HomeScenes.deps) } }
    val said = compose.onNode(hasContentDescription(text(R.string.common_visibility), substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
      .fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
    assertTrue(said, "0,3" in said)
  }

  @Test fun `la fascia fra le fonti si vede attorno alla temperatura`() {
    var spread by mutableStateOf(0.0)
    show {
      val state = steady(FusionVariables.TEMPERATURE, 12.0).run {
        copy(fusedHours = fusedHours.map { hour -> hour.copy(values = hour.values + (FusionVariables.TEMPERATURE to FusedValue(12.0, emptyList(), QuantileBand(12 - spread, 12.0, 12 + spread, 4)))) })
      }
      val model = rememberHourlyModel(state)
      LazyColumn { hourlyPage(model) }
    }
    // Un velo grigio: non e' nero, non e' la linea bianca e non e' il nastro colorato.
    fun veil(): Int {
      val image = compose.activity.pixels()
      val at = box(text(R.string.hourly_chart_title))
      return (at.top.toInt() until at.bottom.toInt()).sumOf { y -> (at.left.toInt() until at.right.toInt()).count { x -> hue(Color(image.getPixel(x, y))).let { (_, s, v) -> s < 0.2f && v in 0.12f..0.4f } } }
    }
    val narrow = veil()
    spread = 5.0
    compose.waitForIdle()
    assertTrue("stretta: $narrow, larga: ${veil()}", veil() > narrow + 20_000)
  }

  @Test fun `nella pagina Aria ogni numero sta sotto la sua intestazione`() {
    show { Column { WidgetPageBody(HomeWidget.AIR_QUALITY, HomeScenes.state, HomeScenes.deps) } }
    fun lefts(words: String) = compose.onAllNodes(hasText(words), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot.left }
    // Il PM2.5: 82,4 microgrammi, che valgono 118.
    assertEquals(lefts("µg/m³").single(), lefts("82,4").single(), 1f)
    assertTrue("118 a ${lefts("118")}", lefts(text(R.string.aq_col_subindex)).single() in lefts("118"))
  }

  @Test fun `nel Giornaliero l'alba viene prima del tramonto`() {
    show { Column { WidgetPageBody(HomeWidget.DAILY, HomeScenes.state, HomeScenes.deps) } }
    val times = compose.textContrasts().mapNotNull { Regex("(\\d\\d:\\d\\d)–(\\d\\d:\\d\\d)").matchEntire(it.first)?.destructured?.toList() }
    assertTrue("$times", times.size >= 5 && times.all { (rise, set) -> rise < "12:00" && set > "12:00" })
  }

  @Test fun `fuori casa il quadrante ha la pressione dei servizi`() {
    val away = HomeScenes.state.copy(barometerApplies = false)
    show { WidgetTileContent(HomeWidget.PRESSURE, away) }
    val forecast = away.fusedHours.nearestHour(HomeScenes.now)!!.first.values.getValue(FusionVariables.PRESSURE_MSL).value
    val needle = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
    assertEquals(forecast.toFloat(), needle.current, 0.05f)
  }

  @Test @Config(fontScale = 2f) fun `col testo grande la massima viene prima della minima, come in Home`() {
    show { Column { WidgetPageBody(HomeWidget.DAILY, HomeScenes.state, HomeScenes.deps) } }
    val (max, min) = listOf("Max ", "Min ").map { compose.onAllNodes(hasText(it, substring = true), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot }
    assertTrue("$max, $min", max.top < min.top || max.top == min.top && max.left < min.left)
  }

  private var page: LazyGridState? = null

  @Composable
  private fun Grid(state: HomeUiState, vararg order: HomeWidget) = Box {
    val grid = rememberLazyGridState().also { page = it }
    val collapse = remember { HeaderCollapseState() }
    HomeGrid(
      state = state, headerWeather = HomeHeaderWeather(-8.0, WeatherKind.CLOUDY), onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {}, sharedWithYou = null,
      gridState = grid, quality = rememberFluidGlassQuality(), collapse = collapse, flingBehavior = ScrollableDefaults.flingBehavior(), order = order.map { it.id },
      overscroll = remember { FluidEdgeOverscrollState(reducedMotion = true) { false } }, drag = remember { GridDragController(grid) { emptySet() } },
      onMove = { _, _ -> }, onDrop = {}, onOpenWidget = {},
    )
    CompactHeader(-8.0, grid, collapse, rememberGlassBackdrop(), {}, false, Modifier.align(Alignment.TopCenter), WeatherKind.CLOUDY)
  }

  private val known = HomeScenes.state.copy(cleaning = HomeScenes.cleaning(true))

  @Test fun `pressione e aria, una accanto all'altra, sono alte uguali`() {
    var state by mutableStateOf(known)
    show { Grid(state, HomeWidget.PRESSURE, HomeWidget.AIR_QUALITY) }
    // Scende, quota ignota, un altro posto, senza l'aria, e di nuovo la prima, piu' bassa.
    for (next in listOf(known, HomeScenes.state, known.copy(barometerApplies = false), known.copy(airQuality = null), known)) {
      state = next
      compose.waitForIdle()
      val (pressure, air) = listOf(HomeWidget.PRESSURE, HomeWidget.AIR_QUALITY).map { compose.onNode(hasText(text(it.titleRes).uppercase())).fetchSemanticsNode().size }
      assertTrue("affiancate: $pressure, $air", pressure.width < 400 && air.width < 400)
      assertEquals(pressure.height, air.height)
    }
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h740dp-mdpi") fun `la pillola arriva quando le etichette sono passate`() {
    show { Grid(HomeScenes.state.copy(officialAlerts = emptyList()), *HomeWidget.entries.toTypedArray()) }
    fun tops(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().map { it.boundsInRoot }
    val pill = hasText("-8°", substring = true) and hasText("·", substring = true)
    val chips = SemanticsMatcher("etichetta") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("decision_chip") == true }
    assertTrue("le etichette ci sono", tops(chips).isNotEmpty())
    var seen = false
    repeat(60) { step ->
      val bar = tops(pill).singleOrNull()
      tops(chips).forEach { chip -> if (bar != null) assertTrue("passo $step: $chip sotto $bar", chip.bottom <= bar.top + 1f) }
      seen = seen || bar != null
      compose.runOnUiThread { runBlocking { page!!.scroll { scrollBy(10f) } } }
      compose.waitForIdle()
    }
    assertTrue("la pillola arriva", seen)
  }
}
