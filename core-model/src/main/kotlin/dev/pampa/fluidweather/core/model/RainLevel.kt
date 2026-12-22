package dev.pampa.fluidweather.core.model

/** Che cosa si puo' dire della pioggia di un'ora. [UNKNOWN] quando mancano i dati: mai [DRY]. */
enum class RainLevel { DRY, POSSIBLE, LIKELY, UNKNOWN }

/**
 * Le soglie della pioggia, uguali per Home, pagine, widget, orologio, notifiche e Aria: la stessa ora non puo' essere
 * «asciutta» in un punto e «pioggia» in un altro.
 *
 * La percentuale e' quella che si legge, quindi comanda lei: sotto il 25% asciutto, dal 60% pioggia, in mezzo
 * «possibile». I millimetri (media dei modelli) contano da soli solo se la pioggia e' vera, o se la percentuale manca.
 */
object RainLevels {
  const val POSSIBLE_PERCENT: Double = 25.0
  const val LIKELY_PERCENT: Double = 60.0

  /** Il minimo che un pluviometro misura: da qui un'ora non e' piu' asciutta. */
  const val MEASURABLE_MM: Double = 0.2

  /** Mezzo millimetro in media fra i modelli: piove per quasi tutti, anche se la percentuale e' piu' prudente. */
  const val SURE_MM: Double = 0.5

  fun of(probabilityPercent: Double?, mm: Double?, kind: WeatherKind? = null): RainLevel {
    val probability = probabilityPercent?.takeIf { it.isFinite() }
    val amount = mm?.takeIf { it.isFinite() }
    if (probability == null && amount == null) return RainLevel.UNKNOWN
    val sureMm = if (probability == null) MEASURABLE_MM else SURE_MM
    return when {
      (probability ?: 0.0) >= LIKELY_PERCENT || (amount ?: 0.0) >= sureMm -> RainLevel.LIKELY
      (probability ?: 0.0) >= POSSIBLE_PERCENT || (amount ?: 0.0) >= MEASURABLE_MM -> RainLevel.POSSIBLE
      // Se accanto c'e' l'icona della pioggia, «asciutto» la contraddirebbe.
      kind?.isPrecipitation == true -> RainLevel.POSSIBLE
      else -> RainLevel.DRY
    }
  }
}

val FusedHour.rainLevel: RainLevel
  get() = RainLevels.of(
    values[FusionVariables.PRECIP_PROBABILITY]?.value,
    values[FusionVariables.PRECIPITATION]?.value,
    kind,
  )

/**
 * Da quando piove, per l'ora [likely] in cui la pioggia e' probabile: l'inizio di tutto il tratto, anche se e' gia' passato.
 * Null se non si sa.
 *
 * Radar e barometro abbassano la percentuale solo per qualche ora. Dove la correzione si attenua i modelli tornano a dire
 * «probabile», ma li' non comincia niente: quel punto si sposta con l'orologio. L'inizio e' quello dei modelli, piu'
 * indietro; e se per i modelli piove gia' e i sensori dicono di no, un inizio non c'e'.
 */
fun List<FusedHour>.rainStart(likely: FusedHour): Long? {
  fun FusedHour.lowered() = modelRainLevel == RainLevel.LIKELY && rainLevel != RainLevel.LIKELY
  var start = likely
  var before = hourContaining(start.timestampMillis - 1)
  while (before != null && (before.rainLevel == RainLevel.LIKELY || before.lowered() && before.rainLevel != RainLevel.DRY)) {
    start = before
    before = hourContaining(start.timestampMillis - 1)
  }
  return start.timestampMillis.takeUnless { start.lowered() && before?.lowered() == true }
}
