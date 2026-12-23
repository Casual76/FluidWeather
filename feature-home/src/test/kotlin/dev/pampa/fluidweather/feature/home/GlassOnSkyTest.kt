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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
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
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.lineBox
import dev.pampa.fluidweather.testing.pixels
import java.io.File
import java.util.Locale
import kotlin.math.abs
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

  /** [whole]: la Home con tutte le sue tessere piene, non solo la striscia oraria. [scale]: coi gradi di [everyDegree]. */
  private data class Sky(val kind: WeatherKind, val alert: Boolean, val whole: Boolean = false, val scale: Boolean = false)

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
          val state = if (sky.scale) everyDegree else if (sky.whole) HomeScenes.state else HomeScenes.state.copy(weatherBrief = null, nextHours = null, airQuality = null)
          state.copy(officialAlerts = if (sky.alert) listOf(HomeScenes.alert("Orange", "Rain-flood", -1.0, 4.2)) else emptyList(), officialAlertsUnverified = sky.whole)
        }
        HomeGrid(
          state = state, headerWeather = HomeHeaderWeather(-8.0, sky.kind), onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {}, sharedWithYou = null,
          gridState = grid, quality = rememberFluidGlassQuality(), collapse = collapse, flingBehavior = ScrollableDefaults.flingBehavior(),
          order = if (sky.whole) HomeWidget.entries.map { it.id } else listOf(HomeWidget.HOURLY.id), overscroll = remember { FluidEdgeOverscrollState(reducedMotion = true) { false } },
          drag = remember { GridDragController(grid) { emptySet() } }, onMove = { _, _ -> }, onDrop = {}, onOpenWidget = {},
          labPages = if (sky.whole) HomeLabPage.entries else emptyList(), labModel = HomeScenes.lab,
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

  /** Tutta la Home, dalla prima riga all'ultima, Laboratorio compreso, col sole fra le nuvole: e' il cielo piu' chiaro dietro il vetro. */
  @Test fun `ogni scritta delle tessere si legge`() {
    sky = Sky(WeatherKind.PARTLY_CLOUDY, alert = true, whole = true)
    show { Home() }
    val seen = mutableMapOf<String, Float>()
    // La terza etichetta della testata qui resta senza vetro ([RealGlass]), sul telefono no.
    fun look() = settled(fresh = false).also { image -> contrasts(image, Regex("^(?!Aria: )")).forEach { (text, ratio) -> seen.merge(text, ratio, ::minOf) } }
    while (true) {
      val image = look()
      if (!page!!.canScrollForward) break
      compose.runOnUiThread { runBlocking { page!!.scroll { scrollBy(image.height * 0.8f) } } }
    }
    // Al posto dell'allerta, la riga che dice che non si sa se ce ne sono.
    sky = sky.copy(alert = false)
    settled(fresh = false)
    place("official_alerts", top = true)
    look()
    for (needed in listOf(R.string.home_official_alerts_unverified, R.string.lab_home_section)) {
      assertTrue("manca «${compose.activity.getString(needed)}»", seen.keys.any { it.contains(compose.activity.getString(needed), ignoreCase = true) })
    }
    assertTrue("scritte viste: ${seen.size}", seen.size > 80)
    assertEquals("Scritte poco leggibili sul vetro", "", seen.filterValues { it < 4.5f }.map { (text, ratio) -> "«$text» ${two(ratio)}" }.joinToString("\n"))
  }

  /** Dal gelo al caldo: nella striscia ogni ora e' una punta della linea, e dopodomani e i giorni dopo hanno un pezzo di scala ciascuno. */
  private val everyDegree = HomeScenes.state.copy(
    fusedHours = HomeScenes.state.fusedHours.mapIndexed { i, hour ->
      val day = i / 24 - 1
      val degrees = if (day < 2) listOf(-34.0, 14.0, -10.0, 34.0, 0.0, 26.0, -20.0, 42.0)[i % 8]
      else listOf(-34.0 to -18.0, -12.0 to -4.0, -2.0 to 6.0, 8.0 to 16.0, 18.0 to 26.0, 28.0 to 34.0, 36.0 to 42.0)[(day - 2) % 7].run { if (i % 24 < 12) first else second }
      hour.copy(values = hour.values + (FusionVariables.TEMPERATURE to FusedValue(degrees, emptyList())))
    },
  )

  /** Porta la tessera [id] sotto la testata, o col fondo sul fondo dello schermo. */
  private fun place(id: String, top: Boolean) = compose.runOnUiThread {
    runBlocking {
      val grid = page!!
      var index = 0
      while (grid.layoutInfo.visibleItemsInfo.none { it.key == id }) grid.scrollToItem(index++)
      val tile = grid.layoutInfo.visibleItemsInfo.first { it.key == id }
      grid.scroll { scrollBy(tile.offset.y - if (top) 200f else grid.layoutInfo.viewportEndOffset - tile.size.height - 16f) }
    }
  }

  private fun words(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("").orEmpty()

  /** Quanto il colore di [celsius], disegnato in ([x], [y]), si stacca da quello che ha subito sopra e subito sotto; null se li' non c'e'. */
  private fun Bitmap.edge(x: Int, y: Int, celsius: Double): Float? {
    val wanted = TemperatureColors.at(celsius)
    fun seen(at: Int) = Color(getPixel(x, at))
    fun drawn(at: Int) = seen(at).let { maxOf(abs(it.red - wanted.red), abs(it.green - wanted.green), abs(it.blue - wanted.blue)) < 0.06f }
    if (!drawn(y)) return null
    return listOf(-1, 1).minOf { step ->
      val out = generateSequence(y) { it + step }.first { !drawn(it) }
      // Un punto e mezzo: la riga di confine e' mezza e mezza.
      (0..2).maxOf { (maxOf(wanted.luminance(), seen(out + it * step).luminance()) + 0.05f) / (minOf(wanted.luminance(), seen(out + it * step).luminance()) + 0.05f) }
    }
  }

  /** Il contrasto di ogni barra dei giorni e di ogni punta della linea oraria che si vede intera, coi gradi. */
  private fun temperatures(image: Bitmap): Map<String, Float> {
    val dp = compose.activity.resources.displayMetrics.density
    val screen = Rect(0f, 12 * dp, image.width.toFloat(), image.height - 12 * dp)
    val nodes = compose.onAllNodes(SemanticsMatcher("ogni nodo") { true }, useUnmergedTree = true).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }
    val rows = nodes.filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("daily_row_") == true && screen.contains(it.boundsInRoot.topLeft) && screen.contains(it.boundsInRoot.bottomLeft) }
    val bars = rows.flatMap { row ->
      val texts = row.children.filter { words(it).endsWith("°") }
      val (low, high) = texts.map { words(it).filter { c -> c == '-' || c.isDigit() }.toDouble() }.sorted()
      // Sulla riga la barra sta fra i due numeri; col testo grande, sotto, e' larga quanto la riga.
      val inline = compose.activity.resources.configuration.fontScale <= 1.4f
      val (left, right) = if (inline) texts[0].boundsInRoot.right + 8 * dp to texts[1].boundsInRoot.left - 8 * dp else row.boundsInRoot.left to row.boundsInRoot.right
      val y = if (inline) row.boundsInRoot.center.y else row.boundsInRoot.bottom - 3 * dp
      (0..4).mapNotNull { step ->
        val degrees = low + (high - low) * step / 4
        image.edge((left + 3 * dp + (degrees + 34) / 76 * (right - left - 6 * dp)).toInt(), y.toInt(), degrees)?.let { "barra ${degrees.toInt()}°" to it }
      }
    }
    val tips = nodes.filter { Regex("-?\\d+°").matches(words(it)) }.mapNotNull { node ->
      val strip = generateSequence(node.parent) { it.parent }.firstOrNull { SemanticsProperties.HorizontalScrollAxisRange in it.config }?.boundsInRoot ?: return@mapNotNull null
      val (x, y) = Offset(node.positionInRoot.x + node.size.width / 2, node.boundsInRoot.bottom)
      // La prima ora ha il punto di «adesso», col bianco dentro; l'ultima puo' essere a meta' oltre il bordo.
      val first = strip.left + 58 * dp * compose.activity.resources.configuration.fontScale
      if (x < first || x > strip.right - 4 * dp || !screen.contains(Offset(x, y))) return@mapNotNull null
      (0..(16 * dp).toInt()).firstNotNullOfOrNull { image.edge(x.toInt(), y.toInt() + it, words(node).trim('°').toDouble()) }?.let { "linea ${words(node)}" to it }
    }
    return (bars + tips).groupBy({ it.first }, { it.second }).mapValues { it.value.min() }
  }

  /** Le barre e la linea hanno i colori della scala, che non cambiano col cielo: dal gelo al caldo, in alto e in fondo, almeno 3:1. */
  private fun standsOut(vararg skies: WeatherKind) {
    show { Home() }
    val poor = mutableListOf<String>()
    for (kind in skies) {
      sky = Sky(kind, alert = false, whole = true, scale = true)
      settled()
      val seen = mutableMapOf<String, Float>()
      for ((id, top) in listOf(HomeWidget.HOURLY.id to true, HomeWidget.DAILY.id to true, HomeWidget.DAILY.id to false, HomeWidget.HOURLY.id to false)) {
        place(id, top)
        val image = settled(fresh = false)
        val where = "$id ${if (top) "in alto" else "in fondo"}"
        save("${compose.activity.resources.configuration.run { "$screenWidthDp-${(fontScale * 100).toInt()}" }}-${kind.name.lowercase()}-gradi-$where", image)
        val here = temperatures(image)
        println("${kind.name} $where: ${here.entries.sortedBy { it.value }.joinToString { (what, ratio) -> "$what ${two(ratio)}" }}")
        here.forEach { (what, ratio) -> seen.merge(what, ratio, ::minOf); if (ratio < 3f) poor += "${kind.name} $where: $what ${two(ratio)}" }
      }
      for (what in listOf("barra -34°", "barra 42°", "linea -34°", "linea 42°")) assertTrue("$kind: manca $what in ${seen.keys}", what in seen)
    }
    assertEquals("Gradi che si perdono nel vetro", "", poor.joinToString("\n"))
  }

  @Test fun `i gradi si staccano dal vetro in alto e in fondo allo schermo`() =
    if (shots == null) standsOut(WeatherKind.PARTLY_CLOUDY, WeatherKind.SNOW) else standsOut(WeatherKind.PARTLY_CLOUDY, WeatherKind.SNOW, WeatherKind.CLEAR, WeatherKind.CLOUDY, WeatherKind.FOG)

  @Test @Config(fontScale = 2f) fun `e i gradi col testo doppio`() = standsOut(WeatherKind.PARTLY_CLOUDY)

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
