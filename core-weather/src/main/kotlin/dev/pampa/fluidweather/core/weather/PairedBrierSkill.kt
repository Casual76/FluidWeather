package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.nowcast.scoring.DayBlockBootstrap
import dev.pampa.fluidweather.nowcast.scoring.ProperScores
import dev.pampa.fluidweather.nowcast.truth.RainWindows
import kotlin.math.exp
import kotlin.math.pow

/**
 * Calcolo dei pesi dinamici per abilita' sulla probabilita' di pioggia (`PRECIP_PROBABILITY`)
 * tramite **Brier score appaiato** sui giri comuni (`(placeKey, roundId, window)`):
 *
 * Perche' appaiato e non Brier grezzo per singolo provider:
 * un provider interrogato solo in 20 giornate serene ottiene Brier ~0,02, mentre un provider
 * presente durante una settimana di temporali ottiene ~0,14. Confrontando invece ogni provider
 * contro la media dei pari **sugli stessi identici eventi**, l'effetto meteo si cancella e
 * emerge la sola abilita' relativa reale (`advantage = peerMeanBrier - providerBrier`).
 *
 * - Esclude sempre i giudici del [dev.pampa.fluidweather.nowcast.truth.TruthPanel]
 *   ([ProviderWindowPop.JUDGE_PROVIDER_IDS]), il barometro, le ombre e i riferimenti.
 * - Richiede almeno [minPairedCases] casi appaiati su almeno [minDays] giorni distinti per
 *   passare a [WeightSource.LEARNED]; sotto soglia sfuma in modo continuo verso [RegionalPriors].
 * - Limita il moltiplicatore di abilita' a `[MIN_MULTIPLIER, MAX_MULTIPLIER]` per evitare collassi.
 */
object PairedBrierSkill {

  const val WINDOW_DAYS: Int = 60
  const val WINDOW_MILLIS: Long = WINDOW_DAYS * 86_400_000L
  const val DEFAULT_MIN_PAIRED_CASES: Int = 20
  const val DEFAULT_MIN_DAYS: Int = 4
  const val DEFAULT_HALF_LIFE_DAYS: Double = 21.0
  private const val SHRINKAGE_PRIOR_DAYS: Double = 10.0
  private const val SKILL_SENSITIVITY_BETA: Double = 8.0
  private const val MIN_MULTIPLIER: Double = 0.4
  private const val MAX_MULTIPLIER: Double = 2.5

  private data class RoundKey(
    val placeKey: String,
    val roundId: Long,
    val window: String,
  )

