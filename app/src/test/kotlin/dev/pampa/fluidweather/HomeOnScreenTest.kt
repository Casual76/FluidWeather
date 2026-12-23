@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.LiveSkyMotion
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.pixels
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La Home intera, dal grafo dell'app: la barra sopra la neve, e chi si muove quando non la guarda nessuno. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w400dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeOnScreenTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var graph: AppGraph
  private val hour = 3_600_000L
  private val proxy = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort").associateWith { System.getProperty(it) }

  @Before fun start() {
    for (scheme in listOf("http", "https")) {
      System.setProperty("$scheme.proxyHost", "127.0.0.1")
      System.setProperty("$scheme.proxyPort", "9")
    }
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    graph = AppGraph(app)
    val now = System.currentTimeMillis()
    val hours = (-24..48).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(-2.0, emptyList())), WeatherKind.SNOW) }
    // Dove adesso e' mezzogiorno, vicino all'equatore: il cielo piu' chiaro che c'e'.
    val noon = 180.0 - (now % (24 * hour)) * 360.0 / (24 * hour)
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
      graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 5.0, noon, now, emptyList(), FusedForecast(hours, emptyMap()), null))
    }
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  private fun pass(millis: Long) = repeat((millis / 16).toInt()) {
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      pass(32)
      if (runCatching(seen).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun home(reducedMotion: Boolean) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = reducedMotion), systemBars = false) { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    }
    await("le ore") { compose.onAllNodes(hasText("-2°", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size > 5 }
  }

  @Test fun sopraLaNeveITastiDellaBarraStannoTuttiDalLatoScuro() {
    home(reducedMotion = true)
    glass.settle(compose)
    val image = compose.activity.pixels()
    for (id in listOf(R.string.radar_title, R.string.home_menu)) {
      val name = app.getString(id)
      val box = compose.onNode(hasClickAction() and SemanticsMatcher(name) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true })
        .fetchSemanticsNode().boundsInRoot
      val behind = Color(image.getPixel(box.left.toInt() - 6, box.center.y.toInt())).luminance()
      assertTrue("dietro $name c'e' la neve: $behind", behind > 0.35f)
      val light = (box.top.toInt() + 4..box.bottom.toInt() - 4).flatMap { y -> (box.left.toInt() + 4..box.right.toInt() - 4).map { x -> Color(image.getPixel(x, y)).luminance() } }.sorted()
      assertTrue("$name: vetro ${light[light.size / 2]}, simbolo ${light.last()}", light[light.size / 2] < 0.18f && light.last() > 0.6f)
    }
  }

  /** Il battito e' di cielo e icone insieme: se avanza, qualcuno sta ridisegnando. */
  private fun moves(): Boolean {
    pass(800)
    val before = LiveSkyMotion.sharedBeat.atNanos
    pass(800)
    return LiveSkyMotion.sharedBeat.atNanos != before
  }

  @Test @Config(qualifiers = "it-rIT-w400dp-h800dp-mdpi") fun copertaOColVetroSpentoLaHomeStaFerma() {
    home(reducedMotion = false)
    assertTrue("nevica", moves())
    runBlocking { graph.appearanceSettingsStore.setManualLevel(GlassLevel.OFF) }
    assertFalse("col vetro spento, che ferma la scena", moves())
    runBlocking { graph.appearanceSettingsStore.setAutoGlass(true) }
    assertTrue("riparte", moves())
    compose.onNode(hasClickAction() and hasText(app.getString(R.string.place_my_location))).performSemanticsAction(SemanticsActions.OnClick)
    assertFalse("col pannello dei posti davanti", moves())
  }
}
