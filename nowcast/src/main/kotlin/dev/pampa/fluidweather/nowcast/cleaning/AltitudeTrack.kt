package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.nowcast.acquisition.AggregatedPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Da dove viene la quota con cui si riduce al mare. */
enum class AltitudeSource {
  /** Misurata in quel posto. */
  MEASURED,

  /** Quella di un posto misurato, piu' il dislivello del terreno fra i due. */
  TERRAIN,

  UNKNOWN,
}

/**
 * Il righello di una misura. Fra due posti a quota misurata ce n'e' uno solo, quello del mare ([SEA]). Ogni altro posto ha
 * il suo, e lo scarto lo impara il filtro quando ci si arriva ([PressureKalmanFilter]): quanto manca a cio' che la pressione
 * segnava prima. Tornando si ritrova il righello di prima, e quel che resta e' il tempo che e' passato.
 */
data class Datum(
  val id: Int = 0,
  /** Il righello rispetto a cui si conosce il dislivello. */
  val from: Int = 0,
  /** Quanto puo' sbagliare quel dislivello, in hPa: di piu' non e' quota, e' tempo. Infinito se non se ne sa niente. */
  val slackHpa: Double = 0.0,
) {
  companion object {
    val SEA = Datum()
  }
}

/** La quota di riduzione di ogni punto; da dove viene, col suo righello e il numero del soggiorno. */
internal class AltitudeTrack(val meters: DoubleArray, val stays: List<Triple<Int, AltitudeSource, Datum>>)

/**
 * Trova la quota di ogni punto, un soggiorno alla volta: i punti di fila entro tre chilometri dal primo.
 *
 * Nell'ordine: quella misurata li' (adesso, in un soggiorno di prima, o quella che il barometro ricorda di casa), poi il
 * dislivello del terreno da un posto noto, poi niente. Dentro un soggiorno la quota misurata fa da mediana mobile con
 * isteresi: il ballonzolamento del GPS sparisce, un piano diverso si segue.
 */
internal class AltitudeTracker(private val stepMeters: Double, private val medianWindowMillis: Long) {

  private class Stay(val from: Int, val until: Int, val places: List<Pair<Double, Double>>, val ground: GroundPoint?) {
    var source = AltitudeSource.UNKNOWN
    var datum = Datum.SEA
    /** La quota all'arrivo e quella alla partenza. */
    var first = 0.0
    var last = 0.0

    fun settle(altitude: Double, source: AltitudeSource, datum: Datum = Datum.SEA) {
      first = altitude
      last = altitude
      this.source = source
      this.datum = datum
    }

    /** Lo stesso punto; senza coordinate non si sa. */
    fun isSpot(other: Stay): Boolean = places.any { a -> other.places.any { b -> distanceKm(a, b) <= SPOT_KM } }
  }

  /** [reference]: la quota che il barometro ricorda, misurata in [referencePlace] (null se non si sa dove). */
  fun track(
    points: List<AggregatedPoint>,
    altitudes: List<Double?>,
    reference: Double?,
    referencePlace: Pair<Double, Double>?,
    grounds: List<GroundPoint>,
  ): AltitudeTrack {
    val stays = staysOf(points, grounds)
    val home = if (reference == null || referencePlace == null) null else listOf(referencePlace).let { Stay(0, -1, it, groundNear(grounds, it)) }
      ?.apply { settle(reference, AltitudeSource.MEASURED) }
    val meters = DoubleArray(points.size)
    stays.forEachIndexed { index, stay ->
      val near = (stay.from..stay.until).map { around(points, it, stay).filter { i -> altitudes[i] != null } }
      val local = near.map { seen -> CalibrationMath.median(seen.map { altitudes[it]!! }) }
      val measured = local.firstNotNullOfOrNull { it }
      val before = listOfNotNull(home) + stays.subList(0, index)
      val noted = before.filter { it.source == AltitudeSource.MEASURED }
      // La serie comincia dalla quota che il barometro ricorda, finche' niente dice che e' un altro posto: cosi' e' la
      // stessa a ogni giro, anche quando la finestra scorre.
      val remembered = reference?.takeIf { index == 0 && (home == null || stay.places.isEmpty() || home.isSpot(stay)) }
      val here = noted.lastOrNull { it.isSpot(stay) }
      val seen = before.lastOrNull { it.source != AltitudeSource.MEASURED && it.isSpot(stay) }
      when {
        remembered != null && (measured != null || home != null || stay.places.isEmpty()) -> stay.settle(remembered, AltitudeSource.MEASURED)
        index == 0 && reference == null && measured != null ->
          stay.settle(local.first() ?: CalibrationMath.median(altitudes.subList(stay.from, stay.until + 1).filterNotNull())!!, AltitudeSource.MEASURED)
        measured != null -> stay.settle(noted.lastOrNull()?.last?.takeIf { abs(it - measured) <= stepMeters } ?: measured, AltitudeSource.MEASURED)
        here != null -> stay.settle(here.last, AltitudeSource.MEASURED)
        seen != null -> stay.settle(seen.first, seen.source, seen.datum)
        else -> settleOnGround(stay, before, id = index + 1, unknown = before.lastOrNull()?.last ?: reference ?: 0.0)
      }
      for (i in stay.from..stay.until) {
        val now = local[i - stay.from]
        val own = altitudes[i]
        // In salita la mediana resta indietro di cento metri: se il barometro la conferma vale la quota di adesso.
        if (own != null && isClimb(points, altitudes, near[i - stay.from])) stay.last = own
        else if (now != null && abs(now - stay.last) > stepMeters) stay.last = now
        meters[i] = stay.last
      }
    }
    return AltitudeTrack(meters, stays.flatMapIndexed { index, stay -> List(stay.until - stay.from + 1) { Triple(index, stay.source, stay.datum) } })
  }

