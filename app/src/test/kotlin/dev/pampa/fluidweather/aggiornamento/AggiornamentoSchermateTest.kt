package dev.pampa.fluidweather.aggiornamento

import android.app.Application
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.runComposition
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.MainActivity
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.LocalLocationFacts
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.LocationFacts
import dev.pampa.fluidweather.feature.appwidget.FluidWeatherAppWidget
import dev.pampa.fluidweather.feature.settings.AppearanceDependencies
import dev.pampa.fluidweather.feature.settings.AppearanceScreen
import dev.pampa.fluidweather.feature.settings.DiagnosticsDependencies
import dev.pampa.fluidweather.feature.settings.DiagnosticsScreen
import dev.pampa.fluidweather.feature.settings.EngineAccuracyDependencies
import dev.pampa.fluidweather.feature.settings.EngineAccuracyScreen
import dev.pampa.fluidweather.feature.settings.NotificationsDependencies
import dev.pampa.fluidweather.feature.settings.NotificationsSettingsScreen
import dev.pampa.fluidweather.feature.settings.ProvidersDependencies
import dev.pampa.fluidweather.feature.settings.ProvidersScreen
import dev.pampa.fluidweather.feature.settings.RoutineWindowsScreen
import dev.pampa.fluidweather.feature.settings.UnitsDependencies
import dev.pampa.fluidweather.feature.settings.UnitsScreen
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.RealGlass
import java.time.Duration
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Quello che chi aggiorna vede aprendo l'app: la sua Home, le sue localita', le sue scelte nelle impostazioni, il suo widget. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w400dp-h6000dp-mdpi", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AggiornamentoSchermateTest {
  @get:Rule(order = 0) val vetro = RealGlass()
  /** La regola `v2` tiene gli effetti sul thread principale, come il telefono: con l'altra due scritture insieme perdono il verdetto. */
  @get:Rule(order = 1) val compose = createEmptyComposeRule()

  private val dopo = DopoLAggiornamento("pieno")
  private val graph get() = dopo.graph
  private var scena: ActivityScenario<*>? = null

  @After fun spegni() {
    scena?.close()
    dopo.spegni()
  }

  private fun passa(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeByFrame()
    shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun testi(nodo: SemanticsNode): List<String> = nodo.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
    nodo.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

  private fun tuttiITesti(): List<String> =
    compose.onAllNodes(SemanticsMatcher("tutti") { true }, useUnmergedTree = true).fetchSemanticsNodes().flatMap(::testi).filter { it.isNotBlank() }

  /** I testi di quello che e' scelto (le file di opzioni e i colori). */
  private fun scelti(): List<String> =
    compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)).fetchSemanticsNodes().map { testi(it).joinToString(" ") }

  private fun interruttori(): Map<String, Boolean> =
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes()
      .associate { testi(it).firstOrNull().orEmpty() to (it.config[SemanticsProperties.ToggleableState] == ToggleableState.On) }

  private fun aspetta(cosa: String, visto: () -> Boolean) {
    repeat(500) {
      passa(32)
      if (runCatching(visto).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $cosa. Si legge: ${runCatching { tuttiITesti().distinct() }.getOrNull()}")
  }

  private fun fahrenheit(celsius: Double) = (celsius * 9 / 5 + 32).roundToInt()

  private fun apri(destinazione: AppDestination? = null) {
    compose.mainClock.autoAdvance = false
    val intento = Intent(dopo.app, MainActivity::class.java)
    destinazione?.let { intento.setAction(Intent.ACTION_VIEW).setData(AppDeepLink.uri(it)) }
    scena = ActivityScenario.launch<MainActivity>(intento)
  }

  // --- La Home ---

  @Test fun `la Home e' la sua, nelle sue unita' e nel suo ordine, e propone Consenti sempre`() {
    dopo.aggiorna()
    apri()
    val adesso = fahrenheit(MeteoFinto.gradi(dopo.telefono.ora()))
    aspetta("la temperatura di adesso in gradi Fahrenheit") { tuttiITesti().any { t -> (adesso - 3..adesso + 3).any { t.startsWith("$it°") } } }
    aspetta("la pressione") { tuttiITesti().any { "mmHg" in it } }
    // Il mese di letture vale ancora: il barometro parla subito, non ricomincia ad aspettare le sue ore di storia.
    val attesa = dopo.app.getString(R.string.tile_history_needed, 13)
    aspetta("il verdetto del barometro") { tuttiITesti().none { it == attesa } }
    // Le tessere arrivano una alla volta e si spostano: si guarda a cose ferme.
    passa(4_000)
    val letti = tuttiITesti()
    println("HOME ${letti.distinct()}")
    assertTrue("hPa in una Home in mmHg", letti.none { Regex("\\d hPa").containsMatchIn(it) })
    // «Durante l'uso» com'era: l'app lo dice e propone il resto, una volta sola (D-18).
    assertTrue("D-18", letti.any { it == dopo.app.getString(R.string.location_always_title) })
    assertTrue("niente introduzione", letti.none { it == dopo.app.getString(R.string.onb_begin) })

    val ordine = (0 until dopo.prima.getJSONObject("preferenze").getJSONArray("ordine della Home").length()).map { dopo.prima.getJSONObject("preferenze").getJSONArray("ordine della Home").getString(it) }
    val posti = ordine.mapNotNull { id ->
      val titolo = dopo.app.getString(HomeWidget.entries.first { it.id == id }.titleRes)
      compose.onAllNodes(hasText(titolo.uppercase(Locale.ITALY)), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { id to it.boundsInRoot }
    }
    println("TESSERE $posti")
    assertEquals("le tessere sono in fila come le ha messe", ordine, posti.sortedWith(compareBy({ (it.second.top / 24).roundToInt() }, { it.second.left })).map { it.first })
  }

  @Test fun `le sue localita' si aprono col loro tempo`() {
    dopo.aggiorna()
    apri(AppDestination.Home(2_147_714L))
    aspetta("Sydney") { tuttiITesti().any { "Sydney" in it } }
    val la = fahrenheit(MeteoFinto.gradi(dopo.telefono.ora(), sud = true))
    aspetta("i gradi di Sydney") { tuttiITesti().any { t -> (la - 3..la + 3).any { t.startsWith("$it°") } } }
  }

  // --- Le impostazioni ---

  private var pagina by mutableStateOf("")

  private fun pagine(): Map<String, @Composable () -> Unit> = mapOf(
    "unita" to { UnitsScreen(UnitsDependencies(graph.unitsStore)) {} },
    "aspetto" to { AppearanceScreen(AppearanceDependencies(graph.engineSettingsStore, graph.appearanceSettingsStore)) {} },
    "notifiche" to { NotificationsSettingsScreen(NotificationsDependencies(graph.notificationSettingsStore, graph.notificationLedgerStore, graph.systemNotifier, {}, { "" }), {}) },
    "servizi" to { ProvidersScreen(ProvidersDependencies(graph.providerKeysStore, graph.fusionSettingsStore)) {} },
    "momenti" to { RoutineWindowsScreen(store = graph.routineWindowStore, onBack = {}) },
    "motore" to {
      EngineAccuracyScreen(EngineAccuracyDependencies(graph.samplingSettingsStore, graph.samplingScheduler, graph.calibrationStore, graph.calibrationController,
        graph.pressureRepository, graph.nowcastUseCase, graph.learningStore, graph.learningRepository), onBack = {})
    },
    "diagnostica" to {
      DiagnosticsScreen(DiagnosticsDependencies(graph.barometer, graph.samplingSettingsStore, graph.pressureRepository, graph.manualBurstController, graph.samplingScheduler,
        graph.samplingHealth, graph.activityRecognizer, graph.nowcastUseCase, graph.fusionCoordinator, graph.locationProvider, graph.aiAssistant, graph.crashLog,
        graph.lastFixStore, graph.notificationLedgerStore, graph.savedLocationsRepository), {}, {})
    },
  )

  private fun impostazioni() {
    compose.mainClock.autoAdvance = false
    val pagine = pagine()
    val unita: UnitPreferences = dopo.telefono.fai { graph.unitsStore.current() }
    val impostazioni = dopo.telefono.fai { graph.engineSettingsStore.current() }
    val s = ActivityScenario.launch(ComponentActivity::class.java)
    scena = s
    s.onActivity { attivita ->
      attivita.setContentView(androidx.compose.ui.platform.ComposeView(attivita).apply {
        setContent {
          CompositionLocalProvider(LocalWeatherEngineSettings provides impostazioni, LocalUnits provides unita, LocalLocationFacts provides LocationFacts(savedPlace = true, barometer = true)) {
            FluidTheme(settings = EngineSettings(themeMode = impostazioni.themeMode, reducedMotion = true), systemBars = false) { key(pagina) { pagine[pagina]?.invoke() } }
          }
        }
      })
    }
  }

  private fun vai(a: String, segno: String) {
    pagina = a
    Snapshot.sendApplyNotifications()
    aspetta("$a: $segno") { tuttiITesti().any { segno in it } }
    passa(1_500)
    println("PAGINA $a: scelti ${scelti()}, interruttori ${interruttori()}\n   ${tuttiITesti().distinct()}")
  }

  @Test fun `le impostazioni mostrano le sue scelte, non quelle di serie`() {
    dopo.aggiorna()
    fun testo(id: Int) = dopo.app.getString(id)
    impostazioni()

    vai("unita", testo(R.string.units_title))
    for (nome in listOf(R.string.unit_name_fahrenheit, R.string.unit_name_knots, R.string.unit_name_mmhg, R.string.unit_name_inch, R.string.unit_name_mi)) {
      assertTrue("${testo(nome)} fra $${tuttiITesti().distinct()}", tuttiITesti().any { testo(nome) in it || it.startsWith(testo(nome)) })
    }

    vai("notifiche", testo(R.string.channel_official))
    val canali = interruttori()
    assertEquals("$canali", false, canali.entries.first { testo(R.string.channel_nowcast_alert) in it.key }.value)
    assertEquals("$canali", true, canali.entries.first { testo(R.string.channel_official) in it.key }.value)
    assertEquals("$canali", true, canali.entries.first { testo(R.string.channel_precipitation) in it.key }.value)
    assertEquals("$canali", true, canali.entries.first { testo(R.string.channel_summary) in it.key }.value)
    assertTrue(tuttiITesti().any { "6:45" in it || "06:45" in it })

    vai("servizi", "OpenWeatherMap")
    assertTrue("si usa solo ECMWF", "Solo ECMWF IFS" in tuttiITesti())
    assertEquals("le due chiavi", 2, tuttiITesti().count { it == testo(R.string.prov_key_saved) })

    vai("momenti", "Pedalata")
    for (nome in listOf("Pedalata", "Turno di notte", "Bucato")) assertTrue(nome, tuttiITesti().any { nome in it })
    assertTrue("22:00-06:30", tuttiITesti().any { "22:00" in it && ("6:30" in it) })

    vai("motore", testo(R.string.engine_title))
    assertTrue("${scelti()}", scelti().any { testo(R.string.sampling_massima) in it })
    assertEquals("monitoraggio continuo", true, interruttori().values.single())
    assertTrue("la quota della taratura", tuttiITesti().any { "quota 54 m" in it })
    assertTrue("D-18: la posizione solo ad app aperta si dice", testo(R.string.location_always_off) in tuttiITesti())

    vai("aspetto", testo(R.string.appear_title))
    val interruttori = interruttori()
    assertEquals("$interruttori", listOf(true, false, false, false), listOf(R.string.appear_pure_black, R.string.appear_glass_auto, R.string.appear_glass_power_save, R.string.appear_haptics)
      .map { titolo -> interruttori.entries.first { testo(titolo) in it.key }.value })
    assertTrue("${scelti()}", scelti().any { testo(GlassLevel.REDUCED.labelRes()) in it } && scelti().any { testo(R.string.appear_theme_dark) in it })

    vai("diagnostica", testo(R.string.diag_samples))
    val quante = dopo.prima.getJSONObject("barometro").getInt("quanti")
    assertTrue("$quante letture", tuttiITesti().any { it == "$quante" || it == String.format(Locale.ITALY, "%,d", quante) })
    assertTrue("l'arresto anomalo di prima", tuttiITesti().any { "arresto finto" in it })
  }

  /** «Indaco» si sceglieva nella 2.1.3: chi l'ha scelto lo ritrova acceso. */
  @Test fun `il colore scelto nella 2-1-3 e' ancora fra quelli da scegliere, ed e' lui`() {
    dopo.aggiorna()
    impostazioni()
    vai("aspetto", dopo.app.getString(R.string.appear_title))
    val nome = dopo.telefono.fai { graph.engineSettingsStore.current() }.customAccentName
    val colori = dev.pampa.fluidweather.core.ui.WeatherAccent.palettes
    assertTrue("«$nome» fra ${colori.map { it.name }}", colori.any { it.name == nome })
    assertTrue("acceso: ${scelti()}", scelti().any { colori.first { c -> c.name == nome }.label in it })
  }

  // --- Il widget ---

  @OptIn(ExperimentalGlanceApi::class, ExperimentalGlanceRemoteViewsApi::class)
  @Test fun `il widget gia' messo si ridisegna col suo tempo e le sue unita'`() {
    dopo.aggiorna()
    dopo.giro()
    val viste = dopo.telefono.fai { FluidWeatherAppWidget().runComposition(dopo.app, sizes = listOf(DpSize(250.dp, 200.dp))).first() }
    val radice = viste.apply(dopo.app, FrameLayout(dopo.app))
    fun testi(v: View): List<String> = when (v) {
      is TextView -> listOf(v.text.toString())
      is ViewGroup -> (0 until v.childCount).flatMap { testi(v.getChildAt(it)) }
      else -> emptyList()
    }
    val letti = testi(radice).filter { it.isNotBlank() }
    println("WIDGET $letti")
    val adesso = fahrenheit(MeteoFinto.gradi(dopo.telefono.ora()))
    assertTrue("$adesso° fra $letti", letti.any { t -> (adesso - 3..adesso + 3).any { t.startsWith("$it°") } })
  }
}
