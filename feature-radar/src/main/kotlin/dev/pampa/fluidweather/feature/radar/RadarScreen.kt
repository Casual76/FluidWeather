package dev.pampa.fluidweather.feature.radar

import android.os.SystemClock
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.FluidWork
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.map.FluidMapGlassHost
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.map.FluidMapLoadFailureKind
import dev.antigravity.fluidengine.map.FluidMapStyles
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleAction
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlass
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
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
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidGlassNested
import dev.antigravity.fluidengine.ui.fluid.fluidGlass
import dev.antigravity.fluidengine.ui.fluid.fluidGlassId
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.CloudOff
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Layers
import dev.antigravity.fluidengine.ui.fluid.icons.Map
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.antigravity.fluidengine.ui.fluid.icons.Pause
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.data.ProviderKeysStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.ui.GlassSettleMillis
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.PublishScreenBackdrop
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.icons.AcUnit
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.BlurOn
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.Thunderstorm
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.FetchFailureKind
import dev.pampa.fluidweather.core.weather.PointNow
import dev.pampa.fluidweather.core.weather.PointWeatherClient
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import dev.pampa.fluidweather.core.weather.failureKindOf
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.core.weather.radar.RadarSafety
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarSampler
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.compassPoint
import dev.pampa.fluidweather.strings.labelRes
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.http.HttpLogger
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
  /** Campionatore radar locale per sonda a pressione lunga e profilo d'intensita' sullo scrubber. */
  val radarSampler: RadarSampler? = null,
  /** L'ora del servizio: quella del telefono puo' essere sbagliata, e un radar sano sembrerebbe vecchio (o uno vecchio sano). */
  val serviceNow: () -> Long? = { null },
)

/** Adattatore interno fra [RadarDependencies] e la UI, per prove Compose/Robolectric deterministiche. */
internal class RadarDataSource(
  val places: Flow<List<Place>>,
  val selectedId: StateFlow<Long>,
  /** Null finche' le chiavi non si leggono, stringa vuota se quella di OpenWeatherMap manca. */
  val owmKey: Flow<String?>,
  val hasLocationPermission: () -> Boolean,
  val locationSnapshot: suspend () -> LocationSnapshot?,
  val loadFrames: suspend () -> RadarFrames?,
  val loadPointWeather: suspend (List<Pair<Double, Double>>) -> List<PointNow>,
  val probePoint: suspend (Double, Double) -> RadarSample = { _, _ -> RadarSample.Unavailable("") },
  val loadTimelineProfile: suspend (Double, Double, RadarFrames) -> List<Float?> = { _, _, _ -> emptyList() },
  /**
   * Fase 8 · 429 · Il registro delle tessere chieste (il budget al minuto e la cache di MapLibre viste da fuori). Il
   * radar vero usa quello del processo ([RadarTileLedger.Shared]); ogni prova ne ha uno suo.
   */
  val tileLedger: RadarTileLedger = RadarTileLedger(),
  /**
   * Fase 8 · 429 · revisione · Quanto il telefono e' stato sospeso dall'accensione (`elapsedRealtime − uptimeMillis`): il
   * tempo del ritmo e' quello dei fotogrammi piu' questo, cioe' `elapsedRealtime`, che non si ferma col telefono in sonno
   * (la cache di MapLibre scade lo stesso). Le prove lo cambiano per simulare il sonno.
   */
  val suspendedMillis: () -> Long = { SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() },
  /** L'orologio con cui si dice quanto sono vecchi i fotogrammi. */
  val nowMillis: () -> Long = System::currentTimeMillis,
) {
  companion object {
    fun from(deps: RadarDependencies): RadarDataSource = RadarDataSource(
      places = deps.savedLocations.places,
      selectedId = deps.selectedPlaceStore.selectedId,
      owmKey = deps.providerKeys.state.map { state ->
        state.readableKeys?.let { it[ProviderRegistry.OPENWEATHERMAP].orEmpty() }
      },
      hasLocationPermission = deps.locationProvider::hasPermission,
      locationSnapshot = deps.locationProvider::snapshot,
      loadFrames = deps.rainViewer::framesOrThrow,
      loadPointWeather = deps.pointWeather::current,
      probePoint = { lat, lon ->
        withContext(Dispatchers.Default) {
          deps.radarSampler?.sample(lat, lon) ?: RadarSample.Unavailable("")
        }
      },
      loadTimelineProfile = { lat, lon, all ->
        withContext(Dispatchers.Default) {
          deps.radarSampler?.timelineProfile(lat, lon, all).orEmpty()
        }
      },
      tileLedger = RadarTileLedger.Shared,
      nowMillis = { deps.serviceNow() ?: System.currentTimeMillis() },
    ).also {
      // Quando annulla una tessera, MapLibre ne scrive l'indirizzo nel registro di Android: quello di OpenWeatherMap porta la
      // chiave dell'utente. Qui, perche' ogni mappa vera passa da qui prima di chiedere qualcosa. Il campo e non
      // `HttpRequestUtil.setLogEnabled`, che vuole MapLibre gia' avviato: prima della mappa chiuderebbe l'app.
      HttpLogger.logEnabled = false
    }
  }
}

private val RadarFramesSaver = mapSaver<RadarFrames?>(
  save = { all ->
    if (all == null) emptyMap() else mapOf(
      "host" to all.host, "generated" to all.generatedMillis, "downloaded" to all.downloadedAtMillis,
      "cadence" to all.cadenceMillis, "attribution" to all.sourceAttribution, "scheme" to all.tileScheme.name,
      "times" to all.all.map { it.timeMillis }.toLongArray(), "paths" to all.all.map { it.path }.toTypedArray(), "past" to all.past.size,
    )
  },
  restore = { saved ->
    val all = (saved["times"] as LongArray).zip(saved["paths"] as Array<*>) { time, path -> RadarFrame(time, path as String) }
    val past = saved["past"] as Int
    RadarFrames(
      host = saved["host"] as String,
      generatedMillis = saved["generated"] as Long,
      past = all.take(past),
      nowcast = all.drop(past),
      downloadedAtMillis = saved["downloaded"] as Long?,
      cadenceMillis = saved["cadence"] as Long,
      sourceAttribution = saved["attribution"] as String,
      tileScheme = RadarTileScheme.valueOf(saved["scheme"] as String),
    )
  },
)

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
  const val IntensityChart = "radar:intensity"
  const val FrameReadiness = "radar:frame-readiness"
  const val PlayPause = "radar:play_pause"
  const val TimeLabel = "radar:time_label"
  const val AttributionChip = "radar:attribution"
  const val CreditsPopover = "radar:credits:popover"
  const val ProbeCard = "radar:probe"
  const val ProbeClose = "radar:probe:close"
  const val Unavailable = "radar:unavailable"
  const val Map = "radar:map"
  const val TilesIncomplete = "radar:tiles-incomplete"
  const val Trouble = "radar:trouble"
  const val Retry = "radar:retry"

  fun layerOption(layer: RadarLayer): String = "radar:layer:${layer.name.lowercase()}"
  fun pin(name: String): String = "radar:pin:$name"
  fun pinRainBadge(name: String): String = "radar:pin:rain:$name"
}

