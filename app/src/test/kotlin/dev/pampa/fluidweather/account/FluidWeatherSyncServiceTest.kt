package dev.pampa.fluidweather.account

import dev.pampa.fluidweather.wear.FakeWatchTransport
import dev.pampa.fluidweather.wear.WatchArchive
import dev.pampa.fluidweather.wear.WatchPublisher
import android.database.sqlite.SQLiteException
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.foundation.SyncState
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.sync.SyncConfig
import dev.antigravity.fluidengine.sync.SyncDocument
import dev.antigravity.fluidengine.sync.SyncFailure
import dev.antigravity.fluidengine.sync.SyncField
import dev.antigravity.fluidengine.sync.SyncHlc
import dev.antigravity.fluidengine.sync.SyncPullResult
import dev.antigravity.fluidengine.sync.SyncPushBatch
import dev.antigravity.fluidengine.sync.SyncPushChange
import dev.antigravity.fluidengine.sync.SyncPushResult
import dev.antigravity.fluidengine.sync.SyncRelay
import dev.antigravity.fluidengine.sync.SyncRelayException
import dev.antigravity.fluidengine.sync.SyncSpaceId
import dev.antigravity.fluidengine.sync.SyncStore
import dev.antigravity.fluidengine.sync.SyncStoreTransaction
import dev.antigravity.fluidengine.sync.SyncValue
import dev.antigravity.fluidengine.sync.testing.FakeSyncRelay
import dev.pampa.fluidweather.awaitStartupStorageRecovery
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.feature.settings.SyncUiMode
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Prove end-to-end multi-dispositivo e regressioni di sicurezza/durabilita' per
 * [FluidWeatherSyncService] + [WipeSafeSyncStore] + [PampaAppKeySealer].
 */
class FluidWeatherSyncServiceTest {

  private lateinit var tempRoot: File

  @Before
  fun setUp() {
    tempRoot = Files.createTempDirectory("fw-sync-test").toFile()
  }

  @After
  fun tearDown() {
    tempRoot.deleteRecursively()
  }

  internal open class InMemoryGateway : FluidWeatherBackupGateway {
    var places: MutableList<Place> = mutableListOf()
    var routines: MutableList<RoutineWindow> = mutableListOf()
    var observations: MutableList<Observation> = mutableListOf()
    var units: UnitOverrides = UnitOverrides()
    var notifications: NotificationSettings = NotificationSettings()
    var homeLayout: List<String> = emptyList()
    var appearance: AppearanceSettings = AppearanceSettings()
    var sampling: SamplingSettings = SamplingSettings()
    var fusionOnly: String? = null
    var ariaIncludePage: Boolean = true
    var afterRestoreCalls: Int = 0
    var onBeforeReplacePlaces: ((List<Place>) -> Unit)? = null
    var onReplacePlaces: (() -> Unit)? = null
    var onReplaceRoutines: (() -> Unit)? = null
    var onRollbackPlaces: (() -> Unit)? = null

    override suspend fun readPlaces(): List<Place> = listOf(Place.gps()) + places.toList()
    override suspend fun replacePlaces(places: List<Place>) {
      val filtered = places.filterNot { it.isGps }
      onBeforeReplacePlaces?.invoke(filtered)
      this.places = filtered.toMutableList()
      onReplacePlaces?.invoke()
    }
    override suspend fun rollbackPlacesAndSelection(
      snapshotPlaces: List<Place>,
      writtenPlaces: List<Place>,
      previousSelectedPlaceId: Long,
      expectedSelectionVersion: Long,
    ) {
      onRollbackPlaces?.invoke()
      super.rollbackPlacesAndSelection(snapshotPlaces, writtenPlaces, previousSelectedPlaceId, expectedSelectionVersion)
    }
    override suspend fun readRoutines(): List<RoutineWindow> = routines.toList()
    override suspend fun replaceRoutines(routines: List<RoutineWindow>) {
      onReplaceRoutines?.invoke()
      this.routines = routines.toMutableList()
    }
    override suspend fun readObservations(): List<Observation> = observations.toList()
    override suspend fun mergeObservations(observations: List<Observation>): Set<Long> = emptySet()
    override suspend fun replaceObservations(observations: List<Observation>) {
      this.observations = observations.toMutableList()
    }
    override suspend fun readUnitOverrides(): UnitOverrides = units
    override suspend fun replaceUnitOverrides(overrides: UnitOverrides) {
      units = overrides
    }
    override suspend fun readNotificationSettings(): NotificationSettings = notifications
    override suspend fun replaceNotificationSettings(settings: NotificationSettings) {
      notifications = settings
    }
    override suspend fun readHomeLayoutOrder(): List<String> = homeLayout
    override suspend fun replaceHomeLayoutOrder(order: List<String>) {
      homeLayout = order.toList()
    }
    override suspend fun readAppearanceSettings(): AppearanceSettings = appearance
    override suspend fun replaceAppearanceSettings(settings: AppearanceSettings) {
      appearance = settings
    }
    override suspend fun readSamplingSettings(): SamplingSettings = sampling
    override suspend fun replaceSamplingSettings(settings: SamplingSettings) {
      sampling = settings
    }
    override suspend fun readFusionOnlyProviderId(): String? = fusionOnly
    override suspend fun replaceFusionOnlyProviderId(providerId: String?) {
      fusionOnly = providerId
    }
    override suspend fun readAriaIncludePageByDefault(): Boolean = ariaIncludePage
    override suspend fun replaceAriaIncludePageByDefault(include: Boolean) {
      ariaIncludePage = include
    }
    override suspend fun afterRestore() {
      afterRestoreCalls++
    }
  }

