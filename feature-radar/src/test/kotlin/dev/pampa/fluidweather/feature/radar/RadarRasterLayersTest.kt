package dev.pampa.fluidweather.feature.radar

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.map.FluidGeoPoint
import dev.antigravity.fluidengine.map.FluidMapCamera
import dev.antigravity.fluidengine.map.FluidMapState
import dev.antigravity.fluidengine.map.FluidMapProjector
import dev.antigravity.fluidengine.map.FluidMapRasterPlacement
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.radar.DpcRadarClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Ondata 2c-1 · FW-02 · La scena del radar diventa gli strati raster di `engine-map`: la finestra dei fotogrammi montati,
 * un solo fotogramma in vista, «sosta e fusione», le fonti RainViewer / DPC / OpenWeatherMap sotto le scritte, gli id
 * stabili fra un elenco e il successivo. E la camera che centra fra i tasti e la barra del tempo.
 */
class RadarRasterLayersTest {

  private val base = 1_788_330_000_000L

  private fun rainViewer(past: Int = 13, nowcast: Int = 0): RadarFrames = RadarFrames(
    host = "https://tilecache.rainviewer.com",
    generatedMillis = base,
    past = (0 until past).map { RadarFrame(base + it * 600_000L, "/v2/radar/p$it") },
    nowcast = (0 until nowcast).map { RadarFrame(base + (past + it) * 600_000L, "/v2/radar/n$it") },
  )

  private fun dpc(count: Int = 12): RadarFrames = RadarFrames(
    host = DpcRadarClient.WMS_BASE_URL,
    generatedMillis = base,
    past = (0 until count).map { RadarFrame(base + it * 300_000L, "2026-12-09T10:${(it * 5).toString().padStart(2, '0')}:00Z") },
    nowcast = emptyList(),
    cadenceMillis = DpcRadarClient.CADENCE_MILLIS,
    sourceAttribution = DpcRadarClient.ATTRIBUTION,
    tileScheme = RadarTileScheme.DPC_WMS,
  )

