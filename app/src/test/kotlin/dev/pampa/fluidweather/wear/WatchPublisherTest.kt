package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearInboxResult
import dev.antigravity.fluidengine.wear.sync.FluidWearReceiptOutcome
import dev.antigravity.fluidengine.wear.sync.FluidWearStatus
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.*
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class FakeWatchTransport : WatchPayloadTransport {
  var available = true
  var checks = 0
  @Volatile var deletes = 0
  var onDelete: suspend () -> Unit = {}
  /** L'ascolto dell'ultima cancellazione, da chiamare quando Play services toglie il meteo in ritardo. */
  var lateDelete: () -> Unit = {}
  /** L'ascolto dell'ultimo invio, da chiamare con l'esito quando finisce in ritardo. */
  var latePut: (Boolean) -> Unit = {}
  var onPublish: suspend () -> Unit = {}
  var fail = false
  val sent = mutableListOf<String>()
  var searches = 0
  var onSearch: suspend () -> Unit = {}
  override suspend fun status(): WatchStatus {
    searches++
    onSearch()
    return if (available) WatchStatus.INSTALLED else WatchStatus.NONE
  }
  override suspend fun reachable(): Boolean {
    checks++
    return available
  }
  override suspend fun publish(status: FluidWearStatus, onLateCompletion: (Boolean) -> Unit) {
    latePut = onLateCompletion
    check(!fail)
    onPublish()
    sent += requireNotNull(status.payload)
  }
  override suspend fun withdraw(onLateRemoval: () -> Unit) {
    lateDelete = onLateRemoval
    onDelete()
    deletes++
    check(!fail)
  }
}

class WatchPublisherTest {
  @get:Rule val folder = TemporaryFolder()
  private val transport = FakeWatchTransport()
  private val time = 1_800_000_000_000L
  private val place = WatchLocation("Forlì", "Europe/Rome", null, emptyList(), emptyList(), null,
    emptyList(), WatchAlertsStatus.OK, time, time + 2_100_000)
  private val weather = WatchWeather(time, null, UnitPreferences.METRIC, "it", place, null)
  private val storage by lazy { WatchArchive(folder.root) }
  private val publisher by lazy { WatchPublisher(storage, transport) }

  private val full = weather.copy(fetchedAtMillis = time, staleAfterMillis = time + 900_000,
    location = place.copy(current = WatchCurrent(15.0, null, null, false, null, null, null, null)))

