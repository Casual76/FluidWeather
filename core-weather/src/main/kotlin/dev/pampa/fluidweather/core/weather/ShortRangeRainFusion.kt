package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.QuantileBand
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.radar.EtaEstimator
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.truth.RainWindows
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import kotlin.math.exp

/** Pesi normalizzati (somma = 1) delle tre sorgenti per uno step della fusione breve termine. */
data class ShortRangeSourceWeights(
  val radar: Double,
  val barometer: Double,
  val nwp: Double,
)

/**
 * Un punto fuso a breve scadenza (0..6 h) che integra onestamente tre sorgenti indipendenti:
 * - **Advezione radar** (`RADAR_ESTIMATE`, peso massimo in 0..60 min, decadenza esponenziale);
 * - **Barometro locale** (`MEASUREMENT`, finestre 0-1 h / 1-3 h / 3-6 h quando pronto);
 * - **NWP multi-modello** (`MODEL`, peso crescente verso 3-6 h con banda di incertezza P10/P50/P90).
 */
data class ShortRangeRainStep(
  val timestampMillis: Long,
  val leadMinutes: Int,
  val probabilityPercent: Double,
  val rateMmPerHour: Double?,
  val rateBandMmPerHour: QuantileBand?,
  val weights: ShortRangeSourceWeights,
  val evidence: Set<WeatherEvidenceType>,
  /** La condizione dell'ora dei modelli che copre il passo: un'icona di pioggia non sta con «asciutto». */
  val kind: WeatherKind? = null,
  /** Dove comincia l'ora dei modelli che copre il passo. */
  val hourMillis: Long? = null,
  /** Che cosa dicono i modelli da soli di quell'ora. */
  val modelLevel: RainLevel = RainLevel.UNKNOWN,
  /** Falso se nessuna fonte ha dato una percentuale: [probabilityPercent] serve solo a disegnare, e non si scrive. */
  val hasProbability: Boolean = true,
) {
  /** Lo stesso livello che avrebbe un'ora con questi numeri. */
  val level: RainLevel get() = RainLevels.of(probabilityPercent.takeIf { hasProbability }, rateMmPerHour, kind)
}

/**
 * Fusione deterministica **Advezione Radar – Barometro – NWP** sulle prossime 6 ore:
 * pura, senza IO ne' orologio globale, pronta per il banco di prova (`testbench/`), la timeline
 * 2.0 in Home e le notifiche pioggia ad episodio.
 */
object ShortRangeRainFusion {

  private const val HORIZON_MINUTES: Int = 360
  private const val RADAR_DECAY_MINUTES: Double = 55.0

