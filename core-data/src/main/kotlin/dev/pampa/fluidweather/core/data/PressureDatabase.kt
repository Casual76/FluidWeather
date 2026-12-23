package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.pampa.fluidweather.core.model.GroundPoint
import java.io.IOException
import kotlinx.coroutines.flow.Flow

/**
 * Una riga per lettura del sensore, raffiche comprese: e' l'archivio grezzo su cui il banco di
 * prova rigioca la storia. Le colonne sono piatte (niente TypeConverter) perche' un export deve
 * restare leggibile con qualunque strumento apra un SQLite.
 */
@Entity(tableName = "pressure_samples", indices = [Index("timestampMillis")])
data class PressureSampleEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val timestampMillis: Long,
  val pressureHpa: Double,
  /** Il name() di SampleSource; stringa e non ordinal, cosi' l'archivio sopravvive ai refactor. */
  val source: String,
  val burstId: String?,
  val altitudeMeters: Double?,
  val latitude: Double?,
  val longitude: Double?,
  /** Il name() di ActivityKind. */
  val activity: String,
  val activityConfidence: Int?,
  val elapsedRealtimeNanos: Long? = null,
  val bootCount: Int? = null,
  val verticalAccuracyMeters: Double? = null,
  val speedMetersPerSecond: Double? = null,
  val horizontalAccuracyMeters: Double? = null,
)

/** Un possibile inizio di un'accensione, e quante letture lo dicono. */
data class BootGuess(val bootedAtMillis: Long, val readings: Int)

@Dao
interface PressureDao {

  @Insert
  suspend fun insertAll(samples: List<PressureSampleEntity>)

  @Query("SELECT * FROM pressure_samples WHERE timestampMillis BETWEEN :sinceMillis AND :untilMillis ORDER BY timestampMillis ASC")
  suspend fun samplesSince(sinceMillis: Long, untilMillis: Long): List<PressureSampleEntity>

  /**
   * Serie compatta (al piu' 1 punto ogni 30 minuti, <= 1.440 righe su 30 giorni invece di ~260.000
   * campioni grezzi) gia' filtrata dai campioni in transito ad alta confidenza: serve alla stima
   * armonica delle maree barometriche S1/S2 senza scansionare decine di MB sul percorso caldo.
   */
  @Query(
    "SELECT 0 AS id, " +
      "CAST(AVG(timestampMillis) AS INTEGER) AS timestampMillis, " +
      "AVG(pressureHpa) AS pressureHpa, " +
      "'PERIODIC' AS source, " +
      "NULL AS burstId, " +
      "AVG(altitudeMeters) AS altitudeMeters, " +
      "AVG(latitude) AS latitude, " +
      "CASE WHEN MAX(longitude) - MIN(longitude) > 180.0 THEN NULL ELSE AVG(longitude) END AS longitude, " +
      "'UNKNOWN' AS activity, " +
      "NULL AS activityConfidence, " +
      "NULL AS elapsedRealtimeNanos, " +
      "NULL AS bootCount, " +
      "AVG(verticalAccuracyMeters) AS verticalAccuracyMeters, " +
      "NULL AS speedMetersPerSecond, " +
      "MAX(horizontalAccuracyMeters) AS horizontalAccuracyMeters " +
      "FROM pressure_samples " +
      "WHERE timestampMillis BETWEEN :sinceMillis AND :untilMillis " +
      "AND NOT (activity IN ('IN_VEHICLE', 'ON_BICYCLE') AND COALESCE(activityConfidence, 0) >= 50) " +
      "GROUP BY timestampMillis / 1800000 " +
      "ORDER BY timestampMillis ASC",
  )
  suspend fun halfHourlyStationarySamplesSince(sinceMillis: Long, untilMillis: Long): List<PressureSampleEntity>

  /** Parla a ogni scrittura: chi ascolta richiede [latest] con l'ora di adesso, invece di quella di quando ha cominciato. */
  @Query("SELECT MAX(id) FROM pressure_samples")
  fun changes(): Flow<Long?>

  @Query("SELECT * FROM pressure_samples WHERE timestampMillis <= :untilMillis ORDER BY timestampMillis DESC LIMIT :limit")
  suspend fun latest(limit: Int, untilMillis: Long): List<PressureSampleEntity>

  @Query("SELECT COUNT(*) FROM pressure_samples")
  fun count(): Flow<Long>

