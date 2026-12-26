package dev.pampa.fluidweather.core.cycle

import androidx.work.ListenableWorker
import dev.antigravity.fluidengine.foundation.live.FluidLiveKind
import dev.antigravity.fluidengine.foundation.live.FluidLiveOrigin
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdateSink
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NotificationUrgency
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.ResolvedWeatherZone
import dev.pampa.fluidweather.core.model.RoutineOccurrence
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.model.WeatherEvidence
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherInterval
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.RainStretch
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.cleaning.BarometricRegime
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata2bNotificationsAndBatteryTest {

  private val zone: ZoneId = ZoneId.of("Europe/Rome")
  /** 2026-06-15 12:00 Europe/Rome (giorno). */
  private val noon = 1_781_517_600_000L
  /** 2026-06-15 23:00 Europe/Rome (fascia silenziosa 22-07). */
  private val lateNight = noon + 11 * 3_600_000L

  private val texts = object : NotificationTexts {
    override fun nowcastTitle() = "Allerta barometro"
    override fun nowcastText(window: String, probabilityPercent: Int) = "Pioggia $window: $probabilityPercent%"
    override fun nowcastBigText(window: String, probabilityPercent: Int, lowPercent: Int, highPercent: Int, factors: String?) =
      "Big $probabilityPercent%"
    override fun factorLabel(name: String) = name
    override fun onsetTitle(kind: WeatherKind?) = "Pioggia in arrivo"
    override fun onsetHeavierTitle(kind: WeatherKind?) = "Pioggia più forte in arrivo"
    override fun onsetText(time: String, here: Boolean) = "Inizia verso le $time"
    override fun endTitle(kind: WeatherKind?) = "Pioggia in esaurimento"
    override fun endText(time: String) = "Dovrebbe smettere verso le $time"
    override fun endedText() = "Dovrebbe aver già smesso"
    override fun onsetPossibleTitle(kind: WeatherKind?) = "Pioggia possibile"
    override fun onsetPossibleText(time: String?, here: Boolean) = "Verso le $time"
    override fun officialTitle(alert: OfficialAlert) = alert.event
    override fun officialUntil(untilMillis: Long, zone: ZoneId) = "Scade: $untilMillis"
    override fun officialSource() = "Fonte: "
    override fun officialVerbatim() = ""
    override fun summaryTitle(locationName: String?) = locationName ?: "Oggi"
    override fun summaryDataAge(atMillis: Long, zone: ZoneId) = "Dati vecchi"
    override fun kindLabel(kind: WeatherKind?) = kind?.name
    override fun summaryTemperatures(maxCelsius: Double, minCelsius: Double) = "max ${maxCelsius.toInt()} min ${minCelsius.toInt()}"
    override fun summaryRain(probabilityPercent: Int, hour: String) = "pioggia $probabilityPercent% alle $hour"
    override fun summaryBarometer(trendHpaPerHour: Double) = "barometro"
    override fun summaryLocalAlert() = "allerta"
    override fun summaryWatch() = "sorveglianza"
    override fun summaryRainWindow(probabilityPercent: Int, window: String) = "$probabilityPercent%"
    override fun time(millis: Long, zone: ZoneId) = "13:00"
    override fun hour(millis: Long, zone: ZoneId) = "13"
    override fun cycleNoPosition() = "no pos"
    override fun cycleNote(
      nowMillis: Long,
      zone: ZoneId,
      trigger: CycleTrigger,
      providersResponding: Int?,
      providersTotal: Int?,
      fromSnapshot: Boolean,
      level: AlertLevel?,
      delivered: Int,
    ) = "ok"
  }

  private fun step(offsetMin: Int, prob: Double, mm: Double = 0.0) = ShortRangeRainStep(
    timestampMillis = noon + offsetMin * 60_000L,
    leadMinutes = offsetMin,
    probabilityPercent = prob,
    rateMmPerHour = mm,
    rateBandMmPerHour = null,
    weights = ShortRangeSourceWeights(0.4, 0.2, 0.4),
    evidence = setOf(WeatherEvidenceType.RADAR_ESTIMATE, WeatherEvidenceType.MODEL),
  )

  @Test
  fun `RainEpisodeTracker applica isteresi 70 ingresso e 20 minuti sotto 40 per auto-dismiss`() {
    // 1) Ingresso episodio a 75% -> notifica con ETA.
    val entry = RainEpisodeTracker.evaluate(
      nowMillis = noon,
      ledger = NotificationLedger(),
      shortRangeSteps = listOf(step(30, 75.0, 0.6), step(60, 70.0, 0.4), step(90, 20.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
    )
    assertTrue(entry.nextActive)
    assertTrue(entry.shouldNotifyEpisodeOnset)
    assertFalse(entry.shouldAutoDismiss)
    assertEquals(noon + 30 * 60_000L, entry.etaStartMillis)
    assertEquals(noon + 90 * 60_000L, entry.etaEndMillis)

    val activeLedger = NotificationLedger(rainEpisodeActive = true, rainEpisodeEtaMillis = entry.etaStartMillis)

    // 2) Banda isteresi (55%): resta attivo, nessuna ripetizione, nessun auto-dismiss.
    val hysteresis = RainEpisodeTracker.evaluate(
      nowMillis = noon + 15 * 60_000L,
      ledger = activeLedger,
      shortRangeSteps = listOf(step(30, 55.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
    )
    assertTrue(hysteresis.nextActive)
    assertFalse(hysteresis.shouldNotifyEpisodeOnset)
    assertFalse(hysteresis.shouldAutoDismiss)
    assertEquals(null, hysteresis.nextClearSinceMillis)

    // 3) Prima lettura < 40%: parte l'orologio d'uscita, ancora NON ritira.
    val t0 = noon + 30 * 60_000L
    val clear1 = RainEpisodeTracker.evaluate(
      nowMillis = t0,
      ledger = activeLedger,
      shortRangeSteps = listOf(step(45, 25.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
    )
    assertTrue(clear1.nextActive)
    assertEquals(t0, clear1.nextClearSinceMillis)
    assertFalse(clear1.shouldAutoDismiss)

    // 4) Lo stesso dato riletto un minuto dopo (sorveglianza): NON e' una seconda lettura distinta.
    val sameData = RainEpisodeTracker.evaluate(
      nowMillis = t0 + 60_000L,
      ledger = activeLedger.copy(rainEpisodeClearSinceMillis = clear1.nextClearSinceMillis),
      shortRangeSteps = listOf(step(46, 25.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
    )
    assertFalse("Due giri a un minuto non chiudono l'episodio", sameData.shouldAutoDismiss)
    assertEquals(t0, sameData.nextClearSinceMillis)

    // 5) Venti minuti di letture asciutte: chiude l'episodio e chiede il ritiro della notifica.
    val clear2 = RainEpisodeTracker.evaluate(
      nowMillis = t0 + RainEpisodeTracker.EXIT_MIN_CLEAR_MILLIS,
      ledger = activeLedger.copy(rainEpisodeClearSinceMillis = sameData.nextClearSinceMillis),
      shortRangeSteps = listOf(step(65, 20.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
    )
    assertFalse(clear2.nextActive)
    assertTrue(clear2.shouldAutoDismiss)

    // 6) Feedback "Troppo frequente" (bias=2) alza soglia ingresso da 70% a 80%: 75% non scatta.
    val biased = RainEpisodeTracker.evaluate(
      nowMillis = noon,
      ledger = NotificationLedger(),
      shortRangeSteps = listOf(step(30, 75.0, 0.0)),
      fusedHours = emptyList(),
      rainingNow = false,
      tooFrequentBias = 2,
    )
    assertFalse(biased.shouldNotifyEpisodeOnset)
  }

  @Test
  fun `AlertPolicy gestisce momenti contestuali silenziosi nei giorni calmi, fascia silenziosa, budget e CAP`() {
    val routine = RoutineWindow("r-run", "Corsa serale", DayOfWeek.entries.toSet(), LocalTime.of(13, 0), LocalTime.of(14, 0))
    val occ = RoutineOccurrence(
      routine = routine,
      interval = WeatherInterval(noon + 60 * 60_000L, noon + 120 * 60_000L),
      zone = ResolvedWeatherZone(zone, WeatherZoneSource.DEVICE_FALLBACK),
    )
    val evidence = listOf(WeatherEvidence(sourceId = "fused", type = WeatherEvidenceType.MODEL, effectiveInterval = occ.interval))
    val dryRoutine = RoutineWindowAssessment(occ, noon, PrecipitationState.DRY, 3_600_000L, 0.0, 10.0, 18.0, 22.0, evidence, emptySet(), occ.interval)
    val wetRoutine = RoutineWindowAssessment(occ, noon, PrecipitationState.WET, 3_600_000L, 2.5, 80.0, 16.0, 19.0, evidence, emptySet(), occ.interval, RainLevel.LIKELY)

    // Giorno calmo: zero notifiche per la routine.
    val calm = AlertPolicy.decide(
      AlertInputs(noon, zone, NotificationSettings(routineMoments = true), NotificationLedger(), null, emptyList(), emptyList(), routineAssessments = listOf(dryRoutine)),
      texts,
    )
    assertTrue(calm.notifications.isEmpty())

    // Giorno di pioggia nella finestra imminente: notifica contestuale emessa una sola volta.
    val rainy = AlertPolicy.decide(
      AlertInputs(noon, zone, NotificationSettings(routineMoments = true), NotificationLedger(), null, emptyList(), emptyList(), routineAssessments = listOf(wetRoutine)),
      texts,
    )
    assertEquals(1, rainy.notifications.size)
    assertTrue(rainy.notifications.single().title.contains("Corsa serale"))

    // Fascia silenziosa (23:00): blocca routine/nowcast ma lascia passare allerta ufficiale Severe!
    val severe = OfficialAlert("cap-sev", OfficialAlertSource.METEOALARM, "Temporali forti", "Severe", "Allerta arancione", null, null, "Toscana", "DPC", lateNight - 600_000L, lateNight + 7_200_000L, null)
    val minor = severe.copy(id = "cap-min", severity = "Minor", event = "Vento debole")
    val quietSettings = NotificationSettings(officialAlerts = true, quietHoursEnabled = true, quietStartHour = 22, quietEndHour = 7)
    val nightDecision = AlertPolicy.decide(
      AlertInputs(
        nowMillis = lateNight,
        zone = zone,
        settings = quietSettings,
        ledger = NotificationLedger(),
        verdict = NowcastVerdict(listOf(WindowVerdict("1-3h", 0.85, 0.7, 0.95, emptyList())), AlertLevel.ALLERTA),
        fusedHours = emptyList(),
        officialAlerts = listOf(severe, minor),
      ),
      texts,
    )
    assertEquals(listOf(NotificationChannelKind.OFFICIAL_ALERTS), nightDecision.notifications.map { it.channel })
    assertEquals("Temporali forti", nightDecision.notifications.single().title)

    // Budget giornaliero esaurito (2/2): blocca il nowcast ordinario ma lascia passare l'escalation CAP (Severe -> Extreme).
    val todayDay = java.time.Instant.ofEpochMilli(noon).atZone(zone).toLocalDate().toEpochDay()
    val severeKey = severe.lineageKey()
    val extreme = severe.copy(id = "cap-sev-2", severity = "Extreme", headline = "Allerta rossa")
    val oldAlert = severe.copy(id = "cap-old", event = "Vento forte", areaDescription = "Liguria")
    val budgetLedger = NotificationLedger(
      ordinarySentEpochDay = todayDay,
      ordinarySentCount = 2,
      officialAlertIds = listOf("cap-sev", "cap-old"),
      officialLineages = mapOf(
        severeKey to OfficialLineageMark(rank = 3, untilMillis = noon + 86_400_000L),
        oldAlert.lineageKey() to OfficialLineageMark(rank = 2, untilMillis = noon + 86_400_000L),
      ),
    )
    val escalated = AlertPolicy.decide(
      AlertInputs(
        nowMillis = noon,
        zone = zone,
        settings = NotificationSettings(officialAlerts = true, dailyOrdinaryBudget = 2),
        ledger = budgetLedger,
        verdict = NowcastVerdict(listOf(WindowVerdict("1-3h", 0.90, 0.8, 0.95, emptyList())), AlertLevel.ALLERTA),
        fusedHours = emptyList(),
        officialAlerts = listOf(extreme),
        cancelledOfficialLineages = setOf(oldAlert.lineageKey()),
      ),
      texts,
    )
    assertEquals("Nowcast bloccato dal budget, escalation Extreme passa", 1, escalated.notifications.size)
    assertEquals("Temporali forti", escalated.notifications.single().title)
    assertEquals("L'escalation sostituisce in tendina la notifica della stessa famiglia", AlertPolicy.officialNotificationId(severeKey), escalated.notifications.single().id)
    assertEquals(listOf(AlertPolicy.officialNotificationId(oldAlert.lineageKey())), escalated.cancelOfficialNotificationIds)
    assertEquals(4, escalated.ledger.officialLineages[severeKey]?.rank)
    assertFalse(oldAlert.lineageKey() in escalated.ledger.officialLineages)
  }

  @Test
  fun `allerte ufficiali, un Update della stessa famiglia senza escalation non suona di nuovo`() {
    val yellow = OfficialAlert(
      "2.49.0.0.380.3.IT.1@Sardegna", OfficialAlertSource.METEOALARM, "Yellow Wind Warning", "Moderate",
      "Yellow Wind Warning issued for Italy - Sardegna", null, null, "Sardegna", "meteoalarm.org",
      noon, noon + 86_400_000L, null, msgType = "Alert", geocodes = mapOf("EMMA_ID" to "IT019"),
    )
    val settings = NotificationSettings(officialAlerts = true)
    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, NotificationLedger(), null, emptyList(), listOf(yellow)), texts)
    assertEquals(1, first.notifications.size)
    val afterFirst = first.planned.fold(first.baseLedger) { acc, item -> item.applyToLedger(acc) }

    // Meteoalarm riemette l'avviso come Update con un identificativo nuovo: stessa famiglia, stessa gravita'.
    val update = yellow.copy(id = "2.49.0.0.380.3.IT.2@Sardegna", msgType = "Update", expiresMillis = noon + 2 * 86_400_000L)
    val second = AlertPolicy.decide(AlertInputs(noon + 3_600_000L, zone, settings, afterFirst, null, emptyList(), listOf(update)), texts)
    assertTrue("Un Update senza escalation e' silenzioso", second.notifications.isEmpty())
    assertTrue(update.id in second.ledger.officialAlertIds)
    assertEquals(noon + 2 * 86_400_000L, second.ledger.officialLineages[yellow.lineageKey()]?.untilMillis)

    // Escalation a arancione: suona, sullo stesso id di tendina.
    val orange = update.copy(id = "2.49.0.0.380.3.IT.3@Sardegna", event = "Orange Wind Warning", severity = "Severe")
    assertEquals(yellow.lineageKey(), orange.lineageKey())
    val third = AlertPolicy.decide(AlertInputs(noon + 7_200_000L, zone, settings, second.ledger, null, emptyList(), listOf(orange)), texts)
    assertEquals(listOf(AlertPolicy.officialNotificationId(yellow.lineageKey())), third.notifications.map { it.id })

    // Passata la memoria (scadenza), la stessa famiglia e' un evento nuovo.
    val later = noon + 3 * 86_400_000L
    val nextWeek = yellow.copy(id = "2.49.0.0.380.3.IT.9@Sardegna", onsetMillis = later, expiresMillis = later + 86_400_000L)
    val fourth = AlertPolicy.decide(AlertInputs(later, zone, settings, third.ledger, null, emptyList(), listOf(nextWeek)), texts)
    assertEquals(1, fourth.notifications.size)
  }

  @Test
  fun `il nome della routine arriva in tendina senza caratteri invisibili e limitato`() {
    assertEquals("Corsa serale", AlertPolicy.safeRoutineName("  Corsa\u202E serale\n "))
    assertEquals(null, AlertPolicy.safeRoutineName("\u200B\u2066"))
    val long = AlertPolicy.safeRoutineName("x".repeat(80))!!
    assertEquals(40, long.codePointCount(0, long.length))
  }

  @Test
  fun `DailySummary aggiunge delta rispetto a ieri e le tre azioni rapide`() {
    // Un giorno intero: con un'ora sola non c'e' una massima di oggi da confrontare.
    val hours = (-12..11).map { h ->
      FusedHour(
        timestampMillis = noon + h * 3_600_000L,
        values = mapOf(
          FusionVariables.TEMPERATURE to FusedValue(18.0, emptyList()),
          FusionVariables.PRECIP_PROBABILITY to FusedValue(45.0, emptyList()),
        ),
        kind = WeatherKind.RAIN,
      )
    }
    val summary = DailySummary.compose(
      nowMillis = noon,
      zone = zone,
      hours = hours,
      verdict = null,
      pressureTrendHpaPerHour = null,
      locationName = "Firenze",
      texts = texts,
      yesterdayMaxTempC = 22.0,
    )!!
    assertTrue("Deve citare il confronto di 4° piu' fresco di ieri", summary.bigText!!.contains("4° più fresco di ieri"))
    assertEquals(
      listOf(NotificationActionKeys.OPEN_RADAR, NotificationActionKeys.SNOOZE_30M, NotificationActionKeys.MARK_SEEN),
      summary.actions.map { it.key },
    )
    assertTrue(summary.actions.first().opensApp)
    assertFalse(summary.actions[1].opensApp)
  }

  @Test
  fun `RefreshBudget adatta la cadenza fra alta pressione stabile, fronte attivo e risparmio energetico`() {
    val base = 15 * 60_000L
    val calm = AdaptiveRefreshContext(pressureTrendHpaPerHour = 0.05, barometricRegime = BarometricRegime.STEADY)
    val calmSaver = calm.copy(powerSave = true)
    val front = AdaptiveRefreshContext(pressureTrendHpaPerHour = -0.9, barometricRegime = BarometricRegime.ACCELERATING_FALL)
    val frontSaver = front.copy(powerSave = true)

    assertEquals(0L, RefreshBudget.enoughMillis(CycleTrigger.MANUAL, base, calmSaver))
    assertEquals(RefreshBudget.SUMMARY_FRESH_MILLIS, RefreshBudget.enoughMillis(CycleTrigger.DAILY_SUMMARY, base, calmSaver))
    assertEquals(RefreshBudget.CALM_HIGH_PRESSURE_INTERVAL_MILLIS, RefreshBudget.enoughMillis(CycleTrigger.SAMPLING_PASS, base, calm))
    assertEquals(RefreshBudget.POWER_SAVE_CALM_INTERVAL_MILLIS, RefreshBudget.enoughMillis(CycleTrigger.SAMPLING_PASS, base, calmSaver))
    assertTrue(
      "Anche in risparmio energetico i dati non invecchiano oltre la soglia delle decisioni",
      RefreshBudget.POWER_SAVE_CALM_INTERVAL_MILLIS < DataAge.STALE_AFTER_MILLIS,
    )
    assertEquals(RefreshBudget.ACTIVE_WEATHER_INTERVAL_MILLIS, RefreshBudget.enoughMillis(CycleTrigger.SAMPLING_PASS, 30 * 60_000L, front))
    assertEquals(RefreshBudget.POWER_SAVE_ACTIVE_INTERVAL_MILLIS, RefreshBudget.enoughMillis(CycleTrigger.SAMPLING_PASS, base, frontSaver))
  }

  @Test
  fun `RainFollowController e' strettamente user-started e si ferma su Unfollowed o wipe`() {
    val published = mutableListOf<FluidLiveUpdate>()
    val finished = mutableListOf<FluidLiveOutcome>()
    val removed = mutableListOf<String>()
    val fakeSink = object : FluidLiveUpdateSink {
      override fun publish(update: FluidLiveUpdate) { published += update }
      override fun finish(id: String, outcome: FluidLiveOutcome) { finished += outcome }
      override fun remove(id: String) { removed += id }
      override val outside: StateFlow<Boolean> = MutableStateFlow(true)
      override val sampleMillis: Long = 1_000L
    }
    val controller = RainFollowController(sinkProvider = { fakeSink }, texts = texts, elapsedClock = { 10_000L })

    // Finche' l'utente non preme "Segui la pioggia", gli aggiornamenti di background sono no-op!
    controller.updateIfFollowing(RainFollowSnapshot(RainFollowStage.APPROACHING, 12, 0.2f, "Firenze"))
    assertTrue(published.isEmpty())
    assertFalse(controller.isFollowing())

    // Avvio esplicito dell'utente -> Live Update Followed con 3 tappe ProgressStyle e chip ETA.
    controller.start(RainFollowSnapshot(RainFollowStage.APPROACHING, 12, 0.2f, "Firenze"))
    assertTrue(controller.isFollowing())
    assertEquals(1, published.size)
    assertEquals(FluidLiveOrigin.Followed, published.single().origin)
    assertEquals(3, published.single().stages.size)
    assertEquals(2, published.single().points.size)
    assertEquals("12 min", published.single().chip)

    // Unfollowed dalla notifica ("Smetti di seguire") -> interrompe subito.
    controller.onUnfollowedOrDismissed(RainFollowLiveBuilder.LIVE_ID)
    assertFalse(controller.isFollowing())
    // La rimozione esplicita copre un aggiornamento del ciclo pubblicato un attimo prima dell'evento.
    assertEquals(listOf(RainFollowLiveBuilder.LIVE_ID), removed)

    // Riavvio e fine naturale -> finishEpisode pubblica l'esito.
    controller.start(RainFollowSnapshot(RainFollowStage.RAINING, 10, 0.7f, "Firenze"))
    controller.finishEpisode()
    assertEquals(1, finished.size)
    assertTrue(finished.single().succeeded)

    // Riavvio e wipe -> remove silenzioso.
    controller.start(RainFollowSnapshot(RainFollowStage.CLEARING, 5, 0.9f, "Firenze"))
    controller.onWipe()
    assertEquals(listOf(RainFollowLiveBuilder.LIVE_ID, RainFollowLiveBuilder.LIVE_ID), removed)
    assertFalse(controller.isFollowing())
  }

  @Test fun seguiLaPioggiaRiconciliaLaTendinaAlPrimoGiroDelProcesso() {
    var stored: Long? = noon
    val memory = object : RainFollowMemory {
      override fun load() = stored
      override fun save(startedAtMillis: Long?) { stored = startedAtMillis }
    }
    var removed = 0
    var checks = 0
    fun controller(visible: () -> Boolean?) = RainFollowController(
      { null }, texts, { 10_000L }, { noon }, memory,
      inTray = { checks++; visible() }, cancelPrevious = { removed++ },
    )
    val dismissed = controller { false }
    assertFalse(dismissed.isFollowing())
    assertEquals(null, stored)
    stored = noon
    val live = controller { true }
    assertTrue(live.isFollowing())
    live.finishEpisode()
    assertEquals(1, removed)
    assertEquals(null, stored)
    stored = noon
    val unknown = controller { error("servizio indisponibile") }
    assertTrue(unknown.isFollowing())
    assertTrue(unknown.isFollowing())
    assertEquals(noon, stored)

    // «Smetti» premuto dopo un giro che non ha ridisegnato la notifica del processo di prima.
    var shown = true
    val later = controller { shown }
    assertTrue(later.isFollowing())
    shown = false
    assertFalse(later.isFollowing())
    assertEquals(null, stored)

    // Uno svuotamento appena rinato il processo, prima che qualcuno guardi la sessione.
    stored = noon
    shown = true
    removed = 0
    controller { shown }.onWipe()
    assertEquals(1, removed)
    assertEquals(null, stored)

    // Ripubblicata da questo processo, l'engine la conosce: la tendina non si guarda piu'.
    stored = noon
    shown = true
    val taken = controller { shown }
    taken.updateIfFollowing(RainFollowSnapshot(RainFollowStage.RAINING, 10, 0.5f))
    checks = 0
    assertTrue(taken.isFollowing())
    assertEquals(0, checks)
  }

  @Test
  fun `Segui la pioggia sopravvive alla morte del processo e si chiude da sola dopo sei ore`() {
    var stored: Long? = null
    val memory = object : RainFollowMemory {
      override fun load(): Long? = stored
      override fun save(startedAtMillis: Long?) { stored = startedAtMillis }
    }
    val published = mutableListOf<FluidLiveUpdate>()
    val removed = mutableListOf<String>()
    val sink = object : FluidLiveUpdateSink {
      override fun publish(update: FluidLiveUpdate) { published += update }
      override fun finish(id: String, outcome: FluidLiveOutcome) = Unit
      override fun remove(id: String) { removed += id }
      override val outside: StateFlow<Boolean> = MutableStateFlow(true)
    }
    var wall = noon
    fun controller() = RainFollowController({ sink }, texts, { 10_000L }, { wall }, memory)

    controller().start(RainFollowSnapshot(RainFollowStage.APPROACHING, 20, 0.1f))
    assertEquals(noon, stored)

    // Processo nuovo: il controller ritrova la sessione e il giro successivo aggiorna la notifica viva.
    wall = noon + 30 * 60_000L
    val revived = controller()
    assertTrue(revived.isFollowing())
    revived.updateIfFollowing(RainFollowSnapshot(RainFollowStage.RAINING, null, 0.5f))
    assertEquals(2, published.size)
    assertEquals("Senza minuti stimati non si inventa un numero", "Sta piovendo", published.last().text)
    assertEquals(null, published.last().chip)

    // Oltre il tetto di sessione: si chiude da sola, toglie la notifica e dimentica.
    wall = noon + RainFollowController.MAX_SESSION_MILLIS + 1
    val late = controller()
    assertFalse(late.isFollowing())
    assertEquals(listOf(RainFollowLiveBuilder.LIVE_ID), removed)
    assertEquals(null, stored)
    late.updateIfFollowing(RainFollowSnapshot(RainFollowStage.RAINING, 10, 0.6f))
    assertEquals(2, published.size)

    // Cominciata col telefono avanti di un anno: rimessa l'ora, durerebbe un anno.
    stored = noon + 365L * 24 * 3_600_000L
    wall = noon
    assertFalse(controller().isFollowing())
    stored = noon + 2 * 60_000L
    assertTrue("l'orologio che si corregge di poco non la chiude", controller().isFollowing())
  }

  private fun fusedHour(offsetHours: Int, probability: Double, amount: Double = 0.0, kind: WeatherKind? = null) = FusedHour(
    timestampMillis = noon + offsetHours * 3_600_000L,
    values = mapOf(
      FusionVariables.PRECIP_PROBABILITY to FusedValue(probability, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(amount, emptyList()),
    ),
    kind = kind,
  )

  @Test
  fun `Troppo frequente alza davvero le soglie dell'allerta barometro`() {
    val verdict = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.58, 0.50, 0.65, emptyList())), AlertLevel.ALLERTA)
    fun decideWith(bias: Int) = AlertPolicy.decide(
      AlertInputs(
        noon, zone,
        NotificationSettings(nowcastAlert = true, precipitation = false, officialAlerts = false, tooFrequentBias = bias),
        NotificationLedger(), verdict, emptyList(), emptyList(),
      ),
      texts,
    )
    assertEquals(listOf(NotificationChannelKind.NOWCAST_ALERT), decideWith(0).notifications.map { it.channel })
    assertTrue("Con un passo la soglia breve sale a 0,60: 0,58 non basta piu'", decideWith(1).notifications.isEmpty())
    val strong = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.80, 0.70, 0.90, emptyList())), AlertLevel.ALLERTA)
    assertTrue(AlertPolicy.nowcastPassesFeedback(strong, 3))
  }

  @Test
  fun `l'episodio che si chiude non fa suonare e sparire una notifica Precipitazioni nello stesso giro`() {
    val ledger = NotificationLedger(
      rainEpisodeActive = true,
      rainEpisodeEtaMillis = noon - 3_600_000L,
      rainEpisodeClearSinceMillis = noon - 25 * 60_000L,
      rainOnset = OnsetNotice(OnsetWord.LIKELY, noon - 3_600_000L, shown = null),
    )
    // L'ora corrente del modello e' ancora umida e la prossima asciutta: c'e' una transizione END.
    val hours = listOf(fusedHour(0, 80.0, 1.0, WeatherKind.RAIN), fusedHour(1, 5.0, 0.0, WeatherKind.CLEAR))
    val decision = AlertPolicy.decide(
      AlertInputs(
        noon, zone, NotificationSettings(precipitation = true, nowcastAlert = false, officialAlerts = false),
        ledger, null, hours, emptyList(),
        shortRangeSteps = listOf(step(15, 10.0), step(30, 5.0)),
      ),
      texts,
    )
    // La fine si dice, sullo stesso id: ritirarlo la farebbe sparire appena suonata.
    assertEquals(listOf(AlertPolicy.PRECIPITATION_ID), decision.planned.map { it.notification.id })
    assertFalse(decision.cancelPrecipitationAlert)
    assertFalse(decision.ledger.rainEpisodeActive)
    // Senza una fine da dire la notifica dell'inizio si ritira e basta.
    val silent = AlertPolicy.decide(
      AlertInputs(
        noon, zone, NotificationSettings(precipitation = true, nowcastAlert = false, officialAlerts = false),
        ledger, null, listOf(fusedHour(0, 10.0), fusedHour(1, 5.0)), emptyList(),
        shortRangeSteps = listOf(step(15, 10.0), step(30, 5.0)),
      ),
      texts,
    )
    assertTrue(silent.cancelPrecipitationAlert)
    assertTrue(silent.planned.isEmpty())
  }

  @Test
  fun `la fine della pioggia non consuma il budget e un secondo temporale si annuncia`() {
    val today = java.time.Instant.ofEpochMilli(noon).atZone(zone).toLocalDate().toEpochDay()
    val settings = NotificationSettings(precipitation = true, nowcastAlert = false, officialAlerts = false, dailyOrdinaryBudget = 2)
    val ending = AlertPolicy.decide(
      AlertInputs(
        noon, zone, settings, NotificationLedger(ordinarySentEpochDay = today, ordinarySentCount = 1, rainOnset = OnsetNotice(OnsetWord.LIKELY, noon - 3_600_000L, shown = null)), null,
        listOf(fusedHour(0, 80.0, 1.0, WeatherKind.RAIN), fusedHour(1, 5.0)), emptyList(),
      ),
      texts,
    )
    assertEquals(1, ending.notifications.size)
    val afterEnd = ending.planned.fold(ending.baseLedger) { acc, item -> item.applyToLedger(acc) }
    assertEquals("La fine non conta", 1, afterEnd.ordinarySentCount)
    val secondStorm = AlertPolicy.decide(
      AlertInputs(
        noon + 4 * 3_600_000L, zone, settings, afterEnd, null,
        listOf(fusedHour(4, 5.0), fusedHour(5, 85.0, 1.5, WeatherKind.RAIN)), emptyList(),
      ),
      texts,
    )
    assertEquals(listOf(NotificationChannelKind.PRECIPITATION), secondStorm.notifications.map { it.channel })
  }

  @Test
  fun `un momento di routine con una traccia di pioggia resta muto`() {
    val routine = RoutineWindow("r-bike", "Bici", DayOfWeek.entries.toSet(), LocalTime.of(13, 0), LocalTime.of(14, 0))
    val occ = RoutineOccurrence(routine, WeatherInterval(noon + 3_600_000L, noon + 7_200_000L), ResolvedWeatherZone(zone, WeatherZoneSource.DEVICE_FALLBACK))
    val evidence = listOf(WeatherEvidence(sourceId = "fused", type = WeatherEvidenceType.MODEL, effectiveInterval = occ.interval))
    val trace = RoutineWindowAssessment(occ, noon, PrecipitationState.WET, 3_600_000L, 0.1, 10.0, 15.0, 18.0, evidence, emptySet(), occ.interval, rainLevel = RainLevel.DRY)
    val real = trace.copy(rainAmountMm = 1.2, maxProbabilityPercent = 45.0, rainLevel = RainLevel.LIKELY)
    fun decideWith(a: RoutineWindowAssessment) = AlertPolicy.decide(
      AlertInputs(noon, zone, NotificationSettings(routineMoments = true, precipitation = true), NotificationLedger(), null, emptyList(), emptyList(), routineAssessments = listOf(a)),
      texts,
    )
    assertTrue(decideWith(trace).notifications.isEmpty())
    assertTrue("Per tutta l'app e' «possibile»: non si dice «prevista»", decideWith(real.copy(rainAmountMm = 0.3, rainLevel = RainLevel.POSSIBLE)).notifications.isEmpty())
    val notified = decideWith(real).notifications.single()
    assertTrue("Il nome della routine non si vede a schermo bloccato", notified.sensitive)
  }

  /** Le prossime ore a tratti: minuto d'inizio e percentuale; l'ultimo dura fino a sera. */
  private fun outlook(vararg stretches: Pair<Int, Double>) = RainOutlook(noon, stretches.mapIndexed { i, (minute, percent) ->
    RainStretch(noon + minute * 60_000L, noon + (stretches.getOrNull(i + 1)?.first ?: 360) * 60_000L, RainLevels.of(percent, 0.0), percent = percent)
  })

  private fun follow(outlook: RainOutlook, rainingNow: Boolean = false, fell: Boolean = rainingNow, active: Boolean = false, etaMinutes: Int? = null) =
    BackgroundCycle.rainFollowSnapshotFor(outlook, rainingNow, fell, active, null, etaMinutes?.let { noon + it * 60_000L })

  private fun stage(decision: BackgroundCycle.RainFollowDecision) = (decision as BackgroundCycle.RainFollowDecision.Show).snapshot.let { it.stage to it.etaMinutes }

  @Test
  fun `Segui la pioggia senza dati aspetta invece di dire che la pioggia e' passata`() {
    assertEquals(BackgroundCycle.RainFollowDecision.Keep, follow(outlook(), active = true))
    assertEquals(RainFollowStage.CLEARING to null, stage(follow(outlook(0 to 10.0), fell = true, active = true)))
    assertEquals(BackgroundCycle.RainFollowDecision.Finish, follow(outlook(0 to 10.0)))
  }

  @Test
  fun `Segui la pioggia dice cio' che dice lo schermo e si chiude solo all'asciutto`() {
    // «Piove» lo dice chi la vede; senza e' «prevista», come nel titolo della Home, e la schiarita e' la stessa.
    for ((seen, stage) in listOf(true to RainFollowStage.RAINING, false to RainFollowStage.EXPECTED)) {
      assertEquals(stage to null, stage(follow(outlook(0 to 80.0), rainingNow = seen, active = true)))
      assertEquals(stage to 40, stage(follow(outlook(0 to 80.0, 40 to 10.0), rainingNow = seen, active = true)))
    }
    assertEquals(RainFollowStage.CLEARING to 10, stage(follow(outlook(0 to 80.0, 10 to 10.0), fell = true, active = true)))
    // Sfuma: per lo schermo e' ancora «possibile» e l'avviso dice «dovrebbe smettere». Non e' passata.
    assertEquals(RainFollowStage.CLEARING to null, stage(follow(outlook(0 to 30.0, 53 to 5.0), fell = true)))
    assertEquals("un'altra piu' tardi non cambia quella di adesso", RainFollowStage.CLEARING to null, stage(follow(outlook(0 to 30.0, 53 to 5.0, 110 to 80.0), fell = true)))
    // Se nessuno l'ha vista cadere non puo' essere «in esaurimento».
    assertEquals(RainFollowStage.EXPECTED to 10, stage(follow(outlook(0 to 80.0, 10 to 10.0), active = true)))
    assertEquals(RainFollowStage.POSSIBLE to null, stage(follow(outlook(0 to 30.0, 53 to 5.0), active = true)))
    assertEquals(RainFollowStage.POSSIBLE to null, stage(follow(outlook(0 to 10.0), active = true)))
    assertEquals("possibile adesso: ne' in arrivo ne' in esaurimento", RainFollowStage.POSSIBLE to null, stage(follow(outlook(0 to 45.0))))
    assertEquals(RainFollowStage.APPROACHING to 60, stage(follow(outlook(0 to 5.0, 60 to 80.0))))
    // Il barometro contrario la fa «possibile» sullo schermo, e cosi' si dice: niente conto alla rovescia inventato.
    assertEquals(RainFollowStage.POSSIBLE to null, stage(follow(RainOutlook(noon, listOf(RainStretch(noon, noon + 3_600_000L, RainLevel.POSSIBLE, RainLevel.LIKELY, 40.0))))))
  }

  @Test
  fun `il radar in background si legge solo con pioggia possibile`() {
    assertFalse(BackgroundCycle.rainPossibleSoon(listOf(fusedHour(0, 5.0), fusedHour(1, 10.0)), noon))
    assertTrue(BackgroundCycle.rainPossibleSoon(listOf(fusedHour(0, 5.0), fusedHour(2, 40.0)), noon))
    assertFalse("Oltre tre ore non conta", BackgroundCycle.rainPossibleSoon(listOf(fusedHour(5, 90.0, 2.0)), noon))
  }

  @Test
  fun `il testo remoto delle allerte arriva in tendina senza bidi ne' controlli e con un tetto`() {
    assertEquals("Allerta arancione Toscana", AlertPolicy.remoteLine("Allerta\u202E arancione\u0007 Toscana", 160))
    assertEquals("riga uno\nriga due", AlertPolicy.remoteParagraph("riga uno\r\nriga\u2066 due"))
    assertEquals("Il bidi non spezza le parole", "Toscana", AlertPolicy.remoteLine("Tos\u200Bcana", 160))
    val long = AlertPolicy.remoteLine("y".repeat(500), 160)!!
    assertEquals(160, long.codePointCount(0, long.length))
  }

  @Test
  fun `famiglie di allerte, NWS segue i riferimenti e un Cancel senza inizio ritira ogni giorno`() {
    val flood1 = OfficialAlert("urn:nws:1", OfficialAlertSource.NWS, "Flood Warning", "Severe", null, null, null, "Calcasieu, LA", "NWS", noon, noon + 86_400_000L, null)
    val flood2 = flood1.copy(id = "urn:nws:2")
    assertFalse("Due Flood Warning distinti nella stessa contea non sono una famiglia", flood1.lineageKey() == flood2.lineageKey())
    val update = flood1.copy(id = "urn:nws:3", msgType = "Update", references = listOf("urn:nws:1"))
    assertEquals(flood1.lineageKey(), update.lineageKey())

    val yellow = OfficialAlert("ma-1@Toscana", OfficialAlertSource.METEOALARM, "Yellow Rain Warning", "Moderate", null, null, null, "Toscana", "meteoalarm.org", noon, noon + 86_400_000L, null)
    val cancelNoOnset = yellow.copy(id = "ma-2@Toscana", msgType = "Cancel", onsetMillis = null)
    assertTrue(AlertPolicy.cancelsLineage(cancelNoOnset.lineageKey(), yellow.lineageKey()))
    assertFalse(AlertPolicy.cancelsLineage(yellow.copy(onsetMillis = noon + 2 * 86_400_000L).lineageKey(), yellow.lineageKey()))
  }

  @Test
  fun `Smetti di seguire dal main non viene scavalcato da una pubblicazione del ciclo gia' in coda`() {
    // Il main thread dell'engine: dal main una chiamata gira subito, da un altro thread va in coda.
    val mainQueue = ArrayDeque<() -> Unit>()
    var onMain = false
    fun runOnMain(block: () -> Unit) = if (onMain) block() else mainQueue.addLast(block)
    fun drainMain() {
      onMain = true
      while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
      onMain = false
    }
    var visible = false
    val sink = object : FluidLiveUpdateSink {
      override fun publish(update: FluidLiveUpdate) = runOnMain { visible = true }
      override fun finish(id: String, outcome: FluidLiveOutcome) = runOnMain { visible = false }
      override fun remove(id: String) = runOnMain { visible = false }
      override val outside: StateFlow<Boolean> = MutableStateFlow(true)
      override val sampleMillis: Long = 1_000L
    }
    val controller = RainFollowController({ sink }, texts, { 10_000L }, sinkQueue = { block -> mainQueue.addLast(block) })
    val snapshot = RainFollowSnapshot(RainFollowStage.APPROACHING, 12, 0.2f, "Firenze")

    onMain = true
    controller.start(snapshot)
    onMain = false
    drainMain()
    assertTrue(visible)

    // Il ciclo (fuori dal main) aggiorna: la pubblicazione va in coda.
    controller.updateIfFollowing(snapshot)
    // L'utente tocca «Smetti di seguire» (sul main) prima che la coda giri.
    onMain = true
    controller.onUnfollowedOrDismissed(RainFollowLiveBuilder.LIVE_ID)
    onMain = false
    drainMain()
    assertFalse("La notifica non torna a sessione chiusa", visible)
    assertFalse(controller.isFollowing())
  }

  @Test
  fun `FW-14 R37 la coda dell'app resta in ordine con l'onMain dell'engine che rispetta l'arrivo`() {
    // L'onMain di engine-notify R37: dal main gira subito solo se nella sua coda non c'e' niente, se no si accoda dietro.
    // Handler unico del main: ci finiscono sia i blocchi dell'app (sinkQueue) sia quelli dell'engine.
    val mainQueue = ArrayDeque<() -> Unit>()
    var onMain = false
    var engineQueued = 0
    fun engineOnMain(block: () -> Unit) {
      if (onMain && engineQueued == 0) {
        block()
      } else {
        engineQueued++
        mainQueue.addLast {
          engineQueued--
          block()
        }
      }
    }
    fun drainMain() {
      onMain = true
      while (mainQueue.isNotEmpty()) mainQueue.removeFirst().invoke()
      onMain = false
    }
    val effects = mutableListOf<String>()
    var visible = false
    val sink = object : FluidLiveUpdateSink {
      override fun publish(update: FluidLiveUpdate) = engineOnMain {
        if (update.id == RainFollowLiveBuilder.LIVE_ID) visible = true
        effects += "publish:${update.id}"
      }
      override fun finish(id: String, outcome: FluidLiveOutcome) = engineOnMain {
        if (id == RainFollowLiveBuilder.LIVE_ID) visible = false
        effects += "finish:$id"
      }
      override fun remove(id: String) = engineOnMain {
        if (id == RainFollowLiveBuilder.LIVE_ID) visible = false
        effects += "remove:$id"
      }
      override val outside: StateFlow<Boolean> = MutableStateFlow(true)
      override val sampleMillis: Long = 1_000L
    }
    val controller = RainFollowController({ sink }, texts, { 10_000L }, sinkQueue = { block -> mainQueue.addLast(block) })
    val snapshot = RainFollowSnapshot(RainFollowStage.APPROACHING, 12, 0.2f, "Firenze")

    onMain = true
    controller.start(snapshot)
    onMain = false
    drainMain()
    assertTrue(visible)

    // Il ciclo (fuori dal main) aggiorna; un altro pezzo dell'app pubblica dal sottofondo direttamente all'engine; poi
    // l'utente tocca «Smetti di seguire» dal main.
    controller.updateIfFollowing(snapshot)
    sink.publish(FluidLiveUpdate("altro", FluidLiveKind.Transfer, "Altro"))
    onMain = true
    controller.onUnfollowedOrDismissed(RainFollowLiveBuilder.LIVE_ID)
    onMain = false
    drainMain()

    assertFalse("La notifica non torna a sessione chiusa", visible)
    val ours = effects.filter { it.endsWith(RainFollowLiveBuilder.LIVE_ID) }
    assertEquals("remove:${RainFollowLiveBuilder.LIVE_ID}", ours.last())
    assertEquals(ours.indexOfLast { it.startsWith("publish") } + 1, ours.indexOfLast { it.startsWith("remove") })
  }

  @Test
  fun `Segui la pioggia non dice in esaurimento prima che la pioggia arrivi`() {
    // Un'ora «possibile» prima di quella annunciata: ancora «in arrivo», con quell'orario.
    assertEquals(RainFollowStage.APPROACHING to 30, stage(follow(outlook(0 to 20.0, 15 to 46.0), active = true, etaMinutes = 30)))
    // Tutto asciutto, ma l'inizio annunciato e' fra venti minuti.
    assertEquals(RainFollowStage.APPROACHING to 20, stage(follow(outlook(0 to 20.0), active = true, etaMinutes = 20)))
    // Dopo l'inizio annunciato, asciutto ma ancora nell'isteresi: la schiarita.
    assertEquals(RainFollowStage.CLEARING to null, stage(follow(outlook(0 to 20.0), fell = true, active = true, etaMinutes = -10)))
    // Il conto alla rovescia sta anche nella pillola, vista o solo prevista che sia; in esaurimento no.
    fun chip(stage: RainFollowStage, minutes: Int? = 40) = RainFollowLiveBuilder.build(RainFollowSnapshot(stage, minutes, 0.5f), "Pioggia", "", 0L).chip
    for (stage in listOf(RainFollowStage.APPROACHING, RainFollowStage.EXPECTED, RainFollowStage.RAINING)) assertEquals("40 min", chip(stage))
    assertEquals(listOf(null, null), listOf(chip(RainFollowStage.CLEARING), chip(RainFollowStage.EXPECTED, null)))
  }

  @Test
  fun `il confronto con ieri col GPS vale solo nello stesso posto`() {
    val milano = BackgroundCycle.summaryPlaceKey(WeatherSnapshot.GPS_KEY, 45.4642, 9.1900)
    val sesto = BackgroundCycle.summaryPlaceKey(WeatherSnapshot.GPS_KEY, 45.5345, 9.2386)
    val palermo = BackgroundCycle.summaryPlaceKey(WeatherSnapshot.GPS_KEY, 38.1157, 13.3615)
    assertTrue("Una decina di km: stesso posto", BackgroundCycle.sameSummaryPlace(milano, sesto))
    assertFalse("Milano ieri, Palermo oggi: niente «piu' caldo di ieri»", BackgroundCycle.sameSummaryPlace(milano, palermo))
    assertTrue(BackgroundCycle.sameSummaryPlace("place-7", BackgroundCycle.summaryPlaceKey("place-7", 38.1, 13.3)))
    assertFalse(BackgroundCycle.sameSummaryPlace("place-7", "place-8"))
    assertFalse("Una chiave GPS senza coordinate non basta", BackgroundCycle.sameSummaryPlace(WeatherSnapshot.GPS_KEY, milano))
    assertFalse(BackgroundCycle.sameSummaryPlace(null, milano))
  }

  private fun meteoalarm(id: String, event: String, severity: String, area: String = "Toscana", msgType: String = "Alert") = OfficialAlert(
    id, OfficialAlertSource.METEOALARM, event, severity, null, null, null, area, "meteoalarm.org",
    noon, noon + 86_400_000L, null, msgType = msgType,
  )

  private fun AlertDecision.applied() = planned.fold(baseLedger) { acc, item -> item.applyToLedger(acc) }

  @Test
  fun `un'allerta annunciata dalla versione precedente resta sulla sua notifica`() {
    val settings = NotificationSettings(officialAlerts = true)
    val orange = meteoalarm("ma-1@Toscana", "Orange Rain Warning", "Severe")
    // Registro della versione precedente: l'id e' noto, nessuna famiglia; in tendina c'e' la notifica per id.
    val legacyLedger = NotificationLedger(officialAlertIds = listOf(orange.id))
    val legacyId = AlertPolicy.legacyOfficialNotificationId(orange.id)
    val reissue = orange.copy(id = "ma-2@Toscana", msgType = "Update")

    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, legacyLedger, null, emptyList(), listOf(orange, reissue)), texts)
    assertTrue("La riemissione non suona di nuovo", first.notifications.isEmpty())
    assertEquals(legacyId, first.ledger.officialLineages[orange.lineageKey()]?.notificationId)

    // L'escalation sostituisce la notifica gia' in tendina invece di affiancarle un doppione.
    val red = reissue.copy(id = "ma-3@Toscana", event = "Red Rain Warning", severity = "Extreme")
    val second = AlertPolicy.decide(AlertInputs(noon + 3_600_000L, zone, settings, first.ledger, null, emptyList(), listOf(red)), texts)
    assertEquals(listOf(legacyId), second.notifications.map { it.id })
    val afterSecond = second.applied()
    assertEquals(legacyId, afterSecond.officialLineages[orange.lineageKey()]?.notificationId)

    // Il Cancel ritira proprio quella.
    val third = AlertPolicy.decide(
      AlertInputs(
        noon + 7_200_000L, zone, settings, afterSecond, null, emptyList(), emptyList(),
        cancelledOfficialLineages = setOf(orange.lineageKey()),
      ),
      texts,
    )
    assertTrue(legacyId in third.cancelOfficialNotificationIds)
  }

  @Test
  fun `l'adozione prende la voce piu' grave fra quelle gia' note della stessa famiglia`() {
    val settings = NotificationSettings(officialAlerts = true)
    val yellow = meteoalarm("ma-1@Toscana", "Yellow Rain Warning", "Moderate")
    val orange = meteoalarm("ma-2@Toscana", "Orange Rain Warning", "Severe")
    val legacyLedger = NotificationLedger(officialAlertIds = listOf(yellow.id, orange.id))
    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, legacyLedger, null, emptyList(), listOf(yellow, orange)), texts)
    assertTrue(first.notifications.isEmpty())
    val mark = first.ledger.officialLineages[orange.lineageKey()]
    assertEquals(3, mark?.rank)
    assertEquals(AlertPolicy.legacyOfficialNotificationId(orange.id), mark?.notificationId)

    // Un'altra voce arancione e' una riemissione, non un'escalation da affiancare.
    val reissue = orange.copy(id = "ma-3@Toscana", msgType = "Update")
    val second = AlertPolicy.decide(AlertInputs(noon + 3_600_000L, zone, settings, first.ledger, null, emptyList(), listOf(reissue)), texts)
    assertTrue(second.notifications.isEmpty())
  }

  @Test
  fun `un rientro da arancione a giallo aggiorna la tendina in silenzio e una nuova escalation suona`() {
    val settings = NotificationSettings(officialAlerts = true)
    val orange = meteoalarm("ma-o@Liguria", "Orange Wind Warning", "Severe", area = "Liguria")
    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, NotificationLedger(), null, emptyList(), listOf(orange)), texts)
    assertFalse(first.notifications.single().onlyAlertOnce)

    val yellow = orange.copy(id = "ma-y@Liguria", event = "Yellow Wind Warning", severity = "Moderate", msgType = "Update")
    val second = AlertPolicy.decide(AlertInputs(noon + 3_600_000L, zone, settings, first.applied(), null, emptyList(), listOf(yellow)), texts)
    assertTrue("Il rientro non e' un avviso nuovo: chi l'ha chiuso non lo rivede", second.notifications.isEmpty())
    val update = second.refreshed.single()
    assertEquals(AlertPolicy.officialNotificationId(orange.lineageKey()), update.id)
    assertTrue("Il rientro non suona", update.onlyAlertOnce)
    assertEquals(NotificationUrgency.INFO, update.urgency)
    val afterSecond = second.applied()
    assertEquals(2, afterSecond.officialLineages[orange.lineageKey()]?.rank)

    val orangeAgain = orange.copy(id = "ma-o2@Liguria", msgType = "Update")
    val third = AlertPolicy.decide(AlertInputs(noon + 7_200_000L, zone, settings, afterSecond, null, emptyList(), listOf(orangeAgain)), texts)
    assertFalse("Tornare ad arancione e' di nuovo un'escalation", third.notifications.single().onlyAlertOnce)
  }

  @Test
  fun `una catena NWS si ritrova anche con i riferimenti in un altro ordine`() {
    val settings = NotificationSettings(officialAlerts = true)
    val root = OfficialAlert(
      "urn:A", OfficialAlertSource.NWS, "Flood Warning", "Severe", null, null, null, "Calcasieu, LA", "NWS",
      noon, noon + 86_400_000L, null,
    )
    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, NotificationLedger(), null, emptyList(), listOf(root)), texts)
    val afterFirst = first.applied()

    // Riferimenti dal piu' recente e senza `sent`: la chiave propria non e' la radice, ma la famiglia si ritrova.
    val update = root.copy(id = "urn:C", msgType = "Update", references = listOf("urn:B", "urn:A"))
    assertFalse(update.lineageKey() == root.lineageKey())
    val second = AlertPolicy.decide(AlertInputs(noon + 3_600_000L, zone, settings, afterFirst, null, emptyList(), listOf(update)), texts)
    assertTrue("Stessa catena, stessa gravita': silenzio", second.notifications.isEmpty())

    val cancel = root.copy(id = "urn:D", msgType = "Cancel", references = listOf("urn:C", "urn:B", "urn:A"))
    val third = AlertPolicy.decide(
      AlertInputs(
        noon + 7_200_000L, zone, settings, second.ledger, null, emptyList(), emptyList(),
        cancelledOfficialLineages = cancel.lineageKeyCandidates().toSet(),
      ),
      texts,
    )
    assertTrue(AlertPolicy.officialNotificationId(root.lineageKey()) in third.cancelOfficialNotificationIds)
    assertFalse("Una catena con l'id vuoto non ritira tutte le famiglie NWS", AlertPolicy.cancelsLineage("NWS|", root.lineageKey()))
  }

  @Test
  fun `un Cancel senza inizio non ritira la famiglia del giorno dopo ancora in feed`() {
    val settings = NotificationSettings(officialAlerts = true)
    val today = meteoalarm("ma-d1@Toscana", "Yellow Rain Warning", "Moderate")
    val tomorrow = today.copy(id = "ma-d2@Toscana", onsetMillis = noon + 86_400_000L, expiresMillis = noon + 2 * 86_400_000L)
    val first = AlertPolicy.decide(AlertInputs(noon, zone, settings, NotificationLedger(), null, emptyList(), listOf(today, tomorrow)), texts)
    val afterFirst = first.applied()
    assertEquals(2, afterFirst.officialLineages.size)

    val cancel = today.copy(id = "ma-c@Toscana", msgType = "Cancel", onsetMillis = null)
    val second = AlertPolicy.decide(
      AlertInputs(
        noon + 3_600_000L, zone, settings, afterFirst, null, emptyList(), listOf(tomorrow),
        cancelledOfficialLineages = setOf(cancel.lineageKey()),
      ),
      texts,
    )
    assertTrue(AlertPolicy.officialNotificationId(today.lineageKey()) in second.cancelOfficialNotificationIds)
    assertFalse(
      "L'allerta di domani e' ancora in feed: resta in tendina",
      AlertPolicy.officialNotificationId(tomorrow.lineageKey()) in second.cancelOfficialNotificationIds,
    )
    assertTrue(tomorrow.lineageKey() in second.ledger.officialLineages)
  }

  @Test
  fun `spegnere Precipitazioni chiude l'episodio aperto`() {
    val ledger = NotificationLedger(rainEpisodeActive = true, rainEpisodeEtaMillis = noon)
    val decision = AlertPolicy.decide(
      AlertInputs(
        noon, zone, NotificationSettings(precipitation = false, nowcastAlert = false, officialAlerts = false),
        ledger, null, emptyList(), emptyList(), shortRangeSteps = listOf(step(15, 80.0, 1.0)),
      ),
      texts,
    )
    assertFalse(decision.ledger.rainEpisodeActive)
    assertEquals(null, decision.ledger.rainEpisodeEtaMillis)
  }

  @Test
  fun `Ondata 0 P2-1 DailySummaryWorker riarma senza storage quando esaurisce i retry di recovery`() = runTest {
    var storageFreeArmed = 0
    val retryResult = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      runAttemptCount = 1,
      ensureRecovered = { false },
      runSummary = { error("non deve girare") },
      reschedule = { error("non deve toccare storage") },
      rescheduleStorageFree = { storageFreeArmed++ },
    )
    assertEquals(ListenableWorker.Result.retry(), retryResult)
    assertEquals(0, storageFreeArmed)

    val exhaustedResult = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      runAttemptCount = DailySummaryWorker.MAX_RETRY_ATTEMPTS,
      ensureRecovered = { false },
      runSummary = { error("non deve girare") },
      reschedule = { error("non deve toccare storage") },
      rescheduleStorageFree = { storageFreeArmed++ },
    )
    assertEquals(ListenableWorker.Result.failure(), exhaustedResult)
    assertEquals("A retry esauriti deve riarmare l'allarme senza toccare lo storage", 1, storageFreeArmed)
  }

  @Test
  fun `Ondata 0 P2-4 BackgroundCycle deliverDecision su PRECIPITATION false consegna ripiego NOWCAST_ALERT senza bruciare ledger`() = runTest {
    val hours = listOf(
      FusedHour(noon, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(5.0, emptyList())), WeatherKind.CLEAR),
      FusedHour(noon + 3_600_000L, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(85.0, emptyList())), WeatherKind.RAIN),
    )
    val verdict = NowcastVerdict(listOf(WindowVerdict("1-3h", 0.80, 0.70, 0.90, emptyList())), AlertLevel.ALLERTA)
    val decision = AlertPolicy.decide(
      AlertInputs(
        nowMillis = noon,
        zone = zone,
        settings = NotificationSettings(precipitation = true, nowcastAlert = true),
        ledger = NotificationLedger(nowcastAlertActive = true),
        verdict = verdict,
        fusedHours = hours,
        officialAlerts = emptyList(),
      ),
      texts,
    )
    val cancelled = mutableListOf<Int>()
    val result = BackgroundCycle.deliverDecision(
      decision = decision,
      deliver = { it.channel != NotificationChannelKind.PRECIPITATION },
      cancel = { cancelled += it },
    )
    assertEquals(listOf(NotificationChannelKind.NOWCAST_ALERT), result.delivered.map { it.channel })
    assertEquals("precipitationOnsetMillis non deve essere bruciato se PRECIPITATION non e' stata consegnata", null, result.ledger.precipitationOnsetMillis)
    assertTrue(result.ledger.nowcastAlertActive)
    assertTrue("Non deve cancellare NOWCAST_ID quando l'onset non e' stato consegnato", cancelled.isEmpty())
  }
}
