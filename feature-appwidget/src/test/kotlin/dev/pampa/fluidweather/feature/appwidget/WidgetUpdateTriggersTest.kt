package dev.pampa.fluidweather.feature.appwidget

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Ondata 2c-3 · R1 della review: i trigger del bus dei widget. Una sorgente che lancia (Room con il disco pieno) non
 * ferma le altre e non arriva al processo; il barometro ridisegna solo i tre widget che lo leggono, a passi di almeno un
 * quarto d'ora, e solo dove il barometro vale.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WidgetUpdateTriggersTest {

  @Test
  fun `una sorgente che lancia non ferma le altre e torna dopo l'attesa`() = runTest {
    var attempts = 0
    val failing = flow {
      attempts++
      if (attempts == 1) throw IOException("database or disk is full")
      emit("barometro di nuovo vivo")
    }
    val snapshots = MutableSharedFlow<Long>()
    var received = 0
    val job = launch { widgetRefreshTriggers(snapshots, failing).collect { received++ } }
    runCurrent()
    snapshots.emit(1L)
    snapshots.emit(2L)
    runCurrent()
    assertEquals("le istantanee passano anche col barometro caduto", 2, received)
    advanceTimeBy(6_000L)
    runCurrent()
    assertEquals("dopo l'attesa la sorgente caduta si riaggancia", 3, received)
    assertEquals(2, attempts)
    snapshots.emit(3L)
    runCurrent()
    assertEquals(4, received)
    job.cancel()
  }

  @Test
  fun `una sorgente che cade sempre riprova piano, senza girare a vuoto`() = runTest {
    var attempts = 0
    val broken = flow<Unit> {
      attempts++
      throw IOException("database disk image is malformed")
    }
    val job = launch { broken.resilientWidgetTrigger().collect { } }
    advanceTimeBy(3_600_000L)
    runCurrent()
    assertTrue("$attempts tentativi in un'ora", attempts in 5..15)
    job.cancel()
  }

  @Test
  fun `un annullamento che non e' del collettore si riprova, come un guasto`() = runTest {
    // Un timeout o una guardia del wipe dentro la sorgente lanciano CancellationException senza che il bus sia annullato:
    // la sorgente non deve restare spenta per sempre.
    var attempts = 0
    val flaky = flow {
      attempts++
      if (attempts == 1) throw CancellationException("Assessment invalidated")
      emit(Unit)
    }
    var received = 0
    val job = launch { flaky.resilientWidgetTrigger().collect { received++ } }
    advanceTimeBy(6_000L)
    runCurrent()
    assertEquals(2, attempts)
    assertEquals(1, received)
    job.cancel()
  }

  @Test
  fun `annullato il collettore, la sorgente non si riprova piu'`() = runTest {
    var attempts = 0
    val broken = flow<Unit> {
      attempts++
      throw IOException("database or disk is full")
    }
    val job = launch { broken.resilientWidgetTrigger().collect { } }
    runCurrent()
    assertEquals(1, attempts)
    job.cancel()
    advanceTimeBy(3_600_000L)
    runCurrent()
    assertEquals(1, attempts)
    assertTrue(job.isCancelled)
  }

  @Test
  fun `dopo un'emissione l'attesa torna breve, anche dopo tanti guasti`() = runTest {
    // Nove guasti di fila portano l'attesa al tetto; la sorgente poi si riprende ed emette. Un guasto isolato ore dopo
    // deve aspettare di nuovo pochi secondi, non un quarto d'ora.
    var attempts = 0
    val starts = mutableListOf<Long>()
    val source = flow {
      attempts++
      starts += testScheduler.currentTime
      when {
        attempts <= 9 -> throw IOException("guasto $attempts")
        attempts == 10 -> {
          emit(Unit)
          throw IOException("guasto isolato dopo la ripresa")
        }
        else -> emit(Unit)
      }
    }
    val job = launch { source.resilientWidgetTrigger().collect { } }
    advanceTimeBy(4 * 3_600_000L)
    runCurrent()
    assertTrue("tentativi: $attempts", attempts >= 11)
    val pause = starts[10] - starts[9]
    assertTrue("dopo la ripresa l'attesa e' di ${pause / 1000} s", pause <= 5_000L)
    job.cancel()
  }

  @Test
  fun `il barometro ridisegna al piu' una volta per passo, e una raffica di taratura e' un passo solo`() = runTest {
    assertTrue(BAROMETER_TICK_MILLIS in 15 * 60_000L..30 * 60_000L)
    val t0 = (1_788_330_000_000L / BAROMETER_TICK_MILLIS) * BAROMETER_TICK_MILLIS
    val burst = (0 until 600).map { t0 + it * 1_000L }
    val samples = listOf<Long?>(null) + burst + listOf(t0 + BAROMETER_TICK_MILLIS, t0 + BAROMETER_TICK_MILLIS + 60_000L, t0 + 2 * BAROMETER_TICK_MILLIS + 1L)
    val ticks = barometerWidgetTicks(flowOf(*samples.toTypedArray()), applies = { true }).toList()
    assertEquals(3, ticks.size)
    assertEquals(ticks.distinct(), ticks)
  }

  @Test
  fun `fuori dal GPS col barometro non c'e' nessun passo`() = runTest {
    val t0 = 1_788_330_000_000L
    val samples = (0..5).map<Int, Long?> { t0 + it * BAROMETER_TICK_MILLIS }
    assertTrue(barometerWidgetTicks(flowOf(*samples.toTypedArray()), applies = { false }).toList().isEmpty())
    var gps = false
    val mixed = barometerWidgetTicks(
      flow {
        samples.forEachIndexed { i, s ->
          gps = i >= 3
          emit(s)
        }
      },
      applies = { gps },
    ).toList()
    assertEquals(3, mixed.size)
  }

  @Test
  fun `il passo del barometro tocca solo i widget che lo leggono`() {
    val names = barometerAppWidgets().map { it.javaClass.simpleName }.toSet()
    assertEquals(setOf("RainNextHourAppWidget", "CompactRainAppWidget", "BarometerAppWidget"), names)
    assertTrue(RainNextHourAppWidget().followsBarometer)
    assertTrue(CompactRainAppWidget().followsBarometer)
    assertTrue(BarometerAppWidget().followsBarometer)
    assertFalse(CompactNowAppWidget().followsBarometer)
  }
}
