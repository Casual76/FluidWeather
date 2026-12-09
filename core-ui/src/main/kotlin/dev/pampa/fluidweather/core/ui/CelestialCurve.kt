package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.SolarEphemeris
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.asin

/** Ondata 2c-1 · Un intervallo di tempo della giornata celeste (l'ora d'oro, l'ora blu). */
data class CelestialInterval(val startMillis: Long, val endMillis: Long)

/** Ondata 2c-1 · L'altezza di un astro sull'orizzonte a un istante, in gradi. */
data class CelestialSample(val timeMillis: Long, val altitudeDegrees: Double)

/** Ondata 2c-1 · Quando l'astro passa una soglia salendo ([rise]) e scendendo ([set]) nella giornata; null se non succede. */
data class CelestialEvents(val rise: Long?, val set: Long?)

/**
 * Ondata 2c-1 · La giornata del sole e della luna in un posto, **nel fuso del posto**: dalla mezzanotte locale alla
 * successiva (23 o 25 ore nei giorni del cambio d'ora), con l'altezza vera di sole e luna, alba e tramonto, il sorgere e
 * il tramonto della luna, le ore d'oro e le ore blu.
 */
data class CelestialDay(
  val date: LocalDate,
  val zone: ZoneId,
  val latitude: Double,
  val longitude: Double,
  val startMillis: Long,
  val endMillis: Long,
  val sun: List<CelestialSample>,
  val moon: List<CelestialSample>,
  val sunrise: Long?,
  val sunset: Long?,
  val moonrise: Long?,
  val moonset: Long?,
  /** Il sole fra [CelestialCurve.GOLDEN_LOW_DEG] e [CelestialCurve.GOLDEN_HIGH_DEG]: la luce calda e radente. */
  val goldenHours: List<CelestialInterval>,
  /** Il sole fra [CelestialCurve.BLUE_LOW_DEG] e [CelestialCurve.GOLDEN_LOW_DEG]: il cielo blu dopo il tramonto. */
  val blueHours: List<CelestialInterval>,
  /** Il sole piu' alto della giornata (il mezzogiorno solare), raffinato al secondo. */
  val solarNoon: CelestialSample? = null,
) {
  /** Quando il sole passa [horizonDegrees] salendo e scendendo (i crepuscoli: -6°, -12°, -18°). */
  fun sunEvents(horizonDegrees: Double): CelestialEvents {
    val altitude = { t: Long -> SolarEphemeris.elevationDegrees(t, latitude, longitude) }
    // Come SunTimes: la prima salita e l'ultima discesa della giornata.
    return CelestialEvents(
      rise = CelestialCurve.crossings(sun, altitude, horizonDegrees, rising = true).firstOrNull(),
      set = CelestialCurve.crossings(sun, altitude, horizonDegrees, rising = false).lastOrNull(),
    )
  }

  /** L'altezza del sole a [timeMillis], interpolata fra i campioni; null fuori dalla giornata. */
  fun sunAt(timeMillis: Long): Double? = interpolate(sun, timeMillis)

  /** L'altezza della luna a [timeMillis], interpolata fra i campioni; null fuori dalla giornata. */
  fun moonAt(timeMillis: Long): Double? = interpolate(moon, timeMillis)

  /** La frazione della giornata trascorsa a [timeMillis], fra 0 e 1: la x della curva. */
  fun fractionOf(timeMillis: Long): Float =
    if (endMillis <= startMillis) 0f else ((timeMillis - startMillis).toDouble() / (endMillis - startMillis)).coerceIn(0.0, 1.0).toFloat()

  private fun interpolate(samples: List<CelestialSample>, timeMillis: Long): Double? {
    if (samples.isEmpty() || timeMillis < samples.first().timeMillis || timeMillis > samples.last().timeMillis) return null
    val i = samples.indexOfLast { it.timeMillis <= timeMillis }.coerceAtMost(samples.size - 2).coerceAtLeast(0)
    if (samples.size == 1) return samples[0].altitudeDegrees
    val a = samples[i]
    val b = samples[i + 1]
    val span = (b.timeMillis - a.timeMillis).toDouble()
    if (span <= 0.0) return a.altitudeDegrees
    val f = (timeMillis - a.timeMillis) / span
    return a.altitudeDegrees + (b.altitudeDegrees - a.altitudeDegrees) * f
  }
}

/**
 * Ondata 2c-1 · La curva del sole e della luna lungo la giornata: le stesse effemeridi della scena e delle pagine
 * ([SolarEphemeris], [MoonEphemeris]), campionate ogni [SAMPLE_MINUTES] minuti per il disegno, con i passaggi delle soglie
 * raffinati per bisezione (sotto il secondo). Pura: zero rete, zero permessi.
 *
 * Il giorno e' quello **del posto** ([ZoneId] della localita'): a Tokyo l'alba delle 4:25 e' del 21 giugno anche se in UTC
 * e' ancora il 20. Le pagine Sole e Luna leggevano la giornata UTC; qui la curva va da mezzanotte a mezzanotte locali.
 */
object CelestialCurve {

  /** Ogni quanto si campiona la curva da disegnare. */
  const val SAMPLE_MINUTES: Int = 10

  /** L'orizzonte del sole: il bordo superiore rifratto, come [dev.pampa.fluidweather.core.model.SunTimes]. */
  const val SUN_HORIZON_DEG: Double = -0.833

  /** L'ora d'oro: dal sole a 4° sotto l'orizzonte fino a 6° sopra (la convenzione dei fotografi). */
  const val GOLDEN_LOW_DEG: Double = -4.0
  const val GOLDEN_HIGH_DEG: Double = 6.0

  /** L'ora blu: il sole fra 6° e 4° sotto l'orizzonte. */
  const val BLUE_LOW_DEG: Double = -6.0

