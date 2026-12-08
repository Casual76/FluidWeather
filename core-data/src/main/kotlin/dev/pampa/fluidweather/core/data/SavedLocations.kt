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
  suspend fun save(place: Place, expectedWipeGeneration: Long? = null): Boolean {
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
      commit()
      return true
    }
    val observed = expectedWipeGeneration ?: guard.snapshotGeneration()
    return guard.writeIfUnchanged(observed) {
      commit()
      true
    } != null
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
    if (placeId == Place.GPS_ID) return
    dao.remove(placeId)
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
