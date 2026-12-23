package dev.pampa.fluidweather.pampai

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import dev.antigravity.fluidengine.ai.bridge.AiToolHostProvider
import dev.antigravity.fluidengine.ai.bridge.BridgeProtocol
import dev.antigravity.fluidengine.ai.bridge.ReadyState
import dev.antigravity.fluidengine.ai.bridge.RemoteCall
import dev.antigravity.fluidengine.ai.tools.AiTool as EngineTool
import dev.antigravity.fluidengine.ai.tools.AiToolGroup
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.DelegatingAiTool
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.pampa.fluidweather.FluidWeatherApp
import dev.pampa.fluidweather.MainActivity
import dev.pampa.fluidweather.core.ai.tools.ActionOutcome
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.AssistantAction
import dev.pampa.fluidweather.core.ai.tools.OpenTarget
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.ai.tools.WeatherCardLinks
import dev.pampa.fluidweather.core.ai.tools.WeatherTool
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * I gruppi di Fluid Weather nel vocabolario dell'engine: stessi id, stessi suggerimenti. Sono i
 * nomi che il router di PampAI legge per capire quando aprire il meteo, e da qui in poi vivono
 * prefissati (`meteo_orario`, `meteo_precipitazioni`) nel catalogo di Aria.
 */
internal enum class BridgeGroup(
  override val id: String,
  override val statusKey: String,
  override val hint: String,
  override val loadsWithCategory: Boolean = false,
) : AiToolGroup {
  PLACES("luogo", "places", "cercare o elencare localita', salvate o nuove, e confrontarle fra loro"),
  NOWCAST("nowcast", "nowcast", "il barometro del telefono: probabilita' di pioggia nelle prossime ore, pressione, tendenza, taratura"),
  HOURLY("orario", "hourly", "il tempo di adesso, il riepilogo completo, le previsioni ora per ora, quando conviene un'attivita' all'aperto, il meteo lungo un viaggio", loadsWithCategory = true),
  DAILY("giornaliero", "daily", "i prossimi giorni: minime, massime, pioggia, vento, alba e tramonto"),
  PRECIP("precipitazioni", "precip", "pioggia e neve nelle prossime ore, quando inizia e finisce, le finestre asciutte, il radar", loadsWithCategory = true),
  AIR("aria", "air", "qualita' dell'aria, inquinanti, pollini"),
  SKY("cielo", "sky", "sole (alba, tramonto, durata del giorno) e luna (fase, sorgere)"),
  PROVIDERS("provider", "providers", "i servizi meteo usati, il confronto fra le loro previsioni, chi ci prende di piu' qui"),
  ALERTS("allerte", "alerts", "allerte ufficiali della protezione civile e stato delle notifiche"),
  APP("app", "app", "azioni nell'app: cambiare localita', aprire pagine, unita' di misura, salvare o togliere un posto, osservazioni, misure ravvicinate e taratura del barometro"),
  ;

  companion object {
    fun of(group: AiToolGroup): BridgeGroup = entries.first { it.id == group.id }
  }
}

/**
 * Involucro protocollo v2 per i tool di FluidWeather esposti ad Aria:
 * - sottoclassa [DelegatingAiTool] (implementa `AiToolWrapper`, quindi è trasparente a `FluidUntrusted`
 *   e delega automaticamente `describe(args, ctx)` al tool interno);
 * - inoltra `ToolExecution` (`requestId`) in `run(args, ctx, execution)`;
 * - preserva integralmente `ToolResultDetails` (incluse le `ToolCard` validate, `ToolOutcome`,
 *   `ToolOperationRef` e `ToolFreshness`), convertendo in `ToolOutput.error` solo i vecchi testi
 *   `errore:...` privi di esito tipizzato.
 */
/**
 * Token immutabile che lega una chiamata PampAI dalla creazione di `context()` fino a `describe()`,
 * `run()`, consegna del risultato e confine di mutazione di `BridgeActionSink`: se uno switch
 * account `A -> B`, un wipe o un apply sync si completa fra `context()` e `run()`, il token non
 * combacia piu' e `ctx.selected` (di A) non puo' mai uscire ne' essere mutato sotto B.
 */
