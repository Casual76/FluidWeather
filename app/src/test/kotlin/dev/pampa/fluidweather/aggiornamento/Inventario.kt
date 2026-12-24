package dev.pampa.fluidweather.aggiornamento

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.foundation.UpdateChannel
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.TutorialCatalog
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

/**
 * Quello che l'app dice del suo archivio, letto con le **sue** classi: conteggi, valori, impronte. Lo stesso file si compila
 * nella 2.1.3, che scrive `inventario.json`, e qui, che lo rifa' dopo l'aggiornamento e lo confronta. Si nominano i campi uno
 * per uno: quelli nuovi non fanno differenza, uno sparito non compila.
 */
internal object Inventario {

  fun impronta(righe: Iterable<String>): String {
    val sha = MessageDigest.getInstance("SHA-256")
    righe.forEach { sha.update(it.toByteArray()); sha.update('\n'.code.toByte()) }
    return sha.digest().take(12).joinToString("") { "%02x".format(it) }
  }

  private fun elenco(righe: List<String>, primo: Any? = null, ultimo: Any? = null) = JSONObject().apply {
    put("quanti", righe.size)
    primo?.let { put("primo", it) }
    ultimo?.let { put("ultimo", it) }
    put("impronta", impronta(righe))
  }

  private fun oggetto(vararg voci: Pair<String, Any?>) = JSONObject().apply { voci.forEach { (k, v) -> put(k, v?.toString() ?: JSONObject.NULL) } }

