package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Un'ora conservata: la stima migliore che l'app aveva per quell'ora quando era già passata. */
data class ArchivedHour(
  val timestampMillis: Long,
  val temperatureC: Double? = null,
  val precipitationMm: Double? = null,
)

/**
 * Ondata 2c-4a · L'archivio corto delle ore passate di un posto, che viaggia dentro l'istantanea meteo.
 *
 * Le istantanee tengono ventiquattro ore di passato: per dire «oggi 3° più fresco di ieri» serve ieri intero.
 * A ogni giro le ore fuse già passate (l'analisi, la stima migliore che c'è) si aggiungono qui e le più vecchie di
 * [KEEP_MILLIS] escono. Niente rete nuova e niente tabella nuova: l'archivio nasce, vive e muore con l'istantanea (anche
 * con «cancella tutti i dati»).
 *
 * **Lo stesso posto** è il criterio della 2b: l'archivio ha un'ancora ([latitude], [longitude]); un giro a più di
 * [SAME_PLACE_KM] da lì (il GPS dopo un viaggio) ricomincia da capo, così il «ieri» di un'altra città non finisce mai nel
 * confronto. Una località salvata ha sempre lo stesso punto.
 */
data class DayArchive(
  val latitude: Double,
  val longitude: Double,
  /** In ordine di tempo, un'ora per istante. */
  val hours: List<ArchivedHour>,
) {
  /** Vero se [latitude]/[longitude] sono «lo stesso posto» dell'ancora. */
  fun isNear(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() && longitude.isFinite() &&
      greatCircleKm(this.latitude, this.longitude, latitude, longitude) <= SAME_PLACE_KM

  /** Le sole ore degli ultimi [KEEP_MILLIS]; null se non ne resta nessuna. */
  fun trimmed(nowMillis: Long): DayArchive? =
    copy(hours = hours.filter { it.timestampMillis >= nowMillis - KEEP_MILLIS }).takeIf { it.hours.isNotEmpty() }

  /** Le temperature conservate, per istante. */
  val temperatures: Map<Long, Double>
    get() = hours.mapNotNull { h -> h.temperatureC?.takeIf { it.isFinite() }?.let { h.timestampMillis to it } }.toMap()

  companion object {
    /** Lo stesso posto della 2b: GPS entro 25 km. */
    const val SAME_PLACE_KM: Double = 25.0

    /** Tre giorni: ieri intero, oggi, e il margine di un fuso qualsiasi. */
    const val KEEP_MILLIS: Long = 3L * 86_400_000L

    /**
     * L'archivio dopo un giro: quello di prima (se è dello stesso posto) più le ore di [hours] già passate a [nowMillis],
     * meno quelle più vecchie di [KEEP_MILLIS]. Per uno stesso istante vince il giro nuovo (l'analisi più recente). Null
     * se non resta nessuna ora.
     *
     * [expiryMillis] e' l'ora con cui le vecchie escono; null = non si sa, restano. Le conservate piu' avanti di [nowMillis]
     * non si toccano: e' il telefono che e' tornato indietro.
     */
    fun carry(
      previous: DayArchive?,
      latitude: Double,
      longitude: Double,
      hours: List<FusedHour>,
      nowMillis: Long,
      expiryMillis: Long? = nowMillis,
    ): DayArchive? {
      if (!latitude.isFinite() || !longitude.isFinite()) return null
      val keepFrom = nowMillis - KEEP_MILLIS
      val base = previous?.takeIf { it.isNear(latitude, longitude) }
      val merged = sortedMapOf<Long, ArchivedHour>()
      val expired = expiryMillis?.let { it - KEEP_MILLIS } ?: Long.MIN_VALUE
      base?.hours?.forEach { if (it.timestampMillis >= expired && it.timestampMillis.isWholeHour()) merged[it.timestampMillis] = it }
      hours.forEach { hour ->
        if (hour.timestampMillis !in keepFrom..nowMillis) return@forEach
        val temperature = hour.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() }
        val precipitation = hour.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() && it >= 0.0 }
        if (temperature == null && precipitation == null) return@forEach
        merged[hour.timestampMillis] = ArchivedHour(hour.timestampMillis, temperature, precipitation)
      }
      if (merged.isEmpty()) return null
      return DayArchive(base?.latitude ?: latitude, base?.longitude ?: longitude, merged.values.toList())
    }
  }
}

