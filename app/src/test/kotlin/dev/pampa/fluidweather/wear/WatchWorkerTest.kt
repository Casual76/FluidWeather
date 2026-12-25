package dev.pampa.fluidweather.wear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal class WatchTestApplication : Application(), WatchRuntime {
  val sender = FakeWatchTransport()
  override val graph by lazy { AppGraph(this, { WatchPhone(this, it, sender) }) }
  var recover: suspend () -> Boolean = { false }
  override suspend fun ensureStorageRecovered() = recover()
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = WatchTestApplication::class)
class WatchWorkerTest {
  private val app = ApplicationProvider.getApplicationContext<WatchTestApplication>()
  private val now = System.currentTimeMillis()
  private val event = FluidWearEvent("id-1", "aggiorna", "", now, now + 60_000)
  private val archive get() = app.graph.watchPhone.archive

  @Before fun init() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
  }

  @After fun close() {
    app.graph.applicationScope.cancel()
  }

  @Test fun ilServizioAccodaUnaSolaRichiestaPerDueTiri() = runBlocking {
    val service = Robolectric.buildService(WatchPhoneService::class.java).create()
    try {
      val phone = service.get()
      val manager = WorkManager.getInstance(app)
      assertFalse(phone.onEvent(event.copy(type = "altro")))
      assertTrue(phone.onEvent(event))
      assertTrue(phone.onEvent(event.copy(id = "id-2")))
      assertTrue(archive.pending(event.id, now))
      assertTrue(archive.pending("id-2", now))
      val works = manager.getWorkInfosForUniqueWork("watch-refresh").get()
      assertEquals(1, works.size)
      assertFalse(works.single().state.isFinished)
    } finally {
      service.destroy()
    }
  }

  private suspend fun runWorker() = TestListenableWorkerBuilder<WatchRefreshWorker>(app)
    .build().doWork()

  @Test fun unEventoScadutoNonRecuperaNeLeggeDati() = runBlocking {
    val old = event.copy(createdAtMillis = now - 90_000, expiresAtMillis = now - 30_000)
    assertTrue(archive.accept(old, now - 80_000) { _, _ -> })
    app.recover = { throw AssertionError("richiesta scaduta") }
    assertEquals(ListenableWorker.Result.success(), runWorker())
    assertEquals(0, app.sender.checks)
  }

  @Test fun unWipeCancellaLaRichiestaAncheSeIlWorkerEraGiaInCoda() = runBlocking {
    archive.accept(event, now) { _, _ -> }
    archive.clear()
    assertEquals(ListenableWorker.Result.success(), runWorker())
    assertEquals(0, app.sender.checks)
  }

  @Test fun riprovaIlRecuperoMaNonUnGiroInvalidato() = runBlocking {
    archive.accept(event, now) { _, _ -> }
    assertEquals(ListenableWorker.Result.retry(), runWorker())
    app.recover = { error("disco") }
    assertEquals(ListenableWorker.Result.retry(), runWorker())
    app.recover = { throw WeatherWipeInvalidatedException() }
    assertEquals(ListenableWorker.Result.success(), runWorker())
    assertEquals(0, app.sender.checks)
  }

  @Test fun ilWorkerDiRitiroRiprovaFincheIlDatoScompare() = runBlocking {
    archive.bridge().inbox.confirm("prima")
    archive.clear()
    suspend fun retry() = TestListenableWorkerBuilder<WatchWithdrawalWorker>(app).build().doWork()
    app.sender.fail = true
    assertEquals(ListenableWorker.Result.retry(), retry())
    assertTrue(archive.needsWithdrawal())
    app.sender.fail = false
    assertEquals(ListenableWorker.Result.success(), retry())
    assertFalse(archive.needsWithdrawal())
    assertEquals(ListenableWorker.Result.success(), retry())
    assertEquals(2, app.sender.deletes)
  }

  @Test fun ilRitiroAttendeLoSbloccoDeiDati() = runBlocking {
    val unlocked = CompletableDeferred<Boolean>()
    app.sender.onDelete = { unlocked.complete(app.graph.wipeGuard.generation() % 2 == 0L) }
    archive.bridge().inbox.confirm("prima")
    app.graph.wipeAllData()
    assertTrue(withTimeout(5_000) { unlocked.await() })
  }

  @Test fun ritiroFallitoAccodaUnSoloLavoroPersistente() = runBlocking {
    val manager = WorkManager.getInstance(app)
    app.sender.fail = true
    archive.bridge().inbox.confirm("prima")
    app.graph.wipeAllData()
    assertTrue(archive.needsWithdrawal())
    val scheduled = withTimeoutOrNull(5_000) {
      while (manager.getWorkInfosForUniqueWork("watch-withdraw").get().isEmpty()) delay(25)
      true
    }
    assertEquals(true, scheduled)
    assertEquals(1, manager.getWorkInfosForUniqueWork("watch-withdraw").get().count { !it.state.isFinished })
  }
}
