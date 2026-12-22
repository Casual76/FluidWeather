package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.*
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RefreshTest {
  @Test fun queuedOnceAndReceiptAloneDoesNotMeanUpdated() = runTest {
    val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now + currentTime })
    val data = MutableStateFlow(weather)
    var flushes = 0
    val refresh = RefreshController(this, sync, data, flush = { flushes++ })
    refresh.request()
    refresh.request()
    runCurrent()
    val event = sync.outbox.due().single().event
    assertEquals(WatchProtocol.REFRESH, event.type)
    assertEquals("", event.payload)
    assertEquals(now + 60_000, event.expiresAtMillis)
    assertEquals(1, flushes)
    assertEquals(RefreshState.Queued, refresh.state.value)
    sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now))
    data.value = weather.copy(languageTag = "en")
    runCurrent()
    assertEquals(RefreshState.Queued, refresh.state.value)
    data.value = weather.copy(generatedAtMillis = now + 1)
    runCurrent()
    assertEquals(RefreshState.Updated, refresh.state.value)
  }

  /** Il meteo di prima era di quando il telefono era avanti di un anno: quello nuovo ha una data piu' vecchia, ed e' la risposta. */
  @Test fun aNewerWeatherWithAnEarlierDateIsStillTheAnswer() = runTest {
    val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now + currentTime })
    val data = MutableStateFlow(weather.copy(generatedAtMillis = now + 365L * 24 * 3_600_000L))
    val refresh = RefreshController(this, sync, data, flush = {})
    refresh.request()
    runCurrent()
    assertEquals(RefreshState.Queued, refresh.state.value)
    data.value = weather.copy(generatedAtMillis = now + 1)
    runCurrent()
    assertEquals(RefreshState.Updated, refresh.state.value)
  }

  @Test fun aMissedPositionIsAnAnswerAndSaysSo() = runTest {
    val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now + currentTime })
    val data = MutableStateFlow(weather)
    val refresh = RefreshController(this, sync, data, flush = {})
    refresh.request()
    runCurrent()
    data.value = weather.copy(generatedAtMillis = now + 1, positionMissed = true)
    runCurrent()
    assertEquals(RefreshState.NoPosition, refresh.state.value)
    advanceTimeBy(3_001)
    assertEquals(RefreshState.Idle, refresh.state.value)
    // Anche se nel frattempo il meteo e' scaduto: il motivo si dice lo stesso.
    refresh.request()
    runCurrent()
    data.value = weather.copy(generatedAtMillis = now + 2, positionMissed = true, location = place.copy(current = null))
    runCurrent()
    assertEquals(RefreshState.NoPosition, refresh.state.value)
  }

  @Test fun responseWithoutWeatherEndsTheWaitSilently() = runTest {
    for (location in listOf(null, place.copy(current = null))) {
      val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now + currentTime })
      val data = MutableStateFlow(weather)
      val refresh = RefreshController(this, sync, data, flush = {})
      refresh.request()
      runCurrent()
      assertEquals(RefreshState.Queued, refresh.state.value)
      data.value = weather.copy(generatedAtMillis = now + 1, location = location)
      runCurrent()
      assertEquals(RefreshState.Idle, refresh.state.value)
      advanceTimeBy(60_001)
      assertEquals(RefreshState.Idle, refresh.state.value)
    }
  }

  @Test fun refusedOrExpiredAreFailures() = runTest {
    for (outcome in listOf(FluidWearReceiptOutcome.Refused, FluidWearReceiptOutcome.Expired)) {
      val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now })
      val refresh = RefreshController(this, sync, MutableStateFlow(weather), flush = {})
      refresh.request()
      runCurrent()
      val event = sync.outbox.due().single().event
      sync.outbox.onReceipt(FluidWearReceipt(event.id, outcome, now))
      runCurrent()
      assertEquals(RefreshState.Failed, refresh.state.value)
    }
  }

  @Test fun timeoutEvenIfPhoneRegisteredButNeverPublished() = runTest {
    for (registered in listOf(true, false)) {
      val sync = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore(), clock = { now + currentTime })
      val refresh = RefreshController(this, sync, MutableStateFlow(null), flush = {
        if (!registered) error("offline")
      })
      refresh.request()
      runCurrent()
      if (registered) {
        val event = sync.outbox.due().single().event
        sync.outbox.onReceipt(FluidWearReceipt(event.id, FluidWearReceiptOutcome.Registered, now))
      }
      advanceTimeBy(59_999)
      assertEquals(RefreshState.Queued, refresh.state.value)
      advanceTimeBy(1)
      runCurrent()
      assertEquals(RefreshState.Failed, refresh.state.value)
      assertTrue(sync.outbox.due().isEmpty())
    }
  }

  @Test fun resumeKeepsTheOriginalEventAndItsDeadline() = runTest {
    val storage = FluidWearMemoryStore()
    val original = FluidWearSync(FluidWearRole.Watch, storage, clock = { now })
    val event = original.outbox.enqueue(WatchProtocol.REFRESH, "", 60_000)
    val sync = FluidWearSync(FluidWearRole.Watch, storage, clock = { now + 55_000 + currentTime })
    val forgotten = mutableListOf<String>()
    val refresh = RefreshController(this, sync, MutableStateFlow(null),
      flush = { sync.outbox.markSent(sync.outbox.due().single().event.id) }, forget = { forgotten += it })
    refresh.resume()
    runCurrent()
    assertEquals(RefreshState.Queued, refresh.state.value)
    assertEquals(event, sync.outbox.deliveries.value.single().event)
    advanceTimeBy(5000)
    runCurrent()
    assertEquals(RefreshState.Failed, refresh.state.value)
    assertEquals(listOf(event.id), forgotten)
    advanceTimeBy(4000)
    assertEquals(RefreshState.Idle, refresh.state.value)
  }

  @Test fun resumeRetriesCleanupOnlyForSettledSentEvents() = runTest {
    val storage = FluidWearMemoryStore()
    val outbox = FluidWearSync(FluidWearRole.Watch, storage, clock = { now }).outbox
    val sent = FluidWearReceiptOutcome.entries.map { outcome ->
      val id = outbox.enqueue(WatchProtocol.REFRESH, "", 60_000).id
      outbox.markSent(id)
      outbox.onReceipt(FluidWearReceipt(id, outcome, now))
      id
    }
    outbox.enqueue(WatchProtocol.REFRESH, "", 1) // scaduto, mai inviato
    val pending = outbox.enqueue(WatchProtocol.REFRESH, "", 60_000)
    outbox.markSent(pending.id)
    val sync = FluidWearSync(FluidWearRole.Watch, storage, clock = { now + 2 })
    val forgotten = mutableListOf<String>()
    val refresh = RefreshController(this, sync, MutableStateFlow(weather), flush = {}, forget = { forgotten += it })
    refresh.resume()
    runCurrent()
    assertEquals(sent, forgotten)
  }
}