/** Le identita' dei vetri in basso sul piano flottante. Legenda e nome del livello sono lo stesso vetro. */
internal object RadarGlass {
  const val Probe = "radar_probe"
  const val Note = "radar_note"
  const val Trouble = "radar_trouble"
  const val Retry = "radar_retry"
  const val Legend = "radar_legend"
  const val Timeline = "radar_timeline"
}

/** Un pin sulla mappa: una localita' salvata (o il telefono) con temperatura e stato pioggia. */
private data class RadarPin(
  val name: String,
  val latitude: Double,
  val longitude: Double,
  val temperatureC: Double?,
  val kind: WeatherKind? = null,
) {
  val isPrecipitating: Boolean
    get() = kind in PRECIPITATION_KINDS

  private companion object {
    val PRECIPITATION_KINDS = setOf(
      WeatherKind.DRIZZLE,
      WeatherKind.RAIN,
      WeatherKind.HEAVY_RAIN,
      WeatherKind.SLEET,
      WeatherKind.SNOW,
      WeatherKind.HEAVY_SNOW,
      WeatherKind.THUNDERSTORM,
    )
  }
}

/** Perche' l'ultimo caricamento dei fotogrammi non e' riuscito. */
private enum class RadarTrouble(val messageRes: Int) {
  NETWORK(R.string.radar_trouble_network),
  SERVICE(R.string.radar_trouble_service),
}

private data class RadarProbeState(
  val latitude: Double,
  val longitude: Double,
  val loading: Boolean,
  val sample: RadarSample? = null,
)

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

/** Ogni quanto si rilegge l'elenco dei fotogrammi con la schermata aperta: quanto lo tiene la cache. */
private const val RadarRefreshMinutes = (RainViewerClient.FRAMES_TTL_MILLIS / 60_000L).toInt()

/** Fase 8 · 429 · revisione 3 · La larghezza fissa dell'etichetta del tempo accanto allo scrubber. */
private val RadarTimelineLabelWidth = 112.dp

/** Fin qui l'etichetta del tempo sta accanto alla barra («non disponibile» intera); oltre, sopra. */
private const val RadarTimelineOneRowFontScale = 1.2f

// Le stesse soglie per i colori delle barre e le parole del cursore.
private const val ModerateIntensity = 0.45f
private const val HeavyIntensity = 0.72f

/** Quanto puo' essere largo il nome di un posto sulla mappa; un po' di piu' col testo grande, per non spezzare le parole. */
private val RadarPinNameWidth = 176.dp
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
    // Ondata 2c-1 · R37 · FW-15 · Lo stile della mappa non arriva (`FluidMapLoadFailureKind.Style`): senza la mappa
    // sotto il radar non ha dove posarsi, e la schermata lo dice invece di mostrare un vuoto. «Riprova» rimonta la mappa e
    // richiede lo stile. Le tessere che non arrivano non portano qui (vedi RadarShell).
    RadarUnavailable(onBack = onBack, onRetry = { mapFailed = false })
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
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
      RadarShell(
        dataSource = dataSource,
        palette = palette,
        onBack = onBack,
        onMapFailed = { mapFailed = true },
      )
    }
  }
}

