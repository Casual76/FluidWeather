package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.CelestialBody
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** L'icona in testata e il cielo che ha dietro dicono la stessa cosa: il sole di giorno, la luna di notte. */
class HomeNightTest {
  private val rome = ZoneId.of("Europe/Rome")
  private val loaded = HomeUiState(latitude = 44.5, longitude = 11.34, snapshotZoneId = rome.id)
  private fun at(time: String) = LocalDateTime.parse(time).atZone(rome).toInstant().toEpochMilli()

  @Test
  fun `minuto per minuto, d'estate e d'inverno, con la posizione e senza`() {
    for (day in listOf("2026-06-21", "2026-12-24")) for (state in listOf(loaded, loaded.copy(latitude = null, longitude = null))) {
      val start = LocalDate.parse(day).atStartOfDay(rome).toInstant().toEpochMilli()
      for (minute in 0 until 24 * 60) {
        val now = start + minute * 60_000L
        val sun = Celestial.at(now, state.latitude, state.longitude, rome)?.kind == CelestialBody.Kind.SUN
        assertEquals("$day, minuto $minute", !sun, state.atTime(now).night)
      }
    }
  }

  @Test
  fun `chi tiene aperta la Home al tramonto vede arrivare la notte senza dati nuovi`() {
    val afternoon = loaded.atTime(at("2026-12-24T15:00"))
    assertFalse(afternoon.night)
    val evening = afternoon.atTime(at("2026-12-24T21:00"))
    assertTrue(evening.night)
    assertEquals(DayPhase.NIGHT, evening.phase)
  }
}
