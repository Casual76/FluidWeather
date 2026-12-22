package dev.pampa.fluidweather.core.data

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** L'ora con cui gli archivi scadono: il quadrante del telefono da solo non la sposta mai in avanti. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ProvenClockTest {
  private val app = RuntimeEnvironment.getApplication()
  private val hour = 3_600_000L
  private val day = 24 * hour

  /** L'ora vera, di quanto sbaglia il telefono, e quando e' stato acceso. */
  private var truth = 1_781_517_600_000L
  private var error = 0L
  private var bootedAt = truth - 10 * day

  /** Un processo dell'app: la memoria e' sua, il disco no. */
  private fun process() = ProvenClock(app, clock = { truth + error }, uptime = { truth - bootedAt })
  private fun reboot(offFor: Long = 60_000L) { truth += offFor; bootedAt = truth }

  @Test fun `finche' nessuno la conferma non c'e'`() {
    assertNull(process().expiryNow())
  }

  @Test fun `la data messa avanti non passa, ne' subito ne' dopo un riavvio`() {
    process().heard(truth)
    truth += 2 * day
    error = 365 * day
    assertEquals(truth, process().expiryNow())
    reboot()
    // Senza rete si sa solo quanto e' passato: meno del vero, mai di piu'.
    assertEquals(truth - 60_000L - 2 * day, process().expiryNow())
    truth += 3 * hour
    process().heard(truth)
    assertEquals(truth, process().expiryNow())
    error = 0
    assertEquals(truth, process().expiryNow())
  }

  @Test fun `se il telefono e' gia' avanti la prima volta, vale l'ora del servizio`() {
    error = 365 * day
    process().heard(truth)
    assertEquals(truth, process().expiryNow())
  }

  @Test fun `la data messa indietro ferma le scadenze finche' non torna giusta`() {
    process().heard(truth)
    error = -40 * day
    truth += day
    process().heard(truth)
    assertEquals(truth + error, process().expiryNow())
    error = 0
    truth += hour
    assertEquals(truth, process().expiryNow())
  }

  @Test fun `spento per settimane, il salto e' vero, e basta una risposta per crederci`() {
    process().heard(truth)
    reboot(offFor = 30 * day)
    truth += hour
    assertEquals("senza rete si resta indietro", truth - 30 * day, process().expiryNow())
    process().heard(truth)
    assertEquals(truth, process().expiryNow())
  }

  @Test fun `un servizio con l'ora storta non basta da solo`() {
    process().heard(truth)
    process().heard(truth + 365 * day)
    assertEquals(truth, process().expiryNow())
    // Se invece dice che si era andati troppo avanti, gli si crede: aspettare non cancella niente.
    process().heard(truth - 10 * day)
    assertEquals(truth - 10 * day, process().expiryNow())
  }

  @Test fun `un servizio in ritardo di qualche secondo non fa tornare indietro`() {
    process().heard(truth)
    error = -40 * day
    process().heard(truth - 3_000L)
    error = 0
    assertEquals(truth, process().expiryNow())
  }

  @Test fun `l'ora del servizio non guarda quella del telefono, e vale per questo avvio`() {
    val clock = process()
    assertNull(clock.serviceNow())
    for (wrong in listOf(30 * 60_000L, -3 * hour)) {
      error = wrong
      clock.heard(truth)
      truth += 10 * 60_000L
      assertEquals(truth, clock.serviceNow())
    }
    assertNull(process().serviceNow())
  }

  @Test fun `ogni servizio ha la sua ora, e quella di un altro non la sposta`() {
    val clock = process()
    clock.heard(truth, "radar")
    clock.heard(truth + 30 * 60_000L, "previsioni")
    truth += 10 * 60_000L
    assertEquals(truth, clock.serviceNow("radar"))
    assertEquals(truth + 30 * 60_000L, clock.serviceNow())
    assertNull(clock.serviceNow("altro"))
  }

  @Test fun `quando si e' acceso il telefono si sa solo se la sua ora e' confermata`() {
    assertNull(process().bootedAtMillis())
    process().heard(truth)
    assertEquals("anche a processo nuovo", bootedAt, process().bootedAtMillis())
    error = 365 * day
    assertNull(process().bootedAtMillis())
    val clock = process()
    clock.heard(truth)
    assertNull(clock.bootedAtMillis())
    error = 0
    assertEquals(bootedAt, clock.bootedAtMillis())
  }

  @Test fun `di quanto sbaglia il telefono, al minuto e servizio per servizio`() {
    val clock = process()
    assertEquals("nessuno ha risposto", 0L, clock.phoneAheadMillis())
    assertFalse(clock.confirmed())
    clock.heard(truth - 2_000L, "radar")
    assertEquals("due secondi non sono un errore", 0L, clock.phoneAheadMillis("radar"))
    assertTrue(clock.confirmed())
    for (minutes in listOf(11L, -11L, 60L)) {
      error = minutes * 60_000L
      assertEquals(minutes * 60_000L, clock.phoneAheadMillis("radar"))
      assertFalse(clock.confirmed())
    }
    clock.heard(truth + 60 * 60_000L, "previsioni")
    assertEquals(0L, clock.phoneAheadMillis("previsioni"))
    assertEquals(60 * 60_000L, clock.phoneAheadMillis("radar"))
    error = 4 * 60_000L
    clock.heard(truth, "radar")
    assertTrue(clock.confirmed())
  }
}
