package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherZones
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** Esito di un merge atomico di localita' sincronizzate dentro una singola transazione Room. */
data class PlacesSyncMergeResult(
  val applied: Boolean,
  val preApplySnapshot: List<Place>,
  val written: List<Place>,
  val needsFollowupSync: Boolean,
  val survivingIds: Set<Long>,
  val concurrentlyDeletedIds: Set<Long> = emptySet(),
)

/** Una localita' salvata: l'id e' quello del geocoder, cosi' i doppioni non esistono. */
@Entity(tableName = "saved_locations")
data class SavedLocationEntity(
  @PrimaryKey val id: Long,
  val name: String,
  val region: String?,
  val latitude: Double,
  val longitude: Double,
  val sortOrder: Int,
  val zoneId: String? = null,
)

@Dao
interface SavedLocationsDao {

  @Query("SELECT * FROM saved_locations ORDER BY sortOrder ASC")
  fun all(): Flow<List<SavedLocationEntity>>

  @Query("SELECT * FROM saved_locations ORDER BY sortOrder ASC")
  suspend fun listAll(): List<SavedLocationEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsert(location: SavedLocationEntity)

  /** Metadata-only backfill: never replaces a row or changes ordering. */
  @Query("UPDATE saved_locations SET zoneId = :zoneId WHERE id = :id AND zoneId IS NULL")
  suspend fun backfillZoneId(id: Long, zoneId: String): Int

  @Query("DELETE FROM saved_locations WHERE id = :id")
  suspend fun remove(id: Long)

  @Query("DELETE FROM saved_locations")
  suspend fun deleteAll()

  @Transaction
  suspend fun replaceAll(locations: List<SavedLocationEntity>) {
    deleteAll()
    locations.forEach { upsert(it) }
  }

  /**
   * Rollback atomico a 3 vie in un'unica transazione SQLite:
   * - conserva ogni aggiunta o modifica concorrente rispetto a [written];
   * - non resuscita localita' presenti in [written] che l'utente ha esplicitamente eliminato dopo il commit;
   * - rimuove le localita' intatte importate dal backup ([written]) e ripristina [snapshot].
   * Restituisce gli ID sopravvissuti in tabella dopo il rollback.
   */
  @Transaction
  suspend fun rollbackRestored(
    snapshot: List<SavedLocationEntity>,
    written: List<SavedLocationEntity>,
  ): Set<Long> {
    val writtenById = written.associateBy { it.id }
    val current = listAll()
    val currentById = current.associateBy { it.id }
    val concurrentKept = current.filter { cur ->
      val fromBackup = writtenById[cur.id]
      fromBackup == null || !cur.sameContentAs(fromBackup)
    }
    // Preserva l'ordine originale di [snapshot] anche per voci modificate o durante il replay di un
    // WAL pre-commit mai applicato a Room; accoda solo le vere aggiunte nuove non presenti in snapshot.
    val snapshotIds = snapshot.map { it.id }.toHashSet()
    val concurrentById = concurrentKept.associateBy { it.id }
    val restoredInSnapshotOrder = snapshot.mapNotNull { snap ->
      when {
        snap.id in concurrentById -> concurrentById[snap.id]
        snap.id !in writtenById || snap.id in currentById -> snap
        else -> null
      }
    }
    val trulyNewConcurrent = concurrentKept.filter { it.id !in snapshotIds }
    val ordered = restoredInSnapshotOrder + trulyNewConcurrent
    // Confronta contenuto e ordine visibile PRIMA della rinumerazione di `sortOrder`: anche con
    // buchi lasciati da `remove()`, un replay di WAL non applicato resta un vero no-op su SQLite.
    val unchanged = ordered.size == current.size && ordered.zip(current).all { (a, b) ->
      a.id == b.id && a.zoneId == b.zoneId && a.sameContentAs(b)
    }
    if (!unchanged) {
      val merged = ordered.mapIndexed { index, entity -> entity.copy(sortOrder = index) }
      deleteAll()
      merged.forEach { upsert(it) }
    }
    return ordered.map { it.id }.toSet()
  }

