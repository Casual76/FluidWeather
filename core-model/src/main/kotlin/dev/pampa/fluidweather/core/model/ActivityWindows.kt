package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Ondata 2c-4a · Le attività di «Quando conviene…»: per ognuna un punteggio puro per ora sulle ore fuse, e le finestre
 * migliori di oggi e domani. L'[id] è stabile: lo useranno anche Aria (vista `weather/window`, 2c-4b) e i test.
 */
enum class OutdoorActivity(val id: String) {
  RUN("run"),
  BIKE("bike"),
  LAUNDRY("laundry"),
  GOLDEN_HOUR("golden-hour"),
  STARS("stars"),
}

/** Il giorno di una finestra. Per le stelle è la notte che *comincia* quel giorno. */
enum class WindowDay { TODAY, TOMORROW }

/** Quanto è buona una finestra: [GOOD] sopra [ActivityWindows.GOOD_SCORE], [FAIR] «si può fare, ma…». */
enum class WindowQuality { GOOD, FAIR }

/** La forza del vento in parole: debole, moderato, forte. */
enum class WindLevel { CALM, MODERATE, STRONG }

/** Il cielo in parole: sereno, qualche nuvola, coperto. */
enum class CloudLevel { CLEAR, SOME, OVERCAST }

/**
 * Perché un'ora non va (o perché una finestra resta solo «discreta»): la cosa che pesa di più. È anche la risposta onesta
 * quando nessuna ora va bene («pioggia per tutto il giorno»).
 */
enum class WindowLimit {
  STORM,
  RAIN,
  WIND,
  HEAT,
  COLD,
  UV,
  HUMIDITY,
  /** Il bucato vuole la luce del giorno. */
  NIGHT,
  CLOUDS,
  /** Le stelle: la luna alta e piena le spegne. */
  MOONLIGHT,
  /** Le stelle: il cielo non diventa mai buio abbastanza (le notti chiare d'estate al nord). */
  BRIGHT_NIGHT,
  /** Le ore fuse non coprono quel giorno: non si inventa niente. */
  NO_DATA,
}

/**
 * I fatti che la UI mette in parole («asciutto, vento debole, 14°»). I valori sono nelle unità del dominio (°C, km/h,
 * percentuali): la conversione nelle unità dell'utente la fa chi li mostra.
 */
sealed interface WindowFact {
  /** Probabilità bassa e niente pioggia prevista. */
  data object Dry : WindowFact

  /** La probabilità di pioggia più alta della finestra. */
  data class RainChance(val percent: Int) : WindowFact

  data class Wind(val kmh: Double, val level: WindLevel) : WindowFact

  data class Gusts(val kmh: Double) : WindowFact

  /** La temperatura percepita media della finestra. */
  data class FeelsLike(val celsius: Double) : WindowFact

  /** La temperatura dell'aria media (il bucato asciuga con l'aria, non con la sensazione). */
  data class Temperature(val celsius: Double) : WindowFact

  data class HighUv(val index: Double) : WindowFact

  /** Umidità media della finestra: asciutta sotto [ActivityWindows.DRY_AIR_PERCENT]. */
  data class Humidity(val percent: Int, val dry: Boolean) : WindowFact

  data class Clouds(val percent: Int, val level: CloudLevel) : WindowFact

  /** Il buio della notte: [full] = notte astronomica (sole sotto 18°), altrimenti solo nautica. */
  data class Darkness(val full: Boolean) : WindowFact

  /** La luna: quanto è illuminata e se sta sopra l'orizzonte durante la finestra. */
  data class Moon(val illuminationPercent: Int, val up: Boolean) : WindowFact
}

/** Il verdetto di un'ora per un'attività: punteggio 0..1 e la cosa che lo tiene basso (null se non c'è). */
data class HourVerdict(
  val timestampMillis: Long,
  val score: Double,
  val limit: WindowLimit?,
)

/** Una finestra: ore consecutive dello stesso giorno, da [startMillis] (incluso) a [endMillis] (escluso). */
data class ActivityWindow(
  val activity: OutdoorActivity,
  val day: WindowDay,
  val startMillis: Long,
  val endMillis: Long,
  /** Il punteggio medio delle ore della finestra, 0..1. */
  val score: Double,
  val quality: WindowQuality,
  /** Al più quattro fatti, nell'ordine in cui si dicono: pioggia, vento, temperatura, il resto. */
  val facts: List<WindowFact>,
  /** Per una finestra [WindowQuality.FAIR], la cosa che la tiene lontana da «buona». */
  val limit: WindowLimit? = null,
  /**
   * Vero se la finestra è già cominciata: allora [startMillis] è l'istante del calcolo e la UI scrive «adesso», invece di
   * un orario che scorre a ogni giro.
   */
  val startsNow: Boolean = false,
)

