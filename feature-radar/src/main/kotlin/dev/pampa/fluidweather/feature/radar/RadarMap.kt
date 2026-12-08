package dev.pampa.fluidweather.feature.radar

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.PointF
import android.os.Build
import android.os.Trace
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.IntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.map.FluidMapLibreEngine
import dev.pampa.fluidweather.core.weather.RadarFrames
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * Quello che la mappa deve mostrare, deciso dalla schermata. Un valore solo, confrontabile: il
 * controller lo riceve a ogni composizione e tocca la mappa solo dove e' cambiato.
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
  /** La lingua dei nomi dei posti (`it`, `en`). */
  val language: String = "en",
  /**
   * Vero durante la riproduzione (fuori da movimento ridotto): attiva la dissolvenza rapida
   * «sosta e fusione» da 110 ms; falso nello scrub manuale o con movimento ridotto (taglio 0 ms).
   */
  val smoothTransition: Boolean = false,
)

/**
 * Contratto minimo fra [RadarScreen] e la superficie cartografica sottostante.
 *
 * Separa la schermata dal `MapView` nativo: permette prove Compose/Robolectric complete senza
 * librerie native `.so` e prepara il punto di innesto pulito per `FluidMap(..., rasterLayers,
 * onStyleLoadFailed)` di `engine-map` in R36 (`FW-02`).
 */
internal interface RadarMapSurfaceController {
  /** Cresce a ogni movimento della camera: i pin lo leggono nel layout senza ricomporre. */
  val cameraTick: IntState

  /** Dove cade un punto sulla mappa, in pixel dal suo angolo in alto a sinistra. Null senza mappa. */
  fun screenPoint(latitude: Double, longitude: Double): PointF?

  /** Porta la camera su un punto, con gli zoom storici del radar (vedi [RadarMapCatalog.zoom]). */
  fun flyTo(latitude: Double, longitude: Double, googleZoom: Double)
}

/**
 * Motore di resa della mappa radar. Di serie usa [MapLibreRadarMapRenderer] (TextureView + limite
 * FPS dello schermo da `engine-map` + notifica del backdrop per la rifrazione vetro); nelle prove
 * JVM/Robolectric viene sostituito tramite [LocalRadarMapRenderer].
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

internal val LocalRadarMapRenderer = staticCompositionLocalOf<RadarMapRenderer> { MapLibreRadarMapRenderer }

/**
 * La mappa del radar dietro le quinte: tiene il riferimento a MapLibre, applica la scena e risponde
 * alla schermata (dove sta un punto sullo schermo, vola qui, mostra le fonti).
 *
 * Vive solo sul thread principale, come la mappa. Tutto cio' che arriva prima che MapLibre consegni
 * la mappa (`getMapAsync` arriva dopo la prima composizione) si ricorda e si applica al [bind]:
 * Fluid-transit l'ha imparato sul telefono, con una mappa che restava vuota e una camera che non
 * partiva.
 */
internal class RadarMapController(private val context: Context) : RadarMapSurfaceController {

  private var map: MapLibreMap? = null
  private var cameraMoveListener: MapLibreMap.OnCameraMoveListener? = null
  private var cameraIdleListener: MapLibreMap.OnCameraIdleListener? = null
  private var mapLongClickListener: MapLibreMap.OnMapLongClickListener? = null
  var onMapLongPress: (Double, Double) -> Unit = { _, _ -> }
  private var desired = RadarMapScene()
  private var pendingCamera: CameraUpdate? = null

  // Cio' che e' gia' sulla mappa, per non rifarlo a ogni fotogramma.
  private var styleDark: Boolean? = null
  private var styleLanguage: String? = null
  private var installedFrames: RadarFrames? = null
  private var installedFrameCount = 0
  private var shownFrame = -1
  private var shownPrecipitation: Boolean? = null
  private var appliedSmoothTransition: Boolean? = null
  private var installedOwm: String? = null
  private var appliedPadding: Pair<Int, Int>? = null

  override val cameraTick = mutableIntStateOf(0)

  fun bind(map: MapLibreMap) {
    if (this.map != null) unbind()
    this.map = map
    val onMove = MapLibreMap.OnCameraMoveListener { cameraTick.intValue++ }
    val onIdle = MapLibreMap.OnCameraIdleListener { cameraTick.intValue++ }
    val onLongClick = MapLibreMap.OnMapLongClickListener { point ->
      onMapLongPress(point.latitude, point.longitude)
      true
    }
    cameraMoveListener = onMove
    cameraIdleListener = onIdle
    mapLongClickListener = onLongClick
    map.addOnCameraMoveListener(onMove)
    map.addOnCameraIdleListener(onIdle)
    map.addOnMapLongClickListener(onLongClick)
    pendingCamera?.let { map.moveCamera(it) }
    pendingCamera = null
    render(desired)
    cameraTick.intValue++
  }

