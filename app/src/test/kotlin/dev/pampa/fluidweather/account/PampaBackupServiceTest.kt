package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.BackupInfo
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.account.backup.BackupFile
import dev.antigravity.fluidengine.account.backup.BackupPackage
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.feature.settings.BackupActionResult
import dev.pampa.fluidweather.feature.settings.BackupUiStatus
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PampaBackupServiceTest {

  private lateinit var tempDir: File

  @Before
  fun setUp() {
    tempDir = Files.createTempDirectory("pampa-backup-test").toFile()
  }

  @After
  fun tearDown() {
    tempDir.deleteRecursively()
  }

  private class FakeBackupGateway(
    var places: List<Place> = listOf(Place.gps(), Place(42L, "Firenze", "Toscana", 43.77, 11.25)),
    var selectedPlaceId: Long = Place.GPS_ID,
    var selectionVersion: Long = 0L,
    var layout: List<String> = listOf("nowcast", "hourly"),
    var observations: MutableList<Observation> = mutableListOf(),
    var onReadPlaces: (() -> Unit)? = null,
    var onReadMaxObservationId: (() -> Unit)? = null,
    var onMergeObservations: (() -> Unit)? = null,
    var onReplaceLayout: (() -> Unit)? = null,
    var failRollbackPlaces: Boolean = false,
    var failRollbackObservations: Boolean = false,
  ) : FluidWeatherBackupGateway {
    override suspend fun readPlaces(): List<Place> {
      onReadPlaces?.invoke()
      return places
    }
    override suspend fun readSelectedPlaceId(): Long = selectedPlaceId
    override suspend fun readSelectionVersion(): Long = selectionVersion
    override suspend fun restoreSelectedPlaceId(placeId: Long) {
      selectionVersion++
      selectedPlaceId = placeId
    }
    override suspend fun replacePlaces(places: List<Place>) {
      this.places = listOf(Place.gps()) + places.filterNot { it.isGps }
      if (selectedPlaceId != Place.GPS_ID && this.places.none { it.id == selectedPlaceId }) {
        selectionVersion++
        selectedPlaceId = Place.GPS_ID
      }
    }
    override suspend fun rollbackPlacesAndSelection(
      snapshotPlaces: List<Place>,
      writtenPlaces: List<Place>,
      previousSelectedPlaceId: Long,
      expectedSelectionVersion: Long,
    ) {
      if (failRollbackPlaces) throw IOException("simulated places db busy during rollback")
      super.rollbackPlacesAndSelection(snapshotPlaces, writtenPlaces, previousSelectedPlaceId, expectedSelectionVersion)
    }
    override suspend fun readRoutines() = emptyList<RoutineWindow>()
    override suspend fun replaceRoutines(routines: List<RoutineWindow>) = Unit
    override suspend fun readObservations() = observations.toList()
    override suspend fun readMaxObservationId(): Long {
      onReadMaxObservationId?.invoke()
      return observations.maxOfOrNull { it.id } ?: 0L
    }
    override suspend fun mergeObservations(observations: List<Observation>): Set<Long> {
      onMergeObservations?.invoke()
      val existing = this.observations.map { listOf(it.timestampMillis, it.condition.name, it.latitude, it.longitude, it.placeName) }.toHashSet()
      var nextId = (this.observations.maxOfOrNull { it.id } ?: 0L) + 1L
      val inserted = HashSet<Long>()
      for (obs in observations) {
        if (existing.add(listOf(obs.timestampMillis, obs.condition.name, obs.latitude, obs.longitude, obs.placeName))) {
          val id = nextId++
          this.observations += obs.copy(id = id)
          inserted += id
        }
      }
      return inserted
    }
    override suspend fun replaceObservations(observations: List<Observation>) {
      this.observations = observations.toMutableList()
    }
    override suspend fun rollbackObservations(insertedIds: Set<Long>) {
      if (failRollbackObservations) throw IOException("simulated db busy during rollback")
      if (insertedIds.isEmpty()) return
      this.observations.removeAll { it.id in insertedIds }
    }
    override suspend fun rollbackObservationsSince(minExclusiveId: Long, writtenObservations: List<Observation>) {
      if (failRollbackObservations) throw IOException("simulated db busy during rollback")
      super.rollbackObservationsSince(minExclusiveId, writtenObservations)
    }
    override suspend fun readUnitOverrides() = UnitOverrides()
    override suspend fun replaceUnitOverrides(overrides: UnitOverrides) = Unit
    override suspend fun readNotificationSettings() = NotificationSettings()
    override suspend fun replaceNotificationSettings(settings: NotificationSettings) = Unit
    override suspend fun readHomeLayoutOrder() = layout
    override suspend fun replaceHomeLayoutOrder(order: List<String>) {
      layout = order
      onReplaceLayout?.invoke()
    }
    override suspend fun readAppearanceSettings() = AppearanceSettings()
    override suspend fun replaceAppearanceSettings(settings: AppearanceSettings) = Unit
    override suspend fun readSamplingSettings() = SamplingSettings()
    override suspend fun replaceSamplingSettings(settings: SamplingSettings) = Unit
    override suspend fun readFusionOnlyProviderId(): String? = null
    override suspend fun replaceFusionOnlyProviderId(providerId: String?) = Unit
    override suspend fun readAriaIncludePageByDefault() = true
    override suspend fun replaceAriaIncludePageByDefault(include: Boolean) = Unit
    override suspend fun afterRestore() = Unit
  }

  private fun testJwtFor(sub: String, jti: String = "j1"): String {
    val enc = java.util.Base64.getUrlEncoder().withoutPadding()
    val hdr = enc.encodeToString("""{"alg":"EdDSA","typ":"at+jwt"}""".toByteArray(Charsets.UTF_8))
    val pay = enc.encodeToString("""{"sub":"$sub","jti":"$jti"}""".toByteArray(Charsets.UTF_8))
    return "$hdr.$pay.c2ln"
  }

  private inner class FakeAccountPort(
    var accountState: AccountState = AccountState.SignedIn(AccountProfile("acct-1", "Alessio", "A", recovery = true)),
    var cachedStateOverride: AccountState? = null,
    var keys: AppKeyResult = AppKeyResult.Ok(1, mapOf(1 to ByteArray(32) { (0x10 + it).toByte() })),
    var token: TokenResult? = null,
    var onStateRefresh: (suspend () -> Unit)? = null,
    var onCachedRead: (() -> Unit)? = null,
    var onBackupKeys: (suspend () -> AppKeyResult)? = null,
    var onBackupToken: (suspend () -> TokenResult)? = null,
    var onSyncPendingRemoteWipe: (suspend () -> Boolean)? = null,
  ) : PampaBackupAccountPort {
    override suspend fun state(): AccountState {
      onStateRefresh?.invoke()
      return accountState
    }
    override fun currentCachedState(): AccountState {
      onCachedRead?.invoke()
      return cachedStateOverride ?: accountState
    }
    override suspend fun backupKeys(): AppKeyResult = onBackupKeys?.invoke() ?: keys
    override suspend fun backupToken(): TokenResult {
      onBackupToken?.invoke()?.let { return it }
      token?.let { return it }
      val sub = (accountState as? AccountState.SignedIn)?.profile?.id ?: "acct-1"
      return TokenResult.Ok(testJwtFor(sub), 999_999L)
    }
    override suspend fun syncPendingRemoteWipe(): Boolean =
      onSyncPendingRemoteWipe?.invoke() ?: super.syncPendingRemoteWipe()
  }

  private class FakeBackupHttp(
    val pkg: String = "dev.pampa.fluidweather",
    var offline: Boolean = false,
    var serverError: Boolean = false,
    var rawListBody: String? = null,
    var onGetBlob: (suspend () -> Unit)? = null,
    var onBeforePutSend: (suspend () -> Unit)? = null,
  ) : PampaBackupHttp {
    val stored = linkedMapOf<Long, Pair<Int, ByteArray>>()
    var putCount = 0
    var getBlobCount = 0
    var lastPutToken: String? = null

    override suspend fun get(path: String, token: String, accept: String, maxBytes: Long): BackupHttpResponse {
      if (offline) throw IOException("offline")
      if (serverError) return BackupHttpResponse(503, ByteArray(0))
      if (path == "/v1/backups") {
        rawListBody?.let { return BackupHttpResponse(200, it.toByteArray()) }
        val json = buildJsonObject {
          put(
            "backups",
            buildJsonArray {
              stored.forEach { (n, pair) ->
                add(
                  buildJsonObject {
                    put("package", pkg)
                    put("n", n)
                    put("epoch", pair.first)
                    put("size", pair.second.size)
                    put("createdAt", 1_760_000_000_000L + n * 1_000L)
                  },
                )
              }
            },
          )
        }
        return BackupHttpResponse(200, json.toString().toByteArray())
      }
      getBlobCount++
      onGetBlob?.invoke()
      val n = path.removePrefix("/v1/backups/").toLongOrNull() ?: return BackupHttpResponse(404, ByteArray(0))
      val found = stored[n] ?: return BackupHttpResponse(404, ByteArray(0))
      if (found.second.size.toLong() > maxBytes) throw IOException("oversized")
      return BackupHttpResponse(200, found.second)
    }

    override suspend fun put(
      path: String,
      token: String,
      epoch: Int,
      bytes: ByteArray,
      canSend: (suspend () -> Boolean)?,
    ): BackupHttpResponse {
      onBeforePutSend?.invoke()
      if (canSend != null && !canSend()) throw BackupUploadAbortedException()
      if (offline) throw IOException("offline")
      if (serverError) return BackupHttpResponse(503, ByteArray(0))
      val n = path.removePrefix("/v1/backups/").toLongOrNull() ?: return BackupHttpResponse(400, ByteArray(0))
      lastPutToken = token
      putCount++
      stored[n] = epoch to bytes
      return BackupHttpResponse(200, """{"n":$n}""".toByteArray())
    }
  }

  @Test
  fun `loadStatus reports honest states and never returns Available when offline or locked`() = runTest {
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val service = PampaBackupService(src, account, http, tempDir)

    account.accountState = AccountState.NoStore
    assertEquals(BackupUiStatus.NoStore, service.loadStatus())

    account.accountState = AccountState.StoreTooOld("state")
    assertEquals(BackupUiStatus.StoreTooOld, service.loadStatus())

    account.accountState = AccountState.SignedOut
    assertEquals(BackupUiStatus.SignedOut, service.loadStatus())

    account.accountState = AccountState.SignedIn(AccountProfile("acct-1", "Alessio", "A", true))
    account.keys = AppKeyResult.NoE2e
    assertEquals(BackupUiStatus.NoE2e, service.loadStatus())

    account.keys = AppKeyResult.Locked
    assertEquals(BackupUiStatus.Locked, service.loadStatus())

    account.keys = AppKeyResult.Ok(1, mapOf(1 to ByteArray(32) { it.toByte() }))
    http.offline = true
    assertEquals(BackupUiStatus.Offline, service.loadStatus())

    http.offline = false
    assertEquals(BackupUiStatus.Available(accountId = "acct-1", latest = null, count = 0), service.loadStatus())
  }

  @Test
  fun `backupNow uploads encrypted blob, deduplicates identical content, and restores cleanly onto another device`() = runTest {
    val originGw = FakeBackupGateway()
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"))

    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    assertEquals(1, http.putCount)

    // Unchanged content with server copy still present -> Unchanged without second PUT.
    assertEquals(BackupActionResult.Unchanged, originService.backupNow())
    assertEquals(1, http.putCount)

    // After clearing local fingerprint (e.g. wipe/new epoch), upload runs again.
    originService.clearLocalStateStrict()
    assertEquals(BackupActionResult.Uploaded(2L), originService.backupNow())
    assertEquals(2, http.putCount)

    // Second device lists available backups and restores after user confirmation.
    val secondGw = FakeBackupGateway(places = listOf(Place.gps()), layout = emptyList())
    val secondSrc = FluidWeatherBackupSource(secondGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val secondService = PampaBackupService(secondSrc, account, http, File(tempDir, "second"))

    val status = secondService.loadStatus() as BackupUiStatus.Available
    assertEquals("acct-1", status.accountId)
    assertEquals(2, status.count)
    assertEquals(2L, status.latest?.n)

    val restored = secondService.restore(status.accountId, status.latest!!)
    assertEquals(BackupActionResult.Restored(2L), restored)
    assertEquals(originGw.places, secondGw.places)
    assertEquals(originGw.layout, secondGw.layout)
  }

  /** E-386 · Chi riprende il backup dice alla sincronizzazione quali righe dell'account sono quelle riprese, e solo se riesce. */
  @Test
  fun `restore hands the sync ids of the backup over only once it is confirmed`() = runTest {
    val origin = FakeBackupGateway()
    val saved = origin.places.first { !it.isGps }
    val ids = FluidWeatherBackupSource.SyncIds(places = mapOf(saved.id to "p_abc"))
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val source = FluidWeatherBackupSource(origin, appVersion = "2.2.0", appId = "dev.pampa.fluidweather", syncIds = { ids })
    assertEquals(BackupActionResult.Uploaded(1L), PampaBackupService(source, account, http, File(tempDir, "origin")).backupNow())

    val told = mutableListOf<Pair<String, Map<Long, String>?>>()
    val secondGw = FakeBackupGateway(places = listOf(Place.gps()), layout = emptyList())
    val second = PampaBackupService(
      FluidWeatherBackupSource(secondGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"), account, http, File(tempDir, "second"),
      onRestored = { accountId, restored -> told += accountId to restored.placeIds?.places },
    )
    val latest = (second.loadStatus() as BackupUiStatus.Available).latest!!
    http.stored.getValue(1L).let { (epoch, blob) ->
      http.stored[1L] = epoch to blob.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
      assertEquals(BackupActionResult.Failed, second.restore("acct-1", latest))
      assertEquals(emptyList<Any>(), told)
      http.stored[1L] = epoch to blob
    }
    assertEquals(BackupActionResult.Restored(1L), second.restore("acct-1", latest))
    assertEquals(listOf("acct-1" to mapOf(saved.id to "p_abc")), told)
  }

  @Test
  fun `restore rejects tampered server blob without modifying destination state`() = runTest {
    val gw = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("original"))
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    http.stored[1L] = 1 to "corrupt-ciphertext".toByteArray()
    val service = PampaBackupService(src, account, http, tempDir)

    val result = service.restore("acct-1", BackupInfo(1L, 1_760_000_000_000L, 18L, 1))
    assertTrue(result is BackupActionResult.Failed)
    assertEquals(listOf("original"), gw.layout)
  }

  @Test
  fun `restore aborts cleanly when remote wipe runs while backup download is in flight`() = runTest {
    val guard = DataWipeGuard()
    val originGw = FakeBackupGateway()
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"), wipeGuard = guard)
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())

    val targetGw = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("pre-wipe"))
    val targetSrc = FluidWeatherBackupSource(targetGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val targetStateDir = File(tempDir, "target")
    val targetService = PampaBackupService(targetSrc, account, http, targetStateDir, wipeGuard = guard)

    val downloadStarted = CompletableDeferred<Unit>()
    val wipeFinished = CompletableDeferred<Unit>()
    http.onGetBlob = {
      downloadStarted.complete(Unit)
      wipeFinished.await()
    }

    val backupInfo = (targetService.loadStatus() as BackupUiStatus.Available).latest!!
    val restoreJob = async { targetService.restore("acct-1", backupInfo) }
    downloadStarted.await()

    // Remote wipe runs while download is in flight.
    guard.wipe {
      targetGw.replacePlaces(emptyList())
      targetGw.replaceHomeLayoutOrder(emptyList())
      targetService.clearLocalStateStrict()
    }
    wipeFinished.complete(Unit)

    val result = restoreJob.await()
    assertEquals(BackupActionResult.SignedOut, result)
    assertEquals("Wiped places must NOT be resurrected by in-flight restore", listOf(Place.gps()), targetGw.places)
    assertEquals("Wiped layout must NOT be resurrected by in-flight restore", emptyList<String>(), targetGw.layout)
    assertFalse(
      "Fingerprint file must NOT be written after remote wipe",
      File(targetStateDir, "pampa-backup-fingerprint").exists(),
    )
  }

  @Test
  fun `restore rejects mismatched accountId without downloading another account backup`() = runTest {
    val gw = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("untouched"))
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort(
      accountState = AccountState.SignedIn(AccountProfile("acct-B", "Other", "O", recovery = true)),
    )
    val http = FakeBackupHttp()
    val service = PampaBackupService(src, account, http, tempDir)

    val result = service.restore("acct-A", BackupInfo(1L, 1_760_000_000_000L, 64L, 1))
    assertEquals(BackupActionResult.Failed, result)
    assertEquals("Must not even fetch blob when active account differs from dialog account", 0, http.getBlobCount)
    assertEquals(listOf("untouched"), gw.layout)
  }

  @Test
  fun `backupNow re-uploads if server copy was deleted and if restore merged un-uploaded local observations`() = runTest {
    val originGw = FakeBackupGateway()
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"))

    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    assertEquals(BackupActionResult.Unchanged, originService.backupNow())

    // Case A: Server deletes backup #1 remotely -> backupNow MUST NOT say Unchanged!
    http.stored.clear()
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    assertEquals(2, http.putCount)

    // Case B: Second device has an extra local observation before restoring backup #1.
    val localExtraObs = Observation(1L, 1_762_000_000_000L, ObservedCondition.RAIN, 43.77, 11.25, "Firenze")
    val secondGw = FakeBackupGateway(
      places = listOf(Place.gps()),
      layout = emptyList(),
      observations = mutableListOf(localExtraObs),
    )
    val secondSrc = FluidWeatherBackupSource(secondGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val secondService = PampaBackupService(secondSrc, account, http, File(tempDir, "second"))

    val status = secondService.loadStatus() as BackupUiStatus.Available
    assertEquals(BackupActionResult.Restored(1L), secondService.restore(status.accountId, status.latest!!))
    assertEquals("Local observation must survive merge", 1, secondGw.observations.size)

    // Because local merged state differs from server copy #1, backupNow MUST upload #2!
    assertEquals(BackupActionResult.Uploaded(2L), secondService.backupNow())
    assertEquals(3, http.putCount)
  }

  @Test
  fun `malformed backups JSON payload returns Unavailable instead of empty Available and blocks backupNow`() = runTest {
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val service = PampaBackupService(src, account, http, tempDir)

    http.rawListBody = """{"status":"ok"}"""
    assertEquals(BackupUiStatus.Unavailable, service.loadStatus())
    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertEquals(0, http.putCount)

    http.rawListBody = """{"backups":"not-an-array"}"""
    assertEquals(BackupUiStatus.Unavailable, service.loadStatus())
    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertEquals(0, http.putCount)
  }

  @Test
  fun `restore aborts without modifying stores when user voluntarily switches account A to B or signs out mid-download`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort(
      accountState = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true)),
    )
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())

    // Case 1: Voluntary switch A -> B mid-download (no DataWipeGuard bump).
    val targetGw = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("account-B-layout"))
    val targetSrc = FluidWeatherBackupSource(targetGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val targetService = PampaBackupService(targetSrc, account, http, File(tempDir, "target1"))
    http.onGetBlob = {
      account.accountState = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    }

    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)
    assertEquals(BackupActionResult.Failed, targetService.restore("acct-A", backupInfo))
    assertEquals("Account A backup must NOT overwrite Account B stores", listOf("account-B-layout"), targetGw.layout)
    assertEquals(listOf(Place.gps()), targetGw.places)

    // Case 2: Voluntary sign-out mid-download -> returns SignedOut without modifying stores.
    account.accountState = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    http.onGetBlob = { account.accountState = AccountState.SignedOut }
    assertEquals(BackupActionResult.SignedOut, targetService.restore("acct-A", backupInfo))
    assertEquals(listOf("account-B-layout"), targetGw.layout)
  }

  @Test
  fun `restore reports Restored even when merged observations exceed MAX_OBSERVATIONS or fingerprint file fails IO`() = runTest {
    val originObs = (1..2_600).map { i ->
      Observation(i.toLong(), 1_760_000_000_000L + i * 1_000L, ObservedCondition.CLEAR, null, null, null)
    }.toMutableList()
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(50L, "Napoli", "Campania", 40.85, 14.27)),
      layout = listOf("restored-layout"),
      observations = originObs,
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())

    // Destination already has 2_600 distinct observations -> merged total = 5_200 > MAX_OBSERVATIONS (5_000).
    val localObs = (1..2_600).map { i ->
      Observation(i.toLong(), 1_765_000_000_000L + i * 1_000L, ObservedCondition.RAIN, null, null, null)
    }.toMutableList()
    val targetGw = FakeBackupGateway(places = listOf(Place.gps()), layout = emptyList(), observations = localObs)
    val targetSrc = FluidWeatherBackupSource(targetGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val stateDir = File(tempDir, "target-overflow").apply { mkdirs() }
    val targetService = PampaBackupService(targetSrc, account, http, stateDir)

    val status = targetService.loadStatus() as BackupUiStatus.Available
    assertEquals(BackupActionResult.Restored(1L), targetService.restore(status.accountId, status.latest!!))
    assertEquals(listOf("restored-layout"), targetGw.layout)
    assertEquals(5_200, targetGw.observations.size)
    assertFalse(File(stateDir, "pampa-backup-fingerprint").exists())

    // Also verify local IO error writing fingerprint file does not report failure after data is restored.
    val brokenDir = File(tempDir, "target-io-err").apply { mkdirs() }
    File(brokenDir, "pampa-backup-fingerprint").apply {
      mkdirs()
      File(this, "blocker").writeText("x")
    }
    val targetGw2 = FakeBackupGateway(places = listOf(Place.gps()), layout = emptyList())
    val targetSrc2 = FluidWeatherBackupSource(targetGw2, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val targetService2 = PampaBackupService(targetSrc2, account, http, brokenDir)
    assertEquals(BackupActionResult.Restored(1L), targetService2.restore(status.accountId, status.latest!!))
    assertEquals(listOf("restored-layout"), targetGw2.layout)
  }

  @Test
  fun `backupNow does not return Unchanged when another device reuses the same slot n and epoch with different content`() = runTest {
    val dev1Gw = FakeBackupGateway(layout = listOf("dev1"))
    val dev1Src = FluidWeatherBackupSource(dev1Gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    val dev1Service = PampaBackupService(dev1Src, account, http, File(tempDir, "dev1"))

    assertEquals(BackupActionResult.Uploaded(1L), dev1Service.backupNow())
    assertEquals(BackupActionResult.Unchanged, dev1Service.backupNow())

    // Server deletes slot 1, then device 2 uploads a DIFFERENT backup that gets slot 1 in the SAME epoch!
    http.stored.clear()
    val dev2Gw = FakeBackupGateway(layout = listOf("dev2-different"))
    val dev2Src = FluidWeatherBackupSource(dev2Gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val dev2Service = PampaBackupService(dev2Src, account, http, File(tempDir, "dev2"))
    assertEquals(BackupActionResult.Uploaded(1L), dev2Service.backupNow())

    // Device 1 must detect the blob hash mismatch and upload a new slot #2 instead of falsely reporting Unchanged.
    assertEquals(BackupActionResult.Uploaded(2L), dev1Service.backupNow())
    assertEquals(2, http.stored.size)
  }

  @Test
  fun `backupNow and restore never invoke PampaAccount refresh while holding DataWipeGuard mutex`() = runTest {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    // If state() were ever called inside DataWipeGuard.mutex, acquiring snapshotGeneration() here
    // would deadlock immediately (simulating PampaAccountClient calling onWiped -> DataWipeGuard.wipe).
    account.onStateRefresh = {
      guard.snapshotGeneration()
    }
    val service = PampaBackupService(src, account, http, File(tempDir, "no-deadlock"), wipeGuard = guard)

    assertEquals(BackupActionResult.Uploaded(1L), service.backupNow())
    val status = service.loadStatus() as BackupUiStatus.Available
    assertEquals(BackupActionResult.Restored(1L), service.restore(status.accountId, status.latest!!))
  }

  @Test
  fun `restore rolls back or aborts if user switches account A to B during captureSnapshot or store writes`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Case 1: Account switches A -> B right during captureSnapshot (readPlaces) before writes start.
    val gw1 = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("B-initial"))
    gw1.onReadPlaces = { account.accountState = accountB }
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gw1, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "case1"),
    )
    assertEquals(BackupActionResult.Failed, svc1.restore("acct-A", backupInfo))
    assertEquals(listOf("B-initial"), gw1.layout)
    assertEquals(listOf(Place.gps()), gw1.places)

    // Case 2: Broadcast not yet delivered (cached state still A during writes), but Store already
    // switched to B before post-commit confirmation -> must roll back completely to B's original state!
    account.accountState = accountA
    account.cachedStateOverride = accountA
    val gw2 = FakeBackupGateway(places = listOf(Place.gps()), layout = listOf("B-original"))
    gw2.onReplaceLayout = {
      account.accountState = accountB // Store switched externally, cached flow hasn't updated yet
    }
    val svc2 = PampaBackupService(
      FluidWeatherBackupSource(gw2, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "case2"),
    )
    assertEquals(BackupActionResult.Failed, svc2.restore("acct-A", backupInfo))
    assertEquals("Post-commit session mismatch must roll back layout to B's original", listOf("B-original"), gw2.layout)
    assertEquals("Post-commit session mismatch must roll back places to B's original", listOf(Place.gps()), gw2.places)
  }

  @Test
  fun `backupNow aborts without PUT if local wipe runs during safeAccountState while still signed in`() = runTest {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway(
      observations = mutableListOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 43.77, 11.25, "Firenze")),
    )
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    var stateCalls = 0
    val account = FakeAccountPort()
    account.onStateRefresh = {
      stateCalls++
      // 2nd state() call is the pre-PUT confirmation inside backupNow: simulate local "Delete all data"
      // wipe while account stays SignedIn.
      if (stateCalls == 2) {
        guard.wipe {
          gw.observations.clear()
        }
      }
    }
    val http = FakeBackupHttp()
    val service = PampaBackupService(src, account, http, File(tempDir, "local-wipe"), wipeGuard = guard)

    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertEquals("Must NOT upload pre-wipe observations after local wipe", 0, http.putCount)
  }

  @Test
  fun `backupNow rejects mismatched expectedAccountId without uploading`() = runTest {
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort(
      accountState = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true)),
    )
    val http = FakeBackupHttp()
    val service = PampaBackupService(src, account, http, File(tempDir, "mismatch-backup"))

    assertEquals(BackupActionResult.Failed, service.backupNow(expectedAccountId = "acct-A"))
    assertEquals(0, http.putCount)
  }

  @Test
  fun `restore cancelled during post-commit confirmation still completes rollback when Store switched to B`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-cancel"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val originalPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), originalPlace),
      selectedPlaceId = originalPlace.id,
      layout = listOf("B-original"),
    )
    val enteredFinalRefresh = CompletableDeferred<Unit>()
    val releaseFinalRefresh = CompletableDeferred<Unit>()
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      // 1st = initial check, 2nd = pre-commit check, 3rd = post-commit confirmation.
      if (refreshCount == 3) {
        enteredFinalRefresh.complete(Unit)
        releaseFinalRefresh.await()
        account.accountState = accountB
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "cancel-post-commit"),
    )

    val job = launch { svc.restore("acct-A", backupInfo) }
    enteredFinalRefresh.await()
    // UI closes right while post-commit confirmation is suspended!
    job.cancel()
    releaseFinalRefresh.complete(Unit)
    job.join()

    assertTrue(job.isCancelled)
    assertEquals("Rollback must still run despite outer CancellationException", listOf("B-original"), gw.layout)
    assertEquals(listOf(Place.gps(), originalPlace), gw.places)
    assertEquals("Original selectedPlaceId must be restored on rollback", originalPlace.id, gw.selectedPlaceId)
  }

  @Test
  fun `restore rolls back when cached account switches to B right before fingerprint lock and preserves concurrent place`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-fp"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val originalPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val concurrentPlace = Place(88L, "Bologna", "Emilia-Romagna", 44.49, 11.34)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), originalPlace),
      selectedPlaceId = originalPlace.id,
      layout = listOf("B-original"),
    )
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        // Post-commit refresh returns A, then concurrently user adds a place AND broadcast switches cache to B
        // right before the fingerprint lock!
        gw.places = gw.places + concurrentPlace
        account.cachedStateOverride = accountB
      }
    }
    val stateDir = File(tempDir, "fp-switch")
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )

    val result = svc.restore("acct-A", backupInfo)
    assertEquals("Cache switch before fingerprint lock must roll back and NOT return Restored", BackupActionResult.Failed, result)
    assertEquals(listOf("B-original"), gw.layout)
    assertEquals(
      "Rollback must restore original place AND preserve concurrently added place without account A's place",
      listOf(Place.gps(), originalPlace, concurrentPlace),
      gw.places,
    )
    assertEquals("Original selectedPlaceId must be restored when concurrent place wasn't selected", originalPlace.id, gw.selectedPlaceId)
    assertFalse(File(stateDir, "pampa-backup-fingerprint").exists())
  }

  @Test
  fun `restore rolls back and deletes fingerprint if cached account switches to B DURING fingerprint calculation`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-mid-fp"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val originalPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), originalPlace),
      selectedPlaceId = originalPlace.id,
      layout = listOf("B-original"),
    )
    var readPlacesCalls = 0
    gw.onReadPlaces = {
      readPlacesCalls++
      // 1st readPlaces = captureSnapshot inside commit; 2nd readPlaces = computePostRestoreFingerprintOrNull
      // AFTER finalAccount returned A and AFTER initial cachedStart check!
      if (readPlacesCalls == 2) {
        account.cachedStateOverride = accountB
      }
    }
    account.accountState = accountA
    account.cachedStateOverride = accountA
    val stateDir = File(tempDir, "mid-fp-switch")
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )

    val result = svc.restore("acct-A", backupInfo)
    assertEquals("Switch during fingerprint calculation must roll back and NEVER return Restored", BackupActionResult.Failed, result)
    assertEquals(listOf("B-original"), gw.layout)
    assertEquals(listOf(Place.gps(), originalPlace), gw.places)
    assertEquals(originalPlace.id, gw.selectedPlaceId)
    assertFalse("Account A fingerprint must NOT remain on disk after rollback", File(stateDir, "pampa-backup-fingerprint").exists())
  }

  @Test
  fun `concurrent backupNow for account B waits on backupOpMutex and never reads A provisional restore data`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-mutex"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      selectedPlaceId = bPlace.id,
      layout = listOf("B-original"),
    )
    val enteredPostCommit = CompletableDeferred<Unit>()
    val releasePostCommit = CompletableDeferred<Unit>()
    var refreshCalls = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCalls++
      if (refreshCalls == 3) {
        // Restore committed A's provisional data and suspended at finalAccount confirmation.
        enteredPostCommit.complete(Unit)
        releasePostCommit.await()
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "shared-service"),
    )

    val restoreJob = async { svc.restore("acct-A", backupInfo) }
    enteredPostCommit.await()

    // Concurrent backupNow for B starts while A's provisional data is in stores.
    val backupBJob = async { svc.backupNow(expectedAccountId = "acct-B") }
    releasePostCommit.complete(Unit)

    assertEquals(BackupActionResult.Failed, restoreJob.await())
    val backupBResult = backupBJob.await()
    assertEquals(BackupActionResult.Uploaded(2L), backupBResult)

    // Decrypt B's uploaded blob #2 and verify it contains ONLY B's data, zero traces of A!
    val blobB = http.stored[2L]!!.second
    val openedB = originSrc.open(blobB, { (account.keys as AppKeyResult.Ok).keys[it] }, "acct-B", 2L)
    val placesJson = openedB.files.first { it.name == "places.json" }.bytes.decodeToString()
    val prefsJson = openedB.files.first { it.name == "preferences.json" }.bytes.decodeToString()
    assertTrue("B backup must contain Torino", placesJson.contains("Torino"))
    assertFalse("B backup must NEVER contain A's Venezia", placesJson.contains("Venezia"))
    assertTrue("B backup must contain B-original layout", prefsJson.contains("B-original"))
    assertFalse("B backup must NEVER contain A's layout", prefsJson.contains("account-A-layout"))
  }

  @Test
  fun `local archive-only wipe after provisional commit still rolls back A places and preferences on switch to B without resurrecting observations`() = runTest {
    val guard = DataWipeGuard()
    val originObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(originObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-local-wipe"), wipeGuard = guard)
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      selectedPlaceId = bPlace.id,
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
    )
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        // Local "Delete all data" wipe clears observations ONLY (includeProfile = false), then Store switches to B!
        guard.wipe(includeProfile = false) {
          gw.observations.clear()
        }
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "local-wipe-rollback"),
      wipeGuard = guard,
    )

    assertEquals(BackupActionResult.Failed, svc.restore("acct-A", backupInfo))
    assertEquals("A's layout must be rolled back despite local wipe", listOf("B-original"), gw.layout)
    assertEquals("A's places must be rolled back despite local wipe", listOf(Place.gps(), bPlace), gw.places)
    assertEquals(bPlace.id, gw.selectedPlaceId)
    assertTrue("Locally wiped observations must NOT be resurrected by rollback", gw.observations.isEmpty())

    // Contrast: a remote profile wipe (includeProfile = true) MUST skip rollback so wiped places are NOT resurrected!
    account.accountState = accountA
    account.cachedStateOverride = accountA
    refreshCount = 0
    val gwRemote = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("pre-remote-wipe"),
    )
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        guard.wipe(includeProfile = true) {
          gwRemote.replacePlaces(emptyList())
          gwRemote.replaceHomeLayoutOrder(emptyList())
        }
        account.accountState = AccountState.SignedOut
        account.cachedStateOverride = AccountState.SignedOut
      }
    }
    val svcRemote = PampaBackupService(
      FluidWeatherBackupSource(gwRemote, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "remote-wipe-no-resurrect"),
      wipeGuard = guard,
    )
    assertEquals(BackupActionResult.SignedOut, svcRemote.restore("acct-A", backupInfo))
    assertEquals("Remote profile wipe must NOT be undone by rollback", listOf(Place.gps()), gwRemote.places)
    assertEquals(emptyList<String>(), gwRemote.layout)
  }

  @Test
  fun `backupNow aborts inside transport before sending PUT when local wipe happens after pre-put check`() = runTest {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway(
      observations = mutableListOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 43.77, 11.25, "Firenze")),
    )
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val http = FakeBackupHttp()
    http.onBeforePutSend = {
      // Simulate local wipe completing while PUT is queued onto Dispatchers.IO.
      guard.wipe(includeProfile = false) {
        gw.observations.clear()
      }
    }
    val service = PampaBackupService(src, account, http, File(tempDir, "put-queue-wipe"), wipeGuard = guard)

    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertEquals("Transport canSend guard must abort BEFORE sending PUT bytes", 0, http.putCount)
  }

  @Test
  fun `failed remote wipe that throws before clearing profile does NOT advance profileGeneration and still lets restore roll back A`() = runTest {
    val guard = DataWipeGuard()
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-failed-wipe"), wipeGuard = guard)
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      selectedPlaceId = bPlace.id,
      layout = listOf("B-original"),
    )
    val beforeWipeState = guard.snapshotWipeState()
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        // Remote wipe fails mid-way BEFORE clearing profile stores (e.g. IOException on providers cache).
        runCatching {
          guard.wipe(includeProfile = true) {
            throw IOException("providers cache locked")
          }
        }
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "failed-remote-wipe"),
      wipeGuard = guard,
    )

    assertEquals(BackupActionResult.Failed, svc.restore("acct-A", backupInfo))
    assertEquals(
      "Failed remote wipe must NOT mark any domain as cleared",
      WipeDomain.entries.toSet(),
      beforeWipeState.unClearedDomainsComparedTo(guard.snapshotWipeState()),
    )
    assertEquals("A's layout must be rolled back after failed remote wipe", listOf("B-original"), gw.layout)
    assertEquals("A's places must be rolled back after failed remote wipe", listOf(Place.gps(), bPlace), gw.places)

    // Subsequent backup for B must NOT contain any provisional data from A.
    assertEquals(BackupActionResult.Uploaded(2L), svc.backupNow(expectedAccountId = "acct-B"))
    val openedB = originSrc.open(http.stored[2L]!!.second, { (account.keys as AppKeyResult.Ok).keys[it] }, "acct-B", 2L)
    val placesJson = openedB.files.first { it.name == "places.json" }.bytes.decodeToString()
    assertTrue(placesJson.contains("Torino"))
    assertFalse("B backup must NEVER contain A's Venezia", placesJson.contains("Venezia"))
  }

  @Test
  fun `real UrlConnectionBackupHttp disconnects immediately and writes zero bytes when wipe fires while getOutputStream is blocked`() = runBlocking {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway(
      observations = mutableListOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 43.77, 11.25, "Firenze")),
    )
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()

    val enteredGetOutputStream = CompletableDeferred<Unit>()
    val unblockGetOutputStream = CountDownLatch(1)
    val putDisconnected = AtomicBoolean(false)
    val putBytesWritten = ByteArrayOutputStream()

    val realHttp = UrlConnectionBackupHttp(
      baseUrl = "https://example.invalid",
      connectionFactory = { url ->
        object : HttpURLConnection(url) {
          override fun connect() = Unit
          override fun disconnect() {
            if (requestMethod == "PUT") putDisconnected.set(true)
          }
          override fun usingProxy(): Boolean = false
          override fun getResponseCode(): Int = 200
          override fun getInputStream(): InputStream =
            if (requestMethod == "GET") {
              ByteArrayInputStream("""{"backups":[]}""".toByteArray())
            } else {
              ByteArrayInputStream("""{"n":1}""".toByteArray())
            }
          override fun getOutputStream(): OutputStream {
            enteredGetOutputStream.complete(Unit)
            unblockGetOutputStream.await(5, TimeUnit.SECONDS)
            return putBytesWritten
          }
        }
      },
    )

    val service = PampaBackupService(src, account, realHttp, File(tempDir, "real-http-cancel"), wipeGuard = guard)
    val backupJob = async(Dispatchers.Default) { service.backupNow() }
    enteredGetOutputStream.await()

    // Wipe fires while real UrlConnectionBackupHttp.put is blocked inside getOutputStream()!
    guard.wipe(includeProfile = false) {
      gw.observations.clear()
    }

    // Watcher must disconnect the HttpURLConnection IMMEDIATELY, even before getOutputStream() unblocks!
    repeat(60) {
      if (putDisconnected.get()) return@repeat
      delay(25)
    }
    assertTrue("UrlConnectionBackupHttp must disconnect immediately on wipe while getOutputStream is blocked", putDisconnected.get())

    // Even if the connection ignores disconnect() and unblocks returning an OutputStream, ZERO bytes may be written!
    unblockGetOutputStream.countDown()
    assertEquals(BackupActionResult.Failed, backupJob.await())
    assertEquals("Zero bytes may be written to OutputStream after wipe cancellation", 0, putBytesWritten.size())
  }

  @Test
  fun `partial remote wipe clears per-domain markers accurately without leaving A observations or resurrecting cleared places`() = runTest {
    val guard = DataWipeGuard()
    val aObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(aObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-partial"), wipeGuard = guard)
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Case 1: observationRepository.clear() FAILS while profile stores SUCCEED ->
    // OBSERVATIONS is NOT marked cleared -> rollback removes A's observations while cleared places stay empty!
    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gw1 = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
    )
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        runCatching {
          guard.wipeWithDomainMarkers { markCleared ->
            // Observations clear FAILS (not marked cleared!); profile stores clear SUCCEED!
            gw1.replacePlaces(emptyList())
            markCleared(WipeDomain.PLACES)
            gw1.replaceHomeLayoutOrder(emptyList())
            markCleared(WipeDomain.HOME_LAYOUT)
            throw IOException("observations table locked")
          }
        }
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gw1, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "partial-case1"),
      wipeGuard = guard,
    )
    assertEquals(BackupActionResult.Failed, svc1.restore("acct-A", backupInfo))
    assertEquals("Cleared places must NOT be resurrected", listOf(Place.gps()), gw1.places)
    assertEquals("Cleared layout must NOT be resurrected", emptyList<String>(), gw1.layout)
    assertEquals("Failed observation wipe must still roll back A's observation", listOf(bObs), gw1.observations)

    // Case 2: places clear SUCCEEDS while layout clear FAILS ->
    // places stay empty (no resurrection!) and layout rolls back to B-original (no A leak!).
    val gw2 = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
    )
    refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        runCatching {
          guard.wipeWithDomainMarkers { markCleared ->
            gw2.observations.clear()
            markCleared(WipeDomain.OBSERVATIONS)
            gw2.replacePlaces(emptyList())
            markCleared(WipeDomain.PLACES)
            // HOME_LAYOUT clear fails (not marked cleared!)
            throw IOException("datastore locked")
          }
        }
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc2 = PampaBackupService(
      FluidWeatherBackupSource(gw2, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "partial-case2"),
      wipeGuard = guard,
    )
    assertEquals(BackupActionResult.Failed, svc2.restore("acct-A", backupInfo))
    assertEquals("Cleared places must NOT be resurrected", listOf(Place.gps()), gw2.places)
    assertTrue("Cleared observations must NOT be resurrected", gw2.observations.isEmpty())
    assertEquals("Un-cleared layout must still roll back A's layout", listOf("B-original"), gw2.layout)
  }

  @Test
  fun `real UrlConnectionBackupHttp uses fixed-length streaming and aborts before responseCode if wipe occurs right after body close`() = runBlocking {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()

    val responseCodeCalled = AtomicBoolean(false)
    var streamingLength = -1

    val realHttp = UrlConnectionBackupHttp(
      baseUrl = "https://example.invalid",
      connectionFactory = { url ->
        object : HttpURLConnection(url) {
          override fun connect() = Unit
          override fun disconnect() = Unit
          override fun usingProxy(): Boolean = false
          override fun setFixedLengthStreamingMode(contentLength: Int) {
            super.setFixedLengthStreamingMode(contentLength)
            if (requestMethod == "PUT") streamingLength = contentLength
          }
          override fun getResponseCode(): Int {
            if (requestMethod == "PUT") responseCodeCalled.set(true)
            return 200
          }
          override fun getInputStream(): InputStream =
            ByteArrayInputStream("""{"backups":[]}""".toByteArray())
          override fun getOutputStream(): OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
              super.close()
              // Wipe happens right as body stream closes, BEFORE getResponseCode()!
              runBlocking { guard.wipe(includeProfile = false) {} }
            }
          }
        }
      },
    )

    val service = PampaBackupService(src, account, realHttp, File(tempDir, "real-http-pre-resp"), wipeGuard = guard)
    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertTrue("PUT must set fixed-length streaming mode", streamingLength > 0)
    assertFalse("getResponseCode() must NOT be invoked after wipe triggered before response read", responseCodeCalled.get())
  }

  @Test
  fun `failed observation rollback is persisted as pendingRollback, blocks B backup until DB recovers, then cleans A before B uploads`() = runTest {
    val guard = DataWipeGuard()
    val aObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(aObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-pending"), wipeGuard = guard)
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
      failRollbackObservations = true,
    )
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "pending-rollback"),
      wipeGuard = guard,
    )

    // Restore fails post-commit AND observation rollback fails with IOException -> A's observation is still in DB!
    assertEquals(BackupActionResult.Failed, svc.restore("acct-A", backupInfo))
    assertEquals(2, gw.observations.size)
    assertEquals(1, http.putCount)

    // While DB is still failing rollback, backupNow(B) MUST fail and MUST NOT upload A's dirty observation!
    assertEquals(BackupActionResult.Failed, svc.backupNow(expectedAccountId = "acct-B"))
    assertEquals("B backup must be blocked while pendingRollback cannot complete", 1, http.putCount)

    // Once DB recovers, backupNow(B) first drains pendingRollback (removing A's observation) and uploads clean B data!
    gw.failRollbackObservations = false
    assertEquals(BackupActionResult.Uploaded(2L), svc.backupNow(expectedAccountId = "acct-B"))
    assertEquals(listOf(bObs), gw.observations)
    val openedB = originSrc.open(http.stored[2L]!!.second, { (account.keys as AppKeyResult.Ok).keys[it] }, "acct-B", 2L)
    val obsJson = openedB.files.first { it.name == "observations.json" }.bytes.decodeToString()
    assertTrue(obsJson.contains("Torino"))
    assertTrue("B backup must NEVER contain A's Venezia observation", !obsJson.contains("Venezia"))
  }

  @Test
  fun `persisted pendingRollback journal survives process restart, blocks B backup until recovery, and fails closed if corrupt`() = runTest {
    val aObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(aObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-restart"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
      failRollbackObservations = true,
    )
    val sharedStateDir = File(tempDir, "restart-state")
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val process1Service = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      sharedStateDir,
      wipeGuard = DataWipeGuard(),
    )
    assertEquals(BackupActionResult.Failed, process1Service.restore("acct-A", backupInfo))
    val journalFile = File(sharedStateDir, "pampa-backup-pending-rollback.json")
    assertTrue("Pending rollback journal must be persisted on disk", journalFile.isFile)

    // Process 1 dies; Process 2 starts fresh with brand-new service & DataWipeGuard pointing at same stateDir + DB!
    account.onStateRefresh = null
    val process2Service = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      sharedStateDir,
      wipeGuard = DataWipeGuard(),
    )
    assertEquals("Fresh process must still block B backup while DB rollback fails", BackupActionResult.Failed, process2Service.backupNow("acct-B"))
    assertEquals(1, http.putCount)

    // DB recovers -> fresh process drains persisted journal, removes A's observation, deletes journal, uploads clean B backup!
    gw.failRollbackObservations = false
    assertEquals(BackupActionResult.Uploaded(2L), process2Service.backupNow("acct-B"))
    assertFalse("Persisted journal must be deleted once drained", journalFile.exists())
    assertEquals(listOf(bObs), gw.observations)
    val openedB = originSrc.open(http.stored[2L]!!.second, { (account.keys as AppKeyResult.Ok).keys[it] }, "acct-B", 2L)
    val obsJson = openedB.files.first { it.name == "observations.json" }.bytes.decodeToString()
    assertTrue(obsJson.contains("Torino"))
    assertFalse("B backup after restart must NEVER contain A's observation", obsJson.contains("Venezia"))

    // Corrupt journal on disk (syntax error, invalid UTF-8, OR syntactically valid but incomplete/wrong-typed schema
    // across ANY domain, including every preference domain and every individual unit key) must fail closed.
    val validUnits = """{"temperature":null,"wind":null,"pressure":null,"precipitation":null,"distance":null}"""
    val badJournals = listOf(
      "{corrupt-json",
      """{"version":1,"remainingDomains":["OBSERVATIONS"],"snapshot":{},"prepared":{}}""",
      """{"version":1,"remainingDomains":["OBSERVATIONS"],"snapshot":{"insertedObservationIds":"wrong"},"prepared":{}}""",
      """{"version":1,"remainingDomains":["OBSERVATIONS"],"snapshot":{"insertedObservationIds":[]},"prepared":{}}""",
      """{"version":1,"remainingDomains":["OBSERVATIONS"],"snapshot":{"observationPreCommitMaxId":-1},"prepared":{"observations":{"observations":[{"timestampMillis":1760000000000,"condition":"RAIN"}]}}}""",
      """{"version":1,"remainingDomains":["OBSERVATIONS"],"snapshot":{"observationPreCommitMaxId":0},"prepared":{"observations":{"observations":[]}}}""",
      """{"version":1,"remainingDomains":["PLACES"],"snapshot":{},"prepared":{}}""",
      """{"version":1,"remainingDomains":["PLACES"],"snapshot":{"places":{"places":[]}},"prepared":{"places":{"places":[]}}}""",
      """{"version":1,"remainingDomains":["HOME_LAYOUT"],"snapshot":{"preferences":{"homeLayout":["a"]}},"prepared":{"preferences":{}}}""",
      """{"version":1,"remainingDomains":["HOME_LAYOUT"],"snapshot":{"preferences":{}},"prepared":{"preferences":{"homeLayout":["a"]}}}""",
      """{"version":1,"remainingDomains":["UNITS"],"snapshot":{"preferences":{}},"prepared":{"preferences":{"units":$validUnits}}}""",
      """{"version":1,"remainingDomains":["UNITS"],"snapshot":{"preferences":{"units":{}}},"prepared":{"preferences":{"units":$validUnits}}}""",
      """{"version":1,"remainingDomains":["UNITS"],"snapshot":{"preferences":{"units":$validUnits}},"prepared":{"preferences":{"units":{"wind":null,"pressure":null,"precipitation":null,"distance":null}}}}""",
      """{"version":1,"remainingDomains":["UNITS"],"snapshot":{"preferences":{"units":{"temperature":"BOGUS","wind":null,"pressure":null,"precipitation":null,"distance":null}}},"prepared":{"preferences":{"units":$validUnits}}}""",
      """{"version":1,"remainingDomains":["NOTIFICATIONS"],"snapshot":{"preferences":{"notifications":{"nowcastAlert":true}}},"prepared":{"preferences":{"notifications":{"nowcastAlert":true,"precipitation":true,"officialAlerts":true,"dailySummary":false,"summaryHour":7,"summaryMinute":0}}}}""",
      """{"version":1,"remainingDomains":["APPEARANCE"],"snapshot":{"preferences":{"appearance":{"autoGlass":true}}},"prepared":{"preferences":{"appearance":{"autoGlass":true,"manualLevel":"FULL","reduceOnPowerSave":true,"glassMotionLight":true,"widgetStyle":"PAINTED_SKY"}}}}""",
      """{"version":1,"remainingDomains":["SAMPLING"],"snapshot":{"preferences":{"sampling":{"mode":"AUTO"}}},"prepared":{"preferences":{"sampling":{"mode":"AUTO","continuousWhileOpen":false}}}}""",
      """{"version":1,"remainingDomains":["FUSION_ONLY"],"snapshot":{"preferences":{}},"prepared":{"preferences":{"fusionOnlyProviderId":null}}}""",
      """{"version":1,"remainingDomains":["FUSION_ONLY"],"snapshot":{"preferences":{"fusionOnlyProviderId":null}},"prepared":{"preferences":{"fusionOnlyProviderId":"unknown-provider"}}}""",
      """{"version":1,"remainingDomains":["ARIA_PREFS"],"snapshot":{"preferences":{"aria":{}}},"prepared":{"preferences":{"aria":{"includePageByDefault":true}}}}""",
    )
    for (bad in badJournals) {
      journalFile.writeText(bad)
      val processBad = PampaBackupService(
        FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
        account,
        http,
        sharedStateDir,
        wipeGuard = DataWipeGuard(),
      )
      assertEquals("Malformed/incomplete journal must fail closed: $bad", BackupActionResult.Failed, processBad.backupNow("acct-B"))
      assertEquals(2, http.putCount)
      assertTrue("Incomplete journal must NOT be deleted without cleanup: $bad", journalFile.exists())
    }
    val cleaner = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      sharedStateDir,
      wipeGuard = DataWipeGuard(),
    )
    cleaner.clearLocalStateStrict()
    assertFalse(journalFile.exists())
  }

  @Test
  fun `pre-commit WAL write failure aborts restore with zero store mutations, and partial wipe prunes WAL per domain`() = runTest {
    val aObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(aObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-wal"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Case 1: drainPendingRollback() passes first, THEN blocking directory appears right before
    // pre-commit WAL write inside applyPreparedRestore -> MUST fail with Failed (not Offline!) and ZERO mutations!
    val blockedDir = File(tempDir, "blocked-wal").apply { mkdirs() }
    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObsBlocked = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    var captureSnapshotReached = false
    val gwBlocked = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-untouched"),
      observations = mutableListOf(bObsBlocked),
      onReadPlaces = {
        captureSnapshotReached = true
        File(blockedDir, "pampa-backup-pending-rollback.json").apply {
          mkdirs()
          File(this, "lock").writeText("x")
        }
      },
    )
    val svcBlocked = PampaBackupService(
      FluidWeatherBackupSource(gwBlocked, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      blockedDir,
    )
    assertEquals(BackupActionResult.Failed, svcBlocked.restore("acct-A", backupInfo))
    assertTrue("Must have passed drainPendingRollback() and reached captureSnapshot before WAL write failed", captureSnapshotReached)
    assertEquals("Failed pre-commit WAL must abort with ZERO mutations to places", listOf(Place.gps(), bPlace), gwBlocked.places)
    assertEquals("Failed pre-commit WAL must abort with ZERO mutations to layout", listOf("B-untouched"), gwBlocked.layout)
    assertEquals("Failed pre-commit WAL must abort with ZERO mutations to observations", listOf(bObsBlocked), gwBlocked.observations)

    // Case 2: Both PLACES and OBSERVATIONS fail rollback so WAL on disk genuinely contains BOTH domains
    // (including PII "Venezia"/"Torino"); partial wipe clears PLACES -> clearLocalStateStrict(setOf(PLACES))
    // prunes PLACES and scrubs its PII from disk while keeping OBSERVATIONS -> restart removes A's observation
    // and NEVER resurrects wiped PLACES!
    val partialDir = File(tempDir, "partial-wal-prune")
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gwPartial = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      observations = mutableListOf(bObs),
      failRollbackPlaces = true,
      failRollbackObservations = true,
    )
    val guard = DataWipeGuard()
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gwPartial, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      partialDir,
      wipeGuard = guard,
    )
    assertEquals(BackupActionResult.Failed, svc1.restore("acct-A", backupInfo))
    val walFile = File(partialDir, "pampa-backup-pending-rollback.json")
    assertTrue("WAL must exist on disk after failed rollback", walFile.isFile)
    val walBeforePrune = walFile.readText(Charsets.UTF_8)
    assertTrue("WAL before prune must contain PLACES", walBeforePrune.contains("PLACES"))
    assertTrue("WAL before prune must contain OBSERVATIONS", walBeforePrune.contains("OBSERVATIONS"))
    assertTrue("WAL before prune must contain places PII Venezia", walBeforePrune.contains("Venezia"))
    assertTrue("WAL before prune must contain places PII Torino", walBeforePrune.contains("Torino"))

    // Simulate a partial remote wipe that clears PLACES + HOME_LAYOUT, fails OBSERVATIONS, and prunes WAL.
    gwPartial.replacePlaces(emptyList())
    gwPartial.replaceHomeLayoutOrder(emptyList())
    svc1.clearLocalStateStrict(setOf(WipeDomain.PLACES, WipeDomain.HOME_LAYOUT))

    val walAfterPrune = walFile.readText(Charsets.UTF_8)
    assertTrue("Pruned WAL must keep un-cleared OBSERVATIONS", walAfterPrune.contains("OBSERVATIONS"))
    assertFalse("Pruned WAL must drop cleared PLACES domain", walAfterPrune.contains("PLACES"))
    assertFalse("Pruned WAL must scrub cleared Venezia PII from disk", walAfterPrune.contains("Venezia"))
    assertFalse("Pruned WAL must scrub cleared Torino PII from disk", walAfterPrune.contains("Torino"))

    // Restart with fresh service & recovered DB -> must delete A's observation without resurrecting wiped PLACES!
    account.onStateRefresh = null
    gwPartial.failRollbackPlaces = false
    gwPartial.failRollbackObservations = false
    val svc2 = PampaBackupService(
      FluidWeatherBackupSource(gwPartial, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      partialDir,
      wipeGuard = DataWipeGuard(),
    )
    assertEquals(BackupActionResult.Uploaded(2L), svc2.backupNow("acct-B"))
    assertEquals("Wiped places must NOT be resurrected by pruned WAL on restart", listOf(Place.gps()), gwPartial.places)
    assertEquals("Wiped layout must NOT be resurrected by pruned WAL on restart", emptyList<String>(), gwPartial.layout)
    assertEquals("Un-wiped A observation must still be removed on restart", listOf(bObs), gwPartial.observations)
  }

  @Test
  fun `observations-only backup writes pre-commit WAL before merge and recovers cleanly after crash before IDs are persisted`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val keys = account.keys as AppKeyResult.Ok
    val http = FakeBackupHttp()

    // Build an observations-only backup package (no places.json, routines.json, or preferences.json).
    val obsJson = """{"observations":[{"timestampMillis":1760000000000,"condition":"RAIN","lat":45.44,"lon":12.31,"placeName":"Venezia"}]}"""
    val obsOnlyPkg = BackupPackage(
      app = "dev.pampa.fluidweather",
      appVersion = "2.2.0",
      schema = FluidWeatherBackupSource.SCHEMA_VERSION,
      createdAt = 1_760_000_001_000L,
      files = listOf(BackupFile(FluidWeatherBackupSource.FILE_OBSERVATIONS, obsJson.toByteArray(Charsets.UTF_8))),
    )
    val sealedBlob = PampaBackupFormat.seal(obsOnlyPkg, keys.currentKey, keys.current, "acct-A", 1L)
    http.stored[1L] = keys.current to sealedBlob
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, sealedBlob.size.toLong(), keys.current)

    // Case 1: Blocked pre-commit WAL on observations-only backup aborts with ZERO inserted rows!
    val blockedDir = File(tempDir, "obs-only-blocked").apply { mkdirs() }
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    var readMaxReached = false
    val gwBlocked = FakeBackupGateway(
      observations = mutableListOf(bObs),
      onReadMaxObservationId = {
        readMaxReached = true
        File(blockedDir, "pampa-backup-pending-rollback.json").apply {
          mkdirs()
          File(this, "lock").writeText("x")
        }
      },
    )
    val svcBlocked = PampaBackupService(
      FluidWeatherBackupSource(gwBlocked, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      blockedDir,
    )
    assertEquals(BackupActionResult.Failed, svcBlocked.restore("acct-A", backupInfo))
    assertTrue("Observations-only restore must snapshot maxId before pre-commit WAL write", readMaxReached)
    assertEquals("Blocked pre-commit WAL must prevent mergeObservations from running", listOf(bObs), gwBlocked.observations)

    // Case 2: Verify pre-commit WAL is ALREADY on disk BEFORE mergeObservations executes, then simulate
    // SIGKILL right after mergeObservations inserted A's row (before exact insertedObservationIds were persisted).
    val liveDir = File(tempDir, "obs-only-live").apply { mkdirs() }
    val walFile = File(liveDir, "pampa-backup-pending-rollback.json")
    var capturedPreCommitWal: String? = null
    val gwLive = FakeBackupGateway(
      observations = mutableListOf(bObs),
      onMergeObservations = {
        assertTrue("Pre-commit WAL must already exist on disk before mergeObservations", walFile.isFile)
        capturedPreCommitWal = walFile.readText(Charsets.UTF_8)
      },
    )
    val svcLive = PampaBackupService(
      FluidWeatherBackupSource(gwLive, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      liveDir,
    )
    assertEquals(BackupActionResult.Restored(1L), svcLive.restore("acct-A", backupInfo))
    val preCommitWal = requireNotNull(capturedPreCommitWal)
    assertTrue(preCommitWal.contains("OBSERVATIONS"))
    assertTrue(preCommitWal.contains("\"observationPreCommitMaxId\":9"))
    assertTrue(preCommitWal.contains("Venezia"))
    assertFalse("Pre-commit WAL must not yet have insertedObservationIds", preCommitWal.contains("insertedObservationIds"))
    assertFalse("Successful restore must delete WAL", walFile.exists())

    // Simulate process crash right after mergeObservations committed A's row (id=10) with ONLY the pre-commit WAL on disk!
    val crashDir = File(tempDir, "obs-only-crash").apply { mkdirs() }
    File(crashDir, "pampa-backup-pending-rollback.json").writeText(preCommitWal, Charsets.UTF_8)
    val aInsertedRow = Observation(10L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val gwAfterCrash = FakeBackupGateway(observations = mutableListOf(bObs, aInsertedRow))
    account.accountState = accountB
    account.cachedStateOverride = accountB
    val svcAfterCrash = PampaBackupService(
      FluidWeatherBackupSource(gwAfterCrash, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      crashDir,
      wipeGuard = DataWipeGuard(),
    )
    assertEquals(BackupActionResult.Uploaded(2L), svcAfterCrash.backupNow("acct-B"))
    assertEquals("Crash-recovery pre-commit WAL must remove ONLY A's row (id > 9) and keep B's row", listOf(bObs), gwAfterCrash.observations)
    assertFalse(File(crashDir, "pampa-backup-pending-rollback.json").exists())
  }

  @Test
  fun `interrupted wipe marker completes wipe on restart instead of replaying WAL places`() = runTest {
    val aObs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
      observations = mutableListOf(aObs),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-interrupted-wipe"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Produce a real WAL on disk containing PLACES ("Torino" in snapshot, "Venezia" in prepared) and OBSERVATIONS.
    val stateDir = File(tempDir, "interrupted-wipe-state")
    val preWipePlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val bObs = Observation(9L, 1_761_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), preWipePlace),
      layout = listOf("pre-wipe-layout"),
      observations = mutableListOf(bObs),
      failRollbackPlaces = true,
      failRollbackObservations = true,
    )
    var refreshCount = 0
    account.accountState = accountA
    account.cachedStateOverride = accountA
    account.onStateRefresh = {
      refreshCount++
      if (refreshCount == 3) {
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )
    assertEquals(BackupActionResult.Failed, svc1.restore("acct-A", backupInfo))
    assertTrue(File(stateDir, "pampa-backup-pending-rollback.json").isFile)

    // Remote wipe begins: writes durable marker, clears PLACES + layout, then CRASHES before clearLocalStateStrict()!
    svc1.beginWipeMarkerStrict(includeProfile = true)
    gw.replacePlaces(emptyList())
    gw.replaceHomeLayoutOrder(emptyList())
    assertTrue(File(stateDir, "pampa-wipe-in-progress").isFile)
    assertTrue(File(stateDir, "pampa-backup-pending-rollback.json").isFile)

    // Process 2a: no completer (or failing completer) -> MUST fail closed and NEVER resurrect Torino!
    account.onStateRefresh = null
    gw.failRollbackPlaces = false
    gw.failRollbackObservations = false
    val svcNoCompleter = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = DataWipeGuard(),
      onCompleteInterruptedWipe = null,
    )
    assertEquals(BackupActionResult.Failed, svcNoCompleter.backupNow("acct-B"))
    assertEquals("Interrupted wipe without completer must NEVER resurrect wiped places", listOf(Place.gps()), gw.places)
    assertTrue(File(stateDir, "pampa-wipe-in-progress").isFile)

    val svcFailingCompleter = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = DataWipeGuard(),
      onCompleteInterruptedWipe = { _, _ -> throw IOException("simulated wipe retry failure") },
    )
    assertEquals(BackupActionResult.Failed, svcFailingCompleter.backupNow("acct-B"))
    assertEquals("Failing wipe completer must NEVER resurrect wiped places", listOf(Place.gps()), gw.places)

    // Process 2b: real completer revalidates marker inside DataWipeGuard.mutex (`wipeWithDomainMarkersIf`),
    // finishes the interrupted remote wipe, deletes WAL & marker, and NEVER resurrects Torino!
    var completedWithProfile: Boolean? = null
    val guard2 = DataWipeGuard()
    lateinit var svcRecovered: PampaBackupService
    svcRecovered = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = guard2,
      onCompleteInterruptedWipe = { allowRetireProfile, _ ->
        guard2.wipeWithDomainMarkersIf(
          shouldWipe = { svcRecovered.readWipeMarkerModeInsideGuard() != null },
        ) { markCleared ->
          val markerProfile = svcRecovered.readWipeMarkerModeInsideGuard() ?: return@wipeWithDomainMarkersIf
          val effectiveProfile = svcRecovered.beginWipeMarkerStrict(markerProfile)
          completedWithProfile = effectiveProfile
          gw.observations.clear()
          markCleared(WipeDomain.OBSERVATIONS)
          if (effectiveProfile) {
            gw.replacePlaces(emptyList())
            gw.replaceHomeLayoutOrder(emptyList())
            WipeDomain.entries.forEach { markCleared(it) }
            svcRecovered.clearLocalStateStrict(WipeDomain.entries.toSet())
          } else {
            svcRecovered.clearLocalStateStrict(setOf(WipeDomain.OBSERVATIONS))
          }
          if (!(effectiveProfile && !allowRetireProfile)) {
            svcRecovered.finishWipeMarkerStrict()
          }
        }
      },
    )
    assertEquals(BackupActionResult.Uploaded(2L), svcRecovered.backupNow("acct-B"))
    assertEquals(true, completedWithProfile)
    assertEquals("Completed interrupted remote wipe must NOT resurrect Torino", listOf(Place.gps()), gw.places)
    assertTrue("Completed interrupted remote wipe must clear observations", gw.observations.isEmpty())
    assertFalse(File(stateDir, "pampa-wipe-in-progress").exists())
    assertFalse(File(stateDir, "pampa-backup-pending-rollback.json").exists())
  }

  @Test
  fun `archive wipe upgrades to profile when profile marker exists, and wipeWithDomainMarkersIf never double-wipes new data`() = runTest {
    val stateDir = File(tempDir, "marker-upgrade-and-race").apply { mkdirs() }
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway(places = listOf(Place.gps(), Place(10L, "Roma", "Lazio", 41.9, 12.5)))
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(),
      FakeBackupHttp(),
      stateDir,
      wipeGuard = guard,
    )

    // 1. Existing "profile" marker promotes an archive wipe (`includeProfile = false`) to effectiveProfile = true!
    assertTrue(svc.beginWipeMarkerStrict(includeProfile = true))
    assertTrue(
      "Archive wipe MUST upgrade to profile wipe whenever a profile marker is present",
      svc.beginWipeMarkerStrict(includeProfile = false),
    )
    assertEquals(true, svc.readWipeMarkerModeInsideGuard())

    // 2. Corrupted/invalid-UTF-8 OR padded archive marker promotes to profile wipe (fail-closed, no trim).
    File(stateDir, "pampa-wipe-in-progress").writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
    assertEquals(true, svc.readWipeMarkerModeInsideGuard())
    File(stateDir, "pampa-wipe-in-progress").writeText("archive\n")
    assertEquals("Padded archive\\n must fail closed as profile wipe", true, svc.readWipeMarkerModeInsideGuard())
    File(stateDir, "pampa-wipe-in-progress").writeText(" archive ")
    assertEquals("Padded ' archive ' must fail closed as profile wipe", true, svc.readWipeMarkerModeInsideGuard())
    File(stateDir, "pampa-wipe-in-progress").writeText("archive")
    assertEquals("Exact 'archive' bytes must parse as archive wipe", false, svc.readWipeMarkerModeInsideGuard())
    File(stateDir, "pampa-wipe-in-progress").writeText("profile")
    assertTrue(svc.beginWipeMarkerStrict(includeProfile = false))

    // 3. Another thread finishes the wipe and removes the marker, then user adds a brand-new place "Roma":
    //    a queued recovery calling `wipeWithDomainMarkersIf` MUST re-check inside the mutex and skip wiping!
    svc.finishWipeMarkerStrict()
    val genBefore = guard.snapshotGeneration()
    var clearBodyInvoked = false
    val ran = guard.wipeWithDomainMarkersIf(
      shouldWipe = { svc.readWipeMarkerModeInsideGuard() != null },
    ) {
      clearBodyInvoked = true
      gw.replacePlaces(emptyList())
    }
    assertFalse("Must NOT execute wipe after marker was already cleared", ran)
    assertFalse("Clear body must NOT execute", clearBodyInvoked)
    assertEquals("Generation must NOT bump on no-op", genBefore, guard.snapshotGeneration())
    assertEquals("Newly added Roma must survive", listOf(Place.gps(), Place(10L, "Roma", "Lazio", 41.9, 12.5)), gw.places)
  }

  @Test
  fun `recoverOnStartup rolls back provisional restore before UI reads stores, cleans staging tmp files, and rejects invalid UTF-8 WAL`() = runTest {
    val stateDir = File(tempDir, "startup-recovery").apply { mkdirs() }
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-startup"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Simulate provisional restore commit of A followed by rollback failure (or process death before confirmation).
    val bPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), bPlace),
      layout = listOf("B-original"),
      failRollbackPlaces = true,
    )
    var refreshes = 0
    account.onStateRefresh = {
      refreshes++
      if (refreshes == 3) {
        account.accountState = accountB
        account.cachedStateOverride = accountB
      }
    }
    val proc1 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )
    assertEquals(BackupActionResult.Failed, proc1.restore("acct-A", backupInfo))
    assertTrue("A's Venezia is provisionally in Room before crash", gw.places.any { it.name == "Venezia" })
    // Also plant a plaintext WAL staging `.tmp` file from a prior interrupted atomic write.
    val stagingTmp = File(stateDir, "pampa-backup-pending-rollback.json.99999.tmp").apply {
      writeText("""{"secret":"Venezia"}""")
    }

    // Fresh process starts: startupRecoveryReady is false until recoverOnStartup() runs!
    account.onStateRefresh = null
    gw.failRollbackPlaces = false
    val proc2 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = DataWipeGuard(),
    )
    assertFalse(proc2.startupRecoveryReady.value)
    assertTrue("Startup recovery must drain WAL and revert A's provisional Venezia before Home mounts", proc2.recoverOnStartup())
    assertTrue(proc2.startupRecoveryReady.value)
    assertEquals(listOf(Place.gps(), bPlace), gw.places)
    assertEquals(listOf("B-original"), gw.layout)
    assertFalse("Plaintext WAL staging .tmp must be deleted on recovery", stagingTmp.exists())

    // Plaintext staging `.tmp` file must also be deleted strictly by `clearLocalStateStrict()`.
    val wipeStagingTmp = File(stateDir, "pampa-backup-pending-rollback.json.77777.tmp").apply {
      writeText("""{"places":"Venezia"}""")
    }
    proc2.clearLocalStateStrict()
    assertFalse("Plaintext WAL staging .tmp must NOT survive a completed wipe", wipeStagingTmp.exists())

    // Malformed UTF-8 bytes in WAL (even inside a JSON string where InputStreamReader would substitute U+FFFD)
    // must fail closed on both recoverOnStartup() and partial clearLocalStateStrict()!
    val badUtf8Prefix = """{"version":1,"remainingDomains":["PLACES"],"snapshot":{"places":{"places":[{"id":55,"name":"Torino","lat":45.07,"lon":7.68}]},"selectedPlaceId":55},"prepared":{"places":{"places":[{"id":77,"name":"Vene""".toByteArray(Charsets.UTF_8)
    val badUtf8Suffix = """zia","lat":45.44,"lon":12.31}]}}}""".toByteArray(Charsets.UTF_8)
    File(stateDir, "pampa-backup-pending-rollback.json").writeBytes(badUtf8Prefix + byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + badUtf8Suffix)
    val procBadUtf8 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = DataWipeGuard(),
    )
    assertFalse("Malformed UTF-8 WAL must fail closed", procBadUtf8.recoverOnStartup())
    assertFalse(procBadUtf8.startupRecoveryReady.value)
    assertTrue("Malformed UTF-8 WAL must NOT be deleted on failed recovery", File(stateDir, "pampa-backup-pending-rollback.json").isFile)
    var partialClearThrew = false
    try {
      procBadUtf8.clearLocalStateStrict(setOf(WipeDomain.OBSERVATIONS))
    } catch (_: IOException) {
      partialClearThrew = true
    }
    assertTrue("Partial wipe on malformed UTF-8 WAL must throw IOException", partialClearThrew)
  }

  @Test
  fun `observations-only merge inserting zero rows deletes pre-commit WAL immediately before final confirmation`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val account = FakeAccountPort(accountState = accountA)
    val keys = account.keys as AppKeyResult.Ok
    val http = FakeBackupHttp()
    val existingObs = Observation(9L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val obsJson = """{"observations":[{"timestampMillis":1760000000000,"condition":"RAIN","lat":45.44,"lon":12.31,"placeName":"Venezia"}]}"""
    val obsOnlyPkg = BackupPackage(
      app = "dev.pampa.fluidweather",
      appVersion = "2.2.0",
      schema = FluidWeatherBackupSource.SCHEMA_VERSION,
      createdAt = 1_760_000_001_000L,
      files = listOf(BackupFile(FluidWeatherBackupSource.FILE_OBSERVATIONS, obsJson.toByteArray(Charsets.UTF_8))),
    )
    val sealed = PampaBackupFormat.seal(obsOnlyPkg, keys.currentKey, keys.current, "acct-A", 1L)
    http.stored[1L] = keys.current to sealed
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, sealed.size.toLong(), keys.current)

    val stateDir = File(tempDir, "obs-zero-row-wal").apply { mkdirs() }
    val walFile = File(stateDir, "pampa-backup-pending-rollback.json")
    var walExistedDuringPostCommitRefresh: Boolean? = null
    var refreshCalls = 0
    account.onStateRefresh = {
      refreshCalls++
      if (refreshCalls == 3) {
        walExistedDuringPostCommitRefresh = walFile.exists()
      }
    }
    val gw = FakeBackupGateway(observations = mutableListOf(existingObs))
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )
    assertEquals(BackupActionResult.Restored(1L), svc.restore("acct-A", backupInfo))
    assertEquals(
      "Zero-row observations-only merge must immediately delete pre-commit WAL before post-commit confirmation",
      false,
      walExistedDuringPostCommitRefresh,
    )
  }

  @Test
  fun `account switch right before final WAL unlink leaves WAL intact for rollback and never returns Restored`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val http = FakeBackupHttp()
    val originAccount = FakeAccountPort(accountState = accountA)
    val originService = PampaBackupService(originSrc, originAccount, http, File(tempDir, "origin-unlink-race"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // Probe total cached-state reads on a clean restore so we can deterministically flip on the last two checks
    // (totalCachedReads - 1: cachedAfterDisk; totalCachedReads: cachedBeforeUnlink right before WAL delete()).
    val probeAccount = FakeAccountPort(accountState = accountA)
    var totalCachedReads = 0
    probeAccount.onCachedRead = { totalCachedReads++ }
    val probeSvc = PampaBackupService(
      FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      probeAccount,
      http,
      File(tempDir, "probe-unlink"),
    )
    assertEquals(BackupActionResult.Restored(1L), probeSvc.restore("acct-A", backupInfo))

    for (flipOnRead in listOf(totalCachedReads - 1, totalCachedReads)) {
      val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
      val gw = FakeBackupGateway(
        places = listOf(Place.gps(), origPlace),
        selectedPlaceId = origPlace.id,
        layout = listOf("B-original"),
      )
      val raceAccount = FakeAccountPort(accountState = accountA, cachedStateOverride = accountA)
      var reads = 0
      raceAccount.onCachedRead = {
        reads++
        if (reads == flipOnRead) {
          raceAccount.cachedStateOverride = accountB
        }
      }
      val dir = File(tempDir, "unlink-race-$flipOnRead")
      val svc = PampaBackupService(
        FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
        raceAccount,
        http,
        dir,
      )
      val res = svc.restore("acct-A", backupInfo)
      assertEquals("Switch at cached read #$flipOnRead/$totalCachedReads must roll back and NEVER return Restored", BackupActionResult.Failed, res)
      assertEquals(listOf(Place.gps(), origPlace), gw.places)
      assertEquals(listOf("B-original"), gw.layout)
      assertFalse(File(dir, "pampa-backup-fingerprint").exists())
    }

    // Even when rollback FAILS on a switch right before unlink (cachedBeforeUnlink), the canonical WAL
    // was NEVER deleted and remains intact on disk with both UI gate & startupRecoveryReady fail-closed!
    val gate = MutableStateFlow(false)
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val failingGw = FakeBackupGateway(
      places = listOf(Place.gps(), origPlace),
      selectedPlaceId = origPlace.id,
      layout = listOf("B-original"),
      failRollbackPlaces = true,
    )
    val failingAccount = FakeAccountPort(accountState = accountA, cachedStateOverride = accountA)
    var failReads = 0
    failingAccount.onCachedRead = {
      failReads++
      if (failReads == totalCachedReads) {
        failingAccount.cachedStateOverride = accountB
      }
    }
    val failDir = File(tempDir, "unlink-race-fail-rb")
    val failSvc = PampaBackupService(
      FluidWeatherBackupSource(failingGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      failingAccount,
      http,
      failDir,
      provisionalRestoreGate = gate,
    )
    assertTrue(failSvc.recoverOnStartup())
    assertEquals(BackupActionResult.Failed, failSvc.restore("acct-A", backupInfo))
    assertTrue("Canonical WAL must remain intact on disk when session flips right before unlink", File(failDir, "pampa-backup-pending-rollback.json").isFile)
    assertTrue("provisionalRestoreGate must remain TRUE after failed rollback", gate.value)
    assertFalse("startupRecoveryReady must drop to FALSE after failed rollback", failSvc.startupRecoveryReady.value)
  }

  @Test
  fun `post-commit backupKeys exception triggers rollback and stays fail-closed on unexpected error`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val http = FakeBackupHttp()
    val originAccount = FakeAccountPort(accountState = accountA)
    val originService = PampaBackupService(originSrc, originAccount, http, File(tempDir, "origin-keys-throw"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // 1. Post-commit `backupKeys()` throws RuntimeException -> safeBackupKeys catches it, rolls back A cleanly!
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gate = MutableStateFlow(false)
    val gw = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    var keyCalls = 0
    val account = FakeAccountPort(accountState = accountA)
    account.onBackupKeys = {
      keyCalls++
      if (keyCalls == 2) throw IllegalStateException("Store binder died during post-commit key check")
      account.keys
    }
    val dir1 = File(tempDir, "keys-throw-rollback")
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      dir1,
      provisionalRestoreGate = gate,
    )
    assertTrue(svc1.recoverOnStartup())
    assertEquals(BackupActionResult.Failed, svc1.restore("acct-A", backupInfo))
    assertEquals(listOf(Place.gps(), origPlace), gw.places)
    assertEquals(listOf("B-original"), gw.layout)
    assertFalse("WAL must be deleted after clean rollback", File(dir1, "pampa-backup-pending-rollback.json").exists())
    assertFalse("provisionalRestoreGate must release after clean rollback", gate.value)
    assertTrue("startupRecoveryReady remains true after clean rollback", svc1.startupRecoveryReady.value)

    // 2. Post-commit `backupKeys()` throws RuntimeException AND rollback fails -> fail-closed!
    val gwFail = FakeBackupGateway(
      places = listOf(Place.gps(), origPlace),
      layout = listOf("B-original"),
      failRollbackPlaces = true,
    )
    keyCalls = 0
    val dir2 = File(tempDir, "keys-throw-fail-rb")
    val svc2 = PampaBackupService(
      FluidWeatherBackupSource(gwFail, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      dir2,
      provisionalRestoreGate = gate,
    )
    assertTrue(svc2.recoverOnStartup())
    assertEquals(BackupActionResult.Failed, svc2.restore("acct-A", backupInfo))
    assertTrue("WAL must stay on disk when rollback fails", File(dir2, "pampa-backup-pending-rollback.json").isFile)
    assertTrue("provisionalRestoreGate must stay TRUE when rollback fails", gate.value)
    assertFalse("startupRecoveryReady must drop to FALSE when rollback fails", svc2.startupRecoveryReady.value)

    // 3. Defense-in-depth: unexpected non-Exception Error escaping post-commit keeps gate & recovery fail-closed!
    val gwErr = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    var errKeyCalls = 0
    val errAccount = FakeAccountPort(accountState = accountA)
    errAccount.onBackupKeys = {
      errKeyCalls++
      if (errKeyCalls == 2) throw AssertionError("unexpected post-commit Error")
      errAccount.keys
    }
    val dir3 = File(tempDir, "keys-error-fail-closed")
    val svc3 = PampaBackupService(
      FluidWeatherBackupSource(gwErr, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      errAccount,
      http,
      dir3,
      provisionalRestoreGate = gate,
    )
    assertTrue(svc3.recoverOnStartup())
    var caughtError = false
    try {
      svc3.restore("acct-A", backupInfo)
    } catch (_: AssertionError) {
      caughtError = true
    }
    assertTrue(caughtError)
    assertTrue("WAL must remain on disk after unexpected post-commit Error", File(dir3, "pampa-backup-pending-rollback.json").isFile)
    assertTrue("finally must keep provisionalRestoreGate TRUE on post-commit Error", gate.value)
    assertFalse("finally must set startupRecoveryReady FALSE on post-commit Error", svc3.startupRecoveryReady.value)
  }

  @Test
  fun `restore rolls back and returns Failed instead of Restored if WAL file cannot be deleted`() = runTest {
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort(
      accountState = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true)),
    )
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-wal-del"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    val stateDir = File(tempDir, "undeletable-wal").apply { mkdirs() }
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    var readPlacesCount = 0
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), origPlace),
      selectedPlaceId = origPlace.id,
      layout = listOf("original-layout"),
      onReadPlaces = {
        readPlacesCount++
        // 1st readPlaces = captureSnapshot inside commit; 2nd readPlaces = post-commit fingerprint
        // calculation right before deleteWalInsideGuard()! Replace WAL with non-empty dir so delete() fails.
        if (readPlacesCount == 2) {
          val wal = File(stateDir, "pampa-backup-pending-rollback.json")
          assertTrue(wal.delete())
          wal.mkdirs()
          File(wal, "blocker").writeText("locked")
        }
      },
    )
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
    )

    val result = svc.restore("acct-A", backupInfo)
    assertEquals("Failed WAL deletion must roll back and NEVER report Restored", BackupActionResult.Failed, result)
    assertEquals(listOf(Place.gps(), origPlace), gw.places)
    assertEquals(listOf("original-layout"), gw.layout)
    assertEquals(origPlace.id, gw.selectedPlaceId)
    assertFalse(File(stateDir, "pampa-backup-fingerprint").exists())
  }

  @Test
  fun `wipeWithDomainMarkers completes clear and marks domain even if outer coroutine is cancelled mid-clear`() = runTest {
    val guard = DataWipeGuard()
    val before = guard.snapshotWipeState()
    val enteredClear = CompletableDeferred<Unit>()
    val releaseClear = CompletableDeferred<Unit>()
    var cleared = false

    val job = launch {
      guard.wipeWithDomainMarkers { markCleared ->
        enteredClear.complete(Unit)
        releaseClear.await()
        cleared = true
        markCleared(WipeDomain.PLACES)
      }
    }
    enteredClear.await()
    // Cancel the calling scope (simulating Compose scope dying after Room DELETE started).
    job.cancel()
    releaseClear.complete(Unit)
    job.join()

    assertTrue("NonCancellable wipe must finish clear()", cleared)
    assertFalse(
      "PLACES must be marked cleared despite outer coroutine cancellation",
      WipeDomain.PLACES in before.unClearedDomainsComparedTo(guard.snapshotWipeState()),
    )
  }

  @Test
  fun `real UrlConnectionBackupHttp completes disconnect BEFORE close starts even when watcher and finally overlap deterministically`() = runBlocking {
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway()
    val src = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort()
    val events = CopyOnWriteArrayList<String>()
    val enteredDisconnect = CountDownLatch(1)
    val writeThreadRef = AtomicReference<Thread?>(null)
    val overlapObserved = AtomicBoolean(false)

    val realHttp = UrlConnectionBackupHttp(
      baseUrl = "https://example.invalid",
      connectionFactory = { url ->
        object : HttpURLConnection(url) {
          override fun connect() = Unit
          override fun disconnect() {
            if (requestMethod == "PUT") {
              events += "disconnect:start"
              enteredDisconnect.countDown()
              // Deterministically wait until writeThread enters `finally { disconnectAndClose() }`
              // and literally blocks on `abortLock` while THIS thread is still inside `disconnect()`!
              val wt = writeThreadRef.get()
              val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
              while (wt != null && System.nanoTime() < deadline) {
                if (wt.state == Thread.State.BLOCKED) {
                  overlapObserved.set(true)
                  break
                }
                Thread.yield()
              }
              events += "disconnect:end"
            }
          }
          override fun usingProxy(): Boolean = false
          override fun getResponseCode(): Int {
            if (requestMethod == "PUT") events += "responseCode"
            return 200
          }
          override fun getInputStream(): InputStream =
            ByteArrayInputStream("""{"backups":[]}""".toByteArray())
          override fun getOutputStream(): OutputStream = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
              super.write(b, off, len)
              writeThreadRef.set(Thread.currentThread())
              events += "write"
              // Trigger wipe (waking disconnectWatcher on another IO thread), wait until watcher
              // HAS entered disconnect() holding abortLock, then throw IOException so THIS thread
              // jumps into finally { disconnectAndClose() } while disconnect() is still active!
              runBlocking { guard.wipe(includeProfile = false) {} }
              assertTrue("Watcher must enter disconnect() before write throws", enteredDisconnect.await(2, TimeUnit.SECONDS))
              throw IOException("simulated socket write abort during wipe")
            }
            override fun flush() {
              events += "flush"
              super.flush()
            }
            override fun close() {
              events += "close:start"
              super.close()
            }
          }
        }
      },
    )

    val service = PampaBackupService(src, account, realHttp, File(tempDir, "real-http-write-wipe"), wipeGuard = guard)
    assertEquals(BackupActionResult.Failed, service.backupNow())
    assertTrue("Finally thread must have deterministically overlapped (BLOCKED on abortLock) while disconnect() ran", overlapObserved.get())
    assertFalse("flush() must NOT be called after wipe during write", events.contains("flush"))
    assertFalse("responseCode must NOT be called after wipe during write", events.contains("responseCode"))
    val disconnectStart = events.indexOf("disconnect:start")
    val disconnectEnd = events.indexOf("disconnect:end")
    val closeStart = events.indexOf("close:start")
    assertTrue("disconnect:start must occur (events=$events)", disconnectStart >= 0)
    assertTrue("disconnect:end must occur (events=$events)", disconnectEnd > disconnectStart)
    assertTrue("close:start must occur after disconnect (events=$events)", closeStart >= 0)
    assertTrue(
      "disconnect() MUST FINISH before close() starts even under deterministic thread overlap (events=$events)",
      disconnectEnd < closeStart,
    )
  }

  @Test
  fun `backupNow never uploads observations when a failed archive wipe left an unresolved wipe marker`() = runTest {
    val guard = DataWipeGuard()
    val stateDir = File(tempDir, "unresolved-archive-marker").apply { mkdirs() }
    val obs = Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 43.77, 11.25, "Firenze")
    val gw = FakeBackupGateway(observations = mutableListOf(obs))
    val account = FakeAccountPort()
    val http = FakeBackupHttp()

    // Case 1: Archive wipe already failed leaving marker on disk AND retry fails -> backupNow fails closed!
    File(stateDir, "pampa-wipe-in-progress").writeText("archive")
    val svcFailing = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { _, _ -> throw IOException("observations table still locked") },
    )
    assertEquals(BackupActionResult.Failed, svcFailing.backupNow())
    assertEquals("Unresolved archive wipe marker must block upload", 0, http.putCount)

    // Case 2: Marker was absent during drainPendingRollback(), then a same-account archive wipe starts
    // and FAILS to clear observations (leaving marker + bumped archive generation) before PUT -> must abort!
    File(stateDir, "pampa-wipe-in-progress").delete()
    var refreshes = 0
    lateinit var svcMidFail: PampaBackupService
    account.onStateRefresh = {
      refreshes++
      if (refreshes == 1) {
        runCatching {
          guard.wipeWithDomainMarkers {
            svcMidFail.beginWipeMarkerStrict(includeProfile = false)
            // Observations clear FAILS (rows remain, marker remains!)
            throw IOException("observations clear failed")
          }
        }
      }
    }
    svcMidFail = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      stateDir,
      wipeGuard = guard,
    )
    assertEquals(BackupActionResult.Failed, svcMidFail.backupNow())
    assertEquals("Failed mid-flight archive wipe must block upload of un-cleared observations", 0, http.putCount)
    assertTrue(File(stateDir, "pampa-wipe-in-progress").isFile)
  }

  @Test
  fun `inconclusive Store refresh returning stale cached A rolls back when live backupKeys is unavailable or returns B key`() = runTest {
    val keyA = ByteArray(32) { (0x10 + it).toByte() }
    val keyB = ByteArray(32) { (0x90 + it).toByte() }
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val http = FakeBackupHttp()
    val originAccount = FakeAccountPort(accountState = accountA, keys = AppKeyResult.Ok(1, mapOf(1 to keyA)))
    val originService = PampaBackupService(originSrc, originAccount, http, File(tempDir, "origin-inconclusive"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    for ((label, postCommitKeys) in listOf(
      "unavailable/Locked" to AppKeyResult.Locked,
      "account-B-key" to AppKeyResult.Ok(1, mapOf(1 to keyB)),
    )) {
      val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
      val gw = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
      var refreshCalls = 0
      val account = FakeAccountPort(accountState = accountA, cachedStateOverride = accountA, keys = AppKeyResult.Ok(1, mapOf(1 to keyA)))
      account.onStateRefresh = {
        refreshCalls++
        // Post-commit refresh returns STALE cached A (simulating Store `unavailable` / null state reply),
        // while live `backupKeys()` reflects actual Store state (Locked or Account B's key)!
        if (refreshCalls == 3) {
          account.keys = postCommitKeys
        }
      }
      val svc = PampaBackupService(
        FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
        account,
        http,
        File(tempDir, "inconclusive-$label"),
      )
      assertEquals("Inconclusive refresh ($label) must roll back and NEVER confirm A", BackupActionResult.Failed, svc.restore("acct-A", backupInfo))
      assertEquals(listOf(Place.gps(), origPlace), gw.places)
      assertEquals(listOf("B-original"), gw.layout)
    }
  }

  @Test
  fun `staging cleanup failure keeps canonical WAL intact, staging listFiles error throws IOException, and pre-commit WAL cancel cleans WAL`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val account = FakeAccountPort(accountState = accountA)
    val http = FakeBackupHttp()
    val originService = PampaBackupService(originSrc, account, http, File(tempDir, "origin-staging-order"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // 1. Staging cleanup failure during final WAL delete must NOT delete canonical WAL before rollback runs!
    val dir = File(tempDir, "staging-blocks-delete").apply { mkdirs() }
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    var readPlaces = 0
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), origPlace),
      layout = listOf("B-original"),
      failRollbackPlaces = true,
      onReadPlaces = {
        readPlaces++
        if (readPlaces == 2) {
          // Non-empty `.tmp` directory forces staging cleanup to fail before canonical WAL is touched.
          val badTmp = File(dir, "pampa-backup-pending-rollback.json.blocked.tmp")
          badTmp.mkdirs()
          File(badTmp, "lock").writeText("x")
        }
      },
    )
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      dir,
    )
    assertEquals(BackupActionResult.Failed, svc.restore("acct-A", backupInfo))
    assertTrue(
      "Canonical WAL must remain intact when staging cleanup fails before unlink",
      File(dir, "pampa-backup-pending-rollback.json").isFile,
    )

    // 2. `stateDir` enumeration failure (regular file instead of directory -> listFiles() == null) MUST throw IOException!
    val notADir = File(tempDir, "state-dir-is-file").apply { writeText("not a directory") }
    val svcBadDir = PampaBackupService(
      FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      notADir,
    )
    var enumThrew = false
    try {
      svcBadDir.clearLocalStateStrict()
    } catch (_: IOException) {
      enumThrew = true
    }
    assertTrue("clearLocalStateStrict must throw IOException when stateDir.listFiles() fails", enumThrew)
    assertFalse("recoverOnStartup must fail closed when stateDir.listFiles() fails", svcBadDir.recoverOnStartup())

    // 3. Cancellation right after pre-commit WAL rename inside applyPreparedRestore invokes onRollbackOutcome(emptySet())!
    val obsJson = """{"observations":[{"timestampMillis":1760000000000,"condition":"RAIN","lat":45.44,"lon":12.31,"placeName":"Venezia"}]}"""
    val obsOnlyPkg = BackupPackage(
      app = "dev.pampa.fluidweather",
      appVersion = "2.2.0",
      schema = FluidWeatherBackupSource.SCHEMA_VERSION,
      createdAt = 1_760_000_001_000L,
      files = listOf(BackupFile(FluidWeatherBackupSource.FILE_OBSERVATIONS, obsJson.toByteArray(Charsets.UTF_8))),
    )
    val srcCancel = FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val preparedObs = srcCancel.prepareRestore(obsOnlyPkg)
    var rollbackOutcomeCalledWithEmpty = false
    val cancelJob = launch {
      srcCancel.applyPreparedRestore(
        prepared = preparedObs,
        persistWal = { _, _ ->
          throw kotlinx.coroutines.CancellationException("cancelled right after WAL rename")
        },
        onRollbackOutcome = { _, failed ->
          rollbackOutcomeCalledWithEmpty = failed.isEmpty()
        },
      )
    }
    cancelJob.join()
    assertTrue(cancelJob.isCancelled)
    assertTrue(
      "Cancellation after pre-commit WAL write must immediately trigger onRollbackOutcome(emptySet()) to delete unused WAL",
      rollbackOutcomeCalledWithEmpty,
    )
  }

  @Test
  fun profileWipeWaitsThirtySecondsWhileNormalStartupStillWaitsThree() = runTest {
    assertEquals(3_000L, FluidWeatherSyncService.STARTUP_ANSWER_LIMIT_MILLIS)
    val marker = File(tempDir, "pampa-wipe-in-progress").apply { writeText("profile") }
    val gateway = FakeBackupGateway()
    val clearedAtRequest = AtomicBoolean()
    val account = FakeAccountPort(onSyncPendingRemoteWipe = {
      clearedAtRequest.set(gateway.places == listOf(Place.gps()) && marker.isFile)
      delay(30_001L)
      true
    })
    val service = PampaBackupService(
      FluidWeatherBackupSource(gateway, appVersion = "test"), account, FakeBackupHttp(), tempDir,
      onCompleteInterruptedWipe = { retire, _ ->
        gateway.replacePlaces(emptyList())
        if (retire) marker.delete()
        true
      },
      storeAnswerDispatcher = StandardTestDispatcher(testScheduler),
    )
    assertFalse(service.recoverOnStartup())
    assertTrue(clearedAtRequest.get())
    assertTrue(marker.isFile)
    assertFalse(service.startupRecoveryReady.value)
    account.onSyncPendingRemoteWipe = {
      delay(29_999L)
      true
    }
    assertTrue(service.recoverOnStartup())
    assertFalse(marker.exists())
  }

  @Test
  fun profileWipeStaysClosedUntilStableStoreConfirmation() = runTest {
    val stateDir = File(tempDir, "profile-store-sync").apply { mkdirs() }
    val guard = DataWipeGuard()
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(55L, "Torino", "Piemonte", 45.07, 7.68)),
      observations = mutableListOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 45.07, 7.68, "Torino")),
    )
    File(stateDir, "pampa-wipe-in-progress").writeText("profile")

    // Case 1: Store is temporarily unreachable (`syncPendingRemoteWipe` returns false):
    // local PII MUST still be wiped immediately, completer receives `allowRetireProfile = false`
    // (NEVER unlinking the profile marker!), and startupRecoveryReady stays FALSE!
    val account = FakeAccountPort(onSyncPendingRemoteWipe = { false })
    var receivedAllowRetireProfile: Boolean? = null
    var finishMarkerCalled = false
    lateinit var svc: PampaBackupService
    svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      FakeBackupHttp(),
      stateDir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { allowRetireProfile, _ ->
        receivedAllowRetireProfile = allowRetireProfile
        guard.wipeWithDomainMarkersIf(shouldWipe = { svc.readWipeMarkerModeInsideGuard() != null }) { markCleared ->
          val isProfile = svc.readWipeMarkerModeInsideGuard() == true
          gw.replacePlaces(emptyList())
          gw.observations.clear()
          WipeDomain.entries.forEach { markCleared(it) }
          svc.clearLocalStateStrict(WipeDomain.entries.toSet())
          if (!(isProfile && !allowRetireProfile)) {
            finishMarkerCalled = true
            svc.finishWipeMarkerStrict()
          }
        }
      },
    )
    assertFalse("Must stay fail-closed when Store could not acknowledge pending remote wipe", svc.recoverOnStartup())
    assertEquals("Completer must receive allowRetireProfile = false when Store sync failed", false, receivedAllowRetireProfile)
    assertFalse("Marker must NEVER be unlinked before re-arming when Store sync failed", finishMarkerCalled)
    assertFalse(svc.startupRecoveryReady.value)
    assertEquals("Local places PII must still be wiped immediately", listOf(Place.gps()), gw.places)
    assertTrue("Local observations PII must still be wiped immediately", gw.observations.isEmpty())
    assertTrue("Profile marker must remain continuously on disk until Store confirms CACHE_WIPED", File(stateDir, "pampa-wipe-in-progress").isFile)

    // Case 2a: Store comes back online -> 1st syncPendingRemoteWipe runs onWiped #1 (advancing wipeGen
    // and writing CACHE_WIPED); 2nd confirming syncPendingRemoteWipe sees stable wipeGen (no new wipe)
    // and allows completer to retire the profile marker!
    var retiredAfterStoreSync = false
    var syncCalls2a = 0
    account.onSyncPendingRemoteWipe = {
      syncCalls2a++
      if (syncCalls2a == 1) {
        guard.wipeWithDomainMarkers { markCleared ->
          WipeDomain.entries.forEach { markCleared(it) }
          svc.clearLocalStateStrict(WipeDomain.entries.toSet())
        }
      }
      true
    }
    lateinit var svc2: PampaBackupService
    svc2 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      FakeBackupHttp(),
      stateDir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { allowRetireProfile, expectedGen ->
        var obsGen = -1L
        guard.wipeWithDomainMarkersIf(
          shouldWipe = {
            obsGen = guard.generation()
            svc2.readWipeMarkerModeInsideGuard() != null
          },
        ) {
          val isProfile = svc2.readWipeMarkerModeInsideGuard() == true
          val freshWipe = expectedGen != null && obsGen != expectedGen
          if (!(isProfile && (!allowRetireProfile || freshWipe))) {
            retiredAfterStoreSync = true
            svc2.finishWipeMarkerStrict()
          }
        }
      },
    )
    assertTrue(svc2.recoverOnStartup())
    assertEquals("Initial onWiped during sync must trigger a second stable confirmation", 2, syncCalls2a)
    assertTrue(svc2.startupRecoveryReady.value)
    assertTrue("Profile marker must be retired once Store sync succeeds with stable wipe gen", retiredAfterStoreSync)
    assertFalse(File(stateDir, "pampa-wipe-in-progress").exists())

    // Case 2b: Wipe #2 completes its app callback DURING Store confirmation (before genAfter is read)!
    // Recovery MUST detect genBefore != genAfter and NEVER retire wipe #2's profile marker!
    val wipe2Dir = File(tempDir, "wipe2-during-confirm").apply { mkdirs() }
    val wipe2Marker = File(wipe2Dir, "pampa-wipe-in-progress").apply { writeText("profile") }
    var wipe2AllowProfile: Boolean? = null
    lateinit var svcWipe2: PampaBackupService
    val wipe2Account = FakeAccountPort(
      onSyncPendingRemoteWipe = {
        // Every confirmation pass is racing with a brand-new wipe #2 whose CACHE_WIPED isn't written yet!
        guard.wipeWithDomainMarkers { markCleared ->
          WipeDomain.entries.forEach { markCleared(it) }
        }
        true
      },
    )
    svcWipe2 = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      wipe2Account,
      FakeBackupHttp(),
      wipe2Dir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { allowRetireProfile, _ ->
        wipe2AllowProfile = allowRetireProfile
        guard.wipeWithDomainMarkersIf(shouldWipe = { svcWipe2.readWipeMarkerModeInsideGuard() != null }) {
          val isProfile = svcWipe2.readWipeMarkerModeInsideGuard() == true
          if (!(isProfile && !allowRetireProfile)) {
            svcWipe2.finishWipeMarkerStrict()
          }
        }
      },
    )
    assertFalse("Wipe #2 advancing generation during Store confirmation must NOT retire profile marker", svcWipe2.recoverOnStartup())
    assertEquals(false, wipe2AllowProfile)
    assertTrue("Wipe #2's profile marker must remain on disk", wipe2Marker.isFile)

    // Case 3: TOCTOU — marker was "archive" outside guard, then upgraded to "profile" before guard acquired!
    // drainPendingRollback MUST pass allowRetireProfile = false so "profile" marker is NEVER retired!
    val toctouDir = File(tempDir, "archive-to-profile-toctou").apply { mkdirs() }
    val toctouMarker = File(toctouDir, "pampa-wipe-in-progress").apply { writeText("archive") }
    var toctouAllowProfile: Boolean? = null
    lateinit var svcToctou: PampaBackupService
    svcToctou = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(onSyncPendingRemoteWipe = { error("syncPendingRemoteWipe must not be called for initial archive read") }),
      FakeBackupHttp(),
      toctouDir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { allowRetireProfile, _ ->
        toctouAllowProfile = allowRetireProfile
        // Simulate concurrent onWiped upgrading "archive" -> "profile" before completer acquires DataWipeGuard!
        toctouMarker.writeText("profile")
        guard.wipeWithDomainMarkersIf(shouldWipe = { svcToctou.readWipeMarkerModeInsideGuard() != null }) {
          val isProfile = svcToctou.readWipeMarkerModeInsideGuard() == true
          if (!(isProfile && !allowRetireProfile)) {
            svcToctou.finishWipeMarkerStrict()
          }
        }
      },
    )
    assertFalse("Upgraded archive->profile marker must stay fail-closed without Store sync", svcToctou.recoverOnStartup())
    assertEquals("Archive read outside guard must NEVER grant permission to retire profile marker", false, toctouAllowProfile)
    assertTrue("Upgraded profile marker must remain on disk", toctouMarker.isFile)
    assertEquals("profile", toctouMarker.readText())

    // Case 4: `schedulePostWipeRecoveryIfIdle` inside active `recoverOnStartup()` is a NO-OP (no self-amplifying loop!)
    val loopDir = File(tempDir, "no-self-schedule-loop").apply { mkdirs() }
    File(loopDir, "pampa-wipe-in-progress").writeText("profile")
    var syncAttempts = 0
    lateinit var svcLoop: PampaBackupService
    val loopAccount = FakeAccountPort(
      onSyncPendingRemoteWipe = {
        syncAttempts++
        assertTrue("isInStartupRecovery must be true inside syncPendingRemoteWipe", svcLoop.isInStartupRecovery())
        // Simulate onWiped re-firing on failed sibling handler / CACHE_WIPED and calling schedulePostWipeRecoveryIfIdle:
        svcLoop.schedulePostWipeRecoveryIfIdle(this)
        false
      },
    )
    svcLoop = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      loopAccount,
      FakeBackupHttp(),
      loopDir,
      wipeGuard = guard,
      onCompleteInterruptedWipe = { _, _ -> true },
    )
    assertFalse(svcLoop.recoverOnStartup())
    assertFalse("isInStartupRecovery must reset to false after recoverOnStartup returns", svcLoop.isInStartupRecovery())
    assertEquals("schedulePostWipeRecoveryIfIdle inside recovery must NOT spawn extra recovery attempts", 1, syncAttempts)
  }

  @Test
  fun `restore binds live key check to blob header epoch, gates live UI while provisional, and backupNow uses fresh post-check token`() = runTest {
    val keyEpoch1 = ByteArray(32) { (0x11 + it).toByte() }
    val keyEpoch2 = ByteArray(32) { (0x22 + it).toByte() }
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val http = FakeBackupHttp()
    val pkg = originSrc.buildPackage(createdAtMillis = 1_760_000_001_000L)
    // Blob header is encrypted under epoch 2, while list entry claims epoch 1!
    val blobEpoch2 = PampaBackupFormat.seal(pkg, keyEpoch2, epoch = 2, accountId = "acct-A", n = 1L)
    http.stored[1L] = 1 to blobEpoch2
    val mismatchedEpochInfo = BackupInfo(1L, 1_760_000_001_000L, blobEpoch2.size.toLong(), epoch = 1)

    // 1. Live confirmation MUST check blob header epoch 2 (NOT list entry epoch 1), AND provisionalRestoreGate
    //    MUST be true while awaiting final confirmation!
    val provisionalGate = MutableStateFlow(false)
    var gateDuringPostCommit: Boolean? = null
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val gw = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    var refreshes = 0
    val account = FakeAccountPort(
      accountState = accountA,
      keys = AppKeyResult.Ok(2, mapOf(1 to keyEpoch1, 2 to keyEpoch2)),
    )
    account.onStateRefresh = {
      refreshes++
      if (refreshes == 3) {
        gateDuringPostCommit = provisionalGate.value
        // Store drops epoch 2 key while still returning epoch 1 key -> MUST detect blobEpoch 2 mismatch and roll back!
        account.keys = AppKeyResult.Ok(1, mapOf(1 to keyEpoch1))
      }
    }
    val svc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "blob-epoch-binding"),
      provisionalRestoreGate = provisionalGate,
    )
    assertEquals(BackupActionResult.Failed, svc.restore("acct-A", mismatchedEpochInfo))
    assertEquals("provisionalRestoreGate must be TRUE during post-commit wait", true, gateDuringPostCommit)
    assertFalse("provisionalRestoreGate must release after clean rollback", provisionalGate.value)
    assertEquals(listOf(Place.gps(), origPlace), gw.places)
    assertEquals(listOf("B-original"), gw.layout)

    // 2. If rollback FAILS, BOTH startupRecoveryReady becomes FALSE and provisionalRestoreGate stays TRUE!
    val gwFail = FakeBackupGateway(
      places = listOf(Place.gps(), origPlace),
      layout = listOf("B-original"),
      failRollbackPlaces = true,
    )
    account.keys = AppKeyResult.Ok(2, mapOf(1 to keyEpoch1, 2 to keyEpoch2))
    refreshes = 0
    val svcFail = PampaBackupService(
      FluidWeatherBackupSource(gwFail, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "provisional-gate-fail-rb"),
      provisionalRestoreGate = provisionalGate,
    )
    assertTrue(svcFail.recoverOnStartup())
    assertTrue(svcFail.startupRecoveryReady.value)
    assertEquals(BackupActionResult.Failed, svcFail.restore("acct-A", mismatchedEpochInfo))
    assertFalse("Failed rollback must reset startupRecoveryReady to FALSE so live UI hides dirty stores", svcFail.startupRecoveryReady.value)
    assertTrue("Failed rollback must keep provisionalRestoreGate TRUE until recovery drains WAL", provisionalGate.value)
    gwFail.failRollbackPlaces = false
    assertTrue(svcFail.recoverOnStartup())
    assertTrue(svcFail.startupRecoveryReady.value)
    assertFalse(provisionalGate.value)

    // 3. backupNow acquires a fresh putToken AFTER final pre-PUT account/key confirmation (never reusing list token)!
    account.onStateRefresh = null
    account.keys = AppKeyResult.Ok(2, mapOf(1 to keyEpoch1, 2 to keyEpoch2))
    var tokenCalls = 0
    val earlyListJwt = testJwtFor("acct-A", jti = "list-token-early")
    val freshPutJwt = testJwtFor("acct-A", jti = "put-token-fresh")
    account.onBackupToken = {
      tokenCalls++
      if (tokenCalls == 1) TokenResult.Ok(earlyListJwt, 999_999L)
      else TokenResult.Ok(freshPutJwt, 999_999L)
    }
    val uploadSvc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account,
      http,
      File(tempDir, "fresh-put-token"),
    )
    assertEquals(BackupActionResult.Uploaded(2L), uploadSvc.backupNow("acct-A"))
    assertEquals("PUT must use fresh token acquired after pre-PUT confirmation", freshPutJwt, http.lastPutToken)
  }

  @Test
  fun `restore defers rollback while incomplete wipe marker exists, preserves clean seqlock, and fails closed on WAL dir fsync error`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      layout = listOf("account-A-layout"),
    )
    val originSrc = FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather")
    val http = FakeBackupHttp()
    val originAccount = FakeAccountPort(accountState = accountA)
    val originService = PampaBackupService(originSrc, originAccount, http, File(tempDir, "origin-r18"))
    assertEquals(BackupActionResult.Uploaded(1L), originService.backupNow())
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // 1. Failed wipe checkpoint leaves `pampa-wipe-in-progress` on disk + PLACES un-cleared in DataWipeGuard
    //    after already deleting Room places -> waiting restore MUST defer rollback (NEVER reinsert Torino!)
    //    and MUST keep the WAL on disk until recovery finishes the wipe!
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val guard = DataWipeGuard()
    val gate = MutableStateFlow(false)
    val dir1 = File(tempDir, "defer-rollback-on-wipe-marker").apply { mkdirs() }
    val gw1 = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    var refreshes1 = 0
    val account1 = FakeAccountPort(accountState = accountA)
    account1.onStateRefresh = {
      refreshes1++
      if (refreshes1 == 3) {
        // Simulate remote wipe that cleared places in Room, failed SQLite checkpoint (so PLACES NOT marked
        // cleared and marker stays on disk), and signed out!
        guard.wipeWithDomainMarkers { markCleared ->
          File(dir1, "pampa-wipe-in-progress").writeText("profile")
          gw1.replacePlaces(emptyList())
          gw1.replaceHomeLayoutOrder(emptyList())
          // DataStore domains marked cleared, Room domains (PLACES, OBSERVATIONS) NOT marked cleared!
          (WipeDomain.entries.toSet() - setOf(WipeDomain.PLACES, WipeDomain.OBSERVATIONS)).forEach { markCleared(it) }
        }
        account1.accountState = AccountState.SignedOut
      }
    }
    val svc1 = PampaBackupService(
      FluidWeatherBackupSource(gw1, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account1,
      http,
      dir1,
      wipeGuard = guard,
      provisionalRestoreGate = gate,
    )
    assertTrue(svc1.recoverOnStartup())
    val seqBeforeCleanRecovery = svc1.provisionalSequence()
    assertTrue("Clean seqlock must be EVEN", (seqBeforeCleanRecovery and 1L) == 0L)
    assertTrue(svc1.recoverOnStartup())
    assertEquals(
      "Clean recoverOnStartup() must NOT advance provisionalSequence() or invalidate unrelated Aria calls",
      seqBeforeCleanRecovery,
      svc1.provisionalSequence(),
    )

    assertEquals(BackupActionResult.SignedOut, svc1.restore("acct-A", backupInfo))
    assertEquals(
      "Waiting restore rollback MUST NOT resurrect wiped Torino while incomplete wipe marker remains on disk",
      listOf(Place.gps()),
      gw1.places,
    )
    assertTrue("WAL must remain on disk while wipe marker is incomplete", File(dir1, "pampa-backup-pending-rollback.json").isFile)
    assertTrue("Seqlock must stay ODD (provisional) when deferred", (svc1.provisionalSequence() and 1L) == 1L)
    assertTrue("provisionalRestoreGate must stay TRUE when deferred", gate.value)
    assertFalse("startupRecoveryReady must drop to FALSE when deferred", svc1.startupRecoveryReady.value)

    // 2. Parent directory fsync failure after `Files.deleteIfExists(wal)` MUST NEVER return Restored,
    //    MUST NOT roll back A's confirmed data without a WAL, and MUST stay fail-closed until recovery syncs dir!
    val dir2 = File(tempDir, "dir-fsync-fail").apply { mkdirs() }
    val gw2 = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    val gate2 = MutableStateFlow(false)
    val svc2 = PampaBackupService(
      FluidWeatherBackupSource(gw2, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      dir2,
      provisionalRestoreGate = gate2,
    )
    assertTrue(svc2.recoverOnStartup())
    var failPostUnlinkDirSync = true
    var dirSyncAttempts = 0
    svc2.syncDirectoryAction = { dir ->
      dirSyncAttempts++
      // Trigger failure ONLY on the final WAL unlink directory sync (when WAL file was just removed!).
      if (failPostUnlinkDirSync && dir == dir2 && !File(dir2, "pampa-backup-pending-rollback.json").exists()) {
        throw IOException("simulated parent directory fsync EIO after WAL unlink")
      }
    }
    assertEquals(
      "Failed parent-directory fsync after WAL unlink must return Failed, NEVER Restored",
      BackupActionResult.Failed,
      svc2.restore("acct-A", backupInfo),
    )
    assertEquals(
      "Confirmed Account A data must NOT be rolled back after WAL unlink",
      listOf(Place.gps(), Place(77L, "Venezia", "Veneto", 45.44, 12.31)),
      gw2.places,
    )
    assertFalse("startupRecoveryReady must be FALSE while pendingWalDirSync is unresolved", svc2.startupRecoveryReady.value)
    assertTrue("Seqlock must stay ODD while pendingWalDirSync is unresolved", (svc2.provisionalSequence() and 1L) == 1L)
    assertTrue("provisionalRestoreGate must stay TRUE while pendingWalDirSync is unresolved", gate2.value)
    assertFalse("recoverOnStartup must stay fail-closed while dir fsync keeps failing", svc2.recoverOnStartup())

    // 2a. Fresh process instance pointing at the SAME dir2 (WAL absent, no in-memory `pendingWalDirSync`!)
    //     MUST STILL sync `stateDir` before opening storage and fail closed while dir fsync fails!
    val gate2Fresh = MutableStateFlow(false)
    val svc2Fresh = PampaBackupService(
      FluidWeatherBackupSource(gw2, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      dir2,
      provisionalRestoreGate = gate2Fresh,
    )
    var freshDirSyncAttempts = 0
    svc2Fresh.syncDirectoryAction = { dir ->
      freshDirSyncAttempts++
      if (failPostUnlinkDirSync && dir == dir2) {
        throw IOException("dir fsync still failing in fresh process")
      }
    }
    assertFalse("Fresh process must fail closed while dir fsync still fails", svc2Fresh.recoverOnStartup())
    assertTrue("Fresh process must have attempted dir fsync even with WAL absent", freshDirSyncAttempts >= 1)
    assertFalse(svc2Fresh.startupRecoveryReady.value)
    assertTrue((svc2Fresh.provisionalSequence() and 1L) == 1L)
    assertTrue(gate2Fresh.value)

    // Once directory fsync succeeds, both fresh process AND original instance flush dir sync and unlock cleanly!
    failPostUnlinkDirSync = false
    assertTrue(svc2Fresh.recoverOnStartup())
    assertTrue(svc2Fresh.startupRecoveryReady.value)
    assertTrue((svc2Fresh.provisionalSequence() and 1L) == 0L)
    assertFalse(gate2Fresh.value)

    val attemptsBeforeRecover = dirSyncAttempts
    assertTrue(svc2.recoverOnStartup())
    assertTrue("recoverOnStartup must retry parent-directory fsync", dirSyncAttempts > attemptsBeforeRecover)
    assertTrue(svc2.startupRecoveryReady.value)
    assertTrue("Seqlock must transition back to EVEN after dir sync succeeds", (svc2.provisionalSequence() and 1L) == 0L)
    assertFalse(gate2.value)

    // 3. Rollback path dir-fsync failure inside `deleteWalOnCurrentThread()`:
    //    WAL was unlinked during rollback, dir fsync threw; retry in the SAME process MUST STILL call
    //    `syncDirectoryStrict(stateDir)` even though WAL is already absent, and fail closed until it succeeds!
    val dir3 = File(tempDir, "rollback-dir-fsync-fail").apply { mkdirs() }
    val gw3 = FakeBackupGateway(places = listOf(Place.gps(), origPlace), layout = listOf("B-original"))
    val gate3 = MutableStateFlow(false)
    var refreshes3 = 0
    val account3 = FakeAccountPort(accountState = accountA)
    account3.onStateRefresh = {
      refreshes3++
      if (refreshes3 == 3) {
        account3.accountState = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
      }
    }
    val svc3 = PampaBackupService(
      FluidWeatherBackupSource(gw3, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account3,
      http,
      dir3,
      provisionalRestoreGate = gate3,
    )
    assertTrue(svc3.recoverOnStartup())
    var failRollbackDirSync = true
    var rollbackDirSyncAttempts = 0
    svc3.syncDirectoryAction = { dir ->
      rollbackDirSyncAttempts++
      if (failRollbackDirSync && dir == dir3 && !File(dir3, "pampa-backup-pending-rollback.json").exists()) {
        throw IOException("simulated dir fsync EIO during rollback WAL delete")
      }
    }
    assertEquals(BackupActionResult.Failed, svc3.restore("acct-A", backupInfo))
    assertEquals(listOf(Place.gps(), origPlace), gw3.places)
    assertFalse("WAL was unlinked before dir fsync failed", File(dir3, "pampa-backup-pending-rollback.json").exists())
    assertFalse("Rollback dir-fsync failure must drop startupRecoveryReady to FALSE", svc3.startupRecoveryReady.value)
    assertTrue((svc3.provisionalSequence() and 1L) == 1L)
    assertTrue(gate3.value)

    val attemptsBeforeRetry = rollbackDirSyncAttempts
    assertFalse("Retry in same process MUST NOT skip dir fsync just because WAL is already absent", svc3.recoverOnStartup())
    assertTrue("Retry must have called syncDirectoryStrict(stateDir)", rollbackDirSyncAttempts > attemptsBeforeRetry)
    assertFalse(svc3.startupRecoveryReady.value)
    assertTrue((svc3.provisionalSequence() and 1L) == 1L)

    failRollbackDirSync = false
    assertTrue(svc3.recoverOnStartup())
    assertTrue(svc3.startupRecoveryReady.value)
    assertTrue((svc3.provisionalSequence() and 1L) == 0L)
    assertFalse(gate3.value)

    // 4. Same-process `finishWipeMarkerStrict()` dir-fsync failure AFTER startup already synced stateDir:
    //    marker is unlinked, `fsync(stateDir)` throws, AppGraph marks recovery pending -> retry in the
    //    SAME process MUST STILL fail closed and retry `syncDirectoryStrict(stateDir)` even though the
    //    marker is already absent and `startupStateDirSynced` was already true!
    val dir4 = File(tempDir, "marker-dir-fsync-fail").apply { mkdirs() }
    val gate4 = MutableStateFlow(false)
    val svc4 = PampaBackupService(
      FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      dir4,
      provisionalRestoreGate = gate4,
    )
    assertTrue("Startup syncs stateDir initially", svc4.recoverOnStartup())
    assertTrue(svc4.startupRecoveryReady.value)

    svc4.beginWipeMarkerStrict(includeProfile = false)
    assertTrue(File(dir4, "pampa-wipe-in-progress").isFile)
    var failMarkerDirSync = true
    var markerDirSyncAttempts = 0
    svc4.syncDirectoryAction = { dir ->
      markerDirSyncAttempts++
      if (failMarkerDirSync && dir == dir4 && !File(dir4, "pampa-wipe-in-progress").exists()) {
        throw IOException("simulated dir fsync EIO after wipe marker unlink")
      }
    }
    var finishThrew = false
    try {
      svc4.finishWipeMarkerStrict()
    } catch (_: IOException) {
      finishThrew = true
    }
    assertTrue("finishWipeMarkerStrict must propagate dir fsync IOException", finishThrew)
    assertFalse("Marker file was unlinked before dir fsync failed", File(dir4, "pampa-wipe-in-progress").exists())
    svc4.markRecoveryPending()
    assertFalse(svc4.startupRecoveryReady.value)

    val attemptsBeforeMarkerRetry = markerDirSyncAttempts
    assertFalse(
      "Same-process recovery after marker unlink dir-fsync failure MUST fail closed even with marker absent",
      svc4.recoverOnStartup(),
    )
    assertTrue("Recovery must retry syncDirectoryStrict(stateDir)", markerDirSyncAttempts > attemptsBeforeMarkerRetry)
    assertFalse(svc4.startupRecoveryReady.value)
    assertTrue((svc4.provisionalSequence() and 1L) == 1L)
    assertTrue(gate4.value)

    // Also verify default syncDirectoryStrict rejects missing/inaccessible stateDir while pendingStateDirSync is set!
    val defaultSync = PampaBackupService(
      FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      dir4,
    ).syncDirectoryAction
    svc4.syncDirectoryAction = defaultSync
    assertTrue(dir4.deleteRecursively() && !dir4.exists())
    assertFalse(
      "Pending dir sync MUST stay fail-closed when stateDir is inaccessible/missing (never clear flag without force(true))",
      svc4.recoverOnStartup(),
    )
    assertFalse(svc4.startupRecoveryReady.value)
    assertTrue((svc4.provisionalSequence() and 1L) == 1L)
    assertTrue(gate4.value)

    // Once stateDir is accessible again and real FileChannel.force(true) succeeds, recovery unlocks cleanly!
    assertTrue(dir4.mkdirs())
    assertTrue(svc4.recoverOnStartup())
    assertTrue(svc4.startupRecoveryReady.value)
    assertTrue((svc4.provisionalSequence() and 1L) == 0L)
    assertFalse(gate4.value)

    // 4c. First-retry case with seqlock STILL EVEN when stateDir is replaced by a regular file (listFiles() fails):
    //     drainPendingRollback() MUST still transition seqlock to ODD + close provisionalRestoreGate + stay fail-closed!
    val dir5 = File(tempDir, "marker-dir-replaced-by-file").apply { mkdirs() }
    val gate5 = MutableStateFlow(false)
    val svc5 = PampaBackupService(
      FluidWeatherBackupSource(FakeBackupGateway(), appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      dir5,
      provisionalRestoreGate = gate5,
    )
    assertTrue(svc5.recoverOnStartup())
    svc5.beginWipeMarkerStrict(includeProfile = false)
    svc5.syncDirectoryAction = { dir ->
      if (dir == dir5 && !File(dir5, "pampa-wipe-in-progress").exists()) {
        throw IOException("simulated dir fsync EIO after marker unlink")
      }
    }
    var finish5Threw = false
    try {
      svc5.finishWipeMarkerStrict()
    } catch (_: IOException) {
      finish5Threw = true
    }
    assertTrue(finish5Threw)
    svc5.markRecoveryPending()
    assertTrue("Seqlock starts EVEN before 1st retry", (svc5.provisionalSequence() and 1L) == 0L)
    assertFalse("Gate starts FALSE before 1st retry", gate5.value)

    // Replace dir5 with a regular file before the VERY FIRST retry!
    svc5.syncDirectoryAction = defaultSync
    assertTrue(dir5.deleteRecursively())
    dir5.writeText("not-a-directory")
    assertFalse("First retry with stateDir as regular file must fail closed", svc5.recoverOnStartup())
    assertFalse(svc5.startupRecoveryReady.value)
    assertTrue("First retry failure at staging/listFiles MUST still transition seqlock to ODD", (svc5.provisionalSequence() and 1L) == 1L)
    assertTrue("First retry failure at staging/listFiles MUST still close provisionalRestoreGate", gate5.value)

    // Restore dir5 as a real directory -> real FileChannel.force(true) runs and unlocks cleanly!
    assertTrue(dir5.delete() && dir5.mkdirs())
    assertTrue(svc5.recoverOnStartup())
    assertTrue(svc5.startupRecoveryReady.value)
    assertTrue((svc5.provisionalSequence() and 1L) == 0L)
    assertFalse(gate5.value)
  }

  @Test
  fun `backupNow aborts upload if storageStateVersion advances mid-backup simulating A to B to A switch`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val gw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(11L, "Firenze", "Toscana", 43.77, 11.25)),
    )
    val http = FakeBackupHttp()
    val syncVersion = java.util.concurrent.atomic.AtomicLong(10L)
    var refreshCalls = 0
    val account = FakeAccountPort(accountState = accountA)
    account.onStateRefresh = {
      refreshCalls++
      // Simula una transizione A -> B -> A avvenuta fra `buildPackage()` e `PUT`:
      // l'account corrente e' di nuovo A (quindi `isSharedPersonalStoreCleanForAccount("acct-A")`
      // e' tornato `true`!), ma `storageStateVersion` e' avanzata -> backup DEVE annullarsi!
      if (refreshCalls == 2) {
        syncVersion.incrementAndGet()
      }
    }
    val service = PampaBackupService(
      source = FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account = account,
      http = http,
      stateDir = File(tempDir, "sync-ver-abort"),
      storageStateVersion = { syncVersion.get() },
    )
    assertTrue(service.recoverOnStartup())
    assertEquals(BackupActionResult.Failed, service.backupNow(expectedAccountId = "acct-A"))
    assertEquals("Nessun PUT deve partire dopo cambio storageStateVersion A->B->A", 0, http.putCount)
  }

  @Test
  fun `restore establishes durable sync ownership on missing sidecar before writing rows and aborts if owned by another account`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val originGw = FakeBackupGateway(
      places = listOf(Place.gps(), Place(42L, "SegretaDiA", "Lazio", 41.9, 12.5)),
      observations = mutableListOf(
        Observation(1L, 1_760_000_000_000L, ObservedCondition.RAIN, 41.9, 12.5, "SegretaDiA"),
      ),
    )
    val http = FakeBackupHttp()
    val originSvc = PampaBackupService(
      FluidWeatherBackupSource(originGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      File(tempDir, "origin-r5-owner"),
    )
    assertEquals(BackupActionResult.Uploaded(1L), originSvc.backupNow("acct-A"))
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)

    // 1. Dispositivo fresco (sidecar sync ASSENTE!): restore(acct-A) deve legare durabilmente l'ownership
    //    su WipeSafeSyncStore PRIMA di scrivere una sola riga, cosi' un successivo account B attiva lo switch clear!
    val syncDir = File(tempDir, "sync-owner-r5")
    val syncStore = WipeSafeSyncStore(
      stateDir = syncDir,
      storeFactory = { error("Non serve aprire SQLite durante bind backup") },
    )
    assertFalse("Prima del restore il sidecar sync e' assente", syncStore.metaFile.exists())

    val targetGw = FakeBackupGateway()
    var ownerAlreadyBoundBeforeWrite = false
    val hookedGw = object : FluidWeatherBackupGateway by targetGw {
      override suspend fun replacePlacesReturningSelectionVersion(
        places: List<Place>,
        preCommitSelectionVersion: Long,
      ): Long {
        ownerAlreadyBoundBeforeWrite = syncStore.isAlreadyBoundTo("acct-A")
        return targetGw.replacePlacesReturningSelectionVersion(places, preCommitSelectionVersion)
      }
    }
    val restoreSvc = PampaBackupService(
      source = FluidWeatherBackupSource(hookedGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account = FakeAccountPort(accountState = accountA),
      http = http,
      stateDir = File(tempDir, "backup-owner-r5"),
      ensureSharedStoreOwnerForRestore = { id -> syncStore.bindOwnerForBackupRestoreStrict(id) },
      isSharedPersonalStoreOwnedBy = { id -> syncStore.isAlreadyBoundTo(id) },
      storageStateVersion = { syncStore.currentGeneration() },
    )
    assertEquals(BackupActionResult.Restored(1L), restoreSvc.restore("acct-A", backupInfo))
    assertTrue("L'ownership sync di acct-A deve esistere su disco PRIMA di scrivere righe", ownerAlreadyBoundBeforeWrite)
    assertTrue("Il sidecar deve essere durabilmente legato a acct-A", syncStore.isAlreadyBoundTo("acct-A"))
    assertTrue("Account B deve vedere wouldRequireSwitchResetFor(acct-B) == true e MAI adottare i dati di A!", syncStore.wouldRequireSwitchResetFor("acct-B"))

    // 2. Se il sidecar appartiene gia' ad acct-A e acct-B tenta un restore senza prima aver completato
    //    lo switch clear, restore(acct-B) DEVE fallire chiuso senza scrivere una sola riga!
    val accountB = AccountState.SignedIn(AccountProfile("acct-B", "Bob", "B", recovery = true))
    val originGwB = FakeBackupGateway(places = listOf(Place.gps(), Place(88L, "CittaDiB", "Veneto", 45.4, 12.3)))
    val httpB = FakeBackupHttp()
    val originSvcB = PampaBackupService(
      FluidWeatherBackupSource(originGwB, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountB),
      httpB,
      File(tempDir, "origin-r5-b"),
    )
    assertEquals(BackupActionResult.Uploaded(1L), originSvcB.backupNow("acct-B"))
    val backupInfoB = BackupInfo(1L, 1_760_000_002_000L, 1024L, 1)

    val restoreSvcB = PampaBackupService(
      source = FluidWeatherBackupSource(targetGw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      account = FakeAccountPort(accountState = accountB),
      http = httpB,
      stateDir = File(tempDir, "backup-owner-r5-b"),
      ensureSharedStoreOwnerForRestore = { id -> syncStore.bindOwnerForBackupRestoreStrict(id) },
      isSharedPersonalStoreOwnedBy = { id -> syncStore.isAlreadyBoundTo(id) },
      storageStateVersion = { syncStore.currentGeneration() },
    )
    assertEquals(BackupActionResult.Failed, restoreSvcB.restore("acct-B", backupInfoB))
    assertFalse("Le righe di B non devono essere scritte quando il sidecar appartiene ad A", targetGw.places.any { it.name == "CittaDiB" })
  }

  @Test
  fun `backup loadStatus, backupNow and restore reject wrong-subject JWT and opaque bearer tokens fail-closed`() = runTest {
    val accountA = AccountState.SignedIn(AccountProfile("acct-A", "Alice", "A", recovery = true))
    val gw = FakeBackupGateway(places = listOf(Place.gps(), Place(5L, "Milano", "Lombardia", 45.46, 9.19)))
    val http = FakeBackupHttp()

    // Pre-carica un backup valido di A per testare anche restore()
    val seedSvc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      FakeAccountPort(accountState = accountA),
      http,
      File(tempDir, "seed-jwt-r5"),
    )
    assertEquals(BackupActionResult.Uploaded(1L), seedSvc.backupNow("acct-A"))
    val backupInfo = BackupInfo(1L, 1_760_000_001_000L, 1024L, 1)
    val putsAfterSeed = http.putCount

    // 1. Token JWT con `sub == acct-B` mentre l'account attivo e' `acct-A` -> rifiutato su loadStatus, backupNow e restore!
    val wrongSubAccount = FakeAccountPort(
      accountState = accountA,
      token = TokenResult.Ok(testJwtFor("acct-B"), 999_999L),
    )
    val wrongSubSvc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      wrongSubAccount,
      http,
      File(tempDir, "wrong-sub-r5"),
    )
    assertEquals("loadStatus con JWT di acct-B deve fallire chiuso", BackupUiStatus.Unavailable, wrongSubSvc.loadStatus())
    assertEquals(BackupActionResult.Failed, wrongSubSvc.backupNow("acct-A"))
    assertEquals("Nessun PUT con JWT di acct-B", putsAfterSeed, http.putCount)
    assertEquals(BackupActionResult.Failed, wrongSubSvc.restore("acct-A", backupInfo))

    // 2. Token opaco non-JWT -> rifiutato fail-closed su tutti i path!
    val opaqueAccount = FakeAccountPort(
      accountState = accountA,
      token = TokenResult.Ok("opaque-bearer-without-jwt-claims", 999_999L),
    )
    val opaqueSvc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      opaqueAccount,
      http,
      File(tempDir, "opaque-r5"),
    )
    assertEquals("loadStatus con token opaco deve fallire chiuso", BackupUiStatus.Unavailable, opaqueSvc.loadStatus())
    assertEquals(BackupActionResult.Failed, opaqueSvc.backupNow("acct-A"))
    assertEquals("Nessun PUT con token opaco", putsAfterSeed, http.putCount)
    assertEquals(BackupActionResult.Failed, opaqueSvc.restore("acct-A", backupInfo))

    // 3. Anche quando il primo token (GET list) e' di acct-A ma il putToken (dopo A -> B -> A) e' di acct-B -> PUT rifiutato!
    var calls = 0
    val switchedPutTokAccount = FakeAccountPort(
      accountState = accountA,
      onBackupToken = {
        calls++
        if (calls == 1) TokenResult.Ok(testJwtFor("acct-A", jti = "list-ok"), 999_999L)
        else TokenResult.Ok(testJwtFor("acct-B", jti = "put-wrong-sub"), 999_999L)
      },
    )
    val switchedPutSvc = PampaBackupService(
      FluidWeatherBackupSource(gw, appVersion = "2.2.0", appId = "dev.pampa.fluidweather"),
      switchedPutTokAccount,
      http,
      File(tempDir, "switched-put-tok-r5"),
    )
    assertEquals(BackupActionResult.Failed, switchedPutSvc.backupNow("acct-A"))
    assertEquals("PUT deve essere bloccato quando putToken appartiene ad acct-B", putsAfterSeed, http.putCount)
  }
}
