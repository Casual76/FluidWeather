package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearInboxResult
import dev.antigravity.fluidengine.wear.sync.FluidWearReceiptOutcome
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
  var deletes = 0
  var fail = false
  val sent = mutableListOf<String>()
  override suspend fun status() = if (available) WatchStatus.INSTALLED else WatchStatus.NONE
  override suspend fun reachable(): Boolean {
    checks++
    return available
  }
  override suspend fun publish(payload: String) {
    check(!fail)
    sent += payload
  }
  override suspend fun withdraw() {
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
    publisher.clear()
    resume.complete(Unit)
    job.join()
    assertTrue(transport.sent.isEmpty())
    assertFalse(File(folder.root, FluidWearSync.DirectoryName).exists())
  }

  @Test fun senzaPubblicazioniLaCancellazioneNonSvegliaPlayServices() = runTest {
    publisher.clear()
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
    publisher.clear()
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
    publisher.clear()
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
    publisher.clear()
    refresh(time)
    assertEquals(1, runs)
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
    publisher.clear()
    assertFalse(storage.pending(event.id, now))
  }
}
