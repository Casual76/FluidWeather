package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.nowcast.tide.TidalModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * Guardia sul tempo monotono: se due letture consecutive appartengono allo stesso boot e
 * l'orologio di parete e' saltato (NTP o regolazione manuale) di oltre [CLOCK_JUMP_TOLERANCE_MILLIS],
 * il passo fisico vero e' quello monotono, mai il salto fittizio dell'orologio di parete.
 *
 * Distinzione stesso boot vs riavvio:
 * - se entrambi i campioni portano `bootCount` (`Settings.Global.BOOT_COUNT`), il confronto e' esatto;
 * - se `bootCount` manca (record storici/test), si rifiuta il tempo monotono anche quando il boot
 *   stimato del campione corrente (`currentWall - currentMono`) cade dopo `previousWall` (caso del
 *   dispositivo spento a lungo e riacceso con uptime maggiore del precedente).
 */
object MonotonicTime {

  /** Tolleranza oltre la quale uno scarto wall-clock vs monotono indica un salto d'orologio. */
  const val CLOCK_JUMP_TOLERANCE_MILLIS: Long = 60_000L

  /** Limite ragionevole tra due letture nello stesso boot (7 giorni): oltre si presume riavvio. */
  private const val MAX_SAME_BOOT_GAP_MILLIS: Long = 7L * 24 * 3_600_000L

  fun effectiveDeltaMillis(
    previousWallMillis: Long,
    currentWallMillis: Long,
    previousMonoNanos: Long?,
    currentMonoNanos: Long?,
    previousBootCount: Int? = null,
    currentBootCount: Int? = null,
  ): Long {
    val wallDelta = currentWallMillis - previousWallMillis
    if (previousBootCount != null && currentBootCount != null && previousBootCount != currentBootCount) {
      return wallDelta
    }
    if (previousMonoNanos != null && currentMonoNanos != null &&
      previousMonoNanos > 0L && currentMonoNanos > previousMonoNanos
    ) {
      val monoDelta = (currentMonoNanos - previousMonoNanos) / 1_000_000L
      if (monoDelta !in 1L..MAX_SAME_BOOT_GAP_MILLIS) return wallDelta
      if (abs(wallDelta - monoDelta) <= CLOCK_JUMP_TOLERANCE_MILLIS) return wallDelta

      val knownSameBoot = previousBootCount != null && currentBootCount != null && previousBootCount == currentBootCount
      if (!knownSameBoot) {
        // Difesa in profondita' senza bootCount: se il telefono e' stato spento e riacceso,
        // l'istante di avvio stimato (`currentWall - currentMono`) cade dopo il campione precedente.
        val estimatedCurrentBootWall = currentWallMillis - (currentMonoNanos / 1_000_000L)
        if (wallDelta > 0L && estimatedCurrentBootWall >= previousWallMillis - CLOCK_JUMP_TOLERANCE_MILLIS) {
          return wallDelta
        }
      }
      return monoDelta
    }
    return wallDelta
  }
}

/** Regime frontale barico dedotto da pendenze multi-scala e curvatura (`d²P/dt²`). */
enum class BarometricRegime {
  /** Pressione in caduta che accelera verso il basso: fronte o saccatura in rapido avvicinamento. */
  ACCELERATING_FALL,
  /** Calo sinottico regolare. */
  STEADY_FALL,
  /** Curvatura fortemente positiva dopo un calo: minimo / passaggio frontale in atto. */
  TROUGH_PASSING,
  /** Pressione sostanzialmente stabile. */
  STEADY,
  /** Pressione in risalita (miglioramento / promontorio). */
  RISING,
}

/**
 * Dinamica barica robusta (puro JVM, zero Android) calcolata sull'ultimo segmento continuo
 * (dopo qualsiasi `levelStep` non meteorologico) della serie de-tidalizzata:
 * - pendenze robuste di Theil-Sen su scala breve (30-60 min), sinottica (3 h) e larga (6 h);
 * - curvatura `d²P/dt²` (hPa/h²): negativa = calo in accelerazione; positiva = svolta/passaggio minimo.
 */