  /** Il dislivello dal posto noto piu' recente; se il terreno non basta, un righello di cui non si sa niente. */
  private fun settleOnGround(stay: Stay, before: List<Stay>, id: Int, unknown: Double) {
    val anchors = before.filter { it.ground != null }
    val anchor = anchors.lastOrNull { it.source == AltitudeSource.MEASURED } ?: anchors.lastOrNull()
    if (stay.ground == null || anchor == null) {
      return stay.settle(unknown, AltitudeSource.UNKNOWN, Datum(id, slackHpa = Double.POSITIVE_INFINITY))
    }
    val rise = stay.ground.elevationMeters - anchor.ground!!.elevationMeters
    val position = max(stay.ground.errorMeters, anchor.ground.errorMeters)
    val error = FLOOR_METERS + abs(rise) * min(1.0, SLOPE_SHARE + position / SLOPE_REACH_METERS)
    val enough = error <= MAX_ERROR_METERS
    stay.settle(
      anchor.last + rise,
      if (enough && anchor.source != AltitudeSource.UNKNOWN) AltitudeSource.TERRAIN else AltitudeSource.UNKNOWN,
      Datum(id, anchor.datum.id, if (enough) error * HPA_PER_METER else Double.POSITIVE_INFINITY),
    )
  }

  private fun staysOf(points: List<AggregatedPoint>, grounds: List<GroundPoint>): List<Stay> {
    val stays = ArrayList<Stay>()
    var from = 0
    var places = LinkedHashSet<Pair<Double, Double>>()
    points.forEachIndexed { i, point ->
      val place = point.latitude?.let { latitude -> point.longitude?.let { latitude to it } } ?: return@forEachIndexed
      if (places.isNotEmpty() && distanceKm(places.first(), place) > SAME_ALTITUDE_KM) {
        stays += Stay(from, i - 1, places.toList(), groundNear(grounds, places))
        from = i
        places = LinkedHashSet()
      }
      places += place
    }
    if (points.isNotEmpty()) stays += Stay(from, points.lastIndex, places.toList(), groundNear(grounds, places))
    return stays
  }

  /** Il terreno sotto uno di quei punti; con piu' risposte quella di mezzo. */
  private fun groundNear(grounds: List<GroundPoint>, places: Collection<Pair<Double, Double>>): GroundPoint? {
    val near = grounds.filter { ground -> places.any { distanceKm(it, ground.latitude to ground.longitude) <= SPOT_KM } }
    return near.sortedBy { it.elevationMeters }.getOrNull(near.size / 2)
  }

  /** I punti dello stesso soggiorno attorno a [index]. */
  private fun around(points: List<AggregatedPoint>, index: Int, stay: Stay): IntRange {
    val centre = points[index].timestampMillis
    var first = index
    while (first > stay.from && centre - points[first - 1].timestampMillis <= medianWindowMillis) first--
    var last = index
    while (last < stay.until && points[last + 1].timestampMillis - centre <= medianWindowMillis) last++
    return first..last
  }

  /** Quota e pressione cambiano insieme: ci si muove davvero. Il GPS che sbaglia da solo il barometro non lo muove. */
  private fun isClimb(points: List<AggregatedPoint>, altitudes: List<Double?>, seen: List<Int>): Boolean {
    val rise = seen.maxOf { altitudes[it]!! } - seen.minOf { altitudes[it]!! }
    return rise >= CLIMB_METERS && seen.maxOf { points[it].pressureHpa } - seen.minOf { points[it].pressureHpa } >= rise * HPA_PER_METER / 2
  }

  internal companion object {
    /** Entro qui e' lo stesso punto: la quota di prima vale ancora, e il terreno e' quello. */
    const val SPOT_KM = 0.3

    /** Al livello del mare. */
    const val HPA_PER_METER = 0.12

    /**
     * Quanto sbaglia un dislivello preso dal terreno: il piano a cui si sta, piu' una parte del dislivello che cresce con
     * l'errore della posizione. Misurato su 170 paesi italiani (Open-Meteo, 22/12/2026): copre nove casi su dieci.
     */
    const val FLOOR_METERS = 10.0
    const val SLOPE_SHARE = 0.1
    const val SLOPE_REACH_METERS = 2_500.0

    /** Un dislivello che il ballonzolamento del GPS non fa. */
    const val CLIMB_METERS = 100.0

    /** Oltre, cinque hPa, non si distingue piu' niente. */
    const val MAX_ERROR_METERS = 40.0
  }
}

private const val KM_PER_DEGREE = 111.195

/** Oltre, la quota di prima e' quella di un altro posto. Le posizioni approssimate ballano di due chilometri. */
private const val SAME_ALTITUDE_KM = 3.0

private fun distanceKm(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
  val north = (a.first - b.first) * KM_PER_DEGREE
  val east = (a.second - b.second) * KM_PER_DEGREE * cos(Math.toRadians(a.first))
  return hypot(north, east)
}
