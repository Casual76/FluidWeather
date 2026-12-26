package dev.pampa.fluidweather.account

import dev.antigravity.fluidengine.account.backup.BackupFile
import dev.antigravity.fluidengine.account.backup.BackupPackage
import dev.antigravity.fluidengine.account.backup.PampaBackupFormat
import dev.antigravity.fluidengine.account.backup.PampaBackupSource
import dev.pampa.fluidweather.Release
import dev.pampa.fluidweather.core.ai.AriaPrefSyncMergeResult
import dev.pampa.fluidweather.core.data.PlacesSyncMergeResult
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.data.RoutinesSyncMergeResult
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.data.SyncMergeOutcome
import dev.pampa.fluidweather.core.data.UnreadablePreferenceException
import dev.pampa.fluidweather.core.data.WipeDomain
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
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import java.time.DayOfWeek
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Porta di lettura/scrittura verso i soli dati personali piccoli di FluidWeather.
 *
 * Esclude per contratto: chiavi API dei provider (`engine-vault`), storico grezzo del barometro,
 * taratura/baseline fisica del sensore, modelli di Platt, istantanee/cache meteo, tile radar e
 * registro dei crash.
 */
interface FluidWeatherBackupGateway {
  suspend fun readPlaces(): List<Place>
  suspend fun replacePlaces(places: List<Place>)
  suspend fun readSelectedPlaceId(): Long = Place.GPS_ID
  suspend fun readSelectionVersion(): Long = 0L
  suspend fun readSelectionSnapshot(): SelectedPlaceStore.SelectionSnapshot =
    SelectedPlaceStore.SelectionSnapshot(readSelectedPlaceId(), readSelectionVersion())
  suspend fun replacePlacesReturningSelectionVersion(
    places: List<Place>,
    preCommitSelectionVersion: Long,
  ): Long {
    replacePlaces(places)
    return readSelectionVersion()
  }
  suspend fun restoreSelectedPlaceId(placeId: Long) = Unit

  suspend fun recoverRecreatedFiles(
    preferences: FluidWeatherBackupSource.DecodedPreferences?,
    mergeRoutines: (List<RoutineWindow>) -> List<RoutineWindow>,
  ) = Unit

  suspend fun readRoutines(): List<RoutineWindow>
  suspend fun replaceRoutines(routines: List<RoutineWindow>)

  suspend fun readObservations(): List<Observation>
  suspend fun readMaxObservationId(): Long = readObservations().maxOfOrNull { it.id } ?: 0L
  suspend fun mergeObservations(observations: List<Observation>): Set<Long>
  suspend fun replaceObservations(observations: List<Observation>)

  suspend fun readUnitOverrides(): UnitOverrides
  suspend fun replaceUnitOverrides(overrides: UnitOverrides)

  suspend fun readNotificationSettings(): NotificationSettings
  suspend fun replaceNotificationSettings(settings: NotificationSettings)

  suspend fun readHomeLayoutOrder(): List<String>
  suspend fun replaceHomeLayoutOrder(order: List<String>)

  suspend fun readAppearanceSettings(): AppearanceSettings
  suspend fun replaceAppearanceSettings(settings: AppearanceSettings)

  suspend fun readSamplingSettings(): SamplingSettings
  suspend fun replaceSamplingSettings(settings: SamplingSettings)

  suspend fun readFusionOnlyProviderId(): String?
  suspend fun replaceFusionOnlyProviderId(providerId: String?)

  suspend fun readAriaIncludePageByDefault(): Boolean
  suspend fun replaceAriaIncludePageByDefault(include: Boolean)

  /** Riallinea allarmi e scheduler dopo un ripristino completato. */
  suspend fun afterRestore()

  /** Barriera di durabilita' fisica su SQLite (checkpoint WAL `FULL`) prima di ritirare il WAL dell'app. */
  suspend fun syncStorageStrict() = Unit

  /**
   * Metodi di rollback atomico post-commit: in produzione `AppGraph` li delega a transazioni
   * singole Room `@Transaction` / `DataStore.edit` CAS per-campo; i default servono solo ai fake
   * in-memory dei test.
   */
  suspend fun rollbackPlacesAndSelection(
    snapshotPlaces: List<Place>,
    writtenPlaces: List<Place>,
    previousSelectedPlaceId: Long,
    expectedSelectionVersion: Long,
  ) {
    val writtenById = writtenPlaces.associateBy { it.id }
    val currentPlaces = readPlaces().filterNot { it.isGps }
    val currentById = currentPlaces.associateBy { it.id }
    fun Place.normalized(): Place = copy(
      latitude = if (latitude == 0.0) 0.0 else latitude,
      longitude = if (longitude == 0.0) 0.0 else longitude,
    )
    val concurrentKept = currentPlaces.filter { cur ->
      val fromBackup = writtenById[cur.id]
      fromBackup == null || fromBackup.normalized().copy(zoneId = cur.zoneId) != cur.normalized()
    }
    val snapshotIds = snapshotPlaces.map { it.id }.toHashSet()
    val concurrentById = concurrentKept.associateBy { it.id }
    val restoredInSnapshotOrder = snapshotPlaces.mapNotNull { snap ->
      when {
        snap.id in concurrentById -> concurrentById[snap.id]
        snap.id !in writtenById || snap.id in currentById -> snap
        else -> null
      }
    }
    val trulyNewConcurrent = concurrentKept.filter { it.id !in snapshotIds }
    val merged = restoredInSnapshotOrder + trulyNewConcurrent
    replacePlaces(merged)
    val survivingIds = merged.map { it.id }.toSet()
    val currentSelected = readSelectedPlaceId()
    if (readSelectionVersion() == expectedSelectionVersion) {
      val target = if (previousSelectedPlaceId == Place.GPS_ID || previousSelectedPlaceId in survivingIds) {
        previousSelectedPlaceId
      } else {
        Place.GPS_ID
      }
      restoreSelectedPlaceId(target)
    } else if (currentSelected != Place.GPS_ID && currentSelected !in survivingIds) {
      restoreSelectedPlaceId(Place.GPS_ID)
    }
  }

  suspend fun rollbackRoutines(snapshotRoutines: List<RoutineWindow>, writtenRoutines: List<RoutineWindow>) {
    val writtenById = writtenRoutines.associateBy { it.id }
    val current = readRoutines()
    val currentById = current.associateBy { it.id }
    val concurrentKept = current.filter { rule ->
      val fromBackup = writtenById[rule.id]
      fromBackup == null || fromBackup != rule
    }
    val merged = RoutineWindowStore.mergePreservingSnapshotOrder(
      snapshot = snapshotRoutines,
      writtenById = writtenById,
      currentById = currentById,
      concurrentKept = concurrentKept,
    )
    if (merged != current) {
      replaceRoutines(merged)
    }
  }

  suspend fun rollbackObservations(insertedIds: Set<Long>) {
    if (insertedIds.isEmpty()) return
    replaceObservations(readObservations().filterNot { it.id in insertedIds })
  }

  suspend fun rollbackObservationsSince(minExclusiveId: Long, writtenObservations: List<Observation>) {
    if (writtenObservations.isEmpty()) return
    fun Observation.key(): List<Any?> = listOf(
      timestampMillis,
      condition.name,
      latitude?.takeIf { it.isFinite() }?.let { java.lang.Double.doubleToLongBits(if (it == 0.0) 0.0 else it) },
      longitude?.takeIf { it.isFinite() }?.let { java.lang.Double.doubleToLongBits(if (it == 0.0) 0.0 else it) },
      placeName?.trim()?.takeIf { it.isNotEmpty() },
    )
    val writtenKeys = writtenObservations.mapTo(HashSet()) { it.key() }
    replaceObservations(
      readObservations().filterNot { obs -> obs.id > minExclusiveId && obs.key() in writtenKeys },
    )
  }

  suspend fun rollbackUnitOverrides(expected: UnitOverrides, previous: UnitOverrides) {
    val current = readUnitOverrides()
    replaceUnitOverrides(
      UnitOverrides(
        temperature = if (current.temperature == expected.temperature) previous.temperature else current.temperature,
        wind = if (current.wind == expected.wind) previous.wind else current.wind,
        pressure = if (current.pressure == expected.pressure) previous.pressure else current.pressure,
        precipitation = if (current.precipitation == expected.precipitation) previous.precipitation else current.precipitation,
        distance = if (current.distance == expected.distance) previous.distance else current.distance,
      ),
    )
  }