/** Un giorno di un'attività: la finestra migliore, oppure perché non ce n'è nessuna. */
data class ActivityDayOutlook(
  val day: WindowDay,
  /** Null = nessuna ora va bene, e lo si dice con [limit]. */
  val best: ActivityWindow?,
  /** Perché non c'è una finestra (o perché la migliore è solo discreta). */
  val limit: WindowLimit?,
  /** Quante ore si sono potute giudicare: zero vuol dire «non ci sono dati», non «va tutto male». */
  val hoursConsidered: Int,
  /**
   * Vero se il giorno c'era ma le sue ore utili sono già passate (la corsa dopo le 22, l'ora d'oro dopo il tramonto, il
   * buio di stanotte all'alba): «per oggi è finita», che non è «non ci sono dati».
   */
  val finished: Boolean = false,
)

/** «Quando conviene…» per un'attività: oggi e domani. */
data class ActivityOutlook(
  val activity: OutdoorActivity,
  val days: List<ActivityDayOutlook>,
) {
  val windows: List<ActivityWindow> get() = days.mapNotNull { it.best }

  /** Vero se almeno un giorno aveva ore da giudicare (o le ha avute, ed è finito). */
  val hasData: Boolean get() = days.any { it.hoursConsidered > 0 || it.finished }
}

/**
 * Ondata 2c-4a · Il modello puro di «Quando conviene…». Niente Android e niente rete: le ore fuse, il fuso della località,
 * le coordinate (per il sole e la luna) e l'istante.
 *
 * **Il punteggio di un'ora** è il prodotto di fattori fra 0 e 1, uno per ingrediente (pioggia, vento, temperatura
 * percepita, UV, umidità, luce, nuvole, luna): un'ora con due difetti lievi vale meno di un'ora con uno solo, e un
 * difetto grave (temporale, pioggia vera) la azzera. Le soglie sono costanti con un nome, scritte qui sotto e spiegate.
 *
 * **Le finestre** sono le ore consecutive dello stesso giorno con punteggio almeno [GOOD_SCORE] (oppure [FAIR_SCORE], e
 * allora si dice «discreta»), lunghe almeno quanto serve all'attività (il bucato tre ore). Per ogni giorno si tiene la
 * migliore (media più alta, poi la più lunga, poi la prima). Se nessuna ora arriva a [FAIR_SCORE] il giorno non ha una
 * finestra e lo dice, con la ragione più frequente ([WindowLimit]): onesto anche quando la risposta è «no».
 */
object ActivityWindows {

  /** Da qui un'ora è «buona». */
  const val GOOD_SCORE: Double = 0.6

  /** Da qui un'ora «si può fare, ma…». Sotto, no. */
  const val FAIR_SCORE: Double = 0.4

  /** Sotto questa umidità media l'aria «asciuga» (bucato). */
  const val DRY_AIR_PERCENT: Int = 60

  fun outlook(
    activity: OutdoorActivity,
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): ActivityOutlook = when (activity) {
    OutdoorActivity.GOLDEN_HOUR -> goldenOutlook(hours, nowMillis, zone, latitude, longitude)
    else -> hourlyOutlook(activity, hours, nowMillis, zone, latitude, longitude)
  }

  /** Tutte le attività, nell'ordine di [OutdoorActivity]. */
  fun all(
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): List<ActivityOutlook> = OutdoorActivity.entries.map { outlook(it, hours, nowMillis, zone, latitude, longitude) }

  /**
   * Il verdetto di un'ora per un'attività oraria (corsa, bici, bucato, stelle). Null se l'ora non fa parte di quelle
   * che l'attività considera (la corsa di notte, il bucato col sole sotto l'orizzonte conta come [WindowLimit.NIGHT]).
   */
  fun scoreHour(
    activity: OutdoorActivity,
    hour: FusedHour,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): HourVerdict? = when (activity) {
    OutdoorActivity.RUN, OutdoorActivity.BIKE -> runOrBike(activity, hour, zone)
    OutdoorActivity.LAUNDRY -> laundry(hour, latitude, longitude)
    OutdoorActivity.STARS -> stars(hour, latitude, longitude)
    OutdoorActivity.GOLDEN_HOUR -> golden(hour)
  }

  // ------------------------------------------------------------------------------------------------ soglie

