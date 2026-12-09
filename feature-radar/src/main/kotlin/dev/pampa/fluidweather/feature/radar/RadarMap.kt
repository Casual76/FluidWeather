package dev.pampa.fluidweather.feature.radar

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapProjector
import dev.antigravity.fluidengine.map.FluidMapState
import dev.antigravity.fluidengine.map.FluidSystemLocationEffect
import dev.antigravity.fluidengine.map.rememberFluidMapEngine
import dev.pampa.fluidweather.core.weather.RadarFrames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Quello che la mappa deve mostrare, deciso dalla schermata. Un valore solo, confrontabile: il
 * renderer lo riceve a ogni composizione e la mappa tocca solo cio' che e' cambiato.
 */
internal data class RadarMapScene(
  val dark: Boolean = false,
  val frames: RadarFrames? = null,
  val frameIndex: Int = 0,
  val precipitation: Boolean = true,
  /** L'indirizzo dei tile OWM del livello scelto, null se il livello non e' di OWM. */
  val owmTemplate: String? = null,
  val location: Boolean = false,
  /** Lo spazio in alto (tasti) e in basso (barra del tempo), in pixel: la camera centra fra i due. */
  val topPaddingPx: Int = 0,
  val bottomPaddingPx: Int = 0,
  /**
   * Vero durante la riproduzione (fuori da movimento ridotto): attiva la dissolvenza rapida
   * «sosta e fusione» da 110 ms; falso nello scrub manuale o con movimento ridotto (taglio 0 ms).
   */
  val smoothTransition: Boolean = false,
  /**
   * Ondata 2c-1 · Vero mentre la timeline scorre da sola. In pausa e nello scrub resta montato solo il fotogramma in
   * vista (vedi [RadarRasterLayers.mountedFrameIndices]).
   */
  val playing: Boolean = false,
) {
  /** [owmTemplate] porta la chiave OWM: la scena non la stampa mai (log, eccezioni, strumenti di debug). */
  override fun toString(): String =
    "RadarMapScene(frameIndex=$frameIndex, precipitation=$precipitation, owm=${owmTemplate != null}, " +
      "smoothTransition=$smoothTransition, playing=$playing)"
}

/**
 * Contratto minimo fra [RadarScreen] e la superficie cartografica sottostante.
 *
 * Separa la schermata dal motore della mappa: permette prove Compose/Robolectric complete senza
 * librerie native `.so`. Dalla Ondata 2c-1 la superficie vera e' quella di `engine-map`
 * ([EngineRadarMapRenderer], FW-02).
 */
internal interface RadarMapSurfaceController {
  /** Cambia a ogni movimento della camera: i pin lo leggono nel layout senza ricomporre. */
  val cameraTick: IntState

  /** Vero quando il nord non e' in alto (la mappa girata con due dita): compare il tasto che lo riporta su. */
  val rotated: Boolean get() = false

  /** Dove cade un punto sulla mappa, in pixel dal suo angolo in alto a sinistra. Null senza mappa. */
  fun screenPoint(latitude: Double, longitude: Double): PointF?

  /** Porta la camera su un punto, con gli zoom storici del radar (vedi [RadarMapCatalog.zoom]), col nord in alto. */
  fun flyTo(latitude: Double, longitude: Double, googleZoom: Double)

  /** Riporta il nord in alto. */
  fun resetNorth() = Unit
}

/**
 * Motore di resa della mappa radar. Di serie usa [EngineRadarMapRenderer] (`engine-map`: MapLibre in `TextureView` col
 * limite dei fotogrammi dello schermo, gli strati raster FW-02, lo stile che non arriva); nelle prove JVM/Robolectric
 * viene sostituito tramite [LocalRadarMapRenderer], o si prova lui stesso col disegno di `engine-map`
 * (`LocalFluidMapEngine provides FluidSketchMapEngine()`).
 */
internal interface RadarMapRenderer {
  @Composable
  fun rememberController(): RadarMapSurfaceController