  /**
   * Merge CAS atomico a 3 vie per la sincronizzazione multi-dispositivo in una singola transazione
   * SQLite:
   * - conserva aggiunte, modifiche (nome, regione, coordinate, fuso), riordini e cancellazioni
   *   effettuati dall'utente durante l'I/O di rete;
   * - con [replaceForeignLocal] = true (cambio account A -> B), sostituisce le righe rimaste dal
   *   vecchio account con [synced], preservando solo eventuali aggiunte fatte durante il pull;
   * - rispetta [maxPlaces] dando sempre priorita' alle aggiunte e modifiche concorrenti dell'utente.
   */
  @Transaction
  suspend fun mergeSynced(
    captured: List<SavedLocationEntity>,
    synced: List<SavedLocationEntity>,
    maxPlaces: Int,
    replaceForeignLocal: Boolean,
    beforeCommit: (List<Place>, List<Place>) -> Unit = { _, _ -> },
  ): PlacesSyncMergeResult {
    val current = listAll()
    val capturedById = captured.associateBy { it.id }
    val currentById = current.associateBy { it.id }

    val concurrentlyAdded = current.filter { it.id !in capturedById }
    val concurrentlyAddedById = concurrentlyAdded.associateBy { it.id }
    val concurrentlyDeletedIds = capturedById.keys - currentById.keys
    val concurrentlyEditedById = if (replaceForeignLocal) {
      emptyMap()
    } else {
      current.mapNotNull { cur ->
        val cap = capturedById[cur.id] ?: return@mapNotNull null
        if (!cur.sameSyncContentAs(cap)) cur.id to cur else null
      }.toMap()
    }

    val survivingInCapturedOrder = captured.map { it.id }.filter { it in currentById }
    val survivingInCurrentOrder = current.map { it.id }.filter { it in capturedById }
    val concurrentlyReordered = !replaceForeignLocal && survivingInCapturedOrder != survivingInCurrentOrder

    val needsFollowup = concurrentlyAdded.isNotEmpty() ||
      (!replaceForeignLocal && concurrentlyDeletedIds.isNotEmpty()) ||
      concurrentlyEditedById.isNotEmpty() ||
      concurrentlyReordered

    val syncedAdjusted = ArrayList<SavedLocationEntity>(synced.size)
    val seenIds = HashSet<Long>()
    for (item in synced) {
      if (!replaceForeignLocal && item.id in concurrentlyDeletedIds) continue
      if (item.id in concurrentlyAddedById) continue
      if (!seenIds.add(item.id)) continue
      val editedLive = concurrentlyEditedById[item.id]
      val cap = capturedById[item.id]
      syncedAdjusted += if (editedLive != null && cap != null) {
        // Merge CAS per-campo: una modifica concorrente su un campo (es. rinomina) preserva
        // comunque gli aggiornamenti del peer sugli altri campi (es. regione o fuso).
        SavedLocationEntity(
          id = item.id,
          name = if (editedLive.name != cap.name) editedLive.name else item.name,
          region = if (editedLive.region != cap.region) editedLive.region else item.region,
          latitude = if (editedLive.latitude.canonicalBits() != cap.latitude.canonicalBits()) editedLive.latitude else item.latitude,
          longitude = if (editedLive.longitude.canonicalBits() != cap.longitude.canonicalBits()) editedLive.longitude else item.longitude,
          sortOrder = item.sortOrder,
          zoneId = if (WeatherZones.validId(editedLive.zoneId) != WeatherZones.validId(cap.zoneId)) editedLive.zoneId else item.zoneId,
        )
      } else {
        item
      }
    }

    val orderedBase = if (concurrentlyReordered) {
      val currentRank = current.withIndex().associate { (idx, e) -> e.id to idx }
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
      val remainingBudget = (maxPlaces - priorityItems.size).coerceAtLeast(0)
      val restItems = appended.filter { it.id !in priorityChosen }.take(remainingBudget)
      val keepSet = priorityChosen + restItems.map { it.id }
      appended.filter { it.id in keepSet }
    }

    val unchanged = capped.size == current.size && capped.zip(current).all { (a, b) ->
      a.id == b.id && a.sameSyncContentAs(b)
    }
    val preDomain = current.map { it.toDomainPlace() }
    val finalEntities = if (unchanged) {
      current
    } else {
      val renumbered = capped.mapIndexed { index, entity -> entity.copy(sortOrder = index) }
      beforeCommit(preDomain, renumbered.map { it.toDomainPlace() })
      deleteAll()
      renumbered.forEach { upsert(it) }
      renumbered
    }
    return PlacesSyncMergeResult(
      applied = !unchanged,
      preApplySnapshot = preDomain,
      written = finalEntities.map { it.toDomainPlace() },
      needsFollowupSync = needsFollowup,
      survivingIds = finalEntities.mapTo(HashSet()) { it.id },
      concurrentlyDeletedIds = if (replaceForeignLocal) emptySet() else concurrentlyDeletedIds,
    )
  }

