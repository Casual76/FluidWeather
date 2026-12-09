package dev.pampa.fluidweather.core.model

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · «Ieri contro oggi, più la norma»: l'archivio corto che viaggia con l'istantanea, il confronto solo nello
 * stesso posto, e nessun numero quando i dati non bastano.
 */
class DayComparisonTest {

  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val lat = 43.77
  private val lon = 11.25
  private val today: LocalDate = LocalDate.of(2026, 10, 20)
  private val yesterday: LocalDate = today.minusDays(1)

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
    ZonedDateTime.of(date, LocalTime.of(hour, minute), rome).toInstant().toEpochMilli()

  private fun fused(t: Long, temp: Double?, mm: Double? = 0.0): FusedHour = FusedHour(
    t,
    buildMap {
      if (temp != null) put(FusionVariables.TEMPERATURE, FusedValue(temp, emptyList()))
      if (mm != null) put(FusionVariables.PRECIPITATION, FusedValue(mm, emptyList()))
    },
    null,
  )

  /** Una curva diurna plausibile: minima all'alba, massima alle 15. */
  private fun diurnal(hour: Int, max: Double): Double = max - 8.0 + 8.0 * kotlin.math.max(0.0, kotlin.math.sin((hour - 6) / 18.0 * Math.PI))

  private fun archiveOf(date: LocalDate, hours: IntRange, max: Double, mm: Double = 0.0, latitude: Double = lat, longitude: Double = lon) =
    DayArchive(latitude, longitude, hours.map { h -> ArchivedHour(at(date, h), diurnal(h, max), mm) })

  private fun todayHours(max: Double, from: Int = 0, to: Int = 23, mm: (Int) -> Double = { 0.0 }) =
    (from..to).map { h -> fused(at(today, h), diurnal(h, max), mm(h)) }

  // ------------------------------------------------------------------------------------------- archivio

  @Test
  fun `l'archivio tiene solo le ore gia' passate`() {
    val now = at(today, 10, 30)
    val archive = DayArchive.carry(null, lat, lon, todayHours(18.0), now)
    assertNotNull(archive)
    assertTrue(archive!!.hours.all { it.timestampMillis <= now })
    assertEquals(11, archive.hours.size) // 00..10
    assertEquals(lat, archive.latitude, 0.0)
  }

  @Test
  fun `nello stesso posto unisce, il giro nuovo vince, e le ore vecchie escono`() {
    val old = DayArchive(lat, lon, listOf(
      ArchivedHour(at(today.minusDays(4), 12), 10.0, 0.0),
      ArchivedHour(at(yesterday, 12), 15.0, 0.0),
      ArchivedHour(at(today, 2), 9.0, 0.0),
    ))
    val now = at(today, 3, 10)
    val carried = DayArchive.carry(old, lat + 0.05, lon, listOf(fused(at(today, 2), 9.5), fused(at(today, 3), 9.0), fused(at(today, 4), 8.0)), now)!!
    assertEquals(listOf(at(yesterday, 12), at(today, 2), at(today, 3)), carried.hours.map { it.timestampMillis })
    assertEquals(9.5, carried.hours[1].temperatureC!!, 0.0)
    // L'ancora resta quella di prima: lo stesso posto non si sposta a piccoli passi.
    assertEquals(lat, carried.latitude, 0.0)
  }

  @Test
  fun `dopo un viaggio l'archivio ricomincia da capo`() {
    val old = archiveOf(yesterday, 0..23, 20.0)
    val farLat = lat + 0.4 // circa 44 km piu' a nord
    val now = at(today, 1, 5)
    val carried = DayArchive.carry(old, farLat, lon, listOf(fused(at(today, 0), 12.0), fused(at(today, 1), 11.0)), now)!!
    assertEquals(farLat, carried.latitude, 0.0)
    assertEquals(2, carried.hours.size)
    assertTrue(old.isNear(lat + 0.1, lon))
    assertTrue(!old.isNear(farLat, lon))
  }

  @Test
  fun `senza ore passate non nasce un archivio`() {
    val future = listOf(fused(at(today, 15), 18.0))
    assertNull(DayArchive.carry(null, lat, lon, future, at(today, 9)))
  }

  // ------------------------------------------------------------------------------------------ confronto

