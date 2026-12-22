package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.RoutineWindowEvaluator
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.cleaning.BarometricRegime
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * S8 · Con la batteria bassa la previsione si rinnova ogni 75 minuti: l'avviso «prima di uscire» deve partire lo stesso,
 * qualunque sia il passo del telefono e dovunque cada rispetto all'ora di uscita.
 */
class RoutineLowBatteryTest {

  private val zone = ZoneId.of("Europe/Rome")
  private val minute = 60_000L
  private val leave = Instant.parse("2026-11-10T07:00:00Z").toEpochMilli()
  private val routine = RoutineWindow("scuola", "Scuola", DayOfWeek.entries.toSet(), LocalTime.of(8, 0), LocalTime.of(9, 0))
  private val calmLowBattery = AdaptiveRefreshContext(barometricRegime = BarometricRegime.STEADY, powerSave = true)

  /** Piove a dirotto nell'ora di uscita: la previsione scaricata a [fetchedAt] lo dice. */
  private fun snapshot(fetchedAt: Long) = WeatherSnapshot(
    WeatherSnapshot.GPS_KEY, 43.8, 11.2, fetchedAt, emptyList(),
    FusedForecast((-12..12).map { FusedHour(leave + it * 60 * minute, mapOf(FusionVariables.PRECIPITATION to FusedValue(if (it == 0) 3.0 else 0.0, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(if (it == 0) 90.0 else 5.0, emptyList())), null) }, emptyMap()),
    ForecastBundle("open-meteo", fetchedAt, 43.8, 11.2,
      (-12..12).map { HourlyPoint(leave + it * 60 * minute, precipitationMm = if (it == 1) 3.0 else 0.0, precipitationProbabilityPercent = if (it == 1) 90.0 else 5.0) },
      hourlyPrecipitation = PrecipitationAccumulation(60 * minute, AccumulationAnchor.PRECEDING)),
    zoneId = zone.id,
  )

  /** Quanti avvisi escono, con una passata ogni [gap] minuti a partire da [phase] minuti prima dell'uscita. */
  private fun warnings(gap: Int, phase: Int): Int {
    val enough = RefreshBudget.enoughMillis(CycleTrigger.SAMPLING_PASS, 15 * minute, calmLowBattery)
    assertEquals("e' il passo piu' lento che c'e'", 75 * minute, enough)
    var ledger = NotificationLedger()
    var fetchedAt: Long? = null
    var sent = 0
    var now = leave - phase * minute
    while (now < leave) {
      if (fetchedAt == null || now - fetchedAt > enough) fetchedAt = now
      val assessments = RoutineWindowEvaluator().evaluate(listOf(routine), Place.gps().copy(latitude = 43.8, longitude = 11.2),
        GeoPoint(43.8, 11.2), snapshot(fetchedAt), now, zone, 4)
      val decision = AlertPolicy.decide(
        AlertInputs(now, zone, NotificationSettings(routineMoments = true, precipitation = true, quietHoursEnabled = false), ledger, null,
          emptyList(), emptyList(), routineAssessments = assessments),
        ItalianTexts,
      )
      sent += decision.notifications.size
      ledger = decision.ledger
      now += gap * minute
    }
    return sent
  }

  @Test fun `l'avviso parte una volta sola, con ogni passo e in ogni momento`() {
    val missed = buildList {
      // I passi dell'app (5, 15, 20, 30 minuti) e quelli allungati dal telefono che risparmia, fino a due ore.
      for (gap in listOf(5, 15, 20, 30, 45, 60, 63, 70, 75, 90, 119)) {
        for (phase in 300 downTo 300 - gap) if (warnings(gap, phase) != 1) add("ogni $gap minuti, da $phase prima")
      }
    }
    assertEquals(emptyList<String>(), missed)
  }
}
