package dev.pampa.fluidweather.account

import android.content.Context
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCryptoException
import dev.antigravity.fluidengine.foundation.FluidUntrusted
import dev.pampa.fluidweather.Release
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.data.WipeState
import dev.pampa.fluidweather.feature.settings.BackupActionResult
import dev.pampa.fluidweather.feature.settings.BackupUiController
import dev.pampa.fluidweather.feature.settings.BackupUiStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Risposta grezza dal server di backup Pampa (`https://account.pampa-apps.com`). */
internal class BackupHttpResponse(
  val status: Int,
  val body: ByteArray,
)

/** Segnala che un upload PUT e' stato annullato subito prima dell'invio (wipe o cambio sessione). */
internal class BackupUploadAbortedException : IOException("Upload backup annullato prima dell'invio")

/** Trasporto HTTP verso `/v1/backups`, sostituibile nei test senza rete. */
internal interface PampaBackupHttp {
  suspend fun get(path: String, token: String, accept: String, maxBytes: Long): BackupHttpResponse
  suspend fun put(
    path: String,
    token: String,
    epoch: Int,
    bytes: ByteArray,
    canSend: (suspend () -> Boolean)? = null,
  ): BackupHttpResponse
}

/** Porta verso `PampaAccount`, sostituibile nei test senza Pampa Store installato. */
internal interface PampaBackupAccountPort {
  /** Rilegge lo stato fresco dallo Store (`PampaAccount.refresh`): chiamare SOLO fuori da `DataWipeGuard`. */
  suspend fun state(): AccountState
  /** Legge lo stato gia' pubblicato in memoria (`StateFlow.value`), senza lock ne' I/O: sicuro dentro `DataWipeGuard`. */
  fun currentCachedState(): AccountState
  suspend fun backupKeys(): AppKeyResult
  suspend fun backupToken(): TokenResult
  /**
   * Interroga lo Store per far eseguire e confermare (`CACHE_WIPED`) l'eventuale uscita da remoto
   * pendente prima che un recovery locale sblocchi la UI. Restituisce `true` solo se lo Store ha
   * risposto in modo conclusivo (non `unavailable` / risposta nulla con stato in cache).
   */
  suspend fun syncPendingRemoteWipe(): Boolean {
    state()
    return true
  }
}

internal class SystemBackupAccountPort(
  private val context: Context,
  private val remoteWipeCallbacksCompleted: () -> Long = { 0L },
) : PampaBackupAccountPort {
  private val app = context.applicationContext
  override suspend fun state(): AccountState = PampaAccount.refresh(app)
  override fun currentCachedState(): AccountState = PampaAccount.state(app).value
  override suspend fun backupKeys(): AppKeyResult = PampaAccount.appKey(app, KeyPurpose.BACKUP)
  override suspend fun backupToken(): TokenResult = PampaAccount.token(app, AUDIENCE_SYNC, setOf(SCOPE_BACKUP))

  /**
   * Workaround difensivo su `engine-account` R35 in attesa di **`FW-04` (R36)** (`PampaAccount.syncRemoteWipe` /
   * `refreshResult()` con esito conclusivo `Confirmed` | `Inconclusive` | `PendingWipe`). Su R35
   * `PampaAccountClient` non espone `CACHE_WIPED` ne' distingue `METHOD_STATE == null` da `SignedOut`
   * in cache; questo metodo combina doppio `refresh()` + `appKey` + contatore callback per chiudere
   * il piu' possibile la finestra fino all'aggiornamento a R36.
   */
  override suspend fun syncPendingRemoteWipe(): Boolean {
    val client = PampaAccount.client(app)
    val refreshed = PampaAccount.refresh(app)
    if (refreshed is AccountState.NoStore && client.store == null) return true
    if (refreshed is AccountState.StoreTooOld) return true
    // Una negoziazione a freddo inconclusiva (`unavailable`) lascia `storeCapabilities` vuoto:
    // non prendere MAI una scorciatoia di successo se `"state"` non e' stato negoziato!
    val caps = client.storeCapabilities
    if ("state" !in caps) return false
    val hasAppKeyCap = "appKey" in caps
    return when (refreshed) {
      AccountState.SignedOut -> {
        if (hasAppKeyCap && PampaAccount.appKey(app, KeyPurpose.BACKUP) != AppKeyResult.SignedOut) {
          return false
        }
        // Verifica che un `refresh()` successivo NON ri-esegua `onWiped` (prova che `CACHE_WIPED`
        // e' stato scritto durabilmente da `PampaAccountClient.wipeLocked()`, anche se un altro
        // handler era fallito o se la seconda `METHOD_STATE` in `wipeIfConfirmed()` era fallita).
        confirmSignedOutWithNoPendingWipe(client) || confirmSignedOutWithNoPendingWipe(client)
      }
      is AccountState.SignedIn -> {
        if (!hasAppKeyCap) return true
        when (PampaAccount.appKey(app, KeyPurpose.BACKUP)) {
          is AppKeyResult.Ok, AppKeyResult.NoE2e, AppKeyResult.NeedsDoor, AppKeyResult.NotAllowed -> true
          // `Locked` (che `PampaAccountClient` restituisce anche su `unavailable`), `NoStore` o
          // `SignedOut` indicano uno Store irraggiungibile o uscito: fallisce chiuso.
          AppKeyResult.Locked, AppKeyResult.NoStore, AppKeyResult.SignedOut -> false
        }
      }
      AccountState.NoStore -> client.store == null
      is AccountState.StoreTooOld -> true
    }
  }

  private suspend fun confirmSignedOutWithNoPendingWipe(
    client: dev.antigravity.fluidengine.account.PampaAccountClient,
  ): Boolean {
    val beforeCallbacks = remoteWipeCallbacksCompleted()
    val recheck = PampaAccount.refresh(app)
    if (remoteWipeCallbacksCompleted() != beforeCallbacks) return false
    if (recheck != AccountState.SignedOut) return false
    val recheckCaps = client.storeCapabilities
    if ("state" !in recheckCaps) return false
    return if ("appKey" in recheckCaps) {
      PampaAccount.appKey(app, KeyPurpose.BACKUP) == AppKeyResult.SignedOut
    } else {
      true
    }
  }

  companion object {
    const val AUDIENCE_SYNC = "sync"
    const val SCOPE_BACKUP = "sync.backup"
  }
}

/**
 * Trasporto di serie su `HttpURLConnection` (come `EngineHttp` e `UrlConnectionHttp` nello Store):
 * nessun redirect seguito, nessuna cache HTTP, tetto rigido in lettura (`maxBytes`) prima di
 * consegnare il blob a `PampaBackupFormat.open`.
 */
