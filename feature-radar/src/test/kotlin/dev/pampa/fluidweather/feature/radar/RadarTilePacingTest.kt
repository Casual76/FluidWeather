package dev.pampa.fluidweather.feature.radar

import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import dev.pampa.fluidweather.core.weather.radar.DpcRadarClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fase 8 · HTTP 429 di RainViewer · Quante tessere chiede il radar e con che ritmo. Il modello della copertura e' quello
 * di MapLibre Native (lo zoom di copertura arrotondato per i raster, il tetto `maxzoom` con il sovrazoom, l'anticipo a
 * quattro livelli sopra); il conto e' un minuto scorrevole; il ritmo monta all'apertura il solo fotogramma in vista e
 * prepara gli altri uno alla volta, dentro il budget.
 *
 * Gli schermi: il tablet orizzontale 2560×1600 a densita' 2 (1280×800 dp) e un telefono 1080×2400 a 2,625 (411×914 dp).
 * Le viste: l'Italia dell'apertura (zoom Google 5, MapLibre 4), la localita' (Google 7, MapLibre 6), «dove sono»
 * (Google 8, MapLibre 7).
 */
class RadarTilePacingTest {

  private val base = 1_788_330_000_000L

  private fun rainViewer(count: Int = 13): RadarFrames = RadarFrames(
    host = "https://tilecache.rainviewer.com",
    generatedMillis = base + (count - 1) * 600_000L,
    past = (0 until count).map { RadarFrame(base + it * 600_000L, "/v2/radar/f$it") },
    nowcast = emptyList(),
  )

  private fun dpc(count: Int = 12): RadarFrames = RadarFrames(
    host = DpcRadarClient.WMS_BASE_URL,
    generatedMillis = base,
    past = (0 until count).map { RadarFrame(base + it * 300_000L, "2026-12-10T10:${(it * 5).toString().padStart(2, '0')}:00Z") },
    nowcast = emptyList(),
    cadenceMillis = DpcRadarClient.CADENCE_MILLIS,
    sourceAttribution = DpcRadarClient.ATTRIBUTION,
    tileScheme = RadarTileScheme.DPC_WMS,
  )

  private val tablet = 1280.0 to 800.0
  private val phone = 411.4 to 914.3

  private fun view(screen: Pair<Double, Double>, latitude: Double, longitude: Double, zoom: Double) =
    RadarViewport(latitude, longitude, zoom, screen.first, screen.second)

  private fun italy(screen: Pair<Double, Double>) = view(screen, 42.5, 12.5, RadarMapCatalog.zoom(5.0))
  private fun firenze(screen: Pair<Double, Double>) = view(screen, 43.77, 11.25, RadarMapCatalog.zoom(7.0))
  private fun here(screen: Pair<Double, Double>) = view(screen, 43.77, 11.25, RadarMapCatalog.zoom(8.0))

  private fun cover(viewport: RadarViewport, tileSize: Int, maxZoom: Int = 7) = RadarTileCover.tiles(viewport, tileSize, maxZoom)

  // --- La copertura delle tessere (il modello di MapLibre Native) ---

  @Test
  fun `la copertura arrotonda lo zoom dei raster, chiede anche quattro livelli sopra e non supera il maxZoom`() {
    // Da 256 lo zoom di copertura e' un livello piu' in la' di quello di MapLibre (che misura in tessere da 512).
    assertEquals(7, RadarTileCover.coveringZoom(6.0, 256))
    assertEquals(6, RadarTileCover.coveringZoom(6.0, 512))
    assertEquals(7, RadarTileCover.coveringZoom(6.5, 512))
    assertEquals(6, RadarTileCover.coveringZoom(6.49, 512))

    // La localita' sul tablet, da 512: le tessere della vista a 6 e quelle dell'anticipo a 2.
    val local = cover(firenze(tablet), 512)
    assertEquals(setOf(6, 2), local.map { it.z }.toSet())
    assertEquals(12, local.count { it.z == 6 })

    // Oltre il tetto RainViewer (7) MapLibre ingrandisce le tessere del 7: mai un livello piu' in la', e meno tessere.
    val close = cover(view(tablet, 43.77, 11.25, 9.0), 512)
    assertTrue(close.all { it.z <= RadarFramesMaxZoom })
    assertEquals(setOf(7, 3), close.map { it.z }.toSet())
    assertTrue(close.size <= cover(here(tablet), 512).size)

    // Senza misure niente tessere.
    assertTrue(cover(view(0.0 to 0.0, 43.0, 11.0, 6.0), 512).isEmpty())
  }

  @Test
  fun `da 512 un fotogramma costa la meta' o meno di quello da 256, finche' lo zoom non tocca il tetto`() {
    // Il tablet orizzontale: 26 tessere da 256 per fotogramma, 7 all'apertura sull'Italia e 13 sulla localita' da 512.
    assertEquals(26, cover(italy(tablet), 256).size)
    assertEquals(7, cover(italy(tablet), 512).size)
    assertEquals(26, cover(firenze(tablet), 256).size)
    assertEquals(13, cover(firenze(tablet), 512).size)
    // «Dove sono» (zoom 8 Google) tocca il tetto del 7: da 256 MapLibre gia' ingrandiva, le tessere sono le stesse.
    assertEquals(13, cover(here(tablet), 256).size)
    assertEquals(13, cover(here(tablet), 512).size)
    // Il telefono: 9 → 3 sull'Italia, 12 → 7 sulla localita'.
    assertEquals(9, cover(italy(phone), 256).size)
    assertEquals(3, cover(italy(phone), 512).size)
    assertEquals(12, cover(firenze(phone), 256).size)
    assertEquals(7, cover(firenze(phone), 512).size)
  }

