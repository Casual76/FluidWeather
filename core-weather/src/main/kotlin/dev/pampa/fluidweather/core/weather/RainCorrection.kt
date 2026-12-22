package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FUSED_HOUR_MILLIS
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSafety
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
 * Cio' che radar e barometro di qui sanno della pioggia delle prossime ore, letto a [atMillis].
 *
 * E' l'unica correzione alle ore dei modelli e sta nell'istantanea ([WeatherSnapshot.rain]): Home, pagine, widget, orologio,
 * Aria, notifiche e cartolina leggono [WeatherSnapshot.hoursAt] e trovano lo stesso numero. Si calcola all'istante della
 * lettura, non a quello in cui si guarda: due schermate aperte a dieci minuti di distanza non danno due percentuali.
 *
 * Ogni fonte vale fino alla **sua** scadenza, chiunque scriva dopo di lei; quando sono scadute tutte valgono per tutti i
 * modelli da soli. Un'ora finita resta com'era quando e' finita ([past]), con la pioggia che il radar ci ha visto cadere.
 */
data class RainCorrection(
  val atMillis: Long,
  val point: GeoPoint,
  val radar: RadarReading? = null,
  val verdict: NowcastVerdict? = null,
  val verdictAtMillis: Long = 0L,
  val barometerHistoryHours: Double = 0.0,
  /** Quando si e' letto [radar]: ogni lettura dopo la sua lo trova piu' vecchio, e pesa di meno. */
  val radarAtMillis: Long = 0L,
  /**
   * Le ore gia' finite, corrette da letture che non ci sono piu': non tornano ai numeri dei modelli. In coda puo' esserci
   * quella in corso, con la sola pioggia che il radar ci ha gia' visto cadere ([fallenBy]).
   */
  val past: List<SensedHour> = emptyList(),
  /** L'ultima lettura, se diceva quasi lo stesso: i numeri restano questi, la scadenza e' la sua. */
  val confirmedBy: RainCorrection? = null,
) {

  private val last: RainCorrection get() = confirmedBy ?: this

  // Vale dalla prima lettura alla scadenza dell'ultima. Una lettura «di domani» e' di quando il telefono era avanti: chissa'
  // quanto e' vecchia davvero. Chi ha preso l'ora un attimo prima della lettura invece la vede lo stesso.
  private fun radarAlive(nowMillis: Long): Boolean {
    val until = (last.radar ?: return false).frameTimeMillis + RADAR_VALID_MILLIS
    return radar != null && nowMillis in radar.frameTimeMillis - CLOCK_SLACK_MILLIS..until
  }

  private fun verdictAlive(nowMillis: Long): Boolean = verdict != null && last.verdict != null &&
    nowMillis in verdictAtMillis - CLOCK_SLACK_MILLIS until last.verdictAtMillis + VERDICT_VALID_MILLIS

  /** Le sole fonti che valgono ancora a [nowMillis]; null se non ce n'e'. */
  fun aliveAt(nowMillis: Long): RainCorrection? {
    if (nowMillis < atMillis - CLOCK_SLACK_MILLIS) return null
    return copy(radar = radar.takeIf { radarAlive(nowMillis) }, verdict = verdict.takeIf { verdictAlive(nowMillis) },
      past = emptyList(), confirmedBy = null).takeIf { it.radar != null || it.verdict != null }
  }

  /**
   * L'ultimo fotogramma vede piovere qui, e non dice che a [nowMillis] ha gia' smesso. Vale finche' vale lui, o [maxAgeMillis]:
   * per dire «piove» e non «prevista» ce ne vuole uno di [RadarSafety.MAX_FRAME_AGE_MILLIS].
   */
  fun radarSeesRain(nowMillis: Long, maxAgeMillis: Long = RADAR_VALID_MILLIS): Boolean {
    val radar = last.radar?.takeIf { last.radarAlive(nowMillis) && it.rainingNow } ?: return false
    return nowMillis - radar.frameTimeMillis <= maxAgeMillis && radar.absoluteEta(last.radarAtMillis)?.endAtMillis?.let { it <= nowMillis } != true
  }

  /** Una lettura nuova del barometro; il radar di prima resta finche' il suo fotogramma vale. */
  fun withBarometer(nowMillis: Long, verdict: NowcastVerdict?, historyHours: Double): RainCorrection {
    val radar = last.radar.takeIf { last.radarAlive(nowMillis) }
    return last.copy(
      atMillis = nowMillis, radar = radar, radarAtMillis = if (radar == null) 0L else last.radarAtMillis,
      verdict = verdict, verdictAtMillis = nowMillis, barometerHistoryHours = historyHours, past = emptyList(),
    )
  }

  /** Una lettura nuova del radar; il verdetto di prima resta finche' vale. Se non e' buona resta anche il radar di prima. */
  fun withRadar(nowMillis: Long, reading: RadarReading?): RainCorrection {
    val fresh = reading?.takeIf { it.isUsableAt(nowMillis) }
    val radar = fresh ?: last.radar.takeIf { last.radarAlive(nowMillis) }
    return last.copy(
      atMillis = nowMillis, radar = radar, radarAtMillis = if (fresh != null) nowMillis else if (radar == null) 0L else last.radarAtMillis,
      verdict = last.verdict.takeIf { last.verdictAlive(nowMillis) }, past = emptyList(),
    )
  }

  /**
   * I passi da cinque minuti dell'ora in corso e di quelle che le fonti raggiungono. Ogni ora porta **un valore solo**, il
   * piu' alto: i modelli non ne danno di piu', e dentro l'ora si muovono solo i pesi delle fonti. La divide soltanto un cambio
   * visto dal radar.
   */
  internal fun steps(hours: List<FusedHour>): List<ShortRangeRainStep> {
    val steps = ShortRangeRainFusion.fuse(
      nowMillis = atMillis,
      fusedHours = hours,
      radar = radar,
      radarAtMillis = radarAtMillis,
      verdict = verdict,
      verdictAtMillis = verdictAtMillis,
      barometerHistoryHours = barometerHistoryHours,
      stepMinutes = NextHoursTimelineModel.STEP_MINUTES,
      horizonMinutes = ((COVERED_MILLIS + FUSED_HOUR_MILLIS) / 60_000L).toInt(),
      firstStepMillis = NextHoursTimelineModel.stepStart(atMillis),
    ).filter { (it.hourMillis ?: it.timestampMillis) < atMillis + COVERED_MILLIS }
    val turns = radar?.absoluteEta(radarAtMillis)?.let { listOfNotNull(it.arrivalAtMillis, it.endAtMillis) }.orEmpty()
    return steps.groupBy { step -> (step.hourMillis ?: hourOf(step.timestampMillis)) to turns.count { it <= step.timestampMillis } }
      .values.flatMap { span ->
        val probability = span.maxOf { it.probabilityPercent }
        val withoutBarometer = span.maxOf { it.percentWithoutBarometer }
        val rate = span.mapNotNull { it.rateMmPerHour }.maxOrNull()
        span.map { it.copy(probabilityPercent = probability, percentWithoutBarometer = withoutBarometer, rateMmPerHour = rate) }
      }
  }

  /** Le ore dei modelli come si vedono a [nowMillis], ognuna con la sua percentuale piu' alta e i suoi millimetri medi. */
  fun applyTo(hours: List<FusedHour>, nowMillis: Long): List<FusedHour> {
    val read = readAt(hours, nowMillis)
    val fallen = fallenBy(nowMillis, hours, toHourEnd = true)
    return hours.map { hour ->
      val steps = read[hour.timestampMillis]
      val was = fallen[hour.timestampMillis]
      fun shown(rain: SensedHour?) = rain?.let(hour::sensed) ?: hour
      when {
        hour.timestampMillis + FUSED_HOUR_MILLIS <= nowMillis -> shown(highest(steps?.forDay(hour), was))
        was == null -> shown(steps?.sensed())
        else -> shown(steps?.sensed()).copy(soFar = shown(highest(steps?.forDay(hour), was)))
      }
    }
  }

  private fun List<ShortRangeRainStep>.sensed(mm: Double? = meanRate()) = SensedHour(
    hourMillis = first().hourMillis!!,
    percent = if (any { it.hasProbability }) maxOf { it.probabilityPercent } else null,
    percentWithoutBarometer = if (any { it.hasProbability }) maxOf { it.percentWithoutBarometer } else null,
    mm = mm,
  )

  /** Quest'ora per la giornata: la pioggia che il radar vede qui non e' un'intensita' per tutta l'ora, la conta [fallenBy]. */
  private fun List<ShortRangeRainStep>.forDay(model: FusedHour) =
    sensed(filterNot { it.radarSeesRain }.meanRate() ?: model.values[FusionVariables.PRECIPITATION]?.value)

  /** La media di valori uguali non e' sempre quel valore: 0,2 mm diventerebbero 0,19999, un livello sotto. */
  private fun List<ShortRangeRainStep>.meanRate(): Double? =
    mapNotNull { it.rateMmPerHour }.let { rates -> rates.distinct().singleOrNull() ?: rates.takeIf { it.isNotEmpty() }?.average() }

  /** Per ogni ora corretta, i passi delle fonti vive adesso o, se e' finita, di quelle vive alla sua fine. */
  private fun readAt(hours: List<FusedHour>, nowMillis: Long): Map<Long, List<ShortRangeRainStep>> {
    val byAlive = HashMap<Pair<Boolean, Boolean>, Map<Long?, List<ShortRangeRainStep>>>()
    return hours.mapNotNull { hour ->
      val alive = aliveAt(minOf(nowMillis, hour.timestampMillis + FUSED_HOUR_MILLIS - 1)) ?: return@mapNotNull null
      byAlive.getOrPut((alive.radar != null) to (alive.verdict != null)) { alive.steps(hours).groupBy { it.hourMillis } }[hour.timestampMillis]
        ?.let { hour.timestampMillis to it }
    }.toMap()
  }

  /**
   * Questa correzione al posto di [previous], letta sulle stesse ore. Se i numeri sono quasi gli stessi restano quelli di
   * prima e si allunga solo la loro scadenza: a dati fermi non cambia niente e non si ridisegna niente.
   */
  internal fun after(previous: RainCorrection, hours: List<FusedHour>): RainCorrection {
    if (listOfNotNull(radar, verdict, previous.radar, previous.verdict).isEmpty()) return previous
    if (saysTheSameAs(previous, hours)) return previous.copy(confirmedBy = this)
    val read = previous.readAt(hours, atMillis)
    val fallen = previous.fallenBy(atMillis, hours)
    val finished = hours.filter { it.timestampMillis + FUSED_HOUR_MILLIS in atMillis - PAST_MILLIS..atMillis }
      .mapNotNull { highest(read[it.timestampMillis]?.forDay(it), fallen[it.timestampMillis]) }
    return copy(past = finished.sortedBy { it.hourMillis } + listOfNotNull(hours.hourContaining(atMillis)?.let { fallen[it.timestampMillis] }))
  }

  /**
   * La pioggia che il radar ha visto cadere in ogni ora fino a [nowMillis], con quella gia' contata in [past]: millimetri caduti,
   * non un'intensita'. [toHourEnd]: con quella che ci si aspetta ancora nell'ora in corso.
   */
  private fun fallenBy(nowMillis: Long, hours: List<FusedHour>, toHourEnd: Boolean = false): Map<Long, SensedHour> {
    val already = past.associateBy { it.hourMillis }
    if (radar == null) return already
    val end = hours.hourContaining(nowMillis)?.takeIf { toHourEnd }?.let { it.timestampMillis + FUSED_HOUR_MILLIS } ?: nowMillis
    // Di ogni passo conta solo il tratto fra questa lettura e la prossima: con la Home aperta si rilegge ogni minuto.
    fun minutes(step: ShortRangeRainStep) =
      (minOf(end, step.timestampMillis + STEP_MILLIS) - maxOf(atMillis, step.timestampMillis)).coerceAtLeast(0L) / 60_000.0
    val seen = steps(hours).filter { it.radarSeesRain && it.hourMillis != null && minutes(it) > 0.0 && radarAlive(minOf(it.timestampMillis, nowMillis)) }
    return already + seen.groupBy { it.hourMillis!! }.mapValues { (hour, steps) ->
      val before = already[hour]
      highest(steps.sensed((before?.mm ?: 0.0) + steps.sumOf { (it.rateMmPerHour ?: 0.0) * minutes(it) / 60.0 }), before)!!
    }
  }

  private fun saysTheSameAs(previous: RainCorrection, hours: List<FusedHour>): Boolean {
    val before = previous.aliveAt(atMillis) ?: return false
    // Una fonte in piu' o in meno si scrive sempre, anche se e' solo scaduta: chi ha disegnato quando valeva deve saperlo.
    if ((radar == null) != (previous.radar == null) || (verdict == null) != (previous.verdict == null)) return false
    // Dove la lettura di prima non arrivava si leggevano i modelli.
    val shown = copy(radar = null, verdict = null).steps(hours).associateBy { it.timestampMillis } + before.steps(hours).associateBy { it.timestampMillis }
    return steps(hours).all { step ->
      val then = shown[step.timestampMillis] ?: return@all false
      abs(step.probabilityPercent - then.probabilityPercent) < SETTLE_PERCENT && step.level == then.level &&
        abs((step.rateMmPerHour ?: 0.0) - (then.rateMmPerHour ?: 0.0)) < RainLevels.MEASURABLE_MM
    }
  }

  internal fun encode(): ByteArray = ByteArrayOutputStream().also { bytes ->
    DataOutputStream(bytes).use { out ->
      out.writeInt(FORMAT)
      out.writeInt(past.size)
      past.forEach { hour ->
        out.writeLong(hour.hourMillis)
        listOf(hour.percent, hour.percentWithoutBarometer, hour.mm).forEach { out.writeDouble(it ?: Double.NaN) }
      }
      out.writeReading(this)
      out.writeBoolean(confirmedBy != null)
      confirmedBy?.let { out.writeReading(it) }
    }
  }.toByteArray()

  companion object {
    private const val FORMAT = 2

    /** Piu' del passo piu' lungo del barometro (mezz'ora): fra un giro e l'altro la correzione non sparisce. */
    const val VERDICT_VALID_MILLIS: Long = 45 * 60_000L

    /**
     * Fin quando un fotogramma del radar corregge le ore: come il barometro, o fra un giro e l'altro la risposta andrebbe e
     * verrebbe. Il suo peso intanto cala da se'. «Piove adesso» invece lo si dice solo con un fotogramma di venti minuti al
     * massimo ([RadarSafety.MAX_FRAME_AGE_MILLIS]): dopo, e' una previsione.
     */
    const val RADAR_VALID_MILLIS: Long = 45 * 60_000L

    private const val CLOCK_SLACK_MILLIS: Long = 5 * 60_000L

    private const val STEP_MILLIS: Long = NextHoursTimelineModel.STEP_MINUTES * 60_000L

    /** Fin dove arriva la fonte che guarda piu' avanti. */
    private const val COVERED_MILLIS: Long = ShortRangeRainFusion.BAROMETER_MINUTES * 60_000L

    /** Le ore finite servono finche' contano in «oggi»: il giorno piu' lungo ha 25 ore. */
    private const val PAST_MILLIS: Long = 25 * FUSED_HOUR_MILLIS

    private const val SETTLE_PERCENT: Double = 5.0

    private const val MAX_RADAR_BYTES = 1 shl 16

    private fun hourOf(millis: Long): Long = millis - Math.floorMod(millis, FUSED_HOUR_MILLIS)

    internal fun decode(bytes: ByteArray): RainCorrection? = runCatching {
      DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        fun number() = input.readDouble().takeIf { it.isFinite() }
        require(input.readInt() == FORMAT)
        val past = List(input.readInt().also { require(it in 0..48) }) { SensedHour(input.readLong(), number(), number(), number()) }
        val reading = input.readReading()
        reading.copy(past = past, confirmedBy = if (input.readBoolean()) input.readReading() else null)
      }
    }.getOrNull()

    private fun DataOutputStream.writeReading(rain: RainCorrection) {
      writeLong(rain.atMillis); writeDouble(rain.point.latitude); writeDouble(rain.point.longitude)
      writeLong(rain.verdictAtMillis); writeDouble(rain.barometerHistoryHours)
      writeUTF(rain.verdict?.level?.name.orEmpty())
      writeInt(rain.verdict?.windows?.size ?: 0)
      rain.verdict?.windows?.forEach { writeUTF(it.window); writeDouble(it.probability) }
      val radar = rain.radar?.let { RadarAssessmentCodec.encode(RadarAssessmentCodec.Entry(rain.point, rain.radarAtMillis, RadarSample.Ok(it))) } ?: ByteArray(0)
      writeInt(radar.size); write(radar)
    }

    private fun DataInputStream.readReading(): RainCorrection {
      val at = readLong()
      val point = GeoPoint(readDouble(), readDouble())
      val verdictAt = readLong()
      val history = readDouble()
      val name = readUTF()
      val windows = List(readInt().also { require(it in 0..8) }) {
        val label = readUTF()
        val probability = readDouble()
        WindowVerdict(label, probability, probability, probability, emptyList())
      }
      val radar = ByteArray(readInt().also { require(it in 0..MAX_RADAR_BYTES) }).also(::readFully).takeIf { it.isNotEmpty() }
        ?.let(RadarAssessmentCodec::decode)
      return RainCorrection(at, point, (radar?.sample as? RadarSample.Ok)?.reading, AlertLevel.entries.firstOrNull { it.name == name }?.let { NowcastVerdict(windows, it) },
        verdictAt, history, radarAtMillis = radar?.savedAt ?: 0L)
    }
  }
}

