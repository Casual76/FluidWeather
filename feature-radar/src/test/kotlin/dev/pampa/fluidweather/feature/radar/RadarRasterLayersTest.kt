package dev.pampa.fluidweather.feature.radar

import dev.antigravity.fluidengine.map.FluidGeoPoint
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

  @Test
  fun `la finestra monta il fotogramma in vista, uno dietro e due avanti, in giro e senza doppioni`() {
    assertEquals(listOf(4, 5, 6, 7), RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = true))
    // All'inizio il fotogramma dietro e' l'ultimo; alla fine i due avanti ricominciano dal primo.
    assertEquals(listOf(0, 1, 2, 12), RadarRasterLayers.mountedFrameIndices(shown = 0, count = 13, playing = true))
    assertEquals(listOf(0, 1, 11, 12), RadarRasterLayers.mountedFrameIndices(shown = 12, count = 13, playing = true))
    // Pochi fotogrammi: ognuno una volta sola.
    assertEquals(listOf(0, 1, 2), RadarRasterLayers.mountedFrameIndices(shown = 1, count = 3, playing = true))
    assertEquals(listOf(0), RadarRasterLayers.mountedFrameIndices(shown = 0, count = 1, playing = true))
    assertEquals(emptyList<Int>(), RadarRasterLayers.mountedFrameIndices(shown = 0, count = 0, playing = true))
    // Un indice fuori dall'elenco si ferma ai bordi invece di lanciare.
    assertEquals(listOf(0, 1, 11, 12), RadarRasterLayers.mountedFrameIndices(shown = 40, count = 13, playing = true))
  }

  @Test
  fun `a ogni passo della riproduzione si aggiunge uno strato e se ne toglie uno, gli altri restano`() {
    val count = 13
    for (shown in 0 until count) {
      val before = RadarRasterLayers.mountedFrameIndices(shown, count, playing = true).toSet()
      val after = RadarRasterLayers.mountedFrameIndices((shown + 1) % count, count, playing = true).toSet()
      assertEquals("passo $shown", 1, (after - before).size)
      assertEquals("passo $shown", 1, (before - after).size)
      // Il fotogramma che sta per arrivare e' gia' montato prima del passo.
      assertTrue((shown + 1) % count in before)
    }
  }

  @Test
  fun `in riproduzione un solo fotogramma in vista con la dissolvenza da 110 ms, sotto le scritte, coi crediti RainViewer`() {
    val frames = rainViewer()
    val layers = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 5, playing = true, smoothTransition = true))
    assertEquals(listOf(4, 5, 6, 7).map { RadarRasterLayers.frameLayerId(frames.all[it]) }, layers.map { it.id })
    assertEquals(listOf(0f, 0.85f, 0f, 0f), layers.map { it.opacity })
    assertTrue(layers.all { it.fadeDurationMillis == RadarMapCatalog.BLEND_MILLIS })
    assertTrue(layers.all { it.placement == FluidMapRasterPlacement.BelowLabels })
    assertTrue(layers.all { it.attribution == RainViewerClient.ATTRIBUTION })
    assertTrue(layers.all { it.maxZoom == RadarFrames.MAX_ZOOM && it.tileSize == 256 })
    assertEquals(listOf(frames.tileTemplate(frames.all[5])), layers[1].tiles)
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
    val before = RadarRasterLayers.of(RadarMapScene(frames = first, frameIndex = 6, playing = true))
    // Lo stesso istante in vista dopo la ricarica: l'indice e' scivolato di uno.
    val after = RadarRasterLayers.of(RadarMapScene(frames = reloaded, frameIndex = 5, playing = true))
    assertEquals(before.map { it.id }, after.map { it.id })
    assertEquals(before.map { it.tiles }, after.map { it.tiles })
  }

  @Test
  fun `i fotogrammi del DPC usano il WMS col riquadro lasciato a MapLibre e i crediti della Protezione Civile`() {
    val frames = dpc()
    val layers = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 11, playing = true, smoothTransition = true))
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
    val frames = rainViewer()
    val paused = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 5, playing = false, smoothTransition = false))
    assertEquals(listOf(RadarRasterLayers.frameLayerId(frames.all[5])), paused.map { it.id })
    assertEquals(0.85f, paused.single().opacity)
    assertEquals(0L, paused.single().fadeDurationMillis)
  }

  @Test
  fun `in riproduzione senza dissolvenza si preparano i due successivi ma non si tiene quello dietro`() {
    assertEquals(listOf(5, 6, 7), RadarRasterLayers.mountedFrameIndices(shown = 5, count = 13, playing = true, fading = false))
    assertEquals(listOf(0, 1, 12), RadarRasterLayers.mountedFrameIndices(shown = 12, count = 13, playing = true, fading = false))
    // Movimento ridotto: si riproduce senza dissolvenza.
    val frames = rainViewer()
    val reduced = RadarRasterLayers.of(RadarMapScene(frames = frames, frameIndex = 5, playing = true, smoothTransition = false))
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
    val camera = RadarCamera.centered(target, zoom = 6.0, widthPx = width, heightPx = height, density = density, topPx = top, bottomPx = bottom)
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
    val even = RadarCamera.centered(target, 7.0, 1000, 2000, 2f, topPx = 300, bottomPx = 300)
    assertEquals(target.latitude, even.center.latitude, 1e-9)
    assertEquals(target.longitude, even.center.longitude, 1e-9)
    val unmeasured = RadarCamera.centered(target, 7.0, 0, 0, 2f, topPx = 100, bottomPx = 500)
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
