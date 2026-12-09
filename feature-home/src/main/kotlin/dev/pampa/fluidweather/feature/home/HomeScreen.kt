package dev.pampa.fluidweather.feature.home

import kotlinx.coroutines.delay
import dev.pampa.fluidweather.strings.dataAgeLabel
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidNumericText
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.icons.CalendarMonth
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronRight
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GridView
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.Nightlight
import dev.antigravity.fluidengine.ui.fluid.icons.OpenInNew
import dev.antigravity.fluidengine.ui.fluid.icons.Schedule
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidPaneScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidGlassQualityScrollConnection
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.ui.HeaderCollapse
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberCombinedGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuHost
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AirQualityNow
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PlaceCycle
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.BlackSheetNote
import dev.pampa.fluidweather.core.ui.BlackSheetSectionTitle
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.GridReorder
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.SceneBudget
import dev.pampa.fluidweather.core.ui.SceneBudgetPolicy
import dev.pampa.fluidweather.core.ui.WidgetPlaceTarget
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.deviceGlassTier
import dev.pampa.fluidweather.core.ui.isPowerSaveActive
import dev.pampa.fluidweather.core.ui.toGlassCeiling
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.ZoneId
import kotlinx.coroutines.launch
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.windowLabelRes

/**
 * Fotografia del meteo attualmente visibile sulla Home (e dell'eventuale foglio aperto), esposta
 * all'overlay «Chiedi ad Aria» per costruire `AiAssistPage` senza accoppiare `feature-home` a
 * `engine-ai-bridge`.
 */
@Immutable
data class HomeAriaContext(
  val placeId: Long,
  val placeName: String,
  val temperatureC: Double?,
  val kind: WeatherKind?,
  val minC: Double?,
  val maxC: Double?,
  val brief: WeatherBrief?,
  val verdict: NowcastVerdict?,
  val barometerApplies: Boolean,
  val airQuality: AirQualityNow?,
  val sunTimesToday: SunTimes.Times?,
  val activeWidget: HomeWidget?,
  val dataAtMillis: Long?,
)

/**
 * La home: cielo a tutto schermo, testata compatta con risposta immediata, griglia di
 * tessere in vetro riordinabile a pressione lunga, barra flottante a tre isole. Qui comanda
 * il cielo: il sottoalbero e' sempre in tema scuro, qualunque cosa dica il sistema.
 */
@Composable
fun HomeScreen(
  deps: HomeDependencies,
  onOpenRadar: () -> Unit,
  onOpenBenchmark: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenReport: () -> Unit,
  onOpenRoutines: () -> Unit,
  onOpenAiSettings: () -> Unit,
  /** Lo slot «Chiedi ad Aria» nella barra e sulla griglia; null = niente goccia. */
  assistant: HomeAssistantSlot? = null,
  /** Luoghi condivisi da Pampa Store (`Places.ASK`) per il selettore localita'. */
  sharedPlaces: HomeSharedPlacesSlot = HomeSharedPlacesSlot(),
  /** Voce «Account Pampa» (`rememberPampaAccountMenuAction`) in testa al menu Home. */
  accountMenuAction: (() -> FluidContextAction)? = null,
  /** «Invia previsione» (`FluidShareSheet` + `PampaPeople`) dal menu Home. */
  onShareForecast: ((HomeUiState, Place) -> Unit)? = null,
  /** Sezione opzionale «Condivisi con te» (`FluidSharedWithYou`), vuota quando non ci sono invii. */
  sharedWithYou: (@Composable () -> Unit)? = null,
  /** Una pagina nera di widget chiesta da fuori (l'assistente, un chip): si apre e si consuma. */
  requestedWidget: HomeWidget? = null,
  requestedWidgetPlaceId: Long? = null,
  requestedWidgetNonce: Long = 0L,
  homeRequestNonce: Long? = null,
  onHomeRequestConsumed: (Long) -> Unit = {},
  onWidgetConsumed: () -> Unit = {},
  /**
   * Una pagina di navigazione (il radar, le impostazioni) copre la home: sotto non c'e' niente da
   * guardare, e il cielo con le registrazioni di vetro a schermo intero devono fermarsi.
   */
  coveredByPage: Boolean = false,
  /** Fogli di dettaglio esterni (Benchmark, Segnalazione) ospitati dentro l'host di vetro della Home. */
  externalSheetKey: Any? = null,
  sheets: @Composable (onDetentChange: (FluidSheetDetent) -> Unit) -> Unit = {},
  /** Cio' che sta sopra tutto («Chiedi ad Aria»), col backdrop della chrome e il contesto visibile. */
  overlay: @Composable BoxScope.(GlassBackdropState, HomeAriaContext) -> Unit = { _, _ -> },
  /**
   * Ondata 2c-4a · Le funzioni del Laboratorio accese (`FluidLab`, spente di serie): ognuna aggiunge la sua scheda in fondo
   * alla griglia. Vuoto = la Home di prima.
   */
  labPages: Set<HomeLabPage> = emptySet(),
) {
  val context = LocalContext.current
  val appearance by deps.appearanceStore.settings.collectAsState(initial = AppearanceSettings())
  val conditions by FluidDeviceConditions.state.collectAsState()
  val decorativeMotion = LocalFluidMotionPolicy.current.allowDecorativeMotion
  val deviceTier = remember { deviceGlassTier(context) }
  val sceneBudget = remember(appearance, deviceTier, conditions, decorativeMotion) {
    SceneBudgetPolicy.resolve(
      appearance = appearance,
      deviceTier = deviceTier,
      conditions = conditions,
      decorativeMotionAllowed = decorativeMotion,
      fallbackPowerSave = isPowerSaveActive(context),
    )
  }

  // La localita' che comanda la home: GPS o una salvata (fase 10).
  // Null distinguishes Room's first read from a genuinely empty saved-place repository.
  val loadedPlaces by deps.savedLocations.places.collectAsState(initial = null)
  val places = loadedPlaces ?: listOf(Place.gps())
  val selectedId by deps.selectedPlaceStore.selectedId.collectAsState(initial = Place.GPS_ID)
  val selectedPlace = places.firstOrNull { it.id == selectedId } ?: Place.gps()

  val widgetPlaceId = loadedPlaces?.let {
    WidgetPlaceTarget.resolve(requestedWidgetPlaceId, it)
  }
  LaunchedEffect(requestedWidget, requestedWidgetPlaceId, requestedWidgetNonce, widgetPlaceId) {
    if (requestedWidget != null && widgetPlaceId != null) deps.selectedPlaceStore.select(widgetPlaceId)
  }
  val widgetPlaceReady = requestedWidgetPlaceId == null ||
    (widgetPlaceId != null && selectedId == widgetPlaceId && selectedPlace.id == widgetPlaceId)

  val home = rememberHomeState(deps, selectedPlace, active = !coveredByPage)
  val state by home.state
  val haptics = rememberFluidHaptics()

  // La taratura parte dall'onboarding e finisce qui, minuti dopo, con l'utente che guarda altro:
  // il momento in cui il barometro diventa tarato e' l'unico che vale la pena far sentire.
  val calibrating = state.readiness?.calibrationRunning == true
  var wasCalibrating by remember { mutableStateOf(false) }
  LaunchedEffect(calibrating) {
    if (calibrating) {
      wasCalibrating = true
    } else if (wasCalibrating) {
      wasCalibrating = false
      haptics.play(FluidHapticEvent.Success)
    }
  }

  val baseSettings = LocalWeatherEngineSettings.current
  FluidTheme(
    settings = remember(baseSettings) {
      baseSettings.copy(
        themeMode = ThemeMode.DARK,
        accentMode = AccentMode.BRAND,
        dynamicColorEnabled = false,
      )
    },
    brand = WeatherAccent.presetFor(state.weatherBrief?.current?.kind ?: state.kind, state.phase),
    systemBars = false,
  ) {
    HomeShell(
      state = state,
      sceneBudget = sceneBudget,
      deps = deps,
      places = places,
      selectedPlace = selectedPlace,
      onOpenRadar = onOpenRadar,
      onOpenBenchmark = onOpenBenchmark,
      onOpenSettings = onOpenSettings,
      onOpenReport = onOpenReport,
      onOpenRoutines = onOpenRoutines,
      onOpenAiSettings = onOpenAiSettings,
      assistant = assistant,
      sharedPlaces = sharedPlaces,
      accountMenuAction = accountMenuAction,
      onShareForecast = onShareForecast,
      sharedWithYou = sharedWithYou,
      onRefresh = home.refresh,
      requestedWidget = requestedWidget.takeIf { widgetPlaceReady },
      requestedWidgetNonce = requestedWidgetNonce,
      homeRequestNonce = homeRequestNonce,
      onHomeRequestConsumed = onHomeRequestConsumed,
      onWidgetConsumed = onWidgetConsumed,
      coveredByPage = coveredByPage,
      externalSheetKey = externalSheetKey,
      sheets = sheets,
      overlay = overlay,
      labPages = labPages,
    )
  }
}

