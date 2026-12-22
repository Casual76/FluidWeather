package dev.pampa.fluidweather.feature.radar

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/*
 * Fase 8 · HTTP 429 di RainViewer · Quante tessere chiede il radar, e con che ritmo.
 *
 * Al primo avvio sul tablet (emulatore API 35) RainViewer ha scartato 180 tessere con HTTP 429. Il conto, col modello qui
 * sotto: sul tablet orizzontale 2560×1600 a densita' 2 (1280×800 dp) un fotogramma da 256 sulla localita' chiede 26
 * tessere; il radar di prima ne montava quattro all'apertura (104 richieste) e in un giro di circa sette secondi tutti e
 * tredici (338). RainViewer pubblica 100 richieste al minuto per IP dal 1° gennaio 2026
 * (https://www.rainviewer.com/api/transition-faq.html); le intestazioni di tilecache.rainviewer.com dicevano il 10/12/2026
 * `x-ratelimit-limit: 500`, `x-ratelimit-window: 60`, `x-ratelimit-burst-limit: 300`. Si sta sotto il limite pubblicato.
 *
 * FW-18 (R38) offre un limite per host alle richieste HTTP di MapLibre (`FluidMapNetwork.configure`), ma l'app **non lo
 * usa**: la policy di serie e' vuota, quindi nessun limite dell'engine e' attivo sotto questo ritmo. Il ritmo resta qui
 * perche' decide prima quali strati montare, riservando parte del minuto scorrevole allo scrub e alla camera, mentre il
 * limite dell'engine ammette una raffica iniziale e agisce sulle singole richieste; inoltre il recupero di una sorgente
 * scatta alla prima tessera riuscita, che puo' essere diversa da quella persa. Adottarlo come seconda rete e' una scelta
 * a parte, da provare sul dispositivo.
 *
 * Le leve, tutte qui o in [RadarRasterLayers]:
 * - **tessere da 512** per RainViewer (la documentazione le offre accanto alle 256): 13 per fotogramma invece di 26 sulla
 *   localita', 7 invece di 26 sull'Italia;
 * - **all'apertura il solo fotogramma in vista**; gli altri dell'ultima ora si preparano uno alla volta, passato l'avvio
 *   graduale; la seconda ora solo su richiesta;
 * - **un budget per servizio** in un minuto scorrevole ([RadarTileService]) per cio' che decide il ritmo, e un tetto per
 *   tutto: la preparazione aspetta che ci sia posto, la riproduzione gira solo sui fotogrammi mostrabili. I fotogrammi gia'
 *   scaricati tornano dalla cache di MapLibre (`max-age=300`) senza rete;
 * - **lo scrub e la camera**: un fotogramma freddo si carica solo col dito fermo, e con la camera in moto resta montato solo
 *   lo strato in vista.
 */

/** Una tessera XYZ: livello, colonna (gia' riportata nel mondo), riga. */
internal data class RadarTileKey(val z: Int, val x: Int, val y: Int)

/**
 * Cosa guarda la mappa: il centro, lo zoom di MapLibre (0 la Terra in 512 dp) e le misure in dp. [NoTiles] e' una mappa
 * che non chiede tessere (quella finta delle prove): niente da contare, ogni fotogramma e' subito pronto.
 */
internal data class RadarViewport(
  val latitude: Double,
  val longitude: Double,
  val zoom: Double,
  val widthDp: Double,
  val heightDp: Double,
) {
  companion object {
    val NoTiles: RadarViewport = RadarViewport(0.0, 0.0, 0.0, 0.0, 0.0)
  }
}

/**
 * Le tessere che MapLibre Native chiede per una sorgente raster, a camera dritta (il radar ha il nord bloccato in alto).
 * Lo stesso conto di `TilePyramid::update` e `util::tileCover`:
 * - lo zoom di copertura e' quello della camera piu' `log2(512 / lato)`, **arrotondato** per i raster (`coveringZoomLevel`);
 * - oltre il `maxzoom` della sorgente si chiedono le tessere del `maxzoom` e MapLibre le ingrandisce (sovrazoom);
 * - le tessere sono quelle che toccano il rettangolo della vista;
 * - in piu' si chiedono quelle di [MAPLIBRE_PREFETCH_ZOOM_DELTA] livelli sopra, per mostrare subito qualcosa
 *   (`prefetchZoomDelta`, 4 di serie: l'engine non lo cambia e non lo espone).
 * Pura.
 */
internal object RadarTileCover {

  const val MAPLIBRE_PREFETCH_ZOOM_DELTA: Int = 4

  /** MapLibre misura il mondo in tessere da 512 punti. */
  private const val WORLD_TILE_DP = 512.0
  private const val MAX_LATITUDE = 85.051_128_779_806_59

  fun coveringZoom(zoom: Double, tileSize: Int): Int = (zoom + log2(WORLD_TILE_DP / tileSize)).roundToInt()

  fun tiles(
    viewport: RadarViewport,
    tileSize: Int,
    maxZoom: Int,
    minZoom: Int = 0,
    prefetchZoomDelta: Int = MAPLIBRE_PREFETCH_ZOOM_DELTA,
  ): Set<RadarTileKey> {
    if (!(viewport.widthDp > 0.0) || !(viewport.heightDp > 0.0) || !viewport.zoom.isFinite() || tileSize <= 0) {
      return emptySet()
    }
    val covering = coveringZoom(viewport.zoom, tileSize)
    if (covering < minZoom) return emptySet()
    val ideal = min(maxZoom, covering)
    val result = LinkedHashSet<RadarTileKey>()
    addCover(viewport, ideal, result)
    if (prefetchZoomDelta > 0) {
      val pan = max(ideal - prefetchZoomDelta, minZoom)
      if (pan < ideal) addCover(viewport, pan, result)
    }
    return result
  }

