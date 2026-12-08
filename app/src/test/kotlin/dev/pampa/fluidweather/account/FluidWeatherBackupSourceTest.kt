package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.backup.BackupFile
import dev.antigravity.fluidengine.account.backup.BackupPackage
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.antigravity.fluidengine.account.crypto.PampaCryptoException
import dev.pampa.fluidweather.Release
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FluidWeatherBackupSourceTest {

  private class InMemoryGateway(
    var places: List<Place> = listOf(Place.gps()),
    var routines: List<RoutineWindow> = emptyList(),
    var observations: MutableList<Observation> = mutableListOf(),
    var units: UnitOverrides = UnitOverrides(),
    var notifications: NotificationSettings = NotificationSettings(),
    var layout: List<String> = emptyList(),
    var appearance: AppearanceSettings = AppearanceSettings(),
    var sampling: SamplingSettings = SamplingSettings(),
    var fusionOnlyProviderId: String? = null,
    var ariaIncludePage: Boolean = true,
    var failOnReplaceNotifications: Boolean = false,
    var cancelOnReplaceNotifications: Boolean = false,
    var selectedPlaceStore: SelectedPlaceStore = SelectedPlaceStore(),
    var onBeforeReplaceNotifications: (() -> Unit)? = null,
    var onDuringMergeObservations: (suspend () -> Unit)? = null,
  ) : FluidWeatherBackupGateway {
    var afterRestoreCalls: Int = 0
    var placeWriteCalls: Int = 0

    override suspend fun readPlaces(): List<Place> = places
    override suspend fun readSelectedPlaceId(): Long = selectedPlaceStore.current()
    override suspend fun readSelectionVersion(): Long = selectedPlaceStore.version()
    override suspend fun readSelectionSnapshot(): SelectedPlaceStore.SelectionSnapshot = selectedPlaceStore.snapshot()
    override suspend fun restoreSelectedPlaceId(placeId: Long) = selectedPlaceStore.select(placeId)
    override suspend fun replacePlaces(places: List<Place>) {
      placeWriteCalls++
      this.places = listOf(Place.gps()) + places.filterNot { it.isGps }
      selectedPlaceStore.resetToGpsIfMissing(places.mapTo(HashSet()) { it.id }, selectedPlaceStore.version())
    }
    override suspend fun replacePlacesReturningSelectionVersion(
      places: List<Place>,
      preCommitSelectionVersion: Long,
    ): Long {
      placeWriteCalls++
      this.places = listOf(Place.gps()) + places.filterNot { it.isGps }
      return selectedPlaceStore.resetToGpsIfMissing(places.mapTo(HashSet()) { it.id }, preCommitSelectionVersion)
    }
    override suspend fun rollbackPlacesAndSelection(
      snapshotPlaces: List<Place>,
      writtenPlaces: List<Place>,
      previousSelectedPlaceId: Long,
      expectedSelectionVersion: Long,
    ) {
      val writtenById = writtenPlaces.associateBy { it.id }
      val currentPlaces = this.places.filterNot { it.isGps }
      val currentById = currentPlaces.associateBy { it.id }
      val concurrentKept = currentPlaces.filter { cur ->
        val fromBackup = writtenById[cur.id]
        fromBackup == null || fromBackup.copy(zoneId = cur.zoneId) != cur
      }
      val concurrentKeptIds = concurrentKept.map { it.id }.toSet()
      val snapshotToRestore = snapshotPlaces.filter { snap ->
        snap.id !in concurrentKeptIds && (snap.id !in writtenById || snap.id in currentById)
      }
      val merged = snapshotToRestore + concurrentKept
      this.places = listOf(Place.gps()) + merged
      selectedPlaceStore.rollbackSelection(
        expectedVersion = expectedSelectionVersion,
        previousPlaceId = previousSelectedPlaceId,
        survivingPlaceIds = merged.map { it.id }.toSet(),
      )
    }

    override suspend fun readRoutines(): List<RoutineWindow> = routines
    override suspend fun replaceRoutines(routines: List<RoutineWindow>) {
      this.routines = routines
    }

    override suspend fun readObservations(): List<Observation> = observations.toList()
    override suspend fun mergeObservations(observations: List<Observation>): Set<Long> {
      fun key(o: Observation) = listOf(
        o.timestampMillis,
        o.condition.name,
        o.latitude?.let { java.lang.Double.doubleToLongBits(if (it == 0.0) 0.0 else it) },
        o.longitude?.let { java.lang.Double.doubleToLongBits(if (it == 0.0) 0.0 else it) },
        o.placeName?.trim()?.takeIf { it.isNotEmpty() },
      )
      val existing = this.observations.map(::key).toHashSet()
      var nextId = (this.observations.maxOfOrNull { it.id } ?: 0L) + 1L
      val inserted = HashSet<Long>()
      for (obs in observations) {
        if (existing.add(key(obs))) {
          val id = nextId++
          this.observations += obs.copy(id = id)
          inserted += id
        }
      }
      onDuringMergeObservations?.invoke()
      return inserted
    }

    override suspend fun replaceObservations(observations: List<Observation>) {
      this.observations = observations.toMutableList()
    }

    override suspend fun readUnitOverrides(): UnitOverrides = units
    override suspend fun replaceUnitOverrides(overrides: UnitOverrides) {
      this.units = overrides
    }

    override suspend fun readNotificationSettings(): NotificationSettings = notifications
    override suspend fun replaceNotificationSettings(settings: NotificationSettings) {
      onBeforeReplaceNotifications?.invoke()
      if (cancelOnReplaceNotifications) throw CancellationException("simulated coroutine cancellation")
      if (failOnReplaceNotifications) throw IOException("simulated disk full")
      this.notifications = settings
    }

    override suspend fun readHomeLayoutOrder(): List<String> = layout
    override suspend fun replaceHomeLayoutOrder(order: List<String>) {
      this.layout = order
    }

    override suspend fun readAppearanceSettings(): AppearanceSettings = appearance
    override suspend fun replaceAppearanceSettings(settings: AppearanceSettings) {
      this.appearance = settings
    }

    override suspend fun readSamplingSettings(): SamplingSettings = sampling
    override suspend fun replaceSamplingSettings(settings: SamplingSettings) {
      this.sampling = settings
    }

    override suspend fun readFusionOnlyProviderId(): String? = fusionOnlyProviderId
    override suspend fun replaceFusionOnlyProviderId(providerId: String?) {
      this.fusionOnlyProviderId = providerId
    }

    override suspend fun readAriaIncludePageByDefault(): Boolean = ariaIncludePage
    override suspend fun replaceAriaIncludePageByDefault(include: Boolean) {
      this.ariaIncludePage = include
    }

    override suspend fun afterRestore() {
      afterRestoreCalls++
    }
  }

  private fun sampleKey(seed: Byte = 0x42): ByteArray = ByteArray(32) { idx -> (seed + idx).toByte() }

  private fun populatedGateway() = InMemoryGateway(
    places = listOf(
      Place.gps(),
      Place(3176959L, "Firenze", "Toscana", 43.7696, 11.2558, "Europe/Rome"),
      Place(-987654321L, "Casa", null, 43.7712, 11.2540, null),
    ),
    routines = listOf(
      RoutineWindow(
        id = "commute-am",
        name = "Andata",
        daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
        start = LocalTime.of(7, 45),
        end = LocalTime.of(8, 30),
      ),
      RoutineWindow(
        id = "run-eve",
        name = "Corsa",
        daysOfWeek = setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY),
        start = LocalTime.of(18, 0),
        end = LocalTime.of(19, 15),
      ),
    ),
    observations = mutableListOf(
      Observation(1L, 1_760_000_000_000L, ObservedCondition.DRIZZLE, 43.77, 11.25, "Firenze"),
      // Same timestamp, condition, and placeName but different coordinates: must NOT be collapsed!
      Observation(2L, 1_760_000_000_000L, ObservedCondition.DRIZZLE, 43.80, 11.30, "Firenze"),
      Observation(3L, 1_760_003_600_000L, ObservedCondition.CLEAR, null, null, null),
    ),
    units = UnitOverrides(
      temperature = TemperatureUnit.FAHRENHEIT,
      wind = WindUnit.KNOTS,
      pressure = PressureUnit.INHG,
      precipitation = PrecipitationUnit.INCH,
      distance = DistanceUnit.MILES,
    ),
    notifications = NotificationSettings(
      nowcastAlert = true,
      precipitation = false,
      officialAlerts = true,
      dailySummary = true,
      summaryHour = 6,
      summaryMinute = 45,
    ),
    layout = listOf("nowcast", "hourly", "daily", "pressure"),
    appearance = AppearanceSettings(
      autoGlass = false,
      manualLevel = GlassLevel.REDUCED,
      reduceOnPowerSave = false,
      glassMotionLight = true,
      widgetStyle = WidgetStyle.APP_THEME,
    ),
    sampling = SamplingSettings(mode = SamplingMode.MASSIMA, continuousWhileOpen = true),
    fusionOnlyProviderId = ProviderRegistry.MET_NORWAY,
    ariaIncludePage = false,
  )

  @Test
  fun `encrypted seal and openAndRestore round-trips all personal data including same-time different-coord observations`() = runTest {
    val origin = populatedGateway()
    val writer = FluidWeatherBackupSource(origin, appVersion = "2.2.0")
    val key = sampleKey()

    val blob = writer.seal(
      accountId = "acct-123",
      key = key,
      epoch = 3,
      n = 7L,
      createdAtMillis = 1_760_100_000_000L,
    )
    assertTrue("Backup size must stay well below 5 MB", blob.size < 16_384)
    assertEquals(3, PampaBackupFormat.epochOf(blob))

    val target = InMemoryGateway()
    val reader = FluidWeatherBackupSource(target, appVersion = "2.2.0")
    reader.openAndRestore(blob, keyFor = { if (it == 3) key else null }, accountId = "acct-123", n = 7L)

    assertEquals(origin.places, target.places)
    assertEquals(origin.routines.sortedBy { it.id }, target.routines.sortedBy { it.id })
    assertEquals(3, target.observations.size)
    assertEquals(origin.units, target.units)
    assertEquals(origin.notifications, target.notifications)
    assertEquals(origin.layout, target.layout)
    assertEquals(origin.appearance, target.appearance)
    assertEquals(origin.sampling, target.sampling)
    assertEquals(ProviderRegistry.MET_NORWAY, target.fusionOnlyProviderId)
    assertFalse(target.ariaIncludePage)
    assertEquals(1, target.afterRestoreCalls)

    // Restoring twice is idempotent (no duplicate observations).
    reader.openAndRestore(blob, keyFor = { if (it == 3) key else null }, accountId = "acct-123", n = 7L)
    assertEquals(3, target.observations.size)
    assertEquals(2, target.afterRestoreCalls)
  }

  @Test
  fun `fingerprint is deterministic across timestamps and input ordering`() = runTest {
    val gw1 = populatedGateway()
    val gw2 = populatedGateway().apply {
      routines = routines.reversed()
      observations = observations.reversed().toMutableList()
    }
    val pkg1 = FluidWeatherBackupSource(gw1, appVersion = "2.2.0").buildPackage(createdAtMillis = 1_000L)
    val pkg2 = FluidWeatherBackupSource(gw2, appVersion = "2.2.0").buildPackage(createdAtMillis = 9_999_999L)

    assertArrayEquals(PampaBackupFormat.fingerprint(pkg1), PampaBackupFormat.fingerprint(pkg2))
  }

  @Test
  fun `collect fails explicitly when limits are exceeded instead of silently truncating`() = runTest {
    val tooManyPlaces = listOf(Place.gps()) + (1..201).map { i ->
      Place(i.toLong(), "City $i", null, 43.0 + i * 0.001, 11.0)
    }
    val gw = InMemoryGateway(places = tooManyPlaces)
    try {
      FluidWeatherBackupSource(gw, appVersion = "2.2.0").collect()
      fail("Expected IllegalArgumentException when places exceed MAX_PLACES")
    } catch (_: IllegalArgumentException) {
      // Expected
    }
  }

  @Test
  fun `openAndRestore rejects blobs over MAX_BYTES before calling crypto open`() = runTest {
    val target = InMemoryGateway()
    val reader = FluidWeatherBackupSource(target, appVersion = "2.2.0")
    val oversized = ByteArray(PampaBackupFormat.MAX_BYTES.toInt() + 1)
    var keyRequested = false
    try {
      reader.openAndRestore(
        blob = oversized,
        keyFor = { keyRequested = true; sampleKey() },
        accountId = "acct-1",
        n = 1L,
      )
      fail("Expected IllegalArgumentException for oversized blob")
    } catch (_: IllegalArgumentException) {
      // Expected
    }
    assertFalse("Oversized blob must fail before decrypting or requesting keys", keyRequested)
  }

  @Test
  fun `duplicate filenames, wrong JSON types, and oversized routine names reject atomically before any write`() = runTest {
    val target = populatedGateway()
    val reader = FluidWeatherBackupSource(target, appVersion = "2.2.0")

    // 1. Duplicate filenames in BackupPackage
    val dupPkg = BackupPackage(
      app = Release.APPLICATION_ID,
      appVersion = "2.2.0",
      schema = 1,
      createdAt = 1L,
      files = listOf(
        BackupFile(FluidWeatherBackupSource.FILE_PLACES, """{"places":[]}""".toByteArray()),
        BackupFile(FluidWeatherBackupSource.FILE_PLACES, """{"places":[]}""".toByteArray()),
      ),
    )
    try {
      reader.restore(dupPkg)
      fail("Expected rejection on duplicate filenames")
    } catch (_: IllegalArgumentException) {
      // Expected
    }

    // 2. Wrong JSON type in preferences (number/string instead of object/boolean)
    val badTypesPkg = BackupPackage(
      app = Release.APPLICATION_ID,
      appVersion = "2.2.0",
      schema = 1,
      createdAt = 1L,
      files = listOf(
        BackupFile(FluidWeatherBackupSource.FILE_PLACES, """{"places":[]}""".toByteArray()),
        BackupFile(FluidWeatherBackupSource.FILE_PREFERENCES, """{"units":"not-an-object"}""".toByteArray()),
      ),
    )
    try {
      reader.restore(badTypesPkg)
      fail("Expected rejection on wrong JSON type in preferences")
    } catch (_: IllegalArgumentException) {
      // Expected
    }

    // 3. Routine exceeding RoutineWindowCodec 1 MiB limit fails atomically before replacePlaces is called
    val hugeName = "A".repeat(1_100_000)
    val oversizedRoutinePkg = BackupPackage(
      app = Release.APPLICATION_ID,
      appVersion = "2.2.0",
      schema = 1,
      createdAt = 1L,
      files = listOf(
        BackupFile(FluidWeatherBackupSource.FILE_PLACES, """{"places":[]}""".toByteArray()),
        BackupFile(
          FluidWeatherBackupSource.FILE_ROUTINES,
          """{"routines":[{"id":"r1","name":"$hugeName","days":[1],"startSec":3600,"endSec":7200}]}""".toByteArray(),
        ),
      ),
    )
    try {
      reader.restore(oversizedRoutinePkg)
      fail("Expected rejection on routine exceeding RoutineWindowCodec 1 MiB cap")
    } catch (_: IllegalArgumentException) {
      // Expected
    }

    assertEquals("No write should happen when pre-validation fails", 0, target.placeWriteCalls)
    assertEquals(0, target.afterRestoreCalls)
  }

  @Test
  fun `long routine name accepted by editor round-trips through collect and restore without rejection`() = runTest {
    val longName = "Promemoria pioggia molto lungo ".repeat(10).trim()
    assertTrue(longName.length > 250)
    val origin = InMemoryGateway(
      routines = listOf(
        RoutineWindow(
          id = "long-routine",
          name = longName,
          daysOfWeek = setOf(DayOfWeek.MONDAY),
          start = LocalTime.of(8, 0),
          end = LocalTime.of(9, 0),
        ),
      ),
    )
    val pkg = FluidWeatherBackupSource(origin, appVersion = "2.2.0").buildPackage(createdAtMillis = 1234L)

    val target = InMemoryGateway()
    FluidWeatherBackupSource(target, appVersion = "2.2.0").restore(pkg)
    assertEquals(listOf(longName), target.routines.map { it.name })
  }

  @Test
  fun `mid-restore CancellationException still runs NonCancellable rollback before rethrowing`() = runTest {
    val existing = populatedGateway()
    val originalPlaces = existing.places
    val originalRoutines = existing.routines
    val originalObservations = existing.observations.toList()
    existing.cancelOnReplaceNotifications = true

    val incoming = InMemoryGateway(
      places = listOf(Place.gps(), Place(999L, "Roma", "Lazio", 41.9028, 12.4964, "Europe/Rome")),
      routines = emptyList(),
      observations = mutableListOf(Observation(10L, 1_761_000_000_000L, ObservedCondition.FOG, 41.9, 12.5, "Roma")),
    )
    val pkg = FluidWeatherBackupSource(incoming, appVersion = "2.2.0").buildPackage(createdAtMillis = 5000L)

    try {
      FluidWeatherBackupSource(existing, appVersion = "2.2.0").restore(pkg)
      fail("Expected CancellationException to be propagated")
    } catch (_: CancellationException) {
      // Expected
    }

    assertEquals(originalPlaces, existing.places)
    assertEquals(originalRoutines, existing.routines)
    assertEquals(originalObservations, existing.observations)
  }

  @Test
  fun `mid-restore IO error rolls back already-written places, routines, and observations`() = runTest {
    val existing = populatedGateway()
    val originalPlaces = existing.places
    val originalRoutines = existing.routines
    val originalObservations = existing.observations.toList()
    existing.failOnReplaceNotifications = true

    val incoming = InMemoryGateway(
      places = listOf(Place.gps(), Place(999L, "Roma", "Lazio", 41.9028, 12.4964, "Europe/Rome")),
      routines = emptyList(),
      observations = mutableListOf(Observation(10L, 1_761_000_000_000L, ObservedCondition.FOG, 41.9, 12.5, "Roma")),
    )
    val pkg = FluidWeatherBackupSource(incoming, appVersion = "2.2.0").buildPackage(createdAtMillis = 5000L)

    try {
      FluidWeatherBackupSource(existing, appVersion = "2.2.0").restore(pkg)
      fail("Expected IOException from failing notification write")
    } catch (_: IOException) {
      // Expected
    }

    assertEquals(originalPlaces, existing.places)
    assertEquals(originalRoutines, existing.routines)
    assertEquals(originalObservations, existing.observations)
  }

  @Test
  fun `unknown fusionOnlyProviderId is sanitized to null while unknown future enums degrade safely`() = runTest {
    val target = InMemoryGateway()
    val reader = FluidWeatherBackupSource(target, appVersion = "2.2.0")
    val pkg = BackupPackage(
      app = Release.APPLICATION_ID,
      appVersion = "2.9.0",
      schema = 1,
      createdAt = 1L,
      files = listOf(
        BackupFile(
          FluidWeatherBackupSource.FILE_PREFERENCES,
          """{
            "units":{"temperature":"KELVIN_FUTURE"},
            "appearance":{"autoGlass":false,"manualLevel":"HYPER_GLASS","widgetStyle":"HOLOGRAPHIC"},
            "sampling":{"mode":"QUANTUM","continuousWhileOpen":true},
            "fusionOnlyProviderId":"rogue-user@example.com"
          }""".toByteArray(),
        ),
      ),
    )

    reader.restore(pkg)
    assertNull(target.units.temperature)
    assertEquals(GlassLevel.FULL, target.appearance.manualLevel)
    assertEquals(WidgetStyle.SKY, target.appearance.widgetStyle)
    assertEquals(SamplingMode.BILANCIATA, target.sampling.mode)
    assertTrue(target.sampling.continuousWhileOpen)
    assertNull("Arbitrary/unknown provider ID must never enter fusion settings", target.fusionOnlyProviderId)
    assertEquals(1, target.afterRestoreCalls)
  }

  @Test
  fun `tampered slot or wrong account fails decryption before touching gateway`() = runTest {
    val origin = populatedGateway()
    val key = sampleKey()
    val blob = FluidWeatherBackupSource(origin, appVersion = "2.2.0").seal("acct-1", key, epoch = 1, n = 4L)

    val target = InMemoryGateway()
    val reader = FluidWeatherBackupSource(target, appVersion = "2.2.0")

    try {
      reader.openAndRestore(blob, keyFor = { key }, accountId = "acct-1", n = 5L)
      fail("Expected PampaCryptoException for mismatched backup number n")
    } catch (_: PampaCryptoException) {
      // Expected
    }
    try {
      reader.openAndRestore(blob, keyFor = { key }, accountId = "acct-other", n = 4L)
      fail("Expected PampaCryptoException for mismatched accountId")
    } catch (_: PampaCryptoException) {
      // Expected
    }
    assertEquals(1, target.places.size)
    assertEquals(0, target.afterRestoreCalls)
  }

  @Test
  fun `routine windows with sub-second nanosecond precision round-trip faithfully and legacy seconds JSON still decodes`() = runTest {
    val subSecondRoutine = RoutineWindow(
      id = "nano-win",
      name = "Preciso",
      daysOfWeek = setOf(DayOfWeek.MONDAY),
      start = LocalTime.of(8, 0, 0, 1_000),
      end = LocalTime.of(8, 0, 0, 2_000),
    )
    val origin = InMemoryGateway(routines = listOf(subSecondRoutine))
    val pkg = FluidWeatherBackupSource(origin, appVersion = "2.2.0").buildPackage(createdAtMillis = 1_000L)

    val target = InMemoryGateway()
    FluidWeatherBackupSource(target, appVersion = "2.2.0").restore(pkg)
    assertEquals(listOf(subSecondRoutine), target.routines)

    // Backward compatibility: v1 JSON without startNano/endNano still decodes cleanly.
    val legacyPkg = BackupPackage(
      app = Release.APPLICATION_ID,
      appVersion = "2.2.0",
      schema = 1,
      createdAt = 1_000L,
      files = listOf(
        BackupFile(
          FluidWeatherBackupSource.FILE_ROUTINES,
          """{"routines":[{"id":"legacy","name":"Mattina","days":[1,3],"startSec":28800,"endSec":32400}]}""".toByteArray(),
        ),
      ),
    )
    val legacyTarget = InMemoryGateway()
    FluidWeatherBackupSource(legacyTarget, appVersion = "2.2.0").restore(legacyPkg)
    assertEquals(LocalTime.of(8, 0), legacyTarget.routines.single().start)
    assertEquals(LocalTime.of(9, 0), legacyTarget.routines.single().end)
  }

  @Test
  fun `in-lock applyPreparedRestore failure rolls back observations by inserted IDs and preserves explicit GPS selection`() = runTest {
    val aPlace = Place(77L, "Venezia", "Veneto", 45.44, 12.31)
    val aObs = Observation(1L, 1_760_001_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val origin = InMemoryGateway(
      places = listOf(Place.gps(), aPlace),
      observations = mutableListOf(aObs),
    )
    val pkg = FluidWeatherBackupSource(origin, appVersion = "2.2.0").buildPackage(createdAtMillis = 1_000L)

    val origPlace = Place(55L, "Torino", "Piemonte", 45.07, 7.68)
    val origObsKept = Observation(42L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val origObsDeleted = Observation(43L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val concurrentObs = Observation(999L, 1_760_002_000_000L, ObservedCondition.SNOW, 44.49, 11.34, "Bologna")
    val selStore = SelectedPlaceStore().apply { select(origPlace.id) }
    val target = InMemoryGateway(
      places = listOf(Place.gps(), origPlace),
      observations = mutableListOf(origObsKept, origObsDeleted),
      failOnReplaceNotifications = true,
      selectedPlaceStore = selStore,
    )
    target.onBeforeReplaceNotifications = {
      target.onBeforeReplaceNotifications = null
      // Simulate concurrent actions during applyPreparedRestore before failure:
      // user explicitly picks GPS, deletes id=43, and records a new observation id=999!
      selStore.select(Place.GPS_ID)
      target.observations.removeAll { it.id == origObsDeleted.id }
      target.observations += concurrentObs
    }

    try {
      FluidWeatherBackupSource(target, appVersion = "2.2.0").restore(pkg)
      fail("Expected IOException from failOnReplaceNotifications")
    } catch (_: IOException) {
      // Expected
    }

    assertEquals(listOf(Place.gps(), origPlace), target.places)
    assertEquals("Explicit GPS selection made during applyPreparedRestore must survive in-lock rollback", Place.GPS_ID, selStore.current())
    assertEquals(
      "In-lock rollback must remove ONLY A's inserted observation, never resurrect id=43, and keep concurrent id=999",
      listOf(42L, 999L),
      target.observations.map { it.id },
    )
  }

  @Test
  fun `cancellation during mergeObservations still delivers committed IDs under NonCancellable and deletes all inserted A rows`() = runBlocking {
    val aObs = Observation(1L, 1_760_001_000_000L, ObservedCondition.RAIN, 45.44, 12.31, "Venezia")
    val origin = InMemoryGateway(observations = mutableListOf(aObs))
    val pkg = FluidWeatherBackupSource(origin, appVersion = "2.2.0").buildPackage(createdAtMillis = 1_000L)

    val origObs = Observation(42L, 1_760_000_000_000L, ObservedCondition.CLEAR, 45.07, 7.68, "Torino")
    val committedInMerge = CompletableDeferred<Unit>()
    val resumeMergeReturn = CompletableDeferred<Unit>()
    val target = InMemoryGateway(
      observations = mutableListOf(origObs),
      onDuringMergeObservations = {
        // Simulate Room having committed the transaction on IO thread right as caller is cancelled
        // before delivering the returned Set<Long>!
        withContext(Dispatchers.IO) {
          committedInMerge.complete(Unit)
          resumeMergeReturn.await()
        }
      },
    )

    val restoreJob = launch(Dispatchers.Default) {
      FluidWeatherBackupSource(target, appVersion = "2.2.0").restore(pkg)
    }
    committedInMerge.await()
    // Cancel caller coroutine AFTER Room committed rows, BEFORE mergeObservations returns!
    restoreJob.cancel()
    resumeMergeReturn.complete(Unit)
    restoreJob.join()

    assertTrue(restoreJob.isCancelled)
    assertEquals(
      "Committed A observation IDs must NOT be lost on cancellation; rollback must remove them leaving only origObs",
      listOf(42L),
      target.observations.map { it.id },
    )
  }
}
