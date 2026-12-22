package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FUSED_HOUR_MILLIS
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs

/**
 * Cio' che radar e barometro di qui sanno della pioggia delle prossime due ore, letto a [atMillis].
 *
 * E' l'unica correzione alle ore dei modelli e sta nell'istantanea ([WeatherSnapshot.rain]): Home, pagine, widget, orologio,
 * Aria, notifiche e cartolina leggono [WeatherSnapshot.hoursAt] e trovano lo stesso numero. Si calcola all'istante della
 * lettura, non a quello in cui si guarda: due schermate aperte a dieci minuti di distanza non danno due percentuali.
 * Quando scade ([isValidAt]) valgono per tutti i modelli da soli.
 */
data class RainCorrection(
  val atMillis: Long,
  val point: GeoPoint,
  val radar: RadarReading? = null,
  val verdict: NowcastVerdict? = null,
  val verdictAtMillis: Long? = null,
  val barometerHistoryHours: Double = 0.0,
) {

  /** Chi ha preso l'ora un attimo prima della lettura la vede lo stesso. */
  fun isValidAt(nowMillis: Long): Boolean = isRecent(atMillis, nowMillis)

  /** Una lettura nuova del barometro; il radar di prima resta finche' il suo fotogramma vale. */
  fun withBarometer(nowMillis: Long, verdict: NowcastVerdict?, historyHours: Double): RainCorrection = copy(
    atMillis = nowMillis, radar = radar?.takeIf { it.isUsableAt(nowMillis) },
    verdict = verdict, verdictAtMillis = verdict?.let { nowMillis }, barometerHistoryHours = historyHours,
  )

  /** Una lettura nuova del radar; il verdetto di prima resta finche' vale. */
  fun withRadar(nowMillis: Long, reading: RadarReading?): RainCorrection {
    val current = verdictAtMillis != null && isRecent(verdictAtMillis, nowMillis)
    return copy(atMillis = nowMillis, radar = reading?.takeIf { it.isUsableAt(nowMillis) },
      verdict = verdict.takeIf { current }, verdictAtMillis = verdictAtMillis.takeIf { current })
  }

  /**
   * I passi da cinque minuti dell'ora in corso e di quelle che toccano le due ore di chiunque guardi prima della scadenza.
   * Ogni ora porta **un valore solo**, il piu' alto: i modelli non ne danno di piu', e dentro l'ora si muovono solo i pesi
   * delle fonti. La divide soltanto un cambio visto dal radar.
   */
  internal fun steps(hours: List<FusedHour>): List<ShortRangeRainStep> {
    val steps = ShortRangeRainFusion.fuse(
      nowMillis = atMillis,
      fusedHours = hours,
      radar = radar,
      verdict = verdict,
      barometerHistoryHours = barometerHistoryHours,
      stepMinutes = NextHoursTimelineModel.STEP_MINUTES,
      horizonMinutes = ((COVERED_MILLIS + FUSED_HOUR_MILLIS) / 60_000L).toInt(),
      firstStepMillis = NextHoursTimelineModel.stepStart(atMillis),
    ).filter { (it.hourMillis ?: it.timestampMillis) < atMillis + COVERED_MILLIS }
    val turns = radar?.absoluteEta(atMillis)?.let { listOfNotNull(it.arrivalAtMillis, it.endAtMillis) }.orEmpty()
    return steps.groupBy { step -> (step.hourMillis ?: hourOf(step.timestampMillis)) to turns.count { it <= step.timestampMillis } }
      .values.flatMap { span ->
        val probability = span.maxOf { it.probabilityPercent }
        val rate = span.mapNotNull { it.rateMmPerHour }.maxOrNull()
        span.map { it.copy(probabilityPercent = probability, rateMmPerHour = rate) }
      }
  }

  /** Le ore dei modelli corrette, ognuna con la sua percentuale piu' alta e i suoi millimetri medi. */
  fun applyTo(hours: List<FusedHour>): List<FusedHour> {
    val byHour = steps(hours).groupBy { it.hourMillis }
    return hours.map { hour ->
      val steps = byHour[hour.timestampMillis] ?: return@map hour
      if (steps.none { it.hasProbability }) return@map hour
      fun corrected(variable: String, value: Double) =
        variable to (hour.values[variable]?.copy(value = value) ?: FusedValue(value, emptyList()))
      val rates = steps.mapNotNull { it.rateMmPerHour }
      val shown = hour.copy(
        values = hour.values + corrected(FusionVariables.PRECIP_PROBABILITY, steps.maxOf { it.probabilityPercent }) +
          listOfNotNull(rates.takeIf { it.isNotEmpty() }?.let { corrected(FusionVariables.PRECIPITATION, it.average()) }),
        modelRainLevel = hour.rainLevel,
      )
      // Se la pioggia la vede il radar e i modelli no, il sole non resta sopra un'ora di pioggia: come nel riquadro della Home.
      val unforeseen = shown.rainLevel == RainLevel.LIKELY && hour.rainLevel != RainLevel.LIKELY && hour.kind?.isPrecipitation != true
      if (unforeseen) shown.copy(kind = WeatherKind.RAIN) else shown
    }
  }

  /**
   * Vero se pochi minuti dopo [previous] dice quasi lo stesso: allora si tiene quella di prima. In sorveglianza il ciclo gira
   * ogni minuto, e ogni punto di differenza ridisegnerebbe widget e orologio.
   */
  internal fun saysTheSameAs(previous: RainCorrection, hours: List<FusedHour>): Boolean {
    if (atMillis - previous.atMillis !in 0 until SETTLE_MILLIS) return false
    // Una fonte in piu' o in meno si scrive sempre: con lei cambia quanto durera' la correzione.
    if ((radar == null) != (previous.radar == null) || (verdict == null) != (previous.verdict == null)) return false
    val before = previous.steps(hours).associateBy { it.timestampMillis }
    return steps(hours).all { step ->
      val old = before[step.timestampMillis] ?: return@all false
      abs(step.probabilityPercent - old.probabilityPercent) < SETTLE_PERCENT &&
        step.level == old.level
    }
  }

  internal fun encode(): ByteArray = ByteArrayOutputStream().also { bytes ->
    DataOutputStream(bytes).use { out ->
      out.writeInt(FORMAT)
      out.writeLong(atMillis); out.writeDouble(point.latitude); out.writeDouble(point.longitude)
      out.writeLong(verdictAtMillis ?: -1L); out.writeDouble(barometerHistoryHours)
      out.writeUTF(verdict?.level?.name.orEmpty())
      out.writeInt(verdict?.windows?.size ?: 0)
      verdict?.windows?.forEach { out.writeUTF(it.window); out.writeDouble(it.probability) }
      out.write(radar?.let { RadarAssessmentCodec.encode(RadarAssessmentCodec.Entry(point, atMillis, RadarSample.Ok(it))) } ?: ByteArray(0))
    }
  }.toByteArray()

  companion object {
    private const val FORMAT = 1

    /** Piu' del passo piu' lungo del barometro (mezz'ora): fra un giro e l'altro la correzione non sparisce. */
    const val VALID_MILLIS: Long = 45 * 60_000L

    private const val CLOCK_SLACK_MILLIS: Long = 5 * 60_000L

    /** Una lettura «di domani» e' di quando il telefono era avanti: chissa' quanto e' vecchia davvero. */
    private fun isRecent(atMillis: Long, nowMillis: Long): Boolean = nowMillis - atMillis in -CLOCK_SLACK_MILLIS until VALID_MILLIS

    /** Le due ore del grafico, viste anche all'ultimo minuto utile. */
    private const val COVERED_MILLIS: Long = NextHoursTimelineModel.HORIZON_MINUTES * 60_000L + VALID_MILLIS

    private const val SETTLE_MILLIS: Long = 10 * 60_000L
    private const val SETTLE_PERCENT: Double = 5.0

    private fun hourOf(millis: Long): Long = millis - Math.floorMod(millis, FUSED_HOUR_MILLIS)

    internal fun decode(bytes: ByteArray): RainCorrection? = runCatching {
      DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readInt() == FORMAT)
        val at = input.readLong()
        val point = GeoPoint(input.readDouble(), input.readDouble())
        val verdictAt = input.readLong().takeIf { it >= 0 }
        val history = input.readDouble()
        val level = AlertLevel.entries.firstOrNull { it.name == input.readUTF() }
        val windows = List(input.readInt().also { require(it in 0..8) }) {
          val label = input.readUTF()
          val probability = input.readDouble()
          WindowVerdict(label, probability, probability, probability, emptyList())
        }
        val radar = input.readBytes().takeIf { it.isNotEmpty() }?.let { RadarAssessmentCodec.decode(it)?.sample as? RadarSample.Ok }?.reading
        RainCorrection(at, point, radar, level?.let { NowcastVerdict(windows, it) }, verdictAt, history)
      }
    }.getOrNull()
  }
}
