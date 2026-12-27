package dev.pampa.fluidweather.navigation

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.OnConfigurationChangedProvider
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.ui.rememberPampaAccountMenuAction
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHome
import dev.antigravity.fluidengine.aiui.aria.fluidAskAriaPage
import dev.antigravity.fluidengine.aiui.aria.rememberFluidAskAriaState
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsDataPage
import dev.antigravity.fluidengine.feedback.LocalFluidFeedback
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHealthPage
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeFeature
import dev.antigravity.fluidengine.ui.fluid.FluidWelcomeSheet
import dev.antigravity.fluidengine.ui.fluid.LocalFluidFirstUseMemory
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Map
import dev.antigravity.fluidengine.ui.fluid.icons.Share
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.antigravity.fluidengine.ui.fluid.lab.FluidLabPage
import dev.antigravity.fluidengine.ui.fluid.rememberFluidWelcomeState
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.page.FluidBackSwipe
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.BuildConfig
import dev.pampa.fluidweather.DamagedKeysOnPageEffect
import dev.pampa.fluidweather.MainActivity
import dev.pampa.fluidweather.account.HomeForecastShareHost
import dev.pampa.fluidweather.account.SaveSharedPlaceOutcome
import dev.pampa.fluidweather.account.ShareForecastRequest
import dev.pampa.fluidweather.account.rememberHomeSharedForecastsUi
import dev.pampa.fluidweather.account.rememberHomeSharedPlaces
import dev.pampa.fluidweather.core.data.ProviderKeysStatus
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.feature.home.HomeSharedPlacesSlot
import dev.pampa.fluidweather.feature.home.PAMPA_PLACE_DEDUP_KM
import kotlinx.coroutines.Dispatchers
import dev.pampa.fluidweather.core.weather.RainNorms
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.lab.WeatherLabPages
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.core.ai.AriaPageBuilder
import dev.pampa.fluidweather.core.ai.AriaPageSnapshot
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRuntime
import dev.pampa.fluidweather.feature.appwidget.RainQuickTileCard
import dev.pampa.fluidweather.feature.appwidget.WidgetShowcaseDependencies
import dev.pampa.fluidweather.feature.appwidget.WidgetShowcaseScreen
import dev.pampa.fluidweather.feature.benchmark.BenchmarkDependencies
import dev.pampa.fluidweather.feature.benchmark.BenchmarkSheet
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.WidgetPlaceTarget
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.feature.assistant.AiSettingsDependencies
import dev.pampa.fluidweather.feature.assistant.AiSettingsScreen
import dev.pampa.fluidweather.feature.assistant.AriaAskOverlay
import dev.pampa.fluidweather.feature.assistant.rememberAriaUnavailable
import dev.pampa.fluidweather.feature.home.HomeAriaContext
import dev.pampa.fluidweather.feature.home.HomeAssistantSlot
import dev.pampa.fluidweather.feature.home.HomeBarHeight
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import dev.pampa.fluidweather.feature.home.HomeDependencies
import dev.pampa.fluidweather.feature.home.HomeScreen
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.WeatherBriefFormatter
import dev.pampa.fluidweather.strings.dataAgeLabel
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.feature.radar.RadarScreen
import dev.pampa.fluidweather.feature.report.ReportDependencies
import dev.pampa.fluidweather.feature.report.ReportSheet
import dev.pampa.fluidweather.feature.settings.AboutDependencies
import dev.pampa.fluidweather.feature.settings.AboutScreen
import dev.pampa.fluidweather.feature.settings.AppearanceDependencies
import dev.pampa.fluidweather.feature.settings.AppearanceScreen
import dev.pampa.fluidweather.feature.settings.DataPrivacyDependencies
import dev.pampa.fluidweather.feature.settings.DataPrivacyScreen
import dev.pampa.fluidweather.feature.settings.DiagnosticsDependencies
import dev.pampa.fluidweather.feature.settings.DiagnosticsScreen
import dev.pampa.fluidweather.feature.settings.EngineAccuracyDependencies
import dev.pampa.fluidweather.feature.settings.HapticsLabDependencies
import dev.pampa.fluidweather.feature.settings.HapticsLabScreen
import dev.pampa.fluidweather.feature.settings.EngineAccuracyScreen
import dev.pampa.fluidweather.feature.settings.NotificationsDependencies
import dev.pampa.fluidweather.feature.settings.NotificationsSettingsScreen
import dev.pampa.fluidweather.feature.settings.OnboardingDependencies
import dev.pampa.fluidweather.feature.settings.OnboardingScreen
import dev.pampa.fluidweather.feature.settings.ProvidersDependencies
import dev.pampa.fluidweather.feature.settings.ProvidersScreen
import dev.pampa.fluidweather.feature.settings.SettingsScreen
import dev.pampa.fluidweather.feature.settings.RoutineWindowsScreen
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalLocale
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.ui.LocalLocationFacts
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.core.ui.LocationFacts
import dev.pampa.fluidweather.feature.settings.UnitsDependencies
import dev.pampa.fluidweather.feature.settings.UnitsScreen
import dev.pampa.fluidweather.Release

/**
 * Le rotte laterali. Benchmark e Segnalazione NON sono rotte: sono fogli neri che salgono dal
 * basso sopra la home (decisione del 2026-09-02), quindi vivono come stato della home.
 */