@Composable
private fun HomeShell(
  state: HomeUiState,
  sceneBudget: SceneBudget,
  deps: HomeDependencies,
  places: List<Place>,
  selectedPlace: Place,
  onOpenRadar: () -> Unit,
  onOpenBenchmark: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenReport: () -> Unit,
  onOpenRoutines: () -> Unit,
  onOpenAiSettings: () -> Unit,
  assistant: HomeAssistantSlot?,
  sharedPlaces: HomeSharedPlacesSlot,
  accountMenuAction: (() -> FluidContextAction)?,
  onShareForecast: ((HomeUiState, Place) -> Unit)?,
  sharedWithYou: (@Composable () -> Unit)?,
  onRefresh: () -> Unit,
  requestedWidget: HomeWidget?,
  requestedWidgetNonce: Long,
  homeRequestNonce: Long?,
  onHomeRequestConsumed: (Long) -> Unit,
  onWidgetConsumed: () -> Unit,
  coveredByPage: Boolean,
  externalSheetKey: Any?,
  sheets: @Composable (onDetentChange: (FluidSheetDetent) -> Unit) -> Unit,
  overlay: @Composable BoxScope.(GlassBackdropState, HomeAriaContext) -> Unit,
  labPages: Set<HomeLabPage>,
) {
  val haptics = rememberFluidHaptics()
  val canvasBackdrop = rememberGlassBackdrop()
  val contentBackdrop = rememberGlassBackdrop()
  val chromeBackdrop = rememberCombinedGlassBackdrop(canvasBackdrop, contentBackdrop)
  val glassLevel = sceneBudget.glassLevel
  val levelState = rememberUpdatedState(glassLevel)
  val glassQuality = rememberFluidGlassQuality(ceiling = { levelState.value.toGlassCeiling() })

  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion

  // Il pull to refresh e' lo stesso bordo elastico che l'engine usa nelle sue schermate
  // (`FluidEdgeOverscrollState`): un solo spostamento, la soglia e' un punto lungo quello
  // spostamento, e la rotella vive nello spazio che il gesto apre — cosi' arriva *con* il
  // contenuto invece di scorrergli sopra. La home non usa `FluidScreen` (e' una griglia sua),
  // quindi lo aggancia a mano, con gli stessi numeri.
  val overscroll = remember(reducedMotion, gridState) {
    FluidEdgeOverscrollState(
      reducedMotion = reducedMotion,
      canScroll = { gridState.canScrollForward || gridState.canScrollBackward },
    )
  }
  val density = LocalDensity.current
  val refreshTriggerPx = with(density) { FluidScreenDefaults.RefreshTrigger.toPx() }
  val refreshHoldPx = with(density) { FluidScreenDefaults.RefreshHold.toPx() }
  SideEffect {
    overscroll.refreshTriggerPx = refreshTriggerPx
    overscroll.refreshHoldPx = refreshHoldPx
    overscroll.onRefresh = onRefresh
  }
  LaunchedEffect(overscroll, state.refreshing) {
    if (!state.refreshing) overscroll.endRefresh()
  }

  // Free scrolling keeps every line reachable at 200% font scale.
  val collapse = remember { HeaderCollapseState() }
  val platformFling = ScrollableDefaults.flingBehavior()

  // L'ordine: quello salvato, con le modifiche in corso sopra; si persiste al rilascio.
  val storedOrder by deps.layoutStore.order.collectAsState(initial = emptyList())
  var liveOrder by remember { mutableStateOf<List<String>?>(null) }
  val order = liveOrder ?: HomeWidget.ordered(storedOrder).map { it.id }
  // Ondata 2c-4a · Si trascinano solo le tessere in griglia (quelle visibili adesso).
  val visibleTiles = rememberUpdatedState(HomeWidget.visibleIds(order, state.barometerApplies).toSet())
  val drag = remember(gridState) { GridDragController(gridState) { visibleTiles.value } }
  // Ondata 2c-3 · Tablet: sopra la larghezza «expanded» la Home tiene due pannelli fissi (FluidPaneScaffold), con le
  // pagine di dettaglio a destra al posto del foglio. La larghezza e' quella della finestra, non dello schermo: vale
  // anche in split-screen e nelle finestre di DeX, e ogni ridimensionamento la ricalcola.
  // R1 · La larghezza si legge in un derivedStateOf: ridimensionando una finestra di DeX la shell si ricompone solo quando
  // cambia il regime (uno o due pannelli), non a ogni passo; le misure le legge solo chi le usa (HomeTwoPanes, la griglia).
  // `density` e' quella del bordo elastico, qui sopra.
  val windowInfo = LocalWindowInfo.current
  val panesState = remember(windowInfo, density) {
    derivedStateOf { HomePaneLayout.of(with(density) { windowInfo.containerSize.width.toDp() }) }
  }
  val twoPane by remember(panesState) { derivedStateOf { panesState.value.twoPane } }
  // Il foglio aperto (col pannello solo, per posto) e la pagina di destra (coi due): salvati per id, cosi' sopravvivono
  // alla ricreazione dell'Activity (rotazione, DeX, processo ucciso). La pagina di destra non dipende dal posto.
  var sheetId by rememberSaveable(selectedPlace.id) { mutableStateOf<String?>(null) }
  var paneId by rememberSaveable { mutableStateOf(HomeDetailSelection.DefaultPane.id) }
  // Ondata 2c-4a · Le pagine del Laboratorio, salvate allo stesso modo (il foglio per posto, la pagina di destra no).
  var labSheetId by rememberSaveable(selectedPlace.id) { mutableStateOf<String?>(null) }
  var labPaneId by rememberSaveable { mutableStateOf<String?>(null) }
  fun currentDetail(): HomeDetailState = HomeLabSelection.restrictTo(
    HomeDetailSelection.adapt(
      HomeDetailState(
        sheet = HomeDetailSelection.sheetOf(sheetId),
        pane = HomeDetailSelection.paneOf(paneId),
        labSheet = HomeLabPage.of(labSheetId),
        labPane = HomeLabPage.of(labPaneId),
      ),
      twoPane,
    ),
    labPages,
  )
  fun applyDetail(next: HomeDetailState) {
    sheetId = next.sheet?.id
    paneId = next.pane.id
    labSheetId = next.labSheet?.id
    labPaneId = next.labPane?.id
  }
  val detail = currentDetail()
  // Cambiando regime (rotazione, split-screen, DeX) il foglio aperto diventa la pagina di destra; tornando al pannello
  // solo nessun foglio si apre da solo. La decisione si disegna subito (detail) e si salva qui. Lo stesso quando una
  // funzione del Laboratorio si spegne mentre la sua pagina è aperta.
  LaunchedEffect(twoPane, labPages) { applyDetail(currentDetail()) }
  val labModel = rememberHomeLabModel(state, deps, labPages)
  val labSheetOpen = detail.labSheet != null
  val selectedWidget: HomeWidget? = detail.sheet
  var officialAlertsOpen by remember(selectedPlace.id) { mutableStateOf(false) }
  var officialAlertsLarge by remember(selectedPlace.id) { mutableStateOf(false) }
  var widgetSheetLarge by remember { mutableStateOf(false) }
  var externalSheetLarge by remember { mutableStateOf(false) }
  LaunchedEffect(homeRequestNonce) {
    homeRequestNonce?.let { nonce ->
      applyDetail(HomeDetailSelection.dismiss(currentDetail()))
      officialAlertsOpen = false
      officialAlertsLarge = false
      onHomeRequestConsumed(nonce)
    }
  }
  // Un widget chiesto da fuori (assistente, chip) apre la sua pagina nera come un tocco.
  LaunchedEffect(requestedWidget, requestedWidgetNonce) {
    if (requestedWidget != null) {
      applyDetail(HomeDetailSelection.open(currentDetail(), requestedWidget, twoPane))
      onWidgetConsumed()
    }
  }

  // La pillola e il suo pannello: il pannello nasce dal rettangolo della pillola.
  var locationOpen by remember { mutableStateOf(false) }
  var summaryOpen by remember { mutableStateOf(false) }
  LaunchedEffect(selectedWidget, detail.labSheet) { widgetSheetLarge = false }
  // Ondata 2c-2 · «Il cielo nel tempo»: l'ora che il dito guarda sul grafico orario. Si azzera chiudendo il foglio,
  // anche se il dito non si e' mai alzato dal grafico.
  // Qui si scrive soltanto: la legge HomeSkyScene, cosi' lo scrub ricompone il cielo e non la Home intera.
  val skyHour = remember(selectedPlace.id) { mutableStateOf<Long?>(null) }
  // Ondata 2c-3 · Coi due pannelli l'orario sta a destra e non si chiude: l'ora si azzera solo quando la pagina cambia.
  val hourlyVisible = HomeDetailSelection.hourlyVisible(detail, twoPane)
  LaunchedEffect(hourlyVisible) { if (!hourlyVisible) skyHour.value = null }
  LaunchedEffect(externalSheetKey) { externalSheetLarge = false }
  LaunchedEffect(officialAlertsOpen) { if (!officialAlertsOpen) officialAlertsLarge = false }
  LaunchedEffect(state.officialAlerts.isEmpty()) {
    if (state.officialAlerts.isEmpty()) {
      officialAlertsOpen = false
      officialAlertsLarge = false
    }
  }
  var pillBounds by remember { mutableStateOf<Rect?>(null) }
  val modalHost = rememberFluidGlassModalHostState()

  // Con FluidGlassSheet a detent (D-04), a Medium il foglio e' vetro liquido che rifrange il cielo
  // animato sotto: il cielo si ferma solo quando il foglio sale a Large (opaco) o la Home e'
  // coperta da una pagina di navigazione.
  val covered = widgetSheetLarge || externalSheetLarge || officialAlertsLarge || locationOpen || coveredByPage
  // Durante lo scorrimento le sorgenti si congelano: il riflesso nella barra non insegue piu' il
  // contenuto per la durata del fling, e in cambio non si ri-registra due volte per fotogramma
  // tutto quello che c'e' sullo schermo. Coperta da una pagina di navigazione, la home resta
  // composta ma non disegnata: le sorgenti si congelano come in uno scorrimento.
  val pageCovered by rememberUpdatedState(coveredByPage)
  val scrolling = remember(gridState) { { gridState.isScrollInProgress || pageCovered } }

  Box(Modifier.fillMaxSize()) {
    HomeSkyScene(
      state = state,
      deps = deps,
      place = selectedPlace,
      sceneBudget = sceneBudget,
      covered = covered,
      gridState = gridState,
      skyHour = skyHour,
      modifier = Modifier
        .fillMaxSize()
        .glassBackdropSource(canvasBackdrop, frozen = scrolling),
    )

    CompositionLocalProvider(
      LocalFluidCanvasBackdrop provides canvasBackdrop.takeIf { glassLevel != GlassLevel.OFF },
      LocalFluidGlassQuality provides glassQuality,
      LocalFluidGlassModalHostState provides modalHost,
    ) {
      val morphMenu = rememberFluidMorphMenuState()
      // Ondata 2c-3 · La Home di oggi: sul telefono a tutta finestra come sempre, sul tablet nel pannello di sinistra.
      // Gli stessi pezzi nello stesso ordine; cambia solo la scatola che li contiene.
      val todayContent: @Composable BoxScope.() -> Unit = {
        HomeGrid(
          state = state,
          onOpenRoutines = onOpenRoutines,
          onOpenSummary = { summaryOpen = true },
          onOpenOfficialAlerts = { officialAlertsOpen = true },
          sharedWithYou = sharedWithYou,
          gridState = gridState,
          overscroll = overscroll,
          collapse = collapse,
          flingBehavior = platformFling,
          order = order,
          quality = glassQuality,
          drag = drag,
          onMove = { dragged, target -> liveOrder = GridReorder.moved(order, dragged, target) },
          onDrop = {
            val finalOrder = liveOrder
            // L'ordine torna a essere quello salvato: tenendo `liveOrder` per sempre, la griglia
            // ignorava ogni aggiornamento successivo dell'ordine (per esempio dalle impostazioni).
            liveOrder = null
            if (finalOrder != null) scope.launch { deps.layoutStore.setOrder(finalOrder) }
          },
          onOpenWidget = { applyDetail(HomeDetailSelection.open(currentDetail(), it, twoPane)) },
          extraBottomPadding = assistant?.extraBottomPadding ?: 0.dp,
          availableWidthDp = if (twoPane) ({ panesState.value.homeWidth.value }) else null,
          selectedPane = detail.pane.takeIf { twoPane && detail.labPane == null },
          labPages = HomeLabPage.entries.filter { it in labPages },
          labModel = labModel,
          selectedLab = detail.labPane.takeIf { twoPane },
          twoPane = twoPane,
          onOpenLab = { applyDetail(HomeLabSelection.open(currentDetail(), it, twoPane)) },
          modifier = Modifier
            .fillMaxSize()
            .then(assistant?.pageModifier ?: Modifier)
            .fluidGlassModalObscured()
            .glassBackdropSource(contentBackdrop, frozen = scrolling),
        )

        CompactHeader(
          state = state,
          gridState = gridState,
          collapse = collapse,
          backdrop = chromeBackdrop,
          onTap = { scope.launch { if (reducedMotion) gridState.scrollToItem(0) else gridState.animateScrollToItem(0) } },
          hidden = assistant?.active == true,
          modifier = Modifier.align(Alignment.TopCenter).fluidGlassModalObscured(),
        )
      }
      val todayBar: @Composable BoxScope.() -> Unit = {
        HomeFloatingBar(
          locationName = if (selectedPlace.isGps) state.locationName else selectedPlace.name,
          backdrop = chromeBackdrop,
          menuState = morphMenu,
          locationExpanded = locationOpen,
          onLocationBounds = { pillBounds = it },
          onOpenRadar = onOpenRadar,
          onOpenBenchmark = onOpenBenchmark,
          onOpenSettings = onOpenSettings,
          onOpenReport = onOpenReport,
          onLocationTap = { locationOpen = true },
          assistant = assistant,
          accountMenuAction = accountMenuAction,
          onShareForecast = onShareForecast?.let { share -> { share(state, selectedPlace) } },
          onLocationSwipe = { forward ->
            val target = if (forward) {
              PlaceCycle.next(places, selectedPlace.id)
            } else {
              PlaceCycle.previous(places, selectedPlace.id)
            }
            if (target != null) deps.selectedPlaceStore.select(target.id)
          },
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fluidGlassModalObscured()
            .navigationBarsPadding()
            .padding(bottom = 10.dp),
        )
      }
      // La rotella dell'aggiornamento: si rivela mentre il dito tira e resta finche' il giro
      // non e' finito. Niente disco che galleggia: sta a meta' dello spazio aperto.
      val todaySpinner: @Composable BoxScope.() -> Unit = {
        FluidSpinner(
          modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .graphicsLayer {
              val opened = overscroll.offsetPx.coerceAtLeast(0f)
              alpha = if (state.refreshing) 1f else smoothPull(overscroll.refreshPull)
              translationY = opened * 0.5f - 12.dp.toPx()
            },
          size = 24.dp,
          progress = if (state.refreshing) null else ({ overscroll.refreshPull }),
        )
      }

      if (twoPane) {
        // Due pannelli fissi sopra un cielo solo (HomeSkyScene, qui sopra): a sinistra la Home di oggi, a destra la
        // pagina scelta. FluidPaneScaffold li affianca in una Row, che con RTL si specchia da sola.
        val todayLabel = stringResource(R.string.home_pane_today_a11y)
        HomeTwoPanes(
          panes = panesState,
          side = {
            Box(Modifier.fillMaxSize().semantics { paneTitle = todayLabel }.testTag("home_today_pane")) {
              todayContent()
              todayBar()
              todaySpinner()
            }
          },
          detail = {
            HomeDetailPane(
              page = detail.pane,
              state = state,
              deps = deps,
              onSkyHour = { skyHour.value = it },
              labPage = detail.labPane,
              labModel = labModel,
            )
          },
        )
      } else {
        todayContent()
      }

      val resolvedPlaceName = if (selectedPlace.isGps) {
        state.locationName ?: stringResource(R.string.place_my_location)
      } else {
        selectedPlace.name
      }
      HomeSummarySheet(
        visible = summaryOpen,
        brief = state.weatherBrief?.takeIf { it.precipitation.place?.id == selectedPlace.id },
        placeLabel = resolvedPlaceName,
        gateway = deps.weatherSummaryGateway,
        configured = assistant?.visible == true,
        generation = deps.dataGeneration,
        onDismiss = { summaryOpen = false },
        onOpenAiSettings = onOpenAiSettings,
        active = !coveredByPage && selectedWidget == null && !labSheetOpen && externalSheetKey == null && !locationOpen && assistant?.active != true,
        onAskAria = assistant?.onAskFromSummary,
        showAiAction = assistant?.visible == true,
      )

      // Coi due pannelli le pagine stanno a destra: nessun foglio.
      if (!twoPane) {
        WidgetSheetHost(
          selected = selectedWidget,
          state = state,
          deps = deps,
          onDetentChange = { detent -> widgetSheetLarge = detent == FluidSheetDetent.Large },
          onDismiss = {
            widgetSheetLarge = false
            applyDetail(HomeDetailSelection.dismiss(currentDetail()))
          },
          onSkyHour = { skyHour.value = it },
        )
        // Ondata 2c-4a · Il foglio delle pagine del Laboratorio, come quelli delle tessere.
        LabSheetHost(
          selected = detail.labSheet,
          model = labModel,
          onDetentChange = { detent -> widgetSheetLarge = detent == FluidSheetDetent.Large },
          onDismiss = {
            widgetSheetLarge = false
            applyDetail(HomeDetailSelection.dismiss(currentDetail()))
          },
        )
      }
      OfficialAlertsSheet(
        visible = officialAlertsOpen && state.officialAlerts.isNotEmpty(),
        alerts = state.officialAlerts,
        onDetentChange = { detent -> officialAlertsLarge = detent == FluidSheetDetent.Large },
        onDismiss = {
          officialAlertsLarge = false
          officialAlertsOpen = false
        },
      )
      sheets { detent -> externalSheetLarge = detent == FluidSheetDetent.Large }

      if (!twoPane) todayBar()
      FluidMorphMenuHost(state = morphMenu, backdrop = chromeBackdrop)

      LocationPane(
        open = locationOpen,
        origin = { pillBounds },
        places = places,
        selectedId = selectedPlace.id,
        deps = deps,
        sharedPlaces = sharedPlaces,
        onDismiss = { locationOpen = false },
        onSelect = { place -> deps.selectedPlaceStore.select(place.id) },
        onSaveAndSelect = { place, expectedWipeGen ->
          scope.launch {
            val saved = deps.savedLocations.save(place, expectedWipeGeneration = expectedWipeGen)
            if (saved) {
              deps.selectedPlaceStore.select(place.id)
              haptics.play(FluidHapticEvent.Confirm)
            }
          }
        },
        onRemove = { place ->
          scope.launch {
            deps.savedLocations.remove(place.id)
            if (place.id == selectedPlace.id) deps.selectedPlaceStore.select(Place.GPS_ID)
            haptics.play(FluidHapticEvent.Reject)
          }
        },
      )
      if (!twoPane) todaySpinner()

      // I suggerimenti della home: la griglia che si riordina, la pillola, il tasto dell'IA.
      TutorialSlot(
        screen = TutorialScreen.HOME,
        busy = gridState.isScrollInProgress,
        // Con un foglio o il pannello dei posti aperti la home e' coperta: un callout qui sotto
        // verrebbe segnato come visto senza che nessuno l'abbia visto davvero.
        loading = state.loading || selectedWidget != null || labSheetOpen || externalSheetKey != null || locationOpen,
        hidden = if (state.verdict == null || state.verdict?.level == AlertLevel.QUIETE) setOf("home_alert_row") else emptySet(),
      )
      // L'overlay «Chiedi ad Aria» sta sotto l'host dei fogli modali cosi' un foglio aperto non
      // viene mai coperto dal campo o dalla pillola di Aria.
      val ariaContext = HomeAriaContext(
        placeId = selectedPlace.id,
        placeName = resolvedPlaceName,
        temperatureC = state.temperatureC,
        kind = state.weatherBrief?.current?.kind ?: state.kind,
        minC = state.minC,
        maxC = state.maxC,
        brief = state.weatherBrief?.takeIf { it.precipitation.place?.id == selectedPlace.id },
        verdict = state.verdict.takeIf { state.barometerApplies },
        barometerApplies = state.barometerApplies,
        airQuality = state.airQuality,
        sunTimesToday = state.sunTimesToday,
        activeWidget = if (twoPane) detail.pane.takeIf { detail.labPane == null } else selectedWidget,
        dataAtMillis = state.dataAtMillis,
      )
      overlay(chromeBackdrop, ariaContext)
      // Ultimo nella scatola: i fogli di vetro (dettaglio, Benchmark, Segnalazione, LocationPane)
      // stanno sopra la barra, il menu' e la pillola compressa dell'assistente.
      FluidGlassModalHost(state = modalHost, backdrop = chromeBackdrop)
    }
  }
}

