package dev.pampa.fluidweather.feature.settings

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.ui.PampaAccountAction
import dev.antigravity.fluidengine.account.ui.openPampaAccountAction
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSweepController
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.fluidSweepOrigin
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.foundation.SyncState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidSyncAction
import dev.antigravity.fluidengine.ui.theme.FluidSyncNotice
import dev.antigravity.fluidengine.ui.theme.noticeMessage
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.model.LearningCsv
import dev.pampa.fluidweather.core.model.PressureCsv
import dev.pampa.fluidweather.core.model.RainEventStore
import dev.pampa.fluidweather.core.model.RainVerificationCsv
import dev.pampa.fluidweather.core.model.VerificationStore
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.nowcast.features.FeatureExtractorV3
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.strings.R

/** Tutto quello che la categoria "Dati e privacy" tocca. */
class DataPrivacyDependencies(
  val pressureRepository: PressureRepository,
  val verificationStore: VerificationStore,
  val observations: ObservationRepository,
  /** I giudizi della classifica pioggia: si esportano come CSV. */
  val rainEventStore: RainEventStore,
  /** L'archivio da cui il telefono impara (verdetti, feature, esiti): si esporta come CSV. */
  val learningRepository: LearningRepository,
  /** Cancella TUTTO l'archivio locale: campioni, verifiche, storico, osservazioni, taratura, istantanee, ultima posizione, chiavi dei servizi. */
  val wipeAll: suspend () -> Unit,
  /** Backup cifrato E2E su Account Pampa (`sync.backup`); null solo nei test senza backup. */
  val backup: BackupUiController? = null,
  /** Sincronizzazione live multi-dispositivo (`engine-sync`); null solo nei test senza sync. */
  val sync: SyncUiController? = null,
  /** Pagina dei rapporti locali `engine-diagnostics` (zero rete); null nei test. */
  val onOpenAppDiagnostics: (() -> Unit)? = null,
  /** Se quest'app parla con l'orologio: solo allora la pagina dice che cosa gli manda. */
  val watch: Boolean = false,
)

/** «Consenti sempre» esiste da Android 10: prima la posizione concessa vale gia' ad app chiusa. */
internal fun locationWhenClosed(sdk: Int = Build.VERSION.SDK_INT): Int =
  if (sdk >= Build.VERSION_CODES.Q) R.string.data_privacy_location else R.string.data_privacy_location_old_android

/**
 * Dati e privacy (fase 15): cosa sta sul telefono (e che NIENTE sta altrove), l'esportazione
 * in CSV dell'archivio barometrico (il formato che il banco di prova rigioca), dei giudizi della
 * pioggia e dell'archivio da cui il telefono impara, e il tasto che cancella tutto, con la
 * conferma che una cancellazione merita.
 */