  /** La mappa e' stata distrutta: da qui in poi nessuno la tocca. */
  fun unbind() {
    val previous = map
    cameraMoveListener?.let { previous?.removeOnCameraMoveListener(it) }
    cameraIdleListener?.let { previous?.removeOnCameraIdleListener(it) }
    mapLongClickListener?.let { previous?.removeOnMapLongClickListener(it) }
    cameraMoveListener = null
    cameraIdleListener = null
    mapLongClickListener = null
    map = null
    styleDark = null
    styleLanguage = null
    installedFrames = null
    installedFrameCount = 0
    shownFrame = -1
    shownPrecipitation = null
    appliedSmoothTransition = null
    installedOwm = null
    appliedPadding = null
  }

  fun render(scene: RadarMapScene) {
    desired = scene
    val m = map ?: return
    applyPadding(m, scene)
    if (styleDark != scene.dark || styleLanguage != scene.language) {
      val requestedDark = scene.dark
      val requestedLanguage = scene.language
      styleDark = requestedDark
      styleLanguage = requestedLanguage
      // Uno stile nuovo parte senza i nostri strati: tutto va rimesso.
      installedFrames = null
      installedFrameCount = 0
      installedOwm = null
      shownFrame = -1
      shownPrecipitation = null
      appliedSmoothTransition = null
      m.setStyle(Style.Builder().fromUri(RadarMapCatalog.styleUrl(requestedDark))) { style ->
        // Ignora callback ritardate dopo unbind o cambio tema/lingua successivo.
        if (this.map !== m || styleDark != requestedDark || styleLanguage != requestedLanguage) return@setStyle
        localizeLabels(style, desired.language)
        sync(style, desired)
        cameraTick.intValue++
      }
      return
    }
    val style = m.style ?: return
    if (style.isFullyLoaded) sync(style, scene)
  }

  override fun screenPoint(latitude: Double, longitude: Double): PointF? =
    map?.projection?.toScreenLocation(LatLng(latitude, longitude))

  override fun flyTo(latitude: Double, longitude: Double, googleZoom: Double) {
    val update = CameraUpdateFactory.newLatLngZoom(LatLng(latitude, longitude), RadarMapCatalog.zoom(googleZoom))
    val m = map
    if (m == null) pendingCamera = update else m.animateCamera(update)
  }

  private fun applyPadding(m: MapLibreMap, scene: RadarMapScene) {
    val padding = scene.topPaddingPx to scene.bottomPaddingPx
    if (padding == appliedPadding) return
    appliedPadding = padding
    m.moveCamera(CameraUpdateFactory.paddingTo(0.0, padding.first.toDouble(), 0.0, padding.second.toDouble()))
  }

  private fun sync(style: Style, scene: RadarMapScene) {
    if (!style.isFullyLoaded) return
    syncFrames(style, scene)
    syncOwm(style, scene.owmTemplate)
    syncLocation(style, scene.location)
  }

  /**
   * Un sorgente e uno strato per fotogramma, tutti montati e uno solo visibile: come i
   * `TileOverlay` di prima. Con l'opacita' a zero MapLibre non scarica i tile di uno strato, quindi
   * il primo giro li chiede mentre passa e dal secondo arrivano dalla cache: lo stesso patto di
   * prima con il servizio, nessuna raffica di tredici fotogrammi all'apertura.
   */
  private fun syncFrames(style: Style, scene: RadarMapScene) {
    val frames = scene.frames
    if (frames !== installedFrames) {
      for (index in 0 until installedFrameCount) {
        style.removeLayer(RadarMapCatalog.frameLayerId(index))
        style.removeSource(RadarMapCatalog.frameSourceId(index))
      }
      installedFrameCount = 0
      shownFrame = -1
      shownPrecipitation = null
      appliedSmoothTransition = null
      installedFrames = frames
      if (frames != null) {
        val transition = TransitionOptions(RadarMapCatalog.transitionDurationMillis(scene.smoothTransition), 0)
        frames.all.forEachIndexed { index, frame ->
          val tiles = TileSet("2.2.0", frames.tileTemplate(frame))
          tiles.setMaxZoom(RadarMapCatalog.RAINVIEWER_MAX_ZOOM)
          style.addSource(RasterSource(RadarMapCatalog.frameSourceId(index), tiles, RadarMapCatalog.TILE_SIZE))
          val layer = RasterLayer(RadarMapCatalog.frameLayerId(index), RadarMapCatalog.frameSourceId(index)).withProperties(
            PropertyFactory.rasterOpacity(0f),
            PropertyFactory.rasterFadeDuration(0f),
          )
          // «Sosta e fusione»: 110 ms rapidi in riproduzione, 0 ms nello scrub manuale o con moto ridotto.
          layer.setRasterOpacityTransition(transition)
          addBelowLabels(style, layer)
        }
        installedFrameCount = frames.all.size
        appliedSmoothTransition = scene.smoothTransition
      }
    }
    if (appliedSmoothTransition != scene.smoothTransition && installedFrameCount > 0) {
      val transition = TransitionOptions(RadarMapCatalog.transitionDurationMillis(scene.smoothTransition), 0)
      for (index in 0 until installedFrameCount) {
        (style.getLayer(RadarMapCatalog.frameLayerId(index)) as? RasterLayer)
          ?.setRasterOpacityTransition(transition)
      }
      appliedSmoothTransition = scene.smoothTransition
    }
    if (shownFrame == scene.frameIndex && shownPrecipitation == scene.precipitation) return
    for (index in 0 until installedFrameCount) {
      val wanted = RadarMapCatalog.frameOpacity(index, scene.frameIndex, scene.precipitation)
      val before = RadarMapCatalog.frameOpacity(index, shownFrame, shownPrecipitation == true)
      if (wanted == before && shownFrame >= 0) continue
      (style.getLayer(RadarMapCatalog.frameLayerId(index)) as? RasterLayer)
        ?.setProperties(PropertyFactory.rasterOpacity(wanted))
    }
    shownFrame = scene.frameIndex
    shownPrecipitation = scene.precipitation
  }

