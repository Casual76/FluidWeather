package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H2 · Alba, mezzogiorno e tramonto sono quelli della giornata **del posto**, ovunque nel mondo. Gli orari attesi vengono
 * dal foglio di calcolo della NOAA, rifatto a parte: non dal codice dell'app.
 */
class SunAroundTheWorldTest {

  private class City(val name: String, val latitude: Double, val longitude: Double, zone: String) {
    val zone: ZoneId = ZoneId.of(zone)
  }

  private val tokyo = City("Tokyo", 35.68, 139.69, "Asia/Tokyo")
  private val sydney = City("Sydney", -33.87, 151.21, "Australia/Sydney")
  private val losAngeles = City("Los Angeles", 34.05, -118.24, "America/Los_Angeles")
  private val newYork = City("New York", 40.71, -74.01, "America/New_York")
  private val auckland = City("Auckland", -36.85, 174.76, "Pacific/Auckland")
  private val kathmandu = City("Kathmandu", 27.72, 85.32, "Asia/Kathmandu")
  /** Le due rive della linea del cambio di data: alla stessa longitudine, un giorno di differenza. */
  private val kiritimati = City("Kiritimati", 1.87, -157.43, "Pacific/Kiritimati")
  private val apia = City("Apia", -13.83, -171.77, "Pacific/Apia")
  private val pagoPago = City("Pago Pago", -14.28, -170.70, "Pacific/Pago_Pago")
  private val chatham = City("Chatham", -43.95, -176.56, "Pacific/Chatham")
  private val reykjavik = City("Reykjavik", 64.15, -21.94, "Atlantic/Reykjavik")
  private val tromso = City("Tromsø", 69.65, 18.96, "Europe/Oslo")
  private val mcMurdo = City("McMurdo", -77.85, 166.67, "Antarctica/McMurdo")

  private fun check(city: City, date: String, rise: String, noon: String, set: String, setDay: Long = 0L) {
    val day = LocalDate.parse(date)
    val times = SunTimes.forDay(day, city.zone, city.latitude, city.longitude)
    fun same(what: String, expected: String, millis: Long, at: LocalDate) {
      val want = at.atTime(LocalTime.parse(expected)).atZone(city.zone).toInstant().toEpochMilli()
      val got = Instant.ofEpochMilli(millis).atZone(city.zone)
      assertTrue("${city.name} $date, $what: atteso $at $expected, avuto $got", abs(millis - want) <= 2 * 60_000L)
    }
    same("alba", rise, times.sunriseMillis!!, day)
    same("mezzogiorno", noon, times.noonMillis, day)
    same("tramonto", set, times.sunsetMillis!!, day.plusDays(setDay))
    assertEquals(times.sunsetMillis!! - times.sunriseMillis!!, times.lengthMillis)
  }

  @Test fun `il solstizio di giugno, dal Giappone alla California`() {
    check(tokyo, "2026-06-15", "04:25", "11:42", "18:59")
    check(sydney, "2026-06-21", "07:00", "11:57", "16:54")
    check(losAngeles, "2026-06-21", "05:42", "12:55", "20:08")
    check(newYork, "2026-06-21", "05:25", "12:58", "20:31")
    check(auckland, "2026-06-21", "07:34", "12:23", "17:12")
    check(kathmandu, "2026-06-21", "05:09", "12:05", "19:02")
  }

  @Test fun `il solstizio di dicembre, dal Giappone alla California`() {
    check(tokyo, "2026-12-21", "06:47", "11:39", "16:31")
    check(sydney, "2026-12-21", "05:41", "12:53", "20:05")
    check(losAngeles, "2026-12-21", "06:55", "11:51", "16:48")
    check(newYork, "2026-12-21", "07:17", "11:54", "16:32")
    check(auckland, "2026-12-21", "05:58", "13:19", "20:39")
    check(kathmandu, "2026-12-21", "06:50", "12:02", "17:13")
  }

  @Test fun `sulle isole vicino alla linea del cambio di data il giorno e' il loro`() {
    check(kiritimati, "2026-06-21", "06:25", "12:32", "18:39")
    check(apia, "2026-12-21", "05:57", "12:25", "18:54")
    check(pagoPago, "2026-12-21", "05:52", "12:21", "18:50")
    check(chatham, "2026-06-21", "08:06", "12:33", "17:00")
  }

