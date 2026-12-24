package dev.pampa.fluidweather.aggiornamento

import android.app.AlarmManager
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.work.WorkManager
import dev.antigravity.fluidengine.ai.keys.ThinkingLevel
import dev.antigravity.fluidengine.ai.provider.OpenRouterDataPolicy
import dev.antigravity.fluidengine.ai.provider.ProviderId
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.foundation.UpdateChannel
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.FluidWeatherApp
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.GIORNO
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.ORA
import dev.pampa.fluidweather.aggiornamento.MeteoFinto.T0
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.appwidget.FluidWeatherAppWidgetReceiver
import java.io.File
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/**
 * Riempie l'archivio con la 2.1.3 vera (tag `stable-fluidweather-v2.1.3`, 656b52b2) e ne porta fuori i file. Gira nella sua
 * worktree: come si lancia sta in `tools/aggiornamento-2.1.3/LEGGIMI.md`. I risultati vanno in `app/build/archivio-2.1.3/`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT", instrumentedPackages = ["dev.pampa.fluidweather"], shadows = [GeocoderFinto::class])
class Archivio213Test {
  private val uscita = File("build/archivio-2.1.3").apply { mkdirs() }
  private val caso = Random(213)

  // Il barometro di un telefono: un mese a Bologna, un viaggio in collina, un riavvio.

  private val casa = Triple(44.4938, 11.3387, 54.0)
  private val collina = Triple(44.4120, 11.3710, 285.0)

  /** Quanti minuti fra una passata e l'altra, e quante letture per passata: le quattro modalita', una dopo l'altra. */
  private fun ritmo(giorniFa: Long): Triple<Long, Int, SampleSource> = when (giorniFa) {
    in 30..99 -> Triple(15, 2, SampleSource.PERIODIC)
    in 23..29 -> Triple(20, 1, SampleSource.PERIODIC)
    22L -> Triple(5, 1, SampleSource.PERIODIC)
    in 3..21 -> Triple(30, 1, SampleSource.PERIODIC)
    in 1..2 -> Triple(15, 1, SampleSource.PERIODIC)
    else -> Triple(5, 1, SampleSource.PERIODIC)
  }

  private var passate = 0L

  private fun passata(t: Long, quante: Int, sorgente: SampleSource, conPosizione: Boolean = true, conQuota: Boolean = true): List<PressureSample> {
    val ora = Math.floorMod((t + ORA) / ORA, 24L)
    val giorniFa = (T0 - t) / GIORNO
    val viaggio = giorniFa in listOf(6L, 13L, 27L) && ora in 14..18
    val inMoto = viaggio && ora in listOf(14L, 18L)
    val (lat, lon, quota) = if (viaggio && !inMoto) collina else casa
    val dove = conPosizione && passate % 7 != 3L
    val alta = dove && conQuota && passate % 5 != 1L
    val tremolio = (passate % 5 - 2) * 2e-5
    val quotaLetta = quota + (passate % 9 - 4) * 1.5
    val attivita = when {
      inMoto -> ActivityKind.IN_VEHICLE
      ora in 8..8 -> if (passate % 2 == 0L) ActivityKind.WALKING else ActivityKind.ON_BICYCLE
      ora == 19L && passate % 3 == 0L -> ActivityKind.RUNNING
      passate % 11 == 0L -> ActivityKind.UNKNOWN
      else -> ActivityKind.STILL
    }
    val id = if (quante > 1) UUID(0L, 0x2130000L + passate).toString() else null
    passate++
    return (0 until quante).map { i ->
      val istante = t + i * 1_000L
      // Il sensore da' centesimi in virgola mobile corta, come quelli veri.
      val letta = (Math.round(MeteoFinto.stazioneHpa(istante, if (inMoto) (casa.third + collina.third) / 2 else quota) * 100 + caso.nextInt(-3, 4)) / 100.0).toFloat().toDouble()
      PressureSample(istante, letta, sorgente, id, if (alta) quotaLetta else null, if (dove) lat + tremolio else null, if (dove) lon - tremolio else null,
        attivita, if (attivita == ActivityKind.UNKNOWN) null else 60 + (passate % 4).toInt() * 10)
    }
  }

  private fun letture(da: Long, a: Long, ritmo: (Long) -> Triple<Long, Int, SampleSource> = ::ritmo, conPosizione: Boolean = true, conQuota: Boolean = true): List<PressureSample> = buildList {
    var t = da
    while (t < a) {
      val giorniFa = (T0 - t) / GIORNO
      // Nove giorni fa il telefono si e' spento per la notte e riacceso la mattina: le letture prima e dopo un riavvio.
      val spento = T0 - t in (9 * GIORNO - 3 * ORA)..(9 * GIORNO + 4 * ORA)
      val (minuti, quante, sorgente) = ritmo(giorniFa)
      if (!spento) addAll(passata(t, quante, if (giorniFa < 1 && Math.floorMod(t / (5 * 60_000L), 3L) == 0L) SampleSource.SURVEILLANCE else sorgente, conPosizione, conQuota))
      t += minuti * 60_000L
    }
  }

  private fun raffica(da: Long, id: String, quota: Boolean): List<PressureSample> = (0 until 600).map { s ->
    val t = da + s * 1_000L
    PressureSample(t, (Math.round(MeteoFinto.stazioneHpa(t, casa.third) * 100 + s % 3 - 1) / 100.0).toFloat().toDouble(), SampleSource.CALIBRATION, id,
      if (quota) casa.third + (s / 45 % 3 - 1) else null, casa.first, casa.second, ActivityKind.STILL, 100)
  }

  private fun TelefonoFinto.accendiLApp(): FluidWeatherApp {
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    val app = avvia(FluidWeatherApp::class.java) { it.graph }
    // Quello che `onCreate` lancia da solo finisce: il manifesto remoto e la versione dei suggerimenti sono gli ultimi.
    aspettaChe("il primo avvio della 2.1.3") { fai { app.graph.tutorialStore.currentBaseline() } != null }
    respira(300)
    return app
  }

  /** La taratura come la fa l'app quando il meteo non risponde subito: la raffica in archivio, e la stima appena si puo'. */
  private fun TelefonoFinto.tara(graph: AppGraph, quota: Boolean) {
    val da = ora() - 700_000L
    fai {
      graph.pressureRepository.record(raffica(da, UUID(1L, da).toString(), quota))
      graph.calibrationStore.setPendingBurst(PendingCalibrationBurst(UUID(1L, da).toString(), da, da + 600_000L))
      assertTrue("la taratura non riesce", graph.calibrationController.retryPendingEstimate())
    }
  }

  private fun esporta(telefono: TelefonoFinto, nome: String, graph: AppGraph, altro: JSONObject.() -> Unit = {}) {
    // Il crash finto resta da annunciare; niente gira piu' da qui in poi.
    telefono.respira(500)
    val inventario = telefono.fai { Inventario.di(graph) }
    inventario.altro()
    telefono.uccidi()
    inventario.put("chiavi", telefono.fai { Inventario.tutteLeChiavi(telefono.dati) })
    val file = telefono.dati.walkTopDown().filter { it.isFile }.map { it.relativeTo(telefono.dati).path to it }.sortedBy { it.first }.toList()
    assertTrue("il database non e' chiuso", file.none { it.first.endsWith("-wal") && it.second.length() > 0 })
    inventario.put("file", JSONObject().apply { file.filterNot { it.first.startsWith("cache/providers/") }.forEach { (p, f) -> put(p, f.length()) } })
    val dentro = file.filter { (p, _) -> p.startsWith("files/") || p == "databases/fluidweather.db" || p.startsWith("shared_prefs/") || p.startsWith("cache/ai") }
    val zip = File(uscita, "$nome.zip")
    ZipOutputStream(zip.outputStream()).use { z ->
      z.setLevel(9)
      dentro.forEach { (p, f) ->
        z.putNextEntry(ZipEntry(p).apply { time = 1_795_000_000_000L })
        f.inputStream().use { it.copyTo(z) }
        z.closeEntry()
      }
    }
    File(uscita, "$nome.json").writeText(inventario.toString(1))
    println("ARCHIVIO $nome: ${zip.length()} byte, ${dentro.size} file; inventario ${File(uscita, "$nome.json").length()} byte")
    file.forEach { (p, f) -> println("  ${f.length()}\t$p") }
  }

  @Test fun pieno() {
    val telefono = TelefonoFinto(T0 - 40 * GIORNO)
    try {
      telefono.concediLaPosizioneDuranteLUso()
      telefono.concedi(android.Manifest.permission.POST_NOTIFICATIONS)
      telefono.sta(casa.first, casa.second, casa.third)
      val app = telefono.accendiLApp()
      val graph = app.graph
      // La prima mezz'ora: introduzione, localita', scelte.
      telefono.fai {
        graph.onboardingStore.setDone(true)
        graph.savedLocationsRepository.save(Place(9_000_001L, "Provvisoria", null, 41.9028, 12.4964))
        graph.savedLocationsRepository.save(Place(2_147_714L, "Sydney", "Nuovo Galles del Sud", -33.8688, 151.2093, "Australia/Sydney"))
        graph.savedLocationsRepository.save(Place(3_181_928L, "Bologna", "Emilia-Romagna", 44.4949, 11.3426, null))
        graph.savedLocationsRepository.remove(9_000_001L)
        graph.notificationSettingsStore.setEnabled(NotificationChannelKind.DAILY_SUMMARY, true)
        graph.notificationSettingsStore.setEnabled(NotificationChannelKind.OFFICIAL_ALERTS, true)
        graph.notificationSettingsStore.setSummaryTime(6, 45)
        graph.providerKeysStore.set(ProviderRegistry.OPENWEATHERMAP, "FINTA-owm-0000")
        graph.providerKeysStore.set(ProviderRegistry.METEOSOURCE, "FINTA-meteosource-1111")
        graph.routineWindowStore.upsert(RoutineWindow("m-1", "Pedalata", setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY), LocalTime.of(17, 30), LocalTime.of(18, 45)))
        graph.routineWindowStore.upsert(RoutineWindow("m-2", "Turno di notte", setOf(DayOfWeek.FRIDAY, DayOfWeek.SUNDAY), LocalTime.of(22, 0), LocalTime.of(6, 30)))
        graph.routineWindowStore.upsert(RoutineWindow("m-3", "Bucato", DayOfWeek.entries.toSet(), LocalTime.of(9, 0), LocalTime.of(12, 0)))
      }

      // I giri: uno al mattino tutti i giorni (col riepilogo), due al giorno negli ultimi cinque giorni, ogni ora dalla sera prima.
      val giri = sortedMapOf<Long, CycleTrigger>()
      for (n in 31 downTo 0) giri[T0 - n * GIORNO - 3 * ORA - 35 * 60_000L] = CycleTrigger.DAILY_SUMMARY
      for (n in 1..11) giri[T0 - n * 12 * ORA + 7 * 60_000L] = CycleTrigger.SAMPLING_PASS
      for (n in 0..13) giri[T0 - n * ORA - 15 * 60_000L] = CycleTrigger.SAMPLING_PASS
      for (n in 7..10) giri[T0 - n * 30 * 60_000L] = CycleTrigger.SAMPLING_PASS

      val nascita = T0 - 31 * GIORNO - 5 * ORA
      var fin = nascita
      var tarato = false
      for ((quando, motivo) in giri) {
        telefono.vaiA(quando)
        telefono.sta(casa.first, casa.second, casa.third)
        telefono.fai { graph.pressureRepository.record(letture(fin, quando)) }
        fin = quando
        if (!tarato && quando > T0 - 26 * GIORNO) {
          telefono.fai { graph.snapshotRefresher.refresh(WeatherSnapshot.GPS_KEY, casa.first, casa.second) }
          telefono.tara(graph, quota = true)
          tarato = true
        }
        telefono.fai { graph.backgroundCycle.run(motivo) }
      }
      val registro = telefono.fai { graph.notificationLedgerStore.current() }
      println("REGISTRO $registro")
      assertEquals("la pioggia in corso l'ha annunciata il giro vero", MeteoFinto.PIOGGIA_DI_OGGI.first, registro.precipitationOnsetMillis)
      assertEquals(listOf("${MeteoFinto.ID_ALLERTA}@Emilia-Romagna"), registro.officialAlertIds)

      telefono.vaiA(T0 - 5 * 60_000L)
      telefono.fai {
        graph.pressureRepository.record(letture(fin, T0 - 5 * 60_000L))
        // Una misura a mano, ieri pomeriggio.
        graph.pressureRepository.record(raffica(T0 - 17 * ORA, UUID(2L, 1L).toString(), quota = false).take(100).map { it.copy(source = SampleSource.MANUAL_BURST) })
        graph.pressureRepository.record((0 until 30).map { passata(T0 - 15 * ORA + it * 5_000L, 1, SampleSource.CONTINUOUS).single() })
        // Le segnalazioni, coi quattro modi di farle: dove sono, in una localita', senza sapere dove.
        graph.observationRepository.record(ObservedCondition.RAIN, T0 - 3 * GIORNO, casa.first, casa.second, "Bologna")
        graph.observationRepository.record(ObservedCondition.FOG, T0 - 40 * ORA, casa.first, casa.second, null)
        graph.observationRepository.record(ObservedCondition.THUNDERSTORM, T0 - 20 * ORA, -33.8688, 151.2093, "Sydney")
        graph.observationRepository.record(ObservedCondition.HAIL, T0 - 2 * ORA, null, null, null)
        // Le preferenze, tutte diverse da quelle di serie. Restano accesi i canali «pioggia» e «allerte»: spenti, non proverebbero niente.
        graph.samplingSettingsStore.setMode(SamplingMode.MASSIMA)
        graph.samplingSettingsStore.setContinuousWhileOpen(true)
        graph.fusionSettingsStore.setOnlyProvider(ProviderRegistry.OPEN_METEO_ECMWF)
        for (place in graph.savedLocationsRepository.places.first().filterNot { it.isGps }) {
          graph.snapshotRefresher.refresh(WeatherSnapshot.keyFor(place.id), place.latitude, place.longitude)
        }
        graph.engineSettingsStore.update {
          it.copy(themeMode = ThemeMode.DARK, accentMode = AccentMode.CUSTOM_PRESET, customAccentName = "ocean", dynamicColorEnabled = false, amoledEnabled = true, hapticsEnabled = false)
        }
        graph.appearanceSettingsStore.setAutoGlass(false)
        graph.appearanceSettingsStore.setManualLevel(GlassLevel.REDUCED)
        graph.appearanceSettingsStore.setReduceOnPowerSave(false)
        graph.homeLayoutStore.setOrder(listOf("daily", "pressure", "air-quality", "nowcast", "moon", "hourly", "sun", "details", "precipitation"))
        graph.unitsStore.setTemperature(TemperatureUnit.FAHRENHEIT)
        graph.unitsStore.setWind(WindUnit.KNOTS)
        graph.unitsStore.setPressure(PressureUnit.MMHG)
        graph.unitsStore.setPrecipitation(PrecipitationUnit.INCH)
        graph.unitsStore.setDistance(DistanceUnit.MILES)
        graph.notificationSettingsStore.setEnabled(NotificationChannelKind.NOWCAST_ALERT, false)
        graph.releaseSettings.setChannel(UpdateChannel.BETA)
        graph.releaseSettings.setIgnoredVersion("2.1.9")
        graph.tutorialStore.markSeen(listOf("home_reorder", "pill_tap_swipe", "home_alert_row", "radar_button"))
        graph.tutorialStore.setDisabledAll(true)
        graph.latestActivityStore.store(LatestActivity(ActivityKind.ON_BICYCLE, 80, T0 - 26 * ORA), inTransit = true)
        graph.latestActivityStore.store(LatestActivity(ActivityKind.STILL, 95, T0 - 20 * 60_000L), inTransit = false)
        // L'assistente con le chiavi proprie: nella 2.2 non c'e' piu' (D-01), e si guarda che se ne vada per intero.
        val ai = graph.aiAssistant
        ai.keys.set(ProviderId.GROQ, "FINTA-groq-2222")
        ai.keys.markVerified(ProviderId.GROQ, T0 - 12 * GIORNO)
        ai.keys.set(ProviderId.OPENROUTER, "FINTA-openrouter-3333")
        ai.settings.setEnabled(true)
        ai.settings.setConsentAccepted(T0 - 12 * GIORNO)
        ai.settings.setActionsEnabled(true)
        ai.settings.setSpeakReplies(true)
        ai.settings.setThinking(ThinkingLevel.HIGH)
        ai.settings.setChatOrder(listOf(ProviderId.OPENROUTER, ProviderId.GROQ, ProviderId.GEMINI))
        ai.settings.setSttOrder(listOf(ProviderId.GEMINI, ProviderId.GROQ, ProviderId.OPENROUTER))
        ai.settings.setChatModel(ProviderId.GROQ, "finto/modello-chat")
        ai.settings.setDeepModel(ProviderId.OPENROUTER, "finto/modello-profondo")
        ai.settings.setOpenRouterFallbacks(listOf("finto/riserva"))
        ai.settings.setOpenRouterDataPolicy(OpenRouterDataPolicy.DENY)
        ai.settings.markModelsRefreshed(ProviderId.GROQ, T0 - 2 * GIORNO)
        graph.crashLog.record(IllegalStateException("arresto finto per la prova"), "2.1.3 · main")
      }
      telefono.sta(casa.first, casa.second, casa.third)
      telefono.fai { graph.backgroundCycle.run(CycleTrigger.MANUAL) }
      assertEquals("l'ultimo giro non ha annunciato altro", registro.precipitationOnsetMillis, telefono.fai { graph.notificationLedgerStore.current() }.precipitationOnsetMillis)
      File(telefono.dati, "cache/ai").mkdirs()
      File(telefono.dati, "cache/ai/catalogo-finto.json").writeText("{}")

      // Un widget messo sulla schermata: Glance tiene in un file chi lo disegna.
      runCatching {
        val gestore = AppWidgetManager.getInstance(app)
        shadowOf(gestore).setAllowedToBindAppWidgets(true)
        val nome = ComponentName(app, FluidWeatherAppWidgetReceiver::class.java)
        gestore.bindAppWidgetIdIfAllowed(7, nome)
        telefono.base.sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setComponent(nome).putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, intArrayOf(7)))
        telefono.respira(5_000)
      }.onFailure { println("WIDGET $it") }

      telefono.vaiA(T0)
      telefono.fai { graph.samplingScheduler.applyCurrentMode(); graph.rescheduleDailySummary() }
      esporta(telefono, "pieno", graph) {
        put("lavori", lavori(app))
        put("sveglie", sveglie(app))
        put("nomi", Inventario.nomi())
      }
      val dentro = JSONObject(File(uscita, "pieno.json").readText())
      for (chiave in listOf("taratura", "ultima posizione", "ultima attivita'")) assertTrue(chiave, !dentro.isNull(chiave))
      for (chiave in listOf("barometro", "verdetti", "apprendimento: pronostici", "apprendimento: esiti", "verifiche dei servizi", "eventi di pioggia giudicati", "eventi di pioggia in attesa", "climatologia")) {
        assertTrue("$chiave e' vuoto", dentro.getJSONObject(chiave).getInt("quanti") > 0)
      }
      assertNotNull(dentro.getJSONObject("taratura").getString("quota").toDoubleOrNull())
    } finally {
      telefono.spegni()
    }
  }

  /** Appena installata e mai aperta oltre la prima pagina dell'introduzione: niente permessi, niente localita'. */
  @Test fun nuovo() {
    val telefono = TelefonoFinto(T0 - ORA)
    try {
      val app = telefono.accendiLApp()
      telefono.vaiA(T0)
      esporta(telefono, "nuovo", app.graph) { put("lavori", lavori(app)); put("sveglie", sveglie(app)) }
    } finally {
      telefono.spegni()
    }
  }

  /** Due giorni di vita, con un telefono che da' la posizione ma mai la quota: la taratura non sa a che altezza fu fatta. */
  @Test fun senzaQuota() {
    val telefono = TelefonoFinto(T0 - 2 * GIORNO)
    try {
      telefono.concediLaPosizioneDuranteLUso()
      telefono.concedi(android.Manifest.permission.POST_NOTIFICATIONS)
      telefono.sta(casa.first, casa.second, null)
      val app = telefono.accendiLApp()
      val graph = app.graph
      telefono.fai { graph.onboardingStore.setDone(true) }
      telefono.vaiA(T0 - 2 * GIORNO + ORA)
      telefono.sta(casa.first, casa.second, null)
      telefono.fai { graph.snapshotRefresher.refresh(WeatherSnapshot.GPS_KEY, casa.first, casa.second) }
      telefono.tara(graph, quota = false)
      var fin = T0 - 2 * GIORNO + ORA
      for (n in 7 downTo 0) {
        val quando = T0 - n * 6 * ORA - 2 * 60_000L
        if (quando <= fin) continue
        telefono.vaiA(quando)
        telefono.sta(casa.first, casa.second, null)
        telefono.fai {
          graph.pressureRepository.record(letture(fin, quando, { Triple(30, 2, SampleSource.PERIODIC) }, conQuota = false))
          graph.backgroundCycle.run(CycleTrigger.SAMPLING_PASS)
        }
        fin = quando
      }
      telefono.vaiA(T0)
      esporta(telefono, "senza-quota", graph)
      val taratura = JSONObject(File(uscita, "senza-quota.json").readText()).getJSONObject("taratura")
      assertTrue("$taratura", taratura.isNull("quota"))
    } finally {
      telefono.spegni()
    }
  }

  private fun lavori(app: Application) = JSONObject().apply {
    for (nome in listOf("pressure-sampling", "pressure-sampling-now", "pressure-sampling-massima")) {
      put(nome, JSONArray(WorkManager.getInstance(app).getWorkInfosForUniqueWork(nome).get().map { "${it.state} ${it.tags.sorted()}" }))
    }
  }

  @Suppress("DEPRECATION")
  private fun sveglie(app: Application) = JSONArray(
    shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).scheduledAlarms.map { "${shadowOf(it.operation).savedIntent.component?.className} alle ${it.triggerAtTime}" },
  )
}
