package dev.pampa.fluidweather.core.model

import java.util.TreeMap

/**
 * La pressione al livello del mare secondo la previsione, ora per ora, dove il telefono e' stato. Il barometro da solo non
 * distingue una salita da un temporale: mentre ci si sposta, il tempo lo dicono i fornitori.
 */
data class ForecastPressure(
  /** Le ore dall'epoca e il loro valore. */
  val hours: TreeMap<Long, Double> = TreeMap(),
  val takenAtMillis: Long = 0L,
) {

  /**
   * Fra due ore note in linea retta. Fuori vale la piu' vicina: chi e' senza rete da giorni, in un posto di cui non si sa la
   * quota, ha almeno l'ultimo valore al mare. Null solo se una previsione non c'e' mai stata.
   */
  fun at(timestampMillis: Long): Double? {
    val hour = Math.floorDiv(timestampMillis, HOUR_MILLIS)
    val from = hours.floorEntry(hour)
    val to = hours.higherEntry(hour)
    if (from == null || to == null) return (from ?: to)?.value
    return from.value + (to.value - from.value) * (timestampMillis - from.key * HOUR_MILLIS) / ((to.key - from.key) * HOUR_MILLIS)
  }

  /** Con una previsione piu' nuova: le ore gia' passate restano quelle del posto dove si era. */
  fun updated(bundle: ForecastBundle): ForecastPressure {
    if (bundle.fetchedAtMillis == takenAtMillis) return this
    val fresh = bundle.hourly.mapNotNull { point -> point.pressureMslHpa?.takeIf { it.isFinite() }?.let { point.timestampMillis / HOUR_MILLIS to it } }
    if (fresh.isEmpty()) return this
    val now = bundle.fetchedAtMillis / HOUR_MILLIS
    // Una «presa domani» e' di quando l'orologio era avanti: non vale piu'.
    val before = if (takenAtMillis < bundle.fetchedAtMillis) hours.headMap(takenAtMillis / HOUR_MILLIS + 1) else emptyMap()
    val merged = (fresh.toMap() + before).filterKeys { it in now - PAST_HOURS..now + AHEAD_HOURS }
    return ForecastPressure(TreeMap(merged), bundle.fetchedAtMillis)
  }

  companion object {
    private const val HOUR_MILLIS = 3_600_000L

    /** Il grafico piu' lungo guarda sette giorni. */
    private const val PAST_HOURS = 7 * 24L

    /** Senza rete per due giorni la previsione sa ancora qualcosa. */
    private const val AHEAD_HOURS = 48L
  }
}
