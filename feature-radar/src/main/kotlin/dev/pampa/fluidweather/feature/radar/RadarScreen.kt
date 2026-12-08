package dev.pampa.fluidweather.feature.radar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.map.FluidMapGlassHost
import dev.antigravity.fluidengine.map.FluidMapStyles
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlass
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroup
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupItem
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupOrientation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonGroupSeparator
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidScrubber
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.fluidGlass
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Layers
import dev.antigravity.fluidengine.ui.fluid.icons.Map
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.antigravity.fluidengine.ui.fluid.icons.Pause
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.data.ProviderKeysStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.BlurOn
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.PointNow
import dev.pampa.fluidweather.core.weather.PointWeatherClient
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Tutto quello che il radar tocca; lo costruisce :app dal suo grafo. */
class RadarDependencies(
  /** Il tema dell'app: la mappa e i controlli lo seguono, chiaro compreso. */
  val engineSettings: EngineSettingsStore,
  val rainViewer: RainViewerClient,
  val pointWeather: PointWeatherClient,
  val savedLocations: SavedLocationsRepository,
  val selectedPlaceStore: SelectedPlaceStore,
  val locationProvider: LocationProvider,
  val providerKeys: ProviderKeysStore,
)

/** Adattatore interno fra [RadarDependencies] e la UI, per prove Compose/Robolectric deterministiche. */
internal class RadarDataSource(
  val places: Flow<List<Place>>,
  val selectedId: StateFlow<Long>,
  val owmKey: Flow<String?>,
  val hasLocationPermission: () -> Boolean,
  val locationSnapshot: suspend () -> LocationSnapshot?,
  val loadFrames: suspend () -> RadarFrames?,
  val loadPointWeather: suspend (List<Pair<Double, Double>>) -> List<PointNow>,
) {
  companion object {
    fun from(deps: RadarDependencies): RadarDataSource = RadarDataSource(
      places = deps.savedLocations.places,
      selectedId = deps.selectedPlaceStore.selectedId,
      owmKey = deps.providerKeys.keys.map { it[ProviderRegistry.OPENWEATHERMAP] },
      hasLocationPermission = deps.locationProvider::hasPermission,
      locationSnapshot = deps.locationProvider::snapshot,
      loadFrames = deps.rainViewer::frames,
      loadPointWeather = deps.pointWeather::current,
    )
  }
}

/** Tag stabili per i test UI di [RadarScreen]. */
internal object RadarTags {
  const val Close = "radar:close"
  const val Controls = "radar:controls"
  const val LayersButton = "radar:layers"
  const val LocateButton = "radar:locate"
  const val LayersPopover = "radar:layers:popover"
  const val Legend = "radar:legend"
  const val ActiveLayerBadge = "radar:active_layer_badge"
  const val TimelineBar = "radar:timeline"
  const val PlayPause = "radar:play_pause"
  const val TimeLabel = "radar:time_label"
  const val AttributionChip = "radar:attribution"
  const val CreditsPopover = "radar:credits:popover"
  const val Unavailable = "radar:unavailable"

  fun layerOption(layer: RadarLayer): String = "radar:layer:${layer.name.lowercase()}"
  fun pin(name: String): String = "radar:pin:$name"
}

/** Un pin sulla mappa: una localita' salvata (o il telefono) con la sua temperatura. */
private data class RadarPin(val name: String, val latitude: Double, val longitude: Double, val temperatureC: Double?)

/**
 * Ruoli colore del radar derivati dal [ColorScheme] di FluidTheme e dagli swatch dello stile
 * cartografico (`FluidMapStyles.Essential`), senza costanti esadecimali scritte a mano nella UI.
 */
@Immutable
internal data class RadarPalette(
  val dark: Boolean,
  val ink: Color,
  val panel: Color,
  val onPanel: Color,
  val accent: Color,
) {
  companion object {
    fun fromTheme(colorScheme: ColorScheme, dark: Boolean, amoled: Boolean = false): RadarPalette = RadarPalette(
      dark = dark,
      ink = when {
        amoled -> colorScheme.background
        dark -> FluidMapStyles.Essential.darkSwatch
        else -> FluidMapStyles.Essential.swatch
      },
      panel = colorScheme.surfaceContainerHigh.copy(alpha = if (dark) 0.88f else 0.94f),
      onPanel = colorScheme.onSurface,
      accent = colorScheme.primary,
    )
  }
}