  private fun SavedLocationEntity.toDomainPlace(): Place = Place(
    id = id,
    name = name,
    region = region,
    latitude = latitude,
    longitude = longitude,
    zoneId = WeatherZones.validId(zoneId),
  )

  private fun SavedLocationEntity.sameSyncContentAs(other: SavedLocationEntity): Boolean =
    sameContentAs(other) && WeatherZones.validId(zoneId) == WeatherZones.validId(other.zoneId)

  /**
   * Confronta il solo contenuto definito dall'utente ignorando `sortOrder`, `zoneId` e il segno
   * dello zero (`-0.0` vs `+0.0`, normalizzato da SQLite `REAL`): il backfill automatico di `zoneId`
   * e la normalizzazione di `-0.0` non devono mai far sopravvivere un luogo di A nel rollback.
   */
  private fun Double.canonicalBits(): Long =
    java.lang.Double.doubleToLongBits(if (this == 0.0) 0.0 else this)

  private fun SavedLocationEntity.sameContentAs(other: SavedLocationEntity): Boolean =
    id == other.id &&
      name == other.name &&
      region == other.region &&
      latitude.canonicalBits() == other.latitude.canonicalBits() &&
      longitude.canonicalBits() == other.longitude.canonicalBits()

  @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM saved_locations")
  suspend fun nextSortOrder(): Int

  @Transaction
  suspend fun saveAtEnd(
    id: Long,
    name: String,
    region: String?,
    latitude: Double,
    longitude: Double,
    zoneId: String?,
  ) {
    upsert(
      SavedLocationEntity(
        id = id,
        name = name,
        region = region,
        latitude = latitude,
        longitude = longitude,
        sortOrder = nextSortOrder(),
        zoneId = zoneId,
      ),
    )
  }
}