internal object Routes {
  const val Onboarding = "onboarding"
  const val Home = "home"
  const val Radar = "radar"
  const val Settings = "settings"
  const val Routines = "settings/routines"
  const val Engine = "settings/engine"
  const val Providers = "settings/providers"
  const val Ai = "settings/ai"
  const val Notifications = "settings/notifications"
  const val NotificationHealth = "settings/notifications/health"
  const val Appearance = "settings/appearance"
  const val WidgetShowcase = "settings/widget"
  const val Units = "settings/units"
  const val Diagnostics = "settings/diagnostics"
  const val Haptics = "settings/diagnostics/haptics"
  const val Data = "settings/data"
  const val AppDiagnostics = "settings/data/diagnostics"
  const val Lab = "settings/lab"
  const val About = "settings/about"
}

/**
 * Apre una pagina chiesta da fuori (link, scorciatoia, notifica). Il primo avvio non si salta: finche' non e' finito il
 * collegamento non apre niente. Se la pagina c'e' gia' si torna a lei, cosi' dieci tocchi non impilano dieci copie.
 */
internal fun NavController.openFromOutside(route: String) {
  val current = currentDestination?.route
  val firstRun = current == Routes.Onboarding && previousBackStackEntry == null
  if (firstRun || current == route) return
  if (!popBackStack(route, inclusive = false)) navigate(route)
}

/**
 * La versione di cui parla il foglio delle novita', che si vede una volta sola. Si cambia insieme ai suoi testi
 * (`welcome_feat_*`): con la versione dell'app, una correzione come la 2.2.1 lo riaprirebbe a chi l'ha gia' letto.
 */
private const val WHATS_NEW_VERSION = "2.2.0"

/**
 * Le pagine sono quelle dell'engine (`FluidNavHost`): opache e da destra, la pagina sotto che
 * arretra di un terzo, e il back che segue la posizione vera del dito invece di correre davanti.
 * Le quattro transizioni a mano che stavano qui (e la parallasse del 25%) non servono piu'.
 *
 * Le pagine piene di gesti propri (la mappa del radar, il pager dell'onboarding, il laboratorio
 * dell'aptica) prendono `FluidBackSwipe.EdgeOnly`: il back parte dal bordo e il resto della
 * pagina resta suo.
 */
@Composable
fun FluidWeatherNavHost(
  graph: AppGraph,
  startAtOnboarding: Boolean,
  /** Cosa chiede chi arriva da fuori: il widget di sistema, l'assistente federato, un link. */
  request: AppRequest? = null,
  /** Chiamata quando la richiesta e' stata servita: da li' in poi non deve piu' esistere. */
  onRequestConsumed: () -> Unit = {},
) {
  val navController = rememberNavController()
  // Le unita' dell'utente (fase 17), lette una volta qui e disponibili a ogni schermata.
  val units by graph.unitsStore.preferences.collectAsState(
    initial = UnitPreferences.forCountry(LocalLocale.current.platformLocale.country),
  )
  val places by graph.savedLocationsRepository.places.collectAsState(initial = emptyList())
  val pampaAccountOpen by graph.pampaAccountOpen.collectAsState()
  CompositionLocalProvider(
    LocalPampaAccountOpen provides pampaAccountOpen,
    LocalUnits provides units,
    LocalLocationFacts provides LocationFacts(savedPlace = places.any { !it.isGps }, barometer = graph.barometer.isAvailable),
    LocalFluidFirstUseMemory provides graph.firstUseStore,
  ) {
    FluidWeatherRoutes(graph, navController, startAtOnboarding, request, onRequestConsumed)
  }
}

/** Il salvataggio di una segnalazione vive quanto l'app: il foglio, e la Home con lui, si possono chiudere prima. */
internal fun reportDependencies(graph: AppGraph) = ReportDependencies(
  observations = graph.observationRepository,
  locationProvider = graph.locationProvider,
  saveScope = graph.applicationScope,
)

/** La galleria mostra i widget veri: stessi dati, e la stessa regola per dire «qui» ([AppGraph.widgetGps]). */
internal fun widgetShowcaseDependencies(graph: AppGraph, context: Context) = WidgetShowcaseDependencies(
  engineSettings = graph.engineSettingsStore.settings,
  appearanceStore = graph.appearanceSettingsStore,
  weatherAccent = graph.weatherAccent,
  snapshotStore = graph.weatherSnapshotStore,
  savedLocations = graph.savedLocationsRepository,
  nowcastHistory = graph.nowcastHistoryStore,
  cachedWeatherBriefs = graph.weatherBriefService,
  widgetGps = { graph.widgetGps() },
  mainActivity = ComponentName(context, MainActivity::class.java),
  // Ondata 2c-3 · La famiglia Widget 4.0 legge radar e barometro in cache dallo stesso runtime del widget.
  familyRuntime = context.applicationContext as? AppWidgetRuntime,
)

