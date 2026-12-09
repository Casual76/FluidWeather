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
 * Ondata 2c-4a · «Quando conviene…»: il punteggio per ora sulle ore fuse e le finestre migliori di oggi e domani, con i
 * motivi in parole e la risposta onesta quando nessuna ora va bene.
 */
class ActivityWindowsTest {

  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val florenceLat = 43.77
  private val florenceLon = 11.25
  private val day: LocalDate = LocalDate.of(2026, 4, 14)

  private fun at(date: LocalDate, hour: Int, minute: Int = 0, zone: ZoneId = rome): Long =
    ZonedDateTime.of(date, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

  private fun hour(
    t: Long,
    temp: Double = 15.0,
    rh: Double = 55.0,
    wind: Double = 8.0,
    gust: Double? = 15.0,
    pop: Double = 0.0,
    mm: Double = 0.0,
    cloud: Double = 20.0,
    uv: Double = 2.0,
    kind: WeatherKind = WeatherKind.MOSTLY_CLEAR,
  ): FusedHour {
    val values = mutableMapOf(
      FusionVariables.TEMPERATURE to FusedValue(temp, emptyList()),
      FusionVariables.HUMIDITY to FusedValue(rh, emptyList()),
      FusionVariables.WIND_SPEED to FusedValue(wind, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(mm, emptyList()),
      FusionVariables.CLOUD_COVER to FusedValue(cloud, emptyList()),
      FusionVariables.UV_INDEX to FusedValue(uv, emptyList()),
    )
    if (gust != null) values[FusionVariables.WIND_GUST] = FusedValue(gust, emptyList())
    return FusedHour(t, values, kind)
  }

  /** Due giorni interi di ore, oggi e domani, con [tweak] per cambiarne alcune. */
  private fun twoDays(
    first: LocalDate = day,
    zone: ZoneId = rome,
    tweak: (Long, Int) -> FusedHour = { t, _ -> hour(t) },
  ): List<FusedHour> {
    val start = at(first, 0, zone = zone)
    val end = at(first.plusDays(2), 0, zone = zone)
    return generateSequence(start) { it + HOUR }.takeWhile { it < end }
      .map { t -> tweak(t, ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), zone).hour) }
      .toList()
  }

  @Test
  fun `una giornata asciutta e mite da' una finestra buona di corsa oggi e domani, coi motivi`() {
    val now = at(day, 9, 20)
    val outlook = ActivityWindows.outlook(OutdoorActivity.RUN, twoDays(), now, rome, florenceLat, florenceLon)

    assertEquals(listOf(WindowDay.TODAY, WindowDay.TOMORROW), outlook.days.map { it.day })
    val today = outlook.days[0].best
    assertNotNull(today)
    today!!
    assertEquals(WindowQuality.GOOD, today.quality)
    // Le ore passate non entrano: la finestra di oggi comincia adesso, non alle sei.
    assertEquals(now, today.startMillis)
    // La corsa si guarda fra le 6 e le 22.
    assertEquals(at(day, 22), today.endMillis)
    assertTrue(today.facts.first() is WindowFact.Dry)
    assertTrue(today.facts.any { it is WindowFact.Wind && it.level == WindLevel.CALM })
    assertTrue(today.facts.any { it is WindowFact.FeelsLike })

    val tomorrow = outlook.days[1].best!!
    assertEquals(at(day.plusDays(1), 6), tomorrow.startMillis)
    assertTrue(outlook.hasData)
  }

  @Test
  fun `pioggia tutto il giorno - nessuna finestra, e lo dice con la ragione`() {
    val wet = twoDays { t, _ -> hour(t, pop = 90.0, mm = 2.5, kind = WeatherKind.RAIN) }
    val outlook = ActivityWindows.outlook(OutdoorActivity.RUN, wet, at(day, 8), rome, florenceLat, florenceLon)
    outlook.days.forEach { d ->
      assertNull(d.best)
      assertEquals(WindowLimit.RAIN, d.limit)
      assertTrue(d.hoursConsidered > 0)
    }
    assertTrue(outlook.windows.isEmpty())
  }

