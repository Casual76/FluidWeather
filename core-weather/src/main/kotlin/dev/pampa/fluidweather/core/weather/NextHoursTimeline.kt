package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.PrecipitationPeriod
import dev.pampa.fluidweather.core.model.PrecipitationPeriodRole
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherEvidenceLimit
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherInterval
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict

// Ondata 2c-3 · Il modello della timeline «prossime 2 ore» vive qui, accanto a ShortRangeRainFusion, e non piu' in
// feature-home: la Home, il widget «Pioggia prossima ora», il widget «Pioggia sì/no» e il riquadro delle Impostazioni
// rapide lo leggono dalla stessa funzione ([NextHoursTimelineModel.build]), cosi' non possono dire due cose diverse.

/** Ondata 2c-1 · Com'e' un passo da 5 minuti della timeline «prossime 2 ore», con le soglie di [RainLevels]. */
enum class NextHoursState { DRY, UNCERTAIN, WET }

/** Ondata 2c-1 · Un passo della timeline: un istante, la probabilita' fusa e l'intensita' quando c'e'. */
data class NextHoursStep(
  val timestampMillis: Long,
  val leadMinutes: Int,
  val probabilityPercent: Double,
  val rateMmPerHour: Double?,
  val state: NextHoursState,
  /** Vero se il radar ha pesato su questo passo (nelle prime due ore, quando c'e' una lettura usabile). */
  val radar: Boolean,
)

/** Ondata 2c-1 · La finestra asciutta: dal passo [firstIndex] al passo [lastIndex] compresi, cioe' fino a [endMillis]. */
data class NextHoursWindow(
  val firstIndex: Int,
  val lastIndex: Int,
  val startMillis: Long,
  val endMillis: Long,
) {
  val minutes: Int get() = ((endMillis - startMillis) / 60_000L).toInt()

  operator fun contains(index: Int): Boolean = index in firstIndex..lastIndex
}

/** Ondata 2c-1 · Il riassunto delle prossime due ore, per la frase in testa e per TalkBack. */
enum class NextHoursOutlook { ALL_DRY, RAIN_NOW, RAIN_LATER, DRY_WINDOW, ALL_WET, UNCERTAIN }

/** Ondata 2c-1 · La timeline «prossime 2 ore» pronta da disegnare e da leggere. */
data class NextHoursTimeline(
  val steps: List<NextHoursStep>,
  val dryWindow: NextHoursWindow?,
  val outlook: NextHoursOutlook,
  /** Il primo passo con la pioggia probabile, se c'e'. */
  val firstWetIndex: Int?,
) {
  /** Fin dove arrivano davvero i passi, in minuti da adesso. */
  val horizonMinutes: Int get() = steps.last().leadMinutes

  /** Vero se i passi coprono tutte le due ore: solo allora il riassunto puo' dire «per le prossime 2 ore». */
  val coversFullHorizon: Boolean get() = horizonMinutes >= NextHoursTimelineModel.HORIZON_MINUTES

  /** La probabilita' piu' alta dei passi: il numero accanto al grafico. */
  val peakPercent: Double get() = steps.maxOf { it.probabilityPercent }

  /** La risposta in una parola, per il titolo: la stessa dei passi. */
  val kind: RainForecastKind
    get() = when {
      steps.any { it.state == NextHoursState.WET } -> RainForecastKind.WET
      steps.any { it.state == NextHoursState.UNCERTAIN } -> RainForecastKind.UNCERTAIN
      else -> RainForecastKind.DRY
    }

  /** I tratti con un valore solo, larghi quanto il dato (vedi [NextHoursTimelineModel.fuse]): sono le barre da disegnare. */
  val blocks: List<IntRange> by lazy {
    val starts = steps.indices.filter { i ->
      i == 0 || steps[i].probabilityPercent != steps[i - 1].probabilityPercent || steps[i].state != steps[i - 1].state ||
        Math.floorMod(steps[i].timestampMillis, NextHoursTimelineModel.HOUR_MILLIS) == 0L
    }
    starts.mapIndexed { k, start -> start..(starts.getOrElse(k + 1) { steps.size } - 1) }
  }

  /** Dove finisce il passo [index]: dove comincia il seguente. */
  fun endMillis(index: Int): Long = steps[(index + 1).coerceAtMost(steps.lastIndex)].timestampMillis
}

