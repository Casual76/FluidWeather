package dev.pampa.fluidweather.feature.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Settings as SettingsIcon
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.cycle.AlertPolicy
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.ui.LocationRemedy
import dev.pampa.fluidweather.core.ui.rememberLocationAccess
import dev.pampa.fluidweather.core.ui.remedy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.descriptionRes
import dev.pampa.fluidweather.strings.labelRes
import kotlinx.coroutines.withContext

/** Tutto quello che la pagina delle notifiche tocca; lo costruisce :app dal suo grafo. */
class NotificationsDependencies(
  val settingsStore: NotificationSettingsStore,
  val ledgerStore: NotificationLedgerStore,
  val notifier: SystemNotifier,
  /** Dopo un cambio di impostazioni: il riepilogo va riprogrammato (o cancellato). */
  val onSettingsChanged: suspend () -> Unit,
  /** Un giro del ciclo in background adesso; ritorna la nota di diagnostica. */
  val runCycleNow: suspend () -> String,
)

/**
 * La categoria "Notifiche" delle impostazioni (fase 11): un interruttore per canale, l'ora del
 * riepilogo, il permesso di Android 13+, e i due tasti che rendono verificabile la promessa
 * della fase — "l'allerta arriva e rispetta le impostazioni" — senza aspettare un temporale.
 */
