package dev.pampa.fluidweather.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.ui.PampaAccountRow
import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.lab.FluidLabRow
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidSyncIndicator
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.strings.R

/**
 * L'indice delle impostazioni (fase 15): ogni categoria e' una schermata separata, come vuole
 * il piano — Motore e accuratezza · Provider e chiavi · Notifiche · Aspetto · Diagnostica
 * barometro · Dati e privacy · Informazioni e aggiornamento. Unita' (fase 17) sta con Aspetto.
 */
@Composable
fun SettingsScreen(
  onBack: () -> Unit,
  onOpenEngine: () -> Unit,
  onOpenProviders: () -> Unit,
  onOpenAi: () -> Unit,
  onOpenNotifications: () -> Unit,
  onOpenAppearance: () -> Unit,
  onOpenWidget: () -> Unit,
  onOpenUnits: () -> Unit,
  onOpenDiagnostics: () -> Unit,
  onOpenData: () -> Unit,
  onOpenAbout: () -> Unit,
  onOpenRoutines: () -> Unit,
  sync: SyncUiController? = null,
  lab: FluidLab? = null,
  onOpenLab: (() -> Unit)? = null,
  /**
   * Ondata 2c-3 · La sezione «Impostazioni rapide»: la scheda che propone il riquadro dell'app (`FluidQuickTileCard`).
   * La passa `:app`, perche' il `TileService` sta in `feature-appwidget`; null = niente sezione.
   */
  quickSettings: (@Composable () -> Unit)? = null,
  watch: (@Composable () -> Unit)? = null,
  /** 2.2.1 · Le chiavi salvate non si aprono o si sono rovinate: la riga dei servizi lo dice. */
  providerKeysTrouble: Boolean = false,
) {
  val context = LocalContext.current
  val accountOpen = LocalPampaAccountOpen.current
  val accountState by remember(context) { PampaAccount.state(context) }.collectAsState()
  val currentAccountId = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  val syncState by (sync?.state?.collectAsState() ?: remember { mutableStateOf(SyncUiState()) })
  val showSyncBadge = accountOpen && currentAccountId != null &&
    syncState.mode == SyncUiMode.Active &&
    syncState.accountId == currentAccountId
  FluidScreen(title = stringResource(R.string.settings_title), onBack = onBack) {
    // Account chiuso: via il gruppo intero, non solo la riga, o resterebbe una scheda vuota.
    if (accountOpen) {
      item(key = "pampa_account") {
        FluidListGroup {
          PampaAccountRow()
        }
      }
    }
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.routines_title),
          subtitle = stringResource(R.string.routines_description),
          onClick = onOpenRoutines,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.engine_title),
          subtitle = stringResource(R.string.settings_engine_desc),
          onClick = onOpenEngine,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.prov_title),
          subtitle = stringResource(if (providerKeysTrouble) R.string.settings_providers_trouble else R.string.settings_providers_desc),
          onClick = onOpenProviders,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.ai_title),
          subtitle = stringResource(R.string.ai_settings_desc),
          onClick = onOpenAi,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.notif_title),
          subtitle = stringResource(R.string.settings_notifications_desc),
          onClick = onOpenNotifications,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.appear_title),
          subtitle = stringResource(R.string.settings_appearance_desc),
          onClick = onOpenAppearance,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_widget_title),
          subtitle = stringResource(R.string.settings_widget_desc),
          onClick = onOpenWidget,
        )
        watch?.invoke()
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.units_title),
          subtitle = stringResource(R.string.settings_units_desc),
          onClick = onOpenUnits,
        )
      }
    }
    if (quickSettings != null) {
      // Ondata 2c-3 · Il riquadro delle Impostazioni rapide si propone da qui, in una sezione sua: mai nella vetrina dei
      // widget (scelta di Alessio del 26/11/2026, engine F8.25b).
      item(key = "quick_settings_header") {
        FluidSectionHeader(title = stringResource(R.string.settings_quick_settings_header))
      }
      item(key = "quick_settings_card") {
        quickSettings()
      }
    }
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.diag_title),
          subtitle = stringResource(R.string.settings_diagnostics_desc),
          onClick = onOpenDiagnostics,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.data_title),
          subtitle = stringResource(R.string.settings_data_desc),
          badge = if (showSyncBadge) {
            { FluidSyncIndicator(status = syncState.status) }
          } else {
            null
          },
          onClick = onOpenData,
        )
        if (lab != null && onOpenLab != null) {
          FluidListDivider()
          FluidLabRow(lab = lab, onClick = onOpenLab)
        }
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_about),
          subtitle = stringResource(R.string.settings_about_desc),
          onClick = onOpenAbout,
        )
      }
    }
  }
}