  @Test
  fun `prima della correzione l'apertura sul tablet chiedeva da sola piu' di quanto RainViewer concede in un minuto`() {
    // Il radar di prima: quattro strati montati all'apertura (uno dietro, quello in vista, due avanti), tessere da 256,
    // e in un giro (13 fotogrammi in circa 7 s) ogni fotogramma con le sue tessere.
    val perFrame = cover(firenze(tablet), 256).size
    val opening = listOf(-1, 0, 1, 2).size * perFrame
    val firstLoop = 13 * perFrame
    assertEquals(104, opening)
    assertEquals(338, firstLoop)
    assertTrue("oltre le 100 richieste al minuto per IP di RainViewer", opening > RainViewerDocumentedLimit)
  }

  // --- Il conto delle richieste ---

  @Test
  fun `il conto e' un minuto scorrevole per servizio, con le richieste a ritmo separate da quelle forzate`() {
    val ledger = RadarTileLedger()
    ledger.spend(RadarTileService.RAINVIEWER, 30, now = 0L, paced = true)
    ledger.spend(RadarTileService.RAINVIEWER, 20, now = 30_000L, paced = false)
    ledger.spend(RadarTileService.DPC, 7, now = 30_000L)
    assertEquals(50, ledger.used(RadarTileService.RAINVIEWER, 59_999L))
    assertEquals(30, ledger.usedPaced(RadarTileService.RAINVIEWER, 59_999L))
    assertEquals(20, ledger.used(RadarTileService.RAINVIEWER, 60_000L))
    assertEquals(0, ledger.usedPaced(RadarTileService.RAINVIEWER, 60_000L))
    assertEquals(0, ledger.used(RadarTileService.RAINVIEWER, 90_000L))
    assertEquals(7, ledger.used(RadarTileService.DPC, 60_000L))
    // Anche registrare pota il minuto: le richieste vecchie non restano in memoria.
    ledger.spend(RadarTileService.RAINVIEWER, 1, now = 200_000L)
    assertEquals(1, ledger.windowSize(RadarTileService.RAINVIEWER))

    val tile = RadarTileKey(6, 34, 23)
    assertNull(ledger.requestedAt("RAINVIEWER:/v2/radar/f0", tile))
    ledger.markRequested("RAINVIEWER:/v2/radar/f0", listOf(tile), now = 1_000L)
    assertEquals(1_000L, ledger.requestedAt("RAINVIEWER:/v2/radar/f0", tile))
  }

  @Test
  fun `dimenticare le tessere non ancora arrivate rispetta chi ha ancora il fotogramma montato`() {
    val ledger = RadarTileLedger()
    val key = "RAINVIEWER:/v2/radar/f9"
    val tile = RadarTileKey(6, 34, 23)
    ledger.retain(key)
    ledger.retain(key)
    ledger.markRequested(key, listOf(tile), now = 1_000L)
    // Una delle due schermate lo smonta prima che arrivi: l'altra lo tiene, le tessere restano.
    ledger.release(key, now = 1_500L)
    assertEquals(1_000L, ledger.requestedAt(key, tile))
    // L'ultima lo smonta ancora presto: non e' arrivato, si dimentica.
    ledger.release(key, now = 2_000L)
    assertNull(ledger.requestedAt(key, tile))
    // Arrivato (chiesto da piu' di SETTLE_MILLIS) resta anche smontato.
    ledger.retain(key)
    ledger.markRequested(key, listOf(tile), now = 10_000L)
    ledger.release(key, now = 10_000L + RadarFramePacer.SETTLE_MILLIS)
    assertEquals(10_000L, ledger.requestedAt(key, tile))
  }

  /**
   * Revisione 3 · Aggiornata: il registro del processo non lancia mai (un callback di MapLibre su un altro thread non deve
   * chiudere l'app); lo segnala una volta sola e prosegue.
   */
  @Test
  fun `il registro del processo segnala una volta l'uso da un altro thread e non si ferma`() {
    assertTrue(RadarTileLedger.Shared.confined)
    val reports = ArrayList<String>()
    val confined = RadarTileLedger(confined = true, onViolation = { reports += it })
    confined.spend(RadarTileService.RAINVIEWER, 1, now = 0L)
    var failure: Throwable? = null
    var used = -1
    val other = Thread {
      failure = runCatching {
        used = confined.used(RadarTileService.RAINVIEWER, 0L)
        confined.used(RadarTileService.RAINVIEWER, 0L)
      }.exceptionOrNull()
    }
    other.start()
    other.join()
    assertNull("nessuna eccezione: $failure", failure)
    assertEquals(1, used)
    assertEquals("segnalato una volta", 1, reports.size)
  }

