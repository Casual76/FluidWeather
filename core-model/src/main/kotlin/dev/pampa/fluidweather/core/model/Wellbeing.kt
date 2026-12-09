package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** I tre segnali della scheda «Benessere». */
enum class WellbeingKind { PRESSURE_DROP, TEMPERATURE_SWING, MUGGINESS }

/** Tranquillo, da notare, forte: mai una diagnosi. */
enum class WellbeingLevel { CALM, NOTICEABLE, STRONG }

/** Da dove viene il numero: il barometro del telefono, la previsione, le ore archiviate. */
enum class WellbeingSource { SENSOR, FORECAST, ARCHIVE }

/**
 * Un segnale con il suo numero.
 *
 * [value] dipende dal tipo: per [WellbeingKind.PRESSURE_DROP] la variazione in hPa su tre ore (negativa se cala), per
 * [WellbeingKind.TEMPERATURE_SWING] la differenza fra le massime in °C (con segno: il giorno dopo meno il giorno prima),
 * per [WellbeingKind.MUGGINESS] l'indice di calore in °C all'ora di picco.
 */
data class WellbeingSignal(
  val kind: WellbeingKind,
  val level: WellbeingLevel,
  val value: Double,
  /** Quando: l'inizio delle tre ore del calo, l'ora di picco dell'afa, null per lo sbalzo (riguarda un giorno). */
  val atMillis: Long?,
  val source: WellbeingSource,
  /** L'afa: la temperatura di bulbo umido all'ora di picco. */
  val wetBulbC: Double? = null,
  /** Lo sbalzo: vero se confronta oggi con domani, falso se ieri con oggi. */
  val towardTomorrow: Boolean = false,
)

/** I segnali di cui ci sono i dati, i forti per primi. Vuota = nessun dato, e allora la scheda lo dice. */
data class WellbeingReport(val signals: List<WellbeingSignal>) {
  val hasData: Boolean get() = signals.isNotEmpty()

  fun of(kind: WellbeingKind): WellbeingSignal? = signals.firstOrNull { it.kind == kind }
}

/**
 * Ondata 2c-4a · I segnali utili a chi è sensibile al tempo (cefalea, dolori articolari, caldo), puri e con le soglie
 * scritte. Tono neutro: la scheda dice cosa succede e con quale soglia, non come si starà.
 *
 * - **Calo di pressione**: la variazione su tre ore. Dal barometro del telefono (pendenza robusta di Theil-Sen su 3 h di
 *   `BarometricDynamics`, solo dove il sensore vale) o dalla previsione delle prossime [HORIZON_HOURS] ore; vince il calo
 *   più forte. [PRESSURE_NOTICEABLE_HPA_3H] e [PRESSURE_STRONG_HPA_3H] (il «calo rapido», circa −4 hPa in 3 h).
 * - **Sbalzo termico**: la differenza fra le massime di due giorni (ieri e oggi dall'archivio, oggi e domani dalla
 *   previsione), con la copertura di [DayComparisons.dayMaxC]. [SWING_NOTICEABLE_C] e [SWING_STRONG_C].
 * - **Afa**: l'indice di calore (NWS, Rothfusz) e il bulbo umido (dalla fusione o con la formula di Stull) nelle prossime
 *   [HORIZON_HOURS] ore. Il livello è il più alto dei due.
 */
object Wellbeing {

  const val PRESSURE_NOTICEABLE_HPA_3H: Double = -2.5
  const val PRESSURE_STRONG_HPA_3H: Double = -4.0

  const val SWING_NOTICEABLE_C: Double = 5.0
  const val SWING_STRONG_C: Double = 8.0

  const val HEAT_INDEX_NOTICEABLE_C: Double = 32.0
  const val HEAT_INDEX_STRONG_C: Double = 40.0

  const val WET_BULB_NOTICEABLE_C: Double = 24.0
  const val WET_BULB_STRONG_C: Double = 26.0

  const val HORIZON_HOURS: Int = 24

  fun assess(
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    /** La pendenza robusta su 3 h del barometro (hPa/h), solo se il sensore vale per questo posto. */
    sensorSlope3hHpaPerHour: Double?,
    archive: DayArchive?,
    latitude: Double,
    longitude: Double,
  ): WellbeingReport {
    val signals = listOfNotNull(
      pressureDrop(hours, nowMillis, sensorSlope3hHpaPerHour),
      temperatureSwing(hours, nowMillis, zone, archive, latitude, longitude),
      mugginess(hours, nowMillis),
    )
    // I forti per primi; a parità di livello, l'ordine fisso dei tipi (pressione, sbalzo, afa).
    return WellbeingReport(signals.sortedWith(compareByDescending<WellbeingSignal> { it.level.ordinal }.thenBy { it.kind.ordinal }))
  }