@Composable
fun DataPrivacyScreen(deps: DataPrivacyDependencies, onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val sampleCount by deps.pressureRepository.count().collectAsState(initial = 0L)
  var epoch by remember { mutableStateOf(0) }
  val verificationCount by produceState(initialValue = -1, epoch) {
    value = runCatching { deps.verificationStore.allVerifications(0L).size }.getOrDefault(0)
  }
  val observationCount by produceState(initialValue = -1, epoch) {
    value = runCatching { deps.observations.since(0L, Long.MAX_VALUE).size }.getOrDefault(0)
  }
  val accountOpen = LocalPampaAccountOpen.current
  val accountStateFlow = remember(context) { PampaAccount.state(context) }
  val accountState by accountStateFlow.collectAsState()
  val currentAccountKey = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  val lifecycleOwner = LocalLifecycleOwner.current
  var backupReloadEpoch by remember { mutableStateOf(0) }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        backupReloadEpoch++
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }
  // Ogni risultato di loadStatus() e' etichettato col `currentAccountKey` per cui e' stato caricato:
  // al cambio account A -> B (o uscita) lo stato torna sincronamente a Loading nello stesso frame,
  // senza mostrare ne' rendere cliccabili i pulsanti dell'account A prima del nuovo produceState.
  val loadedBackupStatus by produceState<Pair<String?, BackupUiStatus>>(
    initialValue = currentAccountKey to BackupUiStatus.Loading,
    deps.backup,
    accountState,
    backupReloadEpoch,
  ) {
    val controller = deps.backup
    if (controller == null) {
      value = currentAccountKey to BackupUiStatus.Unavailable
      return@produceState
    }
    value = currentAccountKey to BackupUiStatus.Loading
    val loaded = try {
      controller.loadStatus()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      BackupUiStatus.Unavailable
    }
    value = currentAccountKey to loaded
  }
  val backupStatus: BackupUiStatus = if (deps.backup == null) {
    BackupUiStatus.Unavailable
  } else if (loadedBackupStatus.first != currentAccountKey) {
    BackupUiStatus.Loading
  } else {
    when (val raw = loadedBackupStatus.second) {
      is BackupUiStatus.Available ->
        if (currentAccountKey != null && raw.accountId == currentAccountKey) raw else BackupUiStatus.Loading
      else -> raw
    }
  }
  var backupBusyAccountKey by remember { mutableStateOf<String?>(null) }
  var syncBusyAccountKey by remember { mutableStateOf<String?>(null) }
  // Ogni feedback e' legato all'accountKey che lo ha prodotto: sparisce istantaneamente nella stessa
  // ricomposizione di un cambio account (senza aspettare LaunchedEffect).
  var backupFeedback by remember { mutableStateOf<Pair<String?, String>?>(null) }
  var pendingRestore by remember { mutableStateOf<BackupRestoreRequest?>(null) }
  // Chiuso l'account la domanda si toglie: riaprendolo non deve tornare da sola.
  LaunchedEffect(accountOpen) { if (!accountOpen) pendingRestore = null }
  val sweep = rememberFluidSweepController()
  val backupBusy = backupBusyAccountKey != null && backupBusyAccountKey == currentAccountKey
  val syncBusy = syncBusyAccountKey != null && syncBusyAccountKey == currentAccountKey
  val syncStateFlow = deps.sync?.state
  val rawSyncState by (syncStateFlow?.collectAsState() ?: remember { mutableStateOf(SyncUiState()) })
  val effectiveSyncState = remember(rawSyncState, accountState, currentAccountKey) {
    when (accountState) {
      AccountState.NoStore -> SyncUiState(mode = SyncUiMode.NoStore)
      is AccountState.StoreTooOld -> SyncUiState(mode = SyncUiMode.StoreTooOld)
      AccountState.SignedOut -> SyncUiState(mode = SyncUiMode.SignedOut)
      is AccountState.SignedIn -> {
        if (rawSyncState.accountId == currentAccountKey) rawSyncState
        else SyncUiState(mode = SyncUiMode.Active, accountId = currentAccountKey)
      }
    }
  }
  val visibleBackupFeedback = backupFeedback?.takeIf { it.first == currentAccountKey }?.second

  LaunchedEffect(accountState) {
    backupBusyAccountKey = null
    syncBusyAccountKey = null
    backupFeedback = null
    pendingRestore = null
  }
  LaunchedEffect(backupStatus) {
    val current = backupStatus
    if (current !is BackupUiStatus.Available && current != BackupUiStatus.Loading) {
      backupFeedback = null
      pendingRestore = null
    } else if (current is BackupUiStatus.Available) {
      val pending = pendingRestore
      if (pending != null && pending.accountId != current.accountId) {
        pendingRestore = null
      }
    }
  }

  FluidSweepHost(controller = sweep, modifier = Modifier.fillMaxSize(), enablePageLean = true) {
    FluidScreen(title = stringResource(R.string.data_title), onBack = onBack) {
      item { FluidSectionHeader(title = stringResource(R.string.data_on_phone)) }
      item {
        FluidListGroup {
          FluidListRow(title = stringResource(R.string.data_readings), subtitle = stringResource(R.string.data_readings_desc), meta = sampleCount.toString())
          FluidListDivider()
          FluidListRow(title = stringResource(R.string.data_verifications), subtitle = stringResource(R.string.data_verifications_desc), meta = if (verificationCount < 0) "…" else verificationCount.toString())
          FluidListDivider()
          FluidListRow(title = stringResource(R.string.data_observations), subtitle = stringResource(R.string.data_observations_desc), meta = if (observationCount < 0) "…" else observationCount.toString())
          if (deps.onOpenAppDiagnostics != null) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.data_app_diagnostics_title),
              subtitle = stringResource(R.string.data_app_diagnostics_desc),
              onClick = deps.onOpenAppDiagnostics,
            )
          }
        }
      }
      item {
        val note = stringResource(R.string.data_privacy_note, stringResource(locationWhenClosed()))
        FluidSectionFootnote(
          text = if (accountOpen) "$note ${stringResource(R.string.data_privacy_note_account)}" else note,
        )
      }
      item {
        FluidSectionFootnote(
          text = stringResource(if (accountOpen) R.string.data_new_phone_note else R.string.data_new_phone_note_local),
        )
      }
      if (deps.watch) item {
        FluidSectionFootnote(text = stringResource(R.string.data_watch_note))
      }
      // Ondata 2c-4a · L'archivio corto delle ore passate (ieri contro oggi), attivo anche a Laboratorio spento: dichiarato.
      item {
        FluidSectionFootnote(text = stringResource(R.string.data_day_archive_note))
      }
      item {
        FluidSectionFootnote(text = stringResource(R.string.data_ai_note))
      }
      if (accountOpen && deps.sync != null) {
        val syncController = deps.sync
        val renderedAccountKey = currentAccountKey
        val isSyncingNow = syncBusy || effectiveSyncState.status.state == SyncState.SYNCING
        val triggerSync: () -> Unit = {
          val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
          // Lega il tap all'account effettivamente renderizzato: un tap su A non puo' mai avviare un sync su B.
          if (renderedAccountKey != null && liveKey == renderedAccountKey && !isSyncingNow) {
            syncBusyAccountKey = renderedAccountKey
            scope.launch {
              try {
                syncController.syncNow(expectedAccountId = renderedAccountKey)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                // Lo stato resta riflesso in `syncController.state`.
              } finally {
                if (syncBusyAccountKey == renderedAccountKey) {
                  syncBusyAccountKey = null
                }
              }
            }
          }
        }
        item { FluidSectionHeader(title = stringResource(R.string.data_sync_section)) }
        item {
          val syncMode = effectiveSyncState.mode
          val syncSubtitle = when (syncMode) {
            SyncUiMode.NoStore -> stringResource(R.string.data_sync_no_store)
            SyncUiMode.StoreTooOld -> stringResource(R.string.data_sync_store_too_old)
            SyncUiMode.SignedOut -> stringResource(R.string.data_sync_signed_out)
            SyncUiMode.NoE2e -> stringResource(R.string.data_sync_no_e2e)
            SyncUiMode.Locked -> stringResource(R.string.data_sync_locked)
            SyncUiMode.PendingStoreGrant -> stringResource(R.string.data_sync_pending_store)
            SyncUiMode.Active -> when {
              effectiveSyncState.pendingChanges > 0 ->
                stringResource(R.string.data_sync_active_pending, effectiveSyncState.pendingChanges)
              effectiveSyncState.lastSyncedMillis != null ->
                stringResource(R.string.data_sync_active_synced, formatBackupDate(effectiveSyncState.lastSyncedMillis))
              else -> stringResource(R.string.data_sync_active_never)
            }
          }
          val syncStoreAction = when (syncMode) {
            SyncUiMode.NoStore -> PampaAccountAction.DOWNLOAD_STORE
            SyncUiMode.StoreTooOld -> PampaAccountAction.UPDATE_STORE
            SyncUiMode.SignedOut -> PampaAccountAction.SIGN_IN
            else -> PampaAccountAction.OPEN_ACCOUNT
          }
          FluidListGroup {
            FluidListRow(
              title = stringResource(R.string.data_sync_title),
              subtitle = syncSubtitle,
              badge = if (syncMode == SyncUiMode.Active) {
                {
                  FluidSyncAction(
                    status = effectiveSyncState.status,
                    onRetry = triggerSync,
                  )
                }
              } else {
                null
              },
              onClick = if (syncMode == SyncUiMode.Active || syncMode == SyncUiMode.PendingStoreGrant) {
                null
              } else {
                { openPampaAccountAction(context, syncStoreAction) }
              },
            )
            if (syncMode == SyncUiMode.Active) {
              FluidListDivider()
              FluidListRow(
                title = stringResource(R.string.data_sync_now),
                subtitle = stringResource(R.string.data_sync_now_desc),
                badge = {
                  FluidButton(
                    text = if (isSyncingNow) "…" else stringResource(R.string.data_sync_now),
                    style = FluidButtonStyle.Tinted,
                    enabled = !isSyncingNow,
                    onClick = triggerSync,
                  )
                },
              )
            }
          }
        }
        if (effectiveSyncState.mode == SyncUiMode.Active && effectiveSyncState.status.noticeMessage() != null) {
          item {
            FluidSyncNotice(
              status = effectiveSyncState.status,
              onRetry = triggerSync,
            )
          }
        }
      }
      if (accountOpen) {
        item { FluidSectionHeader(title = stringResource(R.string.data_backup_section)) }
        item {
          val status = backupStatus
          val latestDate = (status as? BackupUiStatus.Available)?.latest?.createdAt?.let { formatBackupDate(it) }
          val backupSubtitle = visibleBackupFeedback ?: when (status) {
            BackupUiStatus.Loading -> stringResource(R.string.data_backup_loading)
            BackupUiStatus.NoStore -> stringResource(R.string.data_backup_no_store)
            BackupUiStatus.StoreTooOld -> stringResource(R.string.data_backup_store_too_old)
            BackupUiStatus.SignedOut -> stringResource(R.string.data_backup_signed_out)
            BackupUiStatus.NoE2e -> stringResource(R.string.data_backup_no_e2e)
            BackupUiStatus.Locked -> stringResource(R.string.data_backup_locked)
            BackupUiStatus.Offline -> stringResource(R.string.data_backup_offline)
            BackupUiStatus.Unavailable -> stringResource(R.string.data_backup_unavailable)
            is BackupUiStatus.Available -> when (status.count) {
              0 -> stringResource(R.string.data_backup_none)
              1 -> stringResource(R.string.data_backup_available_one, latestDate.orEmpty())
              else -> stringResource(R.string.data_backup_available_many, status.count, latestDate.orEmpty())
            }
          }
          val storeAction = when (status) {
            BackupUiStatus.NoStore -> PampaAccountAction.DOWNLOAD_STORE
            BackupUiStatus.StoreTooOld -> PampaAccountAction.UPDATE_STORE
            BackupUiStatus.SignedOut -> PampaAccountAction.SIGN_IN
            else -> PampaAccountAction.OPEN_ACCOUNT
          }
          FluidListGroup {
            FluidListRow(
              title = stringResource(R.string.data_backup_title),
              subtitle = backupSubtitle,
              onClick = if (status is BackupUiStatus.Available || status is BackupUiStatus.Loading) {
                null
              } else {
                { openPampaAccountAction(context, storeAction) }
              },
            )
            val controller = deps.backup
            if (controller != null && status is BackupUiStatus.Available) {
              FluidListDivider()
              FluidListRow(
                title = stringResource(R.string.data_backup_now),
                subtitle = stringResource(R.string.data_backup_now_desc),
                badge = {
                  FluidButton(
                    text = if (backupBusy) "…" else stringResource(R.string.data_backup_now),
                    style = FluidButtonStyle.Tinted,
                    enabled = !backupBusy,
                    onClick = {
                      val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                      if (liveKey != status.accountId) return@FluidButton
                      val actionAccountKey = status.accountId
                      backupBusyAccountKey = actionAccountKey
                      backupFeedback = null
                      scope.launch {
                        val result = try {
                          controller.backupNow(expectedAccountId = actionAccountKey)
                        } catch (cancelled: CancellationException) {
                          throw cancelled
                        } catch (_: Exception) {
                          BackupActionResult.Failed
                        }
                        val afterKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                        if (afterKey == actionAccountKey) {
                          backupFeedback = actionAccountKey to backupResultText(context, result)
                          backupBusyAccountKey = null
                          backupReloadEpoch++
                        }
                      }
                    },
                  )
                },
              )
              val latest = status.latest
              if (latest != null) {
                FluidListDivider()
                FluidListRow(
                  title = stringResource(R.string.data_backup_restore),
                  subtitle = stringResource(R.string.data_backup_restore_desc, latestDate.orEmpty()),
                  badge = {
                    FluidButton(
                      text = if (backupBusy) "…" else stringResource(R.string.data_backup_restore_action),
                      style = FluidButtonStyle.Tinted,
                      enabled = !backupBusy,
                      onClick = {
                        val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                        if (liveKey == status.accountId) {
                          pendingRestore = BackupRestoreRequest(status.accountId, latest)
                        }
                      },
                    )
                  },
                )
              }
              FluidListDivider()
              FluidListRow(
                title = stringResource(R.string.data_backup_manage),
                subtitle = stringResource(R.string.data_backup_manage_desc),
                onClick = { openPampaAccountAction(context, PampaAccountAction.OPEN_ACCOUNT) },
              )
            }
          }
        }
      }
      item { FluidSectionHeader(title = stringResource(R.string.data_export)) }
      item {
        FluidListGroup {
          ExportRow(
            originKey = "export_barometer",
            sweep = sweep,
            title = stringResource(R.string.data_export_csv),
            description = stringResource(R.string.data_export_csv_desc),
            export = { exportCsv(context, deps.pressureRepository) },
          )
          FluidListDivider()
          ExportRow(
            originKey = "export_rain",
            sweep = sweep,
            title = stringResource(R.string.data_export_rain),
            description = stringResource(R.string.data_export_rain_desc),
            export = {
              // A pagine, dritto nel file: sei mesi di giri orari sono oltre centomila righe, e
              // leggerle tutte piu' il loro CSV in una stringa sola finiva la memoria del telefono.
              exportRows(
                context,
                "fluidweather-verifiche-pioggia",
                count = { deps.rainEventStore.verificationCount() },
              ) { out ->
                RainVerificationCsv.write(out) { offset, limit -> deps.rainEventStore.verificationsPage(offset, limit) }
              }
            },
          )
          FluidListDivider()
          ExportRow(
            originKey = "export_learning",
            sweep = sweep,
            title = stringResource(R.string.data_export_learning),
            description = stringResource(R.string.data_export_learning_desc),
            export = {
              // Un verdetto l'ora per due anni: poche decine di migliaia di righe, si reggono in memoria.
              val issues = deps.learningRepository.issuesSince(0L, Long.MAX_VALUE)
              exportRows(context, "fluidweather-apprendimento", count = { issues.size }) { out ->
                out.append(LearningCsv.render(issues, deps.learningRepository.outcomesSince(0L, Long.MAX_VALUE), FeatureExtractorV3.names))
                issues.size
              }
            },
          )
        }
      }

      item { FluidSectionHeader(title = stringResource(R.string.data_delete)) }
      item { DeleteAllData(wipeAll = deps.wipeAll, onFinished = { epoch++ }) }
    }
  }

  val restoreTarget = pendingRestore?.takeIf { accountOpen && it.accountId == currentAccountKey }
  if (restoreTarget != null) {
    val formattedDate = formatBackupDate(restoreTarget.backup.createdAt)
    FluidAlert(
      onDismissRequest = { pendingRestore = null },
      title = stringResource(R.string.data_backup_restore_confirm_title),
      message = stringResource(R.string.data_backup_restore_confirm_desc, formattedDate),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.common_cancel), onClick = { pendingRestore = null }),
        FluidAlertAction(
          stringResource(R.string.data_backup_restore_action),
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = {
            pendingRestore = null
            val controller = deps.backup ?: return@FluidAlertAction
            val liveKeyAtClick = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
            if (liveKeyAtClick != restoreTarget.accountId) return@FluidAlertAction
            val actionAccountKey = restoreTarget.accountId
            backupBusyAccountKey = actionAccountKey
            backupFeedback = null
            scope.launch {
              val result = try {
                controller.restore(restoreTarget.accountId, restoreTarget.backup)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                BackupActionResult.Failed
              }
              val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
              if (liveKey == actionAccountKey) {
                backupFeedback = actionAccountKey to backupResultText(context, result)
                backupBusyAccountKey = null
                epoch++
                backupReloadEpoch++
              }
            }
          },
        ),
      ),
    )
  }
}

