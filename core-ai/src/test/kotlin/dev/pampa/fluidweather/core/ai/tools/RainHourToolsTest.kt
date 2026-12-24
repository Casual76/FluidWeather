package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.grounding.SharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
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

  private fun resolver(snapshot: WeatherSnapshot) = object : WeatherPlaceResolver {
    override suspend fun resolve(query: String?, selected: ResolvedPlace?) = place
    override suspend fun search(query: String, limit: Int) = emptyList<Place>()
    override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snapshot
  }
  private val resolver = resolver(snapshot)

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

  /** Il barometro abbassa il 90% dei modelli: ogni strumento dice la percentuale di tutta l'app, non quella dei modelli. */
  @Test
  fun `nessuno strumento legge i modelli da soli`() = runTest {
    val now = midnight + 14 * hour + 5 * 60_000L
    val calm = NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, 0.05, 0.05, 0.05, emptyList()) }, AlertLevel.QUIETE)
    val sensed = snapshot.copy(rain = RainCorrection(now, GeoPoint(43.77, 11.25)).withBarometer(now, calm, 24.0))
    val shown = "${sensed.hoursAt(now).hourContaining(now)!!.values.getValue(FusionVariables.PRECIP_PROBABILITY).value.roundToInt()}%"
    assertTrue(shown, shown != "90%")
    val resolver = resolver(sensed)
    val event = buildJsonObject { put("eventi", buildJsonArray { add(buildJsonObject { put("inizio_iso", "2026-07-10T14:30") }) }) }
    val names = buildJsonObject { put("luoghi", buildJsonArray { add("Firenze"); add("Prato") }) }
    val none = JsonObject(emptyMap())
    for ((tool, args) in listOf(
      NowTool(resolver) { _, _ -> SharedWeatherFactsOutcome("", invalidated = false) } to none, HourlyForecastTool(resolver) to none,
      DayDetailTool(resolver) to buildJsonObject { put("data", "oggi") },
      AgendaWeatherTool(resolver) to event, ComparePlacesTool(resolver) to names,
    )) {
      val text = tool.run(args, ctx(now)).text
      assertTrue("${tool.name}: $text", text.contains(shown))
      assertFalse("${tool.name}: $text", text.contains("90%"))
    }
  }

  /** Come la tessera e la pagina Dettagli: quattrocento metri di nebbia non sono «0 km», e da dieci in su i decimali non servono. */
  @Test
  fun `la visibilita' nella nebbia ha un decimale`() = runTest {
    suspend fun told(meters: Double): String {
      val foggy = snapshot.copy(fused = FusedForecast(snapshot.fused.hours.map { it.copy(values = it.values + (FusionVariables.VISIBILITY to FusedValue(meters, emptyList()))) }, emptyMap()))
      val now = NowTool(resolver(foggy)) { _, _ -> SharedWeatherFactsOutcome("", invalidated = false) }.run(JsonObject(emptyMap()), ctx(midnight + 14 * hour)).text
      val hours = HourlyForecastTool(resolver(foggy)).run(buildJsonObject { put("variabili", buildJsonArray { add("visibilita") }) }, ctx(midnight + 14 * hour)).text
      return (now + "\n" + hours).replace('\u00a0', ' ')
    }
    val fog = told(400.0)
    assertTrue(fog, "visibilita': 0,4 km" in fog && Regex("0,4 km").findAll(fog).count() > 1)
    assertFalse(fog, Regex("\\b0 km").containsMatchIn(fog))
    assertTrue("24 km" in told(24_100.0))
  }

  /** Il giorno e' quello della tessera e dell'orologio: il barometro non lo abbassa, ma se i sensori vedono di piu' lo si dice. */
  @Test
  fun `la percentuale del giorno e' quella di tutta l'app`() = runTest {
    val now = midnight + 14 * hour + 5 * 60_000L
    fun sensed(p: Double, hours: List<FusedHour>) = snapshot.copy(fused = FusedForecast(hours, emptyMap()), rain = RainCorrection(now, GeoPoint(43.77, 11.25))
      .withBarometer(now, NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, p, p, p, emptyList()) }, AlertLevel.QUIETE), 24.0))
    val dry = snapshot.fused.hours.map { it.copy(values = it.values + (FusionVariables.PRECIP_PROBABILITY to FusedValue(5.0, emptyList())), kind = WeatherKind.CLEAR) }
    for (s in listOf(sensed(0.05, snapshot.fused.hours), sensed(0.9, dry))) {
      val day = DailyAggregate.of(s.hoursAt(now), rome, 43.77, 11.25, LocalDate.of(2026, 7, 10), 1).single().precipitationProbabilityMaxPercent!!
      assertTrue("$day", day > 40.0)
      val text = DailyForecastTool(resolver(s)).run(JsonObject(emptyMap()), ctx(now)).text
      assertTrue("$day: $text", text.lines().any { "(oggi)" in it && "pioggia fino a ${day.roundToInt()}%" in it })
    }
  }
}
