package dev.pampa.fluidweather.wear

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.cycle.GpsCycle
import dev.pampa.fluidweather.core.cycle.PointSource
import dev.pampa.fluidweather.core.cycle.ResolvedPoint
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.pampai.StorageGuardToken
import dev.pampa.fluidweather.wear.contract.WatchAlertsStatus
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import kotlinx.coroutines.*
import kotlinx.coroutines.test.TestScope
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchPhoneTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph = AppGraph(app)
  private val sender = FakeWatchTransport()
  private val scope = TestScope()
  private val now = 1_800_000_000_000L
  private var clock = now
  private val point = ResolvedPoint("gps", 43.8, 11.2, PointSource.LAST_FIX)
  private var valid = true
  private var rounds = 0
  private var onCapture: suspend () -> Unit = {}
  private fun cycle() = GpsCycle(graph.wipeGuard.generation(), point, "Firenze",
    alerts = CapResolution(emptyList(), coverage = AlertCoverage.COVERED, downloadedAtMillis = clock),
    cadenceMillis = 900_000L, startedAtMillis = clock)

  private fun phone() = WatchPhone(app, graph, sender, { clock }, scope, captureToken = {
    onCapture()
    StorageGuardToken(null, graph.wipeGuard.generation(), 0, 0)
  }, validToken = { valid }, manual = { rounds++; cycle() })

  private fun decoded() = (WatchWeatherCodec.decode(sender.sent.last().encodeToByteArray()) as WatchWeatherCodec.Ok).value

  @Before fun init() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    graph.lastFixStore.record(LastFix(point.latitude, point.longitude, now))
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = true))
    graph.unitsStore.setTemperature(TemperatureUnit.CELSIUS)
  }

  @After fun close() {
    scope.cancel()
    graph.applicationScope.cancel()
  }

  @Test fun avvioAFreddoNonSostituisceIlControlloValidoConDatiParziali() = runBlocking {
    val first = phone()
    first.detect()
    first.update(cycle())
    assertEquals(WatchAlertsStatus.OK, decoded().location!!.alertsStatus)
    clock += 2_000
    val next = phone()
    next.detect()
    next.update()
    assertEquals(1, sender.sent.size)
    graph.lastFixStore.clear()
    next.update()
    assertEquals(2, sender.sent.size)
    assertFalse(decoded().locationAvailable)
  }

  @Test fun primaInstallazionePuoInviareAnchePrimaDelGiro() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update()
    assertTrue(decoded().locationAvailable)
  }

  @Test fun wipeTraGiroETokenNonApreIlBloccoNeInviaLaVecchiaPosizione() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    val old = cycle()
    onCapture = {
      graph.wipeGuard.wipe { phone.clear() }
    }
    phone.update(old)
    assertFalse(phone.archive.canPublish())
    assertEquals(1, sender.sent.size)
  }

  @Test fun laScomparsaConfermataDimenticaIlNodoAncheAlRiavvio() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    assertTrue(phone.archive.known())
    sender.available = false
    phone.detect(confirmedChange = true)
    assertFalse(WatchArchive(app.noBackupFilesDir).known())
    assertEquals(WatchStatus.NONE, phone.status.value)
    // L'impronta serve ancora per il ritiro se l'utente cancella i dati a orologio assente.
    phone.clear()
    assertFalse(phone.archive.canPublish())
  }

  @Test fun ilTokenInvalidatoNonAutorizzaLaPubblicazione() = runBlocking {
    val phone = phone()
    phone.detect()
    valid = false
    phone.update(cycle())
    assertTrue(sender.sent.isEmpty())
    valid = true
    phone.update(cycle())
    assertEquals(1, sender.sent.size)
  }

  @Test fun unNodoTemporaneamenteIrraggiungibileNonFermaGliInviiSuccessivi() = runBlocking {
    val phone = phone()
    phone.detect()
    sender.available = false
    phone.update(cycle())
    assertEquals(WatchStatus.INSTALLED, phone.status.value)
    sender.available = true
    phone.update(cycle())
    assertEquals(1, sender.sent.size)
  }

  @Test fun composizioneFallitaMantieneAttesaECancellazioneLaFerma() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    graph.unitsStore.setTemperature(TemperatureUnit.FAHRENHEIT)
    clock += 1_000
    phone.update()
    val waiting = scope.coroutineContext.job.children.single()
    assertTrue(waiting.isActive)
    valid = false
    phone.update()
    assertTrue(waiting.isActive)
    phone.clear()
    assertTrue(waiting.isCancelled)
  }

  @Test fun unGiroRecenteRispondeSubitoEDopoTreMinutiSiRifa() = runBlocking {
    val phone = phone()
    phone.detect()
    phone.update(cycle())
    suspend fun pull(id: String) {
      phone.archive.accept(FluidWearEvent(id, "aggiorna", "", clock, clock + 60_000), clock) { _, _ -> }
      phone.refresh(id)
    }
    clock += 179_999
    pull("uno")
    assertEquals(0, rounds)
    assertEquals(2, sender.sent.size)
    clock++
    pull("due")
    assertEquals(1, rounds)
    assertEquals(3, sender.sent.size)
    clock++
    pull("tre")
    assertEquals(1, rounds)
    assertEquals(4, sender.sent.size)
  }
}