  /** Corsa e bici si guardano fra le 6 e le 22 (l'ora che comincia alle 21 è l'ultima). */
  val ACTIVE_HOURS: IntRange = 6..21

  /** Il bucato si stende fra le 7 e le 20, e solo col sole sopra [LAUNDRY_SUN_DEG]. */
  val LAUNDRY_HOURS: IntRange = 7..19
  const val LAUNDRY_SUN_DEG: Double = 5.0

  /** L'ora d'oro: il sole fra [GOLDEN_LOW_DEG] e [GOLDEN_HIGH_DEG] sull'orizzonte. */
  const val GOLDEN_HIGH_DEG: Double = 6.0
  const val GOLDEN_LOW_DEG: Double = -4.0

  /** Le stelle: notte astronomica sotto [ASTRO_NIGHT_DEG], nautica (buio non completo) sotto [NAUTICAL_NIGHT_DEG]. */
  const val ASTRO_NIGHT_DEG: Double = -18.0
  const val NAUTICAL_NIGHT_DEG: Double = -12.0

  /** Le ore di una notte: dalle 18 alle 7 del mattino dopo. */
  private val NIGHT_EVENING: IntRange = 18..23
  private val NIGHT_MORNING: IntRange = 0..6

  private const val HOUR_MILLIS: Long = 3_600_000L
  private const val HALF_HOUR_MILLIS: Long = 1_800_000L
  private const val MAX_FACTS: Int = 4

  /** Le ore minime di fila perché una finestra serva a qualcosa. */
  private fun minHours(activity: OutdoorActivity): Int = when (activity) {
    OutdoorActivity.RUN -> 1
    OutdoorActivity.BIKE -> 2
    OutdoorActivity.LAUNDRY -> 3
    OutdoorActivity.GOLDEN_HOUR -> 1
    OutdoorActivity.STARS -> 1
  }

  // ------------------------------------------------------------------------------------------- un'ora

  /** Un ingrediente del punteggio: quanto vale (0..1) e cosa dice se è lui a tenerlo basso. */
  private class Factor(val value: Double, val limit: WindowLimit)

  private fun verdictOf(timestampMillis: Long, factors: List<Factor>): HourVerdict {
    val score = factors.fold(1.0) { acc, f -> acc * f.value.coerceIn(0.0, 1.0) }
    val worst = factors.minByOrNull { it.value }
    val limit = worst?.takeIf { it.value < 1.0 }?.limit
    return HourVerdict(timestampMillis, score, limit)
  }

  /** 1 fino a [good], 0 da [bad] in su, lineare in mezzo. */
  private fun down(x: Double, good: Double, bad: Double): Double = when {
    x <= good -> 1.0
    x >= bad -> 0.0
    else -> (bad - x) / (bad - good)
  }

  /** 0 fino a [bad], 1 da [good] in su. */
  private fun up(x: Double, bad: Double, good: Double): Double = when {
    x >= good -> 1.0
    x <= bad -> 0.0
    else -> (x - bad) / (good - bad)
  }

  private fun FusedHour.v(variable: String): Double? = values[variable]?.value?.takeIf { it.isFinite() }

  private fun FusedHour.feelsLike(): Double? {
    val t = v(FusionVariables.TEMPERATURE) ?: return null
    val rh = v(FusionVariables.HUMIDITY)
    val wind = v(FusionVariables.WIND_SPEED)
    return if (rh != null && wind != null) ApparentTemperature.celsius(t, rh, wind).takeIf { it.isFinite() } ?: t else t
  }

  private val STORM_KINDS = setOf(WeatherKind.THUNDERSTORM)
  private val WET_KINDS = setOf(
    WeatherKind.DRIZZLE, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.SLEET, WeatherKind.SNOW, WeatherKind.HEAVY_SNOW,
  )

  /**
   * La pioggia: la probabilità scende da 1 a [popGood] fino a 0 a [popBad]; una quantità da [mmBad] in su azzera, il
   * temporale azzera sempre, un'ora «bagnata» senza numeri pesa come una probabilità alta.
   */
  private fun rainFactor(hour: FusedHour, popGood: Double, popBad: Double, mmBad: Double): Factor {
    if (hour.kind in STORM_KINDS) return Factor(0.0, WindowLimit.STORM)
    val mm = hour.v(FusionVariables.PRECIPITATION)
    if (mm != null && mm >= mmBad) return Factor(0.0, WindowLimit.RAIN)
    val pop = hour.v(FusionVariables.PRECIP_PROBABILITY)
    val value = when {
      pop != null -> down(pop, popGood, popBad)
      hour.kind in WET_KINDS -> 0.2
      else -> 1.0
    }
    return Factor(value, WindowLimit.RAIN)
  }

