package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import java.io.File
import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** «Cancella tutti i dati» e l'uscita dall'account con gli avvisi ancora in tendina: dicono dove si e' e che cosa si fa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT")
class WipeTrayTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val notifications = app.getSystemService(NotificationManager::class.java)
  private val graph: AppGraph

  init {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    graph = AppGraph(app)
  }

  @After fun stop() = graph.applicationScope.cancel()

  private fun tray() = notifications.activeNotifications.map { "${it.notification.extras.getCharSequence("android.title")}" }

  private fun leave(wipe: suspend () -> Unit) = runBlocking {
    val until = System.currentTimeMillis() + 3 * 3_600_000L
    graph.systemNotifier.post(AppNotification(NotificationChannelKind.PRECIPITATION, 200, "Pioggia in arrivo · Mare", "Verso le 15:00 (95%)", expiresAtMillis = until))
    graph.systemNotifier.post(AppNotification(NotificationChannelKind.PRECIPITATION, 70_001, "Palestra: pioggia prevista", "17:00–18:00", sensitive = true, expiresAtMillis = until))
    graph.systemNotifier.post(AppNotification(NotificationChannelKind.OFFICIAL_ALERTS, 301, "Allerta arancione · Vento · Firenze", "Fino a domani", expiresAtMillis = until))
    assertEquals(3, tray().size)
    wipe()
    assertEquals(emptyList<String>(), tray())
  }

  @Test fun deletingEverythingEmptiesTheTray() = leave { graph.wipeAllData() }

  @Test fun signingOutEmptiesTheTray() = leave { graph.wipeOnRemoteSignOut() }

  // --- 2.2.1 · L'archivio della mappa: dice dove si e' guardato, e nell'indirizzo delle tessere c'e' la chiave API ---

  private val mapFiles = listOf("mbgl-offline.db", "mbgl-offline.db-journal").map { File(app.filesDir, it) }

  private fun forgetsTheMap(wipe: suspend () -> Unit) = runBlocking {
    app.filesDir.mkdirs()
    mapFiles.forEach { it.writeText("tessera") }
    wipe()
    assertEquals(emptyList<File>(), mapFiles.filter { it.exists() })
  }

  @Test fun deletingEverythingForgetsTheMap() = forgetsTheMap { graph.wipeAllData() }

  @Test fun signingOutForgetsTheMap() = forgetsTheMap { graph.wipeOnRemoteSignOut() }

  /** «Rimuovi» accanto alla chiave. Qui il Keystore di Android non c'e' e la cassaforte non si apre: conta che la mappa vada via prima. */
  @Test fun removingAKeyForgetsTheMap() = forgetsTheMap { runCatching { graph.providerKeysStore.set("openweathermap", null) } }

  /** Un file che non si cancella: l'uscita non risulta finita (l'engine la rifa' solo se il gestore lancia), e il giro dopo la finisce. */
  @Test fun aSignOutThatCannotFinishSaysSo() = runBlocking {
    val stuck = File(app.filesDir, "mbgl-offline.db")
    assertTrue(File(stuck, "dentro").mkdirs())
    assertTrue(runCatching { graph.wipeOnRemoteSignOut() }.exceptionOrNull() is IOException)

    stuck.deleteRecursively()
    graph.wipeOnRemoteSignOut()
    assertFalse(stuck.exists())
  }
}
