package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.location.LocationManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ai.tools.AssistantAction
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.SensedHour
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.home.HomeDependencies
import dev.pampa.fluidweather.feature.home.HomeScreen
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.navigation.homeDependencies
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.shoot
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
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

/** Il tablet che gira: l'Activity rinasce, e quello che era aperto sopra la Home resta aperto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w1280dp-h1280dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeRotationTest {
  @get:Rule(order = 0) val glass = RealGlass()
  /**
   * Un filo solo, come il principale nell'app: di suo la prova riprende dopo il disco sul filo del disco, e due scritture dello stato
   * della Home si accavallano. Ogni tanto si perdevano le allerte appena arrivate.
   */
  @OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>(StandardTestDispatcher())

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var graph: AppGraph
  private val hour = 3_600_000L
  private val proxy = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort").associateWith { System.getProperty(it) }
  private val town = Place(7, "Faenza", "Emilia-Romagna", 44.29, 11.88, "Europe/Rome")

  private var wide by mutableStateOf(true)
  private var alive by mutableStateOf(true)
  private var homeRequest by mutableStateOf<Long?>(null)
  private var external by mutableStateOf<String?>(null)
  private var fixMillis = 50L
  private var fixAt = 44.5 to 11.34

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
    forgetTown()
    graph.applicationScope.cancel()
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  private fun pass(millis: Long) = repeat((millis / 16).toInt()) {
    // Dopo altre prove nello stesso processo Compose non se ne accorge da solo, e la finestra girata resterebbe vuota.
    Snapshot.sendApplyNotifications()
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** Senza fermare il filo: la Home puo' avere in mano l'archivio e aspettare proprio lui per lasciarlo. */
  private fun forgetTown() {
    val removed = graph.applicationScope.launch(Dispatchers.IO) { graph.savedLocationsRepository.remove(town.id) }
    await("tolta") { removed.isCompleted }
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      pass(32)
      if (runCatching(seen).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun sees(what: SemanticsMatcher) = compose.onAllNodes(what, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  private fun snapshot(key: String, latitude: Double, longitude: Double) = runBlocking {
    val now = System.currentTimeMillis()
    val hours = (-24..48).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(-2.0, emptyList())), WeatherKind.CLOUDY) }
    graph.weatherSnapshotStore.write(WeatherSnapshot(key, latitude, longitude, now, emptyList(), FusedForecast(hours, emptyMap()), null))
  }

  /** La finestra del tablet, coricata o in piedi: conta la sua larghezza, non quella dello schermo della prova. */
  @Composable
  private fun Tablet(content: @Composable () -> Unit) {
    val (width, height) = if (wide) 1280.dp to 800.dp else 800.dp to 1280.dp
    val size = with(LocalDensity.current) { IntSize(width.roundToPx(), height.roundToPx()) }
    val window = object : WindowInfo {
      override val isWindowFocused = true
      override val containerSize = size
    }
    CompositionLocalProvider(LocalWindowInfo provides window) { Box(Modifier.requiredSize(width, height)) { content() } }
  }

  private fun show(content: @Composable () -> Unit) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        val saved = rememberSaveableStateHolder()
        if (alive) saved.SaveableStateProvider("activity") { Tablet(content) }
      }
    }
    await("le ore") { compose.onAllNodes(hasText("-2°", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size > 5 }
  }

  /** L'Activity se ne va, tutta, e rinasce con la finestra girata: resta solo quello che si e' salvato. */
  private fun turn() {
    alive = false
    pass(64)
    wide = !wide
    alive = true
    pass(1_500)
  }

  /** Rinasce com'era, senza girare: il tema che cambia, il telefono, la finestra di DeX. */
  private fun reborn() {
    wide = !wide
    turn()
  }

  /** L'ultimo e' quello piu' in alto: sotto il pannello dei posti c'e' ancora la pillola, con la stessa scritta. */
  private fun click(what: SemanticsMatcher) {
    compose.onAllNodes(what and hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick)
    pass(1_000)
  }

  /** Aperto, resta aperto girando in tutti e due i versi; chiuso, non torna. */
  private fun staysOpen(name: String, open: SemanticsMatcher, close: SemanticsMatcher, seen: SemanticsMatcher) {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    show { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    click(open)
    assertTrue("$name si apre", sees(seen))
    compose.activity.shoot("rotazione/$name-prima")
    for (now in listOf("in verticale", "e di nuovo in orizzontale")) {
      turn()
      compose.activity.shoot("rotazione/$name-$now")
      assertTrue("$name $now", sees(seen))
    }
    click(close)
    assertFalse("$name si chiude", sees(seen))
    turn()
    assertFalse("$name chiuso non torna", sees(seen))
  }

  @Test fun ilRiepilogoRapidoRestaAperto() =
    staysOpen("riepilogo", hasText(app.getString(R.string.weather_summary_ui_title)), hasText(app.getString(R.string.weather_summary_ui_close)), hasTestTag("weather_summary_sheet"))

  @Test fun lElencoDeiPostiRestaAperto() = hasText(app.getString(R.string.place_my_location)).let { here ->
    staysOpen("posti", open = here, close = here, seen = hasText(app.getString(R.string.loc_saved).uppercase()))
  }

  /** Il pannello resta aperto, e con lui il nome che si stava cercando. */
  @Test fun ilNomeCercatoRestaScritto() {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    show { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    click(hasText(app.getString(R.string.place_my_location)))
    compose.onNode(hasSetTextAction()).performTextInput("Faen")
    pass(500)
    turn()
    assertTrue(sees(hasSetTextAction() and hasText("Faen")))
  }

  /** Con una localita' salvata la Home rinata sta un attimo sul GPS: il foglio di una tessera si chiudeva. */
  @Test fun ilFoglioDiUnaTesseraRestaApertoAncheSuUnaLocalitaSalvata() {
    wide = false
    answer.complete(found())
    homeWithAlerts()
    await("il posto scelto") { compose.onAllNodes(hasText(town.name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    click(hasText(app.getString(R.string.widget_hourly).uppercase()))
    val page = hasText(app.getString(R.string.hourly_chart_title).uppercase())
    assertTrue("il foglio si apre", sees(page))
    reborn()
    await("il posto scelto") { compose.onAllNodes(hasText(town.name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    pass(500)
    assertTrue("il foglio resta", sees(page))
    // Cambiando posto si chiude, come prima.
    graph.selectedPlaceStore.select(Place.GPS_ID)
    pass(1_500)
    assertFalse("un altro posto", sees(page))
  }

  // ------------------------------------------------------------------------------------------------- le allerte

  private var answer = CompletableDeferred<CapResolution>()
  private var alertsAskedTimes = 0

  private fun alert() = OfficialAlert(
    id = "vento", source = OfficialAlertSource.METEOALARM, event = "Orange Wind Warning", severity = "Moderate",
    headline = "Vento forte su Faenza", description = null, instruction = null, areaDescription = "Emilia-Romagna", sender = null,
    onsetMillis = System.currentTimeMillis() - hour, expiresMillis = System.currentTimeMillis() + 6 * hour, link = null,
  )

  private fun found(vararg alerts: OfficialAlert) = CapResolution(alerts.toList(), coverage = AlertCoverage.COVERED, source = OfficialAlertSource.METEOALARM)

  /** La Home vera su una localita' salvata, con le allerte che dice la prova. */
  private fun homeWithAlerts(onGps: Boolean = false, alertsHereToo: Boolean = onGps) {
    if (!onGps) {
      runBlocking { graph.savedLocationsRepository.save(town) }
      graph.selectedPlaceStore.select(town.id)
      snapshot(WeatherSnapshot.keyFor(town.id), town.latitude, town.longitude)
    }
    val deps = homeDependencies(graph)
    if (alertsHereToo) {
      shadowOf(app.getSystemService(LocationManager::class.java)).setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
      val slow = LocationProvider(app, request = { delay(fixMillis); LocationSnapshot(fixAt.first, fixAt.second, null, System.currentTimeMillis(), accuracyMeters = 20.0) })
      HomeDependencies::class.java.getDeclaredField("locationProvider").apply { isAccessible = true }.set(deps, slow)
    }
    val fetch: suspend (Double, Double, Long) -> CapResolution = { _, _, _ -> alertsAskedTimes++; answer.await() }
    HomeDependencies::class.java.getDeclaredField("fetchOfficialAlerts").apply { isAccessible = true }.set(deps, fetch)
    show {
      HomeScreen(
        deps = deps, onOpenRadar = {}, onOpenBenchmark = {}, onOpenSettings = {}, onOpenReport = {}, onOpenRoutines = {}, onOpenAiSettings = {},
        externalSheetKey = external, homeRequestNonce = homeRequest, onHomeRequestConsumed = { homeRequest = null },
      )
    }
  }

  private val sheet = hasText("Vento forte su Faenza")
  private val banner = hasTestTag("home_official_alert_banner")
  private val summary = hasTestTag("weather_summary_sheet")

  private fun alertsOpened(alertsHereToo: Boolean = false) {
    answer.complete(found(alert()))
    homeWithAlerts(alertsHereToo = alertsHereToo)
    await("la barra delle allerte") { sees(banner) }
    click(banner)
    assertTrue("le allerte si aprono", sees(sheet))
  }

  /** Le localita' salvate si rileggono dal database: per un attimo la Home rinata sta sul GPS. */
  private fun atTown() = await("il posto scelto") { compose.onAllNodes(hasText(town.name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }

  /** Rinasce senza aspettare: il resto lo aspetta chi guarda. */
  private fun turnQuickly() {
    alive = false
    pass(64)
    wide = !wide
    alive = true
  }

  private fun alertsStayOpen() {
    alertsOpened()
    repeat(3) { time ->
      turnQuickly()
      await("il foglio delle allerte, girata $time") { sees(sheet) }
      pass(2_000)
      assertTrue("e resta, girata $time", sees(sheet))
    }
  }

  @Test fun leAllerteRestanoAperte() {
    alertsStayOpen()
    // Cambiato posto non e' piu' il suo foglio, nemmeno tornando indietro.
    graph.selectedPlaceStore.select(Place.GPS_ID)
    pass(1_500)
    assertFalse("un altro posto", sees(sheet))
    graph.selectedPlaceStore.select(town.id)
    await("la barra delle allerte") { sees(banner) }
    pass(500)
    assertFalse("tornando al posto di prima", sees(sheet))
  }

  /** Senza permesso il GPS non ha niente da dire, e lo dice prima che le localita' siano lette. */
  @Test fun leAllerteRestanoAperteAncheSenzaPermessoDiPosizione() {
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    alertsStayOpen()
  }

  /** Girando, posizione e servizio si richiedono: finche' tardano restano la barra e il foglio di prima. */
  @Test fun leAllerteRestanoAperteAncheSePosizioneEServizioTardano() {
    alertsOpened()
    answer = CompletableDeferred()
    repeat(2) {
      turn()
      assertTrue("la barra, subito", sees(banner))
      atTown()
      pass(4_000)
      assertTrue("il foglio, e nessuno ha ancora risposto", sees(sheet))
    }
    answer.complete(found())
    await("finite") { !sees(banner) }
    pass(500)
    assertFalse("finite, si chiude", sees(sheet))
  }

  /** «La mia posizione»: le allerte si chiedono solo dopo una posizione nuova, e quella puo' metterci secondi. */
  @Test fun leAllerteRestanoAperteSuLaMiaPosizione() {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    answer.complete(found(alert()))
    homeWithAlerts(onGps = true)
    await("la barra delle allerte") { sees(banner) }
    click(banner)
    assertTrue("le allerte si aprono", sees(sheet))
    fixMillis = 4_000
    turnQuickly()
    await("il foglio, girato") { sees(sheet) }
    pass(6_000)
    assertTrue("e resta", sees(sheet))
  }

  private fun hereAgain() = await("via Faenza") { compose.onAllNodes(hasText(town.name) and hasClickAction()).fetchSemanticsNodes().isEmpty() }

  /** Tolta Faenza, la Home torna qui, dove un'allerta c'e' lo stesso: il foglio aperto non deve passare alle allerte di qui. */
  @Test fun toltaLaLocalitaIlSuoFoglioSiChiude() {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    alertsOpened(alertsHereToo = true)
    forgetTown()
    hereAgain()
    await("la barra di qui") { sees(banner) }
    pass(3_000)
    assertTrue("la barra di qui", sees(banner))
    assertFalse("il foglio di Faenza", sees(sheet))
  }

  /** Aria toglie la localita' aperta: la scelta torna qui davvero, e i fogli aperti dopo si ritrovano girando. */
  private fun forgottenByAria(open: SemanticsMatcher, seen: SemanticsMatcher) {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    answer.complete(found())
    homeWithAlerts()
    atTown()
    val asked = graph.applicationScope.launch(Dispatchers.IO) {
      graph.aiAssistant.actionExecutor.performPreConfirmed(AssistantAction.RemovePlace(town.id, town.name))
    }
    await("tolta") { asked.isCompleted }
    hereAgain()
    pass(1_500)
    assertEquals(Place.GPS_ID, graph.selectedPlaceStore.current())
    click(open)
    assertTrue("il foglio si apre", sees(seen))
    reborn()
    pass(2_000)
    assertTrue("il foglio di qui, rinata la Home", sees(seen))
  }

  @Test fun toltaLaLocalitaDaAriaLaTesseraDiQuiRestaAperta() {
    wide = false
    forgottenByAria(hasText(app.getString(R.string.widget_hourly).uppercase()), hasText(app.getString(R.string.hourly_chart_title).uppercase()))
  }

  @Test fun toltaLaLocalitaDaAriaIlRiepilogoDiQuiRestaAperto() = forgottenByAria(hasText(app.getString(R.string.weather_summary_ui_title)), summary)

  /** «La mia posizione» a Bologna, con la sua allerta. */
  private fun alertHere() {
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    answer.complete(found(alert()))
    homeWithAlerts(onGps = true)
    await("la barra delle allerte") { sees(banner) }
  }

  private fun serviceIsSilent() {
    answer = CompletableDeferred<CapResolution>().apply { complete(CapResolution(emptyList(), coverage = AlertCoverage.UNKNOWN)) }
  }

  /** L'app passa in secondo piano, succede [meanwhile], e si riapre. */
  private fun away(meanwhile: () -> Unit) {
    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
    pass(1_000)
    meanwhile()
    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
  }

  private fun staysFor4Seconds(what: String, seen: Boolean) = repeat(60) {
    pass(64)
    Thread.sleep(10)
    assertEquals(what, seen, sees(banner))
  }

  /** Allerte viste a Bologna; con l'app in secondo piano si arriva a Milano, si riapre e il servizio non risponde. */
  private fun movedWithAlerts(turned: Boolean) {
    alertHere()
    away {
      snapshot(WeatherSnapshot.GPS_KEY, 45.46, 9.19)
      fixAt = 45.46 to 9.19
      serviceIsSilent()
      if (turned) {
        alive = false
        pass(64)
        wide = !wide
        alive = true
        pass(64)
      }
    }
    await("a Milano l'allerta di Bologna se ne va") { !sees(banner) }
    staysFor4Seconds("e non torna", seen = false)
  }

  @Test fun spostatiLAllertaDiPrimaNonSiVede() = movedWithAlerts(turned = false)
  @Test fun spostatiEGiratoLAllertaDiPrimaNonSiVede() = movedWithAlerts(turned = true)

  /** Il ciclo ha gia' scritto Milano, la posizione non arriva: l'allerta di Bologna non aspetta lei per andarsene. */
  @Test fun spostatiConLaPosizioneLentaLAllertaDiPrimaNonSiVede() {
    alertHere()
    fixMillis = 3_600_000
    answer = CompletableDeferred()
    away { snapshot(WeatherSnapshot.GPS_KEY, 45.46, 9.19) }
    // Quattro secondi della prova: dopo dieci la posizione si arrende, e l'allerta se ne andrebbe comunque. Al disco si da' tempo vero.
    var frames = 0
    while (sees(banner) && frames++ < 125) {
      pass(32)
      Thread.sleep(40)
    }
    assertFalse("a Milano l'allerta di Bologna", sees(banner))
  }

  /** La posizione approssimata di Android salta fra celle di 2.000 metri anche a chi sta fermo: l'allerta resta. */
  private fun stillWithCoarseLocation(newSnapshot: Boolean) {
    alertHere()
    val cell = 44.5 + 2_000.0 / 111_000.0
    fixAt = cell to 11.34
    serviceIsSilent()
    away { if (newSnapshot) snapshot(WeatherSnapshot.GPS_KEY, cell, 11.34) }
    staysFor4Seconds("la barra", seen = true)
  }

  @Test fun fermiConLaPosizioneApprossimataLAllertaResta() = stillWithCoarseLocation(newSnapshot = true)
  @Test fun fermiConLaPosizioneApprossimataEIlMeteoDiPrimaLAllertaResta() = stillWithCoarseLocation(newSnapshot = false)

  /**
   * L'istantanea sta a 1,8 km e il barometro la corregge mentre si aspetta il servizio: la Home prende le sue coordinate, ma l'allerta e'
   * del punto dove si e' chiesto. Un chilometro e mezzo piu' in la' resta.
   */
  @Test fun lAllertaEDelPuntoDoveSiEChiesto() {
    val asked = 44.5 + 1.8 / 111.195
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    fixAt = asked to 11.34
    homeWithAlerts(onGps = true)
    await("il servizio e' stato chiesto") { alertsAskedTimes > 0 }
    val written = graph.applicationScope.launch(Dispatchers.IO) {
      val now = System.currentTimeMillis()
      graph.weatherSnapshotStore.correctRain(WeatherSnapshot.GPS_KEY, GeoPoint(asked, 11.34)) { it.copy(atMillis = now, past = listOf(SensedHour(now, 1.0, 1.0, 0.0))) }
    }
    await("il barometro ha scritto") { written.isCompleted }
    pass(1_000)
    answer.complete(found(alert()))
    await("la barra delle allerte") { sees(banner) }
    val next = asked + 1.5 / 111.195
    fixAt = next to 11.34
    serviceIsSilent()
    away { snapshot(WeatherSnapshot.GPS_KEY, next, 11.34) }
    staysFor4Seconds("la barra", seen = true)
  }

  /** Girato con un'allerta, poi rientrata: se entro un minuto la localita' cambia nome, l'allerta rientrata non riappare. */
  @Test fun unAllertaRientrataNonRiappare() {
    alertsOpened()
    answer = CompletableDeferred<CapResolution>().apply { complete(found()) }
    turn()
    await("finite") { !sees(banner) && !sees(sheet) }
    answer = CompletableDeferred()
    val name = "Faenza centro"
    val renamed = graph.applicationScope.launch(Dispatchers.IO) { graph.savedLocationsRepository.save(town.copy(name = name)) }
    await("rinominata") { renamed.isCompleted && compose.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    pass(2_000)
    assertFalse("l'allerta rientrata", sees(banner))
  }

  /** Dopo un processo ucciso in memoria non c'e' niente. Un foglio che sale mentre si fa altro e' peggio di uno che non torna. */
  @Test fun seIlServizioTardaIlFoglioNonSaleDaSolo() {
    alertsOpened()
    answer = CompletableDeferred()
    alive = false
    pass(64)
    graph.homeAlertsMemory.clear()
    alive = true
    atTown()
    pass(2_000)
    answer.complete(found(alert()))
    await("la barra delle allerte") { sees(banner) }
    pass(1_000)
    assertFalse("nessuno l'ha chiesto", sees(sheet))
  }

  @Test fun leAllerteFiniteMentreLAppEraATerraNonRiapronoIlFoglio() {
    alertsOpened()
    answer = CompletableDeferred<CapResolution>().apply { complete(found()) }
    turn()
    // Prima di rispondere il servizio aspetta letture vere dal disco: si aspetta lui, non l'orologio della prova.
    await("finite") { !sees(banner) && !sees(sheet) }
    pass(2_000)
    // Un'altra girata, e questa volta un'allerta nuova: la barra c'e', il foglio no.
    answer = CompletableDeferred<CapResolution>().apply { complete(found(alert())) }
    turn()
    await("la barra delle allerte") { sees(banner) }
    pass(500)
    assertFalse("nessuno l'ha chiesto", sees(sheet))
  }

  // ------------------------------------------------------------------------------------------------- chi chiude i fogli

  private fun summaryOpened() {
    answer.complete(found())
    homeWithAlerts()
    atTown()
    click(hasText(app.getString(R.string.weather_summary_ui_title)))
    assertTrue("il riepilogo si apre", sees(summary))
  }

  /** Dopo un processo ucciso si riparte da «La mia posizione»: il riepilogo e la tessera di Faenza non si riaprono coi dati di qui. */
  @Test fun dopoUnProcessoUccisoNonSiRiapreIlFoglioDiUnAltroPosto() {
    wide = false
    snapshot(WeatherSnapshot.GPS_KEY, 44.5, 11.34)
    summaryOpened()
    alive = false
    pass(64)
    graph.selectedPlaceStore.select(Place.GPS_ID)
    alive = true
    pass(1_500)
    assertFalse("il riepilogo", sees(summary))

    graph.selectedPlaceStore.select(town.id)
    atTown()
    click(hasText(app.getString(R.string.widget_hourly).uppercase()))
    val page = hasText(app.getString(R.string.hourly_chart_title).uppercase())
    assertTrue("il foglio si apre", sees(page))
    alive = false
    pass(64)
    graph.selectedPlaceStore.select(Place.GPS_ID)
    alive = true
    pass(1_500)
    assertFalse("il foglio della tessera", sees(page))
  }

  @Test fun unAltroFoglioOLaRichiestaDiTornareAllaHomeLiChiudono() {
    summaryOpened()
    external = "segnala"
    pass(1_000)
    assertFalse("davanti a un altro foglio", sees(summary))
    external = null
    pass(1_000)
    assertFalse("e chiuso quello non torna", sees(summary))

    click(hasText(town.name))
    val places = hasText(app.getString(R.string.loc_saved).uppercase())
    assertTrue("i posti si aprono", sees(places))
    homeRequest = 1L
    pass(1_000)
    assertFalse("la richiesta di tornare alla Home li chiude", sees(places))
  }
}