@Composable
private fun RadarUnavailable(onBack: () -> Unit, onRetry: () -> Unit) {
  FluidScreen(
    title = stringResource(R.string.radar_title),
    onBack = onBack,
    modifier = Modifier.testTag(RadarTags.Unavailable),
  ) {
    item {
      FluidEmptyState(
        title = stringResource(R.string.radar_map_failed),
        detail = stringResource(R.string.radar_map_failed_desc),
        actionLabel = stringResource(R.string.radar_map_retry),
        onAction = onRetry,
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
  // Null finche' non e' stata letta: solo allora «nessuna chiave» vuol dire che il livello scelto non c'e' piu'.
  val storedOwmKey by dataSource.owmKey.collectAsState(initial = null)
  val owmKey = storedOwmKey?.takeIf { it.isNotBlank() }

  // Il permesso si rilegge a ogni ritorno in primo piano: concesso dal sistema (un'altra
  // attivita', quindi un altro RESUMED) il puntino blu e il tasto "dove sono" si aggiornano subito.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var hasLocationPermission by remember(dataSource) { mutableStateOf(dataSource.hasLocationPermission()) }
  LaunchedEffect(lifecycle, dataSource) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      hasLocationPermission = dataSource.hasLocationPermission()
    }
  }

  // I fotogrammi del radar: si chiedono all'apertura, a ogni ritorno sulla schermata e poi ogni cinque minuti (quanto li
  // tiene la cache: RainViewer ne aggiunge uno ogni dieci); dopo un errore ogni minuto, o subito con «Riprova». Se il
  // caricamento non riesce restano quelli di prima.
  // L'elenco sopravvive alla rotazione: senza rete non si potrebbe richiedere, e sparirebbe quello che si guardava.
  var frames by rememberSaveable(dataSource, stateSaver = RadarFramesSaver) { mutableStateOf<RadarFrames?>(null) }
  var trouble by remember(dataSource) { mutableStateOf<RadarTrouble?>(null) }
  var refreshing by remember(dataSource) { mutableStateOf(false) }
  var wallNow by remember(dataSource) { mutableLongStateOf(dataSource.nowMillis()) }
  val retry = remember(dataSource) { Channel<Unit>(Channel.CONFLATED) }
  LaunchedEffect(lifecycle, dataSource) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        refreshing = true
        wallNow = dataSource.nowMillis()
        trouble = try {
          val fresh = dataSource.loadFrames()
          // Lo stesso elenco riletto non e' un elenco nuovo: la riproduzione non deve ricominciare.
          if (fresh != null && (fresh.all != frames?.all || fresh.host != frames?.host)) frames = fresh
          if (fresh == null) RadarTrouble.SERVICE else null
        } catch (ce: CancellationException) {
          throw ce
        } catch (failure: Exception) {
          if (failureKindOf(failure) == FetchFailureKind.NETWORK) RadarTrouble.NETWORK else RadarTrouble.SERVICE
        } finally {
          refreshing = false
        }
        // Un minuto alla volta: i fotogrammi invecchiano anche fra un caricamento e l'altro.
        for (minute in 1..(if (trouble == null) RadarRefreshMinutes else 1)) {
          wallNow = dataSource.nowMillis()
          if (withTimeoutOrNull(60_000L) { retry.receive() } != null) break
        }
      }
    }
  }
  // Un radar fermo da troppo non e' «adesso»: lo stesso limite di chi legge il radar per dire se piove.
  val lastFrameMillis = frames?.past?.lastOrNull()?.timeMillis
  val stale = lastFrameMillis != null && wallNow - lastFrameMillis > RadarSafety.MAX_FRAME_AGE_MILLIS
  val selectedZoneId = places.firstOrNull { it.id == selectedId }?.zoneId
  val zone = remember(selectedZoneId) { WeatherZones.resolve(selectedZoneId, null, ZoneId.systemDefault()).zoneId }
  // Fase 8 · 429 · La riproduzione (RadarPlayback) col ritmo dei fotogrammi (RadarFramePacer): all'apertura solo quello in
  // vista, poi l'ultima ora un fotogramma alla volta nel budget del servizio; la riproduzione gira sui fotogrammi
  // mostrabili; nello scrub un fotogramma freddo si carica col dito fermo, e intanto si vede l'ultimo pronto.
  // L'istante che si guarda e la pausa sopravvivono alla rotazione.
  val playback = rememberSaveable(
    dataSource,
    saver = listSaver<RadarPlayback, Any?>(
      save = { listOf(it.playing, it.watchedMillis) },
      restore = { (playing, at) -> RadarPlayback(RadarFramePacer(dataSource.tileLedger), at as Long?, playing as Boolean) },
    ),
  ) { RadarPlayback(RadarFramePacer(dataSource.tileLedger)) }
  DisposableEffect(playback) { onDispose { playback.dispose() } }
  val owmPacer = remember(dataSource) { RadarOwmPacer(dataSource.tileLedger) }
  // Il tempo del ritmo: quello dei fotogrammi di Compose (si ferma con la schermata nascosta, come i battiti) piu' la
  // sospensione del telefono (elapsedRealtime − uptimeMillis): e' `elapsedRealtime` al fotogramma. Le scadenze della cache
  // di MapLibre corrono anche col telefono in sonno.
  val clock: suspend () -> Long = { withFrameMillis { it } + dataSource.suspendedMillis() }
  // Un gesto (scrub, play, pausa, livello, pagina) sveglia subito il battito, anche quando a riposo dorme un secondo.
  val kick = remember { Channel<Unit>(Channel.CONFLATED) }
  // Revisione 3 · Finche' la riproduzione non ha caricato l'elenco, la scena e la barra mostrano il presente (o l'istante
  // di prima della rotazione): mai il fotogramma 0 (il piu' vecchio) montato per un istante fuori conto. Un elenco
  // rinnovato entra in scena quando la riproduzione l'ha preso: fino ad allora vale quello di prima.
  val loaded = playback.frames != null
  val shownFrames = playback.frames ?: frames
  val frameIndex = if (loaded) playback.selected else shownFrames?.let(playback::openingIndex) ?: 0
  val playing = playback.playing
  var layer by rememberSaveable { mutableStateOf(RadarLayer.PRECIPITATION) }
  LaunchedEffect(playback) { playback.setPrecipitation(layer == RadarLayer.PRECIPITATION, playback.pacer.lastNow) }
  // Revisione 3 · Il livello e le precipitazioni della riproduzione cambiano insieme, nello stesso fotogramma: il rientro
  // dalle mappe di OpenWeatherMap non monta un fotogramma freddo, l'andata non lascia una scena senza niente.
  val chooseLayer: (RadarLayer) -> Unit = { chosen ->
    layer = chosen
    playback.setPrecipitation(chosen == RadarLayer.PRECIPITATION, playback.pacer.lastNow)
    kick.trySend(Unit)
  }
  // Se la chiave OWM viene tolta (impostazioni, ripristino backup o wipe) si torna subito al radar libero.
  LaunchedEffect(storedOwmKey) {
    if (storedOwmKey != null && !layer.available(owmKey != null)) chooseLayer(RadarLayer.PRECIPITATION)
  }
  // Revisione 3 · Nascosta la pagina (dall'onPause, l'ultimo momento in cui Compose disegna ancora: all'onStop la scena non
  // si ricompone piu'), restano montati solo il fotogramma in vista: al ritorno MapLibre non riconvalida quattro strati.
  DisposableEffect(lifecycle, playback) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> playback.setVisible(false)
        Lifecycle.Event.ON_RESUME -> {
          playback.setVisible(true)
          kick.trySend(Unit)
        }
        else -> Unit
      }
    }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }

  // La camera si ricentra quando cambia la localita' scelta nella home, lasciando liberi i gesti manuali.
  // Dopo una rotazione la vista e' gia' quella di prima ([RadarMapRenderer.rememberController]): non ci si ricentra.
  var centeredOn by rememberSaveable { mutableStateOf<Long?>(null) }
  var focusPoint by rememberSaveable { mutableStateOf<Pair<Double, Double>?>(null) }
  LaunchedEffect(places, selectedId) {
    if (places.isEmpty() || centeredOn == selectedId) return@LaunchedEffect
    val place = places.firstOrNull { it.id == selectedId && !it.isGps }
    val target = place?.let { it.latitude to it.longitude }
      ?: dataSource.locationSnapshot()?.let { it.latitude to it.longitude }
    if (target != null) {
      centeredOn = selectedId
      focusPoint = target
      map.flyTo(target.first, target.second, googleZoom = 7.0)
    }
  }

  val conditions by FluidDeviceConditions.state.collectAsState()
  val allowPrefetch = conditions.allows(FluidWork.Prefetch).allowed
  val frameIntensities by produceState<List<Float?>>(
    initialValue = emptyList(),
    shownFrames,
    focusPoint,
    layer,
    allowPrefetch,
    dataSource,
  ) {
    val all = shownFrames
    val target = focusPoint
    // Azzera subito le barre precedenti cosi' non restano disallineate sotto i nuovi fotogrammi durante il ricaricamento.
    value = emptyList()
    if (all == null || target == null || layer != RadarLayer.PRECIPITATION || !allowPrefetch) {
      return@produceState
    }
    value = try {
      dataSource.loadTimelineProfile(target.first, target.second, all)
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      emptyList()
    }
  }

  // R37 · FW-15 · Gli strati del radar a cui e' mancata qualche tessera (`FluidMapLoadFailureKind.RasterLayer`, una volta
  // per sorgente): la schermata lo dice con discrezione finche' quegli strati sono della scena (RadarRasterLayers.incomplete).
  var failedLayers by remember { mutableStateOf(emptySet<String>()) }
  val onMapLoadFailed: (FluidMapLoadFailure) -> Unit = { failure ->
    when (failure.kind) {
      // Lo stile: senza mappa il radar non ha dove posarsi, il ripiego a tutto schermo con «Riprova».
      FluidMapLoadFailureKind.Style -> onMapFailed()
      // Una tessera del radar: la mappa resta; senza dirlo, un buco nei dati sembrerebbe «qui non piove». Fase 8 · 429: per
      // un minuto niente richieste a ritmo, e il fotogramma con il buco si ripaga col nome nuovo (RadarPlayback.failed).
      FluidMapLoadFailureKind.RasterLayer -> failure.rasterLayerId?.let { id ->
        failedLayers = failedLayers + id
        playback.failed(id, playback.pacer.lastNow)
      }
      // Una tessera della mappa di base: si vede da se', e il radar sopra resta vero. Il motore la scrive nei registri.
      FluidMapLoadFailureKind.Tile -> Unit
    }
  }

  val haptics = rememberFluidHaptics()
  var probeState by remember { mutableStateOf<RadarProbeState?>(null) }
  var probeJob by remember { mutableStateOf<Job?>(null) }
  LaunchedEffect(layer) {
    if (layer != RadarLayer.PRECIPITATION) {
      probeJob?.cancel()
      probeJob = null
      probeState = null
    }
  }
  fun probePoint(lat: Double, lon: Double, expired: Long? = null) {
    probeJob?.cancel()
    probeState = RadarProbeState(lat, lon, loading = true)
    probeJob = scope.launch {
      val sample = try {
        dataSource.probePoint(lat, lon)
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        RadarSample.Unavailable("")
      }
      ensureActive()
      val result = when (sample) {
        is RadarSample.Unavailable -> sample
        is RadarSample.Ok -> sample.takeIf {
          it.reading.isUsableAt(dataSource.nowMillis()) && (expired == null || it.reading.frameTimeMillis > expired)
        } ?: RadarSample.Unavailable("")
      }
      probeState = RadarProbeState(lat, lon, loading = false, sample = result)
      if (expired == null && result is RadarSample.Ok) haptics.play(FluidHapticEvent.Confirm)
    }
  }
  val onMapLongPress: (Double, Double) -> Unit = { lat, lon ->
    if (layer == RadarLayer.PRECIPITATION) {
      haptics.play(FluidHapticEvent.Tick)
      probePoint(lat, lon)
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
      val sample = now.getOrNull(index)
      RadarPin(place.name, place.latitude, place.longitude, sample?.temperatureC, sample?.kind)
    } + listOfNotNull(
      here?.let {
        val sample = now.getOrNull(saved.size)
        RadarPin(hereLabel, it.latitude, it.longitude, sample?.temperatureC, sample?.kind)
      },
    )
  }

  var layersOpen by remember { mutableStateOf(false) }
  var layersOrigin by remember { mutableStateOf<Rect?>(null) }
  var creditsOpen by remember { mutableStateOf(false) }
  var creditsOrigin by remember { mutableStateOf<Rect?>(null) }

  val density = LocalDensity.current
  val navigationBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val defaultBottomPaddingPx = with(density) { 104.dp.roundToPx() }
  var timelineSectionHeightPx by remember { mutableIntStateOf(defaultBottomPaddingPx) }

  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val owmLayer = layer.owmLayer
  val precipitation = playback.precipitation
  LaunchedEffect(frames) { frames?.let { playback.load(it, clock()) } }
  LaunchedEffect(reducedMotion) { playback.fading = !reducedMotion }
  // Fase 8 · 429 · revisione · OpenWeatherMap nel budget: un cambio di livello (o di chiave) rimonta lo strato con tutte le
  // sue tessere. Revisione 3: se il budget ha posto il cambio e' atomico (dal livello di prima a quello nuovo nello stesso
  // fotogramma); se no niente strato finche' c'e' posto, e il badge dice «in caricamento».
  val owmWanted = if (owmLayer != null && owmKey != null) RadarMapCatalog.owmTemplate(owmLayer, owmKey) else null
  var owmShown by remember { mutableStateOf<String?>(null) }
  val owmAllowedAtOnce = remember(owmWanted) {
    owmWanted != null && owmLayer != null && owmPacer.mountable(owmLayer, map.viewport, playback.pacer.lastNow)
  }
  LaunchedEffect(owmWanted) {
    if (owmWanted == null || owmLayer == null) {
      owmShown = null
      return@LaunchedEffect
    }
    if (!owmAllowedAtOnce) {
      while (!owmPacer.mountable(owmLayer, map.viewport, clock())) delay(RadarFramePacer.BEAT_MILLIS)
    }
    owmShown = owmWanted
  }
  val owmScene = if (owmWanted != null && (owmShown == owmWanted || owmAllowedAtOnce)) owmWanted else null
  val owmWaiting = owmLayer != null && owmScene == null
  val scene = RadarMapScene(
    dark = palette.dark,
    frames = shownFrames,
    frameIndex = if (loaded) playback.shown else frameIndex,
    precipitation = precipitation,
    owmTemplate = if (precipitation) null else owmScene,
    location = hasLocationPermission,
    topObscured = 72.dp,
    bottomObscured = navigationBottom + with(density) { timelineSectionHeightPx.toDp() },
    smoothTransition = playing && !reducedMotion,
    playing = playing,
    previousFrameIndex = playback.previous.takeIf { loaded },
    aheadFrameIndex = playback.ahead.takeIf { loaded },
    preparingFrameIndex = playback.preparing.takeIf { loaded },
    pendingFrameIndex = playback.pending.takeIf { loaded },
    cameraMoving = playback.cameraMoving || playback.hidden,
    layerGenerations = playback.generations,
  )
  val owmSceneLayer by rememberUpdatedState(if (scene.owmTemplate != null) owmLayer else null)
  // Lo strato di OpenWeatherMap tiene lo stesso id per ogni livello: con altre tessere (un altro livello, un'altra chiave)
  // la tessera persa di prima non conta piu', e il motore ridice una nuova perdita.
  LaunchedEffect(scene.owmTemplate) { failedLayers = failedLayers - RadarRasterLayers.OWM_LAYER_ID }
  val radarIncomplete = RadarRasterLayers.incomplete(scene, failedLayers)

  // Fase 8 · 429 · Il ritmo sente cio' che la mappa chiede (gli strati montati, la vista) appena cambia; il battito, al piu'
  // ogni 250 ms e all'istante del passo, fa il passo, sceglie cosa preparare e spegne la nota dei fotogrammi ripreparati.
  LaunchedEffect(playback, map) {
    snapshotFlow { playback.mounted() to map.viewport }.collect { (_, viewport) -> playback.observe(clock(), viewport) }
  }
  LaunchedEffect(owmPacer, map) {
    snapshotFlow { owmSceneLayer to map.viewport }
      .collect { (shownLayer, viewport) -> owmPacer.observe(clock(), shownLayer, viewport) }
  }
  LaunchedEffect(playback, map) {
    while (true) {
      val now = clock()
      playback.beat(now, map.viewport)
      val still = playback.stillFailing(failedLayers, now)
      if (still != failedLayers) failedLayers = still
      // A riposo (in pausa, tutto con l'immagine) un battito al secondo; un gesto lo sveglia prima.
      withTimeoutOrNull(playback.wakeInMillis(now).coerceIn(16L, RadarFramePacer.REST_MILLIS)) { kick.receive() }
    }
  }

  PublishScreenBackdrop(key = "radar", backdrop = chromeBackdrop, active = true)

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
        onLoadFailed = onMapLoadFailed,
        modifier = Modifier.fillMaxSize(),
        onLongPress = onMapLongPress,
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

    // Colonna inferiore unica: eventuale sonda radar + legenda precipitazioni + barra del tempo + attribuzione compatta.
    // Un solo contenitore impedisce ogni sovrapposizione anche a fontScale 200%.
    //
    // E' anche un contenitore del piano flottante (scelta di Alessio, 2026-12-17): la scheda della sonda e l'avviso nascono
    // dal vetro vicino e ci rientrano, la legenda diventa il nome dell'altro livello. Grande quanto la mappa, perche' la sua
    // origine resti ferma quando la colonna, ancorata in basso, cresce verso l'alto.
    val ns = rememberFluidGlassNamespace()
    var labelsHeightPx by remember { mutableIntStateOf(0) }
    FluidGlassContainer(Modifier.fillMaxSize()) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
        // In orizzontale, se in colonna non resta posto neppure per la X, affianca i due vetri.
        val beside = probeState != null && maxWidth >= 640.dp &&
          maxHeight < navigationBottom + WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
            with(density) { (labelsHeightPx + timelineSectionHeightPx).toDp() } + 48.dp + 8.dp * 4
        Column(
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
          probeState?.let { probe ->
            RadarProbeCard(
              probe = probe,
              zone = zone,
              nowMillis = dataSource.nowMillis,
              onExpired = { frame ->
                if (probeState == probe && layer == RadarLayer.PRECIPITATION) {
                  probePoint(probe.latitude, probe.longitude, expired = frame)
                }
              },
              backdrop = chromeBackdrop,
              onDismiss = {
                probeJob?.cancel()
                probeJob = null
                probeState = null
              },
              // Prima si misurano legenda, barra e crediti. La sonda prende solo lo spazio che le serve.
              modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .statusBarsPadding()
                .testTag(RadarTags.ProbeCard)
                .fluidGlassId(RadarGlass.Probe, ns),
            )
          }
          // Legenda e avvisi, misurati insieme: contano tutti nello spazio che resta alla sonda.
          val labels: @Composable (Modifier) -> Unit = { labelsModifier -> Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = labelsModifier.fillMaxWidth().onSizeChanged { labelsHeightPx = it.height },
          ) {
            if (radarIncomplete) {
              RadarIncompleteNote(
                backdrop = chromeBackdrop,
                modifier = Modifier
                  .align(Alignment.Start)
                  .testTag(RadarTags.TilesIncomplete)
                  .fluidGlassId(RadarGlass.Note, ns),
              )
            }
            // Senza nessun fotogramma sulla mappa non c'e' niente da spiegare. Fase 8 · 429 · revisione: un livello di
            // OpenWeatherMap che aspetta posto nel budget lo dice nel titolo.
            if (!precipitation || frames != null || trouble == null) {
              RadarLegend(
                layer = layer,
                waiting = owmWaiting,
                map = palette.ink,
                backdrop = chromeBackdrop,
                modifier = Modifier
                  .align(Alignment.Start)
                  .testTag(if (precipitation) RadarTags.Legend else RadarTags.ActiveLayerBadge)
                  .semantics(mergeDescendants = true) {}
                  .fluidGlassId(RadarGlass.Legend, ns),
              )
            }
            val failed = trouble
            if (precipitation && (stale || (frames == null && failed != null))) {
              val reason = failed?.let { stringResource(it.messageRes) }
              val state = lastFrameMillis?.let {
                val at = if (wallNow - it < 86_400_000L) TimeFormats.time(it, zone) else TimeFormats.dayTime(it, zone)
                stringResource(R.string.radar_stale, at)
              } ?: stringResource(R.string.radar_unavailable)
              RadarTroubleRow(
                text = listOfNotNull(state, reason).joinToString(" "),
                retrying = refreshing,
                onRetry = { retry.trySend(Unit) },
                backdrop = chromeBackdrop,
                noteModifier = Modifier.testTag(RadarTags.Trouble).fluidGlassId(RadarGlass.Trouble, ns),
                retryModifier = Modifier.testTag(RadarTags.Retry).fluidGlassId(RadarGlass.Retry, ns),
              )
            }
          } }
          val time: @Composable () -> Unit = {
            Column(
              verticalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { size ->
                  if (size.height > 0) timelineSectionHeightPx = size.height
                },
            ) {
              RadarTimelineBar(
                frames = shownFrames,
                // Fermo da troppo: i minuti si contano da adesso, non dall'ultimo fotogramma.
                presentMillis = if (stale) wallNow else null,
                failed = frames == null && trouble != null && !refreshing,
                index = frameIndex,
                playing = playing,
                frameIntensities = frameIntensities,
                availableFrames = if (precipitation && loaded) playback.cachedFrames else null,
                loading = loaded && playback.loading,
                unavailable = loaded && playback.unavailable,
                canPlay = loaded && playback.canPlay,
                backdrop = chromeBackdrop,
                onTogglePlay = {
                  scope.launch {
                    if (playback.playing) playback.pause() else playback.play(clock())
                    kick.trySend(Unit)
                  }
                },
                onScrubStart = {
                  playback.pause()
                  kick.trySend(Unit)
                },
                onScrub = { chosen ->
                  scope.launch {
                    playback.scrub(chosen, clock())
                    kick.trySend(Unit)
                  }
                },
                modifier = Modifier
                  .fillMaxWidth()
                  .fluidTutorialAnchor("radar_timeline_bar")
                  .testTag(RadarTags.TimelineBar)
                  .fluidGlassId(RadarGlass.Timeline, ns),
              )
              // La capsula delle fonti resta un vetro suo: e' una firma, non un tasto della barra del tempo.
              FluidGlassNested {
                RadarAttributionChip(
                  backdrop = chromeBackdrop,
                  onClick = { creditsOpen = true },
                  onOriginMeasured = { creditsOrigin = it },
                  modifier = Modifier.align(Alignment.End),
                )
              }
            }
          }
          if (beside) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
              labels(Modifier.weight(1f))
              Box(Modifier.weight(1f)) { time() }
            }
          } else {
            labels(Modifier)
            time()
          }
        }
      }
    }

    // Popover 4.0 dei livelli: nasce dal tasto livelli e rifrange la mappa viva.
    RadarLayersPopover(
      open = layersOpen,
      selected = layer,
      hasOwmKey = owmKey != null,
      origin = { layersOrigin },
      onSelect = { chosen ->
        chooseLayer(chosen)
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
    // Su due righe, e poi coi puntini: un nome lungo non esce dallo schermo e non copre mezza mappa.
    Text(
      pin.name,
      style = MaterialTheme.typography.labelMedium,
      color = palette.onPanel,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.widthIn(max = RadarPinNameWidth * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)),
    )
    if (pin.isPrecipitating) {
      val icon = when (pin.kind) {
        WeatherKind.THUNDERSTORM -> FluidIcons.Thunderstorm
        WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> FluidIcons.AcUnit
        else -> FluidIcons.WaterDrop
      }
      Spacer(Modifier.width(5.dp))
      FluidIcon(
        imageVector = icon,
        contentDescription = pin.kind?.labelRes()?.let { stringResource(it) },
        // I colori del meteo sono fatti per il cielo: su un pannello chiaro, cosi' chiari non si vedono.
        tint = WeatherColors.precipitationFor(pin.kind).let { if (palette.dark) it else lerp(it, Color.Black, 0.45f) },
        size = 13.dp,
        modifier = Modifier.testTag(RadarTags.pinRainBadge(pin.name)),
      )
    }
    val temperature = pin.temperatureC
    if (temperature != null) {
      val units = rememberUnitFormatter()
      Spacer(Modifier.width(6.dp))
      Text(
        units.degrees(temperature),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = palette.onPanel,
      )
    }
  }
}

