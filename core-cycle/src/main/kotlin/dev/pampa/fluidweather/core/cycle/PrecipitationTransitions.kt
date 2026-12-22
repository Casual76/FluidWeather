package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.model.rainStart

enum class TransitionKind { ONSET, END }

/** Un cambio di stato imminente: quando (l'ora fusa in cui avviene) e di che precipitazione. */
data class PrecipitationTransition(
  val kind: TransitionKind,
  val atMillis: Long,
  val weatherKind: WeatherKind?,
)

/**
 * "Inizio/fine precipitazione" letto dalle ore di tutta l'app, con le loro soglie ([RainLevels]): la pioggia comincia all'ora
 * in cui diventa probabile e finisce solo quando si arriva all'asciutto davvero. Una pioggia «possibile» non e' ne' un inizio
 * ne' una fine, e un buco nei dati non genera falsi avvisi "ha smesso di piovere".
 */
object PrecipitationTransitions {

  /** Quanto avanti si guarda: un'ora e un quarto, l'ora prossima piu' il margine dell'ora in corso. */
  const val LEAD_MILLIS: Long = 75 * 60_000L

  /**
   * Il prossimo cambio. [rainOpenAtMillis] e' la memoria della pioggia non ancora detta finita
   * ([dev.pampa.fluidweather.core.model.NotificationLedger.rainOpenAtMillis]): la pioggia vera sfuma passando ore da
   * «possibile», e senza ricordarla l'asciutto che arriva dopo non sarebbe la fine di niente.
   */
  fun next(
    hours: List<FusedHour>,
    nowMillis: Long,
    rainOpenAtMillis: Long? = null,
    lastCycleAtMillis: Long? = null,
  ): PrecipitationTransition? {
    val sorted = hours.sortedBy { it.timestampMillis }
    val current = sorted.hourContaining(nowMillis) ?: return null
    val upcoming = sorted.filter { it.timestampMillis > current.timestampMillis && it.timestampMillis - nowMillis <= LEAD_MILLIS }
    val open = rainOpenAtMillis != null
    if (current.rainLevel == RainLevel.LIKELY || open && current.rainLevel == RainLevel.POSSIBLE) {
      upcoming.firstOrNull { it.rainLevel == RainLevel.DRY }?.let { dry ->
        val rain = sorted.lastOrNull { it.timestampMillis < dry.timestampMillis && it.rainLevel == RainLevel.LIKELY } ?: current
        return PrecipitationTransition(TransitionKind.END, dry.timestampMillis, rain.kind)
      }
    }
    if (open && current.rainLevel == RainLevel.DRY) {
      // Al giro prima pioveva ancora e adesso l'ora e' asciutta: ha smesso prima del previsto. Dopo un buco nei giri no, chissa' quando.
      val following = lastCycleAtMillis != null && nowMillis - lastCycleAtMillis in 0..LEAD_MILLIS
      if (following) return PrecipitationTransition(TransitionKind.END, nowMillis, null)
    }
    if (current.rainLevel == RainLevel.LIKELY || current.rainLevel == RainLevel.UNKNOWN) return null
    val start = upcoming.firstOrNull { it.rainLevel == RainLevel.LIKELY } ?: return null
    // Dove la correzione di radar e barometro si attenua non comincia niente.
    if (sorted.rainStart(start) != start.timestampMillis) return null
    return PrecipitationTransition(TransitionKind.ONSET, start.timestampMillis, start.kind)
  }
}
