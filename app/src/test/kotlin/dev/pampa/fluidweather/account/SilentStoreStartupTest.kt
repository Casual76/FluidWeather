package dev.pampa.fluidweather.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.model.Place
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 2.2.1 · Il grafo vero con uno Store che c'e' ma sull'accesso risponde sempre «per ora non disponibile» (la 2.0.1 con la
 * R39.5, o uno Store che ha perso la sua chiave). Fino alla 2.2.0 la pagina restava vuota e barometro, avvisi e widget fermi.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SilentStoreStartupTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var graph: AppGraph

  @Before fun signedInOnceThenSilent() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    // Il segno lasciato dalla sincronizzazione: questi dati sono dell'account di Ada.
    assertTrue(WipeSafeSyncStore.forApp(app).bindOwnerForBackupRestoreStrict("acc-ada"))
    FakePampaStore.install(signedIn = true)
    FakePampaStore.silent = true
    graph = AppGraph(app)
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    FakePampaStore.remove()
  }

  @Test fun theAppOpensWithItsData() = runBlocking {
    graph.savedLocationsRepository.save(Place(1L, "Firenze", "Toscana", 43.77, 11.25))
    assertFalse("legata a un account e non confermata: parte chiusa", graph.isAllStorageReady())

    // La stessa strada della Home, dei widget, del barometro e del riepilogo. Il limite e' 3 secondi: il doppio, per una macchina lenta.
    withTimeout(2 * FluidWeatherSyncService.STARTUP_ANSWER_LIMIT_MILLIS) { assertTrue(graph.recoverStorageOnStartup()) }

    assertTrue(graph.isAllStorageReady())
    assertEquals(listOf("Firenze"), withTimeout(5_000L) { graph.savedLocationsRepository.places.first() }.filterNot { it.isGps }.map { it.name })
  }

  @Test fun aWipeAlreadyConfirmedStillComesFirst() = runBlocking {
    graph.backupService.beginWipeMarkerStrict(includeProfile = true)
    assertTrue(graph.backupService.isFinishingRemoteExit())
    assertFalse(graph.recoverStorageOnStartup())
    assertFalse(graph.isAllStorageReady())
  }
}
