package dev.pampa.fluidweather.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le finestre di ritenzione degli archivi.
 *
 * Le quattro funzioni di potatura erano tutte scritte e **nessuna aveva un chiamante**:
 * `pressure_samples` cresceva per sempre, ed e' proprio l'archivio su cui vive l'offline. Qui si
 * verifica che la potatura tagli dove dice di tagliare, e che i numeri scelti abbiano ancora il
 * loro motivo se qualcuno li tocca.
 */
class RetentionTest {

  private val adesso = 1_781_517_600_000L
  private val giorno = 24 * 3_600_000L

  /** Registra i tagli chiesti; [vecchie] e' quante righe da togliere finge di avere. */
  private class DaoSpia(private var vecchie: Int = 0) : PressureDao {
    var tagliatoPrimaDi: Long? = null
    val pezzi = mutableListOf<Int>()
    override suspend fun insertAll(samples: List<PressureSampleEntity>) = Unit
    override suspend fun samplesSince(sinceMillis: Long, untilMillis: Long): List<PressureSampleEntity> = emptyList()
    override suspend fun halfHourlyStationarySamplesSince(sinceMillis: Long, untilMillis: Long): List<PressureSampleEntity> = emptyList()
    override fun changes(): Flow<Long?> = flowOf(null)
    override suspend fun latest(limit: Int, untilMillis: Long): List<PressureSampleEntity> = emptyList()
    override fun count(): Flow<Long> = flowOf(0L)
    override suspend fun averageHourlyPressureSince(sinceMillis: Long, untilMillis: Long): Double? = null
    override suspend fun oldestTimestamp(): Long? = null
    override suspend fun newestTimestamp(untilMillis: Long): Long? = null
    override suspend fun redate(bootCount: Int, bootedAtMillis: Long, toleranceMillis: Long): Int = 0
    override suspend fun bootsAfter(untilMillis: Long): List<Int> = emptyList()
    override suspend fun bootGuesses(bootCount: Int, untilMillis: Long): List<BootGuess> = emptyList()
    override suspend fun deleteNewerThan(afterMillis: Long) = Unit
    override suspend fun samplesOfBurst(burstId: String): List<PressureSampleEntity> = emptyList()
    override suspend fun samplesWithAltitude(south: Double, north: Double, west: Double, east: Double, limit: Int): List<PressureSampleEntity> = emptyList()
    override suspend fun deleteOlderThan(beforeMillis: Long) {
      tagliatoPrimaDi = beforeMillis
    }
    override suspend fun deleteOldest(beforeMillis: Long, limit: Int): Int {
      tagliatoPrimaDi = beforeMillis
      return minOf(vecchie, limit).also { vecchie -= it; pezzi += it }
    }
  }

  @Test
  fun `la potatura taglia a trenta giorni`() = runBlocking {
    val dao = DaoSpia()

    PressureRepository(dao).prune(adesso)

    assertEquals(adesso - 30 * giorno, dao.tagliatoPrimaDi)
  }

  @Test
  fun `un archivio di mesi si pota a pezzi, e chi chiama sa quando ha finito`() = runBlocking {
    // C2 · Un solo DELETE su milioni di righe terrebbe fermi il database e il guardiano delle cancellazioni.
    val dao = DaoSpia(vecchie = 2 * PRUNE_CHUNK_ROWS + 7)
    val repository = PressureRepository(dao)

    while (repository.prune(adesso) > 0) Unit

    assertEquals(listOf(PRUNE_CHUNK_ROWS, PRUNE_CHUNK_ROWS, 7, 0), dao.pezzi)
  }

  @Test
  fun `svuotare e' un'altra cosa dal potare`() = runBlocking {
    // "Dati e privacy" cancella tutto; la potatura tiene la finestra. Confonderle vorrebbe dire
    // perdere l'archivio a ogni riepilogo giornaliero.
    val dao = DaoSpia()

    PressureRepository(dao).clear()

    assertEquals(Long.MAX_VALUE, dao.tagliatoPrimaDi)
  }

  @Test
  fun `trenta giorni coprono quattro volte la finestra piu' lunga che l'app chiede`() {
    // La piu' lunga e' la pagina Pressione: sette giorni. Se un domani qualcuno la allunga, questo
    // test dice che la ritenzione va allungata con lei invece di scoprirlo da un grafico vuoto.
    val finestraPiuLunga = 7 * giorno

    assertTrue(PressureRepository.KEEP_MILLIS >= 4 * finestraPiuLunga)
  }

  @Test
  fun `sei mesi di verifiche sono aritmeticamente invisibili alla classifica`() {
    // Il punteggio dei provider decade con emivita quattordici giorni: a centottanta giorni una
    // verifica pesa 0,5^12,9. Se qualcuno accorciasse la ritenzione, il peso buttato crescerebbe.
    val emivitaGiorni = 14.0
    val giorniTenuti = RoomVerificationStore.KEEP_MILLIS / giorno.toDouble()
    val pesoResiduo = Math.pow(0.5, giorniTenuti / emivitaGiorni)

    assertTrue("si buttano verifiche che pesano ancora: $pesoResiduo", pesoResiduo < 0.001)
  }

  @Test
  fun `l'archivio dell'apprendimento tiene molto piu' dei campioni grezzi`() {
    // La memoria lunga dell'app sta nei vettori gia' ridotti, non nelle letture a 1 Hz.
    assertTrue(LearningRepository.KEEP_MILLIS > PressureRepository.KEEP_MILLIS * 20)
  }

  @Test
  fun `lo storico dei verdetti tiene due mesi`() {
    assertEquals(60L, NowcastHistoryStore.KEEP_MILLIS / giorno)
  }

  @Test
  fun `le verifiche della pioggia tengono piu' della finestra della classifica`() {
    // La classifica guarda sessanta giorni; le pendenti vivono fino a sette. Se la ritenzione
    // scendesse sotto la finestra, la classifica si accorcerebbe in silenzio.
    val finestraClassifica = 60 * giorno
    val giorniPendenti = 7 * giorno

    assertTrue(RoomRainEventStore.KEEP_MILLIS >= 90 * giorno)
    assertTrue(RoomRainEventStore.KEEP_MILLIS >= finestraClassifica + giorniPendenti)
    // La rete di sicurezza delle pendenti sta un giorno oltre la scadenza di chi giudica.
    assertEquals(8L, RoomRainEventStore.PENDING_BACKSTOP_MILLIS / giorno)
  }
}
