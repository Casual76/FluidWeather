package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.grounding.SharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Aria legge la pioggia dell'ora in corso, non della piu' vicina, e di oggi racconta il giorno intero ma elenca cio' che resta. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-rIT")
class RainHourToolsTest {
  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val midnight = LocalDate.of(2026, 7, 10).atStartOfDay(rome).toInstant().toEpochMilli()
  private val place = ResolvedPlace("Firenze", null, 43.77, 11.25, "place-1", 1L, true, true, false, zoneId = rome.id)

  /** Piove solo fra le 14 e le 15. */
  private val snapshot = WeatherSnapshot("place-1", 43.77, 11.25, midnight + 14 * hour, emptyList(), FusedForecast((0..47).map { h ->
    FusedHour(midnight + h * hour, mapOf(
      FusionVariables.TEMPERATURE to FusedValue(if (h == 15) 33.0 else 20.0, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(if (h == 14) 90.0 else 5.0, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(if (h == 14) 4.0 else 0.0, emptyList()),
    ), if (h == 14) WeatherKind.RAIN else WeatherKind.CLEAR)
  }, emptyMap()), null, zoneId = rome.id)

  private val resolver = object : WeatherPlaceResolver {
    override suspend fun resolve(query: String?, selected: ResolvedPlace?) = place
    override suspend fun search(query: String, limit: Int) = emptyList<Place>()
    override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snapshot
  }

  private fun ctx(now: Long): ToolContext {
    val res = RuntimeEnvironment.getApplication().resources
    val units = UnitFormatter(res, UnitPreferences.METRIC, Locale.ITALIAN)
    return ToolContext({ error("niente rete") }, { units }, { res }, Locale.ITALIAN, rome, now, place, false, ActionSink.Disabled)
  }

  @Test
  fun `alle 14 e 40 piove ancora, alle 15 no`() = runTest {
    val tool = NowTool(resolver) { _, _ -> SharedWeatherFactsOutcome("", invalidated = false) }
    assertTrue(tool.run(JsonObject(emptyMap()), ctx(midnight + 14 * hour + 40 * 60_000L)).text.contains("probabilita' di pioggia in quest'ora: 90%"))
    assertTrue(tool.run(JsonObject(emptyMap()), ctx(midnight + 15 * hour)).text.contains("probabilita' di pioggia in quest'ora: 5%"))
  }

  @Test
  fun `un impegno dalle 15 alle 16 non prende la pioggia di prima, uno alle 14 e 30 si'`() = runTest {
    suspend fun agenda(start: String) = AgendaWeatherTool(resolver).run(buildJsonObject {
      put("eventi", buildJsonArray { add(buildJsonObject { put("inizio_iso", start) }) })
    }, ctx(midnight + 9 * hour)).text
    assertTrue(agenda("2026-07-10T15:00").contains("pioggia max 5%"))
    assertTrue(agenda("2026-07-10T14:30").contains("90%"))
  }

  @Test
  fun `di oggi alle 21 gli estremi sono del giorno, le fasce quelle che restano`() = runTest {
    val text = DayDetailTool(resolver).run(buildJsonObject { put("data", "oggi") }, ctx(midnight + 21 * hour + 5 * 60_000L)).text
    assertTrue(text, text.contains("max 33 °C"))
    assertTrue(text, text.contains("sera (18-24)"))
    assertFalse(text, text.contains("mattina"))
    assertFalse("la pioggia e' passata: $text", text.contains("rischio pioggia"))
  }
}
