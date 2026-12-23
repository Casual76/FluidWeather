package dev.pampa.fluidweather.core.data

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import kotlin.math.abs
import kotlin.math.cos
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Quante righe toglie una potatura per volta: poche decine di millisecondi. Un `DELETE` solo su un anno di campioni
 * terrebbe fermo chiunque voglia scrivere nel database per tutto il tempo.
 */
const val PRUNE_CHUNK_ROWS: Int = 5_000

/**
 * L'unico punto da cui si scrive e si legge l'archivio barometrico. Ogni lettura si ferma ad adesso: vedi
 * [DataAge.CLOCK_SKEW_MILLIS].
 */
class PressureRepository(private val dao: PressureDao, private val clock: () -> Long = System::currentTimeMillis) {

  private fun until() = clock() + DataAge.CLOCK_SKEW_MILLIS

  suspend fun record(samples: List<PressureSample>) {
    if (samples.isEmpty()) return
    dao.insertAll(samples.map { it.toEntity() })
  }

  suspend fun samplesSince(sinceMillis: Long): List<PressureSample> =
    dao.samplesSince(sinceMillis, until()).map { it.toModel() }

  /** Tutto l'archivio com'e', per esportarlo. */
  suspend fun allSamples(): List<PressureSample> = dao.samplesSince(Long.MIN_VALUE, Long.MAX_VALUE).map { it.toModel() }

  /** Campioni aggregati ogni 30 minuti (escluso transito ad alta confidenza) per il fit marea S1/S2. */
  suspend fun halfHourlyStationarySamplesSince(sinceMillis: Long): List<PressureSample> =
    dao.halfHourlyStationarySamplesSince(sinceMillis, until()).map { it.toModel() }

  /** Room ridice le stesse righe a ogni scrittura, anche quando [prune] ne toglie di vecchie: si parla solo se cambiano. */
  fun latest(limit: Int): Flow<List<PressureSample>> =
    dao.changes().map { dao.latest(limit, until()) }.distinctUntilChanged().map { entities -> entities.map { it.toModel() } }

  fun count(): Flow<Long> = dao.count()

  /** La media oraria della pressione di stazione dall'istante dato a oggi; null se non c'e' nulla. */
  suspend fun averageStationPressureSince(sinceMillis: Long): Double? =
    dao.averageHourlyPressureSince(sinceMillis, until())

  /** Da quando l'archivio parla: serve a sapere se la normale ha abbastanza storia dietro. */
  suspend fun oldestSampleMillis(): Long? = dao.oldestTimestamp()

  /** L'ultima lettura in archivio: il segno vitale del campionamento (vedi SamplingHealth). */
  suspend fun latestSampleMillis(): Long? = dao.newestTimestamp(until())

  /** Ci sono letture prese col telefono avanti: vedi [redate]. */
  suspend fun hasFutureSamples(): Boolean = dao.newestTimestamp(Long.MAX_VALUE).let { it != null && it > until() }

  /**
   * Rimette al loro posto le letture prese con l'ora sbagliata: accanto a ognuna c'e' il tempo dall'accensione, che il
   * quadrante non tocca. Il telefono e' acceso da [bootedAtMillis] ed e' la sua accensione [bootCount]; per quelle di prima fa
   * fede quello che dice la maggior parte delle loro letture. Se non e' chiaro restano dove sono, e nessuno le legge.
   */
  suspend fun redate(bootedAtMillis: Long, bootCount: Int?) {
    if (bootCount != null) dao.redate(bootCount, bootedAtMillis, DataAge.CLOCK_SKEW_MILLIS)
    for (boot in dao.bootsAfter(until())) {
      bootedAt(boot)?.let { dao.redate(boot, it, DataAge.CLOCK_SKEW_MILLIS) }
    }
  }

  private suspend fun bootedAt(bootCount: Int): Long? {
    val guesses = dao.bootGuesses(bootCount, until())
    val best = guesses.maxByOrNull { it.readings }?.bootedAtMillis ?: return null
    val agreeing = guesses.filter { abs(it.bootedAtMillis - best) <= DataAge.CLOCK_SKEW_MILLIS }.sumOf { it.readings }
    return best.takeIf { agreeing * 2 > guesses.sumOf { it.readings } }
  }

  /**
   * Toglie le letture ancora «di domani» dopo [redate], quando l'ora del telefono e' confermata: non si sa piu' di quando sono, e
   * arrivato quel giorno si mescolerebbero a quelle buone.
   */
  suspend fun dropFuture() = dao.deleteNewerThan(until())

  /** I campioni di una raffica, per id: serve a ritentare una stima di taratura gia' raccolta. */
  suspend fun samplesOfBurst(burstId: String): List<PressureSample> =
    dao.samplesOfBurst(burstId).map { it.toModel() }

