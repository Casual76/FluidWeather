package dev.pampa.fluidweather.feature.appwidget

import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.fluidweather.core.model.UnitPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-3 · R2 della review: il collegamento vero del bus. Con [installAppWidgetUpdates] installato, un passo del
 * barometro fa crescere solo [AppWidgetRefreshBus.barometerRevision]: [AppWidgetRefreshBus.revision], che ridisegna
 * tutti i widget (anche quello di oggi e «Adesso»), resta ferma. Se qualcuno rimette `invalidate()` sul barometro,
 * questa prova diventa rossa.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetBusWiringTest {

  @Test
  fun `un passo del barometro muove solo la revisione del barometro`() = runTest {
    // Uno scope figlio e non backgroundScope: advanceUntilIdle fa girare il lavoro in primo piano, e il bus lo e'.
    val busJob = SupervisorJob()
    val bus = CoroutineScope(coroutineContext + busJob)
    val context = RuntimeEnvironment.getApplication()
    val samples = MutableSharedFlow<Long?>()
    try {
      installAppWidgetUpdates(
        context = context,
        scope = bus,
        snapshotUpdates = MutableSharedFlow(),
        engineSettings = flowOf(EngineSettings()),
        unitPreferences = flowOf(UnitPreferences.METRIC),
        barometerSamples = samples,
        barometerApplies = { true },
      )
      advanceUntilIdle()
      val revision = AppWidgetRefreshBus.revision.value
      val barometer = AppWidgetRefreshBus.barometerRevision.value
      val t0 = (1_788_330_000_000L / BAROMETER_TICK_MILLIS) * BAROMETER_TICK_MILLIS
      samples.emit(t0)
      advanceUntilIdle()
      samples.emit(t0 + 60_000L)
      advanceUntilIdle()
      samples.emit(t0 + BAROMETER_TICK_MILLIS)
      advanceUntilIdle()
      assertEquals("la revisione di tutti i widget non si muove", revision, AppWidgetRefreshBus.revision.value)
      assertTrue(
        "due passi, due revisioni del barometro (${AppWidgetRefreshBus.barometerRevision.value} da $barometer)",
        AppWidgetRefreshBus.barometerRevision.value >= barometer + 2,
      )
    } finally {
      busJob.cancel()
    }
  }

  @Test
  fun `fuori casa nessun passo del barometro arriva al bus`() = runTest {
    val busJob = SupervisorJob()
    val bus = CoroutineScope(coroutineContext + busJob)
    val context = RuntimeEnvironment.getApplication()
    val samples = MutableSharedFlow<Long?>()
    try {
      installAppWidgetUpdates(
        context = context,
        scope = bus,
        snapshotUpdates = MutableSharedFlow(),
        engineSettings = flowOf(EngineSettings()),
        unitPreferences = flowOf(UnitPreferences.METRIC),
        barometerSamples = samples,
        barometerApplies = { false },
      )
      advanceUntilIdle()
      val barometer = AppWidgetRefreshBus.barometerRevision.value
      samples.emit(1_788_330_000_000L)
      samples.emit(1_788_330_000_000L + BAROMETER_TICK_MILLIS)
      advanceUntilIdle()
      assertEquals(barometer, AppWidgetRefreshBus.barometerRevision.value)
    } finally {
      busJob.cancel()
    }
  }
}
