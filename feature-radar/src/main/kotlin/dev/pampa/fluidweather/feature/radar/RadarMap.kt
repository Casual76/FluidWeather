package dev.pampa.fluidweather.feature.radar

import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.map.FluidMapProjector
import dev.antigravity.fluidengine.map.FluidMapState
import dev.antigravity.fluidengine.map.FluidSystemLocationEffect
import dev.antigravity.fluidengine.map.rememberFluidMapEngine
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
  /**
   * Fase 8 · 429 · In riproduzione, gli altri fotogrammi montati che sceglie [RadarFramePacer]: quello appena lasciato
   * (resta solo con la dissolvenza), il prossimo pronto, quello in preparazione. Null: nessuno.
   */
  val previousFrameIndex: Int? = null,
  val aheadFrameIndex: Int? = null,
  val preparingFrameIndex: Int? = null,
  /**
   * Fase 8 · 429 · revisione · Il fotogramma scelto dalla persona che si sta caricando, nascosto (nello scrub la mappa
   * mostra intanto l'ultimo pronto, [frameIndex]); con la camera in moto ([cameraMoving]) resta solo [frameIndex]; i nomi
   * nuovi dei fotogrammi ripreparati dopo una tessera persa ([layerGenerations], per istante del fotogramma).
   */
  val pendingFrameIndex: Int? = null,
  val cameraMoving: Boolean = false,
  val layerGenerations: Map<Long, Int> = emptyMap(),
) {
  /** [owmTemplate] porta la chiave OWM: la scena non la stampa mai (log, eccezioni, strumenti di debug). */
  override fun toString(): String =
    "RadarMapScene(frameIndex=$frameIndex, precipitation=$precipitation, owm=${owmTemplate != null}, " +
      "smoothTransition=$smoothTransition, playing=$playing, previous=$previousFrameIndex, ahead=$aheadFrameIndex, " +
      "preparing=$preparingFrameIndex, pending=$pendingFrameIndex, cameraMoving=$cameraMoving)"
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

  /** Dove cade un punto sulla mappa, in pixel dal suo angolo in alto a sinistra. Null senza mappa. */
  fun screenPoint(latitude: Double, longitude: Double): PointF?

  /** Porta la camera su un punto, con gli zoom storici del radar (vedi [RadarMapCatalog.zoom]), col nord in alto. */
  fun flyTo(latitude: Double, longitude: Double, googleZoom: Double)

  /**
   * Fase 8 · 429 · Cosa guarda la mappa adesso (centro, zoom di MapLibre, misure in dp), per contare le tessere che chiede
   * ([RadarTileCover]). Null finche' la mappa vera non ha le misure: il radar resta sul fotogramma in vista. Di serie
   * [RadarViewport.NoTiles]: una superficie che non chiede tessere (quella finta delle prove).
   */
  val viewport: RadarViewport? get() = RadarViewport.NoTiles
}

/**
 * Motore di resa della mappa radar. Di serie usa [EngineRadarMapRenderer] (`engine-map`: MapLibre in `TextureView` col
 * limite dei fotogrammi dello schermo, gli strati raster FW-02, il motivo tipato dei fallimenti e la pressione lunga
 * FW-15); nelle prove JVM/Robolectric viene sostituito tramite [LocalRadarMapRenderer], o si prova lui stesso col
 * disegno di `engine-map` (`LocalFluidMapEngine provides FluidSketchMapEngine()`).
 */
internal interface RadarMapRenderer {
  @Composable
  fun rememberController(): RadarMapSurfaceController

  /**
   * La mappa. [onLoadFailed] riceve il motivo tipato di `engine-map` (R37 · FW-15: lo stile, una tessera della mappa o
   * di uno strato del radar) e decide la schermata; [onLongPress] e' la sonda, col punto sotto il dito o, con TalkBack,
   * al centro della parte libera.
   */
  @Composable
  fun Surface(
    controller: RadarMapSurfaceController,
    scene: RadarMapScene,
    loadColor: Color,
    onFrameRendered: () -> Unit,
    onLoadFailed: (FluidMapLoadFailure) -> Unit,
    modifier: Modifier,
    onLongPress: (Double, Double) -> Unit = { _, _ -> },
  )
}

internal val LocalRadarMapRenderer = staticCompositionLocalOf<RadarMapRenderer> { EngineRadarMapRenderer }