internal class UrlConnectionBackupHttp(
  private val baseUrl: String = DEFAULT_BASE_URL,
  private val userAgent: String = Release.userAgent,
  private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : PampaBackupHttp {

  override suspend fun get(path: String, token: String, accept: String, maxBytes: Long): BackupHttpResponse =
    withContext(Dispatchers.IO) {
      FluidUntrusted.deny(FluidUntrusted.Use.Network, "backup")
      val connection = open(path, "GET", token)
      connection.setRequestProperty("Accept", accept)
      try {
        val status = connection.responseCode
        val stream = if (status >= 400) connection.errorStream else connection.inputStream
        val bytes = if (stream != null) readBounded(stream, maxBytes) else ByteArray(0)
        BackupHttpResponse(status, bytes)
      } finally {
        connection.disconnect()
      }
    }

  override suspend fun put(
    path: String,
    token: String,
    epoch: Int,
    bytes: ByteArray,
    canSend: (suspend () -> Boolean)?,
  ): BackupHttpResponse =
    withContext(Dispatchers.IO) {
      FluidUntrusted.deny(FluidUntrusted.Use.Network, "backup")
      if (!currentCoroutineContext().isActive || (canSend != null && !canSend())) {
        throw BackupUploadAbortedException()
      }
      // Lock unico che serializza `disconnect()` + `close()` tra watcher di cancellazione e blocco
      // `finally`: e' fisicamente impossibile che un thread avvii `out.close()` prima che l'altro
      // abbia terminato `connection.disconnect()`, impedendo qualsiasi flush su socket aperto.
      val abortLock = Any()
      var activeConnection: HttpURLConnection? = null
      var activeOutput: OutputStream? = null
      var aborted = false
      fun disconnectAndClose(connFallback: HttpURLConnection? = null) {
        synchronized(abortLock) {
          aborted = true
          val conn = activeConnection ?: connFallback
          activeConnection = null
          if (conn != null) {
            runCatching { conn.disconnect() }
          }
          val out = activeOutput
          activeOutput = null
          if (out != null) {
            runCatching { out.close() }
          }
        }
      }
      coroutineScope {
        // Watcher attivo su `awaitCancellation()`: appena la coroutine viene annullata, entra nel
        // lock condiviso, completa `connection.disconnect()` e solo dopo chiude lo stream.
        val disconnectWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
          try {
            awaitCancellation()
          } finally {
            disconnectAndClose()
          }
        }
        suspend fun ensureStillAllowed(connection: HttpURLConnection) {
          val alreadyAborted = synchronized(abortLock) { aborted }
          if (alreadyAborted || !currentCoroutineContext().isActive || (canSend != null && !canSend())) {
            disconnectAndClose(connection)
            throw BackupUploadAbortedException()
          }
        }
        try {
          val connection = open(path, "PUT", token)
          connection.doOutput = true
          connection.setFixedLengthStreamingMode(bytes.size)
          connection.setRequestProperty("Accept", "application/json")
          connection.setRequestProperty("Content-Type", "application/octet-stream")
          connection.setRequestProperty(HEADER_BACKUP_EPOCH, epoch.toString())
          synchronized(abortLock) {
            if (aborted) {
              runCatching { connection.disconnect() }
              throw BackupUploadAbortedException()
            }
            activeConnection = connection
          }
          ensureStillAllowed(connection)
          val out = connection.outputStream
          synchronized(abortLock) {
            if (aborted) {
              runCatching { connection.disconnect() }
              runCatching { out.close() }
              throw BackupUploadAbortedException()
            }
            activeOutput = out
          }
          // Gestione esplicita senza `use {}`: ogni percorso di annullamento passa da
          // `disconnectAndClose()` sotto `abortLock`, garantendo `disconnect()` completato prima di `close()`.
          ensureStillAllowed(connection)
          var offset = 0
          while (offset < bytes.size) {
            ensureStillAllowed(connection)
            val chunk = minOf(WRITE_CHUNK_BYTES, bytes.size - offset)
            out.write(bytes, offset, chunk)
            offset += chunk
          }
          ensureStillAllowed(connection)
          out.flush()
          ensureStillAllowed(connection)
          // Chiusura ordinaria DENTRO `abortLock`: impedisce al watcher di sovrapporre
          // `disconnect()` e `out.close()` nemmeno nella finestra fra `flush()` e `close()`.
          synchronized(abortLock) {
            if (aborted || !this@coroutineScope.isActive) {
              disconnectAndClose(connection)
              throw BackupUploadAbortedException()
            }
            val stream = activeOutput
            activeOutput = null
            stream?.close()
          }
          // Ricontrolla subito prima di `responseCode`: anche su trasporti buffered che inviano il
          // corpo alla lettura dello status, blocca la chiamata se nel frattempo e' scattato un wipe.
          ensureStillAllowed(connection)
          val status = connection.responseCode
          val stream = if (status >= 400) connection.errorStream else connection.inputStream
          val body = if (stream != null) readBounded(stream, MAX_JSON_BYTES) else ByteArray(0)
          BackupHttpResponse(status, body)
        } finally {
          disconnectWatcher.cancel()
          disconnectAndClose()
        }
      }
    }

  private fun open(path: String, method: String, token: String): HttpURLConnection =
    connectionFactory(URL(baseUrl.trimEnd('/') + path)).apply {
      requestMethod = method
      instanceFollowRedirects = false
      useCaches = false
      connectTimeout = 10_000
      readTimeout = 20_000
      setRequestProperty("User-Agent", userAgent)
      setRequestProperty("Authorization", "Bearer $token")
    }

  private fun readBounded(stream: java.io.InputStream, maxBytes: Long): ByteArray = stream.use { input ->
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8_192)
    var total = 0L
    while (true) {
      val read = input.read(buf)
      if (read < 0) break
      total += read
      if (total > maxBytes) throw IOException("Risposta backup oltre il limite di $maxBytes byte")
      out.write(buf, 0, read)
    }
    out.toByteArray()
  }

  companion object {
    const val DEFAULT_BASE_URL = "https://account.pampa-apps.com"
    const val HEADER_BACKUP_EPOCH = "pampa-backup-epoch"
    const val MAX_JSON_BYTES = 1L * 1024 * 1024
    private const val WRITE_CHUNK_BYTES = 16_384
  }
}

/**
 * Orchestratore produzione per il backup cifrato E2E (`sync.backup`, `KeyPurpose.BACKUP`):
 * - collega [FluidWeatherBackupSource] a `GET /v1/backups`, `PUT /v1/backups/{n}` e `GET /v1/backups/{n}`;
 * - evita upload duplicati tramite impronta `(accountId, epoch, n, contentHash)` in `noBackupFilesDir`,
 *   verificando sempre sul server che la copia `n` esista ancora;
 * - serializza commit di ripristino e scrittura impronta sotto [DataWipeGuard] cosi' un wipe da remoto
 *   in volo non puo' mai essere annullato da un restore concorrente;
 * - non ripristina mai automaticamente senza conferma esplicita legata allo stesso `accountId`.
 */
