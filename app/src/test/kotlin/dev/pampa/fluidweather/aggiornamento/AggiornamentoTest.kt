package dev.pampa.fluidweather.aggiornamento

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.aggiornamento.DopoLAggiornamento.Companion.BOLOGNA
import dev.pampa.fluidweather.aggiornamento.DopoLAggiornamento.Companion.BOLZANO
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.GIORNO
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.ORA
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.T0
import dev.pampa.fluidweather.core.cycle.AppUpdatedWorker
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.todayRange
import dev.pampa.fluidweather.core.sensor.PressureSamplingWorker
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/**
 * La 2.2.0 installata sopra la 2.1.3 pubblicata: chi la usa da mesi ritrova tutto. L'archivio l'ha fatto la 2.1.3 vera
 * (`tools/aggiornamento-2.1.3/`), e accanto c'e' quello che lei stessa ne diceva. Il telefono e' a Bologna, il 19 novembre
 * 2026 alle 10:32, piove dalle 7 e la 2.1.3 l'ha gia' annunciato.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
class AggiornamentoTest {
  private lateinit var dopo: DopoLAggiornamento
  private val graph: AppGraph get() = dopo.graph

  @After fun spegni() {
    if (::dopo.isInitialized) dopo.spegni()
  }

  private fun archivio(nome: String, adesso: Long = T0 + 12 * 60_000L, casa: Triple<Double, Double, Double?> = BOLOGNA, permessi: Boolean = true) =
    DopoLAggiornamento(nome, adesso, casa, permessi).also { dopo = it }

  /** Quello che la 2.1.3 non diceva dei file e dei lavori non c'entra col confronto fra i due inventari. */
  private fun JSONObject.soloLeVoci() = JSONObject(toString()).apply { listOf("chiavi", "file", "lavori", "sveglie", "nomi").forEach { remove(it) } }

  /**
   * Le sole differenze volute, voce per voce:
   * - la taratura statistica (Platt) e' del modello e delle regole che l'hanno imparata (`ModelVersions.BOARD_RULES`): riparte;
   * - le verifiche sui millimetri di prima confrontavano ore diverse: restano nel database e l'app non le conta piu'
   *   (`VerificationSemantics`). Che le righe ci siano tutte lo dice il confronto delle tabelle.
   */
  private val volute = setOf("/mappe di Platt/versione", "/mappe di Platt/ultima stima", "/mappe di Platt/mappe", "/mappe di Platt/impronta",
    "/verifiche dei servizi/quanti", "/verifiche dei servizi/impronta",
    // Aprendosi l'app puo' prendere una posizione: e' lo stesso posto, piu' fresca.
    "/ultima posizione/quando")

  private fun nienteDiPerso(quando: String, prima: JSONObject = dopo.prima, ammesse: Set<String> = volute) {
    val diverse = Inventario.differenze(prima.soloLeVoci(), dopo.inventario().soloLeVoci()).filter { d -> ammesse.none { d.startsWith("$it:") } }
    assertEquals("$quando\n" + diverse.joinToString("\n"), 0, diverse.size)
  }

  // --- Quello che c'era c'e' ancora ---

  @Test fun `l'archivio di un mese e' lo stesso, voce per voce, al primo e al secondo avvio`() {
    archivio("pieno")
    val tabelle = dopo.tabelle()
    assertTrue("${tabelle.mapValues { it.value.second.size }}", tabelle.size == 10 && tabelle.values.all { it.second.isNotEmpty() })
    dopo.aggiorna()
    nienteDiPerso("dopo l'aggiornamento")
    val piogge = tabelle.getValue("forecast_verifications").second.count { "|precipitation|" in it }
    assertEquals("l'app non conta piu' solo i millimetri di prima", dopo.prima.getJSONObject("verifiche dei servizi").getInt("quanti") - piogge, dopo.inventario().getJSONObject("verifiche dei servizi").getInt("quanti"))
    dopo.riapri()
    nienteDiPerso("al secondo avvio")
    dopo.telefono.uccidi()
    assertEquals("riga per riga", emptyList<String>(), dopo.diverse(tabelle))
    println("TABELLE " + tabelle.mapValues { it.value.second.size })
  }

  @Test fun `chi non l'ha mai configurata la ritrova da configurare`() {
    archivio("nuovo", permessi = false).aggiorna()
    nienteDiPerso("dopo l'aggiornamento")
    assertFalse(dopo.prima.getJSONObject("preferenze").getBoolean("introduzione finita"))
    dopo.riapri()
    nienteDiPerso("al secondo avvio")
  }

  @Test fun `una taratura senza quota resta quella, e non se ne inventa una`() {
    archivio("senza-quota", casa = BOLOGNA.copy(third = null)).aggiorna()
    nienteDiPerso("dopo l'aggiornamento")
    dopo.giro()
    val taratura = dopo.telefono.fai { graph.calibrationStore.current() }!!
    assertNull(taratura.altitudeMeters)
    // Nessuna misura di quota in tutto l'archivio: nemmeno la memoria del barometro puo' dirne una.
    assertNull(dopo.telefono.fai { graph.barometerBaselineStore.current() }.referenceAltitudeMeters)
  }

  /** Le chiavi di tutti i file di preferenze, una per una: dove sono finite. */
  @Test fun `ogni chiave della 2-1-3 e' al suo posto, spostata o lasciata apposta`() {
    archivio("pieno").aggiorna()
    dopo.telefono.fai { graph.providerKeysStore.current() }
    dopo.telefono.uccidi()
    val adesso = dopo.telefono.fai { Inventario.tutteLeChiavi(dopo.telefono.dati) }
    val prima = dopo.prima.getJSONObject("chiavi")
    val sorti = sortedMapOf<String, String>()
    for (file in prima.keys()) for (chiave in prima.getJSONObject(file).keys()) {
      val era = prima.getJSONObject(file).getString(chiave)
      val e = adesso.optJSONObject(file)?.optString(chiave, null)
      sorti["$file/$chiave"] = when {
        e == era -> "tenuta"
        "$file/$chiave" in RISCRITTE -> if (e != null) "riscritta" else "persa"
        file in SPOSTATE -> if (e == null) "spostata" else "doppia"
        LASCIATE.any { "$file/$chiave".startsWith(it) } -> if (e == null) "lasciata" else "doppia"
        e == null -> "persa"
        else -> "cambiata: $era → $e"
      }
    }
    val conti = sorti.values.groupingBy { it.substringBefore(':') }.eachCount().toSortedMap()
    println("CHIAVI $conti\n" + sorti.filterValues { it != "tenuta" }.entries.joinToString("\n") { "  ${it.key}: ${it.value}" })
    println("CHIAVI NUOVE " + adesso.keys().asSequence().flatMap { f -> adesso.getJSONObject(f).keys().asSequence().map { "$f/$it" } }.filter { it !in sorti }.toList())
    val male = sorti.filterValues { it == "persa" || it == "doppia" || it.startsWith("cambiata") }
    assertEquals(male.toString(), 0, male.size)
    assertEquals(setOf("lasciata", "riscritta", "spostata", "tenuta"), conti.keys)
    assertTrue("$conti", conti.getValue("tenuta") >= 70)
    // Le chiavi dei servizi non restano in chiaro da nessuna parte, e la cassaforte le sa.
    val inChiaro = dopo.telefono.dati.walkTopDown().filter { it.isFile }.filter { f -> f.readBytes().toString(Charsets.ISO_8859_1).contains("FINTA-") }.map { it.relativeTo(dopo.telefono.dati).path }.toList()
    assertEquals(emptyList<String>(), inChiaro)
  }

  @Test fun `dell'assistente con le chiavi proprie non resta niente`() {
    archivio("pieno")
    assertTrue(File(dopo.telefono.dati, "cache/ai/catalogo-finto.json").exists())
    dopo.aggiorna()
    dopo.telefono.aspettaChe("la pulizia") { !File(dopo.telefono.dati, "files/datastore/ai_keys.preferences_pb").exists() }
    val rimasti = dopo.telefono.dati.walkTopDown().filter { it.isFile }.map { it.relativeTo(dopo.telefono.dati).path }.filter { it.startsWith("files/datastore/ai") || it.startsWith("cache/ai") }.toList()
    assertEquals(emptyList<String>(), rimasti)
    assertFalse("la chiave del Keystore", "fluidweather.ai" in KeystoreFinto.nomi)
  }

  // --- Il primo giro, la prima passata ---

  @Test fun `un giro e una passata aggiungono senza togliere, e niente suona di nuovo`() {
    archivio("pieno").aggiorna()
    val righe = dopo.telefono.fai { righeVecchie() }
    val primo = dopo.giro()
    assertEquals("la pioggia di stamattina e l'allerta di oggi le ha gia' dette la 2.1.3", emptyList<String>(), primo.delivered.map { "${it.title} · ${it.text}" })
    assertEquals(emptyList<String>(), dopo.inTendina())
    assertNotNull("il barometro ha un mese di storia e parla subito", primo.verdict)

    // Una passata vera, col sensore che risponde.
    dopo.vaiA(T0 + 17 * 60_000L)
    passata()
    dopo.vaiA(T0 + 40 * 60_000L)
    assertEquals(emptyList<String>(), dopo.giro().delivered.map { "${it.title} · ${it.text}" })
    dopo.vaiA(T0 + 75 * 60_000L)
    dopo.riapri()
    assertEquals(emptyList<String>(), dopo.giro().delivered.map { "${it.title} · ${it.text}" })
    assertEquals(emptyList<String>(), dopo.inTendina())

    val adesso = dopo.telefono.fai { righeVecchie() }
    for ((cosa, vecchie) in righe) {
      val nuove = adesso.getValue(cosa)
      // Le letture oltre i trenta giorni se ne vanno: la 2.1.3 le toglieva col riepilogo del mattino, la 2.2 una volta al giorno.
      val sparite = (vecchie - nuove.toSet()).filterNot { cosa == "letture" && it.substringBefore('|').toLong() < dopo.telefono.ora() - 30 * GIORNO }
      assertTrue("$cosa: sparite ${sparite.size}, la prima ${sparite.firstOrNull()}", sparite.isEmpty())
      assertEquals("$cosa: doppioni", nuove.size, nuove.toSet().size)
    }
    val dopoTutto = dopo.inventario()
    for (voce in listOf("localita'", "momenti", "segnalazioni", "preferenze", "chiavi dei servizi", "climatologia", "arresti anomali")) {
      assertEquals(voce, emptyList<String>(), Inventario.differenze(dopo.prima.get(voce), dopoTutto.get(voce)))
    }
    assertTrue("il barometro non ha letto", adesso.getValue("letture").size > righe.getValue("letture").size)
  }

  private suspend fun righeVecchie(): Map<String, List<String>> = mapOf(
    "letture" to graph.pressureRepository.allSamples().map { "${it.timestampMillis}|${it.pressureHpa}|${it.source}|${it.burstId}|${it.altitudeMeters}|${it.latitude}|${it.longitude}|${it.activity}" },
    "verdetti" to graph.nowcastHistoryStore.since(0L).map { "${it.timestampMillis}|${it.probability01}|${it.variant}" },
    "pronostici" to graph.learningRepository.issuesSince(0L).map { "${it.issuedAtMillis}|${it.roundId}|${it.modelVersion}" },
    "esiti" to graph.learningRepository.outcomesSince(0L).map { "${it.issuedAtMillis}|${it.window}|${it.rained}" },
    "eventi giudicati" to graph.rainEventStore.allVerifications().map { v -> v.prediction.let { "${it.placeKey}|${it.roundId}|${it.providerId}|${it.window}|${it.probability}" } + "|${v.rained}" },
  )

  private fun passata() {
    val lavoro = CoroutineScope(Dispatchers.Default + SupervisorJob()).async { graph.samplingEngine.runScheduledPass() }
    val fino = TelefonoFinto.vero() + 90_000_000_000L
    while (!lavoro.isCompleted && TelefonoFinto.vero() < fino) {
      dopo.telefono.leggeIlSensore(MeteoFinto.stazioneHpa(dopo.telefono.ora(), 54.0))
      dopo.telefono.vaiA(dopo.telefono.ora() + 200)
      dopo.telefono.respira(5)
    }
    assertTrue("la passata non finisce", lavoro.isCompleted)
  }

  // --- Quanto si tiene ---

  /** Senza riepilogo la 2.1.3 non puliva mai: chi l'ha spento ha letture di mesi. La pulizia di oggi e' voluta (30 giorni). */
  @Test fun `l'archivio enorme si apre, e della pulizia si sa quanto toglie`() {
    archivio("pieno")
    val giorni = 120
    dopo.ritocca("notifications") { it[booleanPreferencesKey("channel_daily_summary")] = false }
    val quante = dopo.sulDatabase { db ->
      gonfia(db, giorni)
      db.rawQuery("SELECT count(*) FROM pressure_samples", null).use { it.moveToFirst(); it.getInt(0) }
    }
    val vecchie = dopo.sulDatabase { db -> db.rawQuery("SELECT count(*) FROM pressure_samples WHERE timestampMillis < ${T0 + 12 * 60_000L - 30 * GIORNO}", null).use { it.moveToFirst(); it.getInt(0) } }
    val da = TelefonoFinto.vero()
    dopo.aggiorna()
    val primaLettura = dopo.telefono.fai(300) { graph.pressureRepository.latestSampleMillis() }
    val avvio = (TelefonoFinto.vero() - da) / 1_000_000
    assertNotNull(primaLettura)
    dopo.telefono.respira(2_000)
    val appenaAperta = dopo.telefono.fai { graph.pressureRepository.allSamples().size }
    assertEquals("finche' nessun servizio conferma l'ora non si butta niente", quante, appenaAperta)
    ReteFinta.spenta = true
    dopo.giro()
    assertEquals("nemmeno un giro senza rete butta qualcosa", quante, dopo.telefono.fai { graph.pressureRepository.allSamples().size })
    ReteFinta.spenta = false
    // Il primo giro con la rete sente l'ora dai servizi: da li' si pulisce, a pezzi, e si arriva in fondo entro pochi giri.
    var giri = 0
    do {
      dopo.vaiA(dopo.telefono.ora() + 26 * 60_000L)
      dopo.giro()
      giri++
      val laPiuVecchia = dopo.telefono.fai { graph.pressureRepository.oldestSampleMillis() }!!
    } while (laPiuVecchia < dopo.telefono.ora() - 30 * GIORNO - ORA && giri < 60)
    val restano = dopo.telefono.fai { graph.pressureRepository.allSamples().size }
    println("ENORME: $quante letture ($vecchie oltre i 30 giorni), apertura e migrazione ${avvio} ms, pulite in $giri giri, ne restano $restano")
    assertTrue("$giri giri", giri < 60)
    val prime = dopo.telefono.fai { graph.pressureRepository.oldestSampleMillis() }!!
    assertTrue("si e' tolto piu' del dovuto", prime < dopo.telefono.ora() - 30 * GIORNO + ORA)
  }

  private fun gonfia(db: SQLiteDatabase, giorni: Int) {
    db.beginTransaction()
    try {
      val istruzione = db.compileStatement("INSERT INTO pressure_samples (timestampMillis, pressureHpa, source, burstId, altitudeMeters, latitude, longitude, activity, activityConfidence) VALUES (?, ?, 'PERIODIC', ?, 54.0, 44.4938, 11.3387, 'STILL', 90)")
      var t = T0 - giorni * GIORNO
      val fine = T0 - 32 * GIORNO
      while (t < fine) {
        for (s in 0 until 30) {
          istruzione.bindLong(1, t + s * 1_000L)
          istruzione.bindDouble(2, 1008.0 + s % 5 * 0.01)
          istruzione.bindString(3, "e-$t")
          istruzione.executeInsert()
        }
        t += 15 * 60_000L
      }
      db.setTransactionSuccessful()
    } finally {
      db.endTransaction()
    }
  }

  // --- La quota ---

  @Test fun `chi aggiorna da casa ritrova la quota della taratura, e sa di chi e'`() {
    archivio("pieno").aggiorna()
    val prima = dopo.prima.getJSONObject("memoria del barometro").getString("quota").toDouble()
    dopo.giro()
    val memoria = dopo.telefono.fai { graph.barometerBaselineStore.current() }
    println("QUOTA a casa: prima $prima, adesso ${memoria.referenceAltitudeMeters} in ${memoria.referencePlace}, terreni ${memoria.grounds}")
    assertEquals(prima, memoria.referenceAltitudeMeters!!, 3.0)
    val posto = checkNotNull(memoria.referencePlace) { "non sa di chi e' la quota" }
    assertEquals(BOLOGNA.first, posto.first, 0.01)
    assertEquals(BOLOGNA.second, posto.second, 0.01)
    val taratura = dopo.telefono.fai { graph.calibrationStore.current() }!!
    assertEquals(dopo.prima.getJSONObject("taratura").getString("quota").toDouble(), taratura.altitudeMeters!!, 0.0)
    // La pressione al mare che se ne ricava e' quella giusta, e si dice sicura.
    val (mare, sicura) = mareAdesso(BOLOGNA)!!
    assertEquals(MeteoFinto.mslHpa(dopo.telefono.ora()), mare, 0.8)
    assertTrue("a casa la quota si sa", sicura)
  }

  /**
   * La taratura senza quota si e' presa dentro anche i 54 metri: quando la quota arriva si contano due volte, sei hPa. La 2.1.3 ci
   * metteva giorni ad accorgersene; adesso si corregge al primo giro che si confronta coi servizi, cioe' entro un'ora.
   */
  @Test fun `la quota che arriva dopo una taratura senza quota si conta una volta sola, entro un'ora`() {
    archivio("senza-quota").aggiorna()
    val visti = mutableListOf<String>()
    var male = 0
    for (n in 0..18) {
      dopo.vaiA(T0 + 12 * 60_000L + n * 20 * 60_000L)
      dopo.telefono.fai {
        val t = dopo.telefono.ora()
        graph.pressureRepository.record((0 until 5).map { s ->
          PressureSample(t - 60_000L + s * 1_000L, MeteoFinto.stazioneHpa(t, 54.0), SampleSource.PERIODIC, "casa-$n", altitudeMeters = 54.0, latitude = BOLOGNA.first, longitude = BOLOGNA.second,
            activity = ActivityKind.STILL, activityConfidence = 90, verticalAccuracyMeters = 4.0, horizontalAccuracyMeters = 12.0)
        })
      }
      dopo.giro()
      val (mare, sicura) = mareAdesso(BOLOGNA)!!
      val errore = mare - MeteoFinto.mslHpa(dopo.telefono.ora())
      visti += "%+.1f%s".format(Locale.ROOT, errore, if (sicura) " sicuro" else " stimato")
      if (n * 20 > 60 && sicura && abs(errore) > 2.0) male++
    }
    println("SENZA QUOTA, POI LA QUOTA: $visti; taratura ${dopo.telefono.fai { graph.calibrationStore.current() }}")
    assertEquals("$visti", 0, male)
  }

  @Test fun `chi aggiorna lontano da casa non porta con se' la quota di casa come se fosse misurata li'`() {
    archivio("pieno", adesso = T0 + 5 * ORA, casa = BOLZANO.copy(third = null)).aggiorna()
    dopo.telefono.sta(BOLZANO.first, BOLZANO.second, null, "Bolzano", "Trentino-Alto Adige")
    repeat(4) { n ->
      dopo.vaiA(T0 + 5 * ORA + (n + 1) * 20 * 60_000L, BOLZANO.copy(third = null))
      dopo.telefono.sta(BOLZANO.first, BOLZANO.second, null, "Bolzano", "Trentino-Alto Adige")
      dopo.telefono.fai {
        val t = dopo.telefono.ora()
        graph.pressureRepository.record((0 until 10).map { s ->
          PressureSample(t - 60_000L + s * 1_000L, MeteoFinto.stazioneHpa(t, 262.0), SampleSource.PERIODIC, "bz-$n",
            latitude = BOLZANO.first, longitude = BOLZANO.second, activity = ActivityKind.STILL, activityConfidence = 90)
        })
      }
      dopo.giro()
    }
    val memoria = dopo.telefono.fai { graph.barometerBaselineStore.current() }
    val daCasa = memoria.referencePlace?.let { abs(it.first - BOLOGNA.first) < 0.05 }
    println("QUOTA lontano: ${memoria.referenceAltitudeMeters} in ${memoria.referencePlace}, terreni ${memoria.grounds}, mare ${mareAdesso(BOLZANO)} contro ${MeteoFinto.mslHpa(dopo.telefono.ora())}")
    assertTrue("la quota di Bologna non e' di Bolzano: ${memoria.referencePlace}", daCasa != false)
    assertNull("a Bolzano nessuno l'ha misurata", memoria.altitudeWithin(500.0, BOLZANO.first, BOLZANO.second))
    // O il numero e' giusto, o l'app dice che la quota non la sa.
    val (mare, sicura) = mareAdesso(BOLZANO)!!
    assertTrue("$mare hPa detti sicuri, contro ${MeteoFinto.mslHpa(dopo.telefono.ora())}", !sicura || abs(mare - MeteoFinto.mslHpa(dopo.telefono.ora())) < 4.0)
    // La taratura resta quella di casa.
    assertEquals(dopo.prima.getJSONObject("taratura").getString("quota").toDouble(), dopo.telefono.fai { graph.calibrationStore.current() }!!.altitudeMeters!!, 0.0)
  }

  /** La pressione al livello del mare che mostrano la tessera e la pagina del barometro, e se la danno per sicura. */
  private fun mareAdesso(dove: Triple<Double, Double, Double?>): Pair<Double, Boolean>? = dopo.telefono.fai {
    val foto = graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)
    graph.nowcastUseCase.evaluate(foto, dopo.telefono.ora(), pointLatitude = dove.first, pointLongitude = dove.second).cleaning
      ?.let { c -> println("PULIZIA quota ${c.reductionAltitudeMeters} ${c.altitudeSource}, livello ${c.latest?.levelHpa}"); c.latest?.levelHpa?.let { it to c.altitudeKnown } }
  }

  // --- Sveglie e lavori ---

  @Test fun `le sveglie e i lavori di prima si ritrovano, uno solo per tipo`() {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    archivio("pieno")
    // Sotto MASSIMA la 2.1.3 aveva una sveglia; chi non l'aveva scelta aveva questo lavoro periodico, con lo stesso nome.
    WorkManager.getInstance(dopo.telefono.base).enqueueUniquePeriodicWork("pressure-sampling", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<PressureSamplingWorker>(15, TimeUnit.MINUTES).build())
    dopo.aggiorna()
    fun lavori() = WorkManager.getInstance(dopo.app).getWorkInfosForUniqueWork("pressure-sampling").get().filterNot { it.state.isFinished }
    @Suppress("DEPRECATION")
    fun sveglie() = shadowOf(dopo.app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms.mapNotNull { shadowOf(it.operation).savedIntent.component?.className?.substringAfterLast('.') }
    println("SVEGLIE prima ${dopo.prima.getJSONArray("sveglie")}, adesso ${sveglie()}; lavori prima ${dopo.prima.getJSONObject("lavori")}")
    assertEquals("la massima frequenza va a sveglia, non a lavoro", 0, lavori().size)
    assertEquals(1, sveglie().count { it == "MaximaAlarmReceiver" })
    assertEquals("il riepilogo delle 6:45", 1, sveglie().count { it == "DailySummaryReceiver" })
    dopo.telefono.fai { graph.samplingSettingsStore.setMode(SamplingMode.BILANCIATA); graph.samplingScheduler.applyCurrentMode() }
    dopo.riapri()
    assertEquals(1, lavori().size)
    // I nomi delle classi stanno scritti nei PendingIntent e nel database di WorkManager: non devono cambiare.
    for (riga in (0 until dopo.prima.getJSONArray("sveglie").length()).map { dopo.prima.getJSONArray("sveglie").getString(it).substringBefore(' ') }) assertNotNull(riga, Class.forName(riga))
  }

  // --- Quello che nessuno legge piu' ---

  @Test fun `ogni nome che la 2-1-3 puo' aver scritto si legge ancora`() {
    val prima = archivio("pieno").prima.getJSONObject("nomi")
    val adesso = Inventario.nomi()
    fun JSONObject.di(gruppo: String) = getJSONArray(gruppo).let { a -> (0 until a.length()).map(a::getString) }
    val spariti = prima.keys().asSequence().associateWith { prima.di(it) - adesso.di(it).toSet() }.filterValues { it.isNotEmpty() }
    // Il suggerimento della pagina delle chiavi proprie se n'e' andato con la pagina (D-01).
    assertEquals(mapOf("suggerimenti" to listOf("settings_ai")), spariti)
    assertEquals(19, prima.length())
  }

  /**
   * La 2.1.3 teneva le ore da adesso in poi: la giornata non e' intera, quindi massima e minima non si dicono. Il lavoro
   * dell'aggiornamento le riempie appena c'e' rete, senza che nessuno apra l'app e senza suonare di nuovo.
   */
  @Test fun `dopo l'aggiornamento massima e minima tornano da sole`() {
    archivio("pieno").aggiorna()
    fun istantanea() = dopo.telefono.fai { graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY) }!!
    fun estremi() = istantanea().run { fused.hours.todayRange(dopo.telefono.ora(), ZoneId.of("Europe/Rome"), context?.current) }
    assertEquals("con le sole ore della 2.1.3 non si inventa niente", null to null, estremi())
    val chiesto = istantanea().fetchedAtMillis

    val manager = WorkManager.getInstance(dopo.app)
    val lavoro = manager.getWorkInfosForUniqueWork(AppUpdatedWorker.UNIQUE_NAME).get().single()
    assertEquals("senza rete aspetta", WorkInfo.State.ENQUEUED, lavoro.state)
    checkNotNull(WorkManagerTestInitHelper.getTestDriver(dopo.app)).setAllConstraintsMet(lavoro.id)
    dopo.telefono.aspettaChe("il giro dell'aggiornamento") { manager.getWorkInfoById(lavoro.id).get()!!.state.isFinished }

    assertEquals(WorkInfo.State.SUCCEEDED, manager.getWorkInfoById(lavoro.id).get()!!.state)
    assertTrue("un meteo nuovo", istantanea().fetchedAtMillis > chiesto)
    val (minima, massima) = estremi()
    println("MASSIMA E MINIMA $massima $minima")
    val giorno = (-1 until 23).map { MeteoFinto.gradi(T0 / GIORNO * GIORNO + it * ORA) }
    assertEquals(giorno.min(), minima!!, 1.0)
    assertEquals(giorno.max(), massima!!, 1.0)
    assertEquals(emptyList<String>(), dopo.inTendina())
  }

  /** La rete c'e' ma nessun servizio risponde (l'albergo che chiede di entrare, un limite di frequenza): si riprova, non si da' per fatto. */
  @Test fun `se nessun servizio risponde l'aggiornamento ci riprova`() {
    archivio("pieno").aggiorna()
    assertEquals(WorkInfo.State.ENQUEUED, tentativoSenzaRete())
  }

  @Test fun `anche senza una prima istantanea si riprova per la localita' salvata`() {
    archivio("nuovo", permessi = false).aggiorna()
    val posto = Place(7, "Prova", null, 45.0, 10.0)
    val chiave = WeatherSnapshot.keyFor(posto.id)
    assertTrue(dopo.telefono.fai { graph.savedLocationsRepository.save(posto) })
    assertEquals(WorkInfo.State.ENQUEUED, tentativoSenzaRete())
    assertEquals(chiave, dopo.telefono.fai { graph.notificationLedgerStore.current().lastCyclePlaceKey })
    assertNull(dopo.telefono.fai { graph.weatherSnapshotStore.read(chiave) })
  }

  @Test fun `senza posizione ne' localita' salvate non si insiste`() {
    archivio("nuovo", permessi = false).aggiorna()
    assertEquals(WorkInfo.State.SUCCEEDED, tentativoSenzaRete())
    assertEquals(NotificationLedger.NO_PLACE, dopo.telefono.fai { graph.notificationLedgerStore.current().lastCyclePlaceKey })
  }

  private fun tentativoSenzaRete(): WorkInfo.State {
    ReteFinta.spenta = true
    val manager = WorkManager.getInstance(dopo.app)
    val lavoro = manager.getWorkInfosForUniqueWork(AppUpdatedWorker.UNIQUE_NAME).get().single()
    checkNotNull(WorkManagerTestInitHelper.getTestDriver(dopo.app)).setAllConstraintsMet(lavoro.id)
    dopo.telefono.aspettaChe("il primo tentativo") { manager.getWorkInfoById(lavoro.id).get()!!.run { state.isFinished || (runAttemptCount > 0 && state == WorkInfo.State.ENQUEUED) } }
    return manager.getWorkInfoById(lavoro.id).get()!!.state
  }

  /** Nei file di prima la pioggia della riga delle 11 era quella caduta dalle 10 alle 11: oggi e' quella che comincia alle 10. */
  @Test fun `la pioggia dell'istantanea vecchia sta nell'ora giusta`() {
    archivio("pieno").aggiorna()
    val ore = dopo.telefono.fai { graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY) }!!.fused.hours
    val bagnate = ore.filter { (it.values[FusionVariables.PRECIPITATION]?.value ?: 0.0) >= 0.2 }.map { it.timestampMillis }
    val attese = (MeteoFinto.PIOGGIA_DI_OGGI.first until MeteoFinto.PIOGGIA_DI_OGGI.last step ORA).filter { it >= ore.first().timestampMillis }
    assertEquals(attese, bagnate)
  }

  @Test fun `una voce che non si conosce piu' non butta le altre`() {
    archivio("pieno")
    dopo.ritocca("fluidweather") { it[stringPreferencesKey("sampling_mode")] = "INVENTATA" }
    dopo.ritocca("units") { it[stringPreferencesKey("wind")] = "NODI_DOPPI" }
    dopo.ritocca("appearance") { it[stringPreferencesKey("home_widget_order")] = "daily,tessera-tolta,nowcast" }
    dopo.sulDatabase { it.execSQL("UPDATE observations SET condition = 'GRANDINATA' WHERE condition = 'HAIL'") }
    dopo.sulDatabase { it.execSQL("UPDATE pressure_samples SET activity = 'SALTO', source = 'SOGNO' WHERE id IN (SELECT id FROM pressure_samples LIMIT 3)") }
    dopo.aggiorna()
    dopo.telefono.fai {
      assertEquals(SamplingMode.BILANCIATA, graph.samplingSettingsStore.current().mode)
      assertTrue("l'altra voce dello stesso file", graph.samplingSettingsStore.current().continuousWhileOpen)
      assertEquals(dopo.prima.getJSONObject("barometro").getInt("quanti"), graph.pressureRepository.allSamples().size)
      assertEquals(dopo.prima.getJSONArray("segnalazioni").length() - 1, graph.observationRepository.since(0L).size)
      assertTrue(graph.notificationSettingsStore.current().enabled(NotificationChannelKind.OFFICIAL_ALERTS))
    }
  }

  companion object {
    /** File di preferenze che hanno cambiato casa: stanno nella cassaforte. */
    val SPOSTATE = setOf("provider_keys")
    /** Lasciate apposta: l'assistente con le chiavi proprie (D-01) e le mappe di Platt di regole che non ci sono piu' (`board-3`). */
    val LASCIATE = listOf("ai/", "ai_keys/", "learning/platt_")
    /** Riscritte al primo avvio, per mestiere: la versione delle mappe del modello, la posizione se se ne prende una, la copia del manifesto remoto. */
    val RISCRITTE = setOf("learning/platt_version", "last_fix/last_fix_at", "last_fix/last_fix_latitude", "last_fix/last_fix_longitude", "fluid_engine/engine_manifest_fetched_at", "fluid_engine/engine_manifest_json")
  }
}