@Composable
private fun FluidWeatherRoutes(
  graph: AppGraph,
  navController: androidx.navigation.NavHostController,
  startAtOnboarding: Boolean,
  request: AppRequest?,
  onRequestConsumed: () -> Unit,
) {
  // Le richieste che sono ROTTE si servono qui, dove c'e' il `NavController`. Le altre due
  // (benchmark e segnalazione) non sono rotte ma fogli neri, e le serve la home che ne possiede
  // lo stato; una tessera pretende comunque di passare dalla home, quindi se siamo altrove si
  // torna li' prima — un tocco sul widget mentre l'app e' aperta sulle Impostazioni non deve
  // limitarsi a portare avanti le Impostazioni.
  var homeRequestNonce by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(request) {
    val destination = request?.destination ?: run {
      homeRequestNonce = null
      return@LaunchedEffect
    }
    if (destination !is AppDestination.Home) homeRequestNonce = null
    when (destination) {
      is AppDestination.Home -> {
        val placeId = try {
          WidgetPlaceTarget.resolve(destination.placeId, graph.savedLocationsRepository.places.first())
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          dev.pampa.fluidweather.core.model.Place.GPS_ID
        }
        ensureActive()
        placeId?.let(graph.selectedPlaceStore::select)
        homeRequestNonce = request?.nonce
        if (navController.currentDestination?.route != Routes.Home) {
          navController.popBackStack(Routes.Home, inclusive = false)
        }
      }
      is AppDestination.Widget ->
        if (navController.currentDestination?.route != Routes.Home) {
          navController.popBackStack(Routes.Home, inclusive = false)
        }
      is AppDestination.Screen -> when (destination.screen) {
        AppScreen.RADAR -> { navController.openFromOutside(Routes.Radar); onRequestConsumed() }
        AppScreen.SETTINGS -> { navController.openFromOutside(Routes.Settings); onRequestConsumed() }
        AppScreen.AI_SETTINGS -> { navController.openFromOutside(Routes.Ai); onRequestConsumed() }
        AppScreen.ENGINE -> { navController.openFromOutside(Routes.Engine); onRequestConsumed() }
        AppScreen.BENCHMARK, AppScreen.REPORT ->
          // Benchmark e Segnalazione vivono nell'host della Home: se l'utente e' su Radar o
          // Impostazioni torniamo prima alla Home cosi' il foglio non si apre nascosto sotto.
          if (navController.currentDestination?.route != Routes.Home) {
            navController.popBackStack(Routes.Home, inclusive = false)
          }
      }
    }
  }
  val currentBackStackEntry by navController.currentBackStackEntryAsState()
  val currentRoute = currentBackStackEntry?.destination?.route
  val darkSkyFront = currentRoute == null || currentRoute == Routes.Home || currentRoute == Routes.Onboarding
  DarkSkySystemBarsEffect(
    active = darkSkyFront,
    rootIsDark = LocalFluidSurfaceSide.current ?: isSystemInDarkTheme(),
  )

  FluidNavHost(
    navController = navController,
    startDestination = if (startAtOnboarding) Routes.Onboarding else Routes.Home,
  ) {
    composable(Routes.Onboarding, backSwipe = FluidBackSwipe.EdgeOnly) {
      val deps = remember(graph) {
        OnboardingDependencies(
          appearanceStore = graph.appearanceSettingsStore,
          samplingSettings = graph.samplingSettingsStore,
          scheduler = graph.samplingScheduler,
          activityRecognizer = graph.activityRecognizer,
          onboardingStore = graph.onboardingStore,
          calibrationController = graph.calibrationController,
          assistant = graph.aiAssistant,
          barometerAvailable = graph.barometer.isAvailable,
          backup = graph.backupService,
        )
      }
      // Con una pagina sotto e' «Rivedi introduzione», non il primo avvio: si torna da dove si e' venuti.
      val review = remember { navController.previousBackStackEntry != null }
      OnboardingScreen(
        deps = deps,
        review = review,
        onFinished = {
          if (review) {
            navController.popBackStack(Routes.Onboarding, inclusive = true)
          } else {
            navController.navigate(Routes.Home) {
              popUpTo(Routes.Onboarding) { inclusive = true }
            }
          }
        },
      )
    }
    composable(Routes.Home) {
      // Con le pagine dell'engine la home resta composta sotto le altre: il cielo e le due
      // registrazioni di vetro a schermo intero devono fermarsi finche' c'e' una pagina sopra.
      val coveredByPage = isCovered
      val homeDeps = remember(graph) { homeDependencies(graph) }
      // Ondata 2c-4a · Le funzioni «Per te» accese nel Laboratorio: la Home le mostra subito, senza riavvio.
      val labPages by remember(graph) { WeatherLabPages.enabled(graph.lab) }
        .collectAsState(initial = remember(graph) { WeatherLabPages.enabledNow(graph.lab) })
      var benchmarkOpen by rememberSaveable { mutableStateOf(false) }
      var reportOpen by rememberSaveable { mutableStateOf(false) }
      // Parte da null e la richiesta arriva dall'effetto, non dal valore iniziale: inizializzarla
      // con la richiesta significava riaprire da sola la stessa pagina ogni volta che la home
      // veniva ricomposta (Radar e indietro basta). Chi consuma la richiesta la spegne anche in
      // `MainActivity`, cosi' la ricomposizione successiva non ha piu' niente da leggere.
      var requestedWidget by remember { mutableStateOf<HomeWidget?>(null) }
      var requestedWidgetPlaceId by remember { mutableStateOf<Long?>(null) }
      var requestedWidgetNonce by remember { mutableStateOf(0L) }
      LaunchedEffect(request) {
        when (val destination = request?.destination) {
          is AppDestination.Home -> {
            requestedWidget = null
            requestedWidgetPlaceId = null
          }
          is AppDestination.Widget -> {
            requestedWidgetPlaceId = destination.placeId
            requestedWidgetNonce = request?.nonce ?: 0L
            requestedWidget = destination.widget
          }
          is AppDestination.Screen -> when (destination.screen) {
            AppScreen.BENCHMARK -> { benchmarkOpen = true; onRequestConsumed() }
            AppScreen.REPORT -> { reportOpen = true; onRequestConsumed() }
            else -> Unit
          }
          null -> Unit
        }
      }
      // «Chiedi ad Aria» 4.0 (D-01 PampAI-first): la Perla nella barra, la superficie sopra la Home.
      val assistant = graph.aiAssistant
      val remoteEnabled by assistant.remoteEnabled.collectAsState(initial = true)
      val ariaStatus by assistant.session.status.collectAsState()
      val ariaState = rememberFluidAskAriaState()
      var installHintText by remember { mutableStateOf<String?>(null) }
      val ariaUnavailable = rememberAriaUnavailable(
        assistant = assistant,
        status = ariaStatus,
        onInstallHint = { installHintText = it },
      )
      val density = LocalDensity.current
      val ariaExtraBottom = if (ariaState.isOpen) {
        with(density) { ariaState.occupiedHeightPx.toDp() }
      } else {
        0.dp
      }
      LaunchedEffect(benchmarkOpen, reportOpen, requestedWidget) {
        if (benchmarkOpen || reportOpen || requestedWidget != null) {
          ariaState.onPageInteraction()
        }
      }
      LaunchedEffect(remoteEnabled) {
        if (!remoteEnabled) {
          if (ariaState.isOpen) ariaState.close()
          assistant.session.clear()
        }
      }
      val benchmarkDeps = remember(graph) {
        BenchmarkDependencies(
          verificationStore = graph.verificationStore,
          fusionSettings = graph.fusionSettingsStore,
          snapshotStore = graph.weatherSnapshotStore,
          rainEventStore = graph.rainEventStore,
          barometerAvailable = graph.barometer.isAvailable,
        )
      }
      val reportDeps = remember(graph) { reportDependencies(graph) }
      var shareRequest by remember { mutableStateOf<ShareForecastRequest?>(null) }
      val accountOpen = LocalPampaAccountOpen.current
      val accountMenuAction = if (accountOpen) rememberPampaAccountMenuAction() else null
      // Con l'account chiuso niente «Usa i luoghi Pampa», sezione condivisa e tasto per salvarne uno: lo slot resta vuoto.
      val sharedPlaces = if (accountOpen) {
        rememberHomeSharedPlaces(graph.wipeGuard, graph.remoteWipeEpoch)
      } else {
        HomeSharedPlacesSlot()
      }
      val homeContext = LocalContext.current
      val sharedForecastsUi = rememberHomeSharedForecastsUi(
        store = graph.sharedForecasts,
        wipeGuard = graph.wipeGuard,
        remoteWipeEpoch = graph.remoteWipeEpoch,
        onSavePlace = { saved ->
          val expectedGen = graph.wipeGuard.snapshotGeneration()
          val expectedAccount = (PampaAccount.state(homeContext).value as? AccountState.SignedIn)
            ?.profile?.id?.takeIf { it.isNotBlank() }
          try {
            val existing = graph.savedLocationsRepository.places.first()
            val alreadyNearby = existing.any {
              !it.isGps && (
                it.id == saved.id ||
                  haversineKm(it.latitude, it.longitude, saved.latitude, saved.longitude) <= PAMPA_PLACE_DEDUP_KM
                )
            }
            if (alreadyNearby) {
              SaveSharedPlaceOutcome.ALREADY_PRESENT
            } else {
              val savedOk = graph.savedLocationsRepository.save(
                place = saved,
                expectedWipeGeneration = expectedGen,
                validateInsideGuard = {
                  val liveAccount = (PampaAccount.state(homeContext).value as? AccountState.SignedIn)
                    ?.profile?.id?.takeIf { it.isNotBlank() }
                  liveAccount == expectedAccount
                },
              )
              if (savedOk) SaveSharedPlaceOutcome.SAVED else SaveSharedPlaceOutcome.FAILED
            }
          } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
          } catch (_: Exception) {
            SaveSharedPlaceOutcome.FAILED
          }
        },
      )
      val welcomeState = rememberFluidWelcomeState(
        versionName = WHATS_NEW_VERSION,
        hasNews = true,
        hasWelcome = false,
        suppressed = request != null,
        busy = coveredByPage || benchmarkOpen || reportOpen || shareRequest != null || accountOpen && sharedForecastsUi.hasOpenSheet,
      )
      val fallbackPlaceName = stringResource(R.string.place_my_location)
      HomeScreen(
        deps = homeDeps,
        labPages = labPages,
        onOpenRadar = { navController.navigate(Routes.Radar) },
        onOpenBenchmark = { benchmarkOpen = true },
        onOpenSettings = { navController.navigate(Routes.Settings) },
        onOpenRoutines = { navController.navigate(Routes.Routines) },
        onOpenAiSettings = { navController.navigate(Routes.Ai) },
        onOpenReport = { reportOpen = true },
        sharedPlaces = sharedPlaces,
        accountMenuAction = accountMenuAction,
        onShareForecast = { state, place ->
          val label = if (place.isGps) state.locationName ?: fallbackPlaceName else place.name
          shareRequest = ShareForecastRequest(state = state, place = place, resolvedName = label)
        },
        sharedWithYou = if (accountOpen && sharedForecastsUi.visibleItems.isNotEmpty()) {
          { sharedForecastsUi.gridSection() }
        } else {
          null
        },
        assistant = HomeAssistantSlot(
          visible = remoteEnabled,
          active = remoteEnabled && ariaState.isOpen,
          pageModifier = if (remoteEnabled) Modifier.fluidAskAriaPage(ariaState) else Modifier,
          extraBottomPadding = if (remoteEnabled) ariaExtraBottom else 0.dp,
          onAskFromSummary = if (remoteEnabled) {
            { if (!ariaState.isOpen) ariaState.onHome() }
          } else {
            null
          },
          barButton = { backdrop, modifier ->
            FluidAskAriaHome(
              state = ariaState,
              backdrop = backdrop,
              size = HomeBarHeight,
              markSize = 26.dp,
              unavailable = ariaUnavailable,
              modifier = modifier,
            )
          },
        ),
        requestedWidget = requestedWidget,
        requestedWidgetPlaceId = requestedWidgetPlaceId,
        requestedWidgetNonce = requestedWidgetNonce,
        homeRequestNonce = homeRequestNonce,
        onHomeRequestConsumed = { nonce ->
          if (homeRequestNonce == nonce) homeRequestNonce = null
          if (request?.nonce == nonce && request.destination is AppDestination.Home) onRequestConsumed()
        },
        onWidgetConsumed = { requestedWidget = null; requestedWidgetPlaceId = null; onRequestConsumed() },
        coveredByPage = coveredByPage || welcomeState.isShowing,
        externalSheetKey = when {
          benchmarkOpen -> "benchmark"
          reportOpen -> "report"
          shareRequest != null -> "share"
          accountOpen && sharedForecastsUi.hasOpenSheet -> "shared-with-you"
          else -> null
        },
        sheets = { onDetentChange ->
          // Benchmark e Segnalazione vivono dentro l'host di vetro della Home (D-04):
          // rifrangono il cielo a detent Medium e sfumano in scuro opaco a Large.
          BenchmarkSheet(
            open = benchmarkOpen,
            deps = benchmarkDeps,
            onDetentChange = onDetentChange,
            onDismiss = { benchmarkOpen = false },
          )
          ReportSheet(
            open = reportOpen,
            deps = reportDeps,
            onDetentChange = onDetentChange,
            onDismiss = { reportOpen = false },
          )
          HomeForecastShareHost(
            request = shareRequest,
            wipeGuard = graph.wipeGuard,
            remoteWipeEpoch = graph.remoteWipeEpoch,
            onDismiss = { shareRequest = null },
          )
          if (accountOpen) sharedForecastsUi.overlaySheets()
          FluidWelcomeSheet(
            visible = welcomeState.isShowing,
            onFinish = { welcomeState.dismiss() },
            title = stringResource(R.string.welcome_whats_new_title),
            features = listOf(
              FluidWelcomeFeature(
                icon = FluidIcons.WbSunny,
                title = stringResource(R.string.welcome_feat_sky_title),
                text = stringResource(R.string.welcome_feat_sky_text),
              ),
              FluidWelcomeFeature(
                icon = FluidIcons.Map,
                title = stringResource(R.string.welcome_feat_radar_title),
                text = stringResource(R.string.welcome_feat_radar_text),
              ),
              FluidWelcomeFeature(
                icon = FluidIcons.AutoAwesome,
                title = stringResource(R.string.welcome_feat_home_title),
                text = stringResource(R.string.welcome_feat_home_text),
              ),
              FluidWelcomeFeature(
                icon = FluidIcons.Share,
                title = stringResource(if (accountOpen) R.string.welcome_feat_pampa_title else R.string.welcome_feat_share_title),
                text = stringResource(if (accountOpen) R.string.welcome_feat_pampa_text else R.string.welcome_feat_share_text),
              ),
            ),
          )
        },
        overlay = { chrome, ariaContext ->
          if (remoteEnabled) {
            val (ariaPageTitle, ariaPageProvider) = rememberHomeAriaPageProvider(
              ctx = ariaContext,
              benchmarkOpen = benchmarkOpen,
              reportOpen = reportOpen,
            )
            AriaAskOverlay(
              assistant = assistant,
              ariaState = ariaState,
              pageTitle = ariaPageTitle,
              pageProvider = ariaPageProvider,
              backdrop = chrome,
              bottomBarClearance = HomeBarHeight + 18.dp,
              installHintText = installHintText,
              onDismissInstallHint = { installHintText = null },
              // R36 · FW-07: «Continua in PampAI» senza Store o con un rifiuto di PampAI lo dice nello stesso foglio.
              onInstallHint = { installHintText = it },
            )
          }
        },
      )
    }
    composable(Routes.Radar, backSwipe = FluidBackSwipe.EdgeOnly) {
      RadarScreen(deps = remember(graph) { graph.radarDependencies() }, onBack = { navController.popBackStack() })
    }
    composable(Routes.Settings) {
      val keysStatus by graph.providerKeysStore.status.collectAsState(initial = ProviderKeysStatus.Ready)
      SettingsScreen(
        onBack = { navController.popBackStack() },
        onOpenRoutines = { navController.navigate(Routes.Routines) },
        onOpenEngine = { navController.navigate(Routes.Engine) },
        onOpenProviders = { navController.navigate(Routes.Providers) },
        onOpenAi = { navController.navigate(Routes.Ai) },
        onOpenNotifications = { navController.navigate(Routes.Notifications) },
        onOpenAppearance = { navController.navigate(Routes.Appearance) },
        onOpenWidget = { navController.navigate(Routes.WidgetShowcase) },
        onOpenUnits = { navController.navigate(Routes.Units) },
        onOpenDiagnostics = { navController.navigate(Routes.Diagnostics) },
        onOpenData = { navController.navigate(Routes.Data) },
        onOpenAbout = { navController.navigate(Routes.About) },
        sync = graph.syncService,
        lab = graph.lab,
        onOpenLab = { navController.navigate(Routes.Lab) },
        // Ondata 2c-3 · Il riquadro «Pioggia» delle Impostazioni rapide (FluidQuickTileCard dell'engine).
        quickSettings = { RainQuickTileCard() },
        watch = graph.watch?.let { watch -> @Composable { watch.SettingsRow() } },
        providerKeysTrouble = keysStatus != ProviderKeysStatus.Ready,
      )
    }
    composable(Routes.Routines) {
      RoutineWindowsScreen(store = graph.routineWindowStore, onBack = { navController.popBackStack() })
    }
    composable(Routes.Engine) {
      val deps = remember(graph) {
        EngineAccuracyDependencies(
          samplingSettings = graph.samplingSettingsStore,
          scheduler = graph.samplingScheduler,
          calibrationStore = graph.calibrationStore,
          calibrationController = graph.calibrationController,
          pressureRepository = graph.pressureRepository,
          nowcast = graph.nowcastUseCase,
          learningStore = graph.learningStore,
          learningRepository = graph.learningRepository,
          // Il livello dell'ultima istantanea del posto del telefono: niente fix nuovo per una riga di sola lettura.
          currentTier = {
            graph.nowcastUseCase.currentTier(
              graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY),
              System.currentTimeMillis(),
            )
          },
          barometerAvailable = graph.barometer.isAvailable,
        )
      }
      EngineAccuracyScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Providers) {
      val deps = remember(graph) {
        ProvidersDependencies(providerKeys = graph.providerKeysStore, fusionSettings = graph.fusionSettingsStore)
      }
      DamagedKeysOnPageEffect(graph)
      ProvidersScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Ai) {
      val deps = remember(graph) {
        AiSettingsDependencies(assistant = graph.aiAssistant, onOpenDiagnostics = { navController.navigate(Routes.Diagnostics) })
      }
      AiSettingsScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Notifications) {
      val deps = remember(graph) {
        NotificationsDependencies(
          settingsStore = graph.notificationSettingsStore,
          ledgerStore = graph.notificationLedgerStore,
          notifier = graph.systemNotifier,
          onSettingsChanged = { graph.rescheduleDailySummary() },
          // Nell'ambito dell'app: chi esce dalla pagina a meta' giro interromperebbe la nota di cio' che e' gia' stato avvisato.
          runCycleNow = { graph.applicationScope.async { graph.backgroundCycle.run(CycleTrigger.MANUAL).note }.await() },
        )
      }
      NotificationsSettingsScreen(
        deps = deps,
        onBack = { navController.popBackStack() },
        onOpenHealth = { navController.navigate(Routes.NotificationHealth) },
      )
    }
    composable(Routes.NotificationHealth) {
      val context = LocalContext.current
      val center = remember(context) { FluidNotify.get(context).center }
      FluidNotificationHealthPage(
        center = center,
        onBack = { navController.popBackStack() },
      )
    }
    composable(Routes.Appearance) {
      val deps = remember(graph) {
        AppearanceDependencies(engineSettings = graph.engineSettingsStore, appearanceStore = graph.appearanceSettingsStore)
      }
      AppearanceScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.WidgetShowcase) {
      val context = LocalContext.current
      val deps = remember(graph, context) { widgetShowcaseDependencies(graph, context) }
      WidgetShowcaseScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Units) {
      val deps = remember(graph) { UnitsDependencies(unitsStore = graph.unitsStore) }
      UnitsScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Diagnostics) {
      val deps = remember(graph) {
        DiagnosticsDependencies(
          barometer = graph.barometer,
          settingsStore = graph.samplingSettingsStore,
          repository = graph.pressureRepository,
          burstController = graph.manualBurstController,
          scheduler = graph.samplingScheduler,
          samplingHealth = graph.samplingHealth,
          activityRecognizer = graph.activityRecognizer,
          nowcast = graph.nowcastUseCase,
          fusionCoordinator = graph.fusionCoordinator,
          locationProvider = graph.locationProvider,
          assistant = graph.aiAssistant,
          crashLog = graph.crashLog,
          lastFixStore = graph.lastFixStore,
          ledgerStore = graph.notificationLedgerStore,
          savedLocations = graph.savedLocationsRepository,
        )
      }
      DiagnosticsScreen(
        deps = deps,
        onBack = { navController.popBackStack() },
        onOpenHaptics = { navController.navigate(Routes.Haptics) },
      )
    }

    composable(Routes.Haptics, backSwipe = FluidBackSwipe.EdgeOnly) {
      val deps = remember(graph) { HapticsLabDependencies(engineSettings = graph.engineSettingsStore) }
      HapticsLabScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.Data) {
      val hasAppDiagnostics = FluidDiagnostics.get() != null
      val deps = remember(graph, hasAppDiagnostics) {
        DataPrivacyDependencies(
          pressureRepository = graph.pressureRepository,
          verificationStore = graph.verificationStore,
          observations = graph.observationRepository,
          rainEventStore = graph.rainEventStore,
          learningRepository = graph.learningRepository,
          wipeAll = { graph.wipeAllData() },
          backup = graph.backupService,
          sync = graph.syncService,
          onOpenAppDiagnostics = if (hasAppDiagnostics) {
            { navController.navigate(Routes.AppDiagnostics) }
          } else {
            null
          },
          watch = graph.watch != null,
        )
      }
      DataPrivacyScreen(deps = deps, onBack = { navController.popBackStack() })
    }
    composable(Routes.AppDiagnostics) {
      val diagnostics = FluidDiagnostics.get()
      if (diagnostics != null) {
        FluidDiagnosticsDataPage(
          diagnostics = diagnostics,
          onBack = { navController.popBackStack() },
        )
      }
    }
    composable(Routes.Lab) {
      val feedback = LocalFluidFeedback.current
      FluidLabPage(
        lab = graph.lab,
        onBack = { navController.popBackStack() },
        onReportProblem = feedback?.let { fb -> { fb.open() } },
      )
    }
    composable(Routes.About) {
      val deps = remember(graph) {
        AboutDependencies(
          appVersion = BuildConfig.VERSION_NAME,
          repositoryUrl = Release.REPOSITORY_URL,
          onReviewOnboarding = { navController.navigate(Routes.Onboarding) },
          updates = graph.updateDependencies(),
        )
      }
      AboutScreen(deps = deps, onBack = { navController.popBackStack() }, watch = graph.watch != null)
    }
  }
}

