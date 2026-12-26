package dev.pampa.fluidweather.aggiornamento

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.T0
import dev.pampa.fluidweather.core.data.ALL_MIGRATIONS
import java.io.File
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * L'aggiornamento che non finisce: il processo ucciso a meta', il disco pieno, un database chiuso male. All'avvio dopo si
 * riprende da dove si era, e l'archivio non torna mai vuoto senza dirlo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
class AggiornamentoInterrottoTest {
  private lateinit var dopo: DopoLAggiornamento
  private val graph: AppGraph get() = dopo.graph

  @After fun spegni() {
    if (!::dopo.isInitialized) return
    scrivibile(true)
    dopo.spegni()
  }

  private lateinit var tabelle: Map<String, Pair<List<String>, List<String>>>

  private fun archivio(): DopoLAggiornamento {
    dopo = DopoLAggiornamento("pieno")
    tabelle = dopo.tabelle()
    return dopo
  }

  private val database get() = File(dopo.telefono.dati, "databases")
  private fun versione(): Int = dopo.sulDatabase { it.version }
  private fun quante(tabella: String): Int = dopo.sulDatabase { db -> db.rawQuery("SELECT count(*) FROM $tabella", null).use { it.moveToFirst(); it.getInt(0) } }

  /** Le voci dell'inventario, e poi ogni tabella riga per riga: chiude l'app. */
  private fun tutto(quando: String) {
    val voci = listOf("barometro", "taratura", "memoria del barometro", "verdetti", "apprendimento: pronostici", "apprendimento: esiti",
      "eventi di pioggia giudicati", "eventi di pioggia in attesa", "climatologia", "localita'", "momenti", "segnalazioni", "preferenze", "chiavi dei servizi", "registro degli avvisi")
    val adesso = dopo.inventario()
    val diverse = voci.flatMap { Inventario.differenze(dopo.prima.get(it), adesso.get(it), it) }
    assertEquals("$quando: " + diverse.joinToString("\n"), 0, diverse.size)
    dopo.telefono.uccidi()
    assertEquals("$quando, riga per riga", emptyList<String>(), dopo.diverse(tabelle))
  }