/**
 * Ondata 2c-3 · I due pannelli del tablet. Le misure si leggono qui dentro: ridimensionando la finestra si ricompone solo
 * la scaffold, non tutta la shell della Home.
 */
@Composable
private fun HomeTwoPanes(
  panes: State<HomePanes>,
  side: @Composable () -> Unit,
  detail: @Composable () -> Unit,
) {
  FluidPaneScaffold(layout = panes.value.layout, list = {}, side = side, detail = detail)
}

// ------------------------------------------------------------------------------------ griglia

private const val HEADER_KEY = "header"
private const val OFFICIAL_ALERTS_KEY = "official_alerts"
private const val ALERT_KEY = "alert"
private const val ROUTINES_KEY = "routines"
private const val SHARED_WITH_YOU_KEY = "shared_with_you"

@Composable
private fun HomeGrid(
  state: HomeUiState,
  onOpenRoutines: () -> Unit,
  onOpenSummary: () -> Unit,
  onOpenOfficialAlerts: () -> Unit,
  sharedWithYou: (@Composable () -> Unit)?,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
  flingBehavior: FlingBehavior,
  order: List<String>,
  quality: FluidGlassQuality,
  overscroll: FluidEdgeOverscrollState,
  drag: GridDragController,
  onMove: (String, String) -> Unit,
  onDrop: () -> Unit,
  onOpenWidget: (HomeWidget) -> Unit,
  extraBottomPadding: Dp = 0.dp,
  /** Ondata 2c-3 · La larghezza del pannello della Home sul tablet, letta quando serve; null = la finestra (telefono). */
  availableWidthDp: (() -> Float)? = null,
  /** Ondata 2c-3 · Coi due pannelli, la pagina aperta a destra: la sua scheda si dice «selezionata» a TalkBack. */
  selectedPane: HomeWidget? = null,
  /** Ondata 2c-4a · Le pagine del Laboratorio accese, nell'ordine fisso: le loro schede in fondo alla griglia. */
  labPages: List<HomeLabPage> = emptyList(),
  labModel: HomeLabModel? = null,
  selectedLab: HomeLabPage? = null,
  twoPane: Boolean = false,
  onOpenLab: (HomeLabPage) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val haptics = rememberFluidHaptics()
  // La leva che l'engine ha e che nessuno tirava: mentre si scorre, lente, dispersione, ombre e
  // soprattutto la risoluzione della cattura scendono, e risalgono appena il dito si ferma.
  val qualityScroll = remember(quality) { fluidGlassQualityScrollConnection(quality) }
  val visible = remember(order, state.barometerApplies) {
    HomeWidget.visibleIds(order, state.barometerApplies)
  }
  // Tablet (2026-09-26): la larghezza della finestra, non dello schermo, cosi' vale anche in
  // split-screen e in finestra libera. Da 600dp la griglia passa a quattro colonne e le tessere
  // larghe diventano mezza riga — due "telefoni" affiancati invece di una card lunga un metro.
  // Coi due pannelli (Ondata 2c-3) conta la larghezza del pannello, non quella della finestra. Letta in un derivedStateOf:
  // la griglia si ricompone quando cambiano le colonne, non a ogni passo di un ridimensionamento.
  val windowInfo = LocalWindowInfo.current
  val density = LocalDensity.current
  val gridShape by remember(availableWidthDp, windowInfo, density) {
    derivedStateOf {
      val width = availableWidthDp?.invoke() ?: with(density) { windowInfo.containerSize.width.toDp().value }
      val isWide = width >= HomeWidget.WIDE_MIN_WIDTH_DP
      isWide to HomeWidget.columnsFor(width - (if (isWide) 24f else 14f) * 2)
    }
  }
  val wide = gridShape.first
  val sidePadding = if (wide) 24.dp else 14.dp
  val columns = gridShape.second
  LazyVerticalGrid(
    columns = GridCells.Fixed(columns),
    state = gridState,
    flingBehavior = flingBehavior,
    modifier = modifier
      .nestedScroll(qualityScroll)
      .nestedScroll(overscroll)
      // Un solo spostamento per tutta la pagina: il bordo apre lo spazio, la griglia lo segue.
      .graphicsLayer { translationY = overscroll.offsetPx }
      .onSizeChanged { overscroll.updateViewport(it.height.toFloat()) }
      .pointerInput(haptics) {
      // Un tick a ogni aggancio, non a ogni fotogramma: il bersaglio resta lo stesso finche' il
      // dito non entra in un'altra cella, e ripetere la vibrazione la renderebbe un ronzio.
      var lastTarget: String? = null
      detectDragGesturesAfterLongPress(
        onDragStart = { offset ->
          drag.start(offset)
          lastTarget = null
          if (drag.draggingKey != null) haptics.play(FluidHapticEvent.GestureStart)
        },
        onDrag = { change, delta ->
          change.consume()
          val dragged = drag.draggingKey ?: return@detectDragGesturesAfterLongPress
          drag.move(delta)?.let { target ->
            onMove(dragged, target)
            if (target != lastTarget) {
              lastTarget = target
              haptics.play(FluidHapticEvent.Tick)
            }
          }
        },
        onDragEnd = {
          val wasDragging = drag.draggingKey != null
          drag.end()
          onDrop()
          if (wasDragging) haptics.play(FluidHapticEvent.GestureEnd)
        },
        onDragCancel = {
          drag.end()
          onDrop()
        },
      )
    },
    contentPadding = PaddingValues(
      start = sidePadding,
      end = sidePadding,
      top = 0.dp,
      bottom = maxOf(130.dp, extraBottomPadding + 24.dp),
    ),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    item(key = HEADER_KEY, span = { GridItemSpan(maxLineSpan) }) {
      HomeHeader(
        state = state,
        gridState = gridState,
        collapse = collapse,
        onOpenSummary = onOpenSummary,
        onOpenWidget = onOpenWidget,
      )
    }
    if (state.officialAlerts.isNotEmpty()) {
      item(key = OFFICIAL_ALERTS_KEY, span = { GridItemSpan(maxLineSpan) }) {
        OfficialAlertBanner(alerts = state.officialAlerts, onClick = onOpenOfficialAlerts)
      }
    }
    item(key = ROUTINES_KEY, span = { GridItemSpan(maxLineSpan) }) {
      HomeRoutineWindows(state.weatherBrief?.routines.orEmpty(), state.routineReadError, onOpenRoutines)
    }
    if (sharedWithYou != null) {
      item(key = SHARED_WITH_YOU_KEY, span = { GridItemSpan(maxLineSpan) }) {
        sharedWithYou()
      }
    }

    val verdict = state.verdict.takeIf { state.barometerApplies }
    if (verdict != null && verdict.level != AlertLevel.QUIETE) {
      item(key = ALERT_KEY, span = { GridItemSpan(maxLineSpan) }) {
        BarometerAlertRow(verdict)
      }
    }

    items(
      items = visible,
      key = { it },
      span = { id -> GridItemSpan(HomeWidget.entries.firstOrNull { it.id == id }?.spanIn(maxLineSpan) ?: maxLineSpan) },
    ) { id ->
      val widget = HomeWidget.entries.firstOrNull { it.id == id } ?: return@items
      val dragging = drag.draggingKey == id
      // La prima tessera fa da ancora ai due suggerimenti della griglia (fase 21).
      val anchor = if (order.firstOrNull() == id) Modifier.fluidTutorialAnchor("home_first_tile") else Modifier
      GlassTile(
        onClick = { onOpenWidget(widget) },
        onClickLabel = stringResource(R.string.a11y_open_widget, stringResource(widget.titleRes)),
        modifier = anchor
          .then(if (selectedPane != null) Modifier.semantics { selected = widget == selectedPane } else Modifier)
          .zIndex(if (dragging) 1f else 0f)
          .then(if (dragging || LocalFluidMotionPolicy.current.reducedMotion) Modifier else Modifier.animateItem())
          .graphicsLayer {
            if (dragging) {
              val bounds = drag.boundsOf(id)
              if (bounds != null) {
                translationX = drag.pointer.x - (bounds.left + bounds.width / 2f)
                translationY = drag.pointer.y - (bounds.top + bounds.height / 2f)
              }
              scaleX = 1.05f
              scaleY = 1.05f
              shadowElevation = 30f
            }
          }
          .heightIn(min = if (widget.span == 2) 148.dp else 168.dp),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Icon(
            imageVector = widgetIcon(widget),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
            modifier = Modifier.size(16.dp),
          )
          Spacer(Modifier.size(6.dp))
          Text(
            text = stringResource(widget.titleRes).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
          )
        }
        Spacer(Modifier.height(10.dp))
        WidgetTileContent(widget = widget, state = state)
      }
    }

    if (labModel != null) {
      homeLabSection(pages = labPages, model = labModel, selected = selectedLab, twoPane = twoPane, onOpen = onOpenLab)
    }
  }
}