@Composable
fun NotificationsSettingsScreen(
  deps: NotificationsDependencies,
  onBack: () -> Unit,
  onOpenHealth: () -> Unit = {},
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val settings by deps.settingsStore.settings.collectAsState(initial = NotificationSettings())
  val ledger by deps.ledgerStore.ledger.collectAsState(initial = NotificationLedger())

  var permissionEpoch by remember { mutableIntStateOf(0) }
  val permissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { permissionEpoch++ }
  val permissionMissing = remember(permissionEpoch) {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
  }
  val location = rememberLocationAccess().remedy()
  var cycleNote by remember { mutableStateOf<String?>(null) }
  var running by remember { mutableStateOf(false) }
  var summaryTimeOpen by rememberSaveable { mutableStateOf(false) }

  fun openSystemNotificationSettings() {
    context.startActivity(
      Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )
  }

  fun setEnabled(kind: NotificationChannelKind, enabled: Boolean) {
    scope.launch {
      deps.settingsStore.setEnabled(kind, enabled)
      deps.onSettingsChanged()
    }
  }

  val systemSettingsLabel = stringResource(R.string.notif_system_settings)
  FluidScreen(
    title = stringResource(R.string.notif_title),
    onBack = onBack,
    toolbar = {
      button(
        id = "system_notifications",
        icon = FluidIcons.SettingsIcon,
        label = systemSettingsLabel,
        onClick = ::openSystemNotificationSettings,
      )
    },
  ) {
    if (permissionMissing || location != null) {
      item { FluidSectionHeader(title = stringResource(R.string.notif_permission)) }
      item {
        FluidListGroup {
          if (permissionMissing) {
            FluidListRow(
              title = stringResource(R.string.notif_permission_row),
              subtitle = stringResource(R.string.notif_permission_desc),
              labels = {
                FluidButton(
                  text = stringResource(R.string.common_grant),
                  style = FluidButtonStyle.Tinted,
                  onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                )
              },
            )
          }
          if (permissionMissing && location != null) FluidListDivider()
          if (location != null) LocationRemedyRow(location)
        }
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.notif_channels)) }
    item {
      FluidListGroup {
        NotificationChannelKind.entries.forEachIndexed { index, kind ->
          if (index > 0) FluidListDivider()
          FluidToggleRow(
            title = stringResource(kind.labelRes()),
            subtitle = stringResource(kind.descriptionRes()),
            checked = settings.enabled(kind),
            onCheckedChange = { setEnabled(kind, it) },
          )
          if (kind == NotificationChannelKind.OFFICIAL_ALERTS && settings.officialAlerts && ledger.officialAlertsUnverified) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.notif_official_unverified),
              subtitle = stringResource(R.string.notif_official_unverified_desc),
              leading = { FluidIcon(FluidIcons.Warning, contentDescription = null, size = 20.dp) },
            )
          }
          if (kind == NotificationChannelKind.DAILY_SUMMARY) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.notif_summary_time),
              subtitle = stringResource(R.string.notif_summary_time_desc),
              meta = TimeFormats.clock(settings.summaryHour, settings.summaryMinute),
              onClick = { summaryTimeOpen = true },
            )
          }
        }
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.notif_routine_moments),
          // Spento, l'interruttore dice perche' (TalkBack direbbe solo «disattivato»).
          subtitle = if (settings.precipitation) {
            stringResource(R.string.notif_routine_moments_desc)
          } else {
            stringResource(R.string.notif_routine_moments_needs, stringResource(R.string.channel_precipitation))
          },
          checked = settings.routineMoments,
          // I momenti sono avvisi del canale Precipitazioni: senza quello non fanno niente.
          enabled = settings.precipitation,
          onCheckedChange = { enabled ->
            scope.launch {
              deps.settingsStore.setRoutineMoments(enabled)
              deps.onSettingsChanged()
            }
          },
        )
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.notif_quiet_hours),
          subtitle = stringResource(
            R.string.notif_quiet_hours_desc,
            TimeFormats.clock(settings.quietStartHour, 0),
            TimeFormats.clock(settings.quietEndHour, 0),
          ),
          checked = settings.quietHoursEnabled,
          onCheckedChange = { enabled ->
            scope.launch {
              deps.settingsStore.setQuietHours(enabled, settings.quietStartHour, settings.quietEndHour)
              deps.onSettingsChanged()
            }
          },
        )
        AnimatedVisibility(
          visible = settings.quietHoursEnabled,
          enter = if (LocalFluidMotionPolicy.current.reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
          exit = if (LocalFluidMotionPolicy.current.reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
        ) {
          Column {
            FluidListDivider()
            QuietHoursSelects(
              startHour = settings.quietStartHour,
              endHour = settings.quietEndHour,
              onChange = { start, end ->
                scope.launch {
                  deps.settingsStore.setQuietHours(true, start, end)
                  deps.onSettingsChanged()
                }
              },
            )
          }
        }
        FluidListDivider()
        DailyBudgetSelect(
          selected = settings.dailyOrdinaryBudget,
          onSelect = { budget ->
            scope.launch {
              deps.settingsStore.setDailyOrdinaryBudget(budget)
              deps.onSettingsChanged()
            }
          },
        )
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.notif_test_title)) }
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.notif_test),
          subtitle = stringResource(R.string.notif_test_desc),
          badge = {
            // Le parole si leggono qui, nel composable: il click non e' un contesto composable.
            val testTitle = stringResource(R.string.notif_test_notification_title)
            val testText = stringResource(R.string.notif_test_notification_text)
            val testBigText = stringResource(R.string.notif_test_notification_big)
            FluidButton(
              text = stringResource(R.string.notif_test_button),
              style = FluidButtonStyle.Tinted,
              onClick = {
                deps.notifier.post(
                  AppNotification(
                    channel = NotificationChannelKind.NOWCAST_ALERT,
                    id = AlertPolicy.NOWCAST_ID + 1,
                    title = testTitle,
                    text = testText,
                    bigText = testBigText,
                  ),
                )
              },
            )
          },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.notif_run_cycle),
          subtitle = cycleNote ?: ledger.lastCycleNote ?: stringResource(R.string.notif_no_cycle),
          badge = {
            FluidButton(
              text = if (running) "..." else stringResource(R.string.common_go),
              style = FluidButtonStyle.Tinted,
              enabled = !running,
              onClick = {
                running = true
                scope.launch {
                  try {
                    // Il ciclo fa rete, disco e DataStore: lanciato sullo scope della
                    // composizione girava sul Main, e la schermata restava ferma finche' non
                    // finiva (secondi, con la rete lenta).
                    cycleNote = runCatching { withContext(Dispatchers.Default) { deps.runCycleNow() } }
                      .getOrElse { context.getString(R.string.common_error, it.message ?: "") }
                  } finally {
                    running = false
                  }
                }
              },
            )
          },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.notif_health_title),
          subtitle = stringResource(R.string.notif_health_desc),
          onClick = onOpenHealth,
        )
        FluidListDivider()
        FluidListRow(
          title = systemSettingsLabel,
          subtitle = stringResource(R.string.notif_system_settings_desc),
          onClick = ::openSystemNotificationSettings,
        )
      }
    }
  }

  FluidTimePickerSheet(
    visible = summaryTimeOpen,
    title = stringResource(R.string.notif_summary_time),
    initialHour = settings.summaryHour,
    initialMinute = settings.summaryMinute,
    onDismissRequest = { summaryTimeOpen = false },
    onConfirm = { hour, minute ->
      scope.launch {
        deps.settingsStore.setSummaryTime(hour, minute)
        deps.onSettingsChanged()
      }
    },
  )
}