  @Test fun `nel giorno del cambio d'ora gli orari sono gia' quelli nuovi`() {
    check(newYork, "2026-03-08", "07:19", "13:07", "18:55")
    check(losAngeles, "2026-03-08", "07:12", "13:04", "18:55")
  }

  @Test fun `d'estate a Reykjavik il sole tramonta dopo mezzanotte, e il tramonto resta del suo giorno`() {
    check(reykjavik, "2026-06-21", "02:55", "13:30", "00:04", setDay = 1)
  }

  @Test fun `ai poli niente alba ne' tramonto, e si sa se il sole c'e' sempre o mai`() {
    fun polar(city: City, date: String, lengthHours: Int, noon: String) {
      val day = LocalDate.parse(date)
      val times = SunTimes.forDay(day, city.zone, city.latitude, city.longitude)
      assertNull("${city.name} $date", times.sunriseMillis)
      assertNull("${city.name} $date", times.sunsetMillis)
      assertEquals("${city.name} $date", lengthHours * 3_600_000L, times.lengthMillis)
      val want = day.atTime(LocalTime.parse(noon)).atZone(city.zone).toInstant().toEpochMilli()
      assertTrue("${city.name} $date mezzogiorno", abs(times.noonMillis - want) <= 2 * 60_000L)
    }
    polar(tromso, "2026-06-21", 24, "12:46")
    polar(tromso, "2026-12-21", 0, "11:42")
    polar(mcMurdo, "2026-06-21", 0, "12:55")
    polar(mcMurdo, "2026-12-21", 24, "13:51")
  }

  @Test fun `i crepuscoli stanno attorno allo stesso giorno, anche a Tokyo`() {
    val day = LocalDate.parse("2026-06-15")
    val sun = SunTimes.forDay(day, tokyo.zone, tokyo.latitude, tokyo.longitude)
    val civil = SunTimes.forDay(day, tokyo.zone, tokyo.latitude, tokyo.longitude, Twilight.CIVIL)
    assertTrue(civil.sunriseMillis!! < sun.sunriseMillis!! && sun.sunsetMillis!! < civil.sunsetMillis!!)
    assertTrue(sun.sunriseMillis!! - civil.sunriseMillis!! < 45 * 60_000L)
    assertEquals(day, Instant.ofEpochMilli(civil.sunriseMillis!!).atZone(tokyo.zone).toLocalDate())
  }

  @Test fun `la curva dell'anno non ha buchi, e nell'emisfero sud e' al contrario`() {
    val inTokyo = SunCalendar.year(2026, tokyo.zone, tokyo.latitude, tokyo.longitude)
    assertEquals(365, inTokyo.size)
    assertTrue(inTokyo.all { it.lengthMillis in 9 * 3_600_000L..15 * 3_600_000L })
    assertEquals(6, inTokyo.maxBy { it.lengthMillis }.date.monthValue)
    val inSydney = SunCalendar.year(2026, sydney.zone, sydney.latitude, sydney.longitude)
    assertEquals(12, inSydney.maxBy { it.lengthMillis }.date.monthValue)
    assertEquals(6, inSydney.minBy { it.lengthMillis }.date.monthValue)
    val inTromso = SunCalendar.year(2026, tromso.zone, tromso.latitude, tromso.longitude)
    assertEquals(24 * 3_600_000L, inTromso.maxOf { it.lengthMillis })
    assertEquals(0L, inTromso.minOf { it.lengthMillis })
  }

  @Test fun `la luna sorge e tramonta dentro la giornata del posto`() {
    for (city in listOf(tokyo, sydney, losAngeles, auckland, kathmandu, kiritimati, pagoPago)) {
      var rises = 0
      for (offset in 0L until 30L) {
        val day = LocalDate.parse("2026-06-01").plusDays(offset)
        val times = MoonEphemeris.riseSet(day, city.zone, city.latitude, city.longitude)
        listOfNotNull(times.riseMillis, times.setMillis).forEach {
          assertEquals("${city.name} $day", day, Instant.ofEpochMilli(it).atZone(city.zone).toLocalDate())
        }
        if (times.riseMillis != null) rises++
      }
      assertTrue("${city.name}: $rises sorgere in trenta giorni", rises in 28..30)
    }
  }
}