/** La pioggia di un'ora con radar e barometro gia' dentro; null dove i modelli non danno quel numero. */
data class SensedHour(val hourMillis: Long, val percent: Double?, val percentWithoutBarometer: Double?, val mm: Double?)

private fun highest(a: SensedHour?, b: SensedHour?): SensedHour? {
  if (a == null || b == null) return a ?: b
  fun most(x: Double?, y: Double?) = listOfNotNull(x, y).maxOrNull()
  return SensedHour(a.hourMillis, most(a.percent, b.percent), most(a.percentWithoutBarometer, b.percentWithoutBarometer), most(a.mm, b.mm))
}

private fun FusedHour.sensed(rain: SensedHour): FusedHour {
  fun corrected(variable: String, value: Double) = variable to (values[variable]?.copy(value = value) ?: FusedValue(value, emptyList()))
  val shown = copy(values = values + listOfNotNull(
    rain.percent?.let { corrected(FusionVariables.PRECIP_PROBABILITY, it) }, rain.mm?.let { corrected(FusionVariables.PRECIPITATION, it) },
  ))
  val withoutBarometer = RainLevels.of(rain.percentWithoutBarometer, rain.mm, kind)
  fun unforeseen(level: RainLevel) = level == RainLevel.LIKELY && rainLevel != RainLevel.LIKELY
  return shown.copy(
    // Se la pioggia la vedono i sensori e i modelli no, il sole non resta sopra un'ora di pioggia: come nel riquadro della Home.
    kind = if (unforeseen(shown.rainLevel) && kind?.isPrecipitation != true) WeatherKind.RAIN else kind,
    levelWithoutBarometer = withoutBarometer,
    beforeSensors = takeUnless { unforeseen(withoutBarometer) },
  )
}
