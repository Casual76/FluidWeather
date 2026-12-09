package dev.pampa.fluidweather.core.ai

import android.content.Context
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClient
import dev.antigravity.fluidengine.config.EngineRemoteConfig
import dev.antigravity.fluidengine.foundation.EngineFlag
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.pampa.fluidweather.core.ai.tools.AllTools
import dev.pampa.fluidweather.core.ai.tools.WeatherActionExecutor
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.weather.radar.RadarSampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Il flag remoto dell'assistente: spento dal manifest, la goccia di Aria sparisce dalla barra. */
object AiFlags {
  val Assistant = EngineFlag(key = "ai_assistant", default = true)
}

/**
 * Facciata PampAI-first dell'ecosistema IA di FluidWeather (D-01):
 * - nessuna chiave API locale, nessun provider BYOK, nessun microfono locale (`RECORD_AUDIO` rimosso);
 * - all'avvio e al wipe rimuove in modo idempotente i residui BYOK su disco e Keystore;
 * - in-app «Chiedi ad Aria» parla con PampAI tramite [assistClient] e [session];
 * - verso l'esterno, [registry] e [actionExecutor] alimentano `WeatherToolHostProvider` (protocollo
 *   v2 con `DelegatingAiTool`, `describe()` sulle scritture e 9 schede `ToolCard` validate, con l'`open` canonico
 *   delle schede meteo, R36 FW-05/FW-06);
 * - «Continua in PampAI» (R36 FW-07) apre in PampAI una chat di testo con la sola conversazione ([AriaAssistSession.continueInPampai]).
 */
class AiAssistant(
  context: Context,
  scope: CoroutineScope,
  /** Il campionatore condiviso del grafo, usato anche dal nowcast senza dipendere dall'IA. */
  val radarSampler: RadarSampler,
  sources: (RadarSampler) -> AiDataSources,
  remoteConfig: EngineRemoteConfig,
  val reportError: (Throwable, String) -> Unit = { _, _ -> },
  provisionalGate: StateFlow<Boolean>? = null,
  wipeGuard: DataWipeGuard? = null,
) {
  private val appContext = context.applicationContext

  val assistClient: AiAssistClient = AiAssistClient(appContext)
  val preferences: AriaPreferencesStore = AriaPreferencesStore(appContext, provisionalGate)

  val dataSources: AiDataSources = sources(radarSampler)
  val resolver: PlaceResolver = PlaceResolver(dataSources)
  val registry = AllTools.registry(resolver)
  val actionExecutor: WeatherActionExecutor = WeatherActionExecutor(
    sources = dataSources,
    resolver = resolver,
    wipeGuard = wipeGuard,
  )

  val session: AriaAssistSession = AriaAssistSession(
    scope = scope,
    transport = AriaAssistTransport.of(assistClient),
  )

  /** Il flag remoto: spento dal manifest, la goccia di Aria non viene mostrata. */
  val remoteEnabled: Flow<Boolean> = remoteConfig.flag(AiFlags.Assistant)

  init {
    scope.launch {
      try {
        LegacyByokCleanup.run(appContext)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Pulizia best-effort: verra' ritentata al prossimo avvio o wipe.
      }
      try {
        session.refreshStatus()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // refreshStatus gestisce internamente gli errori del ponte.
      }
    }
  }

  /** Chiamata da `wipeAllData` / `wipeOnRemoteSignOut`: azzera sessione, diagnostica e residui BYOK. */
  suspend fun clearOnWipe(strict: Boolean = false) {
    session.clear()
    session.clearDiagnostics()
    if (strict) {
      LegacyByokCleanup.runStrict(appContext)
    } else {
      LegacyByokCleanup.run(appContext)
    }
  }
}