/** Le localita' dell'utente piu' la voce GPS in testa, come [Place] di dominio. */
class SavedLocationsRepository(
  private val dao: SavedLocationsDao,
  private val wipeGuard: DataWipeGuard? = null,
  private val provisionalGate: StateFlow<Boolean>? = null,
) {

  /**
   * Flusso pubblico osservato da Home e widget: quando [provisionalGate] e' attivo (ripristino
   * backup provvisorio in attesa di conferma Store o rollback pendente), annulla la sottoscrizione
   * a `dao.all()` tramite `flatMapLatest` (e controlla sincronicamente `provisionalGate.value` su
   * ogni emissione): cosi' al rilascio del gate esegue sempre una query fresca su Room e non puo'
   * mai emettere righe provvisorie memorizzate in cache da un `combine` precedente.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  val places: Flow<List<Place>> = if (provisionalGate == null) {
    dao.all().map { entities ->
      listOf(Place.gps()) + entities.map { it.toPlace() }
    }
  } else {
    provisionalGate.flatMapLatest { provisional ->
      if (provisional) {
        emptyFlow()
      } else {
        dao.all().map { entities ->
          if (provisionalGate.value) null else listOf(Place.gps()) + entities.map { it.toPlace() }
        }.filterNotNull()
      }
    }
  }

  /** Lettura diretta dello stato Room senza gate UI (usata dal motore di backup dentro `DataWipeGuard`). */
  suspend fun listAll(): List<Place> = listOf(Place.gps()) + dao.listAll().map { it.toPlace() }

  /**
   * Salva [place] in coda in un'unica transazione Room sotto [wipeGuard]: se nel frattempo (o dalla
   * generazione [expectedWipeGeneration] catturata prima del check consenso) e' passato un wipe,
   * non inserisce nulla e restituisce `false`.
   */
  suspend fun save(
    place: Place,
    expectedWipeGeneration: Long? = null,
    validateInsideGuard: () -> Boolean = { true },
  ): Boolean {
    if (place.isGps) return false
    val validZone = WeatherZones.validId(place.zoneId)
    suspend fun commit() {
      dao.saveAtEnd(
        id = place.id,
        name = place.name,
        region = place.region,
        latitude = place.latitude,
        longitude = place.longitude,
        zoneId = validZone,
      )
    }
    val guard = wipeGuard ?: run {
      if (!validateInsideGuard()) return false
      commit()
      return true
    }
    val observed = expectedWipeGeneration ?: guard.snapshotGeneration()
    return guard.writeIfUnchanged(observed) {
      if (!validateInsideGuard()) return@writeIfUnchanged false
      commit()
      true
    } == true
  }

  /** Optional metadata must not block a forecast; cancellation still stops an obsolete load. */
  suspend fun backfillZoneId(placeId: Long, zoneId: String?): Boolean {
    if (placeId == Place.GPS_ID) return false
    val valid = WeatherZones.validId(zoneId) ?: return false
    return try {
      dao.backfillZoneId(placeId, valid) > 0
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      false
    }
  }

  suspend fun remove(placeId: Long) {
    removeIfValid(placeId)
  }

  /**
   * Rimuove [placeId] verificando [expectedWipeGeneration] e [validateInsideGuard] DENTRO l'unico
   * acquisto di `wipeGuard` (zero annidamento di mutex non rientrante!).
   */
  suspend fun removeIfValid(
    placeId: Long,
    expectedWipeGeneration: Long? = null,
    validateInsideGuard: () -> Boolean = { true },
  ): Boolean {
    if (placeId == Place.GPS_ID) return false
    val guard = wipeGuard ?: run {
      if (!validateInsideGuard()) return false
      dao.remove(placeId)
      return true
    }
    return if (expectedWipeGeneration != null) {
      guard.writeIfUnchanged(expectedWipeGeneration) {
        if (!validateInsideGuard()) return@writeIfUnchanged false
        dao.remove(placeId)
        true
      } == true
    } else {
      guard.withWipeState {
        if (!validateInsideGuard()) return@withWipeState false
        dao.remove(placeId)
        true
      }
    }
  }

  /** Rimuove tutte le localita' salvate (usato su uscita da remoto / wipe account). */
  suspend fun clear() {
    dao.deleteAll()
  }

  /** Sostituisce atomicamente l'elenco salvato preservando l'ordine (ripristino backup). */
  suspend fun replaceAll(places: List<Place>) {
    dao.replaceAll(places.toEntities())
  }

  /**
   * Rollback atomico a 3 vie post-commit: ripristina [snapshot], rimuove le localita' intatte
   * importate dal backup ([written]), non resuscita localita' eliminate dall'utente nel mezzo e
   * conserva aggiunte/modifiche concorrenti in una singola transazione SQLite.
   * Restituisce gli ID sopravvissuti.
   */
  suspend fun rollbackRestored(snapshot: List<Place>, written: List<Place>): Set<Long> =
    dao.rollbackRestored(snapshot.toEntities(), written.toEntities())

  /** Merge CAS atomico a 3 vie per la sincronizzazione multi-dispositivo in una sola transazione Room. */
  suspend fun mergeSynced(
    captured: List<Place>,
    synced: List<Place>,
    maxPlaces: Int,
    replaceForeignLocal: Boolean = false,
    beforeCommit: (List<Place>, List<Place>) -> Unit = { _, _ -> },
  ): PlacesSyncMergeResult = dao.mergeSynced(
    captured = captured.toEntities(),
    synced = synced.toEntities(),
    maxPlaces = maxPlaces,
    replaceForeignLocal = replaceForeignLocal,
    beforeCommit = beforeCommit,
  )

  private fun List<Place>.toEntities(): List<SavedLocationEntity> =
    filterNot { it.isGps }
      .distinctBy { it.id }
      .mapIndexed { index, place ->
        SavedLocationEntity(
          id = place.id,
          name = place.name,
          region = place.region,
          latitude = place.latitude,
          longitude = place.longitude,
          sortOrder = index,
          zoneId = WeatherZones.validId(place.zoneId),
        )
      }

  private fun SavedLocationEntity.toPlace() =
    Place(id = id, name = name, region = region, latitude = latitude, longitude = longitude, zoneId = WeatherZones.validId(zoneId))
}

