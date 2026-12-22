package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearDeliveryState
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import dev.pampa.fluidweather.wear.contract.WatchWeather
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal enum class RefreshState { Idle, Queued, Updated, NoPosition, Failed }

/** L'outbox conferma la registrazione. Solo una nuova istantanea conferma l'aggiornamento. */
internal class RefreshController(
  private val scope: CoroutineScope,
  private val sync: FluidWearSync,
  private val data: StateFlow<WatchWeather?>,
  private val flush: suspend () -> Unit,
  private val forget: suspend (String) -> Unit = {},
) {
  private val result = MutableStateFlow(RefreshState.Idle)
  val state = result.asStateFlow()
  private val sending = Mutex()

  fun request() {
    val before = result.value
    if (before == RefreshState.Queued || !result.compareAndSet(before, RefreshState.Queued)) return
    val previous = data.value?.generatedAtMillis
    scope.launch {
      val event = try {
        sync.outbox.enqueue(WatchProtocol.REFRESH, "", WatchProtocol.REFRESH_TTL_MILLIS)
      } catch (_: java.io.IOException) {
        result.value = RefreshState.Failed
        return@launch
      }
      sendPending()
      // Diverso, non piu' recente: quello di prima puo' essere di quando il telefono era avanti.
      follow(event) { it.generatedAtMillis != previous }
    }
  }

  /** Riprende anche una richiesta salvata al polso subito prima della chiusura del processo. */
  fun resume() {
    scope.launch {
      val deliveries = sync.outbox.deliveries.value
      val last = deliveries.lastOrNull { it.event.type == WatchProtocol.REFRESH }
      // Un processo interrotto dopo la ricevuta può lasciare la coppia sul Data Layer.
      // Le cancellazioni letterali sono idempotenti e non devono rallentare la richiesta in corso.
      launch {
        for (delivery in deliveries) {
          // La ricevuta può arrivare prima che il polso annoti l'invio: anche lei dice che l'evento era partito.
          if (delivery.settledAtMillis != null && (delivery.lastSentAtMillis != null || delivery.confirmedByPhone)) {
            forget(delivery.event.id)
          }
        }
      }
      expire()
      if (last == null || last.event.isExpired(sync.now()) ||
        last.state !in setOf(FluidWearDeliveryState.Queued, FluidWearDeliveryState.Registered)) return@launch
      sendPending()
      if ((data.value?.generatedAtMillis ?: Long.MIN_VALUE) < last.event.createdAtMillis &&
        result.compareAndSet(RefreshState.Idle, RefreshState.Queued)) {
        follow(last.event) { it.generatedAtMillis >= last.event.createdAtMillis }
      }
    }
  }

  private fun sendPending() {
    scope.launch {
      try {
        withTimeoutOrNull(WatchProtocol.REFRESH_TTL_MILLIS) { sending.withLock { flush() } }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // L'outbox conserva gli eventi che Play services non ha preso in carico.
      }
    }
  }

  private suspend fun follow(event: FluidWearEvent, isNew: (WatchWeather) -> Boolean) {
    val remaining = requireNotNull(event.expiresAtMillis) - sync.now()
    val outcome = withTimeoutOrNull(remaining) {
      combine(sync.outbox.deliveries, data) { deliveries, weather ->
        val delivery = deliveries.firstOrNull { it.event.id == event.id }
        when {
          event.isExpired(sync.now()) || delivery == null ||
            delivery.state == FluidWearDeliveryState.Expired ||
            delivery.state == FluidWearDeliveryState.Refused -> RefreshState.Failed
          weather != null && isNew(weather) ->
            when {
              weather.positionMissed -> RefreshState.NoPosition
              weather.location?.weatherAvailable != true -> RefreshState.Idle
              else -> RefreshState.Updated
            }
          else -> null
        }
      }.filterNotNull().first()
    } ?: RefreshState.Failed
    result.value = outcome
    expire()
    if (outcome == RefreshState.Idle) return
    // Evita di annunciare di nuovo l'esito al risveglio dello schermo.
    delay(3_000)
    if (sync.outbox.deliveries.value.lastOrNull()?.event?.id == event.id) {
      result.compareAndSet(outcome, RefreshState.Idle)
    }
  }

  private suspend fun expire() {
    // WatchBridge pulisce gli eventi con ricevuta. Qui restano quelli scaduti al polso.
    try {
      for (delivery in sync.outbox.expire()) {
        if (delivery.lastSentAtMillis != null) forget(delivery.event.id)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // La pulizia non cambia l'esito del giro.
    }
  }
}
