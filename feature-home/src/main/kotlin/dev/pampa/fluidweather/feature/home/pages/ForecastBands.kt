package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.ui.graphics.Color
import dev.antigravity.fluidengine.ui.fluid.FluidChartBand
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.ui.TemperatureColors

/**
 * Ondata 2c-1 · FW-08 · La fascia P10–P90 di una variabile fusa, ora per ora, gia' nelle unita' dell'app: il bordo basso
 * e quello alto, un valore per casella del grafico. Un valore non finito (NaN) e' un'ora **senza** fascia: il grafico la
 * lascia vuota invece di inventarla.
 */
internal data class ForecastBand(val lower: List<Float>, val upper: List<Float>) {
  /** Quante ore hanno davvero la fascia. */
  val finiteCells: Int get() = lower.indices.count { lower[it].isFinite() && upper.getOrNull(it)?.isFinite() == true }
}

/**
 * Ondata 2c-1 · FW-08 · Le fasce P10–P90 dai dati che la fusione ha gia' salvato ([dev.pampa.fluidweather.core.model.FusedValue.band],
 * Ondata 2a), o derivate dai suoi contributi per le istantanee di prima ([dev.pampa.fluidweather.core.model.FusedValue.effectiveBand]).
 * Con una fonte sola non c'e' fascia: niente bande inventate. Pura.
 */
internal object ForecastBands {

  /** Sotto queste caselle con la fascia il grafico non la disegna: un trattino isolato non dice niente. */
  const val MIN_FINITE_CELLS: Int = 2

  /**
   * La fascia di [variable] su [hours], convertita con [convert] (dai °C ai °F, dai mm ai pollici). Null se meno di
   * [MIN_FINITE_CELLS] ore hanno una fascia vera.
   */
  fun of(hours: List<FusedHour>, variable: String, convert: (Double) -> Double = { it }): ForecastBand? {
    val lower = ArrayList<Float>(hours.size)
    val upper = ArrayList<Float>(hours.size)
    for (hour in hours) {
      val band = hour.values[variable]?.effectiveBand()
      val low = band?.p10?.let(convert)
      val high = band?.p90?.let(convert)
      if (low != null && high != null && low.isFinite() && high.isFinite()) {
        lower += low.toFloat()
        upper += high.toFloat()
      } else {
        lower += Float.NaN
        upper += Float.NaN
      }
    }
    return ForecastBand(lower, upper).takeIf { it.finiteCells >= MIN_FINITE_CELLS }
  }
}

/**
 * Il nastro colorato attorno a una linea: un tratto per ogni ora, alto quanto [band] (dove c'e') e mai meno di [least], la
 * parte dell'escursione che ci vuole a vederlo. [color] e' il colore del tratto che finisce alla casella data; null lo
 * salta. Sotto [floor] non scende: una grandezza che non va sotto lo zero non ci porta nemmeno l'asse. Pura.
 */
internal fun ribbon(
  points: List<Float?>,
  band: ForecastBand? = null,
  least: Float = 0.04f,
  floor: Float = Float.NEGATIVE_INFINITY,
  color: (Int) -> Color?,
): List<FluidChartBand> {
  val known = points.filterNotNull().ifEmpty { return emptyList() }
  val half = maxOf((known.max() - known.min()) * least, 0.3f)
  fun edge(side: List<Float>?, at: Int) = side?.getOrNull(at)?.takeIf { it.isFinite() }
  val lower = points.mapIndexed { at, value -> value?.let { minOf(it - half, edge(band?.lower, at) ?: it).coerceAtLeast(floor) } ?: Float.NaN }
  val upper = points.mapIndexed { at, value -> value?.let { maxOf(it + half, edge(band?.upper, at) ?: it) } ?: Float.NaN }
  return (1..points.lastIndex).mapNotNull { at ->
    fun hour(side: List<Float>) = side.mapIndexed { index, value -> if (index == at || index == at - 1) value else Float.NaN }
    color(at)?.let { FluidChartBand(hour(lower), hour(upper), color = it, alpha = 0.75f) }
  }
}

/** Il nastro della temperatura coi colori della scala dell'app. [celsius] sono le stesse ore di [points], che sta nell'unita' dell'app. */
internal fun temperatureRibbon(points: List<Float?>, celsius: List<Double?>, band: ForecastBand?): List<FluidChartBand> =
  ribbon(points, band) { at ->
    val from = celsius[at - 1]
    val to = celsius[at]
    if (from == null || to == null) null else TemperatureColors.at((from + to) / 2)
  }

/**
 * Ondata 2c-1 · L'accordo fra le fonti sulla temperatura delle prossime ore, per il chip sopra il grafico: «4 fonti
 * d'accordo» quando la fascia P10–P90 e' stretta, «±3°» quando si allarga.
 */
internal sealed interface SourceAgreement {
  /** Quante fonti indipendenti tipicamente compongono il valore fuso. */
  val sources: Int

  /** Le fonti dicono la stessa cosa, entro [SourceAgreementRule.AGREE_HALF_SPREAD_C]. */
  data class Agree(override val sources: Int) : SourceAgreement

  /** Le fonti si allontanano di [halfSpread] in piu' o in meno, nell'unita' di temperatura dell'app. */
  data class Spread(override val sources: Int, val halfSpread: Double) : SourceAgreement
}

/** Ondata 2c-1 · La regola del chip d'accordo, dai contributi della fusione. Pura. */
internal object SourceAgreementRule {

  /** Meta' della fascia P10–P90 sotto cui le fonti si dicono d'accordo: un grado. */
  const val AGREE_HALF_SPREAD_C: Double = 1.0

  /**
   * L'accordo sulla temperatura di [hours]: la mediana, ora per ora, delle fonti con un valore e della meta' della fascia
   * P10–P90. La mediana e non l'ora peggiore: un temporale fra sei ore non deve far dire che le fonti non sono d'accordo
   * su tutta la giornata. Null con meno di due fonti (una fonte sola non e' d'accordo con nessuno) o senza nessuna fascia.
   */
  fun temperature(hours: List<FusedHour>, unit: TemperatureUnit): SourceAgreement? {
    val perHour = hours.mapNotNull { hour ->
      val value = hour.values[FusionVariables.TEMPERATURE] ?: return@mapNotNull null
      val band = value.effectiveBand() ?: return@mapNotNull null
      val providers = value.contributions
        .filter { it.value.isFinite() && it.weight.isFinite() && it.weight > 0.0 }
        .map { it.providerId }
        .distinct()
        .size
      val sources = if (providers > 0) providers else band.sourceCount
      if (sources < 2) null else sources to band.spread / 2.0
    }
    if (perHour.isEmpty()) return null
    val sources = perHour.map { it.first }.sorted()[(perHour.size - 1) / 2]
    val halfSpread = median(perHour.map { it.second })
    return if (halfSpread <= AGREE_HALF_SPREAD_C) {
      SourceAgreement.Agree(sources)
    } else {
      SourceAgreement.Spread(sources, UnitMath.temperatureDelta(halfSpread, unit))
    }
  }

  /** L'accordo per il chip sopra un grafico: solo se la fascia [band] si disegna davvero. */
  fun forChart(hours: List<FusedHour>, unit: TemperatureUnit, band: ForecastBand?): SourceAgreement? =
    if (band == null || band.finiteCells < ForecastBands.MIN_FINITE_CELLS) null else temperature(hours, unit)

  private fun median(values: List<Double>): Double {
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
  }
}
