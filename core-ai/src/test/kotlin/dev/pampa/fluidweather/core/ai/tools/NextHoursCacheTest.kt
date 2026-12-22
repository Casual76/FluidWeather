package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4b · La timeline «prossime 2 ore» di `pioggia_prossime_ore` legge solo dati gia' sul telefono: l'istantanea, che
 * porta con se' cio' che hanno visto radar e barometro, e il brief in cache come porta (la stessa della Home): senza una
 * previsione del brief la timeline non si mostra.
 */
class NextHoursCacheTest {

  private val now = Instant.parse("2026-12-08T11:00:00Z").toEpochMilli()
  private val saved = ResolvedPlace("Firenze", null, 43.77, 11.25, "place-1", 1L, true, true, false)

  private val snapshot = WeatherSnapshot(
    placeKey = saved.snapshotKey, latitude = saved.latitude, longitude = saved.longitude, fetchedAtMillis = now - 60_000L,
    fetches = emptyList(),
    fused = FusedForecast(
      (0..6).map { i ->
        FusedHour(
          now + i * 3_600_000L,
          mapOf(
            FusionVariables.PRECIP_PROBABILITY to FusedValue(10.0, emptyList()),
            FusionVariables.PRECIPITATION to FusedValue(0.0, emptyList()),
          ),
          WeatherKind.CLOUDY,
        )
      },
      mapOf("open-meteo" to 1.0),
    ),
    context = null,
    zoneId = "Europe/Rome",
  )

  private val reading = RadarReading(
    frameTimeMillis = now - 5 * 60_000L, frameAgeMin = 5, boxKm = 30, atPointDbz = 0, nearest = null, searchedKm = 30.0,
    areaRainingPct = 0, maxDbz = 0, trend = RadarTrend.NO_ECHO, trendDbzPer10Min = 0.0, motion = null, eta = null,
    nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.8, notes = emptyList(),
    geographicCoverage = GeographicCoverage.SUPPORTED, complete = true,
  )

  private val model = WeatherEvidence("open-meteo", WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY)
  private val brief = WeatherBrief(
    LocalPrecipitationAssessment(PrecipitationState.DRY, now, evidence = listOf(model), limits = setOf(WeatherEvidenceLimit.MODEL_ONLY)),
    timeline = listOf(PrecipitationPeriod(WeatherInterval(now, now + 3_600_000L), PrecipitationState.DRY, 0.0, 3.0, listOf(model), PrecipitationPeriodRole.FORECAST)),
  )

  @Test fun `radar e barometro arrivano con l'istantanea, e i numeri sono quelli di tutta l'app`() = runTest {
    val point = GeoPoint(saved.latitude, saved.longitude)
    val seen = snapshot.copy(rain = RainCorrection(now, point).withRadar(now, reading))
    val asked = mutableListOf<GeoPoint?>()
    val timeline = nextHoursFromCache(saved, seen, now) { _, at, _ -> asked += at; brief }!!
    assertEquals(listOf<GeoPoint?>(point), asked)
    assertTrue("il radar ha pesato", timeline.steps.first().radar)
    assertEquals(seen.hoursAt(now).first().values.getValue(FusionVariables.PRECIP_PROBABILITY).value, timeline.steps.first().probabilityPercent, 0.0)
    assertFalse("senza lettura parlano i modelli", nextHoursFromCache(saved, snapshot, now) { _, _, _ -> brief }!!.steps.first().radar)
  }

  @Test fun `senza una previsione del brief la timeline non si mostra, come nella Home`() = runTest {
    assertNull(nextHoursFromCache(saved, snapshot, now) { _, _, _ -> brief.copy(timeline = emptyList()) })
    var asked = 0
    assertNull(nextHoursFromCache(saved, null, now) { _, _, _ -> asked++; brief })
    assertEquals("senza istantanea niente da leggere", 0, asked)
  }
}