/**
 * Quale posto sta mostrando la home. Di SESSIONE, non persistito: all'apertura dell'app si
 * riparte sempre dalla posizione attuale, e la scelta vive finche' vive il processo. Era su
 * DataStore, e riaprire l'app su una citta' salvata invece che su dov'era il telefono e' stata
 * la prima cosa notata sul device (2026-09-02).
 */
class SelectedPlaceStore {

  data class SelectionSnapshot(
    val placeId: Long,
    val version: Long,
  )

  private val lock = Any()
  private val state = MutableStateFlow(Place.GPS_ID)
  private var selectionVersion: Long = 0L

  val selectedId: StateFlow<Long> = state.asStateFlow()

  fun current(): Long = state.value

  /** Fotografa atomicamente selezione e versione monotona sotto lo stesso lock. */
  fun snapshot(): SelectionSnapshot = synchronized(lock) {
    SelectionSnapshot(placeId = state.value, version = selectionVersion)
  }

  /** Versione monotona incrementata a ogni [select]: distingue una scelta esplicita di GPS dallo stato invariato. */
  fun version(): Long = synchronized(lock) { selectionVersion }

  fun select(placeId: Long) {
    synchronized(lock) {
      selectionVersion++
      state.value = placeId
    }
  }

  /**
   * Riporta atomicamente a `GPS_ID` se la selezione attuale non e' in [validPlaceIds] e restituisce
   * la versione di riferimento per un eventuale rollback:
   * - se nessun `select(...)` e' avvenuto dopo [preCommitVersion], restituisce la versione post-reset;
   * - se l'utente ha gia' chiamato `select(...)` tra [snapshot] e questo punto, restituisce
   *   [preCommitVersion] (< `selectionVersion`), cosi' il rollback riconosce e preserva la scelta esplicita.
   */
  fun resetToGpsIfMissing(validPlaceIds: Set<Long>, preCommitVersion: Long): Long = synchronized(lock) {
    val userAlreadyChanged = selectionVersion != preCommitVersion
    if (state.value != Place.GPS_ID && state.value !in validPlaceIds) {
      selectionVersion++
      state.value = Place.GPS_ID
    }
    if (userAlreadyChanged) preCommitVersion else selectionVersion
  }

  /**
   * Rollback atomico della selezione post-commit:
   * - se l'utente non ha toccato la selezione dopo il commit (`version == expectedVersion`), ripristina
   *   [previousPlaceId] se ancora presente in [survivingPlaceIds] (o `GPS_ID`);
   * - se l'utente ha scelto esplicitamente `GPS_ID` o un luogo sopravvissuto, mantiene la sua scelta;
   * - se aveva scelto un luogo dell'account A appena rimosso, ripiega su `GPS_ID`.
   */
  fun rollbackSelection(
    expectedVersion: Long,
    previousPlaceId: Long,
    survivingPlaceIds: Set<Long>,
  ) {
    synchronized(lock) {
      val current = state.value
      if (selectionVersion == expectedVersion) {
        state.value = if (previousPlaceId == Place.GPS_ID || previousPlaceId in survivingPlaceIds) {
          previousPlaceId
        } else {
          Place.GPS_ID
        }
      } else if (current != Place.GPS_ID && current !in survivingPlaceIds) {
        state.value = Place.GPS_ID
      }
    }
  }
}
