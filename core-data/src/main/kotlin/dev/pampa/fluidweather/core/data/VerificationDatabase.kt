package dev.pampa.fluidweather.core.data

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.VerificationSemantics
import dev.pampa.fluidweather.core.model.VerificationStore

/**
 * Una previsione in attesa del suo giudizio (fusione, fase 7).
 *
 * [latitude] e [longitude] sono il punto del bundle che l'ha prodotta (colonne nullable, aggiunte
 * dalla migrazione 6->7): le righe di prima non li hanno e si giudicano come sempre finche' non
 * scadono, quelle nuove solo contro i bundle entro 3 km.
 */
@Entity(
  tableName = "pending_predictions",
  primaryKeys = ["providerId", "variable", "targetTimestampMillis", "placeKey", "semanticsVersion"],
  indices = [Index("targetTimestampMillis")],
)
data class PendingPredictionEntity(
  val providerId: String,
  val variable: String,
  val targetTimestampMillis: Long,
  val predictedValue: Double,
  val issuedAtMillis: Long,
  val latitude: Double? = null,
  val longitude: Double? = null,
  @ColumnInfo(defaultValue = "'legacy'") val placeKey: String = "legacy",
  @ColumnInfo(defaultValue = "'legacy'") val semanticsVersion: String = "legacy",
)

/** Un giudizio emesso: errore assoluto contro la mediana delle analisi. */
@Entity(tableName = "forecast_verifications", indices = [Index("variable", "horizonBucket")])
data class ForecastVerificationEntity(
  @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0,
  val providerId: String,
  val variable: String,
  val horizonBucket: String,
  val absoluteError: Double,
  val verifiedAtMillis: Long,
  val latitude: Double? = null,
  val longitude: Double? = null,
  @ColumnInfo(defaultValue = "'legacy'") val semanticsVersion: String = "legacy",
)

@Dao
interface VerificationDao {

  @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
  suspend fun addPending(predictions: List<PendingPredictionEntity>)

  @Query("SELECT * FROM pending_predictions WHERE targetTimestampMillis <= :nowMillis")
  suspend fun duePending(nowMillis: Long): List<PendingPredictionEntity>

  @Query(
    "DELETE FROM pending_predictions WHERE providerId = :providerId AND variable = :variable " +
      "AND targetTimestampMillis = :targetTimestampMillis AND placeKey = :placeKey AND semanticsVersion = :semanticsVersion",
  )
  suspend fun removePending(providerId: String, variable: String, targetTimestampMillis: Long, placeKey: String, semanticsVersion: String)

  @Insert
  suspend fun addVerifications(verifications: List<ForecastVerificationEntity>)

  @Query("SELECT * FROM forecast_verifications WHERE variable = :variable AND horizonBucket = :bucket AND verifiedAtMillis <= :untilMillis")
  suspend fun verificationsFor(variable: String, bucket: String, untilMillis: Long): List<ForecastVerificationEntity>

  /**
   * Fra le prime [limit] righe, quelle piu' vecchie di [beforeMillis]. Si guarda solo la testa perche' la tabella non ha
   * un indice sul tempo, ma gli id crescono con lui: le righe da togliere stanno sempre davanti.
   */
  @Query(
    "DELETE FROM forecast_verifications WHERE verifiedAtMillis < :beforeMillis AND id IN " +
      "(SELECT id FROM forecast_verifications ORDER BY id LIMIT :limit)",
  )
  suspend fun pruneOldest(beforeMillis: Long, limit: Int): Int

  @Query("SELECT * FROM forecast_verifications WHERE verifiedAtMillis BETWEEN :sinceMillis AND :untilMillis ORDER BY verifiedAtMillis ASC")
  suspend fun allSince(sinceMillis: Long, untilMillis: Long): List<ForecastVerificationEntity>

  @Query("DELETE FROM pending_predictions")
  suspend fun clearPending()

  @Query("DELETE FROM forecast_verifications")
  suspend fun clearVerifications()
}

/**
 * L'implementazione Room del magazzino: la matematica dei pesi non sa che esiste. Un giudizio oltre adesso non si legge
 * ([DataAge.CLOCK_SKEW_MILLIS]): col decadimento a emivita peserebbe milioni di volte uno di oggi.
 */
