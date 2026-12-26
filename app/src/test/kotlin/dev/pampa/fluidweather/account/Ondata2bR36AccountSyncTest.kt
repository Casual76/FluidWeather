package dev.pampa.fluidweather.account

import android.app.Application
import dev.antigravity.fluidengine.account.AccountCache
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AccountTransport
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.CallResult
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.PampaAccountClient
import dev.antigravity.fluidengine.account.RemoteWipeSyncResult
import dev.antigravity.fluidengine.account.StoreHost
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSealContext
import dev.antigravity.fluidengine.sync.SyncSpaceId
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ondata 2b (R36) e R37 · FW-13: il cancello d'avvio e il backup leggono `syncRemoteWipe()` col contratto R37. Le prove
 * col client vero dell'engine (`PampaAccountClient` con una copia locale in memoria) tengono vero il P0 di Ondata 2b: chi
 * ha usato il sync e poi disinstalla Pampa Store non resta su una schermata vuota.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class Ondata2bR36AccountSyncTest {

  @Test
  fun `FW-11 costante AccountProtocol What SYNC_DATA e' sync data`() {
    assertEquals("sync.data", AccountProtocol.What.SYNC_DATA)
  }

  @Test
  fun `FW-04 FW-13 SystemSyncAccountPort apre solo con Confirmed, anche NoStore e StoreTooOld, e chiude su Inconclusive e PendingWipe`() = runBlocking {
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
    // R37 · FW-13: «nessuno Store» e «Store troppo vecchio» sono esiti definitivi, confermati dall'engine.
    assertEquals(AccountState.NoStore, portFor(RemoteWipeSyncResult.Confirmed(AccountState.NoStore)).refreshStateStrict())
    val tooOld = AccountState.StoreTooOld("state")
    assertEquals(tooOld, portFor(RemoteWipeSyncResult.Confirmed(tooOld)).refreshStateStrict())
    assertNull(portFor(RemoteWipeSyncResult.Inconclusive).refreshStateStrict())
    assertNull(portFor(RemoteWipeSyncResult.PendingWipe).refreshStateStrict())
    // 2.2.1 · All'avvio le due cose restano distinte: chi non risponde non tiene chiusa l'app, un'uscita da finire si'.
    assertEquals(StartupAnswer.None, portFor(RemoteWipeSyncResult.Inconclusive).startupAnswer())
    assertEquals(StartupAnswer.ExitPending, portFor(RemoteWipeSyncResult.PendingWipe).startupAnswer())
    assertEquals(StartupAnswer.Settled(signedIn), portFor(RemoteWipeSyncResult.Confirmed(signedIn)).startupAnswer())
  }

  @Test
  fun `FW-13 R37 Inconclusive e' solo un guasto che passa - fail-closed anche se lo stato pubblicato dice NoStore o StoreTooOld`() = runBlocking {
    // Con la R37 l'engine dice `Inconclusive` solo con lo Store presente che non risponde: lo stato pubblicato in quel
    // momento puo' essere vecchio, e l'engine non ha guardato l'uscita da remoto rimasta a meta' (`exitPendingAt`).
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
    val tooOld = AccountState.StoreTooOld("state")
    assertNull("Inconclusive con NoStore pubblicato: si riprova", portFor(AccountState.NoStore, null).refreshStateStrict())
    assertNull("Inconclusive con NoStore e un host noto: si riprova", portFor(AccountState.NoStore, host).refreshStateStrict())
    assertNull("Inconclusive con StoreTooOld pubblicato (vecchio): si riprova", portFor(tooOld, host).refreshStateStrict())
    assertNull(portFor(AccountState.SignedOut, host).refreshStateStrict())

    // Backup: l'uscita da remoto e' «sistemata» solo con Confirmed e senza un gestore onWiped partito nel frattempo.
    assertFalse("Inconclusive non sistema niente, qualunque sia lo stato pubblicato", pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, callbacksStable = true))
    assertFalse(pendingRemoteWipeSettled(RemoteWipeSyncResult.PendingWipe, callbacksStable = true))
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(AccountState.NoStore), callbacksStable = true))
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(tooOld), callbacksStable = true))
    assertTrue(pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(AccountState.SignedOut), callbacksStable = true))
    assertFalse(
      "Un handler onWiped partito durante la verifica: non ancora sistemato",
      pendingRemoteWipeSettled(RemoteWipeSyncResult.Confirmed(AccountState.SignedOut), callbacksStable = false),
    )
  }

  /** Pampa Store finto dietro il provider: risponde come gli si dice, o non c'e'. */
  private class FakeStore {
    var installed = true
    var capabilities = listOf("state")
    var unavailable = false
    var signedIn = true
    var remoteExitAt: Long? = null
    val host = StoreHost("dev.pampa.store", "dev.pampa.store.account", "4.0")

    val transport = AccountTransport { _, method, _ ->
      if (!installed) return@AccountTransport CallResult.Missing
      when (method) {
        AccountProtocol.METHOD_NEGOTIATE -> CallResult.Ok(
          if (unavailable) {
            buildJsonObject {
              put("ok", false)
              put("reason", "unavailable")
            }
          } else {
            buildJsonObject { putJsonArray("capabilities") { capabilities.forEach { add(JsonPrimitive(it)) } } }
          },
        )
        AccountProtocol.METHOD_STATE -> CallResult.Ok(
          buildJsonObject {
            put("ok", true)
            put("signedIn", signedIn)
            if (signedIn) {
              put("accountId", "acc-A")
              put("displayName", "Ada")
            }
            remoteExitAt?.let { put("remoteExitAt", it) }
          },
        )
        else -> CallResult.Failed("nessuna risposta")
      }
    }
  }

  private class MemoryCache : AccountCache {
    val map = HashMap<String, String>()
    override suspend fun read(key: String): String? = map[key]
    override suspend fun write(key: String, value: String?) {
      if (value == null) map.remove(key) else map[key] = value
    }
  }

  private fun clientFor(store: FakeStore) = PampaAccountClient(
    locate = { if (store.installed) store.host else null },
    transport = store.transport,
    cache = MemoryCache(),
    elapsed = { 0L },
  )

  /** La porta di produzione, ma sul client vero dell'engine R37 invece che su `PampaAccount` (che vuole un Context). */
  private fun livePort(client: PampaAccountClient) = SystemSyncAccountPort(
    refreshClient = { client.refresh() },
    cachedState = { client.state.value },
    storeHost = { client.store },
    storeCapabilities = { client.storeCapabilities },
    verifySameSignature = { true },
    transport = AccountTransport { _, _, _ -> CallResult.Missing },
    fetchSyncToken = { TokenResult.SignedOut },
    fetchAppKeys = { AppKeyResult.SignedOut },
    syncRemoteWipeLive = { client.syncRemoteWipe() },
  )

  @Test
  fun `P0 Ondata 2b con la R37 vera - chi ha usato il sync e poi disinstalla Pampa Store apre il cancello d'avvio`() = runBlocking {
    val store = FakeStore()
    val client = clientFor(store)
    client.onWiped { }
    val port = livePort(client)
    assertTrue(port.refreshStateStrict() is AccountState.SignedIn)

    store.installed = false
    assertEquals("Store disinstallato: il cancello si apre su NoStore, niente schermata vuota", AccountState.NoStore, port.refreshStateStrict())
    assertEquals(AccountState.NoStore, client.state.value)
    // Il backup vede lo stesso esito: nessuna uscita da remoto resta da eseguire.
    assertTrue(pendingRemoteWipeSettled(client.syncRemoteWipe(), callbacksStable = true))
  }

  @Test
  fun `FW-13 R37 un'uscita da remoto rimasta a meta' tiene chiuso il cancello anche senza Store, poi si finisce e apre`() = runBlocking {
    val store = FakeStore()
    val client = clientFor(store)
    var failing = true
    var wipes = 0
    client.onWiped {
      wipes++
      if (failing) throw IOException("la pulizia non finisce")
    }
    val port = livePort(client)
    assertTrue(port.refreshStateStrict() is AccountState.SignedIn)

    // Lo Store dice «uscita da remoto»; la pulizia dell'app fallisce.
    store.signedIn = false
    store.remoteExitAt = 1_765_000_000_000L
    assertNull("uscita da pulire: il cancello resta chiuso", port.refreshStateStrict())

    // L'utente disinstalla Pampa Store: l'uscita vista non si dimentica.
    store.installed = false
    assertNull("Store sparito con l'uscita a meta': ancora chiuso", port.refreshStateStrict())

    // La pulizia riesce (la rifa' l'engine coi gestori registrati): il cancello si apre su NoStore.
    failing = false
    assertEquals(AccountState.NoStore, port.refreshStateStrict())
    assertTrue(wipes >= 3)
    assertEquals(AccountState.NoStore, port.refreshStateStrict())
  }

  @Test
  fun `FW-13 R37 con un'uscita a meta' e uno Store vecchio che poi non risponde il ripiego R36 non riapre il cancello`() = runBlocking {
    val store = FakeStore()
    val client = clientFor(store)
    var failing = true
    client.onWiped { if (failing) throw IOException("la pulizia non finisce") }
    val port = livePort(client)
    assertTrue(port.refreshStateStrict() is AccountState.SignedIn)

    store.signedIn = false
    store.remoteExitAt = 1_765_000_000_000L
    assertNull(port.refreshStateStrict())

    // Lo Store torna in una versione senza `state`: l'engine prova a finire l'uscita, fallisce, dice PendingWipe.
    store.capabilities = emptyList()
    assertNull(port.refreshStateStrict())
    assertEquals(AccountState.StoreTooOld("state"), client.state.value)

    // Lo Store risponde `unavailable`: l'uscita vista resta da finire (PendingWipe dalla 4.0.1, prima Inconclusive), con lo
    // stato pubblicato ancora StoreTooOld. Leggerlo come definitivo (il ripiego R36) aprirebbe il cancello d'avvio sui dati
    // da cancellare; leggerlo come «non risponde» li mostrerebbe dopo tre secondi.
    store.unavailable = true
    assertEquals(RemoteWipeSyncResult.PendingWipe, client.syncRemoteWipe())
    assertEquals(StartupAnswer.ExitPending, port.startupAnswer())
    assertEquals(AccountState.StoreTooOld("state"), client.state.value)
    assertNull("si riprova, mai lo stato vecchio", port.refreshStateStrict())
    assertFalse(
      pendingRemoteWipeSettled(RemoteWipeSyncResult.Inconclusive, callbacksStable = true),
    )

    // Lo Store risponde di nuovo e la pulizia riesce: Confirmed(StoreTooOld), il cancello si apre.
    store.unavailable = false
    failing = false
    assertEquals(AccountState.StoreTooOld("state"), port.refreshStateStrict())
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