/**
 * Ondata 2c-1 · La mappa del radar dietro le quinte, sopra lo stato di `engine-map` ([FluidMapState]): dove sta un punto
 * sullo schermo, vola qui, il centro della parte libera.
 *
 * **La camera dell'apertura** (R37 · FW-15). La superficie nasce appena ha le misure, sull'Italia o sul punto chiesto
 * prima delle misure ([initialTarget]). Il motore collega la mappa vera qualche fotogramma dopo, e da R37
 * [FluidMapState.attach] le porta l'ultima camera chiesta nel frattempo: non servono piu' l'attesa della camera prima di
 * far nascere la superficie (era di 800 ms) ne' la riaffermazione a fine volo (era di 3 s), le mitigazioni di 2c-1.
 * Finche' la mappa vera non e' collegata ([FluidMapState.isAttached] falso) un [flyTo] e' un salto: non c'e' niente da
 * vedere volare, e la mappa nasce gia' sul posto. Collegata, si vola; col movimento ridotto si salta ([reducedMotion]).
 *
 * **Il nord resta in alto.** La rotazione con due dita e' spenta ([FluidMapState.rotateGesturesEnabled], R37), com'era a
 * R35: ogni camera del radar ha la direzione 0 e la mappa non riparte da una camera salvata, quindi il tasto «nord in
 * alto» non serve piu'.
 *
 * Le misure le prende la superficie ([sizePx]): la proiezione ([FluidMapProjector]) e' quella della camera di adesso,
 * con la stessa matematica di MapLibre. Vive sul thread principale, come la mappa.
 */
internal class EngineRadarMapController(private val scope: CoroutineScope) : RadarMapSurfaceController {

  /** Lo stato della mappa: null finche' la superficie non ha le misure. */
  var mapState: FluidMapState? by mutableStateOf(null)
    private set

  /** Il punto e lo zoom (di MapLibre) chiesti prima che la superficie avesse le misure: la sua prima camera. */
  var initialTarget: Pair<FluidGeoPoint, Double>? by mutableStateOf(null)
    private set

  /** La misura della superficie, in pixel. */
  var sizePx: IntSize by mutableStateOf(IntSize.Zero)

  /** La densita' dello schermo, per la proiezione. */
  var density: Float = 1f

  /** Le fasce coperte dai comandi in alto e dalla barra del tempo in basso, in pixel. */
  var topPaddingPx: Int = 0
  var bottomPaddingPx: Int = 0

  /**
   * Il movimento ridotto del sistema o dell'app: i voli diventano salti. Con la Surface da sola lo stato della mappa non
   * lo sa (`FluidMapState.reducedMotion` e' interno e lo scrive solo `FluidMap`), quindi lo decide il radar.
   */
  var reducedMotion: Boolean = false

  override val cameraTick: IntState = object : IntState {
    // Leggere la camera qui registra la lettura nel layout dei pin: si rimettono a ogni movimento, senza ricomporre.
    override val intValue: Int get() = mapState?.camera?.hashCode() ?: 0
  }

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

  /**
   * Il punto della Terra al centro della parte libera, fra i tasti in alto e la barra del tempo in basso: dove [flyTo]
   * mette il posto scelto. Lo usa la sonda di TalkBack. Null senza mappa.
   */
  fun freeCenterGeo(): FluidGeoPoint? {
    val size = sizePx
    if (size.width <= 0 || size.height <= 0) return null
    val y = topPaddingPx + (size.height - topPaddingPx - bottomPaddingPx) / 2f
    return geoAt(Offset(size.width / 2f, y))
  }

  /** Fase 8 · 429 · La camera di adesso e le misure in dp; null senza stato della mappa o senza misure. */
  override val viewport: RadarViewport?
    get() {
      val state = mapState ?: return null
      val size = sizePx
      if (size.width <= 0 || size.height <= 0 || density <= 0f) return null
      val camera = state.camera
      return RadarViewport(
        latitude = camera.center.latitude,
        longitude = camera.center.longitude,
        zoom = camera.zoom,
        widthDp = size.width / density.toDouble(),
        heightDp = size.height / density.toDouble(),
      )
    }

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
    flight = null
    if (!state.isAttached || reducedMotion) {
      // R37 · FW-15: la mappa vera non c'e' ancora; il salto resta nello stato e il motore lo porta alla mappa quando la
      // collega (FluidMapState.attach), prima di dire allo stato la camera della mappa appena nata. Col movimento ridotto
      // si salta sempre.
      state.moveTo(camera)
      return
    }
    flight = scope.launch { state.animateTo(camera) }
  }

  /** Il volo in corso: un volo nuovo lo sostituisce. */
  private var flight: Job? = null

  /** La camera con cui nasce la superficie: il punto chiesto, o l'Italia. */
  fun initialCamera(): FluidMapCamera {
    val (target, zoom) = initialTarget ?: (RadarCamera.Italy to RadarMapCatalog.zoom(RadarCamera.INITIAL_GOOGLE_ZOOM))
    return centeredCamera(target, zoom)
  }

  /** Fa nascere lo stato della mappa (una volta), col nord bloccato in alto: da qui i [flyTo] vanno alla mappa. */
  fun mount(): FluidMapState = mapState ?: FluidMapState(initialCamera()).also {
    it.minZoom = RadarMapCatalog.MIN_ZOOM
    it.maxZoom = RadarMapCatalog.MAX_ZOOM
    // R37 · FW-15: niente rotazione con due dita, com'era a R35 (il motore la spegne in MapLibre e nel disegno).
    it.rotateGesturesEnabled = false
    mapState = it
  }

  private fun centeredCamera(target: FluidGeoPoint, zoom: Double): FluidMapCamera =
    RadarCamera.centered(target, zoom, sizePx.width, sizePx.height, density, topPaddingPx, bottomPaddingPx)
}