private fun widgetIcon(widget: HomeWidget) = when (widget) {
  HomeWidget.NOWCAST -> FluidIcons.Insights
  HomeWidget.HOURLY -> FluidIcons.Schedule
  HomeWidget.DAILY -> FluidIcons.CalendarMonth
  HomeWidget.PRECIPITATION -> FluidIcons.WaterDrop
  HomeWidget.PRESSURE -> FluidIcons.Speed
  HomeWidget.AIR_QUALITY -> FluidIcons.Air
  HomeWidget.SUN -> FluidIcons.WbSunny
  HomeWidget.MOON -> FluidIcons.Nightlight
  HomeWidget.DETAILS -> FluidIcons.GridView
}

// ------------------------------------------------------------------------------------ testata

@Composable
private fun HomeHeader(
  state: HomeUiState,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
  onOpenSummary: () -> Unit,
  onOpenWidget: (HomeWidget) -> Unit,
) {
  var chipNowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(60_000L)
      chipNowMillis = System.currentTimeMillis()
    }
  }
  val decisionChips = remember(state.fusedHours, state.weatherBrief, state.airQuality, state.dataAtMillis, chipNowMillis / 60_000L) {
    HomeDecisionChips.evaluate(state, chipNowMillis)
  }
  Column(Modifier.fillMaxWidth()) {
    HomeWeatherHero(state, gridState, collapse)
    if (decisionChips.isNotEmpty()) {
      HomeDecisionChipRow(
        chips = decisionChips,
        onOpenWidget = onOpenWidget,
        modifier = Modifier.padding(bottom = 10.dp),
      )
    }
    HomeRainOverview(
      brief = state.weatherBrief,
      locationName = state.locationName.orEmpty(),
      onOpenSummary = onOpenSummary,
      showCurrent = false,
      nextHours = rememberNextHoursTimeline(state),
      modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
  }
}

