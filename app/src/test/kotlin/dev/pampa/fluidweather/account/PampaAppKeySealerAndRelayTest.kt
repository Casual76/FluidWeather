package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaBase64
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushChange
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSealException
import dev.antigravity.fluidengine.sync.SyncSealedPayload
import dev.antigravity.fluidengine.sync.SyncSpaceId
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Prove unitarie su [PampaAppKeySealer] (busta AES-256-GCM, rotazione epoche, AAD K4, guardia
 * account LIVE post-appKeys) e [PampaAccountSyncRelay] (contratto HTTP `/v1/sync/{collection}`,
 * rifiuto raccolte riservate allo Store, idempotency-key, limite aggregato 1 MB, verifica sessione
 * LIVE post-token + JWT `sub`, `cursorExpired`, `429`, `5xx`, `TokenResult.NotAllowed` su R35).
 */
class PampaAppKeySealerAndRelayTest {

  private fun randomKey(): ByteArray = PampaCrypto.random(32)

  private fun fakeJwt(sub: String): String {
    val enc = Base64.getUrlEncoder().withoutPadding()
    val header = enc.encodeToString("""{"alg":"EdDSA","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
    val payload = enc.encodeToString("""{"sub":"$sub","aud":"sync"}""".toByteArray(Charsets.UTF_8))
    return "$header.$payload.sig"
  }

  @Test
  fun sealerRoundTripRotationK4AadAndLiveAccountConfirmation() = runTest {
    val k1 = randomKey()
    val k2 = randomKey()
    var keysResult: AppKeyResult = AppKeyResult.Ok(current = 1, keys = mapOf(1 to k1))
    var currentAccount: String? = "acc-1"
    var liveConfirmedAccount: String? = "acc-1"
    val sealer = PampaAppKeySealer(
      expectedAccountId = { "acc-1" },
      currentAccountId = { currentAccount },
      packageName = "dev.pampa.fluidweather",
      fetchAppKeys = { keysResult },
      confirmAccount = { expected -> liveConfirmedAccount == expected },
    )
    val ctx = SyncSealContext(FluidWeatherSyncSpaces.PLACES, "p_abc", 1L)
    val plain = "Firenze|43.77|11.25".toByteArray(Charsets.UTF_8)

    val sealed = sealer.seal(ctx, plain)
    assertEquals(1, sealed.keyVersion)
    assertFalse("ciphertext must not contain plaintext", sealed.bytes.decodeToString().contains("Firenze"))
    assertArrayEquals(plain, sealer.open(ctx, sealed))

    // Rotazione epoca 1 -> 2: il record chiuso in epoca 1 si apre finche' la chiave 1 e' nel portachiavi.
    keysResult = AppKeyResult.Ok(current = 2, keys = mapOf(1 to k1, 2 to k2))
    assertArrayEquals(plain, sealer.open(ctx, sealed))
    val sealedV2 = sealer.seal(SyncSealContext(FluidWeatherSyncSpaces.PLACES, "p_abc", 2L), plain)
    assertEquals(2, sealedV2.keyVersion)

    // Chiave epoca 1 assente -> SyncSealException (engine-sync parcheggia la riga in unreadable).
    keysResult = AppKeyResult.Ok(current = 2, keys = mapOf(2 to k2))
    assertThrowsSeal { sealer.open(ctx, sealed) }
    keysResult = AppKeyResult.Ok(current = 2, keys = mapOf(1 to k1, 2 to k2))

    // K4 AAD binding: cambiare recordId, space o version fallisce.
    assertThrowsSeal { sealer.open(SyncSealContext(FluidWeatherSyncSpaces.PLACES, "p_other", 1L), sealed) }
    assertThrowsSeal { sealer.open(SyncSealContext(FluidWeatherSyncSpaces.ROUTINES, "p_abc", 1L), sealed) }
    assertThrowsSeal { sealer.open(SyncSealContext(FluidWeatherSyncSpaces.PLACES, "p_abc", 2L), sealed) }

    // Spoofing keyVersion metadato != epoch busta -> fallisce.
    assertThrowsSeal { sealer.open(ctx, SyncSealedPayload(sealed.bytes, keyVersion = 2)) }

    // Anche se lo stesso account ha Locked / NeedsDoor / NoE2e (o unavailable mappato a Locked),
    // il sealer lancia SyncRelayException (MAI SyncSealException!) cosi' non avvelena MetaUnreadable.
    liveConfirmedAccount = "acc-1"
    keysResult = AppKeyResult.Locked
    assertEquals(PampaAccountSyncRelay.CODE_LOCKED, (assertThrowsRelay { sealer.open(ctx, sealed) } as SyncFailure.Rejected).code)
    keysResult = AppKeyResult.NeedsDoor
    assertEquals(PampaAccountSyncRelay.CODE_LOCKED, (assertThrowsRelay { sealer.open(ctx, sealed) } as SyncFailure.Rejected).code)
    keysResult = AppKeyResult.NoE2e
    assertEquals(PampaAccountSyncRelay.CODE_NO_E2E, (assertThrowsRelay { sealer.open(ctx, sealed) } as SyncFailure.Rejected).code)

    // Chiave di un altro account (expectedRoundKey != keys[epoch]) -> CODE_ABORTED, MAI SyncSealException!
    val otherAccountKey = randomKey()
    val keyBoundSealer = PampaAppKeySealer(
      expectedAccountId = { "acc-1" },
      currentAccountId = { "acc-1" },
      packageName = "dev.pampa.fluidweather",
      fetchAppKeys = { AppKeyResult.Ok(current = 1, keys = mapOf(1 to otherAccountKey)) },
      confirmAccount = { true },
      expectedRoundKey = { 1 to k1 },
    )
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, (assertThrowsRelay { keyBoundSealer.open(ctx, sealed) } as SyncFailure.Rejected).code)

    // Cambio account volontario rilevato LIVE dopo `fetchAppKeys()` (anche se cache vedeva ancora acc-1):
    // deve lanciare SyncRelayException(CODE_ABORTED), MAI cifrare ne' marcare la riga come unreadable.
    liveConfirmedAccount = "acc-2"
    keysResult = AppKeyResult.Ok(current = 2, keys = mapOf(1 to k1, 2 to k2))
    val abortedOnSeal = assertThrowsRelay { sealer.seal(ctx, plain) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, abortedOnSeal.code)
    val abortedOnOpen = assertThrowsRelay { sealer.open(ctx, sealed) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, abortedOnOpen.code)

    // Anche se B restituisce Locked / NeedsDoor / NoE2e mentre la cache vedeva A, la conferma LIVE
    // scatta PRIMA di interpretare il risultato e lancia CODE_ABORTED (MAI SyncSealException / unreadable!).
    for (bKeyResult in listOf(AppKeyResult.Locked, AppKeyResult.NeedsDoor, AppKeyResult.NoE2e)) {
      keysResult = bKeyResult
      val aborted = assertThrowsRelay { sealer.open(ctx, sealed) } as SyncFailure.Rejected
      assertEquals(PampaAccountSyncRelay.CODE_ABORTED, aborted.code)
    }
    keysResult = AppKeyResult.Ok(current = 2, keys = mapOf(1 to k1, 2 to k2))

    // Cambio account gia' visibile in cache -> CODE_ABORTED.
    currentAccount = "acc-2"
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, (assertThrowsRelay { sealer.seal(ctx, plain) } as SyncFailure.Rejected).code)
  }

  @Test
  fun systemSyncAccountPortRejectsStaleCachedStateWhenLiveProviderIsUnavailableOrMismatched() = runTest {
    val host = StoreHost("com.pampa.store", "com.pampa.store.account", "1.0")
    var refreshedState: AccountState = AccountState.SignedIn(AccountProfile("acc-B", "B", "B", recovery = true))
    var liveReply: CallResult = CallResult.Failed("timeout")
    var sameSig = true

    val port = SystemSyncAccountPort(
      refreshClient = { refreshedState },
      cachedState = { refreshedState },
      storeHost = { host },
      storeCapabilities = { setOf("state", "token", "appKey") },
      verifySameSignature = { sameSig },
      transport = AccountTransport { _, _, _ -> liveReply },
      fetchSyncToken = { TokenResult.NotAllowed },
      fetchAppKeys = { AppKeyResult.NotAllowed },
    )

    // 1. Provider fallisce IPC -> `refreshStateStrict()` ritorna null (MAI la cache stantia `acc-B`!).
    assertNull(port.refreshStateStrict())

    // 2. Provider risponde `ok:false, reason:"unavailable"` -> ritorna null (fail-closed!).
    liveReply = CallResult.Ok(buildJsonObject { put("ok", false); put("reason", "unavailable") })
    assertNull(port.refreshStateStrict())

    // 3. Transizione rapida A -> B -> A: `refreshClient()` ha restituito cache stantia B, ma
    //    `METHOD_STATE` live dice `acc-A` -> mismatch rilevato, ritorna null (MAI autorizza erase di A!).
    liveReply = CallResult.Ok(buildJsonObject { put("signedIn", true); put("accountId", "acc-A") })
    assertNull(port.refreshStateStrict())

    // 4. Firma Store non valida -> ritorna null.
    sameSig = false
    liveReply = CallResult.Ok(buildJsonObject { put("signedIn", true); put("accountId", "acc-B") })
    assertNull(port.refreshStateStrict())
    sameSig = true

    // 5. Risposta live coerente con `acc-B` -> conclusiva!
    val confirmed = port.refreshStateStrict()
    assertEquals(refreshedState, confirmed)

    // 6. Stato live SignedOut coerente -> conclusivo!
    refreshedState = AccountState.SignedOut
    liveReply = CallResult.Ok(buildJsonObject { put("signedIn", false) })
    assertEquals(AccountState.SignedOut, port.refreshStateStrict())
  }

  @Test
  fun relayPullSnapshotPushLimitsReservedCollectionsAndErrorMappings() = runTest {
    val calls = mutableListOf<Triple<String, String, String?>>()
    var nextGet: suspend (String) -> SyncHttpResponse = { _ -> SyncHttpResponse(200, "{}".toByteArray()) }
    var nextPost: suspend (String, String, ByteArray) -> SyncHttpResponse = { _, _, _ -> SyncHttpResponse(200, "{}".toByteArray()) }
    var tokenResult: TokenResult = TokenResult.Ok(fakeJwt("acc-1"), Long.MAX_VALUE)
    var canSendFlag = true
    var liveRefreshAccount = "acc-1"
    var throwOnRefresh = false

    val fakeHttp = object : PampaSyncHttp {
      override suspend fun get(path: String, token: String, maxBytes: Long, canSend: (suspend () -> Boolean)?): SyncHttpResponse {
        calls += Triple("GET", path, null)
        return nextGet(path)
      }

      override suspend fun post(
        path: String,
        token: String,
        idempotencyKey: String,
        body: ByteArray,
        maxBytes: Long,
        canSend: (suspend () -> Boolean)?,
      ): SyncHttpResponse {
        calls += Triple("POST", path, idempotencyKey)
        return nextPost(path, idempotencyKey, body)
      }
    }
    val fakeAccount = object : PampaSyncAccountPort {
      override suspend fun refreshStateStrict(): AccountState? {
        if (throwOnRefresh) throw IOException("binder dead")
        return AccountState.SignedIn(AccountProfile(liveRefreshAccount, "$liveRefreshAccount@b.c", "A", recovery = true))
      }
      override fun currentCachedState(): AccountState =
        AccountState.SignedIn(AccountProfile("acc-1", "a@b.c", "A", recovery = true))
      override suspend fun syncToken(): TokenResult = tokenResult
      override suspend fun appKeys(): AppKeyResult = AppKeyResult.Ok(3, mapOf(3 to randomKey()))
    }
    val relay = PampaAccountSyncRelay(
      http = fakeHttp,
      account = fakeAccount,
      currentEpoch = { 3 },
      expectedAccountId = { "acc-1" },
      canSend = { canSendFlag },
    )

    // 0. Le raccolte riservate allo Store (`places`, `persona`, `rubrica`) vengono rifiutate PRIMA della rete.
    for (reserved in listOf("places", "persona", "rubrica")) {
      val rej = assertThrowsRelay { relay.pull(SyncSpaceId(reserved), 0L, 10) } as SyncFailure.Rejected
      assertEquals("reserved_collection", rej.code)
    }
    assertEquals(0, calls.size)

    // 1. Pull + pullSnapshot (`&rescan=1`) sullo spazio dedicato `weather_places`.
    val payloadB64 = PampaBase64.encode("cipher-bytes".toByteArray())
    nextGet = {
      SyncHttpResponse(
        status = 200,
        body = """{"records":[{"recordId":"p_1","version":1,"deleted":false,"seq":7,"keyVersion":3,"ciphertext":"$payloadB64"}],"next":7,"checkpoint":7}""".toByteArray(),
        serverTimeMillis = 1_788_000_000_000L,
      )
    }
    val pulled = relay.pull(FluidWeatherSyncSpaces.PLACES, since = 0L, limit = 200) as SyncPullResult.Rows
    assertEquals(1, pulled.rows.size)
    assertEquals("p_1", pulled.rows[0].recordId)
    assertEquals(3, pulled.rows[0].payload?.keyVersion)
    assertTrue(pulled.hasMore)
    assertEquals(1_788_000_000_000L, pulled.serverTimeMillis)
    assertEquals("/v1/sync/weather_places?since=0&limit=200", calls.last().second)

    relay.pullSnapshot(FluidWeatherSyncSpaces.PLACES, since = 7L, limit = 200)
    assertEquals("/v1/sync/weather_places?since=7&limit=200&rescan=1", calls.last().second)

    // 2. Push con Idempotency-Key e lapide senza payload che usa currentEpoch() = 3.
    var capturedBody = ""
    nextPost = { _, _, body ->
      capturedBody = body.decodeToString()
      SyncHttpResponse(
        status = 200,
        body = """{"seq":8,"accepted":[{"recordId":"p_1","version":2}],"applied":[{"recordId":"p_2","version":1}],"conflicts":[]}""".toByteArray(),
        serverTimeMillis = 1_788_000_001_000L,
      )
    }
    val pushRes = relay.push(
      FluidWeatherSyncSpaces.PLACES,
      SyncPushBatch(
        idempotencyKey = "idem-123",
        changes = listOf(
          SyncPushChange("p_1", 1L, deleted = false, payload = SyncSealedPayload("abc".toByteArray(), keyVersion = 3)),
          SyncPushChange("p_2", 0L, deleted = true, payload = null),
        ),
      ),
    )
    assertEquals("idem-123", calls.last().third)
    assertEquals(2, pushRes.accepted.size)
    val parsedPush = Json.parseToJsonElement(capturedBody).jsonObject["changes"]!!.jsonArray
    assertEquals("3", (parsedPush[1].jsonObject["keyVersion"] as JsonPrimitive).content)
    assertNull(parsedPush[1].jsonObject["ciphertext"])

    // 3. Batch aggregato oltre 1 MB (es. 15 righe da 60 KiB l'una -> > 1.2 MB JSON) rifiutato PRIMA della rete.
    val callsBeforeOversize = calls.size
    val bigRow = ByteArray(60 * 1024) { 0x41 }
    val oversizeChanges = (1..15).map { i ->
      SyncPushChange("p_$i", 0L, deleted = false, payload = SyncSealedPayload(bigRow, keyVersion = 3))
    }
    val tooLarge = assertThrowsRelay {
      relay.push(FluidWeatherSyncSpaces.PLACES, SyncPushBatch("idem-big", oversizeChanges))
    } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_BATCH_TOO_LARGE, tooLarge.code)
    assertEquals(callsBeforeOversize, calls.size)

    // 4. Token JWT di un altro account (`sub != acc-1`), token opaco/non-JWT o cambio LIVE su `refreshState()` -> CODE_ABORTED prima di HTTP!
    tokenResult = TokenResult.Ok(fakeJwt("acc-B"), Long.MAX_VALUE)
    val wrongSub = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, wrongSub.code)
    assertEquals(callsBeforeOversize, calls.size)

    tokenResult = TokenResult.Ok("opaque-non-jwt-token", Long.MAX_VALUE)
    val opaqueTok = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, opaqueTok.code)
    assertEquals(callsBeforeOversize, calls.size)

    tokenResult = TokenResult.Ok("eyJhbGciOiJFZERTQSJ9.e30.sig", Long.MAX_VALUE) // JWT privo di claim sub
    val missingSubTok = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, missingSubTok.code)
    assertEquals(callsBeforeOversize, calls.size)

    tokenResult = TokenResult.Ok(fakeJwt("acc-1"), Long.MAX_VALUE)
    liveRefreshAccount = "acc-B"
    val switchedLive = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, switchedLive.code)
    assertEquals(callsBeforeOversize, calls.size)
    liveRefreshAccount = "acc-1"

    // Eccezione su `refreshState()` fallisce chiusa (CODE_ABORTED, MAI fallback alla cache!).
    throwOnRefresh = true
    val refreshErr = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, refreshErr.code)
    assertEquals(callsBeforeOversize, calls.size)
    throwOnRefresh = false

    // 5. cursorExpired JSON e HTTP 410.
    nextGet = { SyncHttpResponse(200, """{"cursorExpired":true}""".toByteArray(), serverTimeMillis = 55L) }
    assertTrue(relay.pull(FluidWeatherSyncSpaces.PLACES, 1L, 10) is SyncPullResult.CursorExpired)
    nextGet = { SyncHttpResponse(410, """{"error":"cursor_expired"}""".toByteArray(), serverTimeMillis = 56L) }
    assertTrue(relay.pull(FluidWeatherSyncSpaces.PLACES, 1L, 10) is SyncPullResult.CursorExpired)

    // 6. 429 -> RetryLater, 503 / IOException -> Offline, 403 -> Rejected.
    nextGet = { SyncHttpResponse(429, """{"error":"rate_limited","retryAfter":12}""".toByteArray()) }
    assertEquals(SyncFailure.RetryLater(12_000L), assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) })

    nextGet = { SyncHttpResponse(503, """{"error":"unavailable"}""".toByteArray()) }
    assertEquals(SyncFailure.Offline, assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) })

    nextGet = { throw IOException("socket closed") }
    assertEquals(SyncFailure.Offline, assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) })

    nextGet = { SyncHttpResponse(403, """{"error":"forbidden","reason":"scope_missing"}""".toByteArray()) }
    val rejected403 = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals("scope_missing", rejected403.code)

    // 7. R35 prima di FW-01: TokenResult.NotAllowed -> Rejected("not_allowed") senza toccare HTTP.
    val callsBeforeNotAllowed = calls.size
    tokenResult = TokenResult.NotAllowed
    val notAllowed = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_NOT_ALLOWED, notAllowed.code)
    assertEquals(callsBeforeNotAllowed, calls.size)

    // 8. canSend() == false abortisce prima di chiedere token o aprire socket.
    tokenResult = TokenResult.Ok(fakeJwt("acc-1"), Long.MAX_VALUE)
    canSendFlag = false
    val aborted = assertThrowsRelay { relay.pull(FluidWeatherSyncSpaces.PLACES, 0L, 10) } as SyncFailure.Rejected
    assertEquals(PampaAccountSyncRelay.CODE_ABORTED, aborted.code)
    assertEquals(callsBeforeNotAllowed, calls.size)

    // 9. Spazio non valido (path traversal / separatore K4) rifiutato prima di HTTP.
    canSendFlag = true
    val badSpace = assertThrowsRelay { relay.pull(SyncSpaceId("weather_places/../evil"), 0L, 10) } as SyncFailure.Rejected
    assertEquals("invalid_space", badSpace.code)
  }

  @Test
  fun urlConnectionSyncHttpGetDisconnectsBlockingSocketImmediatelyOnCoroutineCancellation() = runBlocking {
    val enteredResponseCode = java.util.concurrent.CountDownLatch(1)
    val disconnected = java.util.concurrent.CountDownLatch(1)
    val http = UrlConnectionSyncHttp(
      baseUrl = "https://account.pampa-apps.com",
      connectionFactory = { url ->
        object : java.net.HttpURLConnection(url) {
          override fun connect() = Unit
          override fun usingProxy(): Boolean = false
          override fun disconnect() {
            disconnected.countDown()
          }
          override fun getResponseCode(): Int {
            enteredResponseCode.countDown()
            disconnected.await(5, java.util.concurrent.TimeUnit.SECONDS)
            throw IOException("socket disconnected on cancel")
          }
        }
      },
    )

    val job = launch(Dispatchers.IO) {
      http.get("/v1/sync/weather_places", token = fakeJwt("acc-1"), maxBytes = 1024L)
    }
    assertTrue("GET deve entrare in responseCode", enteredResponseCode.await(3, java.util.concurrent.TimeUnit.SECONDS))
    job.cancel()
    assertTrue("La cancellazione deve invocare subito connection.disconnect()", disconnected.await(3, java.util.concurrent.TimeUnit.SECONDS))
    withTimeout(3_000L) { job.join() }
    assertTrue(job.isCancelled)
  }

  @Test
  fun urlConnectionSyncHttpGetCancellationDisconnectsBeforeClosingBodyStream() = runBlocking {
    val enteredRead = java.util.concurrent.CountDownLatch(1)
    val disconnected = java.util.concurrent.CountDownLatch(1)
    val events = java.util.Collections.synchronizedList(mutableListOf<String>())
    val http = UrlConnectionSyncHttp(
      baseUrl = "https://account.pampa-apps.com",
      connectionFactory = { url ->
        object : java.net.HttpURLConnection(url) {
          override fun connect() = Unit
          override fun usingProxy(): Boolean = false
          override fun getResponseCode(): Int = 200
          override fun disconnect() {
            events += "disconnect"
            disconnected.countDown()
          }
          override fun getInputStream(): java.io.InputStream = object : java.io.InputStream() {
            override fun read(): Int {
              enteredRead.countDown()
              disconnected.await(5, java.util.concurrent.TimeUnit.SECONDS)
              throw IOException("body stream interrupted by disconnect")
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
              enteredRead.countDown()
              disconnected.await(5, java.util.concurrent.TimeUnit.SECONDS)
              throw IOException("body stream interrupted by disconnect")
            }
            override fun close() {
              // Simula Http1xStream di Android OkHttp: se close() viene chiamato PRIMA di disconnect()
              // tenterebbe I/O di drain sul socket vivo!
              assertTrue(
                "disconnect() DEVE precedere input.close() per non drenare il socket su Android OkHttp!",
                disconnected.count == 0L,
              )
              events += "close"
            }
          }
        }
      },
    )

    val job = launch(Dispatchers.IO) {
      http.get("/v1/sync/weather_places", token = fakeJwt("acc-1"), maxBytes = 1024L)
    }
    assertTrue("GET deve entrare nella lettura del body", enteredRead.await(3, java.util.concurrent.TimeUnit.SECONDS))
    job.cancel()
    assertTrue("La cancellazione deve invocare subito disconnect()", disconnected.await(3, java.util.concurrent.TimeUnit.SECONDS))
    withTimeout(3_000L) { job.join() }
    assertTrue(job.isCancelled)
    assertEquals("disconnect", events.firstOrNull())
    assertTrue("close deve seguire disconnect", events.indexOf("disconnect") < events.indexOf("close"))
  }

  private suspend fun assertThrowsSeal(block: suspend () -> Unit) {
    try {
      block()
      fail("Expected SyncSealException")
    } catch (_: SyncSealException) {
      // Expected
    }
  }

  private suspend fun assertThrowsRelay(block: suspend () -> Unit): SyncFailure {
    try {
      block()
      fail("Expected SyncRelayException")
    } catch (e: SyncRelayException) {
      return e.failure
    }
    error("unreachable")
  }
}