  fun weights(
    verifications: List<RainEventVerification>,
    bucket: HorizonBucket,
    latitude: Double,
    longitude: Double,
    providerIds: List<String>,
    nowMillis: Long,
    minPairedCases: Int = DEFAULT_MIN_PAIRED_CASES,
    minDays: Int = DEFAULT_MIN_DAYS,
    halfLifeDays: Double = DEFAULT_HALF_LIFE_DAYS,
  ): Map<String, ProviderWeight> {
    val region = MacroRegion.of(latitude, longitude)
    val allowedWindows = windowsForBucket(bucket)
    val since = nowMillis - WINDOW_MILLIS
    val candidateSet = providerIds.toSet()

    // Solo provider concorrenti reali (mai giudici, meta-aggregatore best_match che in FR/UK/CA
    // coincide con un giudice TruthPanel, barometro, ombre o riferimenti).
    val eligible = verifications.filter { row ->
      val pid = row.prediction.providerId
      pid in candidateSet &&
        !ProviderRegistry.isMetaAggregator(pid) &&
        pid !in ProviderWindowPop.JUDGE_PROVIDER_IDS &&
        pid != RainBoardIds.BAROMETER &&
        pid !in RainBoardIds.SHADOWS &&
        pid !in RainBoardIds.REFERENCES &&
        row.prediction.window in allowedWindows &&
        row.prediction.issuedAtMillis >= since &&
        row.prediction.probability.isFinite()
    }

    // Raggruppa per giro comune: un giro e' appaiato solo se contiene >= 2 provider distinti.
    val pairedRounds = eligible
      .groupBy { RoundKey(it.prediction.placeKey, it.prediction.roundId, it.prediction.window) }
      .values
      .map { rows -> rows.distinctBy { it.prediction.providerId } }
      .filter { it.size >= 2 }

    val weightedAdvantageSum = mutableMapOf<String, Double>()
    val weightedBrierSum = mutableMapOf<String, Double>()
    val weightMassSum = mutableMapOf<String, Double>()
    val caseCounts = mutableMapOf<String, Int>()
    val daySets = mutableMapOf<String, MutableSet<Long>>()

    for (round in pairedRounds) {
      val briers = round.map { row ->
        row.prediction.providerId to ProperScores.brier(row.prediction.probability.coerceIn(0.0, 1.0), row.rained)
      }
      val roundMeanBrier = briers.sumOf { it.second } / briers.size
      for ((idx, row) in round.withIndex()) {
        val pid = row.prediction.providerId
        val ownBrier = briers[idx].second
        val ageDays = ((nowMillis - row.settledAtMillis).coerceAtLeast(0L)) / 86_400_000.0
        val decay = 0.5.pow(ageDays / halfLifeDays)
        val advantage = roundMeanBrier - ownBrier // > 0 se migliore della media dei pari sul giro
        weightedAdvantageSum[pid] = (weightedAdvantageSum[pid] ?: 0.0) + decay * advantage
        weightedBrierSum[pid] = (weightedBrierSum[pid] ?: 0.0) + decay * ownBrier
        weightMassSum[pid] = (weightMassSum[pid] ?: 0.0) + decay
        caseCounts[pid] = (caseCounts[pid] ?: 0) + 1
        daySets.getOrPut(pid) { mutableSetOf() } += DayBlockBootstrap.epochDayOf(row.prediction.issuedAtMillis)
      }
    }

    return providerIds.associateWith { pid ->
      val prior = RegionalPriors.prior(region, pid)
      val count = caseCounts[pid] ?: 0
      val days = daySets[pid]?.size ?: 0
      val mass = weightMassSum[pid] ?: 0.0
      if (count >= minPairedCases && days >= minDays && mass > 1.0) {
        val meanAdvantage = (weightedAdvantageSum[pid] ?: 0.0) / mass
        val meanBrier = (weightedBrierSum[pid] ?: 0.0) / mass
        // Shrinkage Bayesiano sulla numerosita' effettiva in giorni distinti (non sul numero di
        // righe sovrapposte/autocorrelate sullo stesso fronte) per evitare reazioni al rumore.
        val effectiveDays = days.toDouble()
        val shrunkAdvantage = meanAdvantage * (effectiveDays / (effectiveDays + SHRINKAGE_PRIOR_DAYS))
        val multiplier = exp(SKILL_SENSITIVITY_BETA * shrunkAdvantage).coerceIn(MIN_MULTIPLIER, MAX_MULTIPLIER)
        ProviderWeight(
          providerId = pid,
          weight = prior * multiplier,
          source = WeightSource.LEARNED,
          decayedMae = meanBrier,
          verificationCount = count,
        )
      } else {
        ProviderWeight(
          providerId = pid,
          weight = prior,
          source = WeightSource.PRIOR,
          decayedMae = Double.NaN,
          verificationCount = count,
        )
      }
    }
  }

  private fun windowsForBucket(bucket: HorizonBucket): Set<String> = when (bucket) {
    HorizonBucket.SHORT -> setOf(RainWindows.ZERO_ONE.label, RainWindows.ONE_THREE.label, RainWindows.THREE_SIX.label)
    // Le verifiche RainEvent coprono solo 0-6 h: per 6-24 h non usiamo finestre di breve termine.
    HorizonBucket.MEDIUM -> emptySet()
  }
}