  @Test
  fun `senza le ore di domani non inventa niente`() {
    val onlyToday = twoDays().filter { it.timestampMillis < at(day.plusDays(1), 0) }
    val outlook = ActivityWindows.outlook(OutdoorActivity.BIKE, onlyToday, at(day, 7), rome, florenceLat, florenceLon)
    val tomorrow = outlook.days.first { it.day == WindowDay.TOMORROW }
    assertNull(tomorrow.best)
    assertEquals(0, tomorrow.hoursConsidered)
    assertEquals(WindowLimit.NO_DATA, tomorrow.limit)

    val nothing = ActivityWindows.outlook(OutdoorActivity.RUN, emptyList(), at(day, 7), rome, florenceLat, florenceLon)
    assertFalse(nothing.hasData)
  }

  @Test
  fun `la finestra migliore evita la pioggia del pomeriggio e preferisce la piu' lunga`() {
    val hours = twoDays { t, h ->
      if (h in 13..17) hour(t, pop = 80.0, mm = 1.5, kind = WeatherKind.RAIN) else hour(t)
    }
    val today = ActivityWindows.outlook(OutdoorActivity.RUN, hours, at(day, 6), rome, florenceLat, florenceLon)
      .days.first().best!!
    // Mattina 6-13 (sette ore) contro sera 18-22 (quattro): vince la mattina.
    assertEquals(at(day, 6), today.startMillis)
    assertEquals(at(day, 13), today.endMillis)
  }

  @Test
  fun `il vento forte guasta la bici piu' della corsa`() {
    val windy = hour(at(day, 10), wind = 30.0, gust = 45.0)
    val run = ActivityWindows.scoreHour(OutdoorActivity.RUN, windy, rome, florenceLat, florenceLon)!!
    val bike = ActivityWindows.scoreHour(OutdoorActivity.BIKE, windy, rome, florenceLat, florenceLon)!!
    assertTrue("bici ${bike.score} < corsa ${run.score}", bike.score < run.score)
    assertEquals(WindowLimit.WIND, bike.limit)
  }

  @Test
  fun `il caldo afoso ferma la corsa, il freddo la bici`() {
    val hot = ActivityWindows.scoreHour(OutdoorActivity.RUN, hour(at(day, 15), temp = 35.0, rh = 50.0, wind = 3.0), rome, florenceLat, florenceLon)!!
    assertEquals(WindowLimit.HEAT, hot.limit)
    assertTrue(hot.score < ActivityWindows.FAIR_SCORE)

    val cold = ActivityWindows.scoreHour(OutdoorActivity.BIKE, hour(at(day, 8), temp = -3.0, rh = 70.0, wind = 10.0), rome, florenceLat, florenceLon)!!
    assertEquals(WindowLimit.COLD, cold.limit)
  }

  @Test
  fun `la corsa di notte non si giudica`() {
    assertNull(ActivityWindows.scoreHour(OutdoorActivity.RUN, hour(at(day, 3)), rome, florenceLat, florenceLon))
    assertNotNull(ActivityWindows.scoreHour(OutdoorActivity.RUN, hour(at(day, 6)), rome, florenceLat, florenceLon))
  }

  @Test
  fun `il bucato vuole la luce, l'aria asciutta e almeno tre ore`() {
    val night = ActivityWindows.scoreHour(OutdoorActivity.LAUNDRY, hour(at(day, 2)), rome, florenceLat, florenceLon)
    assertEquals(WindowLimit.NIGHT, night?.limit)
    assertEquals(0.0, night!!.score, 0.0)

    // Solo due ore asciutte fra la pioggia: troppo poco per stendere.
    val short = twoDays { t, h -> if (h in 11..12) hour(t, rh = 45.0) else hour(t, pop = 85.0, mm = 1.0, kind = WeatherKind.RAIN) }
    val shortDay = ActivityWindows.outlook(OutdoorActivity.LAUNDRY, short, at(day, 7), rome, florenceLat, florenceLon).days.first()
    assertNull(shortDay.best)
    assertEquals(WindowLimit.RAIN, shortDay.limit)

    // Afa umida: non asciuga.
    val humid = twoDays { t, _ -> hour(t, rh = 96.0, cloud = 90.0, kind = WeatherKind.CLOUDY) }
    val humidDay = ActivityWindows.outlook(OutdoorActivity.LAUNDRY, humid, at(day, 7), rome, florenceLat, florenceLon).days.first()
    assertNull(humidDay.best)
    assertEquals(WindowLimit.HUMIDITY, humidDay.limit)

    // Una bella giornata ventilata e asciutta: finestra buona di giorno, coi fatti del bucato.
    val dry = twoDays { t, _ -> hour(t, temp = 22.0, rh = 40.0, wind = 12.0, cloud = 10.0, kind = WeatherKind.CLEAR) }
    val best = ActivityWindows.outlook(OutdoorActivity.LAUNDRY, dry, at(day, 7), rome, florenceLat, florenceLon).days.first().best!!
    assertTrue(best.endMillis - best.startMillis >= 3 * HOUR)
    assertTrue(best.facts.any { it is WindowFact.Humidity && it.dry })
    assertTrue(best.facts.any { it is WindowFact.Temperature })
    assertTrue(SolarEphemeris.elevationDegrees(best.startMillis, florenceLat, florenceLon) > 0.0)
  }