private enum class DeleteStep { IDLE, ASK, RUNNING, FAILED }

/** La cancellazione in corso non e' della schermata: dopo una rotazione se ne aspetta l'esito, non se ne fa un'altra. */
private val wipeScope = MainScope()
private var wiping: Deferred<Boolean>? = null

/** «Cancella tutti i dati»: la conferma prima, e se qualcosa resta sul telefono lo si dice invece di tacere. */
@Composable
internal fun DeleteAllData(wipeAll: suspend () -> Unit, onFinished: () -> Unit) {
  var step by rememberSaveable { mutableStateOf(DeleteStep.IDLE) }
  LaunchedEffect(step) {
    if (step != DeleteStep.RUNNING) return@LaunchedEffect
    val failed = wiping?.await() == false
    wiping = null
    step = if (failed) DeleteStep.FAILED else DeleteStep.IDLE
    onFinished()
  }
  fun delete() {
    wiping = wipeScope.async {
      try {
        wipeAll()
        true
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        false
      }
    }
    step = DeleteStep.RUNNING
  }
  FluidListGroup {
    FluidListRow(
      title = stringResource(R.string.data_delete_all),
      subtitle = stringResource(R.string.data_delete_all_desc),
      badge = {
        FluidButton(
          text = stringResource(R.string.data_delete),
          style = FluidButtonStyle.Destructive,
          enabled = step != DeleteStep.RUNNING,
          onClick = { step = DeleteStep.ASK },
        )
      },
    )
  }
  if (step == DeleteStep.ASK || step == DeleteStep.FAILED) {
    val failed = step == DeleteStep.FAILED
    FluidAlert(
      onDismissRequest = { step = DeleteStep.IDLE },
      title = stringResource(if (failed) R.string.data_delete_failed else R.string.data_delete_confirm),
      message = stringResource(if (failed) R.string.data_delete_failed_desc else R.string.data_delete_confirm_desc),
      actions = listOf(
        FluidAlertAction(stringResource(if (failed) R.string.common_close else R.string.common_cancel), onClick = { step = DeleteStep.IDLE }),
        FluidAlertAction(
          stringResource(if (failed) R.string.common_retry else R.string.data_delete),
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = ::delete,
        ),
      ),
    )
  }
}