  /**
   * L'indice di calore NWS in °C (Rothfusz, con le due correzioni e la formula semplice sotto gli 80 °F). Null con
   * numeri non finiti.
   */
  fun heatIndexC(temperatureC: Double, relativeHumidityPercent: Double): Double? {
    if (!temperatureC.isFinite() || !relativeHumidityPercent.isFinite()) return null
    val t = temperatureC * 9.0 / 5.0 + 32.0
    val rh = relativeHumidityPercent.coerceIn(0.0, 100.0)
    // La formula semplice di Steadman, che il NWS usa sotto gli 80 °F (media con la temperatura).
    val simple = 0.5 * (t + 61.0 + (t - 68.0) * 1.2 + rh * 0.094)
    val hiF = if ((simple + t) / 2.0 < 80.0) {
      (simple + t) / 2.0
    } else {
      var hi = -42.379 + 2.04901523 * t + 10.14333127 * rh - 0.22475541 * t * rh - 0.00683783 * t * t -
        0.05481717 * rh * rh + 0.00122874 * t * t * rh + 0.00085282 * t * rh * rh - 0.00000199 * t * t * rh * rh
      // Le due correzioni del NWS: aria molto secca fra 80 e 112 °F, molto umida fra 80 e 87 °F.
      if (rh < 13.0 && t in 80.0..112.0) hi -= ((13.0 - rh) / 4.0) * kotlin.math.sqrt((17.0 - abs(t - 95.0)) / 17.0)
      if (rh > 85.0 && t in 80.0..87.0) hi += ((rh - 85.0) / 10.0) * ((87.0 - t) / 5.0)
      hi
    }
    return ((hiF - 32.0) * 5.0 / 9.0).takeIf { it.isFinite() }
  }

  private const val HOUR_MILLIS: Long = 3_600_000L
  private const val THREE_HOURS_MILLIS: Long = 3L * HOUR_MILLIS

  private fun FusedHour.v(variable: String): Double? = values[variable]?.value?.takeIf { it.isFinite() }

  /** Le ore da adesso alle prossime [HORIZON_HOURS] (l'ora in corso compresa). */
  private fun horizon(hours: List<FusedHour>, nowMillis: Long): List<FusedHour> = hours
    .filter { it.timestampMillis + HOUR_MILLIS > nowMillis && it.timestampMillis <= nowMillis + HORIZON_HOURS * HOUR_MILLIS }
    .sortedBy { it.timestampMillis }
    .distinctBy { it.timestampMillis }

  private fun pressureLevel(delta3h: Double): WellbeingLevel = when {
    delta3h <= PRESSURE_STRONG_HPA_3H -> WellbeingLevel.STRONG
    delta3h <= PRESSURE_NOTICEABLE_HPA_3H -> WellbeingLevel.NOTICEABLE
    else -> WellbeingLevel.CALM
  }

  /**
   * Il calo su tre ore: dal sensore (adesso) e dalla previsione (il calo più forte fra due ore fuse a tre ore di distanza
   * nelle prossime [HORIZON_HOURS]). Vince il più forte; a parità, il sensore, che misura invece di prevedere.
   */
  private fun pressureDrop(hours: List<FusedHour>, nowMillis: Long, sensorSlope3h: Double?): WellbeingSignal? {
    val sensor = sensorSlope3h?.takeIf { it.isFinite() }?.let { slope ->
      WellbeingSignal(WellbeingKind.PRESSURE_DROP, pressureLevel(slope * 3.0), slope * 3.0, nowMillis, WellbeingSource.SENSOR)
    }
    val pressure = horizon(hours, nowMillis).mapNotNull { h -> h.v(FusionVariables.PRESSURE_MSL)?.let { h.timestampMillis to it } }.toMap()
    val forecast = pressure.entries
      .mapNotNull { (t, p) -> pressure[t + THREE_HOURS_MILLIS]?.let { later -> t to later - p } }
      .minWithOrNull(compareBy<Pair<Long, Double>> { it.second }.thenBy { it.first })
      ?.let { (t, delta) -> WellbeingSignal(WellbeingKind.PRESSURE_DROP, pressureLevel(delta), delta, t, WellbeingSource.FORECAST) }
    return when {
      sensor == null -> forecast
      forecast == null -> sensor
      forecast.value < sensor.value -> forecast
      else -> sensor
    }
  }

