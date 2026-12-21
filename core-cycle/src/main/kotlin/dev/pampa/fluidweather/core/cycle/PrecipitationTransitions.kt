package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel

enum class TransitionKind { ONSET, END }

/** Un cambio di stato imminente: quando (l'ora fusa in cui avviene) e di che precipitazione. */
data class PrecipitationTransition(
  val kind: TransitionKind,
  val atMillis: Long,
  val weatherKind: WeatherKind?,
)

/**
 * "Inizio/fine precipitazione" letto dalle ore fuse, con le soglie di tutta l'app ([RainLevels]): la pioggia comincia
 * all'ora in cui diventa probabile e finisce solo quando l'ora dopo e' asciutta davvero. Una pioggia «possibile» non e'
 * ne' un inizio ne' una fine, e un buco nei dati non genera falsi avvisi "ha smesso di piovere".
 */
object PrecipitationTransitions {

  /** Quanto avanti si guarda: un'ora e un quarto, l'ora prossima piu' il margine dell'ora in corso. */
  const val LEAD_MILLIS: Long = 75 * 60_000L

  fun next(hours: List<FusedHour>, nowMillis: Long): PrecipitationTransition? {
    val sorted = hours.sortedBy { it.timestampMillis }
    val current = sorted.hourContaining(nowMillis) ?: return null
    if (current.rainLevel == RainLevel.UNKNOWN) return null
    val currentlyWet = current.rainLevel == RainLevel.LIKELY
    val upcoming = sorted.filter { it.timestampMillis > current.timestampMillis && it.timestampMillis - nowMillis <= LEAD_MILLIS }
    val turn = upcoming.firstOrNull { it.rainLevel == (if (currentlyWet) RainLevel.DRY else RainLevel.LIKELY) } ?: return null
    return PrecipitationTransition(
      kind = if (currentlyWet) TransitionKind.END else TransitionKind.ONSET,
      atMillis = turn.timestampMillis,
      weatherKind = if (currentlyWet) current.kind else turn.kind,
    )
  }
}