/** Più caldo, più fresco, o (sotto [DayComparisons.SIMILAR_C]) uguale. */
enum class TemperatureTrend { WARMER, COOLER, SIMILAR }

/** Due temperature da confrontare: oggi (o adesso) contro ieri. */
data class DayDelta(val todayC: Double, val yesterdayC: Double) {
  val deltaC: Double get() = todayC - yesterdayC

  val trend: TemperatureTrend
    get() = when {
      kotlin.math.abs(deltaC) < DayComparisons.SIMILAR_C -> TemperatureTrend.SIMILAR
      deltaC > 0 -> TemperatureTrend.WARMER
      else -> TemperatureTrend.COOLER
    }
}

/**
 * Quanto piove di solito: le ore bagnate (almeno [DayComparisons.WET_HOUR_MM] in un'ora) che la climatologia locale si
 * aspetta in un giorno di questa stagione, e su quanti casi della storia poggia.
 */
data class RainNormInput(val typicalWetHours: Double, val samples: Int)

enum class RainTrend { WETTER, DRIER, TYPICAL }

/** Le ore di pioggia previste oggi contro quelle di un giorno tipico di questa stagione, qui. */
data class RainVsNorm(
  val typicalWetHours: Double,
  val todayWetHours: Int,
  val trend: RainTrend,
)

/** Ieri contro oggi, più la norma: ogni pezzo è null quando non ci sono i dati per dirlo. */
data class DayComparison(
  /** La massima di oggi (passato e previsione) contro la massima di ieri. */
  val maxDelta: DayDelta?,
  /** Adesso contro ieri alla stessa ora. */
  val nowDelta: DayDelta?,
  /** La pioggia caduta ieri (dalle ore archiviate), se ieri è coperto abbastanza. */
  val yesterdayRainMm: Double?,
  /** Le ore di pioggia previste oggi contro la norma della stagione. */
  val rainNorm: RainVsNorm?,
) {
  val isEmpty: Boolean get() = maxDelta == null && nowDelta == null && yesterdayRainMm == null && rainNorm == null
}

/**
 * Ondata 2c-4a · «Ieri contro oggi, più la norma», puro.
 *
 * - **Ieri** viene solo da [DayArchive] dello **stesso posto** ([DayArchive.isNear]); un giorno vale se l'archivio ne copre
 *   almeno [MIN_DAY_HOURS] ore, di cui [MIN_AFTERNOON_HOURS] nel pomeriggio ([AFTERNOON_HOURS], dove sta la massima):
 *   una massima calcolata sulle ore della notte sarebbe un numero inventato.
 * - **Oggi** unisce le ore archiviate e quelle fuse (passato recente e previsione) con le stesse regole di copertura.
 * - **La norma** è quella della pioggia: la climatologia locale già presente conosce solo la pioggia (e la pressione), non
 *   la temperatura. Una norma di temperatura richiederebbe una rete nuova: non c'è, e non si finge.
 */
object DayComparisons {

  const val MIN_DAY_HOURS: Int = 18
  const val MIN_AFTERNOON_HOURS: Int = 4
  val AFTERNOON_HOURS: IntRange = 11..17

  /** Sotto un grado di differenza le due giornate «si somigliano». */
  const val SIMILAR_C: Double = 1.0

  /** Un'ora è «bagnata» dalla stessa soglia della climatologia (0,2 mm). */
  const val WET_HOUR_MM: Double = 0.2

  /**
   * Sotto questi casi la climatologia non fa una norma: le celle sono sedici (quattro stagioni per quattro fasce del sole)
   * e ognuna è ristretta verso la media con 40 pseudo-conteggi, quindi servono più di cento casi veri per cella.
   */
  const val MIN_NORM_SAMPLES: Int = 2_000

  /** La fascia del «come al solito»: un'ora e mezza, o metà della norma se è più larga. */
  const val TYPICAL_BAND_HOURS: Double = 1.5

  fun compare(
    archive: DayArchive?,
    hours: List<FusedHour>,
    latitude: Double,
    longitude: Double,
    nowMillis: Long,
    zone: ZoneId,
    norm: RainNormInput? = null,
  ): DayComparison? {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val yesterday = today.minusDays(1)
    val sameplace = archive?.takeIf { it.isNear(latitude, longitude) }

    val archivedTemps = sameplace?.temperatures.orEmpty()
    val fusedTemps = hours
      .mapNotNull { h -> h.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() }?.let { h.timestampMillis to it } }
      .toMap()
    // Oggi: le ore archiviate e quelle fuse; per lo stesso istante vince la fusione (il giro più recente).
    val todayTemps = archivedTemps + fusedTemps

