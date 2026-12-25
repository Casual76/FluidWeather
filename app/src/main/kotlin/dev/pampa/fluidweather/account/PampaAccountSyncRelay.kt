package dev.pampa.fluidweather.account

import android.content.Context
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.KeyPurpose
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.RemoteWipeSyncResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.StoreLocator
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.foundation.FluidUntrusted
import dev.antigravity.fluidengine.sync.SyncAccepted
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncRemoteRow
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSnapshotRelay
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.pampa.fluidweather.Release
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Risposta grezza dal relay di sincronizzazione Pampa (`https://account.pampa-apps.com/v1/sync/...`). */
internal class SyncHttpResponse(
  val status: Int,
  val body: ByteArray,
  val serverTimeMillis: Long? = null,
  val retryAfterSeconds: Long? = null,
)

internal class SyncUploadAbortedException : IOException("Invio sync annullato prima della trasmissione")

/** Segnala un errore I/O o offline avvenuto PRIMA che un solo byte di body sia stato inviato al relay. */
internal class SyncNoBytesSentException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class SyncResponseTooLargeException(limitBytes: Long) :
  IOException("Risposta relay oltre il limite di $limitBytes byte")

/** Trasporto HTTP verso `/v1/sync/{collection}`, sostituibile nei test senza rete. */
internal interface PampaSyncHttp {
  suspend fun get(
    path: String,
    token: String,
    maxBytes: Long,
    canSend: (suspend () -> Boolean)? = null,
  ): SyncHttpResponse

  suspend fun post(
    path: String,
    token: String,
    idempotencyKey: String,
    body: ByteArray,
    maxBytes: Long,
    canSend: (suspend () -> Boolean)? = null,
  ): SyncHttpResponse
}

/** Che cosa dice lo Store all'avvio ([PampaSyncAccountPort.startupAnswer]). */
internal sealed interface StartupAnswer {
  /** Una risposta vera, e nessuna uscita da remoto in sospeso. */
  data class Settled(val state: AccountState) : StartupAnswer

  /** Un'uscita da remoto confermata non e' finita: i dati vanno tolti prima di mostrarli. */
  data object ExitPending : StartupAnswer

  /** Lo Store c'e' ma per ora non risponde. Non dice niente dei dati, e puo' durare: anche finche' la persona non lo apre. */
  data object None : StartupAnswer
}

/** Porta verso `PampaAccount` per la sincronizzazione (`sync.data` + `KeyPurpose.APP`). */
internal interface PampaSyncAccountPort {
  /**
   * Legge lo stato LIVE in modo conclusivo dal provider di Pampa Store, restituendo `null` se lo
   * Store risponde `unavailable` / risposta nulla / errore IPC (mai stato stantio dalla cache!).
   */
  suspend fun refreshStateStrict(): AccountState?

  /** Come [refreshStateStrict], ma «non risponde» e «c'e' un'uscita da finire» restano due cose diverse. */
  suspend fun startupAnswer(): StartupAnswer = refreshStateStrict()?.let(StartupAnswer::Settled) ?: StartupAnswer.None
  fun currentCachedState(): AccountState
  suspend fun syncToken(): TokenResult
  suspend fun appKeys(): AppKeyResult
}