private data class CsvExportResult(val message: String, val exported: Boolean)

/**
 * Una riga dell'export: il suo tasto, l'onda rifrattiva [FluidSweep] a file scritto e il messaggio
 * ("Salvato in Download: ...") al posto della descrizione.
 */
@Composable
private fun ExportRow(
  originKey: String,
  sweep: FluidSweepController,
  title: String,
  description: String,
  export: suspend () -> CsvExportResult,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val haptics = rememberFluidHaptics()
  var message by remember { mutableStateOf<String?>(null) }
  var exporting by remember { mutableStateOf(false) }
  FluidListRow(
    title = title,
    subtitle = message ?: description,
    badge = {
      FluidButton(
        text = if (exporting) "…" else stringResource(R.string.data_export),
        style = FluidButtonStyle.Tinted,
        enabled = !exporting,
        modifier = Modifier.fluidSweepOrigin(controller = sweep, key = originKey),
        onClick = {
          exporting = true
          scope.launch {
            val result = runCatching { export() }
              .getOrElse { CsvExportResult(context.getString(R.string.data_export_failed, it.message ?: ""), exported = false) }
            message = result.message
            exporting = false
            if (result.exported) {
              haptics.play(FluidHapticEvent.Success)
              sweep.triggerFromButton(originKey)
            }
          }
        },
      )
    },
  )
}