  /** Il database com'e' con una transazione aperta, cioe' quello che resta se il processo muore li'. */
  private fun mortoA(meta: (SupportSQLiteDatabase) -> Unit) {
    val aiuto = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(dopo.telefono.base).name("fluidweather.db").callback(object : SupportSQLiteOpenHelper.Callback(8) {
        override fun onCreate(db: SupportSQLiteDatabase) = error("il database c'era")
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("$oldVersion → $newVersion")
      }).build(),
    )
    aiuto.setWriteAheadLoggingEnabled(true)
    val db = aiuto.writableDatabase
    val copia = File(dopo.telefono.dati.parentFile, "morto-a-meta")
    // Poca memoria: le pagine cambiate finiscono nel -wal anche senza conferma, come con un archivio vero.
    db.query("PRAGMA cache_size = 8").use { it.moveToFirst() }
    db.beginTransaction()
    try {
      meta(db)
      database.copyRecursively(copia, overwrite = true)
    } finally {
      db.endTransaction()
      aiuto.close()
    }
    database.deleteRecursively()
    copia.copyRecursively(database, overwrite = true)
    copia.deleteRecursively()
  }

  @Test fun `un database chiuso male, con le ultime righe ancora nel wal, si apre intero`() {
    archivio()
    val db = SQLiteDatabase.openDatabase(dopo.fileDelDatabase.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING)
    db.rawQuery("PRAGMA wal_autocheckpoint = 0", null).use { it.moveToFirst() }
    for (i in 0 until 40) db.execSQL("INSERT INTO pressure_samples (timestampMillis, pressureHpa, source, activity) VALUES (${T0 + i * 1_000L}, 1004.5, 'PERIODIC', 'STILL')")
    db.execSQL("INSERT INTO observations (timestampMillis, condition, placeName) VALUES ($T0, 'SNOW', 'Bologna')")
    val copia = File(dopo.telefono.dati.parentFile, "chiuso-male")
    database.copyRecursively(copia, overwrite = true)
    db.close()
    database.deleteRecursively()
    copia.copyRecursively(database, overwrite = true)
    copia.deleteRecursively()
    assertTrue("le righe nuove stanno nel -wal", File(database, "fluidweather.db-wal").length() > 0)

    dopo.aggiorna()
    val letture = dopo.telefono.fai { graph.pressureRepository.allSamples() }
    assertEquals(dopo.prima.getJSONObject("barometro").getInt("quanti") + 40, letture.size)
    assertEquals(40, letture.count { it.pressureHpa == 1004.5 && it.timestampMillis >= T0 })
    assertEquals(dopo.prima.getJSONArray("segnalazioni").length() + 1, dopo.telefono.fai { graph.observationRepository.since(0L) }.size)
  }

  @Test fun `ucciso a meta' migrazione, all'avvio dopo ricomincia e finisce`() {
    archivio()
    for (fatte in ALL_MIGRATIONS.filter { it.startVersion >= 8 }.indices) {
      mortoA { db ->
        ALL_MIGRATIONS.filter { it.startVersion >= 8 }.take(fatte + 1).forEach { it.migrate(db) }
        db.execSQL("UPDATE pressure_samples SET pressureHpa = pressureHpa + 1")
      }
      assertTrue("la meta' fatta e' sul disco, senza conferma", File(database, "fluidweather.db-wal").length() > 100_000)
      assertEquals("niente di quello che non era finito resta", 8, versione())
      assertEquals(dopo.prima.getJSONObject("barometro").getInt("quanti"), quante("pressure_samples"))
    }
    mortoA { db -> ALL_MIGRATIONS.filter { it.startVersion >= 8 }.forEach { it.migrate(db) } }
    dopo.aggiorna()
    tutto("dopo una migrazione interrotta")
  }

  @Test fun `ucciso appena aggiornato, senza chiudere niente, riparte intero`() {
    archivio().aggiorna()
    dopo.giro()
    val prima = dopo.telefono.fai { graph.pressureRepository.allSamples().size to graph.verificationStore.allVerifications(0L).size }
    dopo.telefono.uccidiDiColpo()
    assertTrue("il processo e' morto col -wal pieno", File(database, "fluidweather.db-wal").length() > 0)
    dopo.apri()
    assertEquals(prima, dopo.telefono.fai { graph.pressureRepository.allSamples().size to graph.verificationStore.allVerifications(0L).size })
    for (voce in listOf("localita'", "momenti", "segnalazioni", "preferenze", "chiavi dei servizi")) {
      assertEquals(voce, emptyList<String>(), Inventario.differenze(dopo.prima.get(voce), dopo.inventario().get(voce)))
    }
  }

  @Test fun `col disco pieno la migrazione fallisce tutta, e il database resta quello di prima`() {
    archivio()
    val aiuto = FrameworkSQLiteOpenHelperFactory().create(
      SupportSQLiteOpenHelper.Configuration.builder(dopo.telefono.base).name("fluidweather.db").callback(object : SupportSQLiteOpenHelper.Callback(11) {
        override fun onConfigure(db: SupportSQLiteDatabase) {
          val pagine = db.query("PRAGMA page_count").use { it.moveToFirst(); it.getLong(0) }
          db.query("PRAGMA max_page_count = $pagine").use { it.moveToFirst() }
        }
        override fun onCreate(db: SupportSQLiteDatabase) = error("il database c'era")
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = ALL_MIGRATIONS.filter { it.startVersion >= oldVersion }.forEach { it.migrate(db) }
      }).build(),
    )
    val errore = runCatching { aiuto.writableDatabase }.exceptionOrNull()
    aiuto.close()
    assertTrue("$errore", generateSequence(errore) { it.cause }.any { it is SQLiteFullException })
    assertEquals(8, versione())
    // Liberato lo spazio, l'app si apre e trova tutto.
    dopo.aggiorna()
    tutto("dopo il disco pieno")
  }

  /** Non si puo' scrivere niente: l'app si apre lo stesso, non azzera, e la volta dopo c'e' tutto. */
  @Test fun `se il disco non accetta niente l'app non azzera, e la volta dopo ritrova tutto`() {
    archivio()
    val byte = dopo.fileDelDatabase.readBytes()
    val chiavi = File(dopo.telefono.dati, "files/datastore/provider_keys.preferences_pb").readBytes()
    scrivibile(false)
    runCatching { dopo.aggiorna(secondi = 5) }.onFailure { println("SENZA SCRIVERE: $it") }
    val letto = runCatching { dopo.telefono.fai { graph.pressureRepository.allSamples().size } }
    println("SENZA SCRIVERE: letture $letto, chiavi ${runCatching { dopo.telefono.fai { graph.providerKeysStore.current().keys } }}")
    assertTrue("se risponde, non risponde «vuoto»: $letto", letto.isFailure || letto.getOrThrow() > 0)
    dopo.telefono.uccidi()
    scrivibile(true)
    assertArrayEquals("il database non e' stato toccato", byte, dopo.fileDelDatabase.readBytes())
    assertArrayEquals("ne' il file delle chiavi", chiavi, File(dopo.telefono.dati, "files/datastore/provider_keys.preferences_pb").readBytes())
    dopo.apri()
    tutto("tornato lo spazio")
  }

  private fun scrivibile(si: Boolean) {
    for (nome in listOf("databases", "files/datastore", "no_backup")) {
      val cartella = File(dopo.telefono.dati, nome)
      if (!cartella.exists()) cartella.mkdirs()
      if (si) cartella.setWritable(true)
      cartella.listFiles()?.filter { it.isFile }?.forEach { it.setWritable(si) }
      if (!si) cartella.setWritable(false)
    }
  }

  // --- Le chiavi dei servizi, dal file in chiaro alla cassaforte ---

  private val inChiaro get() = File(dopo.telefono.dati, "files/datastore/provider_keys.preferences_pb")
  private fun chiavi(): Map<String, String> = dopo.telefono.fai { graph.providerKeysStore.current() }
  private val attese get() = dopo.prima.getJSONObject("chiavi dei servizi").let { o -> o.keys().asSequence().associateWith { o.getString(it) } }

  @Test fun fileDelleChiaviRovinatoPrimaDiAggiornare() {
    archivio()
    inChiaro.writeBytes(byteArrayOf(0x0a, 0x7f))
    dopo.aggiorna()
    assertTrue(chiavi().isEmpty())
    assertTrue(dopo.telefono.fai { graph.providerKeysStore.damaged.first() })
    assertFalse(inChiaro.exists())
  }

  @Test fun `ucciso fra la cassaforte scritta e il file in chiaro tolto, le chiavi restano una volta sola`() {
    archivio()
    val originale = inChiaro.readBytes()
    dopo.aggiorna()
    assertEquals(attese, chiavi())
    assertFalse(inChiaro.exists())
    // Nel frattempo ne ha cambiata una: il file vecchio che ricompare non la riporta indietro.
    dopo.telefono.fai { graph.providerKeysStore.set("openweathermap", "FINTA-owm-nuova") }
    dopo.telefono.uccidi()
    inChiaro.writeBytes(originale)
    dopo.apri()
    assertEquals(attese + ("openweathermap" to "FINTA-owm-nuova"), chiavi())
    dopo.telefono.respira(300)
    assertFalse("il file in chiaro se ne va anche la seconda volta", inChiaro.exists())
  }

  @Test fun `un file in chiaro lasciato a meta' da DataStore non resta in giro`() {
    archivio()
    val meta = File(inChiaro.parentFile, "${inChiaro.name}.tmp").apply { writeBytes(inChiaro.readBytes()) }
    dopo.aggiorna()
    assertEquals(attese, chiavi())
    dopo.telefono.respira(300)
    assertFalse(meta.exists())
    assertFalse(inChiaro.exists())
  }

  /** La beta.1 pubblicata: lo stesso archivio della 2.1.3, con una versione del database tutta sua e due voci in piu' nel registro. */
  @Test fun `anche da chi aveva la 2-2-0-beta-1 non si perde niente`() {
    archivio()
    val schema = JSONObject(checkNotNull(javaClass.classLoader!!.getResourceAsStream("aggiornamento-2.1.3/beta-1.json")).bufferedReader().readText())
    dopo.sulDatabase { db -> (0 until schema.getJSONArray("sql").length()).forEach { db.execSQL(schema.getJSONArray("sql").getString(it)) }; db.version = 9 }
    dopo.ritocca("notifications") {
      it[stringPreferencesKey("ledger_location")] = "gps"
      it[stringPreferencesKey("ledger_previous_locations")] = "place-3181928"
      it[booleanPreferencesKey("channel_official_alerts")] = true
    }
    dopo.aggiorna()
    tutto("dalla beta.1")
  }
}