internal data class StorageGuardToken(
  val accountId: String?,
  val wipeGen: Long,
  val syncStateVersion: Long,
  val combinedProvisionalSeq: Long,
)

/**
 * Registro lato host delle conferme descritte (`describe()` -> `run(confirmed = true)`):
 * lega ogni conferma utente a `(toolName, canonicalArgs, StorageGuardToken, ConfirmationText)`.
 * Se dopo `describe()` avviene uno switch account `A -> B`, un wipe, un apply sync o cambia il
 * target risolto (es. un'altra localita'/osservazione con lo stesso nome), `run()` fallisce chiuso!
 */
internal class ConfirmationBindingRegistry(
  private val clock: () -> Long = System::currentTimeMillis,
  private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
  private val maxEntries: Int = MAX_ENTRIES,
  private val maxTaintedKeys: Int = MAX_TAINTED_KEYS,
) {
  internal data class SessionIdentity(
    val accountId: String?,
    val wipeGen: Long,
  )

  internal data class PendingConfirmation(
    val toolName: String,
    val canonicalArgs: String,
    val token: StorageGuardToken,
    val describedText: ConfirmationText?,
    val targetKey: String?,
    val expiresAtMillis: Long,
  )

  private val lock = Any()
  private val pending = ArrayDeque<PendingConfirmation>()
  /**
   * Dialoghi `describe()` non consumati (scaduti o ancora aperti lato PampAI): poiche' Engine R35
   * non ecoa un `describeId` fra `METHOD_DESCRIBE` e `METHOD_RUN`, un dialogo lasciato aperto sotto
   * un `(accountId, wipeGen)` precedente resta distinguibile solo marcando la chiave `(tool, args)`
   * finche' vive il processo. Se supera [maxTaintedKeys], fallisce chiuso per tutte le sessioni diverse.
   */
  private val unconsumedSessionsByKey = LinkedHashMap<Pair<String, String>, MutableSet<SessionIdentity>>()
  private var crossSessionOverflowTainted = false

  private fun sessionOf(token: StorageGuardToken): SessionIdentity =
    SessionIdentity(token.accountId, token.wipeGen)

  private fun hasForeignUnconsumedLocked(key: Pair<String, String>, currentSession: SessionIdentity): Boolean {
    if (crossSessionOverflowTainted) return true
    if (pending.any { (it.toolName to it.canonicalArgs) == key && sessionOf(it.token) != currentSession }) {
      return true
    }
    val archived = unconsumedSessionsByKey[key]
    if (archived != null && archived.any { it != currentSession }) {
      return true
    }
    return false
  }

  private fun archiveUnconsumedLocked(entry: PendingConfirmation) {
    val key = entry.toolName to entry.canonicalArgs
    val existing = unconsumedSessionsByKey[key]
    if (existing != null) {
      existing += sessionOf(entry.token)
      return
    }
    if (unconsumedSessionsByKey.size >= maxTaintedKeys) {
      crossSessionOverflowTainted = true
      return
    }
    unconsumedSessionsByKey[key] = linkedSetOf(sessionOf(entry.token))
  }

  /**
   * Registra un `describe()` legato a [token], [describedText] e [targetKey].
   * Restituisce `false` (fail-closed) se per lo stesso `(toolName, args)` esiste gia' un dialogo
   * non consumato appartenente a un diverso `(accountId, wipeGen)`, impedendo che l'approvazione
   * tardiva del dialogo dell'account A possa mai consumare il binding dell'account B.
   */
  fun record(
    toolName: String,
    args: JsonObject,
    token: StorageGuardToken,
    describedText: ConfirmationText?,
    targetKey: String? = null,
  ): Boolean = synchronized(lock) {
    val now = clock()
    pruneLocked(now)
    val canonical = canonicalJson(args)
    val key = toolName to canonical
    val session = sessionOf(token)
    if (hasForeignUnconsumedLocked(key, session)) {
      return@synchronized false
    }
    pending.removeAll { it.toolName == toolName && it.canonicalArgs == canonical && sessionOf(it.token) == session }
    while (pending.size >= maxEntries) {
      archiveUnconsumedLocked(pending.removeFirst())
    }
    pending.addLast(
      PendingConfirmation(
        toolName = toolName,
        canonicalArgs = canonical,
        token = token,
        describedText = describedText,
        targetKey = targetKey,
        expiresAtMillis = now + ttlMillis,
      ),
    )
    true
  }

  fun consumeMatching(
    toolName: String,
    args: JsonObject,
    token: StorageGuardToken,
  ): PendingConfirmation? = synchronized(lock) {
    val now = clock()
    pruneLocked(now)
    val canonical = canonicalJson(args)
    val key = toolName to canonical
    val session = sessionOf(token)
    if (hasForeignUnconsumedLocked(key, session)) {
      return@synchronized null
    }
    val idx = pending.indexOfLast {
      it.toolName == toolName && it.canonicalArgs == canonical && it.token == token
    }
    if (idx < 0) null else pending.removeAt(idx)
  }

  private fun pruneLocked(now: Long) {
    val iterator = pending.iterator()
    while (iterator.hasNext()) {
      val entry = iterator.next()
      if (entry.expiresAtMillis <= now) {
        archiveUnconsumedLocked(entry)
        iterator.remove()
      }
    }
  }

  companion object {
    const val DEFAULT_TTL_MILLIS = 5 * 60_000L
    const val MAX_ENTRIES = 32
    const val MAX_TAINTED_KEYS = 128

    internal fun canonicalJson(element: JsonElement): String = when (element) {
      is JsonObject -> element.entries.sortedBy { it.key }
        .joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
          "${JsonPrimitive(k)}:${canonicalJson(v)}"
        }
      is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJson(it) }
      is JsonPrimitive -> element.toString()
    }
  }
}

