package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.AirQualityNow
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.LocalPrecipitationAssessment
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherEvidence
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.feature.home.pages.buildRegularChartSeries
import dev.pampa.fluidweather.feature.home.pages.chartSpanHoursAndMinutes
import dev.pampa.fluidweather.feature.home.pages.formatSignedNumber
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDecisionChipsTest {

  private val zone = ZoneId.of("Europe/Rome")
  // 2026-06-15 12:00 Europe/Rome
  private val noon = 1_781_517_600_000L
  private val hour = 3_600_000L

  @Test fun dopoTreOreLaHomeNonAvvisaPiuPerLAria() {
    val air = AirQualityNow(85, AqiBand.VERY_POOR, null, null, null, noon)
    val state = HomeUiState(airQuality = air)
    fun warns(now: Long) = HomeDecisionChips.evaluate(state, now, zone).any { it is DecisionChipSpec.PoorAir }
    assertTrue(warns(noon + 3 * hour))
    assertFalse(warns(noon + 3 * hour + 1))
  }

  private fun fusedHour(
    offsetHours: Int,
    tempC: Double? = 22.0,
    humidity: Double? = 50.0,
    windKmh: Double? = 8.0,
    gustKmh: Double? = null,
    pop: Double? = 5.0,
    mm: Double? = 0.0,
    uv: Double? = 2.0,
    kind: WeatherKind? = WeatherKind.CLEAR,
  ) = FusedHour(
    timestampMillis = noon + offsetHours * hour,
    values = buildMap {
      tempC?.let { put(FusionVariables.TEMPERATURE, FusedValue(it, emptyList())) }
      humidity?.let { put(FusionVariables.HUMIDITY, FusedValue(it, emptyList())) }
      windKmh?.let { put(FusionVariables.WIND_SPEED, FusedValue(it, emptyList())) }
      gustKmh?.let { put(FusionVariables.WIND_GUST, FusedValue(it, emptyList())) }
      pop?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
      mm?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
      uv?.let { put(FusionVariables.UV_INDEX, FusedValue(it, emptyList())) }
    },
    kind = kind,
  )

  @Test
  fun `giornata calma e mite produce zero chip`() {
    val state = HomeUiState(
      dataAtMillis = noon,
      fusedHours = (0..6).map { fusedHour(it) },
    )
    assertTrue(HomeDecisionChips.evaluate(state, noon, zone).isEmpty())
  }

  @Test
  fun `pioggia in arrivo fra 3 ore produce ombrello e finestra asciutta`() {
    val state = HomeUiState(
      dataAtMillis = noon,
      fusedHours = listOf(
        fusedHour(0, pop = 10.0, mm = 0.0),
        fusedHour(1, pop = 15.0, mm = 0.0),
        fusedHour(2, pop = 20.0, mm = 0.0),
        fusedHour(3, pop = 85.0, mm = 2.4, kind = WeatherKind.RAIN),
        fusedHour(4, pop = 80.0, mm = 1.8, kind = WeatherKind.RAIN),
      ),
    )
    val chips = HomeDecisionChips.evaluate(state, noon, zone)
    assertEquals(2, chips.size)
    assertEquals(DecisionChipSpec.UmbrellaFrom(noon + 3 * hour), chips[0])
    assertEquals(DecisionChipSpec.DryWindow(noon, noon + 3 * hour), chips[1])
  }

  @Test
  fun `freddo, UV alto e aria scarsa vengono limitati al massimo di 3 chip`() {
    val state = HomeUiState(
      dataAtMillis = noon,
      fusedHours = listOf(
        fusedHour(0, tempC = 7.0, windKmh = 25.0, pop = 5.0, mm = 0.0, uv = 7.0),
        fusedHour(1, tempC = 8.0, windKmh = 25.0, pop = 80.0, mm = 1.2, uv = 8.0),
        fusedHour(2, tempC = 9.0, windKmh = 25.0, pop = 80.0, mm = 1.0, uv = 6.5),
      ),
      airQuality = AirQualityNow(
        observedAtMillis = noon,
        europeanAqi = 75,
        band = AqiBand.POOR,
        dominantPollutant = "PM2.5",
        dominantValue = 35.0,
        pollen = null,
      ),
    )
    val chips = HomeDecisionChips.evaluate(state, noon, zone)
    assertEquals(HomeDecisionChips.MAX_CHIPS, chips.size)
    assertTrue(chips[0] is DecisionChipSpec.UmbrellaFrom)
    assertTrue(chips[1] is DecisionChipSpec.DryWindow)
    assertTrue(chips[2] is DecisionChipSpec.JacketFeels)
  }

  @Test
  fun `dati precipitazione mancanti o istantanea vecchia non inventano chip di pioggia o finestra asciutta`() {
    // Dati precipitazione assenti -> stato UNKNOWN, nessuna finestra asciutta ne' ombrello.
    val missingPrecip = HomeUiState(
      dataAtMillis = noon,
      fusedHours = listOf(
        fusedHour(0, pop = null, mm = null),
        fusedHour(1, pop = 90.0, mm = 3.0),
      ),
    )
    assertTrue(HomeDecisionChips.evaluate(missingPrecip, noon, zone).isEmpty())

    // Istantanea stantia (> 3 h) -> DataAge.hoursForDecisions la scarta per le decisioni.
    val stale = HomeUiState(
      dataAtMillis = noon - 6 * hour,
      fusedHours = listOf(
        fusedHour(0, pop = 5.0, mm = 0.0),
        fusedHour(1, pop = 90.0, mm = 3.0),
      ),
    )
    assertTrue(HomeDecisionChips.evaluate(stale, noon, zone).isEmpty())
  }

  /** Raffica massima e UV medio valgono da un'ora all'altra: alle 14:40 contano quelli delle 14, non delle 15. */
  @Test
  fun `raffiche e sole forte sono quelli dell'ora in corso`() {
    val late = noon + 40 * 60_000L
    fun chips(now: FusedHour, next: FusedHour) =
      HomeDecisionChips.evaluate(HomeUiState(dataAtMillis = noon, fusedHours = listOf(now, next, fusedHour(2))), late, zone)
    assertEquals(
      listOf(DecisionChipSpec.WindGusts(75.0), DecisionChipSpec.HighUv(noon, noon + hour)),
      chips(fusedHour(0, gustKmh = 75.0, uv = 7.0), fusedHour(1, gustKmh = 10.0)),
    )
    assertEquals(
      listOf(DecisionChipSpec.HighUv(noon + hour, noon + 2 * hour)),
      chips(fusedHour(0, gustKmh = 10.0), fusedHour(1, gustKmh = 75.0, uv = 7.0)),
    )
  }

  @Test
  fun `buildRegularChartSeries spezza sui buchi reali e non inventa buchi su serie regolari`() {
    val samples = listOf(
      noon to 1015.0,
      noon + 15 * 60_000L to 1014.5,
      noon + 30 * 60_000L to 1014.0,
      // Buco di 2 ore (> 30 min)
      noon + 150 * 60_000L to 1011.0,
      noon + 165 * 60_000L to 1010.5,
    )
    val series = buildRegularChartSeries(
      samples = samples,
      maxGapMillis = 30 * 60_000L,
      maxSlots = 12,
      zone = zone,
      labelOf = { ts, _ -> "${(ts - noon) / 60_000L}m" },
    )
    assertNotNull(series)
    assertTrue(series!!.hasGaps)
    assertTrue("Il buco di 2 ore deve produrre almeno un null nella serie", series.values.any { it == null })
    assertEquals(1015.0f, series.values.first()!!, 1e-4f)
    assertEquals(1010.5f, series.values.last()!!, 1e-4f)

    // Serie regolari reali (ProviderPressure 48h/1h, Pressure 12h/24h/7d a 30m, AQI 24h/36h a 1h): zero null!
    data class Case(val name: String, val stepMin: Long, val count: Int, val maxGapMin: Long, val maxSlots: Int)
    val cases = listOf(
      Case("hourly-48h", 60L, 49, 90L, 72),
      Case("baro-30m-12h", 30L, 25, 30L, 72),
      Case("baro-30m-24h", 30L, 49, 30L, 72),
      Case("baro-30m-168h", 30L, 337, 30L, 72),
      Case("aqi-hourly-24h", 60L, 25, 180L, 48),
      Case("aqi-hourly-36h", 60L, 37, 180L, 48),
    )
    for (c in cases) {
      val regularSamples = (0 until c.count).map { i ->
        (noon + i * c.stepMin * 60_000L) to (1010.0 + i * 0.1)
      }
      val built = buildRegularChartSeries(
        samples = regularSamples,
        maxGapMillis = c.maxGapMin * 60_000L,
        maxSlots = c.maxSlots,
        zone = zone,
        labelOf = { ts, _ -> "${(ts - noon) / 60_000L}m" },
      )
      assertNotNull(c.name, built)
      assertFalse("${c.name} must not report gaps", built!!.hasGaps)
      assertTrue("${c.name} must contain ZERO null slots", built.values.none { it == null })
    }

    assertEquals(3L to 0L, chartSpanHoursAndMinutes(3 * hour))
    assertEquals(1L to 30L, chartSpanHoursAndMinutes(90 * 60_000L))
    assertEquals(0L to 45L, chartSpanHoursAndMinutes(45 * 60_000L))
    assertTrue(formatSignedNumber(-3.2f, 1, " hPa").startsWith("−"))
    assertTrue(formatSignedNumber(1.4f, 1, " hPa").startsWith("+"))
  }

  @Test
  fun `PrecipitationState UNCERTAIN non emette chip pioggia e UNAVAILABLE emette solo ombrello futuro`() {
    val evidence = listOf(WeatherEvidence(sourceId = "test", type = WeatherEvidenceType.MODEL))
    val hoursWithFutureRain = listOf(
      fusedHour(0, pop = 10.0, mm = 0.0),
      fusedHour(1, pop = 10.0, mm = 0.0),
      fusedHour(2, pop = 85.0, mm = 2.5, kind = WeatherKind.RAIN),
    )

    val uncertainState = HomeUiState(
      dataAtMillis = noon,
      fusedHours = hoursWithFutureRain,
      weatherBrief = WeatherBrief(
        precipitation = LocalPrecipitationAssessment(
          state = PrecipitationState.UNCERTAIN,
          evaluatedAtMillis = noon,
          evidence = evidence,
        ),
      ),
    )
    // Fonti discordanti su adesso: niente «piove adesso» ne' finestra asciutta, ma la pioggia di fra due ore resta detta.
    assertEquals(listOf(DecisionChipSpec.UmbrellaFrom(noon + 2 * hour)), HomeDecisionChips.evaluate(uncertainState.atTime(noon), noon, zone))

    val unavailableState = HomeUiState(
      dataAtMillis = noon,
      fusedHours = hoursWithFutureRain,
      weatherBrief = WeatherBrief(
        precipitation = LocalPrecipitationAssessment(
          state = PrecipitationState.UNAVAILABLE,
          evaluatedAtMillis = noon,
        ),
      ),
    )
    val unavailableChips = HomeDecisionChips.evaluate(unavailableState, noon, zone)
    assertEquals(listOf(DecisionChipSpec.UmbrellaFrom(noon + 2 * hour)), unavailableChips)
  }

  @Test
  fun `UV non contiguo non scavalca un'ora bassa e EAQI 60 moderato non scatta come aria scarsa`() {
    val state = HomeUiState(
      dataAtMillis = noon,
      fusedHours = listOf(
        fusedHour(0, uv = 7.0),
        fusedHour(1, uv = 3.0), // buco UV basso: non va scavalcato!
        fusedHour(2, uv = 7.5),
      ),
      airQuality = AirQualityNow(
        observedAtMillis = noon,
        europeanAqi = 60,
        band = AqiBand.of(60), // MODERATE (maxInclusive = 60)
        dominantPollutant = "PM10",
        dominantValue = 40.0,
        pollen = null,
      ),
    )
    val chips = HomeDecisionChips.evaluate(state, noon, zone)
    assertEquals(listOf(DecisionChipSpec.HighUv(noon, noon + hour)), chips)

    val poorAirState = state.copy(
      fusedHours = listOf(fusedHour(0, uv = 2.0)),
      airQuality = AirQualityNow(
        observedAtMillis = noon,
        europeanAqi = 61,
        band = AqiBand.of(61), // POOR
        dominantPollutant = "PM2.5",
        dominantValue = 30.0,
        pollen = null,
      ),
    )
    assertEquals(listOf(DecisionChipSpec.PoorAir(61, AqiBand.POOR)), HomeDecisionChips.evaluate(poorAirState, noon, zone))
  }

  @Test
  fun `sortOfficialAlerts ordina per gravita' decrescente preservando ordine relativo a parita'`() {
    fun alert(id: String, severity: String?) = OfficialAlert(
      id = id,
      source = OfficialAlertSource.METEOALARM,
      event = id,
      severity = severity,
      headline = null,
      description = null,
      instruction = null,
      areaDescription = null,
      sender = null,
      onsetMillis = null,
      expiresMillis = null,
      link = null,
    )
    val input = listOf(
      alert("minor", "Minor"),
      alert("moderate", "Yellow"),
      alert("severe1", "Severe"),
      alert("extreme", "Extreme"),
      alert("severe2", "Orange"),
    )
    assertEquals(
      listOf("extreme", "severe1", "severe2", "moderate", "minor"),
      sortOfficialAlerts(input).map { it.id },
    )
  }

  @Test
  fun `isReadableOfficialBulletinLink accetta pagine HTTPS ed esclude endpoint JSON api weather gov`() {
    assertTrue(isReadableOfficialBulletinLink("https://meteoalarm.org/en/live/region/IT"))
    assertTrue(isReadableOfficialBulletinLink("https://alerts.weather.gov/cap/wwacapget.php?x=1"))
    assertFalse(isReadableOfficialBulletinLink("https://api.weather.gov/alerts/urn:oid:2.49.0.1.840.0.123"))
    assertFalse(isReadableOfficialBulletinLink("http://meteoalarm.org/en/live/region/IT"))
    assertFalse(isReadableOfficialBulletinLink(""))
  }

  @Test
  fun `isMatchingPampaPlace abbina per id o raggio 500 m escludendo GPS`() {
    val shared = listOf(
      HomeSharedPlace(
        place = dev.pampa.fluidweather.core.model.Place(id = -5000L, name = "Casa", region = null, latitude = 43.7700, longitude = 11.2500),
        kind = "home",
      ),
    )
    assertTrue(
      isMatchingPampaPlace(
        dev.pampa.fluidweather.core.model.Place(id = 42L, name = "Firenze", region = "Toscana", latitude = 43.7710, longitude = 11.2510),
        shared,
      ),
    )
    assertFalse(
      isMatchingPampaPlace(
        dev.pampa.fluidweather.core.model.Place(id = 99L, name = "Milano", region = "Lombardia", latitude = 45.4642, longitude = 9.1900),
        shared,
      ),
    )
    assertFalse(isMatchingPampaPlace(dev.pampa.fluidweather.core.model.Place.gps(), shared))
  }
}