/** Di che cosa vive la Home in produzione: anche le prove trasversali partono da qui. */
internal fun homeDependencies(graph: AppGraph): HomeDependencies = HomeDependencies(
  snapshotRefresher = graph.snapshotRefresher,
  snapshotStore = graph.weatherSnapshotStore,
  weatherBriefService = graph.weatherBriefService,
  weatherSummaryGateway = graph.weatherSummaryService,
  routineWindowStore = graph.routineWindowStore,
  dataGeneration = graph.wipeGuard::generation,
  samplingSettings = graph.samplingSettingsStore,
  locationProvider = graph.locationProvider,
  pressureRepository = graph.pressureRepository,
  nowcastHistory = graph.nowcastHistoryStore,
  calibrationStore = graph.calibrationStore,
  calibrationController = graph.calibrationController,
  learningRepository = graph.learningRepository,
  learningStore = graph.learningStore,
  nowcast = graph.nowcastUseCase,
  airQualityClient = graph.airQualityClient,
  appearanceStore = graph.appearanceSettingsStore,
  layoutStore = graph.homeLayoutStore,
  savedLocations = graph.savedLocationsRepository,
  selectedPlaceStore = graph.selectedPlaceStore,
  geocodingClient = graph.geocodingClient,
  onWeatherAccent = { graph.weatherAccent.value = it },
  barometerAvailable = graph.barometer.isAvailable,
  alertsMemory = graph.homeAlertsMemory,
  fetchOfficialAlerts = { lat, lon, _ ->
    withContext(Dispatchers.Default) {
      if (!graph.notificationSettingsStore.current().officialAlerts) {
        CapResolution(emptyList(), coverage = AlertCoverage.OFF)
      } else {
        // Senza geocoder non si sa nemmeno il paese: e' «non verificabile», come nel ciclo in background.
        val ctx = graph.placeContextResolver.resolve(lat, lon)
        graph.officialAlertsClient.forPointResolved(lat, lon, ctx?.countryCode, ctx?.areaCandidates.orEmpty())
      }
    }
  },
  // Ondata 2c-4a · Il diario «Chi ci ha preso, per te»: i giudizi della classifica pioggia, dal database locale.
  rainVerificationsSince = { since -> graph.rainEventStore.verifications(ModelVersions.TAG, since) },
  // Ondata 2c-4a · La norma della pioggia: la climatologia della cella gia' su disco, mai la rete.
  rainNorm = { lat, lon, now, zone ->
    graph.localClimatology.cached(lat, lon)?.climatology?.let { climatology ->
      RainNorms.input(
        rateAt = { t -> climatology.rate(RainNorms.HOUR_WINDOW, t) },
        samples = climatology.samples(RainNorms.HOUR_WINDOW),
        nowMillis = now,
        zone = zone,
      )
    }
  },
)

