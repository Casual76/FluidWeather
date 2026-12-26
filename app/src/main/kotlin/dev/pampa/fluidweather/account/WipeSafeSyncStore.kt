package dev.pampa.fluidweather.account

import android.content.Context
import android.database.sqlite.SQLiteDatabaseCorruptException
import dev.antigravity.fluidengine.sync.SqliteSyncStore
import dev.antigravity.fluidengine.sync.SyncStore
import dev.antigravity.fluidengine.sync.SyncStoreTransaction
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.WipeDomain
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
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Segnala che lo store locale di `engine-sync` e' stato azzerato o rifiutato per cambio/wipe/recovery. */
internal class SyncStoreInvalidatedException(message: String = "SyncStore invalidato da wipe, cambio account o recovery") :
  RuntimeException(message)

/** Snapshot normalizzato di una localita' per il diff locale -> CRDT. */
internal data class SyncedPlaceSnapshot(
  val name: String,
  val region: String?,
  val latitude: Double,
  val longitude: Double,
  val zoneId: String?,
  val sortOrder: Int,
)

/** Snapshot normalizzato di un Momento per il diff locale -> CRDT (precisione piena `LocalTime`). */
internal data class SyncedRoutineSnapshot(
  val id: String,
  val name: String,
  val daysMask: Int,
  val startNanoOfDay: Long,
  val endNanoOfDay: Long,
  val sortOrder: Int,
)

/** Snapshot normalizzato delle preferenze utente per il diff per-campo locale -> CRDT. */
internal data class SyncedPrefsSnapshot(
  val unitTemperature: String?,
  val unitWind: String?,
  val unitPressure: String?,
  val unitPrecipitation: String?,
  val unitDistance: String?,
  val notifNowcastAlert: Boolean,
  val notifPrecipitation: Boolean,
  val notifOfficialAlerts: Boolean,
  val notifDailySummary: Boolean,
  val notifSummaryHour: Int,
  val notifSummaryMinute: Int,
  val homeLayoutOrder: List<String>,
  val appearAutoGlass: Boolean,
  val appearManualLevel: String,
  val appearReduceOnPowerSave: Boolean,
  val appearGlassMotionLight: Boolean,
  val appearWidgetStyle: String,
  val samplingMode: String,
  val samplingContinuousWhileOpen: Boolean,
  val fusionOnlyProviderId: String?,
  val ariaIncludePageByDefault: Boolean,
  // Ondata 2b: le scelte esplicite di rumore delle notifiche. `tooFrequentBias` invece no: e'
  // l'adattamento di QUESTO dispositivo ai tasti «Utile»/«Troppo frequente», non una preferenza.
  val notifQuietEnabled: Boolean = NotificationSettings().quietHoursEnabled,
  val notifQuietStartHour: Int = NotificationSettings().quietStartHour,
  val notifQuietEndHour: Int = NotificationSettings().quietEndHour,
  val notifDailyBudget: Int = NotificationSettings().dailyOrdinaryBudget,
  val notifRoutineMoments: Boolean = NotificationSettings().routineMoments,
) {
  companion object {
    /** Valori puliti di fabbrica usati come fallback/reset su cambio account A -> B (mai i dati di A). */
    val DEFAULTS = SyncedPrefsSnapshot(
      unitTemperature = null,
      unitWind = null,
      unitPressure = null,
      unitPrecipitation = null,
      unitDistance = null,
      notifNowcastAlert = dev.pampa.fluidweather.core.model.NotificationChannelKind.NOWCAST_ALERT.defaultEnabled,
      notifPrecipitation = dev.pampa.fluidweather.core.model.NotificationChannelKind.PRECIPITATION.defaultEnabled,
      notifOfficialAlerts = dev.pampa.fluidweather.core.model.NotificationChannelKind.OFFICIAL_ALERTS.defaultEnabled,
      notifDailySummary = dev.pampa.fluidweather.core.model.NotificationChannelKind.DAILY_SUMMARY.defaultEnabled,
      notifSummaryHour = 7,
      notifSummaryMinute = 30,
      homeLayoutOrder = emptyList(),
      appearAutoGlass = dev.pampa.fluidweather.core.model.AppearanceSettings().autoGlass,
      appearManualLevel = dev.pampa.fluidweather.core.model.AppearanceSettings().manualLevel.name,
      appearReduceOnPowerSave = dev.pampa.fluidweather.core.model.AppearanceSettings().reduceOnPowerSave,
      appearGlassMotionLight = dev.pampa.fluidweather.core.model.AppearanceSettings().glassMotionLight,
      appearWidgetStyle = dev.pampa.fluidweather.core.model.AppearanceSettings().widgetStyle.name,
      samplingMode = dev.pampa.fluidweather.core.data.SamplingSettings().mode.name,
      samplingContinuousWhileOpen = dev.pampa.fluidweather.core.data.SamplingSettings().continuousWhileOpen,
      fusionOnlyProviderId = null,
      ariaIncludePageByDefault = true,
    )
  }
}

/** Stato per-spazio dell'unico `MetaInflight` attivo su `engine-sync` (al piu' 3 voci, zero eviction!). */
internal data class InflightBatchTracker(
  val idempotencyKey: String,
  val possiblyTransmitted: Boolean,
  val omittedRecordIds: Set<String> = emptySet(),
  val capturedMaxSeqByRecord: Map<String, Long> = emptyMap(),
)

/**
 * Metadati locali del ponte di sincronizzazione, persistiti PRIMA della prima transazione SQLite
 * e rimpiazzati atomicamente in-place (`ATOMIC_MOVE`) su cambio account/reset (mai finestra senza file).
 */
internal data class SyncBridgeMetadata(
  val accountId: String,
  val initialSyncedSpaces: Set<String> = emptySet(),
  /**
   * `true` solo su dispositivo mai associato a un account (o dopo wipe da remoto): il primo sync
   * adotta eventuali localita'/Momenti creati prima dell'accesso. `false` su cambio account A -> B
   * o recupero da store corrotto/orfano: il primo sync e' pull autorevole dal cloud senza adottare
   * dati preesistenti di A.
   */
  val adoptLocalOnInitialSync: Boolean = true,
  /**
   * `true` dopo un cambio account A -> B o recupero fail-closed finche' gli store personali condivisi
   * (Room + DataStore) non sono stati svuotati e checkpointati su disco: impedisce a B di vedere o
   * caricare dati residui di A anche su `PendingStoreGrant` / offline / crash a meta' pulizia.
   */
  val pendingLocalClearForSwitch: Boolean = false,
  /** Contatore monotono per gli ID numerici locali assegnati a localita' remote (mai riusati su widget). */
  val highWaterPlaceId: Long = 0L,
  /** Scadenza wall-clock di `Retry-After` (HTTP 429) rispettata da tutti gli entry point. */
  val retryNotBeforeMillis: Long = 0L,
  val placeIdToRecordId: Map<Long, String> = emptyMap(),
  val routineIdToRecordId: Map<String, String> = emptyMap(),
  val lastPlaces: Map<String, SyncedPlaceSnapshot> = emptyMap(),
  val lastRoutines: Map<String, SyncedRoutineSnapshot> = emptyMap(),
  val lastPrefs: SyncedPrefsSnapshot? = null,
  /** RecordId nuovi registrati prima di `.edit()` per distinguere crash pre-edit da delete remoto compattato. */
  val pendingPlaceCaptures: Set<String> = emptySet(),
  val pendingRoutineCaptures: Set<String> = emptySet(),
  /** RecordId in coda di `.delete()` locale registrati PRIMA della lapide (evita perdita di re-insert su crash). */
  val pendingPlaceDeletes: Set<String> = emptySet(),
  val pendingRoutineDeletes: Set<String> = emptySet(),
  /** Stato per-spazio (chiave = `SyncSpaceId.value`) dell'eventuale batch `MetaInflight` attivo. */
  val inflightTrackers: Map<String, InflightBatchTracker> = emptyMap(),
  /** Vero durante un commit locale su Room/DataStore finche' il nuovo baseline non e' scritto (protegge cap eviction). */
  val placesApplyInProgress: Boolean = false,
  val routinesApplyInProgress: Boolean = false,
  /** Vero dopo che `__fw_owner/account_id` e' stato scritto almeno una volta nel DB SQLite di questa sessione. */
  val dbOwnershipStamped: Boolean = false,
) {
  fun isSpaceInitialized(spaceId: String): Boolean = spaceId in initialSyncedSpaces
}

/**
 * Journal durevole di rollback per `applySpacesToLocalWithLiveVerification` (P1 #1):
 * scritto atomicamente (`fd.sync()` + `ATOMIC_MOVE` + `fsync` cartella) per i domini gia' commessi
 * prima della conferma LIVE post-commit e rimosso solo dopo conferma + `syncStorageStrict()` (oppure
 * dopo il drenaggio completo del rollback). Garantisce che un errore di rollback o un crash a meta'
 * apply non lasci mai uno stato parziale privo di record di recupero.
 */