  /**
   * La media oraria della pressione di stazione su una finestra: la materia prima della normale.
   *
   * Media *delle medie orarie*, non media dei campioni: in sorveglianza il telefono legge ogni
   * minuto e in modalita' minima ogni venti, quindi una media grezza peserebbe le ore agitate
   * dieci volte piu' di quelle tranquille — e la normale racconterebbe il campionamento invece
   * del clima.
   */
  @Query(
    "SELECT AVG(oraria) FROM (SELECT AVG(pressureHpa) AS oraria FROM pressure_samples " +
      "WHERE timestampMillis BETWEEN :sinceMillis AND :untilMillis GROUP BY timestampMillis / 3600000)",
  )
  suspend fun averageHourlyPressureSince(sinceMillis: Long, untilMillis: Long): Double?

  @Query("SELECT MIN(timestampMillis) FROM pressure_samples")
  suspend fun oldestTimestamp(): Long?

  @Query("SELECT MAX(timestampMillis) FROM pressure_samples WHERE timestampMillis <= :untilMillis")
  suspend fun newestTimestamp(untilMillis: Long): Long?

  /** Le letture dell'accensione [bootCount], cominciata a [bootedAtMillis], la cui data non torna col tempo passato da allora. */
  @Query(
    "UPDATE pressure_samples SET timestampMillis = :bootedAtMillis + elapsedRealtimeNanos / 1000000 " +
      "WHERE bootCount = :bootCount AND elapsedRealtimeNanos IS NOT NULL " +
      "AND ABS(timestampMillis - :bootedAtMillis - elapsedRealtimeNanos / 1000000) > :toleranceMillis",
  )
  suspend fun redate(bootCount: Int, bootedAtMillis: Long, toleranceMillis: Long): Int

  @Query(
    "SELECT DISTINCT bootCount FROM pressure_samples WHERE timestampMillis > :untilMillis " +
      "AND bootCount IS NOT NULL AND elapsedRealtimeNanos IS NOT NULL",
  )
  suspend fun bootsAfter(untilMillis: Long): List<Int>

  /**
   * Quando puo' essere cominciata l'accensione [bootCount], minuto per minuto secondo le sue letture. Non vale un inizio che
   * metterebbe la sua ultima lettura oltre [untilMillis]: e' del telefono avanti.
   */
  @Query(
    "SELECT MAX(timestampMillis - elapsedRealtimeNanos / 1000000) AS bootedAtMillis, COUNT(*) AS readings FROM pressure_samples " +
      "WHERE bootCount = :bootCount AND elapsedRealtimeNanos IS NOT NULL AND timestampMillis - elapsedRealtimeNanos / 1000000 + " +
      "(SELECT MAX(elapsedRealtimeNanos) / 1000000 FROM pressure_samples WHERE bootCount = :bootCount) <= :untilMillis " +
      "GROUP BY (timestampMillis - elapsedRealtimeNanos / 1000000) / 60000",
  )
  suspend fun bootGuesses(bootCount: Int, untilMillis: Long): List<BootGuess>

  @Query("DELETE FROM pressure_samples WHERE timestampMillis > :afterMillis")
  suspend fun deleteNewerThan(afterMillis: Long)

  /**
   * Le ultime quote misurate dentro un riquadro, senza quelle prese in viaggio o con una posizione di sole celle. La misura del
   * GPS porta il suo errore; una quota copiata da un altro campione no, e copiarla ancora la porterebbe di paese in paese. Un
   * campione per misura: chi sta fermo ripete la stessa per un'ora, trenta letture a passata, e le ultime trecento letture sono
   * tre misure.
   */
  @Query(
    "SELECT * FROM pressure_samples WHERE altitudeMeters IS NOT NULL AND verticalAccuracyMeters <= ${GroundPoint.MAX_VERTICAL_ERROR_METERS} " +
      "AND latitude BETWEEN :south AND :north AND longitude BETWEEN :west AND :east " +
      "AND COALESCE(horizontalAccuracyMeters, 0) <= ${GroundPoint.SPOT_METERS} " +
      "AND NOT (activity IN ('IN_VEHICLE', 'ON_BICYCLE') AND COALESCE(activityConfidence, 0) >= 50) " +
      "GROUP BY altitudeMeters, timestampMillis / 3600000 ORDER BY timestampMillis DESC LIMIT :limit",
  )
  suspend fun samplesWithAltitude(south: Double, north: Double, west: Double, east: Double, limit: Int): List<PressureSampleEntity>

  @Query("SELECT * FROM pressure_samples WHERE burstId = :burstId ORDER BY timestampMillis ASC")
  suspend fun samplesOfBurst(burstId: String): List<PressureSampleEntity>

  @Query("DELETE FROM pressure_samples WHERE timestampMillis < :beforeMillis")
  suspend fun deleteOlderThan(beforeMillis: Long)

  /** Come [deleteOlderThan], ma al piu' [limit] righe: chi ha l'app da mesi ne ha milioni. */
  @Query(
    "DELETE FROM pressure_samples WHERE id IN " +
      "(SELECT id FROM pressure_samples WHERE timestampMillis < :beforeMillis ORDER BY timestampMillis LIMIT :limit)",
  )
  suspend fun deleteOldest(beforeMillis: Long, limit: Int): Int
}