  @Composable
  fun Surface(
    controller: RadarMapSurfaceController,
    scene: RadarMapScene,
    loadColor: Color,
    onFrameRendered: () -> Unit,
    onFailed: () -> Unit,
    modifier: Modifier,
    onLongPress: (Double, Double) -> Unit = { _, _ -> },
  )
}

internal val LocalRadarMapRenderer = staticCompositionLocalOf<RadarMapRenderer> { EngineRadarMapRenderer }

/**
 * Ondata 2c-1 · La mappa del radar dietro le quinte, sopra lo stato di `engine-map` ([FluidMapState]): dove sta un punto
 * sullo schermo, vola qui, il nord in alto.
 *
 * **La camera dell'apertura.** Il motore collega la sua mappa allo stato qualche fotogramma dopo la prima composizione, e
 * una camera chiesta in quel mezzo andrebbe persa (il collegamento riporta la camera della mappa appena nata). Per questo
 * la superficie nasce solo quando si sa dove guardare: il primo [flyTo] arrivato prima la decide ([initialTarget]); se
 * non arriva niente entro [RadarMapCatalog.INITIAL_CAMERA_WAIT_MILLIS] parte sull'Italia, come prima.
 *
 * Le misure le prende la superficie ([sizePx]): la proiezione ([FluidMapProjector]) e' quella della camera di adesso,
 * con la stessa matematica di MapLibre. Vive sul thread principale, come la mappa.
 */
internal class EngineRadarMapController(private val scope: CoroutineScope) : RadarMapSurfaceController {

  /** Lo stato della mappa: null finche' la superficie non e' nata. */
  var mapState: FluidMapState? by mutableStateOf(null)
    private set

  /** Il punto e lo zoom (di MapLibre) chiesti prima che la superficie nascesse: la sua prima camera. */
  var initialTarget: Pair<FluidGeoPoint, Double>? by mutableStateOf(null)
    private set

  /** La misura della superficie, in pixel. */
  var sizePx: IntSize by mutableStateOf(IntSize.Zero)

  /** La densita' dello schermo, per la proiezione. */
  var density: Float = 1f

  /** Le fasce coperte dai comandi in alto e dalla barra del tempo in basso, in pixel. */
  var topPaddingPx: Int = 0
  var bottomPaddingPx: Int = 0

  override val cameraTick: IntState = object : IntState {
    // Leggere la camera qui registra la lettura nel layout dei pin: si rimettono a ogni movimento, senza ricomporre.
    override val intValue: Int get() = mapState?.camera?.hashCode() ?: 0
  }

  private val rotatedState = derivedStateOf { mapState?.camera?.isRotated == true }

  override val rotated: Boolean get() = rotatedState.value

  private fun projector(): FluidMapProjector? {
    val state = mapState ?: return null
    val size = sizePx
    if (size.width <= 0 || size.height <= 0) return null
    return FluidMapProjector(state.camera, size.width.toFloat(), size.height.toFloat(), density)
  }

  override fun screenPoint(latitude: Double, longitude: Double): PointF? {
    val at = projector()?.toScreen(FluidGeoPoint(latitude.coerceIn(-90.0, 90.0), longitude)) ?: return null
    return PointF(at.x, at.y)
  }

  /** Il punto della Terra sotto il pixel [offset] della superficie. Null senza mappa. */
  fun geoAt(offset: Offset): FluidGeoPoint? = projector()?.toGeo(offset)