internal data class SyncApplyRollbackJournal(
  val remainingDomains: Set<WipeDomain>,
  val placesPre: List<Place>? = null,
  val placesWritten: List<Place>? = null,
  val previousSelectedPlaceId: Long = Place.GPS_ID,
  val expectedSelectionVersion: Long = 0L,
  val routinesPre: List<RoutineWindow>? = null,
  val routinesWritten: List<RoutineWindow>? = null,
  val unitsPre: UnitOverrides? = null,
  val unitsWritten: UnitOverrides? = null,
  val notifPre: NotificationSettings? = null,
  val notifWritten: NotificationSettings? = null,
  val layoutPre: List<String>? = null,
  val layoutWritten: List<String>? = null,
  val appearPre: AppearanceSettings? = null,
  val appearWritten: AppearanceSettings? = null,
  val samplingPre: SamplingSettings? = null,
  val samplingWritten: SamplingSettings? = null,
  val fusionChanged: Boolean = false,
  val fusionPre: String? = null,
  val fusionWritten: String? = null,
  val ariaChanged: Boolean = false,
  val ariaPre: Boolean = true,
  val ariaWritten: Boolean = true,
  /**
   * Se non-nullo, l'apply locale e' gia' stato confermato LIVE post-commit (punto di commit 2PC):
   * in caso di crash prima della scrittura del sidecar o dell'unlink WAL, la recovery completa il
   * commit di `committedNextMetadata` sul sidecar e ritira il WAL per ultimo (mai perdita baseline!).
   */
  val committedNextMetadata: SyncBridgeMetadata? = null,
)

/** Esito lettura WAL di rollback sync su disco. */
internal sealed interface SyncApplyWalReadResult {
  data object Missing : SyncApplyWalReadResult
  data object Corrupt : SyncApplyWalReadResult
  data class Valid(val journal: SyncApplyRollbackJournal) : SyncApplyWalReadResult
}

/** Stato di pulizia switch/corruzione pendente rilevato in avvio o recovery. */
internal sealed interface PendingSyncClearAction {
  data object None : PendingSyncClearAction
  data class ClearForAccount(val generation: Long, val accountId: String) : PendingSyncClearAction
  data object WipeCorruptOrOrphan : PendingSyncClearAction
}

/** Sessione store preparata e verificata con ownership durevole per [accountId]. */
internal data class PreparedSyncStore(
  val generation: Long,
  val metadata: SyncBridgeMetadata,
)

/**
 * Contenitore wipe-safe e account-bound per [SyncStore] + [SyncBridgeMetadata].
 *
 * Tutti gli accessi al file SQLite e al file metadati passano sotto un lock foglia non-sospensivo
 * (`storeLifecycleLock`) che non chiama MAI `PampaAccount`, `DataWipeGuard` ne' rete:
 * - su cambio account A -> B o corruzione/DB orfano, `resetAndBindFreshLocked` sovrascrive **PRIMA**
 *   il sidecar in modo atomico (`fd.sync()` + `ATOMIC_MOVE` + `fsync` cartella) con
 *   `adoptLocalOnInitialSync = false` e `pendingLocalClearForSwitch = true`, e **SOLO DOPO** elimina
 *   i file SQLite: non esiste nessuna finestra di crash in cui il sidecar scompaia riabilitando l'adozione;
 * - qualsiasi DB preesistente privo del tag interno `__fw_owner/account_id` (anche se contiene solo
 *   righe nella tabella `meta` e zero in `records`/`journal`) fallisce chiuso e viene azzerato;
 * - un contatore numerico non-PII (`fluid-sync-place-hwm`) preserva il massimo ID sintetico allocato
 *   anche attraverso cambi account, corruzioni e wipe, evitando il riuso di target widget eliminati.
 */
