package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.model.RainEventVerification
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
 * Ondata 2c-4a · Il diario «Chi ci ha preso, per te»: un vincitore per giorno sulle stesse domande, solo vicino a te,
 * i pari onesti, le serie di giorni e «ancora pochi dati» sotto le soglie.
 */
class SourceDiaryTest {

  private val rome: ZoneId = ZoneId.of("Europe/Rome")
  private val lat = 43.77
  private val lon = 11.25
  private val today: LocalDate = LocalDate.of(2026, 11, 30)
  private val now: Long = at(today, 18)

  private fun at(date: LocalDate, hour: Int): Long = ZonedDateTime.of(date, LocalTime.of(hour, 0), rome).toInstant().toEpochMilli()

  private fun verification(
    provider: String,
    date: LocalDate,
    round: Int,
    probability: Double,
    rained: Boolean,
    window: String = "0-1h",
    latitude: Double = lat,
    longitude: Double = lon,
  ): RainEventVerification {
    val issued = at(date, 6 + round)
    return RainEventVerification(
      prediction = RainEventPending(
        placeKey = "gps",
        latitude = latitude,
        longitude = longitude,
        roundId = issued,
        providerId = provider,
        window = window,
        issuedAtMillis = issued,
        probability = probability,
        modelVersion = "v-test",
        tier = null,
      ),
      rained = rained,
      truthSumMm = if (rained) 1.0 else 0.0,
      truthVoters = 3,
      truthSource = "panel-1",
      settledAtMillis = issued + 3_600_000L,
    )
  }

  /** Un giorno in cui [winner] dice la cosa giusta e gli altri sbagliano: otto domande, piove nella meta'. */
  private fun dayWon(date: LocalDate, winner: String, others: List<String> = listOf("open-meteo", "met-norway")): List<RainEventVerification> =
    (0 until 8).flatMap { r ->
      val rained = r % 2 == 0
      val good = verification(winner, date, r, if (rained) 0.9 else 0.1, rained)
      listOf(good) + others.filter { it != winner }.map { verification(it, date, r, 0.5, rained) }
    }

  @Test
  fun `vince chi ha il Brier piu' basso sulle stesse domande`() {
    val diary = SourceDiaries.build(dayWon(today.minusDays(1), "met-norway"), now, rome, lat, lon)
    val day = diary.days.single()
    assertEquals(today.minusDays(1), day.date)
    assertEquals("met-norway", day.winnerId)
    assertEquals(8, day.cases)
    assertEquals(2, day.sources)
  }

  @Test
  fun `un giorno asciutto in cui tutti dicevano zero e' pari`() {
    val dry = (0 until 8).flatMap { r ->
      listOf("open-meteo", "met-norway", RainBoardIds.BAROMETER).map { verification(it, today.minusDays(2), r, 0.02, rained = false) }
    }
    val day = SourceDiaries.build(dry, now, rome, lat, lon).days.single()
    assertNull(day.winnerId)
  }

  @Test
  fun `un giorno senza pioggia non premia la fonte piu' secca`() {
    // A dice 3%, B dice 10%, e non piove mai: i Brier sono 0,0009 contro 0,01, ma non c'era niente da prevedere.
    val dry = (0 until 8).flatMap { r ->
      listOf(verification("open-meteo", today.minusDays(1), r, 0.03, rained = false), verification("met-norway", today.minusDays(1), r, 0.10, rained = false))
    }
    val day = SourceDiaries.build(dry, now, rome, lat, lon).days.single()
    assertNull(day.winnerId)
    assertTrue(day.dry)
  }

  @Test
  fun `un distacco piccolo rispetto al Brier e' un pari`() {
    // Piove in meta' delle domande: A ha Brier 0,090, B 0,096. Il distacco (0,006) supera 0,002 ma e' sotto il 10%.
    val close = (0 until 8).flatMap { r ->
      val rained = r % 2 == 0
      listOf(
        verification("open-meteo", today.minusDays(1), r, if (rained) 0.70 else 0.30, rained),
        verification("met-norway", today.minusDays(1), r, if (rained) 0.69 else 0.31, rained),
      )
    }
    val day = SourceDiaries.build(close, now, rome, lat, lon).days.single()
    assertNull(day.winnerId)
    assertFalse(day.dry)
  }

  @Test
  fun `le previsioni lontane da te non contano`() {
    val far = dayWon(today.minusDays(1), "open-meteo").map {
      it.copy(prediction = it.prediction.copy(latitude = lat + 1.0))
    }
    assertTrue(SourceDiaries.build(far, now, rome, lat, lon).days.isEmpty())
  }

  @Test
  fun `riferimenti, ombre e giudici non gareggiano`() {
    val rows = dayWon(today.minusDays(1), "open-meteo") +
      (0 until 8).flatMap { r ->
        val rained = r % 2 == 0
        listOf(RainBoardIds.ALWAYS_ZERO, RainBoardIds.CLIMATOLOGY, RainBoardIds.BAROMETER_SOLO, ProviderRegistry.OPEN_METEO_AROME)
          .map { verification(it, today.minusDays(1), r, if (rained) 1.0 else 0.0, rained) }
      }
    val day = SourceDiaries.build(rows, now, rome, lat, lon).days.single()
    assertEquals("open-meteo", day.winnerId)
    assertEquals(2, day.sources)
  }

