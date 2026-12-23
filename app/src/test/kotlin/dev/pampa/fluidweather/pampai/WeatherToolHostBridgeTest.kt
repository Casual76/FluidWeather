package dev.pampa.fluidweather.pampai

import dev.antigravity.fluidengine.ai.tools.AiToolWrapper
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOperationRef
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.tools.ActionOutcome
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.ai.tools.ToolGroup
import dev.pampa.fluidweather.core.ai.tools.WeatherTool
import dev.pampa.fluidweather.core.ai.tools.WeatherToolCards
import dev.pampa.fluidweather.core.data.DataWipeGuard
import java.io.File
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherToolHostBridgeTest {

  private fun ctx(sessionStamp: Any? = null): ToolContext = ToolContext(
    sourcesProvider = { error("unused") },
    unitsProvider = { error("unused") },
    resourcesProvider = { error("unused") },
    locale = Locale.ITALIAN,
    zone = ZoneId.of("UTC"),
    nowMillis = 0L,
    selected = null,
    actionsEnabled = true,
    actions = ActionSink.Disabled,
    sessionStamp = sessionStamp,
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

  /** Aria ripete le parole degli strumenti: quelle che nessuno spiega non ci devono stare. Il nome di uno strumento non si dice. */
  @Test
  fun `gli strumenti non insegnano ad Aria parole che non si capiscono`() {
    val unknown = Regex("""\b(raffica|climatolog\w+)\b""", RegexOption.IGNORE_CASE)
    val written = listOf("../core-ai/src/main/kotlin", "src/main/kotlin/dev/pampa/fluidweather/pampai").flatMap { path ->
      File(path).walk().filter { it.extension == "kt" }.flatMap { file -> Regex(""""([^"\n]*)"""").findAll(file.readText()).map { it.groupValues[1] } }
    }
    assertTrue("${written.size} testi", written.size > 500)
    assertEquals(emptyList<String>(), written.filter(unknown::containsMatchIn))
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
  fun `BridgedTool seqlock rejects provisional run and describe and accepts clean reads`() = runTest {
    var seq = 10L // even = stable
    val inner = object : WeatherTool() {
      override val name = "osservazioni_recenti"
      override val description = "Osservazioni"
      override val group = ToolGroup.APP
      override val parameters = JsonObject(emptyMap())
      override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText {
        // Simulate a provisional restore starting (odd) and rolling back (next even) mid-describe!
        seq += 1L
        seq += 1L
        return ConfirmationText("Eliminare Venezia?", "Osservazione provvisoria")
      }
      override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
        // Simulate a provisional restore starting (odd) and rolling back (next even) mid-run!
        seq += 1L
        seq += 1L
        return "- 10:00: Pioggia a Venezia"
      }
    }

    val bridged = BridgedTool(
      inner = inner,
      guardProvisional = { _, block ->
        runGuardedToolCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = { seq },
          block = block,
        )
      },
      guardDescribe = { _, block ->
        runGuardedDescribeCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = { seq },
          block = block,
        )
      },
    )

    val out = bridged.run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-obs"))
    assertEquals(ToolOutcome.ERROR, out.result?.outcome)
    assertTrue("Provisional observation text must NEVER leak out of BridgedTool.run", !out.text.contains("Venezia"))

    var describeRejected = false
    try {
      bridged.describe(JsonObject(emptyMap()), ctx())
    } catch (_: IllegalStateException) {
      describeRejected = true
    }
    assertTrue("BridgedTool.describe must reject provisional overlap", describeRejected)

    // Odd seqlock (restore already active) rejects immediately before calling inner tool!
    seq = 13L // odd = active provisional restore
    var innerCalled = false
    val oddInner = object : WeatherTool() {
      override val name = "check_odd"
      override val description = "Test"
      override val group = ToolGroup.APP
      override val parameters = JsonObject(emptyMap())
      override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
        innerCalled = true
        return "should not run"
      }
    }
    val oddOut = BridgedTool(
      inner = oddInner,
      guardProvisional = { _, block ->
        runGuardedToolCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = { seq },
          block = block,
        )
      },
    ).run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-odd"))
    assertEquals(ToolOutcome.ERROR, oddOut.result?.outcome)
    assertTrue("Tool body must NOT run while seqlock is odd", !innerCalled)
  }

  @Test
  fun `every ToolGroup maps to a BridgeGroup`() {
    ToolGroup.entries.forEach { group ->
      assertEquals(group.id, BridgeGroup.of(group).id)
    }
  }

  @Test
  fun `combined backup and sync seqlock blocks tool reads whenever sync provisional window opens or completes mid-read`() = runTest {
    var backupSeq = 4L
    var syncSeq = 0L
    fun combinedSeq(): Long {
      val odd = ((backupSeq and 1L) != 0L) || ((syncSeq and 1L) != 0L)
      return (((backupSeq ushr 1) + (syncSeq ushr 1)) shl 1) or (if (odd) 1L else 0L)
    }

    val inner = object : WeatherTool() {
      override val name = "luoghi_salvati"
      override val description = "Luoghi"
      override val group = ToolGroup.PLACES
      override val parameters = JsonObject(emptyMap())
      override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
        // Simula uno switch/apply sync completato durante la lettura del tool (syncSeq 0 -> 1 -> 2).
        syncSeq += 2L
        return "Firenze di Account A"
      }
    }

    val bridged = BridgedTool(
      inner = inner,
      guardProvisional = { _, block ->
        runGuardedToolCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = ::combinedSeq,
          block = block,
        )
      },
    )

    val overlapOut = bridged.run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-sync-overlap"))
    assertEquals(ToolOutcome.ERROR, overlapOut.result?.outcome)
    assertTrue("Dati di Account A non devono mai uscire durante un apply/switch sync", !overlapOut.text.contains("Firenze"))

    // Finestra sync dispari aperta prima del tool: rifiutata prima di eseguire il tool!
    syncSeq = 3L
    assertTrue((combinedSeq() and 1L) == 1L)
    val oddSyncOut = bridged.run(JsonObject(emptyMap()), ctx(), ToolExecution(operationId = "op-sync-odd"))
    assertEquals(ToolOutcome.ERROR, oddSyncOut.result?.outcome)
  }

  @Test
  fun `StorageGuardToken blocks tool run, describe and action mutation when A to B switch completes between context and run`() = runTest {
    var activeAccount: String? = "acct-A"
    var wipeGen = 1L
    var syncVer = 10L
    var combinedSeq = 0L // PARI (stabile)

    fun currentToken(): StorageGuardToken = StorageGuardToken(
      accountId = activeAccount,
      wipeGen = wipeGen,
      syncStateVersion = syncVer,
      combinedProvisionalSeq = combinedSeq,
    )
    fun isTokenValid(token: StorageGuardToken): Boolean =
      (combinedSeq and 1L) == 0L && token == currentToken()

    // 1. context() viene costruito sotto Account A con la localita' salvata di A ("Casa segreta di A") e token A.
    val tokenA = currentToken()
    val ctxA = ToolContext(
      sourcesProvider = { error("unused") },
      unitsProvider = { error("unused") },
      resourcesProvider = { error("unused") },
      locale = Locale.ITALIAN,
      zone = ZoneId.of("UTC"),
      nowMillis = 0L,
      selected = ResolvedPlace(
        name = "Casa segreta di A",
        region = "Toscana",
        latitude = 43.77,
        longitude = 11.25,
        snapshotKey = "place:99",
        placeId = 99L,
        isSelected = true,
        isSaved = true,
        isGps = false,
      ),
      actionsEnabled = true,
      actions = ActionSink.Disabled,
      sessionStamp = tokenA,
    )

    // 2. Lo switch A -> B si COMPLETA interamente PRIMA che il bridge chiami describe()/run()/perform()
    //    (combinedSeq passa 0 -> 1 -> 2, tornando PARI e stabile sotto Account B!).
    activeAccount = "acct-B"
    wipeGen += 1L
    syncVer += 1_000_005L
    combinedSeq = 2L // PARI (stabile per B!)

    var sunToolExecuted = false
    val sunTool = object : WeatherTool() {
      override val name = "sole"
      override val description = "Alba e tramonto"
      override val group = ToolGroup.SKY
      override val parameters = JsonObject(emptyMap())
      override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText =
        ConfirmationText("Sole a ${ctx.selected?.name}", "Dettaglio")
      override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
        sunToolExecuted = true
        return "Alba alle 06:00 a ${ctx.selected?.name}"
      }
    }

    val bridged = BridgedTool(
      inner = sunTool,
      guardProvisional = { ctx, block ->
        runGuardedToolCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = { combinedSeq },
          verifySessionToken = {
            val tok = ctx.sessionStamp as? StorageGuardToken
            tok != null && isTokenValid(tok)
          },
          block = block,
        )
      },
      guardDescribe = { ctx, block ->
        runGuardedDescribeCall(
          ensureRecovered = { true },
          isRecoveryReady = { true },
          provisionalSequence = { combinedSeq },
          verifySessionToken = {
            val tok = ctx.sessionStamp as? StorageGuardToken
            tok != null && isTokenValid(tok)
          },
          block = block,
        )
      },
    )

    // run() DEVE rifiutare prima di eseguire sunTool: la localita' di A non puo' mai uscire sotto B!
    val runOut = bridged.run(JsonObject(emptyMap()), ctxA, ToolExecution(operationId = "op-switch-gap"))
    assertEquals(ToolOutcome.ERROR, runOut.result?.outcome)
    assertFalse("Il tool non deve neppure eseguire con un token di Account A dopo switch a B", sunToolExecuted)
    assertFalse("Il nome della localita' di A non puo' mai trapelare", runOut.text.contains("Casa segreta"))

    // describe() DEVE lanciare con token scaduto di A!
    var describeFailed = false
    try {
      bridged.describe(JsonObject(emptyMap()), ctxA)
    } catch (_: IllegalStateException) {
      describeFailed = true
    }
    assertTrue("describe() deve rifiutare il token di Account A dopo switch completato a B", describeFailed)

    // Anche il confine di mutazione dell'action sink (`runGuardedAction`) DEVE bloccare azioni con token di A!
    var mutated = false
    var opened = false
    val actionOutcome = runGuardedAction(
      isTokenValid = { isTokenValid(tokenA) },
      performUnderGuard = {
        mutated = true
        ActionOutcome.DONE
      },
      onOpen = { opened = true },
    )
    assertEquals(ActionOutcome.UNAVAILABLE, actionOutcome)
    assertFalse("Un'azione costruita sotto A non puo' mai mutare lo store di B", mutated)
    assertFalse("onOpen non deve scattare su azione rifiutata", opened)

    // Anche una transizione A -> B -> A (stesso accountId, ma wipeGen/syncVer/seq cambiati) invalida tokenA!
    activeAccount = "acct-A"
    assertFalse("Il vecchio token di A deve restare invalido anche dopo A -> B -> A", isTokenValid(tokenA))
  }

  @Test
  fun `ConfirmationBindingRegistry quarantines unconsumed cross-account dialogs even after B describe or TTL expiry and catches identical-text targetKey drift`() = runTest {
    var now = 1_000_000L
    val registry = ConfirmationBindingRegistry(clock = { now })
    val tokenA = StorageGuardToken("acct-A", wipeGen = 1L, syncStateVersion = 10L, combinedProvisionalSeq = 0L)
    val tokenB = StorageGuardToken("acct-B", wipeGen = 2L, syncStateVersion = 2_000_010L, combinedProvisionalSeq = 2L)

    var currentResolvedPlace = "Casa di A (Milano)"
    var currentTargetId = "place:1"
    var removeExecutions = 0
    val removeTool = object : WeatherTool() {
      override val name = "localita_rimuovi"
      override val description = "Rimuove una localita' salvata"
      override val group = ToolGroup.APP
      override val needsConfirmation: Boolean = true
      override val parameters = JsonObject(emptyMap())
      override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText =
        ConfirmationText("Rimuovi «$currentResolvedPlace»", "Dettaglio")
      override suspend fun confirmationTargetKey(args: JsonObject, ctx: ToolContext): String =
        currentTargetId
      override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
        removeExecutions++
        return ToolOutput(
          text = "Rimossa $currentResolvedPlace",
          result = ToolResultDetails(outcome = ToolOutcome.COMPLETED),
        )
      }
    }

    val bridged = BridgedTool(
      inner = removeTool,
      confirmationRegistry = registry,
    )
    assertTrue("Il tool di rimozione deve richiedere conferma", bridged.needsConfirmation)
    val args = JsonObject(mapOf("luogo" to JsonPrimitive("casa")))
    val ctxA = ctx(sessionStamp = tokenA)
    val ctxB = ctx(sessionStamp = tokenB)

    // 1. Account A apre un dialogo di conferma (`describe()`) e NON lo consuma (dialogo ancora aperto su schermo!).
    val descA = bridged.describe(args, ctxA)
    assertEquals("Rimuovi «Casa di A (Milano)»", descA?.title)

    // 2. Switch A -> B: ne' run(B) diretto ne' un nuovo describe(B) con gli stessi args devono riuscire
    //    finche' il dialogo di A non era stato consumato, nemmeno dopo la scadenza TTL!
    currentResolvedPlace = "Casa di B (Roma)"
    currentTargetId = "place:2"
    val crossAccountOut = bridged.run(args, ctxB, ToolExecution(operationId = "op-cross-b"))
    assertEquals(ToolOutcome.ERROR, crossAccountOut.result?.outcome)
    assertEquals("La conferma di A non deve MAI poter rimuovere una localita' di B!", 0, removeExecutions)

    var bDescribeBlocked = false
    try {
      bridged.describe(args, ctxB)
    } catch (_: IllegalStateException) {
      bDescribeBlocked = true
    }
    assertTrue("describe() sotto B per lo stesso (tool, args) deve fallire chiuso se il dialogo di A e' rimasto aperto!", bDescribeBlocked)

    // Anche dopo 10 minuti (TTL scaduto!), il dialogo di A potrebbe essere ancora aperto in PampAI:
    // B non deve poter aprire un binding collidente consumabile dal vecchio dialogo di A!
    now += 10 * 60_000L
    var bDescribeAfterTtlBlocked = false
    try {
      bridged.describe(args, ctxB)
    } catch (_: IllegalStateException) {
      bDescribeAfterTtlBlocked = true
    }
    assertTrue("Anche dopo TTL il dialogo non consumato di A resta in quarantena cross-account!", bDescribeAfterTtlBlocked)
    assertEquals(ToolOutcome.ERROR, bridged.run(args, ctxB, ToolExecution(operationId = "op-cross-after-ttl")).result?.outcome)
    assertEquals(0, removeExecutions)

    // 3. Con un dialogo REGOLARMENTE CONSUMATO sotto A (dialogo chiuso prima dello switch),
    //    lo stesso (tool, args) funziona regolarmente sotto B dopo lo switch!
    val otherArgs = JsonObject(mapOf("luogo" to JsonPrimitive("ufficio")))
    bridged.describe(otherArgs, ctxA)
    val consumedA = bridged.run(otherArgs, ctxA, ToolExecution(operationId = "op-a-ok"))
    assertEquals(ToolOutcome.COMPLETED, consumedA.result?.outcome)
    assertEquals(1, removeExecutions)

    // 4. Stesso account B: testo di conferma IDENTICO, ma `confirmationTargetKey` cambia
    //    (es. due osservazioni nella stessa minuta con stessa condizione) -> DEVE rifiutare!
    currentResolvedPlace = "Osservazione 14:30 · Pioggia"
    currentTargetId = "obs:101"
    bridged.describe(otherArgs, ctxB)
    currentTargetId = "obs:102" // stesso testo, ma ID diverso!
    val sameTextDriftOut = bridged.run(otherArgs, ctxB, ToolExecution(operationId = "op-id-drift"))
    assertEquals(ToolOutcome.ERROR, sameTextDriftOut.result?.outcome)
    assertEquals("Un cambio di targetKey a parita' di testo deve bloccare l'esecuzione!", 1, removeExecutions)

    // 5. Stesso account B, stesso token, stesso targetKey: esegue esattamente UNA volta e poi consuma il binding!
    bridged.describe(otherArgs, ctxB)
    val okOut = bridged.run(otherArgs, ctxB, ToolExecution(operationId = "op-b-ok"))
    assertEquals(ToolOutcome.COMPLETED, okOut.result?.outcome)
    assertEquals(2, removeExecutions)
    val replayOut = bridged.run(otherArgs, ctxB, ToolExecution(operationId = "op-b-replay"))
    assertEquals(ToolOutcome.ERROR, replayOut.result?.outcome)
    assertEquals("Una conferma gia' consumata non deve essere rigiocabile", 2, removeExecutions)
  }

  @Test
  fun `runGuardedAction cancels deferred sensor work if token invalidates right after perform`() = runTest {
    var valid = true
    var sensorStarted = false
    var sensorCancelled = false

    val outcome = runGuardedAction(
      isTokenValid = { valid },
      performUnderGuard = {
        sensorStarted = true
        // Simula switch/wipe completato subito dopo il lancio asincrono del sensore!
        valid = false
        ActionOutcome.DONE
      },
      onInvalidatedAfterPerform = {
        sensorCancelled = true
      },
    )
    assertEquals(ActionOutcome.UNAVAILABLE, outcome)
    assertTrue(sensorStarted)
    assertTrue("Il lavoro sensore avviato deve essere subito annullato se il token decade", sensorCancelled)
  }

  @Test
  fun `runGuardedAction with single DataWipeGuard acquisition never deadlocks when repository acquires wipeGuard`() = runTest {
    val guard = DataWipeGuard()
    val genBefore = guard.snapshotGeneration()
    var mutated = false

    // Verifica esplicita che `runGuardedAction` NON acquisisca `wipeGuard` all'esterno lasciando
    // al repository l'unica acquisizione del mutex non rientrante (evita il deadlock R6 P1!).
    val ok = withTimeout(2_000L) {
      runGuardedAction(
        isTokenValid = { guard.generation() == genBefore },
        performUnderGuard = {
          val written = guard.writeIfUnchanged(genBefore) {
            if (guard.generation() != genBefore) return@writeIfUnchanged false
            mutated = true
            true
          }
          if (written == true) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
        },
      )
    }
    assertEquals(ActionOutcome.DONE, ok)
    assertTrue(mutated)
  }
}