data class BarometricDynamics(
  val slopeShortHpaPerHour: Double?,
  val slope3hHpaPerHour: Double?,
  val slope6hHpaPerHour: Double?,
  val curvatureHpaPerHour2: Double?,
  val regime: BarometricRegime,
  val segmentPointCount: Int,
  val clockJumpCorrectedCount: Int = 0,
) {

  companion object {
    private const val MIN_SHORT_SPAN_HOURS = 0.35 // ~21 min
    private const val SHORT_WINDOW_HOURS = 1.0
    private const val MIN_3H_SPAN_HOURS = 1.5
    private const val WINDOW_3H_HOURS = 3.0
    private const val MIN_6H_SPAN_HOURS = 3.5
    private const val WINDOW_6H_HOURS = 6.0
    private const val MAX_THEIL_SEN_POINTS = 48

    fun compute(cleaned: List<CleanPoint>, tide: TidalModel): BarometricDynamics? {
      if (cleaned.size < 2) return null

      // Lavora SOLO sull'ultimo segmento continuo dopo l'ultimo levelStep: cambi di piano/quota
      // non devono mai inquinare pendenze e curvatura sinottiche.
      val lastStepIdx = cleaned.indexOfLast { it.levelStep }
      val segment = if (lastStepIdx >= 0) cleaned.subList(lastStepIdx, cleaned.size) else cleaned
      if (segment.size < 2) return null

      // Ricostruisce ascissa temporale relativa continua (ore rispetto all'ultimo punto, <= 0),
      // correggendo eventuali salti di wall-clock con il tempo monotono quando presente.
      var clockCorrections = 0
      val dtHours = DoubleArray(segment.size)
      for (i in 1 until segment.size) {
        val prev = segment[i - 1]
        val curr = segment[i]
        val wallDelta = curr.timestampMillis - prev.timestampMillis
        val effectiveDelta = MonotonicTime.effectiveDeltaMillis(
          previousWallMillis = prev.timestampMillis,
          currentWallMillis = curr.timestampMillis,
          previousMonoNanos = prev.elapsedRealtimeNanos,
          currentMonoNanos = curr.elapsedRealtimeNanos,
          previousBootCount = prev.bootCount,
          currentBootCount = curr.bootCount,
        )
        if (effectiveDelta != wallDelta) clockCorrections++
        dtHours[i] = dtHours[i - 1] + (effectiveDelta.coerceAtLeast(0L) / 3_600_000.0)
      }
      val endHours = dtHours.last()
      val series = segment.indices.map { i ->
        val tRel = dtHours[i] - endHours // <= 0.0 (0.0 = latest)
        val pDetided = segment[i].seaLevelPressureHpa - tide.tideAt(segment[i].timestampMillis)
        tRel to pDetided
      }

      val slopeShort = theilSenSlope(series, SHORT_WINDOW_HOURS, MIN_SHORT_SPAN_HOURS)
      val slope3h = theilSenSlope(series, WINDOW_3H_HOURS, MIN_3H_SPAN_HOURS)
      val slope6h = theilSenSlope(series, WINDOW_6H_HOURS, MIN_6H_SPAN_HOURS)

      // Curvatura d²P/dt²: confronto fra pendenza recente e pendenza precedente sullo stesso segmento.
      val curvature = estimateCurvature(series, slopeShort, slope3h, slope6h)
      val regime = classifyRegime(slopeShort, slope3h, curvature)

      return BarometricDynamics(
        slopeShortHpaPerHour = slopeShort,
        slope3hHpaPerHour = slope3h,
        slope6hHpaPerHour = slope6h,
        curvatureHpaPerHour2 = curvature,
        regime = regime,
        segmentPointCount = segment.size,
        clockJumpCorrectedCount = clockCorrections,
      )
    }

    /**
     * Pendenza mediana di Theil-Sen su tutte le coppie di punti nella finestra `[-windowHours, 0]`:
     * resistente fino al ~29% di outlier isolati senza farsi trascinare da un singolo glitch.
     */
    internal fun theilSenSlope(
      series: List<Pair<Double, Double>>,
      windowHours: Double,
      minSpanHours: Double,
    ): Double? {
      val inWindow = series.filter { it.first >= -windowHours - 0.05 }
      if (inWindow.size < 2) return null
      val span = inWindow.last().first - inWindow.first().first
      if (span < minSpanHours) return null

      // Subcampiona uniformemente se ci sono troppe letture fitte (es. monitoraggio continuo),
      // cosi' il costo resta O(48^2) ~ 1.100 coppie anche con raffiche ravvicinate.
      val pts = if (inWindow.size <= MAX_THEIL_SEN_POINTS) {
        inWindow
      } else {
        val step = (inWindow.size - 1).toDouble() / (MAX_THEIL_SEN_POINTS - 1)
        List(MAX_THEIL_SEN_POINTS) { idx -> inWindow[(idx * step).toInt().coerceIn(0, inWindow.lastIndex)] }
      }

      val slopes = ArrayList<Double>(pts.size * (pts.size - 1) / 2)
      for (i in pts.indices) {
        for (j in i + 1 until pts.size) {
          val dt = pts[j].first - pts[i].first
          if (dt >= 0.05) { // almeno 3 minuti tra la coppia per evitare amplificazione del rumore
            val s = (pts[j].second - pts[i].second) / dt
            if (s.isFinite()) slopes += s
          }
        }
      }
      if (slopes.isEmpty()) return null
      slopes.sort()
      val mid = slopes.size / 2
      return if (slopes.size % 2 == 1) slopes[mid] else (slopes[mid - 1] + slopes[mid]) / 2.0
    }

    private fun estimateCurvature(
      series: List<Pair<Double, Double>>,
      slopeShort: Double?,
      slope3h: Double?,
      slope6h: Double?,
    ): Double? {
      // Prima scelta: pendenza nell'ultima 1.5h vs pendenza fra -3h e -1.5h (separazione 1.5h -> d²P/dt²).
      val recent = series.filter { it.first >= -1.55 }
      val prior = series.filter { it.first in -3.05..-1.45 }
      val sRecent = theilSenSlope(recent, 1.6, 0.4)
      val sPrior = theilSenSlope(prior, 3.1, 0.4)
      if (sRecent != null && sPrior != null) {
        val midRecent = (recent.first().first + recent.last().first) / 2.0
        val midPrior = (prior.first().first + prior.last().first) / 2.0
        val dtMid = (midRecent - midPrior).coerceAtLeast(0.5)
        return (sRecent - sPrior) / dtMid
      }
      // Centri finestra: ultima 1 h (-0,5 h) vs ultime 3 h (-1,5 h) -> separazione 1,0 h.
      if (slopeShort != null && slope3h != null) return (slopeShort - slope3h) / 1.0
      // Centri finestra: ultime 3 h (-1,5 h) vs ultime 6 h (-3,0 h) -> separazione 1,5 h.
      if (slope3h != null && slope6h != null) return (slope3h - slope6h) / 1.5
      return null
    }

    private fun classifyRegime(
      slopeShort: Double?,
      slope3h: Double?,
      curvature: Double?,
    ): BarometricRegime {
      val lead = slope3h ?: slopeShort ?: return BarometricRegime.STEADY
      return when {
        lead <= -0.35 && (curvature != null && curvature <= -0.30) -> BarometricRegime.ACCELERATING_FALL
        (slope3h != null && slope3h <= -0.35) && (curvature != null && curvature >= 0.35) -> BarometricRegime.TROUGH_PASSING
        lead <= -0.35 -> BarometricRegime.STEADY_FALL
        lead >= 0.35 -> BarometricRegime.RISING
        else -> BarometricRegime.STEADY
      }
    }
  }
}