  private fun swingLevel(delta: Double): WellbeingLevel = when {
    abs(delta) >= SWING_STRONG_C -> WellbeingLevel.STRONG
    abs(delta) >= SWING_NOTICEABLE_C -> WellbeingLevel.NOTICEABLE
    else -> WellbeingLevel.CALM
  }

  /**
   * Lo sbalzo fra le massime di due giorni: ieri e oggi (l'archivio dello stesso posto più le ore fuse), oggi e domani
   * (le ore fuse). Vince la differenza più grande; a parità, quella che guarda avanti.
   */
  private fun temperatureSwing(
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    archive: DayArchive?,
    latitude: Double,
    longitude: Double,
  ): WellbeingSignal? {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val archived = archive?.takeIf { it.isNear(latitude, longitude) }?.hours.orEmpty()
      .mapNotNull { h -> h.temperatureC?.takeIf { it.isFinite() }?.let { h.timestampMillis to it } }
      .toMap()
    val fused = hours.mapNotNull { h -> h.v(FusionVariables.TEMPERATURE)?.let { h.timestampMillis to it } }.toMap()
    val merged = archived + fused
    val todayMax = DayComparisons.dayMaxC(merged, today, zone) ?: return null
    val tomorrowMax = DayComparisons.dayMaxC(fused, today.plusDays(1), zone)
    val yesterdayMax = DayComparisons.dayMaxC(archived, today.minusDays(1), zone)
    val forward = tomorrowMax?.let { tomorrow ->
      WellbeingSignal(WellbeingKind.TEMPERATURE_SWING, swingLevel(tomorrow - todayMax), tomorrow - todayMax, null, WellbeingSource.FORECAST, towardTomorrow = true)
    }
    val backward = yesterdayMax?.let { yesterday ->
      WellbeingSignal(WellbeingKind.TEMPERATURE_SWING, swingLevel(todayMax - yesterday), todayMax - yesterday, null, WellbeingSource.ARCHIVE)
    }
    return when {
      forward == null -> backward
      backward == null -> forward
      abs(backward.value) > abs(forward.value) -> backward
      else -> forward
    }
  }

  private fun heatLevel(heatIndex: Double?, wetBulb: Double?): WellbeingLevel {
    val byIndex = when {
      heatIndex == null -> WellbeingLevel.CALM
      heatIndex >= HEAT_INDEX_STRONG_C -> WellbeingLevel.STRONG
      heatIndex >= HEAT_INDEX_NOTICEABLE_C -> WellbeingLevel.NOTICEABLE
      else -> WellbeingLevel.CALM
    }
    val byWetBulb = when {
      wetBulb == null -> WellbeingLevel.CALM
      wetBulb >= WET_BULB_STRONG_C -> WellbeingLevel.STRONG
      wetBulb >= WET_BULB_NOTICEABLE_C -> WellbeingLevel.NOTICEABLE
      else -> WellbeingLevel.CALM
    }
    return maxOf(byIndex, byWetBulb)
  }

  /**
   * L'afa nelle prossime [HORIZON_HOURS]: per ogni ora l'indice di calore e il bulbo umido (quello della fusione, se
   * c'è; altrimenti Stull). Il picco è l'ora col livello più alto, poi con l'indice più alto.
   */
  private fun mugginess(hours: List<FusedHour>, nowMillis: Long): WellbeingSignal? {
    data class Peak(val t: Long, val heatIndex: Double, val wetBulb: Double?, val level: WellbeingLevel)
    val peaks = horizon(hours, nowMillis).mapNotNull { h ->
      val temperature = h.v(FusionVariables.TEMPERATURE) ?: return@mapNotNull null
      // Senza umidità l'afa non si misura: l'ora si salta (la temperatura da sola non è un indice di calore).
      val humidity = h.v(FusionVariables.HUMIDITY) ?: return@mapNotNull null
      val heatIndex = heatIndexC(temperature, humidity) ?: return@mapNotNull null
      val wetBulb = h.v(FusionVariables.WET_BULB) ?: WetBulbTemperature.celsius(temperature, humidity)
      Peak(h.timestampMillis, heatIndex, wetBulb, heatLevel(heatIndex, wetBulb))
    }
    val peak = peaks.maxWithOrNull(compareBy<Peak> { it.level.ordinal }.thenBy { it.heatIndex }.thenByDescending { it.t }) ?: return null
    return WellbeingSignal(WellbeingKind.MUGGINESS, peak.level, peak.heatIndex, peak.t, WellbeingSource.FORECAST, wetBulbC = peak.wetBulb)
  }
}
