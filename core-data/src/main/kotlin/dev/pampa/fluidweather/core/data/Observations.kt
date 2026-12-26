package dev.pampa.fluidweather.core.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Observation
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

/** Una segnalazione dell'utente, com'e' stata fatta: la verita' di riferimento che entra da lui. */
@Entity(tableName = "observations", indices = [Index("timestampMillis")])
data class ObservationEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val timestampMillis: Long,
  /** Il name() di ObservedCondition. */
  val condition: String,
  val latitude: Double?,
  val longitude: Double?,
  val placeName: String?,
)

@Dao
interface ObservationDao {

  @Insert
  suspend fun insert(observation: ObservationEntity): Long

  /** Parla a ogni scrittura: chi ascolta richiede [recent] con l'ora di adesso, invece di quella di quando ha cominciato. */
  @Query("SELECT MAX(id) FROM observations")
  fun changes(): Flow<Long?>

  @Query("SELECT * FROM observations WHERE timestampMillis <= :untilMillis ORDER BY timestampMillis DESC LIMIT :limit")
  suspend fun recent(limit: Int, untilMillis: Long): List<ObservationEntity>

  @Query("SELECT * FROM observations WHERE timestampMillis BETWEEN :sinceMillis AND :untilMillis ORDER BY timestampMillis ASC")
  suspend fun since(sinceMillis: Long, untilMillis: Long): List<ObservationEntity>

  @Query("DELETE FROM observations WHERE id = :id")
  suspend fun delete(id: Long)

  @Query("DELETE FROM observations")
  suspend fun deleteAll()

  @Query("SELECT COALESCE(MAX(id), 0) FROM observations")
  suspend fun maxId(): Long

  @Query("DELETE FROM observations WHERE id IN (:ids)")
  suspend fun deleteByIds(ids: Collection<Long>)

  @Transaction
  suspend fun mergeMissing(incoming: List<ObservationEntity>): Set<Long> {
    if (incoming.isEmpty()) return emptySet()
    val existing = since(0L, Long.MAX_VALUE).map { it.dedupKey() }.toHashSet()
    val insertedIds = HashSet<Long>()
    for (entity in incoming) {
      if (existing.add(entity.dedupKey())) {
        insertedIds += insert(entity)
      }
    }
    return insertedIds
  }

  @Transaction
  suspend fun replaceAll(entities: List<ObservationEntity>) {
    deleteAll()
    entities.forEach { insert(it) }
  }

  /**
   * Rollback atomico per ID primari in un'unica transazione SQLite: elimina ESATTAMENTE le righe
   * inserite da [mergeMissing] (`insertedIds`), senza toccare ne' le righe preesistenti (incluse
   * eventuali righe duplicate per chiave gia' eliminate dall'utente) ne' eventuali nuove righe
   * aggiunte concorrentemente dopo il commit (anche se con chiave identica).
   */
  @Transaction
  suspend fun rollbackRestored(insertedIds: Set<Long>) {
    if (insertedIds.isEmpty()) return
    insertedIds.chunked(500).forEach { chunk -> deleteByIds(chunk) }
  }

  /**
   * Fallback crash-recovery se il processo muore subito dopo `mergeMissing` prima che gli
   * `insertedIds` siano persistiti nel WAL: elimina solo le righe con `id > minExclusiveId`
   * la cui chiave coincide con una voce del backup ([written]), senza toccare mai righe preesistenti.
   */
  @Transaction
  suspend fun rollbackRestoredSince(minExclusiveId: Long, written: List<ObservationEntity>) {
    if (written.isEmpty()) return
    val writtenKeys = written.map { it.dedupKey() }.toHashSet()
    val idsToDelete = since(0L, Long.MAX_VALUE)
      .filter { it.id > minExclusiveId && it.dedupKey() in writtenKeys }
      .map { it.id }
    if (idsToDelete.isEmpty()) return
    idsToDelete.chunked(500).forEach { chunk -> deleteByIds(chunk) }
  }
}

private data class ObservationDedupKey(
  val timestampMillis: Long,
  val condition: String,
  val latitudeBits: Long?,
  val longitudeBits: Long?,
  val placeName: String?,
)

private fun Double.canonicalBits(): Long =
  java.lang.Double.doubleToLongBits(if (this == 0.0) 0.0 else this)