  @Test
  fun `oggi 3 gradi piu' fresco di ieri`() {
    val now = at(today, 16)
    val archive = archiveOf(yesterday, 0..23, 20.0).let { it.copy(hours = it.hours + archiveOf(today, 0..12, 17.0).hours) }
    val comparison = DayComparisons.compare(archive, todayHours(17.0, from = 10), lat, lon, now, rome)!!
    val max = comparison.maxDelta!!
    assertEquals(17.0, max.todayC, 1e-9)
    assertEquals(20.0, max.yesterdayC, 1e-9)
    assertEquals(-3.0, max.deltaC, 1e-9)
    assertEquals(TemperatureTrend.COOLER, max.trend)
  }

  @Test
  fun `adesso contro ieri alla stessa ora, e sotto un grado si somigliano`() {
    val now = at(today, 9, 40)
    val archive = DayArchive(lat, lon, listOf(ArchivedHour(at(yesterday, 10), 12.0, 0.0)))
    val warmer = DayComparisons.compare(archive, listOf(fused(at(today, 10), 14.0)), lat, lon, now, rome)!!
    assertEquals(TemperatureTrend.WARMER, warmer.nowDelta!!.trend)
    assertEquals(2.0, warmer.nowDelta!!.deltaC, 1e-9)
    // Ieri non e' coperto abbastanza per una massima: niente numero inventato.
    assertNull(warmer.maxDelta)

    val similar = DayComparisons.compare(archive, listOf(fused(at(today, 10), 12.6)), lat, lon, now, rome)!!
    assertEquals(TemperatureTrend.SIMILAR, similar.nowDelta!!.trend)
  }

  @Test
  fun `ieri coperto solo di notte non da' una massima`() {
    val archive = archiveOf(yesterday, 0..10, 20.0).let { it.copy(hours = it.hours + archiveOf(yesterday, 18..23, 20.0).hours) }
    val comparison = DayComparisons.compare(archive, todayHours(17.0), lat, lon, at(today, 16), rome)
    assertNull(comparison?.maxDelta)
  }

  @Test
  fun `un archivio di un altro posto non si confronta`() {
    val far = archiveOf(yesterday, 0..23, 25.0, latitude = lat + 0.5)
    val comparison = DayComparisons.compare(far, todayHours(17.0), lat, lon, at(today, 16), rome)
    assertNull(comparison)
    assertNull(DayComparisons.compare(null, todayHours(17.0), lat, lon, at(today, 16), rome))
  }

  @Test
  fun `la pioggia di ieri e le ore di pioggia di oggi contro la norma`() {
    val archive = archiveOf(yesterday, 0..23, 18.0, mm = 0.25)
    val wetToday = todayHours(16.0) { h -> if (h in 8..13) 1.2 else 0.0 }
    val norm = RainNormInput(typicalWetHours = 2.0, samples = 4_000)
    val comparison = DayComparisons.compare(archive, wetToday, lat, lon, at(today, 7), rome, norm)!!
    assertEquals(6.0, comparison.yesterdayRainMm!!, 1e-9)
    val rain = comparison.rainNorm!!
    assertEquals(6, rain.todayWetHours)
    assertEquals(RainTrend.WETTER, rain.trend)

    val typical = DayComparisons.compare(archive, todayHours(16.0) { h -> if (h in 8..9) 0.5 else 0.0 }, lat, lon, at(today, 7), rome, norm)!!
    assertEquals(RainTrend.TYPICAL, typical.rainNorm!!.trend)

    val dry = DayComparisons.compare(archive, todayHours(16.0), lat, lon, at(today, 7), rome, RainNormInput(5.0, 4_000))!!
    assertEquals(RainTrend.DRIER, dry.rainNorm!!.trend)

    // Una climatologia con pochi casi non fa una norma: sedici celle con 40 pseudo-conteggi l'una vogliono migliaia di casi.
    val thin = DayComparisons.compare(archive, wetToday, lat, lon, at(today, 7), rome, RainNormInput(2.0, 120))!!
    assertNull(thin.rainNorm)
    val stillThin = DayComparisons.compare(archive, wetToday, lat, lon, at(today, 7), rome, RainNormInput(2.0, 1_000))!!
    assertNull(stillThin.rainNorm)
  }

  @Test
  fun `la massima di un giorno vuole le ore del pomeriggio`() {
    val full = (0..23).associate { at(today, it) to diurnal(it, 21.0) }
    assertEquals(21.0, DayComparisons.dayMaxC(full, today, rome)!!, 1e-9)
    val morning = (0..10).associate { at(today, it) to diurnal(it, 21.0) }
    assertNull(DayComparisons.dayMaxC(morning, today, rome))
  }
}