  /** Il raggio equatoriale, per la parallasse della luna (lo stesso di [MoonEphemeris]). */
  private const val EARTH_RADIUS_KM = 6_378.14

  /** Le bisezioni di un passaggio: 10 minuti / 2^14, meno di 40 millisecondi. */
  private const val REFINE_STEPS = 14

  /** La giornata che contiene [nowMillis] nel fuso [zone], a [latitude] e [longitude]. */
  fun day(nowMillis: Long, latitude: Double, longitude: Double, zone: ZoneId): CelestialDay {
    val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val sunAltitude = { t: Long -> SolarEphemeris.elevationDegrees(t, latitude, longitude) }
    val moonAltitude = { t: Long -> MoonEphemeris.altitudeDegrees(t, latitude, longitude) }
    val step = SAMPLE_MINUTES * 60_000L
    val times = buildList {
      var t = start
      while (t < end) {
        add(t)
        t += step
      }
      add(end)
    }
    val sun = times.map { CelestialSample(it, sunAltitude(it)) }
    val moon = times.map { CelestialSample(it, moonAltitude(it)) }
    // La soglia della luna e' quella di Meeus (bordo superiore rifratto, al netto della parallasse), come la pagina Luna.
    val parallax = Math.toDegrees(asin(EARTH_RADIUS_KM / MoonEphemeris.distanceKm(start + (end - start) / 2)))
    val moonHorizon = 0.7275 * parallax - 0.5667
    return CelestialDay(
      date = date,
      zone = zone,
      latitude = latitude,
      longitude = longitude,
      startMillis = start,
      endMillis = end,
      sun = sun,
      moon = moon,
      sunrise = crossings(sun, sunAltitude, SUN_HORIZON_DEG, rising = true).firstOrNull(),
      // Come SunTimes: il tramonto e' l'ultimo passaggio in discesa della giornata.
      sunset = crossings(sun, sunAltitude, SUN_HORIZON_DEG, rising = false).lastOrNull(),
      moonrise = crossings(moon, moonAltitude, moonHorizon, rising = true).firstOrNull(),
      moonset = crossings(moon, moonAltitude, moonHorizon, rising = false).firstOrNull(),
      goldenHours = spans(sun, sunAltitude, GOLDEN_LOW_DEG, GOLDEN_HIGH_DEG),
      blueHours = spans(sun, sunAltitude, BLUE_LOW_DEG, GOLDEN_LOW_DEG),
      solarNoon = peak(sun, sunAltitude),
    )
  }

  /**
   * Il punto piu' alto della curva, raffinato fra i due campioni vicini con la ricerca per terzi (la curva li' ha una
   * cima sola): il mezzogiorno solare, anche quando nella notte polare la cima resta sotto l'orizzonte.
   */
  private fun peak(samples: List<CelestialSample>, altitude: (Long) -> Double): CelestialSample? {
    if (samples.isEmpty()) return null
    val i = samples.indices.maxBy { samples[it].altitudeDegrees }
    var low = samples[(i - 1).coerceAtLeast(0)].timeMillis
    var high = samples[(i + 1).coerceAtMost(samples.lastIndex)].timeMillis
    repeat(40) {
      val a = low + (high - low) / 3
      val b = high - (high - low) / 3
      if (altitude(a) < altitude(b)) low = a else high = b
    }
    val t = (low + high) / 2
    return CelestialSample(t, altitude(t))
  }

  /** Gli istanti in cui l'altezza passa [threshold] salendo ([rising]) o scendendo, raffinati per bisezione. */
  internal fun crossings(
    samples: List<CelestialSample>,
    altitude: (Long) -> Double,
    threshold: Double,
    rising: Boolean,
  ): List<Long> {
    val found = ArrayList<Long>(2)
    for (i in 1 until samples.size) {
      val before = samples[i - 1].altitudeDegrees >= threshold
      val after = samples[i].altitudeDegrees >= threshold
      if (before == after || after != rising) continue
      var low = samples[i - 1].timeMillis
      var high = samples[i].timeMillis
      repeat(REFINE_STEPS) {
        val mid = (low + high) / 2
        if ((altitude(mid) >= threshold) == rising) high = mid else low = mid
      }
      found += (low + high) / 2
    }
    return found
  }

  /**
   * I tratti in cui l'altezza sta fra [low] e [high] compresi, con i bordi raffinati per bisezione. Un tratto gia' aperto a
   * mezzanotte comincia con la giornata, uno ancora aperto alla mezzanotte dopo finisce con lei.
   */
  private fun spans(
    samples: List<CelestialSample>,
    altitude: (Long) -> Double,
    low: Double,
    high: Double,
  ): List<CelestialInterval> {
    if (samples.isEmpty()) return emptyList()
    fun inside(value: Double) = value in low..high
    val result = ArrayList<CelestialInterval>(2)
    var openedAt: Long? = if (inside(samples.first().altitudeDegrees)) samples.first().timeMillis else null
    for (i in 1 until samples.size) {
      val wasInside = inside(samples[i - 1].altitudeDegrees)
      val isInside = inside(samples[i].altitudeDegrees)
      if (wasInside == isInside) continue
      var a = samples[i - 1].timeMillis
      var b = samples[i].timeMillis
      repeat(REFINE_STEPS) {
        val mid = (a + b) / 2
        if (inside(altitude(mid)) == wasInside) a = mid else b = mid
      }
      val edge = (a + b) / 2
      if (isInside) {
        openedAt = edge
      } else {
        openedAt?.let { result += CelestialInterval(it, edge) }
        openedAt = null
      }
    }
    openedAt?.let { result += CelestialInterval(it, samples.last().timeMillis) }
    return result
  }
}
