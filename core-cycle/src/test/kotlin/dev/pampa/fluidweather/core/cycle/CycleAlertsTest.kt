package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.weather.AlertCoverage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CycleAlertsTest {
  @Test fun nessunaRichiestaConCanaleSpento() = runTest {
    val result = cycleAlerts(enabled = false) { throw AssertionError("chiamata con canale spento") }
    assertEquals(AlertCoverage.OFF, result.coverage)
    assertNull(result.downloadedAtMillis)
  }

  @Test fun guastoOContestoAssenteNonConfermanoCheNonCiSonoAllerte() = runTest {
    assertEquals(AlertCoverage.UNKNOWN, cycleAlerts(true) { error("offline") }.coverage)
    assertEquals(AlertCoverage.UNKNOWN, cycleAlerts(true) { null }.coverage)
    assertTrue(runCatching { cycleAlerts(true) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
  }
}
