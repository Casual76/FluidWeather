package dev.pampa.fluidweather.pampai

import dev.antigravity.fluidengine.ai.tools.AiToolWrapper
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOperationRef
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.ai.tools.ToolGroup
import dev.pampa.fluidweather.core.ai.tools.WeatherTool
import dev.pampa.fluidweather.core.ai.tools.WeatherToolCards
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherToolHostBridgeTest {

  private fun ctx(): ToolContext = ToolContext(
    sourcesProvider = { error("unused") },
    unitsProvider = { error("unused") },
    resourcesProvider = { error("unused") },
    locale = Locale.ITALIAN,
    zone = ZoneId.of("UTC"),
    nowMillis = 0L,
    selected = null,
    actionsEnabled = true,
    actions = ActionSink.Disabled,
  )

  @Test
  fun `BridgedTool subclasses DelegatingAiTool, delegates describe and forwards ToolExecution and ToolCard`() = runTest {
    val card: ToolCard = WeatherToolCards.placesPlace("Torino", 45.07, 7.68, "Piemonte")!!
    var seenOperationId: String? = null
    val inner = object : WeatherTool() {
      override val name = "salva_luogo"
      override val description = "Salva una località"
      override val group = ToolGroup.APP
      override val parameters = JsonObject(emptyMap())

      override suspend fun describe(args: JsonObject, ctx: ToolContext) = ConfirmationText(
        title = "Salvare Torino?",
        detail = "Piemonte",
      )

      override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
        seenOperationId = execution?.operationId
        return ToolOutput(
          text = "Salvata Torino.",
          result = ToolResultDetails(
            outcome = ToolOutcome.COMPLETED,
            operation = execution?.operationId?.let { ToolOperationRef(it, "fluidweather") },
            card = card,
          ),
        )
      }
    }

    val bridged = BridgedTool(inner)
    assertTrue("BridgedTool must implement AiToolWrapper via DelegatingAiTool", bridged is AiToolWrapper)
    assertSame(inner, (bridged as AiToolWrapper).wrapped)
    assertEquals(BridgeGroup.APP, bridged.group)
    assertTrue(bridged.needsConfirmation)

    val described = bridged.describe(JsonObject(emptyMap()), ctx())
    assertEquals("Salvare Torino?", described?.title)
    assertEquals("Piemonte", described?.detail)

    val out = bridged.run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-bridge-42"))
    assertEquals("op-bridge-42", seenOperationId)
    assertEquals(ToolOutcome.COMPLETED, out.result?.outcome)
    assertEquals("op-bridge-42", out.result?.operation?.id)
    assertSame(card, out.result?.card)
  }

  @Test
  fun `BridgedTool converts legacy errore text without typed result into ToolOutput error`() = runTest {
    val inner = object : WeatherTool() {
      override val name = "legacy_fail"
      override val description = "Test"
      override val group = ToolGroup.HOURLY
      override val parameters = JsonObject(emptyMap())
      override suspend fun answer(args: JsonObject, ctx: ToolContext): String = "errore: posizione assente"
    }

    val out = BridgedTool(inner).run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-err"))
    assertEquals(ToolOutcome.ERROR, out.result?.outcome)
    assertTrue(out.text.contains("posizione assente"))
  }

  @Test
  fun `every ToolGroup maps to a BridgeGroup`() {
    ToolGroup.entries.forEach { group ->
      assertEquals(group.id, BridgeGroup.of(group).id)
    }
  }
}
