package dev.pampa.fluidweather.core.model

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos

/** La faccia della luna in otto parole. */
enum class MoonPhase {
  NEW,
  WAXING_CRESCENT,
  FIRST_QUARTER,
  WAXING_GIBBOUS,
  FULL,
  WANING_GIBBOUS,
  LAST_QUARTER,
  WANING_CRESCENT,
}

/**
 * La luna per il widget: eta' del ciclo, fase, illuminazione, prossima luna piena.
 *
 * Modello del mese sinodico medio (29,530588 giorni) ancorato al novilunio del 6 gennaio 2000
 * 18:14 UTC: l'errore massimo e' di poche ore — invisibile su un widget, e senza effemeridi da
 * imbarcare. Il sorgere della luna richiede la posizione topocentrica vera: rimandato con
 * onesta' alla rifinitura, non finto.
 */
object Moon {

  const val SYNODIC_MONTH_DAYS: Double = 29.530588853

  /** Novilunio di riferimento: 2000-01-06T18:14Z. */
  private const val REFERENCE_NEW_MOON_MILLIS = 947_182_440_000L

  /** Eta' della luna in giorni dall'ultimo novilunio, in [0, mese sinodico). */
  fun ageDays(timestampMillis: Long): Double {
    val days = (timestampMillis - REFERENCE_NEW_MOON_MILLIS) / 86_400_000.0
    return ((days % SYNODIC_MONTH_DAYS) + SYNODIC_MONTH_DAYS) % SYNODIC_MONTH_DAYS
  }

  /** Frazione illuminata [0..1]: coseno dell'angolo di fase, non una rampa lineare. */
  fun illuminatedFraction(timestampMillis: Long): Double {
    val phaseAngle = 2 * PI * ageDays(timestampMillis) / SYNODIC_MONTH_DAYS
    return (1 - cos(phaseAngle)) / 2
  }

  fun phase(timestampMillis: Long): MoonPhase {
    val age = ageDays(timestampMillis)
    val eighth = SYNODIC_MONTH_DAYS / 8
    return when {
      age < eighth * 0.5 -> MoonPhase.NEW
      age < eighth * 1.5 -> MoonPhase.WAXING_CRESCENT
      age < eighth * 2.5 -> MoonPhase.FIRST_QUARTER
      age < eighth * 3.5 -> MoonPhase.WAXING_GIBBOUS
      age < eighth * 4.5 -> MoonPhase.FULL
      age < eighth * 5.5 -> MoonPhase.WANING_GIBBOUS
      age < eighth * 6.5 -> MoonPhase.LAST_QUARTER
      age < eighth * 7.5 -> MoonPhase.WANING_CRESCENT
      else -> MoonPhase.NEW
    }
  }

  /** Il prossimo plenilunio (eta' = mezzo mese sinodico), in avanti da adesso. */
  fun nextFullMoonMillis(timestampMillis: Long): Long {
    val age = ageDays(timestampMillis)
    val half = SYNODIC_MONTH_DAYS / 2
    val daysToFull = if (age <= half) half - age else SYNODIC_MONTH_DAYS - age + half
    return timestampMillis + (daysToFull * 86_400_000).toLong()
  }
}

/**
 * Alba e tramonto di una data **del posto**, attorno al suo mezzogiorno solare: l'alba e' nelle dodici ore prima, il
 * tramonto nelle dodici dopo. Il giorno UTC non va bene (a Tokyo finisce alle nove del mattino: l'alba sarebbe quella di
 * domani) e nemmeno la mezzanotte dell'orologio, che d'estate a Reykjavik separa il tramonto delle 00:03 dal suo giorno.
 *
 * Fra il mezzogiorno e la mezzanotte solare l'altezza va in un verso solo, quindi basta una bisezione; ai poli, dove non
 * c'e' passaggio, lo si dice con dei null.
 */
object SunTimes {

  /** Il bordo superiore del sole, rifrazione inclusa: e' l'alba e il tramonto "visti". */
  const val HORIZON_DEGREES = -0.833

  private const val HALF_DAY_MILLIS = 12 * 3_600_000L

