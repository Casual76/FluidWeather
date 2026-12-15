package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.learning.NowcastExplanation
import dev.pampa.fluidweather.nowcast.learning.RainObservation
import dev.pampa.fluidweather.nowcast.verdict.*
import dev.pampa.fluidweather.wear.contract.*
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class WatchWeatherComposerTest {
  private val hour = 3_600_000L
  private val start = Instant.parse("2026-12-15T22:00:00Z").toEpochMilli()
  private val now = start + 40 * 60_000
  private val zone = ZoneId.of("Europe/Rome")
  private val hours = (-8..170).map { offset ->
    FusedHour(start + offset * hour, mapOf(
      FusionVariables.TEMPERATURE to FusedValue(10.0 + offset, emptyList()),
      FusionVariables.WIND_SPEED to FusedValue(9.0, emptyList()),
      FusionVariables.HUMIDITY to FusedValue(51.0, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(25.0, emptyList()),
    ), WeatherKind.CLOUDY)
  }
  private val gps = WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.6169, 13.5167, now - 60_000,
    emptyList(), FusedForecast(hours, emptyMap()), null)
  private val units = UnitPreferences.forCountry("US")

  private fun compose(snapshot: WeatherSnapshot? = gps, nowcast: NowcastSnapshot? = null,
    alerts: List<OfficialAlert> = emptyList()) =
    WatchWeatherComposer.compose(snapshot, nowcast, alerts, units, "Ancona", now, zone, "it-IT")

  @Test fun soloGpsRecenteMaiLaCittaSalvata() {
    val old = gps.copy(fetchedAtMillis = now - 3 * hour)
    val saved = gps.copy(placeKey = WeatherSnapshot.keyFor(1))
    for (snapshot in listOf(null, old, saved, gps.copy(latitude = Double.NaN), gps.copy(fetchedAtMillis = now + 1))) {
      assertFalse(compose(snapshot).locationAvailable)
      assertNull(compose(snapshot).location)
    }
    assertNull(compose(saved).fetchedAtMillis)
    assertEquals(old.fetchedAtMillis, compose(old).fetchedAtMillis)
    assertTrue(compose(old.copy(fetchedAtMillis = old.fetchedAtMillis + 1)).locationAvailable)
  }

  @Test fun nomeUnitaLinguaScadenzaENessunaCoordinata() {
    val result = compose()
    assertEquals("Ancona", result.location!!.name)
    assertEquals(units, result.units)
    assertEquals("it-IT", result.languageTag)
    assertEquals(now, result.generatedAtMillis)
    assertEquals(gps.fetchedAtMillis + 3 * hour, result.staleAfterMillis)
    val json = WatchWeatherCodec.encode(result).decodeToString()
    listOf("latitude", "longitude", "43.6169", "13.5167").forEach { assertFalse(json.contains(it)) }
    assertEquals(WatchWeatherCodec.Ok(result), WatchWeatherCodec.decode(json.encodeToByteArray()))
  }

  @Test fun oreDallInizioDellOraCorrenteEGiorniLocaliDaOggi() {
    val location = compose().location!!
    assertEquals((0..14).map { start + it * hour }, location.hours.map { it.timestampMillis })
    assertEquals(12, location.hours.count { it.timestampMillis >= start + 3 * hour })
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = DailyAggregate.of(hours, zone, gps.latitude, gps.longitude, today, 7)
    assertEquals(7, location.days.size)
    assertEquals(days.map { it.date }, location.days.map { it.date })
    assertEquals(days.map { it.maxC }, location.days.map { it.maxC })
    assertEquals(25.0, location.hours.first().rainPercent)
  }

  @Test fun dettagliDallaStessaOraDellaHomeEdEstremiDelGiornoLocale() {
    val data = compose().location!!.current
    val closest = gps.fused.nearestHour(now)!!.first
    val temperature = closest.values.getValue(FusionVariables.TEMPERATURE).value
    assertEquals(temperature, data.temperatureC)
    assertEquals(ApparentTemperature.celsius(temperature, 51.0, 9.0), data.apparentC)
    assertEquals(gps.fused.todayRange(now, zone), data.minC to data.maxC)
    assertTrue(data.night)
    assertEquals(closest.kind, data.kind)
  }

  @Test fun senzaVentoNonSiInventaLaPercepita() {
    val point = hours.first().copy(timestampMillis = start, values = mapOf(
      FusionVariables.TEMPERATURE to FusedValue(8.0, emptyList()),
      FusionVariables.HUMIDITY to FusedValue(92.0, emptyList()),
      FusionVariables.WIND_SPEED to FusedValue(Double.NaN, emptyList()),
    ))
    val data = compose(gps.copy(fused = FusedForecast(listOf(point), emptyMap()))).location!!.current
    assertEquals(8.0, data.temperatureC)
    assertNull(data.windKmh)
    assertNull(data.apparentC)
  }

  @Test fun verdettoDellaTesseraConLeFinestreVereELaStessaPercentuale() {
    fun window(label: String, p: Double) = WindowVerdict(label, p, p, p, emptyList())
    val verdict = NowcastVerdict(listOf(window("1-3h", 0.769), window("0-1h", 0.283),
      window("3-6h", 0.15)), AlertLevel.ALLERTA)
    val observation = RainObservation(false, radarArrivalAtMillis = now + hour)
    val raw = NowcastVerdict(listOf(window("0-1h", 0.99)), AlertLevel.ALLERTA)
    val explanation = NowcastExplanation(verdict, raw, emptyMap(), emptySet(), observation, setOf("1-3h"))
    val snapshot = NowcastSnapshot(now, emptyList(), null, null, null, explanation,
      BarometerReadiness(false, 0, 0, true, 14.0, 13.0))
    val result = compose(nowcast = snapshot)
    val rain = result.location!!.nowcast!!
    assertEquals(28, rain.percent01)
    assertEquals(76, rain.percent13)
    assertEquals(15, rain.percent36)
    assertEquals(verdict.forWindow("1-3h")!!.displayPercent, rain.percent13)
    assertEquals(76.0, result.complications()[1].number)
    assertEquals(observation.radarArrivalAtMillis, rain.arrivalAtMillis)
    assertTrue(rain.observed)
    assertNull(compose(nowcast = snapshot.copy(nowMillis = now - 3 * hour)).location!!.nowcast)
    assertNull(compose(nowcast = snapshot.copy(explanation = null)).location!!.nowcast)
  }

  @Test fun primaLeCinquePiuGraviConTestoOriginale() {
    val alerts = listOf("minor", "unknown", "giallo", "severe", "extreme", "orange", "red").mapIndexed { i, severity ->
      OfficialAlert("$i", OfficialAlertSource.METEOALARM, "Evento $i", severity, null, " Testo\n", "Istruzioni",
        "Area", "Ente", now - hour, if (i == 6) now else now + hour, null)
    }
    val result = compose(alerts = alerts).location!!.alerts
    assertEquals(listOf(4, 3, 5, 2, 0).map { "Evento $it" }, result.map { it.event })
    assertEquals(WatchSeverity.EXTREME, result.first().severity)
    assertEquals(" Testo\n", result.first().description)
    assertEquals("Meteoalarm · Ente", result.first().source)
  }
}