/**
 * R37 · FW-15 · L'indicazione discreta e onesta che una parte del radar non e' arrivata (una tessera di un fotogramma o
 * dello strato di OpenWeatherMap): senza, un buco nei dati sulla mappa sembrerebbe «qui non piove». Una riga di vetro che
 * va a capo (anche al 200%), l'icona decorativa, e TalkBack la annuncia una volta quando compare.
 */
@Composable
private fun RadarIncompleteNote(backdrop: GlassBackdropState, modifier: Modifier = Modifier) {
  val shape = ContinuousCornerShape(FluidRadius.Group)
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = modifier
      .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
      .fluidGlass(FluidGlass.Regular, shape, backdrop)
      .padding(horizontal = 12.dp, vertical = 8.dp),
  ) {
    FluidIcon(
      FluidIcons.CloudOff,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
      size = 16.dp,
    )
    Text(
      text = stringResource(R.string.radar_tiles_incomplete),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

/**
 * Il radar che non c'e', o che si e' fermato: perche', e il tasto che ci riprova subito. Sono due vetri che nascono dalla
 * barra del tempo accanto.
 */
@Composable
private fun RadarTroubleRow(
  text: String,
  retrying: Boolean,
  onRetry: () -> Unit,
  backdrop: GlassBackdropState,
  noteModifier: Modifier,
  retryModifier: Modifier,
) {
  // Un tasto appena arrivato non conta i tocchi: il dito cercava quello che c'era prima.
  var settled by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    delay(GlassSettleMillis)
    settled = true
  }
  val note: @Composable (Modifier) -> Unit = { modifier ->
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = modifier
        .semantics { liveRegion = LiveRegionMode.Polite }
        .then(noteModifier)
        .fluidGlass(FluidGlass.Regular, ContinuousCornerShape(FluidRadius.Group), backdrop)
        .padding(horizontal = 14.dp, vertical = 10.dp),
    )
  }
  // Accanto, a ogni misura del testo: uno sotto l'altro coprivano la mappa. Col testo grande «Riprova» e' la sua icona.
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth(),
  ) {
    note(Modifier.weight(1f))
    if (LocalDensity.current.fontScale >= RadarLargeFontScaleThreshold) {
      FluidGlassIconButton(onClick = { if (settled) onRetry() }, enabled = !retrying, backdrop = backdrop, modifier = retryModifier) {
        FluidIcon(FluidIcons.Refresh, contentDescription = stringResource(R.string.common_retry), size = 24.dp)
      }
    } else {
      FluidGlassButton(
        text = stringResource(R.string.common_retry),
        onClick = { if (settled) onRetry() },
        enabled = !retrying,
        backdrop = backdrop,
        modifier = retryModifier,
      )
    }
  }
}