/**
 * Espone il titolo leggero per `FluidComposerPagePill` e un provider live `() -> AiAssistPage`
 * che calcola `now = System.currentTimeMillis()`, `dataAgeLabel` e `rainSummary` al momento
 * effettivo dell'invio, del «Riprova» o dell'apertura di «Cosa vede Aria» (mai congelati).
 */
@Composable
private fun rememberHomeAriaPageProvider(
  ctx: HomeAriaContext,
  benchmarkOpen: Boolean,
  reportOpen: Boolean,
): Pair<String, () -> AiAssistPage> {
  val context = LocalContext.current
  val resources = context.resources
  val locale = LocalLocale.current.platformLocale
  val units = rememberUnitFormatter()
  val activeWidget = ctx.activeWidget
  val maxC = ctx.maxC
  val minC = ctx.minC
  val activeSheetTitle = when {
    benchmarkOpen -> stringResource(R.string.bench_title)
    reportOpen -> stringResource(R.string.report_title)
    activeWidget != null -> stringResource(activeWidget.titleRes)
    else -> null
  }
  val temperatureText = ctx.temperatureC?.let { units.degrees(it) }
  val conditionText = ctx.kind?.labelRes()?.let { stringResource(it) }
  val highLowText = if (maxC != null && minC != null) {
    stringResource(R.string.home_max_min, units.degrees(maxC), units.degrees(minC))
  } else {
    null
  }
  val nowcastLine = ctx.verdict?.takeIf { ctx.barometerApplies }?.let { verdict ->
    val level = stringResource(verdict.level.labelRes())
    val maxProb = verdict.windows.maxOfOrNull { (it.probability * 100.0).toInt() }
    if (maxProb != null) {
      "${stringResource(R.string.widget_nowcast)}: $level ($maxProb%)"
    } else {
      "${stringResource(R.string.widget_nowcast)}: $level"
    }
  }
  val airLine = ctx.airQuality?.let { aqi ->
    val band = stringResource(aqi.band.labelRes())
    "${stringResource(R.string.widget_air)}: AQI ${aqi.europeanAqi} ($band)"
  }
  val sunLine = ctx.sunTimesToday?.let { sun ->
    val parts = listOfNotNull(
      sun.sunriseMillis?.let { "${stringResource(R.string.sun_rise)} ${TimeFormats.time(it, ctx.zone)}" },
      sun.sunsetMillis?.let { "${stringResource(R.string.sun_set)} ${TimeFormats.time(it, ctx.zone)}" },
    )
    parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
  }
  val address = remember(ctx.placeId, activeWidget, benchmarkOpen, reportOpen) {
    val destination = when {
      benchmarkOpen -> AppDestination.Screen(AppScreen.BENCHMARK)
      reportOpen -> AppDestination.Screen(AppScreen.REPORT)
      activeWidget != null -> AppDestination.Widget(activeWidget, ctx.placeId)
      else -> AppDestination.Home(ctx.placeId)
    }
    AppDeepLink.ariaPageAddress(destination)
  }
  val pageTitle = remember(ctx.placeName, temperatureText) {
    listOfNotNull(ctx.placeName.trim().ifEmpty { "FluidWeather" }, temperatureText?.takeIf { it.isNotBlank() })
      .joinToString(" · ")
  }
  val provider = remember(
    ctx,
    units,
    locale,
    resources,
    temperatureText,
    activeSheetTitle,
    conditionText,
    highLowText,
    nowcastLine,
    airLine,
    sunLine,
    address,
  ) {
    {
      val now = System.currentTimeMillis()
      val rainSummary = ctx.brief?.let { brief ->
        WeatherBriefFormatter.document(resources, brief, ctx.placeName, units, locale, now)
          .facts
          .firstOrNull { it.id == "rain" }
          ?.text
      }
      AriaPageBuilder.build(
        AriaPageSnapshot(
          placeLabel = ctx.placeName,
          temperatureText = temperatureText,
          conditionText = conditionText,
          highLowText = highLowText,
          rainSummary = rainSummary,
          nowcastLine = nowcastLine,
          airQualityLine = airLine,
          sunLine = sunLine,
          activeSheetTitle = activeSheetTitle,
          dataAgeLine = dataAgeLabel(resources, ctx.dataAtMillis, now),
          pageAddress = address,
        ),
      )
    }
  }
  return pageTitle to provider
}

