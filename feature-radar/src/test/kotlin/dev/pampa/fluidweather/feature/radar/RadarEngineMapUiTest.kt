package dev.pampa.fluidweather.feature.radar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.map.FluidSketchMapEngine
import dev.antigravity.fluidengine.map.LocalFluidMapEngine
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.weather.PointNow
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.strings.R
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-1 · FW-02 · Il radar sulla superficie vera di `engine-map`, col disegno del motore al posto di MapLibre (che
 * non si disegna in Robolectric): gli strati raster arrivano alla mappa sotto le scritte, la dissolvenza «sosta e fusione»
 * si spegne in pausa senza rifare le sorgenti, lo stile che non arriva porta al ripiego con «Riprova», la pressione lunga
 * apre la sonda e la camera dell'apertura centra il posto scelto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadarEngineMapUiTest {

  @get:Rule
  val compose = createComposeRule()

  private val base = 1_788_330_000_000L

  private fun frames(count: Int = 13): RadarFrames = RadarFrames(
    host = "https://tilecache.rainviewer.com",
    generatedMillis = base + (count - 1) * 600_000L,
    past = (0 until count).map { RadarFrame(base + it * 600_000L, "/v2/radar/$it") },
    nowcast = emptyList(),
  )

  private fun dataSource(
    places: List<Place> = emptyList(),
    selectedId: Long = Place.GPS_ID,
    probes: MutableList<Pair<Double, Double>> = mutableListOf(),
  ) = RadarDataSource(
    places = MutableStateFlow(places),
    selectedId = MutableStateFlow(selectedId),
    owmKey = MutableStateFlow(null),
    hasLocationPermission = { false },
    locationSnapshot = { null },
    loadFrames = { frames() },
    loadPointWeather = { points -> points.map { PointNow(it.first, it.second, temperatureC = 12.0, kind = null) } },
    probePoint = { lat, lon ->
      probes += lat to lon
      RadarSample.Unavailable("")
    },
  )

  private fun settle(ms: Long = 300L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  /** Il renderer vero, con il controller in vista per le prove sulla camera. */
  private class CapturingRenderer : RadarMapRenderer {
    var controller: EngineRadarMapController? = null

    @Composable
    override fun rememberController(): RadarMapSurfaceController =
      EngineRadarMapRenderer.rememberController().also { controller = it as EngineRadarMapController }

    @Composable
    override fun Surface(
      controller: RadarMapSurfaceController,
      scene: RadarMapScene,
      loadColor: Color,
      onFrameRendered: () -> Unit,
      onFailed: () -> Unit,
      modifier: Modifier,
      onLongPress: (Double, Double) -> Unit,
    ) = EngineRadarMapRenderer.Surface(controller, scene, loadColor, onFrameRendered, onFailed, modifier, onLongPress)
  }

  private fun mount(
    engine: FluidSketchMapEngine,
    source: RadarDataSource,
    renderer: RadarMapRenderer = EngineRadarMapRenderer,
    reducedMotion: Boolean = false,
  ) {
    val settings = EngineSettings(themeMode = ThemeMode.DARK)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      CompositionLocalProvider(
        LocalWeatherEngineSettings provides settings,
        LocalFluidMapEngine provides engine,
        LocalRadarMapRenderer provides renderer,
      ) {
        FluidTheme(settings = settings, systemBars = false) {
          CompositionLocalProvider(
            LocalFluidMotionPolicy provides if (reducedMotion) FluidMotionPolicy(0f) else LocalFluidMotionPolicy.current,
          ) {
            Box(Modifier.size(400.dp, 800.dp)) {
              RadarScreenContent(dataSource = source, onBack = {})
            }
          }
        }
      }
    }
    // L'attesa della camera dell'apertura, poi la superficie.
    settle(RadarMapCatalog.INITIAL_CAMERA_WAIT_MILLIS + 200L)
  }

  @Test
  fun gliStratiDelRadarArrivanoAEngineMapSottoLeScritteEInPausaRestaSoloIlFotogrammaInVista() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())

    val all = frames().all
    val now = all.size - 1
    val mounted = engine.rasters.layers
    assertEquals(
      RadarRasterLayers.mountedFrameIndices(now, all.size, playing = true).map { RadarRasterLayers.frameLayerId(all[it]) },
      mounted.map { it.id },
    )
    assertEquals(listOf(RadarRasterLayers.frameLayerId(all[now])), mounted.filter { it.opacity > 0f }.map { it.id })
    assertTrue(mounted.all { it.fadeDurationMillis == RadarMapCatalog.BLEND_MILLIS })
    // Sotto le scritte della mappa: fra la base dello stile e le sue etichette.
    val stack = engine.rasters.stack
    assertEquals(FluidSketchMapEngine.BaseLayer, stack.first())
    assertEquals(FluidSketchMapEngine.LabelsLayer, stack.last())
    val recreatedBefore = engine.rasters.recreated

    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    // In pausa resta il solo fotogramma in vista, senza dissolvenza: gli altri smettono di scaricare tessere.
    assertEquals(listOf(RadarRasterLayers.frameLayerId(all[now])), engine.rasters.layers.map { it.id })
    assertTrue(engine.rasters.layers.all { it.fadeDurationMillis == 0L })
    assertTrue(engine.rasters.updatedInPlace > 0)
    assertTrue(engine.rasters.removed >= 3)
    assertEquals("la pausa non rifa' le sorgenti", recreatedBefore, engine.rasters.recreated)
  }

  @Test
  fun conIlMovimentoRidottoLaPausaLasciaSoloIlFotogrammaInVista() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource(), reducedMotion = true)
    val all = frames().all
    val now = all.size - 1
    // In riproduzione col movimento ridotto: taglio netto (niente dissolvenza), ma i fotogrammi avanti sono montati.
    assertTrue(engine.rasters.layers.all { it.fadeDurationMillis == 0L })
    assertTrue(engine.rasters.layers.size > 1)

    // La pausa non cambia la dissolvenza (gia' spenta): deve bastare `playing` a smontare gli altri fotogrammi.
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    assertEquals(listOf(RadarRasterLayers.frameLayerId(all[now])), engine.rasters.layers.map { it.id })
  }

  @Test
  fun loStileCheNonArrivaMostraIlRipiegoERiprovaRimontaLaMappa() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()

    compose.runOnIdle {
      assertTrue(engine.failStyleLoad("HTTP 503"))
      // Il disegno chiama la mappa fuori da Compose, come MapLibre dal suo ascoltatore: sul telefono le scritture di stato
      // fatte li' le notifica il GlobalSnapshotManager; con l'orologio fermo delle prove si notificano a mano.
      Snapshot.sendApplyNotifications()
    }
    settle()
    compose.onNodeWithTag(RadarTags.Unavailable).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertDoesNotExist()

    val retry = RuntimeEnvironment.getApplication().getString(R.string.radar_map_retry)
    compose.onNodeWithText(retry).assertIsDisplayed().performClick()
    settle(RadarMapCatalog.INITIAL_CAMERA_WAIT_MILLIS + 200L)
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed()
    assertTrue(engine.rasters.layers.isNotEmpty())
  }

  @Test
  fun laPressioneLungaSullaMappaApreLaSondaNelPuntoToccato() {
    val engine = FluidSketchMapEngine()
    val probes = mutableListOf<Pair<Double, Double>>()
    mount(engine, dataSource(probes = probes))

    val map = compose.onNodeWithTag(RadarTags.Map)
    map.performTouchInput { down(center) }
    settle(1_000L)
    map.performTouchInput { up() }
    settle()

    compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
    assertEquals(1, probes.size)
    // L'Italia dell'apertura: il punto toccato al centro della mappa sta li' attorno.
    val (lat, lon) = probes.single()
    assertTrue("lat=$lat", lat in 30.0..55.0)
    assertTrue("lon=$lon", lon in 0.0..25.0)
  }

  @Test
  fun unToccoBreveOUnTrascinamentoNonApronoLaSonda() {
    val engine = FluidSketchMapEngine()
    val probes = mutableListOf<Pair<Double, Double>>()
    mount(engine, dataSource(probes = probes))

    val map = compose.onNodeWithTag(RadarTags.Map)
    map.performTouchInput { down(center) }
    settle(100L)
    map.performTouchInput { up() }
    settle(1_000L)
    map.performTouchInput {
      down(center)
      moveBy(androidx.compose.ui.geometry.Offset(120f, 0f))
    }
    settle(1_000L)
    map.performTouchInput { up() }
    settle()

    compose.onNodeWithTag(RadarTags.ProbeCard).assertDoesNotExist()
    assertTrue(probes.isEmpty())
  }

  @Test
  fun laCameraDellAperturaCentraIlPostoSceltoFraITastiELaBarraDelTempo() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    mount(engine, dataSource(places = listOf(Place.gps(), firenze), selectedId = firenze.id), renderer)

    // La mappa nasce gia' su Firenze, allo zoom della localita': nessun volo dall'Italia che il motore perderebbe.
    val controller = renderer.controller!!
    val camera = controller.mapState!!.camera
    assertEquals(11.25, camera.center.longitude, 1e-9)
    assertEquals(RadarMapCatalog.zoom(7.0), camera.zoom, 0.0)
    val map = compose.onNodeWithTag(RadarTags.Map).getUnclippedBoundsInRoot()
    val pin = compose.onNodeWithTag(RadarTags.pin("Firenze")).assertIsDisplayed().getUnclippedBoundsInRoot()
    val centerX = (pin.left + pin.right) / 2
    val mapCenterX = (map.left + map.right) / 2
    assertTrue("pin al centro orizzontale: $centerX su $mapCenterX", abs(centerX.value - mapCenterX.value) <= 2f)
    // In verticale sta al centro della fascia libera fra i tasti in alto e la barra del tempo in basso.
    val density = compose.density
    val expectedBottomPx = controller.topPaddingPx +
      (controller.sizePx.height - controller.topPaddingPx - controller.bottomPaddingPx) / 2f
    val bottomPx = with(density) { pin.bottom.toPx() }
    assertTrue("pin in basso a $bottomPx, atteso $expectedBottomPx", abs(bottomPx - expectedBottomPx) <= 2f)
    val timeline = compose.onNodeWithTag(RadarTags.TimelineBar).getUnclippedBoundsInRoot()
    assertTrue(pin.bottom < timeline.top)
  }
}