/** Scheda vetro della sonda radar a pressione lunga: intensita' Marshall-Palmer, ETA e moto. */
@Composable
private fun RadarProbeCard(
  probe: RadarProbeState,
  zone: ZoneId,
  nowMillis: () -> Long,
  onExpired: (Long) -> Unit,
  backdrop: GlassBackdropState,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val subtle = MaterialTheme.colorScheme.onSurfaceVariant
  val shape = ContinuousCornerShape(FluidRadius.Group)
  val close: @Composable () -> Unit = {
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier
        .size(48.dp)
        .clip(FluidCapsuleShape)
        .clickable(role = Role.Button, onClick = onDismiss)
        .testTag(RadarTags.ProbeClose),
    ) {
      FluidIcon(
        FluidIcons.Close,
        contentDescription = stringResource(R.string.common_close),
        tint = subtle,
        size = 18.dp,
      )
    }
  }
  val title: @Composable (Modifier) -> Unit = {
    Text(
      text = stringResource(R.string.radar_probe_title),
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
      color = MaterialTheme.colorScheme.onSurface,
      modifier = it,
    )
  }
  BoxWithConstraints(modifier.fluidGlass(FluidGlass.Regular, shape, backdrop).padding(horizontal = 14.dp)) {
    val scroll = key(probe.latitude, probe.longitude) { rememberScrollState() }
    // Se sotto la X non entra neppure una riga, anche il titolo scorre al suo fianco.
    val line = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
    if (maxHeight < 68.dp + 4.dp + line) {
      Row(Modifier.fillMaxWidth().padding(vertical = ((maxHeight - 48.dp) / 2).coerceIn(0.dp, 10.dp))) {
        Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          title(Modifier)
          RadarProbeReading(probe, zone, nowMillis, onExpired)
        }
        close()
      }
    } else {
      Column(Modifier.padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          title(Modifier.weight(1f))
          close()
        }
        RadarProbeReading(probe, zone, nowMillis, onExpired, Modifier.verticalScroll(scroll))
      }
    }
  }
}

