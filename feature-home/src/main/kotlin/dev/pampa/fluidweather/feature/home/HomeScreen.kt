package dev.pampa.fluidweather.feature.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.rememberTextMeasurer
import kotlinx.coroutines.delay
import dev.pampa.fluidweather.strings.dataAgeLabel
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidNumericText
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidPaneScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.ui.HeaderCollapse
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.fluidGlassQualityScrollConnection
import dev.antigravity.fluidengine.ui.fluid.fluidOverscrollContent
import dev.antigravity.fluidengine.ui.fluid.fluidOverscrollEdge
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.glassMaterialSource
import dev.antigravity.fluidengine.ui.fluid.rememberCombinedGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuHost
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.antigravity.fluidengine.ui.theme.LocalFluidRouteFront
import dev.pampa.fluidweather.core.model.AirQualityNow
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PlaceCycle
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.BlackSheetNote
import dev.pampa.fluidweather.core.ui.BlackSheetSectionTitle
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.GridReorder
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.LocalWeatherGlassLevel
import dev.pampa.fluidweather.core.ui.ProvideWeatherIconClock
import dev.pampa.fluidweather.core.ui.PublishScreenBackdrop
import dev.pampa.fluidweather.core.ui.SceneBudget
import dev.pampa.fluidweather.core.ui.SceneBudgetPolicy
import dev.pampa.fluidweather.core.ui.WidgetPlaceTarget
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.alwaysLocationLabel
import dev.pampa.fluidweather.core.ui.alwaysLocationOffer
import dev.pampa.fluidweather.core.ui.deviceGlassTier
import dev.pampa.fluidweather.core.ui.isPowerSaveActive
import dev.pampa.fluidweather.core.ui.rememberAlwaysLocationProposal
import dev.pampa.fluidweather.core.ui.rememberLocationAccess
import dev.pampa.fluidweather.core.ui.toGlassCeiling
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.strings.spokenWhen
import java.time.ZoneId
import kotlinx.coroutines.launch
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.displayTitle
import dev.pampa.fluidweather.strings.sourceLine
import dev.pampa.fluidweather.strings.whenLine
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
  /** Il fuso del posto: Aria legge gli stessi orari della Home. */
  val zone: ZoneId,
)

