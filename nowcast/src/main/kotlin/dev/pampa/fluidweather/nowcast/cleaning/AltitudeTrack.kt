package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.nowcast.acquisition.AggregatedPoint
import kotlin.math.abs
import kotlin.math.max

/** Da dove viene la quota con cui si riduce al mare. */
enum class AltitudeSource {
  /** Misurata in quel posto. */
  MEASURED,

  /** Quella di un posto misurato, piu' il dislivello del terreno fra i due. */
  TERRAIN,

  UNKNOWN,
}

/**
 * Il righello del mare: ci stanno le letture dei posti a quota misurata, e si confrontano fra loro. Ogni altro posto ha un
 * righello suo, e lo scarto lo impara il filtro quando ci si arriva ([PressureKalmanFilter]). Tornando si ritrova quello di
 * prima, e quel che resta e' il tempo che e' passato.
 */
const val SEA_RULER = 0

/** Un punto secondo il suo soggiorno. */
internal data class Stand(
  val stay: Int,
  val source: AltitudeSource,
  val ruler: Int,
  /** La quota e' misurata proprio qui, adesso o le altre volte: ci si puo' tarare. */
  val taught: Boolean,
)

internal class AltitudeTrack(val meters: DoubleArray, val stands: List<Stand>)

/**
 * Trova la quota di ogni punto, un soggiorno alla volta: i punti di fila nello stesso posto.
 *
 * Nell'ordine: quella misurata li' (adesso, o quella che il barometro ricorda), poi il dislivello del terreno da un posto
 * misurato, poi niente. Dentro un soggiorno la quota misurata fa da mediana mobile con isteresi: il ballonzolamento del GPS
 * sparisce, un piano diverso si segue.
 */
internal class AltitudeTracker(private val stepMeters: Double, private val medianWindowMillis: Long) {

  /** [errorMeters]: null se non si sa quanto sbaglia. */
  private class Place(val latitude: Double, val longitude: Double, val errorMeters: Double?) {
    fun metersTo(other: Place): Double = GroundPoint.distanceMeters(latitude, longitude, other.latitude, other.longitude)
  }

  /** [spot]: dove si e' stati, se si sa abbastanza bene da ritrovarlo. */
  private class Stay(val from: Int, val until: Int, val places: List<Place>, val spot: Place?, val ground: GroundPoint?) {
    var source = AltitudeSource.UNKNOWN
    var ruler = SEA_RULER
    /** La quota all'arrivo e quella alla partenza. */
    var first = 0.0
    var last = 0.0

    fun settle(altitude: Double, source: AltitudeSource, ruler: Int = SEA_RULER) {
      first = altitude
      last = altitude
      this.source = source
      this.ruler = ruler
    }

    fun isSpot(other: Stay): Boolean = spot != null && other.spot != null && spot.metersTo(other.spot) <= GroundPoint.SPOT_METERS

    /** Se niente dice che sono due posti. */
    fun mayBe(other: Stay): Boolean = spot == null || other.spot == null || isSpot(other)

    /** La quota di una lettura presa per strada, verso il posto accanto, non e' quella di qui. */
    fun holds(point: AggregatedPoint): Boolean = spot == null || point.latitude == null || point.longitude == null ||
      GroundPoint.distanceMeters(spot.latitude, spot.longitude, point.latitude, point.longitude) <= GroundPoint.OWN_METERS

    /** Se puo' essere [home]: chi non sa dov'e', o lo sa male, resta a casa finche' niente dice il contrario. */
    fun mayBe(home: Place): Boolean = spot?.let { it.metersTo(home) <= GroundPoint.SPOT_METERS }
      ?: (places.isEmpty() || places.any { it.metersTo(home) <= max(GroundPoint.SPOT_METERS, it.errorMeters ?: 0.0) })
  }

