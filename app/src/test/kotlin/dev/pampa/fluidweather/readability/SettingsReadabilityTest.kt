package dev.pampa.fluidweather.readability

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.core.ui.LocalLocationFacts
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.LocationFacts
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.feature.settings.AppearanceDependencies
import dev.pampa.fluidweather.feature.settings.AppearanceScreen
import dev.pampa.fluidweather.feature.settings.NotificationsDependencies
import dev.pampa.fluidweather.feature.settings.NotificationsSettingsScreen
import dev.pampa.fluidweather.feature.settings.OnboardingDependencies
import dev.pampa.fluidweather.feature.settings.OnboardingScreen
import dev.pampa.fluidweather.feature.settings.ProvidersDependencies
import dev.pampa.fluidweather.feature.settings.ProvidersScreen
import dev.pampa.fluidweather.feature.settings.UnitsDependencies
import dev.pampa.fluidweather.feature.settings.UnitsScreen
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val IT = "it-rIT-w360dp-h4000dp-xhdpi"
private const val EN = "en-rUS-w360dp-h4000dp-xhdpi"

/** Le impostazioni e il primo avvio a 360 dp: come `HomeReadabilityTest`, con le schermate che vogliono l'app intera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = IT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph = AppGraph(app)
  private val language = Locale.getDefault()

  @Before fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    // Con un solo provider scelto la pagina ha un tasto in piu', per tornare alla fusione.
    runBlocking { graph.fusionSettingsStore.setOnlyProvider(ProviderRegistry.OPENWEATHERMAP) }
  }
  @After fun stop() {
    graph.applicationScope.cancel()
    Locale.setDefault(language)
  }

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  @Composable
  private fun Phone(theme: ThemeMode, content: @Composable () -> Unit) {
    val settings = EngineSettings(themeMode = theme, reducedMotion = true)
    CompositionLocalProvider(
      LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
      LocalWeatherEngineSettings provides settings,
      LocalLocationFacts provides LocationFacts(savedPlace = true, barometer = true),
    ) { FluidTheme(settings = settings, systemBars = false, content = content) }
  }

  private val screens: Map<String, @Composable () -> Unit> = mapOf(
    "provider" to { ProvidersScreen(ProvidersDependencies(graph.providerKeysStore, graph.fusionSettingsStore)) {} },
    "notifiche" to {
      NotificationsSettingsScreen(
        NotificationsDependencies(graph.notificationSettingsStore, graph.notificationLedgerStore, graph.systemNotifier, {}, { "" }), {},
      )
    },
    "aspetto" to { AppearanceScreen(AppearanceDependencies(graph.engineSettingsStore, graph.appearanceSettingsStore)) {} },
    "unita" to { UnitsScreen(UnitsDependencies(graph.unitsStore)) {} },
  )

  private fun name(scene: String, locale: Locale) =
    "$scene-${locale.language}-${(compose.activity.resources.configuration.fontScale * 100).toInt()}"

  private fun settingsRead(locale: Locale) {
    Locale.setDefault(locale)
    compose.mainClock.autoAdvance = false
    var shown by mutableStateOf(screens.keys.first())
    compose.setContent { Phone(ThemeMode.LIGHT) { key(shown) { screens.getValue(shown)() } } }
    val problems = screens.keys.flatMap { scene ->
      shown = scene
      Snapshot.sendApplyNotifications()
      advance(800)
      compose.activity.shoot("impostazioni-" + name(scene, locale))
      (compose.unreadableTexts() + compose.badlySpoken()).map { "$scene: $it" }
    }
    assertEquals("Scritte che non si leggono intere", "", problems.joinToString("\n"))
  }

  @Test fun `le impostazioni in italiano`() = settingsRead(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `le impostazioni in italiano, testo grande`() = settingsRead(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `le impostazioni in italiano, testo doppio`() = settingsRead(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `le impostazioni in inglese`() = settingsRead(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `le impostazioni in inglese, testo doppio`() = settingsRead(Locale.US)

  private fun onboardingReads(locale: Locale) {
    Locale.setDefault(locale)
    shadowOf(app).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION)
    compose.mainClock.autoAdvance = false
    var over = false
    compose.setContent {
      Phone(ThemeMode.DARK) {
        OnboardingScreen(
          OnboardingDependencies(
            appearanceStore = graph.appearanceSettingsStore, samplingSettings = graph.samplingSettingsStore, scheduler = graph.samplingScheduler,
            activityRecognizer = graph.activityRecognizer, onboardingStore = graph.onboardingStore,
            calibrationController = graph.calibrationController, assistant = graph.aiAssistant, barometerAvailable = true,
          ),
          onFinished = { over = true }, review = true,
        )
      }
    }
    val problems = mutableListOf<String>()
    var page = 1
    while (!over && page < 12) {
      advance(1_200)
      compose.activity.shoot("primo-avvio-" + name("$page", locale))
      problems += (compose.unreadableTexts() + compose.badlySpoken()).map { "pagina $page: $it" }
      val side = compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isNotEmpty()
      compose.onNodeWithTag(if (side) GlassActionTags.Secondary else GlassActionTags.Primary).performClick()
      advance(200)
      page++
    }
    assertEquals("Scritte che non si leggono intere", "", problems.distinct().joinToString("\n"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-xhdpi") fun `il primo avvio in italiano`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-xhdpi", fontScale = 2f) fun `il primo avvio in italiano, testo doppio`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "en-rUS-w360dp-h800dp-xhdpi", fontScale = 2f) fun `il primo avvio in inglese, testo doppio`() = onboardingReads(Locale.US)
}