/**
 * Forzatura orografica da vento contro versante (`w_oro = v * slope * cos(windFrom - aspect)`):
 * positiva = sollevamento orografico sopravvento (stau, intensifica pioggia/neve locale);
 * negativa = subsidenza sottovento (foehn, inibisce precipitazioni).
 */
object OrographicForcing {

  /**
   * Restituisce la velocita' verticale orografica stimata (m/s).
   *
   * @param windSpeedKmh velocita' del vento (km/h, >= 0)
   * @param windDirectionFromDeg direzione di provenienza del vento (gradi meteo: 0=N, 90=E, 180=S, 270=W)
   * @param slopeAspectDeg orientamento del versante (direzione verso cui guarda la discesa, gradi)
   * @param terrainSlopeGradient pendenza media del rilievo (`rise/run`, es. 0.08 per 8%)
   */
  fun verticalVelocityMps(
    windSpeedKmh: Double,
    windDirectionFromDeg: Double,
    slopeAspectDeg: Double,
    terrainSlopeGradient: Double,
  ): Double? {
    if (!windSpeedKmh.isFinite() || windSpeedKmh < 0.0 ||
      !windDirectionFromDeg.isFinite() ||
      !slopeAspectDeg.isFinite() ||
      !terrainSlopeGradient.isFinite() || terrainSlopeGradient < 0.0
    ) {
      return null
    }
    val windMs = windSpeedKmh / 3.6
    // Quando il vento soffia DAL verso in cui guarda il versante (`windFrom == aspect`), risale il pendio.
    val angleRad = (windDirectionFromDeg - slopeAspectDeg) * PI / 180.0
    return windMs * terrainSlopeGradient.coerceAtMost(1.0) * cos(angleRad)
  }
}