private fun ObservationEntity.dedupKey(): ObservationDedupKey = ObservationDedupKey(
  timestampMillis = timestampMillis,
  condition = condition,
  latitudeBits = latitude?.takeIf { it.isFinite() }?.canonicalBits(),
  longitudeBits = longitude?.takeIf { it.isFinite() }?.canonicalBits(),
  placeName = placeName?.trim()?.takeIf { it.isNotEmpty() },
)

/**
 * L'archivio delle osservazioni: poche righe, ma sono le uniche scritte da un essere umano. Quelle oltre adesso non si leggono
 * ([DataAge.CLOCK_SKEW_MILLIS]); chi le copia o le conta passa [Long.MAX_VALUE] e le ha tutte.
 *
 * Portano l'ora dei servizi: [phoneAhead] dice di quanto il telefono e' avanti. Fatta col telefono avanti di un giorno, una
 * segnalazione sparirebbe dall'elenco per tornarci il giorno dopo.
 */
class ObservationRepository(
  private val dao: ObservationDao,
  private val wipeGuard: DataWipeGuard? = null,
  private val provisionalGate: StateFlow<Boolean>? = null,
  private val clock: () -> Long = System::currentTimeMillis,
  private val phoneAhead: () -> Long = { 0L },
) {

  private fun until() = clock() - phoneAhead() + DataAge.CLOCK_SKEW_MILLIS

  private fun latest(limit: Int): Flow<List<ObservationEntity>> = dao.changes().map { dao.recent(limit, until()) }

  /**
   * Flusso reattivo usato da UI (`ReportScreen`) e tool Aria (`osservazioni_recenti`): mentre
   * [provisionalGate] e' `true` (ripristino backup provvisorio o rollback in sospeso) sospende le
   * emissioni via `flatMapLatest` e al rilascio rilegge sempre da zero su Room.
   */
  @OptIn(ExperimentalCoroutinesApi::class)
  fun recent(limit: Int = 10): Flow<List<Observation>> = if (provisionalGate == null) {
    latest(limit).map { list -> list.mapNotNull { it.toModel() } }
  } else {
    provisionalGate.flatMapLatest { provisional ->
      if (provisional) {
        emptyFlow()
      } else {
        latest(limit).map { list ->
          if (provisionalGate.value) null else list.mapNotNull { it.toModel() }
        }.filterNotNull()
      }
    }
  }

  suspend fun since(sinceMillis: Long, untilMillis: Long = until()): List<Observation> =
    dao.since(sinceMillis, untilMillis).mapNotNull { it.toModel() }

  suspend fun allForBackup(): List<Observation> = dao.since(0L, Long.MAX_VALUE).map {
    it.toModel() ?: throw IOException("Segnalazione illeggibile")
  }

  suspend fun snapshotWipeGeneration(): Long? = wipeGuard?.snapshotGeneration()

  /**
   * Registra una segnalazione utente serializzandola su [wipeGuard]: impedisce che un inserimento
   * locale concorrente cada fra `maxId()` e `mergeAll()` durante un ripristino backup o resusciti
   * righe durante un wipe.
   */
  suspend fun record(
    condition: ObservedCondition,
    timestampMillis: Long,
    latitude: Double?,
    longitude: Double?,
    placeName: String?,
  ): Observation {
    val guard = wipeGuard
    return if (guard == null) {
      insertRow(condition, timestampMillis, latitude, longitude, placeName)
    } else {
      guard.withWipeState { insertRow(condition, timestampMillis, latitude, longitude, placeName) }
    }
  }

  /**
   * Variante protetta da generazione wipe: se tra la lettura delle coordinate/localita' e il
   * salvataggio e' passato un wipe (`expectedWipeGeneration` non corrisponde piu'), scarta la
   * scrittura e restituisce `null` senza mai reinserire coordinate pre-wipe.
   */
  suspend fun recordIfUnchanged(
    condition: ObservedCondition,
    timestampMillis: Long,
    latitude: Double?,
    longitude: Double?,
    placeName: String?,
    expectedWipeGeneration: Long?,
    validateInsideGuard: () -> Boolean = { true },
  ): Observation? {
    val guard = wipeGuard ?: return if (validateInsideGuard()) {
      insertRow(condition, timestampMillis, latitude, longitude, placeName)
    } else {
      null
    }
    return if (expectedWipeGeneration != null) {
      guard.writeIfUnchanged(expectedWipeGeneration) {
        if (!validateInsideGuard()) return@writeIfUnchanged null
        insertRow(condition, timestampMillis, latitude, longitude, placeName)
      }
    } else {
      guard.withWipeState {
        if (!validateInsideGuard()) return@withWipeState null
        insertRow(condition, timestampMillis, latitude, longitude, placeName)
      }
    }
  }

  private suspend fun insertRow(
    condition: ObservedCondition,
    phoneMillis: Long,
    latitude: Double?,
    longitude: Double?,
    placeName: String?,
  ): Observation {
    val timestampMillis = phoneMillis - phoneAhead()
    val id = dao.insert(
      ObservationEntity(
        timestampMillis = timestampMillis,
        condition = condition.name,
        latitude = latitude,
        longitude = longitude,
        placeName = placeName,
      ),
    )
    return Observation(id, timestampMillis, condition, latitude, longitude, placeName)
  }

  suspend fun delete(id: Long) {
    deleteIfValid(id)
  }

  /**
   * Elimina l'osservazione [id] verificando [expectedWipeGeneration] e [validateInsideGuard] DENTRO
   * l'unico acquisto di `wipeGuard` (zero annidamento di mutex non rientrante!).
   */
  suspend fun deleteIfValid(
    id: Long,
    expectedWipeGeneration: Long? = null,
    validateInsideGuard: () -> Boolean = { true },
  ): Boolean {
    val guard = wipeGuard ?: run {
      if (!validateInsideGuard()) return false
      dao.delete(id)
      return true
    }
    return if (expectedWipeGeneration != null) {
      guard.writeIfUnchanged(expectedWipeGeneration) {
        if (!validateInsideGuard()) return@writeIfUnchanged false
        dao.delete(id)
        true
      } == true
    } else {
      guard.withWipeState {
        if (!validateInsideGuard()) return@withWipeState false
        dao.delete(id)
        true
      }
    }
  }

  suspend fun clear() = dao.deleteAll()

  /**
   * Unisce in una sola transazione Room le osservazioni non ancora presenti, confrontando anche le
   * coordinate (normalizzate) cosi' due segnalazioni coeve in posti diversi non vengono fuse.
   * Restituisce gli ID primari esattamente inseriti da questa chiamata (usati dal rollback atomico).
   */
  suspend fun mergeAll(observations: List<Observation>): Set<Long> {
    val entities = observations.map { obs ->
      ObservationEntity(
        timestampMillis = obs.timestampMillis,
        condition = obs.condition.name,
        latitude = obs.latitude?.takeIf { it.isFinite() },
        longitude = obs.longitude?.takeIf { it.isFinite() },
        placeName = obs.placeName?.trim()?.takeIf { it.isNotEmpty() },
      )
    }
    return dao.mergeMissing(entities)
  }

  /** Sostituisce atomicamente tutte le osservazioni preservando gli ID originali (usato nel rollback di un ripristino fallito). */
  suspend fun replaceAll(observations: List<Observation>) {
    dao.replaceAll(observations.toEntities(preserveId = true))
  }

  suspend fun maxId(): Long = dao.maxId()

  /** Rollback atomico per ID primari: rimuove solo le righe inserite da [mergeAll]. */
  suspend fun rollbackRestored(insertedIds: Set<Long>) {
    dao.rollbackRestored(insertedIds)
  }

  /** Fallback crash-recovery: rimuove le sole righe con `id > minExclusiveId` appartenenti a [written]. */
  suspend fun rollbackRestoredSince(minExclusiveId: Long, written: List<Observation>) {
    dao.rollbackRestoredSince(minExclusiveId, written.toEntities(preserveId = false))
  }

  private fun List<Observation>.toEntities(preserveId: Boolean): List<ObservationEntity> = map { obs ->
    ObservationEntity(
      id = if (preserveId) obs.id.coerceAtLeast(0L) else 0L,
      timestampMillis = obs.timestampMillis,
      condition = obs.condition.name,
      latitude = obs.latitude?.takeIf { it.isFinite() },
      longitude = obs.longitude?.takeIf { it.isFinite() },
      placeName = obs.placeName?.trim()?.takeIf { it.isNotEmpty() },
    )
  }

  private fun ObservationEntity.toModel(): Observation? {
    val parsed = runCatching { ObservedCondition.valueOf(condition) }.getOrNull() ?: return null
    return Observation(id, timestampMillis, parsed, latitude, longitude, placeName)
  }
}
