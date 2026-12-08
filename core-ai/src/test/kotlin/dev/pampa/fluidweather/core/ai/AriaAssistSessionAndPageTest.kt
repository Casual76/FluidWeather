package dev.pampa.fluidweather.core.ai

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistReceipt
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.tools.AiStatusPhrases
import dev.antigravity.fluidengine.ai.tools.AiStatusStep
import dev.pampa.fluidweather.core.ai.summary.DeterministicWeatherSummaryGateway
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherSummaryDocument
import dev.pampa.fluidweather.core.model.WeatherSummaryFact
import dev.pampa.fluidweather.core.model.WeatherSummaryStatus
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AriaAssistSessionAndPageTest {

  private class FakeTransport(
    var statusToReturn: AiAssistStatus = AiAssistStatus(ready = true, tools = true, page = true),
    var askHandler: (AiAssistRequest) -> Flow<AiAssistProgress> = { emptyFlow() },
  ) : AriaAssistTransport {
    var checkCount: Int = 0
    val requests = mutableListOf<AiAssistRequest>()

    override suspend fun check(): AiAssistStatus {
      checkCount++
      return statusToReturn
    }

    override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> {
      requests += request
      return askHandler(request)
    }
  }

  @Test
  fun `streaming answer updates turn with request id and records metadata-only diagnostics`() = runTest {
    val transport = FakeTransport(
      askHandler = {
        flowOf(
          AiAssistProgress(
            text = "Piove",
            steps = listOf(AiStatusStep(AiStatusPhrases.KindTool, "Leggo il meteo")),
          ),
          AiAssistProgress(
            text = "Piove fino alle 18.",
            done = true,
            workMillis = 1_250L,
            steps = listOf(AiStatusStep(AiStatusPhrases.KindTool, "Leggo il meteo")),
            receipts = listOf(AiAssistReceipt("Letto il meteo di Roma")),
          ),
        )
      },
    )
    var now = 10_000L
    val session = AriaAssistSession(scope = this, transport = transport, clock = { now })
    val page = AriaPageBuilder.build(AriaPageSnapshot(placeLabel = "Roma", temperatureText = "14°"))

    session.ask(id = "req-1", question = "Piove stasera?", page = page)
    now = 11_400L
    advanceUntilIdle()

    val turn = session.turn.value
    assertNotNull(turn)
    assertEquals("req-1", turn!!.id)
    assertEquals("Piove stasera?", turn.question)
    assertEquals("Piove fino alle 18.", turn.progress.text)
    assertTrue(turn.progress.done)
    assertEquals(page.title, turn.sentPageTitle)
    assertEquals(page.length, turn.sentPageChars)
    assertEquals(AiAssistRequest.ToolsCaller, transport.requests.single().tools)

    val diag = session.diagnostics.value.single()
    assertEquals(1, diag.stepsCount)
    assertEquals(1, diag.receiptsCount)
    assertNull(diag.errorCode)
    assertTrue(diag.includedPage)
    assertFalse(diag.toString().contains("Piove stasera?"))
  }

  @Test
  fun `consent_required emits prompt without accepting turn so FluidAskAria release restores draft`() = runTest {
    val transport = FakeTransport(
      askHandler = {
        flowOf(
          AiAssistProgress(
            done = false,
            error = AiAssistError(
              code = AiAssistError.ConsentRequired,
              needs = setOf(AiAssistError.NeedsApp, AiAssistError.NeedsPage),
            ),
          ),
        )
      },
    )
    val session = AriaAssistSession(scope = this, transport = transport)
    val page = AriaPageBuilder.build(AriaPageSnapshot(placeLabel = "Roma"))

    session.ask(id = "req-consent", question = "Com'è il vento?", page = page)
    advanceUntilIdle()

    assertNull("Turn must stay null on consent_required so state.release() succeeds", session.turn.value)
    val prompt = session.consentPrompt.value
    assertNotNull(prompt)
    assertEquals("req-consent", prompt!!.requestId)
    assertEquals("Com'è il vento?", prompt.question)
    assertEquals(setOf(AiAssistError.NeedsApp, AiAssistError.NeedsPage), prompt.needs)

    session.consumeConsentPrompt("req-consent")
    assertNull(session.consentPrompt.value)

    session.showConsentFallback(prompt)
    val fallbackTurn = session.turn.value
    assertNotNull(fallbackTurn)
    assertNotEquals("Fallback turn must use a fresh ID after release()", "req-consent", fallbackTurn!!.id)
    assertEquals(AiAssistError.ConsentRequired, fallbackTurn.progress.error?.code)
  }

  @Test
  fun `retry and stop and clear enforce request sequencing and refresh status on host errors`() = runTest {
    val gate = CompletableDeferred<Unit>()
    var call = 0
    val transport = FakeTransport(
      askHandler = {
        call++
        if (call == 1) {
          flow {
            gate.await()
            emit(AiAssistProgress(text = "stale", done = true))
          }
        } else {
          flowOf(AiAssistProgress(done = false, error = AiAssistError(AiAssistError.NotReady)))
        }
      },
    )
    val session = AriaAssistSession(scope = this, transport = transport)

    session.ask(id = "req-slow", question = "Domanda lenta", page = null)
    runCurrent()
    session.stop()
    gate.complete(Unit)
    advanceUntilIdle()
    assertNull("Stopped request must never write stale output", session.turn.value)

    // Retry still remembers lastAskedQuestion after stop() until clear()
    session.retry(newId = "req-retry", page = null)
    advanceUntilIdle()
    assertEquals("req-retry", session.turn.value?.id)
    assertEquals(AiAssistError.NotReady, session.turn.value?.progress?.error?.code)
    assertEquals("NotReady error should refresh PampAI status", 1, transport.checkCount)

    session.clear()
    assertNull(session.turn.value)
    session.retry(newId = "req-after-clear", page = null)
    advanceUntilIdle()
    assertNull("clear() must forget lastAskedQuestion", session.turn.value)
  }

  @Test
  fun `empty flow does not leave pending forever`() = runTest {
    val transport = FakeTransport(askHandler = { emptyFlow() })
    val session = AriaAssistSession(scope = this, transport = transport)

    session.ask(id = "req-empty", question = "Test", page = null)
    advanceUntilIdle()

    val turn = session.turn.value
    assertNotNull(turn)
    assertEquals("req-empty", turn!!.id)
    assertEquals(AiAssistError.Failed, turn.progress.error?.code)
  }

  @Test
  fun `AriaPageBuilder produces weather page with F8_12 address and bounded lines`() {
    val page = AriaPageBuilder.build(
      AriaPageSnapshot(
        placeLabel = "Milano",
        temperatureText = "12°",
        conditionText = "Pioggia debole",
        highLowText = "Max 14° · Min 8°",
        rainSummary = "Pioggia prevista fino alle 16:00",
        nowcastLine = "Nowcast: Sorveglianza (65%)",
        airQualityLine = "Aria: AQI 32 (Buona)",
        sunLine = "Alba 07:45 · Tramonto 16:40",
        activeSheetTitle = "Orario",
        dataAgeLine = "Aggiornato 2 h fa",
        pageAddress = "fluidweather://open/hourly?place=3",
      ),
    )

    assertEquals("Milano · 12°", page.title)
    assertEquals("weather", page.kind)
    assertEquals("fluidweather://open/hourly?place=3", page.address)
    assertTrue(page.lines.size <= AiAssistPage.MaxLines)
    assertTrue(page.length <= AiAssistPage.MaxTotalChars)
    assertTrue(page.preview().contains("Milano · 12°"))
    assertTrue(page.preview().contains("Pioggia debole"))
  }

  @Test
  fun `DeterministicWeatherSummaryGateway selects default facts immediately without LLM`() = runTest {
    val doc = WeatherSummaryDocument(
      contextKey = "ctx-1",
      dataRevision = "rev-1",
      language = "it",
      units = UnitPreferences.METRIC,
      facts = listOf(
        WeatherSummaryFact("rain", "Asciutto nelle prossime ore", required = true),
        WeatherSummaryFact("temp", "14°", required = false),
      ),
      defaultFactIds = listOf("rain", "temp"),
      validUntilMillis = Long.MAX_VALUE,
    )
    val result = DeterministicWeatherSummaryGateway().summarize(doc)
    assertEquals("ctx-1", result.contextKey)
    assertEquals(WeatherSummaryStatus.READY, result.status)
    assertEquals(listOf("rain", "temp"), result.factIds)
  }

  @Test
  fun `LegacyByokCleanup deletes legacy BYOK datastores, cache and keystore alias idempotently`() {
    val root = Files.createTempDirectory("fw-legacy-byok").toFile()
    try {
      val filesDir = File(root, "files").apply { mkdirs() }
      val datastoreDir = File(filesDir, "datastore").apply { mkdirs() }
      val cacheDir = File(root, "cache").apply { mkdirs() }

      val aiKeys = File(datastoreDir, "ai_keys.preferences_pb").apply { writeText("cipher") }
      val aiKeysTmp = File(datastoreDir, "ai_keys.preferences_pb.tmp").apply { writeText("tmp") }
      val aiPrefs = File(datastoreDir, "ai.preferences_pb").apply { writeText("prefs") }
      val unrelated = File(datastoreDir, "aria_preferences.preferences_pb").apply { writeText("keep") }
      val legacyCache = File(cacheDir, "ai/nested").apply { mkdirs() }
      val legacyCacheFile = File(legacyCache, "cache.bin").apply { writeText("old") }

      val deletedAliases = mutableListOf<String>()
      LegacyByokCleanup.run(filesDir, cacheDir) { deletedAliases += it }

      assertFalse(aiKeys.exists())
      assertFalse(aiKeysTmp.exists())
      assertFalse(aiPrefs.exists())
      assertFalse(legacyCacheFile.exists())
      assertFalse(File(cacheDir, "ai").exists())
      assertTrue("Unrelated Aria preferences store must survive cleanup", unrelated.exists())
      assertEquals(listOf(LegacyByokCleanup.LEGACY_KEYSTORE_ALIAS), deletedAliases)

      // Second call is idempotent and does not fail when artifacts are already absent.
      LegacyByokCleanup.run(filesDir, cacheDir) { deletedAliases += it }
      assertTrue(unrelated.exists())
    } finally {
      root.deleteRecursively()
    }
  }
}