/**
 * Home e Onboarding hanno sempre il cielo scuro a tutto schermo, indipendentemente dal tema
 * dell'app (chiaro o scuro). Invece di tenere piu' `FluidTheme(systemBars = true)` annidati
 * che non ripristinano le barre quando vengono coperti, questo effetto le oscura solo mentre
 * Home o Onboarding sono la rotta attiva e ripristina subito il lato del tema radice all'uscita.
 */
@Composable
private fun DarkSkySystemBarsEffect(active: Boolean, rootIsDark: Boolean) {
  val view = LocalView.current
  val configuration = LocalConfiguration.current
  // Osserviamo anche il background del tema radice: quando cambia l'accento meteo su Home,
  // `FluidTheme` riavvia il proprio `SystemBarsAppearance` (keyed su `colors.background`) e
  // riscrive le barre; ri-eseguendo questo effetto subito dopo manteniamo le icone chiare sul cielo.
  val rootBackground = MaterialTheme.colorScheme.background
  val latestRootIsDark = rememberUpdatedState(rootIsDark)
  if (view.isInEditMode || !active) return
  DisposableEffect(view, configuration, rootIsDark, rootBackground) {
    val window = (view.context as? Activity)?.window
    val applyDark = Runnable {
      if (window == null) return@Runnable
      WindowCompat.getInsetsController(window, view).apply {
        isAppearanceLightStatusBars = false
        isAppearanceLightNavigationBars = false
      }
    }
    applyDark.run()
    val provider = view.context as? OnConfigurationChangedProvider
    val listener = Consumer<Configuration> { view.post(applyDark) }
    provider?.addOnConfigurationChangedListener(listener)
    view.post(applyDark)
    onDispose {
      provider?.removeOnConfigurationChangedListener(listener)
      view.removeCallbacks(applyDark)
    }
  }
  DisposableEffect(view) {
    onDispose {
      val window = (view.context as? Activity)?.window ?: return@onDispose
      val light = !latestRootIsDark.value
      WindowCompat.getInsetsController(window, view).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
      }
    }
  }
}