  suspend fun di(graph: AppGraph): JSONObject = JSONObject().apply {
    val letture = graph.pressureRepository.samplesSince(0L)
    put("barometro", elenco(
      letture.map { listOf(it.timestampMillis, it.pressureHpa, it.source, it.burstId, it.altitudeMeters, it.latitude, it.longitude, it.activity, it.activityConfidence).joinToString("|") },
      letture.firstOrNull()?.timestampMillis, letture.lastOrNull()?.timestampMillis,
    ).apply {
      put("per sorgente", JSONObject(letture.groupingBy { it.source.name }.eachCount().toSortedMap() as Map<*, *>))
      put("per attivita'", JSONObject(letture.groupingBy { it.activity.name }.eachCount().toSortedMap() as Map<*, *>))
      put("senza quota", letture.count { it.altitudeMeters == null })
      put("senza posizione", letture.count { it.latitude == null })
      put("media delle ore", graph.pressureRepository.averageStationPressureSince(0L)?.toString() ?: JSONObject.NULL)
    })
    put("taratura", graph.calibrationStore.current()?.let {
      oggetto("errore" to it.biasHpa, "fiducia" to it.confidence, "quando" to it.calibratedAtMillis, "letture" to it.sampleCount, "locale" to it.localMslHpa,
        "riferimento" to it.referenceMslHpa, "quota" to it.altitudeMeters, "tratti" to it.segmentCount, "dispersione" to it.spreadHpa)
    } ?: JSONObject.NULL)
    put("esito della taratura", graph.calibrationStore.lastOutcome.first()?.name ?: JSONObject.NULL)
    put("raffica in sospeso", graph.calibrationStore.pendingBurst.first()?.let { oggetto("id" to it.burstId, "da" to it.startedAtMillis, "a" to it.endedAtMillis) } ?: JSONObject.NULL)
    put("memoria del barometro", graph.barometerBaselineStore.current().let {
      oggetto("quota" to it.referenceAltitudeMeters, "normale" to it.normalHpa, "normale del" to it.normalUpdatedAtMillis, "gradi" to it.lastTemperatureC, "latitudine" to it.latitude, "longitudine" to it.longitude)
    })
    val verdetti = graph.nowcastHistoryStore.since(0L)
    put("verdetti", elenco(verdetti.map { listOf(it.timestampMillis, it.probability01, it.probability13, it.probability36, it.level, it.variant).joinToString("|") },
      verdetti.firstOrNull()?.timestampMillis, verdetti.lastOrNull()?.timestampMillis))
    val emessi = graph.learningRepository.issuesSince(0L)
    put("apprendimento: pronostici", elenco(emessi.map { listOf(it.issuedAtMillis, it.features, it.rawProbability01, it.rawProbability13, it.rawProbability36, it.modelVersion, it.tier, it.roundId).joinToString("|") },
      emessi.firstOrNull()?.issuedAtMillis, emessi.lastOrNull()?.issuedAtMillis))
    val esiti = graph.learningRepository.outcomesSince(0L).sortedWith(compareBy({ it.issuedAtMillis }, { it.window }))
    put("apprendimento: esiti", elenco(esiti.map { "${it.issuedAtMillis}|${it.window}|${it.rained}" }))
    put("mappe di Platt", graph.learningStore.snapshot().let { m ->
      JSONObject().put("versione", m.version ?: JSONObject.NULL).put("ultima stima", m.lastFitMillis).put("mappe", m.records.size)
        .put("impronta", impronta(m.records.map { listOf(it.variant, it.window, it.a, it.b, it.samples, it.wet, it.dry, it.status, it.active, it.fittedAtMillis).joinToString("|") }))
    })
    val verifiche = graph.verificationStore.allVerifications(0L)
    put("verifiche dei servizi", elenco(verifiche.map { listOf(it.providerId, it.variable, it.horizonBucket, it.absoluteError, it.verifiedAtMillis).joinToString("|") }.sorted(),
      verifiche.minOfOrNull { it.verifiedAtMillis }, verifiche.maxOfOrNull { it.verifiedAtMillis }))
    val giudicate = graph.rainEventStore.allVerifications()
    put("eventi di pioggia giudicati", elenco(giudicate.map { v ->
      val p = v.prediction
      listOf(p.placeKey, p.latitude, p.longitude, p.roundId, p.providerId, p.window, p.issuedAtMillis, p.probability, p.modelVersion, p.tier, v.rained, v.truthSumMm, v.truthVoters, v.truthSource, v.settledAtMillis).joinToString("|")
    }.sorted()))
    val inAttesa = graph.rainEventStore.pendingIssuedBefore(Long.MAX_VALUE)
    put("eventi di pioggia in attesa", elenco(inAttesa.map { p -> listOf(p.placeKey, p.roundId, p.providerId, p.window, p.probability, p.modelVersion).joinToString("|") }.sorted()))
    put("climatologia", elenco(graph.localClimatologyStore.all().sortedBy { it.cellKey }.map { listOf(it.cellKey, it.latitude, it.longitude, it.climatology, it.baselines, it.builtAtMillis).joinToString("|") }))
    put("localita'", JSONArray(graph.savedLocationsRepository.places.first().filterNot { it.isGps }.map { oggetto("id" to it.id, "nome" to it.name, "regione" to it.region, "latitudine" to it.latitude, "longitudine" to it.longitude, "fuso" to it.zoneId) }))
    put("scelta all'avvio", if (graph.selectedPlaceStore.current() == Place.GPS_ID) "dove sono" else graph.selectedPlaceStore.current().toString())
    put("momenti", JSONArray(graph.routineWindowStore.current().map { oggetto("id" to it.id, "nome" to it.name, "giorni" to it.daysOfWeek.sorted(), "dalle" to it.start, "alle" to it.end, "oltre mezzanotte" to it.crossesMidnight) }))
    put("segnalazioni", JSONArray(graph.observationRepository.since(0L).map { oggetto("id" to it.id, "quando" to it.timestampMillis, "cosa" to it.condition, "latitudine" to it.latitude, "longitudine" to it.longitude, "posto" to it.placeName) }))
    put("preferenze", preferenze(graph))
    put("chiavi dei servizi", JSONObject(graph.providerKeysStore.current().toSortedMap() as Map<*, *>))
    put("registro degli avvisi", graph.notificationLedgerStore.current().let {
      oggetto("allerta del barometro" to it.nowcastAlertAtMillis, "sua probabilita'" to it.nowcastAlertProbability, "accesa" to it.nowcastAlertActive, "pioggia dalle" to it.precipitationOnsetMillis,
        "pioggia fino alle" to it.precipitationEndMillis, "allerte ufficiali" to it.officialAlertIds, "riepilogo del" to it.summaryEpochDay)
    })
    put("istantanee", JSONObject().apply {
      for (chiave in listOf(WeatherSnapshot.GPS_KEY) + graph.savedLocationsRepository.places.first().filterNot { it.isGps }.map { WeatherSnapshot.keyFor(it.id) }) {
        val s = graph.weatherSnapshotStore.read(chiave)
        put(chiave, s?.let {
          oggetto("presa" to it.fetchedAtMillis, "latitudine" to it.latitude, "longitudine" to it.longitude, "fuso" to it.zoneId, "ore" to it.fused.hours.size, "servizi" to it.fetches.size,
            "gradi e pressione" to impronta(it.fused.hours.map { h -> listOf(h.timestampMillis, h.values[FusionVariables.TEMPERATURE]?.value, h.values[FusionVariables.PRESSURE_MSL]?.value).joinToString("|") }),
            "ultimo giro iscritto" to it.predictionsRegisteredAtMillis)
        } ?: JSONObject.NULL)
      }
    })
    put("ultima posizione", graph.lastFixStore.current()?.let { oggetto("latitudine" to it.latitude, "longitudine" to it.longitude, "quando" to it.fixedAtMillis) } ?: JSONObject.NULL)
    put("ultima attivita'", graph.latestActivityStore.current()?.let { oggetto("quale" to it.kind, "fiducia" to it.confidence, "quando" to it.observedAtMillis, "ultimo viaggio" to graph.latestActivityStore.lastInTransitMillis()) } ?: JSONObject.NULL)
    put("arresti anomali", JSONArray(graph.crashLog.records.value.map { oggetto("quando" to it.atMillis, "dove" to it.label, "cosa" to it.summary, "traccia" to impronta(it.stackTrace.trim().lines())) }))
  }

