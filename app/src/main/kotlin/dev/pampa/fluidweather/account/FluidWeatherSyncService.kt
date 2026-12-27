package dev.pampa.fluidweather.account

import android.content.Context
import android.database.sqlite.SQLiteException
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.foundation.SyncState
import dev.antigravity.fluidengine.foundation.SyncStatus
import dev.antigravity.fluidengine.storage.EngineInstallId
import dev.antigravity.fluidengine.sync.FluidSync
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncOverview
import dev.antigravity.fluidengine.sync.SyncPhrases
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushChange
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelay
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncScheduler
import dev.antigravity.fluidengine.sync.SyncSealer
import dev.antigravity.fluidengine.sync.SyncSnapshotRelay
import dev.antigravity.fluidengine.sync.SyncSpace
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.antigravity.fluidengine.sync.SyncSpaceReport
import dev.antigravity.fluidengine.sync.toSyncStatus
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.data.UnreadablePreferenceException
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.data.WipeState
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.feature.settings.SyncUiController
import dev.pampa.fluidweather.feature.settings.SyncUiMode
import dev.pampa.fluidweather.feature.settings.SyncUiState
import dev.pampa.fluidweather.strings.R as StringsR
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Spazi opachi di `engine-sync` per FluidWeather (`sync.data`):
 * NON usa mai il nome riservato `places` dello Store (`sync.places`), evitando ogni conflitto di
 * policy sul relay (`AppPolicy.kt`). Zero PII nei nomi di spazio e nei recordId.
 */
internal object FluidWeatherSyncSpaces {
  val PLACES = SyncSpaceId("weather_places")
  val ROUTINES = SyncSpaceId("weather_routines")
  val PREFERENCES = SyncSpaceId("weather_preferences")
  val ALL = listOf(PLACES, ROUTINES, PREFERENCES)
  const val PREFERENCES_RECORD_ID = "profile_v1"
}

/** Esito strutturato di un giro di sincronizzazione (usato dal worker e dai test). */
internal sealed interface SyncRunOutcome {
  data class Synced(
    val pushed: Int,
    val pulled: Int,
    val appliedLocally: Boolean,
    val needsFollowupSync: Boolean = false,
  ) : SyncRunOutcome
  data object NoStore : SyncRunOutcome
  data object StoreTooOld : SyncRunOutcome
  data object SignedOut : SyncRunOutcome
  data object NoE2e : SyncRunOutcome
  data object Locked : SyncRunOutcome
  /** R35 prima di `FW-01`: Pampa Store non concede ancora `sync.data`; nessuna tempesta di retry. */
  data object PendingStoreGrant : SyncRunOutcome
  data object ProvisionalOrRecovering : SyncRunOutcome
  data object WipedOrSwitched : SyncRunOutcome
  data object RetryableOffline : SyncRunOutcome
  /** R2: riga remota illeggibile che attende i brevi retry di `engine-sync` prima del parcheggio. */
  data object RetryableUnreadable : SyncRunOutcome
  /** Errore I/O o DB transitorio locale (anche durante clear/rollback): il worker ritenta con backoff. */
  data object RetryableStorageIo : SyncRunOutcome
  data class RetryableLater(
    val afterMillis: Long,
    val alreadyScheduled: Boolean = false,
  ) : SyncRunOutcome
  data class Rejected(val code: String) : SyncRunOutcome
}

/** Fotografia atomica del gate di sicurezza storage per Home/MainActivity (mai coppia incoerente). */
internal data class SyncStorageGateState(
  val ready: Boolean,
  val boundAccountId: String?,
  val accountConfirmed: Boolean = true,
)

/**
 * Motore live multi-dispositivo di FluidWeather sopra `engine-sync` (Fase 7b):
 * - sincronizza in modo cifrato E2E (`K_app` + `PampaEnvelope` + AAD K4) i soli dati personali piccoli
 *   negli spazi dedicati `weather_places`, `weather_routines` e `weather_preferences` (mai `places`,
 *   riservato a Pampa Store). Esclude sempre chiavi API del vault, campioni grezzi del barometro,
 *   taratura/Platt, cache meteo e crash log;
 * - **isolamento account stretto A -> B senza finestre di esposizione o crash**: su cambio account
 *   volontario A -> B (o store orfano/corrotto), sovrascrive atomicamente il sidecar con
 *   `adoptLocalOnInitialSync = false` e `pendingLocalClearForSwitch = true` PRIMA di rimuovere il
 *   vecchio DB, poi svuota subito gli store personali condivisi (Room + DataStore + checkpoint SQLite)
 *   anche prima di eventuali ritorni `PendingStoreGrant` / `Locked` / offline;
 * - **sessione legata LIVE e zero chiamate a `PampaAccount` dentro `DataWipeGuard`**: tutte le
 *   verifiche account/chiavi corrono fuori da `DataWipeGuard` senza mai ripiegare sulla cache su
 *   errore di `refreshState()`, con rollback atomico a 3 vie sia su errore/cancellazione a meta'
 *   apply sia su cambio account post-commit;
 * - **esecuzione sempre fuori dal thread UI**: `runSync()` esegue tutto il lavoro I/O, SQLite e
 *   `fsync` su [dispatcher] (`Dispatchers.IO` in produzione).
 */
