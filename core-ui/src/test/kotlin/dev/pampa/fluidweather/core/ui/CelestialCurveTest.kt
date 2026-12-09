package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.SunTimes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Ondata 2c-1 · La curva vera del sole e della luna lungo la giornata, nel fuso della localita': alba e tramonto
 * d'accordo con le pagine, il giorno locale (anche quello del cambio d'ora), l'ora d'oro e l'ora blu, la luna.
 */
class CelestialCurveTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val romeLat = 41.9
  private val romeLon = 12.5

  private fun at(date: String, time: String, zone: ZoneId): Long =
    LocalDate.parse(date).atTime(java.time.LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

  private fun minutes(a: Long, b: Long): Double = abs(a - b) / 60_000.0

  @Test
  fun `alba e tramonto coincidono con quelli delle pagine del sole`() {
    val now = at("2026-06-21", "12:00", rome)
    val day = CelestialCurve.day(now, romeLat, romeLon, rome)
    val utcDay = LocalDate.parse("2026-06-21").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val pages = SunTimes.forDay(utcDay, romeLat, romeLon)
    assertTrue(minutes(day.sunrise!!, pages.sunriseMillis!!) < 1.0)
    assertTrue(minutes(day.sunset!!, pages.sunsetMillis!!) < 1.0)
    // Roma, solstizio d'estate: l'alba prima delle sei, il tramonto dopo le otto e mezza (ora locale).
    val rise = Instant.ofEpochMilli(day.sunrise!!).atZone(rome).toLocalTime()
    val set = Instant.ofEpochMilli(day.sunset!!).atZone(rome).toLocalTime()
    assertTrue("alba $rise", rise.hour == 5)
    assertTrue("tramonto $set", set.hour == 20 && set.minute >= 30)
  }

  @Test
  fun `una localita' in un altro fuso ha alba e tramonto del suo giorno, col telefono a Roma`() {
    val previous = java.util.TimeZone.getDefault()
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Rome"))
    try {
      val newYork = ZoneId.of("America/New_York")
      val day = CelestialCurve.day(at("2026-06-21", "12:00", newYork), 40.71, -74.01, newYork)
      val rise = Instant.ofEpochMilli(day.sunrise!!).atZone(newYork)
      val set = Instant.ofEpochMilli(day.sunset!!).atZone(newYork)
      assertEquals(LocalDate.parse("2026-06-21"), rise.toLocalDate())
      assertEquals(LocalDate.parse("2026-06-21"), set.toLocalDate())
      assertEquals("alba a New York ${rise.toLocalTime()}", 5, rise.hour)
      assertEquals("tramonto a New York ${set.toLocalTime()}", 20, set.hour)
      // La giornata UTC delle pagine di prima dava il tramonto della sera prima (00:30 UTC e' il 20 a New York).
      val utcDay = LocalDate.parse("2026-06-21").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
      val oldSet = Instant.ofEpochMilli(SunTimes.forDay(utcDay, 40.71, -74.01).sunsetMillis!!).atZone(newYork)
      assertEquals(LocalDate.parse("2026-06-20"), oldSet.toLocalDate())
    } finally {
      java.util.TimeZone.setDefault(previous)
    }
  }

  @Test
  fun `nella notte polare il sole non sorge ne' tramonta e resta sotto l'orizzonte`() {
    val oslo = ZoneId.of("Europe/Oslo")
    val day = CelestialCurve.day(at("2026-12-21", "12:00", oslo), 69.65, 18.96, oslo)
    assertNull(day.sunrise)
    assertNull(day.sunset)
    assertTrue(day.sun.all { it.altitudeDegrees < CelestialCurve.SUN_HORIZON_DEG })
    assertTrue(day.solarNoon!!.altitudeDegrees < 0.0)
  }

  @Test
  fun `una volta al mese la luna non sorge, e la curva lo dice senza inventare un'ora`() {
    var found: CelestialDay? = null
    var date = LocalDate.parse("2026-12-01")
    while (found == null && date.isBefore(LocalDate.parse("2027-01-15"))) {
      val day = CelestialCurve.day(at(date.toString(), "12:00", rome), romeLat, romeLon, rome)
      if (day.moonrise == null) found = day
      date = date.plusDays(1)
    }
    val day = found!!
    assertNotNull("la luna tramonta comunque", day.moonset)
  }

  @Test
  fun `mezzogiorno solare e crepuscoli coincidono con quelli della pagina del sole`() {
    val now = at("2026-03-15", "12:00", rome)
    val day = CelestialCurve.day(now, romeLat, romeLon, rome)
    val utcDay = LocalDate.parse("2026-03-15").atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val (noon, elevation) = SunTimes.solarNoon(utcDay, romeLat, romeLon)
    assertTrue(minutes(day.solarNoon!!.timeMillis, noon) < 1.0)
    assertEquals(elevation, day.solarNoon!!.altitudeDegrees, 0.05)
    for ((twilight, horizon) in listOf(dev.pampa.fluidweather.core.model.Twilight.CIVIL to -6.0,
      dev.pampa.fluidweather.core.model.Twilight.NAUTICAL to -12.0, dev.pampa.fluidweather.core.model.Twilight.ASTRONOMICAL to -18.0)) {
      val pages = SunTimes.forDay(utcDay, romeLat, romeLon, twilight)
      val events = day.sunEvents(horizon)
      assertTrue("$twilight alba", minutes(events.rise!!, pages.sunriseMillis!!) < 1.0)
      assertTrue("$twilight sera", minutes(events.set!!, pages.sunsetMillis!!) < 1.0)
    }
    assertEquals(day.sunrise, day.sunEvents(CelestialCurve.SUN_HORIZON_DEG).rise)
  }

  @Test
  fun `la giornata va da mezzanotte a mezzanotte nel fuso del posto, anche nei giorni del cambio d'ora`() {
    val spring = CelestialCurve.day(at("2026-03-29", "15:00", rome), romeLat, romeLon, rome)
    assertEquals(LocalDate.parse("2026-03-29"), spring.date)
    assertEquals(at("2026-03-29", "00:00", rome), spring.startMillis)
    assertEquals(23 * 3_600_000L, spring.endMillis - spring.startMillis)
    val autumn = CelestialCurve.day(at("2026-10-25", "15:00", rome), romeLat, romeLon, rome)
    assertEquals(25 * 3_600_000L, autumn.endMillis - autumn.startMillis)
    // I campioni coprono tutta la giornata, a passi di dieci minuti, ultimo compreso.
    assertEquals(spring.startMillis, spring.sun.first().timeMillis)
    assertEquals(spring.endMillis, spring.sun.last().timeMillis)
    assertEquals(spring.sun.size, spring.moon.size)
    assertEquals(23 * 6 + 1, spring.sun.size)
  }

  @Test
  fun `il giorno e' quello del posto, non quello di Greenwich`() {
    val tokyo = ZoneId.of("Asia/Tokyo")
    // Le 7 del mattino a Tokyo sono ancora il giorno prima in UTC.
    val now = at("2026-06-21", "07:00", tokyo)
    val day = CelestialCurve.day(now, 35.68, 139.69, tokyo)
    assertEquals(LocalDate.parse("2026-06-21"), day.date)
    val rise = Instant.ofEpochMilli(day.sunrise!!).atZone(tokyo)
    assertEquals(LocalDate.parse("2026-06-21"), rise.toLocalDate())
    assertTrue("alba a Tokyo ${rise.toLocalTime()}", rise.hour == 4)
    val set = Instant.ofEpochMilli(day.sunset!!).atZone(tokyo)
    assertEquals(LocalDate.parse("2026-06-21"), set.toLocalDate())
    assertTrue("tramonto a Tokyo ${set.toLocalTime()}", set.hour in 18..19)
  }

  @Test
  fun `l'ora blu precede l'ora d'oro al mattino e la segue la sera, e l'alba sta dentro l'ora d'oro`() {
    val day = CelestialCurve.day(at("2026-03-15", "12:00", rome), romeLat, romeLon, rome)
    assertEquals(2, day.goldenHours.size)
    assertEquals(2, day.blueHours.size)
    val (morningGold, eveningGold) = day.goldenHours
    val (morningBlue, eveningBlue) = day.blueHours
    assertTrue(day.sunrise!! in morningGold.startMillis..morningGold.endMillis)
    assertTrue(day.sunset!! in eveningGold.startMillis..eveningGold.endMillis)
    // Al passaggio dei -4° finisce l'una e comincia l'altra: entro un paio di secondi.
    assertTrue(abs(morningBlue.endMillis - morningGold.startMillis) < 2_000L)
    assertTrue(abs(eveningGold.endMillis - eveningBlue.startMillis) < 2_000L)
    // A marzo, a Roma, l'ora d'oro del mattino dura fra 40 e 70 minuti.
    val goldMinutes = (morningGold.endMillis - morningGold.startMillis) / 60_000.0
    assertTrue("ora d'oro $goldMinutes min", goldMinutes in 40.0..70.0)
    // Agli estremi dei tratti l'altezza vera e' quella delle soglie.
    assertEquals(CelestialCurve.GOLDEN_HIGH_DEG, SolarEphemeris.elevationDegrees(morningGold.endMillis, romeLat, romeLon), 0.05)
    assertEquals(CelestialCurve.BLUE_LOW_DEG, SolarEphemeris.elevationDegrees(morningBlue.startMillis, romeLat, romeLon), 0.05)
  }

  @Test
  fun `nel giorno polare il sole non sorge ne' tramonta e resta sopra l'orizzonte`() {
    val oslo = ZoneId.of("Europe/Oslo")
    val day = CelestialCurve.day(at("2026-06-21", "12:00", oslo), 69.65, 18.96, oslo)
    assertNull(day.sunrise)
    assertNull(day.sunset)
    assertTrue(day.sun.all { it.altitudeDegrees > CelestialCurve.SUN_HORIZON_DEG })
    assertTrue(day.blueHours.isEmpty())
  }

  @Test
  fun `il sorgere e il tramonto della luna coincidono con quelli della pagina della luna`() {
    val utc = ZoneOffset.UTC
    val date = LocalDate.parse("2026-12-09")
    val dayStart = date.atStartOfDay(utc).toInstant().toEpochMilli()
    val day = CelestialCurve.day(dayStart + 12 * 3_600_000L, 51.5, -0.12, utc)
    val pages = MoonEphemeris.riseSet(dayStart, 51.5, -0.12)
    assertEquals(pages.riseMillis == null, day.moonrise == null)
    assertEquals(pages.setMillis == null, day.moonset == null)
    pages.riseMillis?.let { assertTrue(minutes(it, day.moonrise!!) < 1.0) }
    pages.setMillis?.let { assertTrue(minutes(it, day.moonset!!) < 1.0) }
    assertNotNull(pages.riseMillis ?: pages.setMillis)
  }

  @Test
  fun `l'altezza di adesso e' quella delle effemeridi, e fuori dalla giornata non c'e'`() {
    val now = at("2026-12-09", "10:37", rome)
    val day = CelestialCurve.day(now, romeLat, romeLon, rome)
    assertEquals(SolarEphemeris.elevationDegrees(now, romeLat, romeLon), day.sunAt(now)!!, 0.3)
    assertEquals(MoonEphemeris.altitudeDegrees(now, romeLat, romeLon), day.moonAt(now)!!, 0.5)
    assertNull(day.sunAt(day.endMillis + 60_000L))
    assertNull(day.moonAt(day.startMillis - 60_000L))
  }
}
