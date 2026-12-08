package dev.pampa.fluidweather.core.model

import kotlin.math.atan
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Temperatura di bulbo umido (Tw) con la formula empirica di Stull (2011, J. Appl. Meteor. Climatol.),
 * accurata entro ~0,3 °C su [-20..50 °C] e [5..99% RH]: pura fisica offline, zero dipendenze.
 *
 * Il bulbo umido e' molto piu' fedele del semplice 0 °C a bulbo secco per la quota neve: in aria
 * secca la neve cade anche a +2..+3 °C grazie al raffreddamento evaporativo dei fiocchi.
 */
object WetBulbTemperature {

  fun celsius(temperatureC: Double, relativeHumidityPercent: Double): Double? {
    if (!temperatureC.isFinite() || !relativeHumidityPercent.isFinite()) return null
    val rh = relativeHumidityPercent.coerceIn(1.0, 100.0)
    val t = temperatureC
    val tw = t * atan(0.151977 * sqrt(rh + 8.313659)) +
      atan(t + rh) -
      atan(rh - 1.676331) +
      0.00391838 * rh.pow(1.5) * atan(0.023101 * rh) -
      4.686035
    // A RH=100% la formula empirica di Stull puo' eccedere T di pochi centesimi: Tw <= T sempre.
    return tw.takeIf { it.isFinite() }?.coerceAtMost(t)
  }
}

/** Fase fisica stimata della precipitazione al suolo in base a temperatura aria e bulbo umido. */
enum class PrecipitationPhase {
  DRY_SNOW,
  WET_SNOW,
  MIXED_SLEET,
  FREEZING_RAIN_RISK,
  RAIN,
}

/**
 * Stima fisica della quota dello zero termico (0 °C) e della quota neve (bulbo umido),
 * dichiarando sempre se la quota dello zero arriva direttamente da un modello NWP o da gradiente
 * termico verticale standard (6,5 °C/km).
 */
data class SnowLineEstimate(
  val freezingLevelMeters: Double,
  val snowLineMeters: Double,
  val wetBulbCelsius: Double?,
  val phaseAtPoint: PrecipitationPhase,
  val fromModelFreezingLevel: Boolean,
)

object SnowLineEstimator {

  /** Gradiente termico verticale medio della troposfera umida-standard (6,5 °C ogni 1.000 m). */
  const val STANDARD_LAPSE_C_PER_KM: Double = 6.5

  /** Fascia di fusione tipica sotto lo zero termico in aria satura (metri). */
  const val SATURATED_MELTING_LAYER_METERS: Double = 250.0

  fun classifyPhase(
    temperatureC: Double,
    wetBulbC: Double?,
    modelFreezingLevelMeters: Double? = null,
    stationAltitudeMeters: Double = 0.0,
  ): PrecipitationPhase {
    val tw = wetBulbC ?: temperatureC
    return when {
      // Gelicidio (inversione termica): aria sotto zero al suolo ma strato caldo NWP sopra il punto.
      temperatureC <= 0.0 &&
        modelFreezingLevelMeters != null &&
        modelFreezingLevelMeters.isFinite() &&
        modelFreezingLevelMeters > stationAltitudeMeters + 100.0 -> PrecipitationPhase.FREEZING_RAIN_RISK
      tw <= -1.0 -> PrecipitationPhase.DRY_SNOW
      tw <= 0.5 -> PrecipitationPhase.WET_SNOW
      tw <= 1.5 -> PrecipitationPhase.MIXED_SLEET
      else -> PrecipitationPhase.RAIN
    }
  }

  /**
   * Calcola quota zero termico e quota neve per un punto a quota [stationAltitudeMeters].
   * Se [modelFreezingLevelMeters] e' fornito da NWP (es. Open-Meteo `freezing_level_height`)
   * viene usato direttamente come zero termico; altrimenti si stima dal gradiente verticale standard.
   *
   * La quota neve sta tipicamente 200-400 m sotto lo zero termico (fascia di fusione), e scende
   * ulteriormente in aria secca dove la depressione di bulbo umido (`T - Tw`) raffredda i fiocchi.
   */
  fun estimate(
    temperatureC: Double,
    relativeHumidityPercent: Double?,
    stationAltitudeMeters: Double = 0.0,
    modelFreezingLevelMeters: Double? = null,
    modelWetBulbC: Double? = null,
  ): SnowLineEstimate? {
    if (!temperatureC.isFinite() || !stationAltitudeMeters.isFinite()) return null
    val wetBulb = modelWetBulbC?.takeIf { it.isFinite() }
      ?: relativeHumidityPercent?.let { WetBulbTemperature.celsius(temperatureC, it) }

    val modelFl = modelFreezingLevelMeters?.takeIf { it.isFinite() && it >= -500.0 && it <= 12_000.0 }
    val freezingLevel = modelFl ?: (stationAltitudeMeters + (temperatureC / STANDARD_LAPSE_C_PER_KM) * 1_000.0)
      .coerceAtLeast(0.0)

    // In aria secca (T - Tw grande), il raffreddamento evaporativo abbassa la quota neve oltre i 250 m saturi.
    val wetBulbDepression = wetBulb?.let { (temperatureC - it).coerceIn(0.0, 12.0) } ?: 0.0
    val evaporativeDropMeters = (wetBulbDepression / STANDARD_LAPSE_C_PER_KM) * 1_000.0 * 0.55
    val meltingLayer = (SATURATED_MELTING_LAYER_METERS + evaporativeDropMeters).coerceIn(150.0, 900.0)
    val snowLine = (freezingLevel - meltingLayer).coerceAtLeast(0.0)

    return SnowLineEstimate(
      freezingLevelMeters = freezingLevel,
      snowLineMeters = snowLine,
      wetBulbCelsius = wetBulb,
      phaseAtPoint = classifyPhase(temperatureC, wetBulb, modelFl, stationAltitudeMeters),
      fromModelFreezingLevel = modelFl != null,
    )
  }
}