  @Test
  fun `RainViewer ha la meta' delle 100 richieste al minuto e tiene le tessere cinque minuti, il DPC non le lascia tenere`() {
    assertEquals(50, RadarTileService.RAINVIEWER.budgetPerMinute)
    assertEquals(80, RadarTileService.RAINVIEWER.ceilingPerMinute)
    assertTrue(RadarTileService.RAINVIEWER.ceilingPerMinute < RainViewerDocumentedLimit)
    assertEquals(300_000L, RadarTileService.RAINVIEWER.freshMillis)
    assertEquals(0L, RadarTileService.DPC.freshMillis)
    // OpenWeatherMap: 60 chiamate al minuto nel piano gratuito; la mappa ne usa al piu' la meta'.
    assertTrue(RadarTileService.OWM.budgetPerMinute * 2 <= 60)
    assertEquals(RadarTileService.RAINVIEWER, RadarTileService.of(rainViewer()))
    assertEquals(RadarTileService.DPC, RadarTileService.of(dpc()))
  }

  // --- Il ritmo dei fotogrammi ---

  /**
   * Il radar in miniatura, guidato come lo guida `RadarShell`: [RadarPlayback.beat] a ogni battito (al piu' ogni 250 ms, e
   * all'istante del passo), [RadarPlayback.observe] a ogni movimento della camera e dopo ogni gesto, come lo `snapshotFlow`
   * della schermata. Conta le richieste a ritmo (preparazioni, riconvalide del giro) e quelle forzate (il presente
   * all'apertura, lo scrub, la camera che si sposta, il risveglio).
   */
  private class Sim(
    val frames: RadarFrames,
    var viewport: RadarViewport?,
    val ledger: RadarTileLedger = RadarTileLedger(),
    start: Long = 0L,
  ) {
    val pacer = RadarFramePacer(ledger)
    val playback = RadarPlayback(pacer)
    var now = start
    val requests = ArrayList<Triple<Long, Int, Int>>()
    val everMounted = LinkedHashSet<Int>()
    val steps = ArrayList<Pair<Long, Int>>()
    var loadingWhilePlaying = 0
    var everPrepared = false

    init {
      playback.load(frames, now)
    }

    private fun record(block: () -> Unit) {
      val paced = pacer.spentPaced
      val forced = pacer.spentForced
      block()
      val p = (pacer.spentPaced - paced).toInt()
      val f = (pacer.spentForced - forced).toInt()
      if (p + f > 0) requests += Triple(now, p, f)
      everMounted += playback.mounted()
    }

    fun beat() {
      val before = playback.shown
      record { playback.beat(now, viewport) }
      if (playback.playing && playback.shown != before) steps += now to playback.shown
      if (playback.playing && playback.loading) loadingWhilePlaying++
      if (playback.preparing != null) everPrepared = true
    }

    fun hide() {
      record {
        playback.setVisible(false)
        playback.observe(now, viewport)
      }
    }

    fun show() {
      record {
        playback.setVisible(true)
        playback.observe(now, viewport)
      }
    }

    fun precipitation(on: Boolean) {
      record {
        playback.setPrecipitation(on, now)
        playback.observe(now, viewport)
      }
    }

    /** Battiti fino a [millis], con le attese che la schermata farebbe. */
    fun runUntil(millis: Long) {
      while (now <= millis) {
        beat()
        now += playback.wakeInMillis(now).coerceIn(16L, RadarFramePacer.BEAT_MILLIS)
      }
    }

    fun moveCamera(to: RadarViewport) {
      viewport = to
      record { playback.observe(now, viewport) }
    }

    fun scrub(index: Int) {
      record {
        playback.scrub(index, now)
        playback.observe(now, viewport)
      }
    }

    fun play() {
      record {
        playback.play(now)
        playback.observe(now, viewport)
      }
    }

    fun pause() {
      record {
        playback.pause()
        playback.observe(now, viewport)
      }
    }

    fun mounted(): List<Int> = playback.mounted()

    fun paced(from: Long, to: Long): Int = requests.filter { it.first in from until to }.sumOf { it.second }
    fun forced(from: Long, to: Long): Int = requests.filter { it.first in from until to }.sumOf { it.third }
    fun total(from: Long, to: Long): Int = paced(from, to) + forced(from, to)

    /** Il massimo in un qualunque minuto scorrevole: delle sole richieste a ritmo, o di tutte. */
    fun busiestPacedMinute(): Int = requests.maxOfOrNull { (start, _, _) -> paced(start, start + 60_000L) } ?: 0
    fun busiestMinute(): Int = requests.maxOfOrNull { (start, _, _) -> total(start, start + 60_000L) } ?: 0

    fun readyFrames(): List<Int> = (0 until frames.all.size).filter { pacer.isReady(it, now) }
  }

  @Test
  fun `all'apertura parte solo il fotogramma in vista, forzato, e la preparazione aspetta l'avvio graduale`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.runUntil(RadarFramePacer.START_DELAY_MILLIS - 100L)
    assertEquals(listOf(12), sim.mounted())
    assertEquals(setOf(12), sim.everMounted)
    assertEquals("il presente all'apertura e' forzato", 13, sim.forced(0L, sim.now))
    assertEquals(0, sim.paced(0L, sim.now))
    assertTrue("nessun passo prima che ci siano quattro fotogrammi pronti", sim.steps.isEmpty())