  internal class TestDevice(
    name: String,
    stateDir: File,
    val relay: SyncRelay,
    var accountState: AccountState,
    var appKeys: AppKeyResult,
    var clockMillis: () -> Long,
    var liveRefreshState: (suspend () -> AccountState?)? = null,
    /** Che cosa dice lo Store all'avvio; di serie quello che direbbe [liveRefreshState], e «non risponde» se tace. */
    val startupAnswer: (() -> StartupAnswer)? = null,
    val startupAnswerLimitMillis: Long = 60L,
    val backingStoreFactory: () -> SyncStore = { InMemorySyncStore() },
    val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    val syncConfig: SyncConfig = FluidWeatherSyncService.DEFAULT_SYNC_CONFIG,
    val gateway: InMemoryGateway = InMemoryGateway(),
    val manualSyncScope: kotlinx.coroutines.CoroutineScope? = null,
    localGateway: FluidWeatherBackupGateway = gateway,
  ) {
    val wipeGuard = DataWipeGuard()
    val storageReady = AtomicBoolean(true)
    val provisionalSeq = AtomicLong(0L)
    val scheduledSyncCount = AtomicInteger(0)
    val scheduledFollowupCount = AtomicInteger(0)
    val scheduledRetryAfterDelays = mutableListOf<Long>()
    val cancelledCount = AtomicInteger(0)
    val syncProvisionalEvents = mutableListOf<Boolean>()
    val deviceStateDir = File(stateDir, name).apply { mkdirs() }
    val syncStore = WipeSafeSyncStore(
      stateDir = deviceStateDir,
      storeFactory = backingStoreFactory,
      canOpenStore = { storageReady.get() && provisionalSeq.get() % 2L == 0L },
    )
    val accountPort = object : PampaSyncAccountPort {
      override suspend fun refreshStateStrict(): AccountState? =
        if (liveRefreshState != null) liveRefreshState!!.invoke() else accountState
      override suspend fun startupAnswer(): StartupAnswer = this@TestDevice.startupAnswer?.invoke() ?: super.startupAnswer()
      override fun currentCachedState(): AccountState = accountState
      override suspend fun syncToken(): TokenResult {
        val sub = (accountState as? AccountState.SignedIn)?.profile?.id ?: "acc-1"
        return TokenResult.Ok(Companion.testJwt(sub), Long.MAX_VALUE)
      }
      override suspend fun appKeys(): AppKeyResult = appKeys
    }
    val watchTransport = FakeWatchTransport()
    val archive = WatchArchive(deviceStateDir)
    val watchPublisher = WatchPublisher(archive, watchTransport)
    val service = FluidWeatherSyncService(
      onAccountSwitchClear = { archive.clear() },
      afterAccountSwitchClear = { watchPublisher.retryWithdrawal() },
      gateway = localGateway,
      account = accountPort,
      syncStore = syncStore,
      wipeGuard = wipeGuard,
      packageName = "dev.pampa.fluidweather",
      nodeProvider = { name },
      relayFactory = { expectedAccount, canSend, confirmAccount ->
        object : SyncRelay {
          override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
            val expected = expectedAccount() ?: throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED))
            if (!canSend() || !confirmAccount(expected)) {
              throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED))
            }
            return relay.pull(space, since, limit)
          }

          override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
            val expected = expectedAccount() ?: throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED))
            if (!canSend() || !confirmAccount(expected)) {
              throw SyncRelayException(SyncFailure.Rejected(PampaAccountSyncRelay.CODE_ABORTED))
            }
            return relay.push(space, batch)
          }
        }
      },
      sealerFactory = { expectedAccount, confirmAccount, expectedRoundKey ->
        PampaAppKeySealer(
          expectedAccountId = expectedAccount,
          currentAccountId = { (accountState as? AccountState.SignedIn)?.profile?.id },
          packageName = "dev.pampa.fluidweather",
          fetchAppKeys = { appKeys },
          confirmAccount = confirmAccount,
          expectedRoundKey = expectedRoundKey,
        )
      },
      isStorageReady = { storageReady.get() },
      provisionalSequence = { provisionalSeq.get() },
      onSyncProvisionalChanged = { active -> syncProvisionalEvents += active },
      scheduleBackgroundSync = { scheduledSyncCount.incrementAndGet() },
      scheduleFollowupSync = { scheduledFollowupCount.incrementAndGet() },
      scheduleRetryAfterSync = { delay -> scheduledRetryAfterDelays += delay },
      cancelBackgroundSync = { cancelledCount.incrementAndGet() },
      manualSyncScope = manualSyncScope,
      dispatcher = dispatcher,
      wall = clockMillis,
      config = syncConfig,
      startupAnswerLimitMillis = startupAnswerLimitMillis,
    )
  }

  private fun signedIn(id: String) = AccountState.SignedIn(AccountProfile(id, "$id@pampa.test", id, recovery = true))

  companion object {
    fun testJwt(sub: String): String {
      val enc = java.util.Base64.getUrlEncoder().withoutPadding()
      val hdr = enc.encodeToString("""{"alg":"EdDSA","typ":"at+jwt"}""".toByteArray(Charsets.UTF_8))
      val pay = enc.encodeToString("""{"sub":"$sub"}""".toByteArray(Charsets.UTF_8))
      return "$hdr.$pay.c2ln"
    }
  }

  @Test
  fun invalidLocalPlaceStopsBeforePublishingADeletion() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val cloud = MemorySyncRelay(now = { now })
    val dev = TestDevice("dev_read", tempRoot, cloud, signedIn("acc-1"), keys, { now })
    dev.gateway.places.add(Place(1L, "Prova", null, 0.0, 0.0))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    val before = cloud.counts(FluidWeatherSyncSpaces.PLACES)
    dev.gateway.places[0] = dev.gateway.places.single().copy(name = "")
    assertEquals(SyncRunOutcome.RetryableStorageIo, dev.service.runSync())
    assertEquals(before, cloud.counts(FluidWeatherSyncSpaces.PLACES))
  }

  @Test
  fun coldStartPullFirstPreservesCloudPreferencesAndMergesPreSignInPlacesWithE2eEncryption() = runTest {
    var now = 1_788_000_000_000L
    val sharedKey = PampaCrypto.random(32)
    val keys = AppKeyResult.Ok(current = 1, keys = mapOf(1 to sharedKey))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.places.add(Place(1L, "Firenze", "Toscana", 43.7731, 11.2556, "Europe/Rome"))
    devA.gateway.routines.add(
      RoutineWindow("r-mattina", "Mattina", setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), LocalTime.of(7, 30), LocalTime.of(9, 0)),
    )
    devA.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    devA.gateway.notifications = NotificationSettings(dailySummary = true, summaryHour = 8, summaryMinute = 30)
    devA.gateway.appearance = AppearanceSettings(manualLevel = GlassLevel.REDUCED, widgetStyle = WidgetStyle.APP_THEME)
    devA.gateway.sampling = SamplingSettings(mode = SamplingMode.RISPARMIO, continuousWhileOpen = true)

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(SyncUiMode.Active, devA.service.state.value.mode)

    val allRelayBytes = FluidWeatherSyncSpaces.ALL.flatMap { space ->
      relay.rows(space).mapNotNull { it.payload?.bytes?.decodeToString() }
    }.joinToString("\n")
    assertFalse(allRelayBytes.contains("Firenze"))
    assertFalse(allRelayBytes.contains("Mattina"))
    assertFalse(allRelayBytes.contains("FAHRENHEIT"))

    now += 60_000L
    devB.gateway.places.add(Place(1L, "Milano", "Lombardia", 45.4642, 9.1900, "Europe/Rome"))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    assertEquals(TemperatureUnit.FAHRENHEIT, devB.gateway.units.temperature)
    assertTrue(devB.gateway.notifications.dailySummary)
    assertEquals(8, devB.gateway.notifications.summaryHour)
    assertEquals(GlassLevel.REDUCED, devB.gateway.appearance.manualLevel)
    assertEquals(WidgetStyle.APP_THEME, devB.gateway.appearance.widgetStyle)
    assertEquals(SamplingMode.RISPARMIO, devB.gateway.sampling.mode)
    assertEquals(setOf("Firenze", "Milano"), devB.gateway.places.map { it.name }.toSet())
    assertEquals(listOf("Mattina"), devB.gateway.routines.map { it.name })
    assertTrue(devB.gateway.afterRestoreCalls >= 1)

    now += 1_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(setOf("Firenze", "Milano"), devA.gateway.places.map { it.name }.toSet())
    assertEquals(TemperatureUnit.FAHRENHEIT, devA.gateway.units.temperature)
  }

  @Test
  fun voluntaryAccountSwitchAToBWithoutRemoteWipeNeverUploadsADataToBAndReplacesLocal() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })
    val relayB = MemorySyncRelay(now = { now })
    var activeRelay: SyncRelay = relayA

    val dev = TestDevice(
      name = "dev_switch",
      stateDir = tempRoot,
      relay = object : SyncRelay {
        override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = activeRelay.pull(space, since, limit)
        override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = activeRelay.push(space, batch)
      },
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
    )

    // Account A ha localita', Momenti e preferenze personalizzate e sincronizza.
    dev.gateway.places.add(Place(1L, "FirenzeSegretaA", "Toscana", 43.7731, 11.2556))
    dev.gateway.routines.add(
      RoutineWindow("r-a", "RoutineDiA", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(9, 0)),
    )
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    dev.gateway.appearance = AppearanceSettings(manualLevel = GlassLevel.REDUCED)
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    // Uscita VOLONTARIA di A: le copie locali restano in Room/DataStore (nessun remote wipe!).
    dev.accountState = AccountState.SignedOut
    assertEquals(SyncRunOutcome.SignedOut, dev.service.runSync())
    assertEquals(listOf("FirenzeSegretaA"), dev.gateway.places.map { it.name })

    // Accesso di Account B (cloud vuoto!): NON deve MAI caricare i dati locali di A su relayB!
    activeRelay = relayB
    dev.accountState = signedIn("acc-B")
    dev.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    assertTrue("relayB places deve restare vuoto", relayB.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())
    assertTrue("relayB routines deve restare vuoto", relayB.rows(FluidWeatherSyncSpaces.ROUTINES).isEmpty())
    assertTrue("relayB preferences deve restare vuoto", relayB.rows(FluidWeatherSyncSpaces.PREFERENCES).isEmpty())
    // E lo storage locale viene pulito allo stato cloud/default di B.
    assertTrue("le localita' di A non devono restare visibili a B", dev.gateway.places.isEmpty())
    assertTrue("i Momenti di A non devono restare visibili a B", dev.gateway.routines.isEmpty())
    assertEquals(null, dev.gateway.units.temperature)
    assertEquals(AppearanceSettings().manualLevel, dev.gateway.appearance.manualLevel)

    // Anche un secondo giro di B non carica nulla di A; poi una nuova aggiunta di B sincronizza normalmente.
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(relayB.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())
    dev.gateway.places.add(Place(50L, "TorinoDiB", "Piemonte", 45.0703, 7.6869))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(1, relayB.rows(FluidWeatherSyncSpaces.PLACES).size)
  }

  @Test
  fun voluntarySwitchAfterR35PendingStoreGrantAlsoNeverUploadsADataToB() = runTest {
    val now = 1_788_000_000_000L
    val keyB = PampaCrypto.random(32)
    val relayB = MemorySyncRelay(now = { now })

    val dev = TestDevice(
      name = "dev_r35_switch",
      stateDir = tempRoot,
      relay = relayB,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.NotAllowed, // R35 prima di FW-01
      clockMillis = { now },
    )
    dev.gateway.places.add(Place(1L, "LocalitaR35DiA", null, 44.0, 11.0))
    assertEquals(SyncRunOutcome.PendingStoreGrant, dev.service.runSync())

    // Uscita volontaria di A e login di B dopo aggiornamento R36: B non carica LocalitaR35DiA!
    dev.accountState = signedIn("acc-B")
    dev.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(relayB.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())
    assertTrue(dev.gateway.places.isEmpty())
  }

  @Test
  fun voluntaryAccountSwitchDuringLocalApplyRollsBackWrittenDomainsAndClearsSyncing() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })

    val devA1 = TestDevice("dev_a1", tempRoot, relayA, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })
    devA1.gateway.places.add(Place(1L, "FirenzeCloudA", "Toscana", 43.7731, 11.2556))
    devA1.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertTrue(devA1.service.runSync() is SyncRunOutcome.Synced)

    var liveState: AccountState = signedIn("acc-A")
    val devA2 = TestDevice(
      name = "dev_a2",
      stateDir = tempRoot,
      relay = relayA,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
      liveRefreshState = { liveState },
    )
    // Stato preesistente locale prima dell'apply:
    devA2.gateway.places.add(Place(9L, "OrigineLocale", null, 45.0, 9.0))
    devA2.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)

    // Simula un cambio account volontario A -> B esattamente durante la scrittura Room di apply!
    devA2.gateway.onReplacePlaces = {
      liveState = signedIn("acc-B")
      devA2.accountState = signedIn("acc-B")
      devA2.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    }

    val outcome = devA2.service.runSync()
    assertEquals(SyncRunOutcome.WipedOrSwitched, outcome)
    // Rollback post-commit: le righe di FirenzeCloudA sono state annullate e lo stato non resta su SYNCING!
    assertEquals(listOf("OrigineLocale"), devA2.gateway.places.map { it.name })
    assertEquals(TemperatureUnit.CELSIUS, devA2.gateway.units.temperature)
    assertNotEquals(SyncState.SYNCING, devA2.service.state.value.status.state)
  }

  @Test
  fun latePostCommitConfirmationRollsBackAndRetriesBeforeTheLateAnswer() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val cloud = MemorySyncRelay(now = { now })
    val peer = TestDevice("peer_slow", tempRoot, cloud, signedIn("acc-1"), keys, { now })
    peer.gateway.places.add(Place(1L, "Prova", null, 0.0, 0.0))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    val dev = TestDevice("dev_slow", tempRoot, cloud, signedIn("acc-1"), keys, { now },
      dispatcher = StandardTestDispatcher(testScheduler), startupAnswerLimitMillis = 100L)
    var late = false
    dev.gateway.onReplacePlaces = {
      dev.liveRefreshState = {
        withContext(NonCancellable) { delay(5_000L); late = true }
        signedIn("acc-1")
      }
    }

    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertTrue(dev.gateway.places.isEmpty())
    assertFalse(dev.service.isSyncProvisional())
    dev.gateway.onReplacePlaces = null
    dev.liveRefreshState = null
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("Prova"), dev.gateway.places.map { it.name })
    assertFalse(late)
    dev.accountState = signedIn("acc-2")
    assertTrue(dev.service.completeAccountSwitchLocallyIfNeeded("acc-2"))
    assertFalse(late)
    testScheduler.advanceUntilIdle()
    assertTrue(late)
    assertTrue(dev.gateway.places.isEmpty())
  }

  @Test
  fun partialSpaceFailureStillAppliesSucceededSpacesLocally() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_a", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "Firenze", null, 43.77, 11.25))
    devA.gateway.routines.add(RoutineWindow("r1", "Sera", setOf(DayOfWeek.FRIDAY), LocalTime.of(18, 0), LocalTime.of(20, 0)))
    devA.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    // Su B fallisce SOLO `weather_places`, mentre `weather_routines` e `weather_preferences` riescono!
    val partialRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (space == FluidWeatherSyncSpaces.PLACES) throw SyncRelayException(SyncFailure.Offline)
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PLACES) throw SyncRelayException(SyncFailure.Offline)
        return innerRelay.push(space, batch)
      }
    }
    val devB = TestDevice("dev_b", tempRoot, partialRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertEquals(SyncRunOutcome.RetryableOffline, devB.service.runSync())
    // Momenti e preferenze sono gia' stati applicati localmente nonostante il fallimento di places!
    assertEquals(listOf("Sera"), devB.gateway.routines.map { it.name })
    assertEquals(TemperatureUnit.FAHRENHEIT, devB.gateway.units.temperature)
    assertTrue(devB.gateway.places.isEmpty())
  }

  @Test
  fun failedPushFollowedByLocalDeleteNeverUploadsOrResurrectsPlace() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    var failPush = true
    val gatedRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (failPush) throw SyncRelayException(SyncFailure.Offline)
        return innerRelay.push(space, batch)
      }
    }
    val dev = TestDevice("dev_del", tempRoot, gatedRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "Effimera", null, 42.0, 12.0))

    // Primo giro: pull riesce, cattura Effimera nel journal, poi il push fallisce offline.
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertTrue(innerRelay.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())

    // L'utente elimina Effimera prima del retry.
    dev.gateway.places.clear()
    failPush = false
    now += 2_000L

    // Retry: Effimera non deve essere resuscitata in Room e sul relay non deve restare alcuna riga viva!
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(dev.gateway.places.isEmpty())
    assertTrue(
      "Sul relay non deve restare alcuna riga viva di Effimera",
      innerRelay.rows(FluidWeatherSyncSpaces.PLACES).none { !it.deleted },
    )
    // Anche un secondo dispositivo che sincronizza dal relay non vede mai Effimera.
    val dev2 = TestDevice("dev_del_peer", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(dev2.gateway.places.isEmpty())
  }

  @Test
  fun crashAfterFullRescanCompactionRemovesStaleRoomRowInsteadOfRecreatingIt() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val persistentMemStore = InMemorySyncStore()

    val devA = TestDevice(
      "dev_a_crash",
      tempRoot,
      relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { persistentMemStore },
    )
    val devB = TestDevice("dev_b_crash", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.places.add(Place(1L, "Venezia", "Veneto", 45.4408, 12.3155))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // B cancella Venezia e dopo 95 giorni il relay pota la lapide.
    devB.gateway.places.clear()
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    now += 95L * 24 * 60 * 60 * 1000
    assertTrue(relay.purge() >= 1)

    // Simula crash su A DOPO che il full rescan + compaction ha tolto il record da SyncStore
    // ma PRIMA che applySpacesToLocal potesse togliere Venezia da Room!
    val recId = devA.syncStore.readMetadata(devA.syncStore.currentGeneration(), "acc-1")!!.placeIdToRecordId[1L]!!
    persistentMemStore.transaction {
      removeRecord(FluidWeatherSyncSpaces.PLACES.value, recId)
    }
    assertEquals(listOf("Venezia"), devA.gateway.places.map { it.name })

    // Riavvio (nuovo servizio sullo stesso stateDir + store): NON deve ricreare Venezia, deve rimuoverla da Room!
    val devARestarted = TestDevice(
      "dev_a_crash",
      tempRoot,
      relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { persistentMemStore },
    )
    devARestarted.gateway.places.add(Place(1L, "Venezia", "Veneto", 45.4408, 12.3155))
    assertTrue(devARestarted.service.runSync() is SyncRunOutcome.Synced)
    assertTrue("Venezia deve essere eliminata, non resuscitata", devARestarted.gateway.places.isEmpty())
    assertTrue(relay.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())
  }

  @Test
  fun parkedUnreadableCloudProfilePreservesPullFirstAndRetriesBeforeParking() = runTest {
    var now = 1_788_000_000_000L
    val k1 = PampaCrypto.random(32)
    val k2 = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    // Dispositivo 1 (epoca 2) carica preferenze personalizzate (°F, 08:45).
    val dev1 = TestDevice(
      "dev_ep2",
      tempRoot,
      relay,
      accountState = signedIn("acc-1"),
      appKeys = AppKeyResult.Ok(2, mapOf(1 to k1, 2 to k2)),
      clockMillis = { now },
    )
    dev1.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    dev1.gateway.notifications = NotificationSettings(dailySummary = true, summaryHour = 8, summaryMinute = 45)
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)

    // Dispositivo 2 nuovo ha solo epoca 1 (chiave epoca 2 in ritardo):
    // i primi 2 giri devono dare RetryableUnreadable (per i brevi retry del worker R35),
    // il 3° parcheggia `profile_v1` SENZA scrivere i default locali sopra il profilo cloud!
    now += 60_000L
    val dev2 = TestDevice(
      "dev_ep1",
      tempRoot,
      relay,
      accountState = signedIn("acc-1"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to k1)),
      clockMillis = { now },
    )
    assertEquals(SyncRunOutcome.RetryableUnreadable, dev2.service.runSync())
    assertEquals(SyncRunOutcome.RetryableUnreadable, dev2.service.runSync())
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced) // ora `profile_v1` e' parcheggiato
    // Verifica che il relay abbia ancora la sola versione 1 di dev1 (mai sovrascritta dai default di dev2!).
    assertEquals(1L, relay.rows(FluidWeatherSyncSpaces.PREFERENCES).single().version)

    // Arriva la chiave epoca 2 su dev2: al giro successivo `profile_v1` si apre e applica °F + 08:45!
    now += 10_000L
    dev2.appKeys = AppKeyResult.Ok(2, mapOf(1 to k1, 2 to k2))
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.FAHRENHEIT, dev2.gateway.units.temperature)
    assertEquals(8, dev2.gateway.notifications.summaryHour)
    assertEquals(45, dev2.gateway.notifications.summaryMinute)
  }

  @Test
  fun concurrentRoutineTimeEditsNeverProduceDegenerateWindowAndReintroducingSameIdWorks() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_ra", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_rb", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.routines.add(
      RoutineWindow("commute", "Ufficio", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(10, 0)),
    )
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // Offline: A porta l'inizio a 09:00 (09:00-10:00), B porta la fine a 09:00 (08:00-09:00).
    // Con finestra atomica `win`, converge sempre a una finestra valida (MAI 09:00-09:00 scartata!).
    now += 5_000L
    devA.gateway.routines[0] = devA.gateway.routines[0].copy(start = LocalTime.of(9, 0))
    now += 5_000L
    devB.gateway.routines[0] = devB.gateway.routines[0].copy(end = LocalTime.of(9, 0))

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    assertEquals(1, devA.gateway.routines.size)
    assertEquals(1, devB.gateway.routines.size)
    assertNotEquals(devA.gateway.routines.single().start, devA.gateway.routines.single().end)
    assertEquals(devA.gateway.routines.single(), devB.gateway.routines.single())

    // Cancellazione di `commute` e reintroduzione dello STESSO routine.id entro 90 giorni:
    // usa un nuovo recordId opaco, quindi non urta la lapide e sincronizza su B!
    now += 5_000L
    devA.gateway.routines.clear()
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.gateway.routines.isEmpty())

    now += 5_000L
    devA.gateway.routines.add(
      RoutineWindow("commute", "Ufficio Nuovo", setOf(DayOfWeek.TUESDAY), LocalTime.of(7, 30), LocalTime.of(8, 30)),
    )
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("Ufficio Nuovo"), devB.gateway.routines.map { it.name })
  }

  @Test
  fun concurrentPlaceRenameReorderRoutineEditAndWidgetIdNonReuseArePreserved() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    var mutateDuringPull: (() -> Unit)? = null
    val interceptRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (space == FluidWeatherSyncSpaces.PLACES) {
          mutateDuringPull?.invoke()
          mutateDuringPull = null
        }
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult =
        innerRelay.push(space, batch)
    }

    val devA = TestDevice("dev_ca", tempRoot, interceptRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_cb", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.places.add(Place(1L, "Firenze", "Toscana", 43.7731, 11.2556))
    devA.gateway.places.add(Place(2L, "Milano", "Lombardia", 45.4642, 9.1900))
    devA.gateway.routines.add(RoutineWindow("r1", "Mattina", setOf(DayOfWeek.MONDAY), LocalTime.of(7, 0), LocalTime.of(8, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // Durante l'I/O di rete di A: l'utente rinomina Firenze, inverte l'ordine [Milano, Firenze],
    // e sposta l'orario del Momento Mattina -> nessuna modifica deve essere sovrascritta!
    val followupsBefore = devA.scheduledFollowupCount.get()
    mutateDuringPull = {
      devA.gateway.places[0] = devA.gateway.places[0].copy(name = "Firenze Centro")
      val first = devA.gateway.places.removeAt(0)
      devA.gateway.places.add(first) // ora [Milano, Firenze Centro]
      devA.gateway.routines[0] = devA.gateway.routines[0].copy(start = LocalTime.of(6, 30))
    }
    now += 5_000L
    val out = devA.service.runSync() as SyncRunOutcome.Synced
    assertTrue(out.needsFollowupSync)
    assertTrue(devA.scheduledFollowupCount.get() > followupsBefore)
    assertEquals(listOf("Milano", "Firenze Centro"), devA.gateway.places.map { it.name })
    assertEquals(LocalTime.of(6, 30), devA.gateway.routines.single().start)

    // Widget target safety: B rimuove la citta' con il suo ID, A aggiunge Genova -> su B Genova
    // riceve un nuovo ID sintetico strettamente maggiore, MAI l'ID della citta' eliminata!
    val oldBIds = devB.gateway.places.map { it.id }.toSet()
    devB.gateway.places.clear()
    now += 5_000L
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    devA.gateway.places.add(Place(3L, "Genova", "Liguria", 44.4056, 8.9463))
    now += 5_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    val genovaOnB = devB.gateway.places.single { it.name == "Genova" }
    assertFalse("L'ID della citta' eliminata non va mai riusato", genovaOnB.id in oldBIds)
    assertTrue(genovaOnB.id >= FluidWeatherSyncService.SYNTHETIC_PLACE_ID_BASE)
  }

  @Test
  fun dedupTransfersLocalPlaceIdToWinnerPreservingWidgetTarget() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_da", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_db", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // A crea Roma per primo (stamp piu' vecchio -> perdente nella dedup), B crea Roma dopo (vincitore).
    now += 5_000L
    devA.gateway.places.add(Place(10L, "Roma", "Lazio", 41.9028, 12.4964))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    now += 10_000L
    devB.gateway.places.add(Place(20L, "Roma", "Lazio", 41.9029, 12.4965))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    // Su A l'ID locale 10L (eventualmente agganciato da un widget) resta preservato sul vincitore!
    assertEquals(1, devA.gateway.places.size)
    assertEquals(10L, devA.gateway.places.single().id)
    assertEquals(1, devB.gateway.places.size)
  }

  @Test
  fun restoreTransitionDuringInFlightRoundAbortsSendEvenAfterSequenceReturnsEven() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    lateinit var dev: TestDevice
    var pushedAfterRestore = false
    val spyRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        // Simula un restore completato (0 -> 1 -> 2, di nuovo pari!) durante il giro di sync.
        if (dev.provisionalSeq.get() == 0L) {
          dev.provisionalSeq.set(1L)
          dev.provisionalSeq.set(2L)
        }
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        pushedAfterRestore = true
        return innerRelay.push(space, batch)
      }
    }
    dev = TestDevice("dev_seq", tempRoot, spyRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "StaleBeforeRestore", null, 45.0, 9.0))

    assertEquals(SyncRunOutcome.WipedOrSwitched, dev.service.runSync())
    assertFalse("Uno snapshot pre-restore non deve mai essere inviato dopo seq 0->1->2", pushedAfterRestore)
    assertNotEquals(SyncState.SYNCING, dev.service.state.value.status.state)
  }

  @Test
  fun unknownRemoteEnumValuesPreserveCurrentLocalPreferences() {
    val current = SyncedPrefsSnapshot(
      unitTemperature = TemperatureUnit.FAHRENHEIT.name,
      unitWind = null,
      unitPressure = null,
      unitPrecipitation = null,
      unitDistance = null,
      notifNowcastAlert = true,
      notifPrecipitation = true,
      notifOfficialAlerts = true,
      notifDailySummary = true,
      notifSummaryHour = 8,
      notifSummaryMinute = 15,
      homeLayoutOrder = listOf("a", "b"),
      appearAutoGlass = false,
      appearManualLevel = GlassLevel.REDUCED.name,
      appearReduceOnPowerSave = true,
      appearGlassMotionLight = false,
      appearWidgetStyle = WidgetStyle.APP_THEME.name,
      samplingMode = SamplingMode.RISPARMIO.name,
      samplingContinuousWhileOpen = true,
      fusionOnlyProviderId = "open_meteo",
      ariaIncludePageByDefault = false,
    )
    val stamp = SyncHlc(1000L, 0, "future")
    val doc = SyncDocument(
      fields = mapOf(
        "u_temp" to SyncField(SyncValue.Text("KELVIN_FUTURE"), stamp),
        "a_level" to SyncField(SyncValue.Text("HYPER_GLASS"), stamp),
        "a_widget" to SyncField(SyncValue.Text("HOLOGRAPHIC"), stamp),
        "s_mode" to SyncField(SyncValue.Text("QUANTUM"), stamp),
        "f_only" to SyncField(SyncValue.Text("unknown_future_provider"), stamp),
      ),
    )
    val decoded = FluidWeatherSyncService.decodePrefs(doc, fallback = current)
    assertEquals(TemperatureUnit.FAHRENHEIT.name, decoded.unitTemperature)
    assertEquals(GlassLevel.REDUCED.name, decoded.appearManualLevel)
    assertEquals(WidgetStyle.APP_THEME.name, decoded.appearWidgetStyle)
    assertEquals(SamplingMode.RISPARMIO.name, decoded.samplingMode)
    assertEquals("open_meteo", decoded.fusionOnlyProviderId)
  }

  @Test
  fun ondata2bNoisePrefsFallBackToLocalWhenMissingOrOutOfRange() {
    // Un dispositivo ancora in 2a non scrive i campi 2b: non devono azzerare le scelte locali.
    val current = SyncedPrefsSnapshot(
      unitTemperature = null,
      unitWind = null,
      unitPressure = null,
      unitPrecipitation = null,
      unitDistance = null,
      notifNowcastAlert = true,
      notifPrecipitation = true,
      notifOfficialAlerts = true,
      notifDailySummary = true,
      notifSummaryHour = 8,
      notifSummaryMinute = 15,
      homeLayoutOrder = emptyList(),
      appearAutoGlass = true,
      appearManualLevel = GlassLevel.REDUCED.name,
      appearReduceOnPowerSave = false,
      appearGlassMotionLight = true,
      appearWidgetStyle = WidgetStyle.APP_THEME.name,
      samplingMode = SamplingMode.RISPARMIO.name,
      samplingContinuousWhileOpen = false,
      fusionOnlyProviderId = null,
      ariaIncludePageByDefault = true,
      notifQuietEnabled = true,
      notifQuietStartHour = 21,
      notifQuietEndHour = 6,
      notifDailyBudget = 5,
      notifRoutineMoments = false,
    )
    val missing = FluidWeatherSyncService.decodePrefs(SyncDocument(fields = emptyMap()), fallback = current)
    assertTrue(missing.notifQuietEnabled)
    assertEquals(21, missing.notifQuietStartHour)
    assertEquals(6, missing.notifQuietEndHour)
    assertEquals(5, missing.notifDailyBudget)
    assertFalse(missing.notifRoutineMoments)

    val stamp = SyncHlc(1000L, 0, "future")
    val outOfRange = FluidWeatherSyncService.decodePrefs(
      SyncDocument(
        fields = mapOf(
          "n_q_start" to SyncField(SyncValue.Integer(24L), stamp),
          "n_q_end" to SyncField(SyncValue.Integer(-1L), stamp),
          "n_budget" to SyncField(SyncValue.Integer(99L), stamp),
        ),
      ),
      fallback = current,
    )
    assertEquals(21, outOfRange.notifQuietStartHour)
    assertEquals(6, outOfRange.notifQuietEndHour)
    assertEquals(5, outOfRange.notifDailyBudget)
  }

  @Test
  fun ondata2bNoisePrefsTravelLiveAndTooFrequentBiasStaysOnTheDevice() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_na", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_nb", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    now += 10_000L
    // Sul telefono si sceglie la fascia silenziosa; il tablet intanto si e' adattato a «Troppo frequente».
    devA.gateway.notifications = devA.gateway.notifications.copy(
      quietHoursEnabled = true,
      quietStartHour = 23,
      quietEndHour = 6,
      dailyOrdinaryBudget = 4,
      routineMoments = false,
    )
    devB.gateway.notifications = devB.gateway.notifications.copy(tooFrequentBias = 2)
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    now += 1_000L
    val outB = devB.service.runSync()
    assertTrue(outB is SyncRunOutcome.Synced)
    assertFalse("Il bias locale non e' una modifica concorrente: niente giro di sync in piu'", (outB as SyncRunOutcome.Synced).needsFollowupSync)

    val onB = devB.gateway.notifications
    assertTrue(onB.quietHoursEnabled)
    assertEquals(23, onB.quietStartHour)
    assertEquals(6, onB.quietEndHour)
    assertEquals(4, onB.dailyOrdinaryBudget)
    assertFalse(onB.routineMoments)
    assertEquals("L'adattamento resta del tablet", 2, onB.tooFrequentBias)

    now += 1_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals("Il bias non viaggia", 0, devA.gateway.notifications.tooFrequentBias)
  }

  @Test
  fun concurrentOfflinePreferenceEditsMergeFieldByField() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_pa", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_pb", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    now += 10_000L
    devA.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    devB.gateway.notifications = devB.gateway.notifications.copy(dailySummary = true, summaryHour = 9, summaryMinute = 15)

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    now += 1_000L
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    now += 1_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    assertEquals(TemperatureUnit.FAHRENHEIT, devA.gateway.units.temperature)
    assertEquals(TemperatureUnit.FAHRENHEIT, devB.gateway.units.temperature)
    assertEquals(9, devA.gateway.notifications.summaryHour)
    assertEquals(15, devB.gateway.notifications.summaryMinute)
  }

  @Test
  fun offlineQueueIdempotentRetryAndCursorExpiryFullResync() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val memRelay = MemorySyncRelay(now = { now })
    val fakeRelay = FakeSyncRelay(memRelay)

    val devA = TestDevice("dev_oa", tempRoot, fakeRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_ob", tempRoot, memRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    fakeRelay.online = false
    devA.gateway.ariaIncludePage = false
    assertEquals(SyncRunOutcome.RetryableOffline, devA.service.runSync())
    assertEquals(SyncState.OFFLINE, devA.service.state.value.status.state)
    assertTrue(devA.service.state.value.pendingChanges > 0)

    fakeRelay.online = true
    fakeRelay.dropResponses = 1
    assertEquals(SyncRunOutcome.RetryableOffline, devA.service.runSync())
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(0, devA.service.state.value.pendingChanges)
    assertEquals(SyncState.IDLE, devA.service.state.value.status.state)

    devB.gateway.places.add(Place(1L, "Napoli", "Campania", 40.8518, 14.2681))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    devB.gateway.places.clear()
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    now += 95L * 24 * 60 * 60 * 1000
    assertTrue(memRelay.purge() >= 1)

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devA.gateway.places.isEmpty())
    assertFalse(devB.gateway.ariaIncludePage)
  }

  @Test
  fun remoteWipeClearsDiskStrictlyAndInvalidatesPreWipeHandles() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })

    val dev = TestDevice(
      name = "dev_wipe",
      stateDir = tempRoot,
      relay = relayA,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
    )
    dev.gateway.places.add(Place(1L, "Firenze", "Toscana", 43.7731, 11.2556))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(dev.syncStore.metaFile.exists())

    val oldHandle = dev.syncStore.handleFor(dev.syncStore.currentGeneration(), "acc-A")
    dev.wipeGuard.wipe {
      dev.gateway.places.clear()
      dev.service.wipeLocalSyncStateStrict()
    }
    assertFalse(dev.syncStore.metaFile.exists())
    assertFalse(dev.syncStore.dbFile.exists())
    assertTrue(dev.cancelledCount.get() >= 1)
    assertEquals(SyncUiMode.SignedOut, dev.service.state.value.mode)

    val invalidated = runCatching { oldHandle.transaction { spaces() } }.exceptionOrNull()
    assertTrue(invalidated is SyncStoreInvalidatedException)
  }

  @Test
  fun accountSwitchImmediatelyClearsSharedStoresEvenWhenBIsPendingGrantOrOffline() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })

    val dev = TestDevice(
      name = "dev_immediate_clear",
      stateDir = tempRoot,
      relay = relayA,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
    )
    dev.gateway.places.add(Place(1L, "FirenzePrivataA", "Toscana", 43.7731, 11.2556))
    dev.gateway.routines.add(RoutineWindow("r-a", "RoutineA", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(9, 0)))
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    // A esce volontariamente, B entra su R35 (`AppKeyResult.NotAllowed` / PendingStoreGrant):
    // prima ancora di tornare PendingStoreGrant, gli store locali di A vengono SVUOTATI!
    dev.accountState = signedIn("acc-B")
    dev.appKeys = AppKeyResult.NotAllowed
    assertEquals(SyncRunOutcome.PendingStoreGrant, dev.service.runSync())
    assertTrue("B non deve mai vedere le localita' di A", dev.gateway.places.isEmpty())
    assertTrue("B non deve mai vedere i Momenti di A", dev.gateway.routines.isEmpty())
    assertEquals(null, dev.gateway.units.temperature)
  }

  @Test
  fun partialApplyErrorRollsBackAlreadyCommittedPlaces() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_err_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "FirenzeRemota", null, 43.77, 11.25))
    devA.gateway.routines.add(RoutineWindow("r1", "Sera", setOf(DayOfWeek.FRIDAY), LocalTime.of(18, 0), LocalTime.of(19, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val devB = TestDevice("dev_err_b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devB.gateway.places.add(Place(9L, "LocaleOriginale", null, 45.0, 9.0))
    // Inietta IOException durante replaceRoutines DOPO che Room ha gia' committato FirenzeRemota!
    devB.gateway.onReplaceRoutines = { throw IOException("DataStore disk full") }

    assertEquals(SyncRunOutcome.RetryableStorageIo, devB.service.runSync())
    // Le localita' committate da Room devono essere state annullate dal rollback atomico!
    assertEquals(listOf("LocaleOriginale"), devB.gateway.places.map { it.name })
    assertTrue("Rollback riuscito mantiene syncStorageReady=true", devB.service.syncStorageReady.value)
    assertNotEquals(SyncState.SYNCING, devB.service.state.value.status.state)
  }

  @Test
  fun untransmittedFailedPushDeletedLocallyNeverTouchesRelayAndLostResponseTombstonesBeforePullFails() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))

    // Caso A: push fallito PRIMA di inviare un byte (`SyncNoBytesSentException`) -> delete locale -> 0 righe sul relay!
    val relayNoBytes = MemorySyncRelay(now = { now })
    var failNoBytes = true
    val noBytesRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = relayNoBytes.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (failNoBytes) {
          throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("connect failed"))
        }
        return relayNoBytes.push(space, batch)
      }
    }
    val devA = TestDevice("dev_nobytes", tempRoot, noBytesRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "MaiTrasmessa", null, 42.0, 12.0))
    assertEquals(SyncRunOutcome.RetryableOffline, devA.service.runSync())
    devA.gateway.places.clear()
    failNoBytes = false
    now += 2_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue("Zero righe (neanche lapidi) devono arrivare al relay", relayNoBytes.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())

    // Caso B: push con risposta persa (bytes gia' arrivati al server) -> delete locale -> resend riesce
    // ma `pull()` subito dopo FALLISCE offline -> DeleteSafeSyncRelay ha gia' tombstonato sul server!
    val relayLostResp = MemorySyncRelay(now = { now })
    var dropFirstPushResp = true
    var failPullAfterResend = false
    val lostRespRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (failPullAfterResend && space == FluidWeatherSyncSpaces.PLACES) {
          throw SyncRelayException(SyncFailure.Offline)
        }
        return relayLostResp.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        val res = relayLostResp.push(space, batch)
        if (dropFirstPushResp && space == FluidWeatherSyncSpaces.PLACES) {
          dropFirstPushResp = false
          throw SyncRelayException(SyncFailure.Offline) // risposta persa DOPO commit server!
        }
        return res
      }
    }
    val devB = TestDevice("dev_lostresp", tempRoot, lostRespRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devB.gateway.places.add(Place(1L, "EliminataPrimaDelPull", null, 43.0, 11.0))
    assertEquals(SyncRunOutcome.RetryableOffline, devB.service.runSync())
    devB.gateway.places.clear()
    failPullAfterResend = true
    now += 2_000L
    // Il retry fallisce su `pull()` subito dopo il resend di MetaInflight:
    assertEquals(SyncRunOutcome.RetryableOffline, devB.service.runSync())
    // Eppure sul relay la riga e' GIA' eliminata (tombstone) e un peer non la importa MAI!
    assertTrue(relayLostResp.rows(FluidWeatherSyncSpaces.PLACES).none { !it.deleted })
    val peer = TestDevice("dev_lostresp_peer", tempRoot, relayLostResp, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(peer.gateway.places.isEmpty())
  }

  @Test
  fun localCapacityCapNeverCausesCloudDeletions() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_cap_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_cap_b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    // A carica esattamente MAX_PLACES (200) localita' sul cloud (drenando i batch da 10x12).
    for (i in 1..FluidWeatherBackupSource.MAX_PLACES) {
      devA.gateway.places.add(Place(i.toLong(), "Citta_$i", null, 40.0 + i * 0.01, 10.0 + i * 0.01))
    }
    var guard = 0
    do {
      val res = devA.service.runSync() as SyncRunOutcome.Synced
      guard++
    } while (res.needsFollowupSync && guard < 5)
    assertEquals(FluidWeatherBackupSource.MAX_PLACES, relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted })

    // B ha una localita' locale prima dell'accesso -> al primo sync B supera 100 localita',
    // quindi il cap locale ne esclude 1 da Room. Il giro seguente di B NON deve MAI cancellare
    // sul cloud la localita' tagliata dal cap!
    now += 5_000L
    devB.gateway.places.add(Place(999L, "ExtraDiB", null, 46.5, 11.5))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(FluidWeatherBackupSource.MAX_PLACES, devB.gateway.places.size)

    now += 5_000L
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(
      "Il cap locale non deve mai generare lapidi sul cloud (attese >= 100 vive)",
      relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted } >= FluidWeatherBackupSource.MAX_PLACES,
    )
  }

  @Test
  fun concurrentFieldByFieldMergePreservesPeerTimeWindowDuringLocalRoutineRename() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    var renameDuringPull: (() -> Unit)? = null
    val interceptRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (space == FluidWeatherSyncSpaces.ROUTINES) {
          renameDuringPull?.invoke()
          renameDuringPull = null
        }
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = innerRelay.push(space, batch)
    }

    val devA = TestDevice("dev_fmerge_a", tempRoot, interceptRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_fmerge_b", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.routines.add(RoutineWindow("r1", "Mattina", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(9, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // B cambia l'orario in 07:30-08:30 e sincronizza sul relay.
    now += 5_000L
    devB.gateway.routines[0] = devB.gateway.routines[0].copy(start = LocalTime.of(7, 30), end = LocalTime.of(8, 30))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // Mentre A sta scaricando la modifica di B, l'utente su A rinomina "Mattina" -> "Lavoro":
    // il merge per-campo deve tenere SIA "Lavoro" SIA l'orario 07:30-08:30 di B!
    renameDuringPull = {
      devA.gateway.routines[0] = devA.gateway.routines[0].copy(name = "Lavoro")
    }
    now += 5_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals("Lavoro", devA.gateway.routines.single().name)
    assertEquals(LocalTime.of(7, 30), devA.gateway.routines.single().start)
    assertEquals(LocalTime.of(8, 30), devA.gateway.routines.single().end)

    // Follow-up converge anche B su "Lavoro" + 07:30-08:30.
    now += 5_000L
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals("Lavoro", devB.gateway.routines.single().name)
    assertEquals(LocalTime.of(7, 30), devB.gateway.routines.single().start)
  }

  @Test
  fun reAddingRoutineIdBeforeFailedDeletionPushCompletesAllocatesFreshOpaqueId() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    var failPush = false
    val gatedRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (failPush) throw SyncRelayException(SyncFailure.Offline)
        return innerRelay.push(space, batch)
      }
    }
    val devA = TestDevice("dev_readd_a", tempRoot, gatedRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_readd_b", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    devA.gateway.routines.add(RoutineWindow("commute", "Vecchio", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(9, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)

    // A elimina `commute`, ma il push della lapide fallisce offline!
    devA.gateway.routines.clear()
    failPush = true
    now += 5_000L
    assertEquals(SyncRunOutcome.RetryableOffline, devA.service.runSync())

    // PRIMA che la lapide parta, l'utente ricrea un Momento con lo STESSO ID `commute`!
    devA.gateway.routines.add(RoutineWindow("commute", "RicreatoOffline", setOf(DayOfWeek.WEDNESDAY), LocalTime.of(7, 0), LocalTime.of(8, 0)))
    failPush = false
    now += 5_000L

    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("RicreatoOffline"), devA.gateway.routines.map { it.name })
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("RicreatoOffline"), devB.gateway.routines.map { it.name })
  }

  @Test
  fun parkedPlaceIsNeverDuplicatedOrTombstonedDuringApplyAndDedup() = runTest {
    var now = 1_788_000_000_000L
    val k1 = PampaCrypto.random(32)
    val k2 = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    val dev1 = TestDevice("dev_park_1", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = AppKeyResult.Ok(1, mapOf(1 to k1)), clockMillis = { now })
    val dev2 = TestDevice("dev_park_2", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = AppKeyResult.Ok(1, mapOf(1 to k1)), clockMillis = { now })

    // Entrambi sincronizzano Firenze in epoca 1.
    dev1.gateway.places.add(Place(1L, "Firenze", "Toscana", 43.7731, 11.2556))
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(1, dev2.gateway.places.size)
    val originalLocalIdOn2 = dev2.gateway.places.single().id

    // Dev1 ruota a epoca 2 e aggiorna Firenze; Dev2 (solo epoca 1) parcheggia la nuova v2 in `unreadable`
    // mantenendo pero' la vecchia v1 leggibile in `records`!
    now += 5_000L
    dev1.appKeys = AppKeyResult.Ok(2, mapOf(1 to k1, 2 to k2))
    dev1.gateway.places[0] = dev1.gateway.places[0].copy(region = "Italia")
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)

    assertEquals(SyncRunOutcome.RetryableUnreadable, dev2.service.runSync())
    assertEquals(SyncRunOutcome.RetryableUnreadable, dev2.service.runSync())
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced) // parcheggiata ora

    // Dev2 NON deve aver duplicato Firenze ne' cambiato il suo ID locale!
    assertEquals(1, dev2.gateway.places.size)
    assertEquals(originalLocalIdOn2, dev2.gateway.places.single().id)
  }

  @Test
  fun retryAfter429IsEnforcedAcrossEntryPointsAndTakesPriorityOverEarlierOffline() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    var networkCalls = 0
    val rateLimitRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        networkCalls++
        return when (space) {
          FluidWeatherSyncSpaces.PLACES -> throw SyncRelayException(SyncFailure.Offline)
          FluidWeatherSyncSpaces.ROUTINES -> throw SyncRelayException(SyncFailure.RetryLater(60_000L))
          else -> SyncPullResult.Rows(emptyList(), since, hasMore = false)
        }
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult =
        SyncPushResult(emptyList(), emptyList())
    }
    val dev = TestDevice("dev_429", tempRoot, rateLimitRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })

    // Anche se `weather_places` fallisce prima con Offline, `weather_routines` con 429 vince!
    assertEquals(SyncRunOutcome.RetryableLater(60_000L, alreadyScheduled = true), dev.service.runSync())
    assertEquals(listOf(60_000L), dev.scheduledRetryAfterDelays)
    val callsAfter429 = networkCalls

    // Un nuovo `runSync()` prima della scadenza (es. manuale o avvio) non tocca la rete!
    now += 10_000L
    assertEquals(SyncRunOutcome.RetryableLater(50_000L, alreadyScheduled = true), dev.service.runSync())
    assertEquals(callsAfter429, networkCalls)
  }

  @Test
  fun coldBacklogExceedingSingleRoundSetsNeedsFollowupAndRunsOffCallerThread() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val bgExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "fw-sync-io-test") }
    val bgDispatcher = bgExecutor.asCoroutineDispatcher()
    val observedThreads = mutableSetOf<String>()
    val threadCheckingRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        observedThreads += Thread.currentThread().name
        return relay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        observedThreads += Thread.currentThread().name
        return relay.push(space, batch)
      }
    }
    try {
      // Con pushBatchSize=2 e maxPushRounds=1 (max 2 record/giro), 5 localita' lasciano backlog inviabile!
      val dev = TestDevice(
        name = "dev_backlog",
        stateDir = tempRoot,
        relay = threadCheckingRelay,
        accountState = signedIn("acc-1"),
        appKeys = keys,
        clockMillis = { now },
        dispatcher = bgDispatcher,
        syncConfig = SyncConfig(pushBatchSize = 2, maxPushRounds = 1),
      )
      for (i in 1..5) {
        dev.gateway.places.add(Place(i.toLong(), "Backlog_$i", null, 40.0 + i, 10.0 + i))
      }
      val round1 = dev.service.runSync() as SyncRunOutcome.Synced
      assertTrue("Con backlog residuo deve segnalare needsFollowupSync", round1.needsFollowupSync)
      assertTrue(
        "runSync() deve girare sul dispatcher di background (visti: $observedThreads)",
        observedThreads.isNotEmpty() && observedThreads.all { it.startsWith("fw-sync-io-test") },
      )
    } finally {
      bgExecutor.shutdownNow()
    }
  }

  @Test
  fun inconclusiveLiveRefreshNeverAuthorizesDestructiveSwitchResetFromStaleCache() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    val dev = TestDevice(
      name = "dev_stale_switch",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
    )
    dev.gateway.places.add(Place(1L, "FirenzeDiA", null, 43.77, 11.25))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    // Simula cache stantia B mentre il provider Store e' `unavailable` (`refreshStateStrict() == null`):
    // NON deve autorizzare alcun reset distruttivo ne' cancellare FirenzeDiA!
    dev.accountState = signedIn("acc-B")
    dev.liveRefreshState = { null }
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync(refreshAccount = false))
    assertEquals(listOf("FirenzeDiA"), dev.gateway.places.map { it.name })
    assertEquals("acc-A", dev.syncStore.peekPersistedAccountId())
  }

  @Test
  fun pendingSwitchClearBlocksUiAndBackupUntilRestartRecoveryCompletesWithoutStoreIpc() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })
    val sharedGateway = InMemoryGateway()

    val dev1 = TestDevice(
      name = "dev_pend_clear",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
      gateway = sharedGateway,
    )
    sharedGateway.places.add(Place(1L, "SegretoDiA", null, 43.77, 11.25))
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)

    // Cambio A -> B confermato live, MA lo svuotamento di Room fallisce con IOException:
    dev1.accountState = signedIn("acc-B")
    dev1.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    sharedGateway.onBeforeReplacePlaces = { throw IOException("Room busy") }
    assertEquals(SyncRunOutcome.RetryableStorageIo, dev1.service.runSync())
    assertFalse("Home/UI deve restare bloccata mentre il clear e' pendente", dev1.service.syncStorageReady.value)
    assertTrue("Backup deve restare bloccato mentre il clear e' pendente", dev1.service.needsSwitchResetFor("acc-B"))

    // Verifica diretta che PampaBackupService rifiuti il backup di B mentre il clear e' pendente!
    val backupSource = FluidWeatherBackupSource(sharedGateway, "1.0", "dev.pampa.fluidweather")
    var backupHttpCalls = 0
    val backupService = PampaBackupService(
      source = backupSource,
      account = object : PampaBackupAccountPort {
        override suspend fun state(): AccountState = signedIn("acc-B")
        override fun currentCachedState(): AccountState = signedIn("acc-B")
        override suspend fun backupKeys(): AppKeyResult = AppKeyResult.Ok(1, mapOf(1 to keyB))
        override suspend fun backupToken(): TokenResult = TokenResult.Ok(testJwt("acc-B"), Long.MAX_VALUE)
      },
      http = object : PampaBackupHttp {
        override suspend fun get(path: String, token: String, accept: String, maxBytes: Long): BackupHttpResponse {
          backupHttpCalls++
          return BackupHttpResponse(200, """{"items":[]}""".toByteArray())
        }
        override suspend fun put(path: String, token: String, epoch: Int, bytes: ByteArray, canSend: (suspend () -> Boolean)?): BackupHttpResponse {
          backupHttpCalls++
          return BackupHttpResponse(200, "{}".toByteArray())
        }
      },
      stateDir = File(tempRoot, "backup-state-gate").apply { mkdirs() },
      isSharedPersonalStoreCleanForAccount = { accId -> !dev1.service.needsSwitchResetFor(accId) },
    )
    assertTrue(backupService.recoverOnStartup())
    assertEquals(
      dev.pampa.fluidweather.feature.settings.BackupActionResult.Failed,
      backupService.backupNow("acc-B"),
    )
    assertEquals("Backup non deve fare nessuna chiamata HTTP con dati di A non puliti", 0, backupHttpCalls)

    // Simula riavvio del processo con Store irraggiungibile (`liveRefreshState = { null }`):
    // `syncStorageReady` parte `false` da disco e `recoverPendingSyncStorage()` completa il clear!
    sharedGateway.onBeforeReplacePlaces = null
    val devAfterRestart = TestDevice(
      name = "dev_pend_clear",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-B"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB)),
      clockMillis = { now },
      liveRefreshState = { null },
      gateway = sharedGateway,
    )
    assertFalse("Alla ripartenza `syncStorageReady` deve partire false da disco", devAfterRestart.service.syncStorageReady.value)
    assertTrue(devAfterRestart.service.recoverPendingSyncStorage())
    assertTrue("Dati residui di A svuotati in recovery senza IPC Store", sharedGateway.places.isEmpty())
    assertTrue(devAfterRestart.service.syncStorageReady.value)
    assertFalse(devAfterRestart.service.needsSwitchResetFor("acc-B"))
  }

  @Test
  fun failedRollbackPersistsDurableWalAndDrainsCleanlyAfterProcessRestart() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_wal_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "FirenzeRemota", null, 43.77, 11.25))
    devA.gateway.routines.add(RoutineWindow("r1", "Sera", setOf(DayOfWeek.FRIDAY), LocalTime.of(18, 0), LocalTime.of(19, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val sharedGateway = InMemoryGateway()
    sharedGateway.places.add(Place(9L, "LocaleOriginale", null, 45.0, 9.0))
    val devB = TestDevice(
      name = "dev_wal_b",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      gateway = sharedGateway,
    )
    // Places commette FirenzeRemota, routines lancia IOException E il rollback di places FALLISCE!
    sharedGateway.onReplaceRoutines = { throw IOException("routines disk full") }
    sharedGateway.onRollbackPlaces = { throw IOException("places rollback failed") }

    assertEquals(SyncRunOutcome.RetryableStorageIo, devB.service.runSync())
    assertFalse("Con rollback fallito syncStorageReady deve restare false", devB.service.syncStorageReady.value)
    assertTrue("Il WAL di rollback deve persistere su disco", devB.syncStore.applyWalFile.exists())
    // Finche' non si drena il WAL, FirenzeRemota e' rimasta parzialmente in Room.
    assertTrue(sharedGateway.places.any { it.name == "FirenzeRemota" })

    // Simula riavvio del processo con nuovo FluidWeatherSyncService sulla stessa stateDir:
    sharedGateway.onReplaceRoutines = null
    sharedGateway.onRollbackPlaces = null
    val devBAfterRestart = TestDevice(
      name = "dev_wal_b",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      gateway = sharedGateway,
    )
    assertFalse(devBAfterRestart.service.syncStorageReady.value)
    assertTrue(devBAfterRestart.service.recoverPendingSyncStorage())
    assertTrue(devBAfterRestart.service.syncStorageReady.value)
    assertFalse(devBAfterRestart.syncStore.applyWalFile.exists())
    assertEquals(listOf("LocaleOriginale"), sharedGateway.places.map { it.name })
  }

  @Test
  fun ambiguousPushThenNoBytesDoesNotReclassifyAndCompensatingTombstoneHandlesConflictAndRetry() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })
    var pushStage = 0
    val trickyRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space != FluidWeatherSyncSpaces.PLACES) return innerRelay.push(space, batch)
        pushStage++
        return when (pushStage) {
          // Tentativo 1: commit sul server MA risposta persa (fallimento ambiguo -> possiblyTransmitted!).
          1 -> {
            innerRelay.push(space, batch)
            throw SyncRelayException(SyncFailure.Offline)
          }
          // Tentativo 2: fallimento PRIMA di inviare byte (`SyncNoBytesSentException`):
          // NON deve declassare il batch a untransmitted!
          2 -> throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("dns fail"))
          // Tentativo 3: resend MetaInflight accettato dal server...
          3 -> innerRelay.push(space, batch)
          // Tentativo 4: lapide compensativa fallisce offline -> DeleteSafeSyncRelay DEVE rilanciare!
          4 -> throw SyncRelayException(SyncFailure.Offline)
          // Tentativo 5: resend MetaInflight accettato di nuovo ->
          5 -> innerRelay.push(space, batch)
          // Tentativo 6: lapide compensativa riceve conflitto v2 (un peer ha aggiornato) ->
          6 -> {
            val id = batch.changes.single().recordId
            SyncPushResult(
              accepted = emptyList(),
              conflicts = listOf(
                dev.antigravity.fluidengine.sync.SyncRemoteRow(
                  recordId = id,
                  version = 2L,
                  deleted = false,
                  payload = null,
                  seq = 99L,
                ),
              ),
            )
          }
          // Tentativo 7: lapide compensativa ritenta con baseVersion=2 e cancella davvero sul relay!
          else -> {
            assertEquals(2L, batch.changes.single().baseVersion)
            assertTrue(batch.changes.single().deleted)
            // Applica la lapide su innerRelay con la versione corrente sul server (1).
            val id = batch.changes.single().recordId
            val currentVer = innerRelay.rows(space).first { it.recordId == id }.version
            innerRelay.push(
              space,
              SyncPushBatch(
                batch.idempotencyKey,
                listOf(SyncPushChange(id, currentVer, deleted = true, payload = null)),
              ),
            )
          }
        }
      }
    }

    val dev = TestDevice("dev_ambig", tempRoot, trickyRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "Ambigua", null, 42.0, 12.0))
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync()) // stage 1 (ambiguous)

    // L'utente elimina localmente: il tentativo 2 fallisce con no-bytes ma NON declassa il batch!
    dev.gateway.places.clear()
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync()) // stage 2 (no-bytes)

    // Tentativo 3+4: resend accetta, lapide compensativa fallisce offline -> DEVE restare Offline (non ingoiato)!
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())

    // Tentativo 5+6+7: lapide gestisce il conflitto v2 e ritenta -> riga definitivamente eliminata sul relay!
    now += 2_000L
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue("La riga eliminata non deve restare viva sul relay", innerRelay.rows(FluidWeatherSyncSpaces.PLACES).none { !it.deleted })
  }

  @Test
  fun crashBetweenCappedRoomCommitAndSidecarWriteNeverTombstonesEvictedCloudPlace() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_capcrash_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    for (i in 1..FluidWeatherBackupSource.MAX_PLACES) {
      devA.gateway.places.add(Place(i.toLong(), "Cap_$i", null, 40.0 + i * 0.01, 10.0 + i * 0.01))
    }
    var guard = 0
    do {
      val r = devA.service.runSync() as SyncRunOutcome.Synced
      guard++
    } while (r.needsFollowupSync && guard < 5)
    assertEquals(FluidWeatherBackupSource.MAX_PLACES, relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted })

    val sharedGateway = InMemoryGateway()
    val backingB = InMemorySyncStore()
    val devB = TestDevice(
      name = "dev_capcrash_b",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backingB },
      gateway = sharedGateway,
    )
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(FluidWeatherBackupSource.MAX_PLACES, sharedGateway.places.size)

    // Simula un crash fra il commit capped Room (che ha escluso l'ultima citta' per far posto a ExtraLocal)
    // e la scrittura del sidecar post-apply: `placesApplyInProgress = true` e' gia' durabile sul sidecar
    // mentre `lastPlaces` contiene ancora la citta' evitta!
    val metaBeforeCrash = devB.syncStore.readMetadata(devB.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(
      devB.syncStore.writeMetadata(
        devB.syncStore.currentGeneration(),
        "acc-1",
        metaBeforeCrash.copy(placesApplyInProgress = true),
      ),
    )
    sharedGateway.places.removeAt(sharedGateway.places.lastIndex)
    sharedGateway.places.add(0, Place(999_999L, "ExtraConcorrente", null, 46.0, 11.0))

    // Al riavvio il sidecar vede `placesApplyInProgress = true`: NON deve mai generare lapidi sul cloud!
    val devBAfterCrash = TestDevice(
      name = "dev_capcrash_b",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backingB },
      gateway = sharedGateway,
    )
    now += 5_000L
    assertTrue(devBAfterCrash.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(
      "Nessuna localita' cloud deve essere stata eliminata per cap eviction dopo crash",
      relay.rows(FluidWeatherSyncSpaces.PLACES).count { !it.deleted } >= FluidWeatherBackupSource.MAX_PLACES,
    )
    val metaAfter = devBAfterCrash.syncStore.readMetadata(devBAfterCrash.syncStore.currentGeneration(), "acc-1")!!
    assertFalse(metaAfter.placesApplyInProgress)
  }

  @Test
  fun crashAfterLocalRoutineDeleteBeforePostCapturePreservesReAddedSameRoutineId() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val sharedGateway = InMemoryGateway()
    val backingA = InMemorySyncStore()

    val devA = TestDevice(
      name = "dev_readd_crash",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backingA },
      gateway = sharedGateway,
    )
    sharedGateway.routines.add(RoutineWindow("commute", "Vecchio", setOf(DayOfWeek.MONDAY), LocalTime.of(8, 0), LocalTime.of(9, 0)))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val meta = devA.syncStore.readMetadata(devA.syncStore.currentGeneration(), "acc-1")!!
    val oldRecId = meta.routineIdToRecordId.getValue("commute")

    // Simula esatto stato di `preCaptureMeta` scritto PRIMA di `.delete(oldRecId)` seguito da
    // `.delete(oldRecId)` commesso su SQLite e CRASH immediato prima di `postCaptureMeta`:
    assertTrue(
      devA.syncStore.writeMetadata(
        devA.syncStore.currentGeneration(),
        "acc-1",
        meta.copy(
          routineIdToRecordId = meta.routineIdToRecordId - "commute",
          lastRoutines = meta.lastRoutines - oldRecId,
          pendingRoutineDeletes = setOf(oldRecId),
        ),
      ),
    )
    // E prima del riavvio l'utente ha ri-creato `commute` con lo stesso routine.id!
    sharedGateway.routines.clear()
    sharedGateway.routines.add(RoutineWindow("commute", "NuovoDopoCrash", setOf(DayOfWeek.THURSDAY), LocalTime.of(7, 0), LocalTime.of(8, 0)))

    val devAAfterCrash = TestDevice(
      name = "dev_readd_crash",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backingA },
      gateway = sharedGateway,
    )
    now += 5_000L
    assertTrue(devAAfterCrash.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("NuovoDopoCrash"), sharedGateway.routines.map { it.name })
    val newRecId = devAAfterCrash.syncStore.readMetadata(devAAfterCrash.syncStore.currentGeneration(), "acc-1")!!
      .routineIdToRecordId.getValue("commute")
    assertNotEquals("Il Momento re-inserito deve allocare un nuovo ID opaco", oldRecId, newRecId)

    val peer = TestDevice("dev_readd_crash_peer", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("NuovoDopoCrash"), peer.gateway.routines.map { it.name })
  }

  @Test
  fun accountBPreservesEditsMadeAfterSwitchClearWhileWaitingForSyncDataAndUntouchedBLeavesCloudEmpty() = runTest {
    var now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })
    val relayB = MemorySyncRelay(now = { now })
    var activeRelay: SyncRelay = relayA

    val switchRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = activeRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = activeRelay.push(space, batch)
    }

    // Pre-popola cloud di B con Venezia + vento MPH da un altro dispositivo di B.
    val devBCloud = TestDevice("dev_b_cloud", tempRoot, relayB, accountState = signedIn("acc-B"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB)), clockMillis = { now })
    devBCloud.gateway.places.add(Place(1L, "VeneziaCloud", null, 45.44, 12.31))
    devBCloud.gateway.units = UnitOverrides(wind = WindUnit.MPH)
    assertTrue(devBCloud.service.runSync() is SyncRunOutcome.Synced)

    // Sul telefono condiviso: A sincronizza FirenzePrivataA.
    val phone = TestDevice("phone_b_edits", tempRoot, switchRelay, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })
    phone.gateway.places.add(Place(1L, "FirenzePrivataA", null, 43.77, 11.25))
    assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)

    // Switch A -> B su R35 (`PendingStoreGrant`): i dati di A vengono svuotati subito!
    now += 5_000L
    activeRelay = relayB
    phone.accountState = signedIn("acc-B")
    phone.appKeys = AppKeyResult.NotAllowed
    assertEquals(SyncRunOutcome.PendingStoreGrant, phone.service.runSync())
    assertTrue(phone.gateway.places.isEmpty())

    // Mentre attende R36 (`sync.data`), B aggiunge TorinoDiB, Momento Palestra e cambia temperatura in °F!
    phone.gateway.places.add(Place(10L, "TorinoDiB", "Piemonte", 45.07, 7.68))
    phone.gateway.routines.add(RoutineWindow("gym", "Palestra", setOf(DayOfWeek.TUESDAY), LocalTime.of(18, 0), LocalTime.of(19, 30)))
    phone.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)

    // Arriva R36: B ottiene le chiavi e sincronizza live -> DEVE preservare sia i dati cloud di B
    // sia le aggiunte fatte da B dopo il clear!
    now += 5_000L
    phone.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(setOf("VeneziaCloud", "TorinoDiB"), phone.gateway.places.map { it.name }.toSet())
    assertEquals(listOf("Palestra"), phone.gateway.routines.map { it.name })
    assertEquals(TemperatureUnit.FAHRENHEIT, phone.gateway.units.temperature)
    assertEquals(WindUnit.MPH, phone.gateway.units.wind)

    // E `devBCloud` riceve le aggiunte di B!
    now += 5_000L
    assertTrue(devBCloud.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(setOf("VeneziaCloud", "TorinoDiB"), devBCloud.gateway.places.map { it.name }.toSet())
    assertEquals(listOf("Palestra"), devBCloud.gateway.routines.map { it.name })
    assertEquals(TemperatureUnit.FAHRENHEIT, devBCloud.gateway.units.temperature)

    // Controprova: se B NON aggiunge nulla dopo lo switch e il suo cloud `relayC` e' vuoto,
    // `relayC` resta 100% vuoto (nessun default di fabbrica caricato)!
    val relayC = MemorySyncRelay(now = { now })
    activeRelay = relayC
    phone.accountState = signedIn("acc-C")
    phone.appKeys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    now += 5_000L
    assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(relayC.rows(FluidWeatherSyncSpaces.PLACES).isEmpty())
    assertTrue(relayC.rows(FluidWeatherSyncSpaces.ROUTINES).isEmpty())
    assertTrue(relayC.rows(FluidWeatherSyncSpaces.PREFERENCES).isEmpty())
  }

  @Test
  fun observed429StopsFurtherRelayCallsAndEstablishesCooldownEvenIfEarlierSpaceApplyThrows() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val seedRelay = MemorySyncRelay(now = { now })
    val seedDev = TestDevice("dev_429_seed", tempRoot, seedRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    seedDev.gateway.places.add(Place(1L, "Firenze429", null, 43.77, 11.25))
    assertTrue(seedDev.service.runSync() is SyncRunOutcome.Synced)

    val calledSpaces = mutableListOf<SyncSpaceId>()
    val relay429 = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        calledSpaces += space
        return when (space) {
          FluidWeatherSyncSpaces.PLACES -> seedRelay.pull(space, since, limit)
          FluidWeatherSyncSpaces.ROUTINES -> throw SyncRelayException(SyncFailure.RetryLater(60_000L))
          else -> seedRelay.pull(space, since, limit)
        }
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = seedRelay.push(space, batch)
    }

    val dev = TestDevice("dev_429_apply_err", tempRoot, relay429, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    // Apply dello spazio `PLACES` (riuscito prima del 429 su `ROUTINES`) lancia IOException!
    dev.gateway.onBeforeReplacePlaces = { throw IOException("SQLite full during apply") }

    assertEquals(SyncRunOutcome.RetryableStorageIo, dev.service.runSync())
    // `PREFERENCES` NON deve mai aver chiamato il relay dopo il 429 su `ROUTINES`!
    assertEquals(listOf(FluidWeatherSyncSpaces.PLACES, FluidWeatherSyncSpaces.ROUTINES), calledSpaces)
    // Cooldown gia' stabilito e schedulato nonostante il fallimento dell'apply!
    assertEquals(listOf(60_000L), dev.scheduledRetryAfterDelays)

    // Il giro immediato successivo deve rispettare il cooldown senza toccare il relay!
    dev.gateway.onBeforeReplacePlaces = null
    now += 5_000L
    assertEquals(SyncRunOutcome.RetryableLater(55_000L, alreadyScheduled = true), dev.service.runSync())
    assertEquals(2, calledSpaces.size)
  }

  /**
   * 2.2.1 · Primo giro di un telefono che ha gia' luoghi e Momenti: i luoghi si leggono dal cloud (vuoto), poi un altro
   * spazio risponde «troppe richieste» e i dati del telefono non partono. La lista vuota non deve finire sopra i salvati.
   */
  @Test
  fun firstRoundInterruptedBy429NeverReplacesUnsentLocalPlacesAndRoutines() = runTest {
    for (limited in listOf(FluidWeatherSyncSpaces.ROUTINES, FluidWeatherSyncSpaces.PREFERENCES)) {
      var now = 1_788_000_000_000L
      val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
      val cloud = MemorySyncRelay(now = { now })
      var busy = true
      val relay = object : SyncRelay {
        override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
          if (busy && space == limited) throw SyncRelayException(SyncFailure.RetryLater(60_000L))
          return cloud.pull(space, since, limit)
        }
        override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = cloud.push(space, batch)
      }
      val dev = TestDevice("dev_first_${limited.value}", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
      val places = listOf(
        Place(1L, "Firenze", "Toscana", 43.77, 11.25),
        Place(2L, "Livorno", "Toscana", 43.55, 10.31),
      )
      val routines = listOf(RoutineWindow("r-sera", "Sera", setOf(DayOfWeek.FRIDAY), LocalTime.of(18, 0), LocalTime.of(20, 0)))
      dev.gateway.places.addAll(places)
      dev.gateway.routines.addAll(routines)

      assertEquals(SyncRunOutcome.RetryableLater(60_000L, alreadyScheduled = true), dev.service.runSync())
      assertEquals("429 su ${limited.value}: i luoghi salvati restano", places, dev.gateway.places.toList())
      assertEquals("429 su ${limited.value}: i Momenti salvati restano", routines, dev.gateway.routines.toList())

      // Passata l'attesa il giro si completa: niente perso qui, e un secondo telefono riceve tutto.
      busy = false
      now += 61_000L
      assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(places.map { it.name }, dev.gateway.places.map { it.name })
      assertEquals(routines, dev.gateway.routines.toList())
      val peer = TestDevice("peer_first_${limited.value}", tempRoot, cloud, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
      assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(places.map { it.name }, peer.gateway.places.map { it.name })
      assertEquals(routines, peer.gateway.routines.toList())
    }
  }

  /** 2.2.1 · Come sopra, ma il cloud ha gia' un luogo di un altro telefono: alla fine ci sono tutti e due. */
  @Test
  fun firstRoundInterruptedBy429KeepsLocalPlacesAndLaterMergesTheCloudOnes() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val cloud = MemorySyncRelay(now = { now })
    val peer = TestDevice("peer_first_merge", tempRoot, cloud, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    peer.gateway.places.add(Place(1L, "Catania", "Sicilia", 37.50, 15.08))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    var busy = true
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (busy && space == FluidWeatherSyncSpaces.ROUTINES) throw SyncRelayException(SyncFailure.RetryLater(60_000L))
        return cloud.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = cloud.push(space, batch)
    }
    val dev = TestDevice("dev_first_merge", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(7L, "Firenze", "Toscana", 43.77, 11.25))

    assertTrue(dev.service.runSync() is SyncRunOutcome.RetryableLater)
    assertEquals(listOf("Firenze"), dev.gateway.places.map { it.name })

    busy = false
    now += 61_000L
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(setOf("Firenze", "Catania"), dev.gateway.places.map { it.name }.toSet())
    assertEquals("l'id di Firenze non cambia", 7L, dev.gateway.places.single { it.name == "Firenze" }.id)
  }

  @Test
  fun firstRoundInterruptedBy429AfterCaptureKeepsAllUnsentRoutinesAtTheLimit() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val cloud = MemorySyncRelay(now = { now })
    val size = FluidWeatherBackupSource.MAX_ROUTINES
    fun routines(prefix: String) = List(size) {
      RoutineWindow("$prefix-$it", "Prova $it", setOf(DayOfWeek.MONDAY), LocalTime.of(7, 0), LocalTime.of(8, 0))
    }
    val peer = TestDevice("peer_full", tempRoot, cloud, signedIn("acc-1"), keys, { now },
      syncConfig = SyncConfig(pushBatchSize = 100, maxPushRounds = 12))
    peer.gateway.routines.addAll(routines("remote"))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(size, cloud.rows(FluidWeatherSyncSpaces.ROUTINES).size)

    val relay = object : SyncRelay by cloud {
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PLACES) throw SyncRelayException(SyncFailure.RetryLater(60_000L))
        return cloud.push(space, batch)
      }
    }
    val dev = TestDevice("dev_full", tempRoot, relay, signedIn("acc-1"), keys, { now })
    val local = routines("local")
    dev.gateway.places.add(Place(1L, "Prova", null, 0.0, 0.0))
    dev.gateway.routines.addAll(local)
    assertTrue(dev.service.runSync() is SyncRunOutcome.RetryableLater)
    assertEquals(local, dev.gateway.routines)
    assertEquals(size, cloud.rows(FluidWeatherSyncSpaces.ROUTINES).size)
  }

  @Test
  fun syntheticPlaceIdHighWaterIsPersistedBeforeRoomExposesNewId() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_hwm_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "RomaHwm", null, 41.90, 12.49))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val devB = TestDevice("dev_hwm_b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    var hwmObservedBeforeRoomCommit = -1L
    var exposedSyntheticId = -1L
    devB.gateway.onBeforeReplacePlaces = { incoming ->
      exposedSyntheticId = incoming.single().id
      hwmObservedBeforeRoomCommit = devB.syncStore.readPlaceIdHighWater()
    }

    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(exposedSyntheticId >= FluidWeatherSyncService.SYNTHETIC_PLACE_ID_BASE)
    assertTrue(
      "fluid-sync-place-hwm ($hwmObservedBeforeRoomCommit) deve gia' essere >= $exposedSyntheticId PRIMA del commit Room",
      hwmObservedBeforeRoomCommit >= exposedSyntheticId,
    )
  }

  @Test
  fun switchClearEmptiesObservationsAdvancesWipeGenerationAndPublishesAtomicGateState() = runTest {
    var now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val relayA = MemorySyncRelay(now = { now })
    val dev = TestDevice("dev_obs_switch", tempRoot, relayA, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })

    dev.gateway.places.add(Place(1L, "FirenzeA", "Toscana", 43.77, 11.25))
    dev.gateway.observations.add(Observation(10L, now, ObservedCondition.RAIN, 43.77, 11.25, "FirenzeA"))
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(1, dev.gateway.observations.size)

    val wipeGenBeforeSwitch = dev.wipeGuard.generation()
    val syncVerBeforeSwitch = dev.service.storageStateVersion()
    var sawProvisionalDuringSwitch = false
    var gateReadyDuringClear: Boolean? = null
    dev.gateway.onBeforeReplacePlaces = {
      sawProvisionalDuringSwitch = dev.service.isSyncProvisional() && (dev.service.syncProvisionalSequence() and 1L) == 1L
      gateReadyDuringClear = dev.service.storageGateState.value.ready
    }

    dev.watchTransport.onDelete = { assertEquals(0L, dev.wipeGuard.generation() % 2) }
    dev.archive.bridge().inbox.confirm("prima")
    // Cambio account A -> B locale (`completeAccountSwitchLocallyIfNeeded` — ZERO rete!):
    now += 5_000L
    dev.accountState = signedIn("acc-B")
    assertTrue(dev.service.completeAccountSwitchLocallyIfNeeded("acc-B"))

    assertEquals(1, dev.watchTransport.deletes)
    assertNull(dev.archive.bridge().inbox.receiptFor("prima"))
    assertFalse(dev.archive.canPublish())
    assertTrue("Switch clear deve svuotare anche le osservazioni di A", dev.gateway.observations.isEmpty())
    assertTrue("Switch clear deve svuotare le localita' di A", dev.gateway.places.isEmpty())
    assertTrue("Switch clear deve avanzare wipeGuard.generation()", dev.wipeGuard.generation() > wipeGenBeforeSwitch)
    assertTrue("Switch clear deve avanzare storageStateVersion()", dev.service.storageStateVersion() != syncVerBeforeSwitch)
    assertTrue("Durante il clear la finestra provvisoria sync deve essere dispari/attiva", sawProvisionalDuringSwitch)
    assertEquals("Durante il clear storageGateState.ready deve essere false", false, gateReadyDuringClear)
    assertFalse("Dopo clear completato la finestra provvisoria torna pari/spenta", dev.service.isSyncProvisional())
    assertEquals(SyncStorageGateState(ready = true, boundAccountId = "acc-B"), dev.service.storageGateState.value)
    assertTrue(dev.syncProvisionalEvents.contains(true))
    assertEquals(false, dev.syncProvisionalEvents.last())
  }

  @Test
  fun preCommitWalAndProvisionalWindowExistBeforeFirstRoomWriteAndCrashRecoveryRestoresExactPre() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val devA = TestDevice("dev_prewal_a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.places.add(Place(1L, "VeneziaCloud", null, 45.44, 12.31))
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val devB = TestDevice("dev_prewal_b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devB.gateway.places.add(Place(2L, "TorinoPre", null, 45.07, 7.68))

    var walExistedBeforeRoomWrite = false
    var provisionalBeforeRoomWrite = false
    var walWrittenFieldWasNullBeforeRoomWrite = false
    devB.gateway.onBeforeReplacePlaces = {
      walExistedBeforeRoomWrite = devB.syncStore.applyWalFile.exists()
      provisionalBeforeRoomWrite = devB.service.isSyncProvisional() && (devB.service.syncProvisionalSequence() and 1L) == 1L
      val read = devB.syncStore.readApplyRollbackWalStrict() as? SyncApplyWalReadResult.Valid
      walWrittenFieldWasNullBeforeRoomWrite = read != null &&
        WipeDomain.PLACES in read.journal.remainingDomains &&
        read.journal.placesWritten != null &&
        read.journal.placesPre?.map { it.name } == listOf("TorinoPre")
    }

    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertTrue("Il WAL pre-commit deve gia' esistere su disco PRIMA del commit Room", walExistedBeforeRoomWrite)
    assertTrue("La finestra provvisoria sync deve essere attiva PRIMA del commit Room", provisionalBeforeRoomWrite)
    assertTrue("Il WAL pre-commit catturato in beforeCommit deve registrare pre=TorinoPre e written non-null", walWrittenFieldWasNullBeforeRoomWrite)
    assertFalse("Il WAL deve essere eliminato dopo conferma post-commit", devB.syncStore.applyWalFile.exists())
    assertFalse("La finestra provvisoria deve chiudersi dopo conferma post-commit", devB.service.isSyncProvisional())

    // Simula un crash subito dopo Room commit e PRIMA della scrittura del WAL post-commit (`placesWritten == null`):
    // `recoverPendingSyncStorage()` al riavvio deve ripristinare esattamente `placesPre`!
    val crashedGateway = InMemoryGateway().apply {
      places.add(Place(99L, "InquinatoDaCrash", null, 40.0, 10.0))
    }
    val crashedDev = TestDevice("dev_prewal_crash", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now }, gateway = crashedGateway)
    crashedDev.syncStore.writeApplyRollbackWalStrict(
      SyncApplyRollbackJournal(
        remainingDomains = setOf(WipeDomain.PLACES),
        placesPre = listOf(Place(2L, "TorinoPre", null, 45.07, 7.68)),
        placesWritten = null,
        previousSelectedPlaceId = 2L,
      ),
    )
    assertTrue(crashedDev.service.recoverPendingSyncStorage())
    assertEquals(listOf("TorinoPre"), crashedGateway.places.map { it.name })
    assertFalse(crashedDev.syncStore.applyWalFile.exists())
    assertFalse(crashedDev.service.isSyncProvisional())
  }

  @Test
  fun crashLeavingOldDbWithPendingSwitchSidecarDeletesOldDbOnRecoveryAndSqliteErrorReturnsRetryableStorageIo() = runTest {
    var now = 1_788_000_000_000L
    val keyB = PampaCrypto.random(32)
    val relayB = MemorySyncRelay(now = { now })

    // 1. Simula un crash fra scrittura sidecar B (`pendingLocalClearForSwitch = true`) e unlink del vecchio DB di A!
    val devDir = File(tempRoot, "dev_crash_old_db").apply { mkdirs() }
    val staleDbFile = File(devDir, WipeSafeSyncStore.DEFAULT_DB_NAME)
    staleDbFile.writeBytes("old-account-A-db-bytes".toByteArray())
    val preMeta = SyncBridgeMetadata(
      accountId = "acc-B",
      adoptLocalOnInitialSync = false,
      pendingLocalClearForSwitch = true,
      dbOwnershipStamped = false,
    )
    File(devDir, WipeSafeSyncStore.META_FILE_NAME).writeText(WipeSafeSyncStore.encodeMetadata(preMeta).toString())
    assertTrue(staleDbFile.exists())

    val gw = InMemoryGateway().apply {
      places.add(Place(1L, "ResiduoDiA", null, 43.0, 11.0))
      observations.add(Observation(1L, now, ObservedCondition.CLEAR, 43.0, 11.0, "ResiduoDiA"))
    }
    val devB = TestDevice(
      name = "dev_crash_old_db",
      stateDir = tempRoot,
      relay = relayB,
      accountState = signedIn("acc-B"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB)),
      clockMillis = { now },
      gateway = gw,
    )
    assertTrue(devB.service.recoverPendingSyncStorage())
    assertFalse("Il vecchio DB residuo di A deve essere stato eliminato durante recovery switch", staleDbFile.exists())
    assertTrue("Localita' di A svuotate", gw.places.isEmpty())
    assertTrue("Osservazioni di A svuotate", gw.observations.isEmpty())

    // B aggiunge ora una propria localita' e sincronizza: nessun secondo reset distruttivo!
    gw.places.add(Place(5L, "BolognaDiB", null, 44.49, 11.34))
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("BolognaDiB"), gw.places.map { it.name })

    // 2. Un `SQLiteException` durante lo switch clear in `runSync()` restituisce `RetryableStorageIo` (mai crash)!
    now += 5_000L
    devB.accountState = signedIn("acc-C")
    gw.onBeforeReplacePlaces = { throw SQLiteException("database is locked during switch clear") }
    assertEquals(SyncRunOutcome.RetryableStorageIo, devB.service.runSync())
    assertFalse(devB.service.storageGateState.value.ready)
  }

  @Test
  fun firstTimeBindWithMissingSidecarRequiresLiveConfirmationEvenWhenRefreshAccountIsFalse() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val dev = TestDevice(
      name = "dev_first_bind_live",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-stale-A"),
      appKeys = keys,
      clockMillis = { now },
      // Store irraggiungibile (`refreshStateStrict() == null`)!
      liveRefreshState = { null },
    )
    assertFalse(dev.syncStore.metaFile.exists())
    assertEquals(
      SyncRunOutcome.RetryableOffline,
      dev.service.runSync(expectedAccountId = "acc-stale-A", refreshAccount = false),
    )
    assertFalse(
      "Con conferma LIVE inconclusiva sul primo bind, il sidecar NON deve essere scritto",
      dev.syncStore.metaFile.exists(),
    )
  }

  @Test
  fun prefsOnlyRollbackPreservesPreExistingPlacesApplyInProgressFlag() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val seedRelay = MemorySyncRelay(now = { now })

    val seedDev = TestDevice("dev_flag_seed", tempRoot, seedRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    seedDev.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    assertTrue(seedDev.service.runSync() is SyncRunOutcome.Synced)

    var failPlaces = false
    val selectiveRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (failPlaces && space == FluidWeatherSyncSpaces.PLACES) {
          throw SyncRelayException(SyncFailure.Offline)
        }
        return seedRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = seedRelay.push(space, batch)
    }

    val backing = InMemorySyncStore()
    val dev2 = TestDevice(
      name = "dev_flag_preserve_2",
      stateDir = tempRoot,
      relay = selectiveRelay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backing },
    )
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.CELSIUS, dev2.gateway.units.temperature)

    // Imposta `placesApplyInProgress = true` (simulando un crash precedente sul commit places).
    val meta2 = dev2.syncStore.readMetadata(dev2.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(dev2.syncStore.writeMetadata(dev2.syncStore.currentGeneration(), "acc-1", meta2.copy(placesApplyInProgress = true)))

    // Aggiorna SOLO `PREFERENCES` sul cloud (`FAHRENHEIT`).
    now += 5_000L
    seedDev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertTrue(seedDev.service.runSync() is SyncRunOutcome.Synced)

    // Sul telefono `PLACES` fallisce offline mentre `PREFERENCES` applica `FAHRENHEIT`, ma subito dopo
    // la mutazione `prefs` la conferma LIVE post-commit fallisce -> rollback delle sole preferenze!
    failPlaces = true
    val armFailOnPostCommit = AtomicBoolean(false)
    val dev2Rollback = TestDevice(
      name = "dev_flag_preserve_2",
      stateDir = tempRoot,
      relay = selectiveRelay,
      accountState = signedIn("acc-1"),
      appKeys = keys,
      clockMillis = { now },
      backingStoreFactory = { backing },
      gateway = object : InMemoryGateway() {
        init {
          units = dev2.gateway.units
        }
        override suspend fun replaceUnitOverrides(overrides: UnitOverrides) {
          super.replaceUnitOverrides(overrides)
          if (overrides.temperature == TemperatureUnit.FAHRENHEIT) {
            armFailOnPostCommit.set(true)
          }
        }
      },
    )
    dev2Rollback.liveRefreshState = {
      if (armFailOnPostCommit.get()) null else dev2Rollback.accountState
    }
    assertEquals(SyncRunOutcome.WipedOrSwitched, dev2Rollback.service.runSync())
    assertEquals("Il rollback prefs deve ripristinare CELSIUS", TemperatureUnit.CELSIUS, dev2Rollback.gateway.units.temperature)
    val metaAfterRollback = dev2Rollback.syncStore.readMetadata(dev2Rollback.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(
      "Il rollback di sole preferenze NON deve mai azzerare un placesApplyInProgress preesistente",
      metaAfterRollback.placesApplyInProgress,
    )
  }

  @Test
  fun possiblyTransmittedKeySurvivesInflightAndTombstoneRetriesUseFreshIdempotencyKeysAcrossRounds() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    val observedTombstoneKeys = mutableListOf<String>()
    var pushStage = 0
    val trickyRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        pushStage++
        return when (pushStage) {
          1 -> {
            // Primo push: accetta sul server ma risposta persa (ambiguous) -> MetaInflight resta!
            innerRelay.push(space, batch)
            throw SyncRelayException(SyncFailure.Offline, IOException("lost ack"))
          }
          2 -> {
            // Giro 2: resend del create gia' eliminato localmente -> accetta!
            innerRelay.push(space, batch)
          }
          3 -> {
            // Giro 2: lapide compensativa #1 -> salva chiave e fallisce offline!
            observedTombstoneKeys += batch.idempotencyKey
            throw SyncRelayException(SyncFailure.Offline, IOException("tombstone 1 offline"))
          }
          4 -> {
            // Giro 3: resend del create -> accetta!
            innerRelay.push(space, batch)
          }
          5 -> {
            // Giro 3: lapide compensativa #2 -> DEVE avere una chiave diversa dal giro 2!
            observedTombstoneKeys += batch.idempotencyKey
            innerRelay.push(space, batch)
          }
          else -> innerRelay.push(space, batch)
        }
      }
    }

    val dev = TestDevice("dev_tomb_keys", tempRoot, trickyRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "Temporanea", null, 42.0, 12.0))
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync()) // stage 1

    val metaAfterStage1 = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(
      "Il tracker per-spazio deve rimanere marcato possiblyTransmitted finche' MetaInflight esiste",
      metaAfterStage1.inflightTrackers[FluidWeatherSyncSpaces.PLACES.value]?.possiblyTransmitted == true,
    )

    // Elimina localmente -> giro 2 lancia su lapide compensativa -> MetaInflight e tracker restano!
    dev.gateway.places.clear()
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync()) // stages 2+3
    val metaAfterStage3 = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(
      "Il tracker per-spazio non deve essere rimosso prima che MetaInflight sparisca",
      metaAfterStage3.inflightTrackers[FluidWeatherSyncSpaces.PLACES.value]?.possiblyTransmitted == true,
    )

    // Giro 3: lapide compensativa riesce con NUOVA chiave distinta e poi `inflightTrackers` viene potato!
    now += 2_000L
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced) // stages 4+5
    assertEquals(2, observedTombstoneKeys.size)
    assertNotEquals(
      "Le lapidi compensative su giri diversi devono usare chiavi d'idempotenza uniche e distinte",
      observedTombstoneKeys[0],
      observedTombstoneKeys[1],
    )
    val metaAfterCleanSync = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    assertTrue(
      "Solo quando nessun MetaInflight resta in SQLite `inflightTrackers` viene potato",
      metaAfterCleanSync.inflightTrackers.isEmpty(),
    )
  }

  @Test
  fun prefsFirstSyncWritesOnlyChangedFieldsUntouchedBLeavesCloudEmptyOnRound2AndOfflineRevertOverwritesDirtyField() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    // 1. Due dispositivi freschi su cloud vuoto sincronizzati concorrentemente (entrambi catturano
    //    su cloud vuoto prima di vedere l'altro): Dev1 cambia SOLO temperatura (°F), Dev2 cambia SOLO
    //    riepilogo giornaliero (false). Nessuno scrive i 20 campi default intatti -> entrambi sopravvivono!
    var dev2PushOnline = false
    val dev2HalfRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = relay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (!dev2PushOnline) throw SyncRelayException(SyncFailure.Offline)
        return relay.push(space, batch)
      }
    }
    val dev1 = TestDevice("dev_pref_merge_1", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val dev2 = TestDevice("dev_pref_merge_2", tempRoot, dev2HalfRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val toggledDailySummary = !NotificationSettings().dailySummary
    dev1.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    dev2.gateway.notifications = NotificationSettings(dailySummary = toggledDailySummary)

    // Dev2 tira il cloud vuoto, cattura SOLO `n_summary`, ma il push cade offline prima del relay!
    assertEquals(SyncRunOutcome.RetryableOffline, dev2.service.runSync())

    // Ora Dev1 pubblica SOLO `u_temp = FAHRENHEIT`!
    now += 2_000L
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)

    // Ora Dev2 torna online e pubblica SOLO `n_summary` (con timestamp piu' recente di Dev1!):
    // NON deve sovrascrivere `u_temp = FAHRENHEIT` con `null`!
    now += 3_000L
    dev2PushOnline = true
    assertTrue(dev2.service.runSync() is SyncRunOutcome.Synced)
    now += 2_000L
    assertTrue(dev1.service.runSync() is SyncRunOutcome.Synced)

    assertEquals(TemperatureUnit.FAHRENHEIT, dev1.gateway.units.temperature)
    assertEquals(TemperatureUnit.FAHRENHEIT, dev2.gateway.units.temperature)
    assertEquals("Dev2 dailySummary deve convergere anche su Dev1", toggledDailySummary, dev1.gateway.notifications.dailySummary)
    assertEquals(toggledDailySummary, dev2.gateway.notifications.dailySummary)

    // 2. Account C dopo switch clear che NON tocca alcuna preferenza lascia vuoto il cloud anche su Giro 2 e Giro 3!
    val relayC = MemorySyncRelay(now = { now })
    val phoneC = TestDevice("phone_c_round2", tempRoot, relayC, accountState = signedIn("acc-A"), appKeys = keys, clockMillis = { now })
    phoneC.gateway.places.add(Place(1L, "A", null, 42.0, 12.0))
    assertTrue(phoneC.service.runSync() is SyncRunOutcome.Synced)
    val relayCleanC = MemorySyncRelay(now = { now })
    val phoneC2 = TestDevice("phone_c_round2", tempRoot, relayCleanC, accountState = signedIn("acc-C"), appKeys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32))), clockMillis = { now })
    now += 5_000L
    assertTrue(phoneC2.service.runSync() is SyncRunOutcome.Synced) // Giro 1 post-switch
    now += 5_000L
    assertTrue(phoneC2.service.runSync() is SyncRunOutcome.Synced) // Giro 2 (spazio gia' inizializzato!)
    assertTrue("Untouched B/C non deve mai popolare PREFERENCES vuote nemmeno al Giro 2+", relayCleanC.rows(FluidWeatherSyncSpaces.PREFERENCES).isEmpty())

    // 3. Modifica offline + ripristino al valore `lastPrefs` mentre la riga SQLite e' ancora dirty
    //    (anche se `lastPrefs` nel sidecar era rimasto al vecchio valore per un crash pre-postCapture):
    //    il giro successivo DEVE sovrascrivere il campo dirty con il valore ripristinato!
    val relayRevert = MemorySyncRelay(now = { now })
    val fakeRelay = FakeSyncRelay(relayRevert)
    val devRev = TestDevice("dev_pref_revert", tempRoot, fakeRelay, accountState = signedIn("acc-R"), appKeys = keys, clockMillis = { now })
    devRev.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    assertTrue(devRev.service.runSync() is SyncRunOutcome.Synced)

    // Offline: cambia in FAHRENHEIT -> catturato in SQLite dirty, ma push fallisce offline!
    now += 2_000L
    fakeRelay.online = false
    devRev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertEquals(SyncRunOutcome.RetryableOffline, devRev.service.runSync())

    // Simula anche il caso peggiore: crash prima di `postCaptureMeta`, quindi `lastPrefs` e' ancora CELSIUS!
    val metaDirty = devRev.syncStore.readMetadata(devRev.syncStore.currentGeneration(), "acc-R")!!
    assertTrue(
      devRev.syncStore.writeMetadata(
        devRev.syncStore.currentGeneration(),
        "acc-R",
        metaDirty.copy(lastPrefs = metaDirty.lastPrefs?.copy(unitTemperature = TemperatureUnit.CELSIUS.name)),
      ),
    )

    // L'utente ripristina CELSIUS prima che torni la rete -> al ritorno online il cloud deve ricevere CELSIUS!
    now += 2_000L
    devRev.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    fakeRelay.online = true
    assertTrue(devRev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.CELSIUS, devRev.gateway.units.temperature)

    val peerRev = TestDevice("peer_pref_revert", tempRoot, relayRevert, accountState = signedIn("acc-R"), appKeys = keys, clockMillis = { now })
    assertTrue(peerRev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(
      "Il revert offline deve sovrascrivere il campo dirty invece di inviare FAHRENHEIT al cloud",
      TemperatureUnit.CELSIUS,
      peerRev.gateway.units.temperature,
    )
  }

  @Test
  fun retryLaterMetadataIoFailureReturnsRetryableStorageIoWhileKeepingInMemoryCooldown() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val failMetaSync = AtomicBoolean(false)
    val relay429 = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        failMetaSync.set(true)
        throw SyncRelayException(SyncFailure.RetryLater(60_000L))
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = SyncPushResult(emptyList(), emptyList())
    }
    val dev = TestDevice("dev_429_meta_io", tempRoot, relay429, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.syncStore.syncDirectoryAction = {
      if (failMetaSync.get()) throw IOException("simulated EIO persisting retryNotBeforeMillis")
    }

    assertEquals(
      "Fallimento I/O nel persistere retryNotBeforeMillis deve propagare RetryableStorageIo",
      SyncRunOutcome.RetryableStorageIo,
      dev.service.runSync(),
    )
    // E nonostante l'errore su disco, la scadenza in memoria resta attiva sul giro successivo!
    failMetaSync.set(false)
    now += 5_000L
    assertEquals(SyncRunOutcome.RetryableLater(55_000L, alreadyScheduled = true), dev.service.runSync())
  }

  @Test
  fun recoverPendingSyncStorageReturnsImmediatelyWhileSlowNetworkSyncHoldsMutex() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val enteredNetwork = CompletableDeferred<Unit>()
    val releaseNetwork = CompletableDeferred<Unit>()
    val slowRelay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        enteredNetwork.complete(Unit)
        releaseNetwork.await()
        return SyncPullResult.Rows(emptyList(), since, hasMore = false)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = SyncPushResult(emptyList(), emptyList())
    }
    val bgExec = Executors.newSingleThreadExecutor()
    val bgDisp = bgExec.asCoroutineDispatcher()
    try {
      val dev = TestDevice(
        name = "dev_lockfree_recover",
        stateDir = tempRoot,
        relay = slowRelay,
        accountState = signedIn("acc-1"),
        appKeys = keys,
        clockMillis = { now },
        dispatcher = bgDisp,
      )
      val slowSyncJob = launch { dev.service.runSync() }
      enteredNetwork.await()

      // Mentre `runSync()` e' bloccato sulla rete tenendo `syncOpMutex`, `recoverPendingSyncStorage()`
      // DEVE completare subito tramite il percorso rapido lock-free (mai stallo per widget/allarmi/Aria)!
      val recovered = withTimeout(2_000L) { dev.service.recoverPendingSyncStorage() }
      assertTrue(recovered)

      releaseNetwork.complete(Unit)
      slowSyncJob.join()
    } finally {
      bgDisp.close()
      bgExec.shutdownNow()
    }
  }

  @Test
  fun r5_concurrentPreferenceEditBetweenPlacesAndUnitsApplyIsPreservedByAtomicBeforeCommitRollback() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    // Peer carica 1 citta' + vento in MPH + cambio notifiche.
    val peer = TestDevice("peer_r5_4", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    peer.gateway.places.add(Place(1L, "Verona", "Veneto", 45.43, 10.99))
    peer.gateway.units = UnitOverrides(wind = WindUnit.MPH)
    peer.gateway.notifications = NotificationSettings(dailySummary = !NotificationSettings().dailySummary)
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    // Dev locale sincronizzato all'inizio (baseline noto), poi peer aggiorna di nuovo.
    val devGw = InMemoryGateway()
    val dev = TestDevice("dev_r5_4", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now }, gateway = devGw)
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    now += 5_000L
    peer.gateway.places.add(Place(2L, "Padova", "Veneto", 45.41, 11.88))
    peer.gateway.units = UnitOverrides(wind = WindUnit.KNOTS)
    peer.gateway.notifications = NotificationSettings(dailySummary = !peer.gateway.notifications.dailySummary)
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    // Simula un edit concorrente locale di `units.temperature = FAHRENHEIT` che avviene DOPO l'inizio
    // dell'apply (durante il commit di PLACES) e PRIMA del commit di UNITS, seguito da fallimento
    // della conferma LIVE post-commit -> il rollback CAS con `(pre, written)` catturati in `beforeCommit`
    // DEVE ripristinare `wind = MPH` PRESERVANDO l'edit concorrente `temperature = FAHRENHEIT`!
    var injected = false
    var failPostCommit = false
    devGw.onBeforeReplacePlaces = {
      if (!injected) {
        injected = true
        devGw.units = devGw.units.copy(temperature = TemperatureUnit.FAHRENHEIT)
        // Fa fallire la conferma LIVE post-commit (dopo il commit di PLACES e UNITS)!
        failPostCommit = true
      }
    }
    dev.liveRefreshState = {
      if (failPostCommit) null else signedIn("acc-1")
    }
    now += 5_000L
    assertEquals(SyncRunOutcome.WipedOrSwitched, dev.service.runSync())
    assertTrue("L'hook onBeforeReplacePlaces deve essere scattato durante l'apply", injected)
    assertEquals(
      "L'edit concorrente su temperature catturato atomicamente in beforeCommit non deve mai andare perso nel rollback!",
      TemperatureUnit.FAHRENHEIT,
      devGw.units.temperature,
    )
    assertEquals(
      "Il campo remoto `wind` deve invece essere annullato al valore pre-apply MPH",
      WindUnit.MPH,
      devGw.units.wind,
    )
  }

  @Test
  fun r5_walUnlinkDirFsyncFailureStaysFailClosedAcrossRecoverPendingSyncStorageUntilDirFsyncSucceeds() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val peer = TestDevice("peer_r5_5", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    peer.gateway.places.add(Place(1L, "Genova", "Liguria", 44.41, 8.93))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    val dev = TestDevice("dev_r5_5", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val failOnWalUnlinkDirSync = AtomicBoolean(false)
    val defaultDirSync = dev.syncStore.syncDirectoryAction
    dev.syncStore.syncDirectoryAction = { dir ->
      // Fallisce l'fsync della directory SUBITO dopo che applyWalFile e' stato rimosso (post-commit)!
      if (failOnWalUnlinkDirSync.get() && !dev.syncStore.applyWalFile.exists()) {
        throw IOException("simulated dir fsync failure after WAL unlink")
      }
      defaultDirSync(dir)
    }
    // Attiva il fault solo quando PLACES inizia a scrivere (quindi il WAL e' gia' stato creato).
    dev.gateway.onBeforeReplacePlaces = { failOnWalUnlinkDirSync.set(true) }

    assertEquals(SyncRunOutcome.RetryableStorageIo, dev.service.runSync())
    assertFalse("Il file WAL e' gia' stato scollegato, ma fsync(stateDir) e' fallito!", dev.syncStore.applyWalFile.exists())
    assertTrue("hasPendingDirSync deve essere true dopo fallimento fsync(stateDir)", dev.syncStore.hasPendingDirSync())
    assertFalse("Il gate UI deve restare chiuso (`ready = false`) finche' fsync(stateDir) non riesce!", dev.service.storageGateState.value.ready)
    assertTrue("La finestra provvisoria deve restare dispari", dev.service.isSyncProvisional())

    // Anche il successivo `recoverPendingSyncStorage()` DEVE fallire chiuso finche' `syncDirectoryAction` lancia!
    assertFalse(dev.service.recoverPendingSyncStorage())
    assertFalse(dev.service.storageGateState.value.ready)

    // Appena `fsync(stateDir)` riesce, `recoverPendingSyncStorage()` sblocca pulitamente!
    failOnWalUnlinkDirSync.set(false)
    assertTrue(dev.service.recoverPendingSyncStorage())
    assertFalse(dev.syncStore.hasPendingDirSync())
    assertTrue(dev.service.storageGateState.value.ready)
    assertFalse(dev.service.isSyncProvisional())
  }

  @Test
  fun r5_filteredUntransmittedBatchReplaysIdenticallyAfterAmbiguousRetryAndPerSpaceTrackerNeverEvictsOtherSpace() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    val seenWireRecordIdsByAttempt = mutableListOf<List<String>>()
    var placePushAttempt = 0
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PLACES) {
          placePushAttempt++
          seenWireRecordIdsByAttempt += batch.changes.map { it.recordId }
          return when (placePushAttempt) {
            1 -> throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("DNS unreachable before write"))
            2 -> {
              // Tentativo 2 (dopo filtraggio locale di r1): trasmette sul cavo solo r2 ma fallisce in modo AMBIGUO!
              innerRelay.push(space, batch)
              throw SyncRelayException(SyncFailure.Offline, IOException("read timeout after write"))
            }
            else -> innerRelay.push(space, batch)
          }
        }
        return innerRelay.push(space, batch)
      }
    }

    val dev = TestDevice("dev_r5_6", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "DaEliminare", null, 45.0, 9.0))
    dev.gateway.places.add(Place(2L, "DaMantenere", null, 44.0, 10.0))

    // Tentativo 1: fallisce prima di scrivere un solo byte (`SyncNoBytesSentException`) -> batch `[r1, r2]` untransmitted.
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertEquals(1, seenWireRecordIdsByAttempt.size)
    assertEquals(2, seenWireRecordIdsByAttempt[0].size)

    // L'utente elimina localmente "DaEliminare" (r1) prima del tentativo 2!
    dev.gateway.places.removeAll { it.id == 1L }
    now += 2_000L

    // Tentativo 2: filtra r1, invia SOLO `[r2]` e fallisce in modo ambiguo -> persiste `omittedRecordIds = {r1}`!
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertEquals(2, seenWireRecordIdsByAttempt.size)
    assertEquals("Tentativo 2 deve omettere r1 e inviare solo r2", 1, seenWireRecordIdsByAttempt[1].size)
    val keptRecordId = seenWireRecordIdsByAttempt[1].single()

    // Tentativo 3 (replay dopo errore ambiguo): DEVE rigiocare ESATTAMENTE `[r2]` verbatim (r1 MAI sul cavo,
    // nemmeno in un eventuale push successivo del nuovo sortOrder di r2!).
    now += 2_000L
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertTrue("Almeno 3 push devono essere avvenuti (tentativo 1, 2 e replay 3)", seenWireRecordIdsByAttempt.size >= 3)
    assertEquals(
      "Tentativo 3 dopo errore ambiguo deve rigiocare esattamente il batch filtrato [r2] senza mai far riapparire r1!",
      listOf(keptRecordId),
      seenWireRecordIdsByAttempt[2],
    )
    assertTrue(
      "Nessun invio dopo l'eliminazione locale di r1 deve mai contenere r1 sul cavo",
      seenWireRecordIdsByAttempt.drop(1).all { it == listOf(keptRecordId) },
    )

    // Verifica secondaria: `inflightTrackers` per-spazio conserva il tracker di ROUTINES anche dopo > 70 push su PLACES!
    val metaNow = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    val routineTracker = InflightBatchTracker("idem-routines-pinned", possiblyTransmitted = true, omittedRecordIds = setOf("r_omitted"))
    dev.syncStore.writeMetadata(
      dev.syncStore.currentGeneration(),
      "acc-1",
      metaNow.copy(inflightTrackers = mapOf(FluidWeatherSyncSpaces.ROUTINES.value to routineTracker)),
    )
    for (i in 1..70) {
      val gen = dev.syncStore.currentGeneration()
      dev.syncStore.updateMetadata(gen, "acc-1") { m ->
        m.copy(
          inflightTrackers = m.inflightTrackers + (
            FluidWeatherSyncSpaces.PLACES.value to InflightBatchTracker("idem-place-$i", possiblyTransmitted = true)
          ),
        )
      }
    }
    val metaAfter70 = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    assertEquals(
      "Il tracker per-spazio di ROUTINES non deve MAI essere evitto da 70 push su PLACES",
      routineTracker,
      metaAfter70.inflightTrackers[FluidWeatherSyncSpaces.ROUTINES.value],
    )
  }

  @Test
  fun r5_uninitializedPreferencesLocalRevertIsReconciledBeforePullSoStaleDirtyValueNeverReachesCloud() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    var blockPrefsPush = true
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PREFERENCES && blockPrefsPush) {
          throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("offline during initial prefs push"))
        }
        return innerRelay.push(space, batch)
      }
    }

    // Dispositivo fresco (PREFERENCES NON ancora in `initialSyncedSpaces`!): imposta FAHRENHEIT e sincronizza.
    // Il pull iniziale riesce su cloud vuoto, la cattura scrive `u_temp = FAHRENHEIT` su SQLite (dirty!),
    // poi il push fallisce offline -> `PREFERENCES` resta NON inizializzato!
    val dev = TestDevice("dev_r5_7", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())

    // Simula crash fra `.edit()` su SQLite e scrittura di `lastPrefs` nel sidecar (azzerando `lastPrefs` a null!).
    val gen = dev.syncStore.currentGeneration()
    val metaAfterFail = dev.syncStore.readMetadata(gen, "acc-1")!!
    assertFalse("PREFERENCES non e' ancora inizializzato", metaAfterFail.isSpaceInitialized(FluidWeatherSyncSpaces.PREFERENCES.value))
    dev.syncStore.writeMetadata(gen, "acc-1", metaAfterFail.copy(lastPrefs = null))

    // L'utente annulla FAHRENHEIT tornando al default locale (`temperature = null`) prima del giro successivo!
    dev.gateway.units = UnitOverrides(temperature = null)
    blockPrefsPush = false
    now += 5_000L

    // Nel giro successivo, `reconcilePendingLocalIntentsBeforePull` DEVE sovrascrivere il campo dirty `u_temp`
    // PRIMA del pull/push iniziale di PREFERENCES -> FAHRENHEIT non raggiunge MAI il cloud!
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(
      "Il revert locale a default deve sopravvivere localmente",
      null,
      dev.gateway.units.temperature,
    )
    val peerCheck = TestDevice("peer_r5_7", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(peerCheck.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(
      "FAHRENHEIT annullato localmente non deve MAI arrivare al cloud/peer!",
      null,
      peerCheck.gateway.units.temperature,
    )
  }

  @Test
  fun r5_manualSyncNowSurvivesCallerScopeCancellationAndSameAccountApplyKeepsRootNavigationGateReady() = runBlocking {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val peer = TestDevice("peer_r5_8", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    peer.gateway.places.add(Place(1L, "Bari", "Puglia", 41.12, 16.87))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    val enteredApply = CompletableDeferred<Unit>()
    val resumeApplyLatch = java.util.concurrent.CountDownLatch(1)
    var gateReadyDuringApply = false
    var syncProvisionalDuringApply = false

    val bgExec = Executors.newFixedThreadPool(2)
    val bgDisp = bgExec.asCoroutineDispatcher()
    val appScope = CoroutineScope(SupervisorJob() + bgDisp)
    try {
      val devGw = InMemoryGateway()
      val dev = TestDevice(
        name = "dev_r5_8",
        stateDir = tempRoot,
        relay = relay,
        accountState = signedIn("acc-1"),
        appKeys = keys,
        clockMillis = { now },
        dispatcher = bgDisp,
        gateway = devGw,
        manualSyncScope = appScope,
      )
      devGw.onBeforeReplacePlaces = {
        gateReadyDuringApply = dev.service.storageGateState.value.ready
        syncProvisionalDuringApply = dev.service.isSyncProvisional()
        enteredApply.complete(Unit)
        resumeApplyLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
      }

      // Lancia `syncNow()` dentro uno scope UI effimero e lo CANCELLA a meta' apply!
      val uiJob = launch(bgDisp) { dev.service.syncNow("acc-1") }
      withTimeout(5_000L) { enteredApply.await() }

      assertTrue("Durante un apply stesso-account, storageGateState.ready DEVE restare true (non smontare NavHost!)", gateReadyDuringApply)
      assertTrue("Durante un apply stesso-account, isSyncProvisional() DEVE comunque essere true (protegge Flow/backup/PampAI!)", syncProvisionalDuringApply)

      // Cancella lo scope chiamante (simula chiusura schermata Impostazioni) e lascia finire l'apply su manualSyncScope!
      uiJob.cancel()
      resumeApplyLatch.countDown()

      // Attende che il sync in `manualSyncScope` termini pulitamente senza rollback spurio!
      val deadline = System.currentTimeMillis() + 5_000L
      while (System.currentTimeMillis() < deadline && (dev.service.isSyncProvisional() || devGw.places.none { it.name == "Bari" })) {
        Thread.sleep(25L)
      }
      assertFalse("La finestra provvisoria deve chiudersi a fine sync", dev.service.isSyncProvisional())
      assertTrue("syncNow() su manualSyncScope deve completare l'apply anche se lo scope UI si cancella!", devGw.places.any { it.name == "Bari" })
    } finally {
      appScope.cancel()
      bgDisp.close()
      bgExec.shutdownNow()
    }
  }

  @Test
  fun r5_retryLaterAbsoluteDeadlineDoesNotDriftAfterSlowApplyAndCooldownEntryRetriesMetadataPersistence() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    val peer = TestDevice("peer_r5_9", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    peer.gateway.places.add(Place(1L, "Catania", "Sicilia", 37.50, 15.08))
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    // 1. PLACES riesce, ROUTINES riceve 429 (Retry-After: 30s al tempo T0 -> scadenza assoluta T0 + 30s).
    //    Poi l'apply locale di PLACES impiega 5 secondi simulati (`now += 5_000L`): la scadenza persistita
    //    DEVE rimanere esattamente `T0 + 30s` (ZERO drift a `T0 + 35s`!) e l'esito deve riportare 25s residui.
    val t0 = now
    val relay429SecondSpace = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (space == FluidWeatherSyncSpaces.ROUTINES) {
          throw SyncRelayException(SyncFailure.RetryLater(30_000L))
        }
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = innerRelay.push(space, batch)
    }
    val devGw = InMemoryGateway().apply {
      onBeforeReplacePlaces = { now += 5_000L } // 5 secondi spesi nell'apply dopo il 429!
    }
    val dev = TestDevice("dev_r5_9a", tempRoot, relay429SecondSpace, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now }, gateway = devGw)
    val out = dev.service.runSync() as SyncRunOutcome.RetryableLater
    assertEquals("Il residuo restituito deve riflettere i 5s gia' trascorsi durante l'apply", 25_000L, out.afterMillis)
    val persistedAfterSlowApply = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")!!
    assertEquals(
      "La scadenza assoluta Retry-After su disco NON deve mai slittare dopo un apply lento!",
      t0 + 30_000L,
      persistedAfterSlowApply.retryNotBeforeMillis,
    )

    // 2. Se la persistenza iniziale del 429 fallisce su disco (`IOException`), l'ingresso nel cooldown
    //    del giro successivo DEVE riprovare a persistere `retryNotBeforeMillis` in modo stretto su disco!
    val failDirSync = AtomicBoolean(false)
    val t1 = now
    val relay429Immediate = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        failDirSync.set(true)
        throw SyncRelayException(SyncFailure.RetryLater(40_000L))
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = SyncPushResult(emptyList(), emptyList())
    }
    val dev2 = TestDevice("dev_r5_9b", tempRoot, relay429Immediate, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val defaultDirSync = dev2.syncStore.syncDirectoryAction
    dev2.syncStore.syncDirectoryAction = { dir ->
      if (failDirSync.get()) throw IOException("simulated EIO persisting 429 cooldown")
      defaultDirSync(dir)
    }
    assertEquals(SyncRunOutcome.RetryableStorageIo, dev2.service.runSync())
    // Finche' il disco continua a fallire, anche il retry in ingresso cooldown fallisce con RetryableStorageIo.
    assertEquals(SyncRunOutcome.RetryableStorageIo, dev2.service.runSync())
    // Appena il disco torna sano, l'ingresso nel cooldown riprova e PERSISTE `t1 + 40_000L` su disco!
    failDirSync.set(false)
    now += 4_000L
    val cooldownOut = dev2.service.runSync() as SyncRunOutcome.RetryableLater
    assertEquals(36_000L, cooldownOut.afterMillis)
    val persistedRetryMeta = dev2.syncStore.readMetadata(dev2.syncStore.currentGeneration(), "acc-1")!!
    assertEquals(
      "L'ingresso nel cooldown deve aver finalmente persistito `retryNotBeforeMillis` su disco",
      t1 + 40_000L,
      persistedRetryMeta.retryNotBeforeMillis,
    )
  }

  @Test
  fun r5_completeAccountSwitchLocallyCancelsHangingNetworkRoundOfAccountAImmediately() = runBlocking {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relaySeed = MemorySyncRelay(now = { now })

    // Pre-lega il dispositivo ad Account A con 1 citta' locale di A.
    val enteredHangingPull = CompletableDeferred<Unit>()
    val neverReturns = CompletableDeferred<Unit>()
    var hangPull = false
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (hangPull) {
          enteredHangingPull.complete(Unit)
          neverReturns.await() // Simula socket lenta/appesa che non risponderebbe mai!
        }
        return relaySeed.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = relaySeed.push(space, batch)
    }

    val bgExec = Executors.newFixedThreadPool(2)
    val bgDisp = bgExec.asCoroutineDispatcher()
    try {
      val dev = TestDevice(
        name = "dev_r5_10",
        stateDir = tempRoot,
        relay = relay,
        accountState = signedIn("acc-A"),
        appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
        clockMillis = { now },
        dispatcher = bgDisp,
      )
      dev.gateway.places.add(Place(1L, "SegretaA", null, 45.0, 9.0))
      assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)

      // Avvia un secondo giro di A che rimane appeso sulla rete trattenendo `syncOpMutex`!
      hangPull = true
      val hangingSyncA = async(bgDisp) { dev.service.runSync("acc-A") }
      withTimeout(5_000L) { enteredHangingPull.await() }

      // L'utente passa ad Account B: `completeAccountSwitchLocallyIfNeeded("acc-B")` DEVE annullare
      // all'istante il giro di rete di A e completare lo svuotamento locale di B senza attendere `neverReturns`!
      dev.accountState = signedIn("acc-B")
      dev.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))

      val switchedOk = withTimeout(5_000L) { dev.service.completeAccountSwitchLocallyIfNeeded("acc-B") }
      assertTrue("Switch locale verso B deve completare rapidamente cancellando la rete appesa di A", switchedOk)
      assertEquals(
        "Il giro appeso di A deve uscire pulitamente come WipedOrSwitched",
        SyncRunOutcome.WipedOrSwitched,
        withTimeout(5_000L) { hangingSyncA.await() },
      )
      assertTrue("Gli store locali di A devono essere completamente svuotati per B", dev.gateway.places.isEmpty())
      assertEquals("acc-B", dev.service.storageGateState.value.boundAccountId)
      assertTrue(dev.service.storageGateState.value.ready)
    } finally {
      bgDisp.close()
      bgExec.shutdownNow()
    }
  }

  @Test
  fun r6_coldStartOnAccountBoundDeviceHoldsGateClosedUntilLiveStoreConfirmsAndClearsAOnSwitchToB() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    val sharedGw = InMemoryGateway()
    sharedGw.places.add(Place(1L, "CasaSegretaDiA", "Lombardia", 45.46, 9.19))
    val devA = TestDevice(
      name = "dev_r6_cold",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
      gateway = sharedGw,
    )
    assertTrue(devA.service.runSync("acc-A") is SyncRunOutcome.Synced)

    // Simula avvio a freddo mentre lo Store e' passato ad Account B, ma l'IPC Store e' in ritardo (`null`)
    // e la cache iniziale parte ancora su `NoStore` (esattamente come `PampaAccount.state(ctx)` all'avvio!).
    var storeResponse: AccountState? = null
    val coldRestart = TestDevice(
      name = "dev_r6_cold",
      stateDir = tempRoot,
      relay = relay,
      accountState = AccountState.NoStore,
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB)),
      clockMillis = { now },
      liveRefreshState = { storeResponse },
      gateway = sharedGw,
      startupAnswerLimitMillis = 10_000L,
    )
    assertFalse("All'avvio a freddo su dispositivo legato ad A, accountConfirmed DEVE partire false!", coldRestart.service.storageGateState.value.accountConfirmed)
    assertTrue("I flussi pubblici devono restare bloccati (`storageProvisional = true`) prima della conferma Store", coldRestart.syncProvisionalEvents.lastOrNull() == true)
    // Entro il limite si aspetta lo Store: mentre non risponde il gate resta chiuso.
    val confirming = async(Dispatchers.Default) { coldRestart.service.confirmStartupAccountIfBound() }
    withContext(Dispatchers.Default) { delay(100L) }
    assertFalse(coldRestart.service.storageGateState.value.accountConfirmed)

    // Appena lo Store risponde LIVE con Account B, confirmStartupAccountIfBound() svuota subito i dati di A
    // SENZA rete relay e apre il gate legato a B!
    coldRestart.accountState = signedIn("acc-B")
    storeResponse = signedIn("acc-B")
    assertTrue(confirming.await())
    assertTrue("I dati di Account A devono essere svuotati prima di aprire la UI a B!", sharedGw.places.isEmpty())
    assertEquals("acc-B", coldRestart.service.storageGateState.value.boundAccountId)
    assertTrue(coldRestart.service.storageGateState.value.ready)
    assertTrue(coldRestart.service.storageGateState.value.accountConfirmed)
    assertEquals(false, coldRestart.syncProvisionalEvents.lastOrNull())
  }

  /** 2.2.1 · Uno Store che c'e' ma non risponde mai: l'app si apre lo stesso, con i suoi dati e senza mandare niente. */
  @Test
  fun aStoreThatNeverAnswersCannotKeepTheAppClosed() = runTest {
    val now = 1_788_000_000_000L
    val relay = MemorySyncRelay(now = { now })
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val gateway = InMemoryGateway().apply { places.add(Place(1L, "Firenze", "Toscana", 43.77, 11.25)) }
    val store = InMemorySyncStore()
    val before = TestDevice("dev_silent", tempRoot, relay, signedIn("acc-A"), keys, { now }, gateway = gateway, backingStoreFactory = { store })
    assertTrue(before.service.runSync("acc-A") is SyncRunOutcome.Synced)

    var live: AccountState? = null
    var asked = 0
    val dev = TestDevice(
      "dev_silent", tempRoot, relay, AccountState.NoStore, keys, { now }, liveRefreshState = { asked++; live }, gateway = gateway,
      backingStoreFactory = { store }, startupAnswerLimitMillis = 500L,
    )
    assertFalse(dev.service.storageGateState.value.accountConfirmed)
    assertTrue(dev.service.confirmStartupAccountIfBound())
    assertTrue("si e' chiesto piu' di una volta", asked >= 2)
    assertTrue(dev.service.storageGateState.value.let { it.ready && it.accountConfirmed })
    assertEquals("i flussi dei dati si aprono", false, dev.syncProvisionalEvents.last())
    assertEquals(listOf("Firenze"), gateway.places.map { it.name })

    // Aperta non vuol dire confermata: finche' lo Store tace non parte niente.
    val rows = relay.rows(FluidWeatherSyncSpaces.PLACES).size
    gateway.places.add(Place(2L, "Livorno", "Toscana", 43.55, 10.31))
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync(refreshAccount = false))
    assertEquals(rows, relay.rows(FluidWeatherSyncSpaces.PLACES).size)

    // Lo Store torna a rispondere: la sincronizzazione riparte da sola, senza perdere quello aggiunto intanto.
    live = signedIn("acc-A")
    dev.accountState = signedIn("acc-A")
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf("Firenze", "Livorno"), gateway.places.map { it.name })
  }

  /** 2.2.1 · Un'uscita da remoto gia' confermata vince: quei dati non si mostrano, per quanto duri. */
  @Test
  fun aConfirmedRemoteExitKeepsTheAppClosed() = runTest {
    val now = 1_788_000_000_000L
    val relay = MemorySyncRelay(now = { now })
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val gateway = InMemoryGateway().apply { places.add(Place(1L, "Firenze", "Toscana", 43.77, 11.25)) }
    val before = TestDevice("dev_exit", tempRoot, relay, signedIn("acc-A"), keys, { now }, gateway = gateway)
    assertTrue(before.service.runSync("acc-A") is SyncRunOutcome.Synced)

    // Lo dice una volta, poi tace: l'uscita resta da fare.
    var asked = 0
    val dev = TestDevice(
      "dev_exit", tempRoot, relay, AccountState.SignedOut, keys, { now },
      startupAnswer = { if (asked++ == 0) StartupAnswer.ExitPending else StartupAnswer.None }, gateway = gateway,
    )
    repeat(3) { assertFalse(dev.service.confirmStartupAccountIfBound()) }
    assertFalse(dev.service.storageGateState.value.accountConfirmed)
    assertTrue(dev.service.remoteExitPendingAtStartup)
    assertEquals(true, dev.syncProvisionalEvents.last())
  }

  @Test
  fun r6_twoPhaseCommitWalFinishesNextMetadataAfterCrashSoSubsequentLocalRevertIsCaptured() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    // 1. Dispositivo locale parte con baseline CELSIUS sincronizzato.
    val devGw = InMemoryGateway().apply { units = UnitOverrides(temperature = TemperatureUnit.CELSIUS) }
    val dev = TestDevice("dev_r6_2pc", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now }, gateway = devGw)
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)

    // 2. Un peer imposta FAHRENHEIT sul cloud.
    val peer = TestDevice("peer_r6_2pc", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    peer.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    now += 2_000L
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)

    // 3. Simula un crash subito DOPO che il punto di commit 2PC (`committedNextMetadata`) e' stato scritto
    //    nel WAL e PRIMA che `metaFile` riceva `nextMeta` (iniettando IOException sul writeMetadata finale!).
    val failMetaRenameAfterCommitWal = AtomicBoolean(false)
    val defaultSync = dev.syncStore.syncDirectoryAction
    dev.syncStore.syncDirectoryAction = { dir ->
      val wal = if (dev.syncStore.applyWalFile.exists()) {
        runCatching { dev.syncStore.readApplyRollbackWalStrict() }.getOrNull() as? SyncApplyWalReadResult.Valid
      } else null
      if (wal?.journal?.committedNextMetadata != null && failMetaRenameAfterCommitWal.get()) {
        throw IOException("simulated crash between 2PC commit WAL and metaFile write")
      }
      defaultSync(dir)
    }
    failMetaRenameAfterCommitWal.set(true)
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableStorageIo, dev.service.runSync())
    assertEquals("DataStore locale ha gia' applicato FAHRENHEIT", TemperatureUnit.FAHRENHEIT, devGw.units.temperature)
    assertTrue("Il WAL 2PC con committedNextMetadata deve restare su disco per la recovery", dev.syncStore.applyWalFile.exists())

    // 4. Riavvio pulito: `recoverPendingSyncStorage()` completa il commit di `committedNextMetadata`
    //    (aggiornando `lastPrefs` a FAHRENHEIT!) e ritira il WAL.
    val restarted = TestDevice("dev_r6_2pc", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now }, gateway = devGw)
    assertTrue(restarted.service.recoverPendingSyncStorage())
    assertTrue(restarted.service.confirmStartupAccountIfBound())
    assertFalse(restarted.syncStore.applyWalFile.exists())
    assertEquals(
      "Il baseline `lastPrefs` deve riflettere FAHRENHEIT dopo la recovery 2PC",
      TemperatureUnit.FAHRENHEIT.name,
      restarted.syncStore.readMetadata(restarted.syncStore.currentGeneration(), "acc-1")?.lastPrefs?.unitTemperature,
    )

    // 5. Ora l'utente riporta localmente la temperatura a CELSIUS: siccome il baseline e' FAHRENHEIT,
    //    il cambio locale viene catturato e sincronizzato al cloud (NON sovrascritto di nuovo da FAHRENHEIT!).
    devGw.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    now += 2_000L
    assertTrue(restarted.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.CELSIUS, devGw.units.temperature)
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.CELSIUS, peer.gateway.units.temperature)
  }

  @Test
  fun r6_routinesCaptureDoesNotErasePlacesLiveInflightTrackerAcrossAmbiguousRetry() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    var placePushAttempt = 0
    val placesWireIds = mutableListOf<List<String>>()
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int) = innerRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PLACES) {
          placePushAttempt++
          placesWireIds += batch.changes.map { it.recordId }
          return when (placePushAttempt) {
            1 -> throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("no bytes sent"))
            2 -> {
              // Tentativo 2 (filtrato a [r2]): trasmette e fallisce ambiguamente!
              innerRelay.push(space, batch)
              throw SyncRelayException(SyncFailure.Offline, IOException("ambiguous timeout"))
            }
            else -> innerRelay.push(space, batch)
          }
        }
        return innerRelay.push(space, batch)
      }
    }

    val dev = TestDevice("dev_r6_5", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.places.add(Place(1L, "P1", null, 45.0, 9.0))
    dev.gateway.places.add(Place(2L, "P2", null, 44.0, 10.0))
    // Giro 1: PLACES fallisce no-bytes (non inizializzato), ROUTINES & PREFS riescono.
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertEquals(2, placesWireIds[0].size)

    // Elimina P1 localmente e aggiunge un nuovo Momento (che verra' catturato in Step 2 di ROUTINES
    // subito DOPO il fallimento ambiguo di PLACES in Step 1!).
    dev.gateway.places.removeAll { it.id == 1L }
    dev.gateway.routines.add(
      RoutineWindow("rt-concurrent", "Sera", setOf(DayOfWeek.MONDAY), LocalTime.of(18, 0), LocalTime.of(19, 0)),
    )
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertEquals(1, placesWireIds[1].size)
    val r2Id = placesWireIds[1].single()

    // Verifica CRITICA: la cattura di ROUTINES NON deve aver cancellato `inflightTrackers[PLACES]`!
    val trackerAfterRound2 = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-1")
      ?.inflightTrackers?.get(FluidWeatherSyncSpaces.PLACES.value)
    assertTrue(
      "Il tracker live di PLACES deve sopravvivere alla cattura di ROUTINES nello stesso giro!",
      trackerAfterRound2 != null && trackerAfterRound2.possiblyTransmitted && trackerAfterRound2.omittedRecordIds.size == 1,
    )

    // Anche eliminando P2 prima del giro 3, il replay DEVE inviare esattamente `[r2]` verbatim (e poi lapide)!
    dev.gateway.places.clear()
    now += 2_000L
    assertTrue(dev.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(
      "Il replay del batch ambiguo di PLACES deve restare verbatim [r2] anche dopo cattura ROUTINES + delete P2",
      listOf(r2Id),
      placesWireIds[2],
    )
  }

  @Test
  fun r6_revertedPreferenceSupersededBeforeTransmissionNeverReachesRelayEvenIfPullFails() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val innerRelay = MemorySyncRelay(now = { now })

    var failPrefsPushNoBytes = true
    var failPrefsPull = false
    var prefsPushWireCalls = 0
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (space == FluidWeatherSyncSpaces.PREFERENCES && failPrefsPull) {
          throw SyncRelayException(SyncFailure.Offline, IOException("pull offline after revert"))
        }
        return innerRelay.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PREFERENCES) {
          prefsPushWireCalls++
          if (failPrefsPushNoBytes) {
            throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("no bytes sent on FAHRENHEIT"))
          }
        }
        return innerRelay.push(space, batch)
      }
    }

    // Giro 1: cattura FAHRENHEIT -> push fallisce PRIMA di inviare byte (`SyncNoBytesSentException`).
    val dev = TestDevice("dev_r6_6", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())
    assertEquals(1, prefsPushWireCalls)

    // L'utente annulla FAHRENHEIT tornando a default (`null`) e nel giro 2 il `pull()` fallisce offline!
    dev.gateway.units = UnitOverrides(temperature = null)
    failPrefsPushNoBytes = false
    failPrefsPull = true
    now += 2_000L
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync())

    // Il vecchio batch congelato con FAHRENHEIT DEVE essere stato scartato senza MAI toccare il relay!
    assertEquals(
      "Il batch congelato FAHRENHEIT superato dal revert locale NON deve mai arrivare al relay!",
      1,
      prefsPushWireCalls,
    )
    // E nessun record FAHRENHEIT esiste sul relay!
    val spyPeer = TestDevice("spy_r6_6", tempRoot, innerRelay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(spyPeer.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(null, spyPeer.gateway.units.temperature)
  }

  @Test
  fun r6_routineSubMinuteLocalTimePrecisionSurvivesLiveSyncAndApplyRollbackWal() = runTest {
    val now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })

    val preciseRoutine = RoutineWindow(
      id = "sec-precision",
      name = "Finestra Precisa",
      daysOfWeek = setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
      start = LocalTime.of(9, 0, 10),
      end = LocalTime.of(9, 0, 50),
    )

    // 1. Live multi-device sync deve preservare esattamente 09:00:10 -> 09:00:50 (non troncare a 09:00 == 09:00!).
    val devA = TestDevice("dev_r6_7a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    devA.gateway.routines.add(preciseRoutine)
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)

    val devB = TestDevice("dev_r6_7b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(listOf(preciseRoutine), devB.gateway.routines)

    // 2. Anche il WAL di rollback apply deve serializzare e decodificare senza perdere i secondi!
    val journal = SyncApplyRollbackJournal(
      remainingDomains = setOf(WipeDomain.ROUTINES),
      routinesPre = listOf(preciseRoutine),
      routinesWritten = emptyList(),
    )
    devB.syncStore.writeApplyRollbackWalStrict(journal)
    val decoded = devB.syncStore.readApplyRollbackWalStrict() as SyncApplyWalReadResult.Valid
    assertEquals(listOf(preciseRoutine), decoded.journal.routinesPre)
    devB.syncStore.deleteApplyRollbackWalStrict()

    // 3. Retrocompatibilita' con vecchie finestre in soli minuti ("540:600" -> 09:00..10:00).
    val legacyDecoded = FluidWeatherSyncService.decodeTimeWindow("540:600")
    assertEquals(LocalTime.of(9, 0).toNanoOfDay() to LocalTime.of(10, 0).toNanoOfDay(), legacyDecoded)
  }

  @Test
  fun r6_startMonitoringObservesAccountSwitchWithoutBlockingOnHangingNetworkRound() = runBlocking {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relaySeed = MemorySyncRelay(now = { now })

    val enteredHang = CompletableDeferred<Unit>()
    val neverReturns = CompletableDeferred<Unit>()
    var hangA = false
    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult {
        if (hangA) {
          enteredHang.complete(Unit)
          neverReturns.await()
        }
        return relaySeed.pull(space, since, limit)
      }
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch) = relaySeed.push(space, batch)
    }

    val bgExec = Executors.newFixedThreadPool(2)
    val bgDisp = bgExec.asCoroutineDispatcher()
    val monitorScope = CoroutineScope(SupervisorJob() + bgDisp)
    try {
      val dev = TestDevice(
        name = "dev_r6_9_monitor",
        stateDir = tempRoot,
        relay = relay,
        accountState = signedIn("acc-A"),
        appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
        clockMillis = { now },
        dispatcher = bgDisp,
      )
      dev.gateway.places.add(Place(1L, "SoloA", null, 45.0, 9.0))
      assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)

      val accountFlow = kotlinx.coroutines.flow.MutableStateFlow<AccountState>(signedIn("acc-A"))
      hangA = true
      dev.service.startMonitoring(monitorScope, accountFlow, emptyList())
      withTimeout(5_000L) { enteredHang.await() }

      // Il collector `accountStates` NON e' bloccato sul `runSync` appeso di A: l'emissione di B
      // annulla subito la rete di A ed esegue lo switch clear verso B!
      hangA = false
      dev.accountState = signedIn("acc-B")
      dev.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
      accountFlow.value = signedIn("acc-B")

      val deadline = System.currentTimeMillis() + 5_000L
      while (System.currentTimeMillis() < deadline &&
        (dev.service.storageGateState.value.boundAccountId != "acc-B" || dev.gateway.places.isNotEmpty())
      ) {
        Thread.sleep(25L)
      }
      assertEquals("acc-B", dev.service.storageGateState.value.boundAccountId)
      assertTrue("I dati di A devono essere svuotati dopo switch osservato da startMonitoring", dev.gateway.places.isEmpty())
    } finally {
      monitorScope.cancel()
      bgDisp.close()
      bgExec.shutdownNow()
    }
  }

  @Test
  fun r6_orphanApplyWalTempFilesAreDetectedAndDeletedOnStartupRecoveryAndAccountSwitch() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val keyB = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    // 1. Startup recovery rileva e cancella un file `.tmp` orfano lasciato da un crash prima del rename WAL!
    val dev = TestDevice("dev_r6_10a", tempRoot, relay, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })
    val orphanTmp = File(dev.deviceStateDir, "fluid-sync-apply-wal.12345.tmp")
    orphanTmp.writeText("""{"placesPre":[{"name":"PreimageSegretaDiA"}]}""")
    assertTrue("File staging WAL orfano deve attivare hasPendingStorageRecovery()", dev.syncStore.hasPendingStorageRecovery())
    assertTrue(dev.service.recoverPendingSyncStorage())
    assertFalse("Startup recovery deve rimuovere i file staging WAL orfani!", orphanTmp.exists())

    // 2. Anche uno switch account A -> B elimina qualsiasi file staging WAL orfano rimasto su disco!
    assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)
    val orphanBeforeSwitch = File(dev.deviceStateDir, "fluid-sync-apply-wal.99999.tmp")
    orphanBeforeSwitch.writeText("""{"placesPre":[{"name":"PreimageSegretaDiA"}]}""")
    dev.accountState = signedIn("acc-B")
    dev.appKeys = AppKeyResult.Ok(1, mapOf(1 to keyB))
    assertTrue(dev.service.completeAccountSwitchLocallyIfNeeded("acc-B"))
    assertFalse("Switch A -> B deve rimuovere i file staging WAL orfani di A!", orphanBeforeSwitch.exists())
  }

  @Test
  fun r7_postCommitFinalizeAfterConcurrentWipeNeverResurrectsApplyWal() = runTest {
    val now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val relay = MemorySyncRelay(now = { now })

    val devSeed = TestDevice("dev_r7_2_seed", tempRoot, relay, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })
    devSeed.gateway.places.add(Place(1L, "Venezia", "Veneto", 45.44, 12.31))
    assertTrue(devSeed.service.runSync("acc-A") is SyncRunOutcome.Synced)

    val dev = TestDevice("dev_r7_2_target", tempRoot, relay, accountState = signedIn("acc-A"), appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)), clockMillis = { now })
    assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)
    val boundGen = dev.syncStore.currentGeneration()
    val metaBeforeWipe = dev.syncStore.readMetadata(boundGen, "acc-A")!!

    // Simula un profile wipe concorrente (`wipeStrict()`) intervenuto DOPO la conferma LIVE
    // e PRIMA della finalizzazione 2PC: il finalizer DEVE restituire false senza MAI ricreare il WAL!
    dev.syncStore.wipeStrict()
    val walFile = File(dev.deviceStateDir, "fluid-sync-apply-wal.json")
    val metaFile = File(dev.deviceStateDir, "fluid-sync-meta.json")
    assertFalse(walFile.exists())
    assertFalse(metaFile.exists())

    val journal = SyncApplyRollbackJournal(
      remainingDomains = emptySet(),
      placesPre = listOf(Place(1L, "Venezia", "Veneto", 45.44, 12.31)),
      placesWritten = listOf(Place(1L, "Venezia", "Veneto", 45.44, 12.31)),
    )
    val finalized = dev.syncStore.commitApplyAndClearWalIfSessionActiveStrict(
      boundGeneration = boundGen,
      boundAccountId = "acc-A",
      committedJournal = journal,
      nextMeta = metaBeforeWipe,
    )
    assertFalse("Il finalizer post-wipe deve rifiutare la generazione stantia", finalized)
    assertFalse("Il finalizer post-wipe non deve MAI ricreare il WAL con dati personali!", walFile.exists())
    assertFalse("Il finalizer post-wipe non deve MAI ricreare il sidecar meta!", metaFile.exists())
    assertFalse("Nessun recovery spurio deve essere pendente dopo wipe pulito", dev.syncStore.hasPendingStorageRecovery())
  }

  @Test
  fun r7_crashBeforeSqliteRetiresSupersededInflightStillOmitsRevertedPrefOnRestart() = runTest {
    var now = 1_788_000_000_000L
    val keyA = PampaCrypto.random(32)
    val backingRelay = MemorySyncRelay(now = { now })
    val pushedPrefsCount = AtomicInteger(0)
    val failFirstPrefsWithNoBytes = AtomicBoolean(true)
    val sharedStore = InMemorySyncStore()
    val crashOnClearInflight = AtomicBoolean(false)

    val crashingStore = object : SyncStore {
      override fun <T> transaction(block: SyncStoreTransaction.() -> T): T = sharedStore.transaction {
        val delegate = this
        val tx = object : SyncStoreTransaction by delegate {
          override fun putMeta(space: String, key: String, value: ByteArray?) {
            if (space == FluidWeatherSyncSpaces.PREFERENCES.value && key == "inflight" && value == null &&
              crashOnClearInflight.compareAndSet(true, false)
            ) {
              throw IOException("Crash simulato fra DeleteSafeSyncRelay.push() e SyncSpace.applyPush()!")
            }
            delegate.putMeta(space, key, value)
          }
        }
        tx.block()
      }
    }

    val relay = object : SyncRelay {
      override suspend fun pull(space: SyncSpaceId, since: Long, limit: Int): SyncPullResult =
        backingRelay.pull(space, since, limit)
      override suspend fun push(space: SyncSpaceId, batch: SyncPushBatch): SyncPushResult {
        if (space == FluidWeatherSyncSpaces.PREFERENCES) {
          if (failFirstPrefsWithNoBytes.compareAndSet(true, false)) {
            throw SyncRelayException(SyncFailure.Offline, SyncNoBytesSentException("DNS fail prima di scrivere"))
          }
          pushedPrefsCount.incrementAndGet()
        }
        return backingRelay.push(space, batch)
      }
    }

    val dev = TestDevice(
      name = "dev_r7_3",
      stateDir = tempRoot,
      relay = relay,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now },
      backingStoreFactory = { crashingStore },
    )
    // Baseline cloud: CELSIUS.
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    failFirstPrefsWithNoBytes.set(false)
    assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)
    pushedPrefsCount.set(0)

    // 1. Utente cambia a FAHRENHEIT -> primo push fallisce PRIMA di inviare byte (`SyncNoBytesSentException`):
    //    `MetaInflight` resta congelato in SQLite con `FAHRENHEIT`.
    now += 10_000L
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
    failFirstPrefsWithNoBytes.set(true)
    assertEquals(SyncRunOutcome.RetryableOffline, dev.service.runSync("acc-A"))
    assertEquals(0, pushedPrefsCount.get())

    // 2. Utente torna subito a CELSIUS; nel secondo giro simuliamo un CRASH subito dopo che
    //    `DeleteSafeSyncRelay.push` omette tutto il batch ma PRIMA che `SyncSpace` azzeri `MetaInflight`!
    now += 10_000L
    dev.gateway.units = UnitOverrides(temperature = TemperatureUnit.CELSIUS)
    crashOnClearInflight.set(true)
    val crashedOutcome = runCatching { dev.service.runSync("acc-A") }.getOrNull()
    assertTrue("Il giro con crash su SQLite setMeta deve fallire o ritentare", crashedOutcome == null || crashedOutcome !is SyncRunOutcome.Synced)
    assertEquals("FAHRENHEIT non deve essere stato inviato sul giro 2!", 0, pushedPrefsCount.get())

    // Verifica cruciale: il tracker omesso e' ANCORA persistito nel sidecar mentre `MetaInflight` esiste!
    val metaAfterCrash = dev.syncStore.readMetadata(dev.syncStore.currentGeneration(), "acc-A")!!
    val tracker = metaAfterCrash.inflightTrackers[FluidWeatherSyncSpaces.PREFERENCES.value]
    assertTrue("Il tracker deve sopravvivere al crash prima del clear SQLite di MetaInflight!", tracker != null)
    assertTrue(
      "Il record prefs omesso deve restare registrato in omittedRecordIds!",
      FluidWeatherSyncSpaces.PREFERENCES_RECORD_ID in tracker!!.omittedRecordIds,
    )

    // 3. Riavvio pulito (giro 3): il vecchio `MetaInflight` con `FAHRENHEIT` viene ancora omesso
    //    (ZERO invio di FAHRENHEIT al relay!), SQLite pulisce `MetaInflight` e il cloud riceve solo CELSIUS!
    now += 10_000L
    assertTrue(dev.service.runSync("acc-A") is SyncRunOutcome.Synced)

    val devVerifier = TestDevice(
      name = "dev_r7_3_verifier",
      stateDir = tempRoot,
      relay = backingRelay,
      accountState = signedIn("acc-A"),
      appKeys = AppKeyResult.Ok(1, mapOf(1 to keyA)),
      clockMillis = { now + 1_000L },
    )
    assertTrue(devVerifier.service.runSync("acc-A") is SyncRunOutcome.Synced)
    assertEquals(TemperatureUnit.CELSIUS, devVerifier.gateway.units.temperature)
  }

  @Test
  fun r7_headlessStartupRecoveryRetriesOnTransientStoreIpcFailure() = runTest {
    val backupReady = kotlinx.coroutines.flow.MutableStateFlow(true)
    val syncGate = kotlinx.coroutines.flow.MutableStateFlow(
      SyncStorageGateState(ready = true, boundAccountId = "acc-A", accountConfirmed = false),
    )
    val accountState = kotlinx.coroutines.flow.MutableStateFlow<AccountState>(AccountState.NoStore)
    val attempts = AtomicInteger(0)

    // Prime 2 chiamate falliscono per IPC Store transitorio; alla 3a (svegliata da backoff/stato)
    // lo Store risponde e conferma l'account senza che nessun'Activity venga mai aperta!
    awaitStartupStorageRecovery(
      recover = {
        val n = attempts.incrementAndGet()
        if (n >= 3) {
          syncGate.value = syncGate.value.copy(accountConfirmed = true)
          true
        } else {
          false
        }
      },
      backupReady = backupReady,
      syncGate = syncGate,
      accountState = accountState,
      initialRetryDelayMs = 10L,
      maxRetryDelayMs = 20L,
    )
    assertEquals(3, attempts.get())
    assertTrue(syncGate.value.accountConfirmed)
  }

  // C13 · I Luoghi comuni Pampa hanno un id negativo, deterministico: la sincronizzazione lo rifiutava e ne dava uno nuovo.

  private fun pampa(id: String, name: String) = Place(PampaPlacesMapper.deterministicPlaceId(id), name, null, 43.77, 11.25, "Europe/Rome")

  @Test
  fun unLuogoPampaTieneIlSuoIdESelezionatoRestaSelezionato() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_c13", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    val home = pampa("casa", "Casa")
    assertTrue(home.id < 0L)
    devA.gateway.places.add(home)
    val selected = SelectedPlaceStore().apply { select(home.id) }
    repeat(3) {
      now += 5_000L
      assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(listOf(home.id), devA.gateway.places.map { it.id })
      selected.resetToGpsIfMissing(devA.gateway.places.map { it.id }.toSet(), selected.version())
      // La chiave dell'istantanea viene dall'id: con lo stesso id resta anche la previsione gia' scaricata.
      assertEquals(home.id, selected.current())
    }
  }

  @Test
  fun conDueDispositiviOgnunoTieneIlSuoIdEIlLuogoRestaUno() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_c13a", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    val devB = TestDevice("dev_c13b", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    val home = pampa("casa", "Casa")

    // Aggiunto su tutti e due senza rete: due record per lo stesso posto, che la sincronizzazione unisce.
    devA.gateway.places.add(home)
    devB.gateway.places.add(home)
    repeat(3) {
      now += 5_000L
      assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
      now += 5_000L
      assertTrue(devB.service.runSync() is SyncRunOutcome.Synced)
    }
    assertEquals(listOf(home.id), devA.gateway.places.map { it.id })
    assertEquals(listOf(home.id), devB.gateway.places.map { it.id })

    // Un terzo dispositivo che lo riceve gli da' un id suo, e lo tiene.
    val devC = TestDevice("dev_c13c", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devC.service.runSync() is SyncRunOutcome.Synced)
    val received = devC.gateway.places.single().id
    now += 5_000L
    assertTrue(devC.service.runSync() is SyncRunOutcome.Synced)
    assertEquals(received, devC.gateway.places.single().id)
  }

  @Test
  fun chiHaGiaAvutoUnIdNuovoPerUnLuogoPampaLoTiene() = runTest {
    var now = 1_788_000_000_000L
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val relay = MemorySyncRelay(now = { now })
    val devA = TestDevice("dev_c13d", tempRoot, relay, accountState = signedIn("acc-1"), appKeys = keys, clockMillis = { now })
    assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    // La versione di prima aveva gia' rimpiazzato l'id: cambiarlo ancora farebbe perdere la selezione una seconda volta.
    val replaced = pampa("casa", "Casa").copy(id = FluidWeatherSyncService.SYNTHETIC_PLACE_ID_BASE)
    devA.gateway.places.add(replaced)
    repeat(2) {
      now += 5_000L
      assertTrue(devA.service.runSync() is SyncRunOutcome.Synced)
    }
    assertEquals(listOf(replaced.id), devA.gateway.places.map { it.id })
  }
}