  private fun addCover(viewport: RadarViewport, z: Int, into: MutableSet<RadarTileKey>) {
    val world = WORLD_TILE_DP * Math.pow(2.0, viewport.zoom)
    val latitude = viewport.latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
    val radians = Math.toRadians(latitude)
    val cx = (viewport.longitude + 180.0) / 360.0 * world
    val cy = (1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * world
    val n = 1 shl z
    val tile = world / n
    val x0 = floor((cx - viewport.widthDp / 2.0) / tile).toInt()
    val x1 = ceil((cx + viewport.widthDp / 2.0) / tile).toInt() - 1
    val y0 = max(0, floor((cy - viewport.heightDp / 2.0) / tile).toInt())
    val y1 = min(n - 1, ceil((cy + viewport.heightDp / 2.0) / tile).toInt() - 1)
    for (x in x0..x1) {
      for (y in y0..y1) into += RadarTileKey(z, Math.floorMod(x, n), y)
    }
  }
}


/**
 * Il patto con ogni servizio. [budgetPerMinute]: le tessere che il radar chiede **a ritmo** (preparazioni, riconvalide del
 * giro) in un minuto scorrevole. [ceilingPerMinute]: il tetto di tutte le richieste del minuto, comprese quelle forzate
 * (il presente, lo scrub, la camera, il risveglio), oltre il quale non si chiede niente a ritmo. Le richieste forzate non
 * aspettano il budget: sono azioni della persona o di MapLibre. [freshMillis]: quanto una tessera resta buona nella cache
 * di MapLibre.
 */
internal enum class RadarTileService(val budgetPerMinute: Int, val ceilingPerMinute: Int, val freshMillis: Long) {
  /**
   * RainViewer: meta' delle 100 richieste al minuto per IP pubblicate (transition-faq.html, dal 1° gennaio 2026) a ritmo, e
   * un tetto di 80 per tutto, cosi' resta posto per il resto dell'app (il profilo della barra del tempo e la sonda passano
   * dallo stesso IP) e per gli altri dispositivi della stessa rete. Le tessere arrivano con `cache-control: max-age=300`
   * (letto il 10/12/2026): cinque minuti senza rete.
   */
  RAINVIEWER(budgetPerMinute = 50, ceilingPerMinute = 80, freshMillis = 300_000L),

  /**
   * DPC (WMS della Protezione Civile): nessun limite pubblicato, stesse regole; le tessere arrivano con
   * `cache-control: no-cache, no-store, must-revalidate` (letto il 10/12/2026), quindi un fotogramma smontato si ripaga.
   */
  DPC(budgetPerMinute = 50, ceilingPerMinute = 80, freshMillis = 0L),

  /**
   * OpenWeatherMap: 60 chiamate al minuto nel piano gratuito, poi 429 (FAQ di OpenWeather; non e' scritto se una tessera
   * valga una chiamata, si conta cosi'). La mappa ne usa al piu' la meta'. Le intestazioni di cache non si possono leggere
   * senza chiave: si suppone che non tenga niente.
   */
  OWM(budgetPerMinute = 30, ceilingPerMinute = 45, freshMillis = 0L);

  companion object {
    fun of(frames: RadarFrames): RadarTileService = when (frames.tileScheme) {
      RadarTileScheme.RAINVIEWER_XYZ -> RAINVIEWER
      RadarTileScheme.DPC_WMS -> DPC
    }
  }
}

/**
 * Il registro delle tessere chieste: per fotogramma (chiave di servizio e percorso, mai un indirizzo: quello di
 * OpenWeatherMap porta la chiave) e per tessera, quando e' stata chiesta la prima volta e l'ultima; per servizio, le
 * richieste dell'ultimo minuto, a ritmo o forzate; per fotogramma, quante schermate lo tengono montato. E' quello che la
 * cache di MapLibre sa, visto da fuori.
 *
 * [Shared] vale per tutto il processo: riaprendo il radar entro cinque minuti i fotogrammi sono ancora nella cache di
 * MapLibre, e il giro riparte senza richieste. **Solo dal thread principale**: con [confined] il primo thread che lo usa
 * e' quello ammesso; un altro (un callback arrivato fuori posto) non chiude l'app: si segnala una volta sola
 * ([onViolation], nel registro di Android) e si prosegue.
 */
internal class RadarTileLedger(val confined: Boolean = false, private val onViolation: (String) -> Unit = {}) {

  private class Entry(val first: Long, var last: Long)
  private class Spend(val at: Long, val count: Int, val paced: Boolean)

  private val tiles = HashMap<String, HashMap<RadarTileKey, Entry>>()
  private val mounts = HashMap<String, Int>()
  private val windows = HashMap<RadarTileService, ArrayDeque<Spend>>()
  private var prunedAt = Long.MIN_VALUE
  private var owner: Thread? = null
  private var violationReported = false

  private fun guard() {
    if (!confined) return
    val current = Thread.currentThread()
    val bound = owner
    if (bound == null) {
      owner = current
    } else if (bound !== current && !violationReported) {
      violationReported = true
      onViolation("RadarTileLedger.Shared usato fuori dal thread principale (${current.name})")
    }
  }

  /** L'ultima richiesta della tessera per il fotogramma, o null se non e' mai stata chiesta. */
  fun requestedAt(frameKey: String, tile: RadarTileKey): Long? {
    guard()
    return tiles[frameKey]?.get(tile)?.last
  }

  /** La prima richiesta della tessera (da quando c'e' nella cache), o null. */
  fun firstRequestedAt(frameKey: String, tile: RadarTileKey): Long? {
    guard()
    return tiles[frameKey]?.get(tile)?.first
  }

  fun markRequested(frameKey: String, tiles: Collection<RadarTileKey>, now: Long) {
    guard()
    val frame = this.tiles.getOrPut(frameKey) { HashMap() }
    for (tile in tiles) {
      val entry = frame[tile]
      if (entry == null) frame[tile] = Entry(now, now) else entry.last = now
    }
  }

  /** Le chiavi dei fotogrammi registrati (per le prove: mai un indirizzo, mai una chiave). */
  fun frameKeys(): Set<String> {
    guard()
    return tiles.keys.toSet()
  }

  /** Una schermata monta il fotogramma. */
  fun retain(frameKey: String) {
    guard()
    mounts[frameKey] = (mounts[frameKey] ?: 0) + 1
  }

  /**
   * Una schermata smonta il fotogramma. Se era l'ultima a tenerlo, le tessere chieste da meno di
   * [RadarFramePacer.SETTLE_MILLIS] non sono arrivate (MapLibre annulla le richieste di una sorgente tolta): si dimenticano,
   * e la prossima volta si ripagano. Se un'altra schermata lo tiene ancora, restano: arriveranno per lei.
   */
  fun release(frameKey: String, now: Long) {
    guard()
    val left = (mounts[frameKey] ?: 0) - 1
    if (left > 0) {
      mounts[frameKey] = left
      return
    }
    mounts.remove(frameKey)
    val frame = tiles[frameKey] ?: return
    val since = now - RadarFramePacer.SETTLE_MILLIS + 1
    frame.entries.removeAll { it.value.first >= since }
    if (frame.isEmpty()) tiles.remove(frameKey)
  }

  /** Un fotogramma con una tessera persa: tutte le sue tessere si dimenticano, anche se un'altra schermata lo tiene. */
  fun forgetFrame(frameKey: String) {
    guard()
    tiles.remove(frameKey)
  }

  fun spend(service: RadarTileService, count: Int, now: Long, paced: Boolean = true) {
    guard()
    if (count <= 0) return
    val window = windows.getOrPut(service) { ArrayDeque() }
    trim(window, now)
    window.addLast(Spend(now, count, paced))
  }

