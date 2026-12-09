package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.nowcast.cleaning.BarometricRegime
import kotlin.math.abs

/**
 * Contesto fisico ed energetico per la cadenza adattiva dei provider (Ondata 2b / 2.5):
 * - in alta pressione stabile / quiete allunga il polling a 60–75 min risparmiando radio e batteria;
 * - su calo barico, fronte in accelerazione o pioggia attiva accelera a 15–20 min;
 * - rispetta `EngineConditions` (risparmio energetico, rete a consumo/Data Saver, ricarica).
 */
data class AdaptiveRefreshContext(
  val pressureTrendHpaPerHour: Double? = null,
  val barometricRegime: BarometricRegime? = null,
  val rainingNow: Boolean = false,
  val powerSave: Boolean = false,
  val meteredOrDataSaver: Boolean = false,
  val charging: Boolean = false,
)

/**
 * Quanto puo' essere vecchia l'istantanea prima che valga la pena andare in rete.
 *
 * **Perche' non una guardia sul trigger.** C'era, e non ha mai protetto niente: la sorveglianza
 * chiama il ciclo ogni minuto e arriva come `SAMPLING_PASS`, quindi le due guardie scritte per
 * `SURVEILLANCE_TICK` erano irraggiungibili e per due ore di sorveglianza partivano 120 giri di
 * rete. Ma il difetto vero non era l'etichetta sbagliata: e' che **una guardia basata su chi ha
 * chiesto non protegge**, perche' l'insieme dei chiamanti e' aperto — `SAMPLING_PASS` arriva gia'
 * da tre schedulatori diversi, `MANUAL` esiste, e chi ne aggiunge un quarto salterebbe il
 * controllo senza accorgersene.
 *
 * L'invariante che si vuole e' un fatto sui **dati**, non su chi chiama: non si va in rete per un
 * posto la cui istantanea e' abbastanza giovane. Cosi' vale per chiunque, anche per chi arrivera'
 * domani.
 *
 * Oggetto puro come [AlertPolicy], e per la stessa ragione: la decisione si puo' chiedere a un
 * test senza costruire ventuno dipendenze.
 */
internal object RefreshBudget {

  /**
   * Dieci minuti, il pavimento sotto cui non si scende mai.
   *
   * In sorveglianza il sensore parla ogni minuto perche' la pressione cambia in fretta; i modelli
   * meteo no — girano a ore intere e i provider li pubblicano al piu' ogni ora. Chiedere piu'
   * spesso di dieci minuti spende batteria e traffico per riottenere lo stesso JSON.
   */
  const val MIN_REFRESH_INTERVAL_MILLIS: Long = 10 * 60_000L

  /** Il riepilogo di domattina merita dati di mezz'ora, non di ieri sera. */
  const val SUMMARY_FRESH_MILLIS: Long = 30 * 60_000L

  /** Cadenza accelerata quando c'e' pioggia in atto o fronte barico attivo. */
  const val ACTIVE_WEATHER_INTERVAL_MILLIS: Long = 15 * 60_000L

  /** Cadenza rilassata in alta pressione stabile (quiete barica). */
  const val CALM_HIGH_PRESSURE_INTERVAL_MILLIS: Long = 60 * 60_000L

  /**
   * Tetto massimo sotto risparmio energetico o Data Saver in condizioni di quiete. Resta sotto i
   * 90 minuti di `DataAge.STALE_AFTER_MILLIS`: oltre, le ore fuse non valgono piu' per le decisioni
   * (niente avvisi d'inizio/fine pioggia) e il widget direbbe «dati vecchi» in un uso normale.
   */
  const val POWER_SAVE_CALM_INTERVAL_MILLIS: Long = 75 * 60_000L

  /** Tetto sotto risparmio energetico durante meteo attivo (mantiene aggiornamenti senza drenare). */
  const val POWER_SAVE_ACTIVE_INTERVAL_MILLIS: Long = 30 * 60_000L

  /**
   * Quanto puo' essere vecchia l'istantanea perche' vada ancora bene, per questo [trigger].
   *
   * Il passo del barometro fa da riferimento — chiedere il meteo piu' spesso di quanto si legge il
   * sensore non ha senso — ma non si scende mai sotto il pavimento.
   */
  fun enoughMillis(trigger: CycleTrigger, cadenceMillis: Long): Long = when (trigger) {
    // Chi tocca "esegui adesso" nelle impostazioni vuole un giro vero, non una cache.
    CycleTrigger.MANUAL -> 0L
    CycleTrigger.DAILY_SUMMARY -> SUMMARY_FRESH_MILLIS
    else -> maxOf(cadenceMillis, MIN_REFRESH_INTERVAL_MILLIS)
  }

  /**
   * Cadenza adattiva a batteria e regime barometrico (Ondata 2b):
   * - `MANUAL` forza sempre il refresh (`0L`);
   * - `DAILY_SUMMARY` resta `SUMMARY_FRESH_MILLIS` (30 min);
   * - in regime attivo (calo barico <= -0,5 hPa/h, `ACCELERATING_FALL`/`TROUGH_PASSING` o pioggia):
   *   15 min (30 min se risparmio energetico attivo senza ricarica);
   * - in alta pressione stabile (`|trend| < 0,35 hPa/h`, regime `STEADY`/`RISING`, asciutto):
   *   60 min (75 min se risparmio energetico o rete a consumo/Data Saver; in carica su Wi-Fi la cadenza di base).
   */
  fun enoughMillis(
    trigger: CycleTrigger,
    cadenceMillis: Long,
    context: AdaptiveRefreshContext?,
  ): Long {
    if (context == null) return enoughMillis(trigger, cadenceMillis)
    if (trigger == CycleTrigger.MANUAL) return 0L
    if (trigger == CycleTrigger.DAILY_SUMMARY) return SUMMARY_FRESH_MILLIS

    val base = maxOf(cadenceMillis, MIN_REFRESH_INTERVAL_MILLIS)
    val trend = context.pressureTrendHpaPerHour?.takeIf { it.isFinite() }
    val activeFront = context.rainingNow ||
      context.barometricRegime == BarometricRegime.ACCELERATING_FALL ||
      context.barometricRegime == BarometricRegime.TROUGH_PASSING ||
      (trend != null && trend <= -0.5)
    val calmStable = !context.rainingNow &&
      (context.barometricRegime == BarometricRegime.STEADY || context.barometricRegime == BarometricRegime.RISING) &&
      (trend == null || abs(trend) < 0.35)

    val constrained = (context.powerSave || context.meteredOrDataSaver) && !context.charging

    return when {
      activeFront -> if (constrained) {
        maxOf(POWER_SAVE_ACTIVE_INTERVAL_MILLIS, MIN_REFRESH_INTERVAL_MILLIS)
      } else {
        minOf(base, ACTIVE_WEATHER_INTERVAL_MILLIS).coerceAtLeast(MIN_REFRESH_INTERVAL_MILLIS)
      }
      calmStable -> when {
        constrained -> maxOf(base, POWER_SAVE_CALM_INTERVAL_MILLIS)
        context.charging && !context.meteredOrDataSaver -> base
        else -> maxOf(base, CALM_HIGH_PRESSURE_INTERVAL_MILLIS)
      }
      constrained -> maxOf(base * 2L, CALM_HIGH_PRESSURE_INTERVAL_MILLIS).coerceAtMost(POWER_SAVE_CALM_INTERVAL_MILLIS)
      else -> base
    }
  }
}