  /** La temperatura (percepita o dell'aria): 1 dentro [goodLow]..[goodHigh], 0 fuori da [badLow]..[badHigh]. */
  private fun comfortFactor(c: Double, badLow: Double, goodLow: Double, goodHigh: Double, badHigh: Double): Factor = when {
    c < goodLow -> Factor(up(c, badLow, goodLow), WindowLimit.COLD)
    c > goodHigh -> Factor(down(c, goodHigh, badHigh), WindowLimit.HEAT)
    else -> Factor(1.0, WindowLimit.COLD)
  }

  /** L'UV alto toglie fino a metà del punteggio: è un motivo per la crema e il cappello, non per restare a casa. */
  private fun uvFactor(hour: FusedHour): Factor {
    val uv = hour.v(FusionVariables.UV_INDEX) ?: return Factor(1.0, WindowLimit.UV)
    return Factor(1.0 - 0.5 * (1.0 - down(uv, UV_GOOD, UV_BAD)), WindowLimit.UV)
  }

  private const val UV_GOOD = 6.0
  private const val UV_BAD = 10.0

  private fun localHour(timestampMillis: Long, zone: ZoneId): Int =
    Instant.ofEpochMilli(timestampMillis).atZone(zone).hour

  private fun runOrBike(activity: OutdoorActivity, hour: FusedHour, zone: ZoneId): HourVerdict? {
    if (localHour(hour.timestampMillis, zone) !in ACTIVE_HOURS) return null
    val bike = activity == OutdoorActivity.BIKE
    val factors = ArrayList<Factor>(6)
    // Pioggia: la bici la soffre prima (strada bagnata, freni, visibilità).
    factors += if (bike) rainFactor(hour, 10.0, 50.0, 0.2) else rainFactor(hour, 10.0, 60.0, 0.5)
    hour.feelsLike()?.let { feels ->
      // Comfort: la corsa scalda, quindi sta meglio al fresco (8–18 °C percepiti); la bici fa vento, quindi più caldo
      // (12–24 °C). Sotto i -5/-2 e sopra i 30/32 percepiti non si giudica più come un'uscita normale.
      factors += if (bike) comfortFactor(feels, -2.0, 12.0, 24.0, 32.0) else comfortFactor(feels, -5.0, 8.0, 18.0, 30.0)
    }
    hour.v(FusionVariables.WIND_SPEED)?.let { wind ->
      // Vento: per la corsa debole fino a 15 km/h e impossibile da 45; per la bici debole fino a 12 e impossibile da 35.
      factors += Factor(if (bike) down(wind, 12.0, 35.0) else down(wind, 15.0, 45.0), WindowLimit.WIND)
    }
    hour.v(FusionVariables.WIND_GUST)?.let { gust ->
      factors += Factor(if (bike) down(gust, 35.0, 60.0) else down(gust, 40.0, 70.0), WindowLimit.WIND)
    }
    factors += uvFactor(hour)
    return verdictOf(hour.timestampMillis, factors)
  }

  private fun laundry(hour: FusedHour, latitude: Double, longitude: Double): HourVerdict {
    val sun = SolarEphemeris.elevationDegrees(hour.timestampMillis + HALF_HOUR_MILLIS, latitude, longitude)
    if (sun <= LAUNDRY_SUN_DEG) return HourVerdict(hour.timestampMillis, 0.0, WindowLimit.NIGHT)
    val factors = ArrayList<Factor>(5)
    // Una goccia basta a rifare il bucato: probabilità buona fino al 10%, nulla dal 30%, e 0,1 mm azzerano.
    factors += rainFactor(hour, 10.0, 30.0, 0.1)
    // L'umidità decide quanto asciuga: bene fino al 55%, niente dal 90%.
    hour.v(FusionVariables.HUMIDITY)?.let { factors += Factor(down(it, 55.0, 90.0), WindowLimit.HUMIDITY) }
    // L'aria: sotto i 4 °C non asciuga, da 18 °C in su asciuga bene.
    hour.v(FusionVariables.TEMPERATURE)?.let { factors += Factor(up(it, 4.0, 18.0), WindowLimit.COLD) }
    hour.v(FusionVariables.WIND_SPEED)?.let { wind ->
      // Un filo di vento aiuta (calma piatta 0,6), oltre i 30 km/h i panni volano.
      val value = when {
        wind < 6.0 -> 0.6 + 0.4 * (wind / 6.0)
        else -> down(wind, 30.0, 50.0)
      }
      factors += Factor(value, WindowLimit.WIND)
    }
    // Il sole aiuta: un cielo coperto toglie fino a un terzo.
    hour.v(FusionVariables.CLOUD_COVER)?.let { factors += Factor(1.0 - 0.3 * (it / 100.0), WindowLimit.CLOUDS) }
    return verdictOf(hour.timestampMillis, factors)
  }

