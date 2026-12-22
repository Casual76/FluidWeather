package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.RainOutlook

enum class TransitionKind { ONSET, END }

/** Un cambio di stato imminente: quando e di che precipitazione. */
data class PrecipitationTransition(
  val kind: TransitionKind,
  val atMillis: Long,
  val weatherKind: WeatherKind?,
)

/**
 * "Inizio/fine precipitazione" letto dalla risposta di tutta l'app ([RainOutlook]): la pioggia comincia dove diventa
 * probabile e finisce solo quando si arriva all'asciutto davvero. Una pioggia «possibile» non e' ne' un inizio ne' una fine,
 * e un buco nei dati non genera falsi avvisi "ha smesso di piovere".
 */
object PrecipitationTransitions {

  /** Quanto avanti si guarda: un'ora e un quarto, l'ora prossima piu' il margine dell'ora in corso. */
  const val LEAD_MILLIS: Long = 75 * 60_000L

  /**
   * Il prossimo cambio. [rainOpen] e' la memoria della pioggia non ancora finita
   * ([dev.pampa.fluidweather.core.model.NotificationLedger.rainOpenAtMillis]): la pioggia vera sfuma passando ore da
   * «possibile», e senza ricordarla l'asciutto che arriva dopo non sarebbe la fine di niente. [lookedAtMillis] e' l'ultimo
   * giro che l'ha guardata.
   */
  fun next(outlook: RainOutlook, rainOpen: Boolean = false, lookedAtMillis: Long? = null): PrecipitationTransition? {
    val now = outlook.nowMillis
    fun soon(atMillis: Long) = atMillis > now && atMillis - now <= LEAD_MILLIS
    if (outlook.now == RainLevel.LIKELY || rainOpen && outlook.now == RainLevel.POSSIBLE) {
      outlook.nextDry?.takeIf { soon(it.startMillis) }?.let { dry ->
        return PrecipitationTransition(TransitionKind.END, dry.startMillis, endingKind(outlook, dry.startMillis))
      }
    }
    if (rainOpen && outlook.now == RainLevel.DRY) {
      // Al giro prima pioveva ancora e adesso e' asciutto: ha smesso prima del previsto. Dopo un buco nei giri no, chissa' quando.
      val following = lookedAtMillis != null && now - lookedAtMillis in 0..LEAD_MILLIS
      if (following) return PrecipitationTransition(TransitionKind.END, now, null)
    }
    if (outlook.now == RainLevel.UNKNOWN) return null
    return outlook.arriving?.takeIf { soon(it.startMillis) }?.let { PrecipitationTransition(TransitionKind.ONSET, it.startMillis, it.kind) }
  }

  /** Che pioggia finisce a [endMillis]; null se in vista non ce n'e' una probabile prima, e allora e' quella di cui ci si ricorda. */
  fun endingKind(outlook: RainOutlook, endMillis: Long): WeatherKind? =
    outlook.stretches.lastOrNull { it.startMillis < endMillis && it.level == RainLevel.LIKELY }?.kind
}
