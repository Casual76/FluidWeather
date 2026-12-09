package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.weather.ShortRangeRainFusion
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict

/** Ondata 2c-1 · Com'e' un passo da 5 minuti della timeline «prossime 2 ore». */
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

/** Ondata 2c-1 · La finestra asciutta: dal passo [firstIndex] al passo [lastIndex] compresi. */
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
}

/**
 * Ondata 2c-1 · La timeline 2.0 della «prossima ora»: i passi da 5 minuti di [ShortRangeRainFusion] (radar, barometro e
 * modelli) sulle prossime due ore, con la finestra asciutta e il riassunto. Pura: niente orologio globale, niente rete.
 */
internal object NextHoursTimelineModel {

  const val STEP_MINUTES: Int = 5
  const val HORIZON_MINUTES: Int = 120

  /** Da qui in su la pioggia e' probabile. */
  const val WET_PERCENT: Double = 50.0

  /** Sotto questa soglia il passo e' asciutto; fra le due e' incerto. */
  const val DRY_PERCENT: Double = 30.0

  /** Una finestra asciutta piu' corta non basta per uscire: non si evidenzia. */
  const val MIN_DRY_WINDOW_MINUTES: Int = 20

  fun state(probabilityPercent: Double): NextHoursState = when {
    probabilityPercent >= WET_PERCENT -> NextHoursState.WET
    probabilityPercent < DRY_PERCENT -> NextHoursState.DRY
    else -> NextHoursState.UNCERTAIN
  }

  /**
   * I passi a breve scadenza per la home: 5 minuti, 2 ore. [fusedHours] sono gia' le ore buone per decidere (le ore di un
   * giro troppo vecchio non entrano), [radar] la lettura in cache, [verdict] il verdetto del barometro di qui.
   */
  fun fuse(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    radar: RadarReading?,
    verdict: NowcastVerdict?,
    barometerHistoryHours: Double,
  ): List<ShortRangeRainStep> = ShortRangeRainFusion.fuse(
    nowMillis = nowMillis,
    fusedHours = fusedHours,
    radar = radar,
    verdict = verdict,
    barometerHistoryHours = barometerHistoryHours,
    stepMinutes = STEP_MINUTES,
    horizonMinutes = HORIZON_MINUTES,
  )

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
      contiguous += NextHoursStep(
        timestampMillis = step.timestampMillis,
        leadMinutes = step.leadMinutes,
        probabilityPercent = probability,
        rateMmPerHour = step.rateMmPerHour?.takeIf { it.isFinite() && it >= 0.0 },
        state = state(probability),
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
        return NextHoursWindow(i, j, steps[i].timestampMillis, steps[j].timestampMillis)
      }
      i = j + 1
    }
    return null
  }

  /** Vero se passando da [from] a [to] il dito entra o esce dalla finestra asciutta: li' l'aptica segna la soglia. */
  fun crossesWindowEdge(from: Int, to: Int, window: NextHoursWindow?): Boolean =
    window != null && (from in window) != (to in window)
}