  private fun stars(hour: FusedHour, latitude: Double, longitude: Double): HourVerdict {
    val mid = hour.timestampMillis + HALF_HOUR_MILLIS
    val sun = SolarEphemeris.elevationDegrees(mid, latitude, longitude)
    if (sun > NAUTICAL_NIGHT_DEG) return HourVerdict(hour.timestampMillis, 0.0, WindowLimit.BRIGHT_NIGHT)
    val factors = ArrayList<Factor>(5)
    // Buio pieno sotto i -18°; fra -18° e -12° il cielo è ancora chiaro all'orizzonte: «si può fare, ma».
    factors += Factor(if (sun <= ASTRO_NIGHT_DEG) 1.0 else 0.5, WindowLimit.BRIGHT_NIGHT)
    if (hour.kind == WeatherKind.FOG) factors += Factor(0.0, WindowLimit.CLOUDS)
    // Le nuvole: sereno fino al 10%, niente stelle dal 60%.
    hour.v(FusionVariables.CLOUD_COVER)?.let { factors += Factor(down(it, 10.0, 60.0), WindowLimit.CLOUDS) }
    factors += rainFactor(hour, 10.0, 40.0, 0.1)
    // La luna alta e piena spegne le stelle deboli: toglie fino al 70%, niente sotto l'orizzonte.
    if (MoonEphemeris.altitudeDegrees(mid, latitude, longitude) > 0.0) {
      factors += Factor(1.0 - 0.7 * Moon.illuminatedFraction(mid), WindowLimit.MOONLIGHT)
    }
    return verdictOf(hour.timestampMillis, factors)
  }

  // -------------------------------------------------------------------------------------- finestre orarie

  private fun dayOf(date: LocalDate, today: LocalDate): WindowDay? = when (date) {
    today -> WindowDay.TODAY
    today.plusDays(1) -> WindowDay.TOMORROW
    else -> null
  }

  /** Il giorno a cui appartiene un'ora: per le stelle è la notte, che comincia la sera prima. */
  /**
   * Il giorno a cui appartiene un istante. Per le stelle conta la notte: le ore fino alle 6 sono della notte cominciata la
   * sera prima; dalle 7 «stanotte» è già quella che viene (alle 8 del mattino si guarda a stasera, non a ieri sera).
   */
  private fun dateOf(activity: OutdoorActivity, timestampMillis: Long, zone: ZoneId): LocalDate {
    val local = Instant.ofEpochMilli(timestampMillis).atZone(zone)
    return if (activity == OutdoorActivity.STARS && local.hour in NIGHT_MORNING) local.toLocalDate().minusDays(1) else local.toLocalDate()
  }

  private fun inActivityHours(activity: OutdoorActivity, hour: Int): Boolean = when (activity) {
    OutdoorActivity.RUN, OutdoorActivity.BIKE -> hour in ACTIVE_HOURS
    OutdoorActivity.LAUNDRY -> hour in LAUNDRY_HOURS
    OutdoorActivity.STARS -> hour in NIGHT_EVENING || hour in NIGHT_MORNING
    OutdoorActivity.GOLDEN_HOUR -> true
  }

  private fun hourlyOutlook(
    activity: OutdoorActivity,
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): ActivityOutlook {
    // Per le stelle «oggi» è la notte in corso: alle due di notte è quella cominciata ieri sera, non quella di stasera.
    val today = dateOf(activity, nowMillis, zone)
    // Tutte le ore dell'attività, anche quelle passate: servono a distinguere «per oggi è finita» da «non ci sono dati».
    val byDay = hours
      .asSequence()
      .filter { inActivityHours(activity, localHour(it.timestampMillis, zone)) }
      .groupBy { dayOf(dateOf(activity, it.timestampMillis, zone), today) }
    val days = WindowDay.entries.map { day ->
      val dayHours = byDay[day].orEmpty().sortedBy { it.timestampMillis }.distinctBy { it.timestampMillis }
      // Un'ora si propone se ne resta almeno mezz'ora: alle 6:59 l'ora delle 6 non è più «stanotte».
      val (upcoming, past) = dayHours.partition { it.timestampMillis + HALF_HOUR_MILLIS > nowMillis }
      val verdicts = upcoming.mapNotNull { h -> scoreHour(activity, h, zone, latitude, longitude)?.let { h to it } }
      val considered = verdicts.filter { usable(activity, it.second) }
      // «Per oggi e' finita» si riconosce dalle ore gia' passate della giornata: regge finche' l'istantanea tiene almeno
      // qualche ora di passato (oggi `past_hours=6`); con meno passato la scheda direbbe «previsione non disponibile».
      val pastUsable = past.any { h -> scoreHour(activity, h, zone, latitude, longitude)?.let { usable(activity, it) } == true }
      when {
        considered.isEmpty() && pastUsable -> ActivityDayOutlook(day, null, null, 0, finished = true)
        verdicts.isEmpty() -> ActivityDayOutlook(day, null, WindowLimit.NO_DATA, 0)
        considered.isEmpty() -> ActivityDayOutlook(day, null, WindowLimit.BRIGHT_NIGHT, verdicts.size)
        else -> dayOutlook(activity, day, considered, nowMillis, latitude, longitude)
      }
    }
    return ActivityOutlook(activity, days)
  }

