package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourAround
import kotlin.math.abs

enum class TransitionKind { ONSET, END }

/** Stato precipitazione di un'ora fusa: i dati mancanti sono [UNKNOWN], mai [DRY]. */
enum class Wetness { WET, DRY, UNKNOWN }

/** Un cambio di stato imminente: quando (l'ora fusa in cui avviene) e di che precipitazione. */
data class PrecipitationTransition(
  val kind: TransitionKind,
  val atMillis: Long,
  val weatherKind: WeatherKind?,
)

/**
 * "Inizio/fine precipitazione" letto dalle ore fuse: un'ora e' BAGNATA se la probabilita' e'
 * alta o se c'e' accumulo previsto, ASCIUTTA solo se almeno uno dei due valori e' presente e sotto
 * soglia, e [Wetness.UNKNOWN] quando mancano entrambi (mai interpretata come asciutta, cosi' un
 * buco nei dati non genera falsi avvisi "ha smesso di piovere").
 */
object PrecipitationTransitions {

  /** Sopra questa probabilita' l'ora conta come pioggia anche senza accumulo dichiarato. */
  const val WET_PROBABILITY_PERCENT: Double = 60.0

  /** Sotto 0,2 mm/h e' umidita', non pioggia: e' la soglia "misurabile" dei pluviometri. */
  const val WET_AMOUNT_MM: Double = 0.2

  /** Quanto avanti si guarda: un'ora e un quarto, l'ora prossima piu' il margine dell'ora in corso. */
  const val LEAD_MILLIS: Long = 75 * 60_000L

  fun wetnessOf(hour: FusedHour): Wetness {
    val probability = hour.values[FusionVariables.PRECIP_PROBABILITY]?.value?.takeIf { it.isFinite() }
    val amount = hour.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() }
    if (probability == null && amount == null) return Wetness.UNKNOWN
    val wet = (probability != null && probability >= WET_PROBABILITY_PERCENT) ||
      (amount != null && amount >= WET_AMOUNT_MM)
    return if (wet) Wetness.WET else Wetness.DRY
  }

  fun isWet(hour: FusedHour): Boolean = wetnessOf(hour) == Wetness.WET

  fun next(hours: List<FusedHour>, nowMillis: Long): PrecipitationTransition? {
    val sorted = hours.sortedBy { it.timestampMillis }
    val current = sorted.firstOrNull { it.timestampMillis <= nowMillis && nowMillis - it.timestampMillis < HOUR_MILLIS }
      ?: sorted.hourAround(nowMillis)
      ?: return null
    val currentState = wetnessOf(current)
    if (currentState == Wetness.UNKNOWN) return null
    val currentlyWet = currentState == Wetness.WET
    val upcoming = sorted.filter { it.timestampMillis > current.timestampMillis && it.timestampMillis - nowMillis <= LEAD_MILLIS }
    val turn = upcoming.firstOrNull {
      val state = wetnessOf(it)
      state != Wetness.UNKNOWN && state != currentState
    } ?: return null
    return PrecipitationTransition(
      kind = if (currentlyWet) TransitionKind.END else TransitionKind.ONSET,
      atMillis = turn.timestampMillis,
      weatherKind = if (currentlyWet) current.kind else turn.kind,
    )
  }

  private const val HOUR_MILLIS = 3_600_000L
}