/** Dove e' finito un CSV: nella cartella Download, in una cartella dell'app, o da nessuna parte. */
private sealed interface CsvWritten {
  data class Download(val name: String) : CsvWritten
  data class Folder(val path: String) : CsvWritten
  data class Failed(val message: String) : CsvWritten
}

private fun csvFileName(prefix: String): String {
  val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(Instant.now().atZone(ZoneId.systemDefault()))
  return "$prefix-$stamp.csv"
}

/**
 * Il CSV in Download (MediaStore da Android 10), altrimenti nella cartella esterna dell'app.
 * [write] scrive direttamente nel file, bufferizzato: chi ha tanto da dire lo dice a pezzi, senza
 * costruire prima una stringa grande quanto il file.
 */
private suspend fun writeCsv(context: Context, fileName: String, write: suspend (Appendable) -> Unit): CsvWritten {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    val values = ContentValues().apply {
      put(MediaStore.Downloads.DISPLAY_NAME, fileName)
      put(MediaStore.Downloads.MIME_TYPE, "text/csv")
      put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
      ?: return CsvWritten.Failed(context.getString(R.string.data_create_failed))
    val stream = resolver.openOutputStream(uri)
      ?: return CsvWritten.Failed(context.getString(R.string.data_write_failed))
    stream.bufferedWriter(Charsets.UTF_8).use { write(it) }
    return CsvWritten.Download(fileName)
  }
  val directory = context.getExternalFilesDir(null) ?: context.filesDir
  val file = File(directory, fileName)
  file.bufferedWriter(Charsets.UTF_8).use { write(it) }
  return CsvWritten.Folder(file.absolutePath)
}