/**
 * Ondata 2c-1 · La timeline 2.0 della «prossima ora»: i passi da 5 minuti di [ShortRangeRainFusion] (radar, barometro e
 * modelli) sulle prossime due ore, con la finestra asciutta e il riassunto. Pura: niente orologio globale, niente rete.
 */
object NextHoursTimelineModel {

  const val STEP_MINUTES: Int = 5
  const val HORIZON_MINUTES: Int = 120

  const val HOUR_MILLIS: Long = 3_600_000L

  /** Una finestra asciutta piu' corta non basta per uscire: non si evidenzia. */
  const val MIN_DRY_WINDOW_MINUTES: Int = 20

  /** Le soglie di tutta l'app ([RainLevels]). */
  fun state(probabilityPercent: Double, rateMmPerHour: Double? = null, kind: WeatherKind? = null): NextHoursState =
    when (RainLevels.of(probabilityPercent, rateMmPerHour, kind)) {
      RainLevel.LIKELY -> NextHoursState.WET
      RainLevel.DRY -> NextHoursState.DRY
      RainLevel.POSSIBLE, RainLevel.UNKNOWN -> NextHoursState.UNCERTAIN
    }

  /**
   * Ondata 2c-3 · Tutta la strada, dalle ore in cache alla timeline, in un posto solo. Le ore dei modelli passano dalla
   * stessa soglia di freschezza delle notifiche ([DataAge.hoursForDecisions]): un giro troppo vecchio non decide la
   * pioggia dei prossimi minuti. [verdict] e [barometerHistoryHours] valgono solo dove e' il telefono (chi chiama lo sa).
   * Null se non c'e' niente su cui decidere.
   */
  fun build(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    dataAtMillis: Long?,
    radar: RadarReading?,
    verdict: NowcastVerdict?,
    barometerHistoryHours: Double,
  ): NextHoursTimeline? = of(
    fuse(
      nowMillis = nowMillis,
      fusedHours = DataAge.hoursForDecisions(fusedHours, dataAtMillis, nowMillis),
      radar = radar,
      verdict = verdict,
      barometerHistoryHours = barometerHistoryHours,
    ),
  )

  /**
   * I passi a breve scadenza per la home: 5 minuti, 2 ore. [fusedHours] sono gia' le ore buone per decidere (le ore di un
   * giro troppo vecchio non entrano), [radar] la lettura in cache, [verdict] il verdetto del barometro di qui.
   *
   * I passi sono ogni 5 minuti ma il dato no: i modelli danno un valore per ora, e dentro l'ora si muovono solo i pesi
   * delle fonti. Un'ora porta quindi **un valore solo**, il piu' alto; la divide soltanto un cambio visto dal radar.
   */
  fun fuse(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    radar: RadarReading?,
    verdict: NowcastVerdict?,
    barometerHistoryHours: Double,
  ): List<ShortRangeRainStep> {
    val steps = ShortRangeRainFusion.fuse(
      nowMillis = nowMillis,
      fusedHours = fusedHours,
      radar = radar,
      verdict = verdict,
      barometerHistoryHours = barometerHistoryHours,
      stepMinutes = STEP_MINUTES,
      horizonMinutes = HORIZON_MINUTES,
      firstStepMillis = nowMillis - Math.floorMod(nowMillis, STEP_MINUTES * 60_000L),
    )
    val turns = radar?.absoluteEta(nowMillis)?.let { listOfNotNull(it.arrivalAtMillis, it.endAtMillis) }.orEmpty()
    return steps.groupBy { step -> Math.floorDiv(step.timestampMillis, HOUR_MILLIS) to turns.count { it <= step.timestampMillis } }
      .values.flatMap { span ->
        val probability = span.maxOf { it.probabilityPercent }
        val rate = span.mapNotNull { it.rateMmPerHour }.maxOrNull()
        span.map { it.copy(probabilityPercent = probability, rateMmPerHour = rate) }
      }
  }

