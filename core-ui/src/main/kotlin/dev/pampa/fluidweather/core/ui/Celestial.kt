package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.MoonPhase
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.SunTimes
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.sin

/**
 * Il sole o la luna: dove sta in cielo adesso, e quanto e' illuminato.
 *
 * Mancava del tutto — non solo nel widget: la scena della home aveva nuvole, stelle, pioggia e
 * neve, e nessun astro. Un cielo sereno di mezzogiorno e uno di mezzanotte si distinguevano solo
 * dal colore.
 */
data class CelestialBody(
  val kind: Kind,
  /** 0 = bordo sinistro, 1 = bordo destro. */
  val x: Float,
  /** 0 = in cima, 1 = in fondo. Sale con l'altezza vera sull'orizzonte. */
  val y: Float,
  /** 0..1: la frazione illuminata. Per il sole e' sempre 1. */
  val illuminated: Float,
  /** Crescente: l'ombra sta a sinistra. Calante: a destra. */
  val waxing: Boolean,
  /** L'altezza vera sull'orizzonte, in gradi: decide il colore del sole e la grandezza della luce. */
  val altitudeDegrees: Double,
) {
  enum class Kind { SUN, MOON }
}

/**
 * Dove sta l'astro adesso. Aritmetica pura sulle effemeridi che l'app ha gia': zero rete, zero
 * permessi, e le stesse funzioni con cui la pagina Sole e la pagina Luna dicono i loro orari.
 */
object Celestial {

  /**
   * Sotto questa altezza il sole e' tramontato per davvero, non "quasi".
   *
   * Non zero: il disco resta visibile per rifrazione fin sotto l'orizzonte geometrico, e a -2 la
   * scena continua a mostrarlo mentre il gradiente e' gia' quello del crepuscolo — che e'
   * esattamente cio' che si vede fuori dalla finestra.
   */
  private const val SUN_VISIBLE_ABOVE_DEG = -2.0

  /** La luna si disegna solo se e' davvero sopra l'orizzonte: "c'e' la luna" e' un fatto, non un'ora. */
  private const val MOON_VISIBLE_ABOVE_DEG = 0.0

  /** Sotto questa frazione illuminata non c'e' niente da disegnare: e' la luna nuova. */
  private const val MOON_INVISIBLE_BELOW = 0.04

  fun at(
    nowMillis: Long,
    latitude: Double?,
    longitude: Double?,
    zone: ZoneId = ZoneId.systemDefault(),
  ): CelestialBody? = at(nowMillis, latitude, longitude, zone, null)

  /**
   * Ondata 2c-2 · Come [at], con albe e tramonti presi da [days]: lo scrub del grafico orario passa per molte ore dello
   * stesso giorno, e `MoonEphemeris.riseSet` (che cerca gli attraversamenti lungo tutta la giornata) si calcola una
   * volta per giorno e luogo invece che a ogni ora sotto il dito. Lo stesso astro, allo stesso posto.
   */
  fun at(
    nowMillis: Long,
    latitude: Double?,
    longitude: Double?,
    zone: ZoneId,
    days: CelestialDays?,
  ): CelestialBody? {
    if (latitude == null || longitude == null) return fromClock(nowMillis, zone)
    val sunElevation = SolarEphemeris.elevationDegrees(nowMillis, latitude, longitude)
    if (sunElevation > SUN_VISIBLE_ABOVE_DEG) {
      val dayStart = dayStartUtc(nowMillis, zone)
      val times = days?.sun(dayStart, latitude, longitude) ?: SunTimes.forDay(dayStart, latitude, longitude)
      return CelestialBody(
        kind = CelestialBody.Kind.SUN,
        x = arcX(nowMillis, times.sunriseMillis to times.sunsetMillis, zone),
        y = arcY(sunElevation),
        illuminated = 1f,
        waxing = true,
        altitudeDegrees = sunElevation,
      )
    }
    val moonAltitude = MoonEphemeris.altitudeDegrees(nowMillis, latitude, longitude)
    if (moonAltitude <= MOON_VISIBLE_ABOVE_DEG) return null
    val illuminated = Moon.illuminatedFraction(nowMillis).toFloat()
    if (illuminated < MOON_INVISIBLE_BELOW) return null
    val dayStart = dayStartUtc(nowMillis, zone)
    val times = days?.moon(dayStart, latitude, longitude) ?: MoonEphemeris.riseSet(dayStart, latitude, longitude)
    return CelestialBody(
      kind = CelestialBody.Kind.MOON,
      x = arcX(nowMillis, times.riseMillis to times.setMillis, zone),
      y = arcY(moonAltitude),
      illuminated = illuminated,
      waxing = Moon.phase(nowMillis).isWaxing(),
      altitudeDegrees = moonAltitude,
    )
  }

  /**
   * Senza coordinate: l'orologio.
   *
   * Grossolano — la luna finta e' sempre mezza e sempre crescente — ma la stessa scelta che fanno
   * gia' il cielo della home e quello del widget quando non c'e' ancora una posizione. Un cielo
   * senza niente dentro sarebbe piu' sbagliato di un cielo approssimato.
   */
  private fun fromClock(nowMillis: Long, zone: ZoneId): CelestialBody {
    val hour = Instant.ofEpochMilli(nowMillis).atZone(zone).hour
    val day = hour in 7..18
    // Quanto si e' avanti nell'arco, da 0 (appena sorto) a 1 (sta per tramontare).
    return approximate(day, if (day) (hour - 7) / 11.0 else ((hour + 5) % 24) / 12.0)
  }

