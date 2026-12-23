package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.PrecipitationPeriod
import dev.pampa.fluidweather.core.model.PrecipitationPeriodRole
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.model.WeatherBriefPresentation
import dev.pampa.fluidweather.core.model.WeatherEvidenceLimit
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherInterval
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining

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
  /** Falso se nessuna fonte ha dato una percentuale: allora non si scrive ([ShortRangeRainStep.hasProbability]). */
  val hasProbability: Boolean = true,
  /** L'ora dei modelli a cui appartiene il passo. */
  val hourMillis: Long? = null,
  val level: RainLevel = NextHoursTimelineModel.level(state),
  /** Il livello di modelli e radar da soli: vedi [RainOutlook.onset]. */
  val levelWithoutBarometer: RainLevel = level,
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
enum class NextHoursOutlook {
  ALL_DRY, RAIN_NOW, RAIN_LATER, DRY_WINDOW, ALL_WET, UNCERTAIN,
  /** Piove fino a [NextHoursTimeline.dryWindow], che dura piu' del grafico: quando finisce qui non si sa. */
  RAIN_UNTIL,
}

/** Ondata 2c-1 · La timeline «prossime 2 ore» pronta da disegnare e da leggere. */
data class NextHoursTimeline(
  val steps: List<NextHoursStep>,
  val dryWindow: NextHoursWindow?,
  val outlook: NextHoursOutlook,
  /** Il primo passo con la pioggia probabile, se comincia li' ([RainOutlook.likely]); null se non c'e' o se non si sa da quando. */
  val firstWetIndex: Int?,
) {
  /** Fin dove arrivano davvero i passi, in minuti da adesso. */
  val horizonMinutes: Int get() = steps.last().leadMinutes

  /** Vero se i passi coprono tutte le due ore: solo allora il riassunto puo' dire «per le prossime 2 ore». */
  val coversFullHorizon: Boolean get() = horizonMinutes >= NextHoursTimelineModel.HORIZON_MINUTES

  /** Com'e' adesso: lo dicono il titolo del riquadro, il chip e il primo tratto. */
  val now: NextHoursState get() = steps.first().state

  /** La probabilita' piu' alta dei passi: il numero accanto al grafico. Null se nessuna fonte ne da' una. */
  val peakPercent: Double? get() = steps.filter { it.hasProbability }.maxOfOrNull { it.probabilityPercent }

  /** L'acqua di tutto il grafico, dagli stessi passi; null dove manca l'intensita'. */
  val totalMm: Double?
    get() = steps.dropLast(1).map { it.rateMmPerHour ?: return null }.sum() * NextHoursTimelineModel.STEP_MINUTES / 60.0

  /** I tratti con un valore solo, larghi quanto il dato (vedi [NextHoursTimelineModel.fuse]): sono le barre da disegnare. */
  val blocks: List<IntRange> by lazy {
    NextHoursTimelineModel.blocks(steps)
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

  /** Una finestra asciutta piu' corta non basta per uscire: non si evidenzia. */
  const val MIN_DRY_WINDOW_MINUTES: Int = 20

  /** Le soglie di tutta l'app ([RainLevels]). */
  fun state(level: RainLevel): NextHoursState = when (level) {
    RainLevel.LIKELY -> NextHoursState.WET
    RainLevel.DRY -> NextHoursState.DRY
    RainLevel.POSSIBLE, RainLevel.UNKNOWN -> NextHoursState.UNCERTAIN
  }

  internal fun level(state: NextHoursState): RainLevel = when (state) {
    NextHoursState.WET -> RainLevel.LIKELY
    NextHoursState.DRY -> RainLevel.DRY
    NextHoursState.UNCERTAIN -> RainLevel.POSSIBLE
  }

  internal fun blocks(steps: List<NextHoursStep>): List<IntRange> {
    val starts = steps.indices.filter { i ->
      i == 0 || steps[i].probabilityPercent != steps[i - 1].probabilityPercent || steps[i].state != steps[i - 1].state ||
        steps[i].hourMillis != steps[i - 1].hourMillis
    }
    return starts.mapIndexed { k, start -> start..(starts.getOrElse(k + 1) { steps.size } - 1) }
  }

  /** I passi cominciano ai cinque minuti tondi: cosi' un'ora comincia alle 15:00 e non alle 15:02. */
  internal fun stepStart(nowMillis: Long): Long = nowMillis - Math.floorMod(nowMillis, STEP_MINUTES * 60_000L)

  /**
   * Ondata 2c-3 · Tutta la strada, dalle ore in cache alla timeline, in un posto solo. Null se non c'e' niente su cui
   * decidere: vedi [fuse].
   */
  fun build(nowMillis: Long, fusedHours: List<FusedHour>, dataAtMillis: Long?, correction: RainCorrection?): NextHoursTimeline? =
    of(fuse(nowMillis, fusedHours, correction, dataAtMillis = dataAtMillis))

  /**
   * I passi da cinque minuti da adesso in poi: quelli di radar e barometro ([RainCorrection.steps]) finche' le loro letture
   * valgono, e altrimenti le ore dei modelli ([fusedHours], non corrette). Le percentuali sono quelle delle ore di tutta l'app.
   *
   * Un giro dei modelli troppo vecchio ([DataAge.hoursForDecisions]) da solo non decide la pioggia dei prossimi minuti; dove
   * ci sono letture di adesso pesa come nelle ore, o il titolo direbbe un numero e la striscia un altro. Dopo sei ore
   * ([DataFreshness.VERY_STALE]) nemmeno: era la previsione di un'altra parte della giornata, e parlano le letture da sole.
   */
  fun fuse(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    correction: RainCorrection?,
    horizonMinutes: Int = HORIZON_MINUTES,
    /** Di quando sono [fusedHours]. */
    dataAtMillis: Long? = nowMillis,
  ): List<ShortRangeRainStep> {
    val first = stepStart(nowMillis)
    val models = ShortRangeRainFusion.fuse(nowMillis, DataAge.hoursForDecisions(fusedHours, dataAtMillis, nowMillis), stepMinutes = STEP_MINUTES, horizonMinutes = horizonMinutes, firstStepMillis = first)
    val weighed = if (DataAge.of(dataAtMillis, nowMillis) == DataFreshness.VERY_STALE) emptyList() else fusedHours
    val sensed = correction?.aliveAt(nowMillis)?.steps(weighed).orEmpty().associateBy { it.timestampMillis }
    if (sensed.isEmpty()) return models
    val from = sensed.keys.min()
    val steps = models.associateBy { it.timestampMillis }
    return (first..first + horizonMinutes * 60_000L step STEP_MINUTES * 60_000L).mapNotNull { at ->
      (sensed[maxOf(at, from)] ?: steps[at])
        ?.copy(timestampMillis = at, leadMinutes = ((at - first) / 60_000L).toInt())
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
        state = state(step.level),
        radar = step.weights.radar > 0.0 && WeatherEvidenceType.RADAR_ESTIMATE in step.evidence,
        hasProbability = step.hasProbability,
        hourMillis = step.hourMillis,
        levelWithoutBarometer = step.levelWithoutBarometer,
      )
      lead += STEP_MINUTES
    }
    return if (contiguous.size < 2) null else timeline(contiguous)
  }

  internal fun timeline(contiguous: List<NextHoursStep>): NextHoursTimeline {
    val likely = RainOutlook(contiguous.first().timestampMillis, RainOutlook.stretches(contiguous)).likely
    val firstWet = likely?.let { rain -> contiguous.indexOfFirst { it.timestampMillis == rain.startMillis } }
    val window = dryWindow(contiguous)
    val closed = window?.takeIf { it.lastIndex < contiguous.lastIndex }
    val outlook = when {
      contiguous.all { it.state == NextHoursState.DRY } -> NextHoursOutlook.ALL_DRY
      contiguous.all { it.state == NextHoursState.WET } -> NextHoursOutlook.ALL_WET
      contiguous.first().state == NextHoursState.DRY && firstWet != null -> NextHoursOutlook.RAIN_LATER
      closed != null -> NextHoursOutlook.DRY_WINDOW
      window != null && contiguous.take(window.firstIndex).all { it.state == NextHoursState.WET } -> NextHoursOutlook.RAIN_UNTIL
      // Nessuna finestra asciutta ma un passo bagnato: il riassunto dice quando piove, non «incerto».
      firstWet == 0 -> NextHoursOutlook.RAIN_NOW
      firstWet != null -> NextHoursOutlook.RAIN_LATER
      else -> NextHoursOutlook.UNCERTAIN
    }
    return NextHoursTimeline(contiguous, window, outlook, firstWet)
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
   * La timeline con cio' che il brief vede qui: un quarto d'ora bagnato, o fonti che non vanno d'accordo, tolgono «asciutto»
   * dove le ore lo dicono. **Alzano soltanto**: un quarto d'ora a zero, spesso interpolato, non smentisce le ore di tutta l'app,
   * che portano gia' il radar. Cosi' «probabile» e il suo inizio sono gli stessi dappertutto, notifiche comprese.
   */
  fun near(brief: WeatherBrief?, now: Long, timeline: NextHoursTimeline): NextHoursTimeline {
    val doubtNow = brief?.precipitation?.state.let { it == PrecipitationState.WET || it == PrecipitationState.UNCERTAIN }
    val wet = timeline(brief, now).filter { it.period?.state == PrecipitationState.WET }.map { it.interval }
    val steps = timeline.steps.mapIndexed { i, step ->
      val rain = doubtNow && i in timeline.blocks.first() || i > 0 && wet.any { step.timestampMillis >= it.startMillis && step.timestampMillis < it.endMillis }
      if (step.state == NextHoursState.DRY && rain) step.copy(state = NextHoursState.UNCERTAIN, level = RainLevel.POSSIBLE) else step
    }
    return if (steps == timeline.steps) timeline else NextHoursTimelineModel.timeline(steps)
  }

  /** Il grafico da mostrare: null se il brief non ha una previsione (dati vecchi, o di un altro posto). */
  fun shown(brief: WeatherBrief?, now: Long, timeline: NextHoursTimeline?): NextHoursTimeline? =
    timeline?.takeIf { forecast(brief, now).kind != RainForecastKind.NONE }?.let { near(brief, now, it) }

  /**
   * Il brief col titolo del primo tratto di [near]: resta il suo finche' dicono lo stesso. Titolo, riepilogo, widget e Aria lo
   * leggono tutti da [WeatherBriefPresentation.headline]. Se il brief non sa niente bastano le ore per dire «prevista» o
   * «possibile», ma non «asciutto»: un dato che manca non lo diventa mai.
   *
   * Anche la condizione di adesso esce di qui, d'accordo col titolo ([conditionNow]) e una per tutti: [hours] sono le ore di
   * tutta l'app ([WeatherSnapshot.hoursAt]).
   */
  fun agreed(brief: WeatherBrief?, now: Long, timeline: NextHoursTimeline?, hours: List<FusedHour>): WeatherBrief? =
    titled(brief, now, timeline)?.let { agreed ->
      agreed.copy(current = agreed.current?.let { it.copy(kind = conditionNow(agreed, hours.hourContaining(now)?.kind, it.kind)) })
    }

  private fun titled(brief: WeatherBrief?, now: Long, timeline: NextHoursTimeline?): WeatherBrief? {
    if (brief == null || timeline == null) return brief
    val shown = near(brief, now, timeline).now
    val unknown = brief.precipitation.state == PrecipitationState.UNAVAILABLE && forecast(brief, now).kind == RainForecastKind.NONE
    if (unknown && shown == NextHoursState.DRY) return brief
    val own = WeatherBriefPresentation.headline(brief)
    val radarSees = brief.precipitation.evidence.any { it.type == WeatherEvidenceType.RADAR_ESTIMATE && it.precipitationState == PrecipitationState.WET }
    return brief.copy(rainNow = when (shown) {
      NextHoursState.WET -> own.takeIf { it.isWet } ?: if (radarSees) BriefRainHeadline.RADAR_WET else BriefRainHeadline.MODEL_WET
      NextHoursState.DRY -> own.takeIf { it.isDry } ?: BriefRainHeadline.MODEL_DRY
      NextHoursState.UNCERTAIN -> own.takeIf { it == BriefRainHeadline.CONFLICT } ?: BriefRainHeadline.POSSIBLE
    })
  }

  /**
   * La condizione di adesso, d'accordo col titolo di [agreed]: [current], il «tempo attuale» del fornitore, non sente ne' le ore
   * ne' il radar, e dove lo smentisce vale quella dell'ora, [hour]. [WeatherBrief.current] l'ha gia' giusta: la chiede chi un
   * tempo attuale non ce l'ha.
   */
  fun conditionNow(agreed: WeatherBrief?, hour: WeatherKind?, current: WeatherKind? = null): WeatherKind? {
    val title = WeatherBriefPresentation.headline(agreed)
    val kind = current ?: hour
    val rainy = kind?.isPrecipitation == true
    return when {
      title.isWet && !rainy -> hour?.takeIf { it.isPrecipitation } ?: WeatherKind.RAIN
      title.isDry && rainy -> hour?.takeUnless { it.isPrecipitation } ?: WeatherKind.CLOUDY
      else -> kind
    }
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
