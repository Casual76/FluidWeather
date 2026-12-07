package dev.pampa.fluidweather.feature.settings

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimePickerSessionTest {

  @Test fun `opening initializes title and clamps hour and minute`() {
    val session = TimePickerSession()
    session.sync(visible = true, title = "Ora di inizio", initialHour = 29, initialMinute = -4)
    assertEquals("Ora di inizio", session.title)
    assertEquals(LocalTime.of(23, 0), session.time)
    assertFalse(session.delivered)
  }

  @Test fun `editing while open is not overwritten and closing preserves last time for slide-out`() {
    val session = TimePickerSession()
    session.sync(visible = true, title = "Ora di inizio", initialHour = 8, initialMinute = 15)
    session.time = LocalTime.of(10, 45)
    session.delivered = true

    // Recomposing while still open must keep the user's wheel draft.
    session.sync(visible = true, title = "Ora di inizio", initialHour = 8, initialMinute = 15)
    assertEquals(LocalTime.of(10, 45), session.time)
    assertTrue(session.delivered)

    // Closing preserves the draft so the exit animation doesn't flash back to 08:15.
    session.sync(visible = false, title = "Ora di fine", initialHour = 19, initialMinute = 0)
    assertEquals("Ora di inizio", session.title)
    assertEquals(LocalTime.of(10, 45), session.time)

    // Reopening for another field resets synchronously on the first visible frame.
    session.sync(visible = true, title = "Ora di fine", initialHour = 19, initialMinute = 30)
    assertEquals("Ora di fine", session.title)
    assertEquals(LocalTime.of(19, 30), session.time)
    assertFalse(session.delivered)
  }

  @Test fun `save and restore preserves open wheel draft across configuration changes`() {
    val original = TimePickerSession()
    original.sync(visible = true, title = "Ora di inizio", initialHour = 8, initialMinute = 0)
    original.time = LocalTime.of(14, 25)

    val restored = TimePickerSession.restoreState(original.saveState())
    // First composition after Activity recreation passes visible = true with initialHour/Minute:
    // because wasVisible was restored as true, the wheel draft must survive intact.
    restored.sync(visible = true, title = "Ora di inizio", initialHour = 8, initialMinute = 0)
    assertEquals("Ora di inizio", restored.title)
    assertEquals(LocalTime.of(14, 25), restored.time)
    assertFalse(restored.delivered)
  }
}
