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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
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
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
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
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.sunPoints
import dev.pampa.fluidweather.testing.textContrasts
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneOffset
import java.util.Locale
import java.util.TimeZone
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

private const val IT = "it-rIT-w360dp-h4000dp-hdpi"
private const val EN = "en-rUS-w360dp-h4000dp-hdpi"

/** Le impostazioni e il primo avvio a 360 dp: come `HomeReadabilityTest`, con le schermate che vogliono l'app intera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = IT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsReadabilityTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph = AppGraph(app)
  private val language = Locale.getDefault()
  private val zone = TimeZone.getDefault()

  @Before fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    // Con un solo provider scelto la pagina ha un tasto in piu', per tornare alla fusione.
    runBlocking { graph.fusionSettingsStore.setOnlyProvider(ProviderRegistry.OPENWEATHERMAP) }
  }
  @After fun stop() {
    graph.applicationScope.cancel()
    Locale.setDefault(language)
    TimeZone.setDefault(zone)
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
  @Test @Config(fontScale = 1.15f) fun `le impostazioni in italiano, testo appena piu' grande`() = settingsRead(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `le impostazioni in italiano, testo grande`() = settingsRead(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `le impostazioni in italiano, testo doppio`() = settingsRead(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `le impostazioni in inglese`() = settingsRead(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 1.3f) fun `le impostazioni in inglese, testo grande`() = settingsRead(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `le impostazioni in inglese, testo doppio`() = settingsRead(Locale.US)

  @Test fun `in Aspetto si accende il livello di vetro scelto, e solo lui`() {
    compose.mainClock.autoAdvance = false
    compose.setContent { Phone(ThemeMode.LIGHT) { screens.getValue("aspetto")() } }
    val chosen = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
    try {
      for (level in GlassLevel.entries) {
        runBlocking { graph.appearanceSettingsStore.replace(AppearanceSettings(autoGlass = false, manualLevel = level)) }
        advance(800)
        val lit = GlassLevel.entries.filter { compose.onAllNodes(hasText(app.getString(it.labelRes())) and chosen).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(level), lit)
      }
    } finally {
      // Le preferenze passano da una prova all'altra.
      runBlocking { graph.appearanceSettingsStore.replace(AppearanceSettings()) }
    }
  }

  /** Tutte le pagine del primo avvio, una dopo l'altra: che cosa ci trova [problems], e il numero di pagina. */
  private fun onboarding(locale: Locale, pages: Int = 12, problems: (page: Int) -> List<String>): List<String> {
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
    val found = mutableListOf<String>()
    var page = 1
    while (!over && page <= pages) {
      advance(1_200)
      found += problems(page).map { "pagina $page: $it" }
      val side = compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isNotEmpty()
      compose.onNodeWithTag(if (side) GlassActionTags.Secondary else GlassActionTags.Primary).performClick()
      advance(200)
      page++
    }
    return found.distinct()
  }

  private fun onboardingReads(locale: Locale) {
    val problems = onboarding(locale) { page ->
      compose.activity.shoot("primo-avvio-" + name("$page", locale))
      compose.unreadableTexts() + compose.badlySpoken()
    }
    assertEquals("Scritte che non si leggono intere", "", problems.joinToString("\n"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi") fun `il primo avvio in italiano`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi", fontScale = 1.15f) fun `il primo avvio in italiano, testo appena piu' grande`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi", fontScale = 1.3f) fun `il primo avvio in italiano, testo grande`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi", fontScale = 2f) fun `il primo avvio in italiano, testo doppio`() = onboardingReads(Locale.ITALY)
  @Test @Config(qualifiers = "en-rUS-w360dp-h800dp-hdpi", fontScale = 2f) fun `il primo avvio in inglese, testo doppio`() = onboardingReads(Locale.US)

  /** Il primo avvio guarda l'orologio vero: si sceglie il fuso dove adesso sono le [hour]. */
  private fun clock(hour: Int) =
    TimeZone.setDefault(TimeZone.getTimeZone("GMT%+d".format(Math.floorMod(hour - LocalTime.now(ZoneOffset.UTC).hour + 11, 24) - 11)))

  /** Con la luce il cielo dietro e' chiaro, e qui si scrive in bianco da cima a fondo: ogni scritta, tasti compresi, ad almeno 4,5:1, coi pixel. */
  private fun onboardingContrasts(hour: Int) {
    clock(hour)
    val poor = onboarding(Locale.ITALY) { page ->
      glass.settle(compose, fresh = page == 1)
      compose.activity.shoot("primo-avvio-alle-$hour-$page")
      if (page == 1 && hour == 12) assertTrue("di giorno l'icona ha il sole", compose.activity.pixels().sunPoints() > 100)
      compose.textContrasts().filter { (_, ratio) -> ratio < 4.5f }.map { (text, ratio) -> "«$text» %.2f".format(Locale.ROOT, ratio) }
    }
    assertEquals("", poor.joinToString("\n"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi") fun `il primo avvio si legge anche di giorno`() = onboardingContrasts(12)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi") fun `il primo avvio si legge all'alba`() = onboardingContrasts(6)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi") fun `il primo avvio si legge al tramonto`() = onboardingContrasts(19)

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `di notte l'icona del primo avvio ha la luna, come il cielo che ha dietro`() {
    clock(hour = 23)
    onboarding(Locale.ITALY, pages = 1) {
      compose.activity.shoot("primo-avvio-di-notte")
      assertEquals(0, compose.activity.pixels().sunPoints())
      emptyList()
    }
  }
}
