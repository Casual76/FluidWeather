package dev.pampa.fluidweather.nowcast.cleaning

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** Una misura pronta per il filtro: valore, istante, e quanto fidarsi di lei. */
data class Measurement(
  val timestampMillis: Long,
  val valueHpa: Double,
  val noiseSigmaHpa: Double,
  /**
   * Qui la serie ha traslato per una ragione non meteorologica, e la pulizia lo sa gia' (un
   * piano diverso, la quota di riduzione che si e' spostata, un gradino confermato). Il filtro
   * riapre la propria incertezza invece di leggere il gradino come una tendenza.
   */
  val levelStep: Boolean = false,
  /**
   * Il righello di [valueHpa] ([SEA_RULER]). Quando cambia, il filtro impara lo scarto di quello nuovo: chi fa la differenza
   * con tre o dodici ore fa legge il tempo e non le scale. Ottocento metri di salita sarebbero un crollo di novanta hPa.
   */
  val ruler: Int = SEA_RULER,
  /** Lo stesso valore secondo la previsione: di quanto cambia il tempo mentre ci si sposta. Null se non c'e'. */
  val expectedHpa: Double? = null,
  /** Orologio monotono del sensore per proteggere il passo `dt` da salti NTP/manuali dell'orologio. */
  val monotonicNanos: Long? = null,
  /** Contatore di boot (`Settings.Global.BOOT_COUNT`): distingue stesso boot da riavvio. */
  val bootCount: Int? = null,
)

/** Lo stato stimato a un istante: livello e tendenza, ciascuno con la sua incertezza. */
data class FilteredPoint(
  val timestampMillis: Long,
  val levelHpa: Double,
  val trendHpaPerHour: Double,
  val levelSigmaHpa: Double,
  val trendSigmaHpaPerHour: Double,
  /** La misura di questo istante e' stata giudicata non credibile e non ha aggiornato lo stato. */
  val gated: Boolean = false,
)

/**
 * Filtro di Kalman a due stati — livello (hPa) e tendenza (hPa/h) — su campionamento irregolare.
 *
 * E' il pezzo che trasforma una nuvola di punti rumorosi in *un* numero con la sua incertezza,
 * ed e' il motivo per cui la pipeline puo' dire "sta scendendo di 0,8 piu' o meno 0,2 hPa/h"
 * invece di mostrare una derivata che balla. Il campionamento vero e' tutto tranne che regolare:
 * raffiche a 1 Hz, giri ogni 15-30 minuti, buchi di ore in Doze — per questo ogni passo
 * ricostruisce le matrici col suo dt, e il rumore di processo cresce con il tempo trascorso
 * (modello continuous white-noise acceleration): dopo un buco lungo il filtro sa di non sapere.
 *
 * **Il cancello sull'innovazione.** Un filtro lineare crede a tutto quello che gli si da', in
 * proporzione al rumore dichiarato: bastava un punto sbagliato di un hPa — un residuo di quota,
 * un glitch del sensore — per spostare il livello e con lui la tendenza. Adesso una misura che
 * si allontana dalla previsione piu' di [gateSigmas] deviazioni **e** di [minGateHpa] in valore
 * assoluto non aggiorna lo stato: fa crescere l'incertezza e basta. Ma il cancello si apre da
 * solo alla seconda misura di fila che insiste ([maxConsecutiveGated]): un punto isolato e'
 * rumore, due punti d'accordo sono il mondo che e' cambiato, e la seconda entra con la
 * covarianza riaperta, cosi' il filtro ci salta sopra invece di inseguirla per mezz'ora.
 *
 * Il pavimento assoluto [minGateHpa] c'e' perche' il modello di processo e' piu' quieto della
 * realta': senza, il primo punto di una caduta pre-temporalesca vera (1,5 hPa/h, cioe' 0,4 hPa
 * in un quarto d'ora) verrebbe scambiato per un artefatto — esattamente il segnale che cerchiamo.
 */
