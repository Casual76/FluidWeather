package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.core.cycle.resolveStoredGps
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.feature.appwidget.AppWidgetModelBuilder
import dev.pampa.fluidweather.feature.appwidget.AppWidgetTier
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.detailsApparentC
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

  private val fix = LastFix(gps.latitude, gps.longitude, now)

  private fun compose(snapshot: WeatherSnapshot? = gps, nowcast: NowcastSnapshot? = null,
    alerts: WatchAlerts = WatchAlerts.Unavailable, lastFix: LastFix? = fix, brief: WeatherBrief? = null, transit: Long? = null) =
    WatchWeatherComposer.compose(snapshot, nowcast, alerts, units, "Ancona", now, zone, "it-IT",
      resolveStoredGps(now, true, lastFix, transit), brief)

  @Test fun ilFixDecideLaPosizioneIlDownloadDecideLaFreschezza() {
    val old = gps.copy(fetchedAtMillis = now - 4 * hour)
    val offline = compose(old)
    assertTrue(offline.locationAvailable)
    assertEquals(old.fetchedAtMillis + DataAge.STALE_AFTER_MILLIS, offline.staleAfterMillis)
    assertTrue(offline.staleAfterMillis!! < now)
    for (last in listOf(null, fix.copy(fixedAtMillis = now - 3 * hour - 1), fix.copy(latitude = 137.0))) {
      val unavailable = compose(lastFix = last)
      assertFalse(unavailable.locationAvailable)
      assertEquals(gps.fetchedAtMillis, unavailable.fetchedAtMillis)
    }
    val saved = compose(gps.copy(placeKey = WeatherSnapshot.keyFor(1)))
    assertNull(saved.fetchedAtMillis)
    assertFalse(saved.locationAvailable)
    assertFalse(compose(gps.copy(latitude = Double.NaN)).locationAvailable)
  }

  @Test fun inViaggioContaLaDecisioneDelCicloCompresaLaTolleranza() {
    // Dieci minuti valgono anche in auto, di piu' no.
    assertTrue(compose(lastFix = fix.copy(fixedAtMillis = now - 60_000), transit = now).locationAvailable)
    assertFalse(compose(lastFix = fix.copy(fixedAtMillis = now - 11 * 60_000), transit = now).locationAvailable)
    assertTrue(compose(lastFix = fix.copy(fixedAtMillis = now + 1_000), transit = now).locationAvailable)
    assertFalse(compose(lastFix = fix.copy(fixedAtMillis = now + hour)).locationAvailable)
  }

  @Test fun ilGiroLontanoNonFaSparireIlFix() {
    val checked = WatchAlerts.Checked(emptyList(), now, now + hour)
    val place = compose(lastFix = fix.copy(latitude = 37.0), alerts = checked).location!!
    assertFalse(place.weatherAvailable)
    assertTrue(place.hours.isEmpty() && place.days.isEmpty())
    assertNull(place.nowcast)
    assertEquals(WatchAlertsStatus.UNAVAILABLE, place.alertsStatus)
    assertNull(place.alertsCheckedAtMillis)
  }

  @Test fun senzaOreOSenzaGiroIlFixRestaDisponibile() {
    for (input in listOf(null, gps.copy(fused = FusedForecast(emptyList(), emptyMap())))) {
      val result = compose(input)
      assertTrue(result.locationAvailable)
      assertFalse(result.location!!.weatherAvailable)
      assertEquals("unavailable", result.complications().first().code)
      assertEquals(WatchWeatherCodec.Ok(result), WatchWeatherCodec.decode(WatchWeatherCodec.encode(result)))
    }
  }

  @Test fun controlloDelleAllerteDistintoDaUnaListaVuota() {
    val downloaded = now - 60_000
    for ((coverage, status) in listOf(
      AlertCoverage.UNKNOWN to WatchAlertsStatus.UNAVAILABLE,
      AlertCoverage.NOT_COVERED to WatchAlertsStatus.NOT_COVERED,
      AlertCoverage.OFF to WatchAlertsStatus.OFF,
      AlertCoverage.COVERED to WatchAlertsStatus.UNAVAILABLE,
    )) {
      val input = WatchAlerts.from(CapResolution(emptyList(), coverage = coverage), 15 * 60_000L)
      assertEquals(status, compose(alerts = input).location!!.alertsStatus)
    }
    val checked = CapResolution(emptyList(), coverage = AlertCoverage.COVERED, downloadedAtMillis = downloaded)
    for ((minutes, valid) in listOf(5 to 25, 15 to 25, 20 to 30, 30 to 40)) {
      val ok = compose(alerts = WatchAlerts.from(checked, minutes * 60_000L))
      assertEquals("none", ok.complications().last().code)
      assertEquals(downloaded, ok.location!!.alertsCheckedAtMillis)
      assertEquals(downloaded + valid * 60_000L, ok.location!!.alertsValidUntilMillis)
    }
  }

  @Test fun nomeUnitaLinguaScadenzaENessunaCoordinata() {
    val result = compose()
    assertEquals("Ancona", result.location!!.name)
    assertEquals(units, result.units)
    assertEquals("it-IT", result.languageTag)
    assertEquals(now, result.generatedAtMillis)
    assertEquals(gps.fetchedAtMillis + DataAge.STALE_AFTER_MILLIS, result.staleAfterMillis)
    val json = WatchWeatherCodec.encode(result).decodeToString()
    listOf("latitude", "longitude", "43.6169", "13.5167").forEach { assertFalse(json.contains(it)) }
    assertEquals(WatchWeatherCodec.Ok(result), WatchWeatherCodec.decode(json.encodeToByteArray()))
  }

  @Test fun oreOrdinateUnicheDallOraInCorsoEGiorniNelFusoDelPosto() {
    val india = ZoneId.of("Asia/Kolkata")
    val first = hours.first().copy(timestampMillis = now - 30 * 60_000L)
    val input = gps.copy(zoneId = india.id, fused = FusedForecast(hours.reversed() + first + first, emptyMap()))
    val location = compose(input).location!!
    assertEquals(india.id, location.zoneId)
    // Sono le e quaranta: l'ora cominciata alle zero dura ancora venti minuti.
    assertEquals(listOf(start, first.timestampMillis) + (1..13).map { start + it * hour }, location.hours.map { it.timestampMillis })
    assertEquals(7, location.days.size)
    assertEquals(Instant.ofEpochMilli(now).atZone(india).toLocalDate(), location.days.first().date)
    assertEquals(25.0, location.hours.first().rainPercent)
  }

  /** Il «tempo attuale» del fornitore non sente ne' le ore ne' il radar: se il titolo dell'app dice che piove, l'orologio non dice nuvoloso. */
  @Test fun laCondizioneDiAdessoVaDAccordoColTitolo() {
    fun kind(pop: Double, mm: Double, hour: WeatherKind, current: WeatherKind): WeatherKind? {
      val evidence = WeatherEvidence(sourceId = "provider", type = WeatherEvidenceType.MODEL, precipitationState = PrecipitationState.DRY,
        downloadedAtMillis = now - 60_000, sourceTimestampMillis = now - 120_000)
      val brief = WeatherBrief(LocalPrecipitationAssessment(PrecipitationState.DRY, now, Place.gps(), GeoPoint(gps.latitude, gps.longitude), evidence = listOf(evidence)),
        CurrentWeatherSummary(current, 11.0, listOf(evidence)))
      val wet = hours.map { it.copy(values = it.values + (FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList())) + (FusionVariables.PRECIPITATION to FusedValue(mm, emptyList())), kind = hour) }
      return compose(gps.copy(fused = FusedForecast(wet, emptyMap())), brief = brief).location!!.current!!.kind
    }
    assertEquals(WeatherKind.HEAVY_RAIN, kind(95.0, 2.0, WeatherKind.HEAVY_RAIN, WeatherKind.CLOUDY))
    assertEquals(WeatherKind.PARTLY_CLOUDY, kind(5.0, 0.0, WeatherKind.PARTLY_CLOUDY, WeatherKind.RAIN))
    assertEquals(WeatherKind.CLOUDY, kind(5.0, 0.0, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY))
  }

  @Test fun adessoComeIlWidgetPercepitaComeDettagli() {
    val evidence = WeatherEvidence(sourceId = "provider", type = WeatherEvidenceType.MODEL,
      downloadedAtMillis = now - 60_000, sourceTimestampMillis = now - 120_000)
    val brief = WeatherBrief(LocalPrecipitationAssessment(PrecipitationState.UNAVAILABLE, now, Place.gps(),
      GeoPoint(gps.latitude, gps.longitude)), CurrentWeatherSummary(WeatherKind.SNOW, 1.5, listOf(evidence)))
    val widget = AppWidgetModelBuilder.of(gps, "Ancona", null, now, AppWidgetTier.SMALL, zone, brief)
    val data = compose(brief = brief).location!!.current!!
    assertEquals(now - 120_000 + 1_800_000L, compose(brief = brief).complications().first().staleAfterMillis)
    assertEquals(1.5, widget.temperatureC)
    assertEquals(widget.temperatureC, data.temperatureC)
    assertEquals(widget.kind, data.kind)
    assertEquals(widget.minC to widget.maxC, data.minC to data.maxC)
    assertEquals(!SolarEphemeris.sunUp(now, gps.latitude, gps.longitude), data.night)
    val home = HomeUiState(temperatureC = 11.0, fusedHours = hours)
    assertEquals(home.detailsApparentC(now), data.apparentC)
    val foreign = brief.copy(precipitation = brief.precipitation.copy(place = Place.gps().copy(id = 9)))
    val fallback = AppWidgetModelBuilder.of(gps, "Ancona", null, now, AppWidgetTier.SMALL, zone)
    assertEquals(fallback.temperatureC, compose(brief = foreign).location!!.current!!.temperatureC)
    val expired = brief.copy(current = brief.current!!.copy(evidence = listOf(evidence.copy(sourceTimestampMillis = now - 2 * hour))))
    assertEquals(fallback.kind, compose(brief = expired).location!!.current!!.kind)
  }

  @Test fun nessunRipiegoSuOreAmbigueOLontaneComeNelWidget() {
    val near = hours.first().copy(timestampMillis = now + 20_000)
    for (points in listOf(listOf(near, near), listOf(near.copy(timestampMillis = now - hour)))) {
      val input = gps.copy(fused = FusedForecast(points, emptyMap()))
      val widget = AppWidgetModelBuilder.of(input, null, null, now, AppWidgetTier.SMALL, zone)
      val place = compose(input).location!!
      assertNull(widget.temperatureC)
      assertFalse(place.weatherAvailable)
      assertNull(place.current)
    }
  }

  @Test fun oreSenzaTemperaturaScartatePrimaDelTetto() {
    val missing = hours.first().copy(timestampMillis = now, values = emptyMap())
    val place = compose(gps.copy(fused = FusedForecast(hours + missing, emptyMap()))).location!!
    assertEquals(WatchWeather.MAX_HOURS, place.hours.size)
    assertFalse(place.hours.any { it.temperatureC == null || it.timestampMillis == now })
  }

  @Test fun senzaVentoNonSiInventaLaPercepita() {
    val point = hours.first().copy(timestampMillis = start, values = mapOf(
      FusionVariables.TEMPERATURE to FusedValue(8.0, emptyList()),
      FusionVariables.HUMIDITY to FusedValue(92.0, emptyList()),
      FusionVariables.WIND_SPEED to FusedValue(Double.NaN, emptyList()),
    ))
    val data = compose(gps.copy(fused = FusedForecast(listOf(point), emptyMap()))).location!!.current!!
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
    val widget = AppWidgetModelBuilder.of(gps, null, verdict.toRecord(now), now, AppWidgetTier.MEDIUM, zone)
    assertEquals(widget.verdictProbabilityPercent, rain.percent13)
    assertEquals(76.0, result.complications()[1].number)
    assertEquals(observation.radarArrivalAtMillis, rain.arrivalAtMillis)
    assertTrue(rain.observed)
    assertNull(compose(nowcast = snapshot.copy(nowMillis = now - hour)).location!!.nowcast)
    assertNull(compose(nowcast = snapshot.copy(explanation = null)).location!!.nowcast)
  }

  @Test fun primaLeCinquePiuGraviConTestoOriginale() {
    val alerts = listOf("minor", "unknown", "giallo", "severe", "extreme", "orange", "red").mapIndexed { i, severity ->
      OfficialAlert("$i", OfficialAlertSource.METEOALARM, "Evento $i", severity, null, " Testo\n", "Istruzioni",
        "Area", "Ente", now - hour, if (i == 6) now else now + hour, null)
    }
    val result = compose(alerts = WatchAlerts.Checked(alerts, now, now + hour)).location!!.alerts
    assertEquals(listOf(4, 3, 5, 2, 0).map { "Evento $it" }, result.map { it.event })
    assertEquals(WatchSeverity.EXTREME, result.first().severity)
    assertEquals(" Testo\n", result.first().description)
    assertEquals("EUMETNET – MeteoAlarm · Ente", result.first().source)
  }

  @Test fun cinqueAvvisiFuturiNonNascondonoQuelloInVigore() {
    val future = OfficialAlert("f", OfficialAlertSource.METEOALARM, "Vento", "red", null,
      null, null, null, null, now + 60_000, now + hour, null)
    val open = future.copy(id = "a", event = "Nebbia", severity = "yellow", onsetMillis = null)
    val result = compose(alerts = WatchAlerts.Checked(List(5) { future.copy(id = "$it") } + open, now, now + hour))
    assertEquals(5, result.location!!.alerts.size)
    assertEquals(future.onsetMillis, result.location!!.alerts.first().onsetMillis)
    assertEquals("moderate", result.complications().last().code)
    assertEquals(future.onsetMillis, result.complications().last().staleAfterMillis)
    val malformed = compose(alerts = WatchAlerts.Checked(listOf(open.copy(event = " ")), now, now + hour))
    assertEquals("unavailable", malformed.complications().last().code)
  }
}
