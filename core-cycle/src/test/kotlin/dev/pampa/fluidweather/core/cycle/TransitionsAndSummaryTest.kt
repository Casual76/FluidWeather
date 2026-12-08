package dev.pampa.fluidweather.core.cycle

import androidx.work.ListenableWorker
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitionsAndSummaryTest {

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
    assertTrue(PrecipitationTransitions.isWet(hour(noon, 0, probability = 65.0)))
    assertTrue(PrecipitationTransitions.isWet(hour(noon, 0, probability = 20.0, amount = 0.5)))
    assertTrue(!PrecipitationTransitions.isWet(hour(noon, 0, probability = 40.0, amount = 0.1)))
    assertTrue(!PrecipitationTransitions.isWet(hour(noon, 0)))
  }

  @Test
  fun `l'inizio si vede dall'ora in corso, anche a meta' ora`() {
    val hours = listOf(hour(noon, 0, 5.0), hour(noon, 1, 75.0, kind = WeatherKind.RAIN), hour(noon, 2, 80.0))
    val transition = PrecipitationTransitions.next(hours, noon + 40 * 60_000L)!!
    assertEquals(TransitionKind.ONSET, transition.kind)
    assertEquals(noon + 3_600_000L, transition.atMillis)
    assertEquals(WeatherKind.RAIN, transition.weatherKind)
  }

  @Test
  fun `oltre l'anticipo non c'e' transizione, e senza ora corrente nemmeno`() {
    val late = listOf(hour(noon, 0, 5.0), hour(noon, 1, 5.0), hour(noon, 2, 90.0))
    assertNull(PrecipitationTransitions.next(late, noon))
    assertNull(PrecipitationTransitions.next(listOf(hour(noon, 5, 90.0)), noon))
  }

  @Test
  fun `la fine e' la prima ora asciutta dopo quella bagnata`() {
    val hours = listOf(hour(noon, 0, 90.0, kind = WeatherKind.HEAVY_RAIN), hour(noon, 1, 10.0, kind = WeatherKind.CLOUDY))
    val transition = PrecipitationTransitions.next(hours, noon + 10 * 60_000L)!!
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
  fun `senza ore di oggi non c'e' riepilogo`() {
    assertNull(DailySummary.compose(noon, zone, listOf(hour(noon + 48 * 3_600_000L, 0, temperature = 20.0)), null, null, null, ItalianTexts))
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
    assertEquals(Wetness.UNKNOWN, PrecipitationTransitions.wetnessOf(hour(noon, 0, temperature = 18.0)))
    assertEquals(Wetness.DRY, PrecipitationTransitions.wetnessOf(hour(noon, 0, probability = 10.0)))
    assertEquals(Wetness.DRY, PrecipitationTransitions.wetnessOf(hour(noon, 0, amount = 0.0)))
    assertEquals(Wetness.WET, PrecipitationTransitions.wetnessOf(hour(noon, 0, amount = 0.4)))

    // Ora corrente bagnata + ora prossima priva di PoP e mm -> NESSUN falso avviso "ha smesso di piovere"!
    val wetThenMissing = listOf(
      hour(noon, 0, probability = 90.0, amount = 1.5, kind = WeatherKind.RAIN),
      hour(noon, 1, temperature = 17.0, kind = WeatherKind.CLOUDY),
    )
    assertNull(PrecipitationTransitions.next(wetThenMissing, noon + 10 * 60_000L))

    // Ora corrente senza dati precipitazione + ora prossima bagnata -> NESSUN falso avviso di inizio!
    val missingThenWet = listOf(
      hour(noon, 0, temperature = 17.0),
      hour(noon, 1, probability = 85.0, amount = 1.0, kind = WeatherKind.RAIN),
    )
    assertNull(PrecipitationTransitions.next(missingThenWet, noon + 10 * 60_000L))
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
}