/** L'archivio barometrico: una riga per lettura, le sue parole ("letture"). */
private suspend fun exportCsv(context: Context, repository: PressureRepository): CsvExportResult = withContext(Dispatchers.IO) {
  val samples = repository.allSamples()
  if (samples.isEmpty()) return@withContext CsvExportResult(context.getString(R.string.data_nothing_to_export), exported = false)
  when (val written = writeCsv(context, csvFileName("fluidweather-barometro")) { it.append(PressureCsv.render(samples)) }) {
    is CsvWritten.Download -> CsvExportResult(context.getString(R.string.data_saved_download, written.name, samples.size), exported = true)
    is CsvWritten.Folder -> CsvExportResult(context.getString(R.string.data_saved_path, written.path, samples.size), exported = true)
    is CsvWritten.Failed -> CsvExportResult(written.message, exported = false)
  }
}

/**
 * Gli altri due export, che parlano di "righe": [count] dice quante ce ne sono prima di creare il
 * file, [write] le scrive e dice quante ne ha scritte. Senza righe il file non si crea: "ancora
 * niente da esportare" dice la verita', un file con la sola intestazione in Download no.
 */
private suspend fun exportRows(
  context: Context,
  prefix: String,
  count: suspend () -> Int,
  write: suspend (Appendable) -> Int,
): CsvExportResult = withContext(Dispatchers.IO) {
  if (count() == 0) return@withContext CsvExportResult(context.getString(R.string.data_nothing_rows), exported = false)
  var rows = 0
  when (val written = writeCsv(context, csvFileName(prefix)) { rows = write(it) }) {
    is CsvWritten.Download -> CsvExportResult(context.getString(R.string.data_saved_download_rows, written.name, rows), exported = true)
    is CsvWritten.Folder -> CsvExportResult(context.getString(R.string.data_saved_path_rows, written.path, rows), exported = true)
    is CsvWritten.Failed -> CsvExportResult(written.message, exported = false)
  }
}
