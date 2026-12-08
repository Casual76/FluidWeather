package dev.pampa.fluidweather.pampai

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import dev.antigravity.fluidengine.ai.bridge.AiToolHostProvider
import dev.antigravity.fluidengine.ai.bridge.ReadyState
import dev.antigravity.fluidengine.ai.bridge.RemoteCall
import dev.antigravity.fluidengine.ai.tools.AiTool as EngineTool
import dev.antigravity.fluidengine.ai.tools.AiToolGroup
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.DelegatingAiTool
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
import kotlinx.serialization.json.JsonObject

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
  HOURLY("orario", "hourly", "il tempo di adesso, il riepilogo completo e le previsioni ora per ora", loadsWithCategory = true),
  DAILY("giornaliero", "daily", "i prossimi giorni: minime, massime, pioggia, vento, alba e tramonto"),
  PRECIP("precipitazioni", "precip", "pioggia e neve nelle prossime ore, quando inizia e finisce, le finestre asciutte, il radar", loadsWithCategory = true),
  AIR("aria", "air", "qualita' dell'aria, inquinanti, pollini"),
  SKY("cielo", "sky", "sole (alba, tramonto, durata del giorno) e luna (fase, sorgere)"),
  PROVIDERS("provider", "providers", "i servizi meteo usati, il confronto fra le loro previsioni, chi ci prende di piu' qui"),
  ALERTS("allerte", "alerts", "allerte ufficiali della protezione civile e stato delle notifiche"),
  APP("app", "app", "azioni nell'app: cambiare localita', aprire pagine, unita' di misura, salvare o togliere un posto, osservazioni, raffica e taratura del barometro"),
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
internal class BridgedTool(
  private val inner: EngineTool<ToolContext>,
  private val guardProvisional: suspend (block: suspend () -> ToolOutput) -> ToolOutput = { it() },
  private val guardDescribe: suspend (block: suspend () -> ConfirmationText?) -> ConfirmationText? = { it() },
) : DelegatingAiTool<ToolContext>(inner) {
  override val group: AiToolGroup = BridgeGroup.of(inner.group)

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText? =
    guardDescribe { inner.describe(args, ctx) }

  override suspend fun run(args: JsonObject, ctx: ToolContext): ToolOutput =
    guardProvisional { adaptOutput(inner.run(args, ctx)) }

  override suspend fun run(args: JsonObject, ctx: ToolContext, execution: ToolExecution): ToolOutput =
    guardProvisional { adaptOutput(inner.run(args, ctx, execution)) }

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

  private val bridged: ToolRegistry<ToolContext> by lazy {
    val tools = app.graph.aiAssistant.registry.tools.map { tool ->
      BridgedTool(
        inner = tool,
        guardProvisional = { block -> runGuardedAgainstProvisionalRestore(block) },
        guardDescribe = { block -> runGuardedDescribeAgainstProvisionalRestore(block) },
      )
    }
    ToolRegistry(tools, BridgeGroup.entries.toList(), actionGroup = null)
  }

  private suspend fun runGuardedAgainstProvisionalRestore(block: suspend () -> ToolOutput): ToolOutput {
    val backup = app.graph.backupService
    return runGuardedToolCall(
      ensureRecovered = { backup.recoverOnStartup() },
      isRecoveryReady = { backup.startupRecoveryReady.value },
      provisionalSequence = { backup.provisionalSequence() },
      block = block,
    )
  }

  private suspend fun runGuardedDescribeAgainstProvisionalRestore(
    block: suspend () -> ConfirmationText?,
  ): ConfirmationText? {
    val backup = app.graph.backupService
    return runGuardedDescribeCall(
      ensureRecovered = { backup.recoverOnStartup() },
      isRecoveryReady = { backup.startupRecoveryReady.value },
      provisionalSequence = { backup.provisionalSequence() },
      block = block,
    )
  }

  override fun registry(): ToolRegistry<ToolContext> = bridged

  override suspend fun context(call: RemoteCall): ToolContext {
    val backup = app.graph.backupService
    check(backup.recoverOnStartup()) { "Archivio meteo in ripristino" }
    val seqBefore = backup.provisionalSequence()
    check((seqBefore and 1L) == 0L && backup.startupRecoveryReady.value) { "Archivio meteo in ripristino" }
    val assistant = app.graph.aiAssistant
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
    val seqAfter = backup.provisionalSequence()
    check(seqAfter == seqBefore && backup.startupRecoveryReady.value) {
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
      actions = BridgeActionSink(app, context!!),
      clock = System::currentTimeMillis,
    )
  }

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
      val backup = app.graph.backupService
      if (!backup.recoverOnStartup()) return@runBlocking emptyList()
      val seqBefore = backup.provisionalSequence()
      if ((seqBefore and 1L) != 0L || !backup.startupRecoveryReady.value) return@runBlocking emptyList()
      val names = app.graph.aiAssistant.dataSources.savedLocations.places.first().map { it.name }
      val seqAfter = backup.provisionalSequence()
      if (seqAfter != seqBefore || !backup.startupRecoveryReady.value) {
        return@runBlocking emptyList()
      }
      names
    }
  }.getOrDefault(emptyList())

  override fun ready(): ReadyState = ReadyState(
    runCatching { runBlocking { app.graph.backupService.recoverOnStartup() } }.getOrDefault(false),
  )

  override fun partsAuthority(): String? = null
}

internal suspend fun runGuardedToolCall(
  ensureRecovered: suspend () -> Boolean,
  isRecoveryReady: () -> Boolean,
  provisionalSequence: () -> Long,
  block: suspend () -> ToolOutput,
): ToolOutput {
  if (!ensureRecovered()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  val seqBefore = provisionalSequence()
  if ((seqBefore and 1L) != 0L || !isRecoveryReady()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  val output = block()
  val seqAfter = provisionalSequence()
  if (seqAfter != seqBefore || !isRecoveryReady()) {
    return ToolOutput.error("Archivio meteo in ripristino")
  }
  return output
}

internal suspend fun runGuardedDescribeCall(
  ensureRecovered: suspend () -> Boolean,
  isRecoveryReady: () -> Boolean,
  provisionalSequence: () -> Long,
  block: suspend () -> ConfirmationText?,
): ConfirmationText? {
  check(ensureRecovered()) { "Archivio meteo in ripristino" }
  val seqBefore = provisionalSequence()
  check((seqBefore and 1L) == 0L && isRecoveryReady()) { "Archivio meteo in ripristino" }
  val text = block()
  val seqAfter = provisionalSequence()
  check(seqAfter == seqBefore && isRecoveryReady()) { "Archivio meteo in ripristino" }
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

/** Le azioni chieste da fuori: gia' confermate lato PampAI. "Apri" porta anche l'app davanti. */
private class BridgeActionSink(private val app: FluidWeatherApp, private val context: Context) : ActionSink {
  override suspend fun perform(action: AssistantAction): ActionOutcome {
    val outcome = app.graph.aiAssistant.actionExecutor.performPreConfirmed(action)
    if (action is AssistantAction.Open) {
      val intent = Intent(Intent.ACTION_VIEW)
        .setComponent(ComponentName(context, MainActivity::class.java))
        .setData(AppDeepLink.uri(action.target.destination()))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      runCatching { context.startActivity(intent) }
    }
    return outcome
  }
}