internal class BridgedTool(
  private val inner: EngineTool<ToolContext>,
  private val guardProvisional: suspend (ctx: ToolContext, block: suspend () -> ToolOutput) -> ToolOutput = { _, block -> block() },
  private val guardDescribe: suspend (ctx: ToolContext, block: suspend () -> ConfirmationText?) -> ConfirmationText? = { _, block -> block() },
  private val confirmationRegistry: ConfirmationBindingRegistry? = null,
) : DelegatingAiTool<ToolContext>(inner) {
  override val group: AiToolGroup = BridgeGroup.of(inner.group)

  private suspend fun resolveTargetKey(args: JsonObject, ctx: ToolContext): String? =
    (inner as? WeatherTool)?.confirmationTargetKey(args, ctx)

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText? =
    guardDescribe(ctx) {
      val text = inner.describe(args, ctx)
      if (inner.needsConfirmation && confirmationRegistry != null) {
        val token = ctx.sessionStamp as? StorageGuardToken
          ?: throw IllegalStateException("Archivio meteo in ripristino")
        val targetKey = resolveTargetKey(args, ctx)
        val recorded = confirmationRegistry.record(inner.name, args, token, text, targetKey)
        if (!recorded) {
          throw IllegalStateException("Conferma dell'account precedente ancora pendente: completa l'operazione in FluidWeather")
        }
      }
      text
    }

  override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput =
    guardProvisional(ctx) { runWithConfirmationBinding(args, ctx) { runCtx -> inner.run(args, runCtx) } }

  override suspend fun run(args: JsonObject, ctx: ToolContext, execution: ToolExecution): ToolOutput =
    guardProvisional(ctx) { runWithConfirmationBinding(args, ctx) { runCtx -> inner.run(args, runCtx, execution) } }

  private suspend fun runWithConfirmationBinding(
    args: JsonObject,
    ctx: ToolContext,
    execute: suspend (ToolContext) -> ToolOutput,
  ): ToolOutput {
    val reg = confirmationRegistry
    var runCtx = ctx
    if (inner.needsConfirmation && reg != null) {
      val token = ctx.sessionStamp as? StorageGuardToken
        ?: return ToolOutput.error("Archivio meteo in ripristino")
      val binding = reg.consumeMatching(inner.name, args, token)
        ?: return ToolOutput.error("Conferma scaduta o non piu' valida per questo account: ripeti la richiesta")
      val currentDescribed = inner.describe(args, ctx)
      val currentTargetKey = resolveTargetKey(args, ctx)
      if (currentDescribed != binding.describedText || currentTargetKey != binding.targetKey) {
        return ToolOutput.error("L'elemento da confermare e' cambiato: ripeti la richiesta")
      }
      if (binding.targetKey != null) {
        runCtx = ctx.withExpectedTargetKey(binding.targetKey)
      }
    }
    return adaptOutput(execute(runCtx))
  }

  private fun adaptOutput(output: ToolOutput): ToolOutput =
    if (output.result == null && output.text.startsWith("errore")) {
      ToolOutput.error(output.text.removePrefix("errore:").trim())
    } else {
      output
    }
}

