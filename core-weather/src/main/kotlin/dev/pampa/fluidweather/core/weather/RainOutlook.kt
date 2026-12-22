package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FUSED_HOUR_MILLIS
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.model.rainLevel

/** Un tratto delle prossime ore in cui della pioggia si dice una cosa sola. */
data class RainStretch(
  val startMillis: Long,
  val endMillis: Long,
  val level: RainLevel,
  /** Il livello di modelli e radar da soli. */
  val levelWithoutBarometer: RainLevel = level,
  val percent: Double? = null,
  val kind: WeatherKind? = null,
  val mm: Double? = null,
) {
  /** Probabile per i millimetri ([RainLevels.likelyByAmount]): il barometro qui non arriva. */
  val sure: Boolean get() = level == RainLevel.LIKELY && RainLevels.likelyByAmount(percent, mm)

  val strong: Boolean get() = level == RainLevel.LIKELY && (mm ?: 0.0) >= RainLevels.STRONG_MM
}

/**
 * **La pioggia delle prossime sei ore, una risposta sola**: com'e' adesso, da quando comincia, quando si arriva
 * all'asciutto. Titolo, frase e chip della Home, widget e notifiche leggono questa: non possono dire due livelli, ne' due ore.
 */
data class RainOutlook(val nowMillis: Long, val stretches: List<RainStretch>) {

  /** Com'e' adesso; [RainLevel.UNKNOWN] se non si sa. */
  val now: RainLevel get() = stretches.firstOrNull()?.takeIf { it.startMillis <= nowMillis }?.level ?: RainLevel.UNKNOWN

  /**
   * Dove la pioggia diventa probabile, o il tratto di adesso se lo e' gia'. Null se non c'e' o non si sa da quando: dove il
   * barometro si attenua la **percentuale** torna a dire «probabile», ma li' non comincia niente, e quel punto si sposta con
   * l'orologio. Dove lo dicono i millimetri l'inizio e' vero, qualunque cosa pensi il barometro dell'ora prima.
   */
  val likely: RainStretch?
    get() {
      val i = stretches.indexOfFirst { it.level == RainLevel.LIKELY }
      val first = stretches.getOrNull(i) ?: return null
      val fading = i > 0 && stretches[i - 1].let { it.levelWithoutBarometer == RainLevel.LIKELY && it.endMillis == first.startMillis }
      if (!fading || first.sure) return first
      // Piu' in la' di cosi' «ombrello dalle 19» nasconderebbe le ore probabili di mezzo.
      return stretches.firstOrNull { it.sure && it.startMillis <= nowMillis + SURE_MILLIS }
    }

  /**
   * L'inizio per chi **avvisa**: il barometro da solo non fa tacere un avviso, il radar si' (deciso il 22/12/2026).
   * Se il suo livello non e' [RainLevel.LIKELY] sullo schermo c'e' scritto «possibile», e cosi' lo dice anche l'avviso.
   */
  val onset: RainStretch? get() = stretches.firstOrNull { it.level == RainLevel.LIKELY || it.levelWithoutBarometer == RainLevel.LIKELY }

  /** Di quale pioggia si avvisa: [onset], ma se entro due ore piove di sicuro quella che lo schermo chiama probabile, non la «possibile» di prima. */
  val arriving: RainStretch? get() = if (stretches.any { it.sure && it.startMillis <= nowMillis + SURE_MILLIS }) likely else onset

  /** Il primo asciutto che deve ancora arrivare. */
  val nextDry: RainStretch? get() = stretches.firstOrNull { it.level == RainLevel.DRY && it.startMillis > nowMillis }

  companion object {
    const val HORIZON_MILLIS: Long = 6 * FUSED_HOUR_MILLIS
    private const val SURE_MILLIS: Long = 2 * FUSED_HOUR_MILLIS

    /** Le prossime due ore a passi ([near]) fin dove arrivano, poi le ore, che hanno gli stessi numeri. */
    fun of(near: NextHoursTimeline?, hours: List<FusedHour>, nowMillis: Long): RainOutlook {
      val sorted = hours.sortedBy { it.timestampMillis }
      val first = near?.let { stretches(it.steps) }.orEmpty().filter { it.endMillis > it.startMillis }.map { it.copy(kind = sorted.hourContaining(it.startMillis)?.kind) }
      // Come il grafico: si parte dai cinque minuti tondi, non dalle 14:22.
      val from = first.lastOrNull()?.endMillis ?: NextHoursTimelineModel.stepStart(nowMillis)
      return RainOutlook(nowMillis, first + sorted.overlapping(from, nowMillis + HORIZON_MILLIS).map {
        val percent = it.values[FusionVariables.PRECIP_PROBABILITY]?.value?.takeIf(Double::isFinite)
        RainStretch(maxOf(it.timestampMillis, from), it.timestampMillis + FUSED_HOUR_MILLIS, it.rainLevel, it.levelWithoutBarometer ?: it.rainLevel,
          percent, it.kind, it.values[FusionVariables.PRECIPITATION]?.value)
      })
    }

    internal fun stretches(steps: List<NextHoursStep>): List<RainStretch> = NextHoursTimelineModel.blocks(steps).map { block ->
      val step = steps[block.first]
      RainStretch(step.timestampMillis, steps[(block.last + 1).coerceAtMost(steps.lastIndex)].timestampMillis, step.level,
        step.levelWithoutBarometer, step.probabilityPercent.takeIf { step.hasProbability }, mm = step.rateMmPerHour)
    }
  }
}