  @Test fun unArrestoDuranteIlPutTardivoNonLasciaValidaLImpronta() = runTest {
    publisher.update(true) { full }
    storage.clear()
    publisher.update(true, newCycle = true) { full }
    assertTrue(publisher.hasDeliveredWeather())
    // Il processo si ferma fra il segnale del ritiro e l'impronta azzerata da latePut.
    assertTrue(folder.root.resolve("watch-withdraw").createNewFile())
    val cold = WatchPublisher(WatchArchive(folder.root), transport)
    assertTrue(cold.retryWithdrawal())
    assertFalse(cold.hasDeliveredWeather())
    cold.update(true, newCycle = true) { full.copy(generatedAtMillis = time + 900_001) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun unaCancellazioneArrivataTardiFaRipubblicareLoStessoMeteo() = runTest {
    publisher.update(true) { full }
    storage.clear()
    transport.fail = true
    assertFalse(publisher.retryWithdrawal())
    val late = transport.lateDelete
    transport.fail = false
    assertTrue(publisher.retryWithdrawal())
    publisher.update(true, newCycle = true) { full }
    assertEquals(2, transport.sent.size)
    late()
    publisher.update(true) { full.copy(generatedAtMillis = time + 1) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun unaCancellazioneFinitaDuranteLInvioNonLasciaUnImprontaValida() = runTest {
    publisher.update(true) { full }
    storage.clear()
    transport.fail = true
    assertFalse(publisher.retryWithdrawal())
    val late = transport.lateDelete
    transport.fail = false
    // Il put è già al Data Layer, l'impronta non è ancora scritta.
    transport.onPublish = { late(); transport.onPublish = {} }
    publisher.update(true, newCycle = true) { full }
    assertFalse(publisher.hasDeliveredWeather())
    publisher.update(true) { full.copy(generatedAtMillis = time + 1) }
    assertEquals(3, transport.sent.size)
    assertTrue(publisher.hasDeliveredWeather())
  }

  @Test fun anchePersaLaScritturaUnMeteoToltoRiparte() = runTest {
    publisher.update(true) { full }
    storage.clear()
    transport.fail = true
    assertFalse(publisher.retryWithdrawal())
    val late = transport.lateDelete
    transport.fail = false
    publisher.update(true, newCycle = true) { full }
    assertTrue(publisher.hasDeliveredWeather())
    // Nessun file nuovo, come a disco pieno.
    val directory = folder.root.resolve(FluidWearSync.DirectoryName)
    assertTrue(directory.setWritable(false, false))
    try { late() } finally { assertTrue(directory.setWritable(true)) }
    WatchPublisher(WatchArchive(folder.root), transport).update(true) { full.copy(generatedAtMillis = time + 1) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun unInvioDelVecchioAccountArrivatoTardiChiedeIlRitiroEToglieValoreAllImpronta() = runTest {
    var scheduled = 0
    val old = WatchPublisher(storage, transport) { scheduled++ }
    transport.onPublish = { throw java.util.concurrent.TimeoutException() }
    old.update(true) { full }
    val late = transport.latePut
    transport.onPublish = {}
    storage.clear()
    assertTrue(old.retryWithdrawal())
    old.update(true, newCycle = true) { full }
    assertTrue(old.hasDeliveredWeather())
    late(true)
    assertEquals(1, scheduled)
    assertFalse(old.hasDeliveredWeather())
    assertTrue(old.retryWithdrawal())
    old.update(true) { full.copy(generatedAtMillis = time + 1) }
    assertEquals(2, transport.sent.size)
  }

  @Test fun unArrestoDentroIlWipeNonLasciaValidaLaVecchiaImpronta() = runTest {
    publisher.update(true) { full }
    // Il primo segnale c'è, la cartella non è ancora stata tolta.
    assertTrue(folder.root.resolve("watch-await-cycle").createNewFile())
    val cold = WatchPublisher(WatchArchive(folder.root), transport)
    assertFalse(cold.hasDeliveredWeather())
    cold.update(true, newCycle = true) { full }
    assertEquals(1, transport.deletes)
    assertEquals(2, transport.sent.size)
  }

  @Test fun unGiroSenzaInvioNonFermaIRitiriDegliAvvii() = runTest {
    var remote: String? = null
    var inFlight: String? = null
    val layer = object : WatchPayloadTransport by transport {
      override suspend fun publish(status: FluidWearStatus, onLateCompletion: (Boolean) -> Unit) {
        inFlight = status.payload
        throw java.util.concurrent.TimeoutException()
      }
      override suspend fun withdraw(onLateRemoval: () -> Unit) { remote = null }
    }
    val hot = WatchPublisher(storage, layer)
    hot.update(true) { full }
    storage.clear()
    assertTrue(hot.retryWithdrawal())
    val cold = WatchPublisher(WatchArchive(folder.root), layer)
    assertTrue(cold.retryWithdrawal())
    // L'invio di prima del wipe arriva a processo morto, poi il giro nuovo trova il polso scollegato.
    remote = inFlight
    transport.available = false
    cold.update(true, newCycle = true) { full.copy(location = place.copy(name = "Pisa")) }
    // Anche un invio scaduto non prova che il vecchio meteo sia stato sostituito.
    transport.available = true
    cold.update(true, newCycle = true) { full.copy(location = place.copy(name = "Pisa")) }
    assertTrue(remote!!.contains("Forlì"))
    assertTrue(WatchPublisher(WatchArchive(folder.root), layer).retryWithdrawal())
    assertNull(remote)
  }

  @Test fun ilRitiroDiAvvioNonSiRipeteNelloStessoProcesso() = runTest {
    publisher.update(true) { full }
    storage.clear()
    assertTrue(publisher.retryWithdrawal())
    val cold = WatchPublisher(WatchArchive(folder.root), transport)
    // L'avvio e il lavoro in sospeso, poi il primo giro.
    repeat(2) { launch { cold.retryWithdrawal() } }
    launch { cold.update(true, newCycle = true) { full } }
    testScheduler.advanceUntilIdle()
    assertEquals(2, transport.deletes)
    assertEquals(2, transport.sent.size)
    assertTrue(cold.hasDeliveredWeather())
  }

  @Test fun dopoUnWipeOgniAvvioRipeteIlRitiroFinoAlNuovoMeteo() = runTest {
    storage.remember(true)
    publisher.update(true) { full }
    assertTrue(WatchPublisher(WatchArchive(folder.root), transport).retryWithdrawal())
    assertEquals("senza wipe il meteo resta al polso", 0, transport.deletes)
    storage.clear()
    assertTrue(publisher.retryWithdrawal())
    assertEquals(1, transport.deletes)
    // Il put di prima del wipe può essere arrivato a processo morto.
    val cold = WatchPublisher(WatchArchive(folder.root), transport)
    assertTrue(cold.retryWithdrawal())
    assertEquals(2, transport.deletes)
    cold.update(true, newCycle = true) { full }
    assertTrue(WatchPublisher(WatchArchive(folder.root), transport).retryWithdrawal())
    assertEquals("il meteo nuovo non si tocca", 2, transport.deletes)
    assertEquals(2, transport.sent.size)
  }

  @Test fun nessunLavoroSenzaOrologioENessunInvioSeSiScollega() = runTest {
    publisher.update(connected = false) { throw AssertionError("non comporre") }
    assertEquals(0, transport.checks)
    transport.available = false
    publisher.update(connected = true) { weather }
    assertTrue(transport.sent.isEmpty())
    transport.available = true
    publisher.update(connected = true) { weather }
    assertEquals(WatchWeatherCodec.encode(weather).decodeToString(), transport.sent.single())
  }

  @Test fun soloIlPrimoMeteoConsegnatoChiudeLaRicercaFinoAlWipe() = runTest {
    fun delivered() = WatchPublisher(WatchArchive(folder.root), transport).hasDeliveredWeather()
    val current = WatchCurrent(15.0, null, null, false, null, null, null, null)
    val full = weather.copy(fetchedAtMillis = time, staleAfterMillis = time + 900_000,
      location = place.copy(current = current))
    publisher.update(true) { weather }
    assertFalse(delivered())
    transport.fail = true
    publisher.update(true) { full }
    assertFalse(delivered())
    transport.fail = false
    publisher.update(true) { full }
    assertTrue(delivered())
    publisher.update(true) { weather }
    assertTrue(delivered())
    storage.clear()
    assertFalse(delivered())
    publisher.update(true, newCycle = true) { full }
    assertTrue(delivered())
    assertTrue(storage.latePut(0))
    assertFalse(delivered())
  }

  @Test fun leImprontePrecedentiConOSenzaLocalitaNonRiattivanoLaRicerca() {
    for (old in listOf("100 content urgent", "100 content urgent place")) {
      storage.saveStamp(old, storage.generation)
      assertTrue(publisher.hasDeliveredWeather())
    }
  }

  @Test fun improntaEFrenoSopravvivonoAlRiavvioConRecuperoDelCambioUnita() = runTest {
    publisher.update(true) { weather }
    val next = WatchPublisher(WatchArchive(folder.root), transport)
    val changed = weather.copy(units = UnitPreferences.forCountry("US"))
    assertEquals(840_000L, next.update(true) { changed.copy(generatedAtMillis = time + 60_000) })
    next.update(true) { weather.copy(generatedAtMillis = time + 900_000) }
    assertEquals(1, transport.sent.size)
    next.update(true) { changed.copy(generatedAtMillis = time + 900_000) }
    assertEquals(2, transport.sent.size)
    next.update(true, force = true) { changed.copy(generatedAtMillis = time + 900_001) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun firenzePoiPratoSenzaAllerteParteSubitoAncheDopoIlRiavvio() = runTest {
    publisher.update(true) { weather.copy(location = place.copy(name = "Firenze")) }
    val reopened = WatchPublisher(WatchArchive(folder.root), transport)
    reopened.update(true) { weather.copy(generatedAtMillis = time + 1_000, location = place.copy(name = "Prato")) }
    assertEquals(2, transport.sent.size)
    assertTrue(transport.sent.last().contains("Prato"))
    assertFalse(storage.stamp()!!.contains("Prato"))
  }

  @Test fun unErroreDelGeocoderNonSimulaUnTrasferimento() = runTest {
    publisher.update(true) { weather.copy(location = place.copy(name = "Firenze")) }
    publisher.update(true) { weather.copy(generatedAtMillis = time + 500, location = place.copy(name = null)) }
    publisher.update(true) { weather.copy(generatedAtMillis = time + 1_000, location = place.copy(name = "Firenze")) }
    assertEquals(1, transport.sent.size)
  }

  /** Un put fallito può riuscire dopo: tornando al contenuto di prima il polso resterebbe con quello di mezzo. */
  @Test fun dopoUnInvioFallitoAncheIlContenutoDiPrimaRiparte() = runTest {
    val off = full.copy(generatedAtMillis = time + 1, location = full.location!!.copy(alertsStatus = WatchAlertsStatus.OFF))
    publisher.update(true) { full }
    transport.fail = true
    publisher.update(true) { off }
    transport.latePut(true)
    transport.fail = false
    assertTrue("un meteo è già arrivato", publisher.hasDeliveredWeather())
    publisher.update(true) { full.copy(generatedAtMillis = time + 2) }
    assertEquals(2, transport.sent.size)
    publisher.update(true) { full.copy(generatedAtMillis = time + 3) }
    assertEquals("consegnato e registrato", 2, transport.sent.size)
  }

  @Test fun seIlProcessoMuoreDuranteLInvioIlContenutoDiPrimaRiparte() = runTest {
    publisher.update(true) { full }
    val snapshot = folder.newFolder("riavvio")
    transport.onPublish = {
      File(folder.root, FluidWearSync.DirectoryName).copyRecursively(File(snapshot, FluidWearSync.DirectoryName))
    }
    publisher.update(true) { full.copy(generatedAtMillis = time + 1, location = null) }
    transport.onPublish = {}
    val cold = WatchPublisher(WatchArchive(snapshot), transport)
    assertTrue(cold.hasDeliveredWeather())
    cold.update(true) { full.copy(generatedAtMillis = time + 2) }
    assertEquals(3, transport.sent.size)
  }

  /** La cartella in sola lettura ferma le scritture nuove come un disco pieno. */
  @Test fun aDiscoPienoLInvioParteLoStessoELImprontaNonVale() = runTest {
    publisher.update(true) { full }
    val directory = folder.root.resolve(FluidWearSync.DirectoryName)
    assertTrue(directory.setWritable(false, false))
    try {
      publisher.update(true) { full.copy(generatedAtMillis = time + 1, location = null) }
    } finally {
      assertTrue(directory.setWritable(true))
    }
    assertEquals(2, transport.sent.size)
    assertTrue("non si ricomincia dal primo contatto", publisher.hasDeliveredWeather())
    publisher.update(true) { full.copy(generatedAtMillis = time + 2) }
    assertEquals(3, transport.sent.size)
  }

  /** Dopo un wipe nessuno saprebbe che c'è un meteo da ritirare. */
  @Test fun senzaPoterSegnareLInvioNonParteNiente() = runTest {
    assertTrue(folder.root.setWritable(false, false))
    try {
      publisher.update(true) { full }
    } finally {
      assertTrue(folder.root.setWritable(true))
    }
    assertEquals(0, transport.sent.size)
    publisher.update(true) { full }
    assertEquals(1, transport.sent.size)
  }

  @Test fun unInvioTardivoSiRitiraAncheSeIlSegnaleNonSiPuoScrivere() = runTest {
    var scheduled = 0
    val hot = WatchPublisher(storage, transport) { scheduled++ }
    hot.update(true) { full }
    val late = transport.latePut
    storage.clear()
    assertTrue(hot.retryWithdrawal())
    assertTrue(folder.root.setWritable(false, false))
    try {
      late(true)
    } finally {
      assertTrue(folder.root.setWritable(true))
    }
    assertEquals(1, scheduled)
    assertTrue(hot.retryWithdrawal())
    assertEquals(2, transport.deletes)
  }

  @Test fun ilRitiroSiRipeteAncheSeAllAvvioNonSiPuoScrivere() = runTest {
    publisher.update(true) { full }
    storage.clear()
    assertTrue(publisher.retryWithdrawal())
    assertTrue(folder.root.setWritable(false, false))
    val cold = try {
      WatchPublisher(WatchArchive(folder.root), transport)
    } finally {
      assertTrue(folder.root.setWritable(true))
    }
    assertTrue(cold.retryWithdrawal())
    assertEquals(2, transport.deletes)
    assertTrue(cold.retryWithdrawal())
    assertEquals("una volta per processo", 2, transport.deletes)
  }

  @Test fun unaCancellazioneTardivaAnnullaAncheUnImprontaCheNonSiLasciaScrivere() = runTest {
    publisher.update(true) { full }
    storage.clear()
    transport.fail = true
    assertFalse(publisher.retryWithdrawal())
    val late = transport.lateDelete
    transport.fail = false
    publisher.update(true, newCycle = true) { full }
    val stamp = folder.root.resolve(FluidWearSync.DirectoryName).resolve("impronta-stato")
    assertTrue(stamp.setWritable(false, false))
    late()
    assertFalse(publisher.hasDeliveredWeather())
    publisher.update(true) { full.copy(generatedAtMillis = time + 1) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun allerteInizioFineStatoEFixPassanoSubitoMaNonIlSoloOrarioDelControllo() = runTest {
    val alert = WatchAlert("Vento", WatchSeverity.SEVERE, time + 3, time + 4, null, "NWS", null, null)
    val warned = place.copy(alerts = listOf(alert))
    val off = place.copy(alertsStatus = WatchAlertsStatus.OFF, alertsCheckedAtMillis = null, alertsValidUntilMillis = null)
    val sequence = listOf(place, place.copy(alertsCheckedAtMillis = time + 1), warned, warned, warned, place, off, null, off)
    sequence.forEachIndexed { index, location ->
      publisher.update(true) { weather.copy(generatedAtMillis = time + index, location = location) }
    }
    assertEquals(sequence.size - 1, transport.sent.size)
  }

  @Test fun unErroreNonConsumaIlPrimoInvioENonFermaIlProssimoGiro() = runTest {
    publisher.update(true) { error("codec") }
    transport.fail = true
    publisher.update(true) { weather }
    transport.fail = false
    publisher.update(true) { weather }
    assertEquals(1, transport.sent.size)
  }

  @Test fun unInvioInCorsoNonRiscriveDopoLaCancellazione() = runTest {
    val started = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val job = launch { publisher.update(true) { started.complete(Unit); resume.await(); weather } }
    started.await()
    storage.clear()
    publisher.retryWithdrawal()
    resume.complete(Unit)
    job.join()
    assertTrue(transport.sent.isEmpty())
    assertFalse(File(folder.root, FluidWearSync.DirectoryName).exists())
  }

  @Test fun meteoCheDiventaDisponibilePassaSubito() = runTest {
    publisher.update(true) { weather }
    val current = WatchCurrent(15.0, null, null, false, null, null, null, null)
    publisher.update(true) { weather.copy(generatedAtMillis = time + 1, fetchedAtMillis = time,
      staleAfterMillis = time + 500, location = place.copy(current = current)) }
    publisher.update(true) { weather.copy(generatedAtMillis = time + 2) }
    assertEquals(3, transport.sent.size)
  }

  @Test fun attesaDiWorkManagerSenzaMonitorDellArchivio() {
    val event = FluidWearEvent("id-1", "aggiorna", "", time, time + 60_000)
    assertFalse(storage.accept(event, time) { _, _ ->
      assertFalse(Thread.holdsLock(storage))
      assertTrue(storage.pending(event.id, time))
      storage.clear()
    })
    assertFalse(storage.pending(event.id, time))
  }

  @Test fun unaRichiestaNonAncoraAccodataNonVieneConfermataDopoUnRiavvio() {
    val event = FluidWearEvent("id-1", "aggiorna", "", time, time + 60_000)
    val ids = mutableListOf<String>()
    // Lo stato del disco mentre il servizio attende ancora la conferma di WorkManager.
    val snapshot = folder.newFolder("riavvio")
    storage.accept(event, time) { _, _ ->
      val directory = FluidWearSync.DirectoryName
      File(folder.root, directory).copyRecursively(File(snapshot, directory))
    }
    val restarted = WatchArchive(snapshot)
    assertTrue(restarted.accept(event, time + 100) { id, _ -> ids += id })
    assertTrue(restarted.accept(event, time + 200) { id, _ -> ids += id })
    assertEquals(listOf(event.id), ids)
  }

  @Test fun ilWipeLocaleNonAspettaIlPutInVoloMaIlRitiroSi() = runTest {
    val started = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    transport.onPublish = { started.complete(Unit); resume.await() }
    val put = launch { publisher.update(true) { weather } }
    started.await()
    storage.clear()
    assertTrue(storage.needsWithdrawal())
    assertNull(storage.stamp())
    val delete = launch { publisher.retryWithdrawal() }
    kotlinx.coroutines.yield()
    assertEquals(0, transport.deletes)
    resume.complete(Unit)
    put.join()
    delete.join()
    assertEquals(1, transport.deletes)
    assertNull(storage.stamp())
    assertFalse(storage.needsWithdrawal())
  }

  @Test fun unPutTardivoSenzaWipeNonRitiraIlMeteo() {
    assertFalse(storage.latePut(storage.generation))
    assertFalse(storage.needsWithdrawal())
  }

  @Test fun putTardivoDelVecchioAccountFaRipubblicareAncheLoStessoMeteo() = runTest {
    val old = storage.generation
    publisher.update(true) { weather }
    storage.clear()
    publisher.update(true, newCycle = true) { weather }
    assertEquals(2, transport.sent.size)
    assertTrue(storage.latePut(old))
    assertTrue(publisher.retryWithdrawal())
    assertEquals("", storage.stamp())
    val restarted = WatchPublisher(WatchArchive(folder.root), transport)
    restarted.update(true) { weather }
    assertEquals(3, transport.sent.size)
    assertEquals(2, transport.deletes)
  }

  @Test fun unRitiroGiaInVoloNonCancellaIlSegnaleDelPutTardivo() = runTest {
    val old = storage.generation
    publisher.update(true) { weather }
    storage.clear()
    transport.onDelete = { assertTrue(storage.latePut(old)) }
    assertFalse(publisher.retryWithdrawal())
    assertTrue(storage.needsWithdrawal())
    transport.onDelete = {}
    assertTrue(publisher.retryWithdrawal())
    assertEquals(2, transport.deletes)
  }

  @Test fun senzaPubblicazioniLaCancellazioneNonSvegliaPlayServices() = runTest {
    storage.clear()
    publisher.retryWithdrawal()
    assertEquals(0, transport.checks)
    assertEquals(0, transport.deletes)
  }

  @Test fun soloImpronteSuDisco() = runTest {
    publisher.update(true) { weather }
    val archive = File(folder.root, FluidWearSync.DirectoryName)
    val stamp = archive.listFiles()!!.single().readText()
    assertFalse(stamp.contains("Forlì"))
    assertFalse(stamp.contains("Europe/Rome"))
  }

  @Test fun ritiroScollegatoRegistroAzzeratoEConfermaTardivaInnocua() = runTest {
    publisher.update(true) { weather }
    val observed = storage.generation
    val old = storage.bridge()
    old.inbox.confirm("prima")
    transport.available = false
    storage.clear()
    publisher.retryWithdrawal()
    old.inbox.confirm("dopo")
    val late = FluidWearEvent("id-1", "aggiorna", "", time, time + 60_000)
    assertFalse(storage.accept(late, time, observed) { _, _ -> fail("evento precedente al wipe") })
    assertEquals(1, transport.deletes)
    assertFalse(File(folder.root, FluidWearSync.DirectoryName).exists())
    assertNull(storage.bridge().inbox.receiptFor("prima"))
    assertNull(storage.bridge().inbox.receiptFor("dopo"))
    assertFalse(storage.canPublish())
  }

  @Test fun ritiroRiprovatoDopoRiavvioPrimaDiOgniNuovoDato() = runTest {
    publisher.update(true) { weather }
    transport.fail = true
    storage.clear()
    publisher.retryWithdrawal()
    assertFalse(File(folder.root, FluidWearSync.DirectoryName).exists())
    val next = WatchPublisher(WatchArchive(folder.root), transport)
    transport.fail = false
    next.retryWithdrawal()
    assertEquals(2, transport.deletes)
    next.update(true) { weather }
    assertEquals(1, transport.sent.size)
    next.update(true, newCycle = true) { weather }
    assertEquals(2, transport.sent.size)
  }

  @Test fun ilGiroParteSoloConRichiestaAncoraValidaECapabilityRaggiungibile() = runTest {
    val event = FluidWearEvent("id-1", "aggiorna", "", time, time + 60_000)
    storage.accept(event, time) { _, _ -> }
    var runs = 0
    suspend fun refresh(now: Long) = runWatchRefresh(storage, event.id, { now }, transport) { runs++ }
    transport.available = false
    refresh(time)
    transport.available = true
    refresh(time + 60_000)
    assertEquals(0, runs)
    refresh(time)
    assertEquals(1, runs)
    storage.clear()
    publisher.retryWithdrawal()
    refresh(time)
    assertEquals(1, runs)
  }

  /** Chiesto col telefono avanti di un anno: la richiesta piu' recente sarebbe quella fino ad allora, e le nuove non partirebbero. */
  @Test fun unaRichiestaDiDomaniNonFermaQuelleDiAdesso() {
    val now = System.currentTimeMillis()
    val ahead = now + 365L * 24 * 3_600_000L
    assertTrue(storage.accept(FluidWearEvent("domani", "aggiorna", "", ahead, ahead + 60_000), ahead) { _, _ -> })
    assertFalse(storage.pending("domani", now))
    assertTrue(storage.accept(FluidWearEvent("adesso", "aggiorna", "", now, now + 60_000), now) { _, _ -> })
    assertEquals("adesso", storage.latestRequest(now))
  }

  /** Conta quanto dura la richiesta: l'orologio puo' essere avanti sul telefono, e la sua ora non deve farla durare di piu'. */
  @Test fun unOrologioAvantiPuoChiedereDiAggiornare() {
    val now = System.currentTimeMillis()
    for (minutes in listOf(0L, 3L, 10L, 60L, 24L * 60)) {
      val id = "avanti$minutes"
      val at = now + minutes * 60_000L
      assertTrue(id, storage.accept(FluidWearEvent(id, "aggiorna", "", at, at + 60_000), now) { _, _ -> })
      assertTrue(id, storage.pending(id, now + 59_000))
      assertFalse(id, storage.pending(id, now + 60_000))
      assertFalse("dura troppo", storage.accept(FluidWearEvent("lunga$minutes", "aggiorna", "", at, at + 61_000), now) { _, _ -> })
    }
    // Vince l'ultima chiesta davvero, non quella con l'ora piu' avanti.
    assertTrue(storage.accept(FluidWearEvent("ultima", "aggiorna", "", now + 1_000, now + 61_000), now + 1_000) { _, _ -> })
    assertEquals("ultima", storage.latestRequest(now + 1_000))
  }

  @Test fun aggiornaUnaVoltaAnchePrimaDellaRicevutaEPoiDopoRiavvio() = runTest {
    val now = System.currentTimeMillis()
    val event = FluidWearEvent("id-1", "aggiorna", "", now, now + 60_000)
    val ids = mutableListOf<String>()
    fun save(e: FluidWearEvent) = storage.accept(e, now) { id, _ -> ids += id }
    assertFalse(save(event.copy(type = "altro")))
    assertFalse(save(event.copy(expiresAtMillis = now)))
    assertFalse(save(event.copy(expiresAtMillis = null)))
    val failure = runCatching { storage.accept(event, now) { _, _ -> error("WorkManager") } }
    assertTrue(failure.isFailure)
    assertFalse(storage.pending(event.id, now))
    assertTrue(save(event))
    val next = WatchArchive(folder.root)
    val receipt = next.bridge().inbox.handle(event) { e -> next.accept(e, now) { id, _ -> ids += id } }
    assertEquals(FluidWearReceiptOutcome.Registered, receipt.outcome)
    assertEquals(listOf(event.id), ids)
    assertTrue(next.bridge().inbox.receive(event) is FluidWearInboxResult.Repeated)
    assertTrue(next.pending(event.id, now))
    assertFalse(next.pending(event.id, now + 60_000))
    storage.clear()
    publisher.retryWithdrawal()
    assertFalse(storage.pending(event.id, now))
  }
}