private const val RadarAttributionMaxFontScale = 1.3f
private const val RadarLargeFontScaleThreshold = 1.4f
private const val RainViewerUrl = "https://www.rainviewer.com/"
private const val OpenWeatherMapUrl = "https://openweathermap.org/"
private const val DefaultOsmUrl = "https://www.openstreetmap.org/copyright"
private const val DefaultOpenFreeMapUrl = "https://openfreemap.org"
private const val DefaultOpenMapTilesUrl = "https://www.openmaptiles.org/"

internal fun radarAttributionDensity(screen: Density): Density =
  if (screen.fontScale <= RadarAttributionMaxFontScale) screen else Density(screen.density, RadarAttributionMaxFontScale)

/**
 * Il radar meteo 4.0 a schermo intero:
 * - base cartografica MapLibre `TextureView` con limite FPS dello schermo e registrazione
 *   `glassBackdropSource`, cosi' controlli, legenda, timeline e popover rifrangono la mappa viva;
 * - chiusura in alto a sinistra, capsula verticale [FluidGlassButtonGroup] in alto a destra
 *   (livelli + posizione), selettore livelli in [FluidGlassModalPortal] popover con badge vetro;
 * - colonna inferiore unica (legenda precipitazioni, barra del tempo con play/scrub adattiva fino
 *   al 200% di font scale, capsula attribuzione a una riga con popover crediti completo).
 */
@Composable
fun RadarScreen(deps: RadarDependencies, onBack: () -> Unit) {
  val dataSource = remember(deps) { RadarDataSource.from(deps) }
  RadarScreenContent(dataSource = dataSource, onBack = onBack)
}

@Composable
internal fun RadarScreenContent(dataSource: RadarDataSource, onBack: () -> Unit) {
  var mapFailed by remember { mutableStateOf(false) }
  if (mapFailed) {
    RadarUnavailable(onBack)
    return
  }
  val settings = LocalWeatherEngineSettings.current
  val dark = when (settings.themeMode) {
    ThemeMode.LIGHT -> false
    ThemeMode.DARK, ThemeMode.AMOLED -> true
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
  }
  val amoled = settings.themeMode == ThemeMode.AMOLED
  FluidTheme(
    settings = remember(settings, dark, amoled) {
      settings.copy(
        themeMode = when {
          amoled -> ThemeMode.AMOLED
          dark -> ThemeMode.DARK
          else -> ThemeMode.LIGHT
        },
        accentMode = AccentMode.BRAND,
        dynamicColorEnabled = false,
        // Il tema radice dell'app ha gia' applicato `textScale`: azzerandolo qui si evita la
        // doppia moltiplicazione di `fontScale` sul radar.
        textScale = 1f,
      )
    },
    brand = WeatherAccent.presetFor(null, if (dark) DayPhase.NIGHT else DayPhase.DAY),
    systemBars = false,
  ) {
    val palette = RadarPalette.fromTheme(MaterialTheme.colorScheme, dark = dark, amoled = amoled)
    RadarShell(
      dataSource = dataSource,
      palette = palette,
      onBack = onBack,
      onMapFailed = { mapFailed = true },
    )
  }
}

@Composable
private fun RadarUnavailable(onBack: () -> Unit) {
  FluidScreen(
    title = stringResource(R.string.radar_title),
    onBack = onBack,
    modifier = Modifier.testTag(RadarTags.Unavailable),
  ) {
    item {
      FluidEmptyState(
        title = stringResource(R.string.radar_map_failed),
        detail = stringResource(R.string.radar_map_failed_desc),
        illustration = {
          FluidIcon(FluidIcons.Map, contentDescription = null, size = 56.dp)
        },
      )
    }
  }
}