@Composable
private fun RadarProbeReading(
  probe: RadarProbeState,
  zone: ZoneId,
  nowMillis: () -> Long,
  onExpired: (Long) -> Unit,
  modifier: Modifier = Modifier,
) {
  val units = rememberUnitFormatter()
  val resources = LocalContext.current.resources
  val subtle = MaterialTheme.colorScheme.onSurfaceVariant
  Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    if (probe.loading) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FluidSpinner(size = 16.dp)
        Text(
          text = stringResource(R.string.radar_probe_loading),
          style = MaterialTheme.typography.bodySmall,
          color = subtle,
        )
      }
    } else {
      when (val sample = probe.sample) {
        is RadarSample.Ok -> {
          val reading = sample.reading
          // I minuti dell'ETA scorrono ogni 30 s. Alla scadenza si chiede un fotogramma nuovo una volta sola.
          val lifecycle = LocalLifecycleOwner.current.lifecycle
          val liveNow by produceState(nowMillis(), probe, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
              value = nowMillis()
              while (reading.isUsableAt(value)) {
                val remaining = RadarSafety.MAX_FRAME_AGE_MILLIS - (value - reading.frameTimeMillis)
                delay(minOf(30_000L, remaining + 1L))
                value = nowMillis()
              }
              onExpired(reading.frameTimeMillis)
            }
          }
          val primaryText = if (reading.rainingNow) {
            val rate = "${units.precipitation(RadarObservations.millimetresPerHour(reading.atPointDbz), 1)}/h"
            stringResource(R.string.radar_probe_rain_rate, rate, reading.atPointDbz)
          } else {
            stringResource(R.string.radar_probe_dry)
          }
          Text(
            text = primaryText,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
          )
          val details = buildList {
            if (!reading.rainingNow) {
              reading.nearest?.let { echo ->
                add(
                  stringResource(
                    R.string.radar_probe_nearest,
                    units.distance(echo.km),
                    compassPoint(resources, echo.bearingDeg.toDouble()),
                  ),
                )
              }
            }
            val now = maxOf(liveNow, reading.sampledAtMillis ?: liveNow)
            val eta = reading.absoluteEta(now)
            eta?.arrivalAtMillis?.let { arr ->
              val mins = ((arr - now) / 60_000L).coerceAtLeast(1L).toInt()
              add(stringResource(R.string.radar_probe_arrives, mins))
            }
            eta?.endAtMillis?.let { end ->
              val mins = ((end - now) / 60_000L).coerceAtLeast(1L).toInt()
              add(stringResource(R.string.radar_probe_ends, mins))
            }
            reading.motion?.takeIf { it.isReliable }?.let { motion ->
              add(stringResource(R.string.radar_probe_motion, units.wind(motion.speedKmh)))
            }
          }
          if (details.isNotEmpty()) {
            Text(
              text = details.joinToString(" · "),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
          val confidenceRes = when {
            reading.confidence >= 0.7 -> R.string.radar_confidence_high
            reading.confidence >= 0.4 -> R.string.radar_confidence_medium
            else -> R.string.radar_confidence_low
          }
          val frameLabel = stringResource(R.string.radar_probe_frame_time, TimeFormats.time(reading.frameTimeMillis, zone))
          Text(
            text = "$frameLabel · ${stringResource(R.string.radar_probe_confidence, stringResource(confidenceRes))}",
            style = MaterialTheme.typography.labelSmall,
            color = subtle,
          )
        }
        is RadarSample.Unavailable -> {
          val unavailableRes = if (sample.geographicCoverage == GeographicCoverage.OUTSIDE) {
            R.string.radar_probe_outside_coverage
          } else {
            R.string.radar_probe_unavailable
          }
          Text(
            text = stringResource(unavailableRes),
            style = MaterialTheme.typography.bodySmall,
            color = subtle,
          )
        }
        null -> Unit
      }
    }
  }
}

