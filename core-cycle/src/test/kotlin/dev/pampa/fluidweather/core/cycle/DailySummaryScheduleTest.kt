package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.data.SummaryChoice
import dev.pampa.fluidweather.core.model.NotificationSettings
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailySummaryScheduleTest {
  private val zone = ZoneOffset.UTC
  private val day = LocalDate.of(2026, 6, 15)
  private val at = day.atTime(7, 30).toInstant(zone).toEpochMilli()
  private val hour = 3_600_000L
  private val choice = SummaryChoice(NotificationSettings(dailySummary = true), at - hour)

  @Test fun dopoIlRiavvioSiRecuperaSoloLoScattoPersoDiOggi() {
    fun due(now: Long, sent: Long? = null, since: Long? = choice.sinceMillis) =
      DailySummaryAlarm.dueToday(choice.copy(sinceMillis = since), sent, now, zone)

    assertNull(due(at - 1))
    assertEquals(at, due(at))
    assertEquals(at, due(at + hour, since = null))
    assertEquals(at, due(at + 4 * hour, day.toEpochDay() - 1))
    assertNull(due(at + 4 * hour + 1))
    assertNull(due(at + hour, day.toEpochDay()))
    assertNull(due(at + hour, since = at + 1))
    assertNull(due(at + 17 * hour))
  }

  @Test fun colPermessoTornatoSiAspettaSoloSeLaFasciaFinisceInTempo() {
    val quiet = choice.copy(settings = choice.settings.copy(quietHoursEnabled = true, quietStartHour = 7, quietEndHour = 9))
    assertEquals(hour, DailySummaryAlarm.retryDelay(quiet, at, at + hour / 2, zone))
    assertEquals(0L, DailySummaryAlarm.retryDelay(quiet, at, at + 2 * hour, zone))
    val late = quiet.copy(settings = quiet.settings.copy(quietEndHour = 12))
    assertNull(DailySummaryAlarm.retryDelay(late, at, at + hour / 2, zone))
  }

  @Test fun iRitentiScadonoAlCambioDiOraOFusoAncheAParitaDiScarto() {
    val slot = SummarySlot(at, zone.id)
    assertTrue(slot.matches(choice, null, at + hour, zone))
    assertFalse(slot.matches(choice, null, at + hour, ZoneId.of("UTC")))
    assertFalse(slot.matches(choice, null, at - 1, zone))
    assertFalse(slot.matches(choice.copy(settings = choice.settings.copy(summaryMinute = 45)), null, at + hour, zone))
    assertFalse(slot.matches(choice.copy(settings = choice.settings.copy(dailySummary = false)), null, at + hour, zone))
    assertFalse(slot.matches(choice.copy(sinceMillis = at + 1), null, at + hour, zone))
    assertFalse(slot.matches(choice, day.toEpochDay(), at + hour, zone))
    // Un vecchio lavoro senza fuso ha comunque l'istante che l'ha fatto partire.
    assertFalse(slot.copy(zoneId = null).matches(choice, null, at + hour, ZoneOffset.ofHours(1)))
  }
}