  /** Tutte le richieste dell'ultimo minuto scorrevole per [service]. */
  fun used(service: RadarTileService, now: Long): Int {
    guard()
    val window = windows[service] ?: return 0
    trim(window, now)
    return window.sumOf { it.count }
  }

  /** Le richieste a ritmo dell'ultimo minuto scorrevole per [service]. */
  fun usedPaced(service: RadarTileService, now: Long): Int {
    guard()
    val window = windows[service] ?: return 0
    trim(window, now)
    return window.sumOf { if (it.paced) it.count else 0 }
  }

  /** Quante registrazioni restano in memoria per [service] (per le prove: la finestra si pota anche registrando). */
  fun windowSize(service: RadarTileService): Int {
    guard()
    return windows[service]?.size ?: 0
  }

  /** Toglie i fotogrammi non piu' chiesti da [KEEP_MILLIS]: i fotogrammi del radar coprono due ore. */
  fun prune(now: Long) {
    guard()
    if (prunedAt != Long.MIN_VALUE && now - prunedAt < WINDOW_MILLIS) return
    prunedAt = now
    tiles.entries.removeAll { (key, frame) -> key !in mounts && frame.values.all { now - it.last > KEEP_MILLIS } }
  }

  private fun trim(window: ArrayDeque<Spend>, now: Long) {
    while (window.isNotEmpty() && now - window.first().at >= WINDOW_MILLIS) window.removeFirst()
  }

  companion object {
    const val WINDOW_MILLIS: Long = 60_000L
    const val KEEP_MILLIS: Long = 3 * 3_600_000L

    /** Il registro del processo, per il radar vero (`RadarDataSource.from`), solo dal thread principale. */
    val Shared: RadarTileLedger = RadarTileLedger(confined = true, onViolation = { Log.w("RadarTileLedger", it) })
  }
}

/**
 * Il ritmo dei fotogrammi del radar, per una schermata: cosa preparare ([preparation]), dove va il passo ([next]), cosa e'
 * pronto ([isReady]), nella cache ([isCached]) o mostrabile ([canShow]). Lo guida [RadarPlayback] a ogni battito, dopo avergli
 * detto cosa e' montato e cosa guarda la mappa ([observe]).
 *
 * - **All'apertura** c'e' solo il fotogramma in vista (forzato). Per [START_DELAY_MILLIS] dalle sue prime tessere non si
 *   prepara altro: arriva da solo.
 * - **Il riscaldamento** riguarda **l'ultima ora** ([WARM_WINDOW_MILLIS], da [warmStart] al presente): un fotogramma alla
 *   volta, dal presente all'indietro, montato nascosto finche' non e' pronto. La seconda ora si carica **solo su
 *   richiesta**: allo scrub, o quando la riproduzione partita da li' ([anchor]) ci arriva, sempre nel budget.
 * - **Pronto** vuol dire: le tessere della vista chieste da almeno [SETTLE_MILLIS] e fresche nella cache. **Non e' un
 *   segnale di caricamento**: l'engine non dice quando uno strato ha finito (il `fully` di
 *   `OnDidFinishRenderingFrameListener` resta dentro `FluidMapLibreEngine`, non e' un'API pubblica). Su una rete piu' lenta
 *   di 1,5 s un fotogramma puo' risultare pronto senza tessere; una tessera persa (`FluidMapLoadFailureKind.RasterLayer`)
 *   lo rompe invece ([failed]): non si mostra piu', smontato si dimentica e si ripaga, con un nome di strato nuovo
 *   ([generation]) perche' la porta dell'engine dice un fallimento una volta sola per nome e tessere.
 * - **Il budget** ([RadarTileService]) vincola solo cio' che il ritmo decide: preparazioni e riconvalide del giro. Il
 *   presente ha la precedenza (non aspetta il budget, ma aspetta la pausa dopo una tessera persa). Le azioni della persona
 *   (lo scrub, il rientro da OpenWeatherMap) e i movimenti della camera chiedono tessere senza aspettare: si contano, e
 *   rallentano il ritmo.
 * - **La camera che si muove** (un gesto, un volo): niente passi, niente preparazioni e, nella scena, solo lo strato in
 *   vista, finche' non resta ferma [CAMERA_SETTLE_MILLIS].
 * - **La riproduzione** va al prossimo fotogramma mostrabile del giro, saltando quelli non pronti; con meno di
 *   [MIN_LOOP_FRAMES] mostrabili (all'apertura, dopo la camera, o a giro avviato quando scadono o si rompono) va al presente
 *   e ci resta: niente avanti e indietro fra due fotogrammi. Un fotogramma vecchio del giro chiesto dalla persona si
 *   aspetta, se il budget ha posto; se no si salta.
 * - **Una fonte senza cache** (il DPC, `no-store`; oggi non collegato): niente preparazione in sottofondo e niente giro
 *   automatico, perche' un fotogramma smontato si ripagherebbe all'infinito; si mostra il presente, lo scrub monta quello
 *   scelto.
 * - **Le richieste forzate** (lo scrub, il play su un fotogramma che si carica) non aspettano il budget ma il tetto del
 *   minuto ([canForce]): oltre, il fotogramma scelto aspetta, e la schermata dice «in caricamento».
 * - **Il fotogramma in vista rotto** (anche in pausa) si riprepara da solo ([repair]) passata la pausa e nel budget.
 * - **Una tessera persa** ferma le richieste a ritmo per [BACKOFF_MILLIS]. Il ritentativo della tessera e' di MapLibre:
 *   **verificato** nel binario 13.7.1 che `HttpRequestImpl` passa al nativo `Retry-After` e `x-rate-limit-reset` e che il
 *   nativo ha il motivo `REASON_RATE_LIMIT`; **non verificato** se e quando ritenta (il sorgente di MapLibre Native
 *   aspetta `Retry-After`, o cinque secondi). RainViewer manda `x-ratelimit-*`, che MapLibre non legge, e non sappiamo se
 *   col 429 mandi `Retry-After`.
 * - **Il tempo** e' quello che conta anche la sospensione del telefono (`elapsedRealtime`): dopo dieci minuti di sonno le
 *   tessere sono scadute davvero, e il registro lo sa.
 *
 * Pura, col tempo dato da fuori. Sul thread principale.
 */
internal class RadarFramePacer(private val ledger: RadarTileLedger = RadarTileLedger()) {

  private enum class TileState { Fresh, Expiring, Stale, Cold }

  var service: RadarTileService = RadarTileService.RAINVIEWER
    private set

  /** Le tessere chieste a ritmo e quelle forzate, da sempre (per le prove e per i conti). */
  var spentPaced: Long = 0L
    private set
  var spentForced: Long = 0L
    private set

  /** Il fotogramma del presente e il primo dell'ultima ora. */
  var presentIndex: Int = 0
    private set
  var warmStart: Int = 0
    private set

