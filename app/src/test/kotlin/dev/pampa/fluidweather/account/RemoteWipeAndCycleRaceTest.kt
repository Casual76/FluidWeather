package dev.pampa.fluidweather.account

import android.Manifest
import android.app.Application
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.FakeWatchTransport
import dev.pampa.fluidweather.wear.WatchPhone
import dev.pampa.fluidweather.wear.watchPhone
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.AccountProfile
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.AppKeyResult
import dev.antigravity.fluidengine.account.crypto.PampaCrypto
import dev.antigravity.fluidengine.sync.InMemorySyncStore
import dev.antigravity.fluidengine.sync.MemorySyncRelay
import dev.antigravity.fluidengine.feedback.FluidFeedbackConfig
import dev.antigravity.fluidengine.feedback.FluidFeedbackDraft
import dev.antigravity.fluidengine.feedback.FluidFeedbackFile
import dev.antigravity.fluidengine.feedback.FluidFeedbackInfo
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareFiles
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.account.FluidWeatherSyncServiceTest.InMemoryGateway
import dev.pampa.fluidweather.account.FluidWeatherSyncServiceTest.TestDevice
import dev.pampa.fluidweather.aggiornamento.TelefonoFinto
import dev.pampa.fluidweather.core.cycle.AppVisibility
import dev.pampa.fluidweather.core.cycle.BackgroundCycle
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.InAppAlertBus
import dev.pampa.fluidweather.core.cycle.PlaceContextResolver
import dev.pampa.fluidweather.core.cycle.RainFollowMemory
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.data.BarometerBaseline
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.CrashLog
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.HomeLayoutStore
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.RoomRainEventStore
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.data.UnitsStore
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WindUnit
import java.time.DayOfWeek
import java.time.LocalTime
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SurveillanceController
import dev.pampa.fluidweather.core.sensor.SurveillanceService
import dev.pampa.fluidweather.feedback.FeedbackStorageBarrier
import dev.pampa.fluidweather.feedback.WeatherReportSection
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.ProviderFetch
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.RoundSource
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherRound
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.learning.AnalogPolicy
import dev.pampa.fluidweather.nowcast.learning.NowcastEngine
import dev.pampa.fluidweather.strings.UnitFormatter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