  @Test
  fun `l'ora d'oro sta dove il sole e' basso, e il cielo coperto la spegne`() {
    val now = at(day, 12)
    val outlook = ActivityWindows.outlook(OutdoorActivity.GOLDEN_HOUR, twoDays { t, _ -> hour(t, cloud = 40.0) }, now, rome, florenceLat, florenceLon)
    val evening = outlook.days.first().best!!
    assertEquals(WindowQuality.GOOD, evening.quality)
    assertEquals(6.0, SolarEphemeris.elevationDegrees(evening.startMillis, florenceLat, florenceLon), 0.6)
    assertEquals(-4.0, SolarEphemeris.elevationDegrees(evening.endMillis, florenceLat, florenceLon), 0.6)
    assertTrue(evening.startMillis > now)
    assertTrue(evening.facts.any { it is WindowFact.Clouds && it.level == CloudLevel.SOME })

    val overcast = ActivityWindows.outlook(
      OutdoorActivity.GOLDEN_HOUR,
      twoDays { t, _ -> hour(t, cloud = 100.0, kind = WeatherKind.CLOUDY) },
      now, rome, florenceLat, florenceLon,
    ).days.first()
    assertNull(overcast.best)
    assertEquals(WindowLimit.CLOUDS, overcast.limit)
  }

  @Test
  fun `le stelle - luna nuova e cielo sereno si', luna piena no`() {
    val june = (1..30).map { LocalDate.of(2026, 6, it) }
    val newMoon = june.minBy { Moon.illuminatedFraction(at(it, 23)) }
    val fullMoon = june.maxBy { Moon.illuminatedFraction(at(it, 23)) }

    val clear = { first: LocalDate -> twoDays(first) { t, _ -> hour(t, cloud = 0.0, kind = WeatherKind.CLEAR, rh = 60.0) } }
    val dark = ActivityWindows.outlook(OutdoorActivity.STARS, clear(newMoon), at(newMoon, 12), rome, florenceLat, florenceLon)
      .days.first()
    val best = dark.best
    assertNotNull("luna nuova il ${newMoon}: ${dark.limit}", best)
    assertEquals(WindowQuality.GOOD, best!!.quality)
    assertTrue(best.facts.any { it is WindowFact.Darkness && it.full })
    assertTrue(SolarEphemeris.elevationDegrees(best.startMillis + 30 * 60_000L, florenceLat, florenceLon) < -12.0)

    val bright = ActivityWindows.outlook(OutdoorActivity.STARS, clear(fullMoon), at(fullMoon, 12), rome, florenceLat, florenceLon)
      .days.first()
    assertTrue(bright.best == null || bright.best!!.quality == WindowQuality.FAIR)
    assertEquals(WindowLimit.MOONLIGHT, bright.limit)

    val cloudy = ActivityWindows.outlook(
      OutdoorActivity.STARS,
      twoDays(newMoon) { t, _ -> hour(t, cloud = 95.0, kind = WeatherKind.CLOUDY) },
      at(newMoon, 12), rome, florenceLat, florenceLon,
    ).days.first()
    assertNull(cloudy.best)
    assertEquals(WindowLimit.CLOUDS, cloudy.limit)
  }

  @Test
  fun `alle due di notte stanotte e' la notte in corso, non quella di stasera`() {
    val june = (1..30).map { LocalDate.of(2026, 6, it) }
    val newMoon = june.minBy { Moon.illuminatedFraction(at(it, 23)) }
    val hours = twoDays(newMoon) { t, _ -> hour(t, cloud = 0.0, kind = WeatherKind.CLEAR) }
    val now = at(newMoon.plusDays(1), 1, 10)
    val outlook = ActivityWindows.outlook(OutdoorActivity.STARS, hours, now, rome, florenceLat, florenceLon)
    val tonight = outlook.days.first { it.day == WindowDay.TODAY }.best
    assertNotNull(tonight)
    assertEquals(now, tonight!!.startMillis)
    assertTrue(tonight.endMillis <= at(newMoon.plusDays(1), 5))
  }