  override fun flyTo(latitude: Double, longitude: Double, googleZoom: Double) {
    val target = FluidGeoPoint(latitude.coerceIn(-90.0, 90.0), longitude)
    val zoom = RadarMapCatalog.zoom(googleZoom)
    val state = mapState
    if (state == null) {
      initialTarget = target to zoom
      return
    }
    val camera = centeredCamera(target, zoom)
    flight?.cancel()
    flight = scope.launch {
      state.animateTo(camera)
      if (state.isGestureActive) return@launch
      // R36 · Il motore puo' collegare la mappa durante il volo o subito dopo, riportando la camera della mappa appena
      // nata (richiesta all'engine per la R37). Mitigazione: a fine volo la camera chiesta si riafferma una volta, e di
      // nuovo se nei secondi dopo la mappa riporta un'altra camera senza che il dito l'abbia presa.
      state.moveTo(camera)
      val drift = withTimeoutOrNull(RadarMapCatalog.CAMERA_REASSERT_MILLIS) {
        snapshotFlow { state.camera to state.isGestureActive }
          .first { (current, gesture) -> gesture || !RadarCamera.near(current, camera) }
      }
      if (drift != null && !drift.second && !state.isGestureActive) state.moveTo(camera)
    }
  }

  override fun resetNorth() {
    val state = mapState ?: return
    flight?.cancel()
    scope.launch { state.resetNorth() }
  }

  /** Il volo in corso (e la sua riaffermazione): un volo nuovo lo sostituisce. */
  private var flight: Job? = null

  /** La camera con cui nasce la superficie: il punto chiesto, o l'Italia. */
  fun initialCamera(): FluidMapCamera {
    val (target, zoom) = initialTarget ?: (RadarCamera.Italy to RadarMapCatalog.zoom(RadarCamera.INITIAL_GOOGLE_ZOOM))
    return centeredCamera(target, zoom)
  }

  /** Fa nascere lo stato della mappa (una volta): da qui i [flyTo] volano. */
  fun mount(): FluidMapState = mapState ?: FluidMapState(initialCamera()).also {
    it.minZoom = RadarMapCatalog.MIN_ZOOM
    it.maxZoom = RadarMapCatalog.MAX_ZOOM
    mapState = it
  }

  private fun centeredCamera(target: FluidGeoPoint, zoom: Double): FluidMapCamera =
    RadarCamera.centered(target, zoom, sizePx.width, sizePx.height, density, topPaddingPx, bottomPaddingPx)
}

/**
 * Ondata 2c-1 · FW-02 · Il radar sulla mappa di `engine-map`:
 * - la superficie del motore ([dev.antigravity.fluidengine.map.FluidMapEngine.Surface]) con gli strati raster di
 *   [RadarRasterLayers] (fotogrammi RainViewer o DPC, oppure OpenWeatherMap) sotto le scritte, e `onStyleLoadFailed` che
 *   porta la schermata al ripiego onesto;
 * - il limite dei fotogrammi allo schermo e la `TextureView` che il vetro rifrange sono quelli del motore
 *   (`FluidMapLibreEngine`);
 * - la pressione lunga per la sonda del radar ([radarLongPress]), il puntino della posizione
 *   ([FluidSystemLocationEffect]) e l'avviso al vetro sopra quando la mappa si muove o cambia fotogramma.
 */
internal object EngineRadarMapRenderer : RadarMapRenderer {

  @Composable
  override fun rememberController(): RadarMapSurfaceController {
    val scope = rememberCoroutineScope()
    return remember(scope) { EngineRadarMapController(scope) }
  }

  @Composable
  override fun Surface(
    controller: RadarMapSurfaceController,
    scene: RadarMapScene,
    loadColor: Color,
    onFrameRendered: () -> Unit,
    onFailed: () -> Unit,
    modifier: Modifier,
    onLongPress: (Double, Double) -> Unit,
  ) {
    val map = controller as? EngineRadarMapController
      ?: error("EngineRadarMapRenderer requires a controller created by rememberController()")
    val engine = rememberFluidMapEngine()
    val density = LocalDensity.current.density
    val currentOnFrameRendered by rememberUpdatedState(onFrameRendered)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    SideEffect {
      map.density = density
      map.topPaddingPx = scene.topPaddingPx
      map.bottomPaddingPx = scene.bottomPaddingPx
    }

    // La superficie nasce quando si sa dove guardare (vedi EngineRadarMapController), e solo con le misure.
    var waited by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
      delay(RadarMapCatalog.INITIAL_CAMERA_WAIT_MILLIS)
      waited = true
    }
    val state = map.mapState
    val ready = (map.initialTarget != null || waited) && map.sizePx.width > 0 && map.sizePx.height > 0
    LaunchedEffect(ready) { if (ready) map.mount() }