  /** Il fotogramma da cui la persona ha fatto partire la riproduzione, se e' della seconda ora: il giro lo comprende. */
  var anchor: Int? = null

  private var frames: RadarFrames? = null
  private var keys: List<String> = emptyList()
  private var cover: Set<RadarTileKey>? = null
  private var viewport: RadarViewport? = null
  private var viewportSeen = false
  private var cameraChangedAt: Long = Long.MIN_VALUE
  private var openedAt: Long? = null
  private val mountedSince = HashMap<Int, Long>()
  private val broken = HashSet<Int>()
  private val generations = HashMap<String, Int>()
  private var preparing: Int? = null
  private val reserved = HashMap<Int, Int>()
  private var backOffUntil: Long = Long.MIN_VALUE
  var lastNow: Long = 0L
    private set

  /** L'elenco dei fotogrammi: uno nuovo ricomincia il ritmo (il registro resta, i fotogrammi rimasti sono gli stessi). */
  fun sync(frames: RadarFrames, now: Long) {
    if (frames == this.frames) return
    // Un fotogramma con una tessera persa si richiede tutto, anche se resta nell'elenco nuovo.
    broken.forEach(::forgetBroken)
    releaseAll(now)
    this.frames = frames
    service = RadarTileService.of(frames)
    keys = frames.all.map { frameKey(service, it) }
    presentIndex = frames.nowIndex.coerceIn(0, (keys.size - 1).coerceAtLeast(0))
    val presentTime = frames.all.getOrNull(presentIndex)?.timeMillis ?: 0L
    warmStart = frames.all.indexOfFirst { it.timeMillis >= presentTime - WARM_WINDOW_MILLIS }.coerceIn(0, presentIndex)
    cover = null
    viewport = null
    viewportSeen = false
    openedAt = null
    broken.clear()
    reserved.clear()
    preparing = null
    anchor = null
    lastNow = max(lastNow, now)
  }

  /**
   * Quello che la mappa chiede adesso: gli strati [mounted] (indici dei fotogrammi) per la vista [viewport] (null: la
   * mappa non ha ancora le misure). Registra le tessere che MapLibre chiede (mai chieste, o scadute): a ritmo quelle dei
   * fotogrammi che il ritmo ha appena scelto, forzate le altre. Restituisce quante.
   */
  fun observe(now: Long, mounted: Collection<Int>, viewport: RadarViewport?): Int {
    lastNow = max(lastNow, now)
    ledger.prune(now)
    if (!viewportSeen || viewport != this.viewport) {
      this.viewport = viewport
      viewportSeen = true
      cameraChangedAt = now
    }
    val list = frames ?: return 0
    val cover = viewport?.let {
      RadarTileCover.tiles(it, RadarRasterLayers.frameTileSize(list), RadarRasterLayers.frameMaxZoom(list))
    }
    this.cover = cover
    val current = mounted.filterTo(HashSet()) { it in keys.indices }
    val iterator = mountedSince.keys.iterator()
    while (iterator.hasNext()) {
      val index = iterator.next()
      if (index in current) continue
      iterator.remove()
      ledger.release(keys[index], now)
      if (broken.remove(index)) forgetBroken(index)
    }
    for (index in current) {
      if (mountedSince.putIfAbsent(index, now) == null) ledger.retain(keys[index])
    }
    if (cover == null) return 0
    if (openedAt == null && current.isNotEmpty()) openedAt = now
    var paced = 0
    var forced = 0
    for (index in current) {
      val requested = cover.filter { state(index, it, now).let { s -> s == TileState.Stale || s == TileState.Cold } }
      if (requested.isEmpty()) continue
      ledger.markRequested(keys[index], requested, now)
      if (index in reserved && index != presentIndex) paced += requested.size else forced += requested.size
    }
    ledger.spend(service, paced, now, paced = true)
    ledger.spend(service, forced, now, paced = false)
    spentPaced += paced
    spentForced += forced
    reserved.clear()
    return paced + forced
  }

  /** Vero se il fotogramma ha tutte le tessere della vista nella cache, fresche, e chieste da abbastanza. */
  fun isReady(index: Int, now: Long): Boolean {
    if (index !in keys.indices || index in broken) return false
    val tiles = cover ?: return false
    return tiles.all { state(index, it, now) == TileState.Fresh && settled(index, it, now) }
  }

  /** Vero se il fotogramma si puo' mostrare subito dalla cache (anche scaduto: MapLibre lo mostra e lo riconvalida). */
  fun isCached(index: Int, now: Long): Boolean {
    if (index !in keys.indices || index in broken) return false
    val tiles = cover ?: return false
    return tiles.all { tile ->
      when (state(index, tile, now)) {
        TileState.Fresh -> settled(index, tile, now)
        TileState.Expiring, TileState.Stale -> service.freshMillis > 0L
        TileState.Cold -> false
      }
    }
  }

  fun isBroken(index: Int): Boolean = index in broken

  /** Vero se il fotogramma si puo' mostrare adesso: pronto, o nella cache e da riconvalidare dentro il budget. */
  fun canShow(index: Int, now: Long): Boolean = playable(index, now)

  /** Vero se la camera si e' mossa da meno di [CAMERA_SETTLE_MILLIS] (con tessere da chiedere). */
  fun cameraMoving(now: Long): Boolean {
    val tiles = cover ?: return false
    return tiles.isNotEmpty() && now - cameraChangedAt < CAMERA_SETTLE_MILLIS
  }

  private fun cameraSettled(now: Long): Boolean = cover != null && !cameraMoving(now)

  /** La generazione del nome di strato del fotogramma: sale a ogni volta che si dimentica dopo una tessera persa. */
  fun generation(index: Int): Int = keys.getOrNull(index)?.let { generations[it] } ?: 0

  /** Le generazioni per istante del fotogramma, per la scena. */
  fun generationsByTime(): Map<Long, Int> {
    val list = frames ?: return emptyMap()
    return list.all.withIndex().mapNotNull { (index, frame) -> generations[keys[index]]?.let { frame.timeMillis to it } }.toMap()
  }

