package dev.pampa.fluidweather.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-2 · L'azimut del sole (da nord, in senso orario): serve al cielo vivo per sapere se l'astro illumina le
 * nuvole di fronte (controluce) o alle spalle di chi guarda.
 */
class SolarAzimuthTest {

  /** 2024-03-20T12:00:00Z: equinozio, mezzogiorno UTC. */
  private val equinoxNoonUtc = 1_710_936_000_000L
  private val hour = 3_600_000L

  @Test
  fun `a mezzogiorno solare il sole sta a sud nell'emisfero nord e a nord in quello sud`() {
    // Greenwich: mezzogiorno solare ~12:07 UTC all'equinozio.
    val greenwich = SolarEphemeris.azimuthDegrees(equinoxNoonUtc + 7 * 60_000L, 51.5, 0.0)
    assertEquals(180.0, greenwich, 3.0)
    // Sydney (151.2E): mezzogiorno solare ~01:59 UTC.
    val sydneyNoon = equinoxNoonUtc - 10 * hour - 1 * 60_000L
    val sydney = SolarEphemeris.azimuthDegrees(sydneyNoon, -33.87, 151.21)
    assertTrue("a nord: $sydney", sydney < 4.0 || sydney > 356.0)
  }

  @Test
  fun `la mattina sta a est e la sera a ovest`() {
    val lat = 43.83
    val lon = 11.2
    // Sesto Fiorentino, equinozio: alba ~05:05 UTC, tramonto ~17:15 UTC.
    val morning = SolarEphemeris.azimuthDegrees(equinoxNoonUtc - 5 * hour, lat, lon) // 07:00Z
    val evening = SolarEphemeris.azimuthDegrees(equinoxNoonUtc + 4 * hour, lat, lon) // 16:00Z
    assertTrue("est: $morning", morning in 80.0..130.0)
    assertTrue("ovest: $evening", evening in 230.0..280.0)
  }

  @Test
  fun `l'azimut sta sempre fra 0 e 360 e l'elevazione non cambia`() {
    val before = SolarEphemeris.elevationDegrees(equinoxNoonUtc, 43.83, 11.2)
    for (h in 0 until 24) {
      val az = SolarEphemeris.azimuthDegrees(equinoxNoonUtc + h * hour, 43.83, 11.2)
      assertTrue("$h: $az", az >= 0.0 && az < 360.0)
    }
    assertEquals(before, SolarEphemeris.elevationDegrees(equinoxNoonUtc, 43.83, 11.2), 0.0)
  }
}
