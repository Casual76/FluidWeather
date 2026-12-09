package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4b · La timeline «prossime 2 ore» di `pioggia_prossime_ore` legge solo dati gia' sul telefono: il radar dalla
 * cache (l'unico accesso al radar che ha), il barometro solo per la posizione del telefono con un sensore, e il brief in
 * cache come porta (la stessa della Home): senza brief la timeline non si mostra.
 */
class NextHoursCacheTest {

  private val now = Instant.parse("2026-12-08T11:00:00Z").toEpochMilli()
  private val saved = ResolvedPlace("Firenze", null, 43.77, 11.25, "place-1", 1L, true, true, false)
  private val gps = ResolvedPlace("Qui", null, 43.8, 11.2, WeatherSnapshot.GPS_KEY, Place.GPS_ID, true, false, true)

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
  )

  private class FakeCache(
    private val radarSample: RadarSample? = null,
    private val sensor: Boolean = false,
    private val briefValue: WeatherBrief? = null,
  ) : NextHoursCache {
    val radarPoints = mutableListOf<GeoPoint>()
    val nowcastPoints = mutableListOf<Pair<Double, Double>>()
    var briefs = 0

    override suspend fun brief(place: Place, point: GeoPoint, snapshot: WeatherSnapshot): WeatherBrief? {
      briefs++
      return briefValue
    }

    override suspend fun radar(point: GeoPoint): RadarSample? {
      radarPoints += point
      return radarSample
    }

    override fun barometerAvailable(): Boolean = sensor

    override suspend fun nowcast(snapshot: WeatherSnapshot, nowMillis: Long, latitude: Double, longitude: Double): NowcastSnapshot? {
      nowcastPoints += latitude to longitude
      return null
    }
  }

  @Test fun `il radar arriva dalla cache, al punto del posto`() = runTest {
    val cache = FakeCache(radarSample = RadarSample.Ok(reading))
    val inputs = nextHoursInputs(saved, snapshot, now, cache)
    assertSame(reading, inputs.radar)
    assertEquals(listOf(GeoPoint(saved.latitude, saved.longitude)), cache.radarPoints)
    assertNull(nextHoursInputs(saved, snapshot, now, FakeCache(radarSample = RadarSample.Unavailable("nessuna lettura"))).radar)
    assertNull(nextHoursInputs(saved, snapshot, now, FakeCache(radarSample = null)).radar)
  }

  @Test fun `il barometro vale solo per la posizione del telefono con un sensore`() = runTest {
    val savedWithSensor = FakeCache(sensor = true)
    val forSaved = nextHoursInputs(saved, snapshot, now, savedWithSensor)
    assertTrue("un posto salvato non usa il barometro", savedWithSensor.nowcastPoints.isEmpty())
    assertNull(forSaved.verdict)
    assertEquals(0.0, forSaved.barometerHistoryHours, 0.0)

    val gpsWithoutSensor = FakeCache(sensor = false)
    nextHoursInputs(gps, snapshot, now, gpsWithoutSensor)
    assertTrue("senza sensore niente barometro", gpsWithoutSensor.nowcastPoints.isEmpty())

    val gpsWithSensor = FakeCache(sensor = true)
    nextHoursInputs(gps, snapshot, now, gpsWithSensor)
    assertEquals(listOf(gps.latitude to gps.longitude), gpsWithSensor.nowcastPoints)
  }

  @Test fun `senza il brief in cache la timeline non si mostra, come nella Home`() = runTest {
    val cache = FakeCache(radarSample = RadarSample.Ok(reading))
    assertNull(nextHoursFromCache(saved, snapshot, now, cache))
    assertEquals(1, cache.briefs)
    // Senza istantanea niente da leggere, nemmeno il radar.
    val empty = FakeCache()
    assertNull(nextHoursFromCache(saved, null, now, empty))
    assertTrue(empty.radarPoints.isEmpty())
  }
}
