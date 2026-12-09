package dev.pampa.fluidweather.core.model

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · I segnali del benessere: calo di pressione (sensore o previsione), sbalzo termico fra due giorni, afa
 * (indice di calore e bulbo umido), con le soglie scritte e senza segnali quando mancano i dati.
 */
class WellbeingTest {

  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val lat = 43.77
  private val lon = 11.25
  private val today: LocalDate = LocalDate.of(2026, 7, 8)

  private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
    ZonedDateTime.of(date, LocalTime.of(hour, minute), rome).toInstant().toEpochMilli()

  private fun hour(t: Long, temp: Double = 24.0, rh: Double? = 50.0, pressure: Double? = 1015.0, wetBulb: Double? = null): FusedHour =
    FusedHour(
      t,
      buildMap {
        put(FusionVariables.TEMPERATURE, FusedValue(temp, emptyList()))
        if (rh != null) put(FusionVariables.HUMIDITY, FusedValue(rh, emptyList()))
        if (pressure != null) put(FusionVariables.PRESSURE_MSL, FusedValue(pressure, emptyList()))
        if (wetBulb != null) put(FusionVariables.WET_BULB, FusedValue(wetBulb, emptyList()))
      },
      null,
    )

  private fun days(
    from: LocalDate = today,
    count: Int = 2,
    tweak: (LocalDate, Int, Long) -> FusedHour = { _, _, t -> hour(t) },
  ): List<FusedHour> = (0 until count).flatMap { d ->
    val date = from.plusDays(d.toLong())
    (0..23).map { h -> tweak(date, h, at(date, h)) }
  }

  @Test
  fun `l'indice di calore segue la tabella NWS`() {
    // 90 °F e 60% fanno 100 °F nella tabella del National Weather Service.
    assertEquals(37.8, Wellbeing.heatIndexC(32.22, 60.0)!!, 1.0)
    // 86 °F e 40%: 85 °F.
    assertEquals(29.4, Wellbeing.heatIndexC(30.0, 40.0)!!, 1.0)
    // Al fresco l'indice e' la temperatura, o quasi.
    assertEquals(20.0, Wellbeing.heatIndexC(20.0, 50.0)!!, 1.0)
    assertNull(Wellbeing.heatIndexC(Double.NaN, 50.0))
  }

  @Test
  fun `il barometro che scende di piu' di 4 hPa in 3 ore e' un calo forte, adesso`() {
    val now = at(today, 10, 15)
    val report = Wellbeing.assess(days(), now, rome, sensorSlope3hHpaPerHour = -1.5, archive = null, latitude = lat, longitude = lon)
    val drop = report.of(WellbeingKind.PRESSURE_DROP)!!
    assertEquals(WellbeingLevel.STRONG, drop.level)
    assertEquals(WellbeingSource.SENSOR, drop.source)
    assertEquals(-4.5, drop.value, 1e-9)
    assertEquals(now, drop.atMillis)
  }

  @Test
  fun `senza sensore il calo arriva dalla previsione, con l'ora`() {
    val now = at(today, 9)
    val hours = days { date, h, t ->
      val p = when {
        date != today -> 1003.0
        h < 15 -> 1015.0
        h > 18 -> 1003.0
        else -> 1015.0 - (h - 15) * 4.0
      }
      hour(t, pressure = p)
    }
    val drop = Wellbeing.assess(hours, now, rome, null, null, lat, lon).of(WellbeingKind.PRESSURE_DROP)!!
    assertEquals(WellbeingSource.FORECAST, drop.source)
    assertEquals(WellbeingLevel.STRONG, drop.level)
    assertEquals(-12.0, drop.value, 1e-9)
    assertEquals(at(today, 15), drop.atMillis)
  }

  @Test
  fun `pressione ferma - il segnale c'e' ma e' tranquillo, senza dati non c'e'`() {
    val calm = Wellbeing.assess(days(), at(today, 9), rome, sensorSlope3hHpaPerHour = 0.1, archive = null, latitude = lat, longitude = lon)
    assertEquals(WellbeingLevel.CALM, calm.of(WellbeingKind.PRESSURE_DROP)!!.level)

    val noPressure = days { _, _, t -> hour(t, pressure = null) }
    assertNull(Wellbeing.assess(noPressure, at(today, 9), rome, null, null, lat, lon).of(WellbeingKind.PRESSURE_DROP))

    val nothing = Wellbeing.assess(emptyList(), at(today, 9), rome, null, null, lat, lon)
    assertFalse(nothing.hasData)
  }