@Composable
private fun HomeWeatherHero(state: HomeUiState, gridState: LazyGridState, collapse: HeaderCollapseState) {
  val shadow = Shadow(color = Color.Black.copy(alpha = 0.35f), blurRadius = 14f)
  // In orizzontale (tablet, 2026-09-26) l'altezza e' poca e la testata da telefono ne prendeva
  // quasi meta': un po' meno aria sopra e una temperatura un filo piu' piccola, e le tessere
  // cominciano dove l'occhio le cerca.
  val window = LocalWindowInfo.current.containerSize
  val landscape = window.width > window.height
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = Modifier
      .fillMaxWidth()
      .statusBarsPadding()
      .padding(top = if (landscape) 14.dp else 34.dp, bottom = 18.dp)
      // La testata misura da sola il proprio viaggio: e' la sua altezza.
      .onSizeChanged { collapse.travelPx = it.height.toFloat() }
      .graphicsLayer {
        // Parallasse: la testata scorre a meta' velocita' della pagina e sfuma prima di
        // toccare la barra compatta. Legge lo stato QUI, cosi' invalida solo il disegno.
        val travel = collapse.travelPx
        val offset = minOf(collapse.scrolledPx(gridState), travel)
        val progress = HeaderCollapse.progress(offset, travel)
        translationY = offset * 0.45f
        alpha = 1f - progress * 1.15f
      },
  ) {
    val units = rememberUnitFormatter()
    Text(
      text = state.locationName ?: if (state.hasLocation) stringResource(R.string.place_my_location) else stringResource(R.string.place_unknown),
      style = MaterialTheme.typography.titleLarge.copy(shadow = shadow),
      color = Color.White,
    )
    val heroDisplay = MaterialTheme.typography.displayLarge
    // In `FluidType` displayLarge vale 34sp (non 57sp M3): i fattori 2.59 / 3.18 preservano
    // esattamente 88sp in orizzontale e 108sp in verticale scalando con `textScale`, con
    // `lineHeight` proporzionale così le cifre non debordano mai dal proprio box.
    val heroSize = heroDisplay.fontSize * (if (landscape) 2.59f else 3.18f)
    val heroStyle = heroDisplay.copy(
      fontSize = heroSize,
      lineHeight = heroSize * 1.05f,
      fontWeight = FontWeight.ExtraLight,
      fontFamily = MaterialTheme.typography.bodyLarge.fontFamily,
      shadow = shadow,
    )
    if (state.temperatureC != null) {
      FluidNumericText(
        text = units.degrees(state.temperatureC),
        value = state.temperatureC,
        style = heroStyle,
        color = Color.White,
      )
    } else {
      Text(
        text = "—",
        style = heroStyle,
        color = Color.White,
      )
    }
    Text(
      text = state.kind?.labelRes()?.let { stringResource(it) } ?: if (state.loading) "…" else "",
      style = MaterialTheme.typography.titleMedium.copy(shadow = shadow),
      color = Color.White.copy(alpha = 0.92f),
      textAlign = TextAlign.Center,
    )
    if (state.maxC != null && state.minC != null) {
      Text(
        text = stringResource(R.string.home_max_min, units.degrees(state.maxC), units.degrees(state.minC)),
        style = MaterialTheme.typography.titleSmall.copy(shadow = shadow),
        color = Color.White.copy(alpha = 0.9f),
        modifier = Modifier.padding(top = 2.dp),
      )
    }
    // L'eta' dei dati, una riga sola e solo qui: le tessere non si marcano (decisione dell'utente).
    // `dataAtMillis` e' fisso ma "adesso" no, quindi senza un orologio la riga si congelerebbe su
    // "aggiornato 2 h fa" per sempre. Il battito e' della testata: esce di composizione con lei.
    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
      while (true) {
        delay(60_000L)
        nowMillis = System.currentTimeMillis()
      }
    }
    val age = dataAgeLabel(LocalContext.current.resources, state.dataAtMillis, nowMillis, state.loading)
    if (age != null) {
      Text(
        text = age,
        style = MaterialTheme.typography.titleSmall.copy(shadow = shadow),
        color = Color.White.copy(alpha = 0.75f),
        modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

/**
 * La pillola compatta che prende il posto della testata quando questa se n'e' andata. Vetro
 * vero, dello stesso backdrop della barra in basso: la prima versione non riceveva nessun
 * backdrop e sul telefono era solo trasparente (2026-09-02). Un tocco riporta in cima.
 */
@Composable
private fun CompactHeader(
  state: HomeUiState,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
  backdrop: GlassBackdropState,
  onTap: () -> Unit,
  /** Con l'assistente in scena la riga compatta si ritira: e' proprio dove arriva l'aureola. */
  hidden: Boolean,
  modifier: Modifier = Modifier,
) {
  val collapsed by remember(gridState, collapse) {
    derivedStateOf { HeaderCollapse.compactVisible(collapse.progress(gridState)) }
  }
  Box(modifier = modifier.statusBarsPadding().padding(top = 6.dp)) {
    AnimatedVisibility(
      visible = collapsed && !hidden,
      enter = if (LocalFluidMotionPolicy.current.reducedMotion) EnterTransition.None else fadeIn() + slideInVertically { -it / 2 },
      exit = if (LocalFluidMotionPolicy.current.reducedMotion) ExitTransition.None else fadeOut() + slideOutVertically { -it / 2 },
    ) {
      val units = rememberUnitFormatter()
      FluidGlassButton(
        // `units.degrees` e non `toInt()`: la riga compatta scriveva i gradi a mano, quindi con
        // Fahrenheit selezionato mostrava i Celsius e tagliava i decimali verso lo zero.
        text = buildString {
          append(state.locationName ?: stringResource(R.string.place_my_location))
          state.weatherBrief?.current?.temperatureC?.let { append("  ·  ${units.degrees(it)}") }
        },
        onClick = onTap,
        backdrop = backdrop,
      )
    }
  }
}

// -------------------------------------------------------------------------------------- righe

/** Ordina le allerte ufficiali per gravita' CAP / MeteoAlarm / NWS decrescente (stabile a parita'). */
internal fun sortOfficialAlerts(alerts: List<OfficialAlert>): List<OfficialAlert> =
  alerts.sortedBy { alertSeverityRank(it.severity) }

private fun alertSeverityRank(severity: String?): Int = when (severity?.trim()?.lowercase()) {
  "extreme", "red" -> 0
  "severe", "orange" -> 1
  "moderate", "yellow" -> 2
  else -> 3
}

/**
 * Vero se [url] punta a un bollettino web leggibile in HTTPS (esclude l'endpoint JSON `api.weather.gov`
 * emesso nel campo `@id` del feed NWS).
 */
internal fun isReadableOfficialBulletinLink(url: String): Boolean {
  val trimmed = url.trim()
  if (!trimmed.startsWith("https://", ignoreCase = true)) return false
  val host = runCatching { java.net.URI(trimmed).host?.lowercase() }.getOrNull() ?: return false
  return host != "api.weather.gov"
}

/** Banner delle allerte ufficiali (MeteoAlarm / NWS) in Home: un tocco apre il bollettino completo. */
@Composable
private fun OfficialAlertBanner(alerts: List<OfficialAlert>, onClick: () -> Unit) {
  val ordered = remember(alerts) { sortOfficialAlerts(alerts) }
  val lead = ordered.firstOrNull() ?: return
  val accent = WeatherColors.alertSeverity(lead.severity)
  val openLabel = stringResource(R.string.a11y_open_widget, stringResource(R.string.home_official_alerts_title))
  GlassTile(
    onClick = onClick,
    onClickLabel = openLabel,
    modifier = Modifier.testTag("home_official_alert_banner"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = FluidIcons.Warning,
        contentDescription = null,
        tint = accent,
        modifier = Modifier.size(20.dp),
      )
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            text = lead.event,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (ordered.size > 1) {
            Spacer(Modifier.width(6.dp))
            Text(
              text = pluralStringResource(R.plurals.home_official_alert_more, ordered.size - 1, ordered.size - 1),
              style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
              color = accent,
            )
          }
        }
        val subtitle = lead.headline ?: lead.areaDescription ?: lead.source.label
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Spacer(Modifier.width(6.dp))
      Icon(
        imageVector = FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        modifier = Modifier.size(18.dp),
      )
    }
  }
}