  /**
   * Dove va il passo dopo [current]: il prossimo fotogramma mostrabile del giro, saltando quelli non pronti. Null: si
   * resta (la camera si muove, meno di [MIN_LOOP_FRAMES] mostrabili, o un fotogramma vecchio chiesto dalla persona si sta
   * caricando).
   */
  fun next(current: Int, now: Long): Int? {
    val count = keys.size
    if (count <= 1 || !cameraSettled(now)) return null
    val last = count - 1
    val start = loopStart()
    val loop = start..last
    if (loop.count { playable(it, now) } < min(MIN_LOOP_FRAMES, loop.count())) {
      // Troppo pochi per un giro (all'apertura, dopo la camera, o quando a giro avviato scadono o si rompono): si resta
      // sul presente, invece di rimbalzare fra due fotogrammi.
      if (current == presentIndex || !playable(presentIndex, now)) return null
      val cost = cost(presentIndex, now)
      if (cost > 0) reserved[presentIndex] = cost
      return presentIndex
    }
    for (candidate in loopOrder(current, start, last)) {
      if (playable(candidate, now)) {
        val cost = cost(candidate, now)
        if (cost > 0) reserved[candidate] = cost
        return candidate
      }
      // Un fotogramma vecchio chiesto dalla persona: si aspetta che arrivi, se il budget ha posto; se no si salta.
      if (onDemand(candidate) && now >= backOffUntil && affordable(cost(candidate, now), now, candidate)) return null
    }
    return null
  }

  /**
   * Il fotogramma da tenere montato, nascosto, per prepararlo; null se non se ne prepara nessuno (in pausa, nell'avvio
   * graduale, con la camera in moto, dopo una tessera persa, senza posto nel budget). [inUse] sono gli strati gia' montati
   * per altro (quello in vista, quello appena lasciato, il prossimo).
   */
  fun preparation(now: Long, shown: Int, playing: Boolean, inUse: Collection<Int>): Int? {
    lastNow = max(lastNow, now)
    val count = keys.size
    val tiles = cover
    val opened = openedAt
    // Una fonte senza cache (il DPC) non si prepara in sottofondo: un fotogramma smontato si ripagherebbe all'infinito.
    if (!playing || count <= 1 || tiles == null || opened == null || now - opened < START_DELAY_MILLIS ||
      now < backOffUntil || !cameraSettled(now) || service.freshMillis <= 0L
    ) {
      preparing = null
      return null
    }
    preparing?.let { current ->
      if (current in keys.indices && current !in inUse && current !in broken && !isReady(current, now)) return current
    }
    preparing = null
    val last = count - 1
    // Prima quello che il giro incontrera': un fotogramma vecchio chiesto dalla persona.
    for (candidate in loopOrder(shown, loopStart(), last)) {
      if (!onDemand(candidate) || candidate in inUse || candidate in broken || playable(candidate, now)) continue
      if (expiring(candidate, now)) continue
      val cost = cost(candidate, now)
      if (!affordable(cost, now, candidate)) break
      return prepare(candidate, cost)
    }
    // Poi il riscaldamento dell'ultima ora, dal presente all'indietro.
    for (candidate in (presentIndex downTo warmStart) + ((presentIndex + 1)..last)) {
      if (candidate in inUse || candidate in broken || isReady(candidate, now) || expiring(candidate, now)) continue
      val cost = cost(candidate, now)
      if (!affordable(cost, now, candidate)) return null
      return prepare(candidate, cost)
    }
    return null
  }

  /**
   * Una tessera del radar non e' arrivata (del fotogramma [index], se si sa quale): niente richieste a ritmo per
   * [BACKOFF_MILLIS]; il fotogramma si rompe (montato) o si dimentica subito (smontato).
   */
  fun failed(index: Int?, now: Long) {
    lastNow = max(lastNow, now)
    backOffUntil = max(backOffUntil, now + BACKOFF_MILLIS)
    preparing = null
    reserved.clear()
    if (index == null || index !in keys.indices) return
    if (index in mountedSince) broken += index else forgetBroken(index)
  }

  /**
   * Vero se la persona puo' montare adesso il fotogramma [index] (lo scrub, il play su un fotogramma che si carica): le
   * sue richieste forzate stanno sotto il tetto del minuto ([RadarTileService.ceilingPerMinute]), o il presente.
   */
  fun canForce(index: Int, now: Long): Boolean {
    if (index !in keys.indices || index == presentIndex) return true
    val cost = cost(index, now)
    if (cost <= 0) return true
    val total = ledger.used(service, now) + reserved.entries.sumOf { (other, tiles) -> if (other == index) 0 else tiles }
    return total == 0 || total + cost <= service.ceilingPerMinute
  }

  /**
   * Il fotogramma [index], rotto e montato (quello in vista, anche in pausa), si riprepara: passata la pausa per il guasto
   * e con posto nel budget, le sue tessere si dimenticano e lo strato prende il nome nuovo, cosi' MapLibre lo rimonta e
   * le richiede tutte. Vero se e' ripartito.
   */
  fun repair(index: Int, now: Long): Boolean {
    if (index !in broken || index !in mountedSince || now < backOffUntil || cover == null) return false
    val cost = cover.orEmpty().size
    if (!affordable(cost, now, index)) return false
    broken.remove(index)
    forgetBroken(index)
    mountedSince[index] = now
    if (cost > 0) reserved[index] = cost
    return true
  }

  /** La schermata se ne va: i fotogrammi montati si lasciano al registro. */
  fun releaseAll(now: Long) {
    for (index in mountedSince.keys) ledger.release(keys[index], now)
    mountedSince.clear()
  }

  private fun prepare(index: Int, cost: Int): Int {
    preparing = index
    if (cost > 0) reserved[index] = cost
    return index
  }

  private fun forgetBroken(index: Int) {
    val key = keys[index]
    ledger.forgetFrame(key)
    generations[key] = (generations[key] ?: 0) + 1
  }

  private fun loopStart(): Int = min(warmStart, anchor ?: warmStart).coerceAtLeast(0)

  /** I fotogrammi del giro dopo [current], in giro; da fuori del giro, dal primo. */
  private fun loopOrder(current: Int, start: Int, last: Int): List<Int> =
    if (current in start..last) ((current + 1)..last) + (start until current) else (start..last).toList()

  private fun onDemand(index: Int): Boolean = index < warmStart

  private fun expiring(index: Int, now: Long): Boolean = cover.orEmpty().any { state(index, it, now) == TileState.Expiring }

  /** Le tessere che il fotogramma chiederebbe montato adesso. */
  private fun cost(index: Int, now: Long): Int =
    cover.orEmpty().count { state(index, it, now).let { s -> s == TileState.Stale || s == TileState.Cold } }

  private fun affordable(cost: Int, now: Long, index: Int): Boolean {
    if (cost <= 0 || index == presentIndex) return true
    val others = reserved.entries.sumOf { (other, tiles) -> if (other == index) 0 else tiles }
    val total = ledger.used(service, now) + others
    if (total == 0) return true
    val paced = ledger.usedPaced(service, now) + others
    return paced + cost <= service.budgetPerMinute && total + cost <= service.ceilingPerMinute
  }

