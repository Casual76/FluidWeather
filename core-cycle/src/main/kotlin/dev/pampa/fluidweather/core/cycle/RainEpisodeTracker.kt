package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import kotlin.math.roundToInt

/**
 * Esito puro della macchina a stati a isteresi per gli episodi di pioggia (Ondata 2b):
 * - **Ingresso episodio:** probabilita' fusa (radar + NWP, e il barometro se la alza: da solo non zittisce) >= [entryThresholdPercent]
 *   (70% di base, fino a 85% con feedback «Troppo frequente») oppure intensita' >= [RainLevels.SURE_MM],
 *   entro le prossime 2 ore: mai per una pioggia che il resto dell'app chiama «possibile».
 * - **Uscita episodio (isteresi):** probabilita' < [EXIT_PROBABILITY_PERCENT] (40%), accumulo
 *   < 0,1 mm/h e `!rainingNow` ininterrottamente per almeno [EXIT_MIN_CLEAR_MILLIS] (20 min) ->
 *   **auto-dismiss** (`shouldAutoDismiss = true`) senza oscillazioni 65% <-> 55%.
 *
 * Perche' il tempo e non il numero di letture: il ciclo gira dopo ogni passata del barometro (ogni
 * minuto in sorveglianza, ogni 5 in MASSIMA) e rilegge spesso lo stesso fotogramma radar e la
 * stessa istantanea in cache. Contare i giri ritirava l'avviso dopo due letture dello STESSO dato
 * a un minuto di distanza; una durata minima sotto soglia non dipende da quanto spesso si guarda.
 */
data class RainEpisodeEvaluation(
  val nextActive: Boolean,
  /** Da quando (UTC) le letture sono asciutte senza interruzioni; `null` se l'ultima non lo era. */
  val nextClearSinceMillis: Long?,
  val etaStartMillis: Long?,
  val etaEndMillis: Long?,
  val peakProbabilityPercent: Int,
  val shouldNotifyEpisodeOnset: Boolean,
  val shouldAutoDismiss: Boolean,
)

object RainEpisodeTracker {

  const val BASE_ENTRY_PROBABILITY_PERCENT: Double = 70.0
  const val BIAS_STEP_PERCENT: Double = 5.0
  const val MAX_ENTRY_PROBABILITY_PERCENT: Double = 85.0
  const val EXIT_PROBABILITY_PERCENT: Double = 40.0
  const val EXIT_AMOUNT_MM_H: Double = 0.1
  /** Quanto devono durare le letture asciutte prima di dichiarare finito l'episodio. */
  const val EXIT_MIN_CLEAR_MILLIS: Long = 20 * 60_000L
  const val EPISODE_HORIZON_MILLIS: Long = 2 * 3_600_000L