@Composable
private fun RadarTimelineBar(
  frames: RadarFrames?,
  /** L'istante da cui si contano i minuti; null: l'ultimo fotogramma, che e' «adesso». */
  presentMillis: Long?,
  /** I fotogrammi non sono arrivati, e non si stanno piu' aspettando. */
  failed: Boolean,
  index: Int,
  playing: Boolean,
  frameIntensities: List<Float?>,
  onTogglePlay: () -> Unit,
  onScrubStart: () -> Unit,
  onScrub: (Int) -> Unit,
  backdrop: GlassBackdropState,
  modifier: Modifier = Modifier,
  availableFrames: Set<Int>? = null,
  loading: Boolean = false,
  unavailable: Boolean = false,
  canPlay: Boolean = true,
) {
  val count = frames?.all?.size ?: 0
  val nowIndex = frames?.nowIndex ?: 0
  // Fase 8 · 429 · revisione: un fotogramma senza immagine lo dice, nell'etichetta e a TalkBack, invece di sembrare
  // «qui non piove». Revisione 3: l'etichetta ha larghezza fissa e mostra la forma breve («in caricamento», «non
  // disponibile»); TalkBack sente quella lunga, col tempo del fotogramma.
  val labels = (0 until count).map { frame ->
    val time = timelineLabel(RadarTimeline.offset(frames!!.all[frame].timeMillis, presentMillis ?: frames.past.last().timeMillis))
    time to stringResource(R.string.radar_frame_loading, time)
  }
  val loadingLabel = stringResource(R.string.radar_loading)
  val current = labels.getOrNull(index.coerceIn(0, (count - 1).coerceAtLeast(0)))
  val unavailableSpoken = current?.let { stringResource(R.string.radar_frame_unavailable, it.first) }
  val resources = LocalContext.current.resources
  fun spoken(value: Int): String {
    val (time, waiting) = labels.getOrNull(value) ?: return loadingLabel
    // Il fotogramma in vista rotto si dice «non disponibile», come l'etichetta; uno che arriva, «in caricamento».
    if (value == index && unavailable && unavailableSpoken != null) return unavailableSpoken
    val frame = if (availableFrames != null && value !in availableFrames) waiting else time
    if (frameIntensities.size != count) return frame
    val level = frameIntensities[value]
    val intensity = when {
      level == null || !level.isFinite() -> resources.getString(R.string.radar_probe_unavailable)
      level <= 0f -> resources.getString(R.string.radar_probe_dry)
      // Le parole della legenda, agli stessi gradini.
      else -> when (val word = RainViewerPalette.legend.lastOrNull { it.dbz <= (level * 60).roundToInt() }?.labelRes ?: R.string.radar_legend_drizzle) {
        R.string.radar_legend_drizzle, R.string.radar_legend_hail -> resources.getString(word)
        else -> resources.getString(R.string.radar_intensity_a11y, resources.getString(word))
      }
    }
    return "$frame · $intensity"
  }
  val loadingShort = stringResource(R.string.radar_frame_loading_short)
  val unavailableShort = stringResource(R.string.radar_frame_unavailable_short)
  val label = when {
    failed -> unavailableShort
    frames == null || count == 0 || current == null -> loadingLabel
    unavailable -> unavailableShort
    loading -> loadingShort
    else -> current.first
  }
  val labelSpoken = when {
    failed -> unavailableShort
    frames == null || count == 0 || current == null -> loadingLabel
    unavailable -> unavailableSpoken ?: unavailableShort
    loading -> current.second
    else -> current.first
  }
  // In pausa l'etichetta e' una regione viva garbata: quando il fotogramma scelto arriva, TalkBack lo dice senza
  // interrompere. In riproduzione no: cambierebbe ogni 450 ms.
  val labelSemantics = Modifier.semantics {
    contentDescription = labelSpoken
    if (!playing) liveRegion = LiveRegionMode.Polite
  }
  val fontScale = LocalDensity.current.fontScale
  val largeFont = fontScale > RadarTimelineOneRowFontScale
  val showIntensityBars = count > 1 && frameIntensities.size == count && frameIntensities.any { (it ?: 0f) > 0f }

  val playButton: @Composable () -> Unit = {
    FluidCapsuleAction(
      icon = if (playing) FluidIcons.Filled.Pause else FluidIcons.Filled.PlayArrow,
      contentDescription = if (playing) stringResource(R.string.radar_pause) else stringResource(R.string.radar_play),
      onClick = onTogglePlay,
      // Revisione 3 · Una fonte senza cache (il DPC) non ha un giro da far partire.
      enabled = frames != null && canPlay,
      modifier = Modifier.testTag(RadarTags.PlayPause),
    )
  }

  val scrubberWithIntensity: @Composable (Modifier) -> Unit = { scrubberModifier ->
    Column(modifier = scrubberModifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      FluidScrubber(
        position = { index.toFloat() },
        onSeek = { value -> onScrub(value.roundToInt()) },
        modifier = Modifier.fillMaxWidth(),
        valueRange = 0f..(count - 1).coerceAtLeast(0).toFloat(),
        enabled = count > 1,
        step = 1f,
        marks = if (count > 1) listOf(nowIndex.toFloat()) else emptyList(),
        onScrubStart = onScrubStart,
        onScrub = { value -> onScrub(value.roundToInt()) },
        contentDescription = stringResource(R.string.radar_timeline_a11y),
        valueDescription = { value, _ -> spoken(value.roundToInt()) },
        keyStep = 1f,
        backdrop = backdrop,
      )
      // Sempre presente, anche vuota (con OpenWeatherMap o prima dei fotogrammi): l'altezza della barra non cambia, e la
      // camera dell'apertura resta centrata fra i tasti e la barra.
      RadarFrameReadiness(
        count = if (availableFrames != null && count > 1) count else 0,
        ready = availableFrames.orEmpty(),
        activeIndex = index,
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 8.dp)
          .height(3.dp)
          .testTag(RadarTags.FrameReadiness),
      )
      if (showIntensityBars) {
        RadarIntensityMiniChart(
          intensities = frameIntensities,
          activeIndex = index,
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .height(10.dp)
            .testTag(RadarTags.IntensityChart),
        )
      }
    }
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
        FluidGlassNested {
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
                .then(labelSemantics)
                .testTag(RadarTags.TimeLabel),
            )
          }
          scrubberWithIntensity(Modifier.fillMaxWidth())
        }
      }
    } else {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
          .fluidGlass(FluidGlass.Regular, shape, backdrop)
          .padding(horizontal = 8.dp, vertical = 6.dp),
      ) {
        FluidGlassNested {
          playButton()
          scrubberWithIntensity(Modifier.weight(1f))
          Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
              // Revisione 3 · Larghezza fissa: lo scrubber accanto non si allarga ne' si stringe sotto il dito quando
              // l'etichetta cambia (adesso, -1 h 40 min, in caricamento).
              .width(RadarTimelineLabelWidth * fontScale.coerceAtLeast(1f))
              .padding(end = 4.dp)
              .then(labelSemantics)
              .testTag(RadarTags.TimeLabel),
          )
        }
      }
    }
  }
}

