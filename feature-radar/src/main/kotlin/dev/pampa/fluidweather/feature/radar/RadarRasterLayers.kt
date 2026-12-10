package dev.pampa.fluidweather.feature.radar

import dev.antigravity.fluidengine.map.FluidMapRasterLayer
import dev.antigravity.fluidengine.map.FluidMapRasterPlacement
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import dev.pampa.fluidweather.core.weather.radar.DpcRadarClient

/**
 * Ondata 2c-1 · FW-02 · Gli strati raster del radar per `engine-map`: la scena decisa dalla schermata ([RadarMapScene])
 * diventa la lista di [FluidMapRasterLayer] che la mappa tiene allineata da sola (opacita' e dissolvenza sul posto, la
 * sorgente rifatta solo quando cambiano le tessere, gli strati rimessi a ogni stile nuovo). Pura: niente Android, niente
 * MapLibre, provata sul computer.
 *
 * **La finestra dei fotogrammi.** Con MapLibre uno strato a opacita' 0 resta disegnato a un millesimo e ne arrivano le
 * tessere (FW-02): ogni strato montato scarica le sue tessere a ogni apertura, spostamento e zoom. Il radar di prima, con
 * l'opacita' a zero vera, non scaricava i fotogrammi nascosti. Per restare vicini a quel patto col servizio:
 * - **in pausa e nello scrub** resta montato solo il fotogramma in vista: le tessere arrivano per il fotogramma scelto,
 *   come prima;
 * - **in riproduzione** si preparano anche i due successivi (pronti prima di arrivarci: il passo dura 450 ms, l'ultimo
 *   1.500) e, solo con la dissolvenza, resta quello appena lasciato, finche' sfuma.
 * Tre strati nascosti al piu', e solo mentre la timeline scorre: le richieste vanno misurate sul telefono (RainViewer
 * risponde con la cache HTTP, il WMS del DPC no).
 *
 * **Gli indirizzi.** L'engine rifiuta alla costruzione un indirizzo che MapLibre non saprebbe aprire (uno spazio, un host
 * vuoto). Uno strato cosi' si salta: il radar perde quel fotogramma, mai l'app.
 *
 * **«Sosta e fusione» (Ondata 1a).** In riproduzione la dissolvenza e' di [RadarMapCatalog.BLEND_MILLIS] (110 ms), nello
 * scrub col dito o con movimento ridotto e' un taglio netto: `fadeDurationMillis` dell'engine vale sia per il cambio di
 * opacita' sia per le tessere che arrivano.
 *
 * **Le fonti.** RainViewer (tessere XYZ), DPC (WMS EPSG:3857 col segnaposto `{bbox-epsg-3857}` che MapLibre riempie da
 * se') e OpenWeatherMap per temperatura e vento, sempre sotto le scritte della mappa ([FluidMapRasterPlacement.BelowLabels]).
 */
internal object RadarRasterLayers {

  /** Quanti fotogrammi restano montati dietro a quello in vista: la sua dissolvenza in uscita. */
  const val KEEP_BEHIND: Int = 1

  /** Quanti fotogrammi si preparano davanti a quello in vista. */
  const val PREFETCH_AHEAD: Int = 2

  /** L'id dello strato OpenWeatherMap: uno solo, il livello scelto cambia le sue tessere. */
  const val OWM_LAYER_ID: String = "radar-owm"

  /**
   * I crediti di OpenWeatherMap nel campo `attribution` dello strato: mai la chiave, che sta solo nell'indirizzo delle
   * tessere. Con la `Surface` dell'engine il campo non si disegna: i crediti a schermo sono quelli di `RadarAttributionChip`.
   */
  const val OWM_ATTRIBUTION: String = "© OpenWeatherMap"

  /**
   * Fin dove si chiedono le tessere WMS del DPC: il composito nazionale ha celle di circa un chilometro, oltre MapLibre
   * ingrandisce quelle di questo livello invece di chiederne di nuove al servizio.
   */
  const val DPC_MAX_ZOOM: Int = 10

  /** L'id stabile di un fotogramma: il suo istante, cosi' un elenco ricaricato tiene le sorgenti dei fotogrammi rimasti. */
  fun frameLayerId(frame: RadarFrame): String = "radar-frame-${frame.timeMillis}"

  /**
   * I fotogrammi da tenere montati con [shown] in vista su [count]. Fermo ([playing] falso): solo [shown]. In riproduzione:
   * anche i [PREFETCH_AHEAD] successivi e, con la dissolvenza ([fading]), i [KEEP_BEHIND] precedenti; in giro (dopo
   * l'ultimo ricomincia dal primo, come la riproduzione), senza doppioni, in ordine crescente. L'ordine crescente tiene
   * fermi gli strati che restano: a ogni passo la mappa ne aggiunge uno e ne toglie uno, senza spostare gli altri.
   */
  fun mountedFrameIndices(shown: Int, count: Int, playing: Boolean, fading: Boolean = playing): List<Int> {
    if (count <= 0) return emptyList()
    val center = shown.coerceIn(0, count - 1)
    if (!playing) return listOf(center)
    val behind = if (fading) KEEP_BEHIND else 0
    return (-behind..PREFETCH_AHEAD)
      .map { Math.floorMod(center + it, count) }
      .distinct()
      .sorted()
  }