    sim.runUntil(RadarFramePacer.START_DELAY_MILLIS + 300L)
    // Passato l'avvio graduale si prepara il fotogramma di dieci minuti prima, uno solo, nascosto.
    assertEquals(11, sim.playback.preparing)
    assertEquals(listOf(11, 12), sim.mounted())
  }

  @Test
  fun `sul tablet il giro parte con quattro fotogrammi e l'ultima ora arriva in poco piu' di un minuto, dentro il budget`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.runUntil(5_900L)
    // Tre pronti (adesso, -10, -20): niente avanti e indietro fra due o tre fotogrammi, si resta sul presente.
    assertTrue("passi: ${sim.steps}", sim.steps.isEmpty())
    sim.runUntil(8_000L)
    assertTrue(sim.readyFrames().containsAll(listOf(9, 10, 11, 12)))
    assertTrue("il giro e' partito", sim.steps.isNotEmpty())
    assertTrue(sim.steps.all { it.second in 9..12 })

    sim.runUntil(75_000L)
    assertEquals("l'ultima ora (sette fotogrammi) pronta", (6..12).toList(), sim.readyFrames())
    sim.runUntil(5 * 60_000L)
    assertTrue("a ritmo: ${sim.busiestPacedMinute()}", sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("in tutto: ${sim.busiestMinute()}", sim.busiestMinute() <= RadarTileService.RAINVIEWER.ceilingPerMinute)
    // La seconda ora si carica solo su richiesta: senza scrub ne' riproduzione da li', mai montata.
    assertTrue("montati: ${sim.everMounted}", sim.everMounted.all { it >= 6 })
    assertTrue(sim.mounted().size <= 4)
  }

  @Test
  fun `sul telefono il giro parte in sei secondi e l'ultima ora e' pronta in undici`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(6_500L)
    assertTrue(sim.steps.isNotEmpty())
    sim.runUntil(11_000L)
    assertEquals((6..12).toList(), sim.readyFrames())
    sim.runUntil(3 * 60_000L)
    assertTrue(sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertEquals("il giro e' l'ultima ora", (6..12).toSet(), sim.steps.filter { it.first > 20_000L }.map { it.second }.toSet())
  }

  @Test
  fun `un giro dopo l'altro i fotogrammi tornano dalla cache e non costano richieste finche' sono freschi`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(4 * 60_000L)
    assertEquals("nessuna richiesta fra il secondo 15 e il minuto 4", 0, sim.total(15_000L, 4 * 60_000L))
  }

  @Test
  fun `a regime si riconvalida solo l'ultima ora, al ritmo del budget`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.runUntil(12 * 60_000L)
    assertTrue("a ritmo: ${sim.busiestPacedMinute()}", sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("in tutto: ${sim.busiestMinute()}", sim.busiestMinute() <= RadarTileService.RAINVIEWER.ceilingPerMinute)
    // Sette fotogrammi da 13 tessere ogni cinque minuti: circa 18 al minuto, non 34 come col giro di due ore.
    val steady = sim.total(6 * 60_000L, 12 * 60_000L)
    assertTrue("a regime: $steady in sei minuti", steady in 1..(6 * 25))
    assertTrue("la riproduzione continua", sim.steps.any { it.first > 11 * 60_000L })
  }

  @Test
  fun `dopo dieci minuti di sonno ogni fotogramma e' scaduto e la riconvalida resta nel budget`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(2 * 60_000L)
    val mountedBefore = sim.mounted().size
    // Lo schermo si spegne: l'orologio che conta la sospensione salta di dieci minuti.
    sim.now += 10 * 60_000L
    val wake = sim.now
    assertTrue("tutti scaduti al risveglio", (0..12).none { sim.pacer.isReady(it, wake) })
    sim.runUntil(wake + 2 * 60_000L)
    // Gli strati montati al momento del risveglio li riconvalida MapLibre da se' (forzati), e il presente ha la precedenza;
    // il resto va a ritmo.
    assertTrue(sim.forced(wake, wake + 60_000L) <= (mountedBefore + 1) * 7)
    assertTrue(sim.paced(wake, wake + 60_000L) <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("niente raffica: ${sim.total(wake, wake + 7_000L)}", sim.total(wake, wake + 7_000L) <= (mountedBefore + 1) * 7 + 50)
    assertTrue("la riproduzione riprende", sim.steps.any { it.first > wake + 10_000L })
  }

  @Test
  fun `mentre la camera si muove resta montato solo il fotogramma in vista e il giro aspetta`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(30_000L)
    assertTrue(sim.mounted().size > 1)
    val start = sim.now
    var longitude = 11.25
    repeat(40) {
      longitude += 0.2
      sim.moveCamera(view(phone, 43.77, longitude, RadarMapCatalog.zoom(7.0)))
      assertEquals("durante il gesto", listOf(sim.playback.shown), sim.mounted())
      sim.beat()
      assertEquals(listOf(sim.playback.shown), sim.mounted())
      sim.now += 50L
    }
    val stop = sim.now
    assertTrue("nessun passo durante il gesto", sim.steps.none { it.first in start until stop })
    assertEquals("pagano solo le tessere nuove dello strato in vista", 0, sim.paced(start, stop))
    sim.runUntil(stop + RadarFramePacer.CAMERA_SETTLE_MILLIS - 100L)
    assertEquals(listOf(sim.playback.shown), sim.mounted())
    sim.runUntil(stop + 20_000L)
    assertTrue("passata la quiete si riprende", sim.steps.any { it.first > stop })
    assertTrue(sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
  }

  @Test
  fun `uno scrub veloce su fotogrammi freddi carica solo quello dove il dito si ferma, e intanto si vede l'ultimo pronto`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.pause()
    val start = sim.now
    for (index in 11 downTo 0) {
      sim.scrub(index)
      sim.now += 50L
      sim.beat()
    }
    // I fotogrammi dell'ultima ora sono nella cache: si vedono subito. Quelli piu' vecchi no: resta il -60 min.
    assertEquals(0, sim.playback.selected)
    assertEquals(6, sim.playback.shown)
    assertTrue(sim.playback.loading)
    assertTrue("nessun fotogramma freddo montato durante lo scrub: ${sim.everMounted}", (1..5).none { it in sim.everMounted })
    sim.runUntil(sim.now + RadarFramePacer.SCRUB_QUIET_MILLIS + 50L)
    // Il dito e' fermo: il fotogramma scelto si carica nascosto.
    assertEquals(0, sim.playback.pending)
    assertTrue(0 in sim.mounted())
    sim.runUntil(sim.now + RadarFramePacer.SETTLE_MILLIS + 300L)
    assertEquals(0, sim.playback.shown)
    assertFalse(sim.playback.loading)
    assertEquals("solo le tessere del fotogramma scelto", 7, sim.total(start, sim.now + 1))
  }

  @Test
  fun `il giro salta i fotogrammi non pronti e passa da una corsa all'altra`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(20_000L)
    val pacer = sim.pacer
    val now = sim.now
    // Ultima ora pronta: dal presente si torna al primo dell'ultima ora, mai alla seconda ora.
    assertEquals(6, pacer.next(12, now))
    assertEquals(9, pacer.next(8, now))
    // Un fotogramma rotto in mezzo si salta: da 8 a 10.
    pacer.failed(9, now)
    assertEquals(10, pacer.next(8, now))
    assertFalse(pacer.canShow(9, now))
  }

  @Test
  fun `riprodurre dalla seconda ora carica i fotogrammi piu' vecchi quando il giro ci arriva, nel budget`() {
    val sim = Sim(rainViewer(), firenze(phone))
    // Passato il minuto del riscaldamento, il budget e' libero.
    sim.runUntil(75_000L)
    sim.pause()
    sim.scrub(0)
    sim.runUntil(sim.now + 2_500L)
    assertEquals(0, sim.playback.shown)
    sim.play()
    val start = sim.now
    sim.runUntil(start + 30_000L)
    val shown = sim.steps.filter { it.first >= start }.map { it.second }
    assertEquals("dal piu' vecchio al presente, in ordine", (1..12).toList(), shown.take(12))
    assertTrue("e il giro ricomincia dal piu' vecchio", 0 in shown.drop(12))
    assertTrue(sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
  }

  @Test
  fun `senza posto nel budget il giro salta i fotogrammi vecchi invece di chiederli`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.pause()
    sim.scrub(0)
    sim.runUntil(sim.now + 2_500L)
    sim.play()
    val start = sim.now
    sim.runUntil(start + 10_000L)
    assertTrue(sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("il giro non si ferma: ${sim.steps.filter { it.first >= start }}", sim.steps.count { it.first >= start } >= 5)
  }

  @Test
  fun `il presente ha la precedenza sul budget, ma non sulla pausa dopo una tessera persa`() {
    val ledger = RadarTileLedger()
    val sim = Sim(rainViewer(), firenze(phone), ledger)
    sim.runUntil(15_000L)
    val later = 15_000L + RadarTileService.RAINVIEWER.freshMillis + 1_000L
    ledger.spend(RadarTileService.RAINVIEWER, RadarTileService.RAINVIEWER.budgetPerMinute, later, paced = true)
    // Tutto scaduto e budget pieno: il presente si riconvalida lo stesso, gli altri aspettano.
    assertTrue(sim.pacer.canShow(12, later))
    assertFalse(sim.pacer.canShow(11, later))
    sim.pacer.failed(null, later)
    assertFalse("durante la pausa nemmeno il presente si riconvalida", sim.pacer.canShow(12, later))
  }

  @Test
  fun `una tessera persa rompe il fotogramma, che smontato si dimentica e si ripaga col nome nuovo dopo la pausa`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    val pacer = sim.pacer
    val frames = rainViewer()
    val broken = sim.mounted().first { it != sim.playback.shown }
    val oldId = RadarRasterLayers.frameLayerId(frames.all[broken], pacer.generation(broken))
    sim.playback.failed(oldId, sim.now)
    assertFalse(pacer.isReady(broken, sim.now))
    assertEquals(setOf(oldId), sim.playback.stillFailing(setOf(oldId), sim.now))
    sim.runUntil(sim.now + 5_000L)
    // Smontato: le sue tessere non contano piu', e il prossimo strato avra' un altro nome (la porta dell'engine lo ridice).
    assertFalse(broken in sim.mounted())
    assertEquals(1, pacer.generation(broken))
    assertFalse(broken in sim.readyFrames())
    sim.runUntil(sim.now + RadarFramePacer.BACKOFF_MILLIS + 10_000L)
    assertTrue("ripreparato dopo la pausa", pacer.isReady(broken, sim.now))
    assertEquals(1, pacer.generation(broken))
    assertTrue("la nota si spegne", sim.playback.stillFailing(setOf(oldId), sim.now).isEmpty())
    // Un fallimento in ritardo del nome vecchio non rompe il fotogramma ripreparato.
    sim.playback.failed(oldId, sim.now)
    assertTrue("il nome vecchio non lo rompe", pacer.isReady(broken, sim.now))
    // Un fallimento del nome nuovo riaccende la nota.
    val newId = RadarRasterLayers.frameLayerId(frames.all[broken], 1)
    sim.playback.failed(newId, sim.now)
    assertEquals(setOf(newId), sim.playback.stillFailing(setOf(newId), sim.now))
  }

  @Test
  fun `riaprendo il radar entro cinque minuti il giro riparte dalla cache, senza richieste`() {
    val ledger = RadarTileLedger()
    val first = Sim(rainViewer(), firenze(phone), ledger)
    first.runUntil(30_000L)
    first.playback.dispose()
    val second = Sim(rainViewer(), firenze(phone), ledger, start = 90_000L)
    second.runUntil(90_000L + 2_500L)
    assertTrue("il giro e' gia' partito", second.steps.isNotEmpty())
    assertEquals(0, second.total(90_000L, second.now + 1))
  }

  @Test
  fun `in pausa non si prepara niente e resta montato solo il fotogramma in vista`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.pause()
    sim.runUntil(30_000L)
    assertEquals(setOf(12), sim.everMounted)
    assertNull(sim.playback.preparing)
    assertEquals(13, sim.total(0L, 30_001L))
  }

  @Test
  fun `dopo una tessera persa la preparazione si ferma per un minuto e il giro continua su quelli pronti`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(9_000L)
    val readyBefore = sim.readyFrames()
    sim.playback.failed("nessun-fotogramma", sim.now)
    val mark = sim.now
    sim.runUntil(mark + RadarFramePacer.BACKOFF_MILLIS - 500L)
    assertEquals("nessuna richiesta a ritmo durante la pausa", 0, sim.paced(mark, sim.now))
    assertNull(sim.playback.preparing)
    assertTrue(sim.steps.filter { it.first > mark }.all { it.second in readyBefore })
    sim.runUntil(mark + RadarFramePacer.BACKOFF_MILLIS + 5_000L)
    assertTrue("passata la pausa si riprende", sim.paced(mark, sim.now) > 0)
  }

  @Test
  fun `una mappa che non chiede tessere, come quella finta delle prove, riproduce come prima`() {
    val sim = Sim(rainViewer(count = 4), viewport = RadarViewport.NoTiles)
    sim.runUntil(1_600L)
    assertEquals("dall'ultimo al primo dopo la sosta di 1.500 ms", listOf(0), sim.steps.map { it.second })
    assertTrue(sim.requests.isEmpty())
    assertFalse(sim.playback.loading)
  }

  @Test
  fun `finche' la mappa non ha le misure si resta sul fotogramma in vista e non si prepara niente`() {
    val sim = Sim(rainViewer(), viewport = null)
    sim.runUntil(10_000L)
    assertTrue(sim.steps.isEmpty())
    assertEquals(setOf(12), sim.everMounted)
    assertNull(sim.playback.preparing)
    sim.moveCamera(firenze(tablet))
    sim.runUntil(10_100L)
    assertEquals(13, sim.requests.sumOf { it.second + it.third })
  }

  /**
   * Revisione 3 · Il DPC (latente: oggi non e' collegato) non tiene le tessere: un fotogramma e' fresco solo finche' e'
   * montato, e un giro preparato in sottofondo si ripagherebbe all'infinito. Niente preparazione in sottofondo e niente
   * riproduzione automatica: il presente, e lo scrub monta il fotogramma scelto.
   */
  @Test
  fun `il DPC, senza cache, non prepara niente in sottofondo, non parte da solo e lo scrub monta solo il fotogramma scelto`() {
    val frames = dpc()
    assertEquals(256, RadarRasterLayers.frameTileSize(frames))
    val viewport = view(tablet, 43.77, 11.25, RadarMapCatalog.zoom(7.0))
    val sim = Sim(frames, viewport)
    sim.runUntil(5 * 60_000L)
    assertFalse("niente riproduzione automatica", sim.playback.playing)
    assertFalse(sim.playback.canPlay)
    assertFalse("niente preparazione in sottofondo", sim.everPrepared)
    assertEquals(setOf(11), sim.everMounted)
    val perFrame = RadarTileCover.tiles(viewport, 256, RadarRasterLayers.DPC_MAX_ZOOM).size
    assertEquals("solo il presente, una volta: nessun ciclo", perFrame, sim.total(0L, sim.now + 1))
    sim.play()
    sim.runUntil(sim.now + 30_000L)
    assertTrue("play non fa partire un giro che non puo' girare", sim.steps.isEmpty())
    sim.scrub(3)
    sim.runUntil(sim.now + RadarFramePacer.SCRUB_QUIET_MILLIS + RadarFramePacer.SETTLE_MILLIS + 500L)
    assertEquals(3, sim.playback.shown)
    assertTrue(sim.busiestMinute() <= RadarTileService.DPC.ceilingPerMinute)
  }

  @Test
  fun `una riconvalida non accende «in caricamento», l'immagine c'e' gia'`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(60_000L)
    val before = sim.loadingWhilePlaying
    // Fra il quinto e il settimo minuto i fotogrammi scadono e si riconvalidano mentre il giro li mostra.
    sim.runUntil(7 * 60_000L)
    assertTrue(sim.total(5 * 60_000L, 7 * 60_000L) > 0)
    assertEquals("nessun «in caricamento» durante le riconvalide", before, sim.loadingWhilePlaying)
  }

  @Test
  fun `uno scrub lento nella seconda ora aspetta il tetto e intanto dice «in caricamento»`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.runUntil(75_000L)
    sim.pause()
    var waited = false
    for (index in 5 downTo 0) {
      sim.scrub(index)
      sim.runUntil(sim.now + 2_500L)
      if (sim.playback.loading) waited = true
    }
    assertTrue("in tutto: ${sim.busiestMinute()}", sim.busiestMinute() <= RadarTileService.RAINVIEWER.ceilingPerMinute)
    assertTrue("oltre il tetto il fotogramma scelto aspetta", waited)
  }

  @Test
  fun `il fotogramma in vista rotto e' «non disponibile» e si riprepara anche in pausa, dopo la pausa del guasto`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.pause()
    val shown = sim.playback.shown
    val id = RadarRasterLayers.frameLayerId(rainViewer().all[shown], sim.pacer.generation(shown))
    sim.playback.failed(id, sim.now)
    sim.runUntil(sim.now + 300L)
    assertTrue(sim.playback.unavailable)
    assertFalse("non disponibile non e' «in caricamento»", sim.playback.loading)
    sim.runUntil(sim.now + 30_000L)
    assertTrue("durante la pausa del guasto resta com'e'", sim.playback.unavailable)
    sim.runUntil(sim.now + RadarFramePacer.BACKOFF_MILLIS)
    assertFalse(sim.playback.unavailable)
    assertEquals(1, sim.pacer.generation(shown))
    assertTrue(sim.pacer.isReady(shown, sim.now))
    assertEquals(shown, sim.playback.shown)
  }

  @Test
  fun `a giro avviato, con meno di quattro fotogrammi mostrabili si resta sul presente invece di rimbalzare`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(20_000L)
    val frames = rainViewer()
    for (index in 7..11) {
      sim.playback.failed(RadarRasterLayers.frameLayerId(frames.all[index], sim.pacer.generation(index)), sim.now)
    }
    val mark = sim.now
    sim.runUntil(mark + 20_000L)
    val after = sim.steps.filter { it.first > mark }.map { it.second }
    assertTrue("passi dopo i guasti: $after", after.size <= 2 && after.all { it == 12 || it == 6 })
    assertEquals(12, sim.playback.shown)
  }

  @Test
  fun `premere play mentre il fotogramma scelto si carica non riporta indietro il cursore`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(75_000L)
    sim.pause()
    sim.scrub(0)
    sim.play()
    assertEquals(0, sim.playback.selected)
    sim.runUntil(sim.now + 2_500L)
    assertEquals(0, sim.playback.shown)
    sim.runUntil(sim.now + 3_000L)
    assertTrue("il giro riparte dal fotogramma scelto: ${sim.steps}", sim.steps.any { it.second == 1 })
  }

  @Test
  fun `al rientro dall'OWM si mostra il presente o un fotogramma nella cache, mai uno freddo forzato`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.precipitation(false)
    sim.scrub(0)
    sim.runUntil(sim.now + 1_000L)
    val before = sim.total(0L, sim.now + 1)
    sim.precipitation(true)
    assertTrue("mostrato ${sim.playback.shown}", sim.playback.shown != 0 && sim.pacer.isCached(sim.playback.shown, sim.now))
    assertEquals(before, sim.total(0L, sim.now + 1))
  }

  @Test
  fun `nascosta la schermata restano montati solo il fotogramma in vista, e al ritorno sul tablet niente raffica`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    sim.runUntil(2 * 60_000L)
    sim.hide()
    assertEquals(listOf(sim.playback.shown), sim.mounted())
    sim.now += 10 * 60_000L
    val wake = sim.now
    sim.show()
    sim.runUntil(wake + 60_000L)
    // Al ritorno si riconvalida solo lo strato in vista (e il presente, che ha la precedenza), non quattro.
    assertTrue("forzate: ${sim.forced(wake, wake + 60_000L)}", sim.forced(wake, wake + 60_000L) <= 2 * 13)
    assertTrue(sim.paced(wake, wake + 60_000L) <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("la riproduzione riprende", sim.steps.any { it.first > wake })
  }

  @Test
  fun `in pausa con tutto pronto il battito rallenta a un secondo`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    assertTrue(sim.playback.wakeInMillis(sim.now) <= RadarFramePacer.BEAT_MILLIS)
    sim.pause()
    sim.beat()
    assertEquals(RadarFramePacer.REST_MILLIS, sim.playback.wakeInMillis(sim.now))
  }

  @Test
  fun `con OpenWeatherMap in riproduzione e la pagina nascosta il battito non gira a vuoto`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.precipitation(false)
    assertTrue("deve essere in riproduzione", sim.playback.playing)
    sim.hide()
    val shown = sim.playback.shown
    // Nascosta da un pezzo: l'istante del passo e' ormai passato.
    sim.now += 10_000L
    sim.beat()
    assertEquals("nascosta, nessun passo", shown, sim.playback.shown)
    // La prossima sveglia non e' «subito» (prima 0 ms, cioe' 60 Hz in background).
    assertTrue("sveglia: ${sim.playback.wakeInMillis(sim.now)}", sim.playback.wakeInMillis(sim.now) >= RadarFramePacer.BEAT_MILLIS)
  }

  // --- L'elenco che si rinnova e la rotazione ---

  /** L'elenco di dieci minuti dopo: esce il piu' vecchio, entra uno nuovo. */
  private fun later(steps: Int = 1, count: Int = 13): RadarFrames = RadarFrames(
    host = "https://tilecache.rainviewer.com",
    generatedMillis = base + (steps + count - 1) * 600_000L,
    past = (steps until steps + count).map { RadarFrame(base + it * 600_000L, "/v2/radar/f$it") },
    nowcast = emptyList(),
  )

  @Test
  fun `un elenco rinnovato lascia l'istante che si guarda e la pausa`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    sim.pause()
    sim.scrub(9)
    sim.runUntil(sim.now + 2_000L)
    sim.playback.load(later(), sim.now)
    assertEquals("lo stesso istante, un posto piu' in la'", 8, sim.playback.selected)
    assertEquals(8, sim.playback.shown)
    assertFalse("resta in pausa", sim.playback.playing)
    // Guardava il piu' vecchio, appena uscito: resta sul piu' vecchio rimasto, non salta al presente.
    sim.scrub(0)
    sim.runUntil(sim.now + 2_000L)
    sim.playback.load(later(2), sim.now)
    assertEquals(0, sim.playback.selected)
  }

  @Test
  fun `chi segue il presente passa a quello nuovo, e intanto la mappa tiene il fotogramma che ha`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(1_000L)
    sim.pause()
    sim.playback.load(later(), sim.now)
    assertEquals("il presente nuovo", 12, sim.playback.selected)
    assertEquals("la mappa non resta vuota", 11, sim.playback.shown)
    sim.runUntil(sim.now + 5_000L)
    assertEquals(12, sim.playback.shown)
  }

  @Test
  fun `dopo la rotazione si riparte dall'istante e dalla pausa di prima, anche se l'elenco arriva dopo`() {
    val ledger = RadarTileLedger()
    val back = RadarPlayback(RadarFramePacer(ledger), resumeAt = base + 5 * 600_000L, resumePlaying = false)
    assertEquals("finche' l'elenco non c'e' l'istante non si perde", base + 5 * 600_000L, back.watchedMillis)
    assertEquals(5, back.openingIndex(rainViewer()))
    back.load(rainViewer(), 0L)
    assertEquals(5, back.shown)
    assertFalse(back.playing)
    // Un istante ormai fuori dall'elenco: il presente.
    val lost = RadarPlayback(RadarFramePacer(ledger), resumeAt = base - 3 * 3_600_000L, resumePlaying = true)
    lost.load(rainViewer(), 0L)
    assertEquals(12, lost.shown)
    assertTrue(lost.playing)
  }

  @Test
  fun `un fotogramma con una tessera persa si richiede anche se resta nell'elenco nuovo`() {
    val sim = Sim(rainViewer(), firenze(phone))
    sim.runUntil(15_000L)
    val broken = sim.mounted().first { it != sim.playback.shown }
    sim.playback.failed(RadarRasterLayers.frameLayerId(rainViewer().all[broken], sim.pacer.generation(broken)), sim.now)
    sim.playback.load(later(), sim.now)
    assertFalse("le sue tessere non contano piu' come arrivate", sim.pacer.isReady(broken - 1, sim.now))
    assertEquals("e lo strato ha un altro nome", 1, sim.pacer.generation(broken - 1))
  }

  @Test
  fun `un'ora di radar aperto con l'elenco che si rinnova resta nel budget`() {
    val sim = Sim(rainViewer(), firenze(tablet))
    for (step in 1..6) {
      sim.runUntil(step * 10 * 60_000L)
      sim.playback.load(later(step), sim.now)
    }
    sim.runUntil(65 * 60_000L)
    assertTrue("a ritmo: ${sim.busiestPacedMinute()}", sim.busiestPacedMinute() <= RadarTileService.RAINVIEWER.budgetPerMinute)
    assertTrue("in tutto: ${sim.busiestMinute()}", sim.busiestMinute() <= RadarTileService.RAINVIEWER.ceilingPerMinute)
    assertTrue("la riproduzione continua", sim.steps.any { it.first > 61 * 60_000L })
  }

  // --- OpenWeatherMap ---

  @Test
  fun `OpenWeatherMap rimonta un livello solo se il budget ha posto, e il registro non vede mai la chiave`() {
    val ledger = RadarTileLedger()
    val owm = RadarOwmPacer(ledger)
    val viewport = firenze(tablet)
    val cost = RadarTileCover.tiles(viewport, RadarMapCatalog.OWM_TILE_SIZE, RadarMapCatalog.OWM_MAX_ZOOM.toInt()).size
    assertEquals("da 512 dichiarate, 13 invece di 26", 13, cost)
    assertTrue(owm.mountable("temp_new", viewport, now = 0L))
    owm.observe(0L, "temp_new", viewport)
    assertTrue(owm.mountable("wind_new", viewport, now = 5_000L))
    owm.observe(5_000L, "wind_new", viewport)
    // Il terzo cambio nello stesso minuto supererebbe la meta' delle 60 chiamate: aspetta.
    assertFalse(owm.mountable("temp_new", viewport, now = 10_000L))
    assertTrue(owm.mountable("temp_new", viewport, now = 65_000L))
    assertEquals(setOf("OWM:temp_new", "OWM:wind_new"), ledger.frameKeys())
  }

  private companion object {
    /** Il limite pubblicato da RainViewer dal 1° gennaio 2026: 100 richieste al minuto per IP (transition-faq.html). */
    const val RainViewerDocumentedLimit = 100
    const val RadarFramesMaxZoom = RadarFrames.MAX_ZOOM
  }
}