@Composable
private fun OfficialAlertsSheet(
  visible: Boolean,
  alerts: List<OfficialAlert>,
  onDetentChange: (FluidSheetDetent) -> Unit,
  onDismiss: () -> Unit,
) {
  val ordered = remember(alerts) { sortOfficialAlerts(alerts) }
  val uriHandler = LocalUriHandler.current
  val zone = remember { ZoneId.systemDefault() }
  BlackSheet(
    title = stringResource(R.string.home_official_alerts_title),
    onDismiss = onDismiss,
    visible = visible,
    onDetentChange = onDetentChange,
  ) {
    ordered.forEachIndexed { index, alert ->
      if (index > 0) Spacer(Modifier.height(12.dp))
      val accent = WeatherColors.alertSeverity(alert.severity)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
          imageVector = FluidIcons.Warning,
          contentDescription = null,
          tint = accent,
          modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
          text = alert.event,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
      alert.areaDescription?.takeIf { it.isNotBlank() }?.let { area ->
        BlackSheetNote("${stringResource(R.string.notif_official_area).trimEnd()} $area")
      }
      alert.expiresMillis?.let { expires ->
        BlackSheetNote(stringResource(R.string.home_official_alert_until, TimeFormats.dayTime(expires, zone)))
      }
      alert.headline?.takeIf { it.isNotBlank() }?.let { headline ->
        Spacer(Modifier.height(6.dp))
        Text(text = headline, style = MaterialTheme.typography.bodyMedium, color = Color.White)
      }
      alert.description?.takeIf { it.isNotBlank() }?.let { desc ->
        Spacer(Modifier.height(6.dp))
        BlackSheetNote(desc)
      }
      alert.instruction?.takeIf { it.isNotBlank() }?.let { instr ->
        Spacer(Modifier.height(6.dp))
        BlackSheetSectionTitle(stringResource(R.string.home_official_alert_instruction))
        Text(text = instr, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.9f))
      }
      Spacer(Modifier.height(6.dp))
      val sourceLine = buildString {
        append(stringResource(R.string.notif_official_source).trimEnd())
        append(' ')
        append(alert.source.label)
        alert.sender?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
      }
      BlackSheetNote(sourceLine)
      BlackSheetNote(stringResource(R.string.notif_official_verbatim).trim())
      val link = alert.link?.takeIf(::isReadableOfficialBulletinLink)
      if (link != null) {
        Spacer(Modifier.height(6.dp))
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { runCatching { uriHandler.openUri(link) } }
            .padding(vertical = 6.dp),
        ) {
          Text(
            text = stringResource(R.string.home_official_alert_open_source),
            style = MaterialTheme.typography.labelLarge,
            color = accent,
          )
          Spacer(Modifier.width(6.dp))
          Icon(
            imageVector = FluidIcons.OpenInNew,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(16.dp),
          )
        }
      }
    }
  }
}

