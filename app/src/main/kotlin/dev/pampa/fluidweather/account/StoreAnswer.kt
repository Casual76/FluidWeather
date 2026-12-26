package dev.pampa.fluidweather.account

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

// Una chiamata allo Store puo' restare bloccata anche dopo la cancellazione.
// Si smette di aspettarla senza trattenere il mutex del backup o della sincronizzazione.
internal suspend fun <T> awaitStoreAnswer(
  dispatcher: CoroutineDispatcher,
  limitMillis: Long,
  ask: suspend () -> T,
): T? {
  val asking = CoroutineScope(dispatcher + SupervisorJob()).async { ask() }
  return try {
    withTimeoutOrNull(limitMillis) { asking.await() }
  } finally {
    asking.cancel()
  }
}