  /**
   * Senza coordinate il giorno e il tratto dell'arco possono arrivare anche dalle ore del meteo. Con [moonAtMillis] la
   * luna ha la fase di quel giorno, che non dipende dal luogo: alla luna nuova ne resta un filo, per dire che e' notte.
   */
  fun approximate(day: Boolean, progress: Double, moonAtMillis: Long? = null): CelestialBody {
    val span = progress.coerceIn(0.0, 1.0)
    // Una mezza campana: basso agli estremi, alto a meta' corsa.
    val altitude = MAX_FAKE_ALTITUDE_DEG * sin(span * PI)
    return CelestialBody(
      kind = if (day) CelestialBody.Kind.SUN else CelestialBody.Kind.MOON,
      x = (0.12 + span * 0.76).toFloat(),
      y = arcY(altitude),
      illuminated = when {
        day -> 1f
        moonAtMillis == null -> 0.5f
        else -> Moon.illuminatedFraction(moonAtMillis).toFloat().coerceAtLeast(THIN_MOON)
      },
      waxing = day || moonAtMillis == null ||
        Moon.illuminatedFraction(moonAtMillis + 3_600_000L) > Moon.illuminatedFraction(moonAtMillis),
      altitudeDegrees = altitude,
    )
  }

  /** L'altezza che si finge a meta' arco quando non si sa dove si e': un cielo di mezza stagione. */
  private const val MAX_FAKE_ALTITUDE_DEG = 55.0

  private const val THIN_MOON = 0.06f

  /** Da est a ovest lungo l'arco: 0,12 all'alba, 0,88 al tramonto. */
  private fun arcX(nowMillis: Long, riseSet: Pair<Long?, Long?>, zone: ZoneId): Float {
    val (rise, set) = riseSet
    if (rise == null || set == null || set <= rise) {
      // Niente alba o niente tramonto (le estati polari, o una luna che non tramonta): resta
      // l'orologio, che almeno fa muovere l'astro nella direzione giusta.
      val minutes = Instant.ofEpochMilli(nowMillis).atZone(zone).let { it.hour * 60 + it.minute }
      return 0.12f + (minutes % (12 * 60)) / (12f * 60f) * 0.76f
    }
    val progress = ((nowMillis - rise).toDouble() / (set - rise)).coerceIn(0.0, 1.0)
    return (0.12 + progress * 0.76).toFloat()
  }

  /**
   * L'altezza sull'orizzonte in altezza sulla tela: allo zenit sta in cima, all'orizzonte
   * appoggiato al bordo basso dell'area di cielo.
   */
  private fun arcY(altitudeDegrees: Double): Float {
    val normalized = (altitudeDegrees / 60.0).coerceIn(0.0, 1.0)
    return (SKY_BOTTOM - normalized * (SKY_BOTTOM - SKY_TOP)).toFloat()
  }

  private fun dayStartUtc(nowMillis: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
      .atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()

  private fun MoonPhase.isWaxing(): Boolean = when (this) {
    MoonPhase.WAXING_CRESCENT, MoonPhase.FIRST_QUARTER, MoonPhase.WAXING_GIBBOUS -> true
    else -> false
  }

  /** Il disco non sale mai oltre un decimo dall'alto ne' scende sotto la meta' della tela. */
  private const val SKY_TOP = 0.10
  private const val SKY_BOTTOM = 0.46
}

/**
 * Ondata 2c-2 · Albe e tramonti (del sole e della luna) gia' calcolati, per giorno e luogo. Una manciata di giorni
 * basta: lo scrub ne tocca al massimo due, e chi cambia luogo svuota da se' le chiavi vecchie. Non e' fatto per i fili
 * paralleli: lo usa la composizione, sul filo principale.
 */
class CelestialDays(
  private val sunTimes: (Long, Double, Double) -> SunTimes.Times = { day, la, lo -> SunTimes.forDay(day, la, lo) },
  private val moonTimes: (Long, Double, Double) -> MoonEphemeris.Times = { day, la, lo -> MoonEphemeris.riseSet(day, la, lo) },
) {
  private data class Key(val dayStartUtc: Long, val latitude: Double, val longitude: Double)

  private val suns = LinkedHashMap<Key, SunTimes.Times>()
  private val moons = LinkedHashMap<Key, MoonEphemeris.Times>()

  fun sun(dayStartUtc: Long, latitude: Double, longitude: Double): SunTimes.Times =
    remember(suns, Key(dayStartUtc, latitude, longitude)) { sunTimes(dayStartUtc, latitude, longitude) }

  fun moon(dayStartUtc: Long, latitude: Double, longitude: Double): MoonEphemeris.Times =
    remember(moons, Key(dayStartUtc, latitude, longitude)) { moonTimes(dayStartUtc, latitude, longitude) }

  private inline fun <T> remember(cache: LinkedHashMap<Key, T>, key: Key, compute: () -> T): T {
    cache[key]?.let { return it }
    if (cache.size >= MAX_DAYS) cache.remove(cache.keys.first())
    return compute().also { cache[key] = it }
  }

  private companion object {
    const val MAX_DAYS = 4
  }
}