  /** L'indirizzo delle tessere di un fotogramma, secondo lo schema del servizio che l'ha dato. */
  fun frameTiles(frames: RadarFrames, frame: RadarFrame): String = when (frames.tileScheme) {
    RadarTileScheme.RAINVIEWER_XYZ -> frames.tileTemplate(frame)
    RadarTileScheme.DPC_WMS -> DpcRadarClient.wmsTileTemplate(frame.path)
  }

  /** Il livello piu' vicino a cui il servizio dei fotogrammi disegna davvero. */
  fun frameMaxZoom(frames: RadarFrames): Int = when (frames.tileScheme) {
    RadarTileScheme.RAINVIEWER_XYZ -> RadarFrames.MAX_ZOOM
    RadarTileScheme.DPC_WMS -> DPC_MAX_ZOOM
  }

  /**
   * Gli strati della scena, dal basso in alto. Con le precipitazioni: i fotogrammi della finestra, uno solo visibile.
   * Con un livello di OpenWeatherMap: solo il suo strato (i fotogrammi spenti non restano montati a scaricare tessere).
   */
  fun of(scene: RadarMapScene): List<FluidMapRasterLayer> {
    val layers = ArrayList<FluidMapRasterLayer>(PREFETCH_AHEAD + KEEP_BEHIND + 2)
    val frames = scene.frames
    if (scene.precipitation && frames != null) {
      val all = frames.all
      val fade = RadarMapCatalog.transitionDurationMillis(scene.smoothTransition)
      val maxZoom = frameMaxZoom(frames)
      for (index in mountedFrameIndices(scene.frameIndex, all.size, scene.playing, fading = fade > 0L)) {
        val frame = all[index]
        layers += layerOrNull {
          FluidMapRasterLayer(
            id = frameLayerId(frame),
            tiles = listOf(frameTiles(frames, frame)),
            tileSize = RadarMapCatalog.TILE_SIZE,
            maxZoom = maxZoom,
            opacity = RadarMapCatalog.frameOpacity(index, scene.frameIndex, precipitation = true),
            fadeDurationMillis = fade,
            placement = FluidMapRasterPlacement.BelowLabels,
            attribution = frames.sourceAttribution,
          )
        } ?: continue
      }
    }
    val owm = scene.owmTemplate
    if (!scene.precipitation && owm != null) {
      layerOrNull {
        FluidMapRasterLayer(
          id = OWM_LAYER_ID,
          tiles = listOf(owm),
          tileSize = RadarMapCatalog.TILE_SIZE,
          maxZoom = RadarMapCatalog.OWM_MAX_ZOOM.toInt(),
          opacity = RadarMapCatalog.OWM_OPACITY,
          placement = FluidMapRasterPlacement.BelowLabels,
          attribution = OWM_ATTRIBUTION,
        )
      }?.let { layers += it }
    }
    return layers
  }

  /**
   * R37 · FW-15 · Vero se alla scena manca qualche tessera del radar: uno strato che `engine-map` ha detto perso
   * ([failedLayerIds], gli id di `FluidMapLoadFailureKind.RasterLayer`) e' della scena in vista. Con le precipitazioni
   * conta **ogni fotogramma dell'elenco**, non solo quello in vista: il motore dice una sorgente una volta sola, e in
   * riproduzione l'indicazione non deve accendersi e spegnersi a ogni passo; un elenco nuovo ha id nuovi, e le perdite di
   * prima non contano piu'. Con OpenWeatherMap conta il suo strato. Pura.
   */
  fun incomplete(scene: RadarMapScene, failedLayerIds: Set<String>): Boolean {
    if (failedLayerIds.isEmpty()) return false
    val frames = scene.frames
    return when {
      scene.precipitation -> frames != null && frames.all.any { frameLayerId(it) in failedLayerIds }
      scene.owmTemplate != null -> OWM_LAYER_ID in failedLayerIds
      else -> false
    }
  }

  /**
   * Lo strato, o null se l'engine lo rifiuta (`IllegalArgumentException` dei controlli di [FluidMapRasterLayer]: un
   * indirizzo con spazi, un host vuoto). Il messaggio dell'engine non porta l'indirizzo, e qui non si registra niente:
   * l'indirizzo di OpenWeatherMap porta la chiave.
   */
  private inline fun layerOrNull(build: () -> FluidMapRasterLayer): FluidMapRasterLayer? = try {
    build()
  } catch (_: IllegalArgumentException) {
    null
  }
}
