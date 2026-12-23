package dev.pampa.fluidweather.feature.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSize
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.data.CrashLog
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.ManualBurst
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.sensor.ActivityRecognizer
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.ManualBurstController
import dev.pampa.fluidweather.core.sensor.SamplingHealth
import dev.pampa.fluidweather.core.sensor.SamplingScheduler
import dev.pampa.fluidweather.core.ui.LocalLocationFacts
import dev.pampa.fluidweather.core.ui.LocationRemedy
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.rememberBackgroundAccess
import dev.pampa.fluidweather.core.ui.rememberLocationAccess
import dev.pampa.fluidweather.core.ui.remedy
import dev.pampa.fluidweather.core.weather.FusionCoordinator
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.WeatherRound
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.assistant.aiDiagnosticsSection
import dev.pampa.fluidweather.feature.assistant.rememberAiDiagnostics
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.features.FeatureExtractor
import dev.pampa.fluidweather.nowcast.tide.TideSource
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastModel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.featureLabelRes
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.shortLabelRes
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

private val DiagHealthActiveColor = Color(0xFF2E9A57)
private val DiagHealthPausedColor = Color(0xFFD9822B)

/** Tutto quello che la diagnostica tocca; lo costruisce :app dal suo grafo. */
class DiagnosticsDependencies(
  val barometer: Barometer,
  val settingsStore: SamplingSettingsStore,
  val repository: PressureRepository,
  val burstController: ManualBurstController,
  val scheduler: SamplingScheduler,
  /** Il cane da guardia: la sola pagina da cui si vede se il campionamento e' ancora vivo. */
  val samplingHealth: SamplingHealth,
  val activityRecognizer: ActivityRecognizer,
  /** Gli stadi 1-5 in un punto solo: e' da li' che esce anche il segnale pulito di questa pagina. */
  val nowcast: NowcastUseCase,
  val fusionCoordinator: FusionCoordinator,
  val locationProvider: LocationProvider,
  /** La sezione dell'assistente (fase 19): ultime richieste, token, quote. */
  val assistant: AiAssistant,
  /** Il quaderno degli errori (1.0.3): quello che l'app ha da raccontare quando e' caduta. */
  val crashLog: CrashLog,
  /** L'ultima posizione, il posto dell'ultimo giro in background e il nome delle localita' salvate. */
  val lastFixStore: LastFixStore,
  val ledgerStore: NotificationLedgerStore,
  val savedLocations: SavedLocationsRepository,
)

/**
 * La verifica di campo della fase 1: il segnale grezzo cosi' com'e', la modalita' di
 * campionamento, la raffica manuale. Crescera' con la pipeline (segnale pulito, stadi, bias);
 * per ora deve dimostrare una cosa sola: il telefono registra pressione e la si vede.
 */