@Database(
  entities = [
    PressureSampleEntity::class,
    PendingPredictionEntity::class,
    ForecastVerificationEntity::class,
    SavedLocationEntity::class,
    NowcastVerdictEntity::class,
    ObservationEntity::class,
    NowcastIssueEntity::class,
    NowcastOutcomeEntity::class,
    RainEventPendingEntity::class,
    RainEventVerificationEntity::class,
  ],
  version = 11,
  exportSchema = true,
)
abstract class FluidWeatherDatabase : RoomDatabase() {

  abstract fun pressureDao(): PressureDao

  abstract fun verificationDao(): VerificationDao

  abstract fun savedLocationsDao(): SavedLocationsDao

  abstract fun nowcastHistoryDao(): NowcastHistoryDao

  abstract fun observationDao(): ObservationDao

  abstract fun learningDao(): LearningDao

  abstract fun rainEventDao(): RainEventDao

  /**
   * Barriera di durabilita' fisica su SQLite: forza un checkpoint WAL sincronizzato (`FULL`) e
   * verifica `busy == 0` e `checkpointed == log` prima di ritirare un marker di wipe o un journal
   * WAL dell'app. Impedisce che una perdita improvvisa di corrente su Android WAL (`synchronous=NORMAL`)
   * annulli le `DELETE` appena eseguite dopo la rimozione del marker di recupero.
   */
  fun syncToDiskStrict() {
    val db = openHelper.writableDatabase
    db.query("PRAGMA wal_checkpoint(FULL)").use { cursor ->
      if (cursor.moveToFirst()) {
        val busy = cursor.getInt(0)
        val logFrames = cursor.getInt(1)
        val checkpointedFrames = cursor.getInt(2)
        if (busy != 0 || (logFrames >= 0 && checkpointedFrames < logFrames)) {
          throw IOException(
            "Checkpoint SQLite incompleto (busy=$busy, log=$logFrames, checkpointed=$checkpointedFrames)",
          )
        }
      }
    }
  }

  companion object {
    private val DURABLE_SYNC_CALLBACK = object : Callback() {
      override fun onOpen(db: SupportSQLiteDatabase) {
        // Su Android API 30+ (minSdk = 31), `execPerConnectionSQL` applica `PRAGMA synchronous = FULL`
        // a OGNI connessione del pool WAL (non solo a quella aperta da `onOpen`), garantendo `fsync`
        // su ogni commit anche in caso di blackout subito dopo una `DELETE`.
        if (db.isExecPerConnectionSQLSupported) {
          db.execPerConnectionSQL("PRAGMA synchronous = FULL", null)
        } else {
          db.query("PRAGMA synchronous = FULL").use { it.moveToFirst() }
        }
      }
    }

    fun build(context: Context): FluidWeatherDatabase = buildWithName(context, "fluidweather.db")

    /** Costruttore interno condiviso con i test di durabilita' su file WAL reale. */
    fun buildForName(context: Context, name: String): FluidWeatherDatabase = buildWithName(context, name)

    private fun buildWithName(context: Context, name: String): FluidWeatherDatabase =
      // Niente `fallbackToDestructiveMigration()`: c'era, contro il suo stesso commento, e
      // rendeva "gratis" ogni cambio di schema perche' cancellava in silenzio l'archivio
      // barometrico di chiunque. Ora un cambio di versione senza migrazione fa fallire l'apertura
      // in sviluppo, che e' il momento giusto per accorgersene.
      //
      // La versione 7 e' la prima con una migrazione vera (`MIGRATION_6_7`): crea le tabelle
      // della verifica onesta della pioggia e aggiunge colonne, e basta. Non tocca i dati di
      // prima — letture, verifiche, pesi della fusione, classifica generale, apprendimento —
      // perche' chi aggiorna da 1.4.5 ha mesi di barometro che non si riscrivono. Dalla 7 in poi
      // ogni cambio di schema porta la sua migrazione, e la sua fotografia in `schemas/`.
      Room.databaseBuilder(context, FluidWeatherDatabase::class.java, name)
        .addMigrations(*ALL_MIGRATIONS)
        .addCallback(DURABLE_SYNC_CALLBACK)
        // Il declassamento e' l'unico caso in cui cancellare e' l'unica cosa che si puo' fare:
        // uno schema del futuro non si riporta indietro, e chi installa un APK piu' vecchio dal
        // Pampa Store si troverebbe altrimenti un'app che non apre nemmeno il database — e ogni
        // chiamata che fallisce dentro un runCatching, cioe' un'app viva che non sa piu' niente.
        .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
        .build()
  }
}