/**
 * Fase 8 · 429 · revisione · Una tacca per fotogramma sotto la barra del tempo: piena se e' arrivato, attenuata se no
 * (l'ultima ora arriva da sola, la seconda su richiesta). Decorativa per TalkBack: il valore della barra dice gia'
 * «in caricamento» sul fotogramma che non c'e' ancora.
 */
@Composable
private fun RadarFrameReadiness(
  count: Int,
  ready: Set<Int>,
  activeIndex: Int,
  modifier: Modifier = Modifier,
) {
  val ink = MaterialTheme.colorScheme.onSurface
  Canvas(modifier) {
    if (count <= 0 || size.width <= 0f || size.height <= 0f) return@Canvas
    val gap = 2.dp.toPx()
    val width = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.dp.toPx())
    val radius = CornerRadius(size.height / 2f, size.height / 2f)
    for (index in 0 until count) {
      val alpha = when {
        index !in ready -> 0.12f
        index == activeIndex -> 0.7f
        else -> 0.35f
      }
      drawRoundRect(
        color = ink.copy(alpha = alpha),
        topLeft = Offset(index * (width + gap), 0f),
        size = Size(width, size.height),
        cornerRadius = radius,
      )
    }
  }
}

@Composable
private fun RadarIntensityMiniChart(
  intensities: List<Float?>,
  activeIndex: Int,
  modifier: Modifier = Modifier,
) {
  val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
  val unknownTick = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
  // La lettura della barra scelta e' gia' sul cursore.
  Canvas(modifier) {
    if (intensities.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
    val gap = 2.dp.toPx()
    val barWidth = ((size.width - gap * (intensities.size - 1)) / intensities.size).coerceAtLeast(2.dp.toPx())
    val radius = CornerRadius(barWidth / 2f, barWidth / 2f)
    intensities.forEachIndexed { idx, raw ->
      val x = idx * (barWidth + gap)
      if (raw == null) {
        // Fotogramma mancante o copertura < 50%: tratto centrale sottile, mai confuso con 0 (asciutto).
        val dotHeight = 1.dp.toPx()
        drawRoundRect(
          color = if (idx == activeIndex) unknownTick.copy(alpha = 0.18f) else unknownTick,
          topLeft = Offset(x + barWidth * 0.25f, (size.height - dotHeight) / 2f),
          size = Size(barWidth * 0.5f, dotHeight),
          cornerRadius = CornerRadius(dotHeight / 2f, dotHeight / 2f),
        )
        return@forEachIndexed
      }
      val level = raw.coerceIn(0f, 1f)
      val barHeight = if (level > 0f) (size.height * level).coerceAtLeast(3.dp.toPx()) else 2.dp.toPx()
      val baseColor = when {
        level <= 0f -> muted
        level >= HeavyIntensity -> WeatherColors.Danger
        level >= ModerateIntensity -> WeatherColors.Warning
        else -> WeatherColors.Rain
      }
      val alpha = if (idx == activeIndex) 1f else if (level > 0f) 0.55f else 0.7f
      drawRoundRect(
        color = baseColor.copy(alpha = alpha),
        topLeft = Offset(x, size.height - barHeight),
        size = Size(barWidth, barHeight),
        cornerRadius = radius,
      )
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