/**
 * Che cosa manca alla posizione, col suo rimedio: la stessa riga in Notifiche, Diagnostica e Precisione. Il tasto sta
 * sotto: accanto, col testo doppio, stringerebbe la spiegazione a poche lettere per riga.
 */
@Composable
internal fun LocationRemedyRow(remedy: LocationRemedy) = Column {
  FluidListRow(title = remedy.title, subtitle = remedy.text)
  FluidButton(
    text = remedy.action,
    style = FluidButtonStyle.Tinted,
    onClick = remedy.fix,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
  )
}

/** I tetti proposti per gli avvisi ordinari al giorno; 0 vuol dire nessun limite. */
private val DAILY_BUDGET_CHOICES = listOf(1, 2, 3, 5, 0)

/**
 * Il budget giornaliero degli avvisi ordinari (Ondata 2b): un [FluidSelect] come le unita', con il
 * valore scritto per intero ("2 al giorno", "Nessun limite") invece di un numero da indovinare.
 */
@Composable
private fun DailyBudgetSelect(selected: Int, onSelect: (Int) -> Unit) {
  val resources = LocalContext.current.resources
  val unlimited = stringResource(R.string.notif_daily_budget_unlimited)
  // Un valore fuori elenco (da un ripristino o da un'altra versione) si mostra com'e', non come il default.
  val choices = if (selected in DAILY_BUDGET_CHOICES) {
    DAILY_BUDGET_CHOICES
  } else {
    (DAILY_BUDGET_CHOICES.filter { it > 0 } + selected).sorted() + 0
  }
  val options = choices.map { value ->
    FluidSelectOption(
      value = value,
      label = if (value == 0) unlimited else resources.getQuantityString(R.plurals.notif_daily_budget_count, value, value),
    )
  }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    FluidSelect(
      options = options,
      selected = selected,
      onSelect = onSelect,
      label = stringResource(R.string.notif_daily_budget),
      modifier = Modifier.fillMaxWidth(),
    )
    FluidSectionFootnote(text = stringResource(R.string.notif_daily_budget_desc))
  }
}

/** Le ore della fascia silenziosa: due [FluidSelect] a ore intere, quelle che il modello conserva. */
@Composable
private fun QuietHoursSelects(startHour: Int, endHour: Int, onChange: (start: Int, end: Int) -> Unit) {
  val hours = remember { (0..23).toList() }
  val options = hours.map { hour -> FluidSelectOption(value = hour, label = TimeFormats.clock(hour, 0)) }
  // Inizio uguale alla fine vuol dire fascia spenta (`NotificationSettings.isQuietHour`): non si offre.
  // Un valore gia' salvato cosi' (ripristino, altra versione) resta selezionabile per poterlo correggere.
  val startOptions = options.filter { it.value != endHour || it.value == startHour }
  val endOptions = options.filter { it.value != startHour || it.value == endHour }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    FluidSelect(
      options = startOptions,
      selected = startHour.coerceIn(0, 23),
      onSelect = { onChange(it, endHour) },
      label = stringResource(R.string.notif_quiet_start),
      modifier = Modifier.fillMaxWidth(),
    )
    FluidSelect(
      options = endOptions,
      selected = endHour.coerceIn(0, 23),
      onSelect = { onChange(startHour, it) },
      label = stringResource(R.string.notif_quiet_end),
      modifier = Modifier.fillMaxWidth(),
    )
  }
}
