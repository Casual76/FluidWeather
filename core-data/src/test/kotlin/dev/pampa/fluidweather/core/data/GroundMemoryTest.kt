package dev.pampa.fluidweather.core.data

import android.app.Application
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.LastFix
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

  private val now = 1_781_517_600_000L
  private val day = 24 * 3_600_000L
  private suspend fun see(point: GroundPoint, atMillis: Long = now) = store.observeGround(point.copy(seenAtMillis = atMillis), atMillis)

  @Test fun `di un posto resta il terreno piu' preciso, e solo degli ultimi posti`() = runBlocking {
    store.clear()
    see(GroundPoint(43.8, 11.2, 60.0, 1_000.0))
    see(GroundPoint(43.8009, 11.2, 52.0, 30.0))
    assertEquals(listOf(GroundPoint(43.8009, 11.2, 52.0, 30.0, seenAtMillis = now)), store.current().grounds)
    see(GroundPoint(43.8009, 11.2, 80.0, 400.0))
    assertEquals("uno peggiore non lo scalza", 52.0, store.current().grounds.single().elevationMeters, 0.0)
    repeat(BarometerBaselineStore.MAX_GROUNDS) { see(GroundPoint(44.0 + it * 0.01, 11.2, it.toDouble(), 30.0)) }
    assertEquals((0 until BarometerBaselineStore.MAX_GROUNDS).map { it.toDouble() }, store.current().grounds.map { it.elevationMeters })
    // Un posto rivisto torna fra i piu' recenti.
    see(GroundPoint(44.0, 11.2, 0.0, 30.0))
    see(GroundPoint(45.0, 11.2, 99.0, 30.0))
    assertEquals(listOf(0.0, 99.0), store.current().grounds.takeLast(2).map { it.elevationMeters })
  }

  /** I campioni durano trenta giorni: la quota di un posto dove si torna di piu', di uno dove non si torna altrettanto. */
  @Test fun `la quota misurata resta finche' ci si torna, le coordinate non per sempre`() = runBlocking {
    store.clear()
    see(GroundPoint(43.8, 11.2, 15.0, 30.0, altitudeMeters = 60.0))
    see(GroundPoint(43.818, 11.2, 95.0, 30.0, altitudeMeters = 140.0))
    assertEquals(140.0, store.current().altitudeAt(43.8181, 11.2)!!, 0.0)
    for (week in 1..8) see(GroundPoint(43.8181, 11.2, 96.0, 40.0), now + week * 7 * day)
    assertEquals("due mesi dopo l'ultima misura", 140.0, store.current().altitudeAt(43.818, 11.2)!!, 0.0)
    assertNull("casa vecchia", store.current().altitudeAt(43.8, 11.2))
    assertEquals(1, store.current().grounds.size)
    see(GroundPoint(43.818, 11.2, 95.0, 30.0, altitudeMeters = 152.0), now + 57 * day)
    assertEquals("si e' cambiato piano: vale l'ultima", 152.0, store.current().altitudeAt(43.818, 11.2)!!, 0.0)
    store.observeGround(null, now + 100 * day)
    assertEquals("anche senza vederne altri", emptyList<GroundPoint>(), store.current().grounds)

    // Visto col telefono avanti di un anno: scade trenta giorni dopo oggi.
    see(GroundPoint(43.8, 11.2, 15.0, 30.0), now + 365 * day)
    store.observeGround(null, now)
    store.observeGround(null, now + 31 * day)
    assertEquals(emptyList<GroundPoint>(), store.current().grounds)
  }

  /** Casa misurata, l'ufficio a mezzo chilometro, e il giro del meteo che cade per strada con una posizione migliore. */
  @Test fun `la quota di casa non arriva in ufficio passo passo`() = runBlocking {
    store.clear()
    see(GroundPoint(43.8, 11.2, 55.0, 40.0, altitudeMeters = 100.0))
    see(GroundPoint(43.80225, 11.2, 75.0, 12.0))
    see(GroundPoint(43.8045, 11.2, 105.0, 30.0))
    assertEquals(listOf(100.0, null), store.current().grounds.map { it.altitudeMeters })
    assertEquals("casa non si e' mossa", 43.8, store.current().grounds.first().latitude, 0.0)
    assertNull(store.current().altitudeAt(43.8045, 11.2))
    see(GroundPoint(43.8005, 11.2, 56.0, 12.0, altitudeMeters = 101.0))
    assertEquals("misurata meglio, li' accanto", 101.0, store.current().altitudeAt(43.8, 11.2)!!, 0.0)
  }

  @Test fun `il terreno tiene spento il GPS solo se c'e' una quota da cui contare`() = runBlocking {
    store.clear()
    see(GroundPoint(43.9, 11.2, 95.0, 30.0))
    assertFalse("tarato al chiuso", store.current().knowsGroundAt(43.9, 11.2))
    see(GroundPoint(43.8, 11.2, 15.0, 30.0, altitudeMeters = 60.0))
    assertTrue(store.current().knowsGroundAt(43.9, 11.2))
    assertFalse(store.current().knowsGroundAt(43.95, 11.2))
    see(GroundPoint(44.0, 11.2, 95.0, 1_000.0))
    assertFalse("con sole celle il punto potrebbe essere quello di fronte", store.current().knowsGroundAt(44.0, 11.2))
    // In montagna il motore a quel dislivello non crede: la quota va misurata.
    see(GroundPoint(44.2, 11.2, 1_355.0, 30.0))
    assertFalse("milletrecento metri piu' su", store.current().knowsGroundAt(44.2, 11.2))
    // Misurata lassu', il paese accanto si conta da li'; ma chi torna a valle lo si conta anche da casa.
    see(GroundPoint(44.2, 11.2, 1_355.0, 30.0, altitudeMeters = 1_400.0), now + 1)
    see(GroundPoint(44.25, 11.2, 1_255.0, 30.0), now + 2)
    assertTrue("dal rifugio misurato", store.current().knowsGroundAt(44.25, 11.2))
    store.observeAltitude(60.0, 43.8 to 11.2)
    assertFalse("il motore puo' contare anche da casa", store.current().knowsGroundAt(44.25, 11.2))
  }

  /** Casa e la palestra sotto casa, a duecento metri e trenta di dislivello: due posti, e ognuno ha la sua quota. */
  @Test fun `fra due posti vicini vale il piu' vicino`() = runBlocking {
    for (places in listOf(listOf(43.8 to 60.0, 43.803 to 90.0), listOf(43.803 to 90.0, 43.8 to 60.0))) {
      store.clear()
      for ((latitude, altitude) in places) see(GroundPoint(latitude, 11.2, altitude - 45, 30.0, altitudeMeters = altitude))
      assertEquals(60.0, store.current().altitudeAt(43.8005, 11.2)!!, 0.0)
      assertEquals(90.0, store.current().altitudeAt(43.8025, 11.2)!!, 0.0)
    }
  }

  private fun bundle(takenAt: Long, hours: Iterable<Int>, hpa: (Int) -> Double?) = ForecastBundle(
    "open-meteo", takenAt, 43.8, 11.2, hours.map { HourlyPoint(now + it * 3_600_000L, pressureMslHpa = hpa(it)) },
  )

  @Test fun `la pressione prevista resta quella dei posti dove si era`() = runBlocking {
    store.clear()
    assertNull(store.current().forecast.at(now))
    store.observeForecast(bundle(now, -24..48) { 1_010.0 + it }, now)
    assertEquals(1_010.5, store.current().forecast.at(now + 1_800_000L)!!, 1e-9)
    // Tre ore dopo, altrove: da qui in poi vale la nuova, le ore gia' passate restano.
    store.observeForecast(bundle(now + 3 * 3_600_000L, -21..51) { if (it == 40) null else 1_000.0 }, now + 3 * 3_600_000L)
    val moved = store.current().forecast
    assertEquals(1_005.0, moved.at(now - 5 * 3_600_000L)!!, 0.0)
    assertEquals(1_000.0, moved.at(now + 5 * 3_600_000L)!!, 0.0)
    assertEquals("un'ora che manca", 1_000.0, moved.at(now + 40 * 3_600_000L)!!, 0.0)
    assertEquals("senza rete da giorni vale l'ultima", 1_000.0, moved.at(now + 30 * day)!!, 0.0)
    // La Home tiene in mano l'istantanea di prima: non dice niente di nuovo, e la storia resta.
    store.observeForecast(bundle(now, -24..48) { 990.0 }, now + 4 * 3_600_000L)
    assertEquals(moved, store.current().forecast)
    // L'orologio era avanti di tre ore: cio' che si e' scritto allora non zittisce la previsione di oggi.
    store.observeForecast(bundle(now, -24..48) { 990.0 }, now)
    assertEquals(990.0, store.current().forecast.at(now - 5 * 3_600_000L)!!, 0.0)
    store.observeForecast(bundle(now + 60 * day, -24..48) { null }, now + 60 * day)
    assertEquals("una previsione vuota non cancella", 990.0, store.current().forecast.at(now)!!, 0.0)
  }

  @Test fun `la quota di casa sa dov'e' casa`() = runBlocking {
    store.clear()
    assertNull(store.current().referencePlace)
    store.observeAltitude(60.0, 43.8 to 11.2)
    assertEquals(60.0, store.current().referenceAltitudeMeters!!, 0.0)
    assertEquals(43.8 to 11.2, store.current().referencePlace)
    // Li' il GPS che balla si insegue piano; trenta metri piu' su, in un altro posto, e' un'altra quota e non la media fra le due.
    store.observeAltitude(70.0, 43.8 to 11.2)
    assertEquals(61.0, store.current().referenceAltitudeMeters!!, 1e-9)
    store.observeAltitude(90.0, 43.818 to 11.2)
    assertEquals(90.0, store.current().referenceAltitudeMeters!!, 0.0)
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