  /** Le stelle: le ore ancora chiare non contano, a meno che la notte non diventi mai buia. */
  private fun usable(activity: OutdoorActivity, verdict: HourVerdict): Boolean =
    activity != OutdoorActivity.STARS || verdict.limit != WindowLimit.BRIGHT_NIGHT || verdict.score > 0.0

  private fun dayOutlook(
    activity: OutdoorActivity,
    day: WindowDay,
    verdicts: List<Pair<FusedHour, HourVerdict>>,
    nowMillis: Long,
    latitude: Double,
    longitude: Double,
  ): ActivityDayOutlook {
    val good = bestRun(activity, verdicts, GOOD_SCORE)
    val fair = if (good == null) bestRun(activity, verdicts, FAIR_SCORE) else null
    val run = good ?: fair
    if (run == null) {
      return ActivityDayOutlook(day, null, mostFrequentLimit(verdicts.map { it.second }), verdicts.size)
    }
    val quality = if (good != null) WindowQuality.GOOD else WindowQuality.FAIR
    val limit = if (quality == WindowQuality.FAIR) mostFrequentLimit(run.map { it.second }) else null
    val window = ActivityWindow(
      activity = activity,
      day = day,
      startMillis = maxOf(run.first().first.timestampMillis, nowMillis),
      endMillis = run.last().first.timestampMillis + HOUR_MILLIS,
      score = run.map { it.second.score }.average(),
      quality = quality,
      facts = factsOf(activity, run.map { it.first }, latitude, longitude),
      limit = limit,
      startsNow = run.first().first.timestampMillis < nowMillis,
    )
    return ActivityDayOutlook(day, window, limit, verdicts.size)
  }

  /** La migliore sequenza di ore consecutive sopra [threshold], lunga almeno quanto serve. */
  private fun bestRun(
    activity: OutdoorActivity,
    verdicts: List<Pair<FusedHour, HourVerdict>>,
    threshold: Double,
  ): List<Pair<FusedHour, HourVerdict>>? {
    val runs = mutableListOf<List<Pair<FusedHour, HourVerdict>>>()
    var current = mutableListOf<Pair<FusedHour, HourVerdict>>()
    for (entry in verdicts) {
      val consecutive = current.isEmpty() || entry.first.timestampMillis - current.last().first.timestampMillis == HOUR_MILLIS
      if (entry.second.score >= threshold && consecutive) {
        current += entry
      } else {
        if (current.isNotEmpty()) runs += current
        current = if (entry.second.score >= threshold) mutableListOf(entry) else mutableListOf()
      }
    }
    if (current.isNotEmpty()) runs += current
    return runs
      .filter { it.size >= minHours(activity) }
      .sortedWith(
        compareByDescending<List<Pair<FusedHour, HourVerdict>>> { r -> r.map { it.second.score }.average() }
          .thenByDescending { it.size }
          .thenBy { it.first().first.timestampMillis },
      )
      .firstOrNull()
  }

  /** La ragione più frequente; a parità, quella più seria nell'ordine di [WindowLimit]. */
  private fun mostFrequentLimit(verdicts: List<HourVerdict>): WindowLimit? = verdicts
    .mapNotNull { it.limit }
    .groupingBy { it }
    .eachCount()
    .entries
    .sortedWith(compareByDescending<Map.Entry<WindowLimit, Int>> { it.value }.thenBy { it.key.ordinal })
    .firstOrNull()
    ?.key

  // ------------------------------------------------------------------------------------------- ora d'oro

