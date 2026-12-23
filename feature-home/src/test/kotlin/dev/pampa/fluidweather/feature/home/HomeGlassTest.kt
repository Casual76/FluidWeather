package dev.pampa.fluidweather.feature.home

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.textContrasts
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Quello che sta sul vetro sotto la testata, col vetro che legge davvero il cielo: ogni scritta ad almeno 4,5:1, coi pixel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-hdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeGlassTest {
  private val zone = ZoneId.of("Europe/Rome")

  @get:Rule(order = 0) val rome = object : ExternalResource() {
    private val before = TimeZone.getDefault()
    override fun before() = TimeZone.setDefault(TimeZone.getTimeZone(zone))
    override fun after() = TimeZone.setDefault(before)
  }
  @get:Rule(order = 1) val glass = RealGlass()
  @get:Rule(order = 2) val compose = createAndroidComposeRule<ComponentActivity>()

  /** [under]: che cosa c'e' sotto la testata. */
  private class Scene(val name: String, val at: String, val kind: WeatherKind, val scale: Float, val under: @Composable () -> Unit)

  private var shown by mutableStateOf<Scene?>(null)

  private fun millis(scene: Scene) = LocalDateTime.parse(scene.at).atZone(zone).toInstant().toEpochMilli()

  private fun show() = compose.setContent {
    shown?.let { scene ->
      FluidTheme(
        settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true, accentMode = AccentMode.BRAND, dynamicColorEnabled = false),
        brand = WeatherAccent.presetFor(scene.kind, DayPhase.DAY), systemBars = false,
      ) {
        key(scene) {
          CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scene.scale)) {
            val collapse = remember { HeaderCollapseState() }
            val sky = rememberGlassBackdrop()
            Box(Modifier.fillMaxSize()) {
              WeatherScene(SkyState(DayPhase.DAY, scene.kind, null, 44.5, 11.34), SceneQuality.FULL, Modifier.fillMaxSize().glassBackdropSource(sky),
                running = false, liveSky = true, zone = zone, text = collapse.text)
              CompositionLocalProvider(
                LocalContentColor provides MaterialTheme.colorScheme.onSurface, LocalFluidCanvasBackdrop provides sky, LocalGlassBackdrop provides sky,
              ) {
                Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                  val home = HomeUiState(locationName = "Bologna", loading = false, maxC = 9.0, minC = 7.0, dataAtMillis = millis(scene))
                  HomeWeatherHero(home, HomeHeaderWeather(10.0, scene.kind), rememberLazyGridState(), collapse)
                  scene.under()
                }
              }
            }
          }
        }
      }
    }
  }

  private val orange: @Composable () -> Unit = {
    OfficialAlertBanner(listOf(HomeScenes.alert("Orange", "Thunderstorm", -1.0, 4.0), HomeScenes.alert("Yellow", "Wind", 1.0, 9.0)), HomeScenes.zone) {}
  }
  private val yellow: @Composable () -> Unit = { OfficialAlertBanner(listOf(HomeScenes.alert("Yellow", "Wind", 19.0, 27.0)), HomeScenes.zone) {} }
  private val red: @Composable () -> Unit = { OfficialAlertBanner(listOf(HomeScenes.alert("Red", "high-temperature", 60.0, 90.0)), HomeScenes.zone) {} }
  private val card: @Composable () -> Unit = { AlwaysLocationCard({}, {}) }

  private val summer = "2026-06-21T13:00"
  private val winter = "2026-12-22T12:15"

  @Test
  fun `barra delle allerte e scheda della posizione si leggono su ogni cielo`() = legible(
    Scene("estate", summer, WeatherKind.CLEAR, 1f) { orange(); card(); yellow(); red() },
    Scene("estate, allerte", summer, WeatherKind.CLEAR, 2f) { yellow(); orange() },
    Scene("estate, scheda", summer, WeatherKind.CLEAR, 2f) { card() },
    Scene("inverno", winter, WeatherKind.CLOUDY, 1f) { orange(); card(); yellow(); red() },
    Scene("inverno", winter, WeatherKind.SNOW, 1f) { orange(); card(); yellow(); red() },
    Scene("inverno, allerte", winter, WeatherKind.SNOW, 2f) { yellow(); orange() },
    Scene("inverno, scheda", winter, WeatherKind.SNOW, 2f) { card() },
  )

  /** Col sereno e senza allerte. Gli altri cieli, piu' chiari, si aggiungono quando le etichette ci si leggono. */
  @Test
  fun `le etichette sotto la testata si leggono`() {
    val labels = @Composable { HomeDecisionChipRow(listOf(DecisionChipSpec.UmbrellaFrom(HomeScenes.now), DecisionChipSpec.PoorAir(118)), {}, zone) }
    legible(Scene("etichette", summer, WeatherKind.CLEAR, 1f, labels), Scene("etichette", summer, WeatherKind.CLEAR, 2f, labels))
  }

  private fun legible(vararg scenes: Scene) {
    show()
    val poor = mutableListOf<String>()
    for (scene in scenes) {
      SystemClock.setCurrentTimeMillis(millis(scene))
      shown = scene
      glass.settle(compose)
      val name = "${scene.name} ${scene.kind.name.lowercase()} ${(scene.scale * 100).toInt()}"
      compose.activity.shoot("vetro/$name")
      val seen = compose.textContrasts()
      println("$name: " + seen.joinToString(" | ") { (text, ratio) -> "%s %.2f".format(Locale.ROOT, text.take(24), ratio) })
      seen.filter { it.second < 4.5f }.forEach { (text, ratio) -> poor += "$name: «$text» %.2f".format(Locale.ROOT, ratio) }
    }
    assertEquals("", poor.joinToString("\n"))
  }
}