@Composable
fun DiagnosticsScreen(deps: DiagnosticsDependencies, onBack: () -> Unit, onOpenHaptics: () -> Unit) {
  val aiDiagnostics = rememberAiDiagnostics(deps.assistant)
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  val settings by deps.settingsStore.settings.collectAsState(initial = SamplingSettings())
  val samples by remember { deps.repository.latest(20) }.collectAsState(initial = emptyList())
  val sampleCount by remember { deps.repository.count() }.collectAsState(initial = 0L)
  val live by remember { deps.barometer.readings() }.collectAsState(initial = null)
  val burst by deps.burstController.progress.collectAsState()
  val crashes by deps.crashLog.records.collectAsState()

  // La raffica che arriva in fondo si sente: e' l'unico modo di accorgersene senza guardare.
  val haptics = rememberFluidHaptics()
  var burstWasRunning by remember { mutableStateOf(false) }
  LaunchedEffect(burst) {
    if (burst != null) {
      burstWasRunning = true
    } else if (burstWasRunning) {
      burstWasRunning = false
      haptics.play(FluidHapticEvent.Success)
    }
  }

  // Il segnale pulito si ricalcola quando l'archivio cresce: 12 ore di storia negli stadi 1-2.
  val cleaning by produceState<CleaningResult?>(initialValue = null, sampleCount) {
    value = withContext(Dispatchers.Default) {
      // Lo stesso segnale del verdetto, non un terzo diverso da tutti gli altri.
      deps.nowcast.clean(System.currentTimeMillis() - 24 * 60 * 60_000L)
    }
  }

  // I permessi non hanno un flow: il contatore forza la rivalutazione dopo ogni risposta.
  var permissionEpoch by remember { mutableIntStateOf(0) }
  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions(),
  ) {
    permissionEpoch++
  }
  val missingPermissions = remember(permissionEpoch) {
    buildList {
      if (!deps.activityRecognizer.hasPermission()) add(Manifest.permission.ACTIVITY_RECOGNITION)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        android.content.pm.PackageManager.PERMISSION_GRANTED
      ) {
        add(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }

  var confirmClearCrashes by remember { mutableStateOf(false) }
  val checkNowLabel = stringResource(R.string.diag_health_check)
  val hapticsLabel = stringResource(R.string.hapt_title)

  FluidScreen(
    title = stringResource(R.string.diag_title),
    onBack = onBack,
    toolbar = {
      button(
        id = "refresh_health",
        icon = FluidIcons.Refresh,
        label = checkNowLabel,
        onClick = { scope.launch { deps.samplingHealth.check() } },
      )
      button(
        id = "open_haptics",
        icon = FluidIcons.Tune,
        label = hapticsLabel,
        onClick = onOpenHaptics,
      )
    },
  ) {
    item { FluidSectionHeader(title = stringResource(R.string.diag_sensor)) }
    item {
      FluidListGroup {
        if (deps.barometer.isAvailable) {
          FluidListRow(
            title = stringResource(R.string.diag_raw_pressure),
            subtitle = deps.barometer.sensorName ?: stringResource(R.string.common_barometer),
            meta = live?.let { String.format(Locale.getDefault(), "%.2f hPa", it.pressureHpa) } ?: "—",
          )
        } else {
          FluidListRow(
            title = stringResource(R.string.diag_no_barometer),
            subtitle = stringResource(R.string.diag_no_barometer_desc),
          )
        }
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.diag_samples),
          subtitle = stringResource(R.string.diag_samples_desc),
          meta = sampleCount.toString(),
        )
      }
    }

    // Il cane da guardia del campionamento.
    //
    // E' la pagina che risponde alla domanda "perche' la barra e' ferma a zero": se il lavoro
    // programmato non c'e' piu' o l'archivio non riceve niente da giorni, il nowcast non ha
    // materia prima, e per anni l'unico modo di accorgersene era cancellare i dati dell'app.
    item { FluidSectionHeader(title = stringResource(R.string.diag_health_title)) }
    item {
      val health by deps.samplingHealth.last.collectAsState()
      LaunchedEffect(Unit) { deps.samplingHealth.check() }
      FluidListGroup {
        val report = health
        FluidListRow(
          title = stringResource(R.string.diag_health_scheduled),
          subtitle = when {
            report?.failure != null -> stringResource(R.string.diag_health_failed, report.failure.orEmpty())
            report?.scheduled == true -> stringResource(R.string.diag_health_scheduled_on)
            report != null -> stringResource(R.string.diag_health_scheduled_off)
            else -> stringResource(R.string.common_loading)
          },
          badge = {
            when {
              report?.failure != null -> FluidGlassBadge(
                text = stringResource(R.string.diag_health_error),
                color = MaterialTheme.colorScheme.error,
              )
              report?.scheduled == true -> FluidGlassBadge(
                text = stringResource(R.string.diag_health_active),
                color = DiagHealthActiveColor,
              )
              report != null -> FluidGlassBadge(
                text = stringResource(R.string.diag_health_paused),
                color = DiagHealthPausedColor,
              )
            }
          },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.diag_health_last_sample),
          subtitle = when {
            report?.silent == true -> stringResource(R.string.diag_health_silent)
            report?.lastSampleAtMillis == null -> stringResource(R.string.diag_health_never)
            else -> stringResource(R.string.diag_samples_desc)
          },
          meta = report?.lastSampleAtMillis?.let { TimeFormats.dayTime(it, ZoneId.systemDefault()) } ?: "—",
        )
        FluidListDivider()
        // Il pezzo che mancava per leggere il baco dei due Samsung (2026-09-26): lo scheduler
        // diceva "armato", l'archivio taceva, e nessuno vedeva cosa il sistema stesse negando.
        val access = rememberBackgroundAccess()
        FluidListRow(
          title = stringResource(R.string.diag_bg_title),
          subtitle = stringResource(
            R.string.diag_bg_desc,
            stringResource(if (access.unrestrictedBattery) R.string.diag_bg_unrestricted else R.string.diag_bg_optimized),
            stringResource(if (access.backgroundRestricted) R.string.diag_yes else R.string.diag_no),
            access.standbyBucketName,
          ),
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.diag_health_check),
          subtitle = stringResource(R.string.diag_health_check_desc),
          badge = {
            FluidButton(
              text = stringResource(R.string.common_start),
              style = FluidButtonStyle.Plain,
              size = FluidButtonSize.Small,
              onClick = { scope.launch { deps.samplingHealth.check() } },
            )
          },
        )
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.diag_location_title)) }
    item { LocationDiagnostics(deps) }

    item { FluidSectionHeader(title = stringResource(R.string.diag_verdict_title)) }
    item {
      FluidListGroup {
        val verdict: NowcastVerdict? = cleaning?.let { result ->
          FeatureExtractor.extract(result, context = null, normalHpa = null, nowMillis = System.currentTimeMillis())
            ?.let { NowcastModel.trained().verdict(it) }
        }
        if (verdict == null) {
          FluidListRow(
            title = stringResource(R.string.diag_waiting_history),
            subtitle = stringResource(R.string.diag_waiting_history_desc),
          )
        } else {
          FluidListRow(
            title = stringResource(R.string.pressure_level),
            subtitle = when (verdict.level) {
              AlertLevel.QUIETE -> stringResource(R.string.diag_level_quiet)
              AlertLevel.SORVEGLIANZA -> stringResource(R.string.diag_level_watch)
              AlertLevel.ALLERTA -> stringResource(R.string.diag_level_alert)
            },
            meta = stringResource(verdict.level.labelRes()).lowercase(),
          )
          verdict.windows.forEach { window ->
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.diag_rain_window, window.window),
              subtitle = window.topFactors.map { factor ->
                "${stringResource(featureLabelRes(factor.name))} ${if (factor.contribution > 0) "+" else "−"}"
              }.joinToString(" · ").ifEmpty { stringResource(R.string.diag_no_factors) },
              meta = String.format(
                Locale.getDefault(),
                "%.0f%% (%.0f-%.0f)",
                window.probability * 100,
                window.probabilityLow * 100,
                window.probabilityHigh * 100,
              ),
            )
          }
        }
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.diag_clean_title)) }
    item {
      FluidListGroup {
        val latest = cleaning?.latest
        if (latest == null) {
          FluidListRow(
            title = stringResource(R.string.diag_waiting_data),
            subtitle = stringResource(R.string.diag_waiting_data_desc),
          )
        } else {
          FluidListRow(
            title = stringResource(R.string.diag_level_msl),
            subtitle = stringResource(if (cleaning?.altitudeKnown == false) R.string.tile_pressure_sea_unsure else R.string.diag_level_msl_desc),
            meta = String.format(
              Locale.getDefault(),
              "%.2f ± %.2f hPa",
              latest.levelHpa,
              latest.levelSigmaHpa,
            ),
          )
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.pressure_trend),
            subtitle = stringResource(R.string.diag_trend_desc),
            meta = String.format(
              Locale.getDefault(),
              "%+.2f ± %.2f hPa/h",
              latest.trendHpaPerHour,
              latest.trendSigmaHpaPerHour,
            ),
          )
        }
        val result = cleaning
        if (result != null) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.pressure_tide),
            subtitle = when (result.tide.source) {
              TideSource.NONE -> stringResource(R.string.diag_tide_none)
              TideSource.CLIMATOLOGICAL -> stringResource(
                R.string.diag_tide_prior,
                String.format(Locale.getDefault(), "%.2f", result.tide.s1AmplitudeHpa),
                String.format(Locale.getDefault(), "%.2f", result.tide.s2AmplitudeHpa),
              )
              TideSource.FITTED -> stringResource(
                R.string.diag_tide_fitted,
                String.format(Locale.getDefault(), "%.2f", result.tide.s1AmplitudeHpa),
                String.format(Locale.getDefault(), "%.2f", result.tide.s2AmplitudeHpa),
              )
            },
            meta = if (result.tide.source == TideSource.NONE) {
              "—"
            } else {
              stringResource(R.string.diag_tide_now, String.format(Locale.getDefault(), "%+.2f", result.tide.tideAtLatestHpa))
            },
          )
          val counts = result.rejectionCounts()
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.diag_rejections),
            subtitle = if (counts.isEmpty()) {
              stringResource(R.string.diag_no_rejections)
            } else {
              counts.entries.map { (reason, count) -> "${stringResource(reason.shortLabelRes())}: $count" }.joinToString(" · ")
            },
            meta = stringResource(R.string.diag_kept, result.cleaned.size),
          )
        }
      }
    }

    if (missingPermissions.isNotEmpty()) {
      item {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.diag_grant_permissions),
            subtitle = stringResource(R.string.diag_grant_permissions_desc),
            onClick = { permissionLauncher.launch(missingPermissions.toTypedArray()) },
          )
        }
      }
    }

    if (crashes.isNotEmpty()) {
      item { FluidSectionHeader(title = stringResource(R.string.diag_errors), detail = stringResource(R.string.diag_errors_desc)) }
      item {
        FluidListGroup {
          crashes.forEachIndexed { index, crash ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = crash.summary,
              subtitle = crash.stackTrace.lines().firstOrNull { it.trimStart().startsWith("at dev.pampa") }?.trim()
                ?: crash.stackTrace.lines().getOrNull(1)?.trim().orEmpty(),
              meta = "${crash.time} · ${crash.label}",
              badge = {
                FluidButton(
                  text = stringResource(R.string.diag_errors_copy),
                  style = FluidButtonStyle.Tinted,
                  size = FluidButtonSize.Small,
                  onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    val text = listOf(
                      "${crash.time} · ${crash.label}",
                      crash.summary,
                      crash.stackTrace,
                    ).joinToString(separator = System.lineSeparator())
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("FluidWeather", text))
                  },
                )
              },
            )
          }
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.diag_errors_clear),
            subtitle = stringResource(R.string.diag_errors_clear_desc),
            onClick = { confirmClearCrashes = true },
          )
        }
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.diag_tools)) }
    item {
      TutorialSlot(screen = TutorialScreen.DIAGNOSTICS)
      FluidListGroup(modifier = Modifier.fluidTutorialAnchor("diagnostics_tools")) {
        val burstProgress = burst
        if (burstProgress == null) {
          FluidListRow(
            title = stringResource(R.string.diag_manual_burst),
            subtitle = stringResource(R.string.diag_manual_burst_desc, ManualBurst.DURATION_SECONDS / 60, ManualBurst.HZ),
            badge = {
              FluidButton(
                text = stringResource(R.string.common_start),
                style = FluidButtonStyle.Tinted,
                onClick = { deps.burstController.start() },
              )
            },
          )
        } else {
          FluidListRow(
            title = stringResource(R.string.diag_burst_running),
            subtitle = stringResource(R.string.diag_burst_progress, burstProgress.completedSeconds, burstProgress.totalSeconds),
            badge = {
              FluidButton(
                text = stringResource(R.string.common_cancel),
                style = FluidButtonStyle.Plain,
                onClick = { deps.burstController.cancel() },
              )
            },
          )
        }
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.hapt_title),
          subtitle = stringResource(R.string.hapt_subtitle),
          onClick = onOpenHaptics,
        )
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.diag_providers_title)) }
    item {
      var fetching by remember { androidx.compose.runtime.mutableStateOf(false) }
      var round by remember { androidx.compose.runtime.mutableStateOf<WeatherRound?>(null) }
      var roundFailed by remember { androidx.compose.runtime.mutableStateOf(false) }
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.diag_query),
          subtitle = stringResource(R.string.diag_query_desc),
          badge = {
            FluidButton(
              text = if (fetching) "..." else stringResource(R.string.common_go),
              style = FluidButtonStyle.Tinted,
              enabled = !fetching,
              onClick = {
                fetching = true
                roundFailed = false
                scope.launch {
                  try {
                    val here = deps.locationProvider.snapshot()
                    if (here == null) {
                      roundFailed = true
                      round = null
                    } else {
                      // Una domanda al volo dalla diagnostica: si interrogano i provider e si mostra,
                      // ma non si semina niente da giudicare (non e' un giro del ciclo).
                      round = deps.fusionCoordinator.refresh(here.latitude, here.longitude, registerPredictions = false)
                    }
                  } finally {
                    fetching = false
                  }
                }
              },
            )
          },
        )
        if (roundFailed) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.diag_no_position),
            subtitle = stringResource(R.string.diag_no_position_desc),
          )
        }
        val result = round
        if (result != null) {
          result.fetches.forEach { fetch ->
            FluidListDivider()
            val weight = result.fused.providerWeights[fetch.descriptor.id]
            FluidListRow(
              title = fetch.descriptor.label,
              subtitle = stringResource(fetch.descriptor.whyRes),
              meta = when {
                fetch.bundle != null && weight != null ->
                  stringResource(R.string.diag_hours_weight, fetch.bundle!!.hourly.size, (weight * 100).toInt())
                fetch.bundle != null -> pluralStringResource(R.plurals.common_hours_count, fetch.bundle!!.hourly.size, fetch.bundle!!.hourly.size)
                else -> fetch.error ?: stringResource(R.string.common_error_short)
              },
            )
          }
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.diag_fused),
            subtitle = stringResource(R.string.diag_fused_desc),
            meta = pluralStringResource(R.plurals.common_hours_count, result.fused.hours.size, result.fused.hours.size),
          )
        }
      }
    }

    if (samples.isNotEmpty()) {
      item { FluidSectionHeader(title = stringResource(R.string.diag_last_readings)) }
      item {
        FluidListGroup {
          samples.forEachIndexed { index, sample ->
            if (index > 0) FluidListDivider()
            SampleRow(sample)
          }
        }
      }
    }

    aiDiagnosticsSection(aiDiagnostics)
  }

  FluidConfirmationDialog(
    visible = confirmClearCrashes && crashes.isNotEmpty(),
    onDismissRequest = { confirmClearCrashes = false },
    title = stringResource(R.string.diag_errors_clear_confirm),
    actions = listOf(
      FluidAlertAction(
        label = stringResource(R.string.diag_errors_clear),
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = { deps.crashLog.clear() },
      ),
    ),
  )
}