  suspend fun rollbackNotificationSettings(expected: NotificationSettings, previous: NotificationSettings) {
    val current = readNotificationSettings()
    val expHour = expected.summaryHour.coerceIn(0, 23)
    val expMin = expected.summaryMinute.coerceIn(0, 59)
    val expQStart = expected.quietStartHour.coerceIn(0, 23)
    val expQEnd = expected.quietEndHour.coerceIn(0, 23)
    val expBudget = expected.dailyOrdinaryBudget.coerceIn(0, 10)
    val expBias = expected.tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS)
    val sameTime = current.summaryHour == expHour && current.summaryMinute == expMin
    val sameQuiet = current.quietStartHour == expQStart && current.quietEndHour == expQEnd
    replaceNotificationSettings(
      NotificationSettings(
        nowcastAlert = if (current.nowcastAlert == expected.nowcastAlert) previous.nowcastAlert else current.nowcastAlert,
        precipitation = if (current.precipitation == expected.precipitation) previous.precipitation else current.precipitation,
        officialAlerts = if (current.officialAlerts == expected.officialAlerts) previous.officialAlerts else current.officialAlerts,
        dailySummary = if (current.dailySummary == expected.dailySummary) previous.dailySummary else current.dailySummary,
        summaryHour = if (sameTime) previous.summaryHour else current.summaryHour,
        summaryMinute = if (sameTime) previous.summaryMinute else current.summaryMinute,
        quietHoursEnabled = if (current.quietHoursEnabled == expected.quietHoursEnabled) previous.quietHoursEnabled else current.quietHoursEnabled,
        quietStartHour = if (sameQuiet) previous.quietStartHour else current.quietStartHour,
        quietEndHour = if (sameQuiet) previous.quietEndHour else current.quietEndHour,
        dailyOrdinaryBudget = if (current.dailyOrdinaryBudget == expBudget) previous.dailyOrdinaryBudget else current.dailyOrdinaryBudget,
        routineMoments = if (current.routineMoments == expected.routineMoments) previous.routineMoments else current.routineMoments,
        tooFrequentBias = if (current.tooFrequentBias == expBias) previous.tooFrequentBias else current.tooFrequentBias,
      ),
    )
  }

  suspend fun rollbackHomeLayoutOrder(expected: List<String>, previous: List<String>) {
    if (readHomeLayoutOrder() == expected) replaceHomeLayoutOrder(previous)
  }

  suspend fun rollbackAppearanceSettings(expected: AppearanceSettings, previous: AppearanceSettings) {
    val current = readAppearanceSettings()
    replaceAppearanceSettings(
      AppearanceSettings(
        autoGlass = if (current.autoGlass == expected.autoGlass) previous.autoGlass else current.autoGlass,
        manualLevel = if (current.manualLevel == expected.manualLevel) previous.manualLevel else current.manualLevel,
        reduceOnPowerSave = if (current.reduceOnPowerSave == expected.reduceOnPowerSave) {
          previous.reduceOnPowerSave
        } else {
          current.reduceOnPowerSave
        },
        glassMotionLight = if (current.glassMotionLight == expected.glassMotionLight) {
          previous.glassMotionLight
        } else {
          current.glassMotionLight
        },
        widgetStyle = if (current.widgetStyle == expected.widgetStyle) previous.widgetStyle else current.widgetStyle,
      ),
    )
  }

  suspend fun rollbackSamplingSettings(expected: SamplingSettings, previous: SamplingSettings) {
    val current = readSamplingSettings()
    replaceSamplingSettings(
      SamplingSettings(
        mode = if (current.mode == expected.mode) previous.mode else current.mode,
        continuousWhileOpen = if (current.continuousWhileOpen == expected.continuousWhileOpen) {
          previous.continuousWhileOpen
        } else {
          current.continuousWhileOpen
        },
      ),
    )
  }

  suspend fun rollbackFusionOnlyProviderId(expected: String?, previous: String?) {
    if (readFusionOnlyProviderId() == expected?.takeIf { it.isNotBlank() }) {
      replaceFusionOnlyProviderId(previous)
    }
  }

  suspend fun rollbackAriaIncludePageByDefault(expected: Boolean, previous: Boolean) {
    if (readAriaIncludePageByDefault() == expected) {
      replaceAriaIncludePageByDefault(previous)
    }
  }

  /**
   * Metodi di merge CAS atomico per la sincronizzazione multi-dispositivo (`engine-sync`): in
   * produzione `AppGraph` li delega a una singola transazione Room `@Transaction` / `DataStore.edit`;
   * i default in-memory servono ai fake dei test JVM.
   */
  suspend fun mergeSyncedPlacesReturningSelectionVersion(
    capturedPlaces: List<Place>,
    syncedPlaces: List<Place>,
    maxPlaces: Int,
    replaceForeignLocal: Boolean,
    preCommitSelectionVersion: Long,
    beforeCommit: (List<Place>, List<Place>) -> Unit = { _, _ -> },
  ): Pair<PlacesSyncMergeResult, Long> {
    val current = readPlaces().filterNot { it.isGps }
    val capturedById = capturedPlaces.associateBy { it.id }
    val currentById = current.associateBy { it.id }
    fun Double.canonicalBits(): Long = java.lang.Double.doubleToLongBits(if (this == 0.0) 0.0 else this)
    fun Place.sameContent(other: Place): Boolean =
      id == other.id &&
        name == other.name &&
        region == other.region &&
        latitude.canonicalBits() == other.latitude.canonicalBits() &&
        longitude.canonicalBits() == other.longitude.canonicalBits() &&
        WeatherZones.validId(zoneId) == WeatherZones.validId(other.zoneId)

    val concurrentlyAdded = current.filter { it.id !in capturedById }
    val concurrentlyAddedById = concurrentlyAdded.associateBy { it.id }
    val concurrentlyDeletedIds = capturedById.keys - currentById.keys
    val concurrentlyEditedById = if (replaceForeignLocal) {
      emptyMap()
    } else {
      current.mapNotNull { cur ->
        val cap = capturedById[cur.id] ?: return@mapNotNull null
        if (!cur.sameContent(cap)) cur.id to cur else null
      }.toMap()
    }
    val survivingInCapturedOrder = capturedPlaces.map { it.id }.filter { it in currentById }
    val survivingInCurrentOrder = current.map { it.id }.filter { it in capturedById }
    val concurrentlyReordered = !replaceForeignLocal && survivingInCapturedOrder != survivingInCurrentOrder
    val needsFollowup = concurrentlyAdded.isNotEmpty() ||
      (!replaceForeignLocal && concurrentlyDeletedIds.isNotEmpty()) ||
      concurrentlyEditedById.isNotEmpty() ||
      concurrentlyReordered

    val syncedAdjusted = ArrayList<Place>(syncedPlaces.size)
    val seenIds = HashSet<Long>()
    for (item in syncedPlaces) {
      if (!replaceForeignLocal && item.id in concurrentlyDeletedIds) continue
      if (item.id in concurrentlyAddedById) continue
      if (!seenIds.add(item.id)) continue
      val editedLive = concurrentlyEditedById[item.id]
      val cap = capturedById[item.id]
      syncedAdjusted += if (editedLive != null && cap != null) {
        Place(
          id = item.id,
          name = if (editedLive.name != cap.name) editedLive.name else item.name,
          region = if (editedLive.region != cap.region) editedLive.region else item.region,
          latitude = if (editedLive.latitude.canonicalBits() != cap.latitude.canonicalBits()) editedLive.latitude else item.latitude,
          longitude = if (editedLive.longitude.canonicalBits() != cap.longitude.canonicalBits()) editedLive.longitude else item.longitude,
          zoneId = if (WeatherZones.validId(editedLive.zoneId) != WeatherZones.validId(cap.zoneId)) editedLive.zoneId else item.zoneId,
        )
      } else {
        item
      }
    }
    val orderedBase = if (concurrentlyReordered) {
      val currentRank = current.withIndex().associate { (idx, p) -> p.id to idx }
      val inCurrent = syncedAdjusted.filter { it.id in currentRank }.sortedBy { currentRank.getValue(it.id) }
      val onlyRemote = syncedAdjusted.filter { it.id !in currentRank }
      inCurrent + onlyRemote
    } else {
      syncedAdjusted
    }
    val appended = buildList {
      addAll(orderedBase)
      for (added in concurrentlyAdded) {
        if (seenIds.add(added.id)) add(added)
      }
    }
    val capped = if (appended.size <= maxPlaces) {
      appended
    } else {
      val priorityIds = concurrentlyAdded.mapTo(HashSet()) { it.id } + concurrentlyEditedById.keys
      val priorityItems = appended.filter { it.id in priorityIds }.take(maxPlaces)
      val priorityChosen = priorityItems.mapTo(HashSet()) { it.id }
      val restItems = appended.filter { it.id !in priorityChosen }.take((maxPlaces - priorityItems.size).coerceAtLeast(0))
      val keepSet = priorityChosen + restItems.map { it.id }
      appended.filter { it.id in keepSet }
    }
    val unchanged = capped.size == current.size && capped.zip(current).all { (a, b) -> a.sameContent(b) }
    val nextSelectionVersion = if (!unchanged) {
      beforeCommit(current, capped)
      replacePlacesReturningSelectionVersion(capped, preCommitSelectionVersion)
    } else {
      readSelectionVersion()
    }
    val finalList = if (unchanged) current else capped
    return PlacesSyncMergeResult(
      applied = !unchanged,
      preApplySnapshot = current,
      written = finalList,
      needsFollowupSync = needsFollowup,
      survivingIds = finalList.mapTo(HashSet()) { it.id },
      concurrentlyDeletedIds = if (replaceForeignLocal) emptySet() else concurrentlyDeletedIds,
    ) to nextSelectionVersion
  }

  suspend fun mergeSyncedRoutines(
    capturedRoutines: List<RoutineWindow>,
    syncedRoutines: List<RoutineWindow>,
    maxRoutines: Int,
    replaceForeignLocal: Boolean,
    renamedCapturedIds: Map<String, String> = emptyMap(),
    beforeCommit: (List<RoutineWindow>, List<RoutineWindow>) -> Unit = { _, _ -> },
  ): RoutinesSyncMergeResult {
    val current = readRoutines()
    val outcome = RoutineWindowStore.computeSyncedMerge(
      current = current,
      captured = capturedRoutines,
      synced = syncedRoutines,
      maxRoutines = maxRoutines,
      replaceForeignLocal = replaceForeignLocal,
      renamedCapturedIds = renamedCapturedIds,
    )
    if (outcome.applied) {
      beforeCommit(outcome.preApplySnapshot, outcome.written)
      replaceRoutines(outcome.written)
    }
    return outcome
  }

  suspend fun mergeSyncedUnitOverrides(
    captured: UnitOverrides,
    remote: UnitOverrides,
    baseline: UnitOverrides?,
    replaceForeignLocal: Boolean,
    beforeCommit: (UnitOverrides, UnitOverrides) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<UnitOverrides> {
    val live = readUnitOverrides()
    val hasBaseline = baseline != null
    var hadConcurrent = false
    fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T): T {
      if (liveVal != capVal) {
        hadConcurrent = true
        return liveVal
      }
      return if (replaceForeignLocal || !hasBaseline || remVal != baseVal) remVal else liveVal
    }
    val merged = UnitOverrides(
      temperature = pick(live.temperature, captured.temperature, remote.temperature, baseline?.temperature),
      wind = pick(live.wind, captured.wind, remote.wind, baseline?.wind),
      pressure = pick(live.pressure, captured.pressure, remote.pressure, baseline?.pressure),
      precipitation = pick(live.precipitation, captured.precipitation, remote.precipitation, baseline?.precipitation),
      distance = pick(live.distance, captured.distance, remote.distance, baseline?.distance),
    )
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceUnitOverrides(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedNotificationSettings(
    captured: NotificationSettings,
    remote: NotificationSettings,
    baseline: NotificationSettings?,
    replaceForeignLocal: Boolean,
    beforeCommit: (NotificationSettings, NotificationSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<NotificationSettings> {
    val live = readNotificationSettings()
    var hadConcurrent = false
    fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
      if (liveVal != capVal) {
        hadConcurrent = true
        return liveVal
      }
      return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
    }
    val merged = NotificationSettings(
      nowcastAlert = pick(live.nowcastAlert, captured.nowcastAlert, remote.nowcastAlert, baseline?.nowcastAlert),
      precipitation = pick(live.precipitation, captured.precipitation, remote.precipitation, baseline?.precipitation),
      officialAlerts = pick(live.officialAlerts, captured.officialAlerts, remote.officialAlerts, baseline?.officialAlerts),
      dailySummary = pick(live.dailySummary, captured.dailySummary, remote.dailySummary, baseline?.dailySummary),
      summaryHour = pick(
        live.summaryHour.coerceIn(0, 23),
        captured.summaryHour.coerceIn(0, 23),
        remote.summaryHour.coerceIn(0, 23),
        baseline?.summaryHour?.coerceIn(0, 23),
      ),
      summaryMinute = pick(
        live.summaryMinute.coerceIn(0, 59),
        captured.summaryMinute.coerceIn(0, 59),
        remote.summaryMinute.coerceIn(0, 59),
        baseline?.summaryMinute?.coerceIn(0, 59),
      ),
      quietHoursEnabled = pick(live.quietHoursEnabled, captured.quietHoursEnabled, remote.quietHoursEnabled, baseline?.quietHoursEnabled),
      quietStartHour = pick(
        live.quietStartHour.coerceIn(0, 23),
        captured.quietStartHour.coerceIn(0, 23),
        remote.quietStartHour.coerceIn(0, 23),
        baseline?.quietStartHour?.coerceIn(0, 23),
      ),
      quietEndHour = pick(
        live.quietEndHour.coerceIn(0, 23),
        captured.quietEndHour.coerceIn(0, 23),
        remote.quietEndHour.coerceIn(0, 23),
        baseline?.quietEndHour?.coerceIn(0, 23),
      ),
      dailyOrdinaryBudget = pick(
        live.dailyOrdinaryBudget.coerceIn(0, 10),
        captured.dailyOrdinaryBudget.coerceIn(0, 10),
        remote.dailyOrdinaryBudget.coerceIn(0, 10),
        baseline?.dailyOrdinaryBudget?.coerceIn(0, 10),
      ),
      routineMoments = pick(live.routineMoments, captured.routineMoments, remote.routineMoments, baseline?.routineMoments),
      // L'adattamento ai tasti «Utile»/«Troppo frequente» e' di questo dispositivo: il sync non lo porta.
      tooFrequentBias = live.tooFrequentBias,
    )
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceNotificationSettings(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedHomeLayoutOrder(
    captured: List<String>,
    remote: List<String>,
    baseline: List<String>?,
    replaceForeignLocal: Boolean,
    beforeCommit: (List<String>, List<String>) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<List<String>> {
    val live = readHomeLayoutOrder()
    val hadConcurrent = live != captured
    val merged = when {
      hadConcurrent -> live
      replaceForeignLocal || baseline == null || remote != baseline -> remote
      else -> live
    }
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceHomeLayoutOrder(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedAppearanceSettings(
    captured: AppearanceSettings,
    remote: AppearanceSettings,
    baseline: AppearanceSettings?,
    replaceForeignLocal: Boolean,
    beforeCommit: (AppearanceSettings, AppearanceSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<AppearanceSettings> {
    val live = readAppearanceSettings()
    var hadConcurrent = false
    fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
      if (liveVal != capVal) {
        hadConcurrent = true
        return liveVal
      }
      return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
    }
    val merged = AppearanceSettings(
      autoGlass = pick(live.autoGlass, captured.autoGlass, remote.autoGlass, baseline?.autoGlass),
      manualLevel = pick(live.manualLevel, captured.manualLevel, remote.manualLevel, baseline?.manualLevel),
      reduceOnPowerSave = pick(live.reduceOnPowerSave, captured.reduceOnPowerSave, remote.reduceOnPowerSave, baseline?.reduceOnPowerSave),
      glassMotionLight = pick(live.glassMotionLight, captured.glassMotionLight, remote.glassMotionLight, baseline?.glassMotionLight),
      widgetStyle = pick(live.widgetStyle, captured.widgetStyle, remote.widgetStyle, baseline?.widgetStyle),
    )
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceAppearanceSettings(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedSamplingSettings(
    captured: SamplingSettings,
    remote: SamplingSettings,
    baseline: SamplingSettings?,
    replaceForeignLocal: Boolean,
    beforeCommit: (SamplingSettings, SamplingSettings) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<SamplingSettings> {
    val live = readSamplingSettings()
    var hadConcurrent = false
    fun <T> pick(liveVal: T, capVal: T, remVal: T, baseVal: T?): T {
      if (liveVal != capVal) {
        hadConcurrent = true
        return liveVal
      }
      return if (replaceForeignLocal || baseVal == null || remVal != baseVal) remVal else liveVal
    }
    val merged = SamplingSettings(
      mode = pick(live.mode, captured.mode, remote.mode, baseline?.mode),
      continuousWhileOpen = pick(
        live.continuousWhileOpen,
        captured.continuousWhileOpen,
        remote.continuousWhileOpen,
        baseline?.continuousWhileOpen,
      ),
    )
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceSamplingSettings(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedFusionOnlyProviderId(
    captured: String?,
    remote: String?,
    hasBaseline: Boolean,
    baseline: String?,
    replaceForeignLocal: Boolean,
    beforeCommit: (String?, String?) -> Unit = { _, _ -> },
  ): SyncMergeOutcome<String?> {
    val live = readFusionOnlyProviderId()?.takeIf { it.isNotBlank() }
    val normCap = captured?.takeIf { it.isNotBlank() }
    val normRem = remote?.takeIf { it.isNotBlank() }
    val normBase = baseline?.takeIf { it.isNotBlank() }
    val hadConcurrent = live != normCap
    val merged = when {
      hadConcurrent -> live
      replaceForeignLocal || !hasBaseline || normRem != normBase -> normRem
      else -> live
    }
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceFusionOnlyProviderId(merged)
    }
    return SyncMergeOutcome(changed, hadConcurrent, live, merged)
  }

  suspend fun mergeSyncedAriaIncludePageByDefault(
    captured: Boolean,
    remote: Boolean,
    baseline: Boolean?,
    replaceForeignLocal: Boolean,
    beforeCommit: (Boolean, Boolean) -> Unit = { _, _ -> },
  ): AriaPrefSyncMergeResult {
    val live = readAriaIncludePageByDefault()
    val hadConcurrent = live != captured
    val merged = when {
      hadConcurrent -> live
      replaceForeignLocal || baseline == null || remote != baseline -> remote
      else -> live
    }
    val changed = merged != live
    if (changed) {
      beforeCommit(live, merged)
      replaceAriaIncludePageByDefault(merged)
    }
    return AriaPrefSyncMergeResult(changed, hadConcurrent, live, merged)
  }
}

/**
 * Sorgente di backup cifrato E2E per Account Pampa (`PampaBackupSource` / `PampaBackupFormat`, D-02).
 *
 * - **Deterministica**: file ordinati in modo fisso e JSON canonico, cosi' `PampaBackupFormat.fingerprint`
 *   produce la stessa impronta a parita' di dati.
 * - **Senza troncamenti silenziosi**: il superamento dei limiti di raccolta fallisce esplicitamente.
 * - **All-or-nothing in ripristino**: valida limite blob, unicita' nomi file, schema, app, tipi JSON
 *   e limiti codec degli store prima della prima scrittura, con rollback best-effort su errori I/O.
 * - **Zero segreti / zero dati grezzi pesanti**: mai chiavi API, mai campioni barometrici, mai cache.
 */
class FluidWeatherBackupSource(
  private val gateway: FluidWeatherBackupGateway,
  private val appVersion: String,
  val appId: String = Release.APPLICATION_ID,
  private val syncIds: () -> SyncIds = { SyncIds() },
) : PampaBackupSource {

  /** Con quale identificativo l'account conosce le localita' e i Momenti di qui, per id locale. */
  class SyncIds(val places: Map<Long, String> = emptyMap(), val routines: Map<String, String> = emptyMap())

  override val schema: Int = SCHEMA_VERSION

  /** Forza la durabilita' fisica degli store (Room WAL checkpoint `FULL`) prima di ritirare il WAL dell'app. */
  internal suspend fun syncStorageStrict() = gateway.syncStorageStrict()

  override suspend fun collect(): List<BackupFile> {
    val places = gateway.readPlaces().filterNot { it.isGps }
    require(places.size <= MAX_PLACES) { "Troppe localita' per il backup: ${places.size} (massimo $MAX_PLACES)" }
    places.forEach { place ->
      require(place.name.trim().isNotEmpty()) { "Localita' senza nome nel backup" }
      require(place.latitude.isFinite() && place.longitude.isFinite() &&
        place.latitude in -90.0..90.0 && place.longitude in -180.0..180.0) {
        "Coordinate localita' non valide nel backup"
      }
    }

    val routines = gateway.readRoutines().sortedBy { it.id }
    require(routines.size <= MAX_ROUTINES) { "Troppi Momenti per il backup: ${routines.size} (massimo $MAX_ROUTINES)" }
    routines.forEach { r ->
      require(r.id.trim().isNotEmpty() && r.name.trim().isNotEmpty() && r.daysOfWeek.isNotEmpty()) {
        "Momento incompleto nel backup"
      }
    }
    RoutineWindowStore.validate(routines)

    val observations = gateway.readObservations()
      .filter { it.timestampMillis > 0L }
      .sortedWith(
        compareBy<Observation>(
          { it.timestampMillis },
          { it.condition.name },
          { it.latitude ?: Double.NEGATIVE_INFINITY },
          { it.longitude ?: Double.NEGATIVE_INFINITY },
          { it.placeName.orEmpty() },
        ),
      )
    require(observations.size <= MAX_OBSERVATIONS) {
      "Troppe osservazioni per il backup: ${observations.size} (massimo $MAX_OBSERVATIONS)"
    }

    val units = gateway.readUnitOverrides()
    val notifications = gateway.readNotificationSettings()
    val layout = gateway.readHomeLayoutOrder().map { it.trim() }.filter { it.isNotEmpty() }
    require(layout.size <= MAX_LAYOUT_ITEMS) { "Layout Home troppo lungo: ${layout.size} (massimo $MAX_LAYOUT_ITEMS)" }
    val appearance = gateway.readAppearanceSettings()
    val sampling = gateway.readSamplingSettings()
    val fusionOnlyProviderId = sanitizeProviderId(gateway.readFusionOnlyProviderId())
    val ariaIncludePage = gateway.readAriaIncludePageByDefault()

    val ids = syncIds()

    return listOf(
      BackupFile(FILE_PLACES, encodePlaces(places, ids).toString().toByteArray(Charsets.UTF_8)),
      BackupFile(FILE_ROUTINES, encodeRoutines(routines, ids).toString().toByteArray(Charsets.UTF_8)),
      BackupFile(FILE_OBSERVATIONS, encodeObservations(observations).toString().toByteArray(Charsets.UTF_8)),
      BackupFile(
        FILE_PREFERENCES,
        encodePreferences(
          units = units,
          notifications = notifications,
          layout = layout,
          appearance = appearance,
          sampling = sampling,
          fusionOnlyProviderId = fusionOnlyProviderId,
          ariaIncludePage = ariaIncludePage,
        ).toString().toByteArray(Charsets.UTF_8),
      ),
    )
  }

  /** Costruisce il [BackupPackage] pronto per `PampaBackupFormat.fingerprint` o `seal`. */
  suspend fun buildPackage(createdAtMillis: Long = System.currentTimeMillis()): BackupPackage =
    BackupPackage(
      app = appId,
      appVersion = appVersion,
      schema = schema,
      createdAt = createdAtMillis,
      files = collect(),
    )

  /** Chiude lo stato corrente in un blob cifrato AES-256-GCM con `K_bak` (`PampaBackupFormat.seal`). */
  suspend fun seal(
    accountId: String,
    key: ByteArray,
    epoch: Int,
    n: Long,
    createdAtMillis: Long = System.currentTimeMillis(),
  ): ByteArray = PampaBackupFormat.seal(
    p = buildPackage(createdAtMillis),
    key = key,
    epoch = epoch,
    accountId = accountId,
    n = n,
  )

  /**
   * Decifra e verifica dimensione massima (`PampaBackupFormat.MAX_BYTES`), integrita', app e AAD
   * senza toccare ancora gli store (eseguibile fuori dal mutex di [DataWipeGuard]).
   */
  fun open(
    blob: ByteArray,
    keyFor: (Int) -> ByteArray?,
    accountId: String,
    n: Long,
  ): BackupPackage {
    require(blob.size.toLong() <= PampaBackupFormat.MAX_BYTES) {
      "Il blob di backup supera il limite di ${PampaBackupFormat.MAX_BYTES} byte (${blob.size})"
    }
    return PampaBackupFormat.open(blob, keyFor, accountId, appId, n)
  }

  /**
   * Apre un blob cifrato verificandone dimensione massima (`PampaBackupFormat.MAX_BYTES`),
   * integrita', app e AAD, e poi lo ripristina atomicamente.
   */
  suspend fun openAndRestore(
    blob: ByteArray,
    keyFor: (Int) -> ByteArray?,
    accountId: String,
    n: Long,
  ): BackupPackage {
    val pkg = open(blob, keyFor, accountId, n)
    restore(pkg)
    return pkg
  }

  override suspend fun restore(backup: BackupPackage) {
    applyPreparedRestore(prepareRestore(backup))
  }

  internal class PreparedRestore(
    val places: List<Place>?,
    val routines: List<RoutineWindow>?,
    val observations: List<Observation>?,
    val preferences: DecodedPreferences?,
    /** Null se il backup non li ha: e' di una versione che non li scriveva. */
    val placeIds: SyncIds? = null,
    val routineIds: SyncIds? = null,
  )

  internal fun prepareRestore(backup: BackupPackage): PreparedRestore {
    require(backup.app == appId) { "Backup appartiene a un'altra app: ${backup.app}" }
    require(backup.schema == SCHEMA_VERSION) { "Schema di backup non supportato: ${backup.schema}" }
    require(backup.size <= PampaBackupFormat.MAX_BYTES) { "Pacchetto oltre il limite di ${PampaBackupFormat.MAX_BYTES} byte" }

    // Rifiuta nomi file duplicati prima di decodificare.
    val fileNames = backup.files.map { it.name }
    require(fileNames.distinct().size == fileNames.size) { "Pacchetto di backup con file duplicati" }
    val byName = backup.files.associateBy { it.name }

    // Validazione completa e verifica dei limiti codec DataStore prima di toccare qualunque store.
    val placesJson = byName[FILE_PLACES]?.let(::parseJsonObject)
    val routinesJson = byName[FILE_ROUTINES]?.let(::parseJsonObject)
    val parsedPlaces = placesJson?.let { decodePlaces(it) }
    val parsedRoutines = routinesJson?.let { decodeRoutines(it) }
    val parsedObservations = byName[FILE_OBSERVATIONS]?.let { decodeObservations(parseJsonObject(it)) }
    val parsedPreferences = byName[FILE_PREFERENCES]?.let { decodePreferences(parseJsonObject(it)) }

    require(
      parsedPlaces != null || parsedRoutines != null || parsedObservations != null || parsedPreferences != null,
    ) { "Pacchetto di backup senza file riconosciuti" }

    if (parsedRoutines != null) {
      RoutineWindowStore.validate(parsedRoutines)
    }

    return PreparedRestore(
      places = parsedPlaces,
      routines = parsedRoutines,
      observations = parsedObservations,
      preferences = parsedPreferences,
      placeIds = placesJson?.let { root -> syncIdsOf(root, "places") { it.requireLong("id") } }?.let { SyncIds(places = it) },
      routineIds = routinesJson?.let { root -> syncIdsOf(root, "routines") { it.requireString("id").trim() } }?.let { SyncIds(routines = it) },
    )
  }

  /** Null se il file non li porta. Un identificativo strano o ripetuto si salta: quella riga ne avra' uno nuovo. */
  private fun <K> syncIdsOf(root: JsonObject, array: String, localId: (JsonObject) -> K): Map<K, String>? {
    if (root[WITH_SYNC_IDS] == null) return null
    val taken = HashSet<String>()
    return buildMap {
      for (row in root.requireArray(array)) {
        val o = row as? JsonObject ?: continue
        val id = (o[SYNC_ID] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        if (SYNC_ID_SHAPE.matches(id) && taken.add(id)) put(localId(o), id)
      }
    }
  }

  /**
   * Applica un [PreparedRestore] gia' validato dentro `DataWipeGuard`:
   * 1. fotografa lo stato precedente (`captureSnapshot`) e verifica [assertCanWrite];
   * 2. chiama [persistWal] PRIMA della prima mutazione (Write-Ahead Journal): se fallisce, esce
   *    senza aver toccato alcuno store;
   * 3. dopo `mergeObservations` aggiorna subito il WAL con gli `insertedObservationIds` effettivi
   *    (sotto `NonCancellable` per non perdere mai gli ID restituiti da Room);
   * 4. su qualsiasi errore (o `CancellationException`), esegue il rollback atomico per-dominio
   *    ancora sotto `DataWipeGuard` e notifica [onRollbackOutcome] (rimuove il WAL se tutto riesce,
   *    oppure aggiorna il WAL ai soli domini falliti).
   */
  internal suspend fun applyPreparedRestore(
    prepared: PreparedRestore,
    lastSynced: PreparedRestore? = null,
    persistWal: (suspend (GatewaySnapshot, Set<WipeDomain>) -> Unit)? = null,
    onRollbackOutcome: (suspend (GatewaySnapshot, Set<WipeDomain>) -> Unit)? = null,
    assertCanWrite: () -> Unit = {},
  ): GatewaySnapshot {
    val parsedPlaces = prepared.places
    val parsedRoutines = prepared.routines
    val parsedObservations = prepared.observations
    val parsedPreferences = prepared.preferences

    // Fotografia dello stato precedente per rollback atomico in caso di errore o cambio sessione.
    val hasObservationsToMerge = !parsedObservations.isNullOrEmpty()
    val rollbackSnapshot = captureSnapshot(
      lastSynced = lastSynced,
      includePlaces = parsedPlaces != null,
      includeRoutines = parsedRoutines != null,
      includeObservations = hasObservationsToMerge,
      includePreferences = parsedPreferences != null,
    )
    assertCanWrite()

    val prePlannedDomains = linkedSetOf<WipeDomain>().apply {
      if (parsedPlaces != null) add(WipeDomain.PLACES)
      if (parsedRoutines != null) add(WipeDomain.ROUTINES)
      if (hasObservationsToMerge) add(WipeDomain.OBSERVATIONS)
      if (parsedPreferences != null) {
        addAll(PREFERENCE_DOMAINS)
      }
    }
    val mutatedDomains = linkedSetOf<WipeDomain>()
    var postCommitSelectionVersion = rollbackSnapshot.preCommitSelectionVersion
    var insertedObservationIds: Set<Long>? = null
    try {
      // Write-Ahead Journal dentro il `try`: persiste durabilmente lo snapshot su disco PRIMA di
      // modificare qualsiasi store (incluso il fallback pre-commit `observationPreCommitMaxId` +
      // `prepared.observations` anche per backup solo-osservazioni). Se il chiamante viene annullato
      // fra la rename atomica IO e il rientro sul dispatcher, il `catch` esegue comunque
      // `onRollbackOutcome(..., emptySet())` sotto `NonCancellable` ed elimina subito il WAL inutilizzato!
      if (persistWal != null && prePlannedDomains.isNotEmpty()) {
        persistWal(rollbackSnapshot, prePlannedDomains)
      }
      if (parsedPlaces != null) {
        assertCanWrite()
        mutatedDomains += WipeDomain.PLACES
        // NonCancellable sul solo commit Room+reset selezione: impedisce che una cancellazione
        // sopraggiunta alla consegna del risultato perda `postCommitSelectionVersion`.
        postCommitSelectionVersion = withContext(NonCancellable) {
          gateway.replacePlacesReturningSelectionVersion(
            places = parsedPlaces,
            preCommitSelectionVersion = rollbackSnapshot.preCommitSelectionVersion,
          )
        }
        currentCoroutineContext().ensureActive()
      }
      if (parsedRoutines != null) {
        assertCanWrite()
        mutatedDomains += WipeDomain.ROUTINES
        gateway.replaceRoutines(parsedRoutines)
      }
      if (hasObservationsToMerge) {
        assertCanWrite()
        mutatedDomains += WipeDomain.OBSERVATIONS
        // NonCancellable copre SIA il commit Room SIA l'aggiornamento del WAL con gli ID esatti:
        // se la coroutine viene annullata fra commit Room e `persistWal`, gli ID restituiti da Room
        // sono comunque ricevuti, persistiti nel WAL (rimuovendo il payload `prepared.observations`)
        // e usati dal rollback senza mai lasciare righe di A orfane su disco.
        val newlyInserted = withContext(NonCancellable) {
          val ids = gateway.mergeObservations(parsedObservations!!)
          insertedObservationIds = ids
          if (persistWal != null) {
            val updatedDomains = if (ids.isEmpty()) {
              prePlannedDomains - WipeDomain.OBSERVATIONS
            } else {
              prePlannedDomains
            }
            // Se un backup solo-osservazioni non ha inserito nessuna riga (updatedDomains vuoto),
            // elimina subito il WAL fallback pre-commit invece di lasciarlo su disco.
            persistWal(
              rollbackSnapshot.copy(
                postCommitSelectionVersion = postCommitSelectionVersion,
                insertedObservationIds = ids,
              ),
              updatedDomains,
            )
          }
          ids
        }
        if (newlyInserted.isEmpty()) {
          mutatedDomains -= WipeDomain.OBSERVATIONS
        }
        currentCoroutineContext().ensureActive()
      }
      if (parsedPreferences != null) {
        assertCanWrite()
        mutatedDomains += WipeDomain.UNITS
        gateway.replaceUnitOverrides(parsedPreferences.units)
        assertCanWrite()
        mutatedDomains += WipeDomain.NOTIFICATIONS
        gateway.replaceNotificationSettings(parsedPreferences.notifications)
        assertCanWrite()
        mutatedDomains += WipeDomain.HOME_LAYOUT
        gateway.replaceHomeLayoutOrder(parsedPreferences.layout)
        assertCanWrite()
        mutatedDomains += WipeDomain.APPEARANCE
        gateway.replaceAppearanceSettings(parsedPreferences.appearance)
        assertCanWrite()
        mutatedDomains += WipeDomain.SAMPLING
        gateway.replaceSamplingSettings(parsedPreferences.sampling)
        assertCanWrite()
        mutatedDomains += WipeDomain.FUSION_ONLY
        gateway.replaceFusionOnlyProviderId(parsedPreferences.fusionOnlyProviderId)
        assertCanWrite()
        mutatedDomains += WipeDomain.ARIA_PREFS
        gateway.replaceAriaIncludePageByDefault(parsedPreferences.ariaIncludePage)
      }
      assertCanWrite()
      gateway.afterRestore()
      return rollbackSnapshot.copy(
        postCommitSelectionVersion = postCommitSelectionVersion,
        insertedObservationIds = insertedObservationIds,
      )
    } catch (failure: Throwable) {
      val currentSnapshot = rollbackSnapshot.copy(
        postCommitSelectionVersion = postCommitSelectionVersion,
        insertedObservationIds = insertedObservationIds,
      )
      val failedDomains = if (mutatedDomains.isNotEmpty()) {
        // Anche su CancellationException o cambio account: usa lo stesso rollback atomico 3-way /
        // per-ID e con versione selezione GPS, ancora dentro `DataWipeGuard`.
        withContext(NonCancellable) {
          rollbackPreservingConcurrentAdditions(
            snapshot = currentSnapshot,
            prepared = prepared,
            domainsToRollback = mutatedDomains,
          )
        }
      } else {
        emptySet()
      }
      // Sempre chiamato ancora dentro `DataWipeGuard`: se `failedDomains` e' vuoto elimina il WAL,
      // altrimenti lo restringe ai soli domini falliti (con il WAL pre-commit gia' su disco come rete).
      withContext(NonCancellable) {
        onRollbackOutcome?.invoke(currentSnapshot, failedDomains)
      }
      throw failure
    }
  }

  /**
   * Rollback atomico post-commit e in-lock per-dominio: annulla SOLO i domini inclusi in
   * [domainsToRollback] (escludendo i soli domini gia' effettivamente svuotati da un wipe
   * concorrente, anche parziale). Restituisce l'insieme dei domini il cui rollback e' fallito
   * (vuoto se tutti sono riusciti) cosi' il chiamante puo' ritentare la pulizia prima di qualsiasi
   * futuro backup.
   */
  internal suspend fun rollbackPreservingConcurrentAdditions(
    snapshot: GatewaySnapshot,
    prepared: PreparedRestore,
    domainsToRollback: Set<WipeDomain> = WipeDomain.entries.toSet(),
  ): Set<WipeDomain> {
    if (domainsToRollback.isEmpty()) return emptySet()
    val failedDomains = linkedSetOf<WipeDomain>()
    suspend fun safeDomainStep(domain: WipeDomain, block: suspend () -> Unit) {
      try {
        block()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        failedDomains += domain
      }
    }
    suspend fun safeHook(block: suspend () -> Unit) {
      try {
        block()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        // Riallineamento allarmi/scheduler best-effort.
      }
    }

    if (WipeDomain.PLACES in domainsToRollback && snapshot.places != null) {
      safeDomainStep(WipeDomain.PLACES) {
        gateway.rollbackPlacesAndSelection(
          snapshotPlaces = snapshot.places,
          writtenPlaces = prepared.places.orEmpty(),
          previousSelectedPlaceId = snapshot.selectedPlaceId,
          expectedSelectionVersion = snapshot.postCommitSelectionVersion,
        )
      }
    }
    if (WipeDomain.ROUTINES in domainsToRollback && snapshot.routines != null) {
      safeDomainStep(WipeDomain.ROUTINES) {
        gateway.rollbackRoutines(
          snapshotRoutines = snapshot.routines,
          writtenRoutines = prepared.routines.orEmpty(),
        )
      }
    }
    if (WipeDomain.OBSERVATIONS in domainsToRollback) {
      val exactIds = snapshot.insertedObservationIds
      val preCommitMaxId = snapshot.observationPreCommitMaxId
      val writtenObs = prepared.observations
      if (exactIds != null) {
        if (exactIds.isNotEmpty()) {
          safeDomainStep(WipeDomain.OBSERVATIONS) {
            gateway.rollbackObservations(exactIds)
          }
        }
      } else if (preCommitMaxId != null && !writtenObs.isNullOrEmpty()) {
        safeDomainStep(WipeDomain.OBSERVATIONS) {
          gateway.rollbackObservationsSince(preCommitMaxId, writtenObs)
        }
      }
    }
    if (snapshot.hasPreferences) {
      val writtenPrefs = prepared.preferences
      if (writtenPrefs != null) {
        if (WipeDomain.UNITS in domainsToRollback) {
          snapshot.units?.let { prev -> safeDomainStep(WipeDomain.UNITS) { gateway.rollbackUnitOverrides(writtenPrefs.units, prev) } }
        }
        if (WipeDomain.NOTIFICATIONS in domainsToRollback) {
          snapshot.notifications?.let { prev ->
            safeDomainStep(WipeDomain.NOTIFICATIONS) { gateway.rollbackNotificationSettings(writtenPrefs.notifications, prev) }
          }
        }
        if (WipeDomain.HOME_LAYOUT in domainsToRollback) {
          snapshot.layout?.let { prev -> safeDomainStep(WipeDomain.HOME_LAYOUT) { gateway.rollbackHomeLayoutOrder(writtenPrefs.layout, prev) } }
        }
        if (WipeDomain.APPEARANCE in domainsToRollback) {
          snapshot.appearance?.let { prev ->
            safeDomainStep(WipeDomain.APPEARANCE) { gateway.rollbackAppearanceSettings(writtenPrefs.appearance, prev) }
          }
        }
        if (WipeDomain.SAMPLING in domainsToRollback) {
          snapshot.sampling?.let { prev -> safeDomainStep(WipeDomain.SAMPLING) { gateway.rollbackSamplingSettings(writtenPrefs.sampling, prev) } }
        }
        if (WipeDomain.FUSION_ONLY in domainsToRollback) {
          safeDomainStep(WipeDomain.FUSION_ONLY) {
            gateway.rollbackFusionOnlyProviderId(writtenPrefs.fusionOnlyProviderId, snapshot.fusionOnlyProviderId)
          }
        }
        if (WipeDomain.ARIA_PREFS in domainsToRollback) {
          safeDomainStep(WipeDomain.ARIA_PREFS) {
            gateway.rollbackAriaIncludePageByDefault(writtenPrefs.ariaIncludePage, snapshot.ariaIncludePage)
          }
        }
      } else {
        if (WipeDomain.UNITS in domainsToRollback) {
          snapshot.units?.let { prev -> safeDomainStep(WipeDomain.UNITS) { gateway.replaceUnitOverrides(prev) } }
        }
        if (WipeDomain.NOTIFICATIONS in domainsToRollback) {
          snapshot.notifications?.let { prev -> safeDomainStep(WipeDomain.NOTIFICATIONS) { gateway.replaceNotificationSettings(prev) } }
        }
        if (WipeDomain.HOME_LAYOUT in domainsToRollback) {
          snapshot.layout?.let { prev -> safeDomainStep(WipeDomain.HOME_LAYOUT) { gateway.replaceHomeLayoutOrder(prev) } }
        }
        if (WipeDomain.APPEARANCE in domainsToRollback) {
          snapshot.appearance?.let { prev -> safeDomainStep(WipeDomain.APPEARANCE) { gateway.replaceAppearanceSettings(prev) } }
        }
        if (WipeDomain.SAMPLING in domainsToRollback) {
          snapshot.sampling?.let { prev -> safeDomainStep(WipeDomain.SAMPLING) { gateway.replaceSamplingSettings(prev) } }
        }
        if (WipeDomain.FUSION_ONLY in domainsToRollback) {
          safeDomainStep(WipeDomain.FUSION_ONLY) { gateway.replaceFusionOnlyProviderId(snapshot.fusionOnlyProviderId) }
        }
        if (WipeDomain.ARIA_PREFS in domainsToRollback) {
          safeDomainStep(WipeDomain.ARIA_PREFS) { gateway.replaceAriaIncludePageByDefault(snapshot.ariaIncludePage) }
        }
      }
    }
    safeHook { gateway.afterRestore() }
    return failedDomains
  }

  internal data class PersistedRollbackJournal(
    val remainingDomains: Set<WipeDomain>,
    val snapshot: GatewaySnapshot,
    val prepared: PreparedRestore,
  )

  /**
   * Serializza un rollback pendente in JSON deterministico per sopravvivere a un riavvio processo.
   * Scrive SOLO i payload dei domini presenti in `journal.remainingDomains` cosi' la potatura dopo
   * un wipe parziale rimuove subito da disco ogni PII dei domini gia' svuotati.
   */
  internal fun encodeRollbackJournal(journal: PersistedRollbackJournal): String = buildJsonObject {
    val domains = journal.remainingDomains
    val prefDomains = domains.intersect(PREFERENCE_DOMAINS)
    put("version", 1)
    putJsonArray("remainingDomains") {
      domains.sortedBy { it.ordinal }.forEach { add(JsonPrimitive(it.name)) }
    }
    putJsonObject("snapshot") {
      if (WipeDomain.PLACES in domains) {
        journal.snapshot.places?.let { put("places", encodePlaces(it)) }
        put("selectedPlaceId", journal.snapshot.selectedPlaceId)
      }
      if (WipeDomain.ROUTINES in domains) {
        journal.snapshot.routines?.let { put("routines", encodeRoutines(it)) }
      }
      if (WipeDomain.OBSERVATIONS in domains) {
        val exactIds = journal.snapshot.insertedObservationIds
        if (exactIds != null) {
          putJsonArray("insertedObservationIds") {
            exactIds.sorted().forEach { add(JsonPrimitive(it)) }
          }
        } else {
          journal.snapshot.observationPreCommitMaxId?.let { put("observationPreCommitMaxId", it) }
        }
      }
      if (prefDomains.isNotEmpty() && journal.snapshot.hasPreferences) {
        put(
          "preferences",
          encodePreferencesForDomains(
            domains = prefDomains,
            units = journal.snapshot.units ?: UnitOverrides(),
            notifications = journal.snapshot.notifications ?: NotificationSettings(),
            layout = journal.snapshot.layout.orEmpty(),
            appearance = journal.snapshot.appearance ?: AppearanceSettings(),
            sampling = journal.snapshot.sampling ?: SamplingSettings(),
            fusionOnlyProviderId = journal.snapshot.fusionOnlyProviderId,
            ariaIncludePage = journal.snapshot.ariaIncludePage,
          ),
        )
      }
    }
    putJsonObject("prepared") {
      if (WipeDomain.PLACES in domains) {
        journal.prepared.places?.let { put("places", encodePlaces(it)) }
      }
      if (WipeDomain.ROUTINES in domains) {
        journal.prepared.routines?.let { put("routines", encodeRoutines(it)) }
      }
      if (WipeDomain.OBSERVATIONS in domains && journal.snapshot.insertedObservationIds == null) {
        journal.prepared.observations?.let { put("observations", encodeObservations(it)) }
      }
      if (prefDomains.isNotEmpty()) {
        journal.prepared.preferences?.let { p ->
          put(
            "preferences",
            encodePreferencesForDomains(
              domains = prefDomains,
              units = p.units,
              notifications = p.notifications,
              layout = p.layout,
              appearance = p.appearance,
              sampling = p.sampling,
              fusionOnlyProviderId = p.fusionOnlyProviderId,
              ariaIncludePage = p.ariaIncludePage,
            ),
          )
        }
      }
    }
  }.toString()

  /** Decodifica e valida rigidamente il journal persistito su disco; qualsiasi campo mancante o tipo errato fallisce chiuso. */
  internal fun decodeRollbackJournal(raw: String): PersistedRollbackJournal {
    val root = Json.parseToJsonElement(raw) as? JsonObject
      ?: throw IllegalArgumentException("Journal rollback non valido")
    require(root.requireInt("version") == 1) { "Versione journal rollback non supportata" }
    val domainsArr = root["remainingDomains"] as? JsonArray
      ?: throw IllegalArgumentException("remainingDomains mancante")
    val remainingDomains = domainsArr.mapTo(linkedSetOf()) { elem ->
      val name = (elem as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw IllegalArgumentException("Dominio rollback non valido")
      WipeDomain.valueOf(name)
    }
    require(remainingDomains.isNotEmpty()) { "Journal rollback senza domini pendenti" }

    val snapObj = root["snapshot"] as? JsonObject ?: throw IllegalArgumentException("snapshot mancante")
    val prepObj = root["prepared"] as? JsonObject ?: throw IllegalArgumentException("prepared mancante")

    fun optionalObjStrict(parent: JsonObject, key: String): JsonObject? {
      val value = parent[key] ?: return null
      if (value is JsonNull) return null
      return value as? JsonObject ?: throw IllegalArgumentException("Campo $key non oggetto nel journal")
    }

    val remainingPrefDomains = remainingDomains.intersect(PREFERENCE_DOMAINS)

    val snapPlaces = optionalObjStrict(snapObj, "places")?.let { decodePlaces(it, enforceMax = false) }
    val snapSelectedPlaceId = if (WipeDomain.PLACES in remainingDomains) {
      snapObj.requireLong("selectedPlaceId")
    } else {
      snapObj.optionalLong("selectedPlaceId") ?: Place.GPS_ID
    }
    val snapRoutines = optionalObjStrict(snapObj, "routines")?.let { decodeRoutines(it, enforceMax = false) }
    val preCommitMaxId = snapObj.optionalLong("observationPreCommitMaxId")
    val insertedIdsRaw = snapObj["insertedObservationIds"]
    val insertedIds: Set<Long>? = when {
      insertedIdsRaw == null || insertedIdsRaw is JsonNull -> null
      insertedIdsRaw is JsonArray -> insertedIdsRaw.mapTo(linkedSetOf()) { elem ->
        val id = (elem as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
          ?: throw IllegalArgumentException("ID osservazione non valido nel journal")
        require(id > 0L) { "ID osservazione non positivo nel journal: $id" }
        id
      }
      else -> throw IllegalArgumentException("insertedObservationIds non array nel journal")
    }
    val snapPrefs = optionalObjStrict(snapObj, "preferences")?.let {
      decodePreferences(
        root = it,
        enforceMax = false,
        requiredDomains = remainingPrefDomains,
        sanitizeFusionProvider = false,
      )
    }
    val prepPlaces = optionalObjStrict(prepObj, "places")?.let { decodePlaces(it, enforceMax = false) }
    val prepRoutines = optionalObjStrict(prepObj, "routines")?.let { decodeRoutines(it, enforceMax = false) }
    val prepObservations = optionalObjStrict(prepObj, "observations")?.let { decodeObservations(it, enforceMax = false) }
    val prepPrefs = optionalObjStrict(prepObj, "preferences")?.let {
      decodePreferences(
        root = it,
        enforceMax = false,
        requiredDomains = remainingPrefDomains,
        sanitizeFusionProvider = true,
      )
    }

    // Validazione per-dominio (fail-closed): nessun dominio pendente puo' essere saltato per campi mancanti!
    if (WipeDomain.OBSERVATIONS in remainingDomains) {
      val hasExactIds = insertedIds != null && insertedIds.isNotEmpty()
      val hasPreCommitFallback = insertedIds == null &&
        preCommitMaxId != null &&
        preCommitMaxId >= 0L &&
        !prepObservations.isNullOrEmpty()
      require(hasExactIds || hasPreCommitFallback) {
        "Journal con OBSERVATIONS pendente ma ne' insertedObservationIds ne' fallback pre-commit completi"
      }
    }
    if (WipeDomain.PLACES in remainingDomains) {
      require(snapPlaces != null && prepPlaces != null) {
        "Journal con PLACES pendente ma payload places mancante"
      }
    }
    if (WipeDomain.ROUTINES in remainingDomains) {
      require(snapRoutines != null && prepRoutines != null) {
        "Journal con ROUTINES pendente ma payload routines mancante"
      }
    }
    if (remainingPrefDomains.isNotEmpty()) {
      require(snapPrefs != null && prepPrefs != null) {
        "Journal con preferenze pendenti ma payload preferences mancante"
      }
    }

    // Dopo un riavvio processo `SelectedPlaceStore` riparte pulito da `GPS_ID` (version = 0):
    // `postCommitSelectionVersion = -1L` non coincide mai con la versione della nuova sessione,
    // evitando di sovrascrivere la selezione GPS del processo appena avviato.
    val snapshot = GatewaySnapshot(
      places = snapPlaces,
      selectedPlaceId = snapSelectedPlaceId,
      preCommitSelectionVersion = -1L,
      postCommitSelectionVersion = -1L,
      routines = snapRoutines,
      observationPreCommitMaxId = preCommitMaxId,
      insertedObservationIds = insertedIds,
      units = snapPrefs?.units,
      notifications = snapPrefs?.notifications,
      layout = snapPrefs?.layout,
      appearance = snapPrefs?.appearance,
      sampling = snapPrefs?.sampling,
      fusionOnlyProviderId = snapPrefs?.fusionOnlyProviderId,
      hasPreferences = snapPrefs != null,
      ariaIncludePage = snapPrefs?.ariaIncludePage ?: true,
    )
    val prepared = PreparedRestore(
      places = prepPlaces,
      routines = prepRoutines,
      observations = prepObservations,
      preferences = prepPrefs,
    )
    return PersistedRollbackJournal(
      remainingDomains = remainingDomains,
      snapshot = snapshot,
      prepared = prepared,
    )
  }

  internal data class GatewaySnapshot(
    val places: List<Place>? = null,
    val selectedPlaceId: Long = Place.GPS_ID,
    val preCommitSelectionVersion: Long = 0L,
    val postCommitSelectionVersion: Long = 0L,
    val routines: List<RoutineWindow>? = null,
    val observationPreCommitMaxId: Long? = null,
    val insertedObservationIds: Set<Long>? = null,
    val units: UnitOverrides? = null,
    val notifications: NotificationSettings? = null,
    val layout: List<String>? = null,
    val appearance: AppearanceSettings? = null,
    val sampling: SamplingSettings? = null,
    val fusionOnlyProviderId: String? = null,
    val hasPreferences: Boolean = false,
    val ariaIncludePage: Boolean = true,
  )

  private suspend fun captureSnapshot(
    lastSynced: PreparedRestore?,
    includePlaces: Boolean,
    includeRoutines: Boolean,
    includeObservations: Boolean,
    includePreferences: Boolean,
  ): GatewaySnapshot {
    // Solo per i contenuti sconosciuti si ripiega sull'ultima copia. Gli errori del disco restano errori.
    val prefs = lastSynced?.preferences
    suspend fun <T> previous(fallback: T, read: suspend () -> T): T = try {
      read()
    } catch (_: UnreadablePreferenceException) {
      fallback
    }
    val selSnap = if (includePlaces) {
      gateway.readSelectionSnapshot()
    } else {
      SelectedPlaceStore.SelectionSnapshot(Place.GPS_ID, 0L)
    }
    return GatewaySnapshot(
      places = if (includePlaces) gateway.readPlaces().filterNot { it.isGps } else null,
      selectedPlaceId = selSnap.placeId,
      preCommitSelectionVersion = selSnap.version,
      postCommitSelectionVersion = selSnap.version,
      routines = if (includeRoutines) previous(lastSynced?.routines ?: emptyList(), gateway::readRoutines) else null,
      observationPreCommitMaxId = if (includeObservations) gateway.readMaxObservationId() else null,
      insertedObservationIds = null,
      units = if (includePreferences) previous(prefs?.units ?: UnitOverrides(), gateway::readUnitOverrides) else null,
      notifications = if (includePreferences) previous(prefs?.notifications ?: NotificationSettings(), gateway::readNotificationSettings) else null,
      layout = if (includePreferences) previous(prefs?.layout ?: emptyList(), gateway::readHomeLayoutOrder) else null,
      appearance = if (includePreferences) previous(prefs?.appearance ?: AppearanceSettings(), gateway::readAppearanceSettings) else null,
      sampling = if (includePreferences) previous(prefs?.sampling ?: SamplingSettings(), gateway::readSamplingSettings) else null,
      fusionOnlyProviderId = if (includePreferences) previous(prefs?.fusionOnlyProviderId, gateway::readFusionOnlyProviderId) else null,
      hasPreferences = includePreferences,
      ariaIncludePage = if (includePreferences) previous(prefs?.ariaIncludePage ?: true, gateway::readAriaIncludePageByDefault) else true,
    )
  }

  private fun parseJsonObject(file: BackupFile): JsonObject {
    val text = file.bytes.decodeToString(throwOnInvalidSequence = true)
    val element = runCatching { Json.parseToJsonElement(text) }
      .getOrElse { throw IllegalArgumentException("JSON illeggibile in ${file.name}", it) }
    return element as? JsonObject ?: throw IllegalArgumentException("Radice non oggetto in ${file.name}")
  }

  private fun encodePlaces(places: List<Place>, ids: SyncIds? = null): JsonObject = buildJsonObject {
    if (ids != null) put(WITH_SYNC_IDS, true)
    putJsonArray("places") {
      places.forEach { place ->
        add(
          buildJsonObject {
            put("id", place.id)
            put("name", place.name.trim())
            place.region?.trim()?.takeIf { it.isNotEmpty() }?.let { put("region", it) }
            put("lat", place.latitude)
            put("lon", place.longitude)
            WeatherZones.validId(place.zoneId)?.let { put("zoneId", it) }
            ids?.places?.get(place.id)?.let { put(SYNC_ID, it) }
          },
        )
      }
    }
  }

  private fun decodePlaces(root: JsonObject, enforceMax: Boolean = true): List<Place> {
    val array = root["places"] as? JsonArray ?: throw IllegalArgumentException("Campo places mancante")
    if (enforceMax) require(array.size <= MAX_PLACES) { "Troppe localita' nel backup: ${array.size}" }
    val result = array.map { elem ->
      val o = elem as? JsonObject ?: throw IllegalArgumentException("Localita' non valida")
      val id = o.requireLong("id")
      require(id != Place.GPS_ID) { "La voce GPS non puo' entrare nel backup" }
      val name = o.requireString("name").trim()
      require(name.isNotEmpty()) { "Nome localita' non valido" }
      val rawLat = o.requireDouble("lat")
      val rawLon = o.requireDouble("lon")
      require(rawLat.isFinite() && rawLon.isFinite() && rawLat in -90.0..90.0 && rawLon in -180.0..180.0) {
        "Coordinate non valide per $name"
      }
      // Normalizza `-0.0` a `+0.0` (come fa SQLite `REAL`), cosi' un rollback non scambia mai un
      // luogo importato intatto per un edit concorrente.
      val lat = if (rawLat == 0.0) 0.0 else rawLat
      val lon = if (rawLon == 0.0) 0.0 else rawLon
      val region = o.optionalString("region")?.trim()?.takeIf { it.isNotEmpty() }
      val zoneId = WeatherZones.validId(o.optionalString("zoneId"))
      Place(id = id, name = name, region = region, latitude = lat, longitude = lon, zoneId = zoneId)
    }
    require(result.map { it.id }.distinct().size == result.size) { "ID localita' duplicati nel backup" }
    return result
  }

  private fun encodeRoutines(routines: List<RoutineWindow>, ids: SyncIds? = null): JsonObject = buildJsonObject {
    if (ids != null) put(WITH_SYNC_IDS, true)
    putJsonArray("routines") {
      routines.forEach { r ->
        add(
          buildJsonObject {
            put("id", r.id.trim())
            put("name", r.name.trim())
            put("days", buildJsonArray { r.daysOfWeek.map { it.value }.sorted().forEach { add(JsonPrimitive(it)) } })
            put("startSec", r.start.toSecondOfDay())
            put("endSec", r.end.toSecondOfDay())
            put("startNano", r.start.toNanoOfDay())
            put("endNano", r.end.toNanoOfDay())
            ids?.routines?.get(r.id)?.let { put(SYNC_ID, it) }
          },
        )
      }
    }
  }

  private fun decodeRoutines(root: JsonObject, enforceMax: Boolean = true): List<RoutineWindow> {
    val array = root["routines"] as? JsonArray ?: throw IllegalArgumentException("Campo routines mancante")
    if (enforceMax) require(array.size <= MAX_ROUTINES) { "Troppi Momenti nel backup: ${array.size}" }
    val result = array.map { elem ->
      val o = elem as? JsonObject ?: throw IllegalArgumentException("Momento non valido")
      val id = o.requireString("id").trim()
      val name = o.requireString("name").trim()
      // La dimensione complessiva e i limiti UTF-8 sono garantiti da RoutineWindowStore.validate (1 MiB),
      // identico sia in collect() sia in restore(), cosi' nessun Momento salvato puo' essere rifiutato.
      require(id.isNotEmpty()) { "id Momento non valido" }
      require(name.isNotEmpty()) { "Nome Momento non valido" }
      val daysArr = o["days"] as? JsonArray ?: throw IllegalArgumentException("Giorni Momento mancanti")
      val days = daysArr.map { d ->
        val dayNum = (d as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
          ?: throw IllegalArgumentException("Giorno non valido")
        require(dayNum in 1..7) { "Numero giorno fuori intervallo: $dayNum" }
        DayOfWeek.of(dayNum)
      }.toSet()
      require(days.isNotEmpty()) { "Almeno un giorno richiesto per il Momento $id" }
      val startNano = o.optionalLong("startNano")
      val endNano = o.optionalLong("endNano")
      require((startNano == null) == (endNano == null)) { "Precisione oraria incompleta nel Momento $id" }
      val startTime: LocalTime
      val endTime: LocalTime
      if (startNano != null && endNano != null) {
        require(startNano in 0L..MAX_NANO_OF_DAY && endNano in 0L..MAX_NANO_OF_DAY) { "Orario nanosecondi fuori intervallo" }
        startTime = LocalTime.ofNanoOfDay(startNano)
        endTime = LocalTime.ofNanoOfDay(endNano)
      } else {
        val startSec = o.requireInt("startSec")
        val endSec = o.requireInt("endSec")
        require(startSec in 0..86_399 && endSec in 0..86_399) { "Orario fuori intervallo" }
        startTime = LocalTime.ofSecondOfDay(startSec.toLong())
        endTime = LocalTime.ofSecondOfDay(endSec.toLong())
      }
      require(startTime != endTime) { "Orario inizio e fine identici per il Momento $id" }
      RoutineWindow(
        id = id,
        name = name,
        daysOfWeek = days,
        start = startTime,
        end = endTime,
      )
    }
    require(result.map { it.id }.distinct().size == result.size) { "ID Momenti duplicati nel backup" }
    return result
  }

  private fun encodeObservations(observations: List<Observation>): JsonObject = buildJsonObject {
    putJsonArray("observations") {
      observations.forEach { obs ->
        add(
          buildJsonObject {
            put("timestampMillis", obs.timestampMillis)
            put("condition", obs.condition.name)
            val lat = obs.latitude
            val lon = obs.longitude
            if (lat != null && lon != null &&
              lat.isFinite() && lon.isFinite() &&
              lat in -90.0..90.0 && lon in -180.0..180.0
            ) {
              put("lat", lat)
              put("lon", lon)
            }
            obs.placeName?.trim()?.takeIf { it.isNotEmpty() }?.let { put("placeName", it) }
          },
        )
      }
    }
  }

  private fun decodeObservations(root: JsonObject, enforceMax: Boolean = true): List<Observation> {
    val array = root["observations"] as? JsonArray ?: throw IllegalArgumentException("Campo observations mancante")
    if (enforceMax) require(array.size <= MAX_OBSERVATIONS) { "Troppe osservazioni nel backup: ${array.size}" }
    return array.map { elem ->
      val o = elem as? JsonObject ?: throw IllegalArgumentException("Osservazione non valida")
      val ts = o.requireLong("timestampMillis")
      require(ts > 0L) { "timestampMillis non valido" }
      val condName = o.requireString("condition")
      val cond = ObservedCondition.entries.firstOrNull { it.name == condName }
        ?: throw IllegalArgumentException("Condizione sconosciuta: $condName")
      val lat = o.optionalDouble("lat")
      val lon = o.optionalDouble("lon")
      require((lat == null) == (lon == null)) { "Coordinate parziali nell'osservazione" }
      val validCoords = if (lat != null && lon != null) {
        require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
          "Coordinate osservazione non valide"
        }
        lat to lon
      } else {
        null
      }
      val placeName = o.optionalString("placeName")?.trim()?.takeIf { it.isNotEmpty() }
      Observation(
        id = 0L,
        timestampMillis = ts,
        condition = cond,
        latitude = validCoords?.first,
        longitude = validCoords?.second,
        placeName = placeName,
      )
    }
  }

  private fun encodePreferences(
    units: UnitOverrides,
    notifications: NotificationSettings,
    layout: List<String>,
    appearance: AppearanceSettings,
    sampling: SamplingSettings,
    fusionOnlyProviderId: String?,
    ariaIncludePage: Boolean,
  ): JsonObject = buildJsonObject {
    putJsonObject("units") {
      units.temperature?.let { put("temperature", it.name) }
      units.wind?.let { put("wind", it.name) }
      units.pressure?.let { put("pressure", it.name) }
      units.precipitation?.let { put("precipitation", it.name) }
      units.distance?.let { put("distance", it.name) }
    }
    putJsonObject("notifications") {
      put("nowcastAlert", notifications.nowcastAlert)
      put("precipitation", notifications.precipitation)
      put("officialAlerts", notifications.officialAlerts)
      put("dailySummary", notifications.dailySummary)
      put("summaryHour", notifications.summaryHour)
      put("summaryMinute", notifications.summaryMinute)
      put("quietHoursEnabled", notifications.quietHoursEnabled)
      put("quietStartHour", notifications.quietStartHour)
      put("quietEndHour", notifications.quietEndHour)
      put("dailyOrdinaryBudget", notifications.dailyOrdinaryBudget)
      put("routineMoments", notifications.routineMoments)
      put("tooFrequentBias", notifications.tooFrequentBias)
    }
    put("homeLayout", buildJsonArray { layout.forEach { add(JsonPrimitive(it)) } })
    putJsonObject("appearance") {
      put("autoGlass", appearance.autoGlass)
      put("manualLevel", appearance.manualLevel.name)
      put("reduceOnPowerSave", appearance.reduceOnPowerSave)
      put("glassMotionLight", appearance.glassMotionLight)
      put("widgetStyle", appearance.widgetStyle.name)
    }
    putJsonObject("sampling") {
      put("mode", sampling.mode.name)
      put("continuousWhileOpen", sampling.continuousWhileOpen)
    }
    fusionOnlyProviderId?.let { put("fusionOnlyProviderId", it) }
    putJsonObject("aria") {
      put("includePageByDefault", ariaIncludePage)
    }
  }

  private fun encodePreferencesForDomains(
    domains: Set<WipeDomain>,
    units: UnitOverrides,
    notifications: NotificationSettings,
    layout: List<String>,
    appearance: AppearanceSettings,
    sampling: SamplingSettings,
    fusionOnlyProviderId: String?,
    ariaIncludePage: Boolean,
  ): JsonObject = buildJsonObject {
    if (WipeDomain.UNITS in domains) {
      putJsonObject("units") {
        units.temperature?.let { put("temperature", it.name) } ?: put("temperature", JsonNull)
        units.wind?.let { put("wind", it.name) } ?: put("wind", JsonNull)
        units.pressure?.let { put("pressure", it.name) } ?: put("pressure", JsonNull)
        units.precipitation?.let { put("precipitation", it.name) } ?: put("precipitation", JsonNull)
        units.distance?.let { put("distance", it.name) } ?: put("distance", JsonNull)
      }
    }
    if (WipeDomain.NOTIFICATIONS in domains) {
      putJsonObject("notifications") {
        put("nowcastAlert", notifications.nowcastAlert)
        put("precipitation", notifications.precipitation)
        put("officialAlerts", notifications.officialAlerts)
        put("dailySummary", notifications.dailySummary)
        put("summaryHour", notifications.summaryHour)
        put("summaryMinute", notifications.summaryMinute)
      put("quietHoursEnabled", notifications.quietHoursEnabled)
      put("quietStartHour", notifications.quietStartHour)
      put("quietEndHour", notifications.quietEndHour)
      put("dailyOrdinaryBudget", notifications.dailyOrdinaryBudget)
      put("routineMoments", notifications.routineMoments)
      put("tooFrequentBias", notifications.tooFrequentBias)
      }
    }
    if (WipeDomain.HOME_LAYOUT in domains) {
      put("homeLayout", buildJsonArray { layout.forEach { add(JsonPrimitive(it)) } })
    }
    if (WipeDomain.APPEARANCE in domains) {
      putJsonObject("appearance") {
        put("autoGlass", appearance.autoGlass)
        put("manualLevel", appearance.manualLevel.name)
        put("reduceOnPowerSave", appearance.reduceOnPowerSave)
        put("glassMotionLight", appearance.glassMotionLight)
        put("widgetStyle", appearance.widgetStyle.name)
      }
    }
    if (WipeDomain.SAMPLING in domains) {
      putJsonObject("sampling") {
        put("mode", sampling.mode.name)
        put("continuousWhileOpen", sampling.continuousWhileOpen)
      }
    }
    if (WipeDomain.FUSION_ONLY in domains) {
      val trimmed = fusionOnlyProviderId?.trim()?.takeIf { it.isNotEmpty() }
      if (trimmed != null) {
        put("fusionOnlyProviderId", trimmed)
      } else {
        put("fusionOnlyProviderId", JsonNull)
      }
    }
    if (WipeDomain.ARIA_PREFS in domains) {
      putJsonObject("aria") {
        put("includePageByDefault", ariaIncludePage)
      }
    }
  }

  data class DecodedPreferences(
    val units: UnitOverrides,
    val notifications: NotificationSettings,
    val layout: List<String>,
    val appearance: AppearanceSettings,
    val sampling: SamplingSettings,
    val fusionOnlyProviderId: String?,
    val ariaIncludePage: Boolean,
  )

  private fun decodePreferences(
    root: JsonObject,
    enforceMax: Boolean = true,
    requiredDomains: Set<WipeDomain> = emptySet(),
    sanitizeFusionProvider: Boolean = true,
  ): DecodedPreferences {
    val requireUnits = WipeDomain.UNITS in requiredDomains
    val unitsObj = if (requireUnits) root.requireObject("units") else (root.optionalObject("units") ?: JsonObject(emptyMap()))
    fun <E : Enum<E>> decodeUnitEnum(key: String, entries: List<E>): E? {
      if (requireUnits) {
        require(key in unitsObj) { "Campo unita' '$key' mancante nel journal" }
      }
      val name = unitsObj.optionalString(key) ?: return null
      val match = entries.firstOrNull { it.name == name }
      if (requireUnits && match == null) {
        throw IllegalArgumentException("Valore enum '$key' sconosciuto nel journal: $name")
      }
      return match
    }
    val units = UnitOverrides(
      temperature = decodeUnitEnum("temperature", TemperatureUnit.entries),
      wind = decodeUnitEnum("wind", WindUnit.entries),
      pressure = decodeUnitEnum("pressure", PressureUnit.entries),
      precipitation = decodeUnitEnum("precipitation", PrecipitationUnit.entries),
      distance = decodeUnitEnum("distance", DistanceUnit.entries),
    )

    val requireNotif = WipeDomain.NOTIFICATIONS in requiredDomains
    val notifObj = if (requireNotif) {
      root.requireObject("notifications")
    } else {
      root.optionalObject("notifications") ?: JsonObject(emptyMap())
    }
    val defaultsNotif = NotificationSettings()
    val hour = if (requireNotif) notifObj.requireInt("summaryHour") else (notifObj.optionalInt("summaryHour") ?: defaultsNotif.summaryHour)
    val minute = if (requireNotif) notifObj.requireInt("summaryMinute") else (notifObj.optionalInt("summaryMinute") ?: defaultsNotif.summaryMinute)
    require(hour in 0..23 && minute in 0..59) { "Orario riepilogo non valido: $hour:$minute" }
    val notifications = NotificationSettings(
      nowcastAlert = if (requireNotif) notifObj.requireBool("nowcastAlert") else (notifObj.optionalBool("nowcastAlert") ?: defaultsNotif.nowcastAlert),
      precipitation = if (requireNotif) notifObj.requireBool("precipitation") else (notifObj.optionalBool("precipitation") ?: defaultsNotif.precipitation),
      officialAlerts = if (requireNotif) notifObj.requireBool("officialAlerts") else (notifObj.optionalBool("officialAlerts") ?: defaultsNotif.officialAlerts),
      dailySummary = if (requireNotif) notifObj.requireBool("dailySummary") else (notifObj.optionalBool("dailySummary") ?: defaultsNotif.dailySummary),
      summaryHour = hour,
      summaryMinute = minute,
      quietHoursEnabled = notifObj.optionalBool("quietHoursEnabled") ?: defaultsNotif.quietHoursEnabled,
      quietStartHour = (notifObj.optionalInt("quietStartHour") ?: defaultsNotif.quietStartHour).coerceIn(0, 23),
      quietEndHour = (notifObj.optionalInt("quietEndHour") ?: defaultsNotif.quietEndHour).coerceIn(0, 23),
      dailyOrdinaryBudget = (notifObj.optionalInt("dailyOrdinaryBudget") ?: defaultsNotif.dailyOrdinaryBudget).coerceIn(0, 10),
      routineMoments = notifObj.optionalBool("routineMoments") ?: defaultsNotif.routineMoments,
      tooFrequentBias = (notifObj.optionalInt("tooFrequentBias") ?: defaultsNotif.tooFrequentBias).coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS),
    )

    val requireLayout = WipeDomain.HOME_LAYOUT in requiredDomains
    val layoutArr = if (requireLayout) root.requireArray("homeLayout") else (root.optionalArray("homeLayout") ?: JsonArray(emptyList()))
    if (enforceMax) require(layoutArr.size <= MAX_LAYOUT_ITEMS) { "Layout Home troppo lungo: ${layoutArr.size}" }
    val layout = layoutArr.map { elem ->
      val s = (elem as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        ?: throw IllegalArgumentException("Elemento homeLayout non stringa")
      require(s.isNotEmpty()) { "Elemento homeLayout non valido" }
      s
    }

    val requireAppearance = WipeDomain.APPEARANCE in requiredDomains
    val appObj = if (requireAppearance) {
      root.requireObject("appearance")
    } else {
      root.optionalObject("appearance") ?: JsonObject(emptyMap())
    }
    val defaultsApp = AppearanceSettings()
    val manualLevel = if (requireAppearance) {
      val name = appObj.requireString("manualLevel")
      GlassLevel.entries.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("GlassLevel sconosciuto nel journal: $name")
    } else {
      appObj.optionalString("manualLevel")?.let { n -> GlassLevel.entries.firstOrNull { it.name == n } } ?: defaultsApp.manualLevel
    }
    val widgetStyle = if (requireAppearance) {
      val name = appObj.requireString("widgetStyle")
      WidgetStyle.entries.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("WidgetStyle sconosciuto nel journal: $name")
    } else {
      appObj.optionalString("widgetStyle")?.let { n -> WidgetStyle.entries.firstOrNull { it.name == n } } ?: defaultsApp.widgetStyle
    }
    val appearance = AppearanceSettings(
      autoGlass = if (requireAppearance) appObj.requireBool("autoGlass") else (appObj.optionalBool("autoGlass") ?: defaultsApp.autoGlass),
      manualLevel = manualLevel,
      reduceOnPowerSave = if (requireAppearance) {
        appObj.requireBool("reduceOnPowerSave")
      } else {
        appObj.optionalBool("reduceOnPowerSave") ?: defaultsApp.reduceOnPowerSave
      },
      glassMotionLight = if (requireAppearance) {
        appObj.requireBool("glassMotionLight")
      } else {
        appObj.optionalBool("glassMotionLight") ?: defaultsApp.glassMotionLight
      },
      widgetStyle = widgetStyle,
    )

    val requireSampling = WipeDomain.SAMPLING in requiredDomains
    val sampObj = if (requireSampling) root.requireObject("sampling") else (root.optionalObject("sampling") ?: JsonObject(emptyMap()))
    val defaultsSamp = SamplingSettings()
    val samplingMode = if (requireSampling) {
      val name = sampObj.requireString("mode")
      SamplingMode.entries.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("SamplingMode sconosciuto nel journal: $name")
    } else {
      sampObj.optionalString("mode")?.let { n -> SamplingMode.entries.firstOrNull { it.name == n } } ?: defaultsSamp.mode
    }
    val sampling = SamplingSettings(
      mode = samplingMode,
      continuousWhileOpen = if (requireSampling) {
        sampObj.requireBool("continuousWhileOpen")
      } else {
        sampObj.optionalBool("continuousWhileOpen") ?: defaultsSamp.continuousWhileOpen
      },
    )

    // Accetta solo ID provider noti nel registro per i backup; nel WAL exige la chiave esplicita.
    val requireFusion = WipeDomain.FUSION_ONLY in requiredDomains
    if (requireFusion) {
      require("fusionOnlyProviderId" in root) { "Campo 'fusionOnlyProviderId' mancante nel journal" }
    }
    val rawFusion = root.optionalString("fusionOnlyProviderId")
    val fusionOnly = if (sanitizeFusionProvider) {
      val sanitized = sanitizeProviderId(rawFusion)
      if (requireFusion && rawFusion != null && sanitized == null) {
        throw IllegalArgumentException("Provider 'fusionOnlyProviderId' sconosciuto nel journal: $rawFusion")
      }
      sanitized
    } else {
      if (rawFusion != null) {
        val trimmed = rawFusion.trim()
        require(trimmed.isNotEmpty()) { "Campo 'fusionOnlyProviderId' vuoto nel journal" }
        trimmed
      } else {
        null
      }
    }

    val requireAria = WipeDomain.ARIA_PREFS in requiredDomains
    val ariaObj = if (requireAria) root.requireObject("aria") else (root.optionalObject("aria") ?: JsonObject(emptyMap()))
    val ariaIncludePage = if (requireAria) {
      ariaObj.requireBool("includePageByDefault")
    } else {
      ariaObj.optionalBool("includePageByDefault") ?: true
    }

    return DecodedPreferences(
      units = units,
      notifications = notifications,
      layout = layout,
      appearance = appearance,
      sampling = sampling,
      fusionOnlyProviderId = fusionOnly,
      ariaIncludePage = ariaIncludePage,
    )
  }

  private fun JsonObject.optionalObject(key: String): JsonObject? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    return raw as? JsonObject ?: throw IllegalArgumentException("Campo '$key' deve essere un oggetto JSON")
  }

  private fun JsonObject.requireObject(key: String): JsonObject =
    optionalObject(key) ?: throw IllegalArgumentException("Campo oggetto '$key' mancante")

  private fun JsonObject.optionalArray(key: String): JsonArray? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    return raw as? JsonArray ?: throw IllegalArgumentException("Campo '$key' deve essere un array JSON")
  }

  private fun JsonObject.requireArray(key: String): JsonArray =
    optionalArray(key) ?: throw IllegalArgumentException("Campo array '$key' mancante")

  private fun JsonObject.optionalString(key: String): String? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Campo '$key' deve essere una stringa")
    require(p.isString) { "Campo '$key' deve essere una stringa" }
    return p.content
  }

  private fun JsonObject.requireString(key: String): String =
    optionalString(key) ?: throw IllegalArgumentException("Campo stringa '$key' mancante")

  private fun JsonObject.optionalInt(key: String): Int? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Campo '$key' deve essere un intero")
    require(!p.isString) { "Campo '$key' deve essere un intero" }
    return p.intOrNull ?: throw IllegalArgumentException("Campo '$key' non intero")
  }

  private fun JsonObject.requireInt(key: String): Int =
    optionalInt(key) ?: throw IllegalArgumentException("Campo intero '$key' mancante")

  private fun JsonObject.optionalLong(key: String): Long? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Campo '$key' deve essere un numero intero")
    require(!p.isString) { "Campo '$key' deve essere un numero intero" }
    return p.longOrNull ?: throw IllegalArgumentException("Campo '$key' non long")
  }

  private fun JsonObject.requireLong(key: String): Long =
    optionalLong(key) ?: throw IllegalArgumentException("Campo '$key' mancante")

  private fun JsonObject.optionalDouble(key: String): Double? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Campo '$key' deve essere un numero")
    require(!p.isString) { "Campo '$key' deve essere un numero" }
    return p.doubleOrNull ?: throw IllegalArgumentException("Campo '$key' non numerico")
  }

  private fun JsonObject.requireDouble(key: String): Double =
    optionalDouble(key) ?: throw IllegalArgumentException("Campo numerico '$key' mancante")

  private fun JsonObject.optionalBool(key: String): Boolean? {
    val raw = this[key] ?: return null
    if (raw is JsonNull) return null
    val p = raw as? JsonPrimitive ?: throw IllegalArgumentException("Campo '$key' deve essere booleano")
    require(!p.isString) { "Campo '$key' deve essere booleano" }
    return p.booleanOrNull ?: throw IllegalArgumentException("Campo '$key' non booleano")
  }

  private fun JsonObject.requireBool(key: String): Boolean =
    optionalBool(key) ?: throw IllegalArgumentException("Campo booleano '$key' mancante")

  companion object {
    private const val WITH_SYNC_IDS = "withSyncIds"
    private const val SYNC_ID = "syncId"
    private val SYNC_ID_SHAPE = Regex("[A-Za-z0-9_-]{1,64}")
    const val SCHEMA_VERSION = 1
    const val FILE_PLACES = "places.json"
    const val FILE_ROUTINES = "routines.json"
    const val FILE_OBSERVATIONS = "observations.json"
    const val FILE_PREFERENCES = "preferences.json"

    internal const val MAX_PLACES = 200
    internal const val MAX_ROUTINES = 1_024
    internal const val MAX_OBSERVATIONS = 5_000
    internal const val MAX_LAYOUT_ITEMS = 64
    private const val MAX_NANO_OF_DAY = 86_399_999_999_999L

    private val PREFERENCE_DOMAINS: Set<WipeDomain> = setOf(
      WipeDomain.UNITS,
      WipeDomain.NOTIFICATIONS,
      WipeDomain.HOME_LAYOUT,
      WipeDomain.APPEARANCE,
      WipeDomain.SAMPLING,
      WipeDomain.FUSION_ONLY,
      WipeDomain.ARIA_PREFS,
    )

    private val KNOWN_PROVIDER_IDS: Set<String> = ProviderRegistry.all.map { it.id }.toSet()

    fun sanitizeProviderId(raw: String?): String? =
      raw?.trim()?.takeIf { it in KNOWN_PROVIDER_IDS }
  }
}