  private fun syncOwm(style: Style, template: String?) {
    if (template == installedOwm) return
    style.removeLayer(RadarMapCatalog.OWM_LAYER)
    style.removeSource(RadarMapCatalog.OWM_SOURCE)
    installedOwm = template
    if (template == null) return
    val tiles = TileSet("2.2.0", template)
    tiles.setMaxZoom(RadarMapCatalog.OWM_MAX_ZOOM)
    style.addSource(RasterSource(RadarMapCatalog.OWM_SOURCE, tiles, RadarMapCatalog.TILE_SIZE))
    addBelowLabels(
      style,
      RasterLayer(RadarMapCatalog.OWM_LAYER, RadarMapCatalog.OWM_SOURCE)
        .withProperties(PropertyFactory.rasterOpacity(RadarMapCatalog.OWM_OPACITY)),
    )
  }

  /**
   * Il radar sotto i nomi dei posti: sopra un temporale "Firenze" si legge ancora. Con Google i
   * tile coprivano anche le scritte.
   */
  private fun addBelowLabels(style: Style, layer: Layer) {
    val firstLabel = style.layers.firstOrNull { it is SymbolLayer }?.id
    if (firstLabel != null) style.addLayerBelow(layer, firstLabel) else style.addLayer(layer)
  }

  /**
   * Il puntino blu del telefono, quello che con Google era `isMyLocationEnabled`. Il motore della
   * posizione e' quello di serie di MapLibre (il LocationManager di Android, niente Play
   * Services). Con il permesso tolto, o un motore che rifiuta, resta una mappa senza puntino: mai
   * un'app che si chiude.
   */
  @SuppressLint("MissingPermission")
  private fun syncLocation(style: Style, enabled: Boolean) {
    val m = map ?: return
    val component = m.locationComponent
    runCatching {
      if (enabled) {
        if (!component.isLocationComponentActivated) {
          component.activateLocationComponent(
            LocationComponentActivationOptions.builder(context, style)
              .useDefaultLocationEngine(true)
              .build(),
          )
        }
        component.isLocationComponentEnabled = true
        component.cameraMode = CameraMode.NONE
        component.renderMode = RenderMode.NORMAL
      } else if (component.isLocationComponentActivated) {
        component.isLocationComponentEnabled = false
      }
    }
  }

  /**
   * I nomi della mappa nella lingua dell'app: gli stili scrivono `name_en`, e in italiano si
   * vuole Firenze, non Florence. Se lo schema dello stile cambiasse, il fallimento e' silenzioso
   * e innocuo: restano i nomi inglesi.
   */
  private fun localizeLabels(style: Style, language: String) {
    val lang = RadarMapCatalog.labelLanguage(language) ?: return
    val localized = Expression.coalesce(
      Expression.get("name:$lang"),
      Expression.get("name:latin"),
      Expression.get("name"),
    )
    for (layer in style.layers) {
      if (layer !is SymbolLayer) continue
      runCatching {
        val current = layer.textField.expression ?: return@runCatching
        if ("name_en" !in current.toString()) return@runCatching
        layer.setProperties(PropertyFactory.textField(localized))
      }
    }
  }
}

