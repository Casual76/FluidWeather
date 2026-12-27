package dev.pampa.fluidweather

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.pampa.fluidweather.aggiornamento.KeystoreFinto
import dev.pampa.fluidweather.core.model.RoutineWindow
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «Cancella tutti i dati» toglie anche le chiavi dei servizi, e lascia quello che la descrizione dice che resta. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WipeKeysTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph: AppGraph

  init {
    KeystoreFinto.installa()
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    graph = AppGraph(app)
  }

  @After fun stop() {
    graph.applicationScope.cancel()
    KeystoreFinto.togli()
  }

  @Test fun cancellareTuttoToglieAncheLeChiavi() = runBlocking {
    val gym = RoutineWindow("palestra", "Palestra", setOf(DayOfWeek.MONDAY), LocalTime.of(18, 0), LocalTime.of(19, 0))
    graph.routineWindowStore.upsert(gym)
    graph.providerKeysStore.set("openweathermap", "chiave-di-prova")
    assertEquals(mapOf("openweathermap" to "chiave-di-prova"), graph.providerKeysStore.current())

    graph.wipeAllData()

    assertEquals(emptyMap<String, String>(), graph.providerKeysStore.current())
    assertEquals(listOf(gym), graph.routineWindowStore.windows.first())
  }
}
