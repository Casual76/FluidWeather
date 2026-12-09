package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.RemoteWipeSyncResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSpaceId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Ondata2bR36AccountSyncTest {

  @Test
  fun `FW-11 costante AccountProtocol What SYNC_DATA e' sync data`() {
    assertEquals("sync.data", AccountProtocol.What.SYNC_DATA)
  }

  @Test
  fun `FW-04 SystemSyncAccountPort usa RemoteWipeSyncResult fail-closed su Inconclusive e PendingWipe`() = runBlocking {
    val signedIn = AccountState.SignedIn(AccountProfile(id = "acc-A", displayName = "Ada", initials = "A", recovery = false))
    fun portFor(result: RemoteWipeSyncResult) = SystemSyncAccountPort(
      refreshClient = { signedIn },
      cachedState = { signedIn },
      storeHost = { null },
      storeCapabilities = { emptySet() },
      verifySameSignature = { false },
      transport = AccountTransport { _, _, _ -> CallResult.Missing },
      fetchSyncToken = { TokenResult.SignedOut },
      fetchAppKeys = { AppKeyResult.SignedOut },
      syncRemoteWipeLive = { result },
    )

    assertEquals(signedIn, portFor(RemoteWipeSyncResult.Confirmed(signedIn)).refreshStateStrict())
    assertEquals(AccountState.SignedOut, portFor(RemoteWipeSyncResult.Confirmed(AccountState.SignedOut)).refreshStateStrict())
    assertNull(portFor(RemoteWipeSyncResult.Inconclusive).refreshStateStrict())
    assertNull(portFor(RemoteWipeSyncResult.PendingWipe).refreshStateStrict())
  }

  @Test
  fun `FW-04 senza Pampa Store o con uno Store troppo vecchio lo stato resta definitivo come in R35`() = runBlocking {
    // R36: `syncRemoteWipe` risponde Inconclusive anche quando lo Store manca, ma pubblica NoStore/StoreTooOld.
    fun portFor(published: AccountState, host: StoreHost?) = SystemSyncAccountPort(
      refreshClient = { published },
      cachedState = { published },
      storeHost = { host },
      storeCapabilities = { emptySet() },
      verifySameSignature = { false },
      transport = AccountTransport { _, _, _ -> CallResult.Missing },
      fetchSyncToken = { TokenResult.SignedOut },
      fetchAppKeys = { AppKeyResult.SignedOut },
      syncRemoteWipeLive = { RemoteWipeSyncResult.Inconclusive },
    )
    val host = StoreHost("dev.pampa.store", "dev.pampa.store.account", "4.0")
    assertEquals("Store disinstallato: il gate d'avvio deve aprirsi", AccountState.NoStore, portFor(AccountState.NoStore, null).refreshStateStrict())
    assertNull("NoStore con un host noto e' una chiamata fallita: fail-closed", portFor(AccountState.NoStore, host).refreshStateStrict())
    val tooOld = AccountState.StoreTooOld("state")
    assertEquals(tooOld, portFor(tooOld, host).refreshStateStrict())
    assertNull(portFor(AccountState.SignedOut, host).refreshStateStrict())

    // Backup: l'uscita da remoto pendente e' «sistemata» negli stessi casi definitivi.
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, AccountState.NoStore, storeFound = false, callbacksStable = true))
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, tooOld, storeFound = true, callbacksStable = true))
    assertFalse(pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, AccountState.NoStore, storeFound = true, callbacksStable = true))
    assertFalse(pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, AccountState.SignedOut, storeFound = true, callbacksStable = true))
    assertFalse(pendingRemoteWipeSettled(RemoteWipeSyncResult.PendingWipe, AccountState.NoStore, storeFound = false, callbacksStable = true))
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(AccountState.SignedOut), AccountState.SignedOut, storeFound = true, callbacksStable = true))
    assertFalse(
      "Un handler onWiped partito durante la verifica: non ancora sistemato",
      pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(AccountState.SignedOut), AccountState.SignedOut, storeFound = true, callbacksStable = false),
    )
  }

  @Test
  fun `FW-12 PampaAppKeySealer respinge AppKeyResult Ok con accountId di un altro account`() = runBlocking {
    val sealer = PampaAppKeySealer(
      expectedAccountId = { "acc-A" },
      currentAccountId = { "acc-A" },
      packageName = "dev.pampa.fluidweather",
      fetchAppKeys = {
        AppKeyResult.Ok(
          current = 1,
          keys = mapOf(1 to ByteArray(32) { 7 }),
          accountId = "acc-B",
        )
      },
      confirmAccount = { true },
    )
    try {
      sealer.seal(
        SyncSealContext(SyncSpaceId("weather_places"), "rec-1", 1L),
        "hello".toByteArray(),
      )
      fail("Deve respingere AppKeyResult.Ok legato a un account diverso")
    } catch (e: SyncRelayException) {
      val rejected = e.failure as SyncFailure.Rejected
      assertEquals(PampaAccountSyncRelay.CODE_ABORTED, rejected.code)
    }
  }

  @Test
  fun `FW-12 PampaAccountSyncRelay respinge TokenResult Ok con accountId di un altro account`() = runBlocking {
    val fakePort = object : PampaSyncAccountPort {
      override suspend fun refreshStateStrict(): AccountState = AccountState.SignedOut
      override fun currentCachedState(): AccountState = AccountState.SignedOut
      override suspend fun syncToken(): TokenResult = TokenResult.Ok(
        token = "header.eyJzdWIiOiJhY2MtQSJ9.sig",
        expiresAtElapsed = 999_999L,
        accountId = "acc-B",
      )
      override suspend fun appKeys(): AppKeyResult = AppKeyResult.SignedOut
    }
    val fakeHttp = object : PampaSyncHttp {
      override suspend fun get(path: String, token: String, maxBytes: Long, canSend: (suspend () -> Boolean)?) =
        error("non deve chiamare rete con token di altro account")
      override suspend fun post(
        path: String,
        token: String,
        idempotencyKey: String,
        body: ByteArray,
        maxBytes: Long,
        canSend: (suspend () -> Boolean)?,
      ) = error("non deve chiamare rete")
    }
    val relay = PampaAccountSyncRelay(
      account = fakePort,
      http = fakeHttp,
      currentEpoch = { 1 },
      expectedAccountId = { "acc-A" },
      confirmAccount = { true },
    )
    try {
      relay.pull(SyncSpaceId("weather_places"), since = 0L, limit = 10)
      fail("Deve respingere TokenResult.Ok con accountId incoerente prima della rete")
    } catch (e: SyncRelayException) {
      val rejected = e.failure as SyncFailure.Rejected
      assertEquals(PampaAccountSyncRelay.CODE_ABORTED, rejected.code)
    }
  }
}
