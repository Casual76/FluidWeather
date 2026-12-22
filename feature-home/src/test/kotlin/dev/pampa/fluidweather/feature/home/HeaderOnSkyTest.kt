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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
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

  private fun save(name: String, image: () -> Bitmap) {
    if (shots == null) return
    File(shots, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image().compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  @Test
  fun `la testata si legge sopra ogni cielo`() {
    var sky by mutableStateOf(skies.first())
    var paper by mutableStateOf<Color?>(null)
    var ink by mutableStateOf(true)
    var now = 0L
    fun at(next: Sky) {
      now = LocalDateTime.parse(next.at).atZone(zone).toInstant().toEpochMilli()
      SystemClock.setCurrentTimeMillis(now)
    }
    at(sky)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        Box(Modifier.fillMaxSize()) {
          key(sky) {
            val state = remember { sky.state(now) }
            val collapse = remember { HeaderCollapseState() }
            WeatherScene(state, SceneQuality.FULL, Modifier.fillMaxSize(), liveSky = true, zone = zone, text = collapse.text)
            paper?.let { Box(Modifier.fillMaxSize().background(it)) }
            Box(Modifier.alpha(if (ink) 1f else 0f).padding(horizontal = 14.dp)) {
              val home = remember {
                HomeUiState(locationName = PLACE, loading = false, maxC = 9.0, minC = 7.0, dataAtMillis = now - 3 * 3_600_000L,
                  phase = state.phase)
              }
              HomeWeatherHero(home, HomeHeaderWeather(DEGREES.toDouble(), sky.kind), rememberLazyGridState(), collapse)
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
    val report = StringBuilder("cielo | " + "nome | gradi | condizione | massima e minima | eta'\n")
    val poor = mutableListOf<String>()
    for (next in skies) {
      at(next)
      sky = next
      compose.waitForIdle()
      save(next.name) { compose.activity.pixels() }
      ink = false
      compose.waitForIdle()
      val under = compose.activity.pixels()
      save("${next.name} senza") { under }
      val flakes = next.kind == WeatherKind.SNOW || next.kind == WeatherKind.HEAVY_SNOW
      val ratios = spots().map { (name, box, opacity) -> name to worst(under, box, opacity, capsule = name == "eta'", flakes) }
      assertEquals("$next", listOf("nome", "gradi", "condizione", "massima e minima", "eta'"), ratios.map { it.first })
      ink = true
      report.append(next.name).append(ratios.joinToString("") { " | %.2f".format(java.util.Locale.ROOT, it.second) }).append('\n')
      ratios.forEach { (name, ratio) -> if (ratio < (if (name == "gradi") 3f else 4.5f)) poor += "${next.name}: $name %.2f".format(java.util.Locale.ROOT, ratio) }
    }
    for ((name, color) in listOf("bianco" to Color.White, "nero" to Color.Black)) {
      paper = color
      compose.waitForIdle()
      save("testata su $name") { compose.activity.pixels() }
    }
    println(report)
    shots?.resolve("contrasti.txt")?.writeText(report.toString())
    assertEquals("Testata poco leggibile", "", poor.joinToString("\n"))
  }

  private data class Spot(val name: String, val box: Rect, val opacity: Float)

  /** Dove stanno le scritte della testata, e quanto e' pieno il loro bianco. */
  private fun spots(): List<Spot> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().map { node ->
      val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.single()
      val text = layout.layoutInput.text.text
      val name = when {
        text == PLACE -> "nome"
        text.startsWith("Max") -> "massima e minima"
        layout.layoutInput.style.fontSize.value < 16f -> "eta'"
        else -> "condizione"
      }
      Spot(name, layout.lineBox(0).translate(node.positionInRoot), layout.layoutInput.style.color.alpha)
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