@Composable
private fun RadarShell(
  dataSource: RadarDataSource,
  palette: RadarPalette,
  onBack: () -> Unit,
  onMapFailed: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  val chromeBackdrop = rememberGlassBackdrop()
  val renderer = LocalRadarMapRenderer.current
  val map = renderer.rememberController()
  val places by dataSource.places.collectAsState(initial = emptyList())
  val selectedId by dataSource.selectedId.collectAsState()
  val rawOwmKey by dataSource.owmKey.collectAsState(initial = null)
  val owmKey = rawOwmKey?.takeIf { it.isNotBlank() }

  // Il permesso si rilegge a ogni ritorno in primo piano: concesso dal sistema (un'altra
  // attivita', quindi un altro RESUMED) il puntino blu e il tasto "dove sono" si aggiornano subito.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var hasLocationPermission by remember(dataSource) { mutableStateOf(dataSource.hasLocationPermission()) }
  LaunchedEffect(lifecycle, dataSource) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      hasLocationPermission = dataSource.hasLocationPermission()
    }
  }

  // I fotogrammi del radar e l'animazione: parte in play, un tocco ferma.
  val frames by produceState<RadarFrames?>(initialValue = null, dataSource) {
    value = try {
      dataSource.loadFrames()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      null
    }
  }
  var frameIndex by remember { mutableIntStateOf(0) }
  var playing by remember { mutableStateOf(true) }
  LaunchedEffect(frames) { frames?.let { frameIndex = it.nowIndex } }
  LaunchedEffect(playing, frames) {
    val available = frames ?: return@LaunchedEffect
    val count = available.all.size
    if (count <= 1) return@LaunchedEffect
    while (playing) {
      delay(RadarTimeline.frameDelayMillis(frameIndex, count))
      frameIndex = (frameIndex + 1) % count
    }
  }
  var layer by remember { mutableStateOf(RadarLayer.PRECIPITATION) }
  // Se la chiave OWM viene tolta (impostazioni, ripristino backup o wipe) si torna subito al radar libero.
  LaunchedEffect(owmKey) {
    if (!layer.available(owmKey != null)) {
      layer = RadarLayer.PRECIPITATION
    }
  }

  // La camera si ricentra quando cambia la localita' scelta nella home, lasciando liberi i gesti manuali.
  var centeredOn by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(places, selectedId) {
    if (places.isEmpty() || centeredOn == selectedId) return@LaunchedEffect
    val place = places.firstOrNull { it.id == selectedId && !it.isGps }
    val target = place?.let { it.latitude to it.longitude }
      ?: dataSource.locationSnapshot()?.let { it.latitude to it.longitude }
    if (target != null) {
      centeredOn = selectedId
      map.flyTo(target.first, target.second, googleZoom = 7.0)
    }
  }

  val hereLabel = stringResource(R.string.radar_here)
  val pinHour by produceState(System.currentTimeMillis() / 3_600_000L) {
    while (true) {
      val now = System.currentTimeMillis()
      delay(3_600_000L - now % 3_600_000L + 1_000L)
      value = System.currentTimeMillis() / 3_600_000L
    }
  }
  val pins by produceState<List<RadarPin>>(initialValue = emptyList(), places, pinHour, hasLocationPermission, dataSource) {
    val saved = places.filter { !it.isGps }
    val here = if (dataSource.hasLocationPermission()) dataSource.locationSnapshot() else null
    val points = saved.map { it.latitude to it.longitude } +
      listOfNotNull(here?.let { it.latitude to it.longitude })
    val now = try {
      dataSource.loadPointWeather(points)
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      emptyList()
    }
    value = saved.mapIndexed { index, place ->
      RadarPin(place.name, place.latitude, place.longitude, now.getOrNull(index)?.temperatureC)
    } + listOfNotNull(
      here?.let { RadarPin(hereLabel, it.latitude, it.longitude, now.getOrNull(saved.size)?.temperatureC) },
    )
  }

  var layersOpen by remember { mutableStateOf(false) }
  var layersOrigin by remember { mutableStateOf<Rect?>(null) }
  var creditsOpen by remember { mutableStateOf(false) }
  var creditsOrigin by remember { mutableStateOf<Rect?>(null) }

  val density = LocalDensity.current
  val defaultTopPaddingPx = with(density) { 72.dp.roundToPx() }
  val navigationBottomPx = with(density) { WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding().roundToPx() }
  val defaultBottomPaddingPx = with(density) { 104.dp.roundToPx() }
  var timelineSectionHeightPx by remember { mutableIntStateOf(defaultBottomPaddingPx) }

  val language = LocalConfiguration.current.locales[0]?.language ?: "en"
  val owmLayer = layer.owmLayer
  val scene = RadarMapScene(
    dark = palette.dark,
    frames = frames,
    frameIndex = frameIndex,
    precipitation = layer == RadarLayer.PRECIPITATION,
    owmTemplate = if (owmLayer != null && owmKey != null) RadarMapCatalog.owmTemplate(owmLayer, owmKey) else null,
    location = hasLocationPermission,
    topPaddingPx = defaultTopPaddingPx,
    bottomPaddingPx = navigationBottomPx + timelineSectionHeightPx,
    language = language,
  )

  FluidMapGlassHost(
    backdrop = chromeBackdrop,
    modifier = Modifier
      .fillMaxSize()
      .background(palette.ink),
  ) {
    // La mappa viva e' la sorgente del vetro: ogni controllo, legenda, barra e popover la rifrange.
    Box(
      Modifier
        .fillMaxSize()
        .glassBackdropSource(chromeBackdrop),
    ) {
      renderer.Surface(
        controller = map,
        scene = scene,
        loadColor = palette.ink,
        onFrameRendered = { chromeBackdrop.notifyChanged() },
        onFailed = onMapFailed,
        modifier = Modifier.fillMaxSize(),
      )
    }

    // Le etichette dei posti sopra la mappa, sotto i controlli (nessuna sfocatura per pin: dito nitido).
    RadarPins(pins = pins, map = map, palette = palette)

    // Chiusura in alto a sinistra.
    FluidGlassIconButton(
      onClick = onBack,
      backdrop = chromeBackdrop,
      modifier = Modifier
        .align(Alignment.TopStart)
        .statusBarsPadding()
        .padding(12.dp)
        .testTag(RadarTags.Close),
    ) {
      FluidIcon(
        FluidIcons.Close,
        contentDescription = stringResource(R.string.common_close),
        size = 20.dp,
      )
    }

    // Capsula verticale 4.0 in alto a destra: livelli + posizione in un solo corpo di vetro condiviso.
    val layersContentDescription = "${stringResource(R.string.radar_layers_title)}, ${stringResource(layer.labelRes)}"
    FluidGlassButtonGroup(
      backdrop = chromeBackdrop,
      orientation = FluidGlassButtonGroupOrientation.Vertical,
      size = FluidGlassSize.Regular,
      label = stringResource(R.string.radar_controls_a11y),
      modifier = Modifier
        .align(Alignment.TopEnd)
        .statusBarsPadding()
        .padding(12.dp)
        .testTag(RadarTags.Controls),
    ) {
      FluidGlassButtonGroupItem(
        icon = FluidIcons.Layers,
        contentDescription = layersContentDescription,
        onClick = { layersOpen = true },
        modifier = Modifier
          .onGloballyPositioned { layersOrigin = it.boundsInRoot() }
          .fluidTutorialAnchor("radar_layers_button")
          .testTag(RadarTags.LayersButton),
      )
      if (hasLocationPermission) {
        FluidGlassButtonGroupSeparator()
        FluidGlassButtonGroupItem(
          icon = FluidIcons.MyLocation,
          contentDescription = stringResource(R.string.place_my_location),
          onClick = {
            scope.launch {
              dataSource.locationSnapshot()?.let { map.flyTo(it.latitude, it.longitude, googleZoom = 8.0) }
            }
          },
          modifier = Modifier
            .fluidTutorialAnchor("radar_locate_button")
            .testTag(RadarTags.LocateButton),
        )
      }
    }

    // Colonna inferiore unica: legenda precipitazioni + barra del tempo + attribuzione compatta.
    // Un solo contenitore impedisce ogni sovrapposizione anche a fontScale 200%.
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
      if (layer == RadarLayer.PRECIPITATION) {
        RadarLegend(
          backdrop = chromeBackdrop,
          modifier = Modifier
            .align(Alignment.Start)
            .testTag(RadarTags.Legend),
        )
      } else {
        val activeLayerName = stringResource(layer.labelRes)
        val activeLayerHeading = stringResource(R.string.radar_layers_title)
        FluidGlassBadge(
          text = activeLayerName,
          backdrop = chromeBackdrop,
          contentDescription = "$activeLayerHeading: $activeLayerName",
          modifier = Modifier
            .align(Alignment.Start)
            .testTag(RadarTags.ActiveLayerBadge),
        )
      }
      Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
          .fillMaxWidth()
          .onSizeChanged { size ->
            if (size.height > 0) timelineSectionHeightPx = size.height
          },
      ) {
        RadarTimelineBar(
          frames = frames,
          index = frameIndex,
          playing = playing,
          backdrop = chromeBackdrop,
          onTogglePlay = { playing = !playing },
          onScrubStart = { playing = false },
          onScrub = { chosen ->
            playing = false
            frameIndex = chosen
          },
          modifier = Modifier
            .fillMaxWidth()
            .fluidTutorialAnchor("radar_timeline_bar")
            .testTag(RadarTags.TimelineBar),
        )
        RadarAttributionChip(
          backdrop = chromeBackdrop,
          onClick = { creditsOpen = true },
          onOriginMeasured = { creditsOrigin = it },
          modifier = Modifier.align(Alignment.End),
        )
      }
    }

    // Popover 4.0 dei livelli: nasce dal tasto livelli e rifrange la mappa viva.
    RadarLayersPopover(
      open = layersOpen,
      selected = layer,
      hasOwmKey = owmKey != null,
      origin = { layersOrigin },
      onSelect = { chosen ->
        layer = chosen
        layersOpen = false
      },
      onDismiss = { layersOpen = false },
    )

    // Popover 4.0 delle fonti e licenze della mappa e del radar (OpenFreeMap, OSM ODbL, RainViewer, OWM).
    RadarCreditsPopover(
      open = creditsOpen,
      showOwmCredit = owmLayer != null && owmKey != null,
      origin = { creditsOrigin },
      onDismiss = { creditsOpen = false },
    )

    // I suggerimenti del radar: la linea del tempo, gli strati, il tasto che riporta sul posto.
    TutorialSlot(screen = TutorialScreen.RADAR, loading = frames == null)
  }
}

