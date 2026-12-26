package dev.pampa.fluidweather.cycle

import android.app.Application
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CycleNoteTest {
  @Test @Config(qualifiers = "it-rIT") fun notifiche() = verifica("notifica", "notifiche")
  @Test @Config(qualifiers = "en-rUS") fun notifications() = verifica("notification", "notifications")

  private fun verifica(one: String, other: String) {
    val texts = ResourceNotificationTexts(RuntimeEnvironment.getApplication()) { error("Nessuna misura") }
    for (count in 0..2) {
      val note = texts.cycleNote(0L, ZoneOffset.UTC, CycleTrigger.MANUAL, null, null, false, null, count)
      assertTrue(note, note.endsWith("· $count ${if (count == 1) one else other}"))
    }
  }
}
