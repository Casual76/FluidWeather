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
 * - **in riproduzione** (Fase 8 · 429) la finestra la decide il ritmo dei fotogrammi ([RadarFramePacer]): il prossimo
 *   fotogramma pronto (gia' nella cache, non costa richieste), quello in preparazione (uno alla volta, nel budget del
 *   servizio) e, solo con la dissolvenza, quello appena lasciato, finche' sfuma. All'apertura c'e' solo quello in vista.
 *   Prima erano uno dietro e due avanti, montati subito: sul tablet 104 richieste all'apertura e 338 al primo giro, e
 *   RainViewer rispondeva 429.
 * Tre strati nascosti al piu', e solo mentre la timeline scorre.
 *
 * **Le tessere.** RainViewer le serve da 256 o da 512: da 512 ne servono da meta' a meno di un terzo (sul tablet 13
 * invece di 26 per fotogramma sulla localita', 7 invece di 26 sull'Italia), col tetto al suo zoom 7 e il sovrazoom di
 * MapLibre oltre. Il WMS del DPC
 * (GeoWebCache) accetta solo la sua griglia da 256 e OpenWeatherMap serve solo tessere da 256.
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

  /** Quanti fotogrammi restano montati dietro a quello in vista: quello appena lasciato, la sua dissolvenza in uscita. */
  const val KEEP_BEHIND: Int = 1

  /** Quanti fotogrammi pronti si montano davanti a quello in vista: il prossimo del giro. */
  const val PREFETCH_AHEAD: Int = 1

  /** Quanti fotogrammi si preparano insieme: uno ([RadarFramePacer]). */
  const val PREPARING: Int = 1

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
  fun frameLayerId(frame: RadarFrame, generation: Int = 0): String =
    if (generation <= 0) "$FRAME_PREFIX${frame.timeMillis}" else "$FRAME_PREFIX${frame.timeMillis}$RETRY_INFIX$generation"

  /**
   * Fase 8 · 429 · revisione · L'indice del fotogramma di [frames] a cui appartiene lo strato [layerId], di qualunque
   * generazione; null se non e' un fotogramma di questo elenco. La generazione (`-r1`, `-r2`) e' il nome nuovo di un
   * fotogramma ripreparato dopo una tessera persa: la porta dei fallimenti di `engine-map` dice un fallimento una volta per
   * nome e tessere, e un nome nuovo la riarma.
   */
  fun frameIndexOf(frames: RadarFrames, layerId: String): Int? {
    if (!layerId.startsWith(FRAME_PREFIX)) return null
    val rest = layerId.removePrefix(FRAME_PREFIX)
    val time = rest.substringBefore(RETRY_INFIX).toLongOrNull() ?: return null
    if (RETRY_INFIX in rest && rest.substringAfter(RETRY_INFIX).toIntOrNull() == null) return null
    return frames.all.indexOfFirst { it.timeMillis == time }.takeIf { it >= 0 }
  }

  /** La generazione del nome di uno strato di fotogramma: 0 per il primo nome. */
  fun generationOf(layerId: String): Int =
    if (RETRY_INFIX in layerId) layerId.substringAfterLast(RETRY_INFIX).toIntOrNull() ?: 0 else 0

  private const val FRAME_PREFIX = "radar-frame-"
  private const val RETRY_INFIX = "-r"

  /**
   * I fotogrammi da tenere montati con [shown] in vista su [count]. Fermo ([playing] falso): [shown] e, se la persona ne ha
   * scelto uno che si sta caricando, [pending] (nascosto). In riproduzione: anche il prossimo pronto ([ahead]), quello in
   * preparazione ([preparing]) e, con la dissolvenza ([fading]), quello appena lasciato ([previous]); li sceglie
   * [RadarFramePacer]. Con la camera in moto ([moving]) solo [shown]. Senza doppioni, fuori elenco tolti, in ordine
   * crescente: l'ordine crescente tiene fermi gli strati che restano, e a ogni passo la mappa ne aggiunge uno e ne toglie uno.
   */
  fun mountedFrameIndices(
    shown: Int,
    count: Int,
    playing: Boolean,
    fading: Boolean = playing,
    previous: Int? = null,
    ahead: Int? = null,
    preparing: Int? = null,
    pending: Int? = null,
    moving: Boolean = false,
  ): List<Int> {
    if (count <= 0) return emptyList()
    val center = shown.coerceIn(0, count - 1)
    // Fase 8 · 429 · revisione: con la camera in moto (un gesto, un volo) resta solo lo strato in vista; gli altri
    // chiederebbero ciascuno le tessere nuove.
    if (moving) return listOf(center)
    val others = if (playing) listOfNotNull(previous?.takeIf { fading }, ahead, preparing) else emptyList()
    return (listOf(center) + others + listOfNotNull(pending))
      .filter { it in 0 until count }
      .distinct()
      .sorted()
  }

  /** I fotogrammi montati per la [scene]: nessuno senza precipitazioni o senza fotogrammi. */
  fun mountedFrameIndices(scene: RadarMapScene): List<Int> {
    val frames = scene.frames ?: return emptyList()
    if (!scene.precipitation) return emptyList()
    return mountedFrameIndices(
      shown = scene.frameIndex,
      count = frames.all.size,
      playing = scene.playing,
      fading = RadarMapCatalog.transitionDurationMillis(scene.smoothTransition) > 0L,
      previous = scene.previousFrameIndex,
      ahead = scene.aheadFrameIndex,
      preparing = scene.preparingFrameIndex,
      pending = scene.pendingFrameIndex,
      moving = scene.cameraMoving,
    )
  }

  /** Il lato delle tessere dei fotogrammi: 512 per RainViewer, 256 per il WMS del DPC. */
  fun frameTileSize(frames: RadarFrames): Int = when (frames.tileScheme) {
    RadarTileScheme.RAINVIEWER_XYZ -> RadarMapCatalog.RAINVIEWER_TILE_SIZE
    RadarTileScheme.DPC_WMS -> RadarMapCatalog.DPC_TILE_SIZE
  }

  /** L'indirizzo delle tessere di un fotogramma, secondo lo schema del servizio che l'ha dato, col lato di [frameTileSize]. */
  fun frameTiles(frames: RadarFrames, frame: RadarFrame): String = when (frames.tileScheme) {
    RadarTileScheme.RAINVIEWER_XYZ -> frames.tileTemplate(frame, size = RadarMapCatalog.RAINVIEWER_TILE_SIZE)
    RadarTileScheme.DPC_WMS -> DpcRadarClient.wmsTileTemplate(frame.path, size = RadarMapCatalog.DPC_TILE_SIZE)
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
    val layers = ArrayList<FluidMapRasterLayer>(1 + PREFETCH_AHEAD + KEEP_BEHIND + PREPARING)
    val frames = scene.frames
    if (scene.precipitation && frames != null) {
      val all = frames.all
      val fade = RadarMapCatalog.transitionDurationMillis(scene.smoothTransition)
      val maxZoom = frameMaxZoom(frames)
      val tileSize = frameTileSize(frames)
      for (index in mountedFrameIndices(scene)) {
        val frame = all[index]
        layers += layerOrNull {
          FluidMapRasterLayer(
            id = frameLayerId(frame, scene.layerGenerations[frame.timeMillis] ?: 0),
            tiles = listOf(frameTiles(frames, frame)),
            tileSize = tileSize,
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
          tileSize = RadarMapCatalog.OWM_TILE_SIZE,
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
   * prima non contano piu'. Fase 8 · 429 · revisione: conta ogni nome di un fotogramma (anche `-r1`, ripreparato), e la
   * schermata toglie un nome quando il fotogramma ripreparato col nome nuovo e' di nuovo pronto
   * ([RadarPlayback.stillFailing]): la nota non resta accesa per tutta la sessione. Con OpenWeatherMap conta il suo strato.
   * Pura.
   */
  fun incomplete(scene: RadarMapScene, failedLayerIds: Set<String>): Boolean {
    if (failedLayerIds.isEmpty()) return false
    val frames = scene.frames
    return when {
      scene.precipitation -> frames != null && failedLayerIds.any { frameIndexOf(frames, it) != null }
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
