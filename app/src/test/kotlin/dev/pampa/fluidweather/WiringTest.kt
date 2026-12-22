package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.settings.NotificationsDependencies
import dev.pampa.fluidweather.feature.settings.NotificationsSettingsScreen
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import java.time.Duration
import kotlinx.coroutines.cancel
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

  private fun whileOpen() = shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

  /** Il telefono non ha un geocoder: non si sa nemmeno il paese, e la Home lo deve dire. */
  @Test fun laHomeDiceQuandoLeAllerteNonSiPossonoVerificare() {
    whileOpen()
    runBlocking { graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true)) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    await("non verificabili") { shown(app.getString(R.string.home_official_alerts_unverified)) }
    assertTrue("in Europa si manda su MeteoAlarm", shown("meteoalarm.org"))
  }

  /** Chi ha gia' l'app non ripassa dal primo avvio: «Consenti sempre» lo trova in Home. */
  @Test fun laHomeProponeConsentiSempreAChiHaGiaLApp() {
    whileOpen()
    runBlocking { graph.savedLocationsRepository.save(Place(7, "Milano", null, 45.46, 9.19, "Europe/Rome")) }
    scene { FluidWeatherNavHost(graph, startAtOnboarding = false) }
    await("la proposta") {
      runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("home_always_location")) }.isSuccess
    }
    // Il testo sa che una localita' salvata c'e'.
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

  /** L'app vera, senza avviarla: la domanda che fanno i widget. */
  @Test fun iWidgetNonChiamanoQuiUnaPosizioneScaduta() = runBlocking {
    whileOpen()
    val real = FluidWeatherApp()
    ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }.invoke(real, app)
    FluidWeatherApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(real, graph)
    graph.lastFixStore.record(LastFix(43.8, 11.2, System.currentTimeMillis() - 4 * hour))
    assertFalse(real.gpsIsCurrent())
    graph.lastFixStore.record(LastFix(43.8, 11.2, System.currentTimeMillis() - hour))
    assertTrue(real.gpsIsCurrent())
    assertEquals(app.packageName, real.packageName)
  }
}
