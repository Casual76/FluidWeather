package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.QuantileBand
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.weather.radar.EtaEstimator
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.truth.RainWindow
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
 * - **Barometro locale** (`MEASUREMENT`, sulle prime tre ore dal suo verdetto, sfumando: vedi [ShortRangeRainFusion]);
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
  /** Che percentuale sarebbe con modelli e radar da soli. */
  val percentWithoutBarometer: Double = probabilityPercent,
  /** Falso se i modelli non danno una percentuale: [probabilityPercent] serve solo a disegnare, e non si scrive. */
  val hasProbability: Boolean = true,
  /** Il radar vede piovere qui, adesso e fino a questo passo: non una pioggia che deve ancora arrivare. */
  val radarSeesRain: Boolean = false,
) {
  /** Lo stesso livello che avrebbe un'ora con questi numeri. */
  val level: RainLevel get() = level(probabilityPercent)

  val levelWithoutBarometer: RainLevel get() = level(percentWithoutBarometer)

  private fun level(percent: Double) = RainLevels.of(percent.takeIf { hasProbability }, rateMmPerHour, kind)
}

/**
 * Fusione deterministica **Advezione Radar – Barometro – NWP** sulle prossime 6 ore:
 * pura, senza IO ne' orologio globale, pronta per il banco di prova (`testbench/`), la timeline
 * 2.0 in Home e le notifiche pioggia ad episodio.
 */
object ShortRangeRainFusion {

  private const val HORIZON_MINUTES: Int = 360
  private const val RADAR_DECAY_MINUTES: Double = 55.0

  /** Dove il barometro ha finito di sfumare. */
  const val BAROMETER_MINUTES: Int = 180

  /** Quanto pesa il barometro: sale nella prima ora e poi sfuma fino a niente, senza gradini mentre un'ora si avvicina. */
  private fun barometerWeight(lead: Double): Double =
    if (lead <= 60.0) 0.45 + 0.25 * lead / 60.0 else (0.70 * (BAROMETER_MINUTES - lead) / (BAROMETER_MINUTES - 60.0)).coerceAtLeast(0.0)

  /** La percentuale del barometro, passando a poco a poco dalla finestra 0-1 h a quella 1-3 h. */
  private fun barometerPercent(verdict: NowcastVerdict, lead: Double): Double? {
    fun of(window: RainWindow) = verdict.forWindow(window.label)?.probability?.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
    val near = of(RainWindows.ZERO_ONE) ?: return of(RainWindows.ONE_THREE)?.times(100.0)
    val far = of(RainWindows.ONE_THREE) ?: near
    return 100.0 * (near + (far - near) * ((lead - 30.0) / 90.0).coerceIn(0.0, 1.0))
  }

