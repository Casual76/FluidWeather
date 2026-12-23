package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.ui.CelestialBody
import dev.pampa.fluidweather.core.ui.SceneBudget
import dev.pampa.fluidweather.core.ui.SceneThrottleReason
import dev.pampa.fluidweather.core.ui.SkyPalette
import dev.pampa.fluidweather.core.ui.TextOnSky
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyAtmosphereInput
import dev.pampa.fluidweather.core.ui.SkyAtmospherePolicy
import dev.pampa.fluidweather.core.ui.SkyAtmosphereSample
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.testing.lineBox
import dev.pampa.fluidweather.testing.pixels
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PLACE = "Bologna"
private const val DEGREES = 10

/**
 * La testata si legge sopra ogni cielo: il contrasto del testo coi pixel veri dello shader che gli stanno sotto, nuvole e
 * sole compresi, a ogni ora e con ogni tempo. Almeno 3:1 per la temperatura, 4,5:1 per tutto il resto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-hdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HeaderOnSkyTest {
  /** Con le immagini da salvare si guardano tutti i cieli da vicino; senza, i piu' chiari e a un punto per dp, che bastano. */
  private val shots = System.getenv("FLUIDWEATHER_SHOTS")?.let { File(it, "cielo") }

  @get:Rule(order = 0) val rome = object : ExternalResource() {
    private val zone = TimeZone.getDefault()
    override fun before() {
      TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
      if (shots == null) RuntimeEnvironment.setQualifiers("+mdpi")
    }
    override fun after() = TimeZone.setDefault(zone)
  }
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  /** [cover]: quella misurata, che accende l'atmosfera ottica; null, il disegno del solo simbolo. [live]: lo shader, o il Canvas. */
  private data class Sky(
    val name: String, val at: String, val kind: WeatherKind, val cover: Double? = null, val rain: Double = 0.0, val live: Boolean = true,
  ) {
    /** Lo disegna la Home vera, che dice lei al cielo dove sta il testo; pioggia e coperture misurate le ha dai dati, e qui no. */
    val fromHome get() = live && cover == null && kind in setOf(WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.FOG)
  }

  private val hours = listOf(
    "alba" to "2026-03-21T06:25", "tramonto" to "2026-03-21T18:20", "mezzogiorno d'estate" to "2026-06-21T13:15", "ora d'oro" to "2026-06-21T20:05",
    "pomeriggio" to "2026-06-24T17:00", "mattino" to "2026-12-22T09:30", "mezzogiorno d'inverno" to "2026-12-22T12:15", "notte" to "2026-12-24T23:00",
  )

  private val skies = (
    hours.flatMap { (name, at) ->
      listOf(WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.FOG, WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.RAIN, WeatherKind.THUNDERSTORM)
        .map { Sky("$name ${it.name.lowercase()}", at, it) } +
        listOf(5.0, 50.0, 100.0).map { Sky("$name coperto al ${it.toInt()}", at, if (it > 60) WeatherKind.CLOUDY else if (it > 20) WeatherKind.PARTLY_CLOUDY else WeatherKind.CLEAR, it) }
    } + (18..22).map { Sky("nuvole del $it", "2026-06-${it}T15:30", WeatherKind.PARTLY_CLOUDY, 60.0) } +
      // I telefoni senza shader.
      hours.filter { it.first in setOf("mezzogiorno d'estate", "mezzogiorno d'inverno", "tramonto") }.flatMap { (name, at) ->
        listOf(WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.FOG, WeatherKind.SNOW, WeatherKind.THUNDERSTORM)
          .map { Sky("$name ${it.name.lowercase()} senza shader", at, it, live = false) }
      }
    )
    .filter { shots != null || it.kind !in setOf(WeatherKind.HEAVY_SNOW, WeatherKind.RAIN, WeatherKind.THUNDERSTORM) }
    // L'orologio di Robolectric va solo avanti.
    .sortedBy { it.at }

  private val zone = ZoneId.of("Europe/Rome")

  private fun Sky.state(now: Long) = SkyState(
    phase = SolarEphemeris.phaseAt(now, 44.5, 11.34), kind = kind, cloudCoverPercent = cover, latitude = 44.5, longitude = 11.34,
    atmosphere = cover?.let {
      SkyAtmospherePolicy.derive(SkyAtmosphereInput(now, SkyAtmosphereSample(now, now, cloudCoverPercent = it, relativeHumidityPercent = 85.0, precipitationRateMmPerHour = rain)))
    },
  )

  private fun save(name: String, folder: String = "", image: () -> Bitmap) {
    if (shots == null) return
    File(File(shots, folder), "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image().compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private var sky by mutableStateOf(skies.first())
  private var ink by mutableStateOf(true)
  private var header: HeaderCollapseState? = null
  private val still = SceneBudget(GlassLevel.FULL, SceneQuality.FULL, 0L, SceneThrottleReason.NONE)
  private var now = 0L

  private fun at(next: Sky) {
    now = LocalDateTime.parse(next.at).atZone(zone).toInstant().toEpochMilli()
    SystemClock.setCurrentTimeMillis(now)
    sky = next
  }

  /**
   * Passa al cielo [next] e aspetta che sia disegnato. Senza shader le nuvole si preparano su un altro thread, e fino ad allora
   * c'e' solo il gradiente, che ha righe di un colore solo.
   */
  private fun turn(next: Sky) {
    at(next)
    if (!next.live) {
      ink = false
      compose.waitForIdle()
      compose.waitUntil(10_000L) {
        val image = compose.activity.pixels()
        (0 until image.height / 2 step 8).any { y -> (0 until image.width step 8).any { x -> image.getPixel(x, y) != image.getPixel(0, y) } }
      }
      ink = true
    }
    compose.waitForIdle()
  }

  /** La testata vera sul cielo di [first], col testo grande [scale] volte. */
  private fun show(first: Sky, scale: Float) {
    at(first)
    compose.setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
          Box(Modifier.fillMaxSize()) {
            key(sky) {
              val state = remember { sky.state(now) }
              val collapse = remember { HeaderCollapseState() }.also { header = it }
              val grid = rememberLazyGridState()
              val weather = HomeHeaderWeather(DEGREES.toDouble(), sky.kind)
              val home = remember {
                HomeUiState(locationName = PLACE, loading = false, maxC = 9.0, minC = 7.0, dataAtMillis = now - 3 * 3_600_000L,
                  latitude = 44.5, longitude = 11.34, phase = state.phase, night = !Celestial.sunUp(now, 44.5, 11.34, zone))
              }
              if (sky.fromHome) {
                // Coperta: un fotogramma fermo, e nessuna lettura dal disco.
                HomeSkyScene(home, weather, HomeScenes.deps, Place.gps(), still, covered = true, grid, remember { mutableStateOf(null) }, collapse.text, Modifier.fillMaxSize())
              } else {
                WeatherScene(state, SceneQuality.FULL, Modifier.fillMaxSize(), running = false, liveSky = sky.live, zone = zone, text = collapse.text)
              }
              Box(Modifier.alpha(if (ink) 1f else 0f).padding(horizontal = 14.dp)) { HomeWeatherHero(home, weather, grid, collapse) }
            }
          }
        }
      }
    }
    // La barra di stato, che in Robolectric non c'e': la testata comincia sotto di lei.
    compose.runOnUiThread {
      val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (24 * compose.density.density).toInt(), 0, 0)).build()
      ViewCompat.dispatchApplyWindowInsets(compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), bars)
    }
  }

  @Test
  fun `la testata si legge sopra ogni cielo`() = legible(scale = 1f, folder = "")

  @Test
  fun `e anche col testo doppio`() = legible(scale = 2f, folder = "200")

  private fun legible(scale: Float, folder: String) {
    show(skies.first(), scale)
    val report = StringBuilder("cielo | " + "nome | gradi | condizione | massima e minima | eta'\n")
    val poor = mutableListOf<String>()
    // Col testo doppio un cielo su tre: la protezione e' la stessa, cambia solo dove finisce.
    for (next in skies.filterIndexed { i, _ -> shots != null || scale == 1f || i % 3 == 0 }) {
      turn(next)
      save(next.name, folder) { compose.activity.pixels() }
      ink = false
      compose.waitForIdle()
      val under = compose.activity.pixels()
      if (scale == 1f) save("${next.name} senza") { under }
      val flakes = next.kind == WeatherKind.SNOW || next.kind == WeatherKind.HEAVY_SNOW
      // Una scritta su piu' righe conta la sua riga peggiore.
      val ratios = spots().map { (name, box, opacity) -> name to worst(under, box, opacity, capsule = name == "eta'", flakes) }
        .groupBy({ it.first }, { it.second }).map { (name, all) -> name to all.min() }
      assertEquals("$next", listOf("nome", "gradi", "condizione", "massima e minima", "eta'"), ratios.map { it.first })
      ink = true
      report.append(next.name).append(ratios.joinToString("") { " | %.2f".format(java.util.Locale.ROOT, it.second) }).append('\n')
      ratios.forEach { (name, ratio) -> if (ratio < (if (name == "gradi") 3f else 4.5f)) poor += "${next.name}: $name %.2f".format(java.util.Locale.ROOT, ratio) }
    }
    println(report)
    shots?.resolve(folder)?.resolve("contrasti.txt")?.writeText(report.toString())
    assertEquals("Testata poco leggibile", "", poor.joinToString("\n"))
  }

  /** Il colore del cielo sotto la testata, dove le nuvole sono libere: [r], [g] e [b] medi da 0 a 255. */
  private fun horizon(): Triple<Double, Double, Double> {
    val image = compose.activity.pixels()
    val points = (image.height / 2 until image.height * 3 / 4 step 6).flatMap { y -> (0 until image.width step 6).map { x -> image.getPixel(x, y) } }
    return Triple(points.map { android.graphics.Color.red(it) }.average(), points.map { android.graphics.Color.green(it) }.average(), points.map { android.graphics.Color.blue(it) }.average())
  }

  @Test
  fun `poco nuvoloso, coperto, neve, pioggia e temporale si distinguono dal cielo, senza leggere`() {
    val kinds = listOf(WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.SNOW, WeatherKind.RAIN, WeatherKind.THUNDERSTORM)
    fun scene(kind: WeatherKind) = Sky("scena ${kind.name.lowercase()}", "2026-06-24T17:00", kind)
    show(scene(kinds.first()), 1f)
    val seen = kinds.associateWith { kind ->
      at(scene(kind))
      compose.waitForIdle()
      save(kind.name.lowercase(), "scene") { compose.activity.pixels() }
      horizon()
    }
    for (one in kinds) for (other in kinds) if (one < other) {
      val (a, b) = seen.getValue(one) to seen.getValue(other)
      val apart = kotlin.math.sqrt((a.first - b.first).let { it * it } + (a.second - b.second).let { it * it } + (a.third - b.third).let { it * it })
      assertTrue("$one e $other: $a e $b", apart > 25.0)
    }
    fun light(kind: WeatherKind) = seen.getValue(kind).toList().average()
    assertTrue("$seen", light(WeatherKind.SNOW) > light(WeatherKind.CLOUDY) && light(WeatherKind.CLOUDY) > light(WeatherKind.RAIN) && light(WeatherKind.RAIN) > light(WeatherKind.THUNDERSTORM))
  }

  /**
   * Con poche nuvole il sole e la luna si vedono sempre: il disco contro il cielo che ha intorno, in pixel, coi cieli di ventotto
   * giorni e a ogni ora. Con coperto, pioggia e neve invece resta dietro.
   */
  @Test
  fun `con poche nuvole il sole e la luna si vedono sempre`() {
    val days = (1..28).filter { shots != null || it % 3 == 0 }.map { day ->
      val hour = listOf(8, 10, 13, 15, 17, 19)[day % 6]
      Sky("sole del $day", "2026-06-%02dT%02d:20".format(day, hour), if (day % 4 == 0) WeatherKind.MOSTLY_CLEAR else WeatherKind.PARTLY_CLOUDY, listOf(35.0, 50.0, 60.0, 70.0, 78.0)[day % 5])
    }
    val nights = (22..26).filter { shots != null || it % 2 == 0 }.map { Sky("luna del $it", "2026-12-${it}T21:00", WeatherKind.PARTLY_CLOUDY) }
    val simple = (days.take(6) + nights.take(2)).map { it.copy(name = "${it.name} senza shader", live = false) }
    val hidden = mutableListOf<String>()
    val all = (days + nights + simple + Sky("coperto", "2026-12-28T12:15", WeatherKind.CLOUDY)).sortedBy { it.at }
    show(all.first(), 1f)
    for (next in all) {
      turn(next)
      save(next.name, "sole-nuvole") { compose.activity.pixels() }
      val seen = disc()
      val line = "${next.name}, ore ${next.at.takeLast(5)}, ${next.kind} ${next.cover}: %.2f".format(java.util.Locale.ROOT, seen)
      println(line)
      if ((seen < 1.5) != (next.kind == WeatherKind.CLOUDY)) hidden += line
    }
    assertEquals("Il sole o la luna non si vede (o si vede sotto una coltre)", "", hidden.joinToString("\n"))
  }

  /** Il contrasto del sole o della luna, li' dove lo mette la testata, col cielo che ha intorno. */
  private fun disc(): Double {
    val image = compose.activity.pixels()
    val width = image.width.toFloat()
    val body = Celestial.at(now, 44.5, 11.34, zone)!!
    val center = TextOnSky.place(body.x, body.y, header!!.text, width, image.height.toFloat())
    fun light(from: Float, to: Float) = buildList {
      val reach = (to * width).toInt()
      for (dy in -reach..reach) for (dx in -reach..reach) {
        if (kotlin.math.hypot(dx.toFloat(), dy.toFloat()) / width !in from..to) continue
        val (x, y) = (center.x + dx).toInt() to (center.y + dy).toInt()
        if (x in 0 until image.width && y in 0 until image.height) add(Color(image.getPixel(x, y)).luminance())
      }
    }.average()
    return (light(0f, 0.022f) + 0.05) / (light(0.075f, 0.10f) + 0.05)
  }

  /** Simbolo e copertura possono venire da due fonti: sotto «Sereno» un 100% faceva un cielo grigio, senza sole. */
  @Test
  fun `il cielo e' quello che dice la testata, qualunque copertura dica il dato`() {
    val covers = if (shots == null) listOf(10.0, 100.0) else listOf(10.0, 40.0, 60.0, 70.0, 80.0, 90.0, 100.0)
    val open = listOf(WeatherKind.CLEAR, WeatherKind.MOSTLY_CLEAR, WeatherKind.PARTLY_CLOUDY)
    val all = listOf("giorno" to "2026-06-21T13:15", "notte" to "2026-12-23T21:00").flatMap { (name, at) ->
      (if (shots == null) open else open + WeatherKind.CLOUDY).flatMap { kind -> covers.map { Sky("$name ${kind.name.lowercase()} al ${it.toInt()}", at, kind, it) } }
    }
    show(all.first(), 1f)
    val hidden = all.mapNotNull { next ->
      turn(next)
      save(next.name, "simbolo") { compose.activity.pixels() }
      val line = "${next.name}: %.2f".format(java.util.Locale.ROOT, disc())
      println("disco, $line")
      line.takeIf { next.kind in open && disc() < 2.0 }
    }
    assertEquals("Il sole o la luna non si vede", "", hidden.joinToString("\n"))
  }

  /** Nomi lunghi, tre cifre, schermi stretti e testo grande: il sole trova sempre un posto suo, e non resta velato. */
  @Test
  fun `accanto a ogni testata il sole e' intero`() {
    data class Case(val width: Int, val scale: Float, val place: String, val degrees: Double)
    val cases = listOf(320, 360, 411).flatMap { width -> listOf(1f, 1.3f, 2f).flatMap { scale ->
      listOf("Bologna", "Castellammare di Stabia").flatMap { place -> listOf(10.0, -28.0, 104.0).map { Case(width, scale, place, it) } }
    } }
    var case by mutableStateOf(cases.first())
    compose.setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, case.scale)) {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
          key(case) {
            Box(Modifier.requiredSize(case.width.dp, 800.dp).padding(horizontal = 14.dp)) {
              val home = HomeUiState(locationName = case.place, loading = false, maxC = 9.0, minC = 7.0, dataAtMillis = 0L)
              HomeWeatherHero(home, HomeHeaderWeather(case.degrees, WeatherKind.PARTLY_CLOUDY), rememberLazyGridState(), remember { HeaderCollapseState() }.also { header = it })
            }
          }
        }
      }
    }
    val veiled = cases.flatMap { next ->
      case = next
      compose.waitForIdle()
      val size = Size(next.width.toFloat(), 800f) * compose.density.density
      listOf(0.12f to 0.46f, 0.5f to 0.1f, 0.88f to 0.46f).mapNotNull { (x, y) ->
        val sky = SkyPalette.sky(SkyState(DayPhase.DAY, WeatherKind.PARTLY_CLOUDY, 45.0))
        val sun = TextOnSky.clear(CelestialBody(CelestialBody.Kind.SUN, x, y, 1f, true, 40.0), header!!.text, size, sky)
        "$next, sole a $x: ${sun.strength}".takeIf { sun.strength < 1f }
      }
    }
    assertEquals("Il sole resta velato", "", veiled.joinToString("\n"))
  }

  /** Solo immagini: il sole dall'alba al tramonto, e la luna. Che non salti e non si nasconda lo prova `LiveSkyContrastTest`. */
  @Test
  fun `la striscia del sole`() {
    if (shots == null) return
    val hours = listOf("2026-06-21" to listOf("05:40") + (6..20).map { "%02d:00".format(it) } + "20:55", "2026-12-21" to listOf("07:55") + (9..16).map { "%02d:00".format(it) } + "16:30")
      .flatMap { (day, hours) -> hours.map { Sky("$day $it", "${day}T$it", WeatherKind.CLEAR) } }
    show(hours.first(), 1f)
    for (hour in hours) {
      at(hour)
      compose.waitForIdle()
      save(hour.name, "sole") { compose.activity.pixels() }
    }
  }

  private data class Spot(val name: String, val box: Rect, val opacity: Float)

  /** Dove stanno le scritte della testata, e quanto e' pieno il loro bianco. */
  private fun spots(): List<Spot> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
      val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.single()
      val text = layout.layoutInput.text.text
      val name = when {
        text == PLACE -> "nome"
        text.startsWith("Max") -> "massima e minima"
        layout.layoutInput.style.fontSize.value < 16f -> "eta'"
        else -> "condizione"
      }
      (0 until layout.lineCount).map { line -> Spot(name, layout.lineBox(line).translate(node.positionInRoot), layout.layoutInput.style.color.alpha) }
      // La temperatura non e' un testo: le sue cifre sono disegnate, e il numero sta nella descrizione.
    }.plus(compose.onNodeWithContentDescription("$DEGREES°", useUnmergedTree = true).fetchSemanticsNode().let { Spot("gradi", it.boundsInRoot, 1f) })
      .sortedBy { it.box.center.y }

  /**
   * Il contrasto che si ha almeno nel 99% dei punti sotto la scritta. Con la neve nel 90%: i fiocchi sono punti bianchi che
   * passano, una nuvola invece resta.
   */
  private fun worst(image: Bitmap, box: Rect, opacity: Float, capsule: Boolean, flakes: Boolean): Float {
    val ratios = mutableListOf<Float>()
    for (y in box.top.toInt() until box.bottom.toInt() step 2) for (x in box.left.toInt() until box.right.toInt() step 2) {
      if (x !in 0 until image.width || y !in 0 until image.height) continue
      var under = Color(image.getPixel(x, y))
      if (capsule) under = Color.Black.copy(alpha = 0.22f).compositeOver(under)
      val written = Color.White.copy(alpha = opacity).compositeOver(under)
      ratios += (written.luminance() + 0.05f) / (under.luminance() + 0.05f)
    }
    return ratios.sorted()[ratios.size / if (flakes) 10 else 100]
  }
}