  /**
   * La quota di un punto: la mediana delle ultime misure entro [radiusMeters]. Al chiuso una sola puo' sbagliare di cinquanta
   * metri, e un paese in salita ha piu' di una quota: se e' sola, o se non vanno d'accordo, vale quella che si sa gia' proprio di
   * li' ([known]). La prima misura di un posto nuovo vale; accanto a uno che si conosce, si aspetta la seconda. Senza misure,
   * quella tenuta da parte per quando i campioni sono scaduti.
   */
  suspend fun altitudeNear(latitude: Double, longitude: Double, radiusMeters: Double, known: BarometerBaseline? = null): Double? {
    val north = radiusMeters / METERS_PER_DEGREE
    val east = north / cos(Math.toRadians(latitude)).coerceAtLeast(0.01)
    val altitudes = dao.samplesWithAltitude(latitude - north, latitude + north, longitude - east, longitude + east, ALTITUDE_MEASURES)
      .mapNotNull { it.altitudeMeters }.sorted()
    if (altitudes.isEmpty()) return known?.altitudeAt(latitude, longitude)
    val alone = altitudes.first() == altitudes.last()
    val spread = altitudes[altitudes.size * 9 / 10] - altitudes[altitudes.size / 10]
    if (!alone && spread <= BarometerBaselineStore.SNAP_METERS) return (altitudes[(altitudes.size - 1) / 2] + altitudes[altitudes.size / 2]) / 2
    return known?.altitudeWithin(GroundPoint.OWN_METERS, latitude, longitude)
      ?: altitudes.first().takeIf { alone && known?.altitudeWithin(GroundPoint.SPOT_METERS, latitude, longitude) == null }
  }

  /** Dati e privacy: l'archivio intero. */
  suspend fun clear() = dao.deleteOlderThan(Long.MAX_VALUE)

  /** Butta un pezzo ([PRUNE_CHUNK_ROWS]) dei campioni piu' vecchi di [KEEP_MILLIS] e dice quanti erano: zero, finito. */
  suspend fun prune(nowMillis: Long): Int = dao.deleteOldest(nowMillis - KEEP_MILLIS, PRUNE_CHUNK_ROWS)

  companion object {
    /**
     * Trenta giorni di campioni grezzi.
     *
     * La finestra piu' lunga che qualcuno chiede davvero e' sette giorni (la pagina Pressione); il
     * nowcast ne usa ventiquattro ore. Trenta e' quattro volte la piu' lunga, e sopra c'e' un
     * tetto da dichiarare invece che da scoprire: in modalita' massima sono 288 passaggi al giorno
     * per 30 letture a raffica, cioe' ~8.600 righe al giorno, ~260.000 righe e qualche decina di
     * megabyte. La memoria lunga dell'app non sta qui: sta nell'archivio dell'apprendimento, che
     * tiene due anni di vettori gia' ridotti.
     */
    const val KEEP_MILLIS: Long = 30L * 24 * 3_600_000L

    private const val METERS_PER_DEGREE = 111_195.0
    private const val ALTITUDE_MEASURES = 300
  }

  private fun PressureSample.toEntity() = PressureSampleEntity(
    timestampMillis = timestampMillis,
    pressureHpa = pressureHpa,
    source = source.name,
    burstId = burstId,
    altitudeMeters = altitudeMeters,
    latitude = latitude,
    longitude = longitude,
    activity = activity.name,
    activityConfidence = activityConfidence,
    elapsedRealtimeNanos = elapsedRealtimeNanos,
    bootCount = bootCount,
    verticalAccuracyMeters = verticalAccuracyMeters,
    speedMetersPerSecond = speedMetersPerSecond,
    horizontalAccuracyMeters = horizontalAccuracyMeters,
  )

  private fun PressureSampleEntity.toModel() = PressureSample(
    timestampMillis = timestampMillis,
    pressureHpa = pressureHpa,
    // Un name() che non esiste piu' (refactor futuro) degrada al valore neutro invece di rompere
    // la lettura di un archivio che l'utente ha accumulato per mesi.
    source = runCatching { SampleSource.valueOf(source) }.getOrDefault(SampleSource.PERIODIC),
    burstId = burstId,
    altitudeMeters = altitudeMeters,
    latitude = latitude,
    longitude = longitude,
    activity = runCatching { ActivityKind.valueOf(activity) }.getOrDefault(ActivityKind.UNKNOWN),
    activityConfidence = activityConfidence,
    elapsedRealtimeNanos = elapsedRealtimeNanos,
    bootCount = bootCount,
    verticalAccuracyMeters = verticalAccuracyMeters,
    speedMetersPerSecond = speedMetersPerSecond,
    horizontalAccuracyMeters = horizontalAccuracyMeters,
  )
}