internal class SystemSyncAccountPort(
  private val refreshClient: suspend () -> AccountState,
  private val cachedState: () -> AccountState,
  private val storeHost: () -> StoreHost?,
  private val storeCapabilities: () -> Set<String>,
  private val verifySameSignature: (String) -> Boolean,
  private val transport: AccountTransport,
  private val fetchSyncToken: suspend () -> TokenResult,
  private val fetchAppKeys: suspend () -> AppKeyResult,
  private val syncRemoteWipeLive: (suspend () -> RemoteWipeSyncResult)? = null,
) : PampaSyncAccountPort {

  constructor(context: Context) : this(
    refreshClient = { PampaAccount.refresh(context.applicationContext) },
    cachedState = { PampaAccount.state(context.applicationContext).value },
    storeHost = { PampaAccount.client(context.applicationContext).store },
    storeCapabilities = { PampaAccount.client(context.applicationContext).storeCapabilities },
    verifySameSignature = { pkg -> StoreLocator.systemProbe(context.applicationContext).sameSignature(pkg) },
    transport = AccountTransport.system(context.applicationContext),
    fetchSyncToken = { PampaAccount.token(context.applicationContext, AUDIENCE_SYNC, setOf(SCOPE_DATA)) },
    fetchAppKeys = { PampaAccount.appKey(context.applicationContext, KeyPurpose.APP) },
    syncRemoteWipeLive = { PampaAccount.syncRemoteWipe(context.applicationContext) },
  )

  private suspend fun ask(liveSync: suspend () -> RemoteWipeSyncResult): StartupAnswer = try {
    when (val res = liveSync()) {
      is RemoteWipeSyncResult.Confirmed -> StartupAnswer.Settled(res.state)
      RemoteWipeSyncResult.PendingWipe -> StartupAnswer.ExitPending
      RemoteWipeSyncResult.Inconclusive -> StartupAnswer.None
    }
  } catch (ce: CancellationException) {
    throw ce
  } catch (_: Exception) {
    StartupAnswer.None
  }

  override suspend fun startupAnswer(): StartupAnswer = syncRemoteWipeLive?.let { ask(it) } ?: super.startupAnswer()

  /**
   * FW-04 (R36) · R37 · FW-13: usa `PampaAccount.syncRemoteWipe(context)` quando disponibile (produzione), e apre
   * **solo** con `Confirmed(state)`. Dalla R37 l'engine conferma anche gli esiti definitivi senza Store
   * (`Confirmed(NoStore)`, `Confirmed(StoreTooOld)`): chi disinstalla Pampa Store dopo aver usato il sync apre il
   * cancello d'avvio. `PendingWipe` (anche un'uscita da remoto vista e non finita, con lo Store sparito) e
   * `Inconclusive` (solo un guasto che passa, con lo Store presente) falliscono chiusi: si riprova. All'avvio i due si
   * distinguono ([startupAnswer]): con `Inconclusive` l'app aspetta poco e poi si apre (2.2.1).
   *
   * Il ripiego scritto per la R36 (leggere `Inconclusive` come `NoStore`/`StoreTooOld` quando lo stato pubblicato lo
   * diceva) e' tolto: con la R37 `Inconclusive` arriva prima che l'engine guardi l'uscita da remoto rimasta a meta'
   * (`exitPendingAt`), con lo stato pubblicato di una lettura precedente (uno `StoreTooOld` vecchio, per esempio), e
   * leggerlo come definitivo aprirebbe il cancello sui dati da cancellare.
   * Il percorso IPC esplicito resta per i test costruiti col costruttore primario.
   */
  override suspend fun refreshStateStrict(): AccountState? {
    syncRemoteWipeLive?.let { return (ask(it) as? StartupAnswer.Settled)?.state }
    val refreshed = try {
      refreshClient()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      return null
    }
    if (refreshed is AccountState.NoStore) {
      return if (storeHost() == null) AccountState.NoStore else null
    }
    if (refreshed is AccountState.StoreTooOld) return refreshed
    val host = storeHost() ?: return null
    if ("state" !in storeCapabilities()) return null
    if (!verifySameSignature(host.packageName)) return null
    val liveCall = try {
      withContext(Dispatchers.IO) {
        transport.call(host.authority, AccountProtocol.METHOD_STATE, JsonObject(emptyMap()))
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      return null
    }
    val json = when (liveCall) {
      is CallResult.Ok -> liveCall.json
      CallResult.Denied, CallResult.Missing, is CallResult.Failed -> return null
    }
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull == false) return null
    val signedIn = (json["signedIn"] as? JsonPrimitive)?.booleanOrNull ?: return null
    if (!signedIn) {
      if (refreshed is AccountState.SignedOut) return AccountState.SignedOut
      // Lo stato in cache risultava ancora SignedIn mentre lo Store live e' SignedOut: rinfresca e fallisci chiuso.
      runCatching { refreshClient() }
      return null
    }
    val liveId = (json["accountId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
      ?: return null
    if (refreshed is AccountState.SignedIn && refreshed.profile.id == liveId) {
      return refreshed
    }
    // Mismatch fra cache `refreshClient()` e stato live (es. transizione rapida A -> B -> A): fallisci chiuso!
    runCatching { refreshClient() }
    return null
  }

  override fun currentCachedState(): AccountState = cachedState()
  override suspend fun syncToken(): TokenResult = fetchSyncToken()
  override suspend fun appKeys(): AppKeyResult = fetchAppKeys()

  companion object {
    const val AUDIENCE_SYNC = "sync"
    const val SCOPE_DATA = "sync.data"
  }
}

/**
 * Trasporto HTTP di serie su `HttpURLConnection` verso `account.pampa-apps.com`:
 * - nessun redirect seguito (`instanceFollowRedirects = false`), nessuna cache HTTP;
 * - guardia `FluidUntrusted.deny` prima di ogni socket;
 * - lettura limitata a `maxBytes` contro risposte sovradimensionate;
 * - verifica cooperativa `canSend` + watcher di cancellazione prima di inviare payload cifrati.
 */
internal class UrlConnectionSyncHttp(
  private val baseUrl: String = DEFAULT_BASE_URL,
  private val userAgent: String = Release.userAgent,
  private val connectionFactory: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) : PampaSyncHttp {

  override suspend fun get(
    path: String,
    token: String,
    maxBytes: Long,
    canSend: (suspend () -> Boolean)?,
  ): SyncHttpResponse = withContext(Dispatchers.IO) {
    FluidUntrusted.deny(FluidUntrusted.Use.Network, "sync")
    if (!currentCoroutineContext().isActive || (canSend != null && !canSend())) {
      throw SyncUploadAbortedException()
    }
    val abortLock = Any()
    var activeConnection: HttpURLConnection? = null
    var activeInput: java.io.InputStream? = null
    var aborted = false
    fun disconnectAndClose(fallback: HttpURLConnection? = null) {
      val conn: HttpURLConnection?
      val input: java.io.InputStream?
      synchronized(abortLock) {
        aborted = true
        conn = activeConnection ?: fallback
        activeConnection = null
        input = activeInput
        activeInput = null
      }
      // Prima `disconnect()` (chiude subito il socket senza drenare il body HTTP su Android OkHttp),
      // poi `input.close()` — TUTTO fuori da `abortLock`!
      if (conn != null) runCatching { conn.disconnect() }
      if (input != null) runCatching { input.close() }
    }
    coroutineScope {
      val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
          awaitCancellation()
        } finally {
          disconnectAndClose()
        }
      }
      try {
        val connection = open(path, "GET", token)
        val alreadyAbortedOnOpen = synchronized(abortLock) {
          if (aborted) {
            true
          } else {
            activeConnection = connection
            false
          }
        }
        if (alreadyAbortedOnOpen) {
          runCatching { connection.disconnect() }
          throw SyncUploadAbortedException()
        }
        try {
          if (!currentCoroutineContext().isActive) throw CancellationException("GET sync annullato")
          if (canSend != null && !canSend()) throw SyncUploadAbortedException()
          val status = connection.responseCode
          if (!currentCoroutineContext().isActive) throw CancellationException("GET sync annullato")
          val stream = if (status >= 400) connection.errorStream else connection.inputStream
          if (stream != null) {
            val alreadyAbortedOnStream = synchronized(abortLock) {
              if (aborted) {
                true
              } else {
                activeInput = stream
                false
              }
            }
            if (alreadyAbortedOnStream) {
              runCatching { connection.disconnect() }
              runCatching { stream.close() }
              throw CancellationException("GET sync annullato")
            }
          }
          val bytes = if (stream != null) {
            readBounded(stream, maxBytes) {
              val isAborted = synchronized(abortLock) { aborted }
              if (isAborted || !currentCoroutineContext().isActive) {
                throw CancellationException("GET sync annullato durante lettura body")
              }
            }
          } else {
            ByteArray(0)
          }
          SyncHttpResponse(
            status = status,
            body = bytes,
            serverTimeMillis = connection.getHeaderField("Date")?.let(::parseHttpDate),
            retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull(),
          )
        } catch (ce: CancellationException) {
          disconnectAndClose(connection)
          throw ce
        } catch (io: IOException) {
          val wasAborted = synchronized(abortLock) { aborted }
          disconnectAndClose(connection)
          if (!currentCoroutineContext().isActive) throw CancellationException("GET sync annullato", io)
          if (wasAborted) throw SyncUploadAbortedException()
          throw io
        } finally {
          disconnectAndClose(connection)
        }
      } finally {
        watcher.cancel()
      }
    }
  }

  override suspend fun post(
    path: String,
    token: String,
    idempotencyKey: String,
    body: ByteArray,
    maxBytes: Long,
    canSend: (suspend () -> Boolean)?,
  ): SyncHttpResponse = withContext(Dispatchers.IO) {
    FluidUntrusted.deny(FluidUntrusted.Use.Network, "sync")
    if (!currentCoroutineContext().isActive || (canSend != null && !canSend())) {
      throw SyncUploadAbortedException()
    }
    val abortLock = Any()
    var activeConnection: HttpURLConnection? = null
    var activeOutput: OutputStream? = null
    var activeInput: java.io.InputStream? = null
    var aborted = false
    fun disconnectAndClose(fallback: HttpURLConnection? = null) {
      val conn: HttpURLConnection?
      val out: OutputStream?
      val input: java.io.InputStream?
      synchronized(abortLock) {
        aborted = true
        conn = activeConnection ?: fallback
        activeConnection = null
        out = activeOutput
        activeOutput = null
        input = activeInput
        activeInput = null
      }
      // Prima `disconnect()` (interrompe subito il socket senza drenare il body su Android OkHttp),
      // poi chiude gli stream — TUTTO fuori da `abortLock`!
      if (conn != null) runCatching { conn.disconnect() }
      if (out != null) runCatching { out.close() }
      if (input != null) runCatching { input.close() }
    }
    coroutineScope {
      val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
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
          throw SyncUploadAbortedException()
        }
      }
      try {
        val connection = open(path, "POST", token)
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(body.size)
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty(HEADER_IDEMPOTENCY_KEY, idempotencyKey)
        val alreadyAbortedOnOpen = synchronized(abortLock) {
          if (aborted) {
            true
          } else {
            activeConnection = connection
            false
          }
        }
        if (alreadyAbortedOnOpen) {
          runCatching { connection.disconnect() }
          throw SyncUploadAbortedException()
        }
        var wroteAnyByte = false
        try {
          ensureStillAllowed(connection)
          val out = connection.outputStream
          val alreadyAbortedOnOut = synchronized(abortLock) {
            if (aborted) {
              true
            } else {
              activeOutput = out
              false
            }
          }
          if (alreadyAbortedOnOut) {
            runCatching { connection.disconnect() }
            runCatching { out.close() }
            throw SyncUploadAbortedException()
          }
          var offset = 0
          while (offset < body.size) {
            ensureStillAllowed(connection)
            val chunk = minOf(WRITE_CHUNK_BYTES, body.size - offset)
            wroteAnyByte = true
            out.write(body, offset, chunk)
            offset += chunk
          }
          ensureStillAllowed(connection)
          out.flush()
          val abortedBeforeClose = synchronized(abortLock) {
            if (aborted) {
              true
            } else {
              activeOutput = null
              false
            }
          }
          if (abortedBeforeClose) throw SyncUploadAbortedException()
          out.close()
          val status = connection.responseCode
          if (!currentCoroutineContext().isActive) throw CancellationException("POST sync annullato")
          val stream = if (status >= 400) connection.errorStream else connection.inputStream
          if (stream != null) {
            val alreadyAbortedOnStream = synchronized(abortLock) {
              if (aborted) {
                true
              } else {
                activeInput = stream
                false
              }
            }
            if (alreadyAbortedOnStream) {
              runCatching { connection.disconnect() }
              runCatching { stream.close() }
              throw CancellationException("POST sync annullato")
            }
          }
          val responseBytes = if (stream != null) {
            readBounded(stream, maxBytes) {
              val isAborted = synchronized(abortLock) { aborted }
              if (isAborted || !currentCoroutineContext().isActive) {
                throw CancellationException("POST sync annullato durante lettura risposta")
              }
            }
          } else {
            ByteArray(0)
          }
          SyncHttpResponse(
            status = status,
            body = responseBytes,
            serverTimeMillis = connection.getHeaderField("Date")?.let(::parseHttpDate),
            retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toLongOrNull(),
          )
        } catch (ce: CancellationException) {
          disconnectAndClose(connection)
          throw ce
        } catch (io: IOException) {
          val wasAborted = synchronized(abortLock) { aborted }
          disconnectAndClose(connection)
          if (!currentCoroutineContext().isActive) throw CancellationException("POST sync annullato", io)
          if (wasAborted) throw SyncUploadAbortedException()
          if (!wroteAnyByte && io !is SyncUploadAbortedException) {
            throw SyncNoBytesSentException("Connessione fallita prima dell'invio del payload", io)
          }
          throw io
        } finally {
          disconnectAndClose(connection)
        }
      } finally {
        watcher.cancel()
      }
    }
  }

  private fun open(path: String, method: String, token: String): HttpURLConnection {
    val url = URL(baseUrl.trimEnd('/') + path)
    return connectionFactory(url).apply {
      requestMethod = method
      instanceFollowRedirects = false
      useCaches = false
      connectTimeout = CONNECT_TIMEOUT_MS
      readTimeout = READ_TIMEOUT_MS
      setRequestProperty("Accept", "application/json")
      setRequestProperty("Authorization", "Bearer $token")
      setRequestProperty("User-Agent", userAgent)
    }
  }

  private inline fun readBounded(
    stream: java.io.InputStream,
    maxBytes: Long,
    checkCancelled: () -> Unit = {},
  ): ByteArray {
    stream.use { input ->
      val out = ByteArrayOutputStream()
      val buf = ByteArray(8 * 1024)
      var total = 0L
      while (true) {
        checkCancelled()
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw SyncResponseTooLargeException(maxBytes)
        out.write(buf, 0, read)
      }
      return out.toByteArray()
    }
  }

  companion object {
    const val DEFAULT_BASE_URL = "https://account.pampa-apps.com"
    const val HEADER_IDEMPOTENCY_KEY = "idempotency-key"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val WRITE_CHUNK_BYTES = 16 * 1024

    internal fun parseHttpDate(text: String): Long? = runCatching {
      SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("GMT")
      }.parse(text)?.time
    }.getOrNull()
  }
}