/**
 * Ondata 2c-1 · FW-02 · R37 · FW-15 · Il radar sulla mappa di `engine-map`:
 * - la superficie del motore ([dev.antigravity.fluidengine.map.FluidMapEngine.Surface], quella di R37) con gli strati
 *   raster di [RadarRasterLayers] (fotogrammi RainViewer o DPC, oppure OpenWeatherMap) sotto le scritte, e il motivo
 *   tipato dei fallimenti ([FluidMapLoadFailure]) che la schermata legge: lo stile porta al ripiego onesto, le tessere no;
 * - il limite dei fotogrammi allo schermo e la `TextureView` che il vetro rifrange sono quelli del motore
 *   (`FluidMapLibreEngine`);
 * - la pressione lunga per la sonda del radar e' quella del motore (`onMapLongClick`: con MapLibre il suo gesto, che non
 *   fa anche un tocco), offerta solo con le precipitazioni; per TalkBack la mappa ha un nome e la sonda e' la sua azione
 *   «pressione lunga», al centro della parte libera (dove sta il posto scelto);
 * - il puntino della posizione ([FluidSystemLocationEffect]) e l'avviso al vetro sopra quando la mappa si muove o cambia
 *   fotogramma.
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
    onLoadFailed: (FluidMapLoadFailure) -> Unit,
    modifier: Modifier,
    onLongPress: (Double, Double) -> Unit,
  ) {
    val map = controller as? EngineRadarMapController
      ?: error("EngineRadarMapRenderer requires a controller created by rememberController()")
    val engine = rememberFluidMapEngine()
    val density = LocalDensity.current.density
    val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
    val currentOnFrameRendered by rememberUpdatedState(onFrameRendered)
    val currentOnLoadFailed by rememberUpdatedState(onLoadFailed)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    SideEffect {
      map.density = density
      map.reducedMotion = reducedMotion
      map.topPaddingPx = scene.topPaddingPx
      map.bottomPaddingPx = scene.bottomPaddingPx
    }

    // R37 · FW-15: la superficie nasce appena ha le misure. Una camera chiesta prima che il motore colleghi la mappa vera
    // non si perde piu' (FluidMapState.attach): niente attesa della camera dell'apertura.
    val state = map.mapState
    val measured = map.sizePx.width > 0 && map.sizePx.height > 0
    LaunchedEffect(measured) { if (measured) map.mount() }

    // `playing` conta da solo: col movimento ridotto `smoothTransition` resta falso anche in riproduzione, e senza di
    // lui la pausa lascerebbe montati i fotogrammi avanti. Fase 8 · 429: la finestra la decide il ritmo dei fotogrammi.
    val layers = remember(
      scene.frames, scene.frameIndex, scene.precipitation, scene.owmTemplate, scene.smoothTransition, scene.playing,
      scene.previousFrameIndex, scene.aheadFrameIndex, scene.preparingFrameIndex, scene.pendingFrameIndex,
      scene.cameraMoving, scene.layerGenerations,
    ) {
      RadarRasterLayers.of(scene)
    }
    val loadFailed = remember { { failure: FluidMapLoadFailure -> currentOnLoadFailed(failure) } }
    // La sonda c'e' solo con le precipitazioni: con un livello di OpenWeatherMap la pressione lunga resta della mappa.
    val probe = scene.precipitation
    val longClick = remember { { point: FluidGeoPoint -> currentOnLongPress(point.latitude, point.longitude) } }
    val mapLabel = stringResource(R.string.radar_map_a11y)
    val probeLabel = stringResource(R.string.radar_probe_action)

    Box(
      modifier
        .background(loadColor)
        .onSizeChanged { map.sizePx = it }
        .semantics {
          contentDescription = mapLabel
          // TalkBack: «tocca due volte e tieni premuto» apre la sonda al centro della parte libera, dove la camera mette
          // il posto scelto; non serve trovare un punto della mappa col dito.
          if (probe) {
            onLongClick(label = probeLabel) {
              val at = map.freeCenterGeo() ?: return@onLongClick false
              currentOnLongPress(at.latitude, at.longitude)
              true
            }
          }
        }
        .testTag(RadarTags.Map),
    ) {
      if (state != null) {
        engine.Surface(
          state,
          RadarMapCatalog.STYLE,
          scene.dark,
          Modifier.fillMaxSize(),
          layers,
          loadFailed,
          if (probe) longClick else null,
        )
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
