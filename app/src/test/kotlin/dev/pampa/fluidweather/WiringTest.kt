package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidFirstUseKeys
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.account.ForecastSharePostcard
import dev.pampa.fluidweather.account.SharedForecastBody
import dev.pampa.fluidweather.account.SharedWeatherPayload
import dev.pampa.fluidweather.account.SharedWeatherType
import dev.pampa.fluidweather.core.data.BarometerBaseline
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.sensor.Movement
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.settings.NotificationsDependencies
import dev.pampa.fluidweather.feature.settings.NotificationsSettingsScreen
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.navigation.reportDependencies
import dev.pampa.fluidweather.navigation.widgetShowcaseDependencies
import dev.pampa.fluidweather.strings.R
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSensor

/**
 * I collegamenti: pezzi gia' provati uno per uno che, staccati dall'app, non fanno niente senza che nessuna prova se ne
 * accorga. Qui l'app e' quella vera, dal grafo alla schermata, senza rete.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w400dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WiringTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var graph: AppGraph
  private val hour = 3_600_000L
  private val proxy = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort").associateWith { System.getProperty(it) }

  @Before fun start() {
    // Nessuna prova deve uscire in rete: ogni connessione cade su una porta chiusa.
    for (scheme in listOf("http", "https")) {
      System.setProperty("$scheme.proxyHost", "127.0.0.1")
      System.setProperty("$scheme.proxyPort", "9")
    }
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    graph = AppGraph(app)
    val now = System.currentTimeMillis()
    val hours = (-24..48).map {
      FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList())), WeatherKind.CLOUDY)
    }
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
      graph.notificationLedgerStore.update { dev.pampa.fluidweather.core.model.NotificationLedger() }
      graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(hours, emptyMap()), null))
    }
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  private fun scene(content: @Composable () -> Unit) {
    compose.mainClock.autoAdvance = false
    compose.setContent { FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) { content() } }
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      compose.mainClock.advanceTimeBy(32)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
      if (seen()) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  private fun tap(id: Int) {
    await(app.getString(id)) {
      runCatching { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().size }.isSuccess &&
        compose.onAllNodes(hasText(app.getString(id)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onAllNodes(hasText(app.getString(id)) and hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick)
  }

  private fun whileOpen() = shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

  /** Il telefono non ha un geocoder: non si sa nemmeno il paese, e la Home lo deve dire. */
  @Test fun laHomeDiceQuandoLeAllerteNonSiPossonoVerificare() {
    whileOpen()
    runBlocking { graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true)) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    await("non verificabili") { shown(app.getString(R.string.home_official_alerts_unverified)) }
    assertFalse("senza il paese non si manda su un sito che potrebbe non coprirlo", shown("meteoalarm.org"))
  }

  /** «Segnala» salva in un ambito che resta vivo quando il foglio si chiude: uno gia' spento non salverebbe niente. */
  @Test fun laSegnalazioneSiSalvaNellAmbitoDellApp() {
    val deps = reportDependencies(graph)
    val saved = runBlocking { deps.saveScope.async { deps.observations.record(ObservedCondition.RAIN, System.currentTimeMillis(), null, null, null) }.await() }
    assertEquals(ObservedCondition.RAIN, saved.condition)
    assertTrue(graph.applicationScope.isActive)
    graph.applicationScope.cancel()
    assertFalse("e' proprio quello dell'app", deps.saveScope.isActive)
  }

  /** Chi riceve la cartolina non ha l'app: fonte ed emissione devono stare nell'immagine (termini di MeteoAlarm, §5). */
  @Test fun laCartolinaPortaFonteEmissioneEInizio() {
    val now = 1_781_517_600_000L
    val alert = OfficialAlert(
      "a", OfficialAlertSource.METEOALARM, "Orange Wind Warning", "Severe", "Orange Wind Warning issued for Italy - Toscana", null, null, "Toscana",
      null, now + 2 * hour, now + 6 * hour, null, sentMillis = now - hour,
    )
    scene {
      ForecastSharePostcard("Firenze", "15°", "Nuvoloso", WeatherKind.CLOUDY, false, null, null, alert, ZoneId.of("Europe/Rome"), now, "Dati delle 12:00")
    }
    compose.mainClock.advanceTimeBy(100)
    assertTrue(shown("EUMETNET – MeteoAlarm · Emessa: "))
    assertTrue(shown("11:00"))
    assertTrue(shown("Inizia: "))
  }

  /** Anche chi riceve la previsione nell'app: sono le stesse condizioni d'uso. */
  @Test fun chiRiceveLaPrevisioneVedeFonteEdEmissione() {
    val now = 1_781_517_600_000L
    val payload = SharedWeatherPayload(
      type = SharedWeatherType.ALERT, place = "Firenze", lat = null, lon = null, atMillis = now, summary = "Vento forte",
      alertSource = "EUMETNET – MeteoAlarm", alertSentMillis = now - hour,
    )
    scene { Column { SharedForecastBody(payload, ZoneId.of("Europe/Rome")) } }
    compose.mainClock.advanceTimeBy(100)
    assertTrue(shown("Vento forte"))
    assertTrue(shown("EUMETNET – MeteoAlarm · Emessa: "))
    assertTrue(shown("11:00"))
  }

  /** Chi ha gia' l'app non ripassa dal primo avvio: «Consenti sempre» lo trova in Home. */
  @Test fun laHomeProponeConsentiSempreAChiHaGiaLApp() {
    whileOpen()
    runBlocking { graph.savedLocationsRepository.save(Place(7, "Milano", null, 45.46, 9.19, "Europe/Rome")) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    await("la proposta") {
      runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("home_always_location")) }.isSuccess
    }
  }

  /** Senza «Consenti sempre» gli avvisi passano a una localita' salvata solo se c'e': i testi delle impostazioni lo sanno. */
  @Test fun leNotificheSannoCheCELaLocalitaSalvata() {
    whileOpen()
    runBlocking { graph.savedLocationsRepository.save(Place(7, "Milano", null, 45.46, 9.19, "Europe/Rome")) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false, request = AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L)) }
    tap(R.string.notif_title)
    await("il testo per chi ha una localita'") { shown("prima località salvata") }
  }

  /** Il riquadro della pioggia prende le ore corrette e il grafico: e' lo stato di adesso, non quello caricato. */
  @Test fun laHomeMostraLoStatoDiAdesso() {
    whileOpen()
    val now = System.currentTimeMillis()
    val start = now - Math.floorMod(now, hour)
    val quarter = now - Math.floorMod(now, 900_000L)
    val hours = (-24..48).map { h ->
      val wet = h in 0..5
      FusedHour(start + h * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(if (wet) 95.0 else 5.0, emptyList()), FusionVariables.PRECIPITATION to FusedValue(if (wet) 2.0 else 0.0, emptyList())),
        if (wet) WeatherKind.RAIN else WeatherKind.CLOUDY)
    }
    val bundle = ForecastBundle(ProviderRegistry.OPEN_METEO, now, 43.8, 11.2, emptyList(), minutely = (-4..24).map { MinutePoint(quarter + it * 900_000L, 0.0) },
      minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING))
    runBlocking { graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(hours, emptyMap()), bundle)) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    // Il quarto d'ora dice zero: senza le ore il titolo sarebbe «non prevista adesso», e il grafico non ci sarebbe.
    await("il titolo delle ore") { shown(app.getString(R.string.home_rain_model_wet)) }
    await("il grafico") { compose.onAllNodes(hasTestTag("home_next_hours"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    assertFalse(shown(app.getString(R.string.home_rain_model_dry)))
  }

  /** Il telefono era un anno avanti: quella previsione sembrerebbe fresca fino ad allora, e la Home non ne chiederebbe piu'. */
  @Test fun laHomeRichiedeUnaPrevisioneDatataNelFuturo() {
    val asked = java.util.concurrent.atomic.AtomicInteger()
    graph.applicationScope.cancel()
    graph = AppGraph(app, null, object : EngineHttp() {
      override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
        if ("/v1/forecast" in url) asked.incrementAndGet()
        throw IOException("senza rete")
      }
    })
    val ahead = System.currentTimeMillis() + 365 * 24 * hour
    runBlocking {
      graph.savedLocationsRepository.save(Place(7, "Milano", null, 45.46, 9.19, "Europe/Rome"))
      graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.keyFor(7), 45.46, 9.19, ahead, emptyList(), FusedForecast(emptyList(), emptyMap()), null))
    }
    graph.selectedPlaceStore.select(7)
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    await("un giro nuovo") { asked.get() > 0 }
  }

  // --- 2.2.1: il foglio delle novita' racconta la 2.2.0, e si vede una volta ---

  /** L'app aperta da chi ha gia' visto le novita' di [seen]; la 2.1.3 non aveva il foglio e non lo segnava. */
  private fun openAfter(seen: String?, updated: Boolean) {
    whileOpen()
    shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).apply {
      firstInstallTime = 1L
      lastUpdateTime = if (updated) 2L else 1L
    }
    runBlocking { graph.firstUseStore.write(FluidFirstUseKeys.welcomeSeen(), seen) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
  }

  private fun newsShown() = shown(app.getString(R.string.welcome_whats_new_title))

  private fun assertNoNews() = repeat(120) {
    compose.mainClock.advanceTimeBy(32)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    Thread.sleep(10)
    assertFalse("il foglio delle novita'", newsShown())
  }

  @Test fun chiAggiornaDalla213VedeLeNovita() {
    openAfter(seen = null, updated = true)
    await("le novita'") { newsShown() }
  }

  @Test fun chiAggiornaDalla220NonLeRivede() {
    openAfter(seen = "2.2.0", updated = true)
    assertNoNews()
  }

  @Test fun unInstallazioneNuovaNonHaNovita() {
    openAfter(seen = null, updated = false)
    assertNoNews()
  }

  // --- L2, L3: i collegamenti e l'introduzione ---

  @Test fun unCollegamentoAlRadarNonSaltaLIntroduzione() {
    var consumed = false
    scene {
      FluidWeatherNavHost(graph, startAtOnboarding = true, request = AppRequest(AppDestination.Screen(AppScreen.RADAR), 1L), onRequestConsumed = { consumed = true })
    }
    await("la richiesta") { consumed }
    await("il benvenuto") { shown(app.getString(R.string.onb_welcome_title)) }
    repeat(60) { compose.mainClock.advanceTimeBy(32); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)) }
    val panes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNodes()
      .map { it.config[SemanticsProperties.PaneTitle] }
    assertTrue("$panes", app.getString(R.string.onb_welcome_title) in panes)
    assertFalse("niente radar: $panes", shown(app.getString(R.string.radar_map_failed)))
  }

  /** Dalle Informazioni e' una rilettura: niente ultima pagina che fa partire la taratura, e alla fine si torna li'. */
  @Test fun riverLIntroduzioneFinisceDoveEraCominciata() {
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false, request = AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L)) }
    tap(R.string.settings_about)
    tap(R.string.about_replay_onboarding)
    await("il benvenuto") { shown(app.getString(R.string.onb_welcome_title)) }
    val pager = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)).onFirst()
    // Senza barometro restano cinque pagine: la quinta e' l'ultima solo per chi rivede.
    pager.performSemanticsAction(SemanticsActions.ScrollToIndex) { it(4) }
    await("Chiudi") { shown(app.getString(R.string.common_close)) }
    assertFalse(shown(app.getString(R.string.onb_begin)))
    tap(R.string.common_close)
    await("di nuovo le Informazioni") { shown(app.getString(R.string.about_replay_onboarding)) && !shown(app.getString(R.string.onb_welcome_title)) }
  }

  @Test fun laPaginaDeiDatiParlaDiQuestoAndroid() {
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false, request = AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L)) }
    val row = hasText(app.getString(R.string.data_title)) and hasClickAction()
    await("la riga") {
      runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(row) }
      compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()
    }
    compose.onAllNodes(row).onLast().performSemanticsAction(SemanticsActions.OnClick)
    await("la posizione ad app chiusa") { shown(app.getString(R.string.data_privacy_location)) }
    assertFalse(shown(app.getString(R.string.data_privacy_location_old_android)))
  }

  private fun notifications() = scene {
    NotificationsSettingsScreen(
      NotificationsDependencies(graph.notificationSettingsStore, graph.notificationLedgerStore, graph.systemNotifier, {}, { "" }), onBack = {},
    )
  }

  @Test fun leNotificheDiconoCheCosaMancaAllaPosizione() {
    whileOpen()
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    notifications()
    await("posizione solo ad app aperta") { shown(app.getString(R.string.location_always_off)) }
  }

  @Test fun leNotificheDiconoAccantoAllInterruttoreCheLeAllerteNonSiVerificano() {
    runBlocking {
      graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true))
      graph.notificationLedgerStore.update { it.copy(officialAlertsUnverified = true) }
    }
    notifications()
    await("la riga") { shown(app.getString(R.string.notif_official_unverified)) }
    // Spente, non c'e' niente da avvertire.
    runBlocking { graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = false)) }
    await("la riga se ne va") { !shown(app.getString(R.string.notif_official_unverified)) }
  }

  /** Qui il barometro non c'e': la quota non serve a nessuno, e il GPS non si accende per cercarla. */
  @Test fun senzaBarometroIlGpsNonCercaLaQuota() {
    whileOpen()
    assertFalse(graph.barometer.isAvailable)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    // Per Android e' appena presa, per l'app ha sei minuti: la chiede, e la riceve senza quota.
    shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, Location(LocationManager.NETWORK_PROVIDER).apply {
      latitude = 43.8; longitude = 11.2; accuracy = 30f; time = System.currentTimeMillis() - 6 * 60_000L
      elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    })
    val fix = graph.applicationScope.async { graph.locationProvider.routineFix(Movement()) }
    await("la posizione") { fix.isCompleted }
    assertEquals(43.8, runBlocking { fix.await() }!!.latitude, 1e-6)
    val asks = runBlocking { graph.lastFixStore.asks() }
    assertTrue("alla rete si chiede", asks.atMillis != null)
    assertEquals(emptyList<Long>(), asks.gpsAtMillis)
  }

  /** Col barometro: la quota gia' misurata li' si ritrova, e dove si sa il terreno il GPS resta spento. */
  @Test fun colBarometroLaQuotaVieneDaiCampioniOBastaIlTerreno() {
    whileOpen()
    graph.applicationScope.cancel()
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    graph = AppGraph(app)
    assertTrue(graph.barometer.isAvailable)
    val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    for (name in listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)) shadowOf(manager).setProviderEnabled(name, true)
    val now = System.currentTimeMillis()

    /** Li' da mezz'ora, e nel frattempo il giro del meteo c'e' stato. */
    fun ask(latitude: Double) = runBlocking {
      graph.lastFixStore.clear()
      graph.lastFixStore.record(LastFix(latitude, 11.2, now - 30 * 60_000L, 30.0))
      shadowOf(manager).setLastKnownLocation(LocationManager.NETWORK_PROVIDER, Location(LocationManager.NETWORK_PROVIDER).apply {
        this.latitude = latitude; longitude = 11.2; accuracy = 30f; time = now - 6 * 60_000L
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
      })
      graph.applicationScope.async { graph.locationProvider.routineFix(Movement()) }
    }
    fun gps() = runBlocking { graph.lastFixStore.asks() }.gpsAtMillis

    runBlocking {
      graph.pressureRepository.record(listOf(PressureSample(
        now - hour, 1_005.8, SampleSource.PERIODIC, altitudeMeters = 60.0, latitude = 43.8, longitude = 11.2, verticalAccuracyMeters = 8.0,
      )))
      for (ground in listOf(GroundPoint(43.8, 11.2, 15.0, 30.0, 60.0, now), GroundPoint(43.9, 11.2, 95.0, 30.0, null, now), GroundPoint(44.0, 11.2, 95.0, 1_000.0, null, now),
        GroundPoint(43.7, 11.2, 95.0, 30.0, 140.0, now), GroundPoint(44.2, 11.2, 1_355.0, 30.0, null, now))) {
        graph.barometerBaselineStore.observeGround(ground, now)
      }
    }
    // Quella di 43,7 non sta piu' in nessun campione: la ricorda il posto.
    for ((latitude, altitude) in listOf(43.8 to 60.0, 43.9 to null, 43.7 to 140.0)) {
      val fix = ask(latitude)
      await("la posizione") { fix.isCompleted }
      assertEquals(altitude, runBlocking { fix.await() }!!.altitudeMeters)
      assertEquals(emptyList<Long>(), gps())
    }
    for ((latitude, why) in listOf(44.0 to "con sole celle", 44.2 to "in montagna")) {
      val asking = ask(latitude)
      await("$why il terreno non basta: il GPS") { gps().isNotEmpty() }
      asking.cancel()
    }
  }

  /** «Cancella tutti i dati»: di dove si e' stati non deve restare niente, nemmeno in cio' che il barometro tiene per se'. */
  @Test fun cancellaTuttiIDatiToglieIPostiLeQuoteELaPrevisione() = runBlocking {
    val now = System.currentTimeMillis()
    val latitude = 43.8123
    val forecast = ForecastBundle(ProviderRegistry.OPEN_METEO, now, latitude, 11.2345, (-3..3).map { HourlyPoint(now + it * hour, pressureMslHpa = 1_013.0) }, elevationMeters = 59.0)
    // Le altre prove lasciano i loro posti nelle stesse preferenze.
    graph.barometerBaselineStore.clear()
    graph.pressureRepository.clear()
    graph.lastFixStore.record(LastFix(latitude, 11.2345, now, accuracyMeters = 25.0))
    graph.latestActivityStore.storeMoved(now)
    graph.pressureRepository.record((1..12).map {
      PressureSample(now - it * 900_000L, 1_005.8, SampleSource.PERIODIC, altitudeMeters = 60.0, latitude = latitude, longitude = 11.2345, verticalAccuracyMeters = 8.0, horizontalAccuracyMeters = 25.0)
    })
    val snapshot = WeatherSnapshot(WeatherSnapshot.GPS_KEY, latitude, 11.2345, now, emptyList(), FusedForecast(emptyList(), emptyMap()), forecast)
    graph.weatherSnapshotStore.write(snapshot)
    graph.nowcastUseCase.evaluate(snapshot, now)
    assertEquals("la previsione salvata, con le coordinate", latitude, graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)!!.latitude, 0.0)
    val before = graph.barometerBaselineStore.current()
    assertEquals("il posto e la sua quota", listOf(GroundPoint(latitude, 11.2345, 59.0, 25.0, 60.0, now)), before.grounds)
    assertEquals("la quota di casa", 60.0 to (latitude to 11.2345), before.referenceAltitudeMeters to before.referencePlace)
    assertEquals("la previsione", 1_013.0, before.forecast.at(now)!!, 0.0)

    graph.wipeAllData()
    assertEquals(BarometerBaseline(), graph.barometerBaselineStore.current())
    assertEquals("nemmeno sul disco", null to false, graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY) to File(app.filesDir, "snapshots").exists())
    assertEquals(emptyList<PressureSample>(), graph.pressureRepository.samplesSince(0L))
    assertEquals(null, graph.lastFixStore.current())
    assertEquals(null, graph.latestActivityStore.lastMovedMillis())
  }

  /** Il terreno della previsione vale quanto la posizione da cui e' stata chiesta. */
  @Test fun ilTerrenoSaQuantoEraPrecisaLaPosizione() = runBlocking {
    val now = System.currentTimeMillis()
    graph.lastFixStore.record(LastFix(43.8, 11.2, now, accuracyMeters = 25.0))
    val forecast = ForecastBundle(ProviderRegistry.OPEN_METEO, now, 43.8, 11.2, emptyList(), elevationMeters = 59.0)
    graph.nowcastUseCase.evaluate(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), forecast), now)
    assertEquals(listOf(GroundPoint(43.8, 11.2, 59.0, 25.0, seenAtMillis = now)), graph.barometerBaselineStore.current().grounds)
  }

  /** L'app vera, senza avviarla: la domanda che fanno i widget. */
  @Test fun iWidgetNonChiamanoQuiUnaPosizioneScaduta() = runBlocking {
    whileOpen()
    val real = FluidWeatherApp()
    ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(real, app)
    FluidWeatherApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(real, graph)
    graph.lastFixStore.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 4 * hour))
    assertNull(real.widgetGps())
    graph.lastFixStore.record(LastFix(43.8, 11.2, System.currentTimeMillis() - hour))
    assertNotNull(real.widgetGps())
    // In viaggio: la posizione del giro di dodici minuti fa e' gia' superata, ma il giro dopo deve ancora venire.
    val now = System.currentTimeMillis()
    graph.latestActivityStore.store(LatestActivity(ActivityKind.IN_VEHICLE, 85, now - 12 * 60_000L), inTransit = true)
    assertNull(real.widgetGps())
    graph.notificationLedgerStore.update { it.copy(lastCycleAtMillis = now - 12 * 60_000L, lastCyclePlaceKey = WeatherSnapshot.GPS_KEY) }
    assertNotNull("un ridisegno fra due giri non salta altrove", real.widgetGps())
    assertNotNull("ne' nella galleria", widgetShowcaseDependencies(graph, app).widgetGps())
    graph.notificationLedgerStore.update { it.copy(lastCycleAtMillis = now - 40 * 60_000L) }
    assertNull("i giri si sono fermati", real.widgetGps())
    graph.notificationLedgerStore.update { it.copy(lastCycleAtMillis = now, lastCyclePlaceKey = "place-7") }
    assertNull("il giro parla gia' di un altro posto", real.widgetGps())
    graph.notificationLedgerStore.update { it.copy(lastCyclePlaceKey = WeatherSnapshot.GPS_KEY) }
    shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    assertNull("permesso tolto", real.widgetGps())
    graph.latestActivityStore.clear()
    assertEquals(app.packageName, real.packageName)
  }
}
