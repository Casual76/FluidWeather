package dev.pampa.fluidweather.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.pampa.fluidweather.core.model.RoutineWindow
import java.io.File
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProvisionalFlowGateTest {

  @Test
  fun routineWindowStoreSuppressesProvisionalRemoteRowsDuringApplyAndRollback() = runBlocking {
    val dir = Files.createTempDirectory("fw-provisional-routine-test").toFile()
    val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val gate = MutableStateFlow(false)
      val dataStore = PreferenceDataStoreFactory.create(
        scope = dsScope,
        produceFile = { File(dir, "routine_windows.preferences_pb") },
      )
      val store = RoutineWindowStore(dataStore, provisionalGate = gate)
      val localRoutine = RoutineWindow(
        id = "local-1",
        name = "Corsa Locale",
        daysOfWeek = setOf(DayOfWeek.MONDAY),
        start = LocalTime.of(7, 0),
        end = LocalTime.of(8, 0),
      )
      val provisionalRemote = RoutineWindow(
        id = "remote-unconfirmed",
        name = "Routine Provvisoria Di A",
        daysOfWeek = setOf(DayOfWeek.FRIDAY),
        start = LocalTime.of(9, 0, 10),
        end = LocalTime.of(9, 0, 50),
      )
      store.replaceAll(listOf(localRoutine))

      val observed = mutableListOf<List<RoutineWindow>>()
      val firstSeen = CompletableDeferred<Unit>()
      val afterRollbackSeen = CompletableDeferred<Unit>()
      val collector = launch(Dispatchers.Default) {
        store.windows.collect { list ->
          synchronized(observed) { observed += list }
          if (list.any { it.id == "local-1" }) {
            if (!firstSeen.isCompleted) firstSeen.complete(Unit)
            else if (!afterRollbackSeen.isCompleted) afterRollbackSeen.complete(Unit)
          }
        }
      }
      try {
        withTimeout(3_000L) { firstSeen.await() }

        // Apre la finestra provvisoria, scrive il Momento remoto in DataStore, poi esegue rollback
        // a `localRoutine` e solo DOPO riapre il gate: la UI non deve MAI vedere `remote-unconfirmed`!
        gate.value = true
        store.replaceAll(listOf(provisionalRemote))
        assertEquals(listOf(provisionalRemote), store.current()) // lettura raw per il motore resta libera
        store.rollbackRestored(snapshot = listOf(localRoutine), written = listOf(provisionalRemote))
        gate.value = false

        withTimeout(3_000L) { afterRollbackSeen.await() }
        val allSeenIds = synchronized(observed) { observed.flatten().map { it.id } }
        assertFalse("Il Momento provvisorio non deve MAI essere emesso alla UI durante apply", "remote-unconfirmed" in allSeenIds)
        assertTrue(allSeenIds.contains("local-1"))
      } finally {
        collector.cancel()
      }
    } finally {
      dsScope.cancel()
      dir.deleteRecursively()
    }
  }

  @Test
  fun fusionSettingsStoreNullResetEmitsWhenGateIsOpenAndSuspendsWhenProvisional() = runBlocking {
    val dir = Files.createTempDirectory("fw-provisional-fusion-null-test").toFile()
    val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    try {
      val gate = MutableStateFlow(false)
      val dataStore = PreferenceDataStoreFactory.create(
        scope = dsScope,
        produceFile = { File(dir, "fusion_settings.preferences_pb") },
      )
      val store = FusionSettingsStore(dataStore, provisionalGate = gate)
      store.setOnlyProvider("ecmwf")

      val observed = mutableListOf<String?>()
      val sawEcmwf = CompletableDeferred<Unit>()
      val sawNullReset = CompletableDeferred<Unit>()
      val collector = launch(Dispatchers.Default) {
        store.onlyProviderId.collect { value ->
          synchronized(observed) { observed += value }
          if (value == "ecmwf" && !sawEcmwf.isCompleted) {
            sawEcmwf.complete(Unit)
          } else if (sawEcmwf.isCompleted && value == null && !sawNullReset.isCompleted) {
            sawNullReset.complete(Unit)
          }
        }
      }
      try {
        withTimeout(3_000L) { sawEcmwf.await() }

        // Reset a `null` ("tutti i provider") con gate aperto DEVE essere emesso alla UI!
        store.setOnlyProvider(null)
        withTimeout(3_000L) { sawNullReset.await() }
        assertEquals(null, synchronized(observed) { observed.last() })

        // Durante finestra provvisoria un valore provvisorio ("secret_provider") e il suo rollback a `null`
        // NON devono mai raggiungere la UI.
        gate.value = true
        store.setOnlyProvider("secret_provider")
        assertEquals("secret_provider", store.currentOnlyProviderId())
        store.setOnlyProvider(null)
        gate.value = false

        val seenAll = synchronized(observed) { observed.toList() }
        assertFalse("Il provider provvisorio non deve MAI essere emesso alla UI", "secret_provider" in seenAll)
        assertTrue("Il valore nullo legittimo deve comparire nelle emissioni osservate", null in seenAll)
      } finally {
        collector.cancel()
      }
    } finally {
      dsScope.cancel()
      dir.deleteRecursively()
    }
  }
}