  data class Times(
    val sunriseMillis: Long?,
    val sunsetMillis: Long?,
    /** Il mezzogiorno solare, e quanto e' alto il sole in quel momento. */
    val noonMillis: Long,
    val noonElevationDegrees: Double,
    /** Quanto il sole sta sopra la soglia: 24 ore col sole di mezzanotte, zero nella notte polare. */
    val lengthMillis: Long,
  )

  /**
   * Gli attraversamenti di [horizonDegrees] nella giornata [date] di chi vive nel fuso [zone]: con la soglia di default
   * sono alba e tramonto, con quelle di [Twilight] l'inizio e la fine dei crepuscoli.
   */
  fun forDay(
    date: LocalDate,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
    horizonDegrees: Double = HORIZON_DEGREES,
  ): Times = around(date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), latitude, longitude, horizonDegrees)

  /** La giornata solare che comprende [instantMillis]: il mezzogiorno piu' vicino e i passaggi ai suoi due lati. */
  fun around(
    instantMillis: Long,
    latitude: Double,
    longitude: Double,
    horizonDegrees: Double = HORIZON_DEGREES,
  ): Times {
    // Quindici gradi l'ora; la seconda passata toglie i secondi che l'equazione del tempo cambia in mezza giornata.
    var noon = instantMillis
    repeat(2) { noon -= (SolarEphemeris.hourAngleDegrees(noon, longitude) / 15.0 * 3_600_000.0).toLong() }
    fun above(t: Long) = SolarEphemeris.elevationDegrees(t, latitude, longitude) >= horizonDegrees

    val before = noon - HALF_DAY_MILLIS
    val after = noon + HALF_DAY_MILLIS
    val noonAbove = above(noon)
    val rise = if (noonAbove && !above(before)) crossing(before, noon) { above(it) } else null
    val set = if (noonAbove && !above(after)) crossing(noon, after) { !above(it) } else null
    return Times(
      sunriseMillis = rise,
      sunsetMillis = set,
      noonMillis = noon,
      noonElevationDegrees = SolarEphemeris.elevationDegrees(noon, latitude, longitude),
      lengthMillis = if (noonAbove) (set ?: after) - (rise ?: before) else 0L,
    )
  }

  /** Il punto fra [from] e [to] in cui [passed] diventa vero, al decimo di secondo. */
  private inline fun crossing(from: Long, to: Long, passed: (Long) -> Boolean): Long {
    var low = from
    var high = to
    repeat(19) {
      val mid = (low + high) / 2
      if (passed(mid)) high = mid else low = mid
    }
    return (low + high) / 2
  }
}

/** Le tre soglie dei crepuscoli: sotto -6 l'occhio dice notte, sotto -18 anche il cielo. */
object Twilight {
  const val CIVIL = -6.0
  const val NAUTICAL = -12.0
  const val ASTRONOMICAL = -18.0
}

/**
 * La durata del giorno lungo un anno intero, in un posto: la curva della pagina del
 * sole, con i suoi due estremi (solstizi) e i due punti in cui vale dodici ore (equinozi).
 */
object SunCalendar {

  data class DayLength(val date: LocalDate, val lengthMillis: Long)

  fun year(year: Int, zone: ZoneId, latitude: Double, longitude: Double): List<DayLength> {
    val first = LocalDate.of(year, 1, 1)
    return (0L until first.lengthOfYear()).map { offset ->
      val date = first.plusDays(offset)
      DayLength(date, SunTimes.forDay(date, zone, latitude, longitude).lengthMillis)
    }
  }
}

/**
 * La temperatura percepita: apparent temperature australiana (Steadman), la stessa famiglia
 * usata dal BOM. AT = T + 0,33*e - 0,70*v - 4,00, con e la tensione di vapore (hPa) da T e
 * umidita' relativa, v il vento in m/s. Vale per il caldo e il fresco umido; il wind chill
 * estremo e' un raffinamento successivo.
 */
object ApparentTemperature {

  fun celsius(temperatureC: Double, relativeHumidityPercent: Double, windSpeedKmh: Double): Double {
    val vapourPressure = relativeHumidityPercent / 100.0 * 6.105 *
      kotlin.math.exp(17.27 * temperatureC / (237.7 + temperatureC))
    val windMs = windSpeedKmh / 3.6
    return temperatureC + 0.33 * vapourPressure - 0.70 * windMs - 4.00
  }
}