  /**
   * Fase 8 · 429 · Aggiornata: la finestra non e' piu' fissa (uno dietro e due avanti, montati subito). Il ritmo
   * ([RadarFramePacer]) sceglie il prossimo fotogramma pronto e quello da preparare; qui si monta solo quello che dice.
   */
  @Test
  fun `in riproduzione si montano quello in vista, quello appena lasciato, il prossimo pronto e quello in preparazione`() {
    // All'apertura, senza altro di pronto: solo il fotogramma in vista.
    assertEquals(listOf(5), RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = true))
    assertEquals(
      listOf(4, 5, 6, 9),
      RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = true, previous = 4, ahead = 6, preparing = 9),
    )
    // Dopo l'ultimo si ricomincia dal primo della corsa pronta: quello appena lasciato e' l'ultimo, non il precedente.
    assertEquals(
      listOf(9, 10, 12),
      RadarRasterLayers.mountedFrameIndices(shown = 9, count = 13, playing = true, previous = 12, ahead = 10),
    )
    // Doppioni e indici fuori elenco si tolgono; l'indice in vista si ferma ai bordi invece di lanciare.
    assertEquals(
      listOf(11, 12),
      RadarRasterLayers.mountedFrameIndices(shown = 40, count = 13, playing = true, previous = 11, ahead = 12, preparing = 99),
    )
    assertEquals(listOf(0), RadarRasterLayers.mountedFrameIndices(shown = 0, count = 1, playing = true, ahead = 0))
    assertEquals(emptyList<Int>(), RadarRasterLayers.mountedFrameIndices(shown = 0, count = 0, playing = true))
  }

  @Test
  fun `a ogni passo della riproduzione si aggiunge uno strato e se ne toglie uno, gli altri restano`() {
    val count = 13
    fun mounted(shown: Int) = RadarRasterLayers.mountedFrameIndices(
      shown, count, playing = true, previous = Math.floorMod(shown - 1, count), ahead = (shown + 1) % count,
    ).toSet()
    for (shown in 0 until count) {
      val before = mounted(shown)
      val after = mounted((shown + 1) % count)
      assertEquals("passo $shown", 1, (after - before).size)
      assertEquals("passo $shown", 1, (before - after).size)
      // Il fotogramma che sta per arrivare e' gia' montato prima del passo.
      assertTrue((shown + 1) % count in before)
    }
  }

  @Test
  fun `le tessere RainViewer sono da 512 col tetto al 7, quelle del DPC e di OpenWeatherMap da 256`() {
    val frames = rainViewer()
    val layer = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 5)).single()
    assertEquals(512, layer.tileSize)
    assertEquals(RadarFrames.MAX_ZOOM, layer.maxZoom)
    assertEquals(7, layer.maxZoom)
    assertTrue(layer.tiles.single(), "/512/{z}/{x}/{y}/" in layer.tiles.single())
    assertEquals(listOf(frames.tileTemplate(frames.all[5], size = 512)), layer.tiles)

    // Il WMS del DPC (GeoWebCache) serve solo la sua griglia da 256: 512 risponde 400.
    val wms = RadarRasterLayers.of(RadarMapScene(frames = dpc(), frameIndex = 3)).single()
    assertEquals(256, wms.tileSize)
    assertTrue(wms.tiles.single(), "WIDTH=256&HEIGHT=256" in wms.tiles.single())
    assertEquals(RadarRasterLayers.DPC_MAX_ZOOM, wms.maxZoom)

    // OpenWeatherMap serve solo immagini da 256: Fase 8 · 429 · revisione, si dichiarano da 512 (MapLibre le stende sul
    // doppio, i campi lisci di temperatura e vento non perdono niente di leggibile) e ne servono da meta' a un quarto.
    val owm = RadarRasterLayers.of(
      RadarMapScene(precipitation = false, owmTemplate = RadarMapCatalog.owmTemplate("temp_new", "k")),
    ).single()
    assertEquals(512, owm.tileSize)
    assertEquals(RadarMapCatalog.OWM_MAX_ZOOM.toInt(), owm.maxZoom)
  }

  @Test
  fun `in pausa si monta anche il fotogramma scelto che si sta caricando, e con la camera in moto solo quello in vista`() {
    assertEquals(listOf(5, 9), RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = false, pending = 9))
    assertEquals(
      listOf(5),
      RadarRasterLayers.mountedFrameIndices(
        shown = 5, count = 13, playing = true, previous = 4, ahead = 6, preparing = 7, pending = 9, moving = true,
      ),
    )
    val frames = rainViewer()
    val scene = RadarMapScene(
      frames = frames, frameIndex = 5, playing = false, pendingFrameIndex = 0,
    )
    assertEquals(listOf(0, 5), RadarRasterLayers.mountedFrameIndices(scene))
    val layers = RadarRasterLayers.of(scene)
    // Quello in caricamento e' nascosto: si vede l'ultimo pronto.
    assertEquals(listOf(0f, 0.85f), layers.map { it.opacity })
    assertEquals(listOf(5), RadarRasterLayers.mountedFrameIndices(scene.copy(cameraMoving = true)))
  }

  @Test
  fun `un fotogramma ripreparato dopo una tessera persa ha un nome nuovo, e la nota lo riconosce`() {
    val frames = rainViewer()
    val frame = frames.all[9]
    assertEquals("radar-frame-${frame.timeMillis}", RadarRasterLayers.frameLayerId(frame))
    assertEquals("radar-frame-${frame.timeMillis}-r2", RadarRasterLayers.frameLayerId(frame, generation = 2))
    val scene = RadarMapScene(
      frames = frames, frameIndex = 9, layerGenerations = mapOf(frame.timeMillis to 1),
    )
    assertEquals(listOf("radar-frame-${frame.timeMillis}-r1"), RadarRasterLayers.of(scene).map { it.id })
    assertEquals(9, RadarRasterLayers.frameIndexOf(frames, "radar-frame-${frame.timeMillis}-r1"))
    assertEquals(1, RadarRasterLayers.generationOf("radar-frame-${frame.timeMillis}-r1"))
    assertEquals(0, RadarRasterLayers.generationOf("radar-frame-${frame.timeMillis}"))
    assertTrue(RadarRasterLayers.incomplete(scene, setOf("radar-frame-${frame.timeMillis}-r1")))
    assertTrue(RadarRasterLayers.incomplete(scene, setOf("radar-frame-${frame.timeMillis}")))
    assertFalse(RadarRasterLayers.incomplete(scene, setOf("radar-frame-${frame.timeMillis}9")))
    assertEquals(null, RadarRasterLayers.frameIndexOf(frames, RadarRasterLayers.OWM_LAYER_ID))
  }

  @Test
  fun `in riproduzione un solo fotogramma in vista con la dissolvenza da 110 ms, sotto le scritte, coi crediti RainViewer`() {
    val frames = rainViewer()
    val layers = RadarRasterLayers.of(
      RadarMapScene(
        frames = frames, frameIndex = 5, playing = true, smoothTransition = true,
        previousFrameIndex = 4, aheadFrameIndex = 6, preparingFrameIndex = 7,
      ),
    )
    assertEquals(listOf(4, 5, 6, 7).map { RadarRasterLayers.frameLayerId(frames.all[it]) }, layers.map { it.id })
    assertEquals(listOf(0f, 0.85f, 0f, 0f), layers.map { it.opacity })
    assertTrue(layers.all { it.fadeDurationMillis == RadarMapCatalog.BLEND_MILLIS })
    assertTrue(layers.all { it.placement == FluidMapRasterPlacement.BelowLabels })
    assertTrue(layers.all { it.attribution == RainViewerClient.ATTRIBUTION })
    // Fase 8 · 429: tessere da 512 (da meta' a meno di un terzo delle richieste), sempre col tetto al 7 di RainViewer.
    assertTrue(layers.all { it.maxZoom == RadarFrames.MAX_ZOOM && it.tileSize == 512 })
    assertEquals(listOf(frames.tileTemplate(frames.all[5], size = 512)), layers[1].tiles)
  }

  @Test
  fun `nello scrub e con movimento ridotto il cambio e' un taglio netto`() {
    val layers = RadarRasterLayers.of(RadarMapScene(frames = rainViewer(), frameIndex = 2, smoothTransition = false))
    assertTrue(layers.isNotEmpty())
    assertTrue(layers.all { it.fadeDurationMillis == 0L })
  }

  @Test
  fun `un elenco ricaricato tiene gli id e le tessere dei fotogrammi rimasti`() {
    val first = rainViewer()
    // Dieci minuti dopo: un fotogramma esce in testa, uno nuovo entra in coda.
    val reloaded = RadarFrames(
      host = first.host,
      generatedMillis = base + 600_000L,
      past = first.past.drop(1) + RadarFrame(base + 13 * 600_000L, "/v2/radar/p13"),
      nowcast = emptyList(),
    )
    val before = RadarRasterLayers.of(
      RadarMapScene(
        frames = first, frameIndex = 6, playing = true, smoothTransition = true, previousFrameIndex = 5, aheadFrameIndex = 7,
      ),
    )
    // Lo stesso istante in vista dopo la ricarica: l'indice e' scivolato di uno.
    val after = RadarRasterLayers.of(
      RadarMapScene(
        frames = reloaded, frameIndex = 5, playing = true, smoothTransition = true, previousFrameIndex = 4, aheadFrameIndex = 6,
      ),
    )
    assertEquals(3, after.size)
    assertEquals(before.map { it.id }, after.map { it.id })
    assertEquals(before.map { it.tiles }, after.map { it.tiles })
  }

  @Test
  fun `i fotogrammi del DPC usano il WMS col riquadro lasciato a MapLibre e i crediti della Protezione Civile`() {
    val frames = dpc()
    val layers = RadarRasterLayers.of(
      RadarMapScene(
        frames = frames, frameIndex = 11, playing = true, smoothTransition = true,
        previousFrameIndex = 10, aheadFrameIndex = 0, preparingFrameIndex = 9,
      ),
    )
    assertEquals(4, layers.size)
    val shown = layers.single { it.opacity > 0f }
    val tiles = shown.tiles.single()
    assertTrue(tiles, tiles.startsWith(DpcRadarClient.WMS_BASE_URL))
    assertTrue(tiles, "BBOX={bbox-epsg-3857}" in tiles)
    assertTrue(tiles, "TIME=${frames.all[11].path}" in tiles)
    assertTrue(layers.all { it.attribution == DpcRadarClient.ATTRIBUTION && it.maxZoom == RadarRasterLayers.DPC_MAX_ZOOM })
  }

  @Test
  fun `con un livello OpenWeatherMap resta solo il suo strato, e la chiave non finisce ne' nell'id ne' nei crediti`() {
    val template = RadarMapCatalog.owmTemplate("temp_new", "chiave-segreta")
    val layers = RadarRasterLayers.of(
      RadarMapScene(frames = rainViewer(), frameIndex = 3, precipitation = false, owmTemplate = template),
    )
    assertEquals(1, layers.size)
    val owm = layers.single()
    assertEquals(RadarRasterLayers.OWM_LAYER_ID, owm.id)
    assertEquals(listOf(template), owm.tiles)
    assertEquals(RadarMapCatalog.OWM_OPACITY, owm.opacity)
    assertEquals(RadarMapCatalog.OWM_MAX_ZOOM.toInt(), owm.maxZoom)
    assertEquals(FluidMapRasterPlacement.BelowLabels, owm.placement)
    assertFalse("chiave-segreta" in owm.id)
    assertFalse("chiave-segreta" in owm.attribution.orEmpty())
  }

  @Test
  fun `in pausa e nello scrub resta montato solo il fotogramma in vista`() {
    assertEquals(listOf(5), RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = false))
    assertEquals(listOf(12), RadarRasterLayers.mountedFrameIndices(shown = 40, count = 13, playing = false))
    // Anche se il ritmo avesse ancora un fotogramma avanti o in preparazione: in pausa non si scarica altro.
    assertEquals(
      listOf(5),
      RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = false, previous = 4, ahead = 6, preparing = 7),
    )
    val frames = rainViewer()
    val paused = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 5, playing = false, smoothTransition = false))
    assertEquals(listOf(RadarRasterLayers.frameLayerId(frames.all[5])), paused.map { it.id })
    assertEquals(0.85f, paused.single().opacity)
    assertEquals(0L, paused.single().fadeDurationMillis)
  }

  @Test
  fun `in riproduzione senza dissolvenza si tengono il prossimo e quello in preparazione ma non quello dietro`() {
    assertEquals(
      listOf(5, 6, 7),
      RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = true, fading = false, previous = 4, ahead = 6, preparing = 7),
    )
    assertEquals(
      listOf(0, 12),
      RadarRasterLayers.mountedFrameIndices(shown = 12, count = 13, playing = true, fading = false, previous = 11, ahead = 0),
    )
    // Movimento ridotto: si riproduce senza dissolvenza.
    val frames = rainViewer()
    val reduced = RadarRasterLayers.of(
      RadarMapScene(
        frames = frames, frameIndex = 5, playing = true, smoothTransition = false,
        previousFrameIndex = 4, aheadFrameIndex = 6, preparingFrameIndex = 7,
      ),
    )
    assertEquals(listOf(5, 6, 7).map { RadarRasterLayers.frameLayerId(frames.all[it]) }, reduced.map { it.id })
    assertTrue(reduced.all { it.fadeDurationMillis == 0L })
  }

  @Test
  fun `un indirizzo di tessere non valido salta lo strato invece di chiudere l'app`() {
    // Un host RainViewer vuoto: l'indirizzo non ha schema, l'engine lo rifiuterebbe alla costruzione.
    val noHost = RadarFrames(host = "", generatedMillis = base, past = rainViewer().past, nowcast = emptyList())
    assertTrue(RadarRasterLayers.of(RadarMapScene(frames = noHost, frameIndex = 3, playing = true)).isEmpty())
    // Uno schema senza host.
    val emptyHost = RadarFrames(host = "https://", generatedMillis = base, past = rainViewer().past, nowcast = emptyList())
    assertTrue(RadarRasterLayers.of(RadarMapScene(frames = emptyHost, frameIndex = 3)).isEmpty())
    // Un indirizzo OWM rotto a mano (uno spazio dentro) non passa, e nemmeno lancia.
    val broken = "https://tile.openweathermap.org/map/temp_new/{z}/{x}/{y}.png?appid=ab cd"
    assertTrue(RadarRasterLayers.of(RadarMapScene(precipitation = false, owmTemplate = broken)).isEmpty())
  }

  @Test
  fun `con una chiave OWM con uno spazio lo strato nasce, con la chiave codificata`() {
    val template = RadarMapCatalog.owmTemplate("temp_new", "ab cd")
    val layers = RadarRasterLayers.of(RadarMapScene(frames = rainViewer(), precipitation = false, owmTemplate = template))
    assertEquals(1, layers.size)
    assertTrue(layers.single().tiles.single().endsWith("appid=ab%20cd"))
  }

  @Test
  fun `senza fotogrammi ne' livelli la mappa resta senza strati`() {
    assertTrue(RadarRasterLayers.of(RadarMapScene(frames = null)).isEmpty())
    assertTrue(RadarRasterLayers.of(RadarMapScene(frames = rainViewer(), precipitation = false)).isEmpty())
  }

  @Test
  fun `gli id degli strati non si pestano fra fotogrammi e OpenWeatherMap`() {
    val frames = rainViewer(past = 13, nowcast = 3)
    val ids = frames.all.map(RadarRasterLayers::frameLayerId) + RadarRasterLayers.OWM_LAYER_ID
    assertEquals(ids.size, ids.toSet().size)
  }

  @Test
  fun `la camera centra il punto fra i tasti in alto e la barra del tempo in basso`() {
    val target = FluidGeoPoint(43.77, 11.25)
    val width = 1080
    val height = 2200
    val density = 2.75f
    val top = 200
    val bottom = 700
    val state = FluidMapState(FluidMapCamera(target, 6.0))
    state.reportViewport(IntSize(width, height), density)
    state.topObscured = (top / density).dp
    state.bottomObscured = (bottom / density).dp
    val camera = RadarCamera.centered(state, state.camera)
    val at = FluidMapProjector(camera, width.toFloat(), height.toFloat(), density).toScreen(target)
    val expectedY = top + (height - top - bottom) / 2f
    assertTrue("x=${at.x}", abs(at.x - width / 2f) < 0.5f)
    assertTrue("y=${at.y} atteso $expectedY", abs(at.y - expectedY) < 0.5f)
    assertEquals(6.0, camera.zoom, 0.0)
    assertEquals(0.0, camera.bearing, 0.0)
  }

  @Test
  fun `senza fasce o senza misure la camera guarda il punto`() {
    val target = FluidGeoPoint(45.46, 9.19)
    val state = FluidMapState(FluidMapCamera(target, 7.0))
    state.topObscured = 150.dp
    state.bottomObscured = 150.dp
    state.reportViewport(IntSize(1000, 2000), 2f)
    val even = RadarCamera.centered(state, state.camera)
    assertEquals(target.latitude, even.center.latitude, 1e-9)
    assertEquals(target.longitude, even.center.longitude, 1e-9)
    state.reportViewport(IntSize.Zero, 2f)
    state.bottomObscured = 250.dp
    val unmeasured = RadarCamera.centered(state, state.camera)
    assertEquals(target, unmeasured.center)
  }

  @Test
  fun `una tessera persa dice che il radar e' incompleto solo per gli strati della scena in vista`() {
    val frames = rainViewer(past = 13, nowcast = 2)
    val scene = RadarMapScene(frames = frames, frameIndex = 3, precipitation = true, playing = false)
    val frameId = RadarRasterLayers.frameLayerId(frames.all[9])
    assertFalse(RadarRasterLayers.incomplete(scene, emptySet()))
    // Un fotogramma dell'elenco che non si e' caricato del tutto, anche se ora non e' quello in vista: niente lampeggi
    // a ogni passo della riproduzione, l'indicazione resta finche' l'elenco e' questo.
    assertTrue(RadarRasterLayers.incomplete(scene, setOf(frameId)))
    // Un fotogramma di un elenco di prima non conta piu'.
    assertFalse(RadarRasterLayers.incomplete(scene, setOf("radar-frame-1")))
    assertFalse("lo strato OWM non e' in vista", RadarRasterLayers.incomplete(scene, setOf(RadarRasterLayers.OWM_LAYER_ID)))

    val owm = RadarMapScene(
      frames = frames,
      precipitation = false,
      owmTemplate = "https://tile.openweathermap.org/map/temp_new/{z}/{x}/{y}.png?appid=chiave",
    )
    assertTrue(RadarRasterLayers.incomplete(owm, setOf(RadarRasterLayers.OWM_LAYER_ID)))
    assertFalse("i fotogrammi non sono in vista con OWM", RadarRasterLayers.incomplete(owm, setOf(frameId)))
    assertFalse(RadarRasterLayers.incomplete(owm.copy(owmTemplate = null), setOf(RadarRasterLayers.OWM_LAYER_ID)))
    assertFalse(RadarRasterLayers.incomplete(scene.copy(frames = null), setOf(frameId)))
  }
}
