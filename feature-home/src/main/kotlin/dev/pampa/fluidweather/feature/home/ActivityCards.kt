package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.ActivityOutlook
import dev.pampa.fluidweather.core.model.ActivityWindow
import dev.pampa.fluidweather.core.model.WindowDay
import dev.pampa.fluidweather.core.model.WindowLimit

/** Ondata 2c-4a · Che cosa dice la scheda «Quando conviene…» per un'attività. */
sealed interface ActivityCardPick {
  /** La finestra di oggi (o di stanotte). */
  data class Today(val window: ActivityWindow) : ActivityCardPick

  /** Oggi è finita: la finestra di domani (o di domani notte). */
  data class Tomorrow(val window: ActivityWindow) : ActivityCardPick

  /** Oggi ci sono ancora ore, ma nessuna va bene: la ragione. */
  data class NoneToday(val limit: WindowLimit?) : ActivityCardPick

  /** Oggi è finita e domani non c'è una finestra (o non c'è ancora la previsione). */
  data object DoneForToday : ActivityCardPick

  /** Nessuna previsione per oggi. */
  data object NoData : ActivityCardPick
}

/**
 * Ondata 2c-4a · La scelta della scheda, pura: oggi se oggi ha ancora ore da giudicare, altrimenti domani. Alle 23 la corsa
 * non può dire «nessuna ora buona oggi» quando oggi semplicemente è finito.
 */
object ActivityCards {
  fun pick(outlook: ActivityOutlook): ActivityCardPick {
    val today = outlook.days.firstOrNull { it.day == WindowDay.TODAY }
    val tomorrow = outlook.days.firstOrNull { it.day == WindowDay.TOMORROW }
    today?.best?.let { return ActivityCardPick.Today(it) }
    if (today != null && today.finished) {
      return tomorrow?.best?.let { ActivityCardPick.Tomorrow(it) } ?: ActivityCardPick.DoneForToday
    }
    if (today == null || today.hoursConsidered == 0 || today.limit == WindowLimit.NO_DATA) {
      return tomorrow?.best?.let { ActivityCardPick.Tomorrow(it) } ?: ActivityCardPick.NoData
    }
    return ActivityCardPick.NoneToday(today.limit)
  }
}

/**
 * Ondata 2c-4a · Le preposizioni davanti a un orario in italiano: le ore vanno al plurale («dalle 8:00», «alle 11:00»,
 * si legge «le otto», «le undici»), tranne l'una, che elide: «dall'1:00», «all'1:00». Con l'orologio a 12 ore conta
 * l'ora sul quadrante (le 13 sono «l'una»).
 */
object TimePrepositions {
  fun elides(hour24: Int, is24Hour: Boolean): Boolean {
    val dial = if (is24Hour) hour24 else (hour24 % 12).let { if (it == 0) 12 else it }
    return dial == 1
  }
}