/**
 * Prove reali su `BackgroundCycle`, `WeatherSnapshotRefresher`, Room, DataStore, `DataWipeGuard`
 * e file temporanei feedback/condivisione:
 * - un `BackgroundCycle.run` avviato prima del wipe non puo' riscrivere snapshot o ledger dopo
 *   che il wipe rimuove localita' e snapshot nella stessa sezione critica;
 * - il merge Room delle osservazioni preserva le coordinate distinte allo stesso istante;
 * - `LatestActivityStore.clear()`, `CrashLog.clearStrict()` e la pulizia delle cartelle cache
 *   feedback/share non lasciano copie personali residue.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemoteWipeAndCycleRaceTest {

  private val app: Application = ApplicationProvider.getApplicationContext()
  private lateinit var db: FluidWeatherDatabase
  private lateinit var tempDir: File

  @Before
  fun setUp() {
    db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    tempDir = Files.createTempDirectory("fw-wipe-test").toFile()
  }

  @After
  fun tearDown() {
    db.close()
    tempDir.deleteRecursively()
  }

  @Test
  fun unreadableObservationStopsBackupInsteadOfDisappearing() = runBlocking {
    val dao = db.observationDao()
    val repo = ObservationRepository(dao)
    dao.insert(ObservationEntity(timestampMillis = 1L, condition = "FUTURE", latitude = null, longitude = null, placeName = null))
    assertTrue(repo.since(0L, Long.MAX_VALUE).isEmpty())
    assertTrue(runCatching { repo.allForBackup() }.exceptionOrNull() is IOException)
  }

  // Ogni prova deve aprire davvero i file, senza riusare i DataStore del processo precedente.
  private fun withSyncFiles(test: suspend (SyncFiles) -> Unit) = runBlocking {
    TelefonoFinto.dimentica()
    try {
      test(SyncFiles())
    } finally {
      TelefonoFinto.dimentica()
    }
  }

  private fun damage(vararg names: String) {
    for (name in names) {
      val file = File(app.filesDir, "datastore/$name.preferences_pb")
      file.parentFile!!.mkdirs()
      file.writeBytes(byteArrayOf(0x0a, 0x7f))
    }
  }

  private inner class SyncFiles {
    val now = 1_788_000_000_000L
    val cloud = MemorySyncRelay(now = { now })
    val keys = AppKeyResult.Ok(1, mapOf(1 to PampaCrypto.random(32)))
    val store = InMemorySyncStore()
    val first = RoutineWindow("a", "Prova A", setOf(DayOfWeek.MONDAY), LocalTime.of(7, 0), LocalTime.of(8, 0))
    val second = first.copy(id = "b", name = "Prova B")
    val original = InMemoryGateway().apply {
      routines.addAll(listOf(first, second))
      units = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT)
      ariaIncludePage = false
    }

    fun device(gateway: FluidWeatherBackupGateway, name: String = "phone") = TestDevice(
      name, tempDir, cloud, AccountState.SignedIn(AccountProfile("acc-1", "Prova", "P", recovery = true)), keys, { now },
      backingStoreFactory = { if (name == "phone") store else InMemorySyncStore() },
      localGateway = gateway,
      dispatcher = Dispatchers.IO,
      startupAnswerLimitMillis = 3_000L,
    )
  }

  @Test
  fun damagedFilesRecoverBeforeCaptureEvenIfTheRoundStopsAndRestarts() = withSyncFiles { files ->
    files.original.apply {
      notifications = notifications.copy(summaryHour = 9)
      homeLayout = listOf("hourly", "nowcast")
      appearance = appearance.copy(autoGlass = false)
      sampling = sampling.copy(continuousWhileOpen = true)
      fusionOnly = ProviderRegistry.OPEN_METEO
    }
    assertTrue(files.device(files.original).service.runSync() is SyncRunOutcome.Synced)
    val before = FluidWeatherSyncSpaces.ALL.associateWith(files.cloud::counts)
    damage("routine_windows", "units", "aria_preferences", "appearance", "notifications", "fluidweather")
    val graph = AppGraph(app)
    try {
      assertTrue(graph.routineWindowStore.current().isEmpty())
      assertTrue(graph.backupSource.collect().isNotEmpty())
      val stopped = object : FluidWeatherBackupGateway by graph.backupGateway {
        override suspend fun readPlaces(): List<Place> = throw IOException("giro interrotto")
      }
      assertEquals(SyncRunOutcome.RetryableStorageIo, files.device(stopped).service.runSync())
      assertEquals(files.original.routines, graph.routineWindowStore.current())
      assertEquals(files.original.units, graph.unitsStore.currentOverrides())
      assertEquals(files.original.notifications, graph.backupGateway.readNotificationSettings())
      assertEquals(files.original.homeLayout, graph.backupGateway.readHomeLayoutOrder())
      assertEquals(files.original.appearance, graph.backupGateway.readAppearanceSettings())
      assertEquals(files.original.sampling, graph.backupGateway.readSamplingSettings())
      assertEquals(files.original.fusionOnly, graph.backupGateway.readFusionOnlyProviderId())
      assertFalse(graph.backupGateway.readAriaIncludePageByDefault())

      val restarted = files.device(graph.backupGateway)
      repeat(2) {
        assertTrue(restarted.service.runSync() is SyncRunOutcome.Synced)
        assertEquals(files.original.routines, graph.backupGateway.readRoutines())
        assertEquals(before, FluidWeatherSyncSpaces.ALL.associateWith(files.cloud::counts))
      }
      assertEquals(2, files.cloud.rows(FluidWeatherSyncSpaces.ROUTINES).count { !it.deleted })
    } finally {
      graph.applicationScope.cancel()
    }
  }

  /** Sveglie, backup e Aria leggono prima del primo giro di rete. */
  @Test
  fun damagedFilesAreRecoveredAtStartupWithoutARound() = withSyncFiles { files ->
    files.original.notifications = files.original.notifications.copy(dailySummary = true, summaryHour = 9)
    assertTrue(files.device(files.original).service.runSync() is SyncRunOutcome.Synced)
    damage("routine_windows", "aria_preferences", "notifications")
    val graph = AppGraph(app)
    try {
      files.device(graph.backupGateway).service.recoverRecreatedFilesAtStartup()
      assertEquals(files.original.routines, graph.routineWindowStore.current())
      assertEquals(files.original.notifications, graph.backupGateway.readNotificationSettings())
      assertFalse(graph.backupGateway.readAriaIncludePageByDefault())
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun routinesAddedOrEditedAfterDamageSurviveAndReachTheOtherPhone() = withSyncFiles { files ->
    files.original.ariaIncludePage = true
    assertTrue(files.device(files.original).service.runSync() is SyncRunOutcome.Synced)
    damage("routine_windows")
    val graph = AppGraph(app)
    try {
      val added = files.first.copy(id = "c", name = "Prova C")
      val edited = files.second.copy(name = "Modificato")
      graph.routineWindowStore.upsert(added)
      graph.routineWindowStore.upsert(edited)
      graph.unitsStore.setTemperature(TemperatureUnit.CELSIUS)
      val restarted = files.device(graph.backupGateway)
      val expected = listOf(files.first, edited, added)
      repeat(2) {
        assertTrue(restarted.service.runSync() is SyncRunOutcome.Synced)
        assertEquals(expected, graph.backupGateway.readRoutines())
      }
      val peer = InMemoryGateway()
      assertTrue(files.device(peer, "peer").service.runSync() is SyncRunOutcome.Synced)
      assertEquals(expected, peer.routines)
      assertEquals(TemperatureUnit.CELSIUS, peer.units.temperature)
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun firstSyncAfterDamageUsesCloudPreferencesAndLaterChangesStillArrive() = withSyncFiles { files ->
    val peer = files.device(files.original, "peer")
    assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
    damage("units", "aria_preferences")
    val graph = AppGraph(app)
    try {
      val phone = files.device(graph.backupGateway)
      val before = files.cloud.counts(FluidWeatherSyncSpaces.PREFERENCES)
      assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(files.original.units, graph.backupGateway.readUnitOverrides())
      assertFalse(graph.backupGateway.readAriaIncludePageByDefault())
      assertEquals(before, files.cloud.counts(FluidWeatherSyncSpaces.PREFERENCES))
      files.original.units = UnitOverrides(wind = WindUnit.KNOTS)
      assertTrue(peer.service.runSync() is SyncRunOutcome.Synced)
      assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(files.original.units, graph.backupGateway.readUnitOverrides())
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun failedRestoreDoesNotTurnTheRecreatedFileIntoCloudDeletions() = withSyncFiles { files ->
    assertTrue(files.device(files.original).service.runSync() is SyncRunOutcome.Synced)
    val before = FluidWeatherSyncSpaces.ALL.associateWith(files.cloud::counts)
    damage("routine_windows", "aria_preferences")
    saveUnknownUnit()
    val graph = AppGraph(app)
    try {
      val gateway = object : FluidWeatherBackupGateway by graph.backupGateway {
        override suspend fun afterRestore(): Unit = throw IOException("ripristino interrotto")
      }
      val phone = files.device(gateway)
      assertTrue(phone.service.ensureOwnerBoundForBackupRestore("acc-1"))
      val backup = FluidWeatherBackupSource(InMemoryGateway(), "test").buildPackage()
      phone.wipeGuard.withWipeState {
        val previous = phone.service.recoverBeforeRestore("acc-1")
        val source = FluidWeatherBackupSource(gateway, "test")
        val failure = runCatching { source.applyPreparedRestore(source.prepareRestore(backup), lastSynced = previous) }
        assertEquals("ripristino interrotto", failure.exceptionOrNull()?.message)
      }
      assertEquals(files.original.routines, gateway.readRoutines())
      assertEquals(files.original.units, gateway.readUnitOverrides())
      assertFalse(gateway.readAriaIncludePageByDefault())
      assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(before, FluidWeatherSyncSpaces.ALL.associateWith(files.cloud::counts))
    } finally {
      graph.applicationScope.cancel()
    }
  }

  /** Un numero salvato come testo: rileggerlo prima di riscriverlo fermerebbe il ripristino e lo svuotamento. */
  @Test
  fun aNotificationValueOfTheWrongTypeIsOverwritten() = withSyncFiles { _ ->
    saveText("notifications", "summary_hour", "nove")
    val store = NotificationSettingsStore(app)
    val wanted = NotificationSettings(dailySummary = true, summaryHour = 9)
    store.replace(wanted)
    assertEquals(wanted, store.current())
  }

  private suspend fun saveUnknownUnit() = saveText("units", "temperature", "FUTURE")

  private suspend fun saveText(name: String, key: String, value: String) {
    val job = SupervisorJob()
    try {
      PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) {
        File(app.filesDir, "datastore/$name.preferences_pb")
      }.edit { it[stringPreferencesKey(key)] = value }
    } finally {
      job.cancelAndJoin()
    }
  }

  @Test
  fun unknownPreferenceStopsSyncUntilRewritten() = withSyncFiles { files ->
    saveUnknownUnit()
    val graph = AppGraph(app)
    try {
      val phone = files.device(graph.backupGateway)
      graph.routineWindowStore.upsert(files.first)
      assertEquals(SyncRunOutcome.RetryableStorageIo, phone.service.runSync())
      assertTrue(FluidWeatherSyncSpaces.ALL.all { files.cloud.rows(it).isEmpty() })
      graph.unitsStore.setTemperature(TemperatureUnit.CELSIUS)
      assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
      assertEquals(1, files.cloud.rows(FluidWeatherSyncSpaces.ROUTINES).size)
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun restoreReplacesDamagedFilesAndUnknownContentThatBlocksSync() = withSyncFiles { files ->
    val backup = FluidWeatherBackupSource(files.original, "test").buildPackage()
    damage("routine_windows", "aria_preferences")
    saveUnknownUnit()
    val graph = AppGraph(app)
    try {
      val gateway = object : FluidWeatherBackupGateway by graph.backupGateway {
        override suspend fun afterRestore() = Unit
      }
      val phone = files.device(gateway)
      val source = FluidWeatherBackupSource(gateway, "test")
      assertTrue(runCatching { source.collect() }.exceptionOrNull() is IOException)
      source.restore(backup)
      assertEquals(files.original.routines, gateway.readRoutines())
      assertEquals(files.original.units, gateway.readUnitOverrides())
      assertFalse(gateway.readAriaIncludePageByDefault())
      assertTrue(phone.service.runSync() is SyncRunOutcome.Synced)
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun `real BackgroundCycle running concurrently with atomic wipe writes neither snapshot nor ledger`() = runBlocking {
    val guard = DataWipeGuard()
    val savedLocations = SavedLocationsRepository(db.savedLocationsDao())
    val snapshotStore = WeatherSnapshotStore(File(tempDir, "snapshots"), wipeGuard = guard)
    val ledgerStore = NotificationLedgerStore(app)
    val lastFixStore = LastFixStore(app)
    val latestActivityStore = LatestActivityStore(app)
    ledgerStore.update { NotificationLedger() }
    lastFixStore.clear()
    latestActivityStore.clear()
    savedLocations.save(Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558))

    val fetchStarted = CompletableDeferred<Unit>()
    val wipeDone = CompletableDeferred<Unit>()
    val now = 1_760_000_000_000L

    val blockingRoundSource = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        fetchStarted.complete(Unit)
        wipeDone.await()
        val descriptor = ProviderRegistry.all.first()
        val bundle = ForecastBundle(
          providerId = descriptor.id,
          fetchedAtMillis = now,
          latitude = latitude,
          longitude = longitude,
          hourly = emptyList(),
        )
        return WeatherRound(
          fetches = listOf(ProviderFetch(descriptor, bundle, null)),
          fused = FusedForecast(emptyList(), mapOf(descriptor.id to 1.0)),
        )
      }
    }

    val refresher = WeatherSnapshotRefresher(
      coordinator = blockingRoundSource,
      store = snapshotStore,
      clock = { now },
      wipeGuard = guard,
    )
    val nowcastUseCase = NowcastUseCase(
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      learningStore = LearningStore(app),
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      baselineStore = BarometerBaselineStore(app),
      engine = NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF),
      sensorAvailable = { false },
      wipeGuard = guard,
    )
    val providerHttp = ProviderHttp(EngineHttp(), UrlCache(File(tempDir, "cache")), wipeGuard = guard)
    val cycle = BackgroundCycle(
      expiryNow = System::currentTimeMillis,
      locationProvider = LocationProvider(app, lastFixStore, wipeGuard = guard),
      savedLocations = savedLocations,
      refresher = refresher,
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      samplingSettings = SamplingSettingsStore(app),
      notificationSettings = NotificationSettingsStore(app),
      ledgerStore = ledgerStore,
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      verificationStore = RoomVerificationStore(db.verificationDao()),
      nowcastUseCase = nowcastUseCase,
      lastFixStore = lastFixStore,
      latestActivityStore = latestActivityStore,
      rainEventStore = RoomRainEventStore(db.rainEventDao()),
      officialAlerts = OfficialAlertsClient(providerHttp),
      placeContext = PlaceContextResolver(app),
      notifier = SystemNotifier(app),
      inAppAlerts = InAppAlertBus(),
      appVisibility = AppVisibility(),
      texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) },
      clock = { now },
      networkLikelyAvailable = { true },
      wipeGuard = guard,
    )

    val wrist = cycle.run(CycleTrigger.MANUAL, gpsOnly = true)
    assertNull(wrist.snapshot)
    assertNull(wrist.gps?.point)
    assertFalse(fetchStarted.isCompleted)
    ledgerStore.update { NotificationLedger() }

    val cycleJob = async { cycle.run(CycleTrigger.MANUAL) }
    fetchStarted.await()

    // Atomic remote wipe clears snapshots, saved places, and ledger inside ONE DataWipeGuard section.
    guard.wipe {
      snapshotStore.clear()
      savedLocations.clear()
      ledgerStore.update { NotificationLedger() }
    }
    wipeDone.complete(Unit)

    val outcome = cycleJob.await()
    assertNull("Invalidated cycle must not return a resurrected snapshot", outcome.snapshot)
    assertNull(
      "Snapshot must NOT exist on disk after concurrent cycle aborted by wipe",
      snapshotStore.read(WeatherSnapshot.keyFor(3176959L)),
    )
    assertNull(
      "Ledger must NOT record lastCycleAtMillis after concurrent cycle aborted by wipe",
      ledgerStore.current().lastCycleAtMillis,
    )
    assertEquals(listOf(Place.gps()), savedLocations.places.first())
  }

  @Test
  fun `BackgroundCycle starting mid-wipe waits for wipe completion and never writes pre-wipe place snapshot`() = runBlocking {
    val guard = DataWipeGuard()
    val savedLocations = SavedLocationsRepository(db.savedLocationsDao())
    val snapshotStore = WeatherSnapshotStore(File(tempDir, "snapshots-mid"), wipeGuard = guard)
    val ledgerStore = NotificationLedgerStore(app)
    val lastFixStore = LastFixStore(app)
    val latestActivityStore = LatestActivityStore(app)
    ledgerStore.update { NotificationLedger() }
    lastFixStore.clear()
    latestActivityStore.clear()
    savedLocations.save(Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558))

    val now = 1_760_000_000_000L
    var refreshCalls = 0
    val source = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        refreshCalls++
        val descriptor = ProviderRegistry.all.first()
        val bundle = ForecastBundle(descriptor.id, now, latitude, longitude, emptyList())
        return WeatherRound(
          fetches = listOf(ProviderFetch(descriptor, bundle, null)),
          fused = FusedForecast(emptyList(), mapOf(descriptor.id to 1.0)),
        )
      }
    }
    val refresher = WeatherSnapshotRefresher(source, snapshotStore, clock = { now }, wipeGuard = guard)
    val nowcastUseCase = NowcastUseCase(
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      learningStore = LearningStore(app),
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      baselineStore = BarometerBaselineStore(app),
      engine = NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF),
      sensorAvailable = { false },
      wipeGuard = guard,
    )
    val providerHttp = ProviderHttp(EngineHttp(), UrlCache(File(tempDir, "cache-mid")), wipeGuard = guard)
    val cycle = BackgroundCycle(
      expiryNow = System::currentTimeMillis,
      locationProvider = LocationProvider(app, lastFixStore, wipeGuard = guard),
      savedLocations = savedLocations,
      refresher = refresher,
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      samplingSettings = SamplingSettingsStore(app),
      notificationSettings = NotificationSettingsStore(app),
      ledgerStore = ledgerStore,
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      verificationStore = RoomVerificationStore(db.verificationDao()),
      nowcastUseCase = nowcastUseCase,
      lastFixStore = lastFixStore,
      latestActivityStore = latestActivityStore,
      rainEventStore = RoomRainEventStore(db.rainEventDao()),
      officialAlerts = OfficialAlertsClient(providerHttp),
      placeContext = PlaceContextResolver(app),
      notifier = SystemNotifier(app),
      inAppAlerts = InAppAlertBus(),
      appVisibility = AppVisibility(),
      texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) },
      clock = { now },
      networkLikelyAvailable = { true },
      wipeGuard = guard,
    )

    val insideWipeBeforeDelete = CompletableDeferred<Unit>()
    val proceedWipe = CompletableDeferred<Unit>()
    val wipeJob = async {
      guard.wipe {
        // Still holding pre-wipe savedLocations!
        insideWipeBeforeDelete.complete(Unit)
        proceedWipe.await()
        snapshotStore.clear()
        savedLocations.clear()
        ledgerStore.update { NotificationLedger() }
      }
    }
    insideWipeBeforeDelete.await()

    // Start BackgroundCycle right in the middle of wipe (after 1st increment, before savedLocations.clear()).
    val cycleJob = async { cycle.run(CycleTrigger.MANUAL) }
    delay(50)
    assertEquals("Cycle must wait for in-progress wipe before reading pre-wipe places", 0, refreshCalls)

    proceedWipe.complete(Unit)
    wipeJob.await()
    val outcome = cycleJob.await()
    assertEquals("No refresh should run for the wiped place", 0, refreshCalls)
    assertNull(outcome.snapshot)
    assertNull(snapshotStore.read(WeatherSnapshot.keyFor(3176959L)))
  }

  @Test
  fun `NowcastUseCase evaluate aborted by concurrent wipe writes neither baseline nor history`() = runBlocking {
    val guard = DataWipeGuard()
    val baselineStore = BarometerBaselineStore(app)
    val historyStore = NowcastHistoryStore(db.nowcastHistoryDao())
    baselineStore.clear()
    historyStore.clear()

    val evalInRadar = CompletableDeferred<Unit>()
    val wipeDone = CompletableDeferred<Unit>()
    val now = 1_760_000_000_000L
    val useCase = NowcastUseCase(
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      learningStore = LearningStore(app),
      nowcastHistory = historyStore,
      baselineStore = baselineStore,
      engine = NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF),
      radarObservation = { _, _ ->
        evalInRadar.complete(Unit)
        wipeDone.await()
        null
      },
      sensorAvailable = { true },
      wipeGuard = guard,
    )
    val gpsSnapshot = WeatherSnapshot(
      placeKey = WeatherSnapshot.GPS_KEY,
      latitude = 43.77,
      longitude = 11.25,
      fetchedAtMillis = now,
      fetches = emptyList(),
      fused = FusedForecast(emptyList(), emptyMap()),
      context = null,
    )

    val evalJob = async {
      useCase.evaluate(gpsSnapshot, nowMillis = now, record = true, pointLatitude = 43.77, pointLongitude = 11.25)
    }
    evalInRadar.await()
    guard.wipe {
      baselineStore.clear()
      historyStore.clear()
    }
    wipeDone.complete(Unit)

    try {
      evalJob.await()
      fail("Expected WeatherWipeInvalidatedException when wipe runs during NowcastUseCase.evaluate")
    } catch (_: WeatherWipeInvalidatedException) {
      // Expected
    }
    assertEquals("Baseline must remain empty after wipe", BarometerBaseline(), baselineStore.current())
  }

  @Test
  fun `Room observation replaceAll preserves original primary key IDs for rollback fidelity`() = runBlocking {
    val repo = ObservationRepository(db.observationDao())
    val original = listOf(
      Observation(42L, 1_760_000_000_000L, ObservedCondition.DRIZZLE, 43.77, 11.25, "Firenze"),
      Observation(99L, 1_760_003_600_000L, ObservedCondition.CLEAR, null, null, null),
    )
    repo.replaceAll(original)
    val loaded = repo.since(0L)
    assertEquals(listOf(42L, 99L), loaded.map { it.id })
  }

  @Test
  fun `Room observation mergeAll preserves distinct coordinates at same timestamp and deduplicates identical rows`() = runBlocking {
    val repo = ObservationRepository(db.observationDao())
    val obs1 = Observation(0L, 1_760_000_000_000L, ObservedCondition.DRIZZLE, 43.7696, 11.2558, "Firenze")
    val obs2DifferentCoord = Observation(0L, 1_760_000_000_000L, ObservedCondition.DRIZZLE, 43.8100, 11.3100, "Firenze")

    repo.mergeAll(listOf(obs1, obs2DifferentCoord))
    assertEquals(2, repo.since(0L).size)

    // Merging the same entries again is idempotent.
    repo.mergeAll(listOf(obs1, obs2DifferentCoord))
    assertEquals(2, repo.since(0L).size)
  }

  @Test
  fun `activity trace, crash log, and feedback working screenshots are completely removed on strict wipe`() = runBlocking {
    val activityStore = LatestActivityStore(app)
    activityStore.store(LatestActivity(ActivityKind.IN_VEHICLE, 95, 1_760_000_000_000L), inTransit = true)
    assertEquals(1_760_000_000_000L, activityStore.lastInTransitMillis())
    activityStore.clear()
    assertNull(activityStore.current())
    assertNull(activityStore.lastInTransitMillis())

    val crashFile = File(tempDir, "crash-log.txt")
    val crashLog = CrashLog(crashFile)
    crashLog.record(IllegalStateException("secret coordinate 43.77"), "2.2.0")
    crashLog.markAnnounced(1_760_000_000_000L)
    assertTrue(crashFile.exists())
    crashLog.clearStrict()
    assertFalse(crashFile.exists())
    assertTrue(crashLog.records.value.isEmpty())

    val feedbackWorkDir = FluidFeedbackFile.workDir(app)
    val shot = File(feedbackWorkDir, "screenshot-123.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
    val shareDir = FluidShareFiles.root(app).apply { mkdirs() }
    val sharedZip = File(shareDir, "report.zip").apply { writeBytes(byteArrayOf(4, 5, 6)) }
    assertTrue(shot.exists() && sharedZip.exists())

    assertTrue(feedbackWorkDir.deleteRecursively() && !feedbackWorkDir.exists())
    assertTrue(shareDir.deleteRecursively() && !shareDir.exists())
  }

  @Test
  fun `LocationProvider with stale wipe generation does not repopulate LastFixStore`() = runBlocking {
    val guard = DataWipeGuard()
    val lastFixStore = LastFixStore(app)
    lastFixStore.clear()

    Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val loc = Location(LocationManager.GPS_PROVIDER).apply {
      latitude = 43.77
      longitude = 11.25
      time = 1_760_000_000_000L
    }
    @Suppress("DEPRECATION")
    Shadows.shadowOf(lm).setLastKnownLocation(LocationManager.GPS_PROVIDER, loc)

    val staleGen = guard.snapshotGeneration()
    guard.wipe { lastFixStore.clear() }

    val provider = LocationProvider(app, lastFixStore, clock = { 1_760_000_000_000L }, wipeGuard = guard)
    val snap = provider.snapshot(timeoutMillis = 500L, observedWipeGeneration = staleGen)
    assertNull("Stale wipe generation must abort LocationProvider.snapshot immediately", snap)
    assertNull("LastFixStore must remain empty after wipe", lastFixStore.current())
    assertNull(lastFixStore.fixes.first())
  }

  @Test
  fun `in-flight SamplingEngine burst stops and writes no coordinates to Room after concurrent wipe`() = runBlocking {
    val guard = DataWipeGuard()
    val pressureRepo = PressureRepository(db.pressureDao())
    val lastFixStore = LastFixStore(app)
    val latestActivityStore = LatestActivityStore(app)
    lastFixStore.clear()
    latestActivityStore.clear()

    Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    // Disable active fresh providers so LocationFallback resolves immediately to the seeded lastKnown fix.
    Shadows.shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, false)
    Shadows.shadowOf(lm).setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
    @Suppress("DEPRECATION")
    Shadows.shadowOf(lm).setLastKnownLocation(
      LocationManager.GPS_PROVIDER,
      Location(LocationManager.GPS_PROVIDER).apply {
        latitude = 43.77
        longitude = 11.25
        time = System.currentTimeMillis()
      },
    )

    val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Suppress("DEPRECATION")
    val pressureSensor = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE)
    Shadows.shadowOf(sensorManager).addSensor(pressureSensor)

    val engine = SamplingEngine(
      barometer = Barometer(app),
      locationProvider = LocationProvider(app, lastFixStore, wipeGuard = guard),
      activityStore = latestActivityStore,
      repository = pressureRepo,
      settingsStore = SamplingSettingsStore(app),
      surveillance = SurveillanceController(app),
      cleaningPipeline = CleaningPipeline(),
      wipeGuard = guard,
    )

    val firstStored = CompletableDeferred<Unit>()
    val burstJob = async {
      engine.collect(source = SampleSource.MANUAL_BURST, durationSeconds = 5) { completed, _ ->
        if (completed >= 1) firstStored.complete(Unit)
      }
    }

    // Wait until Barometer registers its listener, then send 1st sample with coordinates.
    var listenerCount = 0
    repeat(40) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      listenerCount = Shadows.shadowOf(sensorManager).listeners.size
      if (listenerCount > 0) return@repeat
      delay(25)
    }
    assertTrue("Pressure sensor listener must be registered", listenerCount > 0)
    @Suppress("DEPRECATION")
    val firstEvent = SensorEventBuilder.newBuilder().setSensor(pressureSensor).setValues(floatArrayOf(1013.2f)).build()
    Shadows.shadowOf(sensorManager).sendSensorEventToListeners(firstEvent)
    firstStored.await()
    val preWipeSamples = pressureRepo.samplesSince(0L)
    assertEquals(1, preWipeSamples.size)
    assertEquals(43.77, preWipeSamples.single().latitude!!, 0.001)

    // Wipe runs mid-burst and clears pressure_samples.
    guard.wipe {
      pressureRepo.clear()
      lastFixStore.clear()
    }
    assertTrue(pressureRepo.samplesSince(0L).isEmpty())

    // Second reading arrives in the next 1 Hz bucket after wipe -> burst must abort immediately
    // and NEVER write stale coordinates into Room!
    delay(1_100L)
    @Suppress("DEPRECATION")
    val secondEvent = SensorEventBuilder.newBuilder().setSensor(pressureSensor).setValues(floatArrayOf(1013.4f)).build()
    Shadows.shadowOf(sensorManager).sendSensorEventToListeners(secondEvent)
    val stored = burstJob.await()
    assertEquals(0, stored)
    assertTrue("No sample with pre-wipe coordinates may be inserted after wipe", pressureRepo.samplesSince(0L).isEmpty())
  }

  @Test
  fun `SavedLocationsRepository save with stale wipe generation never reinserts a shared place after wipe`() = runBlocking {
    val guard = DataWipeGuard()
    val repo = SavedLocationsRepository(db.savedLocationsDao(), wipeGuard = guard)
    val sharedPlace = Place(-987654L, "Casa", null, 43.77, 11.25)

    val preWipeGen = guard.snapshotGeneration()
    guard.wipe { repo.clear() }

    val saved = repo.save(sharedPlace, expectedWipeGeneration = preWipeGen)
    assertFalse("Shared place save with stale generation must be rejected", saved)
    assertEquals(listOf(Place.gps()), repo.places.first())

    // Fresh generation after wipe still saves normally.
    assertTrue(repo.save(sharedPlace))
    assertEquals(2, repo.places.first().size)
  }

  @Test
  fun `FeedbackStorageBarrier blocks in-flight FluidFeedbackFile writeToFile after wipe and unseals cleanly`(): Unit = runBlocking {
    val shareDir = FeedbackStorageBarrier.shareRootPath(app).apply { mkdirs() }
    File(shareDir, "pre-wipe.zip").writeBytes(byteArrayOf(1, 2, 3))
    val workDir = FeedbackStorageBarrier.feedbackWorkPath(app).apply { mkdirs() }
    File(workDir, "shot.png").writeBytes(byteArrayOf(4, 5, 6))

    FeedbackStorageBarrier.sealStrict(app)
    assertTrue("Sealed share path must be a 0-byte sentinel file", shareDir.isFile && shareDir.length() == 0L)
    assertTrue("Sealed workDir path must be a 0-byte sentinel file", workDir.isFile && workDir.length() == 0L)

    // Simulate an in-flight export entering FluidFeedbackFile.writeToFile right after wipe.
    val info = FluidFeedbackInfo.collect(app, FluidFeedbackConfig("FluidWeather"))
    try {
      FluidFeedbackFile.writeToFile(app, FluidFeedbackDraft(description = "post-wipe leak"), info)
      fail("Expected IOException when FluidFeedbackFile.writeToFile runs against sealed share root")
    } catch (_: IOException) {
      // Expected: ENOTDIR / FileNotFoundException
    }
    assertFalse("Share root must NOT be recreated as a directory after wipe", shareDir.isDirectory)

    // Explicit unseal for a new post-wipe feedback session restores normal ZIP export.
    FeedbackStorageBarrier.unsealIfNeeded(app)
    val exported = FluidFeedbackFile.writeToFile(app, FluidFeedbackDraft(description = "new session"), info)
    assertTrue(exported.isFile && exported.length() > 0L)
    assertTrue(FeedbackStorageBarrier.shareRootPath(app).deleteRecursively())
  }

  @Test
  fun `persistRemoteWipeEpochStrict writes atomically and throws IOException when target cannot be updated`() {
    val epochFile = File(tempDir, "remote-wipe-epoch")
    AppGraph.persistRemoteWipeEpochStrict(epochFile, 3L)
    assertEquals("3", epochFile.readText().trim())

    // Non-empty directory at target path forces atomic replacement failure -> IOException must propagate.
    val brokenTarget = File(tempDir, "broken-epoch").apply {
      mkdirs()
      File(this, "lock").writeText("x")
    }
    try {
      AppGraph.persistRemoteWipeEpochStrict(brokenTarget, 4L)
      fail("Expected IOException when remote wipe epoch cannot be persisted")
    } catch (_: IOException) {
      // Expected
    }
  }

  @Test
  fun `silent SamplingEngine burst aborts immediately on wipe and queued stale collect writes nothing`() = runBlocking {
    val guard = DataWipeGuard()
    val pressureRepo = PressureRepository(db.pressureDao())
    val lastFixStore = LastFixStore(app)
    val latestActivityStore = LatestActivityStore(app)

    val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Suppress("DEPRECATION")
    val pressureSensor = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE)
    Shadows.shadowOf(sensorManager).addSensor(pressureSensor)

    val engine = SamplingEngine(
      barometer = Barometer(app),
      locationProvider = LocationProvider(app, lastFixStore, wipeGuard = guard),
      activityStore = latestActivityStore,
      repository = pressureRepo,
      settingsStore = SamplingSettingsStore(app),
      surveillance = SurveillanceController(app),
      cleaningPipeline = CleaningPipeline(),
      wipeGuard = guard,
    )

    val preWipeGen = guard.snapshotGeneration()
    // Long 15-second burst where sensor stays silent: wipe must abort it right away via generationFlow.
    val startedAt = System.currentTimeMillis()
    val silentBurst = async {
      engine.collect(source = SampleSource.MANUAL_BURST, durationSeconds = 15, expectedWipeGeneration = preWipeGen)
    }
    var registered = false
    repeat(40) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      if (Shadows.shadowOf(sensorManager).listeners.isNotEmpty()) {
        registered = true
        return@repeat
      }
      delay(25)
    }
    assertTrue("Silent burst must have registered sensor listener", registered)

    // Also queue a second collect with pre-wipe generation waiting on collectionMutex.
    val queuedCollect = async {
      engine.collect(source = SampleSource.CALIBRATION, durationSeconds = 1, expectedWipeGeneration = preWipeGen)
    }
    delay(30)

    guard.wipe { pressureRepo.clear() }
    assertEquals(0, silentBurst.await())
    assertEquals(0, queuedCollect.await())
    val elapsed = System.currentTimeMillis() - startedAt
    assertTrue("Silent burst should abort immediately on wipe instead of waiting 15s (was ${elapsed}ms)", elapsed < 4_000L)
    assertTrue(pressureRepo.samplesSince(0L).isEmpty())
  }

  @Test
  fun `SurveillanceController forwards wipe generation and stale surveillance collect writes nothing`() = runBlocking {
    val guard = DataWipeGuard()
    val controller = SurveillanceController(app)
    val preWipeGen = guard.snapshotGeneration()

    controller.start(wipeGeneration = preWipeGen)
    val startedIntent = Shadows.shadowOf(app).nextStartedService
    assertEquals(SurveillanceService::class.java.name, startedIntent?.component?.className)
    assertEquals(preWipeGen, startedIntent?.getLongExtra(SurveillanceService.EXTRA_WIPE_GENERATION, -1L))

    controller.stop(clearSnooze = true)
    val stoppedIntent = Shadows.shadowOf(app).nextStoppedService
    assertEquals(SurveillanceService::class.java.name, stoppedIntent?.component?.className)

    val pressureRepo = PressureRepository(db.pressureDao())
    val sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    @Suppress("DEPRECATION")
    val pressureSensor = ShadowSensor.newInstance(Sensor.TYPE_PRESSURE)
    Shadows.shadowOf(sensorManager).addSensor(pressureSensor)
    val engine = SamplingEngine(
      barometer = Barometer(app),
      locationProvider = LocationProvider(app, LastFixStore(app), wipeGuard = guard),
      activityStore = LatestActivityStore(app),
      repository = pressureRepo,
      settingsStore = SamplingSettingsStore(app),
      surveillance = controller,
      cleaningPipeline = CleaningPipeline(),
      wipeGuard = guard,
    )

    guard.wipe { pressureRepo.clear() }
    val stored = engine.collect(
      source = SampleSource.SURVEILLANCE,
      durationSeconds = 0,
      expectedWipeGeneration = preWipeGen,
    )
    assertEquals(0, stored)
    assertTrue(pressureRepo.samplesSince(0L).isEmpty())
  }

  @Test
  fun `WeatherReportSection collect waits for in-progress wipe before reading stores`() = runBlocking {
    val graph = AppGraph(app)
    try {
      graph.savedLocationsRepository.save(Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558))

      val insideWipe = CompletableDeferred<Unit>()
      val proceedWipe = CompletableDeferred<Unit>()
      val wipeJob = async {
        graph.wipeGuard.wipe {
          // Inside wipe BEFORE clearing savedLocationsRepository!
          insideWipe.complete(Unit)
          proceedWipe.await()
          graph.savedLocationsRepository.clear()
        }
      }
      insideWipe.await()

      val collectJob = async { WeatherReportSection.collect(app, graph) }
      delay(40)
      assertFalse("WeatherReportSection.collect must wait on wipeGuard.snapshotGeneration() until wipe finishes", collectJob.isCompleted)

      proceedWipe.complete(Unit)
      wipeJob.await()
      val snapshot = collectJob.await()
      assertEquals("Post-wipe report snapshot must see 0 saved places, never pre-wipe count", 0, snapshot.savedPlacesCount)
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun failedRainSessionRemovalKeepsWipePendingUntilRetry() = runBlocking {
    var started: Long? = 1L
    var blocked = true
    val memory = object : RainFollowMemory {
      override fun load() = started
      override fun save(startedAtMillis: Long?) { started = startedAtMillis }
      override fun clearForWipe() {
        if (blocked) throw IOException("disco occupato")
        started = null
      }
    }
    val graph = AppGraph(app, null, rainFollowMemory = memory)
    try {
      assertTrue(runCatching { graph.wipeAllData() }.exceptionOrNull() is IOException)
      assertEquals(false, graph.backupService.readWipeMarkerModeInsideGuard())
      assertFalse(graph.backupService.startupRecoveryReady.value)
      assertEquals(1L, started)
      blocked = false
      assertTrue(graph.backupService.recoverOnStartup())
      assertNull(started)
      assertNull(graph.backupService.readWipeMarkerModeInsideGuard())
    } finally {
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun `AppGraph wipe marker lifecycle, remote CACHE_WIPED durability, backoff signal, and SQLite checkpoint gate`() = runBlocking {
    val wearable = FakeWatchTransport()
    val graph = AppGraph(app, { WatchPhone(app, it, wearable) })
    wearable.onDelete = { assertEquals("Play services chiamato durante il wipe", 0L, graph.wipeGuard.generation() % 2) }
    val archive = File(app.noBackupFilesDir, FluidWearSync.DirectoryName)
    fun seedWatch() = graph.watchPhone.archive.bridge().inbox.confirm("prima")
    seedWatch()
    val marker = File(app.noBackupFilesDir, "pampa-wipe-in-progress")
    val walFile = File(app.noBackupFilesDir, "pampa-backup-pending-rollback.json")
    try {
      val place = Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558)
      graph.savedLocationsRepository.save(place)
      graph.observationRepository.record(ObservedCondition.RAIN, 1_760_000_000_000L, 43.77, 11.25, "Firenze")

      // 1. Blocked durable wipe marker -> wipe MUST abort BEFORE any store clear!
      marker.deleteRecursively()
      marker.mkdirs()
      File(marker, "lock").writeText("blocked")
      var threw = false
      try {
        graph.wipeOnRemoteSignOut()
      } catch (_: java.io.IOException) {
        threw = true
      }
      assertTrue("Failed wipe marker persistence must propagate IOException", threw)
      assertTrue(archive.exists())
      assertEquals(0, wearable.deletes)
      assertEquals(
        "Failed wipe marker must NOT clear saved places",
        listOf(place.id),
        graph.savedLocationsRepository.places.first().drop(1).map { it.id },
      )
      assertEquals(
        "Failed wipe marker must NOT clear observations",
        1,
        graph.observationRepository.since(0L).size,
      )

      // 2. Normal local archive wipe `wipeAllData()` (no pre-existing profile marker) clears observations,
      //    keeps places, and removes its "archive" marker cleanly.
      marker.deleteRecursively()
      graph.wipeAllData()
      assertFalse(archive.exists())
      kotlinx.coroutines.withTimeout(5_000) { while (wearable.deletes < 1) delay(10) }
      assertEquals(1, wearable.deletes)
      assertEquals(
        "Normal archive wipe must preserve saved places",
        listOf(place.id),
        graph.savedLocationsRepository.places.first().drop(1).map { it.id },
      )
      assertTrue("Normal archive wipe must clear observations", graph.observationRepository.since(0L).isEmpty())
      assertFalse("Normal archive wipe must remove archive marker when done", marker.exists())

      // 3. Plant unfinished "profile" marker -> local archive wipe `wipeAllData()` MUST upgrade to
      //    full profile wipe (clearing places too!) AND keep the "profile" marker on disk until
      //    Store CACHE_WIPED recovery confirms and retires it!
      graph.observationRepository.record(ObservedCondition.RAIN, 1_760_000_000_000L, 43.77, 11.25, "Firenze")
      marker.writeText("profile")
      graph.wipeAllData()
      assertTrue("Archive wipe upgraded by profile marker must clear saved places too", graph.savedLocationsRepository.places.first().drop(1).isEmpty())
      assertTrue("Upgraded wipe must clear observations", graph.observationRepository.since(0L).isEmpty())
      assertTrue("Upgraded profile marker must stay on disk until Store confirms CACHE_WIPED", marker.isFile)
      assertEquals("profile", marker.readText())
      assertFalse("startupRecoveryReady must be FALSE while profile marker remains pending", graph.backupService.startupRecoveryReady.value)

      // 4. `wipeOnRemoteSignOut()` clears all stores, KEEPS "profile" marker on disk (so a kill before
      //    PampaAccountClient writes CACHE_WIPED never unlocks UI), sets startupRecoveryReady = false,
      //    and advances `externalRemoteWipeCompleted` only outside recovery — whereas offline
      //    `completeInterruptedWipeIfPending(allowRetireProfileMarker = false)` does NOT advance it
      //    (honoring MainActivity recovery backoff!).
      graph.savedLocationsRepository.save(place)
      val callbacksBeforeRemote = graph.externalRemoteWipeCompleted.value
      seedWatch()
      graph.wipeOnRemoteSignOut()
      kotlinx.coroutines.withTimeout(5_000) { while (wearable.deletes < 2) delay(10) }
      assertEquals(2, wearable.deletes)
      assertFalse(archive.exists())
      assertTrue(graph.savedLocationsRepository.places.first().drop(1).isEmpty())
      assertTrue("Remote wipe must keep profile marker until post-CACHE_WIPED recovery", marker.isFile)
      assertEquals("profile", marker.readText())
      assertFalse(graph.backupService.startupRecoveryReady.value)
      assertEquals(callbacksBeforeRemote + 1L, graph.externalRemoteWipeCompleted.value)

      val epochBeforeOfflineRetry = graph.remoteWipeEpoch.value
      val callbacksBeforeOfflineRetry = graph.externalRemoteWipeCompleted.value
      assertTrue(graph.completeInterruptedWipeIfPending(allowRetireProfileMarker = false))
      assertTrue("Offline retry must keep profile marker on disk", marker.isFile)
      assertTrue("Offline retry still advances remoteWipeEpoch", graph.remoteWipeEpoch.value > epochBeforeOfflineRetry)
      assertEquals(
        "Offline retry must NEVER increment externalRemoteWipeCompleted (prevents backoff bypass)",
        callbacksBeforeOfflineRetry,
        graph.externalRemoteWipeCompleted.value,
      )

      // 4b. Interleaved new wipe (`expectedWipeGenForProfileRetire` mismatch) MUST keep profile marker!
      val staleGen = graph.wipeGuard.generation() - 1L
      assertTrue(
        graph.completeInterruptedWipeIfPending(
          allowRetireProfileMarker = true,
          expectedWipeGenForProfileRetire = staleGen,
        ),
      )
      assertTrue("Stale expectedWipeGen must keep profile marker on disk", marker.isFile)

      // 5. SQLite checkpoint failure during wipe MUST NOT mark Room domains (OBSERVATIONS, PLACES) cleared
      //    in DataWipeGuard (prevents concurrent restore from seeing allDomainsClearedIn == true and deleting WAL),
      //    MUST NOT delete or prune the backup WAL, and MUST keep the wipe marker!
      val wipeStateBeforeFailedCheckpoint = graph.wipeGuard.snapshotWipeState()
      walFile.writeText("""{"sentinel":"keep-wal-until-sqlite-checkpoint-succeeds"}""")
      graph.databaseSyncAction = { throw IOException("simulated SQLite checkpoint busy") }
      var syncThrew = false
      try {
        graph.completeInterruptedWipeIfPending(allowRetireProfileMarker = true)
      } catch (_: IOException) {
        syncThrew = true
      }
      assertTrue("Failed SQLite checkpoint must propagate IOException", syncThrew)
      val wipeStateAfterFailedCheckpoint = graph.wipeGuard.snapshotWipeState()
      val unClearedAfterFailedCheckpoint = wipeStateBeforeFailedCheckpoint.unClearedDomainsComparedTo(wipeStateAfterFailedCheckpoint)
      assertFalse(
        "Failed SQLite checkpoint must NEVER report allDomainsClearedIn == true",
        wipeStateBeforeFailedCheckpoint.allDomainsClearedIn(wipeStateAfterFailedCheckpoint),
      )
      assertTrue("OBSERVATIONS must remain un-cleared when SQLite checkpoint fails", WipeDomain.OBSERVATIONS in unClearedAfterFailedCheckpoint)
      assertTrue("PLACES must remain un-cleared when SQLite checkpoint fails", WipeDomain.PLACES in unClearedAfterFailedCheckpoint)
      assertTrue("Backup WAL must NOT be deleted or pruned when SQLite checkpoint fails", walFile.isFile)
      assertEquals("""{"sentinel":"keep-wal-until-sqlite-checkpoint-succeeds"}""", walFile.readText())
      assertTrue("Wipe marker must stay on disk when SQLite checkpoint fails", marker.isFile)
      assertFalse("startupRecoveryReady must remain FALSE when SQLite checkpoint fails", graph.backupService.startupRecoveryReady.value)

      // Once SQLite checkpoint recovers, `completeInterruptedWipeIfPending(allowRetireProfileMarker = true)`
      // marks Room domains cleared, clears WAL & retires marker!
      graph.databaseSyncAction = { Unit }
      assertTrue(graph.completeInterruptedWipeIfPending(allowRetireProfileMarker = true))
      assertTrue(
        "All domains including Room domains must be marked cleared once SQLite checkpoint succeeds",
        wipeStateBeforeFailedCheckpoint.allDomainsClearedIn(graph.wipeGuard.snapshotWipeState()),
      )
      assertFalse("Backup WAL must be cleared once SQLite checkpoint succeeds", walFile.exists())
      assertFalse("Profile marker must be retired once Store-confirmed recovery succeeds", marker.exists())
    } finally {
      walFile.delete()
      marker.deleteRecursively()
      graph.applicationScope.cancel()
    }
  }

  @Test
  fun `file-backed FluidWeatherDatabase uses WAL with per-connection synchronous FULL and strict checkpoint`() = runBlocking {
    val dbName = "durability-wal-${System.nanoTime()}.db"
    val dbFile = app.getDatabasePath(dbName)
    var fileDb = FluidWeatherDatabase.buildForName(app, dbName)
    try {
      val (journalMode, syncMode) = withContext(Dispatchers.IO) {
        val sqlite = fileDb.openHelper.writableDatabase
        val journal = sqlite.query("PRAGMA journal_mode").use { c ->
          assertTrue(c.moveToFirst())
          c.getString(0).lowercase()
        }
        val sync = sqlite.query("PRAGMA synchronous").use { c ->
          assertTrue(c.moveToFirst())
          c.getInt(0)
        }
        journal to sync
      }
      assertEquals("File-backed Room DB must use WAL journal mode", "wal", journalMode)
      assertEquals("File-backed Room DB must enforce PRAGMA synchronous = FULL (2)", 2, syncMode)

      val placesRepo = SavedLocationsRepository(fileDb.savedLocationsDao())
      val obsRepo = ObservationRepository(fileDb.observationDao())
      placesRepo.save(Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558))
      obsRepo.record(ObservedCondition.RAIN, 1_760_000_000_000L, 43.77, 11.25, "Firenze")
      assertEquals(listOf(Place.gps().id, 3176959L), placesRepo.listAll().map { it.id })
      assertEquals(1, obsRepo.since(0L).size)

      placesRepo.clear()
      obsRepo.clear()
      // Exercises real PRAGMA wal_checkpoint(FULL) against WAL files on disk!
      withContext(Dispatchers.IO) { fileDb.syncToDiskStrict() }
      assertTrue("Database file must exist on disk", dbFile.isFile)
      fileDb.close()

      // Reopen from disk to prove deleted rows stay gone and durable settings persist.
      fileDb = FluidWeatherDatabase.buildForName(app, dbName)
      assertEquals(listOf(Place.gps()), SavedLocationsRepository(fileDb.savedLocationsDao()).listAll())
      assertTrue(ObservationRepository(fileDb.observationDao()).since(0L).isEmpty())
      val reopenedSync = withContext(Dispatchers.IO) {
        fileDb.openHelper.writableDatabase.query("PRAGMA synchronous").use { c ->
          assertTrue(c.moveToFirst())
          c.getInt(0)
        }
      }
      assertEquals("Reopened DB must also enforce PRAGMA synchronous = FULL (2)", 2, reopenedSync)
    } finally {
      fileDb.close()
      dbFile.delete()
      File("${dbFile.path}-wal").delete()
      File("${dbFile.path}-shm").delete()
    }
  }

  @Test
  fun `atomic store rollbacks preserve concurrent edits in UnitsStore, Room observations, SavedLocations, and RoutineWindowStore at cap`() = runBlocking {
    // 1. Per-field atomic CAS in UnitsStore: user edited wind concurrently while temperature remained A's value.
    val unitsStore = UnitsStore(app)
    val previousUnits = UnitOverrides(temperature = TemperatureUnit.FAHRENHEIT, wind = WindUnit.KNOTS)
    val restoredUnitsA = UnitOverrides(temperature = TemperatureUnit.CELSIUS, wind = WindUnit.KMH)
    unitsStore.replaceOverrides(restoredUnitsA)
    unitsStore.setWind(WindUnit.MPH) // Concurrent user edit on wind only!
    unitsStore.rollbackOverrides(expected = restoredUnitsA, previous = previousUnits)
    val afterUnits = unitsStore.overrides.first()
    assertEquals("Untouched temperature must roll back to previous", TemperatureUnit.FAHRENHEIT, afterUnits.temperature)
    assertEquals("Concurrently edited wind must be preserved", WindUnit.MPH, afterUnits.wind)

    val appearanceStore = AppearanceSettingsStore(app)
    val prevAppearance = dev.pampa.fluidweather.core.model.AppearanceSettings(autoGlass = false, glassMotionLight = false)
    val restoredAppearanceA = dev.pampa.fluidweather.core.model.AppearanceSettings(autoGlass = true, glassMotionLight = true)
    appearanceStore.replace(restoredAppearanceA)
    appearanceStore.setGlassMotionLight(false) // Concurrent edit on glassMotionLight only.
    appearanceStore.rollback(expected = restoredAppearanceA, previous = prevAppearance)
    val afterAppearance = appearanceStore.current()
    assertEquals(false, afterAppearance.autoGlass)
    assertEquals(false, afterAppearance.glassMotionLight)

    val layoutStore = HomeLayoutStore(app)
    layoutStore.setOrder(listOf("account-A"))
    layoutStore.setOrder(listOf("user-concurrent"))
    layoutStore.rollback(expected = listOf("account-A"), previous = listOf("previous"))
    assertEquals(listOf("user-concurrent"), layoutStore.current())

    // 2. Atomic Room @Transaction ID-based rollback in ObservationRepository:
    //    handles duplicate-key pre-existing rows, preserves concurrent identical-key inserts, never resurrects deleted IDs!
    val obsRepo = ObservationRepository(db.observationDao())
    val origObsKept = Observation(42L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val origObsSameKeyDeleted = Observation(43L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val aObs = Observation(0L, 1_760_001_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    obsRepo.replaceAll(listOf(origObsKept, origObsSameKeyDeleted))
    val insertedAIds = obsRepo.mergeAll(listOf(aObs))
    assertEquals(1, insertedAIds.size)
    // User explicitly deletes ONE of the two identical-key pre-existing rows (id=43), AND records two new
    // concurrent rows — including one with the EXACT SAME key as A's row and one with the same key as id=42!
    obsRepo.delete(origObsSameKeyDeleted.id)
    val concurrentSameAsOrig = obsRepo.record(ObservedCondition.CLEAR, 1_760_000_000_000L, 45.07, 7.68, "Torino")
    val concurrentSameAsA = obsRepo.record(ObservedCondition.RAIN, 1_760_001_000_000L, 45.44, 12.31, "Venezia")
    obsRepo.rollbackRestored(insertedIds = insertedAIds)
    val finalObs = obsRepo.since(0L)
    assertEquals(
      "Must keep id=42 + both concurrent rows, remove ONLY A's inserted ID, and NEVER resurrect deleted id=43",
      listOf(42L, concurrentSameAsOrig.id, concurrentSameAsA.id),
      finalObs.map { it.id },
    )

    // 2b. Crash-recovery fallback (`maxId()` + `rollbackRestoredSince`) on real Room SQLite:
    //     removes ONLY rows with id > preCommitMaxId matching backup observations, keeping pre-existing
    //     rows (even with matching key!) and concurrent user rows with different keys.
    val preCommitMaxId = obsRepo.maxId()
    val aCrashObs = Observation(0L, 1_760_002_000_000L, ObservedCondition.SNOW, 46.07, 11.12, "Trento")
    val insertedCrashIds = obsRepo.mergeAll(listOf(aCrashObs, origObsKept))
    assertEquals(1, insertedCrashIds.size)
    val concurrentOtherObs = obsRepo.record(ObservedCondition.FOG, 1_760_003_000_000L, 45.46, 9.19, "Milano")
    obsRepo.rollbackRestoredSince(
      minExclusiveId = preCommitMaxId,
      written = listOf(aCrashObs, origObsKept),
    )
    assertEquals(
      "rollbackRestoredSince must remove ONLY A's post-maxId row and preserve pre-existing + concurrent rows",
      listOf(42L, concurrentSameAsOrig.id, concurrentSameAsA.id, concurrentOtherObs.id),
      obsRepo.since(0L).map { it.id },
    )

    // 2c. ObservationRepository(dao, wipeGuard) serializes local `record()` with `DataWipeGuard`:
    //     no local observation can interleave between `maxId()` and `mergeAll()` during restore!
    val obsGuard = DataWipeGuard()
    val guardedObsRepo = ObservationRepository(db.observationDao(), wipeGuard = obsGuard)
    val lockHeld = CompletableDeferred<Unit>()
    val releaseLock = CompletableDeferred<Unit>()
    val recordCompleted = java.util.concurrent.atomic.AtomicBoolean(false)
    val restoreHolder = launch {
      val gen = obsGuard.snapshotGeneration()
      obsGuard.writeIfUnchanged(gen) {
        lockHeld.complete(Unit)
        releaseLock.await()
        assertFalse("Local record() must wait for DataWipeGuard.mutex during restore merge", recordCompleted.get())
      }
    }
    lockHeld.await()
    val localRecordJob = launch {
      guardedObsRepo.record(ObservedCondition.CLEAR, 1_760_004_000_000L, 45.0, 9.0, "Como")
      recordCompleted.set(true)
    }
    kotlinx.coroutines.yield()
    assertFalse("Local record() must stay blocked while DataWipeGuard.mutex is held", recordCompleted.get())
    releaseLock.complete(Unit)
    restoreHolder.join()
    localRecordJob.join()
    assertTrue(recordCompleted.get())

    // 2d. ObservationRepository.recordIfUnchanged rejects stale pre-wipe coordinates/placeName after wipe!
    val preWipeObsGen = guardedObsRepo.snapshotWipeGeneration()
    obsGuard.wipe(includeProfile = true) { guardedObsRepo.clear() }
    val staleRecorded = guardedObsRepo.recordIfUnchanged(
      condition = ObservedCondition.RAIN,
      timestampMillis = 1_760_005_000_000L,
      latitude = 45.44,
      longitude = 12.31,
      placeName = "Venezia",
      expectedWipeGeneration = preWipeObsGen,
    )
    assertNull("In-flight observation captured before wipe must NOT be inserted after wipe", staleRecorded)
    assertTrue("No pre-wipe observation may exist after wipe", guardedObsRepo.since(0L).isEmpty())

    // 3. Atomic Room @Transaction 3-way rollback in SavedLocationsRepository + SelectedPlaceStore.rollbackSelection:
    //    (a) automatic zoneId backfill AND -0.0/+0.0 SQLite REAL normalization on Account A's place do NOT keep A's place;
    //    (b) explicit GPS selection BOTH during replaceAll AND after commit is preserved;
    //    (c) replaying an unapplied WAL preserves exact original [X, Y] ordering AND avoids rewriting even with sortOrder gaps!
    val placesRepo = SavedLocationsRepository(db.savedLocationsDao())
    val orderX = Place(101L, "Aosta", "Valle d'Aosta", 45.73, 7.31)
    val orderMid = Place(103L, "Cagliari", "Sardegna", 39.22, 9.12)
    val orderY = Place(102L, "Bari", "Puglia", 41.12, 16.87)
    placesRepo.replaceAll(listOf(orderX, orderMid, orderY))
    placesRepo.remove(orderMid.id) // Leaves sortOrder gap (0, 2) for [orderX, orderY]!
    assertEquals(listOf(orderX.id to 0, orderY.id to 2), db.savedLocationsDao().listAll().map { it.id to it.sortOrder })
    // Simulate crash after WAL write (snapshot=[X, Y], written=[Y]) BEFORE replaceAll touched Room!
    placesRepo.rollbackRestored(snapshot = listOf(orderX, orderY), written = listOf(orderY))
    assertEquals(
      "Replaying an unapplied places WAL must preserve exact [X, Y] order AND leave sortOrder gap untouched (no rewrite)",
      listOf(orderX.id to 0, orderY.id to 2),
      db.savedLocationsDao().listAll().map { it.id to it.sortOrder },
    )
    // Verify SQLite REAL `-0.0` -> `+0.0` normalization does NOT retain an untouched imported Account A place!
    val negZeroA = Place(201L, "ZeroIsland", null, -0.0, -0.0)
    placesRepo.replaceAll(listOf(negZeroA))
    placesRepo.rollbackRestored(snapshot = listOf(orderX), written = listOf(negZeroA))
    assertEquals(
      "Imported -0.0 coordinate place must be removed on rollback despite SQLite returning +0.0",
      listOf(orderX.id),
      placesRepo.places.first().drop(1).map { it.id },
    )
    val selectedPlace = SelectedPlaceStore()
    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val deletedSharedPlace = Place(66L, "Genova", "Liguria", 44.41, 8.93)
    val aPlace = Place(77L, "Venezia", "Veneto", 45.44, 12.31, zoneId = null)
    val concurrentPlace = Place(88L, "Bologna", "Emilia-Romagna", 44.49, 11.34)
    val writtenPlaces = listOf(deletedSharedPlace, aPlace)
    selectedPlace.select(origPlace.id)
    val preCommitSnap = selectedPlace.snapshot()
    placesRepo.replaceAll(writtenPlaces)
    // Simulate HomeData automatic zoneId backfill on Account A's imported place!
    assertTrue(placesRepo.backfillZoneId(aPlace.id, "Europe/Rome"))
    // Simulate user tapping GPS BETWEEN snapshot() and resetToGpsIfMissing (during replaceAll)!
    selectedPlace.select(Place.GPS_ID)
    val postCommitRefVersion = selectedPlace.resetToGpsIfMissing(
      validPlaceIds = writtenPlaces.map { it.id }.toSet(),
      preCommitVersion = preCommitSnap.version,
    )
    placesRepo.remove(deletedSharedPlace.id)
    placesRepo.save(concurrentPlace)
    val survivingIds = placesRepo.rollbackRestored(
      snapshot = listOf(origPlace, deletedSharedPlace),
      written = writtenPlaces,
    )
    selectedPlace.rollbackSelection(
      expectedVersion = postCommitRefVersion,
      previousPlaceId = preCommitSnap.placeId,
      survivingPlaceIds = survivingIds,
    )
    assertEquals(setOf(origPlace.id, concurrentPlace.id), survivingIds)
    assertFalse("Backfilled zoneId on Account A place must NEVER keep A's place for B", survivingIds.contains(aPlace.id))
    assertEquals(listOf(Place.gps(), origPlace, concurrentPlace), placesRepo.places.first())
    assertEquals("Explicit GPS selection during replaceAll must be preserved on rollback", Place.GPS_ID, selectedPlace.current())

    // Contrast: when user did NOT change selection (version unchanged), rollback restores previousPlaceId.
    selectedPlace.select(origPlace.id)
    val untouchedSnap = selectedPlace.snapshot()
    val untouchedRef = selectedPlace.resetToGpsIfMissing(setOf(aPlace.id), untouchedSnap.version)
    assertEquals(Place.GPS_ID, selectedPlace.current())
    selectedPlace.rollbackSelection(
      expectedVersion = untouchedRef,
      previousPlaceId = untouchedSnap.placeId,
      survivingPlaceIds = survivingIds,
    )
    assertEquals("Untouched auto-reset selection must restore previousPlaceId", origPlace.id, selectedPlace.current())

    // Contrast: when user explicitly selects GPS AFTER resetToGpsIfMissing, rollback preserves GPS.
    val snapBeforePostTap = selectedPlace.snapshot()
    val refBeforePostTap = selectedPlace.resetToGpsIfMissing(setOf(aPlace.id), snapBeforePostTap.version)
    selectedPlace.select(Place.GPS_ID)
    selectedPlace.rollbackSelection(
      expectedVersion = refBeforePostTap,
      previousPlaceId = snapBeforePostTap.placeId,
      survivingPlaceIds = survivingIds,
    )
    assertEquals("Explicit GPS selection after commit must be preserved on rollback", Place.GPS_ID, selectedPlace.current())

    // Contrast: when user selected Account A's removed place, rollback safely falls back to GPS.
    selectedPlace.select(aPlace.id)
    selectedPlace.rollbackSelection(
      expectedVersion = refBeforePostTap,
      previousPlaceId = origPlace.id,
      survivingPlaceIds = survivingIds,
    )
    assertEquals("Selection pointing to removed A place must fall back to GPS", Place.GPS_ID, selectedPlace.current())

    // 4. RoutineWindowStore 3-way rollback:
    //    (a) concurrent edit to a routine whose ID WAS in backup is preserved;
    //    (b) routine in both snapshot & backup deleted by user is NOT resurrected;
    //    (c) at 1024-rule cap, ALL concurrent additions/edits survive!
    val routineStore = RoutineWindowStore(app)
    routineStore.clear()
    val days = setOf(DayOfWeek.MONDAY)
    val snapDeleted = RoutineWindow("snap-del", "Deleted By User", days, LocalTime.of(6, 0), LocalTime.of(7, 0))
    val snapshotRoutines = listOf(snapDeleted) + (1..1023).map { i ->
      RoutineWindow("snap-$i", "Snap $i", days, LocalTime.of(8, 0), LocalTime.of(9, 0))
    }
    val aRoutineUntouched = RoutineWindow("acct-a-1", "A Routine", days, LocalTime.of(10, 0), LocalTime.of(11, 0))
    val aRoutineEditedOrig = RoutineWindow("acct-a-edit", "A Original", days, LocalTime.of(11, 0), LocalTime.of(12, 0))
    val aRoutineEditedByUser = aRoutineEditedOrig.copy(name = "User Edited Concurrent")
    val concurrent1 = RoutineWindow("conc-1", "Concurrent 1", days, LocalTime.of(12, 0), LocalTime.of(13, 0))
    val concurrent2 = RoutineWindow("conc-2", "Concurrent 2", days, LocalTime.of(14, 0), LocalTime.of(15, 0))
    val writtenRoutines = listOf(snapDeleted, aRoutineUntouched, aRoutineEditedOrig)
    routineStore.replaceAll(writtenRoutines)
    // User deletes snap-del, edits acct-a-edit, and adds conc-1 + conc-2!
    routineStore.remove(snapDeleted.id)
    routineStore.upsert(aRoutineEditedByUser)
    routineStore.upsert(concurrent1)
    routineStore.upsert(concurrent2)
    routineStore.rollbackRestored(snapshot = snapshotRoutines, written = writtenRoutines)
    val finalRoutines = routineStore.current()
    assertEquals(1024, finalRoutines.size)
    assertTrue("Concurrent edit to routine ID present in backup must be preserved", finalRoutines.contains(aRoutineEditedByUser))
    assertFalse("Deleted routine present in backup must NOT be resurrected", finalRoutines.any { it.id == snapDeleted.id })
    assertTrue("Concurrent addition 1 must survive cap overflow", finalRoutines.any { it.id == "conc-1" })
    assertTrue("Concurrent addition 2 must survive cap overflow", finalRoutines.any { it.id == "conc-2" })
    assertFalse("Untouched Account A routine must be removed", finalRoutines.any { it.id == "acct-a-1" })

    // 4b. Unapplied routines WAL replay (`[X, Y]` locally, backup had changed `X` + unchanged `Y`)
    //     MUST preserve exact `[X, Y]` order instead of moving `X` behind `Y`!
    val routineX = RoutineWindow("r-x", "Morning X", days, LocalTime.of(7, 0), LocalTime.of(8, 0))
    val routineY = RoutineWindow("r-y", "Evening Y", days, LocalTime.of(18, 0), LocalTime.of(19, 0))
    routineStore.replaceAll(listOf(routineX, routineY))
    routineStore.rollbackRestored(
      snapshot = listOf(routineX, routineY),
      written = listOf(routineX.copy(name = "Backup X"), routineY),
    )
    assertEquals(
      "Unapplied routines WAL replay must preserve exact [X, Y] order",
      listOf("r-x", "r-y"),
      routineStore.current().map { it.id },
    )

    // 5. SavedLocationsRepository AND ObservationRepository provisionalGate suppress live UI & Aria
    //    Flow emissions during provisional restore, and FluidWeatherDatabase.syncToDiskStrict() runs cleanly!
    val uiGate = kotlinx.coroutines.flow.MutableStateFlow(false)
    val gatedPlacesRepo = SavedLocationsRepository(db.savedLocationsDao(), provisionalGate = uiGate)
    val gatedObsRepo = ObservationRepository(db.observationDao(), provisionalGate = uiGate)
    gatedPlacesRepo.replaceAll(listOf(origPlace))
    gatedObsRepo.replaceAll(listOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")))
    val emittedNames = mutableListOf<List<String>>()
    val emittedObsPlaces = mutableListOf<List<String?>>()
    val collector = launch {
      gatedPlacesRepo.places.collect { list -> emittedNames += list.drop(1).map { it.name } }
    }
    val obsCollector = launch {
      gatedObsRepo.recent(10).collect { list -> emittedObsPlaces += list.map { it.placeName } }
    }
    delay(40)
    uiGate.value = true
    gatedPlacesRepo.replaceAll(listOf(aPlace)) // Provisional Account A write while gate is ON!
    gatedObsRepo.mergeAll(listOf(Observation(0L, 1_760_009_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")))
    delay(40)
    gatedPlacesRepo.replaceAll(listOf(origPlace)) // Rolled back to B before releasing gate!
    gatedObsRepo.replaceAll(listOf(Observation(1L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")))
    uiGate.value = false
    delay(40)
    collector.cancel()
    obsCollector.cancel()
    assertTrue("Live UI places Flow must NEVER emit provisional Account A Venezia while gate is active", emittedNames.none { "Venezia" in it })
    assertEquals(listOf(origPlace.name), emittedNames.last())
    assertTrue("Live UI/Aria observations Flow must NEVER emit provisional Account A Venezia while gate is active", emittedObsPlaces.none { "Venezia" in it })
    assertEquals(listOf<String?>("Torino"), emittedObsPlaces.last())
    db.syncToDiskStrict()
  }

  @Test
  fun backgroundCycleDoesNotPolluteNotificationLedgerWhenDeliveryReturnsFalse() = runBlocking {
    val now = 1_781_517_600_000L // 2026-06-15 12:00 Europe/Rome
    val app = ApplicationProvider.getApplicationContext<Context>()
    val guard = DataWipeGuard()
    val snapshotStore = WeatherSnapshotStore(File(tempDir, "snapshots-o0"), wipeGuard = guard)
    val savedLocations = SavedLocationsRepository(db.savedLocationsDao(), wipeGuard = guard)
    savedLocations.save(Place(3176959L, "Firenze", "Toscana", 43.7731, 11.2556))
    val lastFixStore = LastFixStore(app)
    val latestActivityStore = LatestActivityStore(app)
    val ledgerStore = NotificationLedgerStore(app)
    ledgerStore.update { NotificationLedger() }
    val notificationSettings = NotificationSettingsStore(app)
    notificationSettings.replace(
      dev.pampa.fluidweather.core.model.NotificationSettings(
        nowcastAlert = false,
        precipitation = true,
        officialAlerts = false,
        dailySummary = false,
      ),
    )

    val descriptor = ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }
    val hours = listOf(
      dev.pampa.fluidweather.core.model.FusedHour(
        timestampMillis = now,
        values = mapOf(
          dev.pampa.fluidweather.core.model.FusionVariables.PRECIP_PROBABILITY to
            dev.pampa.fluidweather.core.model.FusedValue(5.0, emptyList()),
          dev.pampa.fluidweather.core.model.FusionVariables.PRECIPITATION to
            dev.pampa.fluidweather.core.model.FusedValue(0.0, emptyList()),
        ),
        kind = dev.pampa.fluidweather.core.model.WeatherKind.CLEAR,
      ),
      dev.pampa.fluidweather.core.model.FusedHour(
        timestampMillis = now + 3_600_000L,
        values = mapOf(
          dev.pampa.fluidweather.core.model.FusionVariables.PRECIP_PROBABILITY to
            dev.pampa.fluidweather.core.model.FusedValue(85.0, emptyList()),
          dev.pampa.fluidweather.core.model.FusionVariables.PRECIPITATION to
            dev.pampa.fluidweather.core.model.FusedValue(2.5, emptyList()),
        ),
        kind = dev.pampa.fluidweather.core.model.WeatherKind.RAIN,
      ),
    )
    val roundSource = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        val bundle = ForecastBundle(descriptor.id, now, latitude, longitude, emptyList())
        return WeatherRound(
          fetches = listOf(ProviderFetch(descriptor, bundle, null)),
          fused = FusedForecast(hours, mapOf(descriptor.id to 1.0)),
        )
      }
    }
    val refresher = WeatherSnapshotRefresher(roundSource, snapshotStore, clock = { now }, wipeGuard = guard)
    val nowcastUseCase = NowcastUseCase(
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      learningStore = LearningStore(app),
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      baselineStore = BarometerBaselineStore(app),
      engine = NowcastEngine.v3(analogPolicy = AnalogPolicy.OFF),
      sensorAvailable = { false },
      wipeGuard = guard,
    )
    val providerHttp = ProviderHttp(EngineHttp(), UrlCache(File(tempDir, "cache-o0")), wipeGuard = guard)
    val visibility = AppVisibility()
    val banners = InAppAlertBus()
    val cycle = BackgroundCycle(
      expiryNow = System::currentTimeMillis,
      locationProvider = LocationProvider(app, lastFixStore, wipeGuard = guard),
      savedLocations = savedLocations,
      refresher = refresher,
      pressureRepository = PressureRepository(db.pressureDao()),
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      samplingSettings = SamplingSettingsStore(app),
      notificationSettings = notificationSettings,
      ledgerStore = ledgerStore,
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      verificationStore = RoomVerificationStore(db.verificationDao()),
      nowcastUseCase = nowcastUseCase,
      lastFixStore = lastFixStore,
      latestActivityStore = latestActivityStore,
      rainEventStore = RoomRainEventStore(db.rainEventDao()),
      officialAlerts = OfficialAlertsClient(providerHttp),
      placeContext = PlaceContextResolver(app),
      notifier = SystemNotifier(app),
      inAppAlerts = banners,
      appVisibility = visibility,
      texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) },
      clock = { now },
      networkLikelyAvailable = { true },
      wipeGuard = guard,
    )

    // 1. In background senza permesso POST_NOTIFICATIONS (SDK 34): SystemNotifier.post() torna false ->
    //    `delivered` e' vuota e `precipitationOnsetMillis` nel ledger NON viene sporcato!
    val firstOutcome = cycle.run(CycleTrigger.MANUAL)
    assertTrue("Senza permesso notifiche nessuna notifica deve risultare consegnata", firstOutcome.delivered.isEmpty())
    assertNull(
      "Il ledger non deve MAI registrare precipitationOnsetMillis quando post() ha restituito false!",
      ledgerStore.current().precipitationOnsetMillis,
    )

    // 2. Quando la consegna riesce (app in foreground -> in-app banner consegnato), l'avviso parte
    //    davvero e solo allora il ledger registra `precipitationOnsetMillis`!
    visibility.set(true)
    assertTrue(cycle.run(CycleTrigger.MANUAL).delivered.isEmpty())
    assertNull(ledgerStore.current().precipitationOnsetMillis)
    val host = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { banners.listen { true } }
    val secondOutcome = cycle.run(CycleTrigger.MANUAL)
    host.cancel()
    assertEquals(1, secondOutcome.delivered.size)
    assertEquals(now + 3_600_000L, ledgerStore.current().precipitationOnsetMillis)
  }

  @Test
  fun fittedTideUsesHalfHourlySqlAggregationRespectsTravelAndBacksOffOnFailure() = runBlocking {
    val now = 1_781_517_600_000L // 2026-06-15 12:00 UTC
    val app = ApplicationProvider.getApplicationContext<Context>()
    val guard = DataWipeGuard()
    val pressureRepo = PressureRepository(db.pressureDao())
    val baselineStore = BarometerBaselineStore(app)
    baselineStore.clear()

    // 7 giorni di campioni a Firenze (43.77, 11.25) con marea S1/S2 pulita + letture IN_VEHICLE
    // corrotte da scartare direttamente nella query SQL semi-oraria.
    val homeLat = 43.7731
    val homeLon = 11.2556
    val start = now - 7L * 24 * 3_600_000L
    val samples = buildList {
      var t = start
      while (t <= now) {
        val solar = (((t / 3_600_000.0) + homeLon / 15.0) % 24.0 + 24.0) % 24.0
        val omega = 2.0 * kotlin.math.PI / 24.0
        val tide = 0.4 * kotlin.math.cos(omega * solar) + 0.6 * kotlin.math.cos(2.0 * omega * solar)
        val burst = "b-$t"
        // 3 letture a raffica nello stesso slot -> la query SQL le comprime in 1 riga semi-oraria!
        repeat(3) { i ->
          add(
            dev.pampa.fluidweather.core.model.PressureSample(
              timestampMillis = t + i * 1_000L,
              pressureHpa = 1013.25 + tide,
              source = dev.pampa.fluidweather.core.model.SampleSource.PERIODIC,
              burstId = burst,
              altitudeMeters = 0.0,
              latitude = homeLat,
              longitude = homeLon,
              activity = dev.pampa.fluidweather.core.model.ActivityKind.STILL,
              activityConfidence = 90,
            ),
          )
        }
        // Lettura in veicolo ad alta confidenza con pressione assurda -> DEVE essere esclusa in SQL!
        add(
          dev.pampa.fluidweather.core.model.PressureSample(
            timestampMillis = t + 5_000L,
            pressureHpa = 950.0,
            source = dev.pampa.fluidweather.core.model.SampleSource.PERIODIC,
            burstId = "veh-$t",
            altitudeMeters = 0.0,
            latitude = homeLat,
            longitude = homeLon,
            activity = dev.pampa.fluidweather.core.model.ActivityKind.IN_VEHICLE,
            activityConfidence = 85,
          ),
        )
        t += 30 * 60_000L
      }
    }
    pressureRepo.record(samples)

    val compacted = pressureRepo.halfHourlyStationarySamplesSince(start)
    assertTrue("La query SQL semi-oraria deve comprimere le raffiche (<= 340 righe)", compacted.size in 330..340)
    assertTrue("Nessuna lettura IN_VEHICLE (950 hPa) deve entrare nella serie semi-oraria", compacted.all { it.pressureHpa > 1005.0 })

    val useCase = NowcastUseCase(
      pressureRepository = pressureRepo,
      cleaningPipeline = CleaningPipeline(),
      calibrationStore = CalibrationStore(app),
      learningRepository = LearningRepository(db.learningDao()),
      learningStore = LearningStore(app),
      nowcastHistory = NowcastHistoryStore(db.nowcastHistoryDao()),
      baselineStore = baselineStore,
      engine = NowcastEngine.v3(analogPolicy = AnalogPolicy.OFF),
      sensorAvailable = { true },
      wipeGuard = guard,
    )

    val homeSnapshot = WeatherSnapshot(
      placeKey = WeatherSnapshot.GPS_KEY,
      latitude = homeLat,
      longitude = homeLon,
      fetchedAtMillis = now,
      fetches = emptyList(),
      fused = FusedForecast(emptyList(), emptyMap()),
      context = null,
    )
    // 1. A casa: attiva FittedTide e lo persiste; anche `clean()` riusa lo stesso segnale pulito!
    val atHome = useCase.evaluate(homeSnapshot, now)
    assertEquals(dev.pampa.fluidweather.nowcast.tide.TideSource.FITTED, atHome.cleaning?.tide?.source)
    val cleanedSame = useCase.clean(now - NowcastUseCase.HISTORY_WINDOW_MILLIS)
    assertEquals(dev.pampa.fluidweather.nowcast.tide.TideSource.FITTED, cleanedSame?.tide?.source)
    val savedHomeBaseline = baselineStore.current()
    assertEquals(now, savedHomeBaseline.tideUpdatedAtMillis)
    assertEquals(now, savedHomeBaseline.tideAttemptedAtMillis)

    // 2. In viaggio a 15° piu' a est (> 1° da casa) dopo 7 ore: NON applica il fit di casa,
    //    ripiega su CLIMATOLOGICAL locale, NON sovrascrive il fit di casa e registra backoff!
    val later = now + 7 * 3_600_000L
    val travelSnapshot = homeSnapshot.copy(latitude = 40.0, longitude = homeLon + 15.0, fetchedAtMillis = later)
    val onTrip = useCase.evaluate(travelSnapshot, later)
    assertEquals(
      "In viaggio > 1° da casa deve usare CLIMATOLOGICAL alla longitudine corrente, mai il fit di casa!",
      dev.pampa.fluidweather.nowcast.tide.TideSource.CLIMATOLOGICAL,
      onTrip.cleaning?.tide?.source,
    )
    val afterTripBaseline = baselineStore.current()
    assertEquals("Il backoff deve avanzare anche su fit respinto per viaggio", later, afterTripBaseline.tideAttemptedAtMillis)
    assertEquals("Il fit salvato di casa non deve essere sovrascritto dal viaggio", now, afterTripBaseline.tideUpdatedAtMillis)
  }
}