internal class FluidWeatherSyncService(
  private val gateway: FluidWeatherBackupGateway,
  private val account: PampaSyncAccountPort,
  private val syncStore: WipeSafeSyncStore,
  private val wipeGuard: DataWipeGuard,
  private val packageName: String,
  private val nodeProvider: () -> String,
  private val relayFactory: (
    expectedAccountId: () -> String?,
    canSend: suspend () -> Boolean,
    confirmAccount: suspend (String) -> Boolean,
  ) -> SyncRelay,
  private val sealerFactory: (
    expectedAccountId: () -> String?,
    confirmAccount: suspend (String) -> Boolean,
    expectedRoundKey: () -> Pair<Int, ByteArray>?,
  ) -> SyncSealer,
  private val isStorageReady: () -> Boolean = { true },
  private val provisionalSequence: () -> Long = { 0L },
  private val onSyncProvisionalChanged: (Boolean) -> Unit = {},
  private val onAccountSwitchClear: suspend () -> Unit = {},
  private val afterAccountSwitchClear: suspend () -> Unit = {},
  private val scheduleBackgroundSync: () -> Unit = {},
  private val scheduleFollowupSync: () -> Unit = scheduleBackgroundSync,
  private val scheduleRetryAfterSync: (Long) -> Unit = {},
  private val cancelRetryAfterSync: () -> Unit = {},
  private val schedulePeriodicSync: () -> Unit = {},
  private val cancelBackgroundSync: () -> Unit = {},
  private val spaceLabelProvider: (SyncSpaceId) -> String = ::defaultSpaceDisplayName,
  private val manualSyncScope: CoroutineScope? = null,
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val wall: () -> Long = System::currentTimeMillis,
  private val config: SyncConfig = DEFAULT_SYNC_CONFIG,
  /** Quanto si aspetta lo Store all'avvio prima di aprire l'app lo stesso ([confirmStartupAccountIfBound]). */
  private val startupAnswerLimitMillis: Long = STARTUP_ANSWER_LIMIT_MILLIS,
) : SyncUiController {

  private class ActiveSession(
    val accountId: String,
    val boundGeneration: Long,
    val engine: FluidSync,
  )

  private data class RoundGuard(
    val accountId: String,
    val observedWipeGen: Long,
    val observedProvisionalSeq: Long,
    val boundGen: Long,
  )

  private class ActiveNetworkRound(
    val accountId: String,
    val job: Job,
    val cancelledForSwitch: AtomicBoolean = AtomicBoolean(false),
  )

  /** Una riga come si vede sul telefono: [copies] sono le altre del cloud che a schermo sono la stessa. */
  internal class ShownRow<T>(val recordId: String, val row: T, val copies: List<Pair<String, T>>)

  private data class PendingSyncRollback(
    val observedWipeState: WipeState?,
    val journal: SyncApplyRollbackJournal,
  )

  private val syncOpMutex = Mutex()
  private val activeSession = AtomicReference<ActiveSession?>(null)
  private val activeRoundGuard = AtomicReference<RoundGuard?>(null)
  private val activeRoundKey = AtomicReference<Pair<Int, ByteArray>?>(null)
  private val activeNetworkRound = AtomicReference<ActiveNetworkRound?>(null)
  private val suppressLocalTriggers = AtomicInteger(0)
  private val syncRunning = AtomicBoolean(false)
  private val pendingFollowupWhileRunning = AtomicBoolean(false)
  private val retryNotBeforeWallMillis = AtomicLong(0L)
  private val rng = SecureRandom()

  @Volatile
  private var pendingApplyRollback: PendingSyncRollback? = null

  private val initialRecoveryPending: Boolean = syncStore.hasPendingStorageRecovery()
  private val initialBoundAccountId: String? = syncStore.peekPersistedAccountId()

  /**
   * Conferma a freddo dallo Store per dispositivi gia' legati a un account (`initialBoundAccountId != null`):
   * resta `false` finche' `confirmStartupAccountIfBound()` (o `runSync()` / `wipeLocalSyncStateStrict()`)
   * non ha ricevuto una risposta LIVE conclusiva dallo Store e completato un eventuale switch `A -> B`,
   * impedendo di esporre i dati di A mentre lo Store IPC e' in ritardo o in stato iniziale `NoStore`.
   */
  private val startupAccountConfirmed = AtomicBoolean(initialBoundAccountId == null)

  /**
   * 2.2.1 · Lo Store non ha risposto in tempo e l'app si e' aperta con i suoi dati. L'account resta da confermare: la
   * sincronizzazione lo richiede dal vivo prima di ogni giro, e un cambio di account o un'uscita da remoto saputi dopo si
   * eseguono come sempre.
   */
  private val openedWithoutAnswer = AtomicBoolean(false)

  /** Vero se all'ultima domanda lo Store aveva un'uscita da remoto da finire: l'app resta chiusa, e dice perche'. */
  @Volatile
  var remoteExitPendingAtStartup: Boolean = false
    private set

  private fun accountGateOpen(): Boolean = startupAccountConfirmed.get() || openedWithoutAnswer.get()

  /**
   * Seqlock atomico della finestra provvisoria di sincronizzazione:
   * - PARI = stato stabile;
   * - DISPARI = apply provvisorio, switch clear o rollback pendente in corso.
   */
  private val _syncProvisionalSequence = AtomicLong(if (initialRecoveryPending) 1L else 0L)

  private val _storageGateState = MutableStateFlow(
    SyncStorageGateState(
      ready = !initialRecoveryPending,
      boundAccountId = initialBoundAccountId,
      accountConfirmed = initialBoundAccountId == null,
    ),
  )

  /**
   * Stato atomico unico osservato da `MainActivity` e dai lettori: impedisce di osservare mai una
   * coppia incoerente `(ready = true, boundAccountId = B)` o di aprire uno store legato ad A prima
   * della conferma LIVE dallo Store all'avvio a freddo.
   */
  val storageGateState: StateFlow<SyncStorageGateState> = _storageGateState.asStateFlow()

  private val _syncStorageReady = MutableStateFlow(!initialRecoveryPending)

  /**
   * `true` solo quando non ci sono svuotamenti di cambio account (`pendingLocalClearForSwitch`),
   * finestre di apply provvisorie ne' WAL di rollback apply pendenti.
   */
  val syncStorageReady: StateFlow<Boolean> = _syncStorageReady.asStateFlow()

  private val _boundAccountId = MutableStateFlow(_storageGateState.value.boundAccountId)

  /** Ultimo `accountId` a cui e' legato lo store locale (aggiornato sempre su I/O, mai sul thread UI). */
  val boundAccountId: StateFlow<String?> = _boundAccountId.asStateFlow()

  private val _state = MutableStateFlow(SyncUiState())
  override val state: StateFlow<SyncUiState> = _state.asStateFlow()

  init {
    if (initialRecoveryPending || initialBoundAccountId != null) {
      onSyncProvisionalChanged(true)
    }
  }

  /** Snapshot atomico del seqlock provvisorio di sincronizzazione (PARI = stabile, DISPARI = provvisorio). */
  fun syncProvisionalSequence(): Long = _syncProvisionalSequence.get()

  /** Vero se la finestra provvisoria di sync e' attualmente aperta (seqlock dispari). */
  fun isSyncProvisional(): Boolean = (_syncProvisionalSequence.get() and 1L) != 0L

  /**
   * Versione monotona lock-free dello stato sync (generazione store + seqlock provvisorio):
   * controllata da `PampaBackupService` prima e dopo `buildPackage()` per intercettare qualunque
   * transizione `A -> B -> A` o apply provvisorio concorrente.
   */
  fun storageStateVersion(): Long = syncStore.currentGeneration() * 1_000_003L + _syncProvisionalSequence.get()

  private fun enterSyncProvisionalWindow(blockRootNavigation: Boolean = true) {
    val cur = _syncProvisionalSequence.get()
    if ((cur and 1L) == 0L) {
      _syncProvisionalSequence.set(cur + 1L)
    }
    onSyncProvisionalChanged(true)
    if (blockRootNavigation) {
      publishGateStateAtomic(ready = false, boundAccountId = _storageGateState.value.boundAccountId)
    }
  }

  private fun cancelActiveNetworkRoundIfDifferent(expectedAccountId: String?) {
    val active = activeNetworkRound.get() ?: return
    if (expectedAccountId == null || active.accountId != expectedAccountId) {
      active.cancelledForSwitch.set(true)
      activeRoundGuard.set(null)
      activeRoundKey.set(null)
      active.job.cancel(CancellationException("Account switch o wipe in corso"))
    }
  }

  /**
   * Lega durabilmente l'ownership dello store condiviso a [accountId] prima di un ripristino backup:
   * impedisce che un restore di A su dispositivo senza sidecar sync lasci il sidecar assente e
   * permetta a un successivo account B di adottare le localita'/osservazioni ripristinate di A.
   * Non acquisisce `syncOpMutex` (usa solo il lock foglia `storeLifecycleLock`, zero deadlock con `backupOpMutex`).
   */
  suspend fun ensureOwnerBoundForBackupRestore(accountId: String): Boolean {
    if (accountId.isBlank()) return false
    if (isSyncProvisional() || hasPendingStorageRecovery()) return false
    return withContext(dispatcher) {
      val bound = try {
        syncStore.bindOwnerForBackupRestoreStrict(accountId)
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        false
      }
      if (!bound) return@withContext false
      if (isSyncProvisional() || hasPendingStorageRecovery()) return@withContext false
      val curGate = _storageGateState.value
      if (curGate.boundAccountId == null && curGate.ready) {
        publishGateStateAtomic(ready = true, boundAccountId = accountId)
      }
      true
    }
  }

  /** Vero solo se lo store condiviso e' pulitamente legato a [accountId] (zero switch/recovery/apply in corso). */
  fun isOwnedByAccountCleanly(accountId: String): Boolean =
    accountId.isNotBlank() &&
      !isSyncProvisional() &&
      !hasPendingStorageRecovery() &&
      syncStore.isAlreadyBoundTo(accountId)

  private fun exitSyncProvisionalWindowIfClean(): Boolean {
    val clean = !hasPendingStorageRecovery()
    val bound = syncStore.peekPersistedAccountId()
    if (!clean) {
      onSyncProvisionalChanged(true)
      publishGateStateAtomic(ready = false, boundAccountId = bound)
      return false
    }
    val cur = _syncProvisionalSequence.get()
    if ((cur and 1L) != 0L) {
      _syncProvisionalSequence.set(cur + 1L)
    }
    // Se l'ownership a freddo non e' ancora stata confermata LIVE dallo Store, mantiene attivi
    // i gate provvisori sui Flow pubblici (Room/DataStore) finche' `confirmStartupAccountIfBound()` non completa!
    onSyncProvisionalChanged(!accountGateOpen())
    publishGateStateAtomic(ready = true, boundAccountId = bound)
    return true
  }

  private fun publishGateStateAtomic(
    ready: Boolean,
    boundAccountId: String?,
    accountConfirmed: Boolean = accountGateOpen(),
  ) {
    if (!ready) {
      _syncStorageReady.value = false
      _boundAccountId.value = boundAccountId
    } else {
      _boundAccountId.value = boundAccountId
      _syncStorageReady.value = true
    }
    _storageGateState.value = SyncStorageGateState(
      ready = ready,
      boundAccountId = boundAccountId,
      accountConfirmed = accountConfirmed,
    )
  }

  /** Vero se esiste un clear switch pendente, un WAL di rollback sync o metadati sync corrotti/orfani. */
  fun hasPendingStorageRecovery(): Boolean =
    pendingApplyRollback != null || syncStore.hasPendingStorageRecovery()

  /**
   * Vero se [accountId] non puo' ancora leggere/esportare gli store personali condivisi (recovery
   * sync pendente, finestra provvisoria attiva oppure store sync ancora legato a un altro account A != [accountId]).
   */
  fun needsSwitchResetFor(accountId: String): Boolean =
    isSyncProvisional() || hasPendingStorageRecovery() || syncStore.wouldRequireSwitchResetFor(accountId)

  private fun refreshSyncStorageReady(): Boolean {
    val clean = !hasPendingStorageRecovery() && !isSyncProvisional()
    val bound = syncStore.peekPersistedAccountId()
    publishGateStateAtomic(ready = clean, boundAccountId = bound)
    return clean
  }

  /**
   * Drena in avvio (o su retry del worker / recovery loop UI) qualsiasi WAL di rollback apply
   * incompleto e qualsiasi svuotamento pendente degli store condivisi (`pendingLocalClearForSwitch`
   * o DB/sidecar sync corrotto/orfano). Percorso rapido lock-free quando lo stato e' gia' pulito:
   * widget, `DailySummaryReceiver` e provider Aria non si bloccano MAI dietro un giro di rete!
   */
  suspend fun recoverPendingSyncStorage(): Boolean {
    if (!hasPendingStorageRecovery() && !isSyncProvisional() && !syncStore.needsStartupStateDirSync()) {
      return true
    }
    return withContext(dispatcher) {
      syncOpMutex.withLock {
        recoverPendingSyncStorageLocked()
      }
    }
  }

  /**
   * Verifica a freddo contro Pampa Store (IPC locale `refreshStateStrict`, ZERO rete relay!) che
   * l'account attualmente attivo coincida con l'eventuale `boundAccountId` persistito su disco:
   * - se lo store non e' legato ad alcun account -> gia' confermato (`true` lock-free);
   * - se lo Store risponde `SignedIn(B != bound)` -> esegue subito lo svuotamento locale di A e lega B;
   * - se lo Store risponde `SignedIn(A == bound)` / `SignedOut` / `NoStore` / `StoreTooOld` -> apre il gate;
   * - se c'e' un'uscita da remoto da finire -> fallisce chiuso (`false`) mantenendo `accountConfirmed = false` e
   *   `storageProvisional = true`: quei dati non si mostrano piu';
   * - se lo Store non risponde -> si riprova per [startupAnswerLimitMillis], poi l'app si apre con i suoi dati (2.2.1).
   *   Fino alla 2.2.0 restava chiusa finche' lo Store non parlava: una schermata vuota, e niente barometro, avvisi e
   *   widget, anche per sempre se lo Store aveva perso la chiave dell'accesso.
   */
  suspend fun confirmStartupAccountIfBound(): Boolean {
    if (accountGateOpen()) return true
    return withContext(dispatcher) {
      syncOpMutex.withLock {
        if (accountGateOpen()) return@withLock true
        if (!isStorageReady() || provisionalSequence() % 2L != 0L) {
          return@withLock false
        }
        if ((hasPendingStorageRecovery() || isSyncProvisional() || syncStore.needsStartupStateDirSync()) &&
          !recoverPendingSyncStorageLocked()
        ) {
          return@withLock false
        }
        val bound = syncStore.peekPersistedAccountId()
        if (bound == null) {
          startupAccountConfirmed.set(true)
          return@withLock exitSyncProvisionalWindowIfClean()
        }
        // Un'uscita vista non si dimentica perche' poi lo Store tace: la toglie solo una risposta vera.
        val answer = askStoreAtStartup().let {
          if (it == StartupAnswer.None && remoteExitPendingAtStartup) StartupAnswer.ExitPending else it
        }
        remoteExitPendingAtStartup = answer == StartupAnswer.ExitPending
        val live = when (answer) {
          is StartupAnswer.Settled -> answer.state
          StartupAnswer.ExitPending -> {
            onSyncProvisionalChanged(true)
            publishGateStateAtomic(
              ready = !hasPendingStorageRecovery() && !isSyncProvisional(),
              boundAccountId = bound,
              accountConfirmed = false,
            )
            return@withLock false
          }
          StartupAnswer.None -> {
            openedWithoutAnswer.set(true)
            return@withLock exitSyncProvisionalWindowIfClean()
          }
        }
        when (live) {
          is AccountState.SignedIn -> {
            val liveId = live.profile.id.takeIf { it.isNotBlank() } ?: return@withLock false
            if (liveId == bound) {
              startupAccountConfirmed.set(true)
              exitSyncProvisionalWindowIfClean()
            } else {
              val switched = completeAccountSwitchLocked(liveId, alreadyConfirmedLive = true)
              if (switched) {
                startupAccountConfirmed.set(true)
                exitSyncProvisionalWindowIfClean()
              } else {
                false
              }
            }
          }
          AccountState.SignedOut,
          AccountState.NoStore,
          is AccountState.StoreTooOld -> {
            startupAccountConfirmed.set(true)
            exitSyncProvisionalWindowIfClean()
          }
        }
      }
    }
  }

  /** Chiede allo Store finche' risponde, per al piu' [startupAnswerLimitMillis]; poi [StartupAnswer.None]. */
  private suspend fun askStoreAtStartup(): StartupAnswer {
    suspend fun once(): StartupAnswer = try {
      account.startupAnswer()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      StartupAnswer.None
    }
    return awaitStoreAnswer(dispatcher, startupAnswerLimitMillis) {
      var answer = once()
      var pauseMillis = 200L
      while (answer == StartupAnswer.None) {
        delay(pauseMillis)
        pauseMillis = (pauseMillis * 2L).coerceAtMost(1_000L)
        answer = once()
      }
      answer
    } ?: StartupAnswer.None
  }

  /**
   * Completa SOLO in locale (IPC Store + svuotamento store condivisi, ZERO rete relay!) un eventuale
   * cambio account `A -> B` osservato prima di un giro di rete, cosi' `MainActivity`, widget e
   * `WeatherToolHostProvider` non attendono mai un pull di rete ne' espongono i dati di A a B.
   * Se un giro di rete di un altro account A sta trattenendo `syncOpMutex`, lo annulla subito!
   */
  suspend fun completeAccountSwitchLocallyIfNeeded(expectedAccountId: String): Boolean {
    if (expectedAccountId.isBlank()) return false
    cancelActiveNetworkRoundIfDifferent(expectedAccountId)
    if (!needsSwitchResetFor(expectedAccountId) && startupAccountConfirmed.get()) return true
    return withContext(dispatcher) {
      syncOpMutex.withLock {
        val ok = completeAccountSwitchLocked(expectedAccountId, alreadyConfirmedLive = false)
        if (ok) {
          startupAccountConfirmed.set(true)
          exitSyncProvisionalWindowIfClean()
        } else {
          false
        }
      }
    }
  }

  private suspend fun completeAccountSwitchLocked(
    expectedAccountId: String,
    alreadyConfirmedLive: Boolean,
  ): Boolean {
    if (!isStorageReady() || provisionalSequence() % 2L != 0L) {
      enterSyncProvisionalWindow(blockRootNavigation = true)
      return false
    }
    if ((hasPendingStorageRecovery() || syncStore.needsStartupStateDirSync()) && !recoverPendingSyncStorageLocked()) {
      return false
    }
    if (!syncStore.wouldRequireSwitchResetFor(expectedAccountId)) {
      return exitSyncProvisionalWindowIfClean()
    }
    if (!alreadyConfirmedLive) {
      val confirmedLive = liveRefreshAccountStateOrNull() ?: return false
      if (confirmedLive !is AccountState.SignedIn || confirmedLive.profile.id != expectedAccountId) {
        return false
      }
    }
    val obsWipe = wipeGuard.snapshotWipeState()
    val obsSeq = provisionalSequence()
    if (!isStorageReady() || obsSeq % 2L != 0L) return false
    enterSyncProvisionalWindow(blockRootNavigation = true)
    val observed = try {
      syncStore.recordObservedAccount(expectedAccountId)
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      publishGateStateAtomic(ready = false, boundAccountId = syncStore.peekPersistedAccountId())
      return false
    }
    publishGateStateAtomic(ready = false, boundAccountId = expectedAccountId)
    if (observed.metadata.pendingLocalClearForSwitch) {
      retryNotBeforeWallMillis.set(0L)
      val cleared = try {
        clearSharedPersonalStoresForSwitch(
          observedWipeState = obsWipe,
          observedProvisionalSeq = obsSeq,
          boundGen = observed.generation,
          accountId = expectedAccountId,
        )
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Exception) {
        false
      }
      if (!cleared) {
        publishGateStateAtomic(ready = false, boundAccountId = expectedAccountId)
        return false
      }
    }
    return exitSyncProvisionalWindowIfClean()
  }

  private suspend fun recoverPendingSyncStorageLocked(): Boolean {
    if (!isStorageReady() || provisionalSequence() % 2L != 0L) {
      enterSyncProvisionalWindow(blockRootNavigation = true)
      return false
    }
    if (!hasPendingStorageRecovery() && !isSyncProvisional()) {
      if (syncStore.needsStartupStateDirSync()) {
        try {
          syncStore.flushPendingStateDirSyncStrict()
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          publishGateStateAtomic(ready = false, boundAccountId = syncStore.peekPersistedAccountId())
          return false
        }
      }
      return refreshSyncStorageReady()
    }
    enterSyncProvisionalWindow(blockRootNavigation = true)
    // 1. Drena eventuale WAL di rollback apply (in memoria o su disco dopo crash / rollback fallito).
    val inMemRollback = pendingApplyRollback
    val walExists = syncStore.applyWalFile.exists()
    if (inMemRollback != null || walExists) {
      val observedWipe = inMemRollback?.observedWipeState
      val journal = if (inMemRollback != null) {
        inMemRollback.journal
      } else {
        val walRead = try {
          syncStore.readApplyRollbackWalStrict()
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          return false
        }
        when (walRead) {
          SyncApplyWalReadResult.Missing -> null
          SyncApplyWalReadResult.Corrupt -> return false
          is SyncApplyWalReadResult.Valid -> walRead.journal
        }
      }
      if (journal != null) {
        val committedMeta = journal.committedNextMetadata
        if (committedMeta != null) {
          // Punto di commit 2PC gia' raggiunto prima del crash: completa durabilmente la scrittura
          // del sidecar `committedNextMetadata` e ritira il WAL per ultimo (mai perdita di baseline!).
          val committedOk = try {
            syncStore.commitPendingApplyMetadataStrict(committedMeta)
            syncStore.deleteApplyRollbackWalStrict()
            pendingApplyRollback = null
            true
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            false
          }
          if (!committedOk) return false
        } else {
          val drained = try {
            drainApplyRollbackJournal(observedWipe, journal)
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            false
          }
          if (!drained) return false
        }
      }
    }

    // 1b. Rimuove eventuali file di staging `.tmp` orfani del WAL lasciati da un crash prima del rename.
    try {
      syncStore.cleanOrphanApplyWalTempsStrict()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      publishGateStateAtomic(ready = false, boundAccountId = syncStore.peekPersistedAccountId())
      return false
    }

    // 2. Completa eventuale svuotamento pendente degli store condivisi (cambio A -> B o sidecar/DB corrotto).
    val clearAction = try {
      syncStore.inspectPendingClearAction()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      return false
    }
    when (clearAction) {
      PendingSyncClearAction.None -> Unit
      is PendingSyncClearAction.ClearForAccount -> {
        val obsWipe = wipeGuard.snapshotWipeState()
        val obsSeq = provisionalSequence()
        if (!isStorageReady() || obsSeq % 2L != 0L) return false
        val cleared = try {
          clearSharedPersonalStoresForSwitch(
            observedWipeState = obsWipe,
            observedProvisionalSeq = obsSeq,
            boundGen = clearAction.generation,
            accountId = clearAction.accountId,
          )
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          false
        }
        if (!cleared) return false
      }
      PendingSyncClearAction.WipeCorruptOrOrphan -> {
        val obsWipe = wipeGuard.snapshotWipeState()
        val obsSeq = provisionalSequence()
        if (!isStorageReady() || obsSeq % 2L != 0L) return false
        val cleaned = try {
          clearSharedPersonalStoresAndWipeSyncStore(obsWipe, obsSeq)
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          false
        }
        if (!cleaned) return false
      }
    }
    try {
      syncStore.flushPendingStateDirSyncStrict()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      publishGateStateAtomic(ready = false, boundAccountId = syncStore.peekPersistedAccountId())
      return false
    }
    return exitSyncProvisionalWindowIfClean()
  }

  private suspend fun drainApplyRollbackJournal(
    observedWipeState: WipeState?,
    journal: SyncApplyRollbackJournal,
  ): Boolean {
    val obsSeq = provisionalSequence()
    if (!isStorageReady() || obsSeq % 2L != 0L) return false
    val observedSyncGen = syncStore.currentGeneration()
    var stillRemaining: Set<WipeDomain> = journal.remainingDomains
    val finished = wipeGuard.withWipeState { currentState ->
      if (!isStorageReady() || provisionalSequence() != obsSeq || obsSeq % 2L != 0L) {
        return@withWipeState false
      }
      val targetDomains = if (observedWipeState != null) {
        observedWipeState.unClearedDomainsComparedTo(currentState) intersect journal.remainingDomains
      } else {
        journal.remainingDomains
      }
      suppressLocalTriggers.incrementAndGet()
      try {
        stillRemaining = rollbackJournalDomainsInsideGuard(targetDomains, journal)
        if (stillRemaining.isNotEmpty()) {
          val updated = journal.copy(remainingDomains = stillRemaining)
          pendingApplyRollback = PendingSyncRollback(observedWipeState, updated)
          withContext(NonCancellable) {
            runCatching { syncStore.writeApplyRollbackWalIfUnwipedStrict(observedSyncGen, updated) }
          }
          return@withWipeState false
        }
        gateway.syncStorageStrict()
        syncStore.deleteApplyRollbackWalStrict()
        pendingApplyRollback = null
        true
      } finally {
        suppressLocalTriggers.decrementAndGet()
      }
    }
    if (!finished) return false
    try {
      gateway.afterRestore()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      // Riallineamento allarmi best-effort dopo rollback sync.
    }
    return true
  }

  private suspend fun clearSharedPersonalStoresAndWipeSyncStore(
    observedWipeState: WipeState,
    observedProvisionalSeq: Long,
  ): Boolean {
    val cleared = wipeForAccountSwitch(
      shouldWipe = {
        wipeGuard.generation() == observedWipeState.archive &&
          isStorageReady() &&
          provisionalSequence() == observedProvisionalSeq &&
          observedProvisionalSeq % 2L == 0L
      },
    ) { markCleared ->
      suppressLocalTriggers.incrementAndGet()
      try {
        clearAllSharedStoresInsideGuard(markCleared)
        activeSession.set(null)
        syncStore.wipeStrict()
      } finally {
        suppressLocalTriggers.decrementAndGet()
      }
    }
    if (!cleared) return false
    try {
      gateway.afterRestore()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      // Best-effort post-clear reschedule.
    }
    return true
  }

  /** Il ritiro sul polso parte solo dopo il rilascio del guardiano, anche se
   * una delle cancellazioni successive all'archivio locale è fallita. */
  private suspend fun wipeForAccountSwitch(
    shouldWipe: suspend () -> Boolean,
    clear: suspend ((WipeDomain) -> Unit) -> Unit,
  ): Boolean = try {
    wipeGuard.wipeWithDomainMarkersIf(shouldWipe, clear)
  } finally {
    afterAccountSwitchClear()
  }

  private suspend fun clearAllSharedStoresInsideGuard(markCleared: (WipeDomain) -> Unit) {
    // Come gli altri archivi, anche quello del polso va svuotato prima di aprire il nuovo account.
    onAccountSwitchClear()
    gateway.replaceObservations(emptyList())
    markCleared(WipeDomain.OBSERVATIONS)
    gateway.replacePlaces(emptyList())
    markCleared(WipeDomain.PLACES)
    gateway.replaceRoutines(emptyList())
    markCleared(WipeDomain.ROUTINES)
    gateway.replaceUnitOverrides(UnitOverrides())
    markCleared(WipeDomain.UNITS)
    gateway.replaceNotificationSettings(NotificationSettings())
    markCleared(WipeDomain.NOTIFICATIONS)
    gateway.replaceHomeLayoutOrder(emptyList())
    markCleared(WipeDomain.HOME_LAYOUT)
    gateway.replaceAppearanceSettings(AppearanceSettings())
    markCleared(WipeDomain.APPEARANCE)
    gateway.replaceSamplingSettings(SamplingSettings())
    markCleared(WipeDomain.SAMPLING)
    gateway.replaceFusionOnlyProviderId(null)
    markCleared(WipeDomain.FUSION_ONLY)
    gateway.replaceAriaIncludePageByDefault(true)
    markCleared(WipeDomain.ARIA_PREFS)
    gateway.syncStorageStrict()
  }

  /** Vero se c'e' un sync locale pendente richiesto mentre un altro giro era in esecuzione. */
  internal fun consumePendingFollowup(): Boolean = pendingFollowupWhileRunning.getAndSet(false)

  /**
   * Avvia l'osservazione reattiva di account e store locali (dopo `backupService.recoverOnStartup()`).
   * Ogni cambio locale mentre l'utente e' connesso e fuori da restore provvisorio accoda un sync
   * con debounce; eventuali eccezioni I/O transitorie non uccidono mai i collector.
   */
  @OptIn(FlowPreview::class)
  fun startMonitoring(
    scope: CoroutineScope,
    accountStates: Flow<AccountState>,
    localChangeSignals: List<Flow<Any?>>,
  ) {
    scope.launch(dispatcher) {
      var activeAccountSyncJob: Job? = null
      var activeAccountSyncId: String? = null
      accountStates.collect { state ->
        try {
          when (state) {
            is AccountState.SignedIn -> {
              val id = state.profile.id.takeIf { it.isNotBlank() } ?: return@collect
              cancelActiveNetworkRoundIfDifferent(id)
              if (activeAccountSyncId != null && activeAccountSyncId != id) {
                activeAccountSyncJob?.cancel()
              }
              if (isStorageReady() && provisionalSequence() % 2L == 0L) {
                schedulePeriodicSync()
                // Non blocca MAI il collector `accountStates` su un giro di rete: un cambio account
                // `A -> B` o `SignedOut` viene sempre osservato all'istante! Se un giro per lo stesso
                // account e' gia' attivo, segnala un follow-up senza perdere il riferimento al Job.
                if (activeAccountSyncId == id && activeAccountSyncJob?.isActive == true) {
                  pendingFollowupWhileRunning.set(true)
                } else {
                  activeAccountSyncId = id
                  activeAccountSyncJob = scope.launch(dispatcher) {
                    try {
                      runSync(expectedAccountId = id, refreshAccount = false)
                    } catch (ce: CancellationException) {
                      throw ce
                    } catch (_: Exception) {
                      // Resiliente a errori I/O transitori.
                    }
                  }
                }
              }
            }
            AccountState.SignedOut -> {
              cancelActiveNetworkRoundIfDifferent(null)
              activeAccountSyncJob?.cancel()
              activeAccountSyncId = null
              cancelBackgroundSync()
              publishNonActive(SyncUiMode.SignedOut)
            }
            AccountState.NoStore -> {
              cancelActiveNetworkRoundIfDifferent(null)
              activeAccountSyncJob?.cancel()
              activeAccountSyncId = null
              cancelBackgroundSync()
              publishNonActive(SyncUiMode.NoStore)
            }
            is AccountState.StoreTooOld -> {
              cancelActiveNetworkRoundIfDifferent(null)
              activeAccountSyncJob?.cancel()
              activeAccountSyncId = null
              cancelBackgroundSync()
              publishNonActive(SyncUiMode.StoreTooOld)
            }
          }
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: Exception) {
          // Non interrompere mai il collector reattivo per errori I/O transitori su disco.
        }
      }
    }
    if (localChangeSignals.isNotEmpty()) {
      scope.launch(dispatcher) {
        localChangeSignals.map { it.drop(1) }.merge()
          .debounce(LOCAL_CHANGE_DEBOUNCE_MILLIS)
          .collect {
            try {
              if (suppressLocalTriggers.get() > 0) return@collect
              if (!isStorageReady() || !syncStorageReady.value || isSyncProvisional() || provisionalSequence() % 2L != 0L) return@collect
              if (account.currentCachedState() !is AccountState.SignedIn) return@collect
              if (_state.value.mode == SyncUiMode.PendingStoreGrant) return@collect
              val remainingRetry = retryNotBeforeWallMillis.get() - wall()
              if (remainingRetry > 0L) {
                scheduleRetryAfterSync(remainingRetry)
                return@collect
              }
              if (syncRunning.get()) {
                // Non sostituisce mai un worker in corso: imposta il flag cosi' il giro/worker lo raccoglie.
                pendingFollowupWhileRunning.set(true)
              } else {
                scheduleBackgroundSync()
              }
            } catch (ce: CancellationException) {
              throw ce
            } catch (_: Exception) {
              // Collector resiliente a errori transitori dello scheduler.
            }
          }
      }
    }
  }

  override suspend fun syncNow(expectedAccountId: String?) {
    val scope = manualSyncScope
    if (scope != null) {
      scope.async {
        runSync(expectedAccountId = expectedAccountId, refreshAccount = true)
      }.await()
    } else {
      runSync(expectedAccountId = expectedAccountId, refreshAccount = true)
    }
  }

  /**
   * Esegue un ciclo completo di sincronizzazione multi-dispositivo serializzato sotto [syncOpMutex]
   * sempre sul [dispatcher] di I/O (mai sul thread principale UI). Non lancia eccezioni di rete,
   * I/O o wipe: restituisce sempre un [SyncRunOutcome] esplicito e non lascia MAI lo stato UI su
   * `SyncState.SYNCING`.
   */
  suspend fun runSync(
    expectedAccountId: String? = null,
    refreshAccount: Boolean = true,
  ): SyncRunOutcome {
    if (expectedAccountId != null && expectedAccountId.isNotBlank()) {
      cancelActiveNetworkRoundIfDifferent(expectedAccountId)
    }
    return withContext(dispatcher) {
      syncOpMutex.withLock {
        if (!isStorageReady() || provisionalSequence() % 2L != 0L) {
          return@withLock SyncRunOutcome.ProvisionalOrRecovering
        }
        // Prima di qualsiasi sincronizzazione, drena eventuali WAL di rollback apply, clear o fsync pendenti.
        if ((hasPendingStorageRecovery() || isSyncProvisional() || syncStore.needsStartupStateDirSync()) &&
          !recoverPendingSyncStorageLocked()
        ) {
          return@withLock if (!isStorageReady() || provisionalSequence() % 2L != 0L) {
            SyncRunOutcome.ProvisionalOrRecovering
          } else {
            SyncRunOutcome.RetryableStorageIo
          }
        }
      var observedWipeState = wipeGuard.snapshotWipeState()
      var observedWipeGen = observedWipeState.archive
      val observedProvisionalSeq = provisionalSequence()
      if (!isStorageReady() || observedProvisionalSeq % 2L != 0L) {
        return@withLock SyncRunOutcome.ProvisionalOrRecovering
      }

      val effectiveRefresh = refreshAccount || !startupAccountConfirmed.get()
      val accountState = if (effectiveRefresh) {
        liveRefreshAccountStateOrNull() ?: return@withLock SyncRunOutcome.RetryableOffline
      } else {
        account.currentCachedState()
      }

      val signedIn = when (accountState) {
        is AccountState.SignedIn -> accountState
        AccountState.NoStore -> {
          if (effectiveRefresh && !startupAccountConfirmed.get()) {
            startupAccountConfirmed.set(true)
            exitSyncProvisionalWindowIfClean()
          }
          cancelBackgroundSync()
          publishNonActive(SyncUiMode.NoStore)
          return@withLock SyncRunOutcome.NoStore
        }
        is AccountState.StoreTooOld -> {
          if (effectiveRefresh && !startupAccountConfirmed.get()) {
            startupAccountConfirmed.set(true)
            exitSyncProvisionalWindowIfClean()
          }
          cancelBackgroundSync()
          publishNonActive(SyncUiMode.StoreTooOld)
          return@withLock SyncRunOutcome.StoreTooOld
        }
        AccountState.SignedOut -> {
          if (effectiveRefresh && !startupAccountConfirmed.get()) {
            startupAccountConfirmed.set(true)
            exitSyncProvisionalWindowIfClean()
          }
          cancelBackgroundSync()
          publishNonActive(SyncUiMode.SignedOut)
          return@withLock SyncRunOutcome.SignedOut
        }
      }
      val accountId = signedIn.profile.id.takeIf { it.isNotBlank() } ?: run {
        publishNonActive(SyncUiMode.SignedOut)
        return@withLock SyncRunOutcome.SignedOut
      }
      if (expectedAccountId != null && expectedAccountId != accountId) {
        return@withLock SyncRunOutcome.WipedOrSwitched
      }

      // Sia sulla PRIMA associazione (sidecar assente) sia su cambio account A -> B / corruzione,
      // esige sempre conferma LIVE conclusiva dallo Store prima di persistere l'ownership (impedisce
      // che una cache stantia A fissi un ownership errato che poi fa cancellare i dati a B).
      val needsLiveBindConfirmation = !syncStore.isAlreadyBoundTo(accountId)
      if (needsLiveBindConfirmation) {
        val confirmedLive = liveRefreshAccountStateOrNull()
          ?: return@withLock SyncRunOutcome.RetryableOffline
        if (confirmedLive !is AccountState.SignedIn || confirmedLive.profile.id != accountId) {
          return@withLock SyncRunOutcome.WipedOrSwitched
        }
      }

      // Se e' necessario un cambio account o reset, chiude la finestra provvisoria PRIMA di
      // aggiornare `boundAccountId`, cosi' nessun lettore puo' osservare `(ready=true, bound=B)` con dati di A!
      val willSwitchReset = syncStore.wouldRequireSwitchResetFor(accountId)
      if (willSwitchReset) {
        enterSyncProvisionalWindow()
      }

      // Registra subito l'ownership dell'account osservato (atomico in-place su cambio account,
      // con `pendingLocalClearForSwitch = true` se A -> B o recupero fail-closed).
      val observedPrepared = try {
        syncStore.recordObservedAccount(accountId)
      } catch (_: SyncStoreInvalidatedException) {
        if (willSwitchReset) exitSyncProvisionalWindowIfClean()
        return@withLock SyncRunOutcome.WipedOrSwitched
      } catch (_: IOException) {
        refreshSyncStorageReady()
        return@withLock SyncRunOutcome.RetryableStorageIo
      } catch (_: SQLiteException) {
        refreshSyncStorageReady()
        return@withLock SyncRunOutcome.RetryableStorageIo
      }

      // Se e' in corso un cambio account A -> B o recupero fail-closed, pubblica atomicamente
      // `(ready = false, boundAccountId = accountId)` e SVUOTA tutti gli store condivisi (incluse
      // le osservazioni + eventuali file DB SQLite residui del vecchio account) PRIMA di qualsiasi
      // ritorno anticipato (`PendingStoreGrant` / `Locked` / `NoE2e` / offline) o pull di rete.
      if (observedPrepared.metadata.pendingLocalClearForSwitch) {
        enterSyncProvisionalWindow()
        publishGateStateAtomic(ready = false, boundAccountId = accountId)
        retryNotBeforeWallMillis.set(0L)
        val cleared = try {
          clearSharedPersonalStoresForSwitch(
            observedWipeState = observedWipeState,
            observedProvisionalSeq = observedProvisionalSeq,
            boundGen = observedPrepared.generation,
            accountId = accountId,
          )
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: SyncStoreInvalidatedException) {
          false
        } catch (_: IOException) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.RetryableStorageIo
        } catch (_: SQLiteException) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.RetryableStorageIo
        }
        if (!cleared) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.WipedOrSwitched
        }
        startupAccountConfirmed.set(true)
        exitSyncProvisionalWindowIfClean()
        // Lo switch clear ha avanzato `wipeGuard.generation()` per invalidare eventuali backup
        // concorrenti di A: ri-fotografa lo stato post-clear per il resto del giro di B!
        observedWipeState = wipeGuard.snapshotWipeState()
        observedWipeGen = observedWipeState.archive
      } else {
        if (effectiveRefresh && !startupAccountConfirmed.get()) {
          startupAccountConfirmed.set(true)
        }
        if (willSwitchReset) {
          exitSyncProvisionalWindowIfClean()
        } else {
          onSyncProvisionalChanged(isSyncProvisional() || !accountGateOpen())
          publishGateStateAtomic(ready = !hasPendingStorageRecovery() && !isSyncProvisional(), boundAccountId = accountId)
        }
      }

      // Rispetta eventuale finestra `Retry-After` (HTTP 429) su TUTTI gli entry point (avvio, manuale, worker).
      val activeRetryDeadline = maxOf(retryNotBeforeWallMillis.get(), observedPrepared.metadata.retryNotBeforeMillis)
      val remainingRetryMs = activeRetryDeadline - wall()
      if (remainingRetryMs > 0L) {
        retryNotBeforeWallMillis.set(activeRetryDeadline)
        // Se la persistenza precedente della scadenza era fallita su disco, riprova in modo stretto prima di uscire.
        if (activeRetryDeadline > observedPrepared.metadata.retryNotBeforeMillis) {
          try {
            syncStore.updateMetadata(observedPrepared.generation, accountId) { meta ->
              if (meta.retryNotBeforeMillis >= activeRetryDeadline) {
                meta
              } else {
                meta.copy(retryNotBeforeMillis = activeRetryDeadline)
              }
            }
          } catch (_: SyncStoreInvalidatedException) {
            return@withLock SyncRunOutcome.WipedOrSwitched
          } catch (_: IOException) {
            refreshSyncStorageReady()
            return@withLock SyncRunOutcome.RetryableStorageIo
          } catch (_: SQLiteException) {
            refreshSyncStorageReady()
            return@withLock SyncRunOutcome.RetryableStorageIo
          }
        }
        val waitingStatus = SyncOverview(failure = SyncFailure.RetryLater(remainingRetryMs))
        publishActive(accountId, waitingStatus)
        val scheduledHere = FluidWeatherSyncWorker.activeRetryAfterWorkers.get() == 0
        if (scheduledHere) {
          scheduleRetryAfterSync(remainingRetryMs)
        }
        return@withLock SyncRunOutcome.RetryableLater(remainingRetryMs, alreadyScheduled = scheduledHere)
      }

      // Verifica disponibilita' chiavi E2E e lega la chiave del giro alla sessione LIVE.
      val initialKeyOk = when (val keyRes = account.appKeys()) {
        is AppKeyResult.Ok -> keyRes
        AppKeyResult.NoE2e -> {
          publishNonActive(SyncUiMode.NoE2e, accountId)
          return@withLock SyncRunOutcome.NoE2e
        }
        AppKeyResult.Locked, AppKeyResult.NeedsDoor -> {
          publishNonActive(SyncUiMode.Locked, accountId)
          return@withLock SyncRunOutcome.Locked
        }
        AppKeyResult.NotAllowed -> {
          publishNonActive(SyncUiMode.PendingStoreGrant, accountId)
          return@withLock SyncRunOutcome.PendingStoreGrant
        }
        AppKeyResult.SignedOut -> {
          cancelBackgroundSync()
          publishNonActive(SyncUiMode.SignedOut)
          return@withLock SyncRunOutcome.SignedOut
        }
        AppKeyResult.NoStore -> {
          cancelBackgroundSync()
          publishNonActive(SyncUiMode.NoStore)
          return@withLock SyncRunOutcome.NoStore
        }
      }
      val roundKeyEpoch = initialKeyOk.current
      val roundKeyBytes = initialKeyOk.keys[roundKeyEpoch]?.copyOf()
        ?: run {
          publishNonActive(SyncUiMode.Locked, accountId)
          return@withLock SyncRunOutcome.Locked
        }
      // Conferma LIVE conclusiva dopo `appKeys()` (mai fallback su cache).
      val postKeyState = liveRefreshAccountStateOrNull()
        ?: return@withLock SyncRunOutcome.RetryableOffline
      if (postKeyState !is AccountState.SignedIn || postKeyState.profile.id != accountId) {
        return@withLock SyncRunOutcome.WipedOrSwitched
      }

      // Prepara e verifica ownership (sidecar + tag SQLite `__fw_owner`) PRIMA della prima transazione.
      val (session, preparedMeta) = try {
        ensureSessionForAccount(accountId)
      } catch (_: SyncStoreInvalidatedException) {
        return@withLock SyncRunOutcome.WipedOrSwitched
      } catch (_: IOException) {
        refreshSyncStorageReady()
        return@withLock SyncRunOutcome.RetryableStorageIo
      } catch (_: SQLiteException) {
        refreshSyncStorageReady()
        return@withLock SyncRunOutcome.RetryableStorageIo
      }
      if (preparedMeta.pendingLocalClearForSwitch) {
        enterSyncProvisionalWindow()
        publishGateStateAtomic(ready = false, boundAccountId = accountId)
        val cleared = try {
          clearSharedPersonalStoresForSwitch(
            observedWipeState = observedWipeState,
            observedProvisionalSeq = observedProvisionalSeq,
            boundGen = session.boundGeneration,
            accountId = accountId,
          )
        } catch (ce: CancellationException) {
          throw ce
        } catch (_: SyncStoreInvalidatedException) {
          false
        } catch (_: IOException) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.RetryableStorageIo
        } catch (_: SQLiteException) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.RetryableStorageIo
        }
        if (!cleared) {
          refreshSyncStorageReady()
          return@withLock SyncRunOutcome.WipedOrSwitched
        }
        exitSyncProvisionalWindowIfClean()
        observedWipeState = wipeGuard.snapshotWipeState()
        observedWipeGen = observedWipeState.archive
      }
      val effectiveStartMeta = try {
        syncStore.readMetadata(session.boundGeneration, accountId)
      } catch (_: IOException) {
        return@withLock SyncRunOutcome.RetryableStorageIo
      } ?: return@withLock SyncRunOutcome.WipedOrSwitched

      val boundGen = session.boundGeneration
      val fluidSync = session.engine
      val roundGuard = RoundGuard(
        accountId = accountId,
        observedWipeGen = observedWipeGen,
        observedProvisionalSeq = observedProvisionalSeq,
        boundGen = boundGen,
      )

      var publishedTerminalState = false
      var scheduleFollowupOnExit = false
      syncRunning.set(true)
      activeRoundGuard.set(roundGuard)
      activeRoundKey.set(roundKeyEpoch to roundKeyBytes)
      publishSyncing(accountId, fluidSync.overview.value)

      try {
        if (!isStillValidWithCachedAccount(roundGuard)) {
          return@withLock SyncRunOutcome.WipedOrSwitched
        }

        val placesSpace = fluidSync.space(FluidWeatherSyncSpaces.PLACES)
        val routinesSpace = fluidSync.space(FluidWeatherSyncSpaces.ROUTINES)
        val prefsSpace = fluidSync.space(FluidWeatherSyncSpaces.PREFERENCES)
        placesSpace.load()
        routinesSpace.load()
        prefsSpace.load()

        var workingMeta = effectiveStartMeta
        val initialLocal = wipeGuard.withWipeState { currentState ->
          if (currentState.archive != observedWipeState.archive || !isStorageAndGenValid(roundGuard)) {
            return@withWipeState null
          }
          workingMeta = recoverRecreatedFiles(roundGuard.boundGen, effectiveStartMeta)
          readLocalSnapshotOrNull(roundGuard)
        } ?: return@withLock SyncRunOutcome.WipedOrSwitched

        var totalPushed = 0
        var totalPulled = 0
        var observedRetryLater = false
        var observedRetryDeadlineMillis = 0L
        var retryAfterScheduledThisRound = false
        val latestReports = LinkedHashMap<SyncSpaceId, SyncSpaceReport>()
        // Vero solo quando i dati locali di quello spazio sono davvero entrati nel registro in questo giro.
        var placesCaptured = false
        var routinesCaptured = false

        // Passi 1-4 (rete relay) incapsulati in un child async annullabile all'istante da
        // `completeAccountSwitchLocallyIfNeeded(B)` o `wipeLocalSyncStateStrict()`: uno switch A -> B
        // non rimane mai appeso dietro una socket lenta di A!
        val networkOutcome: SyncRunOutcome? = coroutineScope {
          val netDeferred = async(start = CoroutineStart.LAZY) {
            // 1. Spazi non ancora inizializzati: prima riconcilia eventuali cancellazioni locali (places/routines)
            //    o revert di preferenze ancora dirty catturate in un tentativo precedente fallito, poi
            //    PULL PRIMA per proteggere preferenze/dati cloud. Su HTTP 429 registra subito il cooldown
            //    e ferma ogni ulteriore chiamata di rete verso gli spazi rimanenti.
            val uninitializedSpaces = FluidWeatherSyncSpaces.ALL.filter { !workingMeta.isSpaceInitialized(it.value) }
            if (uninitializedSpaces.isNotEmpty()) {
              workingMeta = reconcilePendingLocalIntentsBeforePull(
                boundGen = boundGen,
                accountId = accountId,
                meta = workingMeta,
                local = initialLocal,
                placesSpace = placesSpace,
                routinesSpace = routinesSpace,
                prefsSpace = prefsSpace,
                uninitializedSpaces = uninitializedSpaces,
              ) ?: return@async SyncRunOutcome.WipedOrSwitched

              for (spaceId in uninitializedSpaces) {
                val report = fluidSync.space(spaceId).sync()
                latestReports[spaceId] = report
                totalPushed += report.pushed
                totalPulled += report.pulled
                val fail = report.failure
                if (fail is SyncFailure.RetryLater) {
                  val targetDeadline = wall() + fail.afterMillis.coerceIn(1_000L, 3_600_000L)
                  val (mergedDeadline, scheduled) = recordRetryLaterAtDeadline(
                    boundGen = boundGen,
                    accountId = accountId,
                    targetDeadlineMillis = targetDeadline,
                    shouldScheduleNow = !retryAfterScheduledThisRound,
                  )
                  observedRetryDeadlineMillis = maxOf(observedRetryDeadlineMillis, mergedDeadline)
                  if (scheduled) retryAfterScheduledThisRound = true
                  observedRetryLater = true
                  break
                }
                if (fail != null && isFatalSessionFailure(fail)) {
                  publishedTerminalState = true
                  return@async handleFailure(accountId, boundGen, fluidSync, fail, retryAfterScheduledThisRound)
                }
              }
              if (!isStillValidWithCachedAccount(roundGuard)) {
                return@async SyncRunOutcome.WipedOrSwitched
              }
            }

            // 2. Cattura differenziale locale -> CRDT in 2 fasi per i soli spazi idonei (saltata se 429):
            //    - se `adoptLocalOnInitialSync == false`, nessuno spazio non inizializzato cattura dati locali;
            //    - se `profile_v1` e' parcheggiato in `unreadable`, non viene mai sovrascritto;
            //    - dopo un clear switch (`lastPrefs == DEFAULTS`), se B ha modificato preferenze prima del
            //      primo sync cattura i soli campi diversi da `DEFAULTS`; se B non ha toccato nulla lascia
            //      il cloud vuoto intatto.
            if (!observedRetryLater) {
              val canCapturePlaces = workingMeta.isSpaceInitialized(FluidWeatherSyncSpaces.PLACES.value) ||
                (workingMeta.adoptLocalOnInitialSync && latestReports[FluidWeatherSyncSpaces.PLACES]?.failure == null)
              val canCaptureRoutines = workingMeta.isSpaceInitialized(FluidWeatherSyncSpaces.ROUTINES.value) ||
                (workingMeta.adoptLocalOnInitialSync && latestReports[FluidWeatherSyncSpaces.ROUTINES]?.failure == null)
              val prefsParked = FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID in prefsSpace.state.value.unreadable
              val remoteHasPrefs = prefsParked ||
                prefsSpace.state.value.records.containsKey(FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID)
              val postSwitchCleanPrefs = workingMeta.lastPrefs == SyncedPrefsSnapshot.DEFAULTS &&
                !workingMeta.isSpaceInitialized(FluidWeatherSyncSpaces.PREFERENCES.value)
              val canCapturePrefs = !prefsParked && (
                workingMeta.isSpaceInitialized(FluidWeatherSyncSpaces.PREFERENCES.value) ||
                  (workingMeta.adoptLocalOnInitialSync &&
                    latestReports[FluidWeatherSyncSpaces.PREFERENCES]?.failure == null &&
                    if (postSwitchCleanPrefs) {
                      initialLocal.prefs != SyncedPrefsSnapshot.DEFAULTS
                    } else {
                      !remoteHasPrefs
                    })
                )

              if (canCapturePlaces || canCaptureRoutines || canCapturePrefs) {
                workingMeta = captureLocalToSpacesCrashSafe(
                  boundGen = boundGen,
                  accountId = accountId,
                  meta = workingMeta,
                  local = initialLocal,
                  placesSpace = placesSpace,
                  routinesSpace = routinesSpace,
                  prefsSpace = prefsSpace,
                  capturePlaces = canCapturePlaces,
                  captureRoutines = canCaptureRoutines,
                  capturePrefs = canCapturePrefs,
                ) ?: return@async SyncRunOutcome.WipedOrSwitched
                placesCaptured = canCapturePlaces
                routinesCaptured = canCaptureRoutines
              }

              // 3. Giro di sincronizzazione per gli spazi gia' inizializzati o con modifiche pendenti da inviare.
              for (spaceId in FluidWeatherSyncSpaces.ALL) {
                val space = fluidSync.space(spaceId)
                val shouldSyncNow = workingMeta.isSpaceInitialized(spaceId.value) ||
                  (latestReports[spaceId]?.failure == null && space.state.value.pending > 0)
                if (!shouldSyncNow) continue
                val report = space.sync()
                latestReports[spaceId] = report
                totalPushed += report.pushed
                totalPulled += report.pulled
                val fail = report.failure
                if (fail is SyncFailure.RetryLater) {
                  val targetDeadline = wall() + fail.afterMillis.coerceIn(1_000L, 3_600_000L)
                  val (mergedDeadline, scheduled) = recordRetryLaterAtDeadline(
                    boundGen = boundGen,
                    accountId = accountId,
                    targetDeadlineMillis = targetDeadline,
                    shouldScheduleNow = !retryAfterScheduledThisRound,
                  )
                  observedRetryDeadlineMillis = maxOf(observedRetryDeadlineMillis, mergedDeadline)
                  if (scheduled) retryAfterScheduledThisRound = true
                  observedRetryLater = true
                  break
                }
                if (fail != null && isFatalSessionFailure(fail)) {
                  publishedTerminalState = true
                  return@async handleFailure(accountId, boundGen, fluidSync, fail, retryAfterScheduledThisRound)
                }
              }

              if (!isStillValidWithCachedAccount(roundGuard)) {
                return@async SyncRunOutcome.WipedOrSwitched
              }
            }
            null
          }
          val roundHandle = ActiveNetworkRound(accountId = accountId, job = netDeferred)
          activeNetworkRound.set(roundHandle)
          try {
            if (!isStillValidWithCachedAccount(roundGuard)) {
              netDeferred.cancel(CancellationException("Sessione cambiata prima della rete"))
              SyncRunOutcome.WipedOrSwitched
            } else {
              netDeferred.await()
            }
          } catch (ce: CancellationException) {
            if (roundHandle.cancelledForSwitch.get() && currentCoroutineContext().isActive) {
              SyncRunOutcome.WipedOrSwitched
            } else {
              throw ce
            }
          } finally {
            activeNetworkRound.compareAndSet(roundHandle, null)
          }
        }
        if (networkOutcome != null) {
          return@withLock networkOutcome
        }

        if (!isStillValidWithCachedAccount(roundGuard)) {
          return@withLock SyncRunOutcome.WipedOrSwitched
        }

        // Rilegge tracker inflight per-spazio e scadenza Retry-After correnti, potando ciascuno
        // spazio SOLO quando `SyncSpace` ha gia' rimosso durabilmente `MetaInflight` su SQLite!
        val latestStoredMeta = syncStore.readMetadata(boundGen, accountId)
          ?: return@withLock SyncRunOutcome.WipedOrSwitched
        val prunedTrackers = pruneClearedInflightTrackers(boundGen, accountId, latestStoredMeta.inflightTrackers)
        workingMeta = workingMeta.copy(
          inflightTrackers = prunedTrackers,
          retryNotBeforeMillis = maxOf(
            latestStoredMeta.retryNotBeforeMillis,
            observedRetryDeadlineMillis,
          ),
          highWaterPlaceId = maxOf(workingMeta.highWaterPlaceId, latestStoredMeta.highWaterPlaceId),
        )

        // 5. Applicazione locale atomica dei soli spazi effettivamente sincronizzati e riusciti con
        //    WAL di rollback durevole catturato atomicamente in `beforeCommit`, HWM pre-Room,
        //    conferma LIVE pre/post-commit e rollback a 3 vie.
        //
        //    Nel primo giro il cloud si legge PRIMA di mandare i dati del telefono. Se in mezzo arriva un 429 su un
        //    altro spazio, la cattura salta: la lista letta non sa niente di quello che c'e' qui (al primo accesso e'
        //    vuota), e applicarla cancellerebbe i luoghi e i Momenti salvati. Si aspetta il giro dopo. Lo stesso se di
        //    quello che si e' ripreso da un backup non c'e' piu' niente: l'ha tolto la persona, e il cloud non lo sa ancora.
        fun neverSent(space: SyncSpaceId, captured: Boolean, toSend: Boolean): Boolean =
          toSend && !captured && workingMeta.adoptLocalOnInitialSync && !workingMeta.isSpaceInitialized(space.value)

        val placesSucceeded = latestReports[FluidWeatherSyncSpaces.PLACES]?.let { it.failure == null } == true &&
          !neverSent(FluidWeatherSyncSpaces.PLACES, placesCaptured, initialLocal.places.isNotEmpty() || workingMeta.placeIdToRecordId.isNotEmpty())
        val routinesSucceeded = latestReports[FluidWeatherSyncSpaces.ROUTINES]?.let { it.failure == null } == true &&
          !neverSent(FluidWeatherSyncSpaces.ROUTINES, routinesCaptured, initialLocal.routines.isNotEmpty() || workingMeta.routineIdToRecordId.isNotEmpty())
        val prefsSucceeded = latestReports[FluidWeatherSyncSpaces.PREFERENCES]?.let { it.failure == null } == true

        var appliedLocally = false
        var needsFollowupSync = false
        if (placesSucceeded || routinesSucceeded || prefsSucceeded) {
          val applyOutcome = applySpacesToLocalWithLiveVerification(
            accountId = accountId,
            observedWipeState = observedWipeState,
            roundGuard = roundGuard,
            roundKeyEpoch = roundKeyEpoch,
            roundKeyBytes = roundKeyBytes,
            capturedLocal = initialLocal,
            baseMeta = workingMeta,
            placesSpace = placesSpace,
            routinesSpace = routinesSpace,
            prefsSpace = prefsSpace,
            applyPlaces = placesSucceeded,
            applyRoutines = routinesSucceeded,
            applyPrefs = prefsSucceeded,
            preserveRetryDeadlineMillis = observedRetryDeadlineMillis,
          ) ?: return@withLock SyncRunOutcome.WipedOrSwitched
          appliedLocally = applyOutcome.appliedLocally
          needsFollowupSync = applyOutcome.needsFollowupSync
        } else if (prunedTrackers != latestStoredMeta.inflightTrackers) {
          syncStore.updateMetadata(boundGen, accountId) { meta ->
            meta.copy(inflightTrackers = pruneClearedInflightTrackers(boundGen, accountId, meta.inflightTrackers))
          }
        }

        // Selezione errore: `RetryLater` (429) ha SEMPRE priorita' (usa la scadenza assoluta fissata sul 429!).
        val maxRetryLater = latestReports.values
          .mapNotNull { it.failure as? SyncFailure.RetryLater }
          .maxOfOrNull { it.afterMillis }
        if (maxRetryLater != null) {
          publishedTerminalState = true
          return@withLock handleFailure(
            accountId = accountId,
            boundGen = boundGen,
            fluidSync = fluidSync,
            failure = SyncFailure.RetryLater(maxRetryLater),
            alreadyScheduledRetryAfter = retryAfterScheduledThisRound,
            observedRetryDeadlineMillis = observedRetryDeadlineMillis,
          )
        }
        val firstFailure = latestReports.values.firstNotNullOfOrNull { it.failure }
        if (firstFailure != null) {
          publishedTerminalState = true
          return@withLock handleFailure(accountId, boundGen, fluidSync, firstFailure, retryAfterScheduledThisRound)
        }

        // Tutto riuscito: azzera eventuale scadenza `Retry-After` (senza auto-cancellare il worker
        // `RETRY_AFTER_NAME` se e' lui stesso in esecuzione!) e controlla backlog inviabile.
        retryNotBeforeWallMillis.set(0L)
        if (FluidWeatherSyncWorker.activeRetryAfterWorkers.get() == 0) {
          cancelRetryAfterSync()
        }
        if (hasRemainingSendableChanges(boundGen, accountId, fluidSync)) {
          needsFollowupSync = true
        }
        if (needsFollowupSync || pendingFollowupWhileRunning.get()) {
          pendingFollowupWhileRunning.set(true)
          scheduleFollowupOnExit = true
        }

        publishedTerminalState = true
        publishActive(accountId, fluidSync.overview.value)
        SyncRunOutcome.Synced(totalPushed, totalPulled, appliedLocally, needsFollowupSync)
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: SyncStoreInvalidatedException) {
        SyncRunOutcome.WipedOrSwitched
      } catch (_: StoreConfirmationTimeout) {
        SyncRunOutcome.RetryableOffline
      } catch (_: IOException) {
        refreshSyncStorageReady()
        SyncRunOutcome.RetryableStorageIo
      } catch (_: SQLiteException) {
        refreshSyncStorageReady()
        SyncRunOutcome.RetryableStorageIo
      } finally {
        activeRoundKey.set(null)
        activeRoundGuard.set(null)
        syncRunning.set(false)
        if (!publishedTerminalState) {
          clearSyncingFallback(accountId, fluidSync)
        }
        if (scheduleFollowupOnExit && FluidWeatherSyncWorker.activeFollowupWorkers.get() == 0) {
          runCatching { scheduleFollowupSync() }
        }
      }
    }
    }
  }

  /**
   * Pulizia stretta su uscita da remoto (`AppGraph.wipeInternalInsideGuard`, sotto `DataWipeGuard.mutex`):
   * - NON acquisisce MAI `syncOpMutex` e NON chiama MAI `PampaAccount` (zero deadlock con `sessionLock`);
   * - annulla immediatamente qualsiasi giro di rete in volo, cancella i job WorkManager, invalida la
   *   generazione e cancella DB SQLite + WAL + SHM + metadati;
   * - propaga `IOException` se un file non e' eliminabile, cosi' R2 ripete il wipe.
   */
  fun wipeLocalSyncStateStrict() {
    cancelActiveNetworkRoundIfDifferent(null)
    runCatching { cancelBackgroundSync() }
    activeRoundKey.set(null)
    activeRoundGuard.set(null)
    activeSession.set(null)
    pendingApplyRollback = null
    pendingFollowupWhileRunning.set(false)
    retryNotBeforeWallMillis.set(0L)
    syncStore.wipeStrict()
    startupAccountConfirmed.set(true)
    val curSeq = _syncProvisionalSequence.get()
    if ((curSeq and 1L) != 0L) {
      _syncProvisionalSequence.set(curSeq + 1L)
    }
    onSyncProvisionalChanged(false)
    publishGateStateAtomic(ready = true, boundAccountId = null, accountConfirmed = true)
    _state.value = SyncUiState(mode = SyncUiMode.SignedOut)
  }

  /**
   * Svuota immediatamente TUTTI gli store personali condivisi (osservazioni, localita', Momenti,
   * le 7 preferenze sincronizzate + barriera WAL SQLite) ed elimina eventuali file SQLite sync
   * residui del vecchio account rimasti dopo un crash fra sidecar e unlink.
   *
   * Eseguita dentro `wipeGuard.wipeWithDomainMarkersIf` cosi' avanza SEMPRE `wipeGuard.generation()`,
   * invalidando qualsiasi `PampaBackupService.backupNow` concorrente in transizioni `A -> B -> A`!
   */
  private suspend fun clearSharedPersonalStoresForSwitch(
    observedWipeState: WipeState,
    observedProvisionalSeq: Long,
    boundGen: Long,
    accountId: String,
  ): Boolean {
    // 1. Elimina prima eventuali file `fluid_sync.db` residui di A rimasti dopo un crash fra
    //    scrittura del sidecar `pendingLocalClearForSwitch = true` e cancellazione del DB vecchio.
    if (!syncStore.deleteSyncDbFilesStrictForPendingSwitch(boundGen, accountId)) {
      return false
    }
    activeSession.set(null)
    val cleared = wipeForAccountSwitch(
      shouldWipe = {
        wipeGuard.generation() == observedWipeState.archive &&
          syncStore.currentGeneration() == boundGen &&
          isStorageReady() &&
          provisionalSequence() == observedProvisionalSeq &&
          observedProvisionalSeq % 2L == 0L
      },
    ) { markCleared ->
      suppressLocalTriggers.incrementAndGet()
      try {
        clearAllSharedStoresInsideGuard(markCleared)
      } finally {
        suppressLocalTriggers.decrementAndGet()
      }
    }
    if (!cleared) return false
    val updated = syncStore.updateMetadata(boundGen, accountId) {
      it.copy(
        pendingLocalClearForSwitch = false,
        adoptLocalOnInitialSync = true,
        lastPrefs = SyncedPrefsSnapshot.DEFAULTS,
        dbOwnershipStamped = false,
        retryNotBeforeMillis = 0L,
      )
    } ?: return false
    try {
      gateway.afterRestore()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      // Riallineamento allarmi best-effort dopo azzeramento store per cambio account.
    }
    return !updated.pendingLocalClearForSwitch
  }

  private fun pruneClearedInflightTrackers(
    boundGen: Long,
    accountId: String,
    trackers: Map<String, InflightBatchTracker>,
  ): Map<String, InflightBatchTracker> {
    if (trackers.isEmpty()) return emptyMap()
    return runCatching {
      val handle = syncStore.handleFor(boundGen, accountId)
      handle.transaction {
        trackers.filterKeys { spaceKey -> meta(spaceKey, "inflight") != null }
      }
    }.getOrDefault(trackers)
  }

  private fun hasRemainingSendableChanges(
    boundGen: Long,
    accountId: String,
    fluidSync: FluidSync,
  ): Boolean = runCatching {
    val handle = syncStore.handleFor(boundGen, accountId)
    FluidWeatherSyncSpaces.ALL.any { spaceId ->
      val parked = fluidSync.space(spaceId).state.value.unreadable.toHashSet()
      handle.transaction {
        records(spaceId.value).any { it.dirty && it.recordId !in parked }
      }
    }
  }.getOrDefault(false)

  private fun clearSyncingFallback(attemptedAccountId: String, fluidSync: FluidSync) {
    when (val cached = account.currentCachedState()) {
      AccountState.NoStore -> publishNonActive(SyncUiMode.NoStore)
      is AccountState.StoreTooOld -> publishNonActive(SyncUiMode.StoreTooOld)
      AccountState.SignedOut -> publishNonActive(SyncUiMode.SignedOut)
      is AccountState.SignedIn -> {
        val liveId = cached.profile.id.takeIf { it.isNotBlank() }
        if (liveId == attemptedAccountId) {
          publishActive(attemptedAccountId, fluidSync.overview.value.copy(syncing = false))
        } else {
          publishNonActive(SyncUiMode.Active, liveId)
        }
      }
    }
  }

  private fun ensureSessionForAccount(accountId: String): Pair<ActiveSession, SyncBridgeMetadata> {
    val prepared = syncStore.prepareForAccount(accountId)
    val current = activeSession.get()
    if (current != null && current.accountId == accountId && current.boundGeneration == prepared.generation) {
      return current to prepared.metadata
    }
    val created = ActiveSession(
      accountId = accountId,
      boundGeneration = prepared.generation,
      engine = buildFluidSync(accountId, prepared.generation),
    )
    activeSession.set(created)
    return created to prepared.metadata
  }

  private fun buildFluidSync(accountId: String, boundGeneration: Long): FluidSync {
    val expectedAccount: () -> String? = { accountId }
    val canSendGuard: suspend () -> Boolean = {
      val round = activeRoundGuard.get()
      round != null &&
        round.accountId == accountId &&
        round.boundGen == boundGeneration &&
        isStorageAndGenValid(round) &&
        (account.currentCachedState() as? AccountState.SignedIn)?.profile?.id == accountId
    }
    val confirmAccountLive: suspend (String) -> Boolean = { expected ->
      if (expected != accountId || !canSendGuard()) {
        false
      } else {
        // Conferma LIVE stretta: un'eccezione di `refreshState()` fallisce chiusa (mai cache).
        val live = liveRefreshAccountStateOrNull()
        live is AccountState.SignedIn && live.profile.id == expected && canSendGuard()
      }
    }
    val baseRelay = relayFactory(expectedAccount, canSendGuard, confirmAccountLive)
    val deleteSafeRelay = DeleteSafeSyncRelay(
      delegate = baseRelay,
      boundGeneration = boundGeneration,
      accountId = accountId,
    )
    return FluidSync(
      store = syncStore.handleFor(boundGeneration, accountId),
      relay = deleteSafeRelay,
      sealer = sealerFactory(expectedAccount, confirmAccountLive) { activeRoundKey.get() },
      node = nodeProvider(),
      wall = wall,
      dispatcher = dispatcher,
      config = config,
      scheduler = SyncScheduler {
        if (syncStore.currentGeneration() == boundGeneration && suppressLocalTriggers.get() == 0) {
          if (syncRunning.get()) {
            // Mai sostituire un worker in corso; il ciclo corrente / worker gestira' il follow-up.
            pendingFollowupWhileRunning.set(true)
          } else {
            scheduleBackgroundSync()
          }
        }
      },
    )
  }

  /**
   * Wrapper [SyncSnapshotRelay] anti-pubblicazione di righe gia' eliminate localmente:
   * - se un push precedente e' fallito PRIMA di trasmettere un solo byte (`SyncNoBytesSentException`),
   *   rimuove dal resend `MetaInflight` qualsiasi create (`baseVersion == 0`) nel frattempo eliminato
   *   localmente, evitando di crearlo mai sul relay;
   * - se un resend `MetaInflight` (da risposta persa) viene accettato per un record gia' eliminato
   *   localmente, invia IMMEDIATAMENTE una lapide (`deleted = true`) prima di tornare a `SyncSpace`,
   *   cosi' la riga e' gia' eliminata sul server anche se il `pull()` subito successivo dovesse fallire.
   */
  private inner class DeleteSafeSyncRelay(
    private val delegate: SyncRelay,
    private val boundGeneration: Long,
    private val accountId: String,
  ) : SyncSnapshotRelay {

    private fun isLocallyDeleted(space: SyncSpaceId, recordId: String): Boolean = runCatching {
      syncStore.handleFor(boundGeneration, accountId).transaction {
        record(space.value, recordId)?.local?.isDeleted == true
      }
    }.getOrDefault(false)

    private fun currentMaxJournalSeqByRecord(space: SyncSpaceId, recordIds: Set<String>): Map<String, Long> = runCatching {
      syncStore.handleFor(boundGeneration, accountId).transaction {
        val out = LinkedHashMap<String, Long>()
        for (entry in journal(space.value)) {
          if (entry.recordId in recordIds) {
            val prev = out[entry.recordId]
            if (prev == null || entry.seq > prev) {
              out[entry.recordId] = entry.seq
            }
          }
        }
        out
      }
    }.getOrDefault(emptyMap())

    override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
      delegate.pull(space, since, limit)

    override suspend fun pullSnapshot(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
      if (delegate is SyncSnapshotRelay) {
        delegate.pullSnapshot(space, since, limit)
      } else {
        delegate.pull(space, since, limit)
      }

    override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
      val currentMeta = syncStore.readMetadata(boundGeneration, accountId)
      val existingTracker = currentMeta?.inflightTrackers?.get(space.value)
        ?.takeIf { it.idempotencyKey == batch.idempotencyKey }
      val alreadyPossiblyTransmitted = existingTracker?.possiblyTransmitted == true
      val batchRecordIds = batch.changes.mapTo(HashSet()) { it.recordId }

      val effectiveOmitted: Set<String>
      val effectiveCapturedSeqs: Map<String, Long>
      val effectiveBatch: SyncPushBatch
      if (alreadyPossiblyTransmitted) {
        // Il batch (gia' filtrato o completo) puo' aver raggiunto il server in un tentativo precedente:
        // rigioca ESATTAMENTE lo stesso wire batch (preservando `omittedRecordIds` senza mai cambiare
        // il payload sotto la stessa chiave di idempotenza!).
        effectiveOmitted = existingTracker!!.omittedRecordIds
        effectiveCapturedSeqs = existingTracker.capturedMaxSeqByRecord
        effectiveBatch = if (effectiveOmitted.isEmpty()) {
          batch
        } else {
          val kept = batch.changes.filterNot { it.recordId in effectiveOmitted }
          if (kept.isEmpty()) {
            return SyncPushResult(accepted = emptyList(), conflicts = emptyList())
          }
          SyncPushBatch(batch.idempotencyKey, kept)
        }
      } else {
        // Primo invio assoluto oppure tentativo precedente fallito con `SyncNoBytesSentException` (zero byte
        // sul cavo): puo' omettere in sicurezza sia i create eliminati localmente sia qualsiasi record
        // superato da una modifica/revert locale piu' recente nel journal (cosi' un valore annullato
        // come FAHRENHEIT -> CELSIUS non tocca MAI il relay, nemmeno se il pull successivo fallisce!).
        val currentSeqs = currentMaxJournalSeqByRecord(space, batchRecordIds)
        val prevSeqs = existingTracker?.capturedMaxSeqByRecord.orEmpty()
        val omitted = LinkedHashSet<String>(existingTracker?.omittedRecordIds.orEmpty())
        val kept = ArrayList<SyncPushChange>(batch.changes.size)
        for (change in batch.changes) {
          val prevSeq = prevSeqs[change.recordId]
          val curSeq = currentSeqs[change.recordId]
          val supersededLocally = existingTracker != null &&
            prevSeq != null &&
            curSeq != null &&
            curSeq > prevSeq
          if (change.recordId in omitted ||
            supersededLocally ||
            (change.baseVersion == 0L && !change.deleted && isLocallyDeleted(space, change.recordId))
          ) {
            omitted += change.recordId
          } else {
            kept += change
          }
        }
        if (kept.isEmpty()) {
          // Persiste l'omissione completa SENZA rimuovere il tracker prima che `SyncSpace.applyPush`
          // azzeri `MetaInflight` su SQLite: un crash prima di quella rimozione trovera' ancora
          // `omittedRecordIds` completo e non inviera' mai al relay il vecchio valore annullato!
          // Il tracker verra' potato solo dopo la rimozione di `MetaInflight` in `pruneClearedInflightTrackers()`.
          syncStore.updateMetadata(boundGeneration, accountId) { meta ->
            meta.copy(
              inflightTrackers = meta.inflightTrackers + (
                space.value to InflightBatchTracker(
                  idempotencyKey = batch.idempotencyKey,
                  possiblyTransmitted = false,
                  omittedRecordIds = omitted,
                  capturedMaxSeqByRecord = prevSeqs,
                )
              ),
            )
          }
          return SyncPushResult(accepted = emptyList(), conflicts = emptyList())
        }
        effectiveOmitted = omitted
        effectiveCapturedSeqs = buildMap {
          for (change in kept) {
            val seq = prevSeqs[change.recordId] ?: currentSeqs[change.recordId]
            if (seq != null) put(change.recordId, seq)
          }
        }
        effectiveBatch = if (kept.size != batch.changes.size) {
          SyncPushBatch(batch.idempotencyKey, kept)
        } else {
          batch
        }
      }

      // Persiste durabilmente il tracker per-spazio con `possiblyTransmitted = true` e `omittedRecordIds`
      // PRIMA di aprire la trasmissione: un crash a meta' socket o un errore ambiguo non potra' MAI
      // declassare questo batch ne' far riapparire sul cavo un record gia' omesso!
      if (!alreadyPossiblyTransmitted) {
        syncStore.updateMetadata(boundGeneration, accountId) { meta ->
          meta.copy(
            inflightTrackers = meta.inflightTrackers + (
              space.value to InflightBatchTracker(
                idempotencyKey = batch.idempotencyKey,
                possiblyTransmitted = true,
                omittedRecordIds = effectiveOmitted,
                capturedMaxSeqByRecord = effectiveCapturedSeqs,
              )
            ),
          )
        }
      }

      val result = try {
        delegate.push(space, effectiveBatch)
      } catch (e: SyncRelayException) {
        if (!alreadyPossiblyTransmitted && hasCause<SyncNoBytesSentException>(e)) {
          // Tentativo fallito PRIMA di scrivere un solo byte: declassa in sicurezza a non-trasmesso
          // mantenendo `omittedRecordIds` e `capturedMaxSeqByRecord` per rilevare eventuali revert!
          syncStore.updateMetadata(boundGeneration, accountId) { meta ->
            meta.copy(
              inflightTrackers = meta.inflightTrackers + (
                space.value to InflightBatchTracker(
                  idempotencyKey = batch.idempotencyKey,
                  possiblyTransmitted = false,
                  omittedRecordIds = effectiveOmitted,
                  capturedMaxSeqByRecord = effectiveCapturedSeqs,
                )
              ),
            )
          }
        }
        throw e
      }

      // Se un resend di un batch gia' trasmesso in passato ha confermato (o riportato in conflitto
      // come vivo) un record che l'utente ha nel frattempo eliminato localmente, pubblica subito la
      // lapide gestendo eventuali conflitti di versione e SENZA mai ingoiare errori di rete/relay:
      // se la lapide fallisce, rilancia cosi' `SyncSpace` conserva `MetaInflight` e ritenta!
      val sentById = effectiveBatch.changes.associateBy { it.recordId }
      val pendingTombstones = LinkedHashMap<String, Long>()
      for (accepted in result.accepted) {
        val sent = sentById[accepted.recordId] ?: continue
        if (!sent.deleted && isLocallyDeleted(space, accepted.recordId)) {
          pendingTombstones[accepted.recordId] = accepted.version
        }
      }
      for (conflict in result.conflicts) {
        val sent = sentById[conflict.recordId] ?: continue
        if (!sent.deleted && !conflict.deleted && isLocallyDeleted(space, conflict.recordId)) {
          pendingTombstones[conflict.recordId] = conflict.version
        }
      }

      var tombAttempt = 0
      while (pendingTombstones.isNotEmpty()) {
        tombAttempt++
        val tombChanges = pendingTombstones.entries.map { (recId, baseVer) ->
          SyncPushChange(
            recordId = recId,
            baseVersion = baseVer,
            deleted = true,
            payload = null,
          )
        }
        // Chiave d'idempotenza unica per ogni tentativo di lapide: impedisce al relay di rigiocare
        // dalla cache di idempotenza un vecchio conflitto di un giro precedente con `tombAttempt = 1`!
        val tombResult = delegate.push(
          space,
          SyncPushBatch("${batch.idempotencyKey}:tomb:${generateOpaqueId("")}", tombChanges),
        )
        for (acc in tombResult.accepted) {
          pendingTombstones.remove(acc.recordId)
        }
        for (conf in tombResult.conflicts) {
          if (conf.deleted) {
            pendingTombstones.remove(conf.recordId)
          } else {
            pendingTombstones[conf.recordId] = conf.version
          }
        }
        if (pendingTombstones.isNotEmpty() && tombAttempt >= MAX_COMPENSATING_TOMBSTONE_ATTEMPTS) {
          throw SyncRelayException(
            SyncFailure.Offline,
            IOException("Lapide compensativa non confermata dopo $tombAttempt tentativi"),
          )
        }
      }

      // NON rimuovere ancora `inflightTrackers[space.value]`: se il processo cade prima che
      // `SyncSpace` rimuova `MetaInflight` su SQLite, il tracker deve restare marcato
      // `possiblyTransmitted = true` finche' `pruneClearedInflightTrackers()` non lo pota a fine giro!
      return result
    }
  }

  private inline fun <reified T : Throwable> hasCause(t: Throwable): Boolean {
    var cur: Throwable? = t
    while (cur != null) {
      if (cur is T) return true
      cur = cur.cause
    }
    return false
  }

  /** Conferma LIVE conclusiva con Pampa Store: `null` su `unavailable`/errore (mai cache stantia!). */
  private suspend fun liveRefreshAccountStateOrNull(): AccountState? = try {
    account.refreshStateStrict()
  } catch (ce: CancellationException) {
    throw ce
  } catch (_: Exception) {
    null
  }

  /** Verifica invarianti locali senza MAI toccare la facade `PampaAccount` (sicura dentro `DataWipeGuard`). */
  private fun isStorageAndGenValid(round: RoundGuard): Boolean {
    if (wipeGuard.generation() != round.observedWipeGen) return false
    if (syncStore.currentGeneration() != round.boundGen) return false
    if (!isStorageReady()) return false
    if (provisionalSequence() != round.observedProvisionalSeq || round.observedProvisionalSeq % 2L != 0L) return false
    return true
  }

  /** Da chiamare SOLO fuori da `DataWipeGuard`. */
  private fun isStillValidWithCachedAccount(round: RoundGuard): Boolean {
    if (!isStorageAndGenValid(round)) return false
    val liveId = (account.currentCachedState() as? AccountState.SignedIn)?.profile?.id
    return liveId == round.accountId
  }

  /** Conferma LIVE stretta (fuori da `DataWipeGuard`) sia prima sia dopo `appKeys()` (mai cache). */
  private suspend fun confirmLiveSessionAndKey(
    accountId: String,
    round: RoundGuard,
    expectedEpoch: Int,
    expectedKeyBytes: ByteArray,
  ): Boolean {
    if (!isStorageAndGenValid(round)) return false
    val liveBefore = liveRefreshAccountStateOrNull()
    if (liveBefore !is AccountState.SignedIn || liveBefore.profile.id != accountId) return false
    currentCoroutineContext().ensureActive()
    val liveKeys = try {
      account.appKeys()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      return false
    }
    val keyOk = liveKeys is AppKeyResult.Ok &&
      liveKeys.keys[expectedEpoch]?.let { MessageDigest.isEqual(it, expectedKeyBytes) } == true
    if (!keyOk) return false
    currentCoroutineContext().ensureActive()
    val liveAfter = liveRefreshAccountStateOrNull()
    return liveAfter is AccountState.SignedIn && liveAfter.profile.id == accountId && isStorageAndGenValid(round)
  }

  private data class LocalDomainSnapshot(
    val places: List<Place>,
    val selectionSnapshot: SelectedPlaceStore.SelectionSnapshot,
    val routines: List<RoutineWindow>,
    val prefs: SyncedPrefsSnapshot,
  )

  // Il backup ha gia' verificato il proprietario sotto DataWipeGuard. Se il ripristino
  // fallisce, anche la fotografia per tornare indietro deve contenere i dati recuperati.
  suspend fun recoverBeforeRestore(accountId: String): FluidWeatherBackupSource.PreparedRestore? {
    val generation = syncStore.currentGeneration()
    val meta = syncStore.readMetadata(generation, accountId) ?: return null
    if (meta.pendingLocalClearForSwitch) return null
    return try {
      recoverRecreatedFiles(generation, meta)
      FluidWeatherBackupSource.PreparedRestore(
        places = null,
        observations = null,
        routines = meta.savedRoutines(),
        preferences = meta.savedPreferences(),
      )
    } catch (_: UnreadablePreferenceException) {
      null
    }
  }

  /** Gli identificativi con cui l'account conosce le righe di qui: li porta il backup, e chi lo riprende non ne fa di nuove (E-386). */
  internal fun syncIds(): FluidWeatherBackupSource.SyncIds =
    syncStore.peekMetadata()?.takeIf { !it.pendingLocalClearForSwitch }
      ?.let { FluidWeatherBackupSource.SyncIds(it.placeIdToRecordId, it.routineIdToRecordId) } ?: FluidWeatherBackupSource.SyncIds()

  /**
   * Finito un ripristino, le righe riprese sono quelle che l'account conosce gia' e non se ne fanno di nuove. Gli id locali di un
   * altro telefono qui possono essere di altre localita': vale solo quello che dice il backup, e se non dice niente (2.2.1) fanno
   * tutte la loro. Una ripresa puo' essere stata tolta altrove senza che qui si sappia: si dimentica com'era e si rilegge prima
   * il cloud, o la cancellazione che arriva dopo se la porterebbe via. Si dimenticano anche le copie nascoste: se una ripresa si
   * toglie prima di quel giro, la copia di un altro telefono torna fuori e va tolta anche lei. Cercarla fra le righe gia'
   * scaricate non si puo': dopo un giro interrotto ce ne sono che qui non ha mai visto nessuno, e si perderebbero.
   */
  internal fun rememberRestored(accountId: String, restored: FluidWeatherBackupSource.PreparedRestore) {
    val places = restored.places?.let { restored.placeIds?.places.orEmpty() }
    val routines = restored.routines?.let { restored.routineIds?.routines.orEmpty() }
    if (places == null && routines == null) return
    syncStore.updateMetadata(syncStore.currentGeneration(), accountId) {
      // Una che si vedeva qui, o appena tolta, e nel backup non c'e' se ne va, anche se e' uguale a una ripresa.
      val keptPlaces = places?.values?.toSet()?.let { ids ->
        it.lastPlaces.withCopies(ids, it.placeIdToRecordId.values.toSet() + it.pendingPlaceDeletes - ids, ::looksTheSame)
      }.orEmpty()
      val keptRoutines = routines?.values?.toSet()?.let { ids ->
        it.lastRoutines.withCopies(ids, it.routineIdToRecordId.values.toSet() + it.pendingRoutineDeletes - ids, ::looksTheSame)
      }.orEmpty()
      it.copy(
        placeIdToRecordId = places ?: it.placeIdToRecordId,
        routineIdToRecordId = routines ?: it.routineIdToRecordId,
        lastPlaces = it.lastPlaces - keptPlaces,
        lastRoutines = it.lastRoutines - keptRoutines,
        pendingPlaceDeletes = it.pendingPlaceDeletes - keptPlaces,
        pendingRoutineDeletes = it.pendingRoutineDeletes - keptRoutines,
        // Il ripristino ha riscritto tutto: qui non manca piu' niente.
        placesApplyInProgress = places == null && it.placesApplyInProgress,
        routinesApplyInProgress = routines == null && it.routinesApplyInProgress,
        initialSyncedSpaces = it.initialSyncedSpaces -
          setOfNotNull(FluidWeatherSyncSpaces.PLACES.value.takeIf { places != null }, FluidWeatherSyncSpaces.ROUTINES.value.takeIf { routines != null }),
      )
    }
  }

  /**
   * All'avvio, prima di sveglie, backup e Aria: un file di impostazioni ricreato dopo un guasto si riempie subito, senza
   * aspettare un giro di rete. Fino ad allora varrebbero i valori di serie.
   */
  suspend fun recoverRecreatedFilesAtStartup() {
    wipeGuard.withWipeState<Unit> {
      val meta = syncStore.peekMetadata()?.takeIf { !it.pendingLocalClearForSwitch } ?: return@withWipeState
      recoverRecreatedFiles(syncStore.currentGeneration(), meta)
    }
  }

  /** I Momenti che si vedevano, con l'id che avevano qui: le copie nascoste no, e un id appena separato non e' ancora nel cloud. */
  private fun SyncBridgeMetadata.savedRoutines(): List<RoutineWindow> {
    val localIds = routineIdToRecordId.entries.associate { (localId, recId) -> recId to localId }
    return lastRoutines.entries
      .filter { it.key in localIds }
      .sortedWith(compareBy({ it.value.sortOrder }, { it.key }))
      .map { (recId, snap) ->
        toRoutineWindowOrNull(snap.copy(id = localIds.getValue(recId))) ?: throw UnreadablePreferenceException("Copia dei Momenti illeggibile")
      }
      .distinctBy { it.id }
  }

  private fun SyncBridgeMetadata.savedPreferences() = lastPrefs?.let {
    FluidWeatherBackupSource.DecodedPreferences(
      units = toUnitOverrides(it),
      notifications = toNotificationSettings(it),
      layout = it.homeLayoutOrder,
      appearance = toAppearanceSettings(it),
      sampling = toSamplingSettings(it),
      fusionOnlyProviderId = it.fusionOnlyProviderId,
      ariaIncludePage = it.ariaIncludePageByDefault,
    )
  }

  private suspend fun recoverRecreatedFiles(boundGen: Long, meta: SyncBridgeMetadata): SyncBridgeMetadata {
    var recoveredMeta = meta
    gateway.recoverRecreatedFiles(meta.savedPreferences()) { current ->
      val saved = meta.savedRoutines()
      val restored = RoutineWindowStore.mergePreservingSnapshotOrder(
        snapshot = saved,
        writtenById = emptyMap(),
        currentById = current.associateBy { it.id },
        concurrentKept = current,
      )
      // Come durante il pull, proteggi anche dopo un riavvio le righe che non entrano nel file, e quelle di un ripristino che
      // nessun giro ha ancora letto: qui mancano perche' il file e' rinato, non perche' qualcuno le ha tolte.
      val restoredIds = restored.mapTo(HashSet()) { it.id }
      if (meta.routineIdToRecordId.keys.any { it !in restoredIds }) {
        recoveredMeta = syncStore.updateMetadata(boundGen, meta.accountId) {
          it.copy(routinesApplyInProgress = true)
        } ?: throw SyncStoreInvalidatedException()
      }
      restored
    }
    return recoveredMeta
  }

  /** Lettura sotto DataWipeGuard, senza chiamate a PampaAccount. */
  private suspend fun readLocalSnapshotOrNull(round: RoundGuard): LocalDomainSnapshot? {
    if (!isStorageAndGenValid(round)) return null
    val places = gateway.readPlaces().filterNot { it.isGps }
    // Saltare una riga qui equivale a cancellarla sul relay.
    if (places.any { it.name.isBlank() || it.latitude !in -90.0..90.0 || it.longitude !in -180.0..180.0 }) {
      throw IOException("Localita' illeggibile")
    }
    val selectionSnapshot = gateway.readSelectionSnapshot()
    val routines = gateway.readRoutines()
    val prefs = readLocalPrefs()
    if (!isStorageAndGenValid(round)) return null
    return LocalDomainSnapshot(
      places = places,
      selectionSnapshot = selectionSnapshot,
      routines = routines,
      prefs = prefs,
    )
  }

  private suspend fun readLocalPrefs(): SyncedPrefsSnapshot {
    val units = gateway.readUnitOverrides()
    val notifications = gateway.readNotificationSettings()
    val layout = gateway.readHomeLayoutOrder().map { it.trim() }.filter { it.isNotEmpty() }
    val appearance = gateway.readAppearanceSettings()
    val sampling = gateway.readSamplingSettings()
    val fusionOnly = FluidWeatherBackupSource.sanitizeProviderId(gateway.readFusionOnlyProviderId())
    val ariaInclude = gateway.readAriaIncludePageByDefault()
    return SyncedPrefsSnapshot(
      unitTemperature = units.temperature?.name,
      unitWind = units.wind?.name,
      unitPressure = units.pressure?.name,
      unitPrecipitation = units.precipitation?.name,
      unitDistance = units.distance?.name,
      notifNowcastAlert = notifications.nowcastAlert,
      notifPrecipitation = notifications.precipitation,
      notifOfficialAlerts = notifications.officialAlerts,
      notifDailySummary = notifications.dailySummary,
      notifSummaryHour = notifications.summaryHour.coerceIn(0, 23),
      notifSummaryMinute = notifications.summaryMinute.coerceIn(0, 59),
      homeLayoutOrder = layout,
      appearAutoGlass = appearance.autoGlass,
      appearManualLevel = appearance.manualLevel.name,
      appearReduceOnPowerSave = appearance.reduceOnPowerSave,
      appearGlassMotionLight = appearance.glassMotionLight,
      appearWidgetStyle = appearance.widgetStyle.name,
      samplingMode = sampling.mode.name,
      samplingContinuousWhileOpen = sampling.continuousWhileOpen,
      fusionOnlyProviderId = fusionOnly,
      ariaIncludePageByDefault = ariaInclude,
      notifQuietEnabled = notifications.quietHoursEnabled,
      notifQuietStartHour = notifications.quietStartHour.coerceIn(0, 23),
      notifQuietEndHour = notifications.quietEndHour.coerceIn(0, 23),
      notifDailyBudget = notifications.dailyOrdinaryBudget.coerceIn(0, 10),
      notifRoutineMoments = notifications.routineMoments,
    )
  }

  private data class PendingPlaceEdit(
    val localId: Long,
    var recordId: String,
    val snapshot: SyncedPlaceSnapshot,
    val prev: SyncedPlaceSnapshot?,
    val existsInSpace: Boolean,
  )

  private data class PendingRoutineEdit(
    val routineId: String,
    var recordId: String,
    val snapshot: SyncedRoutineSnapshot,
    val prev: SyncedRoutineSnapshot?,
    val existsInSpace: Boolean,
  )

  private suspend fun reconcilePendingLocalIntentsBeforePull(
    boundGen: Long,
    accountId: String,
    meta: SyncBridgeMetadata,
    local: LocalDomainSnapshot,
    placesSpace: SyncSpace,
    routinesSpace: SyncSpace,
    prefsSpace: SyncSpace,
    uninitializedSpaces: List<SyncSpaceId>,
  ): SyncBridgeMetadata? {
    // Se PREFERENCES non e' ancora inizializzato ma ha campi dirty scritti in un tentativo
    // precedente crashato prima di aggiornare `lastPrefs`, riconcilia qualsiasi revert/modifica
    // locale su quei soli campi PRIMA del pull/push, cosi' un valore locale annullato (es. F -> C)
    // non viene mai pubblicato sul cloud!
    if (FluidWeatherSyncSpaces.PREFERENCES in uninitializedSpaces &&
      FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID !in prefsSpace.state.value.unreadable
    ) {
      val (dirtyFieldKeys, inSpaceDoc) = locallyDirtyPrefFields(boundGen, accountId)
      if (dirtyFieldKeys.isNotEmpty() && inSpaceDoc != null) {
        val inSpacePrefs = decodePrefs(inSpaceDoc, fallback = meta.lastPrefs ?: SyncedPrefsSnapshot.DEFAULTS)
        val cur = local.prefs
        writeSelectedPrefFields(prefsSpace, cur, inSpacePrefs) { key, curVal, spaceVal ->
          key in dirtyFieldKeys && spaceVal != curVal
        }
      }
    }

    val placeDeletesToCommit = LinkedHashSet<String>()
    if (FluidWeatherSyncSpaces.PLACES in uninitializedSpaces) {
      placeDeletesToCommit += meta.pendingPlaceDeletes
      if (!meta.placesApplyInProgress) {
        val existing = placesSpace.state.value.records
        val unreadable = placesSpace.state.value.unreadable.toHashSet()
        val shown = local.places.mapNotNullTo(HashSet()) { meta.placeIdToRecordId[it.id] }
        val removed = meta.placeIdToRecordId.removedFrom(local.places.map { it.id })
        val aliveLocalIds = meta.lastPlaces.withCopies(shown, removed, ::looksTheSame)
        for (prevRecId in meta.lastPlaces.keys + removed) {
          if (prevRecId !in aliveLocalIds && prevRecId !in unreadable && existing.containsKey(prevRecId)) {
            placeDeletesToCommit += prevRecId
          }
        }
      }
    }
    val routineDeletesToCommit = LinkedHashSet<String>()
    if (FluidWeatherSyncSpaces.ROUTINES in uninitializedSpaces) {
      routineDeletesToCommit += meta.pendingRoutineDeletes
      if (!meta.routinesApplyInProgress) {
        val existing = routinesSpace.state.value.records
        val unreadable = routinesSpace.state.value.unreadable.toHashSet()
        val shown = local.routines.mapNotNullTo(HashSet()) { meta.routineIdToRecordId[it.id] }
        val removed = meta.routineIdToRecordId.removedFrom(local.routines.map { it.id })
        val aliveLocalIds = meta.lastRoutines.withCopies(shown, removed, ::looksTheSame)
        for (prevRecId in meta.lastRoutines.keys + removed) {
          if (prevRecId !in aliveLocalIds && prevRecId !in unreadable && existing.containsKey(prevRecId)) {
            routineDeletesToCommit += prevRecId
          }
        }
      }
    }
    if (placeDeletesToCommit.isEmpty() && routineDeletesToCommit.isEmpty()) return meta

    // Passo 1 (PRIMA di `.delete()`): aggiorna SOLO i campi di riconciliazione tramite `updateMetadata`
    // contro i metadati correnti su disco (senza mai sovrascrivere `inflightTrackers` o `retryNotBeforeMillis`!).
    val preDeleteMeta = syncStore.updateMetadata(boundGen, accountId) { current ->
      current.copy(
        placeIdToRecordId = current.placeIdToRecordId.filterValues { it !in placeDeletesToCommit },
        lastPlaces = current.lastPlaces.filterKeys { it !in placeDeletesToCommit },
        pendingPlaceCaptures = current.pendingPlaceCaptures - placeDeletesToCommit,
        pendingPlaceDeletes = current.pendingPlaceDeletes + placeDeletesToCommit,
        routineIdToRecordId = current.routineIdToRecordId.filterValues { it !in routineDeletesToCommit },
        lastRoutines = current.lastRoutines.filterKeys { it !in routineDeletesToCommit },
        pendingRoutineCaptures = current.pendingRoutineCaptures - routineDeletesToCommit,
        pendingRoutineDeletes = current.pendingRoutineDeletes + routineDeletesToCommit,
      )
    } ?: return null
    for (delId in placeDeletesToCommit) {
      if (placesSpace.state.value.records.containsKey(delId)) {
        placesSpace.delete(delId)
      }
    }
    for (delId in routineDeletesToCommit) {
      if (routinesSpace.state.value.records.containsKey(delId)) {
        routinesSpace.delete(delId)
      }
    }
    val postDeleteMeta = syncStore.updateMetadata(boundGen, accountId) { current ->
      current.copy(
        pendingPlaceDeletes = current.pendingPlaceDeletes - placeDeletesToCommit,
        pendingRoutineDeletes = current.pendingRoutineDeletes - routineDeletesToCommit,
      )
    } ?: return null
    return postDeleteMeta
  }

  /**
   * Cattura crash-safe in 2 fasi:
   * 1. Il sidecar pre-edit registra SOLO nuovi mapping (`placeIdToRecordId`/`routineIdToRecordId`),
   *    `lastPlaces`/`lastRoutines` per record NUOVI (`!existsInSpace`), `pending*Captures` e
   *    `pending*Deletes` (rimuovendo PRIMA di `.delete()` i mapping/baseline dei record da eliminare,
   *    cosi' un crash dopo `.delete()` non fa mai perdere un Momento/luogo re-inserito!); NON
   *    avanza MAI `lastPlaces`/`lastRoutines` di record esistenti prima che `.edit()` sia su SQLite,
   *    e salta l'inferenza di cancellazioni locali se `placesApplyInProgress`/`routinesApplyInProgress`
   *    indica un crash fra un commit capped Room/DataStore e la scrittura del nuovo baseline.
   * 2. Dopo `.edit()`/`.delete()`, il sidecar post-edit avanza i baseline dei record modificati e
   *    pulisce `pending*Captures`/`pending*Deletes` SOLO per gli spazi effettivamente catturati.
   */
  private suspend fun captureLocalToSpacesCrashSafe(
    boundGen: Long,
    accountId: String,
    meta: SyncBridgeMetadata,
    local: LocalDomainSnapshot,
    placesSpace: SyncSpace,
    routinesSpace: SyncSpace,
    prefsSpace: SyncSpace,
    capturePlaces: Boolean,
    captureRoutines: Boolean,
    capturePrefs: Boolean,
  ): SyncBridgeMetadata? {
    val placeIdToRec = meta.placeIdToRecordId.toMutableMap()
    val preCaptureLastPlaces = meta.lastPlaces.toMutableMap()
    val postCaptureLastPlaces = meta.lastPlaces.toMutableMap()
    val pendingPlaceCreates = meta.pendingPlaceCaptures.toMutableSet()
    val placeEdits = ArrayList<PendingPlaceEdit>()
    val placeDeletes = LinkedHashSet<String>()

    if (capturePlaces) {
      placeDeletes += meta.pendingPlaceDeletes
      val existingPlaceRecords = placesSpace.state.value.records
      val unreadablePlaces = placesSpace.state.value.unreadable.toHashSet()
      val aliveLocalRecIds = HashSet<String>()
      val captured = ArrayList<PendingPlaceEdit>()

      local.places.forEachIndexed { index, place ->
        val snapshot = place.toSnapshot(index)
        var recordId = placeIdToRec[place.id]?.takeIf { it !in placeDeletes }
        if (recordId != null) {
          if (recordId in unreadablePlaces) {
            aliveLocalRecIds += recordId
            return@forEachIndexed
          }
          val existsInSpace = existingPlaceRecords.containsKey(recordId)
          val wasPreviouslyTracked = recordId in meta.lastPlaces && recordId !in meta.pendingPlaceCaptures
          if (!existsInSpace && wasPreviouslyTracked) {
            // Cancellazione remota (o full-rescan compaction) non ancora applicata a Room: NON ricreare!
            // Ma qui si vede ancora: le sue copie non le ha tolte nessuno.
            aliveLocalRecIds += recordId
            return@forEachIndexed
          }
          if (!existsInSpace && recordId !in meta.lastPlaces) {
            // Ripresa da un backup, e la sua riga non c'e' piu'. Se il cloud ricorda di averla tolta, nell'account c'era gia' stata:
            // una riga uguale e' lei, o ogni ripristino ne aggiungerebbe una. Se non la ricorda non e' mai arrivata: fa la sua.
            val wasDelivered = placesSpace.document(recordId)?.isDeleted == true
            recordId = existingPlaceRecords.entries.takeIf { wasDelivered }
              ?.filter { (recId, _) -> recId !in unreadablePlaces && recId !in placeDeletes && recId !in placeIdToRec.values }
              ?.mapNotNull { (recId, doc) -> decodePlace(doc)?.takeIf { looksTheSame(it, snapshot) }?.let { recId to it } }
              // Di piu' uguali a catena la piu' vicina, o ripreso due volte ne sposterebbe una e ne aggiungerebbe un'altra.
              ?.minWithOrNull(compareBy({ (_, row) -> abs(row.latitude - snapshot.latitude) + abs(row.longitude - snapshot.longitude) }, { it.first }))
              ?.first ?: generateOpaqueId("p_")
            placeIdToRec[place.id] = recordId
          } else if (!existsInSpace && placesSpace.document(recordId)?.isDeleted == true) {
            recordId = generateOpaqueId("p_")
            placeIdToRec[place.id] = recordId
          }
        } else {
          // Mai consegnata: fa la sua riga anche se ce n'e' una uguale. Adottando quella di un altro telefono, che la toglie senza
          // sapere di questa, se ne andrebbe anche una localita' appena aggiunta.
          recordId = generateOpaqueId("p_")
          placeIdToRec[place.id] = recordId
        }
        aliveLocalRecIds += recordId
        captured += PendingPlaceEdit(place.id, recordId, snapshot, meta.lastPlaces[recordId], existingPlaceRecords.containsKey(recordId))
      }
      val (sortOrders, reordered) = sortOrdersOf(captured.map { row ->
        row.recordId to row.prev?.sortOrder.takeIf { row.existsInSpace && row.recordId !in meta.pendingPlaceCaptures }
      })
      for ((row, sortOrder) in captured.zip(sortOrders)) {
        val snapshot = row.snapshot.copy(sortOrder = sortOrder)
        if (!row.existsInSpace) {
          pendingPlaceCreates += row.recordId
          preCaptureLastPlaces[row.recordId] = snapshot
        }
        postCaptureLastPlaces[row.recordId] = snapshot
        placeEdits += row.copy(snapshot = snapshot)
      }
      val shownRecIds = aliveLocalRecIds.toSet()
      val removedRecIds = meta.placeIdToRecordId.removedFrom(local.places.map { it.id })
      aliveLocalRecIds += meta.lastPlaces.withCopies(shownRecIds, removedRecIds, ::looksTheSame)
      // Cambiare la riga che si vede cambia anche le copie, o quella di prima tornerebbe fuori accanto alla nuova. Se qui ne resta
      // un'altra uguale a prima le copie stanno con lei: ognuna segue una riga sola.
      val followed = HashSet<String>()
      for (edit in placeEdits.sortedBy { it.prev == null || !looksTheSame(it.prev, it.snapshot) }) {
        val before = edit.prev?.takeIf { edit.existsInSpace } ?: continue
        for (copy in meta.lastPlaces.copiesOf(edit.recordId, shownRecIds + removedRecIds, ::looksTheSame)) {
          if (copy in unreadablePlaces || copy !in existingPlaceRecords || !followed.add(copy)) continue
          val copyBefore = meta.lastPlaces.getValue(copy)
          val copyAfter = copyBefore.changedLike(before, edit.snapshot).copy(sortOrder = if (reordered) edit.snapshot.sortOrder else copyBefore.sortOrder)
          postCaptureLastPlaces[copy] = copyAfter
          placeEdits += PendingPlaceEdit(edit.localId, copy, copyAfter, copyBefore, existsInSpace = true)
        }
      }
      placeEdits.removeAll { it.existsInSpace && it.prev == it.snapshot }

      if (!meta.placesApplyInProgress) {
        // Finito un ripristino [lastPlaces] e' vuoto fino al primo giro: una ripresa e subito tolta si conosce solo dal suo id locale.
        val restoredThenRemoved = if (meta.isSpaceInitialized(FluidWeatherSyncSpaces.PLACES.value)) emptySet() else removedRecIds
        for (prevRecId in meta.lastPlaces.keys + restoredThenRemoved) {
          if (prevRecId !in aliveLocalRecIds && prevRecId !in unreadablePlaces) {
            if (existingPlaceRecords.containsKey(prevRecId)) {
              placeDeletes += prevRecId
            } else {
              pendingPlaceCreates -= prevRecId
              postCaptureLastPlaces.remove(prevRecId)
            }
          }
        }
      }
    }

    val routineIdToRec = meta.routineIdToRecordId.toMutableMap()
    val preCaptureLastRoutines = meta.lastRoutines.toMutableMap()
    val postCaptureLastRoutines = meta.lastRoutines.toMutableMap()
    val pendingRoutineCreates = meta.pendingRoutineCaptures.toMutableSet()
    val routineEdits = ArrayList<PendingRoutineEdit>()
    val routineDeletes = LinkedHashSet<String>()

    if (captureRoutines) {
      routineDeletes += meta.pendingRoutineDeletes
      val existingRoutineRecords = routinesSpace.state.value.records
      val unreadableRoutines = routinesSpace.state.value.unreadable.toHashSet()
      val aliveRoutineRecIds = HashSet<String>()
      val captured = ArrayList<PendingRoutineEdit>()

      local.routines.forEachIndexed { index, routine ->
        val snapshot = routine.toSnapshot(index)
        var recordId = routineIdToRec[routine.id]?.takeIf { it !in routineDeletes }
        if (recordId != null) {
          if (recordId in unreadableRoutines) {
            aliveRoutineRecIds += recordId
            return@forEachIndexed
          }
          val existsInSpace = existingRoutineRecords.containsKey(recordId)
          val wasPreviouslyTracked = recordId in meta.lastRoutines && recordId !in meta.pendingRoutineCaptures
          if (!existsInSpace && wasPreviouslyTracked) {
            aliveRoutineRecIds += recordId
            return@forEachIndexed
          }
          if (!existsInSpace && recordId !in meta.lastRoutines) {
            val wasDelivered = routinesSpace.document(recordId)?.isDeleted == true
            recordId = existingRoutineRecords.entries.takeIf { wasDelivered }?.firstOrNull { (recId, doc) ->
              recId !in unreadableRoutines && recId !in routineDeletes && recId !in routineIdToRec.values &&
                decodeRoutine(doc)?.let { it.id == snapshot.id && looksTheSame(it, snapshot) } == true
            }?.key ?: generateOpaqueId("r_")
            routineIdToRec[routine.id] = recordId
          } else if (!existsInSpace && routinesSpace.document(recordId)?.isDeleted == true) {
            recordId = generateOpaqueId("r_")
            routineIdToRec[routine.id] = recordId
          }
        } else {
          recordId = generateOpaqueId("r_")
          routineIdToRec[routine.id] = recordId
        }
        aliveRoutineRecIds += recordId
        captured += PendingRoutineEdit(routine.id, recordId, snapshot, meta.lastRoutines[recordId], existingRoutineRecords.containsKey(recordId))
      }
      val (sortOrders, reordered) = sortOrdersOf(captured.map { row ->
        row.recordId to row.prev?.sortOrder.takeIf { row.existsInSpace && row.recordId !in meta.pendingRoutineCaptures }
      })
      for ((row, sortOrder) in captured.zip(sortOrders)) {
        val snapshot = row.snapshot.copy(sortOrder = sortOrder)
        if (!row.existsInSpace) {
          pendingRoutineCreates += row.recordId
          preCaptureLastRoutines[row.recordId] = snapshot
        }
        postCaptureLastRoutines[row.recordId] = snapshot
        routineEdits += row.copy(snapshot = snapshot)
      }
      val shownRecIds = aliveRoutineRecIds.toSet()
      val removedRecIds = meta.routineIdToRecordId.removedFrom(local.routines.map { it.id })
      aliveRoutineRecIds += meta.lastRoutines.withCopies(shownRecIds, removedRecIds, ::looksTheSame)
      val followed = HashSet<String>()
      for (edit in routineEdits.sortedBy { it.prev == null || !looksTheSame(it.prev, it.snapshot) }) {
        val before = edit.prev?.takeIf { edit.existsInSpace } ?: continue
        for (copy in meta.lastRoutines.copiesOf(edit.recordId, shownRecIds + removedRecIds, ::looksTheSame)) {
          if (copy in unreadableRoutines || copy !in existingRoutineRecords || !followed.add(copy)) continue
          val copyBefore = meta.lastRoutines.getValue(copy)
          // Uguali in quello che si legge: id e ordine sono di ognuna, e si copiano solo se sono cambiati qui.
          val copyAfter = edit.snapshot.copy(
            id = if (copyBefore.id == before.id) edit.snapshot.id else copyBefore.id,
            sortOrder = if (reordered) edit.snapshot.sortOrder else copyBefore.sortOrder,
          )
          postCaptureLastRoutines[copy] = copyAfter
          routineEdits += PendingRoutineEdit(edit.routineId, copy, copyAfter, copyBefore, existsInSpace = true)
        }
      }
      routineEdits.removeAll { it.existsInSpace && it.prev == it.snapshot }

      if (!meta.routinesApplyInProgress) {
        val restoredThenRemoved = if (meta.isSpaceInitialized(FluidWeatherSyncSpaces.ROUTINES.value)) emptySet() else removedRecIds
        for (prevRecId in meta.lastRoutines.keys + restoredThenRemoved) {
          if (prevRecId !in aliveRoutineRecIds && prevRecId !in unreadableRoutines) {
            if (existingRoutineRecords.containsKey(prevRecId)) {
              routineDeletes += prevRecId
            } else {
              pendingRoutineCreates -= prevRecId
              postCaptureLastRoutines.remove(prevRecId)
            }
          }
        }
      }
    }

    // Rimuove PRIMA di `.delete()` tutti i recordId in eliminazione dai mapping e dai baseline pre/post,
    // persistendoli in `pending*Deletes`: un crash prima o dopo `.delete()` non lascia mai un vecchio
    // mapping che blocca il re-inserimento, ne' perde la lapide da scrivere nello spazio!
    if (placeDeletes.isNotEmpty()) {
      placeIdToRec.entries.removeAll { it.value in placeDeletes }
      for (delId in placeDeletes) {
        preCaptureLastPlaces.remove(delId)
        postCaptureLastPlaces.remove(delId)
        pendingPlaceCreates.remove(delId)
      }
    }
    if (routineDeletes.isNotEmpty()) {
      routineIdToRec.entries.removeAll { it.value in routineDeletes }
      for (delId in routineDeletes) {
        preCaptureLastRoutines.remove(delId)
        postCaptureLastRoutines.remove(delId)
        pendingRoutineCreates.remove(delId)
      }
    }

    // Aggiorna SOLO i campi di cattura contro i metadati live su disco via `updateMetadata`:
    // non sovrascrive MAI `inflightTrackers` o `retryNotBeforeMillis` scritti nel frattempo da un altro spazio!
    val preCaptureMeta = syncStore.updateMetadata(boundGen, accountId) { current ->
      current.copy(
        placeIdToRecordId = if (capturePlaces) placeIdToRec else current.placeIdToRecordId,
        routineIdToRecordId = if (captureRoutines) routineIdToRec else current.routineIdToRecordId,
        lastPlaces = if (capturePlaces) preCaptureLastPlaces else current.lastPlaces,
        lastRoutines = if (captureRoutines) preCaptureLastRoutines else current.lastRoutines,
        pendingPlaceCaptures = if (capturePlaces) pendingPlaceCreates else current.pendingPlaceCaptures,
        pendingRoutineCaptures = if (captureRoutines) pendingRoutineCreates else current.pendingRoutineCaptures,
        pendingPlaceDeletes = if (capturePlaces) placeDeletes else current.pendingPlaceDeletes,
        pendingRoutineDeletes = if (captureRoutines) routineDeletes else current.pendingRoutineDeletes,
      )
    } ?: return null

    for (delId in placeDeletes) {
      if (placesSpace.state.value.records.containsKey(delId)) {
        placesSpace.delete(delId)
      }
    }
    for (edit in placeEdits) {
      val wrote = applyPlaceEdit(placesSpace, edit.recordId, edit.snapshot, edit.prev, edit.existsInSpace)
      if (!wrote && !edit.existsInSpace && placesSpace.document(edit.recordId)?.isDeleted == true) {
        val freshId = generateOpaqueId("p_")
        postCaptureLastPlaces.remove(edit.recordId)
        placeIdToRec[edit.localId] = freshId
        postCaptureLastPlaces[freshId] = edit.snapshot
        edit.recordId = freshId
        applyPlaceEdit(placesSpace, freshId, edit.snapshot, prev = null, existsInSpace = false)
      }
    }

    for (delId in routineDeletes) {
      if (routinesSpace.state.value.records.containsKey(delId)) {
        routinesSpace.delete(delId)
      }
    }
    for (edit in routineEdits) {
      val wrote = applyRoutineEdit(routinesSpace, edit.recordId, edit.snapshot, edit.prev, edit.existsInSpace)
      if (!wrote && !edit.existsInSpace && routinesSpace.document(edit.recordId)?.isDeleted == true) {
        val freshId = generateOpaqueId("r_")
        postCaptureLastRoutines.remove(edit.recordId)
        routineIdToRec[edit.routineId] = freshId
        postCaptureLastRoutines[freshId] = edit.snapshot
        edit.recordId = freshId
        applyRoutineEdit(routinesSpace, freshId, edit.snapshot, prev = null, existsInSpace = false)
      }
    }

    var postCaptureLastPrefs = meta.lastPrefs
    if (capturePrefs) {
      val cur = local.prefs
      val baseline = meta.lastPrefs ?: SyncedPrefsSnapshot.DEFAULTS
      val (dirtyFieldKeys, inSpaceDoc) = locallyDirtyPrefFields(boundGen, accountId)
      val inSpacePrefs = inSpaceDoc?.let { decodePrefs(it, fallback = baseline) }

      val wrote = writeSelectedPrefFields(prefsSpace, cur, baseline, inSpacePrefs) { key, baseVal, curVal, spaceVal ->
        (baseVal != curVal) || (key in dirtyFieldKeys && inSpacePrefs != null && spaceVal != curVal)
      }
      if (wrote) {
        postCaptureLastPrefs = cur
      }
    }

    val postCaptureMeta = syncStore.updateMetadata(boundGen, accountId) { current ->
      current.copy(
        placeIdToRecordId = if (capturePlaces) placeIdToRec else current.placeIdToRecordId,
        routineIdToRecordId = if (captureRoutines) routineIdToRec else current.routineIdToRecordId,
        lastPlaces = if (capturePlaces) postCaptureLastPlaces else current.lastPlaces,
        lastRoutines = if (captureRoutines) postCaptureLastRoutines else current.lastRoutines,
        lastPrefs = if (capturePrefs) postCaptureLastPrefs else current.lastPrefs,
        // Pulisce i marker pendenti SOLO per gli spazi effettivamente catturati!
        pendingPlaceCaptures = if (capturePlaces) emptySet() else current.pendingPlaceCaptures,
        pendingRoutineCaptures = if (captureRoutines) emptySet() else current.pendingRoutineCaptures,
        pendingPlaceDeletes = if (capturePlaces) emptySet() else current.pendingPlaceDeletes,
        pendingRoutineDeletes = if (captureRoutines) emptySet() else current.pendingRoutineDeletes,
      )
    } ?: return null
    return postCaptureMeta
  }

  private suspend fun writeSelectedPrefFields(
    prefsSpace: SyncSpace,
    cur: SyncedPrefsSnapshot,
    inSpacePrefs: SyncedPrefsSnapshot?,
    shouldWrite: (key: String, curVal: Any?, spaceVal: Any?) -> Boolean,
  ): Boolean = writeSelectedPrefFields(prefsSpace, cur, cur, inSpacePrefs) { key, _, curVal, spaceVal ->
    shouldWrite(key, curVal, spaceVal)
  }

  private suspend fun writeSelectedPrefFields(
    prefsSpace: SyncSpace,
    cur: SyncedPrefsSnapshot,
    baseline: SyncedPrefsSnapshot,
    inSpacePrefs: SyncedPrefsSnapshot?,
    shouldWritePref: (key: String, baseVal: Any?, curVal: Any?, spaceVal: Any?) -> Boolean,
  ): Boolean {
    val writeUnitTemp = shouldWritePref(P_UNIT_TEMP, baseline.unitTemperature, cur.unitTemperature, inSpacePrefs?.unitTemperature)
    val writeUnitWind = shouldWritePref(P_UNIT_WIND, baseline.unitWind, cur.unitWind, inSpacePrefs?.unitWind)
    val writeUnitPressure = shouldWritePref(P_UNIT_PRESSURE, baseline.unitPressure, cur.unitPressure, inSpacePrefs?.unitPressure)
    val writeUnitPrecip = shouldWritePref(P_UNIT_PRECIP, baseline.unitPrecipitation, cur.unitPrecipitation, inSpacePrefs?.unitPrecipitation)
    val writeUnitDist = shouldWritePref(P_UNIT_DIST, baseline.unitDistance, cur.unitDistance, inSpacePrefs?.unitDistance)
    val writeNotifNowcast = shouldWritePref(P_NOTIF_NOWCAST, baseline.notifNowcastAlert, cur.notifNowcastAlert, inSpacePrefs?.notifNowcastAlert)
    val writeNotifPrecip = shouldWritePref(P_NOTIF_PRECIP, baseline.notifPrecipitation, cur.notifPrecipitation, inSpacePrefs?.notifPrecipitation)
    val writeNotifAlerts = shouldWritePref(P_NOTIF_ALERTS, baseline.notifOfficialAlerts, cur.notifOfficialAlerts, inSpacePrefs?.notifOfficialAlerts)
    val writeNotifSummary = shouldWritePref(P_NOTIF_SUMMARY, baseline.notifDailySummary, cur.notifDailySummary, inSpacePrefs?.notifDailySummary)
    val writeNotifHour = shouldWritePref(P_NOTIF_HOUR, baseline.notifSummaryHour, cur.notifSummaryHour, inSpacePrefs?.notifSummaryHour)
    val writeNotifMin = shouldWritePref(P_NOTIF_MIN, baseline.notifSummaryMinute, cur.notifSummaryMinute, inSpacePrefs?.notifSummaryMinute)
    val writeHomeLayout = shouldWritePref(P_HOME_LAYOUT, baseline.homeLayoutOrder, cur.homeLayoutOrder, inSpacePrefs?.homeLayoutOrder)
    val writeAppearAuto = shouldWritePref(P_APPEAR_AUTO, baseline.appearAutoGlass, cur.appearAutoGlass, inSpacePrefs?.appearAutoGlass)
    val writeAppearLevel = shouldWritePref(P_APPEAR_LEVEL, baseline.appearManualLevel, cur.appearManualLevel, inSpacePrefs?.appearManualLevel)
    val writeAppearPower = shouldWritePref(P_APPEAR_POWER, baseline.appearReduceOnPowerSave, cur.appearReduceOnPowerSave, inSpacePrefs?.appearReduceOnPowerSave)
    val writeAppearMotion = shouldWritePref(P_APPEAR_MOTION, baseline.appearGlassMotionLight, cur.appearGlassMotionLight, inSpacePrefs?.appearGlassMotionLight)
    val writeAppearWidget = shouldWritePref(P_APPEAR_WIDGET, baseline.appearWidgetStyle, cur.appearWidgetStyle, inSpacePrefs?.appearWidgetStyle)
    val writeSamplingMode = shouldWritePref(P_SAMPLING_MODE, baseline.samplingMode, cur.samplingMode, inSpacePrefs?.samplingMode)
    val writeSamplingCont = shouldWritePref(P_SAMPLING_CONT, baseline.samplingContinuousWhileOpen, cur.samplingContinuousWhileOpen, inSpacePrefs?.samplingContinuousWhileOpen)
    val writeFusionOnly = shouldWritePref(P_FUSION_ONLY, baseline.fusionOnlyProviderId, cur.fusionOnlyProviderId, inSpacePrefs?.fusionOnlyProviderId)
    val writeAriaPage = shouldWritePref(P_ARIA_PAGE, baseline.ariaIncludePageByDefault, cur.ariaIncludePageByDefault, inSpacePrefs?.ariaIncludePageByDefault)
    val writeNotifQuiet = shouldWritePref(P_NOTIF_QUIET, baseline.notifQuietEnabled, cur.notifQuietEnabled, inSpacePrefs?.notifQuietEnabled)
    val writeNotifQuietStart = shouldWritePref(P_NOTIF_QUIET_START, baseline.notifQuietStartHour, cur.notifQuietStartHour, inSpacePrefs?.notifQuietStartHour)
    val writeNotifQuietEnd = shouldWritePref(P_NOTIF_QUIET_END, baseline.notifQuietEndHour, cur.notifQuietEndHour, inSpacePrefs?.notifQuietEndHour)
    val writeNotifBudget = shouldWritePref(P_NOTIF_BUDGET, baseline.notifDailyBudget, cur.notifDailyBudget, inSpacePrefs?.notifDailyBudget)
    val writeNotifMoments = shouldWritePref(P_NOTIF_MOMENTS, baseline.notifRoutineMoments, cur.notifRoutineMoments, inSpacePrefs?.notifRoutineMoments)

    val anyPrefWrite = writeUnitTemp || writeUnitWind || writeUnitPressure || writeUnitPrecip || writeUnitDist ||
      writeNotifNowcast || writeNotifPrecip || writeNotifAlerts || writeNotifSummary || writeNotifHour || writeNotifMin ||
      writeHomeLayout || writeAppearAuto || writeAppearLevel || writeAppearPower || writeAppearMotion || writeAppearWidget ||
      writeSamplingMode || writeSamplingCont || writeFusionOnly || writeAriaPage ||
      writeNotifQuiet || writeNotifQuietStart || writeNotifQuietEnd || writeNotifBudget || writeNotifMoments

    if (!anyPrefWrite) return false
    return prefsSpace.edit(FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID) {
      if (writeUnitTemp) text(P_UNIT_TEMP, cur.unitTemperature)
      if (writeUnitWind) text(P_UNIT_WIND, cur.unitWind)
      if (writeUnitPressure) text(P_UNIT_PRESSURE, cur.unitPressure)
      if (writeUnitPrecip) text(P_UNIT_PRECIP, cur.unitPrecipitation)
      if (writeUnitDist) text(P_UNIT_DIST, cur.unitDistance)
      if (writeNotifNowcast) bool(P_NOTIF_NOWCAST, cur.notifNowcastAlert)
      if (writeNotifPrecip) bool(P_NOTIF_PRECIP, cur.notifPrecipitation)
      if (writeNotifAlerts) bool(P_NOTIF_ALERTS, cur.notifOfficialAlerts)
      if (writeNotifSummary) bool(P_NOTIF_SUMMARY, cur.notifDailySummary)
      if (writeNotifHour) integer(P_NOTIF_HOUR, cur.notifSummaryHour.toLong())
      if (writeNotifMin) integer(P_NOTIF_MIN, cur.notifSummaryMinute.toLong())
      if (writeHomeLayout) {
        text(P_HOME_LAYOUT, cur.homeLayoutOrder.take(FluidWeatherBackupSource.MAX_LAYOUT_ITEMS).joinToString(","))
      }
      if (writeAppearAuto) bool(P_APPEAR_AUTO, cur.appearAutoGlass)
      if (writeAppearLevel) text(P_APPEAR_LEVEL, cur.appearManualLevel)
      if (writeAppearPower) bool(P_APPEAR_POWER, cur.appearReduceOnPowerSave)
      if (writeAppearMotion) bool(P_APPEAR_MOTION, cur.appearGlassMotionLight)
      if (writeAppearWidget) text(P_APPEAR_WIDGET, cur.appearWidgetStyle)
      if (writeSamplingMode) text(P_SAMPLING_MODE, cur.samplingMode)
      if (writeSamplingCont) bool(P_SAMPLING_CONT, cur.samplingContinuousWhileOpen)
      if (writeFusionOnly) text(P_FUSION_ONLY, cur.fusionOnlyProviderId)
      if (writeAriaPage) bool(P_ARIA_PAGE, cur.ariaIncludePageByDefault)
      if (writeNotifQuiet) bool(P_NOTIF_QUIET, cur.notifQuietEnabled)
      if (writeNotifQuietStart) integer(P_NOTIF_QUIET_START, cur.notifQuietStartHour.toLong())
      if (writeNotifQuietEnd) integer(P_NOTIF_QUIET_END, cur.notifQuietEndHour.toLong())
      if (writeNotifBudget) integer(P_NOTIF_BUDGET, cur.notifDailyBudget.toLong())
      if (writeNotifMoments) bool(P_NOTIF_MOMENTS, cur.notifRoutineMoments)
    }
  }

  private fun locallyDirtyPrefFields(boundGen: Long, accountId: String): Pair<Set<String>, SyncDocument?> =
    syncStore.handleFor(boundGen, accountId).transaction {
      val rec = record(FluidWeatherSyncSpaces.PREFERENCES.value, FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID)
        ?: return@transaction emptySet<String>() to null
      val dirtyKeys = HashSet<String>()
      if (rec.dirty) {
        for (entry in journal(FluidWeatherSyncSpaces.PREFERENCES.value)) {
          if (entry.recordId == FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID) {
            val write = entry.change as? dev.antigravity.fluidengine.sync.SyncChange.Write
            if (write != null) dirtyKeys += write.field
          }
        }
        val allKeys = rec.local.fields.keys + rec.base?.fields?.keys.orEmpty()
        for (k in allKeys) {
          if (rec.local.fields[k]?.value != rec.base?.fields?.get(k)?.value) {
            dirtyKeys += k
          }
        }
      }
      dirtyKeys to rec.local
    }

  private suspend fun applyPlaceEdit(
    placesSpace: SyncSpace,
    recordId: String,
    snapshot: SyncedPlaceSnapshot,
    prev: SyncedPlaceSnapshot?,
    existsInSpace: Boolean,
  ): Boolean = placesSpace.edit(recordId) {
    if (!existsInSpace || prev == null || prev.name != snapshot.name) text(F_NAME, snapshot.name)
    if (!existsInSpace || prev == null || prev.region != snapshot.region) text(F_REGION, snapshot.region)
    if (!existsInSpace || prev == null || prev.latitude != snapshot.latitude) real(F_LAT, snapshot.latitude)
    if (!existsInSpace || prev == null || prev.longitude != snapshot.longitude) real(F_LON, snapshot.longitude)
    if (!existsInSpace || prev == null || prev.zoneId != snapshot.zoneId) text(F_ZONE, snapshot.zoneId)
    if (!existsInSpace || prev == null || prev.sortOrder != snapshot.sortOrder) integer(F_SORT, snapshot.sortOrder.toLong())
  }

  private suspend fun applyRoutineEdit(
    routinesSpace: SyncSpace,
    recordId: String,
    snapshot: SyncedRoutineSnapshot,
    prev: SyncedRoutineSnapshot?,
    existsInSpace: Boolean,
  ): Boolean = routinesSpace.edit(recordId) {
    if (!existsInSpace || prev == null || prev.id != snapshot.id) text(F_ROUTINE_ID, snapshot.id)
    if (!existsInSpace || prev == null || prev.name != snapshot.name) text(F_NAME, snapshot.name)
    if (!existsInSpace || prev == null || prev.daysMask != snapshot.daysMask) integer(F_DAYS_MASK, snapshot.daysMask.toLong())
    if (!existsInSpace || prev == null || prev.startNanoOfDay != snapshot.startNanoOfDay || prev.endNanoOfDay != snapshot.endNanoOfDay) {
      text(F_WINDOW, encodeTimeWindow(snapshot.startNanoOfDay, snapshot.endNanoOfDay))
    }
    if (!existsInSpace || prev == null || prev.sortOrder != snapshot.sortOrder) integer(F_SORT, snapshot.sortOrder.toLong())
  }

  private class StoreConfirmationTimeout : Exception()

  private data class ApplyResult(
    val nextMetadata: SyncBridgeMetadata,
    val appliedLocally: Boolean,
    val needsFollowupSync: Boolean,
  )

  private class WrittenRollbackLog {
    var placesPre: List<Place>? = null
    var placesWritten: List<Place>? = null
    var previousSelectedPlaceId: Long = Place.GPS_ID
    var expectedSelectionVersion: Long = 0L

    var routinesPre: List<RoutineWindow>? = null
    var routinesWritten: List<RoutineWindow>? = null

    var unitsPre: UnitOverrides? = null
    var unitsWritten: UnitOverrides? = null

    var notifPre: NotificationSettings? = null
    var notifWritten: NotificationSettings? = null

    var layoutPre: List<String>? = null
    var layoutWritten: List<String>? = null

    var appearPre: AppearanceSettings? = null
    var appearWritten: AppearanceSettings? = null

    var samplingPre: SamplingSettings? = null
    var samplingWritten: SamplingSettings? = null

    var fusionChanged: Boolean = false
    var fusionPre: String? = null
    var fusionWritten: String? = null

    var ariaChanged: Boolean = false
    var ariaPre: Boolean = true
    var ariaWritten: Boolean = true

    fun writtenDomains(): Set<WipeDomain> = buildSet {
      if (placesWritten != null) add(WipeDomain.PLACES)
      if (routinesWritten != null) add(WipeDomain.ROUTINES)
      if (unitsWritten != null) add(WipeDomain.UNITS)
      if (notifWritten != null) add(WipeDomain.NOTIFICATIONS)
      if (layoutWritten != null) add(WipeDomain.HOME_LAYOUT)
      if (appearWritten != null) add(WipeDomain.APPEARANCE)
      if (samplingWritten != null) add(WipeDomain.SAMPLING)
      if (fusionChanged) add(WipeDomain.FUSION_ONLY)
      if (ariaChanged) add(WipeDomain.ARIA_PREFS)
    }

    fun hasAnyWrite(): Boolean = writtenDomains().isNotEmpty()

    fun copy(): WrittenRollbackLog = WrittenRollbackLog().also { dst ->
      dst.placesPre = placesPre
      dst.placesWritten = placesWritten
      dst.previousSelectedPlaceId = previousSelectedPlaceId
      dst.expectedSelectionVersion = expectedSelectionVersion
      dst.routinesPre = routinesPre
      dst.routinesWritten = routinesWritten
      dst.unitsPre = unitsPre
      dst.unitsWritten = unitsWritten
      dst.notifPre = notifPre
      dst.notifWritten = notifWritten
      dst.layoutPre = layoutPre
      dst.layoutWritten = layoutWritten
      dst.appearPre = appearPre
      dst.appearWritten = appearWritten
      dst.samplingPre = samplingPre
      dst.samplingWritten = samplingWritten
      dst.fusionChanged = fusionChanged
      dst.fusionPre = fusionPre
      dst.fusionWritten = fusionWritten
      dst.ariaChanged = ariaChanged
      dst.ariaPre = ariaPre
      dst.ariaWritten = ariaWritten
    }

    fun toJournal(remainingDomains: Set<WipeDomain> = writtenDomains()): SyncApplyRollbackJournal =
      SyncApplyRollbackJournal(
        remainingDomains = remainingDomains,
        placesPre = placesPre,
        placesWritten = placesWritten,
        previousSelectedPlaceId = previousSelectedPlaceId,
        expectedSelectionVersion = expectedSelectionVersion,
        routinesPre = routinesPre,
        routinesWritten = routinesWritten,
        unitsPre = unitsPre,
        unitsWritten = unitsWritten,
        notifPre = notifPre,
        notifWritten = notifWritten,
        layoutPre = layoutPre,
        layoutWritten = layoutWritten,
        appearPre = appearPre,
        appearWritten = appearWritten,
        samplingPre = samplingPre,
        samplingWritten = samplingWritten,
        fusionChanged = fusionChanged,
        fusionPre = fusionPre,
        fusionWritten = fusionWritten,
        ariaChanged = ariaChanged,
        ariaPre = ariaPre,
        ariaWritten = ariaWritten,
      )
  }

  private suspend fun applySpacesToLocalWithLiveVerification(
    accountId: String,
    observedWipeState: WipeState,
    roundGuard: RoundGuard,
    roundKeyEpoch: Int,
    roundKeyBytes: ByteArray,
    capturedLocal: LocalDomainSnapshot,
    baseMeta: SyncBridgeMetadata,
    placesSpace: SyncSpace,
    routinesSpace: SyncSpace,
    prefsSpace: SyncSpace,
    applyPlaces: Boolean,
    applyRoutines: Boolean,
    applyPrefs: Boolean,
    preserveRetryDeadlineMillis: Long = 0L,
  ): ApplyResult? {
    // 1. Verifica LIVE pre-apply FUORI da DataWipeGuard (zero chiamate a PampaAccount dentro il lock).
    if (!confirmLiveSessionAndKey(accountId, roundGuard, roundKeyEpoch, roundKeyBytes)) {
      return null
    }

    // 1b. Prima di commettere liste potenzialmente troncate al limite MAX_PLACES / MAX_ROUTINES su
    //     Room/DataStore, registra durabilmente `placesApplyInProgress` / `routinesApplyInProgress`
    //     sul sidecar: un crash fra il commit locale e la scrittura del nuovo baseline non potra'
    //     mai interpretare una riga tagliata dal cap come una cancellazione dell'utente verso il cloud!
    val markedPlacesApplyInProgressThisRound = applyPlaces && !baseMeta.placesApplyInProgress
    val markedRoutinesApplyInProgressThisRound = applyRoutines && !baseMeta.routinesApplyInProgress
    if (markedPlacesApplyInProgressThisRound || markedRoutinesApplyInProgressThisRound) {
      val marked = syncStore.updateMetadata(roundGuard.boundGen, accountId) { meta ->
        meta.copy(
          placesApplyInProgress = meta.placesApplyInProgress || markedPlacesApplyInProgressThisRound,
          routinesApplyInProgress = meta.routinesApplyInProgress || markedRoutinesApplyInProgressThisRound,
        )
      } ?: return null
      if ((applyPlaces && !marked.placesApplyInProgress) || (applyRoutines && !marked.routinesApplyInProgress)) {
        return null
      }
    }

    var appliedLocally = false
    var needAfterRestore = false
    var needsFollowupSync = false
    var nextMeta: SyncBridgeMetadata? = null
    val rollbackLog = WrittenRollbackLog()
    var inFlightDomain: WipeDomain? = null
    var preCommitWalWritten = false
    var enteredProvisional = false

    val committed = wipeGuard.withWipeState { currentState ->
      if (currentState.archive != observedWipeState.archive || !isStorageAndGenValid(roundGuard)) {
        return@withWipeState false
      }

      // Finestra provvisoria stesso-account: seqlock dispari + `storageProvisional = true` (protegge
      // Room/DataStore/backup/PampAI) SENZA abbattere `storageGateState.ready` (evita di smontare il NavHost!).
      enterSyncProvisionalWindow(blockRootNavigation = false)
      enteredProvisional = true
      suppressLocalTriggers.incrementAndGet()
      try {
        // I preimage/written di rollback vengono catturati ATOMICAMENTE in `beforeCommit` dentro
        // la transazione Room `@Transaction` / `DataStore.edit` di ciascun dominio (zero finestra
        // per modifiche concorrenti!). Qui leggiamo solo `livePlacesForIds` per allocare ID sintetici
        // non collidenti, `preSelectionSnap` per il CAS di selezione e il solo fallback di decodifica prefs.
        val livePlacesForIds = if (applyPlaces) gateway.readPlaces().filterNot { it.isGps } else emptyList()
        val preSelectionSnap = if (applyPlaces) gateway.readSelectionSnapshot() else SelectedPlaceStore.SelectionSnapshot(Place.GPS_ID, 0L)

        val prefsStillParked = FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID in prefsSpace.state.value.unreadable
        val replaceForeignPrefs = !baseMeta.adoptLocalOnInitialSync &&
          !baseMeta.isSpaceInitialized(FluidWeatherSyncSpaces.PREFERENCES.value)
        var remotePrefsToApply: SyncedPrefsSnapshot? = null
        if (applyPrefs && !prefsStillParked) {
          val remoteDoc = prefsSpace.state.value.records[FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID]
          val decodeFallback = if (replaceForeignPrefs) SyncedPrefsSnapshot.DEFAULTS else readLocalPrefs()
          remotePrefsToApply = when {
            remoteDoc != null -> decodePrefs(remoteDoc, fallback = decodeFallback)
            replaceForeignPrefs -> SyncedPrefsSnapshot.DEFAULTS
            else -> null
          }
        }

        // Scrive atomicamente il WAL con l'esatto `(pre, written)` catturato dentro la transazione
        // dello store PRIMA della mutazione; solo dopo successo aggiorna `rollbackLog` e `inFlightDomain`
        // cosi' un errore WAL abortisce la transazione prima di toccare lo store!
        fun commitWalBeforeStoreMutation(
          domain: WipeDomain,
          recordInto: WrittenRollbackLog.() -> Unit,
        ) {
          val candidate = rollbackLog.copy()
          candidate.recordInto()
          val wrote = syncStore.writeApplyRollbackWalIfSessionActiveStrict(
            boundGeneration = roundGuard.boundGen,
            boundAccountId = accountId,
            journal = candidate.toJournal(candidate.writtenDomains()),
          )
          if (!wrote) {
            throw CancellationException("Sessione sync invalidata prima della scrittura del WAL")
          }
          rollbackLog.recordInto()
          preCommitWalWritten = true
          inFlightDomain = domain
        }

        // Un 429 puo' arrivare dopo la cattura ma prima dell'invio dello spazio successivo.
        // Se non ci sta tutto, riserva il posto alle righe ancora da mandare, senza riordinare le altre.
        fun <T> List<Pair<String, T>>.takeForLocal(space: SyncSpaceId, limit: Int): List<Pair<String, T>> {
          if (limit <= 0) return emptyList()
          if (size <= limit) return this
          val pending = syncStore.handleFor(roundGuard.boundGen, accountId).transaction {
            records(space.value).filter { it.dirty }.mapTo(HashSet()) { it.recordId }
          }
          var available = limit - count { it.first in pending }
          return buildList {
            for (row in this@takeForLocal) {
              if (row.first !in pending) {
                if (available <= 0) continue
                available--
              }
              add(row)
              if (size == limit) break
            }
          }
        }

        var nextHighWaterPlaceId = maxOf(
          syncStore.readPlaceIdHighWater(),
          baseMeta.highWaterPlaceId,
          capturedLocal.places.maxOfOrNull { it.id } ?: 0L,
          baseMeta.placeIdToRecordId.keys.maxOrNull() ?: 0L,
        )
        var nextPlaceIdToRec = baseMeta.placeIdToRecordId
        var nextLastPlaces = baseMeta.lastPlaces
        var nextPlaceDeletes = emptySet<String>()

        // --- 1. Localita' (merge CAS atomico per-campo in una singola @Transaction Room) ---
        if (applyPlaces) {
          val placesRecords = placesSpace.state.value.records
          val unreadablePlaces = placesSpace.state.value.unreadable.toHashSet()
          val replaceForeignPlaces = !baseMeta.adoptLocalOnInitialSync &&
            !baseMeta.isSpaceInitialized(FluidWeatherSyncSpaces.PLACES.value)

          nextHighWaterPlaceId = maxOf(nextHighWaterPlaceId, livePlacesForIds.maxOfOrNull { it.id } ?: 0L)
          val reversePlaceMap = baseMeta.placeIdToRecordId.entries.associate { (id, rec) -> rec to id }
          val usedIds = livePlacesForIds.mapTo(HashSet()) { it.id } +
            capturedLocal.places.map { it.id } +
            baseMeta.placeIdToRecordId.keys
          var nextSyntheticId = maxOf(nextHighWaterPlaceId, SYNTHETIC_PLACE_ID_BASE - 1L) + 1L

          val computedIdToRec = LinkedHashMap<Long, String>()
          val syncedPlaces = ArrayList<Place>()
          val computedLastPlaces = LinkedHashMap<String, SyncedPlaceSnapshot>()

          if (!replaceForeignPlaces && unreadablePlaces.isNotEmpty()) {
            val capturedById = capturedLocal.places.associateBy { it.id }
            for (unreadableRec in unreadablePlaces) {
              val localId = reversePlaceMap[unreadableRec] ?: continue
              val existing = capturedById[localId] ?: continue
              computedIdToRec[localId] = unreadableRec
              // Ripresa da un backup, il giro prima non c'e': vale quello che si vede.
              computedLastPlaces[unreadableRec] = baseMeta.lastPlaces[unreadableRec] ?: existing.toSnapshot(sortOrder = 0)
              syncedPlaces += existing
            }
          }

          // Filtra sempre i record in `unreadablePlaces`: R35 espone il vecchio doc leggibile in `records`
          // insieme all'ID in `unreadable` — non va decodificato due volte ne' duplicato con un nuovo ID!
          val placeRows = placesRecords.entries
            .asSequence()
            .filter { (recId, _) -> recId !in unreadablePlaces }
            .mapNotNull { (recId, doc) -> decodePlace(doc)?.let { recId to it } }
            .sortedWith(compareBy<Pair<String, SyncedPlaceSnapshot>>({ it.second.sortOrder }, { it.first }))
            .toList()
          val parkedPlaces = computedLastPlaces.toList()
          val shownPlaces = groupCopies(parkedPlaces + placeRows, reversePlaceMap.keys, ::looksTheSame)
          val placeCopies = shownPlaces.associate { it.recordId to it.copies }
          val decodedPlaces = shownPlaces
            .filter { shown -> parkedPlaces.none { it.first == shown.recordId } }
            .map { it.recordId to it.row }
            .takeForLocal(FluidWeatherSyncSpaces.PLACES, FluidWeatherBackupSource.MAX_PLACES - syncedPlaces.size)

          val survivingDecodedRecIds = decodedPlaces.mapTo(HashSet()) { it.first }
          val disappearingMappedPlaces = if (replaceForeignPlaces) {
            emptyList()
          } else {
            capturedLocal.places.mapNotNull { cap ->
              val oldRec = baseMeta.placeIdToRecordId[cap.id] ?: return@mapNotNull null
              if (oldRec in survivingDecodedRecIds || oldRec in unreadablePlaces) return@mapNotNull null
              cap.id to cap.toSnapshot(sortOrder = 0)
            }
          }

          for ((recId, snap) in decodedPlaces) {
            val mappedLocalId = if (replaceForeignPlaces) {
              null
            } else {
              reversePlaceMap[recId] ?: disappearingMappedPlaces.firstOrNull { (oldId, oldSnap) ->
                oldId !in computedIdToRec && looksTheSame(oldSnap, snap)
              }?.first
            }
            // Anche gli id negativi sono buoni: sono i Luoghi comuni Pampa, e un id nuovo farebbe perdere la selezione e la
            // previsione gia' scaricata.
            val localId = mappedLocalId?.takeIf { it !in computedIdToRec }
              ?: run {
                while (nextSyntheticId in usedIds || nextSyntheticId in computedIdToRec) nextSyntheticId++
                val allocated = nextSyntheticId++
                if (allocated > nextHighWaterPlaceId) nextHighWaterPlaceId = allocated
                allocated
              }
            computedIdToRec[localId] = recId
            computedLastPlaces[recId] = snap
            syncedPlaces += Place(
              id = localId,
              name = snap.name,
              region = snap.region,
              latitude = snap.latitude,
              longitude = snap.longitude,
              zoneId = snap.zoneId,
            )
          }

          // Persiste durabilmente `fluid-sync-place-hwm` PRIMA che Room esponga un nuovo ID
          // sintetico: un crash dopo il commit Room seguito da cambio account non puo' mai riusare l'ID!
          syncStore.advancePlaceIdHighWater(nextHighWaterPlaceId)

          val (placeMerge, expectedSelVersion) = gateway.mergeSyncedPlacesReturningSelectionVersion(
            capturedPlaces = capturedLocal.places,
            syncedPlaces = syncedPlaces,
            maxPlaces = FluidWeatherBackupSource.MAX_PLACES,
            replaceForeignLocal = replaceForeignPlaces,
            preCommitSelectionVersion = preSelectionSnap.version,
            beforeCommit = { pre, written ->
              commitWalBeforeStoreMutation(WipeDomain.PLACES) {
                placesPre = pre
                placesWritten = written
                previousSelectedPlaceId = preSelectionSnap.placeId
                expectedSelectionVersion = preSelectionSnap.version
              }
            },
          )
          inFlightDomain = null
          if (placeMerge.needsFollowupSync) needsFollowupSync = true
          if (placeMerge.applied) {
            appliedLocally = true
            if (rollbackLog.placesWritten == null) {
              // Compatibilita' con fake gateway che non invocano `beforeCommit`.
              commitWalBeforeStoreMutation(WipeDomain.PLACES) {
                placesPre = placeMerge.preApplySnapshot
                placesWritten = placeMerge.written
                previousSelectedPlaceId = preSelectionSnap.placeId
                expectedSelectionVersion = expectedSelVersion
              }
              inFlightDomain = null
            } else if (expectedSelVersion != rollbackLog.expectedSelectionVersion) {
              rollbackLog.expectedSelectionVersion = expectedSelVersion
              val wrote = syncStore.writeApplyRollbackWalIfSessionActiveStrict(
                boundGeneration = roundGuard.boundGen,
                boundAccountId = accountId,
                journal = rollbackLog.toJournal(rollbackLog.writtenDomains()),
              )
              if (!wrote) {
                throw CancellationException("Sessione sync invalidata durante l'aggiornamento del WAL")
              }
            }
          }
          // Conserva nel baseline di cancellazione SOLO le righe effettivamente sopravvissute in Room
          // o esplicitamente eliminate dall'utente durante la rete: le righe tagliate dal limite locale
          // MAX_PLACES non devono MAI essere interpretate come cancellazioni locali verso il cloud!
          nextPlaceIdToRec = computedIdToRec.filterKeys { it in placeMerge.survivingIds }
          val removedMeanwhile = computedIdToRec.filterKeys { it in placeMerge.concurrentlyDeletedIds }.values.toHashSet()
          nextLastPlaces = knownAfterApply(computedLastPlaces, placeCopies, nextPlaceIdToRec.values.toHashSet(), removedMeanwhile, baseMeta.lastPlaces.keys)
          // Se ne resta un'altra uguale, al giro dopo questa sembrerebbe una sua copia: che e' stata tolta va scritto.
          nextPlaceDeletes = removedMeanwhile.intersect(baseMeta.lastPlaces.keys) - unreadablePlaces
        }

        // --- 2. Momenti (merge CAS atomico per-campo in una singola `DataStore.edit`) ---
        var nextRoutineIdToRec = baseMeta.routineIdToRecordId
        var nextLastRoutines = baseMeta.lastRoutines
        var nextRoutineDeletes = emptySet<String>()
        if (applyRoutines) {
          val routinesRecords = routinesSpace.state.value.records
          val unreadableRoutines = routinesSpace.state.value.unreadable.toHashSet()
          val replaceForeignRoutines = !baseMeta.adoptLocalOnInitialSync &&
            !baseMeta.isSpaceInitialized(FluidWeatherSyncSpaces.ROUTINES.value)

          val computedRoutineIdToRec = LinkedHashMap<String, String>()
          val computedLastRoutines = LinkedHashMap<String, SyncedRoutineSnapshot>()
          val syncedRoutines = ArrayList<RoutineWindow>()
          val seenRoutineIds = HashSet<String>()

          if (!replaceForeignRoutines && unreadableRoutines.isNotEmpty()) {
            val reverseRoutine = baseMeta.routineIdToRecordId.entries.associate { (id, rec) -> rec to id }
            val capturedById = capturedLocal.routines.associateBy { it.id }
            for (unreadableRec in unreadableRoutines) {
              val routineId = reverseRoutine[unreadableRec] ?: continue
              val existing = capturedById[routineId] ?: continue
              if (seenRoutineIds.add(routineId)) {
                computedRoutineIdToRec[routineId] = unreadableRec
                computedLastRoutines[unreadableRec] = baseMeta.lastRoutines[unreadableRec]?.copy(id = routineId) ?: existing.toSnapshot(sortOrder = 0)
                syncedRoutines += existing
              }
            }
          }

          val routineRows = routinesRecords.entries
            .asSequence()
            .filter { (recId, _) -> recId !in unreadableRoutines }
            .mapNotNull { (recId, doc) -> decodeRoutine(doc)?.let { recId to it } }
            .sortedWith(compareBy<Pair<String, SyncedRoutineSnapshot>>({ it.second.sortOrder }, { it.first }))
            .toList()
          val parkedRoutines = computedLastRoutines.toList()
          val ownRoutineIds = routineIdsApart(
            rows = parkedRoutines + routineRows,
            locked = parkedRoutines.mapTo(HashSet()) { it.first },
          )
          val shownRoutines = groupCopies(parkedRoutines + routineRows, baseMeta.routineIdToRecordId.values.toHashSet(), ::looksTheSame)
          val routineCopies = shownRoutines.associate { it.recordId to it.copies }
          val decodedRoutinePairs = shownRoutines
            .filter { shown -> parkedRoutines.none { it.first == shown.recordId } }
            .map { it.recordId to it.row }
            .takeForLocal(FluidWeatherSyncSpaces.ROUTINES, FluidWeatherBackupSource.MAX_ROUTINES - syncedRoutines.size)

          for ((recId, snap) in decodedRoutinePairs) {
            // Il nuovo id si manda al giro dopo, dalla cattura: qui il telefono lo usa gia', e l'altro arriva allo stesso.
            val window = toRoutineWindowOrNull(ownRoutineIds[recId]?.let { snap.copy(id = it) } ?: snap) ?: continue
            if (!seenRoutineIds.add(window.id)) continue
            if (window.id != snap.id) needsFollowupSync = true
            computedRoutineIdToRec[window.id] = recId
            computedLastRoutines[recId] = snap
            syncedRoutines += window
          }

          // L'id nuovo di un Momento di qui: quello della sua riga, o della copia che ne prende il posto se la sua e' stata tolta altrove.
          val windowIds = computedRoutineIdToRec.entries.associate { (id, rec) -> rec to id }
          val renamedCapturedIds = buildMap<String, String> {
            if (!replaceForeignRoutines) {
              val free = decodedRoutinePairs.filterTo(ArrayList()) { (recId, _) -> recId in windowIds && recId !in baseMeta.routineIdToRecordId.values }
              for (cap in capturedLocal.routines) {
                val oldRec = baseMeta.routineIdToRecordId[cap.id] ?: continue
                val newId = windowIds[oldRec] ?: run {
                  if (oldRec in routinesRecords) return@run null
                  val heir = free.firstOrNull { (_, snap) -> looksTheSame(cap.toSnapshot(sortOrder = 0), snap) } ?: return@run null
                  free -= heir
                  windowIds[heir.first]
                }
                if (newId != null && newId != cap.id) put(cap.id, newId)
              }
            }
          }

          val routineMerge = gateway.mergeSyncedRoutines(
            capturedRoutines = capturedLocal.routines,
            syncedRoutines = syncedRoutines,
            maxRoutines = FluidWeatherBackupSource.MAX_ROUTINES,
            replaceForeignLocal = replaceForeignRoutines,
            renamedCapturedIds = renamedCapturedIds,
            beforeCommit = { pre, written ->
              commitWalBeforeStoreMutation(WipeDomain.ROUTINES) {
                routinesPre = pre
                routinesWritten = written
              }
            },
          )
          inFlightDomain = null
          if (routineMerge.needsFollowupSync) needsFollowupSync = true
          if (routineMerge.applied) {
            appliedLocally = true
            if (rollbackLog.routinesWritten == null) {
              commitWalBeforeStoreMutation(WipeDomain.ROUTINES) {
                routinesPre = routineMerge.preApplySnapshot
                routinesWritten = routineMerge.written
              }
              inFlightDomain = null
            }
          }
          // Uno aggiunto mentre arrivava un altro con lo stesso id non e' quell'altro: fa la sua riga al giro dopo.
          val survivingRoutineIds = routineMerge.written.mapTo(HashSet()) { it.id } - routineMerge.concurrentlyAddedIds
          // Esclude dal baseline i Momenti omessi dal cap count/byte cosi' non diventano mai delete cloud!
          nextRoutineIdToRec = computedRoutineIdToRec.filterKeys { it in survivingRoutineIds }
          val removedMeanwhile = computedRoutineIdToRec.filterKeys { it in routineMerge.concurrentlyDeletedIds }.values.toHashSet()
          nextLastRoutines =
            knownAfterApply(computedLastRoutines, routineCopies, nextRoutineIdToRec.values.toHashSet(), removedMeanwhile, baseMeta.lastRoutines.keys)
          nextRoutineDeletes = removedMeanwhile.intersect(baseMeta.lastRoutines.keys) - unreadableRoutines
        }

        // --- 3. Preferenze (merge CAS atomico per-campo dentro ciascuna `DataStore.edit`) ---
        var nextLastPrefs = baseMeta.lastPrefs
        if (remotePrefsToApply != null) {
          val baselinePrefs = if (replaceForeignPrefs) null else baseMeta.lastPrefs
          val (prefsChanged, prefsReschedule, prefsConcurrent) = applyPrefsAtomically(
            captured = capturedLocal.prefs,
            remote = remotePrefsToApply,
            baseline = baselinePrefs,
            replaceForeignLocal = replaceForeignPrefs,
            rollbackLog = rollbackLog,
            commitWalBefore = ::commitWalBeforeStoreMutation,
            onDomainDone = { inFlightDomain = null },
          )
          if (prefsChanged) appliedLocally = true
          if (prefsReschedule) needAfterRestore = true
          if (prefsConcurrent) needsFollowupSync = true
          nextLastPrefs = remotePrefsToApply
        }

        if (rollbackLog.hasAnyWrite()) {
          gateway.syncStorageStrict()
        } else if (preCommitWalWritten) {
          withContext(NonCancellable) {
            syncStore.deleteApplyRollbackWalStrict()
          }
        }

        val nextInitialSpaces = buildSet {
          addAll(baseMeta.initialSyncedSpaces)
          if (applyPlaces) add(FluidWeatherSyncSpaces.PLACES.value)
          if (applyRoutines) add(FluidWeatherSyncSpaces.ROUTINES.value)
          if (applyPrefs && !prefsStillParked) add(FluidWeatherSyncSpaces.PREFERENCES.value)
        }
        val nextAdoptLocal = baseMeta.adoptLocalOnInitialSync ||
          FluidWeatherSyncSpaces.ALL.all { it.value in nextInitialSpaces }

        val latestDiskMeta = syncStore.readMetadata(roundGuard.boundGen, accountId) ?: baseMeta
        nextMeta = SyncBridgeMetadata(
          accountId = accountId,
          initialSyncedSpaces = nextInitialSpaces,
          adoptLocalOnInitialSync = nextAdoptLocal,
          pendingLocalClearForSwitch = false,
          highWaterPlaceId = maxOf(nextHighWaterPlaceId, latestDiskMeta.highWaterPlaceId),
          retryNotBeforeMillis = maxOf(preserveRetryDeadlineMillis, baseMeta.retryNotBeforeMillis, latestDiskMeta.retryNotBeforeMillis),
          placeIdToRecordId = nextPlaceIdToRec,
          routineIdToRecordId = nextRoutineIdToRec,
          lastPlaces = nextLastPlaces,
          lastRoutines = nextLastRoutines,
          lastPrefs = nextLastPrefs,
          pendingPlaceCaptures = if (applyPlaces) emptySet() else latestDiskMeta.pendingPlaceCaptures,
          pendingRoutineCaptures = if (applyRoutines) emptySet() else latestDiskMeta.pendingRoutineCaptures,
          pendingPlaceDeletes = if (applyPlaces) nextPlaceDeletes else latestDiskMeta.pendingPlaceDeletes,
          pendingRoutineDeletes = if (applyRoutines) nextRoutineDeletes else latestDiskMeta.pendingRoutineDeletes,
          inflightTrackers = baseMeta.inflightTrackers,
          placesApplyInProgress = if (applyPlaces) false else latestDiskMeta.placesApplyInProgress,
          routinesApplyInProgress = if (applyRoutines) false else latestDiskMeta.routinesApplyInProgress,
          dbOwnershipStamped = baseMeta.dbOwnershipStamped || latestDiskMeta.dbOwnershipStamped,
        )
        true
      } catch (t: Throwable) {
        // Cancellazione o errore I/O a meta' apply multi-dominio: rollback atomico di tutti i
        // domini gia' scritti e del solo eventuale dominio in volo PRIMA di rilasciare `DataWipeGuard`.
        val rollbackTargets = buildSet {
          addAll(rollbackLog.writtenDomains())
          inFlightDomain?.let(::add)
        }
        if (preCommitWalWritten && rollbackTargets.isNotEmpty()) {
          withContext(NonCancellable) {
            val remaining = rollbackWrittenDomainsInsideGuard(observedWipeState, currentState, rollbackLog, rollbackTargets)
            finalizeRollbackOutcomeInsideGuard(
              observedWipeState = observedWipeState,
              roundGuard = roundGuard,
              accountId = accountId,
              log = rollbackLog,
              remaining = remaining,
              clearPlacesApplyInProgress = markedPlacesApplyInProgressThisRound,
              clearRoutinesApplyInProgress = markedRoutinesApplyInProgressThisRound,
            )
          }
        } else {
          withContext(NonCancellable) {
            if (preCommitWalWritten) {
              runCatching { syncStore.deleteApplyRollbackWalStrict() }
            }
            if (markedPlacesApplyInProgressThisRound || markedRoutinesApplyInProgressThisRound) {
              runCatching {
                syncStore.updateMetadata(roundGuard.boundGen, accountId) { m ->
                  m.copy(
                    placesApplyInProgress = if (markedPlacesApplyInProgressThisRound) false else m.placesApplyInProgress,
                    routinesApplyInProgress = if (markedRoutinesApplyInProgressThisRound) false else m.routinesApplyInProgress,
                  )
                }
              }
            }
            exitSyncProvisionalWindowIfClean()
          }
        }
        throw t
      } finally {
        suppressLocalTriggers.decrementAndGet()
      }
    }

    if (!committed || nextMeta == null) {
      if (markedPlacesApplyInProgressThisRound || markedRoutinesApplyInProgressThisRound) {
        runCatching {
          syncStore.updateMetadata(roundGuard.boundGen, accountId) { m ->
            m.copy(
              placesApplyInProgress = if (markedPlacesApplyInProgressThisRound) false else m.placesApplyInProgress,
              routinesApplyInProgress = if (markedRoutinesApplyInProgressThisRound) false else m.routinesApplyInProgress,
            )
          }
        }
      }
      if (enteredProvisional) {
        exitSyncProvisionalWindowIfClean()
      }
      return null
    }

    // 2. Conferma LIVE post-commit (FUORI da DataWipeGuard e sotto NonCancellable, come Fase 7a):
    //    verifica LIVE prima e dopo `appKeys()`; se fallisce o lancia, esegue rollback atomico a 3 vie
    //    e conserva il WAL durevole + finestra provvisoria chiusa se qualsiasi dominio fallisce il rollback.
    if (rollbackLog.hasAnyWrite()) {
      var rollbackFailedIo: IOException? = null
      val confirmedPostCommit = withContext(NonCancellable) {
        val stillValid = try {
          awaitStoreAnswer(dispatcher, startupAnswerLimitMillis) {
            confirmLiveSessionAndKey(accountId, roundGuard, roundKeyEpoch, roundKeyBytes)
          }
        } catch (_: Throwable) {
          false
        }
        if (stillValid != true) {
          val ok = rollbackWrittenDomainsAndFinalize(
            observedWipeState = observedWipeState,
            roundGuard = roundGuard,
            accountId = accountId,
            log = rollbackLog,
            clearPlacesApplyInProgress = markedPlacesApplyInProgressThisRound,
            clearRoutinesApplyInProgress = markedRoutinesApplyInProgressThisRound,
          )
          if (!ok) {
            rollbackFailedIo = IOException("Rollback post-commit sync incompleto: recovery pendente")
          } else if (stillValid == null && isStillValidWithCachedAccount(roundGuard)) {
            // Lo Store non ha risposto in tempo. Dopo il rollback il worker deve riprovare.
            throw StoreConfirmationTimeout()
          }
          false
        } else {
          try {
            // Finalizzazione 2PC protetta sia da `DataWipeGuard` sia da `storeLifecycleLock` con
            // verifica della generazione `(roundGuard.boundGen, accountId)`: se un wipe profilo o
            // uno switch account e' intervenuto dopo `confirmLiveSessionAndKey`, NON ricrea MAI il
            // WAL su disco e ripulisce solo eventuali domini non ancora azzerati dal wipe.
            val wroteMeta = wipeGuard.withWipeState { currentState ->
              if (!currentState.sameAs(observedWipeState)) {
                val remaining = rollbackWrittenDomainsInsideGuard(observedWipeState, currentState, rollbackLog)
                if (remaining.isEmpty()) {
                  runCatching { gateway.syncStorageStrict() }
                  runCatching { syncStore.deleteApplyRollbackWalIfSessionActiveStrict(roundGuard.boundGen, accountId) }
                } else {
                  finalizeRollbackOutcomeInsideGuard(
                    observedWipeState = observedWipeState,
                    roundGuard = roundGuard,
                    accountId = accountId,
                    log = rollbackLog,
                    remaining = remaining,
                    clearPlacesApplyInProgress = markedPlacesApplyInProgressThisRound,
                    clearRoutinesApplyInProgress = markedRoutinesApplyInProgressThisRound,
                  )
                }
                false
              } else {
                syncStore.commitApplyAndClearWalIfSessionActiveStrict(
                  boundGeneration = roundGuard.boundGen,
                  boundAccountId = accountId,
                  committedJournal = rollbackLog.toJournal(emptySet()),
                  nextMeta = nextMeta!!,
                )
              }
            }
            exitSyncProvisionalWindowIfClean()
            wroteMeta
          } catch (io: IOException) {
            publishGateStateAtomic(ready = false, boundAccountId = accountId)
            rollbackFailedIo = io
            false
          }
        }
      }
      rollbackFailedIo?.let { throw it }
      if (!confirmedPostCommit) return null
    } else {
      val wroteMeta = try {
        syncStore.writeMetadata(roundGuard.boundGen, accountId, nextMeta!!)
      } catch (io: IOException) {
        publishGateStateAtomic(ready = false, boundAccountId = accountId)
        throw io
      } finally {
        if (enteredProvisional) {
          exitSyncProvisionalWindowIfClean()
        }
      }
      if (!wroteMeta) return null
    }

    if (needAfterRestore) {
      try {
        gateway.afterRestore()
      } catch (ce: CancellationException) {
        throw ce
      } catch (_: Throwable) {
        // Riallineamento allarmi/scheduler best-effort dopo apply sync.
      }
    }
    return ApplyResult(
      nextMetadata = nextMeta!!,
      appliedLocally = appliedLocally,
      needsFollowupSync = needsFollowupSync,
    )
  }

  private suspend fun finalizeRollbackOutcomeInsideGuard(
    observedWipeState: WipeState,
    roundGuard: RoundGuard,
    accountId: String,
    log: WrittenRollbackLog,
    remaining: Set<WipeDomain>,
    clearPlacesApplyInProgress: Boolean,
    clearRoutinesApplyInProgress: Boolean,
  ): Boolean {
    if (remaining.isNotEmpty()) {
      val journal = log.toJournal(remaining)
      pendingApplyRollback = PendingSyncRollback(observedWipeState, journal)
      runCatching {
        syncStore.writeApplyRollbackWalIfSessionActiveStrict(
          boundGeneration = roundGuard.boundGen,
          boundAccountId = accountId,
          journal = journal,
        )
      }
      publishGateStateAtomic(ready = false, boundAccountId = accountId)
      return false
    }
    return try {
      gateway.syncStorageStrict()
      syncStore.deleteApplyRollbackWalStrict()
      pendingApplyRollback = null
      if (clearPlacesApplyInProgress || clearRoutinesApplyInProgress) {
        runCatching {
          syncStore.updateMetadata(roundGuard.boundGen, accountId) { m ->
            m.copy(
              placesApplyInProgress = if (clearPlacesApplyInProgress) false else m.placesApplyInProgress,
              routinesApplyInProgress = if (clearRoutinesApplyInProgress) false else m.routinesApplyInProgress,
            )
          }
        }
      }
      exitSyncProvisionalWindowIfClean()
      true
    } catch (_: Throwable) {
      val journal = log.toJournal(emptySet())
      pendingApplyRollback = PendingSyncRollback(observedWipeState, journal)
      runCatching {
        syncStore.writeApplyRollbackWalIfSessionActiveStrict(
          boundGeneration = roundGuard.boundGen,
          boundAccountId = accountId,
          journal = journal,
        )
      }
      publishGateStateAtomic(ready = false, boundAccountId = accountId)
      false
    }
  }

  private suspend fun rollbackWrittenDomainsAndFinalize(
    observedWipeState: WipeState,
    roundGuard: RoundGuard,
    accountId: String,
    log: WrittenRollbackLog,
    clearPlacesApplyInProgress: Boolean,
    clearRoutinesApplyInProgress: Boolean,
  ): Boolean = wipeGuard.withWipeState { currentState ->
    suppressLocalTriggers.incrementAndGet()
    try {
      val remaining = rollbackWrittenDomainsInsideGuard(observedWipeState, currentState, log)
      finalizeRollbackOutcomeInsideGuard(
        observedWipeState = observedWipeState,
        roundGuard = roundGuard,
        accountId = accountId,
        log = log,
        remaining = remaining,
        clearPlacesApplyInProgress = clearPlacesApplyInProgress,
        clearRoutinesApplyInProgress = clearRoutinesApplyInProgress,
      )
    } finally {
      suppressLocalTriggers.decrementAndGet()
    }
  }

  private suspend fun rollbackWrittenDomainsInsideGuard(
    observedWipeState: WipeState,
    currentState: WipeState,
    log: WrittenRollbackLog,
    targetDomains: Set<WipeDomain> = log.writtenDomains(),
  ): Set<WipeDomain> {
    val unCleared = observedWipeState.unClearedDomainsComparedTo(currentState) intersect targetDomains
    return rollbackJournalDomainsInsideGuard(unCleared, log.toJournal(unCleared))
  }

  /**
   * Tenta il rollback atomico CAS per ciascun dominio in [targetDomains] senza ingoiare errori:
   * - se il WAL contiene `written != null`, esegue il rollback CAS a 3 vie;
   * - se il WAL era pre-commit (`written == null`, es. crash fra commit Room/DataStore e scrittura
   *   del WAL post-commit), ripristina esattamente lo stato `pre` fotografato prima della mutazione.
   * Restituisce l'insieme esatto dei domini che hanno fallito e devono restare nel WAL di recupero.
   */
  private suspend fun rollbackJournalDomainsInsideGuard(
    targetDomains: Set<WipeDomain>,
    journal: SyncApplyRollbackJournal,
  ): Set<WipeDomain> {
    val remaining = LinkedHashSet<WipeDomain>()
    suspend fun attempt(domain: WipeDomain, block: suspend () -> Unit) {
      if (domain !in targetDomains) return
      try {
        block()
      } catch (ce: CancellationException) {
        remaining += domain
        throw ce
      } catch (_: Throwable) {
        remaining += domain
      }
    }
    attempt(WipeDomain.PLACES) {
      val pre = journal.placesPre ?: return@attempt
      val written = journal.placesWritten
      if (written != null) {
        gateway.rollbackPlacesAndSelection(
          snapshotPlaces = pre,
          writtenPlaces = written,
          previousSelectedPlaceId = journal.previousSelectedPlaceId,
          expectedSelectionVersion = journal.expectedSelectionVersion,
        )
      } else {
        if (gateway.readPlaces().filterNot { it.isGps } != pre) {
          gateway.replacePlaces(pre)
        }
        val surviving = pre.mapTo(HashSet()) { it.id }
        val targetSel = if (journal.previousSelectedPlaceId == Place.GPS_ID || journal.previousSelectedPlaceId in surviving) {
          journal.previousSelectedPlaceId
        } else {
          Place.GPS_ID
        }
        if (gateway.readSelectedPlaceId() != targetSel) {
          gateway.restoreSelectedPlaceId(targetSel)
        }
      }
    }
    attempt(WipeDomain.ROUTINES) {
      val pre = journal.routinesPre ?: return@attempt
      val written = journal.routinesWritten
      if (written != null) {
        gateway.rollbackRoutines(pre, written)
      } else if (gateway.readRoutines() != pre) {
        gateway.replaceRoutines(pre)
      }
    }
    attempt(WipeDomain.UNITS) {
      val pre = journal.unitsPre ?: return@attempt
      val written = journal.unitsWritten
      if (written != null) {
        gateway.rollbackUnitOverrides(written, pre)
      } else if (gateway.readUnitOverrides() != pre) {
        gateway.replaceUnitOverrides(pre)
      }
    }
    attempt(WipeDomain.NOTIFICATIONS) {
      val pre = journal.notifPre ?: return@attempt
      val written = journal.notifWritten
      if (written != null) {
        gateway.rollbackNotificationSettings(written, pre)
      } else if (gateway.readNotificationSettings() != pre) {
        gateway.replaceNotificationSettings(pre)
      }
    }
    attempt(WipeDomain.HOME_LAYOUT) {
      val pre = journal.layoutPre ?: return@attempt
      val written = journal.layoutWritten
      if (written != null) {
        gateway.rollbackHomeLayoutOrder(written, pre)
      } else if (gateway.readHomeLayoutOrder() != pre) {
        gateway.replaceHomeLayoutOrder(pre)
      }
    }
    attempt(WipeDomain.APPEARANCE) {
      val pre = journal.appearPre ?: return@attempt
      val written = journal.appearWritten
      if (written != null) {
        gateway.rollbackAppearanceSettings(written, pre)
      } else if (gateway.readAppearanceSettings() != pre) {
        gateway.replaceAppearanceSettings(pre)
      }
    }
    attempt(WipeDomain.SAMPLING) {
      val pre = journal.samplingPre ?: return@attempt
      val written = journal.samplingWritten
      if (written != null) {
        gateway.rollbackSamplingSettings(written, pre)
      } else if (gateway.readSamplingSettings() != pre) {
        gateway.replaceSamplingSettings(pre)
      }
    }
    attempt(WipeDomain.FUSION_ONLY) {
      if (journal.fusionChanged) {
        gateway.rollbackFusionOnlyProviderId(journal.fusionWritten, journal.fusionPre)
      } else if (gateway.readFusionOnlyProviderId() != journal.fusionPre) {
        gateway.replaceFusionOnlyProviderId(journal.fusionPre)
      }
    }
    attempt(WipeDomain.ARIA_PREFS) {
      if (journal.ariaChanged) {
        gateway.rollbackAriaIncludePageByDefault(journal.ariaWritten, journal.ariaPre)
      } else if (gateway.readAriaIncludePageByDefault() != journal.ariaPre) {
        gateway.replaceAriaIncludePageByDefault(journal.ariaPre)
      }
    }
    return remaining
  }

  private suspend fun applyPrefsAtomically(
    captured: SyncedPrefsSnapshot,
    remote: SyncedPrefsSnapshot,
    baseline: SyncedPrefsSnapshot?,
    replaceForeignLocal: Boolean,
    rollbackLog: WrittenRollbackLog,
    commitWalBefore: (WipeDomain, WrittenRollbackLog.() -> Unit) -> Unit,
    onDomainDone: () -> Unit,
  ): Triple<Boolean, Boolean, Boolean> {
    var changed = false
    var needsReschedule = false
    var hadConcurrent = false

    val unitsRes = gateway.mergeSyncedUnitOverrides(
      captured = toUnitOverrides(captured),
      remote = toUnitOverrides(remote),
      baseline = baseline?.let(::toUnitOverrides),
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.UNITS) {
          unitsPre = pre
          unitsWritten = written
        }
      },
    )
    onDomainDone()
    if (unitsRes.hadConcurrentEdit) hadConcurrent = true
    if (unitsRes.applied) {
      changed = true
      if (rollbackLog.unitsWritten == null) {
        commitWalBefore(WipeDomain.UNITS) {
          unitsPre = unitsRes.preApply
          unitsWritten = unitsRes.written
        }
        onDomainDone()
      }
    }

    val notifRes = gateway.mergeSyncedNotificationSettings(
      captured = toNotificationSettings(captured),
      remote = toNotificationSettings(remote),
      baseline = baseline?.let(::toNotificationSettings),
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.NOTIFICATIONS) {
          notifPre = pre
          notifWritten = written
        }
      },
    )
    onDomainDone()
    if (notifRes.hadConcurrentEdit) hadConcurrent = true
    if (notifRes.applied) {
      changed = true
      needsReschedule = true
      if (rollbackLog.notifWritten == null) {
        commitWalBefore(WipeDomain.NOTIFICATIONS) {
          notifPre = notifRes.preApply
          notifWritten = notifRes.written
        }
        onDomainDone()
      }
    }

    val layoutRes = gateway.mergeSyncedHomeLayoutOrder(
      captured = captured.homeLayoutOrder,
      remote = remote.homeLayoutOrder.take(FluidWeatherBackupSource.MAX_LAYOUT_ITEMS),
      baseline = baseline?.homeLayoutOrder,
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.HOME_LAYOUT) {
          layoutPre = pre
          layoutWritten = written
        }
      },
    )
    onDomainDone()
    if (layoutRes.hadConcurrentEdit) hadConcurrent = true
    if (layoutRes.applied) {
      changed = true
      if (rollbackLog.layoutWritten == null) {
        commitWalBefore(WipeDomain.HOME_LAYOUT) {
          layoutPre = layoutRes.preApply
          layoutWritten = layoutRes.written
        }
        onDomainDone()
      }
    }

    val appearRes = gateway.mergeSyncedAppearanceSettings(
      captured = toAppearanceSettings(captured),
      remote = toAppearanceSettings(remote),
      baseline = baseline?.let(::toAppearanceSettings),
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.APPEARANCE) {
          appearPre = pre
          appearWritten = written
        }
      },
    )
    onDomainDone()
    if (appearRes.hadConcurrentEdit) hadConcurrent = true
    if (appearRes.applied) {
      changed = true
      if (rollbackLog.appearWritten == null) {
        commitWalBefore(WipeDomain.APPEARANCE) {
          appearPre = appearRes.preApply
          appearWritten = appearRes.written
        }
        onDomainDone()
      }
    }

    val samplingRes = gateway.mergeSyncedSamplingSettings(
      captured = toSamplingSettings(captured),
      remote = toSamplingSettings(remote),
      baseline = baseline?.let(::toSamplingSettings),
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.SAMPLING) {
          samplingPre = pre
          samplingWritten = written
        }
      },
    )
    onDomainDone()
    if (samplingRes.hadConcurrentEdit) hadConcurrent = true
    if (samplingRes.applied) {
      changed = true
      needsReschedule = true
      if (rollbackLog.samplingWritten == null) {
        commitWalBefore(WipeDomain.SAMPLING) {
          samplingPre = samplingRes.preApply
          samplingWritten = samplingRes.written
        }
        onDomainDone()
      }
    }

    val fusionRes = gateway.mergeSyncedFusionOnlyProviderId(
      captured = captured.fusionOnlyProviderId,
      remote = remote.fusionOnlyProviderId,
      hasBaseline = baseline != null,
      baseline = baseline?.fusionOnlyProviderId,
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.FUSION_ONLY) {
          fusionChanged = true
          fusionPre = pre
          fusionWritten = written
        }
      },
    )
    onDomainDone()
    if (fusionRes.hadConcurrentEdit) hadConcurrent = true
    if (fusionRes.applied) {
      changed = true
      if (!rollbackLog.fusionChanged) {
        commitWalBefore(WipeDomain.FUSION_ONLY) {
          fusionChanged = true
          fusionPre = fusionRes.preApply
          fusionWritten = fusionRes.written
        }
        onDomainDone()
      }
    }

    val ariaRes = gateway.mergeSyncedAriaIncludePageByDefault(
      captured = captured.ariaIncludePageByDefault,
      remote = remote.ariaIncludePageByDefault,
      baseline = baseline?.ariaIncludePageByDefault,
      replaceForeignLocal = replaceForeignLocal,
      beforeCommit = { pre, written ->
        commitWalBefore(WipeDomain.ARIA_PREFS) {
          ariaChanged = true
          ariaPre = pre
          ariaWritten = written
        }
      },
    )
    onDomainDone()
    if (ariaRes.hadConcurrentEdit) hadConcurrent = true
    if (ariaRes.applied) {
      changed = true
      if (!rollbackLog.ariaChanged) {
        commitWalBefore(WipeDomain.ARIA_PREFS) {
          ariaChanged = true
          ariaPre = ariaRes.preApply
          ariaWritten = ariaRes.written
        }
        onDomainDone()
      }
    }

    return Triple(changed, needsReschedule, hadConcurrent)
  }

  private fun recordRetryLaterAtDeadline(
    boundGen: Long,
    accountId: String,
    targetDeadlineMillis: Long,
    shouldScheduleNow: Boolean = true,
  ): Pair<Long, Boolean> {
    val previous = retryNotBeforeWallMillis.getAndAccumulate(targetDeadlineMillis, ::maxOf)
    val mergedDeadline = maxOf(previous, targetDeadlineMillis)
    val effectiveDelay = (mergedDeadline - wall()).coerceIn(1_000L, 3_600_000L)
    var scheduled = false
    if (shouldScheduleNow && mergedDeadline > previous) {
      runCatching {
        scheduleRetryAfterSync(effectiveDelay)
        scheduled = true
      }
    }
    // Persiste durabilmente `retryNotBeforeMillis` sul sidecar SENZA ingoiare `IOException`:
    // la scadenza in memoria resta attiva, e un errore su disco propaga -> `RetryableStorageIo`.
    syncStore.updateMetadata(boundGen, accountId) { meta ->
      if (meta.retryNotBeforeMillis >= mergedDeadline) {
        meta
      } else {
        meta.copy(retryNotBeforeMillis = mergedDeadline)
      }
    }
    return mergedDeadline to scheduled
  }

  private fun isFatalSessionFailure(failure: SyncFailure): Boolean =
    failure is SyncFailure.Rejected && failure.code in FATAL_SESSION_CODES

  private fun handleFailure(
    accountId: String,
    boundGen: Long,
    fluidSync: FluidSync,
    failure: SyncFailure,
    alreadyScheduledRetryAfter: Boolean = false,
    observedRetryDeadlineMillis: Long = 0L,
  ): SyncRunOutcome = when (failure) {
    SyncFailure.Offline -> {
      publishActive(accountId, fluidSync.overview.value)
      SyncRunOutcome.RetryableOffline
    }
    is SyncFailure.RetryLater -> {
      val targetDeadline = if (observedRetryDeadlineMillis > 0L) {
        observedRetryDeadlineMillis
      } else {
        wall() + failure.afterMillis.coerceIn(1_000L, 3_600_000L)
      }
      val (mergedDeadline, scheduledNow) = recordRetryLaterAtDeadline(
        boundGen = boundGen,
        accountId = accountId,
        targetDeadlineMillis = targetDeadline,
        shouldScheduleNow = !alreadyScheduledRetryAfter,
      )
      val remaining = (mergedDeadline - wall()).coerceAtLeast(1_000L)
      publishActive(accountId, fluidSync.overview.value.copy(failure = SyncFailure.RetryLater(remaining)))
      SyncRunOutcome.RetryableLater(remaining, alreadyScheduled = alreadyScheduledRetryAfter || scheduledNow)
    }
    is SyncFailure.Rejected -> when (failure.code) {
      PampaAccountSyncRelay.CODE_NOT_ALLOWED -> {
        publishNonActive(SyncUiMode.PendingStoreGrant, accountId)
        SyncRunOutcome.PendingStoreGrant
      }
      PampaAccountSyncRelay.CODE_LOCKED -> {
        publishNonActive(SyncUiMode.Locked, accountId)
        SyncRunOutcome.Locked
      }
      PampaAccountSyncRelay.CODE_NO_E2E -> {
        publishNonActive(SyncUiMode.NoE2e, accountId)
        SyncRunOutcome.NoE2e
      }
      PampaAccountSyncRelay.CODE_SIGNED_OUT,
      PampaAccountSyncRelay.CODE_DISCONNECTED -> {
        cancelBackgroundSync()
        publishNonActive(SyncUiMode.SignedOut)
        SyncRunOutcome.SignedOut
      }
      PampaAccountSyncRelay.CODE_NO_STORE -> {
        cancelBackgroundSync()
        publishNonActive(SyncUiMode.NoStore)
        SyncRunOutcome.NoStore
      }
      PampaAccountSyncRelay.CODE_STORE_TOO_OLD -> {
        cancelBackgroundSync()
        publishNonActive(SyncUiMode.StoreTooOld)
        SyncRunOutcome.StoreTooOld
      }
      PampaAccountSyncRelay.CODE_ABORTED -> {
        clearSyncingFallback(accountId, fluidSync)
        SyncRunOutcome.WipedOrSwitched
      }
      CODE_UNREADABLE -> {
        publishActive(accountId, fluidSync.overview.value)
        SyncRunOutcome.RetryableUnreadable
      }
      else -> {
        publishActive(accountId, fluidSync.overview.value)
        SyncRunOutcome.Rejected(failure.code)
      }
    }
  }

  private fun publishNonActive(mode: SyncUiMode, accountId: String? = null) {
    _state.value = SyncUiState(
      mode = mode,
      accountId = accountId,
      status = SyncStatus(),
      pendingChanges = 0,
      lastSyncedMillis = null,
    )
  }

  private fun publishSyncing(accountId: String, overview: SyncOverview) {
    val syncingOverview = overview.copy(syncing = true)
    _state.value = SyncUiState(
      mode = SyncUiMode.Active,
      accountId = accountId,
      status = syncingOverview.toSyncStatus(SyncPhrases.of(FluidLanguage.current), spaceLabelProvider),
      pendingChanges = syncingOverview.pending,
      lastSyncedMillis = syncingOverview.lastSuccessMillis,
    )
  }

  private fun publishActive(accountId: String, overview: SyncOverview) {
    val settledOverview = overview.copy(syncing = false)
    _state.value = SyncUiState(
      mode = SyncUiMode.Active,
      accountId = accountId,
      status = settledOverview.toSyncStatus(SyncPhrases.of(FluidLanguage.current), spaceLabelProvider),
      pendingChanges = settledOverview.pending,
      lastSyncedMillis = settledOverview.lastSuccessMillis,
    )
  }

  private fun generateOpaqueId(prefix: String): String {
    val bytes = ByteArray(12)
    rng.nextBytes(bytes)
    val hex = bytes.joinToString("") { "%02x".format(it) }
    return "$prefix$hex"
  }

  companion object {
    private const val LOCAL_CHANGE_DEBOUNCE_MILLIS = 1_500L
    private const val DUPLICATE_COORD_EPSILON = 1e-3
    private const val MAX_NAME_CHARS = 200
    private const val MAX_COMPENSATING_TOMBSTONE_ATTEMPTS = 5
    private const val CODE_UNREADABLE = "unreadable"

    /**
     * Base monotona per gli ID numerici locali assegnati a localita' arrivate dal cloud:
     * ben oltre gli ID geocoder (Open-Meteo/Nominatim), impedisce il riuso dell'ID di una citta'
     * eliminata e protegge i widget dall'aprire una localita' sbagliata.
     */
    internal const val SYNTHETIC_PLACE_ID_BASE = 100_000_000_000L

    /**
     * Batch di al piu' 10 righe per POST: anche con buste cifrate al limite di 64 KiB (~88 KiB
     * in base64 + JSON), 10 righe restano matematicamente sotto il limite aggregato di 1 MiB del relay,
     * mentre 12 giri per sync inviano comunque fino a 120 modifiche per sessione.
     */
    /** Una risposta normale dello Store arriva in decimi di secondo. */
    internal const val STARTUP_ANSWER_LIMIT_MILLIS = 3_000L

    internal val DEFAULT_SYNC_CONFIG = SyncConfig(
      pushBatchSize = 10,
      maxPushRounds = 12,
    )

    private val FATAL_SESSION_CODES = setOf(
      PampaAccountSyncRelay.CODE_NOT_ALLOWED,
      PampaAccountSyncRelay.CODE_LOCKED,
      PampaAccountSyncRelay.CODE_NO_E2E,
      PampaAccountSyncRelay.CODE_SIGNED_OUT,
      PampaAccountSyncRelay.CODE_DISCONNECTED,
      PampaAccountSyncRelay.CODE_NO_STORE,
      PampaAccountSyncRelay.CODE_STORE_TOO_OLD,
      PampaAccountSyncRelay.CODE_ABORTED,
    )

    private const val F_NAME = "name"
    private const val F_REGION = "region"
    private const val F_LAT = "lat"
    private const val F_LON = "lon"
    private const val F_ZONE = "zone"
    private const val F_SORT = "sort"
    private const val F_ROUTINE_ID = "rid"
    private const val F_DAYS_MASK = "days"
    private const val F_WINDOW = "win"
    private const val F_START_MIN = "start"
    private const val F_END_MIN = "end"

    private const val P_UNIT_TEMP = "u_temp"
    private const val P_UNIT_WIND = "u_wind"
    private const val P_UNIT_PRESSURE = "u_press"
    private const val P_UNIT_PRECIP = "u_precip"
    private const val P_UNIT_DIST = "u_dist"
    private const val P_NOTIF_NOWCAST = "n_nowcast"
    private const val P_NOTIF_PRECIP = "n_precip"
    private const val P_NOTIF_ALERTS = "n_alerts"
    private const val P_NOTIF_SUMMARY = "n_summary"
    private const val P_NOTIF_HOUR = "n_hour"
    private const val P_NOTIF_MIN = "n_min"
    private const val P_HOME_LAYOUT = "h_layout"
    private const val P_APPEAR_AUTO = "a_auto"
    private const val P_APPEAR_LEVEL = "a_level"
    private const val P_APPEAR_POWER = "a_power"
    private const val P_APPEAR_MOTION = "a_motion"
    private const val P_APPEAR_WIDGET = "a_widget"
    private const val P_SAMPLING_MODE = "s_mode"
    private const val P_SAMPLING_CONT = "s_cont"
    private const val P_FUSION_ONLY = "f_only"
    private const val P_ARIA_PAGE = "ia_page"
    private const val P_NOTIF_QUIET = "n_quiet"
    private const val P_NOTIF_QUIET_START = "n_q_start"
    private const val P_NOTIF_QUIET_END = "n_q_end"
    private const val P_NOTIF_BUDGET = "n_budget"
    private const val P_NOTIF_MOMENTS = "n_moments"

    fun forApp(
      context: Context,
      gateway: FluidWeatherBackupGateway,
      wipeGuard: DataWipeGuard,
      isStorageReady: () -> Boolean,
      provisionalSequence: () -> Long,
      onSyncProvisionalChanged: (Boolean) -> Unit = {},
      onAccountSwitchClear: suspend () -> Unit = {},
      afterAccountSwitchClear: suspend () -> Unit = {},
      manualSyncScope: CoroutineScope? = null,
    ): FluidWeatherSyncService {
      val app = context.applicationContext
      val accountPort = SystemSyncAccountPort(app)
      val http = UrlConnectionSyncHttp()
      val syncStore = WipeSafeSyncStore.forApp(
        context = app,
        canOpenStore = { isStorageReady() && provisionalSequence() % 2L == 0L },
      )
      return FluidWeatherSyncService(
        gateway = gateway,
        account = accountPort,
        syncStore = syncStore,
        wipeGuard = wipeGuard,
        packageName = app.packageName,
        nodeProvider = { EngineInstallId.get(app) },
        relayFactory = { expectedAccount, canSend, confirmAccount ->
          PampaAccountSyncRelay(
            http = http,
            account = accountPort,
            currentEpoch = { (accountPort.appKeys() as? AppKeyResult.Ok)?.current ?: 0 },
            expectedAccountId = expectedAccount,
            canSend = canSend,
            confirmAccount = confirmAccount,
          )
        },
        sealerFactory = { expectedAccount, confirmAccount, expectedRoundKey ->
          PampaAppKeySealer(
            expectedAccountId = expectedAccount,
            currentAccountId = { (accountPort.currentCachedState() as? AccountState.SignedIn)?.profile?.id },
            packageName = app.packageName,
            fetchAppKeys = { accountPort.appKeys() },
            confirmAccount = confirmAccount,
            expectedRoundKey = expectedRoundKey,
          )
        },
        isStorageReady = isStorageReady,
        provisionalSequence = provisionalSequence,
        onSyncProvisionalChanged = onSyncProvisionalChanged,
        onAccountSwitchClear = onAccountSwitchClear,
        afterAccountSwitchClear = afterAccountSwitchClear,
        scheduleBackgroundSync = { FluidWeatherSyncWork.request(app) },
        scheduleFollowupSync = { FluidWeatherSyncWork.requestFollowup(app) },
        scheduleRetryAfterSync = { delayMs -> FluidWeatherSyncWork.scheduleRetryAfter(app, delayMs) },
        cancelRetryAfterSync = { FluidWeatherSyncWork.cancelRetryAfter(app) },
        schedulePeriodicSync = { FluidWeatherSyncWork.schedulePeriodic(app) },
        cancelBackgroundSync = { FluidWeatherSyncWork.cancelAll(app) },
        spaceLabelProvider = { space ->
          when (space) {
            FluidWeatherSyncSpaces.PLACES -> app.getString(StringsR.string.data_sync_space_places)
            FluidWeatherSyncSpaces.ROUTINES -> app.getString(StringsR.string.data_sync_space_routines)
            FluidWeatherSyncSpaces.PREFERENCES -> app.getString(StringsR.string.data_sync_space_preferences)
            else -> space.value
          }
        },
        manualSyncScope = manualSyncScope,
      )
    }

    internal fun defaultSpaceDisplayName(space: SyncSpaceId): String {
      val italian = FluidLanguage.current == FluidLanguage.Italian
      return when (space) {
        FluidWeatherSyncSpaces.PLACES -> if (italian) "Località" else "Places"
        FluidWeatherSyncSpaces.ROUTINES -> if (italian) "Momenti" else "Routines"
        FluidWeatherSyncSpaces.PREFERENCES -> if (italian) "Preferenze" else "Preferences"
        else -> space.value
      }
    }

    internal fun encodeTimeWindow(startNanoOfDay: Long, endNanoOfDay: Long): String {
      val wholeMinutes = (startNanoOfDay % WipeSafeSyncStore.NANOS_PER_MINUTE == 0L) &&
        (endNanoOfDay % WipeSafeSyncStore.NANOS_PER_MINUTE == 0L)
      return if (wholeMinutes) {
        "${startNanoOfDay / WipeSafeSyncStore.NANOS_PER_MINUTE}:${endNanoOfDay / WipeSafeSyncStore.NANOS_PER_MINUTE}"
      } else {
        "n:$startNanoOfDay:$endNanoOfDay"
      }
    }

    internal fun decodeTimeWindow(encoded: String?): Pair<Long, Long>? {
      val parts = encoded?.split(':') ?: return null
      return when {
        parts.size == 3 && parts[0] == "n" -> {
          val start = parts[1].toLongOrNull()?.takeIf { it in 0L until WipeSafeSyncStore.NANOS_PER_DAY } ?: return null
          val end = parts[2].toLongOrNull()?.takeIf { it in 0L until WipeSafeSyncStore.NANOS_PER_DAY } ?: return null
          if (start == end) return null
          start to end
        }
        parts.size == 2 -> {
          val startMin = parts[0].toIntOrNull()?.takeIf { it in 0 until 24 * 60 } ?: return null
          val endMin = parts[1].toIntOrNull()?.takeIf { it in 0 until 24 * 60 } ?: return null
          if (startMin == endMin) return null
          (startMin.toLong() * WipeSafeSyncStore.NANOS_PER_MINUTE) to (endMin.toLong() * WipeSafeSyncStore.NANOS_PER_MINUTE)
        }
        else -> null
      }
    }

    internal fun encodeDaysMask(days: Set<DayOfWeek>): Int {
      var mask = 0
      for (day in days) {
        mask = mask or (1 shl (day.value - 1))
      }
      return mask
    }

    internal fun decodeDaysMask(mask: Int): Set<DayOfWeek> = buildSet {
      for (day in DayOfWeek.entries) {
        if ((mask and (1 shl (day.value - 1))) != 0) add(day)
      }
    }

    internal fun isSamePlace(a: SyncedPlaceSnapshot, b: SyncedPlaceSnapshot): Boolean =
      a.name.trim().equals(b.name.trim(), ignoreCase = true) &&
        abs(a.latitude - b.latitude) < DUPLICATE_COORD_EPSILON &&
        abs(a.longitude - b.longitude) < DUPLICATE_COORD_EPSILON

    /**
     * E-386 · Lo stesso posto salvato su due telefoni sono due righe del cloud, e nessuna si cancella da sola: due telefoni che
     * scelgono ognuno la sua le perderebbero tutte e due. Qui se ne mostra una, e «Togli» le toglie insieme. Se cambia qualcosa
     * che si legge sono due localita'.
     */
    internal fun looksTheSame(a: SyncedPlaceSnapshot, b: SyncedPlaceSnapshot): Boolean =
      isSamePlace(a, b) && a.region.orEmpty().trim().equals(b.region.orEmpty().trim(), ignoreCase = true)

    /** L'id di un Momento non si vede: due fatti a mano su due telefoni ne hanno sempre due, e se si leggono uguali sono copie. */
    internal fun looksTheSame(a: SyncedRoutineSnapshot, b: SyncedRoutineSnapshot): Boolean =
      a.copy(id = "", sortOrder = 0) == b.copy(id = "", sortOrder = 0)

    /**
     * Una riga per ogni gruppo di uguali: quella che il telefono mostrava gia' ([mapped]), se no la prima. Se ne mostrava piu'
     * d'una restano tutte: dall'elenco non si toglie niente da solo. Ognuna sta al suo posto e non a quello di una copia, o due
     * telefoni che ne mostrano due diverse si riscriverebbero l'ordine a ogni giro. «Uguale» vale a catena: tre Roma a 90 metri
     * l'una dall'altra sono un gruppo solo in qualunque ordine arrivino, o ogni telefono ne farebbe di diversi e toglierebbe le
     * righe degli altri.
     */
    internal fun <T> groupCopies(rows: List<Pair<String, T>>, mapped: Set<String>, same: (T, T) -> Boolean): List<ShownRow<T>> {
      val groups = ArrayList<MutableList<Pair<String, T>>>()
      for (row in rows) {
        val touching = groups.filter { group -> group.any { same(it.second, row.second) } }
        val group = touching.firstOrNull() ?: ArrayList<Pair<String, T>>().also(groups::add)
        for (other in touching.drop(1)) {
          group += other
          groups.removeAll { it === other }
        }
        group += row
      }
      val position = rows.withIndex().associate { (index, row) -> row.first to index }
      return groups.flatMap { group ->
        val shown = group.filter { it.first in mapped }.ifEmpty { listOf(group.first()) }
        val copies = group - shown.toSet()
        shown.mapIndexed { index, row -> ShownRow(row.first, row.second, if (index == 0) copies else emptyList()) }
      }.sortedBy { position.getValue(it.recordId) }
    }

    /**
     * L'ordine delle righe che si vedono, da [rows] (identificativo e ordine che avevano nel cloud, null se sono nuove). Se stanno
     * gia' in fila restano i numeri che hanno, anche coi buchi di quelle tolte: chi non ha spostato niente non riscrive niente.
     * Se qualcuno le ha spostate, o ne ha messa una nuova prima di un'altra, si rinumerano tutte e il secondo valore e' vero:
     * anche dove i numeri basterebbero qui, le copie che vedono gli altri ne hanno di diversi.
     */
    internal fun sortOrdersOf(rows: List<Pair<String, Int?>>): Pair<List<Int>, Boolean> {
      val kept = ArrayList<Int>()
      for ((index, row) in rows.withIndex()) kept += row.second ?: maxOf(index, (kept.lastOrNull() ?: -1) + 1)
      val inOrder = rows.indices.drop(1).all {
        val newBeforeOld = rows[it - 1].second == null && rows[it].second != null
        !newBeforeOld && compareValuesBy(it - 1, it, { i -> kept[i] }, { i -> rows[i].first }) < 0
      }
      return if (inOrder) kept to false else rows.indices.toList() to true
    }

    /** Le copie di [recordId] che questo telefono conosce, da quello che c'era all'ultimo giro: a catena come in [groupCopies], senza passare da [others]. */
    internal fun <T> Map<String, T>.copiesOf(recordId: String, others: Set<String>, same: (T, T) -> Boolean): Set<String> {
      val copies = LinkedHashSet<String>()
      val toVisit = ArrayDeque<T>()
      this[recordId]?.let(toVisit::addLast)
      while (toVisit.isNotEmpty()) {
        val row = toVisit.removeFirst()
        for ((id, other) in this) if (id !in others && id != recordId && id !in copies && same(row, other)) {
          copies += id
          toVisit.addLast(other)
        }
      }
      return copies
    }

    /**
     * Le righe che questo telefono conosce finito un giro: quelle che mostra, con le loro copie. Di una tolta mentre il giro era
     * in corso restano solo quelle che conosceva gia' ([before]): una copia arrivata adesso non l'ha vista nessuno, e non si toglie.
     */
    internal fun <T> knownAfterApply(
      rows: Map<String, T>,
      copies: Map<String, List<Pair<String, T>>>,
      shown: Set<String>,
      removedMeanwhile: Set<String>,
      before: Set<String>,
    ): Map<String, T> = buildMap {
      for ((recId, row) in rows) {
        val group = listOf(recId to row) + copies[recId].orEmpty()
        if (recId in shown) putAll(group) else if (recId in removedMeanwhile) putAll(group.filter { it.first in before })
      }
    }

    /** Chi mostra una riga tiene in vita anche le sue copie. Una che si vedeva qui e non c'e' piu' ([removed]) non e' una copia: l'hanno tolta. */
    internal fun <T> Map<String, T>.withCopies(shown: Set<String>, removed: Set<String> = emptySet(), same: (T, T) -> Boolean): Set<String> =
      shown + shown.flatMap { copiesOf(it, shown + removed, same) }

    private fun <K> Map<K, String>.removedFrom(local: Collection<K>): Set<String> = (this - local.toSet()).values.toSet()

    private fun Place.toSnapshot(sortOrder: Int) = SyncedPlaceSnapshot(
      name = name.trim().take(MAX_NAME_CHARS),
      region = region?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_CHARS),
      latitude = latitude,
      longitude = longitude,
      zoneId = WeatherZones.validId(zoneId),
      sortOrder = sortOrder,
    )

    private fun RoutineWindow.toSnapshot(sortOrder: Int) = SyncedRoutineSnapshot(
      id = id,
      name = name.trim().take(MAX_NAME_CHARS),
      daysMask = encodeDaysMask(daysOfWeek),
      startNanoOfDay = start.toNanoOfDay(),
      endNanoOfDay = end.toNanoOfDay(),
      sortOrder = sortOrder,
    )

    /** Quello che la persona ha cambiato fra [before] e [after], portato su una copia. */
    private fun SyncedPlaceSnapshot.changedLike(before: SyncedPlaceSnapshot, after: SyncedPlaceSnapshot) = SyncedPlaceSnapshot(
      name = if (before.name != after.name) after.name else name,
      region = if (before.region != after.region) after.region else region,
      latitude = if (before.latitude != after.latitude) after.latitude else latitude,
      longitude = if (before.longitude != after.longitude) after.longitude else longitude,
      zoneId = if (before.zoneId != after.zoneId) after.zoneId else zoneId,
      sortOrder = sortOrder,
    )

    /**
     * Di piu' Momenti diversi con lo stesso id lo tiene uno solo: quello che non si puo' leggere ([locked]: qui non si tocca), se
     * no quello che l'ha preso dal suo `recordId`, se no il primo per `recordId`. Gli altri prendono il loro `recordId`.
     */
    internal fun routineIdsApart(
      rows: List<Pair<String, SyncedRoutineSnapshot>>,
      locked: Set<String> = emptySet(),
    ): Map<String, String> = buildMap {
      val used = rows.mapTo(HashSet()) { it.second.id }
      for ((id, sameId) in rows.groupBy { it.second.id }.toSortedMap()) {
        val different = groupCopies(sameId.sortedBy { it.first }, mapped = emptySet(), same = ::looksTheSame)
          .map { listOf(it.recordId) + it.copies.map { copy -> copy.first } }
        val owner = different.firstOrNull { group -> group.any { it in locked } }
          ?: different.firstOrNull { id in it }
          ?: different.first()
        for (group in different) if (group !== owner) {
          val own = group.first()
          val free = generateSequence(1) { it + 1 }.map { if (it == 1) own else "${own}_$it" }.first(used::add)
          for (recordId in group) put(recordId, free)
        }
      }
    }

    private fun decodePlace(doc: SyncDocument): SyncedPlaceSnapshot? {
      if (doc.isDeleted) return null
      val name = doc.text(F_NAME)?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_CHARS) ?: return null
      val lat = doc.real(F_LAT)?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
      val lon = doc.real(F_LON)?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
      val region = doc.text(F_REGION)?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_CHARS)
      val zone = WeatherZones.validId(doc.text(F_ZONE))
      val sort = doc.integer(F_SORT)?.toInt() ?: 0
      return SyncedPlaceSnapshot(name, region, lat, lon, zone, sort)
    }

    private fun decodeRoutine(doc: SyncDocument): SyncedRoutineSnapshot? {
      if (doc.isDeleted) return null
      val id = doc.text(F_ROUTINE_ID)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val name = doc.text(F_NAME)?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_NAME_CHARS) ?: return null
      val daysMask = doc.integer(F_DAYS_MASK)?.toInt() ?: return null
      if (decodeDaysMask(daysMask).isEmpty()) return null
      val window = decodeTimeWindow(doc.text(F_WINDOW)) ?: run {
        val start = doc.integer(F_START_MIN)?.toInt()?.takeIf { it in 0 until 24 * 60 } ?: return null
        val end = doc.integer(F_END_MIN)?.toInt()?.takeIf { it in 0 until 24 * 60 } ?: return null
        if (start == end) return null
        (start.toLong() * WipeSafeSyncStore.NANOS_PER_MINUTE) to (end.toLong() * WipeSafeSyncStore.NANOS_PER_MINUTE)
      }
      val sort = doc.integer(F_SORT)?.toInt() ?: 0
      return SyncedRoutineSnapshot(id, name, daysMask, window.first, window.second, sort)
    }

    private fun toRoutineWindowOrNull(snap: SyncedRoutineSnapshot): RoutineWindow? {
      val days = decodeDaysMask(snap.daysMask)
      if (days.isEmpty() ||
        snap.startNanoOfDay == snap.endNanoOfDay ||
        snap.startNanoOfDay !in 0L until WipeSafeSyncStore.NANOS_PER_DAY ||
        snap.endNanoOfDay !in 0L until WipeSafeSyncStore.NANOS_PER_DAY
      ) {
        return null
      }
      return runCatching {
        RoutineWindow(
          id = snap.id,
          name = snap.name,
          daysOfWeek = days,
          start = LocalTime.ofNanoOfDay(snap.startNanoOfDay),
          end = LocalTime.ofNanoOfDay(snap.endNanoOfDay),
        )
      }.getOrNull()
    }

    private fun toUnitOverrides(s: SyncedPrefsSnapshot): UnitOverrides = UnitOverrides(
      temperature = s.unitTemperature?.let { name -> TemperatureUnit.entries.firstOrNull { it.name == name } },
      wind = s.unitWind?.let { name -> WindUnit.entries.firstOrNull { it.name == name } },
      pressure = s.unitPressure?.let { name -> PressureUnit.entries.firstOrNull { it.name == name } },
      precipitation = s.unitPrecipitation?.let { name -> PrecipitationUnit.entries.firstOrNull { it.name == name } },
      distance = s.unitDistance?.let { name -> DistanceUnit.entries.firstOrNull { it.name == name } },
    )

    private fun toNotificationSettings(s: SyncedPrefsSnapshot): NotificationSettings = NotificationSettings(
      nowcastAlert = s.notifNowcastAlert,
      precipitation = s.notifPrecipitation,
      officialAlerts = s.notifOfficialAlerts,
      dailySummary = s.notifDailySummary,
      summaryHour = s.notifSummaryHour.coerceIn(0, 23),
      summaryMinute = s.notifSummaryMinute.coerceIn(0, 59),
      quietHoursEnabled = s.notifQuietEnabled,
      quietStartHour = s.notifQuietStartHour.coerceIn(0, 23),
      quietEndHour = s.notifQuietEndHour.coerceIn(0, 23),
      dailyOrdinaryBudget = s.notifDailyBudget.coerceIn(0, 10),
      routineMoments = s.notifRoutineMoments,
    )

    private fun toAppearanceSettings(s: SyncedPrefsSnapshot): AppearanceSettings = AppearanceSettings(
      autoGlass = s.appearAutoGlass,
      manualLevel = GlassLevel.entries.firstOrNull { it.name == s.appearManualLevel } ?: AppearanceSettings().manualLevel,
      reduceOnPowerSave = s.appearReduceOnPowerSave,
      glassMotionLight = s.appearGlassMotionLight,
      widgetStyle = WidgetStyle.entries.firstOrNull { it.name == s.appearWidgetStyle } ?: AppearanceSettings().widgetStyle,
    )

    private fun toSamplingSettings(s: SyncedPrefsSnapshot): SamplingSettings = SamplingSettings(
      mode = SamplingMode.entries.firstOrNull { it.name == s.samplingMode } ?: SamplingSettings().mode,
      continuousWhileOpen = s.samplingContinuousWhileOpen,
    )

    /**
     * Decodifica `profile_v1` preservando SEMPRE `fallback` per ogni valore enum o providerId
     * sconosciuto/non valido (es. aggiunto in una versione futura dell'app): un valore sconosciuto
     * non azzera mai un override esistente ne' riporta al default di fabbrica.
     */
    internal fun decodePrefs(doc: SyncDocument, fallback: SyncedPrefsSnapshot): SyncedPrefsSnapshot {
      fun <E : Enum<E>> decodeNullableEnum(key: String, entries: List<E>, fallbackName: String?): String? {
        if (key !in doc.fields) return fallbackName
        val raw = doc.fields[key]?.value ?: return null
        val text = (raw as? dev.antigravity.fluidengine.sync.SyncValue.Text)?.text ?: return fallbackName
        return if (entries.any { it.name == text }) text else fallbackName
      }
      fun <E : Enum<E>> decodeRequiredEnum(key: String, entries: List<E>, fallbackName: String): String {
        val text = doc.text(key) ?: return fallbackName
        return if (entries.any { it.name == text }) text else fallbackName
      }

      val rawLayout = doc.text(P_HOME_LAYOUT)
      val layout = if (rawLayout != null) {
        if (rawLayout.isBlank()) emptyList()
        else rawLayout.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(FluidWeatherBackupSource.MAX_LAYOUT_ITEMS)
      } else {
        fallback.homeLayoutOrder
      }

      val fusionProvider = if (P_FUSION_ONLY !in doc.fields) {
        fallback.fusionOnlyProviderId
      } else {
        val rawField = doc.fields[P_FUSION_ONLY]?.value
        if (rawField == null) {
          null
        } else {
          val text = (rawField as? dev.antigravity.fluidengine.sync.SyncValue.Text)?.text
          val sanitized = FluidWeatherBackupSource.sanitizeProviderId(text)
          sanitized ?: fallback.fusionOnlyProviderId
        }
      }

      val hour = doc.integer(P_NOTIF_HOUR)?.toInt()?.takeIf { it in 0..23 } ?: fallback.notifSummaryHour
      val minute = doc.integer(P_NOTIF_MIN)?.toInt()?.takeIf { it in 0..59 } ?: fallback.notifSummaryMinute

      return SyncedPrefsSnapshot(
        unitTemperature = decodeNullableEnum(P_UNIT_TEMP, TemperatureUnit.entries, fallback.unitTemperature),
        unitWind = decodeNullableEnum(P_UNIT_WIND, WindUnit.entries, fallback.unitWind),
        unitPressure = decodeNullableEnum(P_UNIT_PRESSURE, PressureUnit.entries, fallback.unitPressure),
        unitPrecipitation = decodeNullableEnum(P_UNIT_PRECIP, PrecipitationUnit.entries, fallback.unitPrecipitation),
        unitDistance = decodeNullableEnum(P_UNIT_DIST, DistanceUnit.entries, fallback.unitDistance),
        notifNowcastAlert = doc.bool(P_NOTIF_NOWCAST) ?: fallback.notifNowcastAlert,
        notifPrecipitation = doc.bool(P_NOTIF_PRECIP) ?: fallback.notifPrecipitation,
        notifOfficialAlerts = doc.bool(P_NOTIF_ALERTS) ?: fallback.notifOfficialAlerts,
        notifDailySummary = doc.bool(P_NOTIF_SUMMARY) ?: fallback.notifDailySummary,
        notifSummaryHour = hour,
        notifSummaryMinute = minute,
        homeLayoutOrder = layout,
        appearAutoGlass = doc.bool(P_APPEAR_AUTO) ?: fallback.appearAutoGlass,
        appearManualLevel = decodeRequiredEnum(P_APPEAR_LEVEL, GlassLevel.entries, fallback.appearManualLevel),
        appearReduceOnPowerSave = doc.bool(P_APPEAR_POWER) ?: fallback.appearReduceOnPowerSave,
        appearGlassMotionLight = doc.bool(P_APPEAR_MOTION) ?: fallback.appearGlassMotionLight,
        appearWidgetStyle = decodeRequiredEnum(P_APPEAR_WIDGET, WidgetStyle.entries, fallback.appearWidgetStyle),
        samplingMode = decodeRequiredEnum(P_SAMPLING_MODE, SamplingMode.entries, fallback.samplingMode),
        samplingContinuousWhileOpen = doc.bool(P_SAMPLING_CONT) ?: fallback.samplingContinuousWhileOpen,
        fusionOnlyProviderId = fusionProvider,
        ariaIncludePageByDefault = doc.bool(P_ARIA_PAGE) ?: fallback.ariaIncludePageByDefault,
        notifQuietEnabled = doc.bool(P_NOTIF_QUIET) ?: fallback.notifQuietEnabled,
        notifQuietStartHour = doc.integer(P_NOTIF_QUIET_START)?.toInt()?.takeIf { it in 0..23 } ?: fallback.notifQuietStartHour,
        notifQuietEndHour = doc.integer(P_NOTIF_QUIET_END)?.toInt()?.takeIf { it in 0..23 } ?: fallback.notifQuietEndHour,
        notifDailyBudget = doc.integer(P_NOTIF_BUDGET)?.toInt()?.takeIf { it in 0..10 } ?: fallback.notifDailyBudget,
        notifRoutineMoments = doc.bool(P_NOTIF_MOMENTS) ?: fallback.notifRoutineMoments,
      )
    }
  }
}