private fun layerIcon(layer: RadarLayer): ImageVector = when (layer) {
  RadarLayer.PRECIPITATION -> FluidIcons.WaterDrop
  RadarLayer.TEMPERATURE -> FluidIcons.Thermostat
  RadarLayer.AIR_QUALITY -> FluidIcons.BlurOn
  RadarLayer.WIND -> FluidIcons.Air
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadarLayersPopover(
  open: Boolean,
  selected: RadarLayer,
  hasOwmKey: Boolean,
  origin: () -> Rect?,
  onSelect: (RadarLayer) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.radar_layers_title)
  FluidGlassModalPortal(
    visible = open,
    onDismissRequest = onDismiss,
    origin = origin,
    presentation = FluidGlassModalPresentation.Popover,
    paneTitle = title,
  ) {
    Column(
      modifier = Modifier
        .widthIn(min = 248.dp, max = 328.dp)
        .padding(vertical = 8.dp)
        .testTag(RadarTags.LayersPopover),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .semantics { heading() },
      )
      for (candidate in RadarLayer.entries) {
        val available = candidate.available(hasOwmKey)
        val chosen = candidate == selected
        val label = stringResource(candidate.labelRes)
        val noteRes = candidate.unavailableNoteRes()
        val badgeRes = candidate.statusBadgeRes()
        val contentColor = when {
          chosen -> MaterialTheme.colorScheme.primary
          available -> MaterialTheme.colorScheme.onSurface
          else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(RadarTags.layerOption(candidate))
            .semantics(mergeDescendants = true) {
              role = Role.RadioButton
              this.selected = chosen
            }
            .clickable(enabled = available) { onSelect(candidate) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
          FluidIcon(
            imageVector = layerIcon(candidate),
            contentDescription = null,
            tint = contentColor,
            size = 20.dp,
          )
          Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
          ) {
            Text(
              text = label,
              style = MaterialTheme.typography.bodyLarge,
              color = contentColor,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
            if (!available) {
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
              ) {
                if (badgeRes != null) {
                  Box(
                    modifier = Modifier
                      .clip(FluidCapsuleShape)
                      .background(MaterialTheme.colorScheme.secondaryContainer)
                      .padding(horizontal = 8.dp, vertical = 2.dp),
                  ) {
                    Text(
                      text = stringResource(badgeRes),
                      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                      color = MaterialTheme.colorScheme.onSecondaryContainer,
                      maxLines = 1,
                      softWrap = false,
                    )
                  }
                }
                if (noteRes != null) {
                  Text(
                    text = stringResource(noteRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                  )
                }
              }
            }
          }
          if (chosen) {
            FluidIcon(
              imageVector = FluidIcons.Check,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              size = 20.dp,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun RadarCreditsPopover(
  open: Boolean,
  showOwmCredit: Boolean,
  origin: () -> Rect?,
  onDismiss: () -> Unit,
) {
  val uriHandler = LocalUriHandler.current
  val title = stringResource(R.string.radar_attribution_open)
  val engineCredits = FluidMapStyles.OpenFreeMapAttribution.credits
  val osmUrl = engineCredits.firstOrNull { "openstreetmap.org" in it.url }?.url ?: DefaultOsmUrl
  val openFreeMapUrl = engineCredits.firstOrNull { "openfreemap.org" in it.url }?.url ?: DefaultOpenFreeMapUrl
  val openMapTilesUrl = engineCredits.firstOrNull { "openmaptiles.org" in it.url }?.url ?: DefaultOpenMapTilesUrl
  val credits = buildList {
    add(stringResource(R.string.radar_credit_rainviewer, RainViewerClient.ATTRIBUTION) to RainViewerUrl)
    if (showOwmCredit) {
      add(stringResource(R.string.radar_credit_owm) to OpenWeatherMapUrl)
    }
    add(stringResource(R.string.radar_credit_osm) to osmUrl)
    add(stringResource(R.string.radar_credit_openfreemap) to openFreeMapUrl)
    add(stringResource(R.string.radar_credit_openmaptiles) to openMapTilesUrl)
  }
  FluidGlassModalPortal(
    visible = open,
    onDismissRequest = onDismiss,
    origin = origin,
    presentation = FluidGlassModalPresentation.Popover,
    paneTitle = title,
  ) {
    Column(
      modifier = Modifier
        .widthIn(min = 248.dp, max = 328.dp)
        .padding(vertical = 8.dp)
        .testTag(RadarTags.CreditsPopover),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
          .padding(horizontal = 16.dp, vertical = 8.dp)
          .semantics { heading() },
      )
      for ((label, url) in credits) {
        Box(
          contentAlignment = Alignment.CenterStart,
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { runCatching { uriHandler.openUri(url) } }
            .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
          Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
          )
        }
      }
    }
  }
}

/**
 * Le etichette dei posti, appoggiate sulla mappa con la punta in basso al centro sul punto.
 * Il posto si legge nella fase di piazzamento, quindi un trascinamento le sposta senza
 * ricomporre niente; senza tocchi propri, il dito che parte da un'etichetta muove la mappa sotto.
 */
@Composable
private fun RadarPins(
  pins: List<RadarPin>,
  map: RadarMapSurfaceController,
  palette: RadarPalette,
) {
  pins.forEach { pin ->
    key(pin.name, pin.latitude, pin.longitude) {
      // Riempie l'intera superficie della mappa (`fillMaxSize` + `layout(maxWidth, maxHeight)`)
      // cosi' l'origine (0, 0) e' l'angolo fisico in alto a sinistra anche in RTL, allineata
      // alle coordinate schermo restituite da MapLibre (`projection.toScreenLocation`).
      Box(
        Modifier
          .fillMaxSize()
          .layout { measurable, constraints ->
            val placeable = measurable.measure(Constraints())
            layout(constraints.maxWidth, constraints.maxHeight) {
              map.cameraTick.intValue
              val point = map.screenPoint(pin.latitude, pin.longitude) ?: return@layout
              placeable.place(
                (point.x - placeable.width / 2f).roundToInt(),
                (point.y - placeable.height).roundToInt(),
              )
            }
          },
      ) {
        PinLabel(pin, palette)
      }
    }
  }
}

@Composable
private fun PinLabel(pin: RadarPin, palette: RadarPalette) {
  val shape = ContinuousCornerShape(FluidRadius.Group)
  val film = GlassDefaults.floatingTint()
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .testTag(RadarTags.pin(pin.name))
      .semantics(mergeDescendants = true) {}
      .background(palette.panel, shape)
      .border(1.dp, film.hairline, shape)
      .padding(horizontal = 10.dp, vertical = 6.dp),
  ) {
    Text(pin.name, style = MaterialTheme.typography.labelMedium, color = palette.onPanel)
    val temperature = pin.temperatureC
    if (temperature != null) {
      val units = rememberUnitFormatter()
      Spacer(Modifier.width(6.dp))
      Text(
        units.degrees(temperature),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = palette.accent,
      )
    }
  }
}

/** La legenda: i colori VERI dello schema dei tile (tabella ufficiale RainViewer), dal debole al forte. */
@Composable
private fun RadarLegend(backdrop: GlassBackdropState, modifier: Modifier = Modifier) {
  val stops = remember { RainViewerPalette.universalBlue.filter { it.dbz >= 10 } }
  val subtle = MaterialTheme.colorScheme.onSurfaceVariant
  Column(
    modifier = modifier
      .widthIn(min = 168.dp, max = 248.dp)
      .fluidGlass(FluidGlass.Regular, ContinuousCornerShape(FluidRadius.Group), backdrop)
      .padding(horizontal = 12.dp, vertical = 10.dp),
  ) {
    Text(
      text = stringResource(R.string.radar_precipitation),
      style = MaterialTheme.typography.labelSmall,
      color = subtle,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
      stops.forEach { stop ->
        Box(
          Modifier
            .weight(1f)
            .height(8.dp)
            .background(Color(stop.argb), ContinuousCornerShape(2.dp)),
        )
      }
    }
    Spacer(Modifier.height(4.dp))
    Row(
      Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = stringResource(R.string.radar_legend_light),
        style = MaterialTheme.typography.labelSmall,
        color = subtle,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = stringResource(R.string.radar_legend_heavy),
        style = MaterialTheme.typography.labelSmall,
        color = subtle,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      Text(
        text = stringResource(R.string.radar_legend_hail),
        style = MaterialTheme.typography.labelSmall,
        color = subtle,
        textAlign = TextAlign.End,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
    }
  }
}

@Composable
private fun RadarTimelineBar(
  frames: RadarFrames?,
  index: Int,
  playing: Boolean,
  onTogglePlay: () -> Unit,
  onScrubStart: () -> Unit,
  onScrub: (Int) -> Unit,
  backdrop: GlassBackdropState,
  modifier: Modifier = Modifier,
) {
  val count = frames?.all?.size ?: 0
  val nowIndex = frames?.nowIndex ?: 0
  val labels = (0 until count).map { frame ->
    timelineLabel(RadarTimeline.offset(frames!!.all[frame].timeMillis, frames.past.last().timeMillis))
  }
  val loadingLabel = stringResource(R.string.radar_loading)
  val label = if (frames == null || count == 0) {
    loadingLabel
  } else {
    labels.getOrElse(index.coerceIn(0, count - 1)) { loadingLabel }
  }
  val largeFont = LocalDensity.current.fontScale >= RadarLargeFontScaleThreshold

  val playButton: @Composable () -> Unit = {
    FluidCapsuleAction(
      icon = if (playing) FluidIcons.Filled.Pause else FluidIcons.Filled.PlayArrow,
      contentDescription = if (playing) stringResource(R.string.radar_pause) else stringResource(R.string.radar_play),
      onClick = onTogglePlay,
      enabled = frames != null,
      modifier = Modifier.testTag(RadarTags.PlayPause),
    )
  }

  val scrubber: @Composable (Modifier) -> Unit = { scrubberModifier ->
    FluidScrubber(
      position = { index.toFloat() },
      onSeek = { value -> onScrub(value.roundToInt()) },
      modifier = scrubberModifier,
      valueRange = 0f..(count - 1).coerceAtLeast(0).toFloat(),
      enabled = count > 1,
      step = 1f,
      marks = if (count > 1) listOf(nowIndex.toFloat()) else emptyList(),
      onScrubStart = onScrubStart,
      onScrub = { value -> onScrub(value.roundToInt()) },
      contentDescription = stringResource(R.string.radar_timeline_a11y),
      valueDescription = { value, _ -> labels.getOrNull(value.roundToInt()) ?: loadingLabel },
      keyStep = 1f,
      backdrop = backdrop,
    )
  }

  val shape = ContinuousCornerShape(FluidRadius.Group)
  // Patto d'inchiostro del vetro: garantisce che FluidCapsuleAction erediti `onSurface` del tema.
  CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
    if (largeFont) {
      Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
          .fluidGlass(FluidGlass.Regular, shape, backdrop)
          .padding(horizontal = 10.dp, vertical = 8.dp),
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth(),
        ) {
          playButton()
          Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
              .weight(1f)
              .testTag(RadarTags.TimeLabel),
          )
        }
        scrubber(Modifier.fillMaxWidth())
      }
    } else {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
          .fluidGlass(FluidGlass.Regular, shape, backdrop)
          .padding(horizontal = 8.dp, vertical = 6.dp),
      ) {
        playButton()
        scrubber(Modifier.weight(1f))
        Text(
          text = label,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurface,
          textAlign = TextAlign.End,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier
            .widthIn(min = 72.dp, max = 112.dp)
            .padding(end = 4.dp)
            .testTag(RadarTags.TimeLabel),
        )
      }
    }
  }
}

