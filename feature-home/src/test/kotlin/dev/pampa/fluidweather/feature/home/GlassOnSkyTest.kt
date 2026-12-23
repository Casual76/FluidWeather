package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.glassMaterialSource
import dev.antigravity.fluidengine.ui.fluid.rememberCombinedGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.lineBox
import dev.pampa.fluidweather.testing.pixels
import java.io.File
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

private const val SMALL = "it-rIT-w360dp-h800dp-xhdpi"
private const val TALL = "it-rIT-w411dp-h914dp-xhdpi"

/**
 * Le scritte sul vetro della Home, col vetro che legge il cielo come sul telefono ([RealGlass]): sul cielo chiaro un vetro che
 * segue lo sfondo diventa chiaro, e la scritta bianca sparisce (1,3:1 con la neve). Almeno 4,5:1, con e senza un'allerta in cima.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = SMALL, instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassOnSkyTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  /** [whole]: la Home con tutte le sue tessere piene, non solo la striscia oraria. */
  private data class Sky(val kind: WeatherKind, val alert: Boolean, val whole: Boolean = false)

  private var sky by mutableStateOf(Sky(WeatherKind.SNOW, alert = true))
  private var under by mutableStateOf(Color.White)
  private var page: LazyGridState? = null

  private fun show(content: @Composable () -> Unit) {
    SystemClock.setCurrentTimeMillis(HomeScenes.now)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(
          LocalContentColor provides MaterialTheme.colorScheme.onSurface,
          LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
          content = content,
        )
      }
    }
  }

  private fun settled(fresh: Boolean = true): Bitmap {
    glass.settle(compose, fresh)
    return compose.activity.pixels()
  }

  private fun two(ratio: Float) = "%.2f".format(Locale.ROOT, ratio)

  private fun save(name: String, image: Bitmap) {
    File(shots ?: return, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  /** Le etichette e la striscia oraria nella Home vera, sul cielo vero a mezzogiorno. */
  @Composable
  private fun Home() = key(sky) {
    val collapse = remember { HeaderCollapseState() }
    val scene = rememberGlassBackdrop()
    val grid = rememberLazyGridState().also { page = it }
    Box(Modifier.fillMaxSize()) {
      WeatherScene(
        SkyState(phase = DayPhase.DAY, kind = sky.kind, cloudCoverPercent = null, latitude = 44.5, longitude = 11.34, sunAltitudeDegrees = 60.0), SceneQuality.FULL,
        Modifier.fillMaxSize().glassBackdropSource(scene), liveSky = true, zone = HomeScenes.zone, text = collapse.text,
      )
      CompositionLocalProvider(LocalFluidCanvasBackdrop provides scene, LocalGlassBackdrop provides scene) {
        val state = remember {
          val state = if (sky.whole) HomeScenes.state else HomeScenes.state.copy(weatherBrief = null, nextHours = null, airQuality = null)
          state.copy(officialAlerts = if (sky.alert) listOf(HomeScenes.alert("Orange", "Rain-flood", -1.0, 4.2)) else emptyList())
        }
        HomeGrid(
          state = state, headerWeather = HomeHeaderWeather(-8.0, sky.kind), onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {}, sharedWithYou = null,
          gridState = grid, quality = rememberFluidGlassQuality(), collapse = collapse, flingBehavior = ScrollableDefaults.flingBehavior(),
          order = if (sky.whole) HomeWidget.entries.map { it.id } else listOf(HomeWidget.HOURLY.id), overscroll = remember { FluidEdgeOverscrollState(reducedMotion = true) { false } },
          drag = remember { GridDragController(grid) { emptySet() } }, onMove = { _, _ -> }, onDrop = {}, onOpenWidget = {},
        )
      }
    }
  }

  /**
   * Il contrasto peggiore di ogni scritta di [image] che [wanted] vuole: a finestre larghe quanto e' alta la riga, il fondo e' il
   * terzo piu' scuro dei punti e l'inchiostro il colore dichiarato, posato su quel fondo.
   */
  private fun contrasts(image: Bitmap, wanted: Regex): List<Pair<String, Float>> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }.flatMap { node ->
      val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.single()
      val text = layout.layoutInput.text.text
      if (!wanted.containsMatchIn(text)) return@flatMap emptyList()
      (0 until layout.lineCount).mapNotNull { line ->
        val box = layout.lineBox(line).translate(node.positionInRoot)
        if (box.top < 0f || box.bottom > image.height || box.intersect(node.boundsInRoot).let { it.width < box.width * 0.9f || it.height < box.height * 0.7f }) return@mapNotNull null
        val side = box.height.toInt()
        (box.left.toInt() until box.right.toInt() step side).filter { it + side * 0.4f <= box.right }.minOfOrNull { left ->
          val points = (box.top.toInt() until box.bottom.toInt()).flatMap { y -> (left until minOf(left + side, box.right.toInt())).map { x -> Color(image.getPixel(x, y)) } }
          val back = points.sortedBy { it.luminance() }[points.size * 3 / 10]
          val ink = layout.layoutInput.style.color.compositeOver(back)
          (maxOf(ink.luminance(), back.luminance()) + 0.05f) / (minOf(ink.luminance(), back.luminance()) + 0.05f)
        }?.let { text to it }
      }
    }

  /** Con le immagini da salvare, tutti i cieli con e senza allerta; senza, i due peggiori: ogni scena costa dieci secondi. */
  private val shots = System.getenv("FLUIDWEATHER_SHOTS")?.let { File(it, "vetro") }
  private val skies =
    if (shots == null) listOf(Sky(WeatherKind.SNOW, alert = true), Sky(WeatherKind.CLEAR, alert = true))
    else listOf(WeatherKind.SNOW, WeatherKind.FOG, WeatherKind.CLOUDY, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLEAR).flatMap { listOf(Sky(it, alert = true), Sky(it, alert = false)) }

  private fun legible(skies: List<Sky> = this.skies.take(if (shots == null) 1 else Int.MAX_VALUE)) {
    val report = StringBuilder()
    val poor = mutableListOf<String>()
    show { Home() }
    for (next in skies) {
      sky = next
      val first = settled()
      val name = "${compose.activity.resources.configuration.run { "$screenWidthDp-${(fontScale * 100).toInt()}" }}-${next.kind.name.lowercase()}${if (next.alert) "-allerta" else ""}"
      save(name, first)
      val labels = contrasts(first, Regex("^(Ombrello|Giacca|Pioggia possibile|Aggiungi un momento)"))
      // La striscia in fondo allo schermo, dove il cielo e' piu' chiaro.
      compose.runOnUiThread { runBlocking { page!!.scroll { scrollBy(10_000f) } } }
      val last = settled(fresh = false)
      save("$name-striscia", last)
      val hours = contrasts(last, Regex("^(\\d\\d|\\d+%|-?\\d+°)$"))
      assertTrue("$name: $labels, $hours", labels.size >= 2 && hours.any { it.first.endsWith("%") })
      (labels + hours).groupBy({ it.first }, { it.second }).forEach { (text, all) -> if (all.min() < 4.5f) poor += "$name: «$text» ${two(all.min())}" }
      report.append(name).append(" | etichette ${two(labels.minOf { it.second })}")
      hours.groupBy { if (it.first.endsWith("%")) "percentuali" else if (it.first.endsWith("°")) "gradi" else "ore" }
        .forEach { (what, all) -> report.append(" | $what ${two(all.minOf { it.second })}") }
      report.append('\n')
    }
    println(report)
    assertEquals("Scritte poco leggibili sul vetro", "", poor.joinToString("\n"))
  }

  @Test fun `etichette e striscia oraria si leggono con ogni cielo`() = legible(skies)
  @Test @Config(fontScale = 2f) fun `e col testo doppio`() = legible()
  @Test @Config(qualifiers = TALL) fun `e su un telefono alto`() = legible()
  @Test @Config(qualifiers = TALL, fontScale = 2f) fun `e su un telefono alto col testo doppio`() = legible()

  /** Tutta la Home, dalla prima riga all'ultima, col sole fra le nuvole: e' il cielo piu' chiaro dietro il vetro. */
  @Test fun `ogni scritta delle tessere si legge`() {
    sky = Sky(WeatherKind.PARTLY_CLOUDY, alert = true, whole = true)
    show { Home() }
    val seen = mutableMapOf<String, Float>()
    while (true) {
      val image = settled(fresh = false)
      // La terza etichetta della testata qui resta senza vetro ([RealGlass]), sul telefono no.
      contrasts(image, Regex("^(?!Aria: )")).forEach { (text, ratio) -> seen.merge(text, ratio, ::minOf) }
      if (!page!!.canScrollForward) break
      compose.runOnUiThread { runBlocking { page!!.scroll { scrollBy(image.height * 0.8f) } } }
    }
    assertTrue("scritte viste: ${seen.size}", seen.size > 80)
    assertEquals("Scritte poco leggibili sul vetro", "", seen.filterValues { it < 4.5f }.map { (text, ratio) -> "«$text» ${two(ratio)}" }.joinToString("\n"))
  }

  @Test fun `la barra ha un lato solo, scuro, anche sopra il bianco`() {
    show {
      val sky = rememberGlassBackdrop()
      val shade = rememberGlassBackdrop()
      Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().glassMaterialSource(shade).background(BarShade))
        Box(Modifier.fillMaxSize().glassBackdropSource(sky).background(under))
        HomeFloatingBar(
          locationName = "Bologna", isGps = true, backdrop = rememberCombinedGlassBackdrop(sky, shade), menuState = rememberFluidMorphMenuState(),
          locationExpanded = false, onLocationBounds = {}, onLocationTap = {}, onLocationSwipe = {}, onOpenRadar = {}, onOpenReport = {},
          onOpenBenchmark = {}, onOpenSettings = {}, assistant = null, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
        )
      }
    }
    for (color in listOf(Color.White, Color(0xFFB4BEC8), Color(0xFF0B1020))) {
      under = color
      val image = settled()
      save("barra-${"%08x".format(color.toArgb())}", image)
      val text = contrasts(image, Regex("Bologna")).single().second
      assertTrue("Bologna su $color: $text", text >= 4.5f)
      for (id in listOf(R.string.radar_title, R.string.home_menu)) {
        val name = compose.activity.getString(id)
        val box = compose.onNode(SemanticsMatcher(name) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true }).fetchSemanticsNode().boundsInRoot.deflate(8f)
        val light = (box.top.toInt()..box.bottom.toInt() step 2).flatMap { y -> (box.left.toInt()..box.right.toInt() step 2).map { x -> Color(image.getPixel(x, y)).luminance() } }.sorted()
        // Il vetro e' quasi tutto il tasto, il simbolo la cosa piu' chiara: se girasse sarebbe il contrario.
        assertTrue("$name su $color: vetro ${light[light.size / 2]}, simbolo ${light.last()}", light[light.size / 2] < 0.18f && light.last() > 0.6f)
      }
    }
  }
}