/** La riga d'allerta del barometro: compare solo quando il barometro ha qualcosa da dire. */
@Composable
private fun BarometerAlertRow(verdict: NowcastVerdict) {
  val strongest = verdict.windows.maxByOrNull { it.probability }
  GlassTile {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = FluidIcons.Speed,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(18.dp),
      )
      Spacer(Modifier.size(8.dp))
      Column(Modifier.weight(1f)) {
        Text(
          text = if (verdict.level == AlertLevel.ALLERTA) stringResource(R.string.notif_nowcast_title) else stringResource(R.string.level_watch),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
        )
        if (strongest != null) {
          Text(
            text = stringResource(R.string.home_banner_rain, stringResource(windowLabelRes(strongest.window)).lowercase(), (strongest.probability * 100).toInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
          )
        }
      }
    }
  }
}

// ------------------------------------------------------------------------------ trascinamento

/** Il guscio dei gesti attorno a [GridReorder]: pointer nello spazio della griglia. */
private class GridDragController(
  private val gridState: LazyGridState,
  /** Ondata 2c-4a · Gli id delle tessere in griglia: le sole celle che si trascinano. */
  private val tileKeys: () -> Set<String>,
) {

  var draggingKey by mutableStateOf<String?>(null)
    private set
  var pointer by mutableStateOf(Offset.Zero)
    private set

  // Ondata 2c-4a · Solo le tessere: testata, allerte, routine e le schede del Laboratorio non si riordinano (un tocco
  // lungo su di loro diventava un trascinamento che fermava lo scorrimento e riscriveva l'ordine salvato).
  private fun widgetCells(): List<GridReorder.CellBounds> = GridReorder.draggableCells(
    gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
      val key = info.key as? String ?: return@mapNotNull null
      GridReorder.CellBounds(
        key = key,
        left = info.offset.x.toFloat(),
        top = info.offset.y.toFloat(),
        width = info.size.width.toFloat(),
        height = info.size.height.toFloat(),
      )
    },
    tileKeys(),
  )

  fun start(position: Offset) {
    val cell = widgetCells().firstOrNull { it.contains(position.x, position.y) } ?: return
    draggingKey = cell.key
    pointer = position
  }

  fun move(delta: Offset): String? {
    val key = draggingKey ?: return null
    pointer += delta
    return GridReorder.targetKey(widgetCells(), key, pointer.x, pointer.y)
  }

  fun boundsOf(key: String): GridReorder.CellBounds? =
    widgetCells().firstOrNull { it.key == key }

  fun end() {
    draggingKey = null
  }
}

/** La rivelazione della rotella: compare nell'ultima meta' del tiro, non da subito. */
private fun smoothPull(pull: Float): Float {
  val t = ((pull - 0.35f) / 0.65f).coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}