  /** [reference]: la quota che il barometro ricorda, misurata in [referencePlace] (null se non si sa dove). */
  fun track(
    points: List<AggregatedPoint>,
    altitudes: List<Double?>,
    reference: Double?,
    referencePlace: Pair<Double, Double>?,
    grounds: List<GroundPoint>,
  ): AltitudeTrack {
    val precise = grounds.filter { it.isPrecise }
    val stays = staysOf(points, precise)
    val home = referencePlace?.let { Place(it.first, it.second, null) }
    // Da dove contare i dislivelli finche' nella finestra non c'e' un posto misurato.
    val start = home?.let { precise.near(it) }?.copy(altitudeMeters = reference) ?: precise.filter { it.altitudeMeters != null }.maxByOrNull { it.seenAtMillis }
    val meters = DoubleArray(points.size)
    val stands = ArrayList<Stand>(points.size)
    stays.forEachIndexed { index, stay ->
      val near = (stay.from..stay.until).map { around(points, it, stay).filter { i -> altitudes[i] != null && stay.holds(points[i]) } }
      val local = near.map { seen -> CalibrationMath.median(seen.map { altitudes[it]!! }) }
      val measured = local.firstNotNullOfOrNull { it }
      val known = stay.ground?.altitudeMeters
      val before = stays.subList(0, index)
      val noted = before.filter { it.source == AltitudeSource.MEASURED }
      // La serie comincia dalla quota che il barometro ricorda, finche' niente dice che e' un altro posto: cosi' e' la
      // stessa a ogni giro, anche quando la finestra scorre.
      val remembered = reference?.takeIf { index == 0 && (home == null || stay.mayBe(home)) }
      val atHome = reference != null && home != null && stay.spot?.let { it.metersTo(home) <= GroundPoint.SPOT_METERS } == true
      val here = noted.lastOrNull { it.isSpot(stay) }
      val seen = before.lastOrNull { it.source != AltitudeSource.MEASURED && it.isSpot(stay) }
      when {
        remembered != null && (measured != null || home != null || stay.places.isEmpty()) -> stay.settle(remembered, AltitudeSource.MEASURED)
        index == 0 && reference == null && measured != null ->
          stay.settle(local.first() ?: CalibrationMath.median(altitudes.subList(stay.from, stay.until + 1).filterNotNull())!!, AltitudeSource.MEASURED)
        // Pochi metri nello stesso posto sono il GPS che balla; in un altro sono un'altra quota.
        measured != null -> stay.settle(noted.lastOrNull()?.takeIf { it.mayBe(stay) && abs(it.last - measured) <= stepMeters }?.last ?: measured, AltitudeSource.MEASURED)
        known != null -> stay.settle(known, AltitudeSource.MEASURED)
        here != null -> stay.settle(here.last, AltitudeSource.MEASURED)
        atHome -> stay.settle(reference!!, AltitudeSource.MEASURED)
        seen != null -> stay.settle(seen.first, seen.source, seen.ruler)
        else -> {
          val anchor = noted.lastOrNull { it.ground != null }?.let { it.ground!!.copy(altitudeMeters = it.last) } ?: start
          settleOnGround(stay, anchor, ruler = index + 1, unknown = before.lastOrNull()?.last ?: reference ?: 0.0)
        }
      }
      for (i in stay.from..stay.until) {
        val now = local[i - stay.from]
        val own = altitudes[i]
        // In salita la mediana resta indietro di cento metri: se il barometro la conferma vale la quota di adesso.
        if (own != null && stay.holds(points[i]) && isClimb(points, altitudes, near[i - stay.from])) stay.last = own
        else if (now != null && abs(now - stay.last) > stepMeters) stay.last = now
        meters[i] = stay.last
        val here = points[i].latitude != null && (points[i].horizontalAccuracyMeters ?: 0.0) <= GroundPoint.SPOT_METERS
        stands += Stand(index, stay.source, stay.ruler, taught = if (own != null) abs(own - stay.last) <= stepMeters else known != null && here)
      }
    }
    return AltitudeTrack(meters, stands)
  }

