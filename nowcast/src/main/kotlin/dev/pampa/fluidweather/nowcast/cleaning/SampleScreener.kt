package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.nowcast.acquisition.AggregatedPoint
import kotlin.math.abs
import kotlin.math.hypot

/** Perche' un punto e' stato scartato: la diagnostica mostra lo stato di ogni stadio. */
enum class RejectionReason {
  /** Raffica con varianza anomala (stadio 1). */
  ANOMALOUS_VARIANCE,

  /** In auto, in bici, in aereo: cabine, salite continue, correnti — non e' meteo. */
  VEHICLE,

  /** La quota GPS e' cambiata troppo in fretta: scale, ascensore, dislivello in movimento. */
  ALTITUDE_CHANGE,

  /** Salto di pressione incoerente col meteo: nessun fronte fa cosi' in cosi' poco. */
  NON_WEATHER_JUMP,
}

data class RejectedPoint(val point: AggregatedPoint, val reason: RejectionReason)

data class ScreeningResult(
  val accepted: List<AggregatedPoint>,
  val rejected: List<RejectedPoint>,
)

/**
 * Lo screening pre-riduzione: attivita' e quota. (Il controllo sui salti di pressione vive nella
 * pipeline, *dopo* la riduzione al livello del mare: un cambio di quota con GPS buono viene
 * compensato dalla riduzione e non deve essere scartato; e' quello col GPS cieco che sopravvive
 * come salto, ed e' li' che lo si becca.)
 */
class SampleScreener(
  /**
   * Il rumore verticale del GPS e' ~±10 m (peggio al chiuso). Venticinque metri fra due punti
   * vicini nel tempo non sono rumore: sono piani di un palazzo o tornanti di una strada.
   */
  private val maxAltitudeDeltaMeters: Double = 25.0,
  /**
   * Oltre questa distanza nel tempo un dislivello non dice piu' niente sul singolo punto:
   * l'utente puo' essersi spostato legittimamente, e ci pensa la riduzione a compensare.
   */
  private val altitudeWindowMillis: Long = 10 * 60_000L,
  /** Sotto questa confidenza il riconoscimento attivita' e' un'ipotesi, non un fatto. */
  private val minActivityConfidence: Int = 50,
  /**
   * Accuratezza verticale massima (1 sigma) oltre la quale la quota del fix e' troppo rumorosa
   * (tipicamente indoor) per giustificare uno scarto [RejectionReason.ALTITUDE_CHANGE].
   */
  private val maxUsableVerticalAccuracyMeters: Double = GroundPoint.MAX_VERTICAL_ERROR_METERS,
  /** Velocita' verticale rapida (ascensore/funivia) su dislivelli >= [minRapidAltitudeDeltaMeters]. */
  private val maxVerticalSpeedMetersPerSecond: Double = 0.8,
  private val minRapidAltitudeDeltaMeters: Double = 8.0,
  private val rapidAltitudeWindowMillis: Long = 5 * 60_000L,
  /** Velocita' orizzontale (m/s) che segnala transito (auto/treno ~29 km/h) anche senza activity recognition. */
  private val minTransitSpeedMetersPerSecond: Double = 8.0,
) {

  fun screen(points: List<AggregatedPoint>): ScreeningResult {
    val accepted = mutableListOf<AggregatedPoint>()
    val rejected = mutableListOf<RejectedPoint>()
    var lastReliableAltitude: AggregatedPoint? = null

    for (point in points) {
      val reason = when {
        point.isInTransit() -> RejectionReason.VEHICLE
        point.movedVertically(lastReliableAltitude) -> RejectionReason.ALTITUDE_CHANGE
        else -> null
      }
      if (reason == null) {
        accepted += point
        if (point.usableAltitudeMeters() != null) {
          lastReliableAltitude = point
        }
      } else {
        rejected += RejectedPoint(point, reason)
      }
    }
    return ScreeningResult(accepted, rejected)
  }

  private fun AggregatedPoint.isInTransit(): Boolean {
    if (TransitRule.isInTransit(activity, activityConfidence, minActivityConfidence)) return true
    val speed = speedMetersPerSecond?.takeIf { it.isFinite() && it >= 0.0 } ?: return false
    return activity == ActivityKind.UNKNOWN && speed >= minTransitSpeedMetersPerSecond
  }

  private fun AggregatedPoint.usableAltitudeMeters(): Double? {
    val alt = altitudeMeters?.takeIf { it.isFinite() } ?: return null
    val vAcc = verticalAccuracyMeters?.takeIf { it.isFinite() && it > 0.0 }
    if (vAcc != null && vAcc > maxUsableVerticalAccuracyMeters) return null
    return alt
  }

  private fun AggregatedPoint.movedVertically(previous: AggregatedPoint?): Boolean {
    val here = usableAltitudeMeters() ?: return false
    val there = previous?.usableAltitudeMeters() ?: return false
    val dtMillis = MonotonicTime.effectiveDeltaMillis(
      previousWallMillis = previous.timestampMillis,
      currentWallMillis = timestampMillis,
      previousMonoNanos = previous.elapsedRealtimeNanos,
      currentMonoNanos = elapsedRealtimeNanos,
      previousBootCount = previous.bootCount,
      currentBootCount = bootCount,
    )
    if (dtMillis <= 0L) return false
    val deltaAlt = abs(here - there)
    if (dtMillis <= altitudeWindowMillis && deltaAlt > maxAltitudeDeltaMeters) return true
    if (dtMillis <= rapidAltitudeWindowMillis) {
      // Soglia adattata all'incertezza verticale dei due fix (2 sigma combinati): evita falsi
      // scarti da jitter GPS (8-15 m con vAcc 10-20 m) mantenendo sensibilita' sugli ascensori reali.
      val sigmaHere = verticalAccuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_VERTICAL_SIGMA_METERS
      val sigmaThere = previous.verticalAccuracyMeters?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_VERTICAL_SIGMA_METERS
      val requiredDelta = maxOf(minRapidAltitudeDeltaMeters, 2.0 * hypot(sigmaHere, sigmaThere))
      if (deltaAlt >= requiredDelta) {
        val verticalSpeed = deltaAlt / (dtMillis / 1_000.0)
        if (verticalSpeed >= maxVerticalSpeedMetersPerSecond) return true
      }
    }
    return false
  }

  private companion object {
    /** Incertezza verticale prudente quando il fix non dichiara `verticalAccuracyMeters`. */
    const val DEFAULT_VERTICAL_SIGMA_METERS = 3.5
  }
}

/**
 * "Questa lettura e' nata mentre il telefono viaggiava."
 *
 * Vive fuori da [SampleScreener] perche' la stessa domanda serve alla taratura, che lavora sui
 * campioni grezzi invece che sui punti aggregati: due copie della stessa soglia sono due soglie
 * che prima o poi divergono.
 */
object TransitRule {

  /** Sotto questa confidenza il riconoscimento attivita' e' un'ipotesi, non un fatto. */
  const val MIN_ACTIVITY_CONFIDENCE: Int = 50

  fun isInTransit(
    activity: ActivityKind,
    activityConfidence: Int?,
    minConfidence: Int = MIN_ACTIVITY_CONFIDENCE,
  ): Boolean {
    val confident = (activityConfidence ?: 0) >= minConfidence
    return confident && (activity == ActivityKind.IN_VEHICLE || activity == ActivityKind.ON_BICYCLE)
  }
}