  fun fuse(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    radar: RadarReading? = null,
    verdict: NowcastVerdict? = null,
    barometerHistoryHours: Double = 0.0,
    stepMinutes: Int = 15,
    horizonMinutes: Int = HORIZON_MINUTES,
    /** Il primo passo: di serie adesso. Chi mostra gli orari lo allinea all'orologio, cosi' un'ora comincia alle 15:00. */
    firstStepMillis: Long = nowMillis,
  ): List<ShortRangeRainStep> {
    val safeStep = stepMinutes.coerceIn(5, 60)
    val safeHorizon = horizonMinutes.coerceIn(safeStep, 360)
    val usableRadar = radar?.takeIf {
      it.isUsableAt(nowMillis) && it.confidence.isFinite() && it.confidence >= RadarObservations.MIN_CONFIDENCE
    }
    val radarEta = usableRadar?.absoluteEta(nowMillis)?.takeIf { !it.transitionAlreadyPassed }
    val radarRateNow = usableRadar?.let {
      if (it.atPointDbz >= EtaEstimator.RAIN_DBZ) RadarObservations.millimetresPerHour(it.atPointDbz) else 0.0
    }
    val usableBarometer = verdict?.takeIf { barometerHistoryHours >= 3.0 }
    val baroStrength = if (usableBarometer != null) {
      (barometerHistoryHours / 12.0).coerceIn(0.35, 1.0)
    } else {
      0.0
    }

    val steps = mutableListOf<ShortRangeRainStep>()
    var lead = 0
    while (lead <= safeHorizon) {
      val ts = firstStepMillis + lead * 60_000L
      val evidence = linkedSetOf<WeatherEvidenceType>()

      // 1) Contributo radar advezione (solo se radar usabile e lead <= 120 min).
      val radarProb: Double?
      val radarRawWeight: Double
      if (usableRadar != null && lead <= 120) {
        val rainingAtStep = when {
          usableRadar.rainingNow && radarEta?.endAtMillis != null -> ts < radarEta.endAtMillis
          !usableRadar.rainingNow && radarEta?.arrivalAtMillis != null -> ts >= radarEta.arrivalAtMillis
          else -> usableRadar.rainingNow
        }
        val dbzSignal = if (rainingAtStep) {
          val effectiveDbz = if (usableRadar.rainingNow) usableRadar.atPointDbz else usableRadar.nearest?.maxDbz ?: usableRadar.maxDbz
          (0.65 + ((effectiveDbz - EtaEstimator.RAIN_DBZ).coerceIn(0, 35) / 100.0)).coerceIn(0.65, 0.98)
        } else {
          // Asciutto al punto: bassa probabilita' se anche nei 30 km non c'e' quasi nulla.
          (usableRadar.areaRainingPct / 250.0).coerceIn(0.02, 0.35)
        }
        radarProb = dbzSignal * 100.0
        radarRawWeight = usableRadar.confidence * exp(-lead / RADAR_DECAY_MINUTES) * 1.35
        evidence += WeatherEvidenceType.RADAR_ESTIMATE
      } else {
        radarProb = null
        radarRawWeight = 0.0
      }

      // 2) Contributo barometro calibrato (finestre 0-1h, 1-3h, 3-6h).
      val baroProb: Double?
      val baroRawWeight: Double
      if (usableBarometer != null) {
        val winLabel = when {
          lead < 60 -> RainWindows.ZERO_ONE.label
          lead < 180 -> RainWindows.ONE_THREE.label
          else -> RainWindows.THREE_SIX.label
        }
        val wv = usableBarometer.forWindow(winLabel)
        if (wv != null && wv.probability.isFinite()) {
          baroProb = (wv.probability.coerceIn(0.0, 1.0)) * 100.0
          val horizonProfile = when {
            lead < 60 -> 0.45
            lead < 180 -> 0.70
            else -> 0.55
          }
          baroRawWeight = baroStrength * horizonProfile
          evidence += WeatherEvidenceType.MEASUREMENT
        } else {
          baroProb = null
          baroRawWeight = 0.0
        }
      } else {
        baroProb = null
        baroRawWeight = 0.0
      }

      // 3) Contributo NWP multi-modello (cresce da 0,35 a t=0 fino a 1,0 oltre 2 h).
      val hour = fusedHours.hourContaining(maxOf(ts, nowMillis))
      val nwpPop = hour?.values?.get(FusionVariables.PRECIP_PROBABILITY)?.value?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
      val nwpPrecip = hour?.values?.get(FusionVariables.PRECIPITATION)
      val nwpRate = nwpPrecip?.value?.takeIf { it.isFinite() && it >= 0.0 }
      // Senza percentuale parlano i millimetri, dalla parte della soglia dove stanno le ore ([RainLevels]).
      val nwpDerivedPop = nwpPop ?: nwpRate?.let { mm ->
        when {
          mm >= 1.0 -> 80.0
          mm >= RainLevels.MEASURABLE_MM -> 65.0
          mm > 0.0 -> 20.0
          else -> 10.0
        }
      }
      val nwpRawWeight = if (nwpDerivedPop != null) {
        evidence += WeatherEvidenceType.MODEL
        (0.35 + 0.65 * (lead / 120.0).coerceIn(0.0, 1.0))
      } else {
        0.0
      }

      val totalWeight = radarRawWeight + baroRawWeight + nwpRawWeight
      if (totalWeight > 0.0) {
        val wRadar = radarRawWeight / totalWeight
        val wBaro = baroRawWeight / totalWeight
        val wNwp = nwpRawWeight / totalWeight
        val fusedPop = ((radarProb ?: 0.0) * wRadar + (baroProb ?: 0.0) * wBaro + (nwpDerivedPop ?: 0.0) * wNwp)
          .coerceIn(0.0, 100.0)

        // Intensita' mm/h fusa tra radar (se al punto / in arrivo) e NWP.
        val radarStepRate = if (radarProb != null && radarRateNow != null) {
          if (radarProb >= 55.0) {
            if (usableRadar!!.rainingNow) radarRateNow else RadarObservations.millimetresPerHour(usableRadar.nearest?.maxDbz ?: 25)
          } else {
            0.0
          }
        } else {
          null
        }
        val rate = when {
          // Dove il radar pesa ormai poco la sua coda non basta a fare una pioggia: «probabile, 17%» non si dice.
          nwpRate != null && fusedPop < RainLevels.POSSIBLE_PERCENT -> nwpRate
          radarStepRate != null && nwpRate != null -> {
            val rw = radarRawWeight / (radarRawWeight + nwpRawWeight)
            radarStepRate * rw + nwpRate * (1.0 - rw)
          }
          radarStepRate != null -> radarStepRate
          else -> nwpRate
        }
        steps += ShortRangeRainStep(
          timestampMillis = ts,
          leadMinutes = lead,
          probabilityPercent = fusedPop,
          rateMmPerHour = rate,
          rateBandMmPerHour = nwpPrecip?.band,
          weights = ShortRangeSourceWeights(radar = wRadar, barometer = wBaro, nwp = wNwp),
          evidence = evidence,
          kind = hour?.kind,
          hourMillis = hour?.timestampMillis,
          modelLevel = hour?.rainLevel ?: RainLevel.UNKNOWN,
          hasProbability = nwpPop != null || radarProb != null || baroProb != null,
        )
      }
      lead += safeStep
    }
    return steps
  }
}
