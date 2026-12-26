package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InAppAlertBusTest {
  private val alert = AppNotification(NotificationChannelKind.OFFICIAL_ALERTS, 301, "Allerta", "Vento")
  private val bus = InAppAlertBus()

  @Test fun soloUnBannerMostratoConfermaLaConsegna() = runTest {
    assertFalse(bus.emit(alert))
    val host = launch(start = CoroutineStart.UNDISPATCHED) { bus.listen { true } }
    assertTrue(bus.emit(alert))
    host.cancelAndJoin()
    assertFalse(bus.emit(alert))
  }

  @Test fun uscitaFraRicezioneEPrimoFotogramma() = runTest {
    val received = CompletableDeferred<Unit>()
    val host = launch(start = CoroutineStart.UNDISPATCHED) {
      bus.listen { received.complete(Unit); awaitCancellation() }
    }
    val delivered = async { bus.emit(alert) }
    received.await()
    host.cancelAndJoin()
    assertFalse(delivered.await())
  }

  @Test fun unaFinestraSenzaFuocoNonTrattieneIlGiro() = runTest {
    val host = launch(start = CoroutineStart.UNDISPATCHED) { bus.listen { awaitCancellation() } }
    assertFalse(bus.emit(alert))
    host.cancelAndJoin()
  }
}