/**
 * Motore MapLibre 4.0 per il radar:
 * - `TextureView` disegnata dentro Compose cosi' i controlli e i popover di vetro rifrangono la
 *   mappa viva (come `FluidMapLibreEngine` di `engine-map`);
 * - limite FPS ancorato al refresh massimo dello schermo ([FluidMapLibreEngine.screenMaximumFps])
 *   per evitare 220+ fps sprecati sul Tab S9 a 120 Hz;
 * - notifica [onFrameRendered] a ogni fotogramma disegnato per aggiornare il `GlassBackdropState`;
 * - ciclo di vita `created/started/resumed` bilanciato e pulizia dei listener in `onDispose`.
 */
internal object MapLibreRadarMapRenderer : RadarMapRenderer {

  @Composable
  override fun rememberController(): RadarMapSurfaceController {
    val context = LocalContext.current
    return remember(context) { RadarMapController(context) }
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
    val mapController = controller as? RadarMapController
      ?: error("MapLibreRadarMapRenderer requires a controller created by rememberController()")
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnFrameRendered by rememberUpdatedState(onFrameRendered)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    val view = remember(context, lifecycleOwner) {
      FluidMapLibreEngine.ensureStarted(context.applicationContext)
      val options = MapLibreMapOptions.createFromAttributes(context)
        .textureMode(true)
        .foregroundLoadColor(loadColor.toArgb())
        // Logo e "i" nativi spenti: l'attribuzione 4.0 e' la capsula vetro della schermata.
        .logoEnabled(false)
        .attributionEnabled(false)
        .compassEnabled(false)
        .rotateGesturesEnabled(false)
        .tiltGesturesEnabled(false)
        .minZoomPreference(RadarMapCatalog.MIN_ZOOM)
        .maxZoomPreference(RadarMapCatalog.MAX_ZOOM)
        // Sull'Italia, finche' la localita' non e' nota.
        .camera(
          CameraPosition.Builder()
            .target(LatLng(42.5, 12.5))
            .zoom(RadarMapCatalog.zoom(5.0))
            .build(),
        )
      MapView(context, options).apply {
        val maxFps = FluidMapLibreEngine.screenMaximumFps(context)
        if (maxFps > 0) setMaximumFps(maxFps)
      }
    }

    DisposableEffect(lifecycleOwner, view, mapController) {
      var created = false
      var started = false
      var resumed = false
      var disposed = false

      val failListener = MapView.OnDidFailLoadingMapListener { currentOnFailed() }
      val frameListener = MapView.OnDidFinishRenderingFrameListener { _, _, renderSeconds ->
        if (Build.VERSION.SDK_INT >= 29) {
          Trace.setCounter("FluidRadar.drawUs", (renderSeconds * 1_000_000).toLong())
        }
        currentOnFrameRendered()
      }
      view.addOnDidFailLoadingMapListener(failListener)
      view.addOnDidFinishRenderingFrameListener(frameListener)

      val observer = LifecycleEventObserver { _, event ->
        when (event) {
          Lifecycle.Event.ON_CREATE -> if (!created) {
            view.onCreate(null)
            created = true
          }
          Lifecycle.Event.ON_START -> if (created && !started) {
            view.onStart()
            started = true
          }
          Lifecycle.Event.ON_RESUME -> if (started && !resumed) {
            view.onResume()
            resumed = true
          }
          Lifecycle.Event.ON_PAUSE -> if (resumed) {
            view.onPause()
            resumed = false
          }
          Lifecycle.Event.ON_STOP -> if (started) {
            view.onStop()
            started = false
          }
          Lifecycle.Event.ON_DESTROY -> if (created) {
            view.onDestroy()
            created = false
          }
          else -> Unit
        }
      }
      val memory = object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onLowMemory() {
          view.onLowMemory()
        }

        override fun onTrimMemory(level: Int) {
          if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) view.onLowMemory()
        }
      }
      val appContext = context.applicationContext
      appContext.registerComponentCallbacks(memory)
      lifecycleOwner.lifecycle.addObserver(observer)
      // Se il ciclo di vita era gia' oltre CREATED, l'observer ha gia' chiamato onCreate(null);
      // in caso contrario lo garantiamo prima di `getMapAsync`.
      if (!created) {
        view.onCreate(null)
        created = true
      }
      view.getMapAsync { map ->
        if (!disposed) mapController.bind(map)
      }

      onDispose {
        disposed = true
        view.removeOnDidFailLoadingMapListener(failListener)
        view.removeOnDidFinishRenderingFrameListener(frameListener)
        lifecycleOwner.lifecycle.removeObserver(observer)
        appContext.unregisterComponentCallbacks(memory)
        mapController.unbind()
        if (resumed) {
          view.onPause()
          resumed = false
        }
        if (started) {
          view.onStop()
          started = false
        }
        if (created) {
          view.onDestroy()
          created = false
        }
      }
    }

    SideEffect {
      mapController.onMapLongPress = { lat, lon -> currentOnLongPress(lat, lon) }
      mapController.render(scene)
    }

    AndroidView(
      factory = { view },
      modifier = modifier,
    )
  }
}
