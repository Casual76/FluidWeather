package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.cycle.GpsCycle
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRefreshBus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSignalsTest {
  @Test fun ilBusAscoltaSoloQuandoServeEIlGiroPrevaleSuiDatiParziali() = runTest {
    val status = MutableStateFlow(WatchStatus.NONE)
    val cycles = MutableSharedFlow<GpsCycle>()
    val fixes = MutableSharedFlow<Unit>()
    var running = false
    val updates = mutableListOf<GpsCycle?>()
    val job = launch {
      followWatch(status, cycles, { running }, { listOf(fixes) }) { updates += it }
    }
    runCurrent()
    status.value = WatchStatus.MISSING
    runCurrent()
    assertEquals(0, cycles.subscriptionCount.value)
    assertEquals(0, fixes.subscriptionCount.value)
    assertTrue(updates.isEmpty())

    status.value = WatchStatus.INSTALLED
    runCurrent()
    assertTrue(updates.isNotEmpty())
    updates.clear()
    AppWidgetRefreshBus.invalidate()
    runCurrent()
    AppWidgetRefreshBus.invalidateBarometer()
    runCurrent()
    fixes.emit(Unit)
    runCurrent()
    assertEquals(3, updates.size)
    running = true
    AppWidgetRefreshBus.invalidate()
    runCurrent()
    assertEquals(3, updates.size)
    val done = GpsCycle(42L)
    cycles.emit(done)
    runCurrent()
    assertEquals(done, updates.last())
    status.value = WatchStatus.NONE
    runCurrent()
    assertEquals(0, fixes.subscriptionCount.value)
    assertEquals(0, cycles.subscriptionCount.value)
    job.cancel()
  }
}
