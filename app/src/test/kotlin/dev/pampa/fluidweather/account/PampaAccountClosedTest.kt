package dev.pampa.fluidweather.account

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.FileProvider
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidFirstUseKeys
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.storage.EngineAppearanceLayer
import dev.antigravity.fluidengine.storage.EngineSharedAppearance
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.core.ui.LocalLocationFacts
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.LocationFacts
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.settings.AppearanceDependencies
import dev.pampa.fluidweather.feature.settings.AppearanceScreen
import dev.pampa.fluidweather.feature.settings.BackupActionResult
import dev.pampa.fluidweather.feature.settings.BackupUiController
import dev.pampa.fluidweather.feature.settings.BackupUiStatus
import dev.pampa.fluidweather.feature.settings.DataPrivacyDependencies
import dev.pampa.fluidweather.feature.settings.DataPrivacyScreen
import dev.pampa.fluidweather.feature.settings.OnboardingDependencies
import dev.pampa.fluidweather.feature.settings.OnboardingScreen
import dev.pampa.fluidweather.feature.settings.SettingsScreen
import dev.pampa.fluidweather.feature.settings.SyncUiController
import dev.pampa.fluidweather.feature.settings.SyncUiMode
import dev.pampa.fluidweather.feature.settings.SyncUiState
import dev.pampa.fluidweather.feedback.WeatherReportSection
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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

private const val IT = "it-rIT-w360dp-h4000dp-hdpi"
private const val EN = "en-rUS-w360dp-h4000dp-hdpi"

/** L'ultima voce del foglio di invio quando il file e' pronto. */
private const val OTHER_APPS = "Altre app"

// A testo doppio le pagine si allungano: piu' alto, perche' anche l'ultima riga si componga, da aperto come da chiuso.
private const val IT_TALL = "it-rIT-w360dp-h12000dp-hdpi"
private const val EN_TALL = "en-rUS-w360dp-h12000dp-hdpi"

