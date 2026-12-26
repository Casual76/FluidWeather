package dev.pampa.fluidweather.core.cycle

import androidx.work.ListenableWorker
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.ArchivedHour
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import dev.pampa.fluidweather.core.model.ProviderCurrent
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.VerificationStore
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.ForecastFusion
import dev.pampa.fluidweather.core.weather.ProviderFetch
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.ProviderScoreboard
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.RainStretch
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitionsAndSummaryTest {

  private fun nextChange(hours: List<FusedHour>, now: Long) = PrecipitationTransitions.next(RainOutlook.of(null, hours, now))

  private val zone: ZoneId = ZoneId.of("Europe/Rome")

  /** 2026-06-15 12:00 Europe/Rome. */
  private val noon = 1_781_517_600_000L

  private fun hour(
    base: Long,
    offsetHours: Int,
    probability: Double? = null,
    amount: Double? = null,
    temperature: Double? = null,
    kind: WeatherKind? = null,
  ) = FusedHour(
    timestampMillis = base + offsetHours * 3_600_000L,
    values = buildMap {
      probability?.let { put(FusionVariables.PRECIP_PROBABILITY, FusedValue(it, emptyList())) }
      amount?.let { put(FusionVariables.PRECIPITATION, FusedValue(it, emptyList())) }
      temperature?.let { put(FusionVariables.TEMPERATURE, FusedValue(it, emptyList())) }
    },
    kind = kind,
  )

  // ------------------------------------------------------------------- transizioni

  @Test
  fun `un'ora e' bagnata per probabilita' alta o per accumulo misurabile`() {
    assertEquals(RainLevel.LIKELY, hour(noon, 0, probability = 65.0).rainLevel)
    assertEquals(RainLevel.LIKELY, hour(noon, 0, probability = 20.0, amount = 0.5).rainLevel)
    assertEquals(RainLevel.POSSIBLE, hour(noon, 0, probability = 40.0, amount = 0.1).rainLevel)
    assertEquals(RainLevel.UNKNOWN, hour(noon, 0).rainLevel)
  }

  /** Open-Meteo scrive nella riga delle 15 la pioggia caduta fra le 14 e le 15; MET Norway in quella delle 14. */
  @Test
  fun `la pioggia fra le 14 e le 15 si annuncia per le 14 e finisce alle 15, con qualunque fornitore`() = runTest {
    val h = 3_600_000L
    fun bundle(id: String, rainRow: Int, anchor: AccumulationAnchor) = ForecastBundle(id, noon, 43.8, 11.2,
      (0..6).map { HourlyPoint(noon + it * h, precipitationMm = if (it == rainRow) 4.0 else 0.0) },
      hourlyPrecipitation = PrecipitationAccumulation(h, anchor))
    for (source in listOf(bundle(ProviderRegistry.OPEN_METEO, 3, AccumulationAnchor.PRECEDING), bundle(ProviderRegistry.MET_NORWAY, 2, AccumulationAnchor.FOLLOWING))) {
      fun next(minutes: Int) = noon + minutes * 60_000L
      suspend fun transition(minutes: Int) = nextChange(
        ForecastFusion(ProviderScoreboard(NoVerifications)).fuse(
          listOf(ProviderFetch(ProviderRegistry.all.first { it.id == source.providerId }, source, null)), 43.8, 11.2, next(minutes),
        ).hours, next(minutes))
      // 13:40, 14:20 e 15:10.
      assertEquals(source.providerId, PrecipitationTransition(TransitionKind.ONSET, noon + 2 * h, null), transition(100))
      assertEquals(source.providerId, PrecipitationTransition(TransitionKind.END, noon + 3 * h, null), transition(140))
      assertNull(source.providerId, transition(190))
    }
  }

  @Test
  fun `una pioggia solo possibile non e' un inizio e non e' una fine`() {
    val dryThenMaybe = listOf(hour(noon, 0, 5.0), hour(noon, 1, 45.0))
    val rainThenMaybe = listOf(hour(noon, 0, 90.0), hour(noon, 1, 45.0))
    assertNull(nextChange(dryThenMaybe, noon + 10 * 60_000L))
    assertNull(nextChange(rainThenMaybe, noon + 10 * 60_000L))
  }

  private object NoVerifications : VerificationStore {
    override suspend fun addPending(predictions: List<PendingPrediction>) = Unit
    override suspend fun duePending(nowMillis: Long) = emptyList<PendingPrediction>()
    override suspend fun removePending(predictions: List<PendingPrediction>) = Unit
    override suspend fun addVerifications(verifications: List<ForecastVerification>) = Unit
    override suspend fun verificationsFor(variable: String, bucket: HorizonBucket) = emptyList<ForecastVerification>()
    override suspend fun allVerifications(sinceMillis: Long) = emptyList<ForecastVerification>()
  }

  @Test
  fun `l'inizio si vede dall'ora in corso, anche a meta' ora`() {
    val hours = listOf(hour(noon, 0, 5.0), hour(noon, 1, 75.0, kind = WeatherKind.RAIN), hour(noon, 2, 80.0))
    val transition = nextChange(hours, noon + 40 * 60_000L)!!
    assertEquals(TransitionKind.ONSET, transition.kind)
    assertEquals(noon + 3_600_000L, transition.atMillis)
    assertEquals(WeatherKind.RAIN, transition.weatherKind)
  }

  @Test
  fun `dopo un'ora abbassata dal barometro la pioggia sicura e' un inizio`() {
    val now = 1_781_517_600_000L
    fun stretch(from: Int, to: Int, level: RainLevel, percent: Double, mm: Double, kind: WeatherKind) =
      RainStretch(now + from * 60_000L, now + to * 60_000L, level, RainLevel.LIKELY, percent, kind, mm)
    val outlook = RainOutlook(now, listOf(stretch(0, 40, RainLevel.POSSIBLE, 40.0, 0.3, WeatherKind.DRIZZLE), stretch(40, 220, RainLevel.LIKELY, 62.0, 9.0, WeatherKind.THUNDERSTORM)))
    assertEquals(PrecipitationTransition(TransitionKind.ONSET, now + 40 * 60_000L, WeatherKind.THUNDERSTORM), PrecipitationTransitions.next(outlook))
  }

  @Test
  fun `oltre l'anticipo non c'e' transizione, e senza ora corrente nemmeno`() {
    val late = listOf(hour(noon, 0, 5.0), hour(noon, 1, 5.0), hour(noon, 2, 90.0))
    assertNull(nextChange(late, noon))
    assertNull(nextChange(listOf(hour(noon, 5, 90.0)), noon))
  }

  @Test
  fun `la fine e' la prima ora asciutta dopo quella bagnata`() {
    val hours = listOf(hour(noon, 0, 90.0, kind = WeatherKind.HEAVY_RAIN), hour(noon, 1, 10.0, kind = WeatherKind.CLOUDY))
    val transition = nextChange(hours, noon + 10 * 60_000L)!!
    assertEquals(TransitionKind.END, transition.kind)
    assertEquals(noon + 3_600_000L, transition.atMillis)
    assertEquals(WeatherKind.HEAVY_RAIN, transition.weatherKind)
  }

  // -------------------------------------------------------------------- riepilogo

  @Test
  fun `il riepilogo racconta condizione, escursione, pioggia e barometro`() {
    val morning = noon - 5 * 3_600_000L // 07:00
    val hours = (0..23).map { h ->
      hour(
        noon - 12 * 3_600_000L,
        h,
        probability = if (h == 16) 55.0 else 10.0,
        temperature = 14.0 + h * 0.5,
        kind = if (h in 8..20) WeatherKind.PARTLY_CLOUDY else WeatherKind.CLEAR,
      )
    }
    val verdict = NowcastVerdict(
      windows = listOf(WindowVerdict("1-3h", 0.4, 0.3, 0.5, emptyList())),
      level = AlertLevel.SORVEGLIANZA,
    )
    val summary = DailySummary.compose(morning, zone, hours, verdict, pressureTrendHpaPerHour = -0.8, locationName = "Sesto Fiorentino", texts = ItalianTexts)!!

    assertEquals(NotificationChannelKind.DAILY_SUMMARY, summary.channel)
    assertEquals("Oggi a Sesto Fiorentino", summary.title)
    assertTrue(summary.text, summary.text.startsWith("Parzialmente nuvoloso"))
    assertTrue(summary.text, summary.text.contains("max 25° min 14°"))
    assertTrue(summary.text, summary.text.contains("pioggia 55% verso le 16"))
    assertTrue(summary.bigText!!, summary.bigText!!.contains("Barometro in calo (-0.8 hPa/h)"))
    assertTrue(summary.bigText!!, summary.bigText!!.contains("sorveglianza: pioggia 40% fra una e tre ore"))
  }

  @Test
  fun `la sera il riepilogo racconta il giorno intero, e di un giorno a meta' non inventa la massima`() {
    val midnight = noon - 12 * 3_600_000L
    val evening = noon + 9 * 3_600_000L + 5 * 60_000L // 21:05
    val hours = (0..23).map { h -> hour(midnight, h, probability = if (h in 14..16) 90.0 else 5.0, amount = if (h in 14..16) 5.0 else 0.0,
      temperature = if (h <= 15) 18.0 + h else 48.0 - h, kind = if (h in 14..16) WeatherKind.THUNDERSTORM else WeatherKind.CLEAR) }
    fun summary(of: List<FusedHour>, current: ProviderCurrent? = null) =
      DailySummary.compose(evening, zone, of, null, null, null, ItalianTexts, yesterdayMaxTempC = 28.0, current = current)!!
    val whole = summary(hours)
    assertTrue(whole.text, whole.text.startsWith("THUNDERSTORM"))
    assertTrue(whole.text, whole.text.contains("max 33° min 18°"))
    assertFalse("la pioggia del pomeriggio e' passata: ${whole.text}", whole.text.contains("pioggia"))
    assertTrue(whole.bigText!!, whole.bigText!!.contains("5° più caldo di ieri"))
    assertTrue(summary(hours, ProviderCurrent(evening, temperatureC = 34.2)).text.contains("max 34°"))
    val partial = summary(hours.drop(21))
    assertFalse(partial.text, partial.text.contains("max"))
    assertFalse(partial.bigText!!, partial.bigText!!.contains("ieri"))
  }

  @Test
  fun `la massima di ieri viene dalle ore conservate qui, se coprono il giorno`() {
    val yesterday = noon - 36 * 3_600_000L
    val archive = DayArchive(43.8, 11.2, (0..40).map { ArchivedHour(yesterday + it * 3_600_000L, if (it == 15) 33.0 else 20.0) })
    assertEquals(33.0, DailySummary.yesterdayMaxC(archive, 43.8, 11.2, noon, zone)!!, 0.0)
    assertNull("un altro posto", DailySummary.yesterdayMaxC(archive, 45.5, 9.2, noon, zone))
    assertNull("un giorno a meta'", DailySummary.yesterdayMaxC(archive.copy(hours = archive.hours.drop(12)), 43.8, 11.2, noon, zone))
    assertNull(DailySummary.yesterdayMaxC(null, 43.8, 11.2, noon, zone))
  }

  @Test
  fun `senza ore di oggi non c'e' riepilogo`() {
    assertNull(DailySummary.compose(noon, zone, listOf(hour(noon + 48 * 3_600_000L, 0, temperature = 20.0)), null, null, null, ItalianTexts))
  }

  @Test
  fun ilRiepilogoDiDomaniRitrovaOraEMinutiDopoIlCambioDiOra() {
    val zone = ZoneId.of("CET")
    for (day in listOf(LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 25))) {
      val now = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
      val expected = day.plusDays(1).atTime(2, 30).atZone(zone).toInstant().toEpochMilli()
      assertEquals(expected, DailySummaryAlarm.nextTriggerMillis(now, 2, 30, zone))
    }
  }

  @Test
  fun `l'allarme del riepilogo cade oggi se deve ancora venire, altrimenti domani`() {
    val trigger = DailySummaryAlarm.nextTriggerMillis(noon, hour = 19, minute = 30, zone = zone)
    assertEquals(noon + 7 * 3_600_000L + 30 * 60_000L, trigger)
    val tomorrow = DailySummaryAlarm.nextTriggerMillis(noon, hour = 7, minute = 30, zone = zone)
    assertEquals(noon + 19 * 3_600_000L + 30 * 60_000L, tomorrow)
  }

  @Test
  fun `dati precipitazione mancanti sono incerti e non generano falsa fine o falso inizio pioggia`() {
    assertEquals(RainLevel.UNKNOWN, hour(noon, 0, temperature = 18.0).rainLevel)
    assertEquals(RainLevel.DRY, hour(noon, 0, probability = 10.0).rainLevel)
    assertEquals(RainLevel.DRY, hour(noon, 0, amount = 0.0).rainLevel)
    assertEquals(RainLevel.LIKELY, hour(noon, 0, amount = 0.4).rainLevel)

    // Ora corrente bagnata + ora prossima priva di PoP e mm -> NESSUN falso avviso "ha smesso di piovere"!
    val wetThenMissing = listOf(
      hour(noon, 0, probability = 90.0, amount = 1.5, kind = WeatherKind.RAIN),
      hour(noon, 1, temperature = 17.0, kind = WeatherKind.CLOUDY),
    )
    assertNull(nextChange(wetThenMissing, noon + 10 * 60_000L))

    // Ora corrente senza dati precipitazione + ora prossima bagnata -> NESSUN falso avviso di inizio!
    val missingThenWet = listOf(
      hour(noon, 0, temperature = 17.0),
      hour(noon, 1, probability = 85.0, amount = 1.0, kind = WeatherKind.RAIN),
    )
    assertNull(nextChange(missingThenWet, noon + 10 * 60_000L))
  }

  @Test
  fun `DailySummaryWorker ritenta se recovery fallisce e riarma sempre l'allarme anche su errore del ciclo`() = runTest {
    var summaryCalls = 0
    var rescheduleCalls = 0

    // 1. Recovery fallita -> Result.retry() senza chiamare ciclo ne' perdere l'allarme.
    val retryResult = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      ensureRecovered = { false },
      runSummary = { summaryCalls++ },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.retry(), retryResult)
    assertEquals(0, summaryCalls)
    assertEquals(0, rescheduleCalls)

    // 2. Errore nel ciclo riepilogo -> riarmo GARANTITO nel finally!
    val afterCycleError = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      ensureRecovered = { true },
      runSummary = {
        summaryCalls++
        error("errore rete simulato")
      },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.success(), afterCycleError)
    assertEquals(1, summaryCalls)
    assertEquals(1, rescheduleCalls)

    // 3. Errore nel riarmo -> Result.retry() cosi' WorkManager ritenta il riarmo!
    val afterRescheduleError = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RESCHEDULE,
      ensureRecovered = { true },
      runSummary = { summaryCalls++ },
      reschedule = { error("alarm manager errore") },
    )
    assertEquals(ListenableWorker.Result.retry(), afterRescheduleError)
    assertEquals(1, summaryCalls)

    // 4. Eccezione in ensureRecovered() -> catturata e ritentata senza far morire la catena allarmi.
    val afterRecoveryThrow = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      ensureRecovered = { error("store bloccato") },
      runSummary = { summaryCalls++ },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.retry(), afterRecoveryThrow)
    assertEquals(1, summaryCalls)

    // 5. Scatto serale che scavalca la mezzanotte (23:30 -> 00:10): salta il riepilogo stantio
    //    (non brucia summaryEpochDay del giorno nuovo) MA riarma sempre il prossimo allarme!
    val lateEveningScheduled = noon + 11 * 3_600_000L + 30 * 60_000L // 23:30
    val afterMidnightNow = noon + 12 * 3_600_000L + 10 * 60_000L // 00:10 del giorno dopo
    val afterMidnight = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      scheduledAtMillis = lateEveningScheduled,
      nowMillis = afterMidnightNow,
      zone = zone,
      ensureRecovered = { true },
      runSummary = { summaryCalls++ },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.success(), afterMidnight)
    assertEquals("Un riepilogo oltre la mezzanotte non deve girare", 1, summaryCalls)
    assertEquals("Il riarmo dell'allarme deve comunque avvenire", 2, rescheduleCalls)

    // 6. Scatto mattutino in ritardo di > 4 ore in Doze: salta il riepilogo stantio ma riarma.
    val morningScheduled = noon - 4 * 3_600_000L - 30 * 60_000L // 07:30
    val tooLateNow = noon + 10 * 60_000L // 12:10 (> 4h)
    val afterTooLate = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      scheduledAtMillis = morningScheduled,
      nowMillis = tooLateNow,
      zone = zone,
      ensureRecovered = { true },
      runSummary = { summaryCalls++ },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.success(), afterTooLate)
    assertEquals(1, summaryCalls)
    assertEquals(3, rescheduleCalls)

    // 7. Oltre il tetto massimo di tentativi, smette di ritentare all'infinito.
    val exhausted = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN,
      runAttemptCount = DailySummaryWorker.MAX_RETRY_ATTEMPTS,
      ensureRecovered = { false },
      runSummary = { summaryCalls++ },
      reschedule = { rescheduleCalls++ },
    )
    assertEquals(ListenableWorker.Result.failure(), exhausted)
  }

  @Test
  fun `senza dati per il riepilogo si riprova, ma non oltre la mattina ne' all'infinito`() = runTest {
    // S7 · Rete assente alle 7:30: il riepilogo del giorno era perso, perche' lo scatto dopo e' domani.
    val scheduled = noon - 4 * 3_600_000L - 30 * 60_000L // 07:30
    var rescheduled = 0
    suspend fun at(now: Long, attempt: Int, missing: Boolean) = DailySummaryWorker.execute(
      mode = DailySummaryWorker.MODE_RUN, scheduledAtMillis = scheduled, nowMillis = now, zone = zone, runAttemptCount = attempt,
      ensureRecovered = { true }, runSummary = {}, reschedule = { rescheduled++ }, summaryMissing = { missing },
    )
    assertEquals(ListenableWorker.Result.retry(), at(scheduled, 0, missing = true))
    assertEquals("domani e' comunque programmato", 1, rescheduled)
    assertEquals(ListenableWorker.Result.success(), at(scheduled + 10 * 60_000L, 1, missing = false))
    assertEquals(ListenableWorker.Result.success(), at(scheduled + 5 * 3_600_000L, 3, missing = true))
    assertEquals(ListenableWorker.Result.success(), at(scheduled + 3_600_000L, DailySummaryWorker.MAX_RETRY_ATTEMPTS, missing = true))
  }
}