internal class PampaBackupService(
  private val source: FluidWeatherBackupSource,
  private val account: PampaBackupAccountPort,
  private val http: PampaBackupHttp,
  private val stateDir: File,
  private val clock: () -> Long = System::currentTimeMillis,
  private val wipeGuard: DataWipeGuard = DataWipeGuard(),
  /**
   * Gate reattivo osservato da `SavedLocationsRepository.places`: mentre e' `true` (durante un
   * ripristino provvisorio in attesa di conferma Store o con rollback fallito), la UI gia' aperta
   * non riceve mai localita' provvisorie di un altro account.
   */
  private val provisionalRestoreGate: MutableStateFlow<Boolean>? = null,
  /**
   * Callback coordinato da `AppGraph` per combinare in OR la finestra provvisoria backup con quella
   * sync senza che una chiusura del backup possa spegnere un blocco provvisorio attivo del sync.
   */
  private val onProvisionalChanged: ((Boolean) -> Unit)? = null,
  /**
   * Completa un wipe interrotto rivalutando il marker su disco DENTRO `DataWipeGuard.mutex`
   * (tramite `wipeWithDomainMarkersIf`). [allowRetireProfileMarker] e' `true` SOLO se
   * `syncPendingRemoteWipe()` ha appena confermato lo Store per un marker `"profile"`, legato alla
   * generazione [expectedWipeGenForProfileRetire] fotografata subito dopo la conferma: se un marker
   * `"archive"` viene promosso a `"profile"` o parte un nuovo `onWiped` prima dell'acquisizione del
   * mutex, il completer NON ritira mai il marker `"profile"`.
   */
  private val onCompleteInterruptedWipe: (suspend (allowRetireProfileMarker: Boolean, expectedWipeGenForProfileRetire: Long?) -> Boolean)? = null,
  /**
   * Barriera lock-free/foglia verso lo stato di `FluidWeatherSyncService`: restituisce `false`
   * mentre e' pendente uno svuotamento di cambio account (`pendingLocalClearForSwitch`), un WAL di
   * rollback apply sync o uno switch account non ancora completato (A -> B), impedendo al backup di
   * impacchettare o caricare dati condivisi residui di A sotto l'account B.
   */
  private val isSharedPersonalStoreCleanForAccount: (String) -> Boolean = { true },
  /**
   * Versione monotona lock-free dello stato sync (`syncStore.generation` + `_syncProvisionalSequence`):
   * fotografata prima di `buildPackage()` e verificata prima di `seal()` e dentro `canSend` per
   * intercettare qualunque transizione `A -> B -> A` o apply provvisorio concorrente durante il backup.
   */
  private val storageStateVersion: () -> Long = { 0L },
  /**
   * Lega durabilmente l'ownership condivisa a `expectedAccountId` (solo su lock foglia di `WipeSafeSyncStore`,
   * senza mai acquisire `syncOpMutex`) PRIMA che un restore renda visibile qualsiasi dato: impedisce che
   * dati ripristinati per A su sidecar assente vengano poi adottati da B come dati locali pre-login!
   */
  private val ensureSharedStoreOwnerForRestore: (suspend (String) -> Boolean)? = null,
  /** Verifica lock-free/foglia che lo store condiviso sia pulitamente legato all'account atteso. */
  private val isSharedPersonalStoreOwnedBy: (String) -> Boolean = { true },
) : BackupUiController {

  private val fingerprintFile: File get() = File(stateDir, FINGERPRINT_FILE)
  private val pendingRollbackFile: File get() = File(stateDir, PENDING_ROLLBACK_FILE)
  private val wipeInProgressFile: File get() = File(stateDir, WIPE_IN_PROGRESS_FILE)
  private val serviceStartWipeState: WipeState = wipeGuard.currentWipeStateSnapshot()

  private val _startupRecoveryReady = MutableStateFlow(false)
  private val inStartupRecovery = AtomicBoolean(false)
  private val postWipeRecoveryScheduled = AtomicBoolean(false)
  /**
   * Seqlock atomico per la finestra di ripristino provvisorio:
   * - valore PARI = stato stabile (non provvisorio);
   * - valore DISPARI = ripristino provvisorio o rollback/dir-sync pendente in corso.
   * Avanzato SOLO su reali transizioni provvisorie (mai su `recoverOnStartup()` pulito).
   */
  private val _provisionalSequence = AtomicLong(0L)
  private val pendingStateDirSync = AtomicBoolean(false)
  private var startupStateDirSynced: Boolean = false

  /** Hook interno per iniettare errori di `fsync` sulla directory padre nei test di durabilita'. */
  internal var syncDirectoryAction: (File?) -> Unit = ::syncDirectoryStrictDefault

  /** Vero solo dopo aver risolto eventuali marker di wipe interrotto e WAL di ripristino provvisorio. */
  val startupRecoveryReady: StateFlow<Boolean> = _startupRecoveryReady.asStateFlow()

  /** Vero mentre `drainPendingRollback()` e' in corso dentro `backupOpMutex`. */
  fun isInStartupRecovery(): Boolean = inStartupRecovery.get()

  /** Vero mentre la finestra provvisoria e' attiva (seqlock dispari). */
  fun isStorageProvisional(): Boolean = (_provisionalSequence.get() and 1L) != 0L

  /**
   * Snapshot atomico unico del seqlock provvisorio:
   * - se `(seq and 1L) != 0L` la finestra provvisoria e' attiva;
   * - se `seqBefore` (pari) == `seqAfter`, nessuna scrittura provvisoria si e' sovrapposta alla lettura.
   */
  fun provisionalSequence(): Long = _provisionalSequence.get()

  /** Entra nella finestra provvisoria (PARI -> DISPARI): chiamare solo sotto `backupOpMutex`. */
  private fun enterProvisionalWindow() {
    val current = _provisionalSequence.get()
    if ((current and 1L) == 0L) {
      _provisionalSequence.set(current + 1L)
    }
    provisionalRestoreGate?.value = true
    onProvisionalChanged?.invoke(true)
  }

  /** Esce dalla finestra provvisoria SOLO se attiva (DISPARI -> PARI): chiamare solo sotto `backupOpMutex`. */
  private fun exitProvisionalWindowIfActive() {
    val current = _provisionalSequence.get()
    if ((current and 1L) != 0L) {
      _provisionalSequence.set(current + 1L)
    }
    provisionalRestoreGate?.value = false
    onProvisionalChanged?.invoke(false)
  }

  /**
   * Pianifica al piu' un tentativo di recovery post-`onWiped` dopo che `PampaAccountClient.wipeLocked()`
   * ha scritto `CACHE_WIPED` e rilasciato `sessionLock`. Se `drainPendingRollback()` e' gia' attivo
   * (es. ha invocato esso stesso `refresh()` -> `onWiped`) oppure un tentativo e' gia' accodato,
   * e' un no-op: impedisce qualsiasi loop di auto-risveglio fuori backoff se un altro handler
   * `onWiped` o la scrittura di `CACHE_WIPED` fallisce.
   */
  fun schedulePostWipeRecoveryIfIdle(scope: CoroutineScope) {
    if (inStartupRecovery.get()) return
    if (!postWipeRecoveryScheduled.compareAndSet(false, true)) return
    scope.launch {
      try {
        recoverOnStartup()
      } finally {
        postWipeRecoveryScheduled.set(false)
      }
    }
  }

  /**
   * Riporta `startupRecoveryReady` a `false` quando un wipe mantiene un marker pendente su disco
   * (es. wipe da remoto in attesa di `CACHE_WIPED` nello Store, o wipe locale fallito): la UI resta
   * bloccata finche' `recoverOnStartup()` non conferma e rimuove il marker.
   */
  fun markRecoveryPending() {
    _startupRecoveryReady.value = false
  }

  /**
   * Risolve all'avvio del processo qualsiasi wipe interrotto o WAL di ripristino provvisorio prima
   * che Home, widget o strumenti Aria leggano gli store. Idempotente e istantaneo se su disco non
   * ci sono residui; fallisce chiuso (`false`) se il ripristino non riesce a completarsi.
   */
  suspend fun recoverOnStartup(): Boolean = backupOpMutex.withLock {
    drainPendingRollback() != null
  }

  /**
   * Serializza `backupNow` e `restore` (gerarchia globale: `backupOpMutex -> sessionLock -> DataWipeGuard`):
   * un backup concorrente dell'account B non puo' mai leggere dati provvisori di un restore di A
   * prima che la conferma finale o il rollback sia completato. `clearLocalStateStrict()` NON acquisisce
   * questo mutex (chiamata dentro `onWiped` / `DataWipeGuard`), evitando qualsiasi deadlock.
   */
  private val backupOpMutex = Mutex()

  /**
   * Lavoro di pulizia residuo quando un rollback (in-lock o post-commit) fallisce su uno o piu'
   * domini (es. DB temporaneamente bloccato). Persistito atomicamente su disco (`fsync` + `ATOMIC_MOVE`)
   * in [pendingRollbackFile] per sopravvivere anche a un riavvio del processo; protetto da
   * [backupOpMutex]: qualsiasi successivo `backupNow` o `restore` ritenta prima la pulizia e rifiuta
   * l'operazione finche' tutti i domini sporchi di A non risultano ripuliti o svuotati da un wipe.
   */
  private data class PendingRollback(
    val observedWipeState: WipeState,
    val snapshot: FluidWeatherBackupSource.GatewaySnapshot,
    val prepared: FluidWeatherBackupSource.PreparedRestore,
    val remainingDomains: Set<WipeDomain>,
  )

  private var pendingRollback: PendingRollback? = null

  /** Scrive durabilmente il WAL (`fsync` + `ATOMIC_MOVE`) e lancia [IOException] se fallisce (chiamato dentro `DataWipeGuard`). */
  private suspend fun writeWalStrict(
    snapshot: FluidWeatherBackupSource.GatewaySnapshot,
    prepared: FluidWeatherBackupSource.PreparedRestore,
    domains: Set<WipeDomain>,
  ) {
    if (domains.isEmpty()) {
      if (!deleteWalInsideGuard()) {
        throw IOException("Impossibile eliminare il journal di rollback vuoto")
      }
      return
    }
    val json = source.encodeRollbackJournal(
      FluidWeatherBackupSource.PersistedRollbackJournal(
        remainingDomains = domains,
        snapshot = snapshot,
        prepared = prepared,
      ),
    )
    withContext(Dispatchers.IO) {
      writeAtomicDurable(pendingRollbackFile, json.toByteArray(Charsets.UTF_8))
    }
  }

  /** Registra un rollback pendente ancora dentro `DataWipeGuard.mutex` (il WAL pre-commit e' gia' su disco). */
  private suspend fun recordPendingRollbackInsideGuard(pending: PendingRollback) {
    pendingRollback = pending
    withContext(NonCancellable + Dispatchers.IO) {
      runCatching {
        val json = source.encodeRollbackJournal(
          FluidWeatherBackupSource.PersistedRollbackJournal(
            remainingDomains = pending.remainingDomains,
            snapshot = pending.snapshot,
            prepared = pending.prepared,
          ),
        )
        writeAtomicDurable(pendingRollbackFile, json.toByteArray(Charsets.UTF_8))
      }
    }
  }

  private fun syncDirectoryStrictDefault(dir: File?) {
    if (dir == null || !dir.isDirectory) {
      throw IOException("Cartella stato backup non accessibile per fsync: ${dir?.path}")
    }
    FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { channel ->
      channel.force(true)
    }
  }

  private fun syncDirectoryStrict(dir: File?) {
    try {
      syncDirectoryAction(dir)
    } catch (failure: Throwable) {
      if (dir != null && dir.path == stateDir.path) {
        pendingStateDirSync.set(true)
      }
      throw failure
    }
  }

  /**
   * Pulisce prima gli eventuali file `.tmp` di staging (mentre il WAL canonico resta ancora su disco
   * in caso di errore), poi rimuove il WAL canonico e sincronizza sempre `stateDir` su disco
   * (anche su retry quando l'unlink precedente era gia' in cache ma `fsync(stateDir)` era fallito).
   */
  private fun deleteWalOnCurrentThread(): Boolean {
    val stagingGone = runCatching {
      deleteStagingFilesStrict(listOf(PENDING_ROLLBACK_FILE))
      true
    }.getOrDefault(false)
    if (!stagingGone) return false
    val existed = pendingRollbackFile.exists()
    val mainGone = !existed || pendingRollbackFile.delete() || !pendingRollbackFile.exists()
    if (!mainGone) return false
    if (existed || pendingStateDirSync.get() || stateDir.exists()) {
      val synced = runCatching { syncDirectoryStrict(stateDir); true }.getOrDefault(false)
      if (!synced) return false
    }
    return true
  }

  /** Elimina il WAL (e relativi file temporanei `.tmp`) ancora dentro `DataWipeGuard.mutex`; restituisce `false` se resta su disco. */
  private suspend fun deleteWalInsideGuard(): Boolean = withContext(NonCancellable + Dispatchers.IO) {
    deleteWalOnCurrentThread()
  }

  private fun File.readUtf8Strict(): String =
    readBytes().decodeToString(throwOnInvalidSequence = true)

  private fun deleteStagingFilesStrict(prefixes: List<String>) {
    if (!stateDir.exists()) return
    val entries = stateDir.listFiles()
      ?: throw IOException("Impossibile elencare la cartella stato backup: ${stateDir.path}")
    var deletedAny = false
    for (file in entries) {
      val name = file.name
      if (name.endsWith(".tmp") && prefixes.any { name.startsWith("$it.") }) {
        if (!file.delete() && file.exists()) {
          throw IOException("Impossibile eliminare il file temporaneo ${file.name}")
        }
        deletedAny = true
      }
    }
    if (deletedAny) {
      syncDirectoryStrict(stateDir)
    }
  }

  private fun writeAtomicDurable(target: File, bytes: ByteArray) {
    val parent = target.parentFile
    if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
      throw IOException("Impossibile creare la cartella stato backup: ${parent.path}")
    }
    val temp = File.createTempFile("${target.name}.", ".tmp", parent)
    try {
      FileOutputStream(temp).use { out ->
        out.write(bytes)
        out.flush()
        out.fd.sync()
      }
      Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
      // Fsync della directory padre: garantisce che la voce di directory rinominata sopravviva anche a
      // perdita improvvisa di corrente prima del commit indipendente sugli store Room/DataStore.
      syncDirectoryStrict(parent)
    } finally {
      if (temp.exists()) temp.delete()
    }
  }

  /**
   * Legge la modalita' del marker di wipe in corso DENTRO `DataWipeGuard.mutex`:
   * - `null` se il marker non esiste;
   * - `false` se il marker e' esattamente i byte UTF-8 `"archive"` (senza spazi/padding);
   * - `true` se il marker e' `"profile"` oppure corrotto/padding/illeggibile/UTF-8 invalido (fail-closed).
   */
  fun readWipeMarkerModeInsideGuard(): Boolean? {
    if (!wipeInProgressFile.exists()) return null
    val raw = runCatching { wipeInProgressFile.readUtf8Strict() }.getOrElse { "" }
    return raw != WIPE_MARKER_ARCHIVE
  }

  /**
   * Segna durabilmente su disco (`fsync` + `ATOMIC_MOVE` + `fsync` directory padre) l'inizio di un
   * wipe dentro `DataWipeGuard` PRIMA di svuotare qualsiasi store e restituisce la modalita'
   * effettiva (`includeProfile`): se era gia' presente un marker `"profile"` (o corrotto), promuove
   * in modo irreversibile anche un wipe locale a profilo completo.
   */
  fun beginWipeMarkerStrict(includeProfile: Boolean): Boolean {
    val existingProfile = readWipeMarkerModeInsideGuard()
    val effectiveProfile = includeProfile || (existingProfile == true)
    val mode = if (effectiveProfile) WIPE_MARKER_PROFILE else WIPE_MARKER_ARCHIVE
    writeAtomicDurable(wipeInProgressFile, mode.toByteArray(Charsets.UTF_8))
    return effectiveProfile
  }

  /** Rimuove il marker durevole SOLO quando il wipe (inclusa la potatura WAL) e' riuscito senza errori. */
  fun finishWipeMarkerStrict() {
    deleteStagingFilesStrict(listOf(WIPE_IN_PROGRESS_FILE))
    val existed = wipeInProgressFile.exists()
    if (existed && !wipeInProgressFile.delete() && wipeInProgressFile.exists()) {
      throw IOException("Impossibile eliminare il marker di wipe in corso")
    }
    if (existed || pendingStateDirSync.get() || stateDir.exists()) {
      syncDirectoryStrict(stateDir)
    }
  }

  /**
   * Risolve eventuali wipe interrotti e WAL pendenti e restituisce la fotografia [WipeState]
   * catturata DENTRO la STESSA acquisizione di `DataWipeGuard.mutex` in cui sono state provate
   * l'assenza del marker di wipe e la pulizia completa del WAL (zero finestre di race prima di
   * `backupNow`/`restore`). Restituisce `null` (fail-closed) se qualcosa resta irrisolto.
   */
  private suspend fun drainPendingRollback(): WipeState? = withContext(NonCancellable) {
    fun failClosed(): WipeState? {
      _startupRecoveryReady.value = false
      enterProvisionalWindow()
      return null
    }
    inStartupRecovery.set(true)
    try {
      // 1. Se esiste un marker di wipe interrotto:
      //    - se e' di profilo, sincronizza prima lo Store (`syncPendingRemoteWipe`) cosi' l'eventuale
      //      `remoteExitAt` pendente completa `onWiped` e persiste `CACHE_WIPED` PRIMA che la UI si
      //      apra e l'utente possa aggiungere nuovi luoghi che un refresh tardivo cancellerebbe;
      //    - se e' `"archive"`, `profileStoreSynced` resta `false`: se nel mezzo `onWiped` promuove
      //      il marker a `"profile"` prima dell'acquisizione di `DataWipeGuard.mutex`, il completer
      //      NON ha il permesso di ritirare il marker `"profile"` (zero TOCTOU).
      val markerModeBefore = withContext(Dispatchers.IO) {
        if (!wipeInProgressFile.exists()) null else readWipeMarkerModeInsideGuard()
      }
      if (markerModeBefore != null) {
        var allowRetireProfile = false
        var stableGenForProfileRetire: Long? = null
        if (markerModeBefore) {
          // Per ritirare un marker `"profile"` esigiamo che `wipeGuard.generation()` resti IDENTICA
          // prima e dopo una chiamata completa `syncPendingRemoteWipe()` (e ancora identica sotto
          // `DataWipeGuard.mutex` nel completer): se il primo `syncPendingRemoteWipe()` ha eseguito
          // `onWiped` #1, richiede una conferma stabile successiva; se un wipe #2 si infila prima,
          // durante o dopo la conferma, la generazione cambia e il marker #2 NON viene mai ritirato.
          suspend fun attemptStableStoreSync(): Pair<Boolean, Long?> {
            val genBefore = wipeGuard.generation()
            val synced = try {
              account.syncPendingRemoteWipe()
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Throwable) {
              false
            }
            val genAfter = wipeGuard.generation()
            return if (synced && genBefore == genAfter) {
              true to genBefore
            } else {
              false to null
            }
          }
          val firstGenBefore = wipeGuard.generation()
          val firstSynced = try {
            account.syncPendingRemoteWipe()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Throwable) {
            false
          }
          val firstGenAfter = wipeGuard.generation()
          if (firstSynced) {
            if (firstGenBefore == firstGenAfter) {
              allowRetireProfile = true
              stableGenForProfileRetire = firstGenBefore
            } else {
              val (reconfirmed, stableGen) = attemptStableStoreSync()
              allowRetireProfile = reconfirmed
              stableGenForProfileRetire = stableGen
            }
          }
        }
        val completer = onCompleteInterruptedWipe ?: return@withContext failClosed()
        try {
          completer(allowRetireProfile, stableGenForProfileRetire)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Throwable) {
          return@withContext failClosed()
        }
        if (markerModeBefore && !allowRetireProfile) {
          return@withContext failClosed()
        }
      }

      // 2. Tutto il controllo di `wipeInProgressFile`, `pendingRollback`, `pendingRollbackFile`,
      //    file `.tmp`, `pendingStateDirSync` e la cattura di `currentState` avvengono nella STESSA
      //    sezione critica di `DataWipeGuard.mutex`: ogni uscita di errore passa da `failClosed()`.
      wipeGuard.withWipeState { currentState ->
        val stillWipeMarker = withContext(Dispatchers.IO) { wipeInProgressFile.exists() }
        if (stillWipeMarker) return@withWipeState failClosed()
        var active = pendingRollback
        if (active == null) {
          val diskLoaded = withContext(Dispatchers.IO) {
            if (!pendingRollbackFile.exists()) {
              null
            } else {
              // Fail-closed con decodifica UTF-8 stretta: nessun byte malformato viene sostituito con U+FFFD.
              runCatching {
                source.decodeRollbackJournal(pendingRollbackFile.readUtf8Strict())
              }
            }
          }
          if (diskLoaded != null) {
            val journal = diskLoaded.getOrElse { return@withWipeState failClosed() }
            active = PendingRollback(
              observedWipeState = serviceStartWipeState,
              snapshot = journal.snapshot,
              prepared = journal.prepared,
              remainingDomains = journal.remainingDomains,
            )
            pendingRollback = active
          }
        }
        val pending = active
        if (pending != null) {
          val stillRelevant = pending.remainingDomains.intersect(
            pending.observedWipeState.unClearedDomainsComparedTo(currentState),
          )
          val stillFailed = if (stillRelevant.isEmpty()) {
            emptySet()
          } else {
            source.rollbackPreservingConcurrentAdditions(
              snapshot = pending.snapshot,
              prepared = pending.prepared,
              domainsToRollback = stillRelevant,
            )
          }
          if (stillFailed.isEmpty()) {
            val dbSynced = try {
              source.syncStorageStrict()
              true
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Throwable) {
              false
            }
            val fileCleared = dbSynced && deleteWalInsideGuard()
            if (!fileCleared) {
              pendingRollback = pending.copy(remainingDomains = emptySet())
              return@withWipeState failClosed()
            }
            pendingRollback = null
          } else {
            val updated = pending.copy(remainingDomains = stillFailed)
            recordPendingRollbackInsideGuard(updated)
            return@withWipeState failClosed()
          }
        }
        // Rimuove eventuali file `.tmp` di staging rimasti da un arresto brusco prima della rename atomica.
        val stagingClean = withContext(Dispatchers.IO) {
          runCatching {
            deleteStagingFilesStrict(ALL_STAGING_PREFIXES)
            true
          }.getOrDefault(false)
        }
        if (!stagingClean) return@withWipeState failClosed()
        // Sincronizza sempre `stateDir` almeno una volta a processo freddo (se esiste) e dopo
        // qualsiasi errore precedente di `syncDirectoryStrict(stateDir)` (inclusi unlink WAL e
        // `finishWipeMarkerStrict()`): su `pendingStateDirSync == true` NON salta mai l'`fsync`
        // neppure se `!stateDir.isDirectory`, restando fail-closed finche' `force(true)` non riesce.
        val mustSyncStateDir = pendingStateDirSync.get() || (!startupStateDirSynced && stateDir.exists())
        if (mustSyncStateDir) {
          val dirSynced = withContext(Dispatchers.IO) {
            runCatching {
              syncDirectoryStrict(stateDir)
              true
            }.getOrDefault(false)
          }
          if (!dirSynced) return@withWipeState failClosed()
          pendingStateDirSync.set(false)
        }
        startupStateDirSynced = true
        exitProvisionalWindowIfActive()
        _startupRecoveryReady.value = true
        currentState
      }
    } finally {
      inStartupRecovery.set(false)
    }
  }

  private data class StoredFingerprint(
    val accountId: String,
    val epoch: Int,
    val n: Long,
    val contentHash: String,
    val blobSha256: String,
  ) {
    fun encode(): String = "$accountId|$epoch|$n|$contentHash|$blobSha256"

    companion object {
      fun decode(raw: String?): StoredFingerprint? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split('|')
        if (parts.size != 5) return null
        val accountId = parts[0].takeIf { it.isNotBlank() } ?: return null
        val epoch = parts[1].toIntOrNull() ?: return null
        val n = parts[2].toLongOrNull() ?: return null
        val hash = parts[3].takeIf { it.isNotBlank() } ?: return null
        val blobSha = parts[4].takeIf { it.isNotBlank() } ?: return null
        return StoredFingerprint(accountId, epoch, n, hash, blobSha)
      }
    }
  }

  private enum class WalFinalizeOutcome {
    Deleted,
    DeleteFailed,
    DirSyncFailed,
    SessionChangedBeforeUnlink,
  }

  private sealed interface RestoreCommitResult {
    data class Applied(val rollbackSnapshot: FluidWeatherBackupSource.GatewaySnapshot) : RestoreCommitResult
    data object SignedOut : RestoreCommitResult
    data object AccountChanged : RestoreCommitResult
  }

  private class RestoreSessionChangedException(val signedOut: Boolean) : Exception()

  override suspend fun loadStatus(): BackupUiStatus {
    val accountId = when (val state = safeAccountState()) {
      AccountState.NoStore -> return BackupUiStatus.NoStore
      is AccountState.StoreTooOld -> return BackupUiStatus.StoreTooOld
      AccountState.SignedOut -> return BackupUiStatus.SignedOut
      is AccountState.SignedIn -> state.profile.id.takeIf { it.isNotBlank() } ?: return BackupUiStatus.Unavailable
    }
    when (safeBackupKeys()) {
      is AppKeyResult.Ok -> Unit
      AppKeyResult.NoE2e -> return BackupUiStatus.NoE2e
      AppKeyResult.Locked, AppKeyResult.NeedsDoor -> return BackupUiStatus.Locked
      AppKeyResult.SignedOut -> return BackupUiStatus.SignedOut
      AppKeyResult.NoStore -> return BackupUiStatus.NoStore
      AppKeyResult.NotAllowed, null -> return BackupUiStatus.Unavailable
    }
    val token = when (val t = account.backupToken()) {
      is TokenResult.Ok -> t.token
      TokenResult.Offline -> return BackupUiStatus.Offline
      TokenResult.SignedOut -> return BackupUiStatus.SignedOut
      TokenResult.NotAllowed, TokenResult.Disconnected, is TokenResult.Unavailable -> return BackupUiStatus.Unavailable
    }
    if (PampaAccountSyncRelay.jwtSubjectOrNull(token) != accountId) {
      return BackupUiStatus.Unavailable
    }
    val list = try {
      fetchBackupList(token)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: IOException) {
      return BackupUiStatus.Offline
    } catch (_: Exception) {
      return BackupUiStatus.Unavailable
    }
    return BackupUiStatus.Available(accountId = accountId, latest = list.firstOrNull(), count = list.size)
  }

  override suspend fun backupNow(expectedAccountId: String?): BackupActionResult =
    backupOpMutex.withLock { backupNowLocked(expectedAccountId) }

  private suspend fun backupNowLocked(expectedAccountId: String?): BackupActionResult {
    val observedWipeState = drainPendingRollback() ?: return BackupActionResult.Failed
    if (expectedAccountId != null && expectedAccountId.isBlank()) return BackupActionResult.Failed
    val observedWipeGen = observedWipeState.archive
    val accountId = when (val state = safeAccountState()) {
      is AccountState.SignedIn -> state.profile.id.takeIf { it.isNotBlank() } ?: return BackupActionResult.Failed
      AccountState.SignedOut -> return BackupActionResult.SignedOut
      AccountState.NoStore, is AccountState.StoreTooOld -> return BackupActionResult.Failed
    }
    if (expectedAccountId != null && accountId != expectedAccountId) return BackupActionResult.Failed
    val observedSyncVersion = storageStateVersion()
    if (!isSharedPersonalStoreCleanForAccount(accountId)) return BackupActionResult.Failed
    val keys = when (val k = safeBackupKeys()) {
      is AppKeyResult.Ok -> k
      AppKeyResult.NoE2e -> return BackupActionResult.NoE2e
      AppKeyResult.Locked -> return BackupActionResult.Locked
      AppKeyResult.NeedsDoor -> return BackupActionResult.NeedsDoor
      AppKeyResult.SignedOut -> return BackupActionResult.SignedOut
      AppKeyResult.NoStore, AppKeyResult.NotAllowed, null -> return BackupActionResult.Failed
    }
    val pkg = try {
      source.buildPackage(createdAtMillis = clock())
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return BackupActionResult.Failed
    }
    if (storageStateVersion() != observedSyncVersion || !isSharedPersonalStoreCleanForAccount(accountId)) {
      return BackupActionResult.Failed
    }
    val contentHash = PampaBase64.encode(PampaBackupFormat.fingerprint(pkg))

    val token = when (val t = account.backupToken()) {
      is TokenResult.Ok -> t.token
      TokenResult.Offline -> return BackupActionResult.Offline
      TokenResult.SignedOut -> return BackupActionResult.SignedOut
      TokenResult.NotAllowed, TokenResult.Disconnected, is TokenResult.Unavailable -> return BackupActionResult.Failed
    }
    // Verifica stretta e fail-closed del claim JWT `sub == accountId` PRIMA del GET (protegge anche
    // contro transizioni volontarie A -> B -> A che non incrementano `wipeGeneration`!).
    if (PampaAccountSyncRelay.jwtSubjectOrNull(token) != accountId) {
      return BackupActionResult.Failed
    }

    return try {
      val existing = fetchBackupList(token)
      val last = withContext(Dispatchers.IO) {
        if (fingerprintFile.exists()) {
          StoredFingerprint.decode(runCatching { fingerprintFile.readText() }.getOrNull())
        } else {
          null
        }
      }
      // «Gia' aggiornato» solo se la copia piu' recente sul server e' esattamente `last.n` nella
      // stessa epoca E il suo blob ha lo stesso SHA-256 (impedisce falsi Unchanged quando un altro
      // dispositivo cancella e riutilizza lo stesso numero di slot `n`).
      val latestRemote = existing.firstOrNull()
      if (last != null &&
        last.accountId == accountId &&
        last.epoch == keys.current &&
        last.contentHash == contentHash &&
        latestRemote != null &&
        latestRemote.n == last.n &&
        latestRemote.epoch == keys.current
      ) {
        val remoteBlob = http.get(
          path = "/v1/backups/${last.n}",
          token = token,
          accept = "application/octet-stream",
          maxBytes = PampaBackupFormat.MAX_BYTES,
        )
        if (remoteBlob.status in 200..299 && sha256Base64(remoteBlob.body) == last.blobSha256) {
          if (wipeGuard.snapshotGeneration() != observedWipeGen || storageStateVersion() != observedSyncVersion) {
            return if (account.currentCachedState() == AccountState.SignedOut) {
              BackupActionResult.SignedOut
            } else {
              BackupActionResult.Failed
            }
          }
          return BackupActionResult.Unchanged
        }
      }
      val stillSameAccount = when (val current = safeAccountState()) {
        is AccountState.SignedIn -> current.profile.id == accountId
        AccountState.SignedOut -> return BackupActionResult.SignedOut
        AccountState.NoStore, is AccountState.StoreTooOld -> false
      }
      if (!stillSameAccount) return BackupActionResult.Failed
      // Conferma crittografica live con lo Store (`appKey` non usa mai cache): impedisce che un
      // `PampaAccount.refresh()` inconclusivo (`unavailable`) confermi l'account sbagliato.
      val liveKeysBeforePut = when (val k = account.backupKeys()) {
        is AppKeyResult.Ok -> k.current == keys.current && MessageDigest.isEqual(k.currentKey, keys.currentKey)
        AppKeyResult.SignedOut -> return BackupActionResult.SignedOut
        else -> false
      }
      if (!liveKeysBeforePut) return BackupActionResult.Failed
      // Riacquisisce un token fresco legato alla sessione appena confermata (impedisce di riusare un
      // token precedente dopo una transizione A -> B -> A durante il `GET /v1/backups`), e ricontrolla
      // subito stato + chiavi live + generazione wipe prima di cifrare o inviare il PUT.
      val putToken = when (val t = account.backupToken()) {
        is TokenResult.Ok -> t.token
        TokenResult.Offline -> return BackupActionResult.Offline
        TokenResult.SignedOut -> return BackupActionResult.SignedOut
        TokenResult.NotAllowed, TokenResult.Disconnected, is TokenResult.Unavailable -> return BackupActionResult.Failed
      }
      // Impedisce di usare mai un bearer token di B (o un token opaco non legato) con ciphertext di A!
      if (PampaAccountSyncRelay.jwtSubjectOrNull(putToken) != accountId) {
        return BackupActionResult.Failed
      }
      val stillSameAfterToken = when (val current = safeAccountState()) {
        is AccountState.SignedIn -> current.profile.id == accountId
        AccountState.SignedOut -> return BackupActionResult.SignedOut
        AccountState.NoStore, is AccountState.StoreTooOld -> false
      }
      if (!stillSameAfterToken) return BackupActionResult.Failed
      val liveKeysAfterToken = when (val k = account.backupKeys()) {
        is AppKeyResult.Ok -> k.current == keys.current && MessageDigest.isEqual(k.currentKey, keys.currentKey)
        AppKeyResult.SignedOut -> return BackupActionResult.SignedOut
        else -> false
      }
      if (!liveKeysAfterToken) return BackupActionResult.Failed
      // Controlla `wipeGuard.snapshotGeneration()` DOPO `safeAccountState()` (e mai dentro `wipeGuard`):
      // un wipe locale («Elimina tutto», stesso account ancora connesso) scattato durante `safeAccountState()`
      // blocca l'upload prima di cifrare o inviare `PUT` con dati ormai cancellati.
      if (wipeGuard.snapshotGeneration() != observedWipeGen) {
        return if (account.currentCachedState() == AccountState.SignedOut) {
          BackupActionResult.SignedOut
        } else {
          BackupActionResult.Failed
        }
      }

      val nextN = (existing.maxOfOrNull { it.n } ?: 0L) + 1L
      if (!isSharedPersonalStoreCleanForAccount(accountId) || storageStateVersion() != observedSyncVersion) {
        return BackupActionResult.Failed
      }
      val blob = PampaBackupFormat.seal(pkg, keys.currentKey, keys.current, accountId, nextN)
      val blobSha256 = sha256Base64(blob)
      if (wipeGuard.snapshotGeneration() != observedWipeGen || storageStateVersion() != observedSyncVersion) {
        return if (account.currentCachedState() == AccountState.SignedOut) {
          BackupActionResult.SignedOut
        } else {
          BackupActionResult.Failed
        }
      }
      val cachedBeforePut = account.currentCachedState()
      if (cachedBeforePut !is AccountState.SignedIn || cachedBeforePut.profile.id != accountId) {
        return if (cachedBeforePut == AccountState.SignedOut) BackupActionResult.SignedOut else BackupActionResult.Failed
      }
      val resp = try {
        coroutineScope {
          val abortedByWipe = AtomicBoolean(false)
          val putDeferred = async {
            http.put(
              path = "/v1/backups/$nextN",
              token = putToken,
              epoch = keys.current,
              bytes = blob,
              canSend = {
                wipeGuard.snapshotGeneration() == observedWipeGen &&
                  storageStateVersion() == observedSyncVersion &&
                  !wipeInProgressFile.exists() &&
                  isSharedPersonalStoreCleanForAccount(accountId) &&
                  (account.currentCachedState() as? AccountState.SignedIn)?.profile?.id == accountId
              },
            )
          }
          val wipeWatcher = launch {
            wipeGuard.generationFlow.first { it != observedWipeGen }
            abortedByWipe.set(true)
            putDeferred.cancel(CancellationException("Backup upload aborted by data wipe"))
          }
          try {
            putDeferred.await()
          } catch (cancelled: CancellationException) {
            if ((abortedByWipe.get() || wipeGuard.generation() != observedWipeGen) && currentCoroutineContext().isActive) {
              throw BackupUploadAbortedException()
            }
            throw cancelled
          } finally {
            wipeWatcher.cancel()
          }
        }
      } catch (_: BackupUploadAbortedException) {
        return if (account.currentCachedState() == AccountState.SignedOut) {
          BackupActionResult.SignedOut
        } else {
          BackupActionResult.Failed
        }
      } catch (io: IOException) {
        if (wipeGuard.generation() != observedWipeGen) {
          return if (account.currentCachedState() == AccountState.SignedOut) {
            BackupActionResult.SignedOut
          } else {
            BackupActionResult.Failed
          }
        }
        throw io
      }
      when {
        resp.status in 200..299 -> {
          // Ricontrolla lo stato fresco FUORI da DataWipeGuard (evita deadlock AB-BA con PampaAccountClient).
          val freshAccount = safeAccountState()
          val sameFreshAccount = freshAccount is AccountState.SignedIn && freshAccount.profile.id == accountId
          val stored = StoredFingerprint(accountId, keys.current, nextN, contentHash, blobSha256)
          val recorded = wipeGuard.writeIfUnchanged(observedWipeGen) {
            val cached = account.currentCachedState()
            if (sameFreshAccount &&
              storageStateVersion() == observedSyncVersion &&
              cached is AccountState.SignedIn &&
              cached.profile.id == accountId
            ) {
              writeFingerprintBestEffort(stored)
              val cachedAfter = account.currentCachedState()
              if (cachedAfter !is AccountState.SignedIn ||
                cachedAfter.profile.id != accountId ||
                storageStateVersion() != observedSyncVersion
              ) {
                withContext(Dispatchers.IO) { runCatching { fingerprintFile.delete() } }
              }
            }
            true
          }
          if (recorded == null) {
            if (freshAccount == AccountState.SignedOut || account.currentCachedState() == AccountState.SignedOut) {
              BackupActionResult.SignedOut
            } else {
              BackupActionResult.Failed
            }
          } else {
            BackupActionResult.Uploaded(nextN)
          }
        }
        resp.status >= 500 -> BackupActionResult.Offline
        else -> BackupActionResult.Failed
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: IOException) {
      BackupActionResult.Offline
    } catch (_: Exception) {
      BackupActionResult.Failed
    }
  }

  override suspend fun restore(expectedAccountId: String, backup: BackupInfo): BackupActionResult =
    backupOpMutex.withLock { restoreLocked(expectedAccountId, backup) }

  private suspend fun restoreLocked(expectedAccountId: String, backup: BackupInfo): BackupActionResult {
    val observedWipeState = drainPendingRollback() ?: return BackupActionResult.Failed
    if (expectedAccountId.isBlank()) return BackupActionResult.Failed
    val observedWipeGen = observedWipeState.archive
    val accountId = when (val state = safeAccountState()) {
      is AccountState.SignedIn -> state.profile.id.takeIf { it.isNotBlank() } ?: return BackupActionResult.Failed
      AccountState.SignedOut -> return BackupActionResult.SignedOut
      AccountState.NoStore, is AccountState.StoreTooOld -> return BackupActionResult.Failed
    }
    if (accountId != expectedAccountId) return BackupActionResult.Failed
    val keys = when (val k = safeBackupKeys()) {
      is AppKeyResult.Ok -> k
      AppKeyResult.NoE2e -> return BackupActionResult.NoE2e
      AppKeyResult.Locked -> return BackupActionResult.Locked
      AppKeyResult.NeedsDoor -> return BackupActionResult.NeedsDoor
      AppKeyResult.SignedOut -> return BackupActionResult.SignedOut
      AppKeyResult.NoStore, AppKeyResult.NotAllowed, null -> return BackupActionResult.Failed
    }
    if (backup.size > PampaBackupFormat.MAX_BYTES) return BackupActionResult.Failed
    val token = when (val t = account.backupToken()) {
      is TokenResult.Ok -> t.token
      TokenResult.Offline -> return BackupActionResult.Offline
      TokenResult.SignedOut -> return BackupActionResult.SignedOut
      TokenResult.NotAllowed, TokenResult.Disconnected, is TokenResult.Unavailable -> return BackupActionResult.Failed
    }
    if (PampaAccountSyncRelay.jwtSubjectOrNull(token) != accountId) {
      return BackupActionResult.Failed
    }

    return try {
      val resp = try {
        http.get(
          path = "/v1/backups/${backup.n}",
          token = token,
          accept = "application/octet-stream",
          maxBytes = PampaBackupFormat.MAX_BYTES,
        )
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: IOException) {
        return BackupActionResult.Offline
      }
      if (resp.status !in 200..299) {
        return if (resp.status >= 500) BackupActionResult.Offline else BackupActionResult.Failed
      }
      // Decifra e valida fuori dal mutex di DataWipeGuard per non bloccare mai un wipe sulla rete/crypto.
      // Lega esplicitamente la conferma live all'epoca scritta nell'header del blob (`epochOf`), non solo
      // a `backup.epoch` dell'elenco: se differiscono, la verifica post-commit controlla la chiave reale!
      val blobEpoch = PampaBackupFormat.epochOf(resp.body)
      val decryptionKey = keys.keys[blobEpoch] ?: return BackupActionResult.Failed
      val pkg = source.open(
        blob = resp.body,
        keyFor = { epoch -> if (epoch == blobEpoch) decryptionKey else null },
        accountId = accountId,
        n = backup.n,
      )
      val prepared = source.prepareRestore(pkg)
      // Ricontrolla la sessione attiva FUORI da DataWipeGuard (niente deadlock con PampaAccountClient):
      // un'uscita volontaria o cambio account A -> B non avanza wipeGuard e non deve mai scrivere dati di A su B.
      when (val current = safeAccountState()) {
        is AccountState.SignedIn -> if (current.profile.id != expectedAccountId) return BackupActionResult.Failed
        AccountState.SignedOut -> return BackupActionResult.SignedOut
        AccountState.NoStore, is AccountState.StoreTooOld -> return BackupActionResult.Failed
      }
      // Lega durabilmente l'ownership dello store condiviso a `expectedAccountId` PRIMA che qualsiasi
      // riga ripristinata possa essere scritta o resa visibile (impedisce che B adotti dati di A!).
      if (ensureSharedStoreOwnerForRestore != null) {
        val boundOk = try {
          ensureSharedStoreOwnerForRestore.invoke(expectedAccountId)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Throwable) {
          false
        }
        if (!boundOk) return BackupActionResult.Failed
      }
      val observedSyncVersion = storageStateVersion()
      if (!isSharedPersonalStoreOwnedBy(expectedAccountId)) return BackupActionResult.Failed
      val serverHash = PampaBase64.encode(PampaBackupFormat.fingerprint(pkg))
      val blobSha256 = sha256Base64(resp.body)
      fun assertCachedSessionStill(expected: String) {
        when (val cached = account.currentCachedState()) {
          is AccountState.SignedIn -> if (cached.profile.id != expected) {
            throw RestoreSessionChangedException(signedOut = false)
          }
          AccountState.SignedOut -> throw RestoreSessionChangedException(signedOut = true)
          AccountState.NoStore, is AccountState.StoreTooOld -> throw RestoreSessionChangedException(signedOut = false)
        }
        if (!isSharedPersonalStoreOwnedBy(expected) || storageStateVersion() != observedSyncVersion) {
          throw RestoreSessionChangedException(signedOut = false)
        }
      }
      // Attiva la finestra provvisoria PRIMA della prima mutazione Room: seqlock atomico ODD +
      // `provisionalRestoreGate = true`, cosi' Home, ReportScreen e tool Aria non osservano mai
      // dati provvisori di A durante la finestra fra commit e conferma finale dello Store.
      enterProvisionalWindow()
      var commitApplied = false
      var restoreFinalizedCleanly = false
      val restoreResult = try {
        // Commit atomico sotto DataWipeGuard con Write-Ahead Journal (WAL) persistito PRIMA di ogni
        // mutazione (e aggiornato/rimosso SEMPRE dentro DataWipeGuard.mutex -> zero race col wipe).
        val commitResult = wipeGuard.writeIfUnchanged(observedWipeGen) {
          try {
            assertCachedSessionStill(expectedAccountId)
            val rollbackSnapshot = source.applyPreparedRestore(
              prepared = prepared,
              persistWal = { walSnapshot, walDomains ->
                writeWalStrict(walSnapshot, prepared, walDomains)
              },
              onRollbackOutcome = { currentSnapshot, failedDomains ->
                if (failedDomains.isEmpty()) {
                  val dbSynced = runCatching { source.syncStorageStrict(); true }.getOrDefault(false)
                  val cleared = dbSynced && deleteWalInsideGuard()
                  if (cleared) {
                    pendingRollback = null
                  } else {
                    pendingRollback = PendingRollback(observedWipeState, currentSnapshot, prepared, emptySet())
                    _startupRecoveryReady.value = false
                  }
                } else {
                  recordPendingRollbackInsideGuard(
                    PendingRollback(
                      observedWipeState = observedWipeState,
                      snapshot = currentSnapshot,
                      prepared = prepared,
                      remainingDomains = failedDomains,
                    ),
                  )
                  _startupRecoveryReady.value = false
                }
              },
            ) {
              assertCachedSessionStill(expectedAccountId)
            }
            RestoreCommitResult.Applied(rollbackSnapshot)
          } catch (changed: RestoreSessionChangedException) {
            if (changed.signedOut) RestoreCommitResult.SignedOut else RestoreCommitResult.AccountChanged
          }
        }
        val applied = when (commitResult) {
          is RestoreCommitResult.Applied -> commitResult
          RestoreCommitResult.SignedOut, null -> return BackupActionResult.SignedOut
          RestoreCommitResult.AccountChanged -> return BackupActionResult.Failed
        }
        commitApplied = true
        // Conferma finale fresca FUORI da DataWipeGuard e sotto NonCancellable: anche se la UI viene
        // chiusa (`CancellationException`) subito dopo il commit, completa la verifica sullo Store e
        // annulla il ripristino per-dominio se l'account e' cambiato o uscito.
        val postCommitResult = withContext(NonCancellable) {
          suspend fun rollbackInsideLock(currentState: WipeState) {
            val unClearedDomains = observedWipeState.unClearedDomainsComparedTo(currentState)
            val activeWipeMarker = withContext(NonCancellable + Dispatchers.IO) { wipeInProgressFile.exists() }
            if (activeWipeMarker && unClearedDomains.isNotEmpty()) {
              // Un wipe e' rimasto incompleto (es. checkpoint SQLite fallito -> domini Room non marcati):
              // NON eseguire rollback su domini non marcati (resusciterebbe localita' gia' cancellate!)
              // e NON eliminare il WAL. Differisce tutto a `recoverOnStartup()`, che completa il wipe
              // e il checkpoint SQLite prima di drenare il WAL.
              pendingRollback = PendingRollback(
                observedWipeState = observedWipeState,
                snapshot = applied.rollbackSnapshot,
                prepared = prepared,
                remainingDomains = unClearedDomains,
              )
              _startupRecoveryReady.value = false
              withContext(Dispatchers.IO) { runCatching { fingerprintFile.delete() } }
              return
            }
            val failedDomains = if (unClearedDomains.isNotEmpty()) {
              source.rollbackPreservingConcurrentAdditions(
                snapshot = applied.rollbackSnapshot,
                prepared = prepared,
                domainsToRollback = unClearedDomains,
              )
            } else {
              emptySet()
            }
            if (failedDomains.isEmpty()) {
              val dbSynced = runCatching { source.syncStorageStrict(); true }.getOrDefault(false)
              val cleared = dbSynced && deleteWalInsideGuard()
              if (cleared) {
                pendingRollback = null
                restoreFinalizedCleanly = true
              } else {
                pendingRollback = PendingRollback(observedWipeState, applied.rollbackSnapshot, prepared, emptySet())
                _startupRecoveryReady.value = false
              }
            } else {
              recordPendingRollbackInsideGuard(
                PendingRollback(
                  observedWipeState = observedWipeState,
                  snapshot = applied.rollbackSnapshot,
                  prepared = prepared,
                  remainingDomains = failedDomains,
                ),
              )
              _startupRecoveryReady.value = false
            }
            withContext(Dispatchers.IO) { runCatching { fingerprintFile.delete() } }
          }
          fun mismatchResult(state: AccountState): BackupActionResult =
            if (state == AccountState.SignedOut) BackupActionResult.SignedOut else BackupActionResult.Failed

          val finalAccount = safeAccountState()
          val finalStillSame = finalAccount is AccountState.SignedIn && finalAccount.profile.id == expectedAccountId
          // Conferma crittografica LIVE via `safeBackupKeys()` sull'epoca esatta dell'header del blob (`blobEpoch`).
          val finalLiveKeyResult = if (finalStillSame) safeBackupKeys() else null
          val finalKeysConfirmed = finalLiveKeyResult is AppKeyResult.Ok &&
            finalLiveKeyResult.keys[blobEpoch]?.let { MessageDigest.isEqual(it, decryptionKey) } == true
          val finalOwnerConfirmed = isSharedPersonalStoreOwnedBy(expectedAccountId) &&
            storageStateVersion() == observedSyncVersion
          if (!finalStillSame || !finalKeysConfirmed || !finalOwnerConfirmed) {
            wipeGuard.withWipeState { currentState ->
              rollbackInsideLock(currentState)
            }
            return@withContext if (finalAccount == AccountState.SignedOut || finalLiveKeyResult == AppKeyResult.SignedOut) {
              BackupActionResult.SignedOut
            } else {
              BackupActionResult.Failed
            }
          }
          wipeGuard.withWipeState { currentState ->
            if (observedWipeState.allDomainsClearedIn(currentState)) {
              if (deleteWalInsideGuard()) {
                pendingRollback = null
                restoreFinalizedCleanly = true
              } else {
                pendingRollback = PendingRollback(observedWipeState, applied.rollbackSnapshot, prepared, emptySet())
                _startupRecoveryReady.value = false
              }
              return@withWipeState BackupActionResult.SignedOut
            }
            val activeWipeMarker = withContext(NonCancellable + Dispatchers.IO) { wipeInProgressFile.exists() }
            if (activeWipeMarker) {
              // Wipe incompleto su disco (es. checkpoint SQLite fallito): non finalizza `Restored`
              // e differisce rollback/WAL a `recoverOnStartup()`.
              rollbackInsideLock(currentState)
              return@withWipeState BackupActionResult.Failed
            }
            val cachedStart = account.currentCachedState()
            if (cachedStart !is AccountState.SignedIn || cachedStart.profile.id != expectedAccountId) {
              rollbackInsideLock(currentState)
              return@withWipeState mismatchResult(cachedStart)
            }
            val candidateFingerprint = if (currentState.archive == observedWipeGen) {
              computePostRestoreFingerprintOrNull(
                accountId = accountId,
                backup = backup.copy(epoch = blobEpoch),
                currentEpoch = keys.current,
                serverHash = serverHash,
                blobSha256 = blobSha256,
              )
            } else {
              null
            }
            val cachedBeforeDisk = account.currentCachedState()
            if (cachedBeforeDisk !is AccountState.SignedIn || cachedBeforeDisk.profile.id != expectedAccountId) {
              rollbackInsideLock(currentState)
              return@withWipeState mismatchResult(cachedBeforeDisk)
            }
            if (candidateFingerprint != null) {
              writeFingerprintBestEffort(candidateFingerprint)
            } else {
              withContext(Dispatchers.IO) { runCatching { fingerprintFile.delete() } }
            }
            val cachedAfterDisk = account.currentCachedState()
            if (cachedAfterDisk !is AccountState.SignedIn || cachedAfterDisk.profile.id != expectedAccountId) {
              rollbackInsideLock(currentState)
              return@withWipeState mismatchResult(cachedAfterDisk)
            }
            // Barriera di durabilita' Room prima di ritirare il WAL di ripristino.
            val dbDurable = try {
              source.syncStorageStrict()
              true
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Throwable) {
              false
            }
            if (!dbDurable) {
              rollbackInsideLock(currentState)
              return@withWipeState BackupActionResult.Failed
            }
            // Punto di linearizzazione atomico del commit confermato per `expectedAccountId`:
            // 1. rimuove prima gli eventuali `.tmp` di staging (WAL canonico ancora intatto su errore);
            // 2. ricontrolla la sessione in cache sullo stesso thread IO senza sospensioni subito prima
            //    della singola syscall `Files.deleteIfExists` (nessuna `exists()` intermedia);
            // 3. una volta completato `deleteIfExists` (con Room gia' sincronizzato via `syncStorageStrict()`
            //    e sessione/chiavi confermate live con lo Store), il ripristino di `expectedAccountId`
            //    e' linearizzato: un cambio volontario d'account pubblicato concorrentemente dal processo
            //    Store si ordina immediatamente dopo il commit, senza mai rientrare in rollback senza WAL.
            val walOutcome = withContext(NonCancellable + Dispatchers.IO) {
              val stagingClean = runCatching {
                deleteStagingFilesStrict(listOf(PENDING_ROLLBACK_FILE))
                true
              }.getOrDefault(false)
              if (!stagingClean) return@withContext WalFinalizeOutcome.DeleteFailed

              val cachedBeforeUnlink = account.currentCachedState()
              if (cachedBeforeUnlink !is AccountState.SignedIn || cachedBeforeUnlink.profile.id != expectedAccountId) {
                return@withContext WalFinalizeOutcome.SessionChangedBeforeUnlink
              }

              val existed = try {
                Files.deleteIfExists(pendingRollbackFile.toPath())
              } catch (_: IOException) {
                return@withContext WalFinalizeOutcome.DeleteFailed
              }
              if (existed) {
                val synced = try {
                  syncDirectoryStrict(stateDir)
                  true
                } catch (_: IOException) {
                  false
                }
                if (!synced) return@withContext WalFinalizeOutcome.DirSyncFailed
              }
              WalFinalizeOutcome.Deleted
            }
            when (walOutcome) {
              WalFinalizeOutcome.SessionChangedBeforeUnlink -> {
                val latest = account.currentCachedState()
                rollbackInsideLock(currentState)
                return@withWipeState mismatchResult(latest)
              }
              WalFinalizeOutcome.DeleteFailed -> {
                rollbackInsideLock(currentState)
                return@withWipeState BackupActionResult.Failed
              }
              WalFinalizeOutcome.DirSyncFailed -> {
                // WAL gia' rimosso dal filesystem ma `fsync(stateDir)` fallito: NON rientriamo
                // mai in rollback senza WAL e NON restituiamo `Restored` finche' la rimozione non
                // e' resa durevole in `recoverOnStartup()` (`pendingStateDirSync = true`, fail-closed).
                pendingStateDirSync.set(true)
                _startupRecoveryReady.value = false
                return@withWipeState BackupActionResult.Failed
              }
              WalFinalizeOutcome.Deleted -> Unit
            }
            pendingRollback = null
            restoreFinalizedCleanly = true
            BackupActionResult.Restored(backup.n)
          }
        }
        currentCoroutineContext().ensureActive()
        postCommitResult
      } finally {
        // Esce dalla finestra provvisoria (DISPARI -> PARI) SOLO se non resta alcun rollback
        // pendente, dir-sync pendente ne' WAL residuo su disco e il commit e' concluso cleanly.
        val walStillExists = withContext(NonCancellable + Dispatchers.IO) { pendingRollbackFile.exists() }
        val dirty = pendingRollback != null || pendingStateDirSync.get() || walStillExists || (commitApplied && !restoreFinalizedCleanly)
        if (dirty) {
          _startupRecoveryReady.value = false
          enterProvisionalWindow()
        } else {
          exitProvisionalWindowIfActive()
        }
      }
      restoreResult
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: PampaCryptoException) {
      BackupActionResult.Failed
    } catch (_: IllegalArgumentException) {
      BackupActionResult.Failed
    } catch (_: Exception) {
      BackupActionResult.Failed
    }
  }

  private suspend fun writeFingerprintBestEffort(stored: StoredFingerprint) {
    try {
      withContext(Dispatchers.IO) {
        stateDir.mkdirs()
        fingerprintFile.writeText(stored.encode())
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      withContext(Dispatchers.IO) { runCatching { fingerprintFile.delete() } }
    }
  }

  private suspend fun computePostRestoreFingerprintOrNull(
    accountId: String,
    backup: BackupInfo,
    currentEpoch: Int,
    serverHash: String,
    blobSha256: String,
  ): StoredFingerprint? = try {
    if (backup.epoch == currentEpoch) {
      val localPkg = source.buildPackage(createdAtMillis = clock())
      val localHash = PampaBase64.encode(PampaBackupFormat.fingerprint(localPkg))
      if (localHash == serverHash) {
        StoredFingerprint(accountId, currentEpoch, backup.n, serverHash, blobSha256)
      } else {
        null
      }
    } else {
      null
    }
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  }

  private fun sha256Base64(bytes: ByteArray): String =
    PampaBase64.encode(MessageDigest.getInstance("SHA-256").digest(bytes))

  /**
   * Cancella lo stato locale del backup dentro `DataWipeGuard.mutex`:
   * - elimina sempre l'impronta `fingerprintFile`;
   * - se TUTTI i [WipeDomain] sono in [clearedDomains] (wipe completo riuscito), elimina anche il
   *   WAL `pendingRollbackFile`;
   * - in caso di wipe parziale, pota dal WAL i soli domini effettivamente svuotati in [clearedDomains],
   *   cosi' i domini svuotati non vengono mai resuscitati al riavvio e quelli falliti restano protetti.
   */
  fun clearLocalStateStrict(clearedDomains: Set<WipeDomain> = WipeDomain.entries.toSet()) {
    if (fingerprintFile.exists() && !fingerprintFile.delete() && fingerprintFile.exists()) {
      throw IOException("Impossibile eliminare lo stato locale del backup")
    }
    // Elimina sempre eventuali file temporanei `.tmp` di staging (possono contenere PII in chiaro
    // di un WAL interrotto prima della rename atomica).
    deleteStagingFilesStrict(ALL_STAGING_PREFIXES)
    if (clearedDomains.containsAll(WipeDomain.entries)) {
      val walExisted = pendingRollbackFile.exists()
      if (walExisted && !pendingRollbackFile.delete() && pendingRollbackFile.exists()) {
        throw IOException("Impossibile eliminare il journal di rollback del backup")
      }
      if (walExisted) syncDirectoryStrict(pendingRollbackFile.parentFile)
      pendingRollback = null
      return
    }
    if (pendingRollbackFile.exists()) {
      val parsed = try {
        source.decodeRollbackJournal(pendingRollbackFile.readUtf8Strict())
      } catch (failure: Exception) {
        // Journal corrotto durante un wipe parziale: conserva fail-closed e forza retry R2.
        throw IOException("Journal di rollback corrotto durante wipe parziale", failure)
      }
      val remaining = parsed.remainingDomains - clearedDomains
      if (remaining.isEmpty()) {
        if (!pendingRollbackFile.delete() && pendingRollbackFile.exists()) {
          throw IOException("Impossibile eliminare il journal di rollback del backup")
        }
        syncDirectoryStrict(pendingRollbackFile.parentFile)
        pendingRollback = null
      } else {
        val prunedJson = source.encodeRollbackJournal(parsed.copy(remainingDomains = remaining))
        writeAtomicDurable(pendingRollbackFile, prunedJson.toByteArray(Charsets.UTF_8))
        pendingRollback = pendingRollback?.let { current ->
          val memRemaining = current.remainingDomains - clearedDomains
          if (memRemaining.isEmpty()) null else current.copy(remainingDomains = memRemaining)
        }
      }
    }
  }

  private suspend fun safeAccountState(): AccountState = try {
    account.state()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    AccountState.NoStore
  }

  private suspend fun safeBackupKeys(): AppKeyResult? = try {
    account.backupKeys()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  }

  private suspend fun fetchBackupList(token: String): List<BackupInfo> {
    val resp = http.get(
      path = "/v1/backups",
      token = token,
      accept = "application/json",
      maxBytes = UrlConnectionBackupHttp.MAX_JSON_BYTES,
    )
    if (resp.status !in 200..299) {
      if (resp.status >= 500) throw IOException("Server backup temporaneamente non disponibile (${resp.status})")
      throw IllegalStateException("Elenco backup rifiutato (${resp.status})")
    }
    val root = Json.parseToJsonElement(resp.body.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
      ?: throw IllegalStateException("Elenco backup malformato")
    val array = root["backups"] as? JsonArray
      ?: throw IllegalStateException("Campo backups mancante o non valido")
    return array.mapNotNull { elem ->
      val o = elem as? JsonObject ?: return@mapNotNull null
      val pkg = (o["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
      if (pkg != source.appId) return@mapNotNull null
      val n = (o["n"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
      BackupInfo(
        n = n,
        createdAt = (o["createdAt"] as? JsonPrimitive)?.longOrNull ?: 0L,
        size = (o["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
        epoch = (o["epoch"] as? JsonPrimitive)?.intOrNull ?: 0,
      )
    }.sortedByDescending { it.n }
  }

  companion object {
    private const val FINGERPRINT_FILE = "pampa-backup-fingerprint"
    private const val PENDING_ROLLBACK_FILE = "pampa-backup-pending-rollback.json"
    private const val WIPE_IN_PROGRESS_FILE = "pampa-wipe-in-progress"
    private const val WIPE_MARKER_PROFILE = "profile"
    private const val WIPE_MARKER_ARCHIVE = "archive"
    private val ALL_STAGING_PREFIXES = listOf(
      PENDING_ROLLBACK_FILE,
      WIPE_IN_PROGRESS_FILE,
      FINGERPRINT_FILE,
    )
  }
}