internal fun HomeUiState.ariaContext(
  placeId: Long,
  placeName: String,
  headerWeather: HomeHeaderWeather,
  activeWidget: HomeWidget?,
) = HomeAriaContext(
  placeId = placeId,
  placeName = placeName,
  temperatureC = headerWeather.temperatureC,
  kind = headerWeather.kind,
  minC = minC,
  maxC = maxC,
  brief = weatherBrief?.takeIf { it.precipitation.place?.id == placeId },
  verdict = verdict.takeIf { barometerApplies },
  barometerApplies = barometerApplies,
  airQuality = airQuality,
  sunTimesToday = sunTimesToday,
  activeWidget = activeWidget,
  dataAtMillis = dataAtMillis,
  zone = placeZone,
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
  /** Cio' che sta sopra tutto («Chiedi ad Aria»), col fondale di tutta la finestra e il contesto visibile. */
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
  val selectedId by deps.selectedPlaceStore.selectedId.collectAsState()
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
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val nowMillis = rememberHomeNow(home.state.value)
  val loaded = home.state.value.forPlace(selectedPlace.id, nowMillis)
  val state = remember(loaded, nowMillis) { loaded.atTime(nowMillis) }
  val headerWeather = state.headerWeather(nowMillis)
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
        // Il tema radice applica gia' `textScale`: lasciarlo ereditare qui lo moltiplicava due volte.
        textScale = 1f,
      )
    },
    brand = WeatherAccent.presetFor(headerWeather.kind, state.phase),
    systemBars = false,
  ) {
    HomeShell(
      state = state,
      nowMillis = nowMillis,
      headerWeather = headerWeather,
      sceneBudget = sceneBudget,
      deps = deps,
      places = places,
      selectedPlace = selectedPlace,
      chosenPlaceId = if (loadedPlaces != null) selectedPlace.id else selectedId,
      placesRead = loadedPlaces != null,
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
  nowMillis: Long,
  headerWeather: HomeHeaderWeather,
  sceneBudget: SceneBudget,
  deps: HomeDependencies,
  places: List<Place>,
  selectedPlace: Place,
  /** Il posto della Home, saputo subito: prima di aver letto le localita' e' quello scelto, poi [selectedPlace] (se intanto e' stato tolto, il GPS). */
  chosenPlaceId: Long,
  /** Le localita' salvate sono state lette: prima [selectedPlace] e' il GPS, qualunque sia quella scelta. */
  placesRead: Boolean,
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
  // Coi due pannelli chi sta sopra tutta la finestra (i modali, gli avvisi, Aria) ha dietro anche la pagina di destra. Si registra
  // solo finche' uno di loro la guarda: ferma, non costa niente.
  val detailBackdrop = rememberGlassBackdrop()
  val twoPaneBackdrop = rememberCombinedGlassBackdrop(chromeBackdrop, detailBackdrop)
  // La barra e la pillola guardano la pagina attraverso un velo scuro. Ogni vetro sceglie da solo se stare sul lato chiaro o
  // scuro, da quello che ha dietro: su un cielo chiaro due tasti giravano e due no. Col velo il bianco piu' bianco resta sotto
  // la soglia dell'engine (0,62), quindi restano scuri tutti, come le tessere.
  val shade = rememberGlassBackdrop()
  val barBackdrop = rememberCombinedGlassBackdrop(chromeBackdrop, shade)
  val glassLevel = sceneBudget.glassLevel
  val levelState = rememberUpdatedState(glassLevel)
  val glassQuality = rememberFluidGlassQuality(ceiling = { levelState.value.toGlassCeiling() })

  val gridState = rememberLazyGridState()
  val scope = rememberCoroutineScope()
  val notifications = LocalFluidNotificationHostState.current
  val context = LocalContext.current
  suspend fun placeWarning(message: Int) {
    notifications?.show(FluidNotification(
      id = "place-${System.currentTimeMillis()}",
      title = context.getString(R.string.loc_title),
      message = context.getString(message),
      tone = FluidNotificationTone.Warning,
      durationMillis = 4_000L,
    ))
  }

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
  val refresh = onRefresh.takeUnless { state.loading || state.refreshing }
  val refreshTriggerPx = with(density) { FluidScreenDefaults.RefreshTrigger.toPx() }
  val refreshHoldPx = with(density) { FluidScreenDefaults.RefreshHold.toPx() }
  SideEffect {
    overscroll.refreshTriggerPx = refreshTriggerPx
    overscroll.refreshHoldPx = refreshHoldPx
    overscroll.onRefresh = refresh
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
  val pageBackdrop = if (twoPane) twoPaneBackdrop else chromeBackdrop
  // Il foglio aperto (col pannello solo, per posto) e la pagina di destra (coi due): salvati per id, cosi' sopravvivono
  // alla ricreazione dell'Activity (rotazione, DeX, processo ucciso). La pagina di destra non dipende dal posto. Il posto e'
  // quello scelto: appena rinata la Home sta un attimo sul GPS, e quell'attimo chiuderebbe il foglio.
  var sheetId by rememberSaveable(chosenPlaceId, saver = savedFor(chosenPlaceId, null)) { mutableStateOf<String?>(null) }
  var paneId by rememberSaveable { mutableStateOf(HomeDetailSelection.DefaultPane.id) }
  // Ondata 2c-4a · Le pagine del Laboratorio, salvate allo stesso modo (il foglio per posto, la pagina di destra no).
  var labSheetId by rememberSaveable(chosenPlaceId, saver = savedFor(chosenPlaceId, null)) { mutableStateOf<String?>(null) }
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
  val moonDay = rememberDetailDay(chosenPlaceId)
  val dailyDay = rememberDetailDay(chosenPlaceId)
  val precipitation = rememberPrecipitationDetail(chosenPlaceId)
  // I fogli che si aprono con un tocco restano aperti quando l'Activity rinasce (il tablet che gira), come quelli delle tessere.
  // Prima di aver letto le localita' la Home sta sul GPS, che ha le sue allerte: fin li' il foglio aspetta.
  var alertsAsked by rememberSaveable(chosenPlaceId, saver = savedFor(chosenPlaceId, false)) { mutableStateOf(false) }
  val officialAlertsOpen = alertsAsked && placesRead
  var officialAlertsLarge by remember(selectedPlace.id) { mutableStateOf(false) }
  var widgetSheetLarge by remember { mutableStateOf(false) }
  var externalSheetLarge by remember { mutableStateOf(false) }
  // La pillola e il suo pannello: il pannello nasce dal rettangolo della pillola.
  var locationOpen by rememberSaveable { mutableStateOf(false) }
  var summaryOpen by rememberSaveable(saver = savedFor(chosenPlaceId, false)) { mutableStateOf(false) }
  fun closeSheets() {
    alertsAsked = false
    locationOpen = false
    summaryOpen = false
  }
  LaunchedEffect(homeRequestNonce) {
    homeRequestNonce?.let { nonce ->
      applyDetail(HomeDetailSelection.dismiss(currentDetail()))
      closeSheets()
      onHomeRequestConsumed(nonce)
    }
  }
  // Un widget chiesto da fuori (assistente, chip) apre la sua pagina nera come un tocco.
  LaunchedEffect(requestedWidget, requestedWidgetNonce) {
    if (requestedWidget != null) {
      // Un foglio ritrovato da prima non deve stargli davanti, ne' tornare quando la pagina si chiude.
      closeSheets()
      applyDetail(HomeDetailSelection.open(currentDetail(), requestedWidget, twoPane))
      onWidgetConsumed()
    }
  }

  LaunchedEffect(selectedWidget, detail.labSheet) { widgetSheetLarge = false }
  // Ondata 2c-2 · «Il cielo nel tempo»: l'ora che il dito guarda sul grafico orario. Si azzera chiudendo il foglio,
  // anche se il dito non si e' mai alzato dal grafico.
  // Qui si scrive soltanto: la legge HomeSkyScene, cosi' lo scrub ricompone il cielo e non la Home intera.
  val skyHour = remember(selectedPlace.id) { mutableStateOf<Long?>(null) }
  // Ondata 2c-3 · Coi due pannelli l'orario sta a destra e non si chiude: l'ora si azzera solo quando la pagina cambia.
  val hourlyVisible = HomeDetailSelection.hourlyVisible(detail, twoPane)
  LaunchedEffect(hourlyVisible) { if (!hourlyVisible) skyHour.value = null }
  LaunchedEffect(externalSheetKey) {
    externalSheetLarge = false
    if (externalSheetKey != null) closeSheets()
  }
  LaunchedEffect(officialAlertsOpen) { if (!officialAlertsOpen) officialAlertsLarge = false }
  // Finite le allerte il foglio si chiude. Girando si ritrovano subito ([HomeAlertsMemory]); dopo un processo ucciso l'elenco e' vuoto,
  // e si aspetta un attimo e basta: piu' tardi il foglio salirebbe da solo sopra quello che si sta facendo.
  val noAlerts = state.officialAlerts.isEmpty()
  LaunchedEffect(officialAlertsOpen && noAlerts) {
    if (officialAlertsOpen && noAlerts) {
      delay(AlertsReturnMillis)
      alertsAsked = false
    }
  }
  val otherOpen = summaryOpen || locationOpen || selectedWidget != null || labSheetOpen || externalSheetKey != null || coveredByPage
  LaunchedEffect(noAlerts && otherOpen) { if (noAlerts && otherOpen) alertsAsked = false }
  var pillBounds by remember { mutableStateOf<Rect?>(null) }
  val modalHost = rememberFluidGlassModalHostState()
  val rootModal = LocalFluidGlassModalHostState.current

  // Con FluidGlassSheet a detent (D-04), a Medium il foglio e' vetro liquido che rifrange il cielo
  // animato sotto: il cielo si ferma solo quando il foglio sale a Large (opaco) o la Home e'
  // coperta da una pagina di navigazione.
  val covered = widgetSheetLarge || externalSheetLarge || officialAlertsLarge || locationOpen || coveredByPage
  // Vetro vivo anche durante lo scorrimento e a detent Medium: nessun congelamento su
  // `gridState.isScrollInProgress`. Le sorgenti si fermano soltanto quando la Home e' coperta da
  // un foglio opaco Large, da LocationPane o da un'altra pagina di navigazione.
  val fullyCovered by rememberUpdatedState(covered)
  val frozen = remember { { fullyCovered } }
  // Pubblica il fondale della Home all'host radice (notifiche in-app, tutorial, aggiornamenti).
  PublishScreenBackdrop(
    key = "home",
    backdrop = pageBackdrop.takeIf { glassLevel != GlassLevel.OFF },
    active = !coveredByPage,
  )
  // Anche gli scorrimenti programmatici (es. tocco sulla testata compatta per tornare in cima)
  // aggiornano subito la sonda adattiva della barra e della pillola.
  LaunchedEffect(gridState, contentBackdrop) {
    snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
      .collect { contentBackdrop.notifyChanged() }
  }

  Box(Modifier.fillMaxSize()) {
    // Il velo sta solo nella registrazione: il cielo, disegnato dopo, lo copre tutto.
    Box(Modifier.fillMaxSize().glassMaterialSource(shade).background(BarShade))
    HomeSkyScene(
      state = state,
      headerWeather = headerWeather,
      deps = deps,
      place = selectedPlace,
      sceneBudget = sceneBudget,
      covered = covered,
      gridState = gridState,
      skyHour = skyHour,
      text = collapse.text,
      modifier = Modifier
        .fillMaxSize()
        .glassBackdropSource(canvasBackdrop, frozen = frozen),
    )

    val liveCanvasBackdrop = canvasBackdrop.takeIf { glassLevel != GlassLevel.OFF }
    // Le icone restano vive anche dentro i fogli dettaglio a detent Large: si fermano solo
    // quando un'altra schermata di navigazione copre la Home o il budget scena e' statico.
    ProvideWeatherIconClock(active = !coveredByPage, frameIntervalMillis = sceneBudget.frameIntervalMillis) {
    CompositionLocalProvider(
      LocalContentColor provides MaterialTheme.colorScheme.onSurface,
      LocalFluidCanvasBackdrop provides liveCanvasBackdrop,
      LocalGlassBackdrop provides liveCanvasBackdrop,
      LocalWeatherGlassLevel provides glassLevel,
      LocalFluidGlassQuality provides glassQuality,
      LocalFluidGlassModalHostState provides modalHost,
      LocalHomeNow provides nowMillis,
      LocalMoonDay provides moonDay,
      LocalDailyDay provides dailyDay,
      LocalPrecipitationDetail provides precipitation,
    ) {
      val morphMenu = rememberFluidMorphMenuState()
      val canRefresh = !otherOpen && !officialAlertsOpen && assistant?.active != true &&
        !modalHost.isOnScreen && rootModal?.isOnScreen != true && !morphMenu.isOnScreen && LocalFluidRouteFront.current.value
      // Ondata 2c-3 · La Home di oggi: sul telefono a tutta finestra come sempre, sul tablet nel pannello di sinistra.
      // Gli stessi pezzi nello stesso ordine; cambia solo la scatola che li contiene.
      val todayContent: @Composable BoxScope.() -> Unit = {
        // Le icone nella griglia si mettono in pausa dietro un foglio opaco Large o LocationPane,
        // mentre l'orologio esterno resta attivo per le icone dentro i fogli visibili.
        ProvideWeatherIconClock(active = !covered, frameIntervalMillis = sceneBudget.frameIntervalMillis) {
        HomeGrid(
          state = state,
          headerWeather = headerWeather,
          onOpenRoutines = onOpenRoutines,
          onOpenSummary = { summaryOpen = true },
          onOpenOfficialAlerts = { alertsAsked = true },
          sharedWithYou = sharedWithYou,
          gridState = gridState,
          quality = glassQuality,
          overscroll = overscroll,
          collapse = collapse,
          flingBehavior = platformFling,
          order = order,
          drag = drag,
          onMove = { dragged, target -> liveOrder = GridReorder.moved(order, dragged, target) },
          onDrop = {
            val finalOrder = liveOrder
            // A salvataggio finito l'ordine torna a essere quello salvato: tenendo `liveOrder` per sempre, la griglia
            // ignorava ogni aggiornamento successivo dell'ordine (per esempio dalle impostazioni). Non prima: due
            // spostamenti ravvicinati partirebbero dallo stesso ordine.
            if (finalOrder != null) scope.launch {
              try {
                deps.layoutStore.setOrder(finalOrder)
              } finally {
                if (liveOrder === finalOrder) liveOrder = null
              }
            }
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
            .homeRefresh(refresh.takeIf { canRefresh })
            .glassBackdropSource(contentBackdrop, frozen = frozen),
        )

        CompactHeader(
          temperatureC = headerWeather.temperatureC,
          gridState = gridState,
          collapse = collapse,
          backdrop = barBackdrop,
          onTap = { scope.launch { if (reducedMotion) gridState.scrollToItem(0) else gridState.animateScrollToItem(0) } },
          hidden = assistant?.active == true,
          kind = headerWeather.kind,
          night = state.night,
          modifier = Modifier.align(Alignment.TopCenter).fluidGlassModalObscured(),
        )
        }
      }
      val todayBar: @Composable BoxScope.() -> Unit = {
        HomeFloatingBar(
          locationName = if (selectedPlace.isGps) state.locationName else selectedPlace.name,
          backdrop = barBackdrop,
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
          isGps = selectedPlace.isGps,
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
      // non e' finito. Niente disco che galleggia: sta a meta' dello spazio aperto. Nascosta non c'e' proprio: gira anche
      // con alfa zero, e chiederebbe ogni fotogramma dello schermo finche' la Home e' aperta.
      val spinning by remember(overscroll) { derivedStateOf { overscroll.refreshPull > 0f } }
      val todaySpinner: @Composable BoxScope.() -> Unit = {
        if (state.refreshing || spinning) FluidSpinner(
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
              modifier = Modifier.glassBackdropSource(detailBackdrop, frozen = frozen),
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
        state = state,
        onDetentChange = { detent -> officialAlertsLarge = detent == FluidSheetDetent.Large },
        onDismiss = {
          officialAlertsLarge = false
          alertsAsked = false
        },
      )
      sheets { detent -> externalSheetLarge = detent == FluidSheetDetent.Large }

      if (!twoPane) todayBar()
      FluidMorphMenuHost(state = morphMenu, backdrop = barBackdrop)

      LocationPane(
        open = locationOpen,
        origin = { pillBounds },
        places = places,
        selectedId = selectedPlace.id,
        search = { deps.geocodingClient.search(it) },
        sharedPlaces = sharedPlaces,
        onDismiss = { locationOpen = false },
        onSelect = { place -> deps.selectedPlaceStore.select(place.id) },
        onSaveAndSelect = { place, expectedWipeGen ->
          scope.launch {
            changeSavedPlace(
              write = { deps.savedLocations.save(place, expectedWipeGeneration = expectedWipeGen) },
              onFailure = { placeWarning(R.string.shared_forecast_save_failed) },
            ) {
              deps.selectedPlaceStore.select(place.id)
              haptics.play(FluidHapticEvent.Confirm)
            }
          }
        },
        onRemove = { place ->
          scope.launch {
            changeSavedPlace(
              write = { deps.savedLocations.removeIfValid(place.id) },
              onFailure = { placeWarning(R.string.loc_remove_failed) },
            ) {
              if (place.id == deps.selectedPlaceStore.current()) deps.selectedPlaceStore.select(Place.GPS_ID)
              haptics.play(FluidHapticEvent.Reject)
            }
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
      val ariaContext = state.ariaContext(
        placeId = selectedPlace.id,
        placeName = resolvedPlaceName,
        headerWeather = headerWeather,
        activeWidget = if (twoPane) detail.pane.takeIf { detail.labPane == null } else selectedWidget,
      )
      overlay(pageBackdrop, ariaContext)
      // Ultimo nella scatola: i fogli di vetro (dettaglio, Benchmark, Segnalazione, LocationPane)
      // stanno sopra la barra, il menu' e la pillola compressa dell'assistente.
      FluidGlassModalHost(state = modalHost, backdrop = pageBackdrop)
    }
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
private const val LOCATION_PROPOSAL_KEY = "location_proposal"
private const val ROUTINES_KEY = "routines"
private const val SHARED_WITH_YOU_KEY = "shared_with_you"

// La griglia non e' una FluidScreen e setRefresh e' interno all'engine.
@Composable
internal fun Modifier.homeRefresh(onRefresh: (() -> Unit)?): Modifier {
  val refresh by rememberUpdatedState(onRefresh)
  fun request(): Boolean {
    val action = refresh ?: return false
    action()
    return true
  }
  fun shortcut(event: android.view.KeyEvent): Boolean =
    event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
      event.keyCode == android.view.KeyEvent.KEYCODE_R && event.hasModifiers(android.view.KeyEvent.META_CTRL_ON) && request()

  // Dopo un tocco il primo tasto puo' non trovare il fuoco su nessun componente.
  val view = LocalView.current
  DisposableEffect(view) {
    val listener = ViewCompat.OnUnhandledKeyEventListenerCompat { _, event -> shortcut(event) }
    ViewCompat.addOnUnhandledKeyEventListener(view, listener)
    onDispose { ViewCompat.removeOnUnhandledKeyEventListener(view, listener) }
  }
  val label = stringResource(R.string.a11y_refresh_home)
  val today = stringResource(R.string.home_pane_today_a11y)
  return onPreviewKeyEvent { shortcut(it.nativeKeyEvent) }.semantics {
    if (onRefresh != null) {
      contentDescription = today
      customActions = listOf(CustomAccessibilityAction(label, ::request))
    }
  }
}

@Composable
internal fun HomeGrid(
  state: HomeUiState,
  headerWeather: HomeHeaderWeather,
  onOpenRoutines: () -> Unit,
  onOpenSummary: () -> Unit,
  onOpenOfficialAlerts: () -> Unit,
  sharedWithYou: (@Composable () -> Unit)?,
  gridState: LazyGridState,
  quality: FluidGlassQuality,
  collapse: HeaderCollapseState,
  flingBehavior: FlingBehavior,
  order: List<String>,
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
  val moveBefore = stringResource(R.string.a11y_move_before)
  val moveAfter = stringResource(R.string.a11y_move_after)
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
  // Una tessera a mezza larghezza ci sta finche' il suo titolo si legge intero; se no va a tutta riga.
  val measurer = rememberTextMeasurer()
  val halfTitles = HomeWidget.entries.filter { it.span == 1 }.map { stringResource(it.titleRes).uppercase() }
  val halfTitleStyle = tileTitleStyle(half = true)
  val widestTitle = remember(halfTitles, halfTitleStyle, density) {
    with(density) { halfTitles.maxOf { measurer.measure(it, halfTitleStyle, maxLines = 1).size.width }.toDp().value }
  }
  val gridShape by remember(availableWidthDp, windowInfo, density, widestTitle) {
    derivedStateOf {
      val width = availableWidthDp?.invoke() ?: with(density) { windowInfo.containerSize.width.toDp().value }
      val isWide = width >= HomeWidget.WIDE_MIN_WIDTH_DP
      val room = width - (if (isWide) 24f else 14f) * 2
      val columns = HomeWidget.columnsFor(room)
      val half = (room - TileGap.value * (columns - 1)) / columns
      GridShape(isWide, columns, halvesFit = half - TileTitleChrome.value >= widestTitle)
    }
  }
  val halfHeights = remember { mutableStateMapOf<String, Int>() }
  val sidePadding = if (gridShape.wide) 24.dp else 14.dp
  val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  // Chi ha gia' l'app non ripassa dal primo avvio: «Consenti sempre» glielo si propone qui, una volta sola.
  val location = rememberLocationAccess()
  val alwaysProposal = rememberAlwaysLocationProposal(location)
  LazyVerticalGrid(
    columns = GridCells.Fixed(gridShape.columns),
    state = gridState,
    flingBehavior = flingBehavior,
    overscrollEffect = null,
    modifier = modifier
      // Durante i lanci veloci scala con continuita' il costo della rifrazione senza mai congelare il vetro.
      .nestedScroll(remember(quality) { fluidGlassQualityScrollConnection(quality) })
      .fluidOverscrollEdge(overscroll)
      .fluidOverscrollContent(overscroll)
      // Il cielo di questo riquadro finisce qui: sul tablet a destra c'e' l'altro.
      .onGloballyPositioned {
        val left = it.positionInRoot().x
        collapse.text.openPx = left + it.size.width
        collapse.text.pane = if (twoPane) left..(left + it.size.width) else null
      }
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
      bottom = maxOf(104.dp + navBarBottom, extraBottomPadding + navBarBottom + 24.dp),
    ),
    horizontalArrangement = Arrangement.spacedBy(TileGap),
    verticalArrangement = Arrangement.spacedBy(TileGap),
  ) {
    item(key = HEADER_KEY, span = { GridItemSpan(maxLineSpan) }) {
      HomeHeader(
        state = state,
        headerWeather = headerWeather,
        gridState = gridState,
        collapse = collapse,
        onOpenSummary = onOpenSummary,
        onOpenWidget = onOpenWidget,
        onOpenOfficialAlerts = onOpenOfficialAlerts,
      )
    }
    if (state.officialAlerts.isNotEmpty() && !state.hasSevereAlert) {
      item(key = OFFICIAL_ALERTS_KEY, span = { GridItemSpan(maxLineSpan) }) {
        OfficialAlertBanner(alerts = state.officialAlerts, zone = state.placeZone, onClick = onOpenOfficialAlerts)
      }
    } else if (state.officialAlerts.isEmpty() && state.officialAlertsUnverified) {
      item(key = OFFICIAL_ALERTS_KEY, span = { GridItemSpan(maxLineSpan) }) {
        OfficialAlertsUnverifiedRow(officialAlertsSite(state.officialAlertsSource))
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
        BarometerAlertRow(verdict, onClick = { onOpenWidget(HomeWidget.PRESSURE) })
      }
    }
    if (alwaysProposal.visible) {
      item(key = LOCATION_PROPOSAL_KEY, span = { GridItemSpan(maxLineSpan) }) {
        AlwaysLocationCard(
          onAllow = {
            alwaysProposal.answered()
            location.requestAlways()
          },
          onRefuse = alwaysProposal.answered,
        )
      }
    }

    itemsIndexed(
      items = visible,
      key = { _, id -> id },
      span = { _, id ->
        val span = HomeWidget.entries.firstOrNull { it.id == id }?.spanIn(maxLineSpan) ?: maxLineSpan
        GridItemSpan(if (span == 1 && !gridShape.halvesFit) 2 else span)
      },
    ) { index, id ->
      val widget = HomeWidget.entries.firstOrNull { it.id == id } ?: return@itemsIndexed
      fun moveTo(target: String): Boolean {
        if (drag.draggingKey != null) return false
        onMove(id, target)
        onDrop()
        return true
      }
      val dragging = drag.draggingKey == id
      // La prima tessera fa da ancora ai due suggerimenti della griglia (fase 21).
      val anchor = if (order.firstOrNull() == id) Modifier.fluidTutorialAnchor("home_first_tile") else Modifier
      GlassTile(
        onClick = { onOpenWidget(widget) },
        onClickLabel = stringResource(R.string.a11y_open_widget, stringResource(widget.titleRes)),
        highlighted = selectedPane != null && widget == selectedPane,
        modifier = anchor
          .semantics {
            if (selectedPane != null) selected = widget == selectedPane
            if (visible.size > 1) customActions = buildList {
              visible.getOrNull(index - 1)?.let { add(CustomAccessibilityAction(moveBefore) { moveTo(it) }) }
              visible.getOrNull(index + 1)?.let { add(CustomAccessibilityAction(moveAfter) { moveTo(it) }) }
            }
          }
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
        Column(if (widget.span == 1 && gridShape.halvesFit) Modifier.tallestOf(halfHeights, id) else Modifier) {
          TileTitle(stringResource(widget.titleRes), widgetIcon(widget), widgetIconTint(widget), half = widget.span == 1)
          WidgetTileContent(widget = widget, state = state)
        }
      }
    }

    if (labModel != null) {
      homeLabSection(pages = labPages, model = labModel, selected = selectedLab, twoPane = twoPane, onOpen = onOpenLab)
    }
  }
}

/** Alta almeno quanto la piu' alta di [heights], dove scrive la sua altezza: due tessere affiancate finiscono pari. */
private fun Modifier.tallestOf(heights: MutableMap<String, Int>, id: String) = layout { measurable, constraints ->
  val content = measurable.measure(constraints)
  heights[id] = content.height
  layout(content.width, heights.values.max()) { content.place(0, 0) }
}

/** Il velo dietro i vetri della barra: il bianco pieno scende a 0,58. */
internal val BarShade = Color.Black.copy(alpha = 0.42f)

/** La griglia di adesso: larga (tablet), quante colonne, e se nelle tessere a mezza larghezza ci stanno i titoli. */
private data class GridShape(val wide: Boolean, val columns: Int, val halvesFit: Boolean)

private val TileGap = 12.dp

private val TileTitleGap = 4.dp

/** Quello che in una tessera sta accanto al titolo: i margini, l'icona, il suo spazio e la freccia. */
private val TileTitleChrome = 16.dp * 2 + 16.dp + TileTitleGap + 15.dp

/** Nelle tessere a mezza larghezza le lettere stanno piu' vicine: «QUALITÀ ARIA» ci sta tutta anche a 360 dp. */
@Composable
private fun tileTitleStyle(half: Boolean) = MaterialTheme.typography.labelMedium.copy(
  fontWeight = FontWeight.SemiBold, letterSpacing = if (half) 0.sp else 0.6.sp,
)

/**
 * La riga in cima a una tessera, la stessa per tutte. [opens]: la tessera si apre, e la freccia lo dice; se no raccoglie un
 * gruppo di cose, e il titolo ne e' l'intestazione.
 */
@Composable
internal fun TileTitle(title: String, icon: ImageVector, tint: Color, half: Boolean = false, opens: Boolean = true) {
  Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
    FluidIcon(imageVector = icon, contentDescription = null, tint = tint, size = 16.dp)
    Spacer(Modifier.size(if (half) TileTitleGap else 6.dp))
    Text(
      text = title.uppercase(),
      style = tileTitleStyle(half),
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.weight(1f).then(if (opens) Modifier else Modifier.semantics { heading(); contentDescription = title }),
    )
    if (opens) {
      FluidIcon(
        imageVector = FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.40f),
        size = 15.dp,
      )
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

private fun widgetIconTint(widget: HomeWidget): Color = when (widget) {
  HomeWidget.NOWCAST -> WeatherColors.Storm
  HomeWidget.HOURLY -> WeatherColors.CloudLight
  HomeWidget.DAILY -> WeatherColors.SunSoft
  HomeWidget.PRECIPITATION -> WeatherColors.Rain
  HomeWidget.PRESSURE -> WeatherColors.Pressure
  HomeWidget.AIR_QUALITY -> WeatherColors.CloudLight
  HomeWidget.SUN -> WeatherColors.Sun
  HomeWidget.MOON -> WeatherColors.Moon
  HomeWidget.DETAILS -> WeatherColors.CloudLight
}

// ------------------------------------------------------------------------------------ testata

@Composable
internal fun HomeHeader(
  state: HomeUiState,
  headerWeather: HomeHeaderWeather,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
  onOpenSummary: () -> Unit,
  onOpenWidget: (HomeWidget) -> Unit,
  onOpenOfficialAlerts: () -> Unit,
) {
  val headerLifecycle = LocalLifecycleOwner.current.lifecycle
  var chipNowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(headerLifecycle) {
    headerLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        chipNowMillis = System.currentTimeMillis()
        delay(60_000L)
      }
    }
  }
  val placeZone = state.placeZone
  val decisionChips = remember(state.fusedHours, state.nextHours, state.weatherBrief, state.airQuality, state.dataAtMillis, chipNowMillis / 60_000L, placeZone) {
    HomeDecisionChips.evaluate(state, chipNowMillis, placeZone)
  }
  Column(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().onSizeChanged { collapse.labelsPx = it.height.toFloat() }) {
      HomeWeatherHero(state, headerWeather, gridState, collapse)
      // Arancione e rossa vengono prima di tutto il resto.
      if (state.hasSevereAlert) {
        OfficialAlertBanner(state.officialAlerts, placeZone, Modifier.padding(bottom = HeaderGap), onOpenOfficialAlerts)
      }
      if (decisionChips.isNotEmpty()) {
        HomeDecisionChipRow(
          chips = decisionChips,
          onOpenWidget = onOpenWidget,
          zone = placeZone,
          modifier = Modifier.padding(bottom = HeaderGap),
        )
      }
    }
    HomeRainOverview(
      brief = state.weatherBrief,
      locationName = state.locationName.orEmpty(),
      onOpenSummary = onOpenSummary,
      showCurrent = false,
      nextHours = state.nextHours,
      modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
  }
}

@Composable
internal fun HomeWeatherHero(
  state: HomeUiState,
  headerWeather: HomeHeaderWeather,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
) {
  val shadow = Shadow(color = Color.Black.copy(alpha = 0.38f), blurRadius = 16f)
  // In orizzontale (tablet, 2026-09-26) l'altezza e' poca e la testata da telefono ne prendeva
  // quasi meta': un po' meno aria sopra e una temperatura un filo piu' piccola, e le tessere
  // cominciano dove l'occhio le cerca.
  val window = LocalWindowInfo.current.containerSize
  val landscape = window.width > window.height
  val bottomPadding = with(LocalDensity.current) { HeroBottom.toPx() }
  Box(
    contentAlignment = Alignment.TopCenter,
    modifier = Modifier
      .fillMaxWidth()
      // Dalla cima dello schermo, barra di stato compresa: fin li' il cielo si fa piu' profondo.
      .onSizeChanged { collapse.text.bottomPx = it.height - bottomPadding }
      .statusBarsPadding()
      .padding(top = if (landscape) 14.dp else 32.dp, bottom = HeroBottom)
      // La testata misura da sola il proprio viaggio: e' la sua altezza.
      .onSizeChanged { collapse.travelPx = it.height.toFloat() }
      .graphicsLayer {
        // Parallasse: la testata scorre a meta' velocita' della pagina e sfuma prima di
        // toccare la barra compatta. Legge lo stato QUI, cosi' invalida solo il disegno.
        val travel = collapse.travelPx
        val offset = minOf(collapse.scrolledPx(gridState), travel)
        val progress = HeaderCollapse.progress(offset, travel)
        translationY = offset * 0.45f
        alpha = (1f - progress * 1.25f).coerceIn(0f, 1f)
      },
  ) {
    val column = remember { arrayOfNulls<LayoutCoordinates>(1) }
    // Larga quanto la scritta piu' larga: e' la colonna in cui il cielo tiene a bada la luce del sole (TextOnSky).
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.onGloballyPositioned {
        val at = it.positionInRoot().x
        column[0] = it
        collapse.text.leftPx = at
        collapse.text.rightPx = at + it.size.width
      },
    ) {
      val units = rememberUnitFormatter()
      Text(
        text = state.locationName ?: if (state.hasLocation) stringResource(R.string.place_my_location) else stringResource(R.string.place_unknown),
        style = MaterialTheme.typography.headlineSmall.copy(
          fontWeight = FontWeight.Medium,
          shadow = shadow,
        ),
        color = Color.White,
        textAlign = TextAlign.Center,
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
      // La riga piu' stretta della testata: col testo doppio il sole passa accanto a lei.
      val row = Modifier.onGloballyPositioned {
        // Contata dalla fine della colonna, che sta ferma mentre la pagina scorre.
        val texts = column[0]?.takeIf(LayoutCoordinates::isAttached) ?: return@onGloballyPositioned
        val top = collapse.text.bottomPx - texts.size.height + it.positionInParent().y
        collapse.text.numberTopPx = top
        collapse.text.numberBottomPx = top + it.size.height
        collapse.text.numberRightPx = it.positionInRoot().x + it.size.width
      }
      if (headerWeather.temperatureC != null) {
        FluidNumericText(
          text = units.degrees(headerWeather.temperatureC),
          value = headerWeather.temperatureC,
          style = heroStyle,
          color = Color.White,
          modifier = row,
        )
      } else {
        Text(
          text = "—",
          style = heroStyle,
          color = Color.White,
          modifier = row,
        )
      }
      val conditionLabel = headerWeather.kind?.labelRes()?.let { stringResource(it) } ?: if (state.loading) "…" else ""
      if (headerWeather.kind != null || conditionLabel.isNotEmpty()) {
        // Una condizione lunga col testo grande va sotto la sua icona, non spezzata accanto.
        FlowRow(
          itemVerticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
          modifier = Modifier.padding(top = 2.dp),
        ) {
          if (headerWeather.kind != null) {
            AnimatedWeatherIcon(
              kind = headerWeather.kind,
              size = if (landscape) 28.dp else 34.dp,
              night = state.night,
            )
          }
          if (conditionLabel.isNotEmpty()) {
            Text(
              text = conditionLabel,
              style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Medium,
                shadow = shadow,
              ),
              color = Color.White,
              textAlign = TextAlign.Center,
            )
          }
        }
      }
      if (state.maxC != null && state.minC != null) {
        Text(
          text = stringResource(R.string.home_max_min, units.degrees(state.maxC), units.degrees(state.minC)),
          style = MaterialTheme.typography.titleSmall.copy(
            fontWeight = FontWeight.Medium,
            shadow = shadow,
          ),
          color = Color.White,
          modifier = Modifier.padding(top = 4.dp),
        )
      }
      // L'eta' dei dati, una riga sola e solo qui: le tessere non si marcano (decisione dell'utente).
      // `dataAtMillis` e' fisso ma "adesso" no, quindi senza un orologio la riga si congelerebbe su
      // "aggiornato 2 h fa" per sempre. Il battito e' della testata: esce di composizione con lei.
      val heroLifecycle = LocalLifecycleOwner.current.lifecycle
      var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
      LaunchedEffect(heroLifecycle) {
        heroLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
          while (true) {
            nowMillis = System.currentTimeMillis()
            delay(60_000L)
          }
        }
      }
      val age = dataAgeLabel(LocalContext.current.resources, state.dataAtMillis, nowMillis, state.loading)
      if (age != null) {
        Text(
          text = age,
          style = MaterialTheme.typography.labelMedium,
          color = Color.White,
          modifier = Modifier
            .padding(top = 8.dp)
            .background(Color.Black.copy(alpha = 0.22f), FluidCapsuleShape)
            .border(0.75.dp, Color.White.copy(alpha = 0.16f), FluidCapsuleShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        )
      }
    }
  }
}

/** Lo spazio sotto l'ultima riga della testata. */
private val HeroBottom = 18.dp

/** Lo spazio sotto l'allerta e sotto le etichette della testata. */
private val HeaderGap = 12.dp

/** Quanto si aspettano le allerte per rimettere il loro foglio dov'era. */
private const val AlertsReturnMillis = 1_500L

// Il giorno di calendario resta lo stesso anche se girando il tablet il foglio diventa il pannello di destra.
internal val LocalMoonDay = compositionLocalOf<MutableState<Long?>?> { null }
internal val LocalDailyDay = compositionLocalOf<MutableState<Long?>?> { null }

@Composable
internal fun rememberDetailDay(placeId: Long): MutableState<Long?> =
  rememberDetailValue(placeId, null)

internal val LocalPrecipitationDetail = compositionLocalOf<PrecipitationDetail?> { null }

internal class PrecipitationDetail(
  val day: MutableState<Long?>,
  val window: MutableState<Int>,
  val hoursExpanded: MutableState<Boolean>,
  val sourcesExpanded: MutableState<Boolean>,
  val overviewExpanded: MutableState<Boolean>,
)

@Composable
internal fun rememberPrecipitationDetail(placeId: Long): PrecipitationDetail {
  val day = rememberDetailDay(placeId)
  val window = rememberDetailValue(placeId, 0)
  val hours = rememberDetailValue(placeId, false)
  val sources = rememberDetailValue(placeId, false)
  val overview = rememberDetailValue(placeId, false)
  return remember(placeId) { PrecipitationDetail(day, window, hours, sources, overview) }
}

@Composable
private fun <T> rememberDetailValue(placeId: Long, first: T): MutableState<T> =
  rememberSaveable(placeId, saver = savedFor(placeId, first)) { mutableStateOf(first) }

/**
 * Salva uno stato insieme al posto a cui si riferisce. Dopo un processo ucciso la Home riparte da «La mia posizione»: il foglio di
 * un'altra localita' si riaprirebbe coi dati di qui, quindi con un posto diverso si riparte da [first].
 */
@Suppress("UNCHECKED_CAST")
private fun <T> savedFor(place: Long, first: T): Saver<MutableState<T>, Any> = listSaver<MutableState<T>, Any?>(
  save = { listOf(place, it.value) },
  restore = { saved -> mutableStateOf(if (saved[0] == place) saved[1] as T else first) },
)

/** La pillola compatta, sotto la barra di stato. */
private val CompactTop = 6.dp

/** Il posto dell'ombra sotto la pillola: chi sfuma si disegna su un foglio a parte, e oltre il suo bordo si taglia. */
private val CompactShade = 32.dp
private const val CompactLeaveMillis = 170
private const val CompactLeaveScale = 0.88f

/**
 * La pillola compatta che prende il posto della testata quando questa e le sue etichette se ne sono andate: prima le
 * coprirebbe. Dice com'e' adesso e non dove: il nome del posto sta gia' nella barra in basso. Stesso vetro della barra. Un
 * tocco riporta in cima.
 */
@Composable
internal fun CompactHeader(
  temperatureC: Double?,
  gridState: LazyGridState,
  collapse: HeaderCollapseState,
  backdrop: GlassBackdropState,
  onTap: () -> Unit,
  /** Con l'assistente in scena la riga compatta si ritira: e' proprio dove arriva l'aureola. */
  hidden: Boolean,
  modifier: Modifier = Modifier,
  kind: WeatherKind? = null,
  night: Boolean = false,
) {
  // L'ultima etichetta e' sopra la pillola: da qui la pillola non copre piu' niente della testata.
  val above = with(LocalDensity.current) { (HeaderGap + CompactTop).toPx() } + WindowInsets.statusBars.getTop(LocalDensity.current)
  val collapsed by remember(gridState, collapse, above) {
    derivedStateOf { collapse.scrolledPx(gridState) >= collapse.labelsPx - above }
  }
  val units = rememberUnitFormatter()
  val now = listOfNotNull(temperatureC?.let { units.degrees(it) }, kind?.labelRes()?.let { stringResource(it) })
  val visible = collapsed && !hidden && now.isNotEmpty()
  // Cambiando luogo il dato puo' sparire mentre la pillola se ne va: fino in fondo dice quello che diceva.
  var said by remember { mutableStateOf(now to kind) }
  if (visible) SideEffect { said = now to kind }
  val (words, sign) = if (visible) now to kind else said
  // Compare **per lente**, dal piano flottante dell'engine. Se ne va invece tutta insieme, vetro e scritta: FW-34, togliere con la
  // R40. L'uscita dell'engine svuota subito la capsula e la lascia un terzo di secondo sopra la testata che torna, tagliandone il
  // numero. Quando non si vede piu' il contenitore si rifa' da capo, cosi' la capsula vuota non la disegna nessuno.
  val still = LocalFluidMotionPolicy.current.reducedMotion
  val leaving = remember { Animatable(0f) }
  var composed by remember { mutableStateOf(visible) }
  var round by remember { mutableIntStateOf(0) }
  LaunchedEffect(visible) {
    if (visible) {
      if (composed) leaving.animateTo(0f, tween(CompactLeaveMillis)) else leaving.snapTo(0f)
      composed = true
    } else if (composed) {
      leaving.animateTo(1f, tween(CompactLeaveMillis))
      composed = false
      round++
    }
  }
  key(round) {
    // Largo quanto la Home e sempre alto uguale: la pillola non sposta l'origine del vetro.
    FluidGlassContainer(
      modifier.graphicsLayer {
        alpha = 1f - leaving.value
        val scale = if (still) 1f else 1f - (1f - CompactLeaveScale) * leaving.value
        scaleX = scale
        scaleY = scale
        transformOrigin = TransformOrigin(0.5f, 0f)
      }.statusBarsPadding().padding(top = CompactTop, bottom = CompactShade).fillMaxWidth().heightIn(min = 48.dp),
    ) {
      Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        if (composed) {
          FluidGlassButton(
            text = words.joinToString("  ·  "),
            leading = sign?.let { activeKind ->
              { AnimatedWeatherIcon(kind = activeKind, size = 20.dp, night = night) }
            },
            onClick = onTap,
            backdrop = backdrop,
          )
        }
      }
    }
  }
}

// -------------------------------------------------------------------------------------- righe

/** Ordina le allerte ufficiali per gravita' CAP / MeteoAlarm / NWS decrescente (stabile a parita'). */
internal fun sortOfficialAlerts(alerts: List<OfficialAlert>): List<OfficialAlert> =
  alerts.sortedByDescending { it.severityRank() }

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

/**
 * L'allerta ufficiale piu' grave, in Home: livello, pericolo e quando. Area, fonte, ora di emissione e avvertenza stanno
 * nel foglio che si apre toccando.
 */
@Composable
internal fun OfficialAlertBanner(alerts: List<OfficialAlert>, zone: ZoneId, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val ordered = remember(alerts) { sortOfficialAlerts(alerts) }
  val lead = ordered.firstOrNull() ?: return
  val accent = WeatherColors.alertLevel(lead.level)
  val openLabel = stringResource(R.string.a11y_open_widget, stringResource(R.string.home_official_alerts_title))
  GlassTile(
    onClick = onClick,
    onClickLabel = openLabel,
    accent = accent,
    modifier = modifier.testTag("home_official_alert_banner"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      FluidIcon(
        imageVector = FluidIcons.Warning,
        contentDescription = null,
        tint = accent,
        size = 22.dp,
      )
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1f)) {
        // Livello e pericolo vanno a capo ma non si tagliano: quattro righe bastano anche al testo doppio.
        Text(
          text = lead.displayTitle(LocalContext.current),
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 4,
          overflow = TextOverflow.Ellipsis,
        )
        val more = ordered.size - 1
        val details = listOfNotNull(
          lead.spokenWhen(LocalContext.current, zone, System.currentTimeMillis()),
          if (more > 0) pluralStringResource(R.plurals.home_official_alert_more, more, more) else null,
        )
        if (details.isNotEmpty()) {
          Text(
            text = details.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
      Spacer(Modifier.width(6.dp))
      FluidIcon(
        imageVector = FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
        size = 18.dp,
      )
    }
  }
}

/** Dove guardare a mano le allerte del posto. Senza paese non si manda da nessuna parte: Toronto non e' su weather.gov. */
internal fun officialAlertsSite(source: OfficialAlertSource?): String? = when (source) {
  OfficialAlertSource.METEOALARM -> "meteoalarm.org"
  OfficialAlertSource.NWS -> "weather.gov"
  null -> null
}

/**
 * Il posto non si riconosce fra le aree del servizio, o il servizio non ha risposto: si dice, invece di lasciar credere
 * che sia tutto tranquillo.
 */
@Composable
internal fun OfficialAlertsUnverifiedRow(site: String?) {
  val uriHandler = LocalUriHandler.current
  GlassTile(onClick = site?.let { { runCatching { uriHandler.openUri("https://$it") } } }) {
    Text(
      text = listOfNotNull(
        stringResource(R.string.home_official_alerts_unverified), site?.let { stringResource(R.string.official_alerts_see_site, it) },
      ).joinToString(" "),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

@Composable
internal fun OfficialAlertsSheet(
  visible: Boolean,
  state: HomeUiState,
  onDetentChange: (FluidSheetDetent) -> Unit,
  onDismiss: () -> Unit,
) {
  val zone = state.placeZone
  val ordered = remember(state.officialAlerts) { sortOfficialAlerts(state.officialAlerts) }
  val uriHandler = LocalUriHandler.current
  BlackSheet(
    title = stringResource(R.string.home_official_alerts_title),
    onDismiss = onDismiss,
    visible = visible,
    onDetentChange = onDetentChange,
  ) {
    // L'ultimo controllo non e' riuscito: queste sono di quello prima.
    if (state.officialAlertsUnverified) {
      BlackSheetNote(stringResource(R.string.home_official_alerts_kept))
      Spacer(Modifier.height(10.dp))
    }
    ordered.forEachIndexed { index, alert ->
      if (index > 0) Spacer(Modifier.height(12.dp))
      val accent = WeatherColors.alertLevel(alert.level)
      Row(verticalAlignment = Alignment.CenterVertically) {
        FluidIcon(
          imageVector = FluidIcons.Warning,
          contentDescription = null,
          tint = accent,
          size = 18.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
          text = alert.displayTitle(LocalContext.current),
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
          color = Color.White,
        )
      }
      alert.areaDescription?.takeIf { it.isNotBlank() }?.let { area ->
        BlackSheetNote("${stringResource(R.string.notif_official_area).trimEnd()} $area")
      }
      alert.whenLine(LocalContext.current, zone, System.currentTimeMillis())?.let { BlackSheetNote(it) }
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
      val context = LocalContext.current
      val sourceLine = buildString {
        append(stringResource(R.string.notif_official_source).trimEnd())
        append(' ')
        append(alert.sourceLine(context, zone))
        alert.sender?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
      }
      BlackSheetNote(sourceLine)
      BlackSheetNote(stringResource(R.string.notif_official_verbatim).trim())
      val link = alert.link?.takeIf(::isReadableOfficialBulletinLink)
      if (link != null) {
        Spacer(Modifier.height(8.dp))
        FluidButton(
          text = stringResource(R.string.home_official_alert_open_source),
          style = FluidButtonStyle.Tinted,
          grip = FluidPressGrip.YieldsToScroll,
          leading = {
            FluidIcon(
              imageVector = FluidIcons.OpenInNew,
              contentDescription = null,
              size = 16.dp,
            )
          },
          onClick = { runCatching { uriHandler.openUri(link) } },
        )
      }
    }
    // L'avvertenza che i termini di MeteoAlarm chiedono a chi ne ridistribuisce gli avvisi.
    if (ordered.any { it.source == OfficialAlertSource.METEOALARM }) {
      Spacer(Modifier.height(12.dp))
      BlackSheetNote(stringResource(R.string.official_alert_delay))
    }
  }
}

/**
 * L'avviso del barometro: compare solo quando ha qualcosa da dire e apre la pagina Pressione. Vetro neutro e azzurro
 * pioggia, mai i colori dei livelli: quelli dicono «allerta ufficiale».
 */
@Composable
internal fun BarometerAlertRow(verdict: NowcastVerdict, onClick: () -> Unit) {
  val strongest = verdict.windows.maxByOrNull { it.probability }
  GlassTile(
    onClick = onClick,
    onClickLabel = stringResource(R.string.a11y_open_widget, stringResource(HomeWidget.PRESSURE.titleRes)),
    modifier = Modifier.fluidTutorialAnchor("home_alert").testTag("home_barometer_alert"),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      FluidIcon(
        imageVector = FluidIcons.Speed,
        contentDescription = null,
        tint = WeatherColors.RainLight,
        size = 20.dp,
      )
      Spacer(Modifier.size(10.dp))
      Column(Modifier.weight(1f)) {
        Text(
          text = stringResource(if (verdict.level == AlertLevel.ALLERTA) R.string.notif_nowcast_title else R.string.home_barometer_watch),
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
        )
        if (strongest != null) {
          Text(
            text = stringResource(R.string.home_banner_rain, stringResource(windowLabelRes(strongest.window)).lowercase(), (strongest.probability * 100).toInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
      Spacer(Modifier.width(6.dp))
      FluidIcon(
        imageVector = FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
        size = 18.dp,
      )
    }
  }
}

@Composable
internal fun AlwaysLocationCard(onAllow: () -> Unit, onRefuse: () -> Unit) {
  GlassTile(modifier = Modifier.testTag("home_always_location")) {
    Text(
      text = stringResource(R.string.location_always_title),
      style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
      color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(4.dp))
    Text(
      text = alwaysLocationOffer(),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    Spacer(Modifier.height(10.dp))
    // Una cosa da fare e un modo per dire di no: la seconda e' solo una scritta, non un altro tasto uguale.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
      FluidButton(alwaysLocationLabel(), onAllow, style = FluidButtonStyle.Tinted, grip = FluidPressGrip.YieldsToScroll)
      // Bianca: sul vetro il colore del tempo di adesso non si legge.
      MaterialTheme(MaterialTheme.colorScheme.copy(primary = MaterialTheme.colorScheme.onSurface)) {
        FluidButton(stringResource(R.string.location_always_refuse), onRefuse, style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll)
      }
    }
  }
}

// ------------------------------------------------------------------------------ trascinamento

/** Il guscio dei gesti attorno a [GridReorder]: pointer nello spazio della griglia. */
internal class GridDragController(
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