internal class WipeSafeSyncStore(
  private val stateDir: File,
  private val dbFileName: String = DEFAULT_DB_NAME,
  private val storeFactory: () -> SyncStore,
  private val canOpenStore: () -> Boolean = { true },
) {
  private sealed interface MetaReadResult {
    data object Missing : MetaReadResult
    data object Corrupt : MetaReadResult
    data class Valid(val metadata: SyncBridgeMetadata) : MetaReadResult
  }

  private sealed interface OwnershipCheckResult {
    data object Matched : OwnershipCheckResult
    data object MismatchOrCorrupt : OwnershipCheckResult
    data class TransientError(val cause: Throwable) : OwnershipCheckResult
  }

  private val storeLifecycleLock = Any()
  private val generation = AtomicLong(1L)
  private val pendingStateDirSync = AtomicBoolean(false)
  @Volatile
  private var startupStateDirSynced: Boolean = false
  private var activeStore: SyncStore? = null
  private var activeStoreGeneration: Long = -1L
  private var activeOwnerAccountId: String? = null

  val dbFile: File get() = File(stateDir, dbFileName)
  val metaFile: File get() = File(stateDir, META_FILE_NAME)
  val placeHwmFile: File get() = File(stateDir, PLACE_HWM_FILE_NAME)
  val applyWalFile: File get() = File(stateDir, APPLY_WAL_FILE_NAME)

  /** Hook interno per iniettare errori di `fsync` sulla directory nei test di durabilita'. */
  internal var syncDirectoryAction: (File) -> Unit = ::syncDirectoryStrictDefault

  private fun syncDirectoryStrict(dir: File) {
    try {
      syncDirectoryAction(dir)
      if (dir == stateDir) {
        pendingStateDirSync.set(false)
        startupStateDirSynced = true
      }
    } catch (t: Throwable) {
      if (dir == stateDir) {
        pendingStateDirSync.set(true)
      }
      throw t
    }
  }

  /** Vero se un precedente `fsync(stateDir)` e' fallito dopo un unlink/rename e va ripetuto prima di aprire la UI. */
  fun hasPendingDirSync(): Boolean = pendingStateDirSync.get()

  /** Vero se `stateDir` esiste ma non e' ancora stato sincronizzato almeno una volta in questo processo. */
  fun needsStartupStateDirSync(): Boolean = pendingStateDirSync.get() || (!startupStateDirSynced && stateDir.exists())

  /** Completa `fsync(stateDir)` se pendente o a processo freddo (propaga `IOException` restando fail-closed). */
  fun flushPendingStateDirSyncStrict() = synchronized(storeLifecycleLock) {
    if (pendingStateDirSync.get() || (!startupStateDirSynced && stateDir.exists())) {
      syncDirectoryStrict(stateDir)
    } else {
      startupStateDirSynced = true
    }
  }

  private fun applyWalTempFilesLocked(): List<File> =
    stateDir.listFiles { _, name ->
      name.startsWith(APPLY_WAL_TMP_PREFIX) && name.endsWith(".tmp")
    }.orEmpty().toList()

  /** Rimuove eventuali file di staging `.tmp` orfani del WAL di apply e sincronizza `stateDir`. */
  fun cleanOrphanApplyWalTempsStrict() = synchronized(storeLifecycleLock) {
    val temps = applyWalTempFilesLocked()
    if (temps.isEmpty()) return@synchronized
    for (tmp in temps) {
      if (tmp.exists() && (!tmp.delete() || tmp.exists())) {
        throw IOException("Impossibile eliminare il file temporaneo WAL sync ${tmp.name}")
      }
    }
    syncDirectoryStrict(stateDir)
  }

  /**
   * Completa in recovery il commit di [nextMeta] da un WAL confermato (`committedNextMetadata != null`):
   * - se il sidecar appartiene ancora allo stesso account senza clear switch pendente, scrive `nextMeta`
   *   preservando `highWaterPlaceId` e `retryNotBeforeMillis` piu' recenti;
   * - se nel frattempo c'e' stato un wipe o cambio account, NON sovrascrive il nuovo account (`false`).
   */
  fun commitPendingApplyMetadataStrict(nextMeta: SyncBridgeMetadata): Boolean = synchronized(storeLifecycleLock) {
    val current = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata ?: return@synchronized false
    if (current.accountId != nextMeta.accountId || current.pendingLocalClearForSwitch) {
      return@synchronized false
    }
    val merged = nextMeta.copy(
      highWaterPlaceId = maxOf(nextMeta.highWaterPlaceId, current.highWaterPlaceId, readPlaceIdHighWaterLocked()),
      retryNotBeforeMillis = maxOf(nextMeta.retryNotBeforeMillis, current.retryNotBeforeMillis),
      inflightTrackers = if (current.inflightTrackers.isNotEmpty()) current.inflightTrackers else nextMeta.inflightTrackers,
      dbOwnershipStamped = nextMeta.dbOwnershipStamped || current.dbOwnershipStamped,
    )
    writeMetadataStrictLocked(merged)
    activeOwnerAccountId = merged.accountId
    true
  }

  /**
   * Lega durabilmente l'ownership dello store condiviso a [accountId] PRIMA di un ripristino backup:
   * - se il sidecar e' gia' pulitamente legato a [accountId] (senza clear/WAL/dirSync pendenti) -> `true`;
   * - se il sidecar e' assente e non esiste alcun DB/WAL orfano -> scrive atomicamente il sidecar per [accountId] -> `true`;
   * - se appartiene a un altro account, e' corrotto/orfano o ha recovery pendente -> `false` (fail-closed!).
   * Usa solo il lock foglia `storeLifecycleLock` (mai `syncOpMutex`, zero cicli con `backupOpMutex`).
   */
  fun bindOwnerForBackupRestoreStrict(accountId: String): Boolean = synchronized(storeLifecycleLock) {
    if (accountId.isBlank()) return@synchronized false
    if (pendingStateDirSync.get() || applyWalFile.exists() || applyWalTempFilesLocked().isNotEmpty()) {
      return@synchronized false
    }
    val dbExists = dbFilesExistLocked()
    val preservedHwm = readPlaceIdHighWaterLocked()
    when (val metaState = readMetaStrictLocked()) {
      is MetaReadResult.Valid -> {
        val meta = metaState.metadata
        if (meta.accountId != accountId || meta.pendingLocalClearForSwitch) {
          false
        } else {
          activeOwnerAccountId = accountId
          true
        }
      }
      MetaReadResult.Corrupt -> false
      MetaReadResult.Missing -> {
        if (dbExists || activeStore != null) {
          false
        } else {
          val fresh = SyncBridgeMetadata(
            accountId = accountId,
            adoptLocalOnInitialSync = true,
            pendingLocalClearForSwitch = false,
            highWaterPlaceId = preservedHwm,
          )
          writeMetadataStrictLocked(fresh)
          activeOwnerAccountId = accountId
          generation.incrementAndGet()
          true
        }
      }
    }
  }

  fun currentGeneration(): Long = generation.get()

  /** Legge l'ultimo `accountId` persistito nel sidecar, o null se assente/corrotto/illeggibile. */
  fun peekPersistedAccountId(): String? = synchronized(storeLifecycleLock) {
    runCatching { (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata?.accountId }.getOrNull()
  }

  /** L'ultima copia sincronizzata sul telefono, anche prima che un giro la apra; null se manca o non si legge. */
  fun peekMetadata(): SyncBridgeMetadata? = synchronized(storeLifecycleLock) {
    runCatching { (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata }.getOrNull()
  }

  /** Vero SOLO se il sidecar e' gia' validamente legato a [accountId] senza clear pendente. */
  fun isAlreadyBoundTo(accountId: String): Boolean = synchronized(storeLifecycleLock) {
    if (accountId.isBlank()) return@synchronized false
    try {
      val meta = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata ?: return@synchronized false
      meta.accountId == accountId && !meta.pendingLocalClearForSwitch
    } catch (_: IOException) {
      false
    }
  }

  /**
   * Rimuove strettamente eventuali file SQLite residui del vecchio account rimasti dopo un crash
   * fra scrittura del sidecar `pendingLocalClearForSwitch = true` e cancellazione del DB precedente:
   * chiamata dentro `clearSharedPersonalStoresForSwitch` prima di ammettere il nuovo account.
   */
  fun deleteSyncDbFilesStrictForPendingSwitch(boundGen: Long, accountId: String): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGen || activeOwnerAccountId != accountId) return@synchronized false
    val current = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata ?: return@synchronized false
    if (current.accountId != accountId || !current.pendingLocalClearForSwitch) return@synchronized false
    closeActiveLocked()
    deleteDbAndTempFilesStrictLocked(includeMeta = false)
    syncDirectoryStrict(stateDir)
    true
  }

  /** Vero se un cambio account, corruzione o errore I/O blocca la lettura condivisa per [accountId]. */
  fun wouldRequireSwitchResetFor(accountId: String): Boolean = synchronized(storeLifecycleLock) {
    try {
      val dbExists = dbFilesExistLocked()
      when (val metaState = readMetaStrictLocked()) {
        is MetaReadResult.Valid -> metaState.metadata.accountId != accountId || metaState.metadata.pendingLocalClearForSwitch
        MetaReadResult.Corrupt -> true
        MetaReadResult.Missing -> dbExists || activeStore != null
      }
    } catch (_: IOException) {
      true
    }
  }

  /**
   * Vero se esiste lavoro di recovery sync pendente su disco (`applyWalFile`, `pendingLocalClearForSwitch`,
   * sidecar corrotto/illeggibile o DB orfano senza sidecar): blocca Home, widget e backup finche'
   * `recoverPendingSyncStorage()` non completa.
   */
  fun hasPendingStorageRecovery(): Boolean = synchronized(storeLifecycleLock) {
    if (pendingStateDirSync.get() || applyWalFile.exists() || applyWalTempFilesLocked().isNotEmpty()) {
      return@synchronized true
    }
    try {
      when (val metaState = readMetaStrictLocked()) {
        is MetaReadResult.Valid -> metaState.metadata.pendingLocalClearForSwitch
        MetaReadResult.Corrupt -> true
        MetaReadResult.Missing -> dbFilesExistLocked() || activeStore != null
      }
    } catch (_: IOException) {
      true
    }
  }

  /** Ispeziona se e' necessario uno svuotamento degli store condivisi in recovery (lancia IOException su I/O transitorio). */
  fun inspectPendingClearAction(): PendingSyncClearAction = synchronized(storeLifecycleLock) {
    when (val metaState = readMetaStrictLocked()) {
      is MetaReadResult.Valid -> {
        val meta = metaState.metadata
        if (meta.pendingLocalClearForSwitch) {
          activeOwnerAccountId = meta.accountId
          PendingSyncClearAction.ClearForAccount(generation.get(), meta.accountId)
        } else {
          PendingSyncClearAction.None
        }
      }
      MetaReadResult.Corrupt -> PendingSyncClearAction.WipeCorruptOrOrphan
      MetaReadResult.Missing -> {
        if (dbFilesExistLocked() || activeStore != null) {
          PendingSyncClearAction.WipeCorruptOrOrphan
        } else {
          PendingSyncClearAction.None
        }
      }
    }
  }

  /** Legge il contatore monotono non-PII degli ID sintetici localita'. */
  fun readPlaceIdHighWater(): Long = synchronized(storeLifecycleLock) {
    readPlaceIdHighWaterLocked()
  }

  /**
   * Avanza e persiste durabilmente `fluid-sync-place-hwm` PRIMA che Room esponga un nuovo ID
   * sintetico: impedisce il riuso dell'ID dopo un crash seguito da cambio account.
   */
  fun advancePlaceIdHighWater(minValue: Long) = synchronized(storeLifecycleLock) {
    val current = readPlaceIdHighWaterLocked()
    if (minValue > current) {
      writePlaceIdHighWaterStrictLocked(minValue)
    }
  }

  /** Scrive atomicamente il WAL di rollback apply (`fd.sync()` + `ATOMIC_MOVE` + `fsync` cartella). */
  fun writeApplyRollbackWalStrict(journal: SyncApplyRollbackJournal) = synchronized(storeLifecycleLock) {
    writeApplyRollbackWalStrictLocked(journal)
  }

  /**
   * Scrive il WAL di rollback apply SOLO se la sessione `(boundGeneration, boundAccountId)` e'
   * ancora attiva sotto `storeLifecycleLock`: impedisce a un apply in volo di ricreare il WAL su
   * disco dopo un `wipeStrict()` o cambio account concorrente.
   */
  fun writeApplyRollbackWalIfSessionActiveStrict(
    boundGeneration: Long,
    boundAccountId: String,
    journal: SyncApplyRollbackJournal,
  ): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId) {
      return@synchronized false
    }
    writeApplyRollbackWalStrictLocked(journal)
    true
  }

  /**
   * Aggiorna un WAL di rollback gia' presente durante il recovery solo se `generation` non e'
   * avanzata (nessun `wipeStrict()` o cambio account concorrente) e il WAL esiste ancora su disco.
   */
  fun writeApplyRollbackWalIfUnwipedStrict(
    expectedGeneration: Long,
    journal: SyncApplyRollbackJournal,
  ): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != expectedGeneration || !applyWalFile.exists()) return@synchronized false
    writeApplyRollbackWalStrictLocked(journal)
    true
  }

  /**
   * Finalizzazione 2PC atomica sotto `storeLifecycleLock`: verifica `(boundGeneration, boundAccountId)`,
   * persiste `committedNextMetadata` nel WAL, scrive `metaFile` e scollega il WAL come ultimo passo.
   * Poiche' `wipeStrict()` acquisisce lo stesso `storeLifecycleLock`, nessun wipe concorrente puo'
   * inserirsi fra il controllo generazione e le scritture o subire la resurrezione del WAL su disco.
   */
  fun commitApplyAndClearWalIfSessionActiveStrict(
    boundGeneration: Long,
    boundAccountId: String,
    committedJournal: SyncApplyRollbackJournal,
    nextMeta: SyncBridgeMetadata,
  ): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId) {
      return@synchronized false
    }
    if (nextMeta.accountId != boundAccountId) {
      return@synchronized false
    }
    val hwm = maxOf(readPlaceIdHighWaterLocked(), nextMeta.highWaterPlaceId)
    if (hwm > readPlaceIdHighWaterLocked()) {
      writePlaceIdHighWaterStrictLocked(hwm)
    }
    val finalMeta = nextMeta.copy(highWaterPlaceId = hwm)
    val finalJournal = committedJournal.copy(committedNextMetadata = finalMeta)
    writeApplyRollbackWalStrictLocked(finalJournal)
    writeMetadataStrictLocked(finalMeta)
    deleteApplyRollbackWalStrictLocked()
    true
  }

  private fun writeApplyRollbackWalStrictLocked(journal: SyncApplyRollbackJournal) {
    if (!stateDir.exists() && !stateDir.mkdirs() && !stateDir.isDirectory) {
      throw IOException("Impossibile creare la cartella sync ${stateDir.name}")
    }
    val temp = File.createTempFile(APPLY_WAL_TMP_PREFIX, ".tmp", stateDir)
    try {
      FileOutputStream(temp).use { out ->
        out.write(encodeApplyRollbackJournal(journal).toString().toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
      }
      Files.move(temp.toPath(), applyWalFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      syncDirectoryStrict(stateDir)
    } finally {
      if (temp.exists()) temp.delete()
    }
  }

  /** Legge il WAL di rollback apply su disco; propaga [IOException] su errori I/O transitori. */
  fun readApplyRollbackWalStrict(): SyncApplyWalReadResult = synchronized(storeLifecycleLock) {
    val file = applyWalFile
    if (!file.exists()) return@synchronized SyncApplyWalReadResult.Missing
    if (!file.isFile) return@synchronized SyncApplyWalReadResult.Corrupt
    val rawBytes = file.readBytes()
    val decoded = runCatching {
      decodeApplyRollbackJournal(rawBytes.decodeToString(throwOnInvalidSequence = true))
    }.getOrNull()
    if (decoded != null) SyncApplyWalReadResult.Valid(decoded) else SyncApplyWalReadResult.Corrupt
  }

  /** Rimuove strettamente il WAL di rollback apply (e suoi `.tmp`) + `fsync` della cartella. */
  fun deleteApplyRollbackWalStrict() = synchronized(storeLifecycleLock) {
    deleteApplyRollbackWalStrictLocked()
  }

  /** Rimuove il WAL di rollback solo se la sessione `(boundGeneration, boundAccountId)` e' ancora attiva. */
  fun deleteApplyRollbackWalIfSessionActiveStrict(
    boundGeneration: Long,
    boundAccountId: String,
  ): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId) {
      return@synchronized false
    }
    deleteApplyRollbackWalStrictLocked()
    true
  }

  private fun deleteApplyRollbackWalStrictLocked() {
    val temps = stateDir.listFiles { _, name ->
      name.startsWith(APPLY_WAL_TMP_PREFIX) && name.endsWith(".tmp")
    }.orEmpty()
    for (tmp in temps) {
      if (tmp.exists() && (!tmp.delete() || tmp.exists())) {
        throw IOException("Impossibile eliminare il file temporaneo WAL sync ${tmp.name}")
      }
    }
    if (applyWalFile.exists() && (!applyWalFile.delete() || applyWalFile.exists())) {
      throw IOException("Impossibile eliminare il WAL di rollback sync ${applyWalFile.name}")
    }
    syncDirectoryStrict(stateDir)
  }

  /**
   * Registra durabilmente l'account osservato anche prima di aprire SQLite (es. `PendingStoreGrant` /
   * `Locked` / `NoE2e`), cosi' un cambio volontario A -> B imposta subito `pendingLocalClearForSwitch = true`
   * e `adoptLocalOnInitialSync = false` senza finestra di crash.
   */
  fun recordObservedAccount(accountId: String): PreparedSyncStore = synchronized(storeLifecycleLock) {
    require(accountId.isNotBlank()) { "accountId vuoto" }
    if (!canOpenStore()) throw SyncStoreInvalidatedException("Storage non pronto o finestra provvisoria attiva")
    val dbExists = dbFilesExistLocked()
    val preservedHwm = readPlaceIdHighWaterLocked()
    when (val metaState = readMetaStrictLocked()) {
      is MetaReadResult.Valid -> {
        val existing = metaState.metadata
        if (existing.accountId == accountId) {
          activeOwnerAccountId = accountId
          val normalized = if (preservedHwm > existing.highWaterPlaceId) {
            existing.copy(highWaterPlaceId = preservedHwm)
          } else {
            existing
          }
          PreparedSyncStore(generation.get(), normalized)
        } else {
          resetAndBindFreshLocked(
            accountId = accountId,
            adoptLocal = false,
            pendingLocalClear = true,
            preservedHighWater = maxOf(preservedHwm, existing.highWaterPlaceId),
          )
        }
      }
      MetaReadResult.Corrupt -> resetAndBindFreshLocked(
        accountId = accountId,
        adoptLocal = false,
        pendingLocalClear = true,
        preservedHighWater = preservedHwm,
      )
      MetaReadResult.Missing -> {
        if (dbExists || activeStore != null) {
          resetAndBindFreshLocked(
            accountId = accountId,
            adoptLocal = false,
            pendingLocalClear = true,
            preservedHighWater = preservedHwm,
          )
        } else {
          val fresh = SyncBridgeMetadata(
            accountId = accountId,
            adoptLocalOnInitialSync = true,
            pendingLocalClearForSwitch = false,
            highWaterPlaceId = preservedHwm,
          )
          writeMetadataStrictLocked(fresh)
          activeOwnerAccountId = accountId
          PreparedSyncStore(generation.get(), fresh)
        }
      }
    }
  }

  /**
   * Prepara e verifica lo store per [accountId] PRIMA di qualsiasi accesso `FluidSync`:
   * - persiste il sidecar con `accountId` prima di aprire SQLite;
   * - verifica il tag interno `__fw_owner/account_id` dentro SQLite (rifiuta qualsiasi DB preesistente
   *   privo di tag anche se contiene solo metadati engine senza righe/journal!).
   */
  fun prepareForAccount(accountId: String): PreparedSyncStore = synchronized(storeLifecycleLock) {
    require(accountId.isNotBlank()) { "accountId vuoto" }
    if (!canOpenStore()) throw SyncStoreInvalidatedException("Storage non pronto o finestra provvisoria attiva")

    val dbExistsBefore = dbFilesExistLocked()
    val preservedHwm = readPlaceIdHighWaterLocked()
    val prepared = when (val metaState = readMetaStrictLocked()) {
      is MetaReadResult.Valid -> {
        val existing = metaState.metadata
        if (existing.accountId == accountId) {
          activeOwnerAccountId = accountId
          val normalized = if (preservedHwm > existing.highWaterPlaceId) {
            existing.copy(highWaterPlaceId = preservedHwm)
          } else {
            existing
          }
          PreparedSyncStore(generation.get(), normalized)
        } else {
          resetAndBindFreshLocked(
            accountId = accountId,
            adoptLocal = false,
            pendingLocalClear = true,
            preservedHighWater = maxOf(preservedHwm, existing.highWaterPlaceId),
          )
        }
      }
      MetaReadResult.Corrupt -> resetAndBindFreshLocked(
        accountId = accountId,
        adoptLocal = false,
        pendingLocalClear = true,
        preservedHighWater = preservedHwm,
      )
      MetaReadResult.Missing -> {
        if (dbExistsBefore || activeStore != null) {
          resetAndBindFreshLocked(
            accountId = accountId,
            adoptLocal = false,
            pendingLocalClear = true,
            preservedHighWater = preservedHwm,
          )
        } else {
          val fresh = SyncBridgeMetadata(
            accountId = accountId,
            adoptLocalOnInitialSync = true,
            pendingLocalClearForSwitch = false,
            highWaterPlaceId = preservedHwm,
          )
          writeMetadataStrictLocked(fresh)
          activeOwnerAccountId = accountId
          PreparedSyncStore(generation.get(), fresh)
        }
      }
    }

    val allowUnstamped = !dbFilesExistLocked() || !prepared.metadata.dbOwnershipStamped
    when (
      val check = verifyOrStampStoreOwnershipLocked(
        boundGen = prepared.generation,
        accountId = accountId,
        allowUnstampedFresh = allowUnstamped,
      )
    ) {
      OwnershipCheckResult.Matched -> {
        if (!prepared.metadata.dbOwnershipStamped) {
          val stamped = prepared.metadata.copy(dbOwnershipStamped = true)
          writeMetadataStrictLocked(stamped)
          prepared.copy(metadata = stamped)
        } else {
          prepared
        }
      }
      is OwnershipCheckResult.TransientError ->
        throw IOException("Errore transitorio verifica ownership store sync", check.cause)
      OwnershipCheckResult.MismatchOrCorrupt -> {
        val reset = resetAndBindFreshLocked(
          accountId = accountId,
          adoptLocal = false,
          pendingLocalClear = true,
          preservedHighWater = maxOf(preservedHwm, prepared.metadata.highWaterPlaceId),
        )
        when (val postReset = verifyOrStampStoreOwnershipLocked(reset.generation, accountId, allowUnstampedFresh = true)) {
          OwnershipCheckResult.Matched -> {
            val stamped = reset.metadata.copy(dbOwnershipStamped = true)
            writeMetadataStrictLocked(stamped)
            reset.copy(metadata = stamped)
          }
          is OwnershipCheckResult.TransientError ->
            throw IOException("Errore transitorio inizializzazione ownership store sync", postReset.cause)
          OwnershipCheckResult.MismatchOrCorrupt ->
            throw IOException("Impossibile inizializzare l'ownership dello store sync")
        }
      }
    }
  }

  /** Crea un handle [SyncStore] vincolato a [boundGeneration] e [boundAccountId]. */
  fun handleFor(boundGeneration: Long, boundAccountId: String): SyncStore =
    BoundSyncStore(boundGeneration, boundAccountId)

  /** Legge i metadati correnti per ([boundGeneration], [boundAccountId]). */
  fun readMetadata(boundGeneration: Long, boundAccountId: String): SyncBridgeMetadata? = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId) return@synchronized null
    val meta = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata ?: return@synchronized null
    meta.takeIf { it.accountId == boundAccountId }
  }

  /** Scrive atomicamente i metadati (`fd.sync()` + `ATOMIC_MOVE` + `fsync` cartella) se sessione valida. */
  fun writeMetadata(
    boundGeneration: Long,
    boundAccountId: String,
    metadata: SyncBridgeMetadata,
  ): Boolean = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId || metadata.accountId != boundAccountId) {
      return@synchronized false
    }
    val hwm = maxOf(readPlaceIdHighWaterLocked(), metadata.highWaterPlaceId)
    if (hwm > readPlaceIdHighWaterLocked()) {
      writePlaceIdHighWaterStrictLocked(hwm)
    }
    writeMetadataStrictLocked(metadata.copy(highWaterPlaceId = hwm))
    true
  }

  /** Aggiorna atomicamente una trasformazione su `SyncBridgeMetadata` se la sessione e' ancora attiva. */
  fun updateMetadata(
    boundGeneration: Long,
    boundAccountId: String,
    transform: (SyncBridgeMetadata) -> SyncBridgeMetadata,
  ): SyncBridgeMetadata? = synchronized(storeLifecycleLock) {
    if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId) return@synchronized null
    val current = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata
      ?.takeIf { it.accountId == boundAccountId }
      ?: return@synchronized null
    val updated = transform(current)
    if (updated.accountId != boundAccountId) return@synchronized null
    val hwm = maxOf(readPlaceIdHighWaterLocked(), updated.highWaterPlaceId)
    if (hwm > readPlaceIdHighWaterLocked()) {
      writePlaceIdHighWaterStrictLocked(hwm)
    }
    val finalMeta = updated.copy(highWaterPlaceId = hwm)
    if (finalMeta != current) {
      writeMetadataStrictLocked(finalMeta)
    }
    finalMeta
  }

  /**
   * Azzera in modo stretto DB SQLite (`fluid_sync.db`, `-wal`, `-shm`, `-journal`) e metadati
   * (`fluid-sync-meta.json`, `.tmp`), avanzando `generation` cosi' nessuna coroutine pre-wipe
   * puo' riaprire o ricreare i file. Preserva il solo contatore numerico non-PII `fluid-sync-place-hwm`
   * per non riassegnare mai ID di widget eliminati. Lancia [IOException] se resta un file residuo.
   */
  fun wipeStrict(): Long = synchronized(storeLifecycleLock) {
    val nextGen = generation.incrementAndGet()
    activeOwnerAccountId = null
    closeActiveLocked()
    deleteDbAndTempFilesStrictLocked(includeMeta = true)
    syncDirectoryStrict(stateDir)
    nextGen
  }

  /**
   * Cambio account / recupero fail-closed privo di finestra di crash:
   * 1. Chiude lo store attivo e incrementa `generation`.
   * 2. **PRIMA** sovrascrive atomicamente `metaFile` (`fd.sync()` + `ATOMIC_MOVE` + `fsync` cartella)
   *    con `accountId`, `adoptLocalOnInitialSync = false` e `pendingLocalClearForSwitch = true`:
   *    un crash in qualunque punto lascia sempre un sidecar durevole sul disco, mai uno stato "vergine".
   * 3. **SOLO DOPO** elimina i file SQLite del vecchio account e sincronizza la cartella.
   */
  private fun resetAndBindFreshLocked(
    accountId: String,
    adoptLocal: Boolean,
    pendingLocalClear: Boolean,
    preservedHighWater: Long,
  ): PreparedSyncStore {
    val nextGen = generation.incrementAndGet()
    activeOwnerAccountId = null
    closeActiveLocked()
    val effectiveHwm = maxOf(preservedHighWater, readPlaceIdHighWaterLocked())
    if (effectiveHwm > readPlaceIdHighWaterLocked()) {
      writePlaceIdHighWaterStrictLocked(effectiveHwm)
    }
    val fresh = SyncBridgeMetadata(
      accountId = accountId,
      adoptLocalOnInitialSync = adoptLocal,
      pendingLocalClearForSwitch = pendingLocalClear,
      highWaterPlaceId = effectiveHwm,
    )
    // Passo 1 (atomico): sostituisce in-place il sidecar PRIMA di toccare i file DB.
    writeMetadataStrictLocked(fresh)
    // Passo 2: rimuove i soli file SQLite del vecchio account (mai `metaFile`!).
    deleteDbAndTempFilesStrictLocked(includeMeta = false)
    syncDirectoryStrict(stateDir)
    activeOwnerAccountId = accountId
    return PreparedSyncStore(nextGen, fresh)
  }

  private fun verifyOrStampStoreOwnershipLocked(
    boundGen: Long,
    accountId: String,
    allowUnstampedFresh: Boolean,
  ): OwnershipCheckResult {
    return try {
      val store = obtainOpenStoreLocked(boundGen)
      val ok = store.transaction {
        val storedOwner = meta(OWNER_META_SPACE, OWNER_META_KEY)?.decodeToString()
        when {
          storedOwner == accountId -> true
          storedOwner == null && allowUnstampedFresh && isCompletelyVirginStore() -> {
            putMeta(OWNER_META_SPACE, OWNER_META_KEY, accountId.toByteArray(Charsets.UTF_8))
            true
          }
          else -> false
        }
      }
      if (ok) {
        OwnershipCheckResult.Matched
      } else {
        closeActiveLocked()
        OwnershipCheckResult.MismatchOrCorrupt
      }
    } catch (corrupt: SQLiteDatabaseCorruptException) {
      closeActiveLocked()
      OwnershipCheckResult.MismatchOrCorrupt
    } catch (e: Exception) {
      // Errori transitori SQLite/I/O (DB bloccato, disk I/O, spazio pieno, ecc.) NON devono mai
      // innescare un reset distruttivo ne' lo svuotamento degli store personali dell'utente!
      closeActiveLocked()
      OwnershipCheckResult.TransientError(e)
    }
  }

  /** Vero solo se il DB non ha ne' righe/journal ne' metadati residui di `engine-sync` (clock/cursor/inflight/ecc.). */
  private fun SyncStoreTransaction.isCompletelyVirginStore(): Boolean {
    if (spaces().isNotEmpty()) return false
    if (meta("", "clock") != null) return false
    for (space in FluidWeatherSyncSpaces.ALL) {
      val s = space.value
      if (meta(s, "cursor") != null ||
        meta(s, "inflight") != null ||
        meta(s, "seq") != null ||
        meta(s, "last-success") != null ||
        meta(s, "unreadable") != null
      ) {
        return false
      }
    }
    return true
  }

  private fun obtainOpenStoreLocked(boundGen: Long): SyncStore {
    val existing = activeStore
    if (existing != null && activeStoreGeneration == boundGen) return existing
    closeActiveLocked()
    return storeFactory().also {
      activeStore = it
      activeStoreGeneration = boundGen
    }
  }

  private fun readMetaStrictLocked(): MetaReadResult {
    val file = metaFile
    if (!file.exists()) return MetaReadResult.Missing
    if (!file.isFile) return MetaReadResult.Corrupt
    // Un errore I/O transitorio di lettura propaga IOException (MAI scambiato per corruzione distruttiva!).
    val rawBytes = file.readBytes()
    val decoded = runCatching {
      decodeMetadata(rawBytes.decodeToString(throwOnInvalidSequence = true))
    }.getOrNull()
    return if (decoded != null) MetaReadResult.Valid(decoded) else MetaReadResult.Corrupt
  }

  private fun readPlaceIdHighWaterLocked(): Long {
    val file = placeHwmFile
    if (!file.isFile) return 0L
    return runCatching { file.readText(Charsets.UTF_8).trim().toLongOrNull()?.takeIf { it >= 0L } }.getOrNull() ?: 0L
  }

  private fun writePlaceIdHighWaterStrictLocked(value: Long) {
    if (!stateDir.exists() && !stateDir.mkdirs() && !stateDir.isDirectory) {
      throw IOException("Impossibile creare la cartella sync ${stateDir.name}")
    }
    val temp = File.createTempFile(HWM_TMP_PREFIX, ".tmp", stateDir)
    try {
      FileOutputStream(temp).use { out ->
        out.write(value.toString().toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
      }
      Files.move(temp.toPath(), placeHwmFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      syncDirectoryStrict(stateDir)
    } finally {
      if (temp.exists()) temp.delete()
    }
  }

  private fun dbFilesExistLocked(): Boolean = listOf(
    dbFile,
    File(stateDir, "$dbFileName-wal"),
    File(stateDir, "$dbFileName-shm"),
    File(stateDir, "$dbFileName-journal"),
  ).any { it.exists() }

  private fun writeMetadataStrictLocked(metadata: SyncBridgeMetadata) {
    if (!stateDir.exists() && !stateDir.mkdirs() && !stateDir.isDirectory) {
      throw IOException("Impossibile creare la cartella sync ${stateDir.name}")
    }
    val temp = File.createTempFile(META_TMP_PREFIX, ".tmp", stateDir)
    try {
      FileOutputStream(temp).use { out ->
        out.write(encodeMetadata(metadata).toString().toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
      }
      Files.move(temp.toPath(), metaFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      syncDirectoryStrict(stateDir)
    } finally {
      if (temp.exists()) temp.delete()
    }
  }

  private fun closeActiveLocked() {
    val store = activeStore
    activeStore = null
    activeStoreGeneration = -1L
    if (store is Closeable) {
      runCatching { store.close() }
    }
  }

  private fun deleteDbAndTempFilesStrictLocked(includeMeta: Boolean) {
    val candidates = buildList {
      add(dbFile)
      add(File(stateDir, "$dbFileName-wal"))
      add(File(stateDir, "$dbFileName-shm"))
      add(File(stateDir, "$dbFileName-journal"))
      if (includeMeta) {
        add(metaFile)
        add(applyWalFile)
      }
    }
    for (file in candidates) {
      if (file.exists() && (!file.delete() || file.exists())) {
        throw IOException("Impossibile eliminare il file sync ${file.name}")
      }
    }
    val temps = stateDir.listFiles { _, name ->
      (name.startsWith(META_TMP_PREFIX) ||
        name.startsWith(HWM_TMP_PREFIX) ||
        name.startsWith(APPLY_WAL_TMP_PREFIX)) && name.endsWith(".tmp")
    }.orEmpty()
    for (tmp in temps) {
      if (tmp.exists() && (!tmp.delete() || tmp.exists())) {
        throw IOException("Impossibile eliminare il file temporaneo sync ${tmp.name}")
      }
    }
  }

  private inner class BoundSyncStore(
    private val boundGeneration: Long,
    private val boundAccountId: String,
  ) : SyncStore {
    override fun <T> transaction(block: SyncStoreTransaction.() -> T): T = synchronized(storeLifecycleLock) {
      if (generation.get() != boundGeneration || activeOwnerAccountId != boundAccountId || !canOpenStore()) {
        throw SyncStoreInvalidatedException()
      }
      val store = if (activeStore != null && activeStoreGeneration == boundGeneration) {
        activeStore!!
      } else {
        val sidecar = (readMetaStrictLocked() as? MetaReadResult.Valid)?.metadata
        if (sidecar == null || sidecar.accountId != boundAccountId) {
          throw SyncStoreInvalidatedException("Sidecar ownership mancante o incoerente")
        }
        val dbExisted = dbFilesExistLocked()
        val allowUnstamped = !dbExisted || !sidecar.dbOwnershipStamped
        when (val check = verifyOrStampStoreOwnershipLocked(boundGeneration, boundAccountId, allowUnstampedFresh = allowUnstamped)) {
          OwnershipCheckResult.Matched -> {
            if (!sidecar.dbOwnershipStamped) {
              writeMetadataStrictLocked(sidecar.copy(dbOwnershipStamped = true))
            }
          }
          OwnershipCheckResult.MismatchOrCorrupt -> throw SyncStoreInvalidatedException("Ownership DB incoerente")
          is OwnershipCheckResult.TransientError -> throw IOException("Errore transitorio apertura store sync", check.cause)
        }
        activeStore ?: throw SyncStoreInvalidatedException()
      }
      store.transaction(block)
    }
  }

  companion object {
    const val DEFAULT_DB_NAME = "fluid_sync.db"
    const val META_FILE_NAME = "fluid-sync-meta.json"
    const val PLACE_HWM_FILE_NAME = "fluid-sync-place-hwm"
    const val APPLY_WAL_FILE_NAME = "fluid-sync-apply-wal.json"
    private const val META_TMP_PREFIX = "fluid-sync-meta."
    private const val HWM_TMP_PREFIX = "fluid-sync-place-hwm."
    private const val APPLY_WAL_TMP_PREFIX = "fluid-sync-apply-wal."
    private const val META_SCHEMA = 3
    private const val APPLY_WAL_SCHEMA = 1
    private const val OWNER_META_SPACE = "__fw_owner"
    private const val OWNER_META_KEY = "account_id"
    const val MAX_UNTRANSMITTED_KEYS = 64
    internal const val NANOS_PER_MINUTE = 60_000_000_000L
    internal const val NANOS_PER_DAY = 86_400_000_000_000L

    fun forApp(
      context: Context,
      canOpenStore: () -> Boolean = { true },
    ): WipeSafeSyncStore {
      val app = context.applicationContext
      return WipeSafeSyncStore(
        stateDir = app.noBackupFilesDir,
        dbFileName = DEFAULT_DB_NAME,
        storeFactory = { SqliteSyncStore(app, DEFAULT_DB_NAME) },
        canOpenStore = canOpenStore,
      )
    }

    private fun syncDirectoryStrictDefault(dir: File) {
      if (!dir.exists()) return
      if (!dir.isDirectory) {
        throw IOException("La cartella sync ${dir.name} non e' una directory")
      }
      FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    internal fun encodeMetadata(meta: SyncBridgeMetadata): JsonObject = buildJsonObject {
      put("v", META_SCHEMA)
      put("accountId", meta.accountId)
      putJsonArray("initialSyncedSpaces") {
        meta.initialSyncedSpaces.sorted().forEach { add(JsonPrimitive(it)) }
      }
      put("adoptLocalOnInitialSync", meta.adoptLocalOnInitialSync)
      put("pendingLocalClearForSwitch", meta.pendingLocalClearForSwitch)
      put("highWaterPlaceId", meta.highWaterPlaceId)
      put("retryNotBeforeMillis", meta.retryNotBeforeMillis)
      putJsonObject("placeIdToRecordId") {
        meta.placeIdToRecordId.toSortedMap().forEach { (id, rec) -> put(id.toString(), rec) }
      }
      putJsonObject("routineIdToRecordId") {
        meta.routineIdToRecordId.toSortedMap().forEach { (id, rec) -> put(id, rec) }
      }
      putJsonObject("lastPlaces") {
        meta.lastPlaces.toSortedMap().forEach { (rec, p) ->
          putJsonObject(rec) {
            put("name", p.name)
            p.region?.let { put("region", it) }
            put("lat", p.latitude)
            put("lon", p.longitude)
            p.zoneId?.let { put("zoneId", it) }
            put("sortOrder", p.sortOrder)
          }
        }
      }
      putJsonObject("lastRoutines") {
        meta.lastRoutines.toSortedMap().forEach { (rec, r) ->
          putJsonObject(rec) {
            put("id", r.id)
            put("name", r.name)
            put("daysMask", r.daysMask)
            put("startNano", r.startNanoOfDay)
            put("endNano", r.endNanoOfDay)
            put("startMinute", (r.startNanoOfDay / NANOS_PER_MINUTE).toInt())
            put("endMinute", (r.endNanoOfDay / NANOS_PER_MINUTE).toInt())
            put("sortOrder", r.sortOrder)
          }
        }
      }
      putJsonArray("pendingPlaceCaptures") {
        meta.pendingPlaceCaptures.sorted().forEach { add(JsonPrimitive(it)) }
      }
      putJsonArray("pendingRoutineCaptures") {
        meta.pendingRoutineCaptures.sorted().forEach { add(JsonPrimitive(it)) }
      }
      putJsonArray("pendingPlaceDeletes") {
        meta.pendingPlaceDeletes.sorted().forEach { add(JsonPrimitive(it)) }
      }
      putJsonArray("pendingRoutineDeletes") {
        meta.pendingRoutineDeletes.sorted().forEach { add(JsonPrimitive(it)) }
      }
      putJsonObject("inflightTrackers") {
        meta.inflightTrackers.toSortedMap().forEach { (spaceKey, tracker) ->
          putJsonObject(spaceKey) {
            put("key", tracker.idempotencyKey)
            put("possiblyTransmitted", tracker.possiblyTransmitted)
            putJsonArray("omitted") {
              tracker.omittedRecordIds.sorted().forEach { add(JsonPrimitive(it)) }
            }
            if (tracker.capturedMaxSeqByRecord.isNotEmpty()) {
              putJsonObject("capturedMaxSeq") {
                tracker.capturedMaxSeqByRecord.toSortedMap().forEach { (recId, seq) ->
                  put(recId, seq)
                }
              }
            }
          }
        }
      }
      put("placesApplyInProgress", meta.placesApplyInProgress)
      put("routinesApplyInProgress", meta.routinesApplyInProgress)
      put("dbOwnershipStamped", meta.dbOwnershipStamped)
      meta.lastPrefs?.let { prefs ->
        putJsonObject("lastPrefs") {
          prefs.unitTemperature?.let { put("unitTemperature", it) }
          prefs.unitWind?.let { put("unitWind", it) }
          prefs.unitPressure?.let { put("unitPressure", it) }
          prefs.unitPrecipitation?.let { put("unitPrecipitation", it) }
          prefs.unitDistance?.let { put("unitDistance", it) }
          put("notifNowcastAlert", prefs.notifNowcastAlert)
          put("notifPrecipitation", prefs.notifPrecipitation)
          put("notifOfficialAlerts", prefs.notifOfficialAlerts)
          put("notifDailySummary", prefs.notifDailySummary)
          put("notifSummaryHour", prefs.notifSummaryHour)
          put("notifSummaryMinute", prefs.notifSummaryMinute)
          putJsonArray("homeLayoutOrder") { prefs.homeLayoutOrder.forEach { add(JsonPrimitive(it)) } }
          put("appearAutoGlass", prefs.appearAutoGlass)
          put("appearManualLevel", prefs.appearManualLevel)
          put("appearReduceOnPowerSave", prefs.appearReduceOnPowerSave)
          put("appearGlassMotionLight", prefs.appearGlassMotionLight)
          put("appearWidgetStyle", prefs.appearWidgetStyle)
          put("samplingMode", prefs.samplingMode)
          put("samplingContinuousWhileOpen", prefs.samplingContinuousWhileOpen)
          prefs.fusionOnlyProviderId?.let { put("fusionOnlyProviderId", it) }
          put("ariaIncludePageByDefault", prefs.ariaIncludePageByDefault)
          put("notifQuietEnabled", prefs.notifQuietEnabled)
          put("notifQuietStartHour", prefs.notifQuietStartHour)
          put("notifQuietEndHour", prefs.notifQuietEndHour)
          put("notifDailyBudget", prefs.notifDailyBudget)
          put("notifRoutineMoments", prefs.notifRoutineMoments)
        }
      }
    }

    internal fun decodeMetadata(text: String): SyncBridgeMetadata? {
      val root = Json.parseToJsonElement(text) as? JsonObject ?: return null
      return decodeMetadataObject(root)
    }

    internal fun decodeMetadataObject(root: JsonObject): SyncBridgeMetadata? {
      if ((root["v"] as? JsonPrimitive)?.intOrNull != META_SCHEMA) return null
      val accountId = root.str("accountId")?.takeIf { it.isNotBlank() } ?: return null
      val initialSpaces = (root["initialSyncedSpaces"] as? JsonArray)?.mapNotNull {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
      }?.toSet() ?: return null
      val adoptLocal = root.bool("adoptLocalOnInitialSync") ?: return null
      val pendingLocalClear = root.bool("pendingLocalClearForSwitch") ?: return null
      val highWaterPlaceId = root.longVal("highWaterPlaceId")?.takeIf { it >= 0L } ?: return null
      val retryNotBeforeMillis = root.longVal("retryNotBeforeMillis")?.takeIf { it >= 0L } ?: 0L
      val placeIdMap = buildMap<Long, String> {
        val obj = root["placeIdToRecordId"] as? JsonObject ?: return@buildMap
        for ((k, v) in obj) {
          val id = k.toLongOrNull() ?: continue
          val rec = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: continue
          put(id, rec)
        }
      }
      val routineIdMap = buildMap<String, String> {
        val obj = root["routineIdToRecordId"] as? JsonObject ?: return@buildMap
        for ((k, v) in obj) {
          if (k.isBlank()) continue
          val rec = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: continue
          put(k, rec)
        }
      }
      val places = buildMap<String, SyncedPlaceSnapshot> {
        val obj = root["lastPlaces"] as? JsonObject ?: return@buildMap
        for ((rec, v) in obj) {
          val o = v as? JsonObject ?: continue
          val name = o.str("name") ?: continue
          val lat = o.dbl("lat") ?: continue
          val lon = o.dbl("lon") ?: continue
          val sort = o.intVal("sortOrder") ?: 0
          put(rec, SyncedPlaceSnapshot(name, o.str("region"), lat, lon, o.str("zoneId"), sort))
        }
      }
      val routines = buildMap<String, SyncedRoutineSnapshot> {
        val obj = root["lastRoutines"] as? JsonObject ?: return@buildMap
        for ((rec, v) in obj) {
          val o = v as? JsonObject ?: continue
          val id = o.str("id") ?: continue
          val name = o.str("name") ?: continue
          val days = o.intVal("daysMask") ?: continue
          val startNano = o.longVal("startNano")?.takeIf { it in 0L until NANOS_PER_DAY }
            ?: o.intVal("startMinute")?.takeIf { it in 0 until 24 * 60 }?.let { it.toLong() * NANOS_PER_MINUTE }
            ?: continue
          val endNano = o.longVal("endNano")?.takeIf { it in 0L until NANOS_PER_DAY }
            ?: o.intVal("endMinute")?.takeIf { it in 0 until 24 * 60 }?.let { it.toLong() * NANOS_PER_MINUTE }
            ?: continue
          val sort = o.intVal("sortOrder") ?: 0
          put(rec, SyncedRoutineSnapshot(id, name, days, startNano, endNano, sort))
        }
      }
      val pendingPlaces = (root["pendingPlaceCaptures"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
      }.toSet()
      val pendingRoutines = (root["pendingRoutineCaptures"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
      }.toSet()
      val pendingPlaceDeletes = (root["pendingPlaceDeletes"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
      }.toSet()
      val pendingRoutineDeletes = (root["pendingRoutineDeletes"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
      }.toSet()
      val inflightTrackers = buildMap<String, InflightBatchTracker> {
        val obj = root["inflightTrackers"] as? JsonObject ?: return@buildMap
        for ((spaceKey, v) in obj) {
          if (spaceKey.isBlank()) continue
          val o = v as? JsonObject ?: continue
          val key = o.str("key")?.takeIf { it.isNotBlank() } ?: continue
          val possibly = o.bool("possiblyTransmitted") ?: true
          val omitted = (o["omitted"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf { s -> s.isNotBlank() }
          }.toSet()
          val seqs = buildMap<String, Long> {
            val seqObj = o["capturedMaxSeq"] as? JsonObject ?: return@buildMap
            for ((recId, seqEl) in seqObj) {
              val seqVal = (seqEl as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: continue
              if (recId.isNotBlank()) put(recId, seqVal)
            }
          }
          put(spaceKey, InflightBatchTracker(key, possibly, omitted, seqs))
        }
      }
      val placesApplyInProgress = root.bool("placesApplyInProgress") ?: false
      val routinesApplyInProgress = root.bool("routinesApplyInProgress") ?: false
      val dbOwnershipStamped = root.bool("dbOwnershipStamped") ?: false
      val prefsObj = root["lastPrefs"] as? JsonObject
      val prefs = prefsObj?.let { p ->
        val order = (p["homeLayoutOrder"] as? JsonArray).orEmpty().mapNotNull {
          (it as? JsonPrimitive)?.takeIf { prim -> prim.isString }?.content
        }
        SyncedPrefsSnapshot(
          unitTemperature = p.str("unitTemperature"),
          unitWind = p.str("unitWind"),
          unitPressure = p.str("unitPressure"),
          unitPrecipitation = p.str("unitPrecipitation"),
          unitDistance = p.str("unitDistance"),
          notifNowcastAlert = p.bool("notifNowcastAlert") ?: return@let null,
          notifPrecipitation = p.bool("notifPrecipitation") ?: return@let null,
          notifOfficialAlerts = p.bool("notifOfficialAlerts") ?: return@let null,
          notifDailySummary = p.bool("notifDailySummary") ?: return@let null,
          notifSummaryHour = p.intVal("notifSummaryHour") ?: return@let null,
          notifSummaryMinute = p.intVal("notifSummaryMinute") ?: return@let null,
          homeLayoutOrder = order,
          appearAutoGlass = p.bool("appearAutoGlass") ?: return@let null,
          appearManualLevel = p.str("appearManualLevel") ?: return@let null,
          appearReduceOnPowerSave = p.bool("appearReduceOnPowerSave") ?: return@let null,
          appearGlassMotionLight = p.bool("appearGlassMotionLight") ?: return@let null,
          appearWidgetStyle = p.str("appearWidgetStyle") ?: return@let null,
          samplingMode = p.str("samplingMode") ?: return@let null,
          samplingContinuousWhileOpen = p.bool("samplingContinuousWhileOpen") ?: return@let null,
          fusionOnlyProviderId = p.str("fusionOnlyProviderId"),
          ariaIncludePageByDefault = p.bool("ariaIncludePageByDefault") ?: return@let null,
          // Facoltativi: i metadati scritti prima di Ondata 2b non li hanno.
          notifQuietEnabled = p.bool("notifQuietEnabled") ?: NotificationSettings().quietHoursEnabled,
          notifQuietStartHour = (p.intVal("notifQuietStartHour") ?: NotificationSettings().quietStartHour).coerceIn(0, 23),
          notifQuietEndHour = (p.intVal("notifQuietEndHour") ?: NotificationSettings().quietEndHour).coerceIn(0, 23),
          notifDailyBudget = (p.intVal("notifDailyBudget") ?: NotificationSettings().dailyOrdinaryBudget).coerceIn(0, 10),
          notifRoutineMoments = p.bool("notifRoutineMoments") ?: NotificationSettings().routineMoments,
        )
      }
      return SyncBridgeMetadata(
        accountId = accountId,
        initialSyncedSpaces = initialSpaces,
        adoptLocalOnInitialSync = adoptLocal,
        pendingLocalClearForSwitch = pendingLocalClear,
        highWaterPlaceId = highWaterPlaceId,
        retryNotBeforeMillis = retryNotBeforeMillis,
        placeIdToRecordId = placeIdMap,
        routineIdToRecordId = routineIdMap,
        lastPlaces = places,
        lastRoutines = routines,
        lastPrefs = prefs,
        pendingPlaceCaptures = pendingPlaces,
        pendingRoutineCaptures = pendingRoutines,
        pendingPlaceDeletes = pendingPlaceDeletes,
        pendingRoutineDeletes = pendingRoutineDeletes,
        inflightTrackers = inflightTrackers,
        placesApplyInProgress = placesApplyInProgress,
        routinesApplyInProgress = routinesApplyInProgress,
        dbOwnershipStamped = dbOwnershipStamped,
      )
    }

    internal fun encodeApplyRollbackJournal(j: SyncApplyRollbackJournal): JsonObject = buildJsonObject {
      put("v", APPLY_WAL_SCHEMA)
      putJsonArray("remainingDomains") {
        j.remainingDomains.map { it.name }.sorted().forEach { add(JsonPrimitive(it)) }
      }
      fun encodePlaceList(places: List<Place>) = kotlinx.serialization.json.buildJsonArray {
        for (p in places) {
          add(
            buildJsonObject {
              put("id", p.id)
              put("name", p.name)
              p.region?.let { put("region", it) }
              put("lat", p.latitude)
              put("lon", p.longitude)
              p.zoneId?.let { put("zoneId", it) }
            },
          )
        }
      }
      j.placesPre?.let { put("placesPre", encodePlaceList(it)) }
      j.placesWritten?.let { put("placesWritten", encodePlaceList(it)) }
      put("previousSelectedPlaceId", j.previousSelectedPlaceId)
      put("expectedSelectionVersion", j.expectedSelectionVersion)
      fun encodeRoutineList(routines: List<RoutineWindow>) = kotlinx.serialization.json.buildJsonArray {
        for (r in routines) {
          add(
            buildJsonObject {
              put("id", r.id)
              put("name", r.name)
              putJsonArray("days") { r.daysOfWeek.sorted().forEach { add(JsonPrimitive(it.value)) } }
              put("startNano", r.start.toNanoOfDay())
              put("endNano", r.end.toNanoOfDay())
              put("startMin", r.start.hour * 60 + r.start.minute)
              put("endMin", r.end.hour * 60 + r.end.minute)
            },
          )
        }
      }
      j.routinesPre?.let { put("routinesPre", encodeRoutineList(it)) }
      j.routinesWritten?.let { put("routinesWritten", encodeRoutineList(it)) }
      fun encodeUnits(u: UnitOverrides) = buildJsonObject {
        u.temperature?.let { put("t", it.name) }
        u.wind?.let { put("w", it.name) }
        u.pressure?.let { put("p", it.name) }
        u.precipitation?.let { put("r", it.name) }
        u.distance?.let { put("d", it.name) }
      }
      j.unitsPre?.let { put("unitsPre", encodeUnits(it)) }
      j.unitsWritten?.let { put("unitsWritten", encodeUnits(it)) }
      fun encodeNotif(n: NotificationSettings) = buildJsonObject {
        put("nowcast", n.nowcastAlert)
        put("precip", n.precipitation)
        put("alerts", n.officialAlerts)
        put("summary", n.dailySummary)
        put("hour", n.summaryHour)
        put("min", n.summaryMinute)
        put("quiet", n.quietHoursEnabled)
        put("qStart", n.quietStartHour)
        put("qEnd", n.quietEndHour)
        put("budget", n.dailyOrdinaryBudget)
        put("moments", n.routineMoments)
        put("bias", n.tooFrequentBias)
      }
      j.notifPre?.let { put("notifPre", encodeNotif(it)) }
      j.notifWritten?.let { put("notifWritten", encodeNotif(it)) }
      j.layoutPre?.let { putJsonArray("layoutPre") { it.forEach { s -> add(JsonPrimitive(s)) } } }
      j.layoutWritten?.let { putJsonArray("layoutWritten") { it.forEach { s -> add(JsonPrimitive(s)) } } }
      fun encodeAppear(a: AppearanceSettings) = buildJsonObject {
        put("auto", a.autoGlass)
        put("level", a.manualLevel.name)
        put("power", a.reduceOnPowerSave)
        put("motion", a.glassMotionLight)
        put("widget", a.widgetStyle.name)
      }
      j.appearPre?.let { put("appearPre", encodeAppear(it)) }
      j.appearWritten?.let { put("appearWritten", encodeAppear(it)) }
      fun encodeSampling(s: SamplingSettings) = buildJsonObject {
        put("mode", s.mode.name)
        put("cont", s.continuousWhileOpen)
      }
      j.samplingPre?.let { put("samplingPre", encodeSampling(it)) }
      j.samplingWritten?.let { put("samplingWritten", encodeSampling(it)) }
      put("fusionChanged", j.fusionChanged)
      j.fusionPre?.let { put("fusionPre", it) }
      j.fusionWritten?.let { put("fusionWritten", it) }
      put("ariaChanged", j.ariaChanged)
      put("ariaPre", j.ariaPre)
      put("ariaWritten", j.ariaWritten)
      j.committedNextMetadata?.let { put("committedNextMetadata", encodeMetadata(it)) }
    }

    internal fun decodeApplyRollbackJournal(text: String): SyncApplyRollbackJournal? {
      val root = Json.parseToJsonElement(text) as? JsonObject ?: return null
      if ((root["v"] as? JsonPrimitive)?.intOrNull != APPLY_WAL_SCHEMA) return null
      val domainsArr = root["remainingDomains"] as? JsonArray ?: return null
      val domains = buildSet {
        for (el in domainsArr) {
          val name = (el as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
          val domain = WipeDomain.entries.firstOrNull { it.name == name } ?: return null
          add(domain)
        }
      }
      fun decodePlaces(key: String): List<Place>? {
        val arr = root[key] ?: return null
        if (arr !is JsonArray) return null
        return arr.map { item ->
          val o = item as? JsonObject ?: return null
          Place(
            id = o.longVal("id") ?: return null,
            name = o.str("name") ?: return null,
            region = o.str("region"),
            latitude = o.dbl("lat") ?: return null,
            longitude = o.dbl("lon") ?: return null,
            zoneId = WeatherZones.validId(o.str("zoneId")),
          )
        }
      }
      fun decodeRoutines(key: String): List<RoutineWindow>? {
        val arr = root[key] ?: return null
        if (arr !is JsonArray) return null
        return arr.map { item ->
          val o = item as? JsonObject ?: return null
          val days = (o["days"] as? JsonArray)?.mapNotNull { d ->
            (d as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..7 }?.let(DayOfWeek::of)
          }?.toSet()?.takeIf { it.isNotEmpty() } ?: return null
          val startNano = o.longVal("startNano")?.takeIf { it in 0L until NANOS_PER_DAY }
            ?: o.intVal("startMin")?.takeIf { it in 0 until 24 * 60 }?.let { it.toLong() * NANOS_PER_MINUTE }
            ?: return null
          val endNano = o.longVal("endNano")?.takeIf { it in 0L until NANOS_PER_DAY }
            ?: o.intVal("endMin")?.takeIf { it in 0 until 24 * 60 }?.let { it.toLong() * NANOS_PER_MINUTE }
            ?: return null
          if (startNano == endNano) return null
          RoutineWindow(
            id = o.str("id") ?: return null,
            name = o.str("name") ?: return null,
            daysOfWeek = days,
            start = LocalTime.ofNanoOfDay(startNano),
            end = LocalTime.ofNanoOfDay(endNano),
          )
        }
      }
      fun decodeUnits(key: String): UnitOverrides? {
        val o = root[key] as? JsonObject ?: return null
        return UnitOverrides(
          temperature = o.str("t")?.let { n -> TemperatureUnit.entries.firstOrNull { it.name == n } },
          wind = o.str("w")?.let { n -> WindUnit.entries.firstOrNull { it.name == n } },
          pressure = o.str("p")?.let { n -> PressureUnit.entries.firstOrNull { it.name == n } },
          precipitation = o.str("r")?.let { n -> PrecipitationUnit.entries.firstOrNull { it.name == n } },
          distance = o.str("d")?.let { n -> DistanceUnit.entries.firstOrNull { it.name == n } },
        )
      }
      fun decodeNotif(key: String): NotificationSettings? {
        val o = root[key] as? JsonObject ?: return null
        return NotificationSettings(
          nowcastAlert = o.bool("nowcast") ?: return null,
          precipitation = o.bool("precip") ?: return null,
          officialAlerts = o.bool("alerts") ?: return null,
          dailySummary = o.bool("summary") ?: return null,
          summaryHour = o.intVal("hour") ?: return null,
          summaryMinute = o.intVal("min") ?: return null,
          // Facoltativi: un giornale scritto prima di Ondata 2b non li ha.
          quietHoursEnabled = o.bool("quiet") ?: NotificationSettings().quietHoursEnabled,
          quietStartHour = (o.intVal("qStart") ?: NotificationSettings().quietStartHour).coerceIn(0, 23),
          quietEndHour = (o.intVal("qEnd") ?: NotificationSettings().quietEndHour).coerceIn(0, 23),
          dailyOrdinaryBudget = (o.intVal("budget") ?: NotificationSettings().dailyOrdinaryBudget).coerceIn(0, 10),
          routineMoments = o.bool("moments") ?: NotificationSettings().routineMoments,
          tooFrequentBias = (o.intVal("bias") ?: 0).coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS),
        )
      }
      fun decodeStrList(key: String): List<String>? {
        val arr = root[key] as? JsonArray ?: return null
        return arr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
      }
      fun decodeAppear(key: String): AppearanceSettings? {
        val o = root[key] as? JsonObject ?: return null
        return AppearanceSettings(
          autoGlass = o.bool("auto") ?: return null,
          manualLevel = GlassLevel.entries.firstOrNull { it.name == o.str("level") } ?: return null,
          reduceOnPowerSave = o.bool("power") ?: return null,
          glassMotionLight = o.bool("motion") ?: return null,
          widgetStyle = WidgetStyle.entries.firstOrNull { it.name == o.str("widget") } ?: return null,
        )
      }
      fun decodeSampling(key: String): SamplingSettings? {
        val o = root[key] as? JsonObject ?: return null
        return SamplingSettings(
          mode = SamplingMode.entries.firstOrNull { it.name == o.str("mode") } ?: return null,
          continuousWhileOpen = o.bool("cont") ?: return null,
        )
      }
      val placesPre = if ("placesPre" in root) decodePlaces("placesPre") ?: return null else null
      val placesWritten = if ("placesWritten" in root) decodePlaces("placesWritten") ?: return null else null
      val routinesPre = if ("routinesPre" in root) decodeRoutines("routinesPre") ?: return null else null
      val routinesWritten = if ("routinesWritten" in root) decodeRoutines("routinesWritten") ?: return null else null
      val unitsPre = if ("unitsPre" in root) decodeUnits("unitsPre") ?: return null else null
      val unitsWritten = if ("unitsWritten" in root) decodeUnits("unitsWritten") ?: return null else null
      val notifPre = if ("notifPre" in root) decodeNotif("notifPre") ?: return null else null
      val notifWritten = if ("notifWritten" in root) decodeNotif("notifWritten") ?: return null else null
      val layoutPre = if ("layoutPre" in root) decodeStrList("layoutPre") ?: return null else null
      val layoutWritten = if ("layoutWritten" in root) decodeStrList("layoutWritten") ?: return null else null
      val appearPre = if ("appearPre" in root) decodeAppear("appearPre") ?: return null else null
      val appearWritten = if ("appearWritten" in root) decodeAppear("appearWritten") ?: return null else null
      val samplingPre = if ("samplingPre" in root) decodeSampling("samplingPre") ?: return null else null
      val samplingWritten = if ("samplingWritten" in root) decodeSampling("samplingWritten") ?: return null else null
      val committedNextMetadata = if ("committedNextMetadata" in root) {
        val metaObj = root["committedNextMetadata"] as? JsonObject ?: return null
        decodeMetadataObject(metaObj) ?: return null
      } else {
        null
      }
      return SyncApplyRollbackJournal(
        remainingDomains = domains,
        placesPre = placesPre,
        placesWritten = placesWritten,
        previousSelectedPlaceId = root.longVal("previousSelectedPlaceId") ?: Place.GPS_ID,
        expectedSelectionVersion = root.longVal("expectedSelectionVersion") ?: 0L,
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
        fusionChanged = root.bool("fusionChanged") ?: false,
        fusionPre = root.str("fusionPre"),
        fusionWritten = root.str("fusionWritten"),
        ariaChanged = root.bool("ariaChanged") ?: false,
        ariaPre = root.bool("ariaPre") ?: true,
        ariaWritten = root.bool("ariaWritten") ?: true,
        committedNextMetadata = committedNextMetadata,
      )
    }

    private fun JsonObject.str(key: String): String? {
      val v = this[key] ?: return null
      if (v is JsonNull) return null
      return (v as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    private fun JsonObject.bool(key: String): Boolean? =
      (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun JsonObject.intVal(key: String): Int? =
      (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.longVal(key: String): Long? =
      (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    private fun JsonObject.dbl(key: String): Double? =
      (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull
  }
}