@Composable
private fun SampleRow(sample: PressureSample) {
  FluidListRow(
    title = String.format(Locale.getDefault(), "%.2f hPa", sample.pressureHpa),
    subtitle = buildString {
      append(stringResource(sample.source.labelRes()))
      sample.altitudeMeters?.let { append(stringResource(R.string.diag_meters_suffix, it.toInt())) }
      if (sample.activity != dev.pampa.fluidweather.core.model.ActivityKind.UNKNOWN) {
        append(" · ${sample.activity.name.lowercase()}")
      }
    },
    meta = TimeFormats.timeWithSeconds(sample.timestampMillis, ZoneId.systemDefault()),
  )
}

/** Dove l'app crede di essere: il permesso, l'eta' dell'ultima posizione e il posto dell'ultimo giro. */
@Composable
private fun LocationDiagnostics(deps: DiagnosticsDependencies) {
  val location = rememberLocationAccess()
  val fix by deps.lastFixStore.fixes.collectAsState(initial = null)
  val ledger by deps.ledgerStore.ledger.collectAsState(initial = NotificationLedger())
  val places by deps.savedLocations.places.collectAsState(initial = emptyList())
  FluidListGroup {
    val remedy = location.remedy()
    if (remedy != null) {
      LocationRemedyRow(remedy)
    } else {
      FluidListRow(title = stringResource(R.string.location_always_on), subtitle = stringResource(R.string.location_always_on_desc))
    }
    // Quella precisa serve alla quota, cioe' al barometro.
    if (location.access.granted && !location.access.precise && LocalLocationFacts.current.barometer) {
      FluidListDivider()
      LocationRemedyRow(
        LocationRemedy(
          stringResource(R.string.location_approximate), stringResource(R.string.location_approximate_desc),
          stringResource(R.string.onb_use_precise), location::requestPrecise,
        ),
      )
    }
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.diag_last_fix),
      subtitle = stringResource(R.string.diag_last_fix_desc),
      meta = fix?.let { ago(it.fixedAtMillis) } ?: "—",
    )
    FluidListDivider()
    val key = ledger.lastCyclePlaceKey
    FluidListRow(
      title = stringResource(R.string.diag_cycle_place),
      subtitle = when {
        ledger.lastCycleAtMillis == null -> stringResource(R.string.notif_no_cycle)
        key == NotificationLedger.NO_PLACE -> stringResource(R.string.diag_cycle_place_none)
        key == WeatherSnapshot.GPS_KEY -> stringResource(R.string.diag_cycle_place_here)
        else -> places.firstOrNull { WeatherSnapshot.keyFor(it.id) == key }
          ?.let { stringResource(R.string.diag_cycle_place_saved, it.name) } ?: "—"
      },
      meta = ledger.lastCycleAtMillis?.let { TimeFormats.dayTime(it, ZoneId.systemDefault()) } ?: "—",
    )
  }
}

@Composable
private fun ago(atMillis: Long): String {
  val minutes = ((System.currentTimeMillis() - atMillis) / 60_000L).coerceAtLeast(0).toInt()
  return when {
    minutes < 120 -> stringResource(R.string.diag_minutes_ago, minutes)
    minutes < 48 * 60 -> stringResource(R.string.diag_hours_ago, minutes / 60)
    else -> TimeFormats.dayTime(atMillis, ZoneId.systemDefault())
  }
}
