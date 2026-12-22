package dev.pampa.fluidweather.core.data

import android.app.Application
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.LastFix
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Cio' che il barometro ricorda dei posti: la quota di casa con le sue coordinate, e il terreno di quelli visti. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GroundMemoryTest {
  private val app = RuntimeEnvironment.getApplication()
  private val store = BarometerBaselineStore(app)

  @Test fun `di un posto resta il terreno piu' preciso, e solo degli ultimi posti`() = runBlocking {
    store.clear()
    store.observeGround(GroundPoint(43.8, 11.2, 60.0, 1_000.0))
    store.observeGround(GroundPoint(43.8009, 11.2, 52.0, 30.0))
    assertEquals(listOf(GroundPoint(43.8009, 11.2, 52.0, 30.0)), store.current().grounds)
    store.observeGround(GroundPoint(43.8009, 11.2, 80.0, 400.0))
    assertEquals("uno peggiore non lo scalza", 52.0, store.current().grounds.single().elevationMeters, 0.0)
    repeat(BarometerBaselineStore.MAX_GROUNDS) { store.observeGround(GroundPoint(44.0 + it * 0.01, 11.2, it.toDouble(), 30.0)) }
    assertEquals((0 until BarometerBaselineStore.MAX_GROUNDS).map { it.toDouble() }, store.current().grounds.map { it.elevationMeters })
    // Un posto rivisto torna fra i piu' recenti.
    store.observeGround(GroundPoint(44.0, 11.2, 0.0, 30.0))
    store.observeGround(GroundPoint(45.0, 11.2, 99.0, 30.0))
    assertEquals(listOf(0.0, 99.0), store.current().grounds.takeLast(2).map { it.elevationMeters })
  }

  @Test fun `la quota di casa sa dov'e' casa`() = runBlocking {
    store.clear()
    assertNull(store.current().referencePlace)
    store.observeAltitude(60.0, 43.8 to 11.2)
    assertEquals(60.0, store.current().referenceAltitudeMeters!!, 0.0)
    assertEquals(43.8 to 11.2, store.current().referencePlace)
  }

  @Test fun `la precisione e' di quella posizione e non della prossima`() = runBlocking {
    val fixes = LastFixStore(app)
    fixes.clear()
    fixes.record(LastFix(43.8, 11.2, 1_000L, accuracyMeters = 25.0))
    assertEquals(25.0, fixes.current()!!.accuracyMeters!!, 0.0)
    fixes.record(LastFix(43.8, 11.2, 1_000L))
    assertEquals("la stessa, riletta senza", 25.0, fixes.current()!!.accuracyMeters!!, 0.0)
    fixes.record(LastFix(43.8, 11.2, 2_000L))
    assertNull(fixes.current()!!.accuracyMeters)
  }
}
