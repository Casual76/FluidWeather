package dev.pampa.fluidweather.feature.report

import dev.pampa.fluidweather.core.model.SolarEphemeris
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** «Segnala» passa dal sole alla luna insieme al cielo della Home, e senza posizione guarda l'orologio. */
class ReportNightTest {
  @Test fun `la stessa notte del cielo, a ogni latitudine`() {
    for ((name, latitude, longitude) in listOf(Triple("Bologna", 44.5, 11.34), Triple("Oslo", 59.9, 10.75), Triple("Tromsø", 69.65, 18.96))) {
      for (day in listOf("2026-03-20", "2026-06-21", "2026-11-25", "2026-12-22")) {
        val start = LocalDate.parse(day).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val apart = (0 until 24 * 60).filter { isNight(start + it * 60_000L, latitude, longitude) == SolarEphemeris.sunUp(start + it * 60_000L, latitude, longitude) }
        assertEquals("$name, $day", emptyList<Int>(), apart)
      }
    }
  }

  @Test fun `senza posizione dice l'orologio`() {
    val before = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
    try {
      fun at(hour: Int) = LocalDate.of(2026, 12, 22).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
      assertEquals(listOf(true, false, false, true), listOf(3, 9, 15, 22).map { isNight(at(it), null, null) })
    } finally {
      TimeZone.setDefault(before)
    }
  }
}