  private suspend fun preferenze(graph: AppGraph) = JSONObject().apply {
    put("campionamento", graph.samplingSettingsStore.current().let { oggetto("modalita'" to it.mode, "continuo ad app aperta" to it.continuousWhileOpen) })
    put("un servizio solo", graph.fusionSettingsStore.currentOnlyProviderId() ?: JSONObject.NULL)
    put("tema", tema(graph.engineSettingsStore.current()))
    put("vetro", graph.appearanceSettingsStore.current().let { oggetto("automatico" to it.autoGlass, "a mano" to it.manualLevel, "meno col risparmio" to it.reduceOnPowerSave) })
    put("ordine della Home", JSONArray(graph.homeLayoutStore.current()))
    put("unita'", graph.unitsStore.overrides.first().let { oggetto("temperatura" to it.temperature, "vento" to it.wind, "pressione" to it.pressure, "pioggia" to it.precipitation, "distanza" to it.distance) })
    put("notifiche", graph.notificationSettingsStore.current().let {
      oggetto("barometro" to it.nowcastAlert, "pioggia" to it.precipitation, "ufficiali" to it.officialAlerts, "riepilogo" to it.dailySummary, "ora del riepilogo" to "${it.summaryHour}:${it.summaryMinute}")
    })
    put("aggiornamenti", oggetto("canale" to graph.releaseSettings.currentChannel(), "versione ignorata" to graph.releaseSettings.ignoredVersion.first()))
    put("introduzione finita", graph.onboardingStore.done.first())
    put("suggerimenti", JSONObject().put("visti", JSONArray(graph.tutorialStore.currentSeen().sorted())).put("spenti", graph.tutorialStore.disabledAll.first()).put("dalla versione", graph.tutorialStore.currentBaseline() ?: JSONObject.NULL))
  }

  private fun tema(s: EngineSettings) = oggetto("tema" to s.themeMode, "accento" to s.accentMode, "colore" to s.customAccentName, "dallo sfondo" to s.dynamicColorEnabled, "nero" to s.amoledEnabled, "vibrazione" to s.hapticsEnabled)