/**
 * Adattatore `SyncSnapshotRelay` di FluidWeather sopra `/v1/sync/{collection}` di Pampa Account
 * (contratto `b/api.md` § 4.10, allineato a `AccountSyncRelay` in `engine-account-host`):
 * - `GET /v1/sync/{collection}?since=&limit=[&rescan=1]`
 * - `POST /v1/sync/{collection}` con `idempotency-key`
 * - usa il token `PampaAccount.token(app, "sync", setOf("sync.data"))`: su R35 prima di `FW-01`
 *   mappa `TokenResult.NotAllowed` in `SyncFailure.Rejected(CODE_NOT_ALLOWED)` senza retry-storm,
 *   e si attiva automaticamente appena Pampa Store R36 abilita `sync.data`.
 */
internal class PampaAccountSyncRelay(
  private val http: PampaSyncHttp,
  private val account: PampaSyncAccountPort,
  private val currentEpoch: suspend () -> Int,
  private val expectedAccountId: () -> String? = { (account.currentCachedState() as? AccountState.SignedIn)?.profile?.id },
  private val canSend: suspend () -> Boolean = { true },
  private val confirmAccount: suspend (String) -> Boolean = { expected ->
    val live = try {
      account.refreshStateStrict()
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      null
    }
    live is AccountState.SignedIn && live.profile.id == expected && canSend()
  },
) : SyncSnapshotRelay {

  override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
    readPage(space, since, limit, rescan = false)

  override suspend fun pullSnapshot(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
    readPage(space, since, limit, rescan = true)

  private suspend fun readPage(
    space: SyncSpaceId,
    since: Long,
    limit: Int,
    rescan: Boolean,
  ): SyncPullResult = guard {
    val collection = validateCollection(space)
    val expected = requireExpectedAccount()
    if (!canSend()) throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED))
    val token = requireVerifiedAccessToken(expected)
    val query = "since=$since&limit=$limit" + if (rescan) "&rescan=1" else ""
    val response = http.get(
      path = "/v1/sync/$collection?$query",
      token = token,
      maxBytes = MAX_RESPONSE_BYTES,
      canSend = canSend,
    )
    val serverTime = response.serverTimeMillis ?: 0L
    if (response.status == 410) return@guard SyncPullResult.CursorExpired(serverTime)
    val json = parseOkOrThrow(response)
    if (json.optionalBoolean("cursorExpired") == true) {
      return@guard SyncPullResult.CursorExpired(serverTime)
    }
    val rows = json.array("records").map { parseRow(it) }
    val next = json.number("next")
    val checkpoint = maxOf(json.number("checkpoint") ?: since, rows.maxOfOrNull { it.seq } ?: since)
    SyncPullResult.Rows(
      rows = rows,
      next = next ?: checkpoint,
      hasMore = next != null,
      serverTimeMillis = serverTime,
    )
  }

  override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult = guard {
    val collection = validateCollection(space)
    val expected = requireExpectedAccount()
    if (!canSend()) throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED))
    val token = requireVerifiedAccessToken(expected)
    val needsFallbackEpoch = batch.changes.any { it.payload == null }
    val fallbackEpoch = if (needsFallbackEpoch) {
      val epoch = currentEpoch()
      if (!confirmAccount(expected)) throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED))
      epoch
    } else {
      0
    }
    if (needsFallbackEpoch && fallbackEpoch < 1) {
      throw SyncRelayException(SyncFailure.Rejected(CODE_SEAL, "chiave dell'account non disponibile"))
    }
    val body = buildJsonObject {
      putJsonArray("changes") {
        for (change in batch.changes) {
          addJsonObject {
            put("recordId", change.recordId)
            put("baseVersion", change.baseVersion)
            put("deleted", change.deleted)
            val keyVersion = change.payload?.keyVersion?.takeIf { it >= 1 } ?: fallbackEpoch
            if (keyVersion < 1) throw SyncRelayException(SyncFailure.Rejected(CODE_SEAL, "keyVersion non valida"))
            put("keyVersion", keyVersion)
            if (!change.deleted) {
              change.payload?.let { payload ->
                val bytes = payload.bytes
                if (bytes.size > INLINE_MAX_BYTES) {
                  throw SyncRelayException(SyncFailure.Rejected("payload_too_large", "riga oltre 64 KB"))
                }
                put("ciphertext", PampaBase64.encode(bytes))
              }
            }
          }
        }
      }
    }
    val bodyBytes = body.toString().toByteArray(Charsets.UTF_8)
    if (bodyBytes.size > MAX_PUSH_REQUEST_BYTES) {
      throw SyncRelayException(SyncFailure.Rejected(CODE_BATCH_TOO_LARGE, "invio oltre 1 MB"))
    }
    val response = http.post(
      path = "/v1/sync/$collection",
      token = token,
      idempotencyKey = batch.idempotencyKey,
      body = bodyBytes,
      maxBytes = MAX_RESPONSE_BYTES,
      canSend = canSend,
    )
    val json = parseOkOrThrow(response)
    val seq = json.number("seq") ?: 0L
    fun parseAccepted(key: String): List<SyncAccepted> = json.optionalArray(key).map { entry ->
      val row = entry as? JsonObject ?: unreadableResponse()
      val version = row.number("version")?.takeIf { it > 0 } ?: unreadableResponse()
      SyncAccepted(recordId = row.recordId(), version = version, seq = seq)
    }
    val accepted = parseAccepted("accepted") + parseAccepted("applied")
    val conflicts = json.optionalArray("conflicts").map { parseRow(it) }
    SyncPushResult(
      accepted = accepted,
      conflicts = conflicts,
      serverTimeMillis = response.serverTimeMillis ?: 0L,
    )
  }

  private fun requireExpectedAccount(): String =
    expectedAccountId()?.takeIf { it.isNotBlank() }
      ?: throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED, "nessun account legato al giro"))

  private suspend fun requireVerifiedAccessToken(expectedAccount: String): String {
    val result = requireAccessTokenOk()
    // FW-12 (R36): controllo diretto di `TokenResult.Ok.accountId` restituito dallo Store (se presente).
    if (result.accountId != null && result.accountId != expectedAccount) {
      throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED, "token legato ad altro account"))
    }
    val token = result.token
    // Verifica stretta e fail-closed del claim JWT `sub == expectedAccount` (`account.pampa-apps.com`
    // emette sempre JWT EdDSA `at+jwt` con `sub == session.accountId`): respinge qualsiasi token
    // opaco, malformato o appartenente a un altro account anche durante transizioni A -> B -> A!
    val subject = jwtSubjectOrNull(token)
    if (subject != expectedAccount) {
      throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED, "token non legato all'account atteso"))
    }
    // Conferma LIVE con lo Store dopo l'acquisizione del token contro switch volontari A -> B.
    if (!confirmAccount(expectedAccount)) {
      throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED, "account cambiato durante acquisizione token"))
    }
    return token
  }

  private suspend fun requireAccessTokenOk(): TokenResult.Ok = when (val result = account.syncToken()) {
    is TokenResult.Ok -> result
    TokenResult.Offline -> throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("Token offline"))
    TokenResult.NotAllowed -> throw SyncRelayException(SyncFailure.Rejected(CODE_NOT_ALLOWED, "sync.data non abilitato"))
    TokenResult.SignedOut -> throw SyncRelayException(SyncFailure.Rejected(CODE_SIGNED_OUT))
    TokenResult.Disconnected -> throw SyncRelayException(SyncFailure.Rejected(CODE_DISCONNECTED))
    is TokenResult.Unavailable -> when (result.reason) {
      "no_store" -> throw SyncRelayException(SyncFailure.Rejected(CODE_NO_STORE))
      "store_too_old" -> throw SyncRelayException(SyncFailure.Rejected(CODE_STORE_TOO_OLD))
      else -> throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("Token unavailable: ${result.reason}"))
    }
  }

  private fun parseOkOrThrow(response: SyncHttpResponse): JsonObject {
    val parsed = runCatching {
      if (response.body.isEmpty()) JsonObject(emptyMap())
      else Json.parseToJsonElement(response.body.decodeToString()) as? JsonObject
    }.getOrNull()
    if (response.status in 200..299 && response.status != 202) {
      return parsed ?: unreadableResponse()
    }
    val code = (parsed?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content
      ?: if (response.status == 202) "waiting" else "http_${response.status}"
    val reason = (parsed?.get("reason") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val message = (parsed?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val retrySeconds = (parsed?.get("retryAfter") as? JsonPrimitive)?.longOrNull ?: response.retryAfterSeconds
    val failure = when {
      response.status == 429 -> SyncFailure.RetryLater((retrySeconds ?: 60L).coerceIn(1L, 3600L) * 1000L)
      code == "unavailable" || response.status >= 500 -> SyncFailure.Offline
      else -> SyncFailure.Rejected(reason ?: code, message)
    }
    throw SyncRelayException(failure)
  }

  private fun parseRow(element: JsonElement): SyncRemoteRow {
    val row = element as? JsonObject ?: unreadableResponse()
    val deleted = row.optionalBoolean("deleted") ?: unreadableResponse()
    val version = row.number("version")?.takeIf { it > 0 || deleted } ?: unreadableResponse()
    val seq = row.number("seq") ?: unreadableResponse()
    val keyVersion = row.number("keyVersion")?.takeIf { it in 1L..Int.MAX_VALUE.toLong() } ?: unreadableResponse()
    val id = row.recordId()
    val ciphertext = row["ciphertext"]
    val payload = when {
      row["blob"] != null && row["blob"] !is JsonNull ->
        throw SyncRelayException(SyncFailure.Rejected("blob", "riga blob non supportata da FluidWeather"))
      deleted && (ciphertext == null || ciphertext is JsonNull) -> null
      ciphertext is JsonPrimitive && ciphertext.isString -> try {
        SyncSealedPayload(PampaBase64.decode(ciphertext.content), keyVersion.toInt())
      } catch (_: IllegalArgumentException) {
        unreadableResponse()
      }
      else -> unreadableResponse()
    }
    return SyncRemoteRow(id, version, deleted, payload, seq)
  }

  private fun validateCollection(space: SyncSpaceId): String {
    val value = space.value
    if (!COLLECTION_REGEX.matches(value) || value.contains("..") || value.endsWith('.')) {
      throw SyncRelayException(SyncFailure.Rejected("invalid_space", "spazio non valido: $value"))
    }
    if (value in RESERVED_STORE_COLLECTIONS) {
      throw SyncRelayException(SyncFailure.Rejected("reserved_collection", "raccolta riservata allo Store: $value"))
    }
    return value
  }

  private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: unreadableResponse()

  private fun JsonObject.optionalArray(key: String): JsonArray {
    val value = this[key]
    if (value == null || value is JsonNull) return JsonArray(emptyList())
    return value as? JsonArray ?: unreadableResponse()
  }

  private fun JsonObject.recordId(): String =
    (this["recordId"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
      ?: unreadableResponse()

  private fun JsonObject.number(key: String): Long? {
    val value = this[key]
    if (value == null || value is JsonNull) return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
      ?: unreadableResponse()
  }

  private fun JsonObject.optionalBoolean(key: String): Boolean? {
    val value = this[key] ?: return null
    if (value is JsonNull) return null
    return (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: unreadableResponse()
  }

  private fun unreadableResponse(): Nothing =
    throw SyncRelayException(SyncFailure.Rejected("unreadable_response", "risposta del relay illeggibile"))

  private inline fun <T> guard(block: () -> T): T = try {
    block()
  } catch (ce: CancellationException) {
    throw ce
  } catch (e: SyncRelayException) {
    throw e
  } catch (e: SyncUploadAbortedException) {
    throw SyncRelayException(SyncFailure.Rejected(CODE_ABORTED), e)
  } catch (e: SyncResponseTooLargeException) {
    throw SyncRelayException(SyncFailure.Rejected("response_too_large"), e)
  } catch (e: SyncNoBytesSentException) {
    throw SyncRelayException(SyncFailure.Offline, e)
  } catch (e: IOException) {
    throw SyncRelayException(SyncFailure.Offline, e)
  }

  companion object {
    const val CODE_NOT_ALLOWED = "not_allowed"
    const val CODE_SIGNED_OUT = "signed_out"
    const val CODE_DISCONNECTED = "disconnected"
    const val CODE_NO_STORE = "no_store"
    const val CODE_STORE_TOO_OLD = "store_too_old"
    const val CODE_ABORTED = "aborted"
    const val CODE_LOCKED = "locked"
    const val CODE_NO_E2E = "no_e2e"
    const val CODE_SEAL = "seal"
    const val CODE_BATCH_TOO_LARGE = "batch_too_large"
    const val MAX_RESPONSE_BYTES = 4L * 1024L * 1024L
    const val MAX_PUSH_REQUEST_BYTES = 1024 * 1024
    private const val INLINE_MAX_BYTES = 64 * 1024
    private val COLLECTION_REGEX = Regex("[a-z0-9][a-z0-9._-]{0,63}")
    /** Raccolte riservate a Pampa Store (`AppPolicy.kt` / `CustodyKeyring.SHARED`): mai usate con `sync.data`. */
    private val RESERVED_STORE_COLLECTIONS = setOf("places", "persona", "rubrica")

    internal fun jwtSubjectOrNull(token: String): String? {
      val parts = token.split('.')
      if (parts.size != 3 || parts[1].isBlank()) return null
      val decoded = runCatching { java.util.Base64.getUrlDecoder().decode(parts[1]).decodeToString() }.getOrNull()
        ?: return null
      val obj = runCatching { Json.parseToJsonElement(decoded) as? JsonObject }.getOrNull() ?: return null
      return (obj["sub"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
    }
  }
}
