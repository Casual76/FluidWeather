package dev.pampa.fluidweather.feedback

import android.content.Context
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.diagnostics.FluidReportSections
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.account.FluidWeatherBackupSource
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

/**
 * Stato tecnico dell'app per la sezione custom di `engine-feedback` (`FluidReportSections`, F8.94).
 *
 * Per contratto non contiene **mai** dati personali: nessuna coordinata, nessun nome di luogo,
 * nessuna chiave API, nessun nome o ID account, nessun messaggio d'eccezione arbitrario e nessun
 * timestamp in millisecondi grezzi (che verrebbe scambiato per un numero di telefono dal filtro).
 */
internal data class WeatherReportSnapshot(
  val barometerAvailable: Boolean,
  val samplingMode: String,
  val continuousWhileOpen: Boolean,
  val calibrated: Boolean,
  val calibrationConfidencePct: Int?,
  val savedPlacesCount: Int,
  val routineWindowsCount: Int,
  val configuredProviderKeysCount: Int?,
  val fusionOverride: String,
  val widgetStyle: String,
  /** Null con l'account chiuso: la sezione, che chi segnala puo' leggere, allora non lo nomina. */
  val pampaAccountState: String?,
  val iconSet: String,
  val ariaStatus: String,
  val recentCrashesCount: Int,
  val lastCrashType: String?,
)

internal object WeatherReportSection {

  const val KEY = "weather"

  fun install(context: Context, graph: AppGraph) {
    val appContext = context.applicationContext
    FluidReportSections.add(
      key = KEY,
      titleRes = R.string.feedback_section_weather,
    ) {
      format(collect(appContext, graph))
    }
  }

  suspend fun collect(context: Context, graph: AppGraph): WeatherReportSnapshot {
    // Attende l'eventuale wipe in corso prima di iniziare a leggere (impedisce snapshot misti
    // presi a meta' di DataWipeGuard.wipe tra archivi gia' svuotati e archivi non ancora cancellati).
    val startWipeGen = graph.wipeGuard.snapshotGeneration()
    val startRemoteEpoch = graph.remoteWipeEpoch.value
    val sampling = safeRead { graph.samplingSettingsStore.current() }
    val calibration = safeRead { graph.calibrationStore.current() }
    val places = safeRead { graph.savedLocationsRepository.places.first() }.orEmpty()
    val routines = safeRead { graph.routineWindowStore.current() }.orEmpty()
    val providerKeysCount = safeRead { graph.providerKeysStore.state.first().readableKeys?.size }
    val fusionOnly = safeRead { graph.fusionSettingsStore.currentOnlyProviderId() }
    val appearance = safeRead { graph.appearanceSettingsStore.current() }
    val accountState = safeRead { PampaAccount.state(context).value }
    val iconSet = safeRead { PampaAccount.icons(context).currentIconSet() } ?: "default"
    val aria = graph.aiAssistant.session.status.value
    val crashes = graph.crashLog.records.value
    if (graph.wipeGuard.generation() != startWipeGen || graph.remoteWipeEpoch.value != startRemoteEpoch) {
      throw CancellationException("Raccolta sezione diagnostica annullata da un wipe concorrente")
    }
    val lastCrashType = crashes.firstOrNull()?.summary
      ?.substringBefore(':')
      ?.trim()
      ?.takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '_' || c == '$' } }

    return WeatherReportSnapshot(
      barometerAvailable = graph.barometer.isAvailable,
      samplingMode = sampling?.mode?.name ?: "UNKNOWN",
      continuousWhileOpen = sampling?.continuousWhileOpen ?: false,
      calibrated = calibration != null,
      calibrationConfidencePct = calibration?.confidence?.let { (it * 100.0).roundToInt().coerceIn(0, 100) },
      savedPlacesCount = places.count { !it.isGps },
      routineWindowsCount = routines.size,
      configuredProviderKeysCount = providerKeysCount,
      fusionOverride = sanitizeFusionOverride(fusionOnly),
      widgetStyle = appearance?.widgetStyle?.name ?: "UNKNOWN",
      pampaAccountState = when (accountState) {
        is AccountState.SignedIn -> "signed_in"
        AccountState.SignedOut -> "signed_out"
        is AccountState.StoreTooOld -> "store_too_old"
        AccountState.NoStore, null -> "no_store"
      }.takeIf { graph.pampaAccountOpen.value },
      iconSet = iconSet,
      ariaStatus = if (aria != null) {
        "ready=${aria.ready} tools=${aria.tools} page=${aria.page} protocol=${aria.protocol ?: 0}"
      } else {
        "unknown"
      },
      recentCrashesCount = crashes.size,
      lastCrashType = lastCrashType,
    )
  }

  fun format(snapshot: WeatherReportSnapshot): String = buildString {
    appendLine("barometerAvailable=${snapshot.barometerAvailable}")
    appendLine("samplingMode=${snapshot.samplingMode}")
    appendLine("continuousWhileOpen=${snapshot.continuousWhileOpen}")
    appendLine("calibrated=${snapshot.calibrated}")
    snapshot.calibrationConfidencePct?.let { appendLine("calibrationConfidencePct=$it") }
    appendLine("savedPlacesCount=${snapshot.savedPlacesCount}")
    appendLine("routineWindowsCount=${snapshot.routineWindowsCount}")
    appendLine("configuredProviderKeysCount=${snapshot.configuredProviderKeysCount ?: "unknown"}")
    appendLine("fusionOverride=${snapshot.fusionOverride}")
    appendLine("widgetStyle=${snapshot.widgetStyle}")
    snapshot.pampaAccountState?.let { appendLine("pampaAccount=$it") }
    appendLine("iconSet=${snapshot.iconSet}")
    appendLine("aria=${snapshot.ariaStatus}")
    appendLine("recentCrashesCount=${snapshot.recentCrashesCount}")
    snapshot.lastCrashType?.let { appendLine("lastCrashType=$it") }
  }.trimEnd()

  internal fun sanitizeFusionOverride(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return "auto"
    return FluidWeatherBackupSource.sanitizeProviderId(trimmed) ?: "unknown"
  }

  private inline fun <T> safeRead(block: () -> T): T? = try {
    block()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  }
}