  /**
   * Si puo' mostrare: pronto, oppure (con una cache che tiene le tessere) tutto arrivato almeno una volta, niente in
   * scadenza imminente, fuori dalla pausa dopo una tessera persa, e la riconvalida delle scadute ha posto nel budget.
   */
  private fun playable(index: Int, now: Long): Boolean {
    if (index !in keys.indices || index in broken) return false
    val tiles = cover ?: return false
    if (isReady(index, now)) return true
    if (service.freshMillis <= 0L) return false
    var stale = 0
    for (tile in tiles) {
      when (state(index, tile, now)) {
        TileState.Fresh -> if (!settled(index, tile, now)) return false
        TileState.Stale -> stale++
        TileState.Expiring, TileState.Cold -> return false
      }
    }
    if (now < backOffUntil) return false
    return affordable(stale, now, index)
  }

  private fun state(index: Int, tile: RadarTileKey, now: Long): TileState {
    val last = ledger.requestedAt(keys[index], tile) ?: return TileState.Cold
    val fresh = service.freshMillis
    if (fresh <= 0L) {
      // Una cache che non tiene niente: la tessera c'e' solo finche' lo strato resta montato.
      val since = mountedSince[index]
      return if (since != null && last >= since) TileState.Fresh else TileState.Stale
    }
    val age = now - last
    return when {
      age < fresh - READY_MARGIN_MILLIS -> TileState.Fresh
      age < fresh -> TileState.Expiring
      else -> TileState.Stale
    }
  }

  /** Chiesta da almeno [SETTLE_MILLIS] (con una cache, dalla prima volta; senza, dall'ultima). */
  private fun settled(index: Int, tile: RadarTileKey, now: Long): Boolean {
    val at = if (service.freshMillis > 0L) ledger.firstRequestedAt(keys[index], tile) else ledger.requestedAt(keys[index], tile)
    return at != null && now - at >= SETTLE_MILLIS
  }

