package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.ActivityWindows
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WindowDay
import dev.pampa.fluidweather.core.model.WindowLimit
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · La scheda «Quando conviene…» parla di oggi finché oggi ha ore da giudicare; dopo passa a domani, e non
 * dice mai «nessuna ora buona oggi» quando oggi è semplicemente finito.
 */
class ActivityCardsTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val day = LocalDate.of(2026, 4, 14)

  private fun at(date: LocalDate, hour: Int) = ZonedDateTime.of(date, LocalTime.of(hour, 0), rome).toInstant().toEpochMilli()

  private fun hours(rainyDay: LocalDate? = null): List<FusedHour> = (0 until 48).map { h ->
    val t = at(day, 0) + h * 3_600_000L
    val wet = rainyDay != null && ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(t), rome).toLocalDate() == rainyDay
    FusedHour(
      t,
      mapOf(
        FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList()),
        FusionVariables.HUMIDITY to FusedValue(55.0, emptyList()),
        FusionVariables.WIND_SPEED to FusedValue(8.0, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(if (wet) 90.0 else 0.0, emptyList()),
        FusionVariables.PRECIPITATION to FusedValue(if (wet) 2.0 else 0.0, emptyList()),
        FusionVariables.CLOUD_COVER to FusedValue(20.0, emptyList()),
      ),
      if (wet) WeatherKind.RAIN else WeatherKind.MOSTLY_CLEAR,
    )
  }

  private fun pick(now: Long, rainyDay: LocalDate? = null, activity: OutdoorActivity = OutdoorActivity.RUN) =
    ActivityCards.pick(ActivityWindows.outlook(activity, hours(rainyDay), now, rome, 43.77, 11.25))

  @Test
  fun `alle 23 la scheda della corsa mostra domani`() {
    val late = pick(at(day, 23))
    assertTrue(late is ActivityCardPick.Tomorrow)
    assertEquals(WindowDay.TOMORROW, (late as ActivityCardPick.Tomorrow).window.day)

    // Oggi finito e domani pioggia: «per oggi è finita», non «nessuna ora buona oggi».
    assertEquals(ActivityCardPick.DoneForToday, pick(at(day, 23), rainyDay = day.plusDays(1)))
  }

  @Test
  fun `di giorno la scheda parla di oggi, anche quando oggi non va`() {
    assertTrue(pick(at(day, 10)) is ActivityCardPick.Today)
    val wet = pick(at(day, 10), rainyDay = day)
    assertEquals(ActivityCardPick.NoneToday(WindowLimit.RAIN), wet)
    assertFalse(wet is ActivityCardPick.DoneForToday)
  }

  @Test
  fun `senza previsione lo dice`() {
    val empty = ActivityCards.pick(ActivityWindows.outlook(OutdoorActivity.BIKE, emptyList(), at(day, 10), rome, 43.77, 11.25))
    assertEquals(ActivityCardPick.NoData, empty)
  }

  @Test
  fun `in italiano solo l'una elide - dall'1, ma dalle 8, dalle 11 e dalle 13`() {
    assertTrue(TimePrepositions.elides(1, is24Hour = true))
    for (h in listOf(0, 8, 9, 10, 11, 12, 13, 18, 20, 21, 23)) assertFalse("ore $h", TimePrepositions.elides(h, is24Hour = true))
    // Con l'orologio a 12 ore conta il quadrante: le 13 sono «l'una»; le 20 restano «le otto», le 23 «le undici».
    for (h in listOf(1, 13)) assertTrue("ore $h a 12h", TimePrepositions.elides(h, is24Hour = false))
    for (h in listOf(0, 8, 11, 12, 14, 20, 23)) assertFalse("ore $h a 12h", TimePrepositions.elides(h, is24Hour = false))
  }
}