  /**
   * La timeline dai passi fusi: solo il tratto contiguo dall'adesso (un buco ferma la timeline, non si salta), al piu'
   * [HORIZON_MINUTES]. Null con meno di due passi.
   */
  fun of(steps: List<ShortRangeRainStep>): NextHoursTimeline? {
    val byLead = steps.associateBy { it.leadMinutes }
    val contiguous = ArrayList<NextHoursStep>(HORIZON_MINUTES / STEP_MINUTES + 1)
    var lead = 0
    while (lead <= HORIZON_MINUTES) {
      val step = byLead[lead] ?: break
      if (!step.probabilityPercent.isFinite()) break
      val probability = step.probabilityPercent.coerceIn(0.0, 100.0)
      val rate = step.rateMmPerHour?.takeIf { it.isFinite() && it >= 0.0 }
      contiguous += NextHoursStep(
        timestampMillis = step.timestampMillis,
        leadMinutes = step.leadMinutes,
        probabilityPercent = probability,
        rateMmPerHour = rate,
        state = state(probability, rate, step.kind),
        radar = step.weights.radar > 0.0 && WeatherEvidenceType.RADAR_ESTIMATE in step.evidence,
      )
      lead += STEP_MINUTES
    }
    if (contiguous.size < 2) return null
    val window = dryWindow(contiguous)
    val firstWet = contiguous.indexOfFirst { it.state == NextHoursState.WET }.takeIf { it >= 0 }
    val outlook = when {
      contiguous.all { it.state == NextHoursState.DRY } -> NextHoursOutlook.ALL_DRY
      contiguous.all { it.state == NextHoursState.WET } -> NextHoursOutlook.ALL_WET
      contiguous.first().state == NextHoursState.DRY && firstWet != null -> NextHoursOutlook.RAIN_LATER
      window != null -> NextHoursOutlook.DRY_WINDOW
      // Nessuna finestra asciutta ma un passo bagnato: il riassunto dice quando piove, non «incerto».
      firstWet == 0 -> NextHoursOutlook.RAIN_NOW
      firstWet != null -> NextHoursOutlook.RAIN_LATER
      else -> NextHoursOutlook.UNCERTAIN
    }
    return NextHoursTimeline(contiguous, window, outlook, firstWet)
  }

  /**
   * Le ore con la probabilita' di [timeline] dove il grafico arriva: chi mostra il grafico e le ore nella stessa schermata
   * direbbe altrimenti due percentuali per la stessa ora, una con radar e barometro e una senza.
   */
  fun refine(hours: List<FusedHour>, timeline: NextHoursTimeline?): List<FusedHour> {
    val shown = timeline?.steps?.groupBy { Math.floorDiv(it.timestampMillis, HOUR_MILLIS) * HOUR_MILLIS } ?: return hours
    return hours.map { hour ->
      val probability = shown[hour.timestampMillis]?.maxOf { it.probabilityPercent } ?: return@map hour
      val model = hour.values[FusionVariables.PRECIP_PROBABILITY] ?: return@map hour
      hour.copy(values = hour.values + (FusionVariables.PRECIP_PROBABILITY to model.copy(value = probability)))
    }
  }

  /** La prima finestra asciutta lunga almeno [MIN_DRY_WINDOW_MINUTES]. */
  fun dryWindow(steps: List<NextHoursStep>): NextHoursWindow? {
    var i = 0
    while (i < steps.size) {
      if (steps[i].state != NextHoursState.DRY) {
        i++
        continue
      }
      var j = i
      while (j + 1 < steps.size && steps[j + 1].state == NextHoursState.DRY) j++
      if (steps[j].leadMinutes - steps[i].leadMinutes >= MIN_DRY_WINDOW_MINUTES) {
        return NextHoursWindow(i, j, steps[i].timestampMillis, steps[(j + 1).coerceAtMost(steps.lastIndex)].timestampMillis)
      }
      i = j + 1
    }
    return null
  }

  /** Vero se passando da [from] a [to] il dito entra o esce dalla finestra asciutta: li' l'aptica segna la soglia. */
  fun crossesWindowEdge(from: Int, to: Int, window: NextHoursWindow?): Boolean =
    window != null && (from in window) != (to in window)
}

/** Ondata 2c-1 · Un tratto della prossima ora del brief: un intervallo e il periodo che lo copre, se ce n'e' uno solo. */
data class RainTimelinePart(val interval: WeatherInterval, val period: PrecipitationPeriod?)