  @Test
  fun `domani 9 gradi piu' caldo di oggi e' uno sbalzo forte`() {
    val hours = days { date, h, t -> hour(t, temp = if (date == today) 12.0 + h * 0.3 else 21.0 + h * 0.3) }
    val swing = Wellbeing.assess(hours, at(today, 8), rome, null, null, lat, lon).of(WellbeingKind.TEMPERATURE_SWING)!!
    assertEquals(WellbeingLevel.STRONG, swing.level)
    assertEquals(9.0, swing.value, 1e-9)
    assertTrue(swing.towardTomorrow)
    assertEquals(WellbeingSource.FORECAST, swing.source)
  }

  @Test
  fun `ieri molto piu' caldo di oggi, dall'archivio dello stesso posto`() {
    val yesterday = today.minusDays(1)
    val archive = DayArchive(lat, lon, (0..23).map { h -> ArchivedHour(at(yesterday, h), 20.0 + h * 0.25, 0.0) })
    val hours = days { date, h, t -> hour(t, temp = if (date == today) 13.0 + h * 0.25 else 14.0 + h * 0.25) }
    val swing = Wellbeing.assess(hours, at(today, 8), rome, null, archive, lat, lon).of(WellbeingKind.TEMPERATURE_SWING)!!
    assertEquals(WellbeingSource.ARCHIVE, swing.source)
    assertEquals(-7.0, swing.value, 1e-9)
    assertEquals(WellbeingLevel.NOTICEABLE, swing.level)
    assertFalse(swing.towardTomorrow)

    // Lo stesso archivio, ma di un altro posto: resta solo il confronto con domani (un grado, tranquillo).
    val far = archive.copy(latitude = lat + 0.6)
    val other = Wellbeing.assess(hours, at(today, 8), rome, null, far, lat, lon).of(WellbeingKind.TEMPERATURE_SWING)!!
    assertEquals(WellbeingSource.FORECAST, other.source)
    assertEquals(WellbeingLevel.CALM, other.level)
  }

  @Test
  fun `afa - il bulbo umido alto la rende forte, all'ora di picco`() {
    val now = at(today, 8)
    val hours = days { date, h, t ->
      if (date == today && h == 15) hour(t, temp = 33.0, rh = 60.0) else hour(t, temp = 26.0, rh = 50.0)
    }
    val muggy = Wellbeing.assess(hours, now, rome, null, null, lat, lon).of(WellbeingKind.MUGGINESS)!!
    assertEquals(WellbeingLevel.STRONG, muggy.level)
    assertEquals(at(today, 15), muggy.atMillis)
    assertNotNull(muggy.wetBulbC)
    assertTrue(muggy.wetBulbC!! >= Wellbeing.WET_BULB_STRONG_C)
    assertTrue(muggy.value >= Wellbeing.HEAT_INDEX_NOTICEABLE_C)

    val mild = Wellbeing.assess(days { _, _, t -> hour(t, temp = 22.0, rh = 50.0) }, now, rome, null, null, lat, lon)
    assertEquals(WellbeingLevel.CALM, mild.of(WellbeingKind.MUGGINESS)!!.level)
  }

  @Test
  fun `il bulbo umido della fusione vince sulla stima`() {
    val hours = days { date, h, t ->
      if (date == today && h == 14) hour(t, temp = 30.0, rh = 40.0, wetBulb = 26.5) else hour(t, temp = 24.0, rh = 40.0)
    }
    val muggy = Wellbeing.assess(hours, at(today, 8), rome, null, null, lat, lon).of(WellbeingKind.MUGGINESS)!!
    assertEquals(26.5, muggy.wetBulbC!!, 1e-9)
    assertEquals(WellbeingLevel.STRONG, muggy.level)
  }

  @Test
  fun `senza umidita' un'ora non fa afa, nemmeno a 35 gradi`() {
    val dry = days { _, _, t -> hour(t, temp = 35.0, rh = null) }
    assertNull(Wellbeing.assess(dry, at(today, 8), rome, null, null, lat, lon).of(WellbeingKind.MUGGINESS))
  }

  @Test
  fun `i segnali forti vengono per primi`() {
    val hours = days { date, h, t ->
      if (date == today && h == 15) hour(t, temp = 33.0, rh = 60.0) else hour(t, temp = 24.0, rh = 50.0)
    }
    val report = Wellbeing.assess(hours, at(today, 8), rome, sensorSlope3hHpaPerHour = -0.9, archive = null, latitude = lat, longitude = lon)
    val levels = report.signals.map { it.level }
    assertEquals(levels.sortedByDescending { it.ordinal }, levels)
    // L'ora torrida fa anche uno sbalzo forte con domani (33 contro 24): i due forti stanno davanti al calo.
    assertEquals(WellbeingLevel.STRONG, report.signals.first().level)
    assertEquals(WellbeingLevel.STRONG, report.of(WellbeingKind.MUGGINESS)!!.level)
    assertEquals(WellbeingKind.PRESSURE_DROP, report.signals.last().kind)
    assertEquals(WellbeingLevel.NOTICEABLE, report.of(WellbeingKind.PRESSURE_DROP)!!.level)
  }
}