  /** Il dislivello da [anchor], un posto misurato; se non si sa, o se e' troppo per fidarsi del terreno, quota ignota. */
  private fun settleOnGround(stay: Stay, anchor: GroundPoint?, ruler: Int, unknown: Double) {
    val from = anchor?.altitudeMeters
    if (stay.ground == null || from == null) return stay.settle(unknown, AltitudeSource.UNKNOWN, ruler)
    val rise = stay.ground.elevationMeters - anchor.elevationMeters
    val error = FLOOR_METERS + abs(rise) * (SLOPE_SHARE + max(stay.ground.errorMeters, anchor.errorMeters) / SLOPE_REACH_METERS)
    stay.settle(from + rise, if (error <= MAX_ERROR_METERS) AltitudeSource.TERRAIN else AltitudeSource.UNKNOWN, ruler)
  }

  /**
   * Un posto nuovo comincia oltre tre chilometri dal primo punto, o prima se le due posizioni sono abbastanza precise da dire
   * che non e' lo stesso. Quelle di sole celle ballano di chilometri anche a telefono fermo: da sole non bastano.
   */
  private fun staysOf(points: List<AggregatedPoint>, grounds: List<GroundPoint>): List<Stay> {
    val stays = ArrayList<Stay>()
    var from = 0
    var places = ArrayList<Place>()
    // La posizione piu' precisa del soggiorno, prima fra quelle da fermi: una presa per strada fra due posti li farebbe sembrare uno.
    var best: Place? = null
    var bestWeight = Double.POSITIVE_INFINITY

    fun close(until: Int) {
      val spot = best?.takeIf { it.errorMeters!! <= GroundPoint.SPOT_METERS }
        ?: places.takeIf { best == null }?.groupBy { it.latitude to it.longitude }?.maxByOrNull { it.value.size }?.value?.first()
      stays += Stay(from, until, places, spot, spot?.let { grounds.near(it) })
    }
    points.forEachIndexed { i, point ->
      val latitude = point.latitude ?: return@forEachIndexed
      val longitude = point.longitude ?: return@forEachIndexed
      // Le letture vecchie non sanno quanto sbagliavano: dove si e' chiesta la previsione con una posizione precisa, poco.
      val place = Place(latitude, longitude, point.horizontalAccuracyMeters ?: grounds.near(Place(latitude, longitude, null))?.errorMeters)
      val known = best
      val apart = known != null && place.errorMeters != null &&
        // Android dichiara l'errore di due volte su tre: al doppio ci si puo' credere.
        known.metersTo(place) > max(GroundPoint.SPOT_METERS, 2 * (known.errorMeters!! + place.errorMeters))
      if (places.isNotEmpty() && (apart || places.first().metersTo(place) > SAME_PLACE_METERS)) {
        close(i - 1)
        from = i
        places = ArrayList()
        best = null
        bestWeight = Double.POSITIVE_INFINITY
      }
      places += place
      val weight = place.errorMeters?.let { if (point.activity == ActivityKind.STILL && it <= GroundPoint.SPOT_METERS) it else it + GroundPoint.SPOT_METERS }
      if (weight != null && weight < bestWeight) {
        best = place
        bestWeight = weight
      }
    }
    if (points.isNotEmpty()) close(points.lastIndex)
    return stays
  }

  private fun List<GroundPoint>.near(place: Place): GroundPoint? =
    filter { it.isNear(place.latitude, place.longitude) }.minByOrNull { it.metersFrom(place.latitude, place.longitude) }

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

  private companion object {
    /** Oltre, la quota di prima e' quella di un altro posto. Le posizioni approssimate ballano di due chilometri. */
    const val SAME_PLACE_METERS = 3_000.0

    /** Al livello del mare. */
    const val HPA_PER_METER = 0.12

    /**
     * Quanto sbaglia un dislivello preso dal terreno: il piano a cui si sta, piu' una parte del dislivello che cresce con
     * l'errore della posizione. Misurato su 170 paesi italiani (Open-Meteo, 22/12/2026): con una posizione buona copre nove
     * casi su dieci.
     */
    const val FLOOR_METERS = 10.0
    const val SLOPE_SHARE = 0.1
    const val SLOPE_REACH_METERS = 2_500.0

    /** Un dislivello che il ballonzolamento del GPS non fa. */
    const val CLIMB_METERS = 100.0

    /** Oltre, cinque hPa, il terreno non dice piu' niente. */
    const val MAX_ERROR_METERS = 40.0
  }
}