/**
 * Fluid Weather vista da PampAI/Aria: gli strumenti meteo eseguiti nel processo dell'app dove
 * vivono i dati fusi, il barometro e le localita' salvate. Protetto dalla firma dell'app.
 */
class WeatherToolHostProvider : AiToolHostProvider<ToolContext>() {

  private val app: FluidWeatherApp get() = context!!.applicationContext as FluidWeatherApp
  private val confirmationRegistry = ConfirmationBindingRegistry()

  private val bridged: ToolRegistry<ToolContext> by lazy {
    val tools = app.graph.aiAssistant.registry.tools.map { tool ->
      BridgedTool(
        inner = tool,
        guardProvisional = { ctx, block -> runGuardedAgainstProvisionalRestore(ctx, block) },
        guardDescribe = { ctx, block -> runGuardedDescribeAgainstProvisionalRestore(ctx, block) },
        confirmationRegistry = confirmationRegistry,
      )
    }
    ToolRegistry(tools, BridgeGroup.entries.toList(), actionGroup = null)
  }

  private fun isContextTokenValid(ctx: ToolContext): Boolean {
    val token = ctx.sessionStamp as? StorageGuardToken ?: return false
    return app.graph.isStorageGuardTokenValid(token)
  }

  private suspend fun runGuardedAgainstProvisionalRestore(
    ctx: ToolContext,
    block: suspend () -> ToolOutput,
  ): ToolOutput {
    val g = app.graph
    return runGuardedToolCall(
      ensureRecovered = { g.recoverStorageOnStartup() },
      isRecoveryReady = { g.isAllStorageReady() },
      provisionalSequence = { g.combinedProvisionalSequence() },
      verifySessionToken = { isContextTokenValid(ctx) },
      block = block,
    )
  }

  private suspend fun runGuardedDescribeAgainstProvisionalRestore(
    ctx: ToolContext,
    block: suspend () -> ConfirmationText?,
  ): ConfirmationText? {
    val g = app.graph
    return runGuardedDescribeCall(
      ensureRecovered = { g.recoverStorageOnStartup() },
      isRecoveryReady = { g.isAllStorageReady() },
      provisionalSequence = { g.combinedProvisionalSequence() },
      verifySessionToken = { isContextTokenValid(ctx) },
      block = block,
    )
  }

  override fun registry(): ToolRegistry<ToolContext> = bridged

