package dev.pampa.fluidweather.core.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord

/**
 * Un verdetto del nowcast, com'era: lo storico che la pagina mostra e la pagella giudichera'.
 * [variant] e' la colonna della migrazione 6->7: "ind" (l'indipendente, tutto lo storico di prima)
 * o una variante registrata accanto.
 */
@Entity(tableName = "nowcast_verdicts")
data class NowcastVerdictEntity(
  @PrimaryKey val timestampMillis: Long,
  val probability01: Double,
  val probability13: Double,
  val probability36: Double,
  val level: String,
  @ColumnInfo(defaultValue = "ind") val variant: String = "ind",
)

@Dao
interface NowcastHistoryDao {

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insert(record: NowcastVerdictEntity)

  @Query("SELECT * FROM nowcast_verdicts WHERE timestampMillis BETWEEN :sinceMillis AND :untilMillis ORDER BY timestampMillis ASC")
  suspend fun since(sinceMillis: Long, untilMillis: Long): List<NowcastVerdictEntity>

  @Query("SELECT MAX(timestampMillis) FROM nowcast_verdicts WHERE timestampMillis <= :untilMillis")
  suspend fun latestMillis(untilMillis: Long): Long?

  @Query("DELETE FROM nowcast_verdicts WHERE timestampMillis < :beforeMillis")
  suspend fun pruneOlderThan(beforeMillis: Long)

  @Query("DELETE FROM nowcast_verdicts WHERE timestampMillis > :afterMillis")
  suspend fun deleteNewerThan(afterMillis: Long)
}

/**
 * Lo storico dei verdetti. [record] scrive al piu' uno ogni [MIN_GAP_MILLIS]: il ciclo in
 * background e la home calcolano lo stesso verdetto a pochi secondi di distanza, e due punti
 * sovrapposti non raccontano niente in piu'. I verdetti oltre adesso non si leggono: vedi [DataAge.CLOCK_SKEW_MILLIS].
 */
class NowcastHistoryStore(private val dao: NowcastHistoryDao, private val clock: () -> Long = System::currentTimeMillis) {

  suspend fun record(record: NowcastVerdictRecord): Boolean {
    val latest = dao.latestMillis(record.timestampMillis + DataAge.CLOCK_SKEW_MILLIS)
    if (latest != null && record.timestampMillis - latest < MIN_GAP_MILLIS) return false
    dao.insert(
      NowcastVerdictEntity(
        timestampMillis = record.timestampMillis,
        probability01 = record.probability01,
        probability13 = record.probability13,
        probability36 = record.probability36,
        level = record.level,
        variant = record.variant,
      ),
    )
    return true
  }

  suspend fun since(sinceMillis: Long): List<NowcastVerdictRecord> =
    dao.since(sinceMillis, clock() + DataAge.CLOCK_SKEW_MILLIS).map {
      NowcastVerdictRecord(it.timestampMillis, it.probability01, it.probability13, it.probability36, it.level, it.variant)
    }

  /** Toglie i verdetti dati col telefono avanti: arrivato quel giorno sembrerebbero di allora. */
  suspend fun dropFuture() = dao.deleteNewerThan(clock() + DataAge.CLOCK_SKEW_MILLIS)

  suspend fun prune(nowMillis: Long) {
    dao.pruneOlderThan(nowMillis - KEEP_MILLIS)
  }

  suspend fun clear() {
    dao.pruneOlderThan(Long.MAX_VALUE)
  }

  companion object {
    const val MIN_GAP_MILLIS: Long = 10 * 60_000L

    /** Sessanta giorni: la pagella vuole storia, la pagina ventiquattro ore. */
    const val KEEP_MILLIS: Long = 60L * 24 * 3_600_000L
  }
}