  companion object {
    /** Quanto il fotogramma in vista arriva da solo, all'apertura: quanto la sosta sul presente. */
    const val START_DELAY_MILLIS: Long = RadarMapCatalog.NOW_HOLD_MILLIS

    /** Quanto si aspetta che le tessere chieste arrivino, prima di dire pronto un fotogramma (non e' un segnale). */
    const val SETTLE_MILLIS: Long = 1_500L

    /** Ogni quanto `RadarShell` registra e decide, al piu'. */
    const val BEAT_MILLIS: Long = 250L

    /** La pausa delle richieste a ritmo dopo una tessera persa: il minuto di RainViewer. */
    const val BACKOFF_MILLIS: Long = RadarTileLedger.WINDOW_MILLIS

    /**
     * Un fotogramma che scade entro questo tempo non si monta da fresco: un fotogramma del giro resta montato al piu'
     * circa 3,5 s (prossimo, in vista, appena lasciato), e scadendo montato farebbe una richiesta fuori budget.
     */
    const val READY_MARGIN_MILLIS: Long = 5_000L

    /** Quanto la camera deve restare ferma prima di rimontare gli strati nascosti e riprendere il giro. */
    const val CAMERA_SETTLE_MILLIS: Long = 500L

    /** Quanto il dito deve restare fermo sulla barra del tempo prima di caricare un fotogramma freddo. */
    const val SCRUB_QUIET_MILLIS: Long = 200L

    const val REST_MILLIS: Long = 1_000L

    /** Sotto questi fotogrammi mostrabili il giro non parte: si resta sul presente. */
    const val MIN_LOOP_FRAMES: Int = 4

    /** L'ultima ora: quella che si riscalda da sola. */
    const val WARM_WINDOW_MILLIS: Long = 3_600_000L

    fun frameKey(service: RadarTileService, frame: RadarFrame): String = "${service.name}:${frame.path}"
  }
}

/**
 * La riproduzione del radar, pura: quello che `RadarShell` faceva coi suoi stati, piu' il ritmo. Tiene il fotogramma
 * scelto sulla barra del tempo ([selected]) separato da quello sulla mappa ([shown]): nello scrub su un fotogramma freddo
 * la mappa mostra l'ultimo con l'immagine e, quando il dito resta fermo [RadarFramePacer.SCRUB_QUIET_MILLIS] e il tetto
 * del minuto ha posto, quello scelto si carica nascosto ([pending]) e prende il posto quando e' pronto. Intanto
 * [loading] e' vero; un fotogramma in vista con una tessera persa e' invece [unavailable], e si riprepara da solo.
 *
 * La schermata chiama [beat] al piu' ogni [RadarFramePacer.BEAT_MILLIS] (all'istante del passo, e ogni
 * [RadarFramePacer.REST_MILLIS] a riposo: [wakeInMillis]), [observe] quando la camera o gli strati cambiano, e [scrub],
 * [play], [pause], [failed], [setVisible], [setPrecipitation] per i gesti e la vita della pagina. Gli stati sono di
 * Compose: la schermata li legge e si ricompone. Sul thread principale.
 */
internal class RadarPlayback(
  val pacer: RadarFramePacer,
  /** Dopo una rotazione: l'istante che si guardava (null: il presente) e se si stava riproducendo. */
  private val resumeAt: Long? = null,
  private val resumePlaying: Boolean = true,
) {

  var frames: RadarFrames? by mutableStateOf(null)
    private set
  var selected: Int by mutableIntStateOf(0)
    private set
  var shown: Int by mutableIntStateOf(0)
    private set
  var pending: Int? by mutableStateOf(null)
    private set
  var previous: Int? by mutableStateOf(null)
    private set
  var ahead: Int? by mutableStateOf(null)
    private set
  var preparing: Int? by mutableStateOf(null)
    private set
  var playing: Boolean by mutableStateOf(true)
    private set
  var cameraMoving: Boolean by mutableStateOf(false)
    private set
  var readyFrames: Set<Int> by mutableStateOf(emptySet())
    private set

  /** I fotogrammi con l'immagine nella cache (anche scaduta): le tacche piene della barra del tempo. */
  var cachedFrames: Set<Int> by mutableStateOf(emptySet())
    private set
  var generations: Map<Long, Int> by mutableStateOf(emptyMap())
    private set

  /** Vero con le precipitazioni; falso con un livello di OpenWeatherMap (i fotogrammi non sono montati). */
  var precipitation: Boolean by mutableStateOf(true)
    private set

  /** Vero con la dissolvenza (niente movimento ridotto): quello appena lasciato resta montato finche' sfuma. */
  var fading: Boolean by mutableStateOf(true)

  /** Vero con la pagina nascosta (dall'`onPause`): resta montato solo il fotogramma in vista, e niente passi. */
  var hidden: Boolean by mutableStateOf(false)
    private set

  private var shownBroken: Boolean by mutableStateOf(false)

  private var nextStepAt: Long = Long.MAX_VALUE
  /** Nessuno scrub ancora: cosi' lontano che un elenco rinnovato in pausa non aspetta un dito che non c'e'. */
  private var scrubbedAt: Long = Long.MIN_VALUE / 2
  private var lastNow: Long = 0L

  /** Vero se il fotogramma scelto ha una tessera persa: «non disponibile», finche' non si riprepara. */
  val unavailable: Boolean
    get() = frames != null && precipitation && selected == shown && shownBroken

  /** Vero se l'immagine del fotogramma scelto non c'e' ancora (una riconvalida, con l'immagine gia' li', non conta). */
  val loading: Boolean
    get() = frames != null && precipitation && !unavailable && (selected != shown || shown !in cachedFrames)

  /** Falso per una fonte che non tiene le tessere (il DPC): il giro non puo' girare, si mostra il presente. */
  val canPlay: Boolean
    get() = frames != null && pacer.service.freshMillis > 0L

  private val count: Int get() = frames?.all?.size ?: 0

  /** L'istante scelto dalla persona, null se segue il presente. */
  val watchedMillis: Long?
    get() = frames.let { list ->
      if (list == null) resumeAt else list.all.getOrNull(selected)?.timeMillis?.takeIf { selected != list.nowIndex }
    }

  /** Dove cade [millis] in [list]: lo stesso fotogramma, o il piu' vecchio rimasto se e' appena uscito dall'elenco. */
  private fun find(list: RadarFrames, millis: Long?): Int? = millis?.let { at ->
    list.all.indices.minByOrNull { kotlin.math.abs(list.all[it].timeMillis - at) }
      ?.takeIf { kotlin.math.abs(list.all[it].timeMillis - at) <= list.cadenceMillis }
  }

  /** Il fotogramma da mostrare quando [list] e' appena arrivato: quello che si guardava, o il presente. */
  fun openingIndex(list: RadarFrames): Int =
    find(list, watchedMillis) ?: list.nowIndex.coerceIn(0, (list.all.size - 1).coerceAtLeast(0))

  /**
   * L'elenco dei fotogrammi, il primo o uno rinnovato. Chi guardava un istante resta su quello, chi seguiva il presente
   * passa a quello nuovo; intanto la mappa tiene il fotogramma che ha gia', e pausa e riproduzione restano com'erano.
   */
  fun load(frames: RadarFrames, now: Long) {
    if (frames == this.frames) return
    val old = this.frames
    val target = openingIndex(frames)
    val onMap = find(frames, old?.all?.getOrNull(shown)?.timeMillis)
    this.frames = frames
    selected = target
    shown = onMap ?: target
    pending = null
    previous = null
    ahead = null
    preparing = null
    pacer.sync(frames, now)
    playing = (if (old == null) resumePlaying else playing) && pacer.service.freshMillis > 0L
    nextStepAt = now + RadarTimeline.frameDelayMillis(shown, frames.all.size)
    lastNow = max(lastNow, now)
  }

  /** Gli strati montati: quelli della scena. */
  fun mounted(): List<Int> {
    val list = frames ?: return emptyList()
    if (!precipitation) return emptyList()
    return RadarRasterLayers.mountedFrameIndices(
      shown, list.all.size, playing, fading, previous, ahead, preparing, pending, moving = cameraMoving || hidden,
    )
  }

  /** La mappa ha cambiato vista o strati: il ritmo registra cosa chiede. */
  fun observe(now: Long, viewport: RadarViewport?) {
    lastNow = max(lastNow, now)
    val list = frames ?: return
    pacer.sync(list, now)
    pacer.observe(now, mounted(), viewport)
    cameraMoving = pacer.cameraMoving(now)
  }

  /** Un battito: registra, fa il passo se e' ora, sceglie cosa preparare e cosa tenere pronto, registra di nuovo. */
  fun beat(now: Long, viewport: RadarViewport?) {
    val list = frames ?: return
    observe(now, viewport)
    val count = list.all.size
    if (!precipitation) {
      previous = null
      ahead = null
      preparing = null
      pending = null
      if (playing && !hidden && count > 1 && now >= nextStepAt) {
        shown = (shown + 1) % count
        selected = shown
        nextStepAt = now + RadarTimeline.frameDelayMillis(shown, count)
      } else if (playing && hidden) {
        // Nascosta: niente passi, e il battito resta a riposo (senza, `wakeInMillis` darebbe 0 e girerebbe a 60 Hz).
        nextStepAt = max(nextStepAt, now + RadarFramePacer.BEAT_MILLIS)
      }
    } else {
      if (selected != shown) settleSelection(now) else pending = null
      // Il fotogramma in vista con una tessera persa si riprepara, anche in pausa, passata la pausa e nel budget.
      if (pacer.isBroken(shown)) pacer.repair(shown, now)
      if (playing && !hidden && selected == shown) {
        if (count > 1 && now >= nextStepAt) {
          val next = pacer.next(shown, now)
          if (next != null) {
            previous = shown
            shown = next
            selected = next
            nextStepAt = now + RadarTimeline.frameDelayMillis(next, count)
          } else {
            nextStepAt = now + RadarFramePacer.BEAT_MILLIS
          }
        }
        val inUse = listOfNotNull(shown, previous, ahead)
        preparing = pacer.preparation(now, shown, playing = true, inUse = inUse)
        ahead = if (cameraMoving) null else pacer.next(shown, now)?.takeIf { it != shown }
      } else {
        // In pausa, nascosta, o in attesa del fotogramma scelto: solo quello in vista (e quello che si carica).
        previous = null
        ahead = null
        preparing = null
        if (playing) nextStepAt = max(nextStepAt, now + RadarFramePacer.BEAT_MILLIS)
      }
    }
    observe(now, viewport)
    readyFrames = (0 until count).filterTo(HashSet()) { pacer.isReady(it, now) }
    cachedFrames = (0 until count).filterTo(HashSet()) { pacer.isCached(it, now) }
    shownBroken = pacer.isBroken(shown)
    generations = pacer.generationsByTime()
  }

  /** Quanto aspettare il prossimo battito: all'istante del passo, alla fine della quiete del dito, o un secondo a riposo. */
  fun wakeInMillis(now: Long): Long {
    var wait = RadarFramePacer.BEAT_MILLIS
    if (playing && count > 1) wait = min(wait, max(0L, nextStepAt - now))
    if (!playing && selected != shown && pending == null) {
      wait = min(wait, max(0L, scrubbedAt + RadarFramePacer.SCRUB_QUIET_MILLIS - now))
    }
    val resting = !playing && selected == shown && pending == null && !shownBroken &&
      (!precipitation || shown in cachedFrames)
    return if (resting) RadarFramePacer.REST_MILLIS else wait
  }

  /** Il dito sulla barra del tempo: si ferma la riproduzione e si sceglie [index]. */
  fun scrub(index: Int, now: Long) {
    val list = frames ?: return
    lastNow = max(lastNow, now)
    val target = index.coerceIn(0, (list.all.size - 1).coerceAtLeast(0))
    playing = false
    previous = null
    ahead = null
    preparing = null
    selected = target
    scrubbedAt = now
    if (shown == target) {
      pending = null
      return
    }
    // Nella cache (e, se scaduto, con la riconvalida sotto il tetto): subito. Se no si aspetta che il dito si fermi;
    // quello in caricamento di prima si lascia.
    if (precipitation && !(pacer.isCached(target, now) && pacer.canForce(target, now))) {
      if (pending != target) pending = null
      return
    }
    shown = target
    pending = null
  }

  /**
   * Riparte la riproduzione. Il cursore resta dove la persona l'ha messo: se quel fotogramma si sta ancora caricando, il
   * giro aspetta che arrivi e riparte da li'. Se la persona era nella seconda ora, il giro la comprende. Niente giro per
   * una fonte senza cache ([canPlay]).
   */
  fun play(now: Long) {
    val list = frames ?: return
    if (!canPlay) return
    lastNow = max(lastNow, now)
    pacer.anchor = selected.takeIf { it < pacer.warmStart }
    playing = true
    previous = null
    nextStepAt = now + RadarTimeline.frameDelayMillis(shown, list.all.size)
  }

  fun pause() {
    playing = false
    previous = null
    ahead = null
    preparing = null
    pending = null
  }

  /** La pagina si vede o no: nascosta, restano solo il fotogramma in vista e niente passi. */
  fun setVisible(visible: Boolean) {
    if (hidden == !visible) return
    hidden = !visible
    if (hidden) {
      previous = null
      ahead = null
      preparing = null
    }
  }

  /**
   * Precipitazioni sulla mappa ([on]) o un livello di OpenWeatherMap. Al rientro dalle mappe di OpenWeatherMap, se il
   * fotogramma in vista non ha l'immagine nella cache, si mostra il presente (o il piu' vicino con l'immagine): mai un
   * fotogramma freddo forzato.
   */
  fun setPrecipitation(on: Boolean, now: Long) {
    if (on == precipitation) return
    lastNow = max(lastNow, now)
    precipitation = on
    pending = null
    previous = null
    ahead = null
    preparing = null
    if (!on || frames == null || pacer.isCached(shown, now)) return
    val present = pacer.presentIndex
    val target = when {
      pacer.isCached(present, now) -> present
      else -> (0 until count).filter { pacer.isCached(it, now) }.minByOrNull { kotlin.math.abs(it - shown) } ?: present
    }
    shown = target
    selected = target
  }

  /** Una tessera dello strato [layerId] non e' arrivata. */
  fun failed(layerId: String, now: Long) {
    lastNow = max(lastNow, now)
    if (layerId == RadarRasterLayers.OWM_LAYER_ID) return
    // Un fallimento in ritardo di un nome vecchio (`-rN` precedente) non rompe il fotogramma ripreparato.
    val index = frames?.let { RadarRasterLayers.frameIndexOf(it, layerId) }
      ?.takeIf { RadarRasterLayers.generationOf(layerId) == pacer.generation(it) }
    pacer.failed(index, now)
    if (index == shown) shownBroken = pacer.isBroken(shown)
  }

  /**
   * Gli strati persi che contano ancora: un fotogramma ripreparato col nome nuovo e di nuovo pronto non conta piu'; uno
   * che non e' piu' dell'elenco nemmeno. Lo strato di OpenWeatherMap resta (lo governa la schermata).
   */
  fun stillFailing(ids: Set<String>, now: Long): Set<String> {
    val list = frames ?: return ids
    return ids.filterTo(LinkedHashSet()) { id ->
      if (id == RadarRasterLayers.OWM_LAYER_ID) return@filterTo true
      val index = RadarRasterLayers.frameIndexOf(list, id) ?: return@filterTo false
      !(pacer.generation(index) > RadarRasterLayers.generationOf(id) && pacer.isReady(index, now))
    }
  }

  fun dispose() {
    pacer.releaseAll(lastNow)
  }

  /**
   * Il fotogramma scelto non e' ancora sulla mappa: ci va se ha l'immagine (e la riconvalida sta sotto il tetto); se no si
   * carica nascosto quando il dito e' fermo (o la riproduzione e' ripartita) e il tetto ha posto, e prende il posto quando
   * e' pronto (o rotto: si mostra, «non disponibile»).
   */
  private fun settleSelection(now: Long) {
    val target = selected
    if (pacer.isCached(target, now) && pacer.canForce(target, now)) {
      promote(target, now)
      return
    }
    if (pending == target) {
      if (pacer.isReady(target, now) || pacer.isBroken(target)) promote(target, now)
      return
    }
    val quiet = playing || now - scrubbedAt >= RadarFramePacer.SCRUB_QUIET_MILLIS
    pending = if (quiet && !hidden && pacer.canForce(target, now)) target else null
  }

  private fun promote(target: Int, now: Long) {
    shown = target
    pending = null
    if (playing) nextStepAt = now + RadarTimeline.frameDelayMillis(target, count)
  }
}

/**
 * OpenWeatherMap dentro il budget ([RadarTileService.OWM]): uno strato solo, ma ogni cambio di livello (temperatura,
 * vento) o rientro lo rimonta con tutte le sue tessere. Un rimontaggio aspetta che il budget abbia posto (il primo del
 * minuto passa sempre). Il registro vede solo il nome del livello (`temp_new`, `wind_new`), mai l'indirizzo con la chiave.
 */
internal class RadarOwmPacer(private val ledger: RadarTileLedger) {