    // `playing` conta da solo: col movimento ridotto `smoothTransition` resta falso anche in riproduzione, e senza di
    // lui la pausa lascerebbe montati i fotogrammi avanti.
    val layers = remember(scene.frames, scene.frameIndex, scene.precipitation, scene.owmTemplate, scene.smoothTransition, scene.playing) {
      RadarRasterLayers.of(scene)
    }
    val styleFailed = remember { { _: String -> currentOnFailed() } }

    Box(
      modifier
        .background(loadColor)
        .onSizeChanged { map.sizePx = it }
        .radarLongPress { offset -> map.geoAt(offset)?.let { currentOnLongPress(it.latitude, it.longitude) } }
        .testTag(RadarTags.Map),
    ) {
      if (state != null) {
        engine.Surface(state, RadarMapCatalog.STYLE, scene.dark, Modifier.fillMaxSize(), layers, styleFailed)
        FluidSystemLocationEffect(state, enabled = scene.location)
        RadarUserDot(state, map)
      }
    }

    // Il vetro sopra rilegge la mappa quando la camera si muove e quando cambia il fotogramma (le tessere che arrivano
    // a mappa ferma le sente da se' dai fotogrammi della finestra, F7.33e).
    LaunchedEffect(state) {
      val current = state ?: return@LaunchedEffect
      snapshotFlow { current.camera }.collect { currentOnFrameRendered() }
    }
    LaunchedEffect(layers) { currentOnFrameRendered() }
  }
}

/**
 * Il puntino del telefono, quello che MapLibre disegnava col suo `LocationComponent`: la posizione viva la tiene
 * [FluidSystemLocationEffect] in [FluidMapState.userLocation]. Decorativo per TalkBack: il pin «Qui» dice gia' dove sei.
 */
@Composable
private fun RadarUserDot(state: FluidMapState, map: EngineRadarMapController) {
  val color = MaterialTheme.colorScheme.primary
  Canvas(Modifier.fillMaxSize()) {
    val here = state.userLocation ?: return@Canvas
    val projector = FluidMapProjector(state.camera, size.width, size.height, map.density)
    val at = projector.toScreen(here.point)
    val accuracy = here.accuracyMeters
    if (accuracy != null && accuracy > 0f) {
      // I metri in pixel alla latitudine del punto: il mondo e' lungo 40 075 km all'equatore.
      val metersPerPx = 40_075_016.686 * kotlin.math.cos(Math.toRadians(here.point.latitude)) / projector.worldPx
      val radius = (accuracy / metersPerPx).toFloat()
      if (radius > UserDotRadius.toPx()) drawCircle(color.copy(alpha = 0.14f), radius, at)
    }
    drawCircle(Color.White, UserDotRadius.toPx() + UserDotRing.toPx(), at)
    drawCircle(color, UserDotRadius.toPx(), at)
  }
}

private val UserDotRadius = 7.dp
private val UserDotRing = 2.5.dp

/**
 * La pressione lunga sulla mappa, per la sonda del radar. Si ascolta nel passaggio iniziale e **senza consumare
 * niente**: i gesti della mappa (trascinare, pizzicare, ruotare) arrivano al motore come prima. Un secondo dito, un
 * movimento oltre la soglia del tocco o il dito alzato prima del tempo la annullano.
 */
internal fun Modifier.radarLongPress(onLongPress: (Offset) -> Unit): Modifier = pointerInput(Unit) {
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    val slop = viewConfiguration.touchSlop
    val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
      var broken = false
      while (!broken) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val pressed = event.changes.filter { it.pressed }
        broken = pressed.size != 1 || pressed[0].id != down.id ||
          (pressed[0].position - down.position).getDistance() > slop
      }
      true
    }
    if (cancelled == null) onLongPress(down.position)
  }
}
