package dev.pampa.fluidweather.feature.settings

import dev.antigravity.fluidengine.foundation.SyncStatus
import kotlinx.coroutines.flow.StateFlow

/** Stato ad alto livello della sincronizzazione multi-dispositivo E2E su Account Pampa. */
enum class SyncUiMode {
  NoStore,
  StoreTooOld,
  SignedOut,
  NoE2e,
  Locked,
  /** Client pronto su R35, in attesa che Pampa Store conceda l'ambito `sync.data` (`FW-01` R36). */
  PendingStoreGrant,
  Active,
}

/** Stato osservabile dalla UI delle Impostazioni (`DataPrivacyScreen` / `SettingsScreen`). */
data class SyncUiState(
  val mode: SyncUiMode = SyncUiMode.NoStore,
  val accountId: String? = null,
  val status: SyncStatus = SyncStatus(),
  val pendingChanges: Int = 0,
  val lastSyncedMillis: Long? = null,
)

/** Contratto disaccoppiato fra `:feature-settings` e `FluidWeatherSyncService` in `:app`. */
interface SyncUiController {
  val state: StateFlow<SyncUiState>
  suspend fun syncNow(expectedAccountId: String? = null)
}