    val maxDelta = run {
      val y = dayMaxC(archivedTemps, yesterday, zone) ?: return@run null
      val t = dayMaxC(todayTemps, today, zone) ?: return@run null
      DayDelta(todayC = t, yesterdayC = y)
    }

    val nowDelta = run {
      val (current, distance) = hours.filter { it.values[FusionVariables.TEMPERATURE] != null }.nearestHour(nowMillis) ?: return@run null
      if (distance > NOW_WINDOW_MILLIS) return@run null
      val currentC = current.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() } ?: return@run null
      val local = Instant.ofEpochMilli(current.timestampMillis).atZone(zone)
      // Ieri alla stessa ora locale: nei giorni del cambio d'ora l'ora può non esistere, e allora niente confronto.
      val sameHour = ZonedDateTime.ofLocal(local.toLocalDateTime().minusDays(1), zone, local.offset)
      if (sameHour.toLocalTime() != local.toLocalTime()) return@run null
      val yesterdayC = archivedTemps[sameHour.toInstant().toEpochMilli()] ?: return@run null
      DayDelta(todayC = currentC, yesterdayC = yesterdayC)
    }

    val yesterdayRainMm = sameplace?.hours.orEmpty()
      .filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == yesterday }
      .mapNotNull { h -> h.precipitationMm?.takeIf { it.isFinite() && it >= 0.0 }?.let { h.timestampMillis to it } }
      .toMap()
      .takeIf { it.size >= MIN_DAY_HOURS }
      ?.values
      ?.sum()

    val rainNorm = norm?.takeIf { it.samples >= MIN_NORM_SAMPLES && it.typicalWetHours.isFinite() && it.typicalWetHours >= 0.0 }?.let { n ->
      val archivedRain = sameplace?.hours.orEmpty()
        .mapNotNull { h -> h.precipitationMm?.takeIf { it.isFinite() }?.let { h.timestampMillis to it } }
        .toMap()
      val fusedRain = hours
        .mapNotNull { h -> h.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() }?.let { h.timestampMillis to it } }
        .toMap()
      val todayRain = (archivedRain + fusedRain)
        .filterKeys { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today }
      if (todayRain.size < MIN_DAY_HOURS) return@let null
      val wetHours = todayRain.values.count { it >= WET_HOUR_MM }
      val band = maxOf(TYPICAL_BAND_HOURS, n.typicalWetHours / 2.0)
      val trend = when {
        wetHours - n.typicalWetHours > band -> RainTrend.WETTER
        n.typicalWetHours - wetHours > band -> RainTrend.DRIER
        else -> RainTrend.TYPICAL
      }
      RainVsNorm(n.typicalWetHours, wetHours, trend)
    }

    val comparison = DayComparison(maxDelta, nowDelta, yesterdayRainMm, rainNorm)
    return comparison.takeUnless { it.isEmpty }
  }

  /**
   * La massima di un giorno locale dalle ore date, o null se non coprono [MIN_DAY_HOURS] ore con [MIN_AFTERNOON_HOURS]
   * nel pomeriggio. Serve anche al benessere (lo sbalzo fra un giorno e l'altro).
   */
  fun dayMaxC(hours: Map<Long, Double>, date: LocalDate, zone: ZoneId): Double? {
    val ofDay = hours.filter { (t, v) -> v.isFinite() && Instant.ofEpochMilli(t).atZone(zone).toLocalDate() == date }
    if (ofDay.size < MIN_DAY_HOURS) return null
    val afternoon = ofDay.keys.count { Instant.ofEpochMilli(it).atZone(zone).hour in AFTERNOON_HOURS }
    if (afternoon < MIN_AFTERNOON_HOURS) return null
    return ofDay.values.max()
  }
}

/** La distanza sul cerchio massimo (km): la stessa formula di `haversineKm` in core-weather, che qui non si vede. */
internal fun greatCircleKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
  val r = 6371.0
  val dLat = Math.toRadians(lat2 - lat1)
  val dLon = Math.toRadians(lon2 - lon1)
  val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
    kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) * kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
  return 2 * r * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
}