  private fun goldenOutlook(
    hours: List<FusedHour>,
    nowMillis: Long,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): ActivityOutlook {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val sorted = hours.sortedBy { it.timestampMillis }
    val days = WindowDay.entries.map { day ->
      val date = if (day == WindowDay.TODAY) today else today.plusDays(1)
      val spans = goldenSpans(date, zone, latitude, longitude)
      val candidates = spans
        .mapNotNull { (start, end) ->
          if (end <= nowMillis) return@mapNotNull null
          val from = maxOf(start, nowMillis)
          // L'ora fusa che contiene il centro della finestra: le nuvole e la pioggia di quel momento.
          val mid = from + (end - from) / 2
          val hour = sorted.lastOrNull { it.timestampMillis <= mid && mid - it.timestampMillis < HOUR_MILLIS } ?: return@mapNotNull null
          Triple(from, end, hour)
        }
      // La fascia della sera è passata: per oggi è finita (non «senza dati»).
      if (spans.isNotEmpty() && spans.all { it.second <= nowMillis }) {
        return@map ActivityDayOutlook(day, null, null, 0, finished = true)
      }
      if (candidates.isEmpty()) {
        return@map ActivityDayOutlook(day, null, WindowLimit.NO_DATA, 0)
      }
      val scored = candidates.map { (from, end, hour) -> Triple(from, end, hour) to golden(hour) }
      val best = scored
        .filter { it.second.score >= FAIR_SCORE }
        .sortedWith(compareByDescending<Pair<Triple<Long, Long, FusedHour>, HourVerdict>> { it.second.score }.thenBy { it.first.first })
        .firstOrNull()
      if (best == null) {
        ActivityDayOutlook(day, null, mostFrequentLimit(scored.map { it.second }), scored.size)
      } else {
        val (span, verdict) = best
        val quality = if (verdict.score >= GOOD_SCORE) WindowQuality.GOOD else WindowQuality.FAIR
        val limit = if (quality == WindowQuality.FAIR) verdict.limit else null
        ActivityDayOutlook(
          day,
          ActivityWindow(
            activity = OutdoorActivity.GOLDEN_HOUR,
            day = day,
            startMillis = span.first,
            endMillis = span.second,
            score = verdict.score,
            quality = quality,
            facts = factsOf(OutdoorActivity.GOLDEN_HOUR, listOf(span.third), latitude, longitude),
            limit = limit,
            startsNow = span.first == nowMillis,
          ),
          limit,
          scored.size,
        )
      }
    }
    return ActivityOutlook(OutdoorActivity.GOLDEN_HOUR, days)
  }

  /**
   * Il punteggio dell'ora d'oro dal cielo: qualche nuvola (20–70%) accende i colori, il sereno va bene, il coperto spegne
   * la luce; pioggia e nebbia la tolgono.
   */
  private fun golden(hour: FusedHour): HourVerdict {
    val factors = ArrayList<Factor>(3)
    factors += rainFactor(hour, 20.0, 60.0, 0.3)
    if (hour.kind == WeatherKind.FOG) factors += Factor(0.2, WindowLimit.CLOUDS)
    hour.v(FusionVariables.CLOUD_COVER)?.let { c ->
      val value = when {
        c <= 20.0 -> 0.75 + 0.25 * (c / 20.0)
        c <= 70.0 -> 1.0
        else -> 1.0 - 0.85 * ((c - 70.0) / 30.0).coerceAtMost(1.0)
      }
      factors += Factor(value, WindowLimit.CLOUDS)
    }
    return verdictOf(hour.timestampMillis, factors)
  }

  /**
   * Le finestre d'oro di un giorno locale (mattina e sera): dove l'altezza del sole attraversa la fascia
   * [GOLDEN_LOW_DEG]..[GOLDEN_HIGH_DEG], cercata minuto per minuto. Ai poli può non esserci.
   */
  internal fun goldenSpans(date: LocalDate, zone: ZoneId, latitude: Double, longitude: Double): List<Pair<Long, Long>> {
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val spans = mutableListOf<Pair<Long, Long>>()
    var spanStart: Long? = null
    var t = start
    while (t <= end) {
      val elevation = SolarEphemeris.elevationDegrees(t, latitude, longitude)
      val inside = elevation in GOLDEN_LOW_DEG..GOLDEN_HIGH_DEG
      if (inside && spanStart == null) spanStart = t
      if (!inside && spanStart != null) {
        spans += spanStart to t
        spanStart = null
      }
      t += MINUTE_MILLIS
    }
    if (spanStart != null) spans += spanStart to end
    return spans.filter { it.second - it.first >= 5 * MINUTE_MILLIS }
  }