  fun fuse(
    nowMillis: Long,
    fusedHours: List<FusedHour>,
    radar: RadarReading? = null,
    /** Quando si e' letto il radar: i suoi anticipi si contano da li'. */
    radarAtMillis: Long = nowMillis,
    verdict: NowcastVerdict? = null,
    /** Quando il barometro ha detto la sua: i suoi anticipi si contano da li'. */
    verdictAtMillis: Long = nowMillis,
    barometerHistoryHours: Double = 0.0,
    stepMinutes: Int = 15,
    horizonMinutes: Int = HORIZON_MINUTES,
    /** Il primo passo: di serie adesso. Chi mostra gli orari lo allinea all'orologio, cosi' un'ora comincia alle 15:00. */
    firstStepMillis: Long = nowMillis,
  ): List<ShortRangeRainStep> {
    val safeStep = stepMinutes.coerceIn(5, 60)
    val safeHorizon = horizonMinutes.coerceIn(safeStep, 360)
    val usableRadar = radar?.takeIf {
      it.isUsableAt(radarAtMillis) && it.confidence.isFinite() && it.confidence >= RadarObservations.MIN_CONFIDENCE
    }
    val radarEta = usableRadar?.absoluteEta(radarAtMillis)?.takeIf { !it.transitionAlreadyPassed }
    val radarAgeMinutes = (nowMillis - radarAtMillis) / 60_000.0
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

      // 1) Contributo radar advezione (solo se radar usabile, fino a 120 min dalla lettura).
      val radarLead = lead + radarAgeMinutes
      val radarProb: Double?
      val radarRawWeight: Double
      var radarSeesRain = false
      if (usableRadar != null && radarLead <= 120) {
        val rainingAtStep = when {
          usableRadar.rainingNow && radarEta?.endAtMillis != null -> ts < radarEta.endAtMillis
          !usableRadar.rainingNow && radarEta?.arrivalAtMillis != null -> ts >= radarEta.arrivalAtMillis
          else -> usableRadar.rainingNow
        }
        radarSeesRain = rainingAtStep && usableRadar.rainingNow
        val dbzSignal = if (rainingAtStep) {
          val effectiveDbz = if (usableRadar.rainingNow) usableRadar.atPointDbz else usableRadar.nearest?.maxDbz ?: usableRadar.maxDbz
          (0.65 + ((effectiveDbz - EtaEstimator.RAIN_DBZ).coerceIn(0, 35) / 100.0)).coerceIn(0.65, 0.98)
        } else {
          // Asciutto al punto: bassa probabilita' se anche nei 30 km non c'e' quasi nulla.
          (usableRadar.areaRainingPct / 250.0).coerceIn(0.02, 0.35)
        }
        radarProb = dbzSignal * 100.0
        radarRawWeight = usableRadar.confidence * exp(-radarLead / RADAR_DECAY_MINUTES) * 1.35
        evidence += WeatherEvidenceType.RADAR_ESTIMATE
      } else {
        radarProb = null
        radarRawWeight = 0.0
      }

      // 2) Contributo del barometro calibrato.
      val baroLead = ((ts - verdictAtMillis) / 60_000.0).coerceAtLeast(0.0)
      val baroProb = usableBarometer?.takeIf { barometerWeight(baroLead) > 0.0 }?.let { barometerPercent(it, baroLead) }
      val baroRawWeight = if (baroProb != null) baroStrength * barometerWeight(baroLead) else 0.0
      if (baroProb != null) evidence += WeatherEvidenceType.MEASUREMENT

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
        // Finche' pesa piu' dei modelli comanda il radar: la pioggia che vede qui e' pioggia.
        val radarLeads = radarProb != null && radarRawWeight >= nwpRawWeight
        val floor = if (radarSeesRain && radarLeads) RainLevels.LIKELY_PERCENT else 0.0
        val fusedPop = ((radarProb ?: 0.0) * wRadar + (baroProb ?: 0.0) * wBaro + (nwpDerivedPop ?: 0.0) * wNwp)
          .coerceIn(floor, 100.0)
        val others = radarRawWeight + nwpRawWeight
        val popWithoutBarometer = if (others <= 0.0) fusedPop else
          (((radarProb ?: 0.0) * radarRawWeight + (nwpDerivedPop ?: 0.0) * nwpRawWeight) / others).coerceIn(floor, 100.0)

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
        val rate = if (radarStepRate == null || nwpRate == null) radarStepRate ?: nwpRate else {
          val rw = radarRawWeight / (radarRawWeight + nwpRawWeight)
          val blend = radarStepRate * rw + nwpRate * (1.0 - rw)
          when {
            // Qui il radar non vede piovere: i millimetri dei modelli non bastano piu' da soli a dire «probabile».
            radarLeads && radarStepRate == 0.0 -> minOf(blend, (if (nwpPop == null) RainLevels.MEASURABLE_MM else RainLevels.SURE_MM) - 0.01)
            // E dove pesa ormai poco la sua coda non basta a fare una pioggia: «probabile, 17%» non si dice.
            popWithoutBarometer < RainLevels.POSSIBLE_PERCENT -> minOf(blend, nwpRate)
            else -> blend
          }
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
          percentWithoutBarometer = popWithoutBarometer,
          // I soli millimetri dei modelli non sono una percentuale, e mescolati col barometro ne farebbero una che non ha detto nessuno.
          hasProbability = nwpPop != null || nwpRate == null,
          radarSeesRain = radarSeesRain,
        )
      }
      lead += safeStep
    }
    return steps
  }
}
