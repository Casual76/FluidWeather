package dev.pampa.fluidweather.pampai

import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.ai.tools.ToolGroup
import dev.pampa.fluidweather.core.ai.tools.WeatherTool
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Test

/** Chi non ha nessun account chiede ad Aria di togliere una localita' e conferma tardi, o dopo «Cancella tutti i dati»: l'errore non gliene parla. */
class AriaConfirmationWordsTest {
  private fun ctx(stamp: Any) = ToolContext({ error("") }, { error("") }, { error("") }, Locale.ITALIAN, ZoneId.of("UTC"), 0L, null, true, ActionSink.Disabled, sessionStamp = stamp)
  private val tool = object : WeatherTool() {
    override val name = "localita_rimuovi"
    override val description = "x"
    override val group = ToolGroup.APP
    override val needsConfirmation = true
    override val parameters = JsonObject(emptyMap())
    override suspend fun describe(args: JsonObject, ctx: ToolContext) = ConfirmationText("Rimuovi «Casa»", "")
    override suspend fun confirmationTargetKey(args: JsonObject, ctx: ToolContext) = "place:1"
    override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?) = ToolOutput("fatto")
  }

  @Test fun `conferma dopo cinque minuti, senza account`() = runTest {
    var now = 0L
    val b = BridgedTool(tool, confirmationRegistry = ConfirmationBindingRegistry(clock = { now }))
    val c = ctx(StorageGuardToken(null, 1L, 0L, 0L))
    b.describe(JsonObject(emptyMap()), c)
    now += 6 * 60_000L
    val out = b.run(JsonObject(emptyMap()), c, ToolExecution(operationId = "a"))
    assertFalse(out.text, "account" in out.text)
  }

  @Test fun `nuova richiesta dopo Cancella tutti i dati, senza account`() = runTest {
    val b = BridgedTool(tool, confirmationRegistry = ConfirmationBindingRegistry(clock = { 0L }))
    b.describe(JsonObject(emptyMap()), ctx(StorageGuardToken(null, 1L, 0L, 0L)))
    val e = runCatching { b.describe(JsonObject(emptyMap()), ctx(StorageGuardToken(null, 2L, 0L, 0L))) }.exceptionOrNull()
    assertFalse("$e", "account" in "$e")
  }
}