  private var mountedLayer: String? = null
  private val session = HashSet<RadarTileKey>()

  private fun cover(viewport: RadarViewport?): Set<RadarTileKey> = viewport?.let {
    RadarTileCover.tiles(it, RadarMapCatalog.OWM_TILE_SIZE, RadarMapCatalog.OWM_MAX_ZOOM.toInt())
  } ?: emptySet()

  /** Vero se lo strato del livello [layer] si puo' montare adesso. */
  fun mountable(layer: String, viewport: RadarViewport?, now: Long): Boolean {
    if (layer == mountedLayer) return true
    val cost = cover(viewport).size
    if (cost == 0) return true
    val used = ledger.used(RadarTileService.OWM, now)
    return used == 0 || used + cost <= RadarTileService.OWM.budgetPerMinute
  }

  /** Lo strato montato adesso ([layer], null se nessuno) per la vista [viewport]: si contano le tessere nuove. */
  fun observe(now: Long, layer: String?, viewport: RadarViewport?) {
    if (layer != mountedLayer) {
      mountedLayer = layer
      session.clear()
    }
    if (layer == null) return
    val requested = cover(viewport) - session
    if (requested.isEmpty()) return
    session += requested
    ledger.markRequested("${RadarTileService.OWM.name}:$layer", requested, now)
    ledger.spend(RadarTileService.OWM, requested.size, now, paced = false)
  }
}