  @Test
  fun `fra le 7 e mezzogiorno le stelle guardano la notte di stasera`() {
    val december = (1..31).map { LocalDate.of(2026, 12, it) }
    val newMoon = december.minBy { Moon.illuminatedFraction(at(it, 21)) }
    val hours = twoDays(newMoon) { t, _ -> hour(t, cloud = 0.0, kind = WeatherKind.CLEAR) }
    for ((h, m) in listOf(7 to 0, 8 to 0, 11 to 59)) {
      val now = at(newMoon, h, m)
      val tonight = ActivityWindows.outlook(OutdoorActivity.STARS, hours, now, rome, florenceLat, florenceLon).days.first()
      assertEquals("alle $h:$m", WindowDay.TODAY, tonight.day)
      val best = tonight.best
      assertNotNull("alle $h:$m stasera e' limpida", best)
      assertTrue("alle $h:$m la finestra e' stasera", best!!.startMillis >= at(newMoon, 17))
      assertFalse(tonight.finished)
    }
    // Alle 6:59 la notte in corso ha gia' finito il buio: e' finita, e domani notte e' quella di stasera.
    val dawn = ActivityWindows.outlook(OutdoorActivity.STARS, hours, at(newMoon, 6, 59), rome, florenceLat, florenceLon)
    assertTrue(dawn.days.first().finished)
    assertNull(dawn.days.first().best)
    assertTrue(dawn.days.last().best!!.startMillis >= at(newMoon, 17))
  }

  @Test
  fun `alle 23 la corsa di oggi e' finita, non e' senza ore buone`() {
    val late = ActivityWindows.outlook(OutdoorActivity.RUN, twoDays(), at(day, 23), rome, florenceLat, florenceLon)
    val today = late.days.first()
    assertTrue(today.finished)
    assertNull(today.best)
    assertNull(today.limit)
    assertEquals(0, today.hoursConsidered)
    assertNotNull(late.days.last().best)

    val golden = ActivityWindows.outlook(OutdoorActivity.GOLDEN_HOUR, twoDays(), at(day, 22), rome, florenceLat, florenceLon)
    assertTrue(golden.days.first().finished)

    // Senza previsione non e' «finita»: e' che non c'e'.
    val onlyToday = twoDays().filter { it.timestampMillis < at(day.plusDays(1), 0) }
    val noTomorrow = ActivityWindows.outlook(OutdoorActivity.RUN, onlyToday, at(day, 9), rome, florenceLat, florenceLon).days.last()
    assertFalse(noTomorrow.finished)
  }

  @Test
  fun `una finestra gia' cominciata lo dice, una di domani no`() {
    val outlook = ActivityWindows.outlook(OutdoorActivity.RUN, twoDays(), at(day, 9, 20), rome, florenceLat, florenceLon)
    assertTrue(outlook.days.first().best!!.startsNow)
    assertFalse(outlook.days.last().best!!.startsNow)
    val early = ActivityWindows.outlook(OutdoorActivity.RUN, twoDays(), at(day, 5, 10), rome, florenceLat, florenceLon)
    assertFalse("alle 5:10 la finestra comincia alle 6", early.days.first().best!!.startsNow)
  }

  @Test
  fun `al nord d'estate il cielo non diventa mai buio abbastanza`() {
    val helsinki = ZoneId.of("Europe/Helsinki")
    val midsummer = LocalDate.of(2026, 6, 21)
    val hours = twoDays(midsummer, helsinki) { t, _ -> hour(t, cloud = 0.0, kind = WeatherKind.CLEAR) }
    val night = ActivityWindows.outlook(OutdoorActivity.STARS, hours, at(midsummer, 12, zone = helsinki), helsinki, 60.17, 24.94)
      .days.first()
    assertNull(night.best)
    assertEquals(WindowLimit.BRIGHT_NIGHT, night.limit)
  }

  @Test
  fun `tutte le attivita' nell'ordine stabile, con id che non cambiano`() {
    val all = ActivityWindows.all(twoDays(), at(day, 9), rome, florenceLat, florenceLon)
    assertEquals(OutdoorActivity.entries, all.map { it.activity })
    assertEquals(listOf("run", "bike", "laundry", "golden-hour", "stars"), OutdoorActivity.entries.map { it.id })
  }

  private companion object {
    const val HOUR = 3_600_000L
  }
}
