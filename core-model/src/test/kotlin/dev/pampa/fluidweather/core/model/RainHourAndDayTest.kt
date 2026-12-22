package dev.pampa.fluidweather.core.model

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Di quale ora parla una riga di pioggia, quando un'ora e' «asciutta», e com'e' stato un giorno intero: le tre regole che
 * tutta l'app legge da qui, in un posto solo.
 */
class RainHourAndDayTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val day = LocalDate.of(2026, 7, 10)
  private val midnight = day.atStartOfDay(rome).toInstant().toEpochMilli()

  private fun fused(at: Long, temp: Double? = 20.0, pop: Double? = 5.0, mm: Double? = 0.0, kind: WeatherKind? = WeatherKind.CLEAR) =
    FusedHour(at, buildMap {
      temp?.let { put(FusionVariables.TEMPERATURE, FusedValue(it, emptyList())) }
      pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
      mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
      put(FusionVariables.HUMIDITY, FusedValue(50.0, emptyList()))
      put(FusionVariables.WIND_SPEED, FusedValue(8.0, emptyList()))
    }, kind)

  private fun day(change: (Int) -> FusedHour? = { null }) = (0..23).map { change(it) ?: fused(midnight + it * hour) }

  // -------------------------------------------------------------- l'intervallo di una riga

  private fun bundle(accumulation: PrecipitationAccumulation?, rows: List<HourlyPoint>) =
    ForecastBundle("x", 0L, 44.0, 11.0, rows, hourlyPrecipitation = accumulation)

  @Test
  fun `la stessa pioggia fra le 14 e le 15 si trova in fondo o in testa alla riga`() {
    val at14 = midnight + 14 * hour
    val preceding = bundle(PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING),
      (12..17).map { HourlyPoint(midnight + it * hour, precipitationMm = if (it == 15) 4.0 else 0.0) })
    val following = bundle(PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING),
      (12..17).map { HourlyPoint(midnight + it * hour, precipitationMm = if (it == 14) 4.0 else 0.0) })
    for (source in listOf(preceding, following)) {
      assertEquals(4.0, source.rainMmFrom(at14)!!, 0.0)
      assertEquals(4.0, source.rainRowAt(at14 + 59 * 60_000L)!!.precipitationMm!!, 0.0)
      assertEquals(0.0, source.rainMmFrom(at14 - hour)!!, 0.0)
      assertEquals(0.0, source.rainMmFrom(at14 + hour)!!, 0.0)
    }
    // Oltre l'ultima riga non c'e' un valore: non si ripesca quello vicino.
    assertNull(preceding.rainMmFrom(midnight + 17 * hour))
  }

  @Test
  fun `tre ore di pioggia diventano millimetri all'ora su tutte e tre`() {
    val steps = bundle(PrecipitationAccumulation(3 * hour, AccumulationAnchor.PRECEDING),
      listOf(HourlyPoint(midnight + 12 * hour, precipitationMm = 0.0), HourlyPoint(midnight + 15 * hour, precipitationMm = 6.0)))
    assertEquals(listOf(0.0, 2.0, 2.0, 2.0), (11..14).map { steps.rainMmFrom(midnight + it * hour) })
  }

  @Test
  fun `la condizione segue la pioggia, le nuvole restano all'istante`() {
    val kinds = mapOf(13 to WeatherKind.CLEAR, 14 to WeatherKind.CLOUDY, 15 to WeatherKind.RAIN, 16 to WeatherKind.PARTLY_CLOUDY, 17 to WeatherKind.CLEAR)
    val source = bundle(PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING),
      kinds.map { (h, kind) -> HourlyPoint(midnight + h * hour, precipitationMm = 0.0, kind = kind) })
    // La riga delle 15 racconta 14–15: alle 14 piove, alle 15 no; alle 13 e alle 16 il cielo e' quello dell'istante.
    assertEquals(listOf(WeatherKind.CLEAR, WeatherKind.RAIN, WeatherKind.PARTLY_CLOUDY, WeatherKind.PARTLY_CLOUDY),
      (13..16).map { source.kindFrom(midnight + it * hour) })
  }

  @Test
  fun `senza metadati resta la riga piu' vicina`() {
    val rows = listOf(HourlyPoint(midnight, precipitationMm = 1.0), HourlyPoint(midnight + hour, precipitationMm = 2.0))
    for (unknown in listOf(null, PrecipitationAccumulation(), PrecipitationAccumulation(hour)))
      assertEquals(2.0, bundle(unknown, rows).rainMmFrom(midnight + hour)!!, 0.0)
  }

  @Test
  fun `l'ora di adesso e' quella che contiene l'istante, e sei ore cominciano da lei`() {
    val hours = day { h -> if (h == 14) fused(midnight + 14 * hour, pop = 80.0) else null }
    val at1440 = midnight + 14 * hour + 40 * 60_000L
    assertEquals(midnight + 14 * hour, hours.hourContaining(at1440)!!.timestampMillis)
    assertEquals(80, hours.rainProbabilityPercent(at1440))
    assertEquals(5, hours.rainProbabilityPercent(midnight + 15 * hour))
    assertEquals((14..16).map { midnight + it * hour }, hours.overlapping(at1440, midnight + 17 * hour).map { it.timestampMillis })
  }

  @Test
  fun `una riga a cavallo di due ore si divide, non si raddoppia`() {
    // Meteosource scrive le date nell'ora del posto: a Delhi le sue righe stanno a cavallo delle ore degli altri.
    val rows = (0..5).map { HourlyPoint(midnight + it * hour, precipitationMm = if (it == 2) 3.0 else 0.0, precipitationProbabilityPercent = 10.0 * it) }
    val source = bundle(PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING), rows)
    val local = (0..4).map { midnight + it * hour + hour / 2 }
    assertEquals(listOf(0.0, 1.5, 1.5, 0.0, 0.0), local.map { source.rainMmFrom(it) })
    assertEquals("la probabilita' e' una riga sola, quella che copre la meta' dell'ora", 20.0, source.rainRowFrom(local[1])!!.precipitationProbabilityPercent!!, 0.0)
    assertNull("mezz'ora coperta non e' un'ora", source.rainMmFrom(midnight + 5 * hour + hour / 2))
  }

  // ----------------------------------------------------------------------------- le soglie

  @Test
  fun `asciutto sotto il 25, pioggia dal 60, possibile in mezzo`() {
    assertEquals(RainLevel.DRY, RainLevels.of(24.9, 0.0))
    assertEquals(RainLevel.POSSIBLE, RainLevels.of(25.0, 0.0))
    assertEquals(RainLevel.POSSIBLE, RainLevels.of(59.9, 0.4))
    assertEquals(RainLevel.LIKELY, RainLevels.of(60.0, 0.0))
    // I millimetri contano da soli se la pioggia e' vera, o se la percentuale manca.
    assertEquals(RainLevel.LIKELY, RainLevels.of(33.0, 0.5))
    assertEquals(RainLevel.POSSIBLE, RainLevels.of(10.0, 0.2))
    assertEquals(RainLevel.LIKELY, RainLevels.of(null, 0.2))
    // L'icona della pioggia non sta con «asciutto»; senza dati non si dice niente.
    assertEquals(RainLevel.POSSIBLE, RainLevels.of(10.0, 0.0, WeatherKind.RAIN))
    assertEquals(RainLevel.UNKNOWN, RainLevels.of(null, Double.NaN, WeatherKind.RAIN))
  }

  // ------------------------------------------------------------------- massima e minima

  @Test
  fun `massima e minima sono di tutto il giorno, a qualunque ora si guardi`() {
    val hours = day { h -> fused(midnight + h * hour, temp = 18.0 + if (h <= 15) h.toDouble() else 30.0 - h) }
    for (h in listOf(0, 9, 15, 21, 23)) assertEquals("alle $h", 18.0 to 33.0, hours.todayRange(midnight + h * hour + 60_000L, rome))
  }

  @Test
  fun `un giorno coperto a meta' non ha una massima`() {
    val full = day()
    val holes = listOf(full.drop(1), full.dropLast(1), full.filterIndexed { i, _ -> i != 10 }, full.drop(20), emptyList(),
      full.mapIndexed { i, h -> if (i == 3) h.copy(values = emptyMap()) else h })
    holes.forEach { assertEquals(null to null, it.dayRange(day, rome)) }
    // Lo stesso per il giornaliero, che pero' tiene la riga con la sua icona.
    val partial = DailyAggregate.of(full.drop(20), rome, null, null, day).single()
    assertNull(partial.maxC)
    assertEquals(WeatherKind.CLEAR, partial.kind)
  }

  @Test
  fun `un ultimo giorno a cui manca la sera non si elenca`() {
    // Il fornitore a dieci giorni si ferma alle 22: di quel giorno non si sa la massima.
    fun days(hours: Int) = DailyAggregate.of((0 until hours).map { fused(midnight + it * hour) }, rome, null, null, day).map { it.date }
    assertEquals(listOf(day, day.plusDays(1)), days(48))
    assertEquals(listOf(day), days(47))
    assertEquals(listOf(day), days(25))
    // Oggi invece resta, anche a meta'.
    assertEquals(listOf(day), days(5))
    // Un buco a meta' settimana non e' la fine della previsione: il giorno c'e', senza massima.
    val hole = DailyAggregate.of((0 until 72).filter { it != 30 }.map { fused(midnight + it * hour) }, rome, null, null, day)
    assertEquals(listOf(false, true, false), hole.map { it.maxC == null })
  }

  @Test
  fun `il giorno e' quello del posto, anche con l'ora legale che cambia`() {
    val tokyo = ZoneId.of("Asia/Tokyo")
    val hours = (-30..60).map { fused(midnight + it * hour, temp = it.toDouble()) }
    // Mezzanotte a Tokyo e' le 17 del giorno prima a Roma.
    assertEquals(-7.0 to 16.0, hours.dayRange(day, tokyo))
    for (change in listOf(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 25))) {
      val start = change.atStartOfDay(rome).toInstant().toEpochMilli()
      val end = change.plusDays(1).atStartOfDay(rome).toInstant().toEpochMilli()
      val exact = (start until end step hour).mapIndexed { i, t -> fused(t, temp = i.toDouble()) }
      assertEquals(0.0 to exact.size - 1.0, exact.dayRange(change, rome))
    }
  }

  @Test
  fun `il valore attuale non sta fuori da massima e minima`() {
    val hours = day { h -> fused(midnight + h * hour, temp = if (h == 15) 9.0 else 7.0) }
    val now = midnight + 14 * hour + 40 * 60_000L
    val current = ProviderCurrent(now - 60_000L, temperatureC = 10.2)
    assertEquals(7.0 to 10.2, hours.todayRange(now, rome, current))
    assertEquals(10.2, DailyAggregate.of(hours, rome, null, null, day, current = current).single().maxC!!, 0.0)
    // Quello di ieri non e' di oggi.
    assertEquals(7.0 to 9.0, hours.todayRange(now, rome, ProviderCurrent(midnight - 60_000L, temperatureC = 10.2)))
  }

  @Test
  fun `alle 23 e 40 la temperatura di adesso resta di oggi`() {
    val hours = day { h -> fused(midnight + h * hour, temp = 20.0) } + fused(midnight + 24 * hour, temp = 12.0)
    val now = midnight + 23 * hour + 40 * 60_000L
    assertEquals(12.0, hours.nearestHour(now)!!.first.values.getValue(FusionVariables.TEMPERATURE).value, 0.0)
    assertEquals(20.0, hours.nearestHourToday(now, rome)!!.values.getValue(FusionVariables.TEMPERATURE).value, 0.0)
    // Un giro vecchio, senza ore di oggi, si mostra lo stesso: la testata ne dice l'eta'.
    assertEquals(hours.last(), hours.nearestHourToday(midnight + 72 * hour, rome))
  }

  // -------------------------------------------------------------------- l'icona del giorno

  private fun kindWith(vararg wet: Pair<IntRange, FusedHour>): WeatherKind? = DailyAggregate.kindOf(
    day { h -> wet.firstOrNull { h in it.first }?.second?.copy(timestampMillis = midnight + h * hour)
      ?: fused(midnight + h * hour, kind = if (h in 7..20) WeatherKind.PARTLY_CLOUDY else WeatherKind.CLEAR) }, rome)

  private fun wet(kind: WeatherKind, pop: Double?, mm: Double?) = fused(0L, pop = pop, mm = mm, kind = kind)

  @Test
  fun `il temporale vince sul sole piu' frequente`() {
    assertEquals(WeatherKind.THUNDERSTORM, kindWith(14..18 to wet(WeatherKind.THUNDERSTORM, 88.0, 14.5)))
    assertEquals(WeatherKind.THUNDERSTORM, kindWith(17..17 to wet(WeatherKind.THUNDERSTORM, 65.0, 1.0)))
    assertEquals(WeatherKind.THUNDERSTORM, kindWith(2..3 to wet(WeatherKind.THUNDERSTORM, 40.0, 0.3)))
    // Un'ora sola e solo possibile non basta, e nemmeno un'icona che i numeri smentiscono.
    assertEquals(WeatherKind.PARTLY_CLOUDY, kindWith(17..17 to wet(WeatherKind.THUNDERSTORM, 30.0, 0.1)))
    assertEquals(WeatherKind.PARTLY_CLOUDY, kindWith(15..17 to wet(WeatherKind.THUNDERSTORM, 8.0, 0.0)))
  }

  @Test
  fun `una pioviggine all'alba non cambia una giornata di sole, un rovescio vero si'`() {
    assertEquals(WeatherKind.PARTLY_CLOUDY, kindWith(5..5 to wet(WeatherKind.DRIZZLE, 80.0, 0.3)))
    assertEquals(WeatherKind.RAIN, kindWith(16..16 to wet(WeatherKind.RAIN, 70.0, 3.0)))
    assertEquals(WeatherKind.DRIZZLE, kindWith(9..11 to wet(WeatherKind.DRIZZLE, 65.0, 0.2)))
    // Fra le piogge parla quella che porta piu' acqua.
    assertEquals(WeatherKind.HEAVY_RAIN, kindWith(9..12 to wet(WeatherKind.DRIZZLE, 65.0, 0.3), 13..13 to wet(WeatherKind.HEAVY_RAIN, 80.0, 9.0)))
  }

  @Test
  fun `la giornata tiene la pioggia gia' caduta e la percentuale dei modelli`() {
    fun rain(pop: Double, mm: Double, kind: WeatherKind) = fused(midnight + 14 * hour, pop = pop, mm = mm, kind = kind)
    fun today(at14: FusedHour) = DailyAggregate.of(day { if (it == 14) at14 else null }, rome, null, null, day, 1).single()
    val models = rain(5.0, 0.0, WeatherKind.CLEAR)
    // Il radar ha visto cadere 9 mm, adesso e' asciutto.
    val stopped = today(rain(3.0, 0.0, WeatherKind.CLEAR).copy(beforeSensors = models, soFar = rain(92.0, 9.0, WeatherKind.RAIN)))
    assertEquals(Triple(WeatherKind.RAIN, 92.0, 9.0), Triple(stopped.kind, stopped.precipitationProbabilityMaxPercent, stopped.precipitationMm))
    // Il barometro abbassa quest'ora al 41%: «Oggi» resta all'80 dei modelli. Se la alza, «Oggi» non sta sotto l'ora.
    assertEquals(80.0, today(rain(41.0, 0.3, WeatherKind.RAIN).copy(beforeSensors = rain(80.0, 0.3, WeatherKind.RAIN))).precipitationProbabilityMaxPercent!!, 0.0)
    assertEquals(55.0, today(rain(55.0, 0.0, WeatherKind.CLEAR).copy(beforeSensors = models)).precipitationProbabilityMaxPercent!!, 0.0)
  }

  @Test
  fun `la neve vince come il temporale, e il temporale vince sulla neve`() {
    assertEquals(WeatherKind.SNOW, kindWith(7..7 to wet(WeatherKind.SNOW, 62.0, 0.4)))
    assertEquals(WeatherKind.THUNDERSTORM,
      kindWith(7..9 to wet(WeatherKind.SNOW, 62.0, 0.4), 15..15 to wet(WeatherKind.THUNDERSTORM, 70.0, 2.0)))
  }

  @Test
  fun `le attivita' di oggi finite si dicono finite`() {
    val now = midnight + 21 * hour + 5 * 60_000L
    val hours = (-3..48).map { fused(midnight + it * hour, temp = 18.0) }
      .filter { it.timestampMillis >= fusedHoursStart(now) }
    val today = ActivityWindows.outlook(OutdoorActivity.LAUNDRY, hours, now, rome, 43.8, 11.2).days.first { it.day == WindowDay.TODAY }
    assertEquals(true, today.finished)
    assertNull(today.limit)
  }
}