  @Test
  fun `sotto le sei domande un giorno non si giudica`() {
    val few = dayWon(today.minusDays(1), "open-meteo").filter { it.prediction.issuedAtMillis < at(today.minusDays(1), 6 + 4) }
    assertTrue(SourceDiaries.build(few, now, rome, lat, lon).days.isEmpty())
  }

  @Test
  fun `cinque giorni di fila, fino a ieri`() {
    val rows = (1..5).flatMap { dayWon(today.minusDays(it.toLong()), "met-norway") } + dayWon(today.minusDays(6), "open-meteo")
    val diary = SourceDiaries.build(rows, now, rome, lat, lon)
    val streak = diary.streak!!
    assertEquals("met-norway", streak.providerId)
    assertEquals(5, streak.days)
    assertTrue(streak.current)
    assertEquals("met-norway", diary.week.leaderId)
    assertEquals(5, diary.week.wins["met-norway"])
    assertEquals(1, diary.week.wins["open-meteo"])
    assertFalse(diary.week.fewData)
    assertEquals(today.minusDays(1), diary.days.first().date)
  }

  @Test
  fun `un giorno senza dati interrompe la serie`() {
    val rows = listOf(1, 2, 4, 5).flatMap { dayWon(today.minusDays(it.toLong()), "met-norway") }
    val streak = SourceDiaries.build(rows, now, rome, lat, lon).streak!!
    assertEquals(2, streak.days)
    assertTrue(streak.current)

    // Una serie finita una settimana fa non e' «in corso».
    val old = listOf(8, 9, 10).flatMap { dayWon(today.minusDays(it.toLong()), "open-meteo") }
    val past = SourceDiaries.build(old, now, rome, lat, lon).streak!!
    assertEquals(3, past.days)
    assertFalse(past.current)
  }

  @Test
  fun `con pochi giorni decisi dice ancora pochi dati e nessuno e' in testa`() {
    val rows = dayWon(today.minusDays(1), "met-norway") + dayWon(today.minusDays(2), "met-norway")
    val diary = SourceDiaries.build(rows, now, rome, lat, lon)
    assertTrue(diary.week.fewData)
    assertNull(diary.week.leaderId)
    assertTrue(diary.month.fewData)
    assertEquals(2, diary.week.decidedDays)

    assertTrue(SourceDiaries.build(emptyList(), now, rome, lat, lon).week.fewData)
    assertNull(SourceDiaries.build(emptyList(), now, rome, lat, lon).streak)
  }

  @Test
  fun `nel mese due fonti appaiate in testa non hanno un leader`() {
    val rows = (1..8).flatMap { d -> dayWon(today.minusDays(d.toLong()), if (d % 2 == 0) "met-norway" else "open-meteo") }
    val diary = SourceDiaries.build(rows, now, rome, lat, lon)
    assertFalse(diary.month.fewData)
    assertEquals(8, diary.month.judgedDays)
    assertNull(diary.month.leaderId)
    assertEquals(4, diary.month.wins["met-norway"])
    assertEquals(30, diary.month.days)
    assertEquals(7, diary.week.days)
    // Nessuna serie di almeno due giorni: si alternano.
    assertNull(diary.streak)
  }

  @Test
  fun `una fonte presente solo a tratti non spezza la gara degli altri`() {
    val rows = dayWon(today.minusDays(1), "met-norway") +
      listOf(verification("openweathermap", today.minusDays(1), 0, 0.9, rained = true))
    val day = SourceDiaries.build(rows, now, rome, lat, lon).days.single()
    assertEquals("met-norway", day.winnerId)
    assertEquals(2, day.sources)
  }

  @Test
  fun `la norma della pioggia somma le ore del giorno locale`() {
    val input = RainNorms.input({ 0.1 }, samples = 2_500, nowMillis = now, zone = rome)
    assertNotNull(input)
    assertEquals(2.4, input!!.typicalWetHours, 1e-9)
    assertEquals(2_500, input.samples)

    assertNull(RainNorms.input({ 0.1 }, samples = 100, nowMillis = now, zone = rome))
    // Sedici celle con 40 pseudo-conteggi l'una: mille casi non bastano a una norma.
    assertNull(RainNorms.input({ 0.1 }, samples = 1_000, nowMillis = now, zone = rome))
    assertNull(RainNorms.input({ t -> if (t == at(today, 13)) null else 0.1 }, samples = 2_500, nowMillis = now, zone = rome))

    // Il giorno del cambio d'ora ha 25 ore.
    val dstEnd = ZonedDateTime.of(LocalDate.of(2026, 10, 25), LocalTime.NOON, rome).toInstant().toEpochMilli()
    assertEquals(2.5, RainNorms.input({ 0.1 }, 2_500, dstEnd, rome)!!.typicalWetHours, 1e-9)
  }
}
