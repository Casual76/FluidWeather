package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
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
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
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

  /** [cover]: quella misurata, che accende l'atmosfera ottica; null, il disegno del solo simbolo. */
  private data class Sky(val name: String, val at: String, val kind: WeatherKind, val cover: Double? = null, val rain: Double = 0.0)

  private val hours = listOf(
    "alba" to "2026-03-21T06:25", "tramonto" to "2026-03-21T18:20", "mezzogiorno d'estate" to "2026-06-21T13:15", "ora d'oro" to "2026-06-21T20:05",
    "pomeriggio" to "2026-06-24T17:00", "mattino" to "2026-12-22T09:30", "mezzogiorno d'inverno" to "2026-12-22T12:15", "notte" to "2026-12-24T23:00",
  )

  private val skies = (
    hours.flatMap { (name, at) ->
      listOf(WeatherKind.CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.FOG, WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.RAIN, WeatherKind.THUNDERSTORM)
        .map { Sky("$name ${it.name.lowercase()}", at, it) } +
        listOf(5.0, 50.0, 100.0).map { Sky("$name coperto al ${it.toInt()}", at, if (it > 60) WeatherKind.CLOUDY else if (it > 20) WeatherKind.PARTLY_CLOUDY else WeatherKind.CLEAR, it) }
    } + (18..22).map { Sky("nuvole del $it", "2026-06-${it}T15:30", WeatherKind.PARTLY_CLOUDY, 60.0) }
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
  private var now = 0L

  private fun at(next: Sky) {
    now = LocalDateTime.parse(next.at).atZone(zone).toInstant().toEpochMilli()
    SystemClock.setCurrentTimeMillis(now)
    sky = next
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
              val collapse = remember { HeaderCollapseState() }
              WeatherScene(state, SceneQuality.FULL, Modifier.fillMaxSize(), liveSky = true, zone = zone, text = collapse.text)
              Box(Modifier.alpha(if (ink) 1f else 0f).padding(horizontal = 14.dp)) {
                val home = remember {
                  HomeUiState(locationName = PLACE, loading = false, maxC = 9.0, minC = 7.0, dataAtMillis = now - 3 * 3_600_000L,
                    night = !Celestial.sunUp(now, 44.5, 11.34, zone))
                }
                HomeWeatherHero(home, HomeHeaderWeather(DEGREES.toDouble(), sky.kind), rememberLazyGridState(), collapse)
              }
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
    for (next in skies) {
      at(next)
      compose.waitForIdle()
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

  /** I titoli sopra le schede scorrono su tutto il cielo: devono reggere da soli il punto piu' chiaro, il bianco. */
  @Test
  fun `il titolo sopra le schede si legge anche sul bianco`() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true), systemBars = false) {
        Box(Modifier.fillMaxSize().background(Color.White)) { SkyHeading("I tuoi momenti") }
      }
    }
    val text = compose.onNodeWithText("I tuoi momenti", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val capsule = Color(compose.activity.pixels().getPixel((text.left - compose.density.density * 4).toInt(), text.center.y.toInt()))
    assertTrue("$capsule", 1.05f / (capsule.luminance() + 0.05f) >= 4.5f)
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