  fun entryThresholdPercent(tooFrequentBias: Int): Double =
    (BASE_ENTRY_PROBABILITY_PERCENT + tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS) * BIAS_STEP_PERCENT)
      .coerceAtMost(MAX_ENTRY_PROBABILITY_PERCENT)

  fun evaluate(
    nowMillis: Long,
    ledger: NotificationLedger,
    shortRangeSteps: List<ShortRangeRainStep>,
    fusedHours: List<FusedHour>,
    rainingNow: Boolean,
    tooFrequentBias: Int = 0,
  ): RainEpisodeEvaluation {
    val entryProb = entryThresholdPercent(tooFrequentBias)
    val horizonEnd = nowMillis + EPISODE_HORIZON_MILLIS

    // Unifica la vista a breve termine: se `ShortRangeRainFusion` ha passi (radar+barometro+NWP),
    // ha priorita' sui passi a 15-30 min; altrimenti usa le ore fuse.
    // Il passo in corso conta da adesso: i passi cominciano ai cinque minuti tondi.
    val candidates: List<Triple<Long, Double, Double>> = if (shortRangeSteps.isNotEmpty()) {
      shortRangeSteps
        .filter { it.timestampMillis in nowMillis - NextHoursTimelineModel.STEP_MINUTES * 60_000L + 1..horizonEnd }
        .map { Triple(maxOf(it.timestampMillis, nowMillis), maxOf(it.probabilityPercent, it.percentWithoutBarometer), it.rateMmPerHour?.takeIf { r -> r.isFinite() } ?: 0.0) }
    } else {
      fusedHours.overlapping(nowMillis, horizonEnd)
        .mapNotNull { h ->
          val pop = h.values[FusionVariables.PRECIP_PROBABILITY]?.value?.takeIf { it.isFinite() }
          val mm = h.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() }
          if (pop == null && mm == null) null else Triple(h.timestampMillis, pop ?: 0.0, mm ?: 0.0)
        }
    }

    if (candidates.isEmpty() && !rainingNow) {
      // Nessun dato affidabile: non inventa ne' un ingresso ne' una falsa fine episodio.
      return RainEpisodeEvaluation(
        nextActive = ledger.rainEpisodeActive,
        nextClearSinceMillis = ledger.rainEpisodeClearSinceMillis,
        etaStartMillis = ledger.rainEpisodeEtaMillis,
        etaEndMillis = null,
        peakProbabilityPercent = 0,
        shouldNotifyEpisodeOnset = false,
        shouldAutoDismiss = false,
      )
    }

    val peakProb = candidates.maxOfOrNull { it.second } ?: 0.0
    val peakMm = candidates.maxOfOrNull { it.third } ?: 0.0
    val wetCandidates = candidates.filter { (_, pop, mm) -> pop >= entryProb || mm >= RainLevels.SURE_MM }
    val etaStart = wetCandidates.minOfOrNull { it.first }
    val etaEnd = if (wetCandidates.isNotEmpty()) {
      val lastWet = wetCandidates.maxOf { it.first }
      candidates.firstOrNull { it.first > lastWet && it.second < EXIT_PROBABILITY_PERCENT && it.third < EXIT_AMOUNT_MM_H }?.first
    } else {
      null
    }

    val triggersEntry = !rainingNow && (peakProb >= entryProb || peakMm >= RainLevels.SURE_MM)
    val isClearReading = !rainingNow && peakProb < EXIT_PROBABILITY_PERCENT && peakMm < EXIT_AMOUNT_MM_H

    return if (!ledger.rainEpisodeActive) {
      if (triggersEntry) {
        RainEpisodeEvaluation(
          nextActive = true,
          nextClearSinceMillis = null,
          etaStartMillis = etaStart ?: nowMillis,
          etaEndMillis = etaEnd,
          peakProbabilityPercent = peakProb.roundToInt().coerceIn(0, 100),
          shouldNotifyEpisodeOnset = true,
          shouldAutoDismiss = false,
        )
      } else {
        RainEpisodeEvaluation(
          nextActive = false,
          nextClearSinceMillis = null,
          etaStartMillis = null,
          etaEndMillis = null,
          peakProbabilityPercent = peakProb.roundToInt().coerceIn(0, 100),
          shouldNotifyEpisodeOnset = false,
          shouldAutoDismiss = false,
        )
      }
    } else {
      if (isClearReading) {
        // La prima lettura asciutta fa partire l'orologio; un orologio tornato indietro lo riavvia.
        val since = ledger.rainEpisodeClearSinceMillis?.takeIf { it <= nowMillis } ?: nowMillis
        if (nowMillis - since >= EXIT_MIN_CLEAR_MILLIS) {
          RainEpisodeEvaluation(
            nextActive = false,
            nextClearSinceMillis = null,
            etaStartMillis = null,
            etaEndMillis = null,
            peakProbabilityPercent = peakProb.roundToInt().coerceIn(0, 100),
            shouldNotifyEpisodeOnset = false,
            shouldAutoDismiss = true,
          )
        } else {
          RainEpisodeEvaluation(
            nextActive = true,
            nextClearSinceMillis = since,
            etaStartMillis = ledger.rainEpisodeEtaMillis,
            etaEndMillis = etaEnd,
            peakProbabilityPercent = peakProb.roundToInt().coerceIn(0, 100),
            shouldNotifyEpisodeOnset = false,
            shouldAutoDismiss = false,
          )
        }
      } else {
        // Ancora umido o nell'isteresi [40%..70%): l'orologio d'uscita riparte da zero, nessuna ripetizione.
        RainEpisodeEvaluation(
          nextActive = true,
          nextClearSinceMillis = null,
          etaStartMillis = etaStart ?: ledger.rainEpisodeEtaMillis,
          etaEndMillis = etaEnd,
          peakProbabilityPercent = peakProb.roundToInt().coerceIn(0, 100),
          shouldNotifyEpisodeOnset = false,
          shouldAutoDismiss = false,
        )
      }
    }
  }
}
