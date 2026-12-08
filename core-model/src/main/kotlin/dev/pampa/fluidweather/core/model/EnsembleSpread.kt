package dev.pampa.fluidweather.core.model

/**
 * Banda probabilistica P10 / P50 / P90 (ensemble multi-modello o membri ensemble NWP):
 * - [p10]: decimo percentile (scenario basso / prudente);
 * - [p50]: mediana ponderata;
 * - [p90]: novantesimo percentile (scenario alto / coda);
 * - [spread]: ampiezza `p90 - p10` (incertezza inter-decile);
 * - [sourceCount]: numero di fonti o membri indipendenti che compongono la banda.
 */
data class QuantileBand(
  val p10: Double,
  val p50: Double,
  val p90: Double,
  val sourceCount: Int,
) {
  val spread: Double get() = (p90 - p10).coerceAtLeast(0.0)

  init {
    require(p10.isFinite() && p50.isFinite() && p90.isFinite()) { "QuantileBand richiede valori finiti" }
    require(p10 <= p50 + 1e-9 && p50 <= p90 + 1e-9) { "QuantileBand richiede p10 <= p50 <= p90" }
    require(sourceCount >= 1) { "QuantileBand richiede almeno 1 fonte" }
  }
}

/**
 * Calcolo puro e deterministico dei quantili ponderati (P10 / P50 / P90) a partire dalle opinioni
 * multi-modello ([Contribution]) o dai membri di un ensemble (peso uniforme).
 *
 * Usa interpolazione lineare a tratti sui punti medi di massa cumulata (equivalente ponderato di
 * Hyndman-Fan tipo 5), così anche con 3-6 modelli la banda riflette sia i pesi sia l'accordo reale
 * senza collassare a scalini discontinui.
 */
object WeightedQuantiles {

  fun fromContributions(contributions: List<Contribution>): QuantileBand? {
    val valid = contributions.filter { it.value.isFinite() && it.weight.isFinite() && it.weight > 0.0 }
    if (valid.size < 2) return null
    val pairs = valid.map { it.value to it.weight }
    return compute(pairs)
  }

  fun fromMembers(values: List<Double>): QuantileBand? {
    val valid = values.filter { it.isFinite() }
    if (valid.size < 2) return null
    return compute(valid.map { it to 1.0 })
  }

  fun compute(weightedValues: List<Pair<Double, Double>>): QuantileBand? {
    val sorted = weightedValues
      .filter { (v, w) -> v.isFinite() && w.isFinite() && w > 0.0 }
      .sortedBy { it.first }
    if (sorted.size < 2) return null
    val totalWeight = sorted.sumOf { it.second }
    if (!totalWeight.isFinite() || totalWeight <= 0.0) return null

    // Somma i pesi dei valori identici (invarianza di misura: 2x0.25 su 10° equivale a 6x0.0833 su 10°),
    // preservando `sorted.size` come numero reale di fonti/membri in `sourceCount`.
    val collapsedValues = ArrayList<Double>(sorted.size)
    val collapsedWeights = ArrayList<Double>(sorted.size)
    for ((v, w) in sorted) {
      if (collapsedValues.isNotEmpty() && collapsedValues.last() == v) {
        collapsedWeights[collapsedWeights.lastIndex] = collapsedWeights.last() + w
      } else {
        collapsedValues += v
        collapsedWeights += w
      }
    }
    if (collapsedValues.size == 1) {
      val only = collapsedValues.first()
      return QuantileBand(p10 = only, p50 = only, p90 = only, sourceCount = sorted.size)
    }

    val cdf = DoubleArray(collapsedValues.size)
    var cumulative = 0.0
    for (i in collapsedValues.indices) {
      val w = collapsedWeights[i] / totalWeight
      cdf[i] = cumulative + w * 0.5
      cumulative += w
    }

    fun quantile(tau: Double): Double {
      if (tau <= cdf.first()) return collapsedValues.first()
      if (tau >= cdf.last()) return collapsedValues.last()
      for (i in 0 until collapsedValues.size - 1) {
        val c0 = cdf[i]
        val c1 = cdf[i + 1]
        if (tau in c0..c1) {
          val span = c1 - c0
          if (span <= 0.0) return collapsedValues[i]
          val frac = (tau - c0) / span
          return collapsedValues[i] + frac * (collapsedValues[i + 1] - collapsedValues[i])
        }
      }
      return collapsedValues.last()
    }

    val p10 = quantile(0.10)
    val p50 = quantile(0.50).coerceAtLeast(p10)
    val p90 = quantile(0.90).coerceAtLeast(p50)
    return QuantileBand(p10 = p10, p50 = p50, p90 = p90, sourceCount = sorted.size)
  }
}
