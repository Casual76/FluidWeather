package dev.pampa.fluidweather.feature.radar

import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import java.time.Duration
import java.time.ZoneId
import android.os.Looper
import android.graphics.PointF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.map.FluidMapLoadFailure
import dev.antigravity.fluidengine.map.FluidMapLoadFailureKind
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.weather.PointNow
import dev.pampa.fluidweather.core.weather.radar.RadarSafety
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * Prove UI Compose/Robolectric complete per Radar Meteo 4.0:
 * - controlli in vetro e `FluidGlassButtonGroup`, popover livelli con badge di stato e selettore OWM;
 * - timeline play/pausa e stato di caricamento;
 * - pin delle localita' (anche posizionamento fisico in RTL) e pulsante posizione con `flyTo`;
 * - capsula attribuzione (TalkBack, fallback compatto con RainViewer + OSM, popover crediti);
 * - fallback `RadarUnavailable` su errore stile;
 * - layout stabile senza sovrapposizioni in tema chiaro/scuro/AMOLED, `fontScale = 2.0f` (senza
 *   doppia moltiplicazione di `textScale`) e RTL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RadarScreenUiTest {

  @get:Rule
  val compose = createComposeRule()

  private class FakeRadarMapController : RadarMapSurfaceController {
    val tick = mutableIntStateOf(0)
    override val cameraTick: IntState get() = tick
    val flyCalls = mutableListOf<Triple<Double, Double, Double>>()
    var screenPointProvider: (Double, Double) -> PointF? = { _, _ -> PointF(200f, 300f) }

    override fun screenPoint(latitude: Double, longitude: Double): PointF? =
      screenPointProvider(latitude, longitude)

    override fun flyTo(latitude: Double, longitude: Double, googleZoom: Double) {
      flyCalls += Triple(latitude, longitude, googleZoom)
    }
  }

  private class FakeRadarMapRenderer : RadarMapRenderer {
    val controller = FakeRadarMapController()
    var lastScene: RadarMapScene? = null
    val scenes = mutableListOf<RadarMapScene>()
    var lastLoadColor: Color? = null
    var frameCallback: (() -> Unit)? = null
    var failCallback: ((FluidMapLoadFailure) -> Unit)? = null
    var longPressCallback: ((Double, Double) -> Unit)? = null

    @Composable
    override fun rememberController(): RadarMapSurfaceController = remember { controller }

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
      SideEffect {
        lastScene = scene
        scenes += scene
        lastLoadColor = loadColor
        frameCallback = onFrameRendered
        failCallback = onLoadFailed
        longPressCallback = onLongPress
      }
      Box(modifier)
    }
  }

  private fun sampleFrames(): RadarFrames {
    val base = 1_788_330_000_000L
    val past = (0 until 4).map { idx -> RadarFrame(base + idx * 600_000L, "/v2/radar/$idx") }
    return RadarFrames(
      host = "https://tilecache.rainviewer.com",
      generatedMillis = base + 3 * 600_000L,
      past = past,
      nowcast = emptyList(),
    )
  }

  private fun makeDataSource(
    places: MutableStateFlow<List<Place>> = MutableStateFlow(emptyList()),
    selectedId: MutableStateFlow<Long> = MutableStateFlow(Place.GPS_ID),
    owmKey: MutableStateFlow<String?> = MutableStateFlow(""),
    hasLocationPermission: Boolean = false,
    locationSnapshot: LocationSnapshot? = null,
    frames: RadarFrames? = sampleFrames(),
    pointWeather: List<PointNow> = emptyList(),
    probeSample: dev.pampa.fluidweather.core.weather.radar.RadarSample =
      dev.pampa.fluidweather.core.weather.radar.RadarSample.Unavailable(""),
    timelineProfile: List<Float?> = emptyList(),
    // I fotogrammi finti sono appena arrivati.
    nowMillis: () -> Long = { sampleFrames().generatedMillis },
    loadFrames: suspend () -> RadarFrames? = { frames },
    probe: suspend () -> RadarSample = { probeSample },
  ): RadarDataSource = RadarDataSource(
    places = places,
    selectedId = selectedId,
    owmKey = owmKey,
    hasLocationPermission = { hasLocationPermission },
    locationSnapshot = { locationSnapshot },
    loadFrames = loadFrames,
    loadPointWeather = { pointWeather },
    probePoint = { _, _ -> probe() },
    loadTimelineProfile = { _, _, _ -> timelineProfile },
    nowMillis = nowMillis,
  )

  private fun settle(ms: Long = 300L) {
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
  }

  private fun mountRadar(
    renderer: FakeRadarMapRenderer,
    dataSource: RadarDataSource,
    themeMode: ThemeMode = ThemeMode.DARK,
    fontScale: Float = 1.0f,
    textScale: Float = 1.0f,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    viewportWidth: Dp? = null,
    viewportHeight: Dp? = null,
    lifecycleOwner: LifecycleOwner? = null,
    setContent: (@Composable () -> Unit) -> Unit = { compose.setContent(it) },
    onBack: () -> Unit = {},
  ) {
    val engineSettings = EngineSettings(themeMode = themeMode, textScale = textScale)
    compose.mainClock.autoAdvance = false
    setContent {
      val baseDensity = LocalDensity.current
      CompositionLocalProvider(
        LocalWeatherEngineSettings provides engineSettings,
        LocalRadarMapRenderer provides renderer,
        LocalDensity provides Density(baseDensity.density, fontScale),
        LocalLayoutDirection provides layoutDirection,
        LocalLifecycleOwner provides (lifecycleOwner ?: LocalLifecycleOwner.current),
      ) {
        FluidTheme(settings = engineSettings, systemBars = false) {
          val boxModifier = if (viewportWidth != null && viewportHeight != null) {
            Modifier.size(viewportWidth, viewportHeight)
          } else {
            Modifier.fillMaxSize()
          }
          Box(boxModifier) {
            RadarScreenContent(dataSource = dataSource, onBack = onBack)
          }
        }
      }
    }
    settle()
  }

  @Test
  fun layersPopoverEnforcesOwmKeyAvailabilityAndRevertsWhenKeyRemoved() {
    val renderer = FakeRadarMapRenderer()
    val owmKey = MutableStateFlow<String?>("")
    mountRadar(renderer = renderer, dataSource = makeDataSource(owmKey = owmKey))

    compose.onNodeWithTag(RadarTags.Legend).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.LayersButton).assertIsDisplayed().performClick()
    settle()

    compose.onNodeWithTag(RadarTags.LayersPopover).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.PRECIPITATION))
      .assertIsEnabled()
      .assertIsSelected()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.TEMPERATURE))
      .assertIsNotEnabled()
      .assertIsNotSelected()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.WIND))
      .assertIsNotEnabled()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.AIR_QUALITY))
      .assertIsNotEnabled()

    // Fornendo la chiave OWM, Temperatura e Vento diventano selezionabili.
    owmKey.value = "test-owm-key"
    settle()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.TEMPERATURE))
      .assertIsEnabled()
      .performClick()
    settle(600L)

    assertFalse(renderer.lastScene!!.precipitation)
    assertNotNull(renderer.lastScene!!.owmTemplate)
    assertTrue(renderer.lastScene!!.owmTemplate!!.contains("temp_new"))
    compose.onNodeWithTag(RadarTags.Legend).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.ActiveLayerBadge).assertIsDisplayed()

    // Finche' non si legge, nessuna richiesta con la vecchia chiave. La scelta resta.
    owmKey.value = null
    settle()
    assertFalse(renderer.lastScene!!.precipitation)
    assertNull(renderer.lastScene!!.owmTemplate)
    owmKey.value = "test-owm-key"
    settle()
    assertTrue(renderer.lastScene!!.owmTemplate!!.contains("temp_new"))

    // Se la chiave sparisce (es. wipe o rimozione), torna automaticamente alle precipitazioni.
    owmKey.value = ""
    settle()
    assertTrue(renderer.lastScene!!.precipitation)
    assertNull(renderer.lastScene!!.owmTemplate)
    compose.onNodeWithTag(RadarTags.Legend).assertIsDisplayed()
  }

  /**
   * Fase 8 · 429 · revisione 3 · Prima che la riproduzione carichi l'elenco, la scena non monta il fotogramma 0 (il piu'
   * vecchio): mostra il presente, come dopo.
   */
  @Test
  fun faseOtto429PrimaDelCaricamentoLaScenaMostraIlPresenteENonIlFotogrammaPiuVecchio() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer = renderer, dataSource = makeDataSource(frames = sampleFrames()))
    val withFrames = renderer.scenes.filter { it.frames != null && it.precipitation }
    assertTrue(withFrames.isNotEmpty())
    assertTrue("scene: ${withFrames.map { it.frameIndex }}", withFrames.all { it.frameIndex == 3 })
  }

  /**
   * Fase 8 · 429 · revisione 3 · Cambiare livello di OpenWeatherMap con posto nel budget e' atomico: mai una scena senza
   * sovrapposizione fra un livello e l'altro (ne' entrando dalle precipitazioni).
   */
  @Test
  fun faseOtto429IlCambioDiLivelloOpenWeatherMapNonLasciaUnaScenaVuota() {
    val renderer = FakeRadarMapRenderer()
    val owmKey = MutableStateFlow<String?>("test-owm-key")
    mountRadar(renderer = renderer, dataSource = makeDataSource(owmKey = owmKey))
    for (choice in listOf(RadarLayer.TEMPERATURE, RadarLayer.WIND)) {
      compose.onNodeWithTag(RadarTags.LayersButton).performClick()
      settle()
      compose.onNodeWithTag(RadarTags.layerOption(choice)).assertIsEnabled().performClick()
      settle(600L)
    }
    assertTrue(renderer.lastScene!!.owmTemplate!!.contains("wind_new"))
    val empty = renderer.scenes.filter { !it.precipitation && it.owmTemplate == null }
    assertTrue("scene senza sovrapposizione: ${empty.size}", empty.isEmpty())
  }

  @Test
  fun loadingStateDisablesPlayButton() {
    val rendererLoading = FakeRadarMapRenderer()
    mountRadar(renderer = rendererLoading, dataSource = makeDataSource(frames = null))
    compose.onNodeWithTag(RadarTags.PlayPause).assertIsNotEnabled()
    compose.onNodeWithTag(RadarTags.TimeLabel).assertIsDisplayed()
  }

  // --- R1, grafica 22 · Attesa, errore, rete assente, fotogrammi vecchi ---

  private fun string(id: Int, vararg args: Any) = RuntimeEnvironment.getApplication().getString(id, *args)
  private fun label() = compose.onNodeWithTag(RadarTags.TimeLabel)
  private fun trouble() = compose.onNodeWithTag(RadarTags.Trouble)

  private class ScreenOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
  }

  @Test
  fun mentreAspettaLoDiceENonParlaDiErrori() {
    mountRadar(FakeRadarMapRenderer(), makeDataSource(loadFrames = { awaitCancellation() }))
    settle(20_000L)
    label().assert(hasText(string(R.string.radar_loading)))
    trouble().assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.PlayPause).assertIsNotEnabled()
  }

  @Test
  fun senzaReteLoDiceERiprovaCaricaSubito() {
    var online = false
    val answer = CompletableDeferred<RadarFrames>()
    mountRadar(FakeRadarMapRenderer(), makeDataSource(loadFrames = { if (online) answer.await() else throw UnknownHostException() }))
    trouble().assertIsDisplayed().assert(hasText(string(R.string.radar_trouble_network), substring = true))
    trouble().assert(hasText(string(R.string.radar_unavailable), substring = true))
    label().assert(hasText(string(R.string.radar_frame_unavailable_short)))

    online = true
    settle(500L)
    compose.onNodeWithTag(RadarTags.Retry).performClick()
    settle()
    label().assert(hasText(string(R.string.radar_loading)))
    compose.onNodeWithTag(RadarTags.Retry).assertIsNotEnabled()

    answer.complete(sampleFrames())
    settle()
    settle(1_000L)
    trouble().assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.PlayPause).assertIsEnabled()
  }

  @Test
  fun seIlServizioNonRispondeNonDaLaColpaAllaConnessione() {
    mountRadar(FakeRadarMapRenderer(), makeDataSource(loadFrames = { throw IllegalStateException("HTTP 503") }))
    trouble().assert(hasText(string(R.string.radar_trouble_service), substring = true))
    trouble().assert(!hasText(string(R.string.radar_trouble_network), substring = true))
  }

  @Test
  fun dopoUnErroreCiRiprovaDaSoloOgniMinuto() {
    var calls = 0
    mountRadar(FakeRadarMapRenderer(), makeDataSource(loadFrames = { if (++calls < 3) throw UnknownHostException() else sampleFrames() }))
    repeat(5) { settle(30_000L) }
    assertEquals("due errori, poi l'elenco: da li' in poi ogni cinque minuti", 3, calls)
    trouble().assertDoesNotExist()
  }

  @Test
  fun iFotogrammiSiRinnovanoMentreRestaApertoEQuandoSiTorna() {
    var calls = 0
    val owner = ScreenOwner()
    compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
    mountRadar(FakeRadarMapRenderer(), makeDataSource(loadFrames = { calls++; sampleFrames() }), lifecycleOwner = owner)
    assertEquals(1, calls)
    repeat(11) { settle(30_000L) }
    assertEquals("dopo cinque minuti", 2, calls)
    compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
    repeat(40) { settle(30_000L) }
    assertEquals("nascosto non chiede niente", 2, calls)
    compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
    settle()
    assertEquals("al ritorno subito", 3, calls)
  }

  @Test
  fun unRadarFermoNonSiChiamaAdessoEDiceDaQuando() {
    val last = sampleFrames().past.last().timeMillis
    var now = last + 19 * 60_000L
    var list = sampleFrames()
    mountRadar(FakeRadarMapRenderer(), makeDataSource(nowMillis = { now }, loadFrames = { list }))
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    trouble().assertDoesNotExist()
    label().assert(hasText(string(R.string.radar_now)))

    // La schermata resta aperta e i fotogrammi non arrivano piu'.
    now = last + 3 * 3_600_000L
    settle(61_000L)
    trouble().assertIsDisplayed().assert(hasText(string(R.string.radar_stale, TimeFormats.time(last, ZoneId.systemDefault())), substring = true))
    label().assert(!hasText(string(R.string.radar_now)))
    label().assert(hasText("3 h", substring = true))

    // Arriva un elenco nuovo: la pausa resta, il presente e' quello nuovo e la nota se ne va.
    list = sampleFrames().let { old -> old.copy(past = old.past.map { RadarFrame(it.timeMillis + 3 * 3_600_000L, it.path + "b") }) }
    settle(500L)
    compose.onNodeWithTag(RadarTags.Retry).performClick()
    settle()
    settle(1_000L)
    trouble().assertDoesNotExist()
    label().assert(hasText(string(R.string.radar_now)))
  }

  // --- R2 · La rotazione ---

  @Test
  fun laRotazioneNonPerdeIstantePausaPostoELivello() {
    val renderer = FakeRadarMapRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    val source = makeDataSource(places = MutableStateFlow(listOf(Place.gps(), firenze)), selectedId = MutableStateFlow(10L),
      owmKey = MutableStateFlow("test-owm-key"))
    var onScreen by mutableStateOf(true)
    mountRadar(renderer, source, setContent = { radar ->
      compose.setContent {
        val holder = rememberSaveableStateHolder()
        if (onScreen) holder.SaveableStateProvider("radar", radar)
      }
    })
    // Come una rotazione: tutto si smonta, e torna solo quello che si e' salvato.
    fun rotate() {
      onScreen = false
      settle()
      renderer.scenes.clear()
      onScreen = true
      settle()
      settle(1_000L)
    }
    compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    settle(1_000L)
    assertEquals(1, renderer.lastScene!!.frameIndex)
    val flights = renderer.controller.flyCalls.size

    rotate()
    val withFrames = renderer.scenes.filter { it.frames != null }
    assertTrue(withFrames.isNotEmpty())
    assertEquals("mai un altro fotogramma, nemmeno per un attimo", setOf(1), withFrames.map { it.frameIndex }.toSet())
    assertFalse("resta in pausa", renderer.lastScene!!.playing)
    assertEquals("la mappa non torna da sola sul posto", flights, renderer.controller.flyCalls.size)

    compose.onNodeWithTag(RadarTags.LayersButton).performClick()
    settle()
    compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.TEMPERATURE)).performClick()
    settle(600L)
    rotate()
    assertTrue(renderer.lastScene!!.owmTemplate!!.contains("temp_new"))
  }

  /** Oltre i cinque minuti nemmeno la cache risponde piu': resta l'elenco che si guardava. */
  @Test
  fun ruotareSenzaReteNonPerdeIFotogrammi() {
    var online = true
    val last = sampleFrames().past.last().timeMillis
    var now = last + 9 * 60_000L
    var onScreen by mutableStateOf(true)
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer, makeDataSource(nowMillis = { now }, loadFrames = { if (online) sampleFrames() else throw UnknownHostException() }),
      setContent = { radar ->
        compose.setContent {
          val holder = rememberSaveableStateHolder()
          if (onScreen) holder.SaveableStateProvider("radar", radar)
        }
      })
    settle(1_000L)
    fun rotate() {
      onScreen = false
      settle()
      renderer.scenes.clear()
      onScreen = true
      settle()
      settle(1_000L)
    }
    online = false
    rotate()
    trouble().assertDoesNotExist()
    assertEquals(sampleFrames(), renderer.lastScene!!.frames)
    // Se intanto l'ultimo e' diventato vecchio lo si dice, con la sua ora: non «Radar non disponibile».
    now = last + 40 * 60_000L
    rotate()
    trouble().assertIsDisplayed().assert(hasText(string(R.string.radar_stale, TimeFormats.time(last, ZoneId.systemDefault())), substring = true))
  }

  @Test
  fun playPauseStopsAndResumesFrameLoop() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer = renderer, dataSource = makeDataSource(frames = sampleFrames()))

    // Parte da nowIndex (3) e in play avanza al fotogramma 0 dopo il ritardo finale (1500 ms).
    assertEquals(3, renderer.lastScene?.frameIndex)
    settle(1_600L)
    assertEquals(0, renderer.lastScene?.frameIndex)

    // Pausa: lo scorrimento si ferma sul fotogramma corrente.
    compose.onNodeWithTag(RadarTags.PlayPause).assertIsEnabled().performClick()
    settle(2_000L)
    assertEquals(0, renderer.lastScene?.frameIndex)

    // Riprende: avanza al fotogramma successivo.
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle(600L)
    assertTrue((renderer.lastScene?.frameIndex ?: 0) != 0)
  }

  @Test
  fun locateButtonHiddenWithoutPermission() {
    val rendererNoPerm = FakeRadarMapRenderer()
    mountRadar(
      renderer = rendererNoPerm,
      dataSource = makeDataSource(hasLocationPermission = false),
    )
    compose.onNodeWithTag(RadarTags.LocateButton).assertDoesNotExist()
    assertFalse(rendererNoPerm.lastScene!!.location)
  }

  @Test
  fun locateButtonAndSavedPinsWorkWithPermission() {
    val renderer = FakeRadarMapRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    val places = MutableStateFlow(listOf(Place.gps(), firenze))
    val selected = MutableStateFlow(10L)
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(
        places = places,
        selectedId = selected,
        hasLocationPermission = true,
        locationSnapshot = LocationSnapshot(latitude = 45.46, longitude = 9.19, altitudeMeters = 120.0),
        pointWeather = listOf(
          PointNow(43.77, 11.25, temperatureC = 21.0, kind = null),
          PointNow(45.46, 9.19, temperatureC = 18.0, kind = null),
        ),
      ),
    )

    assertTrue(renderer.lastScene!!.location)
    assertTrue(renderer.controller.flyCalls.any { it.first == 43.77 && it.second == 11.25 && it.third == 7.0 })
    compose.onNodeWithTag(RadarTags.pin("Firenze")).assertIsDisplayed()

    compose.onNodeWithTag(RadarTags.LocateButton).assertIsDisplayed().performClick()
    settle()
    assertTrue(renderer.controller.flyCalls.any { it.first == 45.46 && it.second == 9.19 && it.third == 8.0 })

    compose.runOnUiThread { renderer.frameCallback?.invoke() }
    settle()
  }

  @Test
  fun attributionChipHasButtonSemanticsAndOpensCreditsPopoverWithoutDuplicateRadarWord() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer = renderer, dataSource = makeDataSource())

    compose.onNodeWithTag(RadarTags.AttributionChip)
      .assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .assert(
        SemanticsMatcher("mentions RainViewer and OpenStreetMap") { node ->
          val desc = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.joinToString(" ") ?: ""
          "RainViewer" in desc && "OpenStreetMap" in desc
        },
      )
      .performClick()
    settle()

    compose.onNodeWithTag(RadarTags.CreditsPopover).assertIsDisplayed()
    compose.onNodeWithText("Radar © RainViewer").assertIsDisplayed()
    compose.onNodeWithText("OpenFreeMap", substring = true).assertIsDisplayed()
    compose.onNodeWithText("OpenStreetMap", substring = true).assertIsDisplayed()
  }

  @Test
  fun compactAttributionKeepsBothRainViewerAndOpenStreetMapOnNarrowPhone() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(),
      fontScale = 1.3f,
      viewportWidth = 220.dp,
      viewportHeight = 600.dp,
    )

    val chip = compose.onNodeWithTag(RadarTags.AttributionChip).assertIsDisplayed()
    val bounds = chip.getUnclippedBoundsInRoot()
    val chipHeight = bounds.bottom - bounds.top
    assertTrue("touch target must be >= 44dp, was $chipHeight", chipHeight >= 44.dp)
    val compactText = RuntimeEnvironment.getApplication()
      .getString(R.string.radar_attribution_compact, RainViewerClient.ATTRIBUTION)
    assertTrue("compact attribution must retain RainViewer: $compactText", "RainViewer" in compactText)
    assertTrue("compact attribution must retain OpenStreetMap: $compactText", "OpenStreetMap" in compactText)
    chip.assert(
      SemanticsMatcher("compact attribution mentions RainViewer and OpenStreetMap") { node ->
        val desc = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.joinToString(" ") ?: ""
        "RainViewer" in desc && "OpenStreetMap" in desc
      },
    )
  }

  @Test
  fun mapFailureShowsRadarUnavailableAndHidesTimeline() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer = renderer, dataSource = makeDataSource())

    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    // R37 · FW-15: solo lo stile che non arriva porta al ripiego a tutto schermo.
    compose.runOnUiThread { renderer.failCallback?.invoke(FluidMapLoadFailure(FluidMapLoadFailureKind.Style, "")) }
    settle()

    compose.onNodeWithTag(RadarTags.Unavailable).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertDoesNotExist()
  }

  @Test
  fun fw15UnaTesseraDelRadarCheNonArrivaLoDiceSenzaRipiegoAncheAl200PerCentoEInRtl() {
    val renderer = FakeRadarMapRenderer()
    val frames = sampleFrames()
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(frames = frames),
      fontScale = 2.0f,
      layoutDirection = LayoutDirection.Rtl,
      viewportWidth = 360.dp,
      viewportHeight = 720.dp,
    )
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertDoesNotExist()

    val visible = RadarRasterLayers.frameLayerId(frames.all[frames.nowIndex])
    compose.runOnUiThread {
      renderer.failCallback?.invoke(FluidMapLoadFailure(FluidMapLoadFailureKind.RasterLayer, "", visible))
    }
    settle()

    // Niente ripiego a tutto schermo: la mappa e la barra del tempo restano, e un'indicazione discreta lo dice.
    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    val timeline = compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed().getUnclippedBoundsInRoot()
    val incomplete = compose.onNodeWithTag(RadarTags.TilesIncomplete).assertIsDisplayed().getUnclippedBoundsInRoot()
    val text = RuntimeEnvironment.getApplication().getString(R.string.radar_tiles_incomplete)
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assert(
      SemanticsMatcher("dice che una parte del radar manca") { node ->
        val desc = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.joinToString(" ") ?: ""
        val words = node.config.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString(" ") { it.text } ?: ""
        text in desc || text in words
      },
    )
    assertTrue("sopra la barra del tempo: ${incomplete.bottom} <= ${timeline.top}", incomplete.bottom <= timeline.top)
    val screen = compose.onRoot().getUnclippedBoundsInRoot()
    assertTrue(
      "dentro lo schermo anche al 200%: ${incomplete.left}..${incomplete.right} su ${screen.right}",
      incomplete.left >= screen.left && incomplete.right <= screen.right,
    )
  }

  @Test
  fun fw15UnaTesseraDellaMappaDiBaseNonPortaAlRipiegoNeAllIndicazione() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer = renderer, dataSource = makeDataSource())

    compose.runOnUiThread { renderer.failCallback?.invoke(FluidMapLoadFailure(FluidMapLoadFailureKind.Tile, "")) }
    settle()

    compose.onNodeWithTag(RadarTags.Unavailable).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TilesIncomplete).assertDoesNotExist()
    compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed()
  }

  @Test
  fun closeButtonInvokesOnBackAndLightThemePropagatesToScene() {
    val renderer = FakeRadarMapRenderer()
    var backClicks = 0
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(),
      themeMode = ThemeMode.LIGHT,
      onBack = { backClicks++ },
    )

    assertFalse(renderer.lastScene!!.dark)
    compose.onNodeWithTag(RadarTags.Close).assertIsDisplayed().performClick()
    settle()
    assertEquals(1, backClicks)
  }

  @Test
  fun rtlPinLandsAtPhysicalScreenCoordinatesAndLargeFontHasNoOverlap() {
    val renderer = FakeRadarMapRenderer()
    val targetX = 120f
    val targetY = 240f
    renderer.controller.screenPointProvider = { _, _ -> PointF(targetX, targetY) }
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    val places = MutableStateFlow(listOf(Place.gps(), firenze))

    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(
        places = places,
        hasLocationPermission = true,
        pointWeather = listOf(PointNow(43.77, 11.25, temperatureC = 21.0, kind = null)),
      ),
      themeMode = ThemeMode.AMOLED,
      fontScale = 2.0f,
      textScale = 1.25f,
      layoutDirection = LayoutDirection.Rtl,
      viewportWidth = 400.dp,
      viewportHeight = 800.dp,
    )

    assertTrue(renderer.lastScene!!.dark)
    val pinBounds = compose.onNodeWithTag(RadarTags.pin("Firenze"))
      .assertIsDisplayed()
      .getUnclippedBoundsInRoot()
    val density = compose.density
    val centerXPx = with(density) { ((pinBounds.left + pinBounds.right) / 2f).toPx() }
    val bottomYPx = with(density) { pinBounds.bottom.toPx() }
    assertTrue("RTL pin centerX=$centerXPx expected near $targetX", abs(centerXPx - targetX) <= 2f)
    assertTrue("RTL pin bottomY=$bottomYPx expected near $targetY", abs(bottomYPx - targetY) <= 2f)

    // Legenda e barra del tempo non si sovrappongono nemmeno a fontScale 200% + textScale 1.25.
    val legendBounds = compose.onNodeWithTag(RadarTags.Legend).assertIsDisplayed().getUnclippedBoundsInRoot()
    val timelineBounds = compose.onNodeWithTag(RadarTags.TimelineBar).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue(
      "Legend bottom (${legendBounds.bottom}) must stay above TimelineBar top (${timelineBounds.top})",
      legendBounds.bottom <= timelineBounds.top,
    )

    compose.onNodeWithTag(RadarTags.LayersButton).performClick()
    settle()
    compose.onNodeWithTag(RadarTags.LayersPopover).assertIsDisplayed()
  }

  private fun sampleReading(at: Long) = dev.pampa.fluidweather.core.weather.radar.RadarReading(
    frameTimeMillis = at,
    frameAgeMin = 2,
    boxKm = 40,
    atPointDbz = 35,
    nearest = null,
    searchedKm = 40.0,
    areaRainingPct = 45,
    maxDbz = 40,
    trend = dev.pampa.fluidweather.core.weather.radar.RadarTrend.STEADY,
    trendDbzPer10Min = 0.0,
    motion = dev.pampa.fluidweather.core.weather.radar.Motion(
      speedKmh = 28.0,
      fromDeg = 270.0,
      towardDeg = 90.0,
      pairsUsed = 3,
      meanPsr = 6.0,
      agreement = true,
      atSearchEdge = false,
      dxPxPer10Min = 4.0,
      dyPxPer10Min = 0.0,
    ),
    eta = dev.pampa.fluidweather.core.weather.radar.Eta(
      arrivesInMin = null,
      expectedDbz = 35,
      endsInMin = 25,
      horizonMin = 60,
    ),
    nowcastAtPoint = emptyList(),
    coverage = 1.0,
    confidence = 0.85,
    notes = emptyList(),
    geographicCoverage = dev.pampa.fluidweather.core.weather.radar.GeographicCoverage.SUPPORTED,
    sampledAtMillis = at + 2 * 60_000L,
    complete = true,
  )

  /** H7 · Guardando Tokyo dal telefono italiano, l'ora della lettura e' quella di Tokyo. */
  @Test
  fun laSondaDiceLOraDelPosto() {
    val renderer = FakeRadarMapRenderer()
    val at = sampleFrames().past.last().timeMillis
    val tokyo = Place(id = 30L, name = "Tokyo", region = null, latitude = 35.68, longitude = 139.69, zoneId = "Asia/Tokyo")
    mountRadar(renderer, makeDataSource(
      places = MutableStateFlow(listOf(Place.gps(), tokyo)),
      selectedId = MutableStateFlow(tokyo.id),
      probeSample = dev.pampa.fluidweather.core.weather.radar.RadarSample.Ok(sampleReading(at)),
    ))
    compose.runOnIdle { renderer.longPressCallback?.invoke(35.68, 139.69) }
    settle()
    val there = TimeFormats.time(at, ZoneId.of("Asia/Tokyo"))
    assertTrue(there != TimeFormats.time(at, ZoneId.systemDefault()))
    compose.onNodeWithText(string(R.string.radar_probe_frame_time, there), substring = true).assertIsDisplayed()
  }

  /** Con la scheda aperta i minuti scorrono con l'ora di RainViewer: la pioggia finisce venticinque minuti dopo il fotogramma. */
  @Test
  fun iMinutiDellaSondaScorronoConLOraDelServizio() {
    val renderer = FakeRadarMapRenderer()
    val at = sampleFrames().past.last().timeMillis
    var now = at + 2 * 60_000L
    mountRadar(renderer, makeDataSource(nowMillis = { now },
      probeSample = dev.pampa.fluidweather.core.weather.radar.RadarSample.Ok(sampleReading(at).copy(sampledAtMillis = now))))
    compose.runOnIdle { renderer.longPressCallback?.invoke(43.77, 11.25) }
    settle()
    compose.onNodeWithText(string(R.string.radar_probe_ends, 23), substring = true).assertIsDisplayed()
    now += 8 * 60_000L
    settle(31_000L)
    compose.onNodeWithText(string(R.string.radar_probe_ends, 15), substring = true).assertIsDisplayed()
  }

  @Test fun allaScadenzaLaSondaNonRipeteLaLetturaDelFotogrammaVecchio() {
    val renderer = FakeRadarMapRenderer()
    val at = sampleFrames().generatedMillis
    var now = at + RadarSafety.MAX_FRAME_AGE_MILLIS - 2_000L
    var calls = 0
    mountRadar(renderer, makeDataSource(nowMillis = { now }, probe = {
      calls++
      RadarSample.Ok(sampleReading(at).copy(atPointDbz = 0))
    }))
    compose.runOnIdle { renderer.longPressCallback?.invoke(0.0, 0.0) }
    settle()
    compose.onNodeWithText(string(R.string.radar_probe_dry)).assertIsDisplayed()
    now += 3_000L
    settle(3_000L)
    compose.onNodeWithText(string(R.string.radar_probe_dry)).assertDoesNotExist()
    compose.onNodeWithText(string(R.string.radar_probe_unavailable)).assertIsDisplayed()
    settle(31_000L)
    assertEquals(2, calls)
  }

  @Test fun allaScadenzaLaSondaPassaAlFotogrammaNuovo() {
    val renderer = FakeRadarMapRenderer()
    val at = sampleFrames().generatedMillis
    var now = at
    var calls = 0
    mountRadar(renderer, makeDataSource(nowMillis = { now }, probe = {
      calls++
      RadarSample.Ok(if (calls == 1) sampleReading(at) else sampleReading(now).copy(atPointDbz = 0))
    }))
    compose.runOnIdle { renderer.longPressCallback?.invoke(0.0, 0.0) }
    settle()
    now += RadarSafety.MAX_FRAME_AGE_MILLIS + 1L
    settle(31_000L)
    assertEquals(2, calls)
    compose.onNodeWithText(string(R.string.radar_probe_dry)).assertIsDisplayed()
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h480dp-mdpi")
  fun colTestoDoppioScorreSoloLaLetturaDellaSonda() {
    val renderer = FakeRadarMapRenderer()
    val at = sampleFrames().generatedMillis
    mountRadar(renderer, makeDataSource(probeSample = RadarSample.Ok(sampleReading(at))),
      fontScale = 2f, viewportWidth = 360.dp, viewportHeight = 480.dp)
    val cursor = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    fun bounds(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
    fun controls() = listOf(RadarTags.Legend, RadarTags.TimelineBar, RadarTags.PlayPause, RadarTags.AttributionChip)
      .map(::bounds) + cursor.assertIsDisplayed().getUnclippedBoundsInRoot()
    val original = controls()
    compose.runOnIdle { renderer.longPressCallback?.invoke(0.0, 0.0) }
    settle(1_200L)
    val close = bounds(RadarTags.ProbeClose)
    assertEquals(48.dp, close.height)
    assertEquals(original, controls())
    assertTrue(bounds(RadarTags.ProbeCard).bottom <= bounds(RadarTags.Legend).top)
    val end = compose.onNodeWithText(string(R.string.radar_probe_confidence, string(R.string.radar_confidence_high)), substring = true)
    val before = end.getUnclippedBoundsInRoot().top
    // A orologio fermo performScrollTo ripete la richiesta senza far avanzare il disegno.
    // Chiediamo una volta di scorrere fino in fondo, poi lasciamo passare i fotogrammi.
    val reading = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
    val range = reading.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
    reading.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, range.maxValue()) }
    settle()
    assertEquals(range.maxValue(), range.value(), 0f)
    assertTrue(end.assertIsDisplayed().getUnclippedBoundsInRoot().top < before)
    assertEquals(close, bounds(RadarTags.ProbeClose))
    assertEquals(original, controls())
    compose.onNodeWithTag(RadarTags.ProbeClose).performClick()
    settle(1_200L)
    compose.onNodeWithTag(RadarTags.ProbeCard).assertDoesNotExist()
  }

  @Test @Config(qualifiers = "it-rIT-w780dp-h340dp-land-mdpi")
  fun inOrizzontaleRestaPostoPerChiudereLaSondaAncheAlDuecentoPerCento() {
    val renderer = FakeRadarMapRenderer()
    mountRadar(renderer, makeDataSource(probeSample = RadarSample.Ok(sampleReading(sampleFrames().generatedMillis))),
      fontScale = 2f, viewportWidth = 780.dp, viewportHeight = 340.dp)
    compose.runOnIdle { renderer.longPressCallback?.invoke(0.0, 0.0) }
    settle(1_200L)
    fun bounds(tag: String) = compose.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertEquals(48.dp, bounds(RadarTags.ProbeClose).height)
    assertEquals(48.dp, bounds(RadarTags.PlayPause).height)
    assertTrue(bounds(RadarTags.Legend).right <= bounds(RadarTags.TimelineBar).left)
    assertTrue(bounds(RadarTags.AttributionChip).height >= 44.dp)
    val cursor = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    assertTrue(cursor.assertIsDisplayed().getUnclippedBoundsInRoot().height >= 48.dp)
  }

  @Test
  fun ilCursoreDiceIntensitaAsciuttoEDatoMancanteDelFotogrammaScelto() {
    val place = Place(1L, "Primo", null, 0.0, 0.0)
    mountRadar(FakeRadarMapRenderer(), makeDataSource(
      places = MutableStateFlow(listOf(place)), selectedId = MutableStateFlow(place.id),
      timelineProfile = listOf(0f, null, 0.5f, 0.8f),
    ))
    val cursor = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    fun heard(frame: Int, expected: String) {
      cursor.performSemanticsAction(SemanticsActions.SetProgress) { it(frame.toFloat()) }
      settle(1_000L)
      val description = cursor.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
      assertTrue(description, description.endsWith(expected))
    }
    heard(0, string(R.string.radar_probe_dry))
    heard(1, string(R.string.radar_probe_unavailable))
    heard(2, string(R.string.radar_intensity_a11y, string(R.string.radar_legend_moderate)))
    heard(3, string(R.string.radar_intensity_a11y, string(R.string.radar_legend_heavy)))
    assertTrue(cursor.fetchSemanticsNode().config[SemanticsProperties.StateDescription].contains(string(R.string.radar_now)))
  }

  @Test
  fun seNonPioveMaiIlCursoreLoDiceAncheSenzaMiniGrafico() {
    val place = Place(1L, "Primo", null, 0.0, 0.0)
    mountRadar(FakeRadarMapRenderer(), makeDataSource(
      places = MutableStateFlow(listOf(place)), selectedId = MutableStateFlow(place.id),
      timelineProfile = List(4) { 0f },
    ))
    compose.onNodeWithTag(RadarTags.IntensityChart).assertDoesNotExist()
    val cursor = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    val description = cursor.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    assertTrue(description, description.contains(string(R.string.radar_probe_dry)))
  }

  @Test
  fun longPressProbePinRainBadgeIntensityChartAndSmoothTransitionWork() {
    val renderer = FakeRadarMapRenderer()
    val firenze = Place(id = 10L, name = "Firenze", region = "Toscana", latitude = 43.77, longitude = 11.25)
    val milano = Place(id = 20L, name = "Milano", region = "Lombardia", latitude = 45.46, longitude = 9.19)
    val places = MutableStateFlow(listOf(Place.gps(), firenze, milano))
    val selectedId = MutableStateFlow(firenze.id)
    val at = sampleFrames().past.last().timeMillis
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(
        places = places,
        selectedId = selectedId,
        pointWeather = listOf(
          PointNow(43.77, 11.25, temperatureC = 19.0, kind = dev.pampa.fluidweather.core.model.WeatherKind.RAIN),
          PointNow(45.46, 9.19, temperatureC = 22.0, kind = dev.pampa.fluidweather.core.model.WeatherKind.CLEAR),
        ),
        probeSample = dev.pampa.fluidweather.core.weather.radar.RadarSample.Ok(sampleReading(at)),
        timelineProfile = listOf(0.1f, null, 0.8f, 0.5f),
      ),
    )

    // Riproduzione attiva -> dissolvenza «sosta e fusione» attiva.
    assertTrue(renderer.lastScene!!.smoothTransition)
    // Mini-grafico intensita' sotto lo scrubber visibile (anche con fotogramma mancante null).
    compose.onNodeWithTag(RadarTags.IntensityChart).assertIsDisplayed()
    // Badge pioggia solo sul pin dove piove (Firenze), assente su Milano serena, con descrizione TalkBack.
    compose.onNodeWithTag(RadarTags.pinRainBadge("Firenze"), useUnmergedTree = true).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.pinRainBadge("Milano"), useUnmergedTree = true).assertDoesNotExist()
    val rainWord = RuntimeEnvironment.getApplication().getString(dev.pampa.fluidweather.core.model.WeatherKind.RAIN.labelRes()!!)
    compose.onNodeWithTag(RadarTags.pin("Firenze")).assert(
      SemanticsMatcher("merged pin includes precipitation label") { node ->
        val cd = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
        cd.any { it.contains(rainWord, ignoreCase = true) }
      },
    )

    // Pausa -> taglio 0 ms (niente blur).
    compose.onNodeWithTag(RadarTags.PlayPause).performClick()
    settle()
    assertFalse(renderer.lastScene!!.smoothTransition)

    // Pressione lunga sulla mappa -> apre la scheda sonda con dBZ e confidenza localizzata, si chiude con X.
    compose.runOnIdle { renderer.longPressCallback?.invoke(43.77, 11.25) }
    settle()
    compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
    val expectedConfidence = RuntimeEnvironment.getApplication().getString(
      R.string.radar_probe_confidence,
      RuntimeEnvironment.getApplication().getString(R.string.radar_confidence_high),
    )
    compose.onNodeWithText(expectedConfidence, substring = true).assertIsDisplayed()
    compose.onNodeWithTag(RadarTags.ProbeClose).assertIsDisplayed().performClick()
    settle()
    compose.onNodeWithTag(RadarTags.ProbeCard).assertDoesNotExist()
  }

  @Test
  fun probeUnavailableUsesLocalizedCopyAndNeverLeaksInternalReason() {
    val renderer = FakeRadarMapRenderer()
    val leakedInternal = "fuori copertura geografica radar debug interno"
    mountRadar(
      renderer = renderer,
      dataSource = makeDataSource(
        probeSample = dev.pampa.fluidweather.core.weather.radar.RadarSample.Unavailable(
          reason = leakedInternal,
          geographicCoverage = dev.pampa.fluidweather.core.weather.radar.GeographicCoverage.OUTSIDE,
        ),
      ),
    )
    compose.runOnIdle { renderer.longPressCallback?.invoke(75.0, 20.0) }
    settle()
    compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
    val outsideLabel = RuntimeEnvironment.getApplication().getString(R.string.radar_probe_outside_coverage)
    compose.onNodeWithText(outsideLabel).assertIsDisplayed()
    compose.onNodeWithText(leakedInternal).assertDoesNotExist()
  }

  /**
   * Scelta di Alessio (2026-12-17): sul radar niente arriva dal niente. La scheda della sonda nasce dal vetro vicino e ci
   * rientra, la legenda e il nome dell'altro livello sono lo stesso vetro, e la barra del tempo non si muove.
   */
  @Test
  @Config(sdk = [35])
  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  fun iVetriInBassoNasconoUnoDallAltroELaBarraDelTempoRestaFerma() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    try {
      val renderer = FakeRadarMapRenderer()
      val owmKey = MutableStateFlow<String?>("test-owm-key")
      val sample = sampleFrames()
      var now = sample.generatedMillis
      mountRadar(renderer = renderer, dataSource = makeDataSource(frames = sample, owmKey = owmKey, nowMillis = { now }))
      fun journey() = FluidGlassContainerDiagnostics.lastJourney
      val born = mutableSetOf<Any?>()
      fun frames(ms: Long) = repeat((ms / 16).toInt()) {
        compose.mainClock.advanceTimeBy(16)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        journey().filter { it.change == "BornFromNeighbour" }.mapTo(born) { it.toId }
      }
      frames(1_200)
      assertEquals(
        "in basso a riposo solo la legenda e la barra del tempo: fonti e contenuto della barra non sono pezzi",
        setOf(RadarGlass.Legend, RadarGlass.Timeline),
        FluidGlassContainerDiagnostics.lastRest.map { it.id }.toSet(),
      )
      val still = compose.onNodeWithTag(RadarTags.TimelineBar).getUnclippedBoundsInRoot()

      // Il contenitore e' grande quanto la mappa: cosi' la colonna puo' crescere verso l'alto senza spostarne l'origine.
      assertEquals(still.top.value,
        FluidGlassContainerDiagnostics.lastRest.single { it.id == RadarGlass.Timeline }.bounds.top / compose.density.density, 1f)

      compose.runOnIdle { renderer.longPressCallback?.invoke(43.77, 11.25) }
      frames(64)
      assertTrue("${journey()}", journey().any { it.toId == RadarGlass.Probe && it.change == "BornFromNeighbour" })
      frames(1_200)
      compose.onNodeWithTag(RadarTags.ProbeCard).assertIsDisplayed()
      assertEquals(still, compose.onNodeWithTag(RadarTags.TimelineBar).getUnclippedBoundsInRoot())

      compose.onNodeWithTag(RadarTags.ProbeClose).performClick()
      frames(64)
      assertTrue("${journey()}", journey().any { it.fromId == RadarGlass.Probe && it.change == "MergeIntoNeighbour" })
      frames(1_200)
      compose.onNodeWithTag(RadarTags.ProbeCard).assertDoesNotExist()

      val visible = RadarRasterLayers.frameLayerId(sample.all[sample.nowIndex])
      compose.runOnIdle {
        renderer.failCallback?.invoke(FluidMapLoadFailure(FluidMapLoadFailureKind.RasterLayer, "", visible))
      }
      frames(64)
      assertTrue("${journey()}", journey().any { it.toId == RadarGlass.Note && it.change == "BornFromNeighbour" })
      frames(1_200)

      // «Riprova» e il suo perche' nascono dai vetri accanto e ci rientrano (D-13).
      now = sample.past.last().timeMillis + 3 * 3_600_000L
      compose.mainClock.advanceTimeBy(53_000)
      frames(4_000)
      compose.onNodeWithTag(RadarTags.Retry).assertIsDisplayed()
      assertTrue("$born", born.containsAll(setOf(RadarGlass.Trouble, RadarGlass.Retry)))
      now = sample.past.last().timeMillis
      compose.onNodeWithTag(RadarTags.Retry).performClick()
      frames(64)
      assertTrue("${journey()}", journey().any { it.fromId == RadarGlass.Retry && it.change == "MergeIntoNeighbour" })
      frames(1_200)
      compose.onNodeWithTag(RadarTags.Retry).assertDoesNotExist()

      compose.onNodeWithTag(RadarTags.LayersButton).performClick()
      frames(1_200)
      compose.onNodeWithTag(RadarTags.layerOption(RadarLayer.TEMPERATURE)).performClick()
      frames(64)
      assertTrue(
        "${journey()}",
        journey().any { it.fromId == RadarGlass.Legend && it.toId == RadarGlass.Legend && it.change == "Matched" },
      )
      assertEquals("ordine dei modificatori", 0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
    } finally {
      FluidGlassDiagnostics.resetForTesting()
      FluidGlassContainerDiagnostics.resetForTesting()
    }
  }
}