  override suspend fun context(call: RemoteCall): ToolContext {
    val g = app.graph
    check(g.recoverStorageOnStartup()) { "Archivio meteo in ripristino" }
    val token = checkNotNull(g.captureStorageGuardToken()) { "Archivio meteo in ripristino" }
    val assistant = g.aiAssistant
    val sources = assistant.dataSources
    val locale = when {
      call.language.startsWith("en", ignoreCase = true) -> Locale.ENGLISH
      call.language.startsWith("it", ignoreCase = true) -> Locale.ITALIAN
      else -> Locale.getDefault()
    }
    val resources = localizedResources(context!!, locale)
    val units = UnitFormatter(resources, sources.unitsStore.current(), locale)
    val selected = try {
      assistant.resolver.selected()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    check(g.isStorageGuardTokenValid(token)) {
      "Archivio meteo in ripristino"
    }
    return ToolContext(
      sourcesProvider = { sources },
      unitsProvider = { units },
      resourcesProvider = { resources },
      locale = locale,
      zone = ZoneId.systemDefault(),
      nowMillis = System.currentTimeMillis(),
      selected = selected,
      actionsEnabled = true,
      actions = BridgeActionSink(app, context!!, token),
      clock = System::currentTimeMillis,
      sessionStamp = token,
      // Ondata 2c-4b: testo di terzi (allerte) in una risposta di «Chiedi ad Aria» → «Continua in PampAI» non fidata.
      onThirdPartyText = { assistant.session.noteThirdPartyText() },
    )
  }

  /** FW-23 · `card_views` lo annunciano i clienti dalla R38, gli stessi che accettano `placeId=gps`. */
  public override fun cardForClient(call: RemoteCall, card: ToolCard): ToolCard =
    if (BridgeProtocol.CAP_CARD_VIEWS in call.clientCapabilities) card else WeatherCardLinks.withoutGps(card)

  private fun localizedResources(base: Context, locale: Locale): Resources {
    val config = Configuration(base.resources.configuration).apply { setLocale(locale) }
    return base.createConfigurationContext(config).resources
  }

  override fun domain(): String = "meteo"

  override fun appLabel(): String = "Fluid Weather"

  override fun routerHint(): String =
    "il meteo: com'e' adesso e nei prossimi giorni, quando piove e quando smette, il radar, il barometro del telefono, qualita' dell'aria, sole e luna, allerte della protezione civile"

  /** Le localita' salvate: sono i nomi che l'utente dice a voce. */
  override fun vocabulary(): List<String> = runCatching {
    runBlocking {
      val g = app.graph
      if (!g.recoverStorageOnStartup()) return@runBlocking emptyList()
      val token = g.captureStorageGuardToken() ?: return@runBlocking emptyList()
      val names = g.aiAssistant.dataSources.savedLocations.places.first().map { it.name }
      if (!g.isStorageGuardTokenValid(token)) {
        return@runBlocking emptyList()
      }
      names
    }
  }.getOrDefault(emptyList())

  override fun ready(): ReadyState = ReadyState(
    runCatching {
      runBlocking { app.graph.recoverStorageOnStartup() && app.graph.isAllStorageReady() }
    }.getOrDefault(false),
  )

  override fun partsAuthority(): String? = null
}

internal suspend fun runGuardedToolCall(
  ensureRecovered: suspend () -> Boolean,
  isRecoveryReady: () -> Boolean,
  provisionalSequence: () -> Long,
  verifySessionToken: () -> Boolean = { true },
  block: suspend () -> ToolOutput,
): ToolOutput {
  if (!ensureRecovered() || !verifySessionToken()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  val seqBefore = provisionalSequence()
  if ((seqBefore and 1L) != 0L || !isRecoveryReady() || !verifySessionToken()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  val output = block()
  val seqAfter = provisionalSequence()
  if (seqAfter != seqBefore || !isRecoveryReady() || !verifySessionToken()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  return output
}

internal suspend fun runGuardedDescribeCall(
  ensureRecovered: suspend () -> Boolean,
  isRecoveryReady: () -> Boolean,
  provisionalSequence: () -> Long,
  verifySessionToken: () -> Boolean = { true },
  block: suspend () -> ConfirmationText?,
): ConfirmationText? {
  check(ensureRecovered() && verifySessionToken()) { "Archivio meteo in ripristino" }
  val seqBefore = provisionalSequence()
  check((seqBefore and 1L) == 0L && isRecoveryReady() && verifySessionToken()) { "Archivio meteo in ripristino" }
  val text = block()
  val seqAfter = provisionalSequence()
  check(seqAfter == seqBefore && isRecoveryReady() && verifySessionToken()) { "Archivio meteo in ripristino" }
  return text
}

private fun OpenTarget.destination(): AppDestination = when (this) {
  OpenTarget.RADAR -> AppDestination.Screen(AppScreen.RADAR)
  OpenTarget.BENCHMARK -> AppDestination.Screen(AppScreen.BENCHMARK)
  OpenTarget.REPORT -> AppDestination.Screen(AppScreen.REPORT)
  OpenTarget.SETTINGS -> AppDestination.Screen(AppScreen.SETTINGS)
  OpenTarget.AI_SETTINGS -> AppDestination.Screen(AppScreen.AI_SETTINGS)
  OpenTarget.NOWCAST -> AppDestination.Widget(HomeWidget.NOWCAST)
  OpenTarget.HOURLY -> AppDestination.Widget(HomeWidget.HOURLY)
  OpenTarget.DAILY -> AppDestination.Widget(HomeWidget.DAILY)
  OpenTarget.PRECIPITATION -> AppDestination.Widget(HomeWidget.PRECIPITATION)
  OpenTarget.PRESSURE -> AppDestination.Widget(HomeWidget.PRESSURE)
  OpenTarget.AIR_QUALITY -> AppDestination.Widget(HomeWidget.AIR_QUALITY)
  OpenTarget.SUN -> AppDestination.Widget(HomeWidget.SUN)
  OpenTarget.MOON -> AppDestination.Widget(HomeWidget.MOON)
  OpenTarget.DETAILS -> AppDestination.Widget(HomeWidget.DETAILS)
}

/**
 * Le azioni chieste da fuori: gia' confermate lato PampAI. Valida [token] al confine di mutazione
 * DENTRO l'unico acquisto di `DataWipeGuard` del repository/executor (mai doppio lock su `wipeGuard`!).
 */
private class BridgeActionSink(
  private val app: FluidWeatherApp,
  private val context: Context,
  private val token: StorageGuardToken,
) : ActionSink {
  override suspend fun perform(action: AssistantAction): ActionOutcome = runGuardedAction(
    isTokenValid = { app.graph.isStorageGuardTokenValid(token) },
    performUnderGuard = {
      app.graph.aiAssistant.actionExecutor.performPreConfirmed(
        action = action,
        expectedWipeGeneration = token.wipeGen,
        validateInsideGuard = { app.graph.isStorageGuardTokenValid(token) },
      )
    },
    onOpen = if (action is AssistantAction.Open) {
      {
        val intent = Intent(Intent.ACTION_VIEW)
          .setComponent(ComponentName(context, MainActivity::class.java))
          .setData(AppDeepLink.uri(action.target.destination()))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { context.startActivity(intent) }
      }
    } else {
      null
    },
    onInvalidatedAfterPerform = when (action) {
      AssistantAction.StartBurst -> {
        { runCatching { app.graph.manualBurstController.cancel() } }
      }
      AssistantAction.StartCalibration -> {
        { runCatching { app.graph.calibrationController.cancel() } }
      }
      else -> null
    },
  )
}

internal suspend fun runGuardedAction(
  isTokenValid: () -> Boolean,
  performUnderGuard: suspend () -> ActionOutcome,
  onOpen: (() -> Unit)? = null,
  onInvalidatedAfterPerform: (() -> Unit)? = null,
): ActionOutcome {
  if (!isTokenValid()) return ActionOutcome.UNAVAILABLE
  val outcome = performUnderGuard()
  if (outcome == ActionOutcome.DONE && !isTokenValid()) {
    onInvalidatedAfterPerform?.invoke()
    return ActionOutcome.UNAVAILABLE
  }
  if (outcome == ActionOutcome.DONE && onOpen != null) {
    onOpen()
  }
  return outcome
}
