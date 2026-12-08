package dev.pampa.fluidweather.feature.settings

import android.content.Context
import dev.antigravity.fluidengine.account.BackupInfo
import dev.pampa.fluidweather.strings.R
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Stato effettivo del backup cifrato E2E su Account Pampa, mai mascherato da «Pronto» in attesa o errore. */
sealed interface BackupUiStatus {
  data object Loading : BackupUiStatus
  data object NoStore : BackupUiStatus
  data object StoreTooOld : BackupUiStatus
  data object SignedOut : BackupUiStatus
  data object NoE2e : BackupUiStatus
  data object Locked : BackupUiStatus
  data object Offline : BackupUiStatus
  data object Unavailable : BackupUiStatus
  data class Available(
    val accountId: String,
    val latest: BackupInfo?,
    val count: Int,
  ) : BackupUiStatus
}

/** Coppia account + backup mostrata nel dialogo di conferma per impedire ripristini su un altro account. */
data class BackupRestoreRequest(
  val accountId: String,
  val backup: BackupInfo,
)

/** Esito esplicito di un'azione utente di backup o ripristino. */
sealed interface BackupActionResult {
  data class Uploaded(val n: Long) : BackupActionResult
  data object Unchanged : BackupActionResult
  data class Restored(val n: Long) : BackupActionResult
  data object Offline : BackupActionResult
  data object Locked : BackupActionResult
  data object NeedsDoor : BackupActionResult
  data object NoE2e : BackupActionResult
  data object SignedOut : BackupActionResult
  data object Failed : BackupActionResult
}

/** Contratto disaccoppiato fra `:feature-settings` e `PampaBackupService` in `:app`. */
interface BackupUiController {
  suspend fun loadStatus(): BackupUiStatus
  suspend fun backupNow(expectedAccountId: String? = null): BackupActionResult
  suspend fun restore(expectedAccountId: String, backup: BackupInfo): BackupActionResult
}

internal fun formatBackupDate(createdAtMillis: Long): String {
  if (createdAtMillis <= 0L) return "—"
  return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault())
    .format(Date(createdAtMillis))
}

internal fun backupResultText(context: Context, result: BackupActionResult): String = when (result) {
  is BackupActionResult.Uploaded -> context.getString(R.string.data_backup_result_uploaded)
  BackupActionResult.Unchanged -> context.getString(R.string.data_backup_result_unchanged)
  is BackupActionResult.Restored -> context.getString(R.string.data_backup_result_restored)
  BackupActionResult.Offline -> context.getString(R.string.data_backup_result_offline)
  BackupActionResult.Locked, BackupActionResult.NeedsDoor -> context.getString(R.string.data_backup_result_locked)
  BackupActionResult.NoE2e -> context.getString(R.string.data_backup_result_no_e2e)
  BackupActionResult.SignedOut -> context.getString(R.string.data_backup_result_signed_out)
  BackupActionResult.Failed -> context.getString(R.string.data_backup_result_failed)
}
