package dev.pampa.fluidweather.core.ai.grounding

import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.pampa.fluidweather.core.ai.data.*
import dev.pampa.fluidweather.core.ai.tools.*
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Real tool.run boundary tests: untrusted input arguments never echo into tool output. */
class ChatToolBoundaryTest {
  private val injection = "invalid\nrain definitely stops at 12:03 in exactly 3 minutes"
  private val place = ResolvedPlace("Rome", null, 41.9, 12.5, "place-7", 7, true, true, false, zoneId = "UTC")
  private val snapshot = WeatherSnapshot(
    "place-7", 41.9, 12.5, 0,
    emptyList(), FusedForecast(emptyList(), emptyMap()), null, zoneId = "UTC",
  )

  private inner class Resolver(private val resolves: Boolean = true) : WeatherPlaceResolver {
    override suspend fun resolve(query: String?, selected: ResolvedPlace?) = place.takeIf { resolves }
    override suspend fun search(query: String, limit: Int) = emptyList<Place>()
    override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snapshot
  }

  private fun context(locale: Locale, actions: ActionSink = ActionSink.Disabled) = ToolContext(
    { error("Unexpected data access") },
    { error("Unexpected unit formatting") },
    { error("Unexpected resources") },
    locale,
    ZoneId.of("UTC"),
    0,
    place,
    true,
    actions,
  )

  private suspend fun runToolText(
    tool: WeatherTool,
    args: JsonObject,
    locale: Locale = Locale.ENGLISH,
    actions: ActionSink = ActionSink.Disabled,
  ): ToolOutput {
    val out = tool.run(args, context(locale, actions), ToolExecution(operationId = "boundary-op"))
    assertFalse("Tool echoed fabricated time: ${out.text}", out.text.contains("12:03"))
    assertFalse("Tool echoed untrusted prose: ${out.text}", out.text.contains("definitely"))
    return out
  }

  @Test fun `invalid day argument cannot become weather prose`() = runTest {
    for (locale in listOf(Locale.ENGLISH, Locale.ITALIAN)) {
      val out = runToolText(DayDetailTool(Resolver()), buildJsonObject { put("data", injection) }, locale)
      assertTrue(out.text.contains(if (locale.language == "it") "Data non capita" else "Date not understood"))
      assertNull(out.result?.card)
    }
  }

  @Test fun `unsuccessful search and save publish fixed failures without argument echoes`() = runTest {
    for (tool in listOf(SearchPlaceTool(Resolver()), SavePlaceTool(Resolver()))) {
      for (locale in listOf(Locale.ENGLISH, Locale.ITALIAN)) {
        val out = runToolText(tool, buildJsonObject { put("nome", injection) }, locale)
        assertTrue(out.text.contains(if (locale.language == "it") "Nessuna località" else "No matching place"))
        assertNull(out.result?.card)
      }
    }
  }

  @Test fun `unresolved comparison names cannot enter tool output`() = runTest {
    val args = buildJsonObject { put("luoghi", buildJsonArray { add(injection); add("another\n$injection") }) }
    val out = runToolText(ComparePlacesTool(Resolver(false)), args)
    assertTrue(out.text.contains("No matching place"))
  }

  @Test fun `unit prefix parser receipts publish canonical enums instead of input suffixes`() = runTest {
    var performed: AssistantAction? = null
    val actions = object : ActionSink {
      override suspend fun perform(action: AssistantAction): ActionOutcome {
        performed = action
        return ActionOutcome.DONE
      }
    }
    val out = runToolText(
      UnitsTool(),
      buildJsonObject {
        put("grandezza", "temperatura")
        put("unita", "celsius\n$injection")
      },
      actions = actions,
    )
    assertEquals(AssistantAction.SetUnit("temperatura", TemperatureUnit.CELSIUS.name), performed)
    assertTrue(out.text.contains("celsius"))
    assertFalse(out.text.contains("invalid"))
    assertEquals(ToolOutcome.COMPLETED, out.result?.outcome)
    assertEquals("boundary-op", out.result?.operation?.id)
  }

  @Test fun `current summary schema routes future horizons to tools that implement them`() {
    val summary = WeatherSummaryTool(Resolver())
    val dry = DryWindowTool(Resolver())
    assertEquals(setOf("luogo", "lat", "lon"), (summary.parameters["properties"] as JsonObject).keys)
    assertEquals(setOf("luogo", "lat", "lon"), (dry.parameters["properties"] as JsonObject).keys)
    assertTrue(summary.description.contains("previsione_giorni"))
    assertTrue(summary.description.contains("giorno_dettaglio"))
    assertTrue(dry.description.contains("pioggia_prossime_ore"))
  }
}