  /** I nomi che l'app puo' aver scritto su disco: voci di enum, identificativi di tessere, servizi, colori, suggerimenti. */
  fun nomi(): JSONObject = JSONObject().apply {
    fun gruppo(nome: String, valori: List<String>) = put(nome, JSONArray(valori))
    gruppo("campionamento", SamplingMode.entries.map { it.name })
    gruppo("sorgenti", SampleSource.entries.map { it.name })
    gruppo("attivita'", ActivityKind.entries.map { it.name })
    gruppo("segnalazioni", ObservedCondition.entries.map { it.name })
    gruppo("tempo", WeatherKind.entries.map { it.name })
    gruppo("vetro", GlassLevel.entries.map { it.name })
    gruppo("unita'", (TemperatureUnit.entries + WindUnit.entries + PressureUnit.entries + PrecipitationUnit.entries + DistanceUnit.entries).map { it.name })
    gruppo("esiti della taratura", CalibrationOutcome.entries.map { it.name })
    gruppo("distanza delle previsioni", HorizonBucket.entries.map { it.name })
    gruppo("tema", ThemeMode.entries.map { it.name })
    gruppo("accento", AccentMode.entries.map { it.name })
    gruppo("colori", WeatherAccent.palettes.map { it.name })
    gruppo("canale degli aggiornamenti", UpdateChannel.entries.map { it.name })
    gruppo("tessere", HomeWidget.entries.map { it.id })
    gruppo("canali delle notifiche", NotificationChannelKind.entries.map { it.id })
    gruppo("servizi", ProviderRegistry.all.map { it.id })
    gruppo("variabili giudicate", FusionVariables.verified)
    gruppo("classifica della pioggia", listOf(RainBoardIds.BAROMETER, RainBoardIds.BAROMETER_SOLO, RainBoardIds.ALWAYS_ZERO, RainBoardIds.CLIMATOLOGY))
    gruppo("suggerimenti", TutorialCatalog.all.map { it.id })
  }

  /** Le chiavi scritte in un file di preferenze, coi loro tipi: si legge da una copia, che DataStore ne vuole uno per file. */
  suspend fun chiaviDi(file: File): Map<String, Any> {
    val copia = File.createTempFile("chiavi", ".preferences_pb")
    file.copyTo(copia, overwrite = true)
    val ambito = CoroutineScope(Dispatchers.IO + SupervisorJob())
    return try {
      PreferenceDataStoreFactory.create(scope = ambito) { copia }.data.first().asMap().entries.associate { it.key.name to it.value }.toSortedMap()
    } finally {
      ambito.cancel()
      copia.delete()
    }
  }

  /** Tutte le chiavi di tutti i file di preferenze sotto [dati]: file → chiave → «Tipo valore» (o l'impronta, se lungo). */
  suspend fun tutteLeChiavi(dati: File): JSONObject = JSONObject().apply {
    File(dati, "files/datastore").listFiles().orEmpty().filter { it.name.endsWith(".preferences_pb") }.sortedBy { it.name }.forEach { file ->
      put(file.name.removeSuffix(".preferences_pb"), JSONObject().apply { chiaviDi(file).forEach { (k, v) -> put(k, scritto(v)) } })
    }
  }

  fun scritto(v: Any): String {
    val testo = if (v is Set<*>) v.map { it.toString() }.sorted().joinToString(",") else v.toString()
    val tipo = if (v is Set<*>) "Set" else v.javaClass.simpleName
    return "$tipo " + if (testo.length > 160) "impronta ${impronta(listOf(testo))} (${testo.length} caratteri)" else testo
  }

  /** Le differenze fra due inventari, percorso per percorso. */
  fun differenze(prima: Any?, dopo: Any?, dove: String = ""): List<String> = when {
    prima is JSONObject && dopo is JSONObject -> (prima.keys().asSequence() + dopo.keys().asSequence()).distinct().toList().flatMap { differenze(prima.opt(it), dopo.opt(it), "$dove/$it") }
    prima is JSONArray && dopo is JSONArray && prima.length() == dopo.length() -> (0 until prima.length()).flatMap { differenze(prima.opt(it), dopo.opt(it), "$dove[$it]") }
    prima.toString() == dopo.toString() -> emptyList()
    else -> listOf("$dove: ${prima.toString().take(200)} → ${dopo.toString().take(200)}")
  }
}
