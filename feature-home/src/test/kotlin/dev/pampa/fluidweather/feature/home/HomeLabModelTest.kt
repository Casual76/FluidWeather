package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.RainEventVerification
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · Il contenitore dei conti del Laboratorio: un errore diventa «non disponibile» (la Home resta in piedi),
 * una funzione spenta dimentica il suo valore, e il diario non rilegge un mese di giudizi a ogni fix GPS.
 */
class HomeLabModelTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val day = LocalDate.of(2026, 4, 14)
  private val now = ZonedDateTime.of(day, LocalTime.of(10, 0), rome).toInstant().toEpochMilli()

  private val hours: List<FusedHour> = (0 until 48).map { h ->
    FusedHour(
      ZonedDateTime.of(day, LocalTime.MIDNIGHT, rome).toInstant().toEpochMilli() + h * 3_600_000L,
      mapOf(
        FusionVariables.TEMPERATURE to FusedValue(15.0, emptyList()),
        FusionVariables.HUMIDITY to FusedValue(55.0, emptyList()),
        FusionVariables.PRESSURE_MSL to FusedValue(1015.0, emptyList()),
      ),
      null,
    )
  }

  private fun inputs(pages: Set<HomeLabPage> = HomeLabPage.entries.toSet(), latitude: Double = 43.771, longitude: Double = 11.251) =
    LabInputs(pages, hours, null, latitude, longitude, "Europe/Rome", null, now)

  private class CountingSources(private val fail: Boolean = false) {
    var reads = 0
    val sources = LabSources(
      rainVerificationsSince = { _ ->
        reads++
        if (fail) error("database chiuso") else emptyList<RainEventVerification>()
      },
      rainNorm = { _, _, _, _ -> null },
    )
  }

  @Test
  fun `un calcolo che si rompe diventa non disponibile, la cancellazione passa`() = runTest {
    assertEquals(LabValue.Unavailable, labCompute<Int> { error("boom") })
    assertEquals(LabValue.Ready(null), labCompute<Int?> { null })
    val cancelled = runCatching { labCompute { throw CancellationException("via") } }
    assertTrue(cancelled.exceptionOrNull() is CancellationException)
  }

  @Test
  fun `una lettura del diario che fallisce non porta giu' le altre funzioni`() = runTest {
    val model = HomeLabModel()
    model.update(inputs(), now, CountingSources(fail = true).sources, rome)
    assertEquals(LabValue.Unavailable, model.diary)
    assertTrue(model.activities is LabValue.Ready)
    assertTrue(model.comparison is LabValue.Ready)
    assertTrue(model.wellbeing is LabValue.Ready)
    assertEquals(rome, model.zone)
    assertEquals(now, model.nowMillis)
  }

  @Test
  fun `spegnendo una funzione il suo valore si dimentica`() = runTest {
    val model = HomeLabModel()
    model.update(inputs(), now, CountingSources().sources, rome)
    model.forget(setOf(HomeLabPage.ACTIVITIES))
    assertTrue(model.activities is LabValue.Ready)
    assertEquals(LabValue.Loading, model.comparison)
    assertEquals(LabValue.Loading, model.wellbeing)
    assertEquals(LabValue.Loading, model.diary)
  }

  @Test
  fun `il diario non rilegge per un fix GPS a pochi metri, ma si' dopo uno spostamento`() = runTest {
    val model = HomeLabModel()
    val counting = CountingSources()
    model.update(inputs(latitude = 43.7712), now, counting.sources, rome)
    model.update(inputs(latitude = 43.7714), now + 60_000L, counting.sources, rome)
    assertEquals(1, counting.reads)
    model.update(inputs(latitude = 43.80), now + 120_000L, counting.sources, rome)
    assertEquals(2, counting.reads)
    // Spento e riacceso: si rilegge, il valore di prima non torna.
    model.forget(emptySet())
    model.update(inputs(latitude = 43.80), now + 180_000L, counting.sources, rome)
    assertEquals(3, counting.reads)
  }

  @Test
  fun `le funzioni spente non si calcolano`() = runTest {
    val model = HomeLabModel()
    val counting = CountingSources()
    model.update(inputs(pages = setOf(HomeLabPage.WELLBEING)), now, counting.sources, rome)
    assertEquals(0, counting.reads)
    assertEquals(LabValue.Loading, model.activities)
    assertTrue(model.wellbeing is LabValue.Ready)
  }
}