class RoomVerificationStore(
  private val dao: VerificationDao,
  private val clock: () -> Long = System::currentTimeMillis,
) : VerificationStore {

  private fun until() = clock() + DataAge.CLOCK_SKEW_MILLIS

  override suspend fun addPending(predictions: List<PendingPrediction>) {
    if (predictions.isEmpty()) return
    dao.addPending(
      predictions.map {
        PendingPredictionEntity(
          providerId = it.providerId,
          variable = it.variable,
          targetTimestampMillis = it.targetTimestampMillis,
          predictedValue = it.predictedValue,
          issuedAtMillis = it.issuedAtMillis,
          latitude = it.latitude,
          longitude = it.longitude,
          placeKey = it.placeKey,
          semanticsVersion = it.semanticsVersion,
        )
      },
    )
  }

  override suspend fun duePending(nowMillis: Long): List<PendingPrediction> =
    dao.duePending(nowMillis).map {
      PendingPrediction(
        providerId = it.providerId,
        variable = it.variable,
        targetTimestampMillis = it.targetTimestampMillis,
        predictedValue = it.predictedValue,
        issuedAtMillis = it.issuedAtMillis,
        latitude = it.latitude,
        longitude = it.longitude,
        placeKey = it.placeKey,
        semanticsVersion = it.semanticsVersion,
      )
    }

  override suspend fun removePending(predictions: List<PendingPrediction>) {
    for (prediction in predictions) {
      dao.removePending(prediction.providerId, prediction.variable, prediction.targetTimestampMillis, prediction.placeKey, prediction.semanticsVersion)
    }
  }

  override suspend fun addVerifications(verifications: List<ForecastVerification>) {
    if (verifications.isEmpty()) return
    dao.addVerifications(
      verifications.map {
        ForecastVerificationEntity(
          providerId = it.providerId,
          variable = it.variable,
          horizonBucket = it.horizonBucket.name,
          absoluteError = it.absoluteError,
          verifiedAtMillis = it.verifiedAtMillis,
          semanticsVersion = it.semanticsVersion,
        )
      },
    )
  }

  override suspend fun verificationsFor(
    variable: String,
    bucket: HorizonBucket,
  ): List<ForecastVerification> =
    dao.verificationsFor(variable, bucket.name, until()).comparable()

  override suspend fun allVerifications(sinceMillis: Long): List<ForecastVerification> =
    dao.allSince(sinceMillis, until()).comparable()

  /**
   * Butta un pezzo ([PRUNE_CHUNK_ROWS]) delle verifiche piu' vecchie di [KEEP_MILLIS] e dice quante erano: zero, finito.
   *
   * Centottanta giorni, e il numero non e' arbitrario: il punteggio dei provider pesa ogni
   * verifica con un decadimento a emivita quattordici giorni, quindi a centottanta giorni una
   * verifica conta `0,5^12,9`, cioe' lo 0,013% di una di oggi. Potare li' e' aritmeticamente
   * invisibile alla classifica, e la tabella smette di crescere per sempre.
   */
  suspend fun prune(nowMillis: Long): Int = dao.pruneOldest(nowMillis - KEEP_MILLIS, PRUNE_CHUNK_ROWS)

  /** Dati e privacy: via tutto, pendenti comprese. */
  suspend fun clear() {
    dao.clearPending()
    dao.clearVerifications()
  }

  /** Le sole verifiche che misurano ancora la stessa cosa: vedi [VerificationSemantics]. */
  private fun List<ForecastVerificationEntity>.comparable(): List<ForecastVerification> =
    filter { VerificationSemantics.isCurrent(it.variable, it.semanticsVersion) }.map { it.toModel() }

  private fun ForecastVerificationEntity.toModel() = ForecastVerification(
    providerId = providerId,
    variable = variable,
    horizonBucket = HorizonBucket.valueOf(horizonBucket),
    absoluteError = absoluteError,
    verifiedAtMillis = verifiedAtMillis,
    semanticsVersion = semanticsVersion,
  )

  companion object {
    /** Sei mesi: oltre, il decadimento a emivita 14 giorni ha gia' azzerato il peso. */
    const val KEEP_MILLIS: Long = 180L * 24 * 3_600_000L
  }
}
