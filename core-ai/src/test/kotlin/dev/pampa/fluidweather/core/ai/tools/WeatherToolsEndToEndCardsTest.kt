package dev.pampa.fluidweather.core.ai.tools

import org.robolectric.RuntimeEnvironment
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.grounding.SharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end tool execution tests under Robolectric (real Android Resources + UnitFormatter)
 * verifying all weather ToolCard producers, staleness marking, and invalidated-context outcomes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherToolsEndToEndCardsTest {

  private val zone = ZoneId.of("Europe/Rome")
  private val noon = Instant.parse("2026-12-08T11:00:00Z").toEpochMilli() // 12:00 CET
  private val rome = ResolvedPlace("Roma", "Lazio", 41.9028, 12.4964, "place-1", 1L, true, true, false, zoneId = "Europe/Rome")

  private fun fusedHour(offsetHours: Int, tempC: Double, kind: WeatherKind, rainProb: Double, precipMm: Double): FusedHour =
    FusedHour(
      timestampMillis = noon + offsetHours * 3_600_000L,
      values = mapOf(
        FusionVariables.TEMPERATURE to FusedValue(tempC, emptyList()),
        FusionVariables.HUMIDITY to FusedValue(68.0, emptyList()),
        FusionVariables.WIND_SPEED to FusedValue(14.0, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(rainProb, emptyList()),
        FusionVariables.PRECIPITATION to FusedValue(precipMm, emptyList()),
      ),
      kind = kind,
    )

  /** Da mezzanotte di oggi: un giorno scoperto non ha massima e minima, e nella scheda della settimana non entra. */
  private fun sampleHours(days: Int = 5): List<FusedHour> =
    (0 until days * 24).map { h ->
      val dayIdx = h / 24
      val hourOfDay = h % 24
      val kind = if (dayIdx % 2 == 0) WeatherKind.PARTLY_CLOUDY else WeatherKind.RAIN
      val temp = 10.0 + (hourOfDay % 12) * 0.6 + dayIdx * 0.4
      fusedHour(h - 12, temp, kind, if (kind == WeatherKind.RAIN) 75.0 else 15.0, if (kind == WeatherKind.RAIN) 1.5 else 0.0)
    }

  private fun ctx(nowMillis: Long = noon): ToolContext {
    val app = RuntimeEnvironment.getApplication()
    val res = app.resources
    val units = UnitFormatter(res, UnitPreferences.METRIC, Locale.ITALIAN)
    return ToolContext(
      sourcesProvider = { error("Unexpected sources access") },
      unitsProvider = { units },
      resourcesProvider = { res },
      locale = Locale.ITALIAN,
      zone = zone,
      nowMillis = nowMillis,
      selected = rome,
      actionsEnabled = true,
      actions = ActionSink.Disabled,
      clock = { nowMillis },
    )
  }

  private fun resolver(
    hours: List<FusedHour> = sampleHours(),
    fetchedAtMillis: Long = noon - 10 * 60_000L,
  ): WeatherPlaceResolver {
    val snap = WeatherSnapshot(
      placeKey = rome.snapshotKey,
      latitude = rome.latitude,
      longitude = rome.longitude,
      fetchedAtMillis = fetchedAtMillis,
      fetches = emptyList(),
      fused = FusedForecast(hours, mapOf("open-meteo" to 1.0)),
      context = null,
      zoneId = "Europe/Rome",
    )
    return object : WeatherPlaceResolver {
      override suspend fun resolve(query: String?, selected: ResolvedPlace?) = rome
      override suspend fun search(query: String, limit: Int) = emptyList<Place>()
      override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snap
    }
  }

  @Test
  fun `NowTool emits valid weather_now card when fresh, omits when stale, and returns UNCERTAIN on invalidation`() = runTest {
    val freshTool = NowTool(resolver()) { _, _ -> SharedWeatherFactsOutcome("Pioggia assente.", invalidated = false) }
    val freshOut = freshTool.run(JsonObject(emptyMap()), ctx(), ToolExecution("now-1"))
    assertEquals(ToolOutcome.COMPLETED, freshOut.result?.outcome)
    assertEquals(false, freshOut.result?.freshness?.stale)
    val card = freshOut.result?.card
    assertNotNull(card)
    assertEquals("weather", card!!.domain)
    assertEquals("now", card.view)
    assertTrue(card.validate())

    val staleTool = NowTool(resolver(fetchedAtMillis = noon - DataAge.STALE_AFTER_MILLIS - 60_000L)) { _, _ ->
      SharedWeatherFactsOutcome("Dati vecchi.", invalidated = false)
    }
    val staleOut = staleTool.run(JsonObject(emptyMap()), ctx(), ToolExecution("now-2"))
    assertEquals(ToolOutcome.COMPLETED, staleOut.result?.outcome)
    assertEquals(true, staleOut.result?.freshness?.stale)
    assertNull("Stale snapshot must omit ToolCard", staleOut.result?.card)

    val invalidatedTool = NowTool(resolver()) { _, _ ->
      SharedWeatherFactsOutcome("Il contesto o i dati sono cambiati.", invalidated = true)
    }
    val invOut = invalidatedTool.run(JsonObject(emptyMap()), ctx(), ToolExecution("now-3"))
    assertEquals(ToolOutcome.UNCERTAIN, invOut.result?.outcome)
    assertNull("Invalidated context must not emit ToolCard", invOut.result?.card)
  }

  @Test
  fun `HourlyForecastTool and UpcomingPrecipitationTool emit valid weather_hours cards and handle failures`() = runTest {
    val hourlyOut = HourlyForecastTool(resolver()).run(
      buildJsonObject { put("a_ore", 12) },
      ctx(),
      ToolExecution("hr-1"),
    )
    assertEquals(ToolOutcome.COMPLETED, hourlyOut.result?.outcome)
    assertEquals(false, hourlyOut.result?.freshness?.stale)
    val hrCard = hourlyOut.result?.card
    assertNotNull(hrCard)
    assertEquals("weather", hrCard!!.domain)
    assertEquals("hours", hrCard.view)
    assertTrue(hrCard.validate())

    val precipTool = UpcomingPrecipitationTool(resolver()) { _, _ ->
      SharedWeatherFactsOutcome("Asciutto nelle prossime 6 ore.", invalidated = false)
    }
    val precipOut = precipTool.run(buildJsonObject { put("ore", 12) }, ctx(), ToolExecution("pr-1"))
    assertEquals(ToolOutcome.COMPLETED, precipOut.result?.outcome)
    assertEquals("hours", precipOut.result?.card?.view)
    assertTrue(precipOut.result!!.card!!.validate())

    // Invalidated shared facts -> UNCERTAIN, no card
    val invPrecip = UpcomingPrecipitationTool(resolver()) { _, _ ->
      SharedWeatherFactsOutcome("Contesto cambiato.", invalidated = true)
    }
    val invOut = invPrecip.run(buildJsonObject { put("ore", 12) }, ctx(), ToolExecution("pr-2"))
    assertEquals(ToolOutcome.UNCERTAIN, invOut.result?.outcome)
    assertNull(invOut.result?.card)

    // Empty hourly forecast does not turn precipitation result into ERROR; marks PARTIAL with no card
    val partialPrecip = UpcomingPrecipitationTool(resolver(hours = emptyList())) { _, _ ->
      SharedWeatherFactsOutcome("Valutazione locale.", invalidated = false)
    }
    val partialOut = partialPrecip.run(buildJsonObject { put("ore", 12) }, ctx(), ToolExecution("pr-3"))
    assertEquals(ToolOutcome.PARTIAL, partialOut.result?.outcome)
    assertNull(partialOut.result?.card)
  }

  @Test
  fun `DailyForecastTool emits weather_week for multi-day and weather_day for single day, DayDetailTool emits weather_day`() = runTest {
    val dailyTool = DailyForecastTool(resolver())

    val weekOut = dailyTool.run(buildJsonObject { put("giorni", 5) }, ctx(), ToolExecution("week-1"))
    assertEquals(ToolOutcome.COMPLETED, weekOut.result?.outcome)
    val weekCard = weekOut.result?.card
    assertNotNull(weekCard)
    assertEquals("weather", weekCard!!.domain)
    assertEquals("week", weekCard.view)
    assertTrue(weekCard.validate())
    assertEquals(5, (weekCard.fields["days"] as JsonArray).size)

    val oneDayOut = dailyTool.run(buildJsonObject { put("giorni", 1) }, ctx(), ToolExecution("day-1"))
    assertEquals(ToolOutcome.COMPLETED, oneDayOut.result?.outcome)
    val oneDayCard = oneDayOut.result?.card
    assertNotNull(oneDayCard)
    assertEquals("weather", oneDayCard!!.domain)
    assertEquals("day", oneDayCard.view)
    assertTrue(oneDayCard.validate())

    val detailOut = DayDetailTool(resolver()).run(
      buildJsonObject { put("data", "domani") },
      ctx(),
      ToolExecution("detail-1"),
    )
    assertEquals(ToolOutcome.COMPLETED, detailOut.result?.outcome)
    val detailCard = detailOut.result?.card
    assertNotNull(detailCard)
    assertEquals("weather", detailCard!!.domain)
    assertEquals("day", detailCard.view)
    assertTrue(detailCard.validate())
  }

  @Test
  fun `OfficialAlertsTool emits valid weather_alert card without fabricated observedAtMillis`() = runTest {
    val alerts = listOf(
      OfficialAlert(
        id = "cap-1",
        source = OfficialAlertSource.METEOALARM,
        event = "Pioggia forte",
        severity = "Orange",
        headline = "Allerta arancione pioggia",
        description = "Precipitazioni intense",
        instruction = "Evitare sottopassi",
        areaDescription = "Lazio",
        sender = "Protezione Civile",
        onsetMillis = noon - 3_600_000L,
        expiresMillis = noon + 6 * 3_600_000L,
        link = null,
      ),
    )
    val tool = OfficialAlertsTool(resolver()) { _, _, _ -> "IT" to CapResolution(alerts, coverage = AlertCoverage.COVERED) }
    val out = tool.run(JsonObject(emptyMap()), ctx(), ToolExecution("alert-1"))
    assertEquals(ToolOutcome.COMPLETED, out.result?.outcome)
    assertNull("Cached alerts must not fabricate observedAtMillis", out.result?.freshness)
    val card = out.result?.card
    assertNotNull(card)
    assertEquals("weather", card!!.domain)
    assertEquals("alert", card.view)
    assertTrue(card.validate())
    assertEquals("severe", (card.fields["severity"] as JsonPrimitive).content)
    assertFalse(out.text.startsWith("errore"))
  }
}
