package dev.pampa.fluidweather.account

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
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
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * D-34: spento l'interruttore, l'app vera (`AppGraph(app)`, `FluidWeatherNavHost`) non parla d'orologio in Dati e privacy e in
 * Informazioni; acceso, la nota e la licenza ci sono.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w360dp-h9000dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchOffScreensTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val on = System.getProperty("fluidweather.orologio").toBoolean()
  private val language = Locale.getDefault()
  private lateinit var graph: AppGraph

  @Before fun start() {
    Locale.setDefault(Locale.ITALY)
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    graph = AppGraph(app)
    runBlocking { graph.onboardingStore.setDone(true) }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        FluidWeatherNavHost(graph, startAtOnboarding = false, request = AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L))
      }
    }
    await("le impostazioni") { shown(string(R.string.routines_title)) }
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    FakePampaStore.remove()
    Locale.setDefault(language)
  }

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      advance(32)
      if (runCatching(seen).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what. Si legge: ${heard()}")
  }

  private fun heard(): List<String> = compose.onAllNodes(SemanticsMatcher("ogni nodo") { true }, useUnmergedTree = true)
    .fetchSemanticsNodes(atLeastOneRootRequired = false).flatMap { node ->
      buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.let(::addAll)
        node.config.getOrNull(SemanticsProperties.StateDescription)?.let(::add)
      }
    }

  private fun shown(text: String) = heard().any { it.contains(text, ignoreCase = true) }
  private fun string(id: Int) = compose.activity.getString(id)
  private fun open(title: Int) {
    compose.onAllNodes(hasClickAction() and hasText(string(title)))[0].performSemanticsAction(SemanticsActions.OnClick)
    advance(800)
  }

  private val ofTheWatch = Regex("""\borologi|\bwatch\b|wear os|play-services|google play services|\bpolso\b""", RegexOption.IGNORE_CASE)
  private fun aboutTheWatch() = heard().filter(ofTheWatch::containsMatchIn).distinct()

  @Test fun `dati e privacy ne parla solo da acceso`() {
    open(R.string.data_title)
    await("i dati") { shown(string(R.string.data_delete_all)) }
    assertEquals(if (on) listOf(string(R.string.data_watch_note)) else emptyList<String>(), aboutTheWatch())
  }

  @Test fun `le licenze ne parlano solo da acceso`() {
    open(R.string.settings_about)
    await("i crediti") { shown("datastore-preferences-external-protobuf") }
    if (on) assertTrue(shown("play-services-wearable")) else assertEquals(emptyList<String>(), aboutTheWatch())
  }
}
