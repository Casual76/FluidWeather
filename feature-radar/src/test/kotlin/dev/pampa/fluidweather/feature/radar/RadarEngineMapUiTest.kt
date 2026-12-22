package dev.pampa.fluidweather.feature.radar

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapCameraDriver
import dev.antigravity.fluidengine.map.FluidMapEngine
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.map.FluidMapProjector
import dev.antigravity.fluidengine.map.FluidMapRasterLayer
import dev.antigravity.fluidengine.map.FluidMapSnapshotRequest
import dev.antigravity.fluidengine.map.FluidMapState
import dev.antigravity.fluidengine.map.FluidMapStyle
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
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * apre la sonda e la camera dell'apertura centra il posto scelto. R37 · FW-15: la superficie nasce subito, la camera
 * chiesta prima del collegamento arriva alla mappa senza riaffermazioni, la rotazione e' bloccata, la pressione lunga e'
 * del motore (e un'azione per TalkBack), e solo lo stile porta al ripiego: una tessera del radar lo dice con discrezione.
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
    suspended: () -> Long = { 0L },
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
    suspendedMillis = suspended,
    nowMillis = { frames().generatedMillis },
  )

  private fun settle(ms: Long = 300L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  /** Il renderer vero, con il controller in vista per le prove sulla camera. */
  private class CapturingRenderer : RadarMapRenderer {
    var controller: EngineRadarMapController? = null
    var rendered = 0

    @Composable
    override fun rememberController(): RadarMapSurfaceController =
      EngineRadarMapRenderer.rememberController().also { controller = it as EngineRadarMapController }

    @Composable
    override fun Surface(
      controller: RadarMapSurfaceController,
      scene: RadarMapScene,
      loadColor: Color,
      onFrameRendered: () -> Unit,
      onLoadFailed: (FluidMapLoadFailure) -> Unit,
      modifier: Modifier,
      onLongPress: (Double, Double) -> Unit,
    ) = EngineRadarMapRenderer.Surface(controller, scene, loadColor, {
      rendered++
      onFrameRendered()
    }, onLoadFailed, modifier, onLongPress)
  }

  /**
   * R37 · FW-15 · Il disegno dell'engine, con in vista quale superficie chiede il radar (quella di R36 col testo, o quella
   * di R37 col motivo tipato e la pressione lunga del motore) e con quali ascolti.
   */
  private class RecordingEngine(val sketch: FluidSketchMapEngine = FluidSketchMapEngine()) : FluidMapEngine {
    var longClick: ((FluidGeoPoint) -> Unit)? = null
    var loadFailed: ((FluidMapLoadFailure) -> Unit)? = null
    var r36Surfaces = 0
    val rasterHistory = mutableListOf<Pair<FluidMapCamera, List<String>>>()

    override val glassSamplesMap: Boolean get() = sketch.glassSamplesMap

    @Composable
    override fun Surface(state: FluidMapState, style: FluidMapStyle, dark: Boolean, modifier: Modifier) =
      sketch.Surface(state, style, dark, modifier)

    @Composable
    override fun Surface(
      state: FluidMapState,
      style: FluidMapStyle,
      dark: Boolean,
      modifier: Modifier,
      rasterLayers: List<FluidMapRasterLayer>,
      onStyleLoadFailed: ((String) -> Unit)?,
    ) {
      SideEffect { r36Surfaces++ }
      sketch.Surface(state, style, dark, modifier, rasterLayers, onStyleLoadFailed)
    }

    @Composable
    override fun Surface(
      state: FluidMapState,
      style: FluidMapStyle,
      dark: Boolean,
      modifier: Modifier,
      rasterLayers: List<FluidMapRasterLayer>,
      onLoadFailed: ((FluidMapLoadFailure) -> Unit)?,
      onMapLongClick: ((FluidGeoPoint) -> Unit)?,
    ) {
      // Fissiamo la camera alla consegna degli strati, prima che onMeasured la sposti nel SideEffect.
      val camera = state.camera
      SideEffect {
        rasterHistory += camera to rasterLayers.map { it.id }
        longClick = onMapLongClick
        loadFailed = onLoadFailed
      }
      sketch.Surface(state, style, dark, modifier, rasterLayers, onLoadFailed, onMapLongClick)
    }

    override suspend fun snapshot(request: FluidMapSnapshotRequest): ImageBitmap? = sketch.snapshot(request)
  }

  /** R37 · FW-15 · Chi muove la mappa vera, finto: ricorda i salti e i voli e dice la camera allo stato come MapLibre. */
  private class RecordingDriver(private val state: FluidMapState) : FluidMapCameraDriver {
    val jumps = mutableListOf<FluidMapCamera>()
    val flies = mutableListOf<FluidMapCamera>()

    override fun jump(camera: FluidMapCamera) {
      jumps += camera
      state.report(camera, byGesture = false)
    }

    override suspend fun fly(camera: FluidMapCamera, durationMillis: Int) {
      flies += camera
      state.report(camera, byGesture = false)
    }
  }

  private fun mount(
    engine: FluidMapEngine,
    source: RadarDataSource,
    renderer: RadarMapRenderer = EngineRadarMapRenderer,
    reducedMotion: Boolean = false,
    wait: Long = 300L,
    setContent: (@Composable () -> Unit) -> Unit = { compose.setContent(it) },
  ) {
    val settings = EngineSettings(themeMode = ThemeMode.DARK)
    compose.mainClock.autoAdvance = false
    setContent {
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
    // R37 · FW-15: la superficie nasce appena ha le misure, senza aspettare la camera dell'apertura.
    settle(wait)
  }

  /**
   * Fase 8 · 429 · Aggiornata: all'apertura non si montano piu' quattro strati (uno dietro, quello in vista, due avanti)
   * ma il solo fotogramma in vista; passato l'avvio graduale se ne prepara uno alla volta, nascosto.
   */
  @Test
  fun gliStratiDelRadarArrivanoAEngineMapSottoLeScritteEInPausaRestaSoloIlFotogrammaInVista() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())

    val all = frames().all
    val now = all.size - 1
    val nowId = RadarRasterLayers.frameLayerId(all[now])
    // All'apertura parte solo il fotogramma in vista, con le tessere RainViewer da 512 e il tetto al 7.
    assertEquals(listOf(nowId), engine.rasters.layers.map { it.id })
    val shown = engine.rasters.layers.single()
    assertEquals(0.85f, shown.opacity)
    assertEquals(512, shown.tileSize)
    assertEquals(7, shown.maxZoom)
    assertTrue(shown.fadeDurationMillis == RadarMapCatalog.BLEND_MILLIS)
    // Sotto le scritte della mappa: fra la base dello stile e le sue etichette.
    val stack = engine.rasters.stack
    assertEquals(FluidSketchMapEngine.BaseLayer, stack.first())
    assertEquals(FluidSketchMapEngine.LabelsLayer, stack.last())

    // Passato l'avvio graduale si prepara il fotogramma di dieci minuti prima, nascosto: uno alla volta. (Il battito e'
    // di 250 ms piu' un fotogramma: si aspetta un battito in piu'.)
    settle(RadarFramePacer.START_DELAY_MILLIS + 300L)
    val mounted = engine.rasters.layers
    assertEquals(listOf(all[now - 1], all[now]).map(RadarRasterLayers::frameLayerId), mounted.map { it.id })
    assertEquals(listOf(nowId), mounted.filter { it.opacity > 0f }.map { it.id })
    assertEquals("ogni strato aggiunto una volta sola", 2, engine.rasters.added)
    val recreatedBefore = engine.rasters.recreated

    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    // In pausa resta il solo fotogramma in vista, senza dissolvenza: gli altri smettono di scaricare tessere.
    assertEquals(listOf(nowId), engine.rasters.layers.map { it.id })
    assertTrue(engine.rasters.layers.all { it.fadeDurationMillis == 0L })
    assertTrue(engine.rasters.updatedInPlace > 0)
    assertTrue(engine.rasters.removed >= 1)
    assertEquals("la pausa non rifa' le sorgenti", recreatedBefore, engine.rasters.recreated)
  }

  @Test
  fun faseOtto429LaRiproduzioneGiraSoloSuiFotogrammiPreparatiEUnaTesseraPersaFermaLaPreparazione() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())
    val all = frames().all
    val ids = all.map(RadarRasterLayers::frameLayerId)
    val seen = LinkedHashSet<String>()
    fun watch(ms: Long) {
      var left = ms
      while (left > 0) {
        settle(100L)
        left -= 100L
        seen += engine.rasters.layers.map { it.id }
        assertTrue("al piu' quattro strati: ${engine.rasters.layers.size}", engine.rasters.layers.size <= 4)
      }
    }
    // Otto secondi: il giro parte dal presente e si allunga all'indietro, un fotogramma preparato alla volta.
    watch(8_000L)
    assertTrue("preparati: $seen", seen.size in 3..8)
    assertTrue(ids.takeLast(3).all { it in seen })
    assertFalse("il fotogramma piu' vecchio non e' ancora arrivato", ids.first() in seen)

    // Una tessera persa (un 429, per esempio): il radar lo dice e non prepara altri fotogrammi per un minuto.
    compose.runOnIdle {
      assertTrue(engine.failTileLoad(engine.rasters.layers.first().id))
      Snapshot.sendApplyNotifications()
    }
    settle()
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertIsDisplayed()
    val before = seen.toSet()
    seen.clear()
    watch(20_000L)
    assertTrue("solo fotogrammi gia' preparati: ${seen - before}", before.containsAll(seen))
    assertTrue("la riproduzione continua su quelli: $seen", seen.size >= 2)
  }

  /**
   * Fase 8 · 429 · revisione P1-1 · Il tempo del ritmo conta la sospensione del telefono: dopo dieci minuti di sonno le
   * tessere dei fotogrammi montati sono scadute e MapLibre le riconvalida, e il registro lo sa (prima usava solo il tempo
   * dei fotogrammi, che col telefono in sonno si ferma, e credeva fresco tutto).
   */
  @Test
  fun faseOtto429DopoIlSonnoLeTessereSiRichiedonoDiNuovoESiContano() {
    var asleep = 0L
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    val source = dataSource(suspended = { asleep })
    mount(engine, source, renderer)
    settle(8_000L)
    val tiles = RadarTileCover.tiles(renderer.controller!!.viewport!!, 512, 7)
    val keys = frames().all.map { RadarFramePacer.frameKey(RadarTileService.RAINVIEWER, it) }
    fun latest(): Long = keys.maxOf { key -> tiles.maxOf { source.tileLedger.requestedAt(key, it) ?: Long.MIN_VALUE } }
    val before = latest()
    asleep += 10 * 60_000L
    settle(3_000L)
    assertTrue("riconvalide dopo il risveglio: ${latest()} contro $before", latest() >= before + 10 * 60_000L)
    assertTrue(source.tileLedger.usedPaced(RadarTileService.RAINVIEWER, latest()) <= RadarTileService.RAINVIEWER.budgetPerMinute)
  }

  /**
   * Fase 8 · 429 · revisione P1-2 e P1-5 · Uno scrub veloce su fotogrammi non ancora caricati non li monta tutti: si monta
   * solo quello dove il dito si ferma, nascosto; intanto si vede l'ultimo pronto e l'etichetta dice «in caricamento».
   */
  @Test
  fun faseOtto429LoScrubSuFotogrammiFreddiCaricaSoloQuelloDoveIlDitoSiFerma() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())
    settle(8_000L)
    val all = frames().all
    val oldest = RadarRasterLayers.frameLayerId(all[0])
    val scrubber = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    val widthBefore = scrubber.getUnclippedBoundsInRoot().let { it.right - it.left }
    val addedBefore = engine.rasters.added
    for (value in 5 downTo 0) {
      scrubber.performSemanticsAction(SemanticsActions.SetProgress) { it(value.toFloat()) }
      settle(50L)
    }
    val app = RuntimeEnvironment.getApplication()
    val loadingShort = app.getString(R.string.radar_frame_loading_short)
    val loadingSpoken = app.getString(R.string.radar_frame_loading, "").trim()
    val label = compose.onNodeWithTag(RadarTags.TimeLabel)
    label.assert(hasText(loadingShort))
    label.assert(hasContentDescription(loadingSpoken, substring = true))
    // Revisione 3 · L'etichetta ha larghezza fissa: lo scrubber non si allarga ne' si stringe sotto il dito.
    assertEquals(widthBefore, scrubber.getUnclippedBoundsInRoot().let { it.right - it.left })
    val visible = engine.rasters.layers.single { it.opacity > 0f }.id
    assertTrue("si vede ancora l'ultimo pronto: $visible", visible != oldest)

    settle(RadarFramePacer.SCRUB_QUIET_MILLIS + 100L)
    assertTrue("il fotogramma scelto si carica nascosto", engine.rasters.layers.any { it.id == oldest && it.opacity == 0f })
    assertEquals("solo quello dove il dito si e' fermato", addedBefore + 1, engine.rasters.added)

    settle(RadarFramePacer.SETTLE_MILLIS + 300L)
    assertEquals(oldest, engine.rasters.layers.single { it.opacity > 0f }.id)
    label.assert(!hasText(loadingShort))
    label.assert(!hasContentDescription(loadingSpoken, substring = true))
    // Arrivato, TalkBack lo sente con garbo (in pausa l'etichetta e' una regione viva «polite»).
    label.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    assertEquals(widthBefore, scrubber.getUnclippedBoundsInRoot().let { it.right - it.left })
  }

  /** Revisione 3 · Il fotogramma in vista con una tessera persa e' «non disponibile», non «in caricamento». */
  @Test
  fun faseOtto429IlFotogrammaInVistaConUnaTesseraPersaENonDisponibile() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())
    settle(8_000L)
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    val shown = engine.rasters.layers.single { it.opacity > 0f }.id
    compose.runOnIdle {
      assertTrue(engine.failTileLoad(shown))
      Snapshot.sendApplyNotifications()
    }
    settle(500L)
    val app = RuntimeEnvironment.getApplication()
    val unavailable = app.getString(R.string.radar_frame_unavailable_short)
    compose.onNodeWithTag(RadarTags.TimeLabel).assert(hasText(unavailable))
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertIsDisplayed()
    // TalkBack sulla barra del tempo sente lo stesso, col tempo del fotogramma: non l'ora, come se li' non piovesse.
    val spoken = app.getString(R.string.radar_frame_unavailable, "").trim()
    compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).assert(
      SemanticsMatcher("valore a voce con «$spoken»") {
        it.config.getOrNull(SemanticsProperties.StateDescription)?.contains(spoken) == true
      },
    )
  }

  /** Fase 8 · 429 · revisione P1-2 · Mentre la camera si muove resta montato solo il fotogramma in vista. */
  @Test
  fun faseOtto429ConLaCameraInMotoRestaMontatoSoloIlFotogrammaInVista() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    mount(engine, dataSource(), renderer)
    settle(8_000L)
    assertTrue(engine.rasters.layers.size > 1)
    compose.runOnIdle {
      renderer.controller!!.flyTo(45.46, 9.19, googleZoom = 7.0)
      // Scritta fuori da Compose: sul telefono la notifica il GlobalSnapshotManager, con l'orologio fermo si notifica a mano.
      Snapshot.sendApplyNotifications()
    }
    settle(100L)
    assertEquals(1, engine.rasters.layers.size)
    settle(RadarFramePacer.CAMERA_SETTLE_MILLIS + 1_000L)
    assertTrue("ferma la camera, si torna a preparare", engine.rasters.layers.size > 1)
  }

  /**
   * Fase 8 · 429 · revisione P1-3 e P1-6 · Una tessera persa su un fotogramma nascosto accende la nota; smontato, il
   * fotogramma si dimentica e, passata la pausa, si riprepara con un nome nuovo (la porta dell'engine ridice un nome
   * nuovo); pronto di nuovo, la nota si spegne.
   */
  @Test
  fun faseOtto429UnaTesseraPersaSiRipagaColNomeNuovoELaNotaSiSpegne() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())
    settle(8_000L)
    val hidden = engine.rasters.layers.first { it.opacity == 0f }.id
    compose.runOnIdle {
      assertTrue(engine.failTileLoad(hidden))
      Snapshot.sendApplyNotifications()
    }
    settle()
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertIsDisplayed()
    val seen = LinkedHashSet<String>()
    repeat(150) {
      settle(500L)
      seen += engine.rasters.layers.map { it.id }
    }
    assertTrue("ripreparato col nome nuovo: $seen", "$hidden-r1" in seen)
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertDoesNotExist()
  }

  @Test
  fun conIlMovimentoRidottoLaPausaLasciaSoloIlFotogrammaInVista() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource(), reducedMotion = true)
    val all = frames().all
    val now = all.size - 1
    // In riproduzione col movimento ridotto: taglio netto (niente dissolvenza); passato l'avvio graduale c'e' anche il
    // fotogramma in preparazione (Fase 8 · 429: all'apertura c'e' solo quello in vista).
    settle(RadarFramePacer.START_DELAY_MILLIS + 300L)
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
    settle()
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed()
    assertTrue(engine.rasters.layers.isNotEmpty())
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

  private fun freeCenterY(state: FluidMapState): Float = with(compose.density) {
    (state.sizePx.height + state.topObscured.toPx() - state.bottomObscured.toPx()) / 2f
  }

  private fun assertFirenzeCentered(camera: FluidMapCamera, state: FluidMapState) {
    assertEquals(11.25, camera.center.longitude, 1e-6)
    assertEquals(RadarMapCatalog.zoom(7.0), camera.zoom, 1e-9)
    val size = state.sizePx
    val projector = FluidMapProjector(camera, size.width.toFloat(), size.height.toFloat(), state.density)
    val expectedY = freeCenterY(state)
    assertTrue("le fasce devono spostare il centro", abs(expectedY - size.height / 2f) > 2f)
    assertEquals("Firenze al centro della fascia libera", expectedY, projector.toScreen(FluidGeoPoint(43.77, 11.25)).y, 2f)
  }

  @Test
  fun laCameraDellAperturaCentraIlPostoSceltoFraITastiELaBarraDelTempo() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    mount(engine, dataSource(places = listOf(Place.gps(), firenze), selectedId = firenze.id), renderer)

    // La mappa nasce gia' su Firenze, allo zoom della localita': nessun volo dall'Italia che il motore perderebbe.
    val controller = renderer.controller!!
    val state = controller.mapState
    val camera = state.camera
    assertEquals(11.25, camera.center.longitude, 1e-9)
    assertEquals(RadarMapCatalog.zoom(7.0), camera.zoom, 0.0)
    val map = compose.onNodeWithTag(RadarTags.Map).getUnclippedBoundsInRoot()
    val pin = compose.onNodeWithTag(RadarTags.pin("Firenze")).assertIsDisplayed().getUnclippedBoundsInRoot()
    val centerX = (pin.left + pin.right) / 2
    val mapCenterX = (map.left + map.right) / 2
    assertTrue("pin al centro orizzontale: $centerX su $mapCenterX", abs(centerX.value - mapCenterX.value) <= 2f)
    // In verticale sta al centro della fascia libera fra i tasti in alto e la barra del tempo in basso.
    val density = compose.density
    assertEquals(72f, state.topObscured.value, 0.5f)
    assertTrue(state.bottomObscured > 0.dp)
    val expectedBottomPx = freeCenterY(state)
    val bottomPx = with(density) { pin.bottom.toPx() }
    assertTrue("pin in basso a $bottomPx, atteso $expectedBottomPx", abs(bottomPx - expectedBottomPx) <= 2f)
    val timeline = compose.onNodeWithTag(RadarTags.TimelineBar).getUnclippedBoundsInRoot()
    assertTrue(pin.bottom < timeline.top)
  }

  /** R2 · Dopo la rotazione la mappa e' dove l'ha lasciata il dito, non sull'Italia ne' sul posto scelto. */
  @Test
  fun laRotazioneTienePuntoEZoomDellaMappa() {
    val renderer = CapturingRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    var onScreen by mutableStateOf(true)
    mount(FluidSketchMapEngine(), dataSource(places = listOf(Place.gps(), firenze), selectedId = firenze.id), renderer,
      setContent = { radar ->
        compose.setContent {
          val holder = rememberSaveableStateHolder()
          if (onScreen) holder.SaveableStateProvider("radar", radar)
        }
      })
    val before = renderer.controller!!
    before.mapState.moveTo(FluidMapCamera(FluidGeoPoint(47.5, 19.0), 5.3))
    settle()
    val center = before.freeCenterGeo()!!

    // Come una rotazione: la mappa si smonta, e torna solo quello che si e' salvato.
    for (visible in listOf(false, true)) {
      onScreen = visible
      Snapshot.sendApplyNotifications()
      settle(1_000L)
    }
    val after = renderer.controller!!
    assertTrue("e' un'altra mappa", after !== before)
    assertEquals(5.3, after.mapState.camera.zoom, 1e-6)
    assertEquals(center.latitude, after.freeCenterGeo()!!.latitude, 0.02)
    assertEquals(center.longitude, after.freeCenterGeo()!!.longitude, 0.02)
  }

  @Test
  fun fw15ConFirenzeNotaPrimaDellaMisuraNessunoStratoParteSullItalia() {
    val engine = RecordingEngine()
    // Anche il fotogramma e' disponibile fin dalla prima composizione, prima di misurare la Surface.
    val radar = frames()
    val scene = RadarMapScene(frames = radar, frameIndex = radar.nowIndex)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      CompositionLocalProvider(LocalFluidMapEngine provides engine) {
        FluidTheme(settings = EngineSettings(), systemBars = false) {
          val scope = rememberCoroutineScope()
          val controller = remember(scope) {
            EngineRadarMapController(scope).apply { flyTo(43.77, 11.25, googleZoom = 7.0) }
          }
          EngineRadarMapRenderer.Surface(
            controller = controller,
            scene = scene,
            loadColor = Color.Transparent,
            onFrameRendered = {},
            onLoadFailed = { error("Caricamento non riuscito: $it") },
            modifier = Modifier.size(400.dp, 800.dp),
          )
        }
      }
    }
    settle()

    val history = engine.rasterHistory
    assertEquals(RadarCamera.Italy, history.first().first.center)
    for ((camera, layers) in history) {
      if (camera.center == RadarCamera.Italy) assertTrue("strati prematuri sull'Italia: $layers", layers.isEmpty())
    }
    val (camera, layers) = history.first { it.second.isNotEmpty() }
    assertEquals(43.77, camera.center.latitude, 1e-6)
    assertEquals(11.25, camera.center.longitude, 1e-6)
    assertEquals(listOf(RadarRasterLayers.frameLayerId(radar.all[radar.nowIndex])), layers)
  }

  @Test
  fun fw15LaSuperficieNasceSubitoSenzaAspettareLaCamera() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    mount(engine, dataSource(), renderer, wait = 300L)

    assertNotNull("la mappa ha la proiezione alla prima misura", renderer.controller!!.mapState.projector())
    assertTrue(engine.rasters.layers.isNotEmpty())
  }

  @Test
  fun fw15LaCameraChiestaPrimaDelCollegamentoArrivaAllaMappaEDopoUnVoloNonSiRiafferma() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    mount(engine, dataSource(), renderer)
    val controller = renderer.controller!!
    val state = controller.mapState
    assertFalse("il disegno non collega una mappa vera", state.isAttached)

    // Prima del collegamento non c'e' niente da vedere volare: la camera chiesta e' subito quella dello stato, e il motore
    // la porta alla mappa quando si collega (R37 · FW-15).
    compose.runOnIdle { controller.flyTo(45.46, 9.19, googleZoom = 8.0) }
    compose.runOnIdle {
      assertEquals(9.19, state.camera.center.longitude, 1e-6)
      assertEquals(RadarMapCatalog.zoom(8.0), state.camera.zoom, 1e-9)
    }
    val driver = RecordingDriver(state)
    compose.runOnIdle { state.attach(driver) }
    compose.runOnIdle {
      assertTrue(state.isAttached)
      assertEquals(9.19, driver.jumps.last().center.longitude, 1e-6)
    }

    // Con la mappa collegata si vola, e a fine volo nessuno riafferma la camera (la mitigazione di 2c-1 non serve piu').
    val jumpsBefore = driver.jumps.size
    compose.runOnIdle { controller.flyTo(43.77, 11.25, googleZoom = 7.0) }
    settle(4_000L)
    assertEquals(1, driver.flies.size)
    assertFirenzeCentered(driver.flies.single(), state)
    assertEquals("nessun salto di riaffermazione dopo il volo", jumpsBefore, driver.jumps.size)
  }

  @Test
  fun fw17IlVetroSenteUnRidisegnoAncheACameraEStratiFermi() {
    val renderer = CapturingRenderer()
    mount(FluidSketchMapEngine(), dataSource(), renderer)
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle(1_000L)
    val state = renderer.controller!!.mapState
    val before = renderer.rendered
    settle(100L)
    assertEquals("nessun avviso senza ridisegno", before, renderer.rendered)
    compose.runOnIdle {
      state.reportRendered()
      Snapshot.sendApplyNotifications()
    }
    settle(100L)
    assertEquals("un solo avviso per il fotogramma", before + 1, renderer.rendered)
    settle(300L)
    assertEquals("nessun altro avviso a mappa ferma", before + 1, renderer.rendered)
  }

  @Test
  fun fw17LaSondaSegueIlDitoDopoUnTrascinamentoVero() {
    val probes = mutableListOf<Pair<Double, Double>>()
    val renderer = CapturingRenderer()
    mount(FluidSketchMapEngine(), dataSource(probes = probes), renderer)
    val state = renderer.controller!!.mapState
    val map = compose.onNodeWithTag(RadarTags.Map)
    val before = state.camera
    map.performTouchInput {
      down(center)
      moveBy(Offset(80f, 0f))
      advanceEventTime(200)
      up()
    }
    settle()
    assertTrue("il trascinamento muove la camera", state.camera.center.longitude < before.center.longitude)
    assertTrue(probes.isEmpty())
    val point = Offset(state.sizePx.width * 0.4f, state.sizePx.height * 0.45f)
    val expected = requireNotNull(state.projector()).toGeo(point)
    map.performTouchInput { down(point) }
    settle(1_000L)
    map.performTouchInput { up() }
    settle()
    val (lat, lon) = probes.single()
    assertEquals(expected.latitude, lat, 1e-5)
    assertEquals(expected.longitude, lon, 1e-5)
  }

  @Test
  fun fw15LaRotazioneConDueDitaEBloccataEIlNordResta() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    mount(engine, dataSource(), renderer)
    val state = renderer.controller!!.mapState
    assertFalse("rotazione spenta, com'era a R35", state.rotateGesturesEnabled)

    compose.onNodeWithTag(RadarTags.Map).performTouchInput {
      val radius = 150f
      down(0, center + Offset(-radius, 0f))
      down(1, center + Offset(radius, 0f))
      for (step in 1..6) {
        val angle = Math.toRadians(step * 10.0)
        val dx = (radius * cos(angle)).toFloat()
        val dy = (radius * sin(angle)).toFloat()
        moveTo(0, center + Offset(-dx, -dy))
        moveTo(1, center + Offset(dx, dy))
      }
      up(0)
      up(1)
    }
    settle()

    assertEquals("il nord resta in alto: niente tasto per riportarlo su", 0.0, state.camera.bearing, 1e-6)
  }

  @Test
  fun fw15LaPressioneLungaELaDelMotoreEApreLaSondaNelSuoPunto() {
    val engine = RecordingEngine()
    val probes = mutableListOf<Pair<Double, Double>>()
    mount(engine, dataSource(probes = probes))

    assertEquals("il radar usa la superficie di R37, non quella di R36", 0, engine.r36Surfaces)
    assertTrue("la pressione lunga la dice il motore", engine.longClick != null)
    assertTrue("il radar sente il motivo tipato dei fallimenti", engine.loadFailed != null)
    compose.runOnIdle { engine.longClick!!.invoke(FluidGeoPoint(45.46, 9.19)) }
    settle()

    compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
    assertEquals(listOf(45.46 to 9.19), probes)
  }

  @Test
  fun fw15ConTalkBackLaSondaSiApreDallAzioneDellaMappaAlCentroDellaParteLibera() {
    val engine = FluidSketchMapEngine()
    val probes = mutableListOf<Pair<Double, Double>>()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    mount(engine, dataSource(places = listOf(Place.gps(), firenze), selectedId = firenze.id, probes = probes))
    val app = RuntimeEnvironment.getApplication()
    val action = app.getString(R.string.radar_probe_action)
    val name = app.getString(R.string.radar_map_a11y)

    compose.onNodeWithTag(RadarTags.Map)
      .assert(
        SemanticsMatcher("la mappa ha un nome per TalkBack") { node ->
          node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }.orEmpty().contains(name)
        },
      )
      .assert(
        SemanticsMatcher("la sonda e' un'azione della mappa") { node ->
          node.config.getOrElseNullable(SemanticsActions.OnLongClick) { null }?.label == action
        },
      )
      .performSemanticsAction(SemanticsActions.OnLongClick)
    settle()

    compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
    // Il centro della parte libera e' dove la camera ha messo il posto scelto.
    val (lat, lon) = probes.single()
    assertEquals(43.77, lat, 0.05)
    assertEquals(11.25, lon, 0.05)
  }

  @Test
  fun fw15UnaTesseraCheNonArrivaNonPortaAlRipiegoEQuellaDelRadarLoDice() {
    val engine = FluidSketchMapEngine()
    mount(engine, dataSource())

    // Una tessera della mappa di base: la mappa resta, niente ripiego e niente indicazione.
    compose.runOnIdle {
      assertTrue("la mappa ascolta le tessere che non arrivano", engine.failTileLoad(null))
      Snapshot.sendApplyNotifications()
    }
    settle()
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertDoesNotExist()

    // Una tessera di un fotogramma del radar: niente ripiego, ma un'indicazione discreta che il radar non e' intero.
    compose.runOnIdle {
      assertTrue(engine.failTileLoad(engine.rasters.layers.first().id))
      Snapshot.sendApplyNotifications()
    }
    settle()
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertIsDisplayed()
  }

  @Test
  fun conIlMovimentoRidottoLaCameraSaltaAncheConLaMappaCollegata() {
    val engine = FluidSketchMapEngine()
    val renderer = CapturingRenderer()
    mount(engine, dataSource(), renderer, reducedMotion = true)
    val controller = renderer.controller!!
    val state = controller.mapState
    val driver = RecordingDriver(state)
    compose.runOnIdle { state.attach(driver) }

    // La Surface comunica il movimento ridotto a show, anche con una mappa collegata.
    compose.runOnIdle { controller.flyTo(43.77, 11.25, googleZoom = 7.0) }
    settle()
    assertTrue("niente voli col movimento ridotto: ${driver.flies}", driver.flies.isEmpty())
    assertFirenzeCentered(driver.jumps.last(), state)
  }
}