/**
 * Capsula vetro dei crediti mappa e radar: una riga sola, scala testo fermata a 1,3× (come
 * `FluidMapAttributionChip` in `engine-map`), bersaglio minimo 44 dp e fallback compatto
 * `Radar © RainViewer · © OpenStreetMap` sugli schermi stretti (conserva sempre RainViewer e OSM).
 * Toccata apre [RadarCreditsPopover].
 */
@Composable
private fun RadarAttributionChip(
  backdrop: GlassBackdropState,
  onClick: () -> Unit,
  onOriginMeasured: (Rect) -> Unit,
  modifier: Modifier = Modifier,
) {
  val fullText = stringResource(R.string.radar_attribution, RainViewerClient.ATTRIBUTION)
  val compactText = stringResource(R.string.radar_attribution_compact, RainViewerClient.ATTRIBUTION)
  val openLabel = stringResource(R.string.radar_attribution_open)
  val screenDensity = LocalDensity.current
  val chipDensity = remember(screenDensity) { radarAttributionDensity(screenDensity) }
  val measurer = rememberTextMeasurer()
  val textStyle = MaterialTheme.typography.labelSmall.copy(
    color = MaterialTheme.colorScheme.onSurface,
    fontSize = 10.5.sp,
    fontWeight = FontWeight.Medium,
    lineHeight = TextUnit.Unspecified,
  )
  val horizontalPadding = 10.dp

  BoxWithConstraints(
    contentAlignment = Alignment.CenterEnd,
    modifier = modifier
      .heightIn(min = 44.dp)
      .onGloballyPositioned { onOriginMeasured(it.boundsInRoot()) }
      .testTag(RadarTags.AttributionChip)
      .clearAndSetSemantics {
        contentDescription = "$openLabel: $fullText"
        role = Role.Button
        onClick(label = openLabel) {
          onClick()
          true
        }
      }
      .clickable(onClick = onClick),
  ) {
    val maxTextWidthPx = if (constraints.hasBoundedWidth) {
      (constraints.maxWidth - with(chipDensity) { (horizontalPadding * 2).roundToPx() }).coerceAtLeast(0)
    } else {
      0
    }
    val visibleText = remember(fullText, compactText, maxTextWidthPx, textStyle, chipDensity) {
      if (maxTextWidthPx <= 0) {
        fullText
      } else {
        val layout = measurer.measure(
          text = fullText,
          style = textStyle,
          maxLines = 1,
          softWrap = false,
          constraints = Constraints(maxWidth = maxTextWidthPx),
          density = chipDensity,
        )
        if (layout.hasVisualOverflow) compactText else fullText
      }
    }
    Box(
      modifier = Modifier
        .fluidGlass(FluidGlass.Regular, FluidCapsuleShape, backdrop)
        .padding(horizontal = horizontalPadding, vertical = 4.dp),
    ) {
      CompositionLocalProvider(LocalDensity provides chipDensity) {
        BasicText(
          text = visibleText,
          style = textStyle,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
}

/** "adesso", "−1 h 40 min", "+20 min": la distanza del fotogramma, nella lingua del telefono. */
@Composable
private fun timelineLabel(offset: RadarTimeline.Offset): String = when {
  offset.isNow -> stringResource(R.string.radar_now)
  offset.hours == 0 -> stringResource(R.string.radar_offset_min, offset.sign, offset.rest)
  offset.rest == 0 -> stringResource(R.string.radar_offset_h, offset.sign, offset.hours)
  else -> stringResource(R.string.radar_offset_h_min, offset.sign, offset.hours, offset.rest)
}
