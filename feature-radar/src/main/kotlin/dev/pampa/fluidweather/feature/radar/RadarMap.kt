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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.map.FluidMapState
import dev.antigravity.fluidengine.map.FluidSystemLocationEffect
import dev.antigravity.fluidengine.map.rememberFluidMapEngine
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
  /** Lo spazio in alto (tasti) e in basso (barra del tempo), in dp. */
  val topObscured: Dp = 0.dp,
  val bottomObscured: Dp = 0.dp,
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
 * FW-15/17 · La Surface misura la mappa, aggiorna la proiezione e applica il movimento ridotto.
 * La prima camera e' un salto, anche se MapLibre si collega prima della misura. Prima di quel salto
 * non si chiedono tessere del radar sull'Italia quando la localita' scelta e' gia' nota.
 */
internal class EngineRadarMapController(
  private val scope: CoroutineScope,
  /** Dove si apre: l'Italia, o la vista di prima di una rotazione. */
  start: FluidMapCamera = FluidMapCamera(RadarCamera.Italy, RadarMapCatalog.zoom(RadarCamera.INITIAL_GOOGLE_ZOOM)),
) : RadarMapSurfaceController {

  val mapState = FluidMapState(start).apply {
    minZoom = RadarMapCatalog.MIN_ZOOM
    maxZoom = RadarMapCatalog.MAX_ZOOM
    rotateGesturesEnabled = false
  }

  private var opening by mutableStateOf<FluidMapCamera?>(mapState.camera)
  val ready: Boolean get() = opening == null
  private var flight: Job? = null

  /** L'ultima richiesta ricevuta prima della misura vince, poi la camera resta al dito. */
  fun onMeasured() {
    val target = opening ?: return
    mapState.moveTo(RadarCamera.centered(mapState, target))
    opening = null
  }

  override val cameraTick: IntState = object : IntState {
    // Leggere la camera qui registra la lettura nel layout dei pin: si rimettono a ogni movimento, senza ricomporre.
    override val intValue: Int get() = mapState.camera.hashCode()
  }

  override fun screenPoint(latitude: Double, longitude: Double): PointF? {
    if (!ready) return null
    val at = mapState.projector()?.toScreen(FluidGeoPoint(latitude.coerceIn(-90.0, 90.0), longitude)) ?: return null
    return PointF(at.x, at.y)
  }

  /** La vista da ritrovare dopo una rotazione: il centro della parte libera, che cambia posto con la forma dello schermo. */
  fun view(): FluidMapCamera =
    opening ?: freeCenterGeo()?.let { FluidMapCamera(it, mapState.camera.zoom) } ?: mapState.camera

  /** La sonda di TalkBack punta al centro della fascia libera, anche dopo un gesto. */
  fun freeCenterGeo(): FluidGeoPoint? {
    val projector = mapState.projector() ?: return null
    val y = projector.heightPx / 2f + RadarCamera.centerShiftPx(mapState)
    return projector.toGeo(Offset(projector.widthPx / 2f, y))
  }

  override val viewport: RadarViewport?
    get() {
      if (!ready) return null
      val size = mapState.sizePx
      if (size.width <= 0 || size.height <= 0) return null
      val camera = mapState.camera
      val density = mapState.density.toDouble()
      return RadarViewport(
        latitude = camera.center.latitude,
        longitude = camera.center.longitude,
        zoom = camera.zoom,
        widthDp = size.width / density,
        heightDp = size.height / density,
      )
    }

  override fun flyTo(latitude: Double, longitude: Double, googleZoom: Double) {
    val target = FluidGeoPoint(latitude.coerceIn(-90.0, 90.0), longitude)
    val zoom = RadarMapCatalog.zoom(googleZoom)
    flight?.cancel()
    when {
      !ready -> opening = FluidMapCamera(target, zoom)
      !mapState.isAttached -> mapState.moveTo(RadarCamera.centered(mapState, FluidMapCamera(target, zoom)))
      // Su un punto solo show usa lo zoom chiesto e centra fra le due fasce, anche col movimento ridotto.
      else -> flight = scope.launch { mapState.show(listOf(target), maxZoom = zoom) }
    }
  }
}

/**
 * Il radar usa la Surface direttamente. FluidMap aggiungerebbe una seconda attribuzione
 * ai crediti gia' mostrati insieme a RainViewer e ai controlli del radar.
 * - la superficie del motore ([dev.antigravity.fluidengine.map.FluidMapEngine.Surface]) con gli strati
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
    val saver = remember(scope) {
      listSaver<EngineRadarMapController, Double>(
        save = { map -> map.view().let { listOf(it.center.latitude, it.center.longitude, it.zoom) } },
        restore = { (latitude, longitude, zoom) ->
          EngineRadarMapController(scope, FluidMapCamera(FluidGeoPoint(latitude, longitude), zoom))
        },
      )
    }
    return rememberSaveable(saver = saver) { EngineRadarMapController(scope) }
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
    val state = map.mapState
    val currentOnFrameRendered by rememberUpdatedState(onFrameRendered)
    val currentOnLoadFailed by rememberUpdatedState(onLoadFailed)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val measured = state.sizePx.width > 0 && state.sizePx.height > 0
    SideEffect {
      state.topObscured = scene.topObscured
      state.bottomObscured = scene.bottomObscured
      if (measured) map.onMeasured()
    }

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
      engine.Surface(
        state,
        RadarMapCatalog.STYLE,
        scene.dark,
        Modifier.fillMaxSize(),
        rasterLayers = if (map.ready) layers else emptyList(),
        onLoadFailed = loadFailed,
        onMapLongClick = if (probe) longClick else null,
      )
      RadarMapLabelsEffect(state)
      FluidSystemLocationEffect(state, enabled = scene.location)
      RadarUserDot(state)
    }

    // Anche una tessera in arrivo a camera ferma cambia il fondale del vetro.
    LaunchedEffect(state) {
      snapshotFlow { state.renderCount }.collect { if (it > 0) currentOnFrameRendered() }
    }
  }
}

/**
 * Solo la posizione viva, decorativa per TalkBack (il pin «Qui» la annuncia gia').
 * FluidMapUserDot di R38 aggiungerebbe anche l'ultima posizione nota e la direzione di marcia
 * e ha misure diverse da quelle del radar.
 */
@Composable
private fun RadarUserDot(state: FluidMapState) {
  val color = MaterialTheme.colorScheme.primary
  Canvas(Modifier.fillMaxSize()) {
    val here = state.userLocation ?: return@Canvas
    val projector = state.projector() ?: return@Canvas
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