class PressureKalmanFilter(
  /**
   * Quanto in fretta la tendenza puo' cambiare per cause vere: un fronte tipico passa da quiete
   * a ~1 hPa/h nel giro di due-tre ore, cioe' un'accelerazione di ~0,3-0,5 hPa/h². Piu' alto =
   * filtro piu' nervoso che insegue anche il rumore; piu' basso = fronte visto in ritardo.
   * Sara' il banco di prova a difendere o correggere questo numero.
   */
  accelerationSigmaHpaPerHour2: Double = 0.5,
  /** Il pavimento del rumore di misura, per i punti senza spread proprio (letture secche). */
  private val sensorNoiseHpa: Double = 0.05,
  private val gateSigmas: Double = 4.0,
  private val minGateHpa: Double = 0.6,
  private val maxConsecutiveGated: Int = 1,
  /** Quanta incertezza riaprire quando la serie trasla: un gradino tipico e' di ordine hPa. */
  private val stepLevelSigmaHpa: Double = 1.5,
  private val stepTrendSigmaHpaPerHour: Double = 1.0,
) {

  private val processNoise = accelerationSigmaHpaPerHour2 * accelerationSigmaHpaPerHour2

  /** [sea]: il righello a cui riportare tutta la serie. */
  fun filter(measurements: List<Measurement>, sea: Int = SEA_RULER): List<FilteredPoint> {
    if (measurements.isEmpty()) return emptyList()
    val ordered = measurements.sortedBy { it.timestampMillis }

    // Inizializzazione: il primo punto e' la miglior stima del livello; della tendenza non si sa
    // nulla, e la varianza iniziale (2 hPa/h)^2 lo dice — il filtro convergera' dai dati.
    var level = ordered.first().valueHpa
    var trend = 0.0
    var p00 = ordered.first().varianceFloor()
    var p01 = 0.0
    var p11 = INITIAL_TREND_SIGMA * INITIAL_TREND_SIGMA
    var lastMillis = ordered.first().timestampMillis
    var lastMonoNanos = ordered.first().monotonicNanos
    var lastBootCount = ordered.first().bootCount
    var consecutiveGated = 0

    // Di quanto ogni righello sta sopra il primo.
    val offsets = hashMapOf(ordered.first().ruler to 0.0)
    var lastExpected = ordered.first().expectedHpa
    var lastSlope: Double? = null
    val output = ArrayList<FilteredPoint>(ordered.size)
    output += FilteredPoint(lastMillis, level, trend, sqrt(p00), sqrt(p11))

    for (measurement in ordered.drop(1)) {
      val dtMillis = MonotonicTime.effectiveDeltaMillis(
        previousWallMillis = lastMillis,
        currentWallMillis = measurement.timestampMillis,
        previousMonoNanos = lastMonoNanos,
        currentMonoNanos = measurement.monotonicNanos,
        previousBootCount = lastBootCount,
        currentBootCount = measurement.bootCount,
      )
      val dt = dtMillis / 3_600_000.0
      if (dt <= 0.0) continue // stesso istante: il punto non aggiunge dinamica
      lastMillis = measurement.timestampMillis
      lastMonoNanos = measurement.monotonicNanos
      lastBootCount = measurement.bootCount

      val before = level
      val slope = measurement.expectedHpa?.let { now -> lastExpected?.let { (now - it) / dt } }
      lastExpected = measurement.expectedHpa

      // Predizione: x' = F x, P' = F P F^T + Q, con F = [[1, dt], [0, 1]] e
      // Q = q * [[dt^3/3, dt^2/2], [dt^2/2, dt]] (accelerazione bianca continua).
      level += trend * dt
      val q00 = processNoise * dt * dt * dt / 3.0
      val q01 = processNoise * dt * dt / 2.0
      val q11 = processNoise * dt
      val np00 = p00 + dt * (p01 + p01) + dt * dt * p11 + q00
      val np01 = p01 + dt * p11 + q01
      val np11 = p11 + q11
      p00 = np00
      p01 = np01
      p11 = np11

      val r = measurement.varianceFloor()
      if (offsets[measurement.ruler] == null) {
        // La prima misura in un posto a quota ignota dice solo lo scarto. Quanto tempo sia passato in viaggio lo dice la
        // previsione; cio' che il barometro vedeva di diverso alla partenza vale ancora, sempre meno.
        val surprise = if (slope == null) trend else lastSlope?.let { trend - it } ?: 0.0
        val keep = exp(-dt / TREND_MEMORY_HOURS)
        level = before + (slope ?: 0.0) * dt + surprise * TREND_MEMORY_HOURS * (1 - keep)
        trend = (slope ?: 0.0) + surprise * keep
        offsets[measurement.ruler] = measurement.valueHpa - level
        lastSlope = slope
        consecutiveGated = 0
        output += FilteredPoint(lastMillis, level, trend, sqrt(p00), sqrt(p11))
        continue
      }
      lastSlope = slope
      val innovation = measurement.valueHpa - offsets.getValue(measurement.ruler) - level
      var announced = measurement.levelStep

      if (!announced) {
        val s = p00 + r
        val outOfGate = abs(innovation) > gateSigmas * sqrt(s) && abs(innovation) > minGateHpa
        if (outOfGate && consecutiveGated < maxConsecutiveGated) {
          consecutiveGated++
          output += FilteredPoint(lastMillis, level, trend, sqrt(p00), sqrt(p11), gated = true)
          continue
        }
        // Insiste: non era rumore. Si entra, ma con l'incertezza riaperta come per un gradino.
        if (outOfGate) announced = true
      }

      if (announced) {
        p00 += stepLevelSigmaHpa * stepLevelSigmaHpa
        p11 += stepTrendSigmaHpaPerHour * stepTrendSigmaHpaPerHour
      }
      consecutiveGated = 0

      // Aggiornamento con la misura z e il suo rumore R.
      val s = p00 + r
      val k0 = p00 / s
      val k1 = p01 / s
      level += k0 * innovation
      trend += k1 * innovation
      val up00 = (1 - k0) * p00
      val up01 = (1 - k0) * p01
      val up11 = p11 - k1 * p01
      p00 = up00
      p01 = up01
      p11 = up11

      output += FilteredPoint(lastMillis, level, trend, sqrt(p00), sqrt(p11))
    }
    val shift = offsets[sea] ?: 0.0
    return if (shift == 0.0) output else output.map { it.copy(levelHpa = it.levelHpa + shift) }
  }

  private fun Measurement.varianceFloor(): Double {
    val sigma = max(noiseSigmaHpa, sensorNoiseHpa)
    return sigma * sigma
  }

  private companion object {
    const val INITIAL_TREND_SIGMA = 2.0

    /** Quanto dura, senza misure, una tendenza che la previsione non vede. */
    const val TREND_MEMORY_HOURS = 1.0
  }
}