/** Ondata 2c-1 · Cosa dice il brief della prossima ora, indipendentemente dalla pioggia di adesso. */
enum class RainForecastKind { NONE, DRY, WET, UNCERTAIN }

/** Future context is independent from the answer about rain now. Null totals mean incomplete coverage. */
data class RainForecastPresentation(
  val kind: RainForecastKind,
  val knownDurationMillis: Long,
  val hasGaps: Boolean,
  val totalAmountMm: Double?,
  val maximumProbabilityPercent: Double?,
  val resolutionMillis: Long?,
)

/**
 * Ondata 2c-3 · La politica della prossima ora, condivisa: la Home ([forecast], [timeline]) e i widget ([shown]) la
 * applicano allo stesso modo. Spostata da `HomeRainPresentation` senza cambiare una riga di comportamento.
 */
object NextHoursRainPolicy {

  fun forecast(brief: WeatherBrief?, now: Long): RainForecastPresentation {
    val parts = timeline(brief, now)
    val known = parts.filter { it.period != null }
    val gaps = known.size != parts.size
    val kind = when {
      known.isEmpty() -> RainForecastKind.NONE
      known.any { it.period?.state == PrecipitationState.WET } -> RainForecastKind.WET
      known.any { it.period?.state == PrecipitationState.UNCERTAIN } -> RainForecastKind.UNCERTAIN
      else -> RainForecastKind.DRY
    }
    return RainForecastPresentation(kind,
      known.sumOf { it.interval.endMillis - it.interval.startMillis }, gaps,
      known.takeIf { it.isNotEmpty() && !gaps && it.all { p -> p.period?.amountMm != null } }
        ?.sumOf { it.period!!.amountMm!! },
      known.mapNotNull { it.period?.probabilityPercent }.maxOrNull(),
      known.flatMap { it.period!!.evidence }.mapNotNull { it.temporalResolutionMillis }.maxOrNull())
  }

  /**
   * Ondata 2c-1 · Una verita' sola nel riquadro: la timeline «prossime 2 ore» ([NextHoursTimeline], ore fuse piu' radar
   * in cache) si mostra solo se il brief ha una previsione e se, nella sua prima ora, non lo contraddice. Altrimenti
   * resta la barra del brief (nella Home) o la frase «nessun dato» (nei widget).
   */
  fun shown(forecast: RainForecastPresentation, timeline: NextHoursTimeline?): NextHoursTimeline? {
    if (timeline == null || forecast.kind == RainForecastKind.NONE) return null
    // La prima ora e' quella che il brief giudica: li' le due letture devono dire la stessa cosa.
    val firstHour = timeline.steps.filter { it.leadMinutes < 60 }.map { it.state }
    if (firstHour.isEmpty()) return null
    val agrees = when (forecast.kind) {
      RainForecastKind.DRY -> NextHoursState.WET !in firstHour
      // «Possibile» non contraddice qualche goccia prevista dal brief.
      RainForecastKind.WET, RainForecastKind.UNCERTAIN -> firstHour.any { it != NextHoursState.DRY }
      RainForecastKind.NONE -> false
    }
    return timeline.takeIf { agrees }
  }

  /** Fill holes explicitly; clipped amounts are omitted rather than prorated. */
  fun timeline(brief: WeatherBrief?, now: Long): List<RainTimelinePart> {
    val end = now + 3_600_000L
    val periods = brief?.timeline.orEmpty().filter { it.role == PrecipitationPeriodRole.FORECAST }
    val boundaries = (listOf(now, end) + periods.flatMap { listOf(it.interval.startMillis, it.interval.endMillis) }.filter { it > now && it < end }).distinct().sorted()
    return boundaries.zipWithNext { a, b ->
      val candidates = periods.filter { it.interval.startMillis <= a && it.interval.endMillis >= b }
      val p = candidates.singleOrNull()?.takeIf { it.state != PrecipitationState.UNAVAILABLE &&
        it.evidence.none { e -> e.limits.any { limit -> limit == WeatherEvidenceLimit.STALE || limit == WeatherEvidenceLimit.LOCATION_MISMATCH } } }
      RainTimelinePart(WeatherInterval(a, b), p?.copy(amountMm = p.amountMm.takeIf { p.interval.startMillis == a && p.interval.endMillis == b }))
    }
  }
}
