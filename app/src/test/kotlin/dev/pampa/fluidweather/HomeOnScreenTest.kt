@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTags
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.glass.backdrop.backdrops.LayerBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.LiveSkyMotion
import dev.pampa.fluidweather.core.ui.LocalScreenBackdropSink
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** La Home intera, dal grafo dell'app: la barra sopra il cielo piu' chiaro, e chi si muove quando non la guarda nessuno. */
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
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
    }
  }

  @After fun stop() {
    // Le preferenze passano da una prova all'altra.
    runBlocking { graph.appearanceSettingsStore.replace(AppearanceSettings()) }
    graph.applicationScope.cancel()
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  private val notices = FluidNotificationHostState()
  private var published by mutableStateOf<GlassBackdropState?>(null)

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

  private fun home(kind: WeatherKind, reducedMotion: Boolean, request: AppRequest? = null) {
    val now = System.currentTimeMillis()
    val hours = (-24..48).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(-2.0, emptyList())), kind) }
    // Dove adesso e' mezzogiorno, vicino all'equatore.
    val noon = 180.0 - (now % (24 * hour)) * 360.0 / (24 * hour)
    runBlocking { graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 5.0, noon, now, emptyList(), FusedForecast(hours, emptyMap()), null)) }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = reducedMotion), systemBars = false) {
        // Come in MainActivity: gli avvisi stanno sopra la navigazione, col fondale che la schermata ha pubblicato.
        CompositionLocalProvider(LocalScreenBackdropSink provides { _, backdrop -> published = backdrop }) {
          Box(Modifier.fillMaxSize()) {
            FluidWeatherNavHost(graph, startAtOnboarding = false, request = request)
            FluidNotificationHost(notices, Modifier.align(Alignment.TopCenter), published)
          }
        }
      }
    }
    await("le ore") { compose.onAllNodes(hasText("-2°", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size > 5 }
  }

  /** In fondo allo schermo, sotto l'ultima tessera, il cielo sereno e' quasi bianco: senza velo i tasti diventano chiari. */
  @Test fun sopraIlCieloPiuChiaroITastiDellaBarraStannoTuttiDalLatoScuro() {
    home(WeatherKind.CLEAR, reducedMotion = true)
    glass.settle(compose)
    val image = compose.activity.pixels()
    for (id in listOf(R.string.radar_title, R.string.home_menu)) {
      val name = app.getString(id)
      val box = compose.onNode(hasClickAction() and SemanticsMatcher(name) { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(name) == true })
        .fetchSemanticsNode().boundsInRoot
      val behind = Color(image.getPixel(box.left.toInt() - 6, box.center.y.toInt())).luminance()
      assertTrue("dietro $name il cielo e' chiaro: $behind", behind > 0.5f)
      val light = (box.top.toInt() + 4..box.bottom.toInt() - 4).flatMap { y -> (box.left.toInt() + 4..box.right.toInt() - 4).map { x -> Color(image.getPixel(x, y)).luminance() } }.sorted()
      assertTrue("$name: vetro ${light[light.size / 2]}, simbolo ${light.last()}", light[light.size / 2] < 0.18f && light.last() > 0.5f)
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
    home(WeatherKind.SNOW, reducedMotion = false)
    assertTrue("nevica", moves())
    runBlocking { graph.appearanceSettingsStore.setManualLevel(GlassLevel.OFF) }
    assertFalse("col vetro spento, che ferma la scena", moves())
    runBlocking { graph.appearanceSettingsStore.setAutoGlass(true) }
    assertTrue("riparte", moves())
    compose.onNode(hasClickAction() and hasText(app.getString(R.string.place_my_location))).performSemanticsAction(SemanticsActions.OnClick)
    assertFalse("col pannello dei posti davanti", moves())
  }

  /** A due pannelli la pagina di destra resta, sfocata, dietro il pannello dei posti: al suo posto compariva il cielo vuoto. */
  @Test @Config(qualifiers = "it-rIT-w1280dp-h800dp-land-mdpi") fun aDuePannelliLaPaginaDiDestraRestaDietroIPosti() {
    home(WeatherKind.CLEAR, reducedMotion = true)
    fun right(): Double {
      pass(1_500)
      glass.settle(compose)
      val image = compose.activity.pixels()
      return (600..1200 step 20).flatMap { x -> (150..450 step 20).map { y -> Color(image.getPixel(x, y)).luminance() } }.average()
    }
    val page = right()
    compose.onNode(hasClickAction() and hasText(app.getString(R.string.place_my_location))).performSemanticsAction(SemanticsActions.OnClick)
    val behind = right()
    assertTrue("la pagina $page, dietro i posti $behind", behind < page + 0.1)
  }

  /** Quanta luce c'e' in media fra [left] e [right] e fra [top] e [bottom], in dp. */
  private fun light(left: Int, top: Int, right: Int, bottom: Int): Double {
    val image = compose.activity.pixels()
    return (left until right step 4).flatMap { x -> (top until bottom step 4).map { y -> Color(image.getPixel(x, y)).luminance() } }.average()
  }

  /** Chi sta leggendo i pezzi del fondale pubblicato: il cielo, la griglia e, a due pannelli, la pagina di destra. */
  private fun readers() = published!!.backdrop.layerSources.map { (it as LayerBackdrop).readerCount }

  /**
   * L'avviso passa sopra i due pannelli: a sinistra ha dietro il cielo chiaro, a destra la pagina scura. Dentro il vetro si vedeva
   * il cielo anche a destra.
   */
  @Test @Config(qualifiers = "it-rIT-w1280dp-h800dp-land-mdpi") fun aDuePannelliLAvvisoELaRigaDiAriaHannoDietroLaPagina() {
    home(WeatherKind.CLEAR, reducedMotion = true)
    pass(1_500)
    glass.settle(compose)
    assertEquals("$published", 3, readers().size)
    assertEquals("ferma, nessuno rilegge la pagina di destra", 0, readers().last())
    val scope = CoroutineScope(Dispatchers.Main)
    scope.launch { notices.show(FluidNotification(id = "prova", title = "Oggi a Bologna", message = "Sereno", durationMillis = 60_000L)) }
    pass(1_500)
    glass.settle(compose)
    compose.activity.shoot("avviso/due-pannelli")
    assertTrue("l'avviso la legge", readers().last() > 0)
    val title = compose.onNode(hasText("Oggi a Bologna", substring = true)).fetchSemanticsNode().boundsInRoot
    // In fondo alla scheda, sotto le scritte: e' larga 560 dp in mezzo alla finestra, e il pannello di destra comincia a 512.
    fun card(left: Int, right: Int) = light(left, title.bottom.toInt() + 24, right, title.bottom.toInt() + 30)
    val (sky, page) = card(title.left.toInt(), 500) to card(560, 840)
    println("avviso: sul cielo $sky, sulla pagina $page")
    assertTrue("sul cielo $sky, sulla pagina $page", page < sky / 2)

    notices.dismissCurrent()
    pass(1_500)
    compose.onNode(hasTestTag(FluidAskAriaTags.Home)).performSemanticsAction(SemanticsActions.OnClick)
    pass(1_500)
    glass.settle(compose)
    compose.activity.shoot("avviso/aria")
    val line = compose.onNode(hasTestTag(FluidAskAriaTags.Unavailable)).fetchSemanticsNode().boundsInRoot
    val behind = light(530, line.top.toInt() + 4, line.right.toInt() - 30, line.top.toInt() + 8)
    println("aria: sulla pagina $behind")
    assertTrue("Aria sulla pagina: $behind", behind < 0.2)
    scope.cancel()
  }

  /** Quanto il cielo accanto alle scritte della testata e' piu' scuro di quello sul bordo del riquadro: 1, uguale. */
  private fun column(name: String): Double {
    pass(1_500)
    glass.settle(compose)
    compose.activity.shoot("colonna/$name")
    val edge = listOf(light(4, 40, 60, 205), light(450, 40, 506, 205)).average()
    val beside = listOf(light(130, 40, 170, 205), light(345, 40, 385, 205)).average()
    return ((edge + 0.05) / (beside + 0.05)).also { println("colonna, $name: bordo $edge, accanto alle scritte $beside, $it") }
  }

  /** A due pannelli il cielo si fa scuro dietro le scritte della testata, che sono strette: ne usciva una fascia verticale. */
  @Test @Config(qualifiers = "it-rIT-w1280dp-h762dp-land-mdpi") fun sulTabletDietroLaTestataNonCeUnaColonnaScura() {
    home(WeatherKind.CLOUDY, reducedMotion = true)
    val seen = column("coperto")
    assertTrue("$seen", seen < 1.15)
  }

  /** Il foglio si apre sopra la Home, e le sue icone hanno l'orologio della Home. */
  @Test @Config(qualifiers = "it-rIT-w400dp-h800dp-mdpi") fun ancheLeIconeDiSegnalaSiFermanoColVetroSpento() {
    runBlocking { graph.appearanceSettingsStore.setManualLevel(GlassLevel.OFF) }
    home(WeatherKind.SNOW, reducedMotion = false, AppRequest(AppDestination.Screen(AppScreen.REPORT), 1L))
    await("Segnala") { compose.onAllNodes(hasText(app.getString(R.string.report_title)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    assertFalse("col vetro spento", moves())
    runBlocking { graph.appearanceSettingsStore.setAutoGlass(true) }
    assertTrue("riparte", moves())
  }
}