  private const val MINUTE_MILLIS: Long = 60_000L

  // ---------------------------------------------------------------------------------------------- i fatti

  private fun factsOf(activity: OutdoorActivity, hours: List<FusedHour>, latitude: Double, longitude: Double): List<WindowFact> {
    val facts = mutableListOf<WindowFact>()
    val pops = hours.mapNotNull { it.v(FusionVariables.PRECIP_PROBABILITY) }
    val mm = hours.mapNotNull { it.v(FusionVariables.PRECIPITATION) }.sum()
    val maxPop = pops.maxOrNull()
    facts += if ((maxPop == null || maxPop <= DRY_POP) && mm < 0.1 && hours.none { it.kind in WET_KINDS || it.kind in STORM_KINDS }) {
      WindowFact.Dry
    } else {
      WindowFact.RainChance((maxPop ?: 0.0).roundToInt())
    }
    when (activity) {
      OutdoorActivity.RUN, OutdoorActivity.BIKE -> {
        windFacts(hours, facts)
        hours.mapNotNull { it.feelsLike() }.takeIf { it.isNotEmpty() }?.let { facts += WindowFact.FeelsLike(it.average()) }
        hours.mapNotNull { it.v(FusionVariables.UV_INDEX) }.maxOrNull()?.takeIf { it >= UV_GOOD }?.let { facts += WindowFact.HighUv(it) }
      }
      OutdoorActivity.LAUNDRY -> {
        hours.mapNotNull { it.v(FusionVariables.HUMIDITY) }.takeIf { it.isNotEmpty() }?.average()?.let {
          facts += WindowFact.Humidity(it.roundToInt(), it < DRY_AIR_PERCENT)
        }
        windFacts(hours, facts)
        hours.mapNotNull { it.v(FusionVariables.TEMPERATURE) }.takeIf { it.isNotEmpty() }?.let { facts += WindowFact.Temperature(it.average()) }
      }
      OutdoorActivity.GOLDEN_HOUR -> cloudFact(hours)?.let { facts += it }
      OutdoorActivity.STARS -> {
        val full = hours.all {
          SolarEphemeris.elevationDegrees(it.timestampMillis + HALF_HOUR_MILLIS, latitude, longitude) <= ASTRO_NIGHT_DEG
        }
        facts += WindowFact.Darkness(full)
        cloudFact(hours)?.let { facts += it }
        val mid = hours.first().timestampMillis + (hours.last().timestampMillis + HOUR_MILLIS - hours.first().timestampMillis) / 2
        facts += WindowFact.Moon(
          illuminationPercent = (Moon.illuminatedFraction(mid) * 100.0).roundToInt(),
          up = MoonEphemeris.altitudeDegrees(mid, latitude, longitude) > 0.0,
        )
      }
    }
    return facts.take(MAX_FACTS)
  }

  private fun windFacts(hours: List<FusedHour>, facts: MutableList<WindowFact>) {
    hours.mapNotNull { it.v(FusionVariables.WIND_SPEED) }.maxOrNull()?.let { wind ->
      val level = when {
        wind < CALM_WIND_KMH -> WindLevel.CALM
        wind < STRONG_WIND_KMH -> WindLevel.MODERATE
        else -> WindLevel.STRONG
      }
      facts += WindowFact.Wind(wind, level)
    }
    hours.mapNotNull { it.v(FusionVariables.WIND_GUST) }.maxOrNull()?.takeIf { it >= GUST_FACT_KMH }?.let { facts += WindowFact.Gusts(it) }
  }

  private fun cloudFact(hours: List<FusedHour>): WindowFact.Clouds? {
    val cloud = hours.mapNotNull { it.v(FusionVariables.CLOUD_COVER) }.takeIf { it.isNotEmpty() }?.average() ?: return null
    val level = when {
      cloud <= CLEAR_SKY_PERCENT -> CloudLevel.CLEAR
      cloud < OVERCAST_PERCENT -> CloudLevel.SOME
      else -> CloudLevel.OVERCAST
    }
    return WindowFact.Clouds(cloud.roundToInt(), level)
  }

  /** Sotto questa probabilità massima la finestra è «asciutta». */
  private const val DRY_POP: Double = 15.0
  private const val CALM_WIND_KMH: Double = 15.0
  private const val STRONG_WIND_KMH: Double = 30.0
  private const val GUST_FACT_KMH: Double = 40.0
  private const val CLEAR_SKY_PERCENT: Double = 20.0
  private const val OVERCAST_PERCENT: Double = 80.0
}