/**
 * L'Account Pampa chiuso al pubblico: chi non e' dentro non vede e non sente niente che ne parli; chi e' dentro, o quando e'
 * aperto, vede tutto come prima. Le schermate sono quelle vere, con uno Store finto presente.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = IT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PampaAccountClosedTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val open = MutableStateFlow(true)
  private lateinit var graph: AppGraph
  private val language = Locale.getDefault()
  private val proxy = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort").associateWith { System.getProperty(it) }

  /** L'aspetto comune di uno Store presente: decide tema, accento e vetro. */
  private val storeAppearance = object : EngineSharedAppearance {
    private val layer = MutableStateFlow<EngineAppearanceLayer?>(
      EngineAppearanceLayer(themeMode = ThemeMode.DARK, accent = EngineAppearanceLayer.ACCENT_APP, glassPreference = 0.5f),
    )
    override fun layer(context: Context) = layer
    override suspend fun setException(context: Context, followShared: Boolean, exception: EngineAppearanceLayer?) {}
  }

  @Before fun start() {
    for (scheme in listOf("http", "https")) {
      System.setProperty("$scheme.proxyHost", "127.0.0.1")
      System.setProperty("$scheme.proxyPort", "9")
    }
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    EngineSharedAppearance.install(storeAppearance)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    forgetFileProviderRoots()
    graph = AppGraph(app, null, pampaAccountOpenForTest = open)
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
    }
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    FakePampaStore.remove()
    EngineSharedAppearance.reset()
    Locale.setDefault(language)
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  /** FileProvider tiene in una mappa statica le cartelle della prima prova: nelle successive il file da inviare «non si legge». */
  private fun forgetFileProviderRoots() {
    (FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.get(null) as MutableMap<*, *>).clear()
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

  private val everyNode = SemanticsMatcher("ogni nodo") { true }

  /** Tutto quello che si legge e che TalkBack dice, in ogni finestra: testi, descrizioni, stati, titoli dei fogli, azioni. */
  private fun heard(): List<String> = compose.onAllNodes(everyNode, useUnmergedTree = true)
    .fetchSemanticsNodes(atLeastOneRootRequired = false).flatMap { node ->
      val config = node.config
      buildList {
        config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        config.getOrNull(SemanticsProperties.ContentDescription)?.let(::addAll)
        config.getOrNull(SemanticsProperties.EditableText)?.let { add(it.text) }
        config.getOrNull(SemanticsProperties.StateDescription)?.let(::add)
        config.getOrNull(SemanticsProperties.PaneTitle)?.let(::add)
        config.getOrNull(SemanticsActions.OnClick)?.label?.let(::add)
        config.getOrNull(SemanticsActions.OnLongClick)?.label?.let(::add)
        config.getOrNull(SemanticsActions.CustomActions)?.forEach { add(it.label) }
      }
    }

  private fun shown(text: String) = heard().any { it.contains(text, ignoreCase = true) }

  private fun string(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

  private fun nothingSaid(where: String) = assertEquals("$where parla dell'account", emptyList<String>(), heard().filter(PampaAccountWords::said).distinct())

  private fun set(value: Boolean) {
    open.value = value
    Snapshot.sendApplyNotifications()
    advance(800)
  }

  private fun top(text: String) = compose.onAllNodes(hasText(text, substring = true, ignoreCase = true), useUnmergedTree = true)
    .fetchSemanticsNodes().first().boundsInRoot.top

  /** La cima della riga toccabile che porta [text]: una riga con l'avatar e' piu' alta del suo testo. */
  private fun rowTop(text: String) = compose.onAllNodes(hasClickAction() and hasText(text, substring = true, ignoreCase = true))
    .fetchSemanticsNodes().first().boundsInRoot.top

  private fun bottom(text: String) = compose.onAllNodes(hasText(text, substring = true, ignoreCase = true), useUnmergedTree = true)
    .fetchSemanticsNodes().first().boundsInRoot.bottom

  private fun click(matcher: SemanticsMatcher) {
    compose.onAllNodes(hasClickAction() and matcher)[0].performSemanticsAction(SemanticsActions.OnClick)
    advance(800)
  }

  // Le schermate con tutto quello che dall'account possono mostrare: copia disponibile, sincronizzazione attiva.

  private val backup = object : BackupUiController {
    override suspend fun loadStatus() = BackupUiStatus.Available("acc-ada", BackupInfo(1, 1_781_517_600_000L, 10, 1), 1)
    override suspend fun backupNow(expectedAccountId: String?) = BackupActionResult.Unchanged
    override suspend fun restore(expectedAccountId: String, backup: BackupInfo) = BackupActionResult.Failed
  }
  private val sync = object : SyncUiController {
    override val state = MutableStateFlow(SyncUiState(mode = SyncUiMode.Active, accountId = "acc-ada"))
    override suspend fun syncNow(expectedAccountId: String?) {}
  }

  @Composable
  private fun Phone(content: @Composable () -> Unit) {
    val settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true)
    val accountOpen by open.collectAsState()
    CompositionLocalProvider(
      LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
      LocalWeatherEngineSettings provides settings,
      LocalLocationFacts provides LocationFacts(savedPlace = true, barometer = true),
      LocalPampaAccountOpen provides accountOpen,
    ) { FluidTheme(settings = settings, systemBars = false, content = content) }
  }

  private val screens: Map<String, @Composable () -> Unit> = mapOf(
    "impostazioni" to { SettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, sync = sync) },
    "dati" to {
      DataPrivacyScreen(
        DataPrivacyDependencies(graph.pressureRepository, graph.verificationStore, graph.observationRepository, graph.rainEventStore,
          graph.learningRepository, wipeAll = {}, backup = backup, sync = sync),
        onBack = {},
      )
    },
    "avvio" to { Onboarding(backup) },
    "aspetto" to { AppearanceScreen(AppearanceDependencies(graph.engineSettingsStore, graph.appearanceSettingsStore), onBack = {}) },
  )

  @Composable
  private fun Onboarding(controller: BackupUiController?) = OnboardingScreen(
    OnboardingDependencies(
      appearanceStore = graph.appearanceSettingsStore, samplingSettings = graph.samplingSettingsStore, scheduler = graph.samplingScheduler,
      activityRecognizer = graph.activityRecognizer, onboardingStore = graph.onboardingStore,
      calibrationController = graph.calibrationController, assistant = graph.aiAssistant, barometerAvailable = true, backup = controller,
    ),
    onFinished = {},
  )

  private var scene by mutableStateOf("impostazioni")

  private fun show(first: String) {
    scene = first
    compose.mainClock.autoAdvance = false
    compose.setContent { Phone { key(scene) { screens.getValue(scene)() } } }
    advance(1_600)
  }

  private fun go(next: String) {
    scene = next
    Snapshot.sendApplyNotifications()
    advance(1_600)
  }

  private fun name(scene: String) =
    "pampa-$scene-${Locale.getDefault().language}-${(compose.activity.resources.configuration.fontScale * 100).toInt()}"

  /** Una scelta fatta solo in quest'app: con lo Store presente Aspetto offre anche di tornare a seguirlo. */
  private fun chooseLocally() = runBlocking { graph.engineSettingsStore.updateFromApp { it.copy(highContrast = true) } }

  private fun closedScreens(locale: Locale) {
    Locale.setDefault(locale)
    chooseLocally()
    open.value = false
    // Chiuso vuol dire che dentro non c'e' nessuno; la porta si prova anche con qualcuno dentro, che e' piu' severo.
    FakePampaStore.install(signedIn = false)
    show("impostazioni")
    val problems = mutableListOf<String>()
    for (signedIn in listOf(false, true)) {
      FakePampaStore.install(signedIn)
      for (next in screens.keys) {
        go("impostazioni")
        go(next)
        nothingSaid("$next (dentro: $signedIn)")
        if (!signedIn) compose.activity.shoot(name("chiuso-$next"))
        problems += readingProblems(next)
      }
    }
    // Conta quello che la chiusura rompe: cio' che si legge male anche da aperto c'era gia' (a testo doppio, le righe
    // dell'esportazione in «Dati e privacy» spezzano le parole).
    open.value = true
    val already = screens.keys.flatMap { go("impostazioni"); go(it); readingProblems(it) }.toSet()
    assertEquals("Scritte che non si leggono intere", "", (problems.distinct() - already).joinToString("\n"))
  }

  private fun readingProblems(scene: String) = (compose.unreadableTexts() + compose.badlySpoken()).map { "$scene: $it" }

  @Test fun `chiuso, in italiano le schermate non ne parlano`() = closedScreens(Locale.ITALY)
  @Test @Config(qualifiers = IT_TALL, fontScale = 2f) fun `chiuso, in italiano a testo doppio`() = closedScreens(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `chiuso, in inglese le schermate non ne parlano`() = closedScreens(Locale.US)
  @Test @Config(qualifiers = EN_TALL, fontScale = 2f) fun `chiuso, in inglese a testo doppio`() = closedScreens(Locale.US)

  private fun openScreens(signedIn: Boolean) {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn)
    chooseLocally()
    show("impostazioni")
    compose.activity.shoot(name("aperto-impostazioni-$signedIn"))
    await("la riga dell'account") { shown("Account Pampa") || shown("Accedi con Pampa Store") }
    go("dati")
    compose.activity.shoot(name("aperto-dati-$signedIn"))
    await("la sezione sincronizzazione") { shown(string(R.string.data_sync_section)) }
    assertTrue(shown(string(R.string.data_backup_section)))
    assertTrue("la nota di sempre, intera", shown(
      string(R.string.data_privacy_note, string(R.string.data_privacy_location)) + " " + string(R.string.data_privacy_note_account),
    ))
    assertTrue(shown(string(R.string.data_new_phone_note)))
    go("avvio")
    if (signedIn) {
      // Il tasto del ripristino vuole un account collegato, lo stesso della copia.
      val restore = string(R.string.onb_restore_backup, "").substringBefore('(').trim()
      await("il tasto del ripristino") { shown(restore) }
    }
    compose.activity.shoot(name("aperto-avvio-$signedIn"))
    go("aspetto")
    await("l'aspetto preso dallo Store") { shown("Da Pampa Store") && shown("Torna a seguire Pampa Store") }
    compose.activity.shoot(name("aperto-aspetto-$signedIn"))
  }

  @Test fun `aperto e senza account c'e' tutto`() = openScreens(signedIn = false)
  @Test fun `aperto e con un account collegato c'e' tutto`() = openScreens(signedIn = true)

  /** L'aspetto comune non passa dall'account: chi ha scelto un tema solo qui deve poter tornare a quello dello Store. */
  @Test fun `chiuso, Aspetto dice ancora che cosa segue lo Store`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = false)
    chooseLocally()
    open.value = false
    show("aspetto")
    await("l'aspetto preso dallo Store") { shown("Da Pampa Store") && shown("Torna a seguire Pampa Store") }
  }

  @Test fun `chiuso non restano schede, titoli o spazi vuoti`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = false)
    show("impostazioni")
    await("la riga dell'account") { shown("Accedi con Pampa Store") }
    val accountRow = rowTop("Accedi con Pampa Store")
    set(false)
    // La prima riga rimasta sale esattamente dove stava quella dell'account: nessuna scheda vuota sopra.
    assertEquals(accountRow, rowTop(string(R.string.routines_title)), 1f)

    set(true)
    go("dati")
    await("la sezione sincronizzazione") { shown(string(R.string.data_sync_section)) }
    val afterNotes = top(string(R.string.data_sync_section)) - bottom(string(R.string.data_ai_note))
    set(false)
    assertEquals(afterNotes, top(string(R.string.data_export)) - bottom(string(R.string.data_ai_note)), 1f)
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `chiuso il primo avvio non tiene il posto per il ripristino`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = true)
    open.value = false
    var controller by mutableStateOf<BackupUiController?>(backup)
    compose.mainClock.autoAdvance = false
    compose.setContent { Phone { key(controller) { Onboarding(controller) } } }
    advance(1_600)
    fun primary() = compose.onAllNodesWithTag(GlassActionTags.Primary).fetchSemanticsNodes().single().boundsInRoot
    assertTrue(compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isEmpty())
    val closed = primary()
    controller = null
    Snapshot.sendApplyNotifications()
    advance(1_600)
    assertEquals("lo stesso posto di un'app senza copie", primary(), closed)
  }

  @Test fun `il cambio ad app aperta aggiorna le schermate`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = true)
    show("dati")
    val section = string(R.string.data_backup_section)
    await("la copia") { shown(section) }
    set(false)
    nothingSaid("dati dopo la chiusura")
    set(true)
    await("di nuovo la copia") { shown(section) }
  }

  // Dal grafo dell'app: il valore arriva alle pagine da `AppGraph`, senza che nessuno lo metta a mano.

  private fun navHost(request: AppRequest? = null) {
    val now = System.currentTimeMillis()
    val hour = 3_600_000L
    val hours = (-24..48).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(-2.0, emptyList())), WeatherKind.CLEAR) }
    runBlocking { graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 45.0, 9.0, now, emptyList(), FusedForecast(hours, emptyMap()), null)) }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        FluidWeatherNavHost(graph, startAtOnboarding = false, request = request)
      }
    }
  }

  private fun home() {
    navHost()
    await("le ore") { compose.onAllNodes(hasText("-2°", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size > 5 }
  }

  @Test fun `dal grafo, impostazioni e dati seguono il valore`() {
    FakePampaStore.install(signedIn = false)
    navHost(AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L))
    await("le impostazioni") { shown(string(R.string.routines_title)) }
    await("la riga dell'account") { shown("Accedi con Pampa Store") }
    set(false)
    nothingSaid("impostazioni")
    click(hasText(string(R.string.data_title)))
    await("i dati") { shown(string(R.string.data_export)) }
    nothingSaid("dati")
    set(true)
    await("la sincronizzazione") { shown(string(R.string.data_sync_section)) && shown(string(R.string.data_backup_section)) }
  }

  /** Quello che dice Pampa Store, senza passare da un valore messo dalla prova: chiuso, riaperto, e chiuso con qualcuno dentro. */
  @Test fun `dallo Store vero, l'app segue quello che dice`() {
    graph.applicationScope.cancel()
    graph = AppGraph(app)
    fun store(signedIn: Boolean, accountOpen: Boolean?) {
      FakePampaStore.install(signedIn, accountOpen)
      Snapshot.sendApplyNotifications()
      advance(800)
    }
    store(signedIn = false, accountOpen = false)
    navHost(AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L))
    await("le impostazioni") { shown(string(R.string.routines_title)) }
    nothingSaid("impostazioni")
    store(signedIn = false, accountOpen = true)
    await("riaperto, la riga dell'account") { shown("Accedi con Pampa Store") }
    store(signedIn = false, accountOpen = false)
    // Qui la riga la toglie l'engine da se': il resto lo toglie l'app.
    click(hasText(string(R.string.data_title)))
    await("i dati") { shown(string(R.string.data_export)) }
    nothingSaid("dati")
    val sections = { shown(string(R.string.data_sync_section)) && shown(string(R.string.data_backup_section)) }
    store(signedIn = false, accountOpen = null)
    await("uno Store di prima non dice niente: tutto come sempre", sections)
    store(signedIn = false, accountOpen = false)
    nothingSaid("dati, richiuso")
    store(signedIn = true, accountOpen = false)
    await("chi e' dentro vede tutto anche da chiuso", sections)
  }

  private fun places() {
    click(hasText(string(R.string.place_my_location)))
    advance(1_600)
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `chiuso, l'elenco dei posti non propone di collegare Pampa`() {
    FakePampaStore.install(signedIn = false)
    home()
    places()
    val connect = string(R.string.loc_pampa_connect_title)
    await("la proposta, da aperto") { shown(connect) }
    set(false)
    nothingSaid("posti, senza account")
    compose.activity.shoot(name("chiuso-posti"))
    set(true)
    await("di nuovo la proposta") { shown(connect) }
    compose.activity.shoot(name("aperto-posti"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `chiuso, niente luoghi condivisi ne' tasto per condividerne uno`() {
    FakePampaStore.install(signedIn = true)
    home()
    places()
    await("il luogo condiviso") { shown(FakePampaStore.PLACE) }
    assertTrue(shown(string(R.string.loc_pampa_section)))
    set(false)
    nothingSaid("posti, con qualcuno dentro")
    assertFalse(shown(FakePampaStore.PLACE))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `chiuso, il menu della Home non ha la voce dell'account`() {
    homeMenu(accountOpen = false)
    nothingSaid("menu")
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `aperto, il menu della Home ha la voce dell'account`() {
    homeMenu(accountOpen = true)
    assertTrue(shown("Account Pampa"))
  }

  /** L'engine legge le voci quando il menu si apre: aperto, non cambia piu'. */
  private fun homeMenu(accountOpen: Boolean) {
    FakePampaStore.install(signedIn = true)
    open.value = accountOpen
    home()
    click(hasContentDescription(string(R.string.home_menu), substring = true))
    await("la voce per inviare") { shown(string(R.string.share_forecast_action)) }
  }

  private fun share() {
    click(hasContentDescription(string(R.string.home_menu), substring = true))
    await("la voce per inviare") { shown(string(R.string.share_forecast_action)) }
    click(hasText(string(R.string.share_forecast_action)))
    await("il foglio di invio") { shown("${string(R.string.place_my_location)} · ") }
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `aperto, invia previsione ha le persone`() {
    FakePampaStore.install(signedIn = true)
    home()
    share()
    await("il foglio pronto") { shown(OTHER_APPS) }
    await("la persona") { shown(FakePampaStore.PERSON) }
    shootSheet(name("aperto-invia"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `chiuso, invia previsione resta con le altre app`() {
    FakePampaStore.install(signedIn = true)
    open.value = false
    home()
    share()
    await("il foglio pronto") { shown(OTHER_APPS) }
    advance(3_000)
    assertFalse(shown(FakePampaStore.PERSON))
    // «Copia» qui e' il tasto degli appunti del foglio dell'engine, non una copia sull'account.
    assertEquals("invia previsione parla dell'account", emptyList<String>(), heard().filter { it != "Copia" && PampaAccountWords.said(it) })
    shootSheet(name("chiuso-invia"))
  }

  /** Come [shoot], dopo che il foglio e' salito: nelle semantiche c'e' da subito, sullo schermo no. */
  private fun shootSheet(name: String) {
    advance(2_000)
    compose.activity.shoot(name)
  }

  private fun welcome() {
    runBlocking { graph.firstUseStore.write(FluidFirstUseKeys.welcomeSeen(), "1.0.0") }
    navHost()
    await("le novita'") { shown(string(R.string.welcome_whats_new_title)) }
  }

  private fun welcomeClosed(locale: Locale) {
    Locale.setDefault(locale)
    FakePampaStore.install(signedIn = false)
    open.value = false
    welcome()
    await("la novita' senza Pampa") { shown(string(R.string.welcome_feat_share_title)) }
    assertTrue(shown(string(R.string.welcome_feat_share_text)))
    nothingSaid("novita'")
    shootSheet(name("chiuso-novita"))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi") fun `chiuso, le novita' in italiano`() = welcomeClosed(Locale.ITALY)
  @Test @Config(qualifiers = "en-rUS-w360dp-h800dp-hdpi") fun `chiuso, le novita' in inglese`() = welcomeClosed(Locale.US)
  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi", fontScale = 2f) fun `chiuso, le novita' a testo doppio`() = welcomeClosed(Locale.ITALY)

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `aperto, le novita' sono quelle di sempre`() {
    FakePampaStore.install(signedIn = false)
    welcome()
    await("la novita' di Pampa") { shown(string(R.string.welcome_feat_pampa_title)) }
    assertTrue(shown(string(R.string.welcome_feat_pampa_text)))
    shootSheet(name("aperto-novita"))
  }

  @Test fun `la sezione di Segnala un problema nomina l'account solo da aperto`() = runBlocking {
    FakePampaStore.install(signedIn = false)
    assertTrue(WeatherReportSection.format(WeatherReportSection.collect(app, graph)).contains("pampaAccount=signed_out"))
    open.value = false
    assertFalse(WeatherReportSection.format(WeatherReportSection.collect(app, graph)).contains("pampa", ignoreCase = true))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h3000dp-hdpi")
  fun `chiuso, le previsioni ricevute da una persona non si vedono`() {
    Locale.setDefault(Locale.ITALY)
    val payload = """{\"v\":1,\"type\":\"forecast\",\"place\":\"Roma\",\"at\":${System.currentTimeMillis()},\"tempC\":12.0}"""
    FakePampaStore.received = """{"id":"i1","from":{"id":"marta","kind":"person","name":"${FakePampaStore.PERSON}"},"kind":"copy","title":"Roma","payload":"$payload","at":${System.currentTimeMillis()}}"""
    try {
      FakePampaStore.install(signedIn = true)
      home()
      await("la sezione, da aperto") { shown("Condivisi con te") }
      set(false)
      advance(3_000)
      assertFalse("la sezione resta", shown("Condivisi con te") || shown(FakePampaStore.PERSON))
    } finally { FakePampaStore.received = null }
  }

  @Test fun `chiuso, la domanda del ripristino si toglie e non torna da sola`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = true)
    show("dati")
    await("la copia") { shown(string(R.string.data_backup_restore)) }
    click(hasText(string(R.string.data_backup_restore_action)))
    await("la domanda") { shown(string(R.string.data_backup_restore_confirm_title)) }
    set(false)
    nothingSaid("dati con la domanda aperta")
    set(true)
    advance(2_000)
    assertFalse("la domanda torna da sola", shown(string(R.string.data_backup_restore_confirm_title)))
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-hdpi")
  fun `si chiude col foglio di invio davanti e si riapre`() {
    Locale.setDefault(Locale.ITALY)
    FakePampaStore.install(signedIn = true)
    home()
    share()
    await("la persona") { shown(FakePampaStore.PERSON) }
    set(false)
    advance(1_000)
    assertFalse(shown(FakePampaStore.PERSON))
    assertTrue("il foglio resta", shown(OTHER_APPS))
    set(true)
    await("di nuovo la persona") { shown(FakePampaStore.PERSON) }
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h3000dp-hdpi")
  fun `chiuso, il foglio di una previsione ricevuta non resta`() {
    Locale.setDefault(Locale.ITALY)
    val payload = """{\"v\":1,\"type\":\"forecast\",\"place\":\"Roma\",\"at\":${System.currentTimeMillis()},\"tempC\":12.0}"""
    FakePampaStore.received = """{"id":"i1","from":{"id":"marta","kind":"person","name":"${FakePampaStore.PERSON}"},"kind":"copy","title":"Roma","payload":"$payload","at":${System.currentTimeMillis()}}"""
    try {
      FakePampaStore.install(signedIn = true)
      home()
      await("la sezione, da aperto") { shown("Condivisi con te") }
      click(hasText("Roma", substring = true))
      advance(1_500)
      val sheetText = string(R.string.shared_forecast_sheet_title)
      assertTrue("il foglio, da aperto", shown(sheetText))
      set(false)
      advance(3_000)
      val left = heard().filter { FakePampaStore.PERSON in it || it == sheetText || PampaAccountWords.said(it) }
      assertEquals("da chiuso il foglio ricevuto resta", emptyList<String>(), left)
    } finally { FakePampaStore.received = null }
  }
}
