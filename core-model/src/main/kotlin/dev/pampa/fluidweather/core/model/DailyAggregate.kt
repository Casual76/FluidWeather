package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Un giorno visto da lontano: la condizione che conta, l'escursione, l'acqua, il vento, il sole. */
data class DaySummary(
  val date: LocalDate,
  /** Vedi [DailyAggregate.kindOf]. */
  val kind: WeatherKind?,
  /** Null se le ore non coprono il giorno intero: vedi [dayRange]. */
  val minC: Double?,
  val maxC: Double?,
  val precipitationProbabilityMaxPercent: Double?,
  val precipitationMm: Double,
  val windMaxKmh: Double?,
  val windGustMaxKmh: Double?,
  val sunriseMillis: Long?,
  val sunsetMillis: Long?,
  /** Le ore fuse del giorno, nell'ordine: chi vuole il dettaglio le ha gia' in mano. Quelle di oggi cominciano da mezzanotte. */
  val hours: List<FusedHour>,
)

/**
 * La previsione arriva alla fine di [date]? Quasi sempre si ferma a meta' dell'ultimo giorno: di quel giorno non si sa la
 * massima ne' quanto piovera', e nessun elenco lo mostra.
 */
fun List<FusedHour>.reachEndOf(date: LocalDate, zone: ZoneId): Boolean {
  val end = (maxOfOrNull { it.timestampMillis } ?: return false) + FUSED_HOUR_MILLIS
  return date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() <= end
}

/**
 * L'aggregato giornaliero delle ore fuse, uno solo per tutta l'app: lo disegnava la pagina del
 * giornaliero (fase 9) e adesso lo legge anche l'assistente (fase 19), e due copie della stessa
 * aritmetica sarebbero due modi di sbagliare. Puro: il fuso e le coordinate arrivano da fuori.
 */
object DailyAggregate {

  /** Le ore "di giorno" che decidono la condizione prevalente: chi guarda il cielo alle 3 dorme. */
  val DAYTIME_HOURS: IntRange = 8..20

  /** Due millimetri in un giorno: un rovescio vero. Un'ora di pioviggine all'alba resta sotto. */
  const val RAINY_DAY_MM: Double = 2.0

  /** Oppure tre ore di pioggia probabile, anche leggera. */
  const val RAINY_DAY_HOURS: Int = 3

  private val SNOW = setOf(WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.SLEET)
  private val RAIN = setOf(WeatherKind.DRIZZLE, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN)

  /**
   * L'icona del giorno, una regola sola per tessera, pagina, widget, orologio, Aria e riepilogo.
   *
   * Un fenomeno importante vince sul tempo piu' frequente, a qualunque ora: temporale o neve con un'ora probabile o due
   * possibili, pioggia da [RAINY_DAY_MM] o da [RAINY_DAY_HOURS]. Altrimenti parla la condizione piu' frequente di giorno.
   * Un'ora che i numeri dicono asciutta non conta, anche se un fornitore ci mette l'icona.
   *
   * Contano le ore dei modelli, piu' la pioggia vista dal radar: radar e barometro correggono solo le ore vicine, e a dati
   * fermi l'icona di oggi cambierebbe col passare del tempo.
   */
  fun kindOf(day: List<FusedHour>, zone: ZoneId): WeatherKind? {
    val hours = day.map { hour -> hour.lived.let { it.beforeSensors ?: it } }
    fun mm(hour: FusedHour) = hour.mm ?: 0.0
    fun likely(group: List<FusedHour>) = group.count { it.rainLevel == RainLevel.LIKELY }
    /** Nel gruppo parla la condizione che porta piu' acqua; a parita', quella che dura di piu'. */
    fun main(group: List<FusedHour>) = group.groupBy { it.kind }.maxWith(compareBy({ it.value.sumOf(::mm) }, { it.value.size })).key

    val wet = hours.filter { it.copy(kind = null).rainLevel != RainLevel.DRY }
    val storms = wet.filter { it.kind == WeatherKind.THUNDERSTORM }
    val snow = wet.filter { it.kind in SNOW }
    val rain = wet.filter { it.kind in RAIN }
    listOf(storms, snow).firstOrNull { it.size >= 2 || likely(it) >= 1 }?.let { return main(it) }
    if (rain.sumOf(::mm) >= RAINY_DAY_MM || likely(rain) >= RAINY_DAY_HOURS) return main(rain)
    val daytime = hours.filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).hour in DAYTIME_HOURS }.ifEmpty { hours }
    return daytime.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
  }

  /** Quest'ora per la giornata: la pioggia gia' caduta c'e' stata, anche se adesso ha smesso. */
  private val FusedHour.lived: FusedHour get() = soFar ?: this
  private val FusedHour.mm: Double? get() = values[FusionVariables.PRECIPITATION]?.value?.takeIf(Double::isFinite)

  /**
   * La percentuale piu' alta del giorno, contando quella dei modelli: il barometro corregge ogni ora mentre passa, e a dati
   * fermi «Oggi» scenderebbe di ora in ora sotto la stessa icona.
   */
  private fun rainPercentOf(day: List<FusedHour>): Double? = day.flatMap { listOfNotNull(it, it.soFar, it.beforeSensors) }
    .mapNotNull { it.values[FusionVariables.PRECIP_PROBABILITY]?.value }.maxOrNull()

  private fun rainMmOf(day: List<FusedHour>): Double = day.sumOf { it.lived.mm ?: it.beforeSensors?.mm ?: 0.0 }

  fun of(
    hours: List<FusedHour>,
    zone: ZoneId,
    latitude: Double?,
    longitude: Double?,
    fromDate: LocalDate,
    maxDays: Int = 10,
    /** La temperatura attuale dell'istantanea: rientra nell'escursione del suo giorno, come in [todayRange]. */
    current: ProviderCurrent? = null,
  ): List<DaySummary> {
    val byDay = hours
      .groupBy { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() }
      .toSortedMap()
      .entries
      .filter { it.key >= fromDate }
      .filter { it.key == fromDate || hours.reachEndOf(it.key, zone) }
      .take(maxDays)
    return byDay.mapNotNull { (date, dayHours) ->
      val sorted = dayHours.sortedBy { it.timestampMillis }
      if (sorted.none { it.values[FusionVariables.TEMPERATURE] != null }) return@mapNotNull null
      val (minC, maxC) = sorted.dayRange(date, zone, current)
      val sun = if (latitude != null && longitude != null) {
        SunTimes.forDay(date, zone, latitude, longitude)
      } else {
        null
      }
      DaySummary(
        date = date,
        kind = kindOf(sorted, zone),
        minC = minC,
        maxC = maxC,
        precipitationProbabilityMaxPercent = rainPercentOf(sorted),
        precipitationMm = rainMmOf(sorted),
        windMaxKmh = sorted.mapNotNull { it.values[FusionVariables.WIND_SPEED]?.value }.maxOrNull(),
        windGustMaxKmh = sorted.mapNotNull { it.values[FusionVariables.WIND_GUST]?.value }.maxOrNull(),
        sunriseMillis = sun?.sunriseMillis,
        sunsetMillis = sun?.sunsetMillis,
        hours = sorted,
      )
    }
  }

  /** Le quattro fasce di un giorno (notte 0-6, mattina 6-12, pomeriggio 12-18, sera 18-24). */
  enum class DayPart(val hours: IntRange) { NIGHT(0..5), MORNING(6..11), AFTERNOON(12..17), EVENING(18..23) }

  data class PartSummary(
    val part: DayPart,
    val kind: WeatherKind?,
    val minC: Double?,
    val maxC: Double?,
    val precipitationProbabilityMaxPercent: Double?,
    val precipitationMm: Double,
    val windMaxKmh: Double?,
  )

  fun parts(day: DaySummary, zone: ZoneId): List<PartSummary> = DayPart.entries.mapNotNull { part ->
    val hours = day.hours.filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).hour in part.hours }
    if (hours.isEmpty()) return@mapNotNull null
    val temps = hours.mapNotNull { it.values[FusionVariables.TEMPERATURE]?.value }
    PartSummary(
      part = part,
      kind = hours.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
      minC = temps.minOrNull(),
      maxC = temps.maxOrNull(),
      precipitationProbabilityMaxPercent = hours.mapNotNull { it.values[FusionVariables.PRECIP_PROBABILITY]?.value }.maxOrNull(),
      precipitationMm = hours.sumOf { it.values[FusionVariables.PRECIPITATION]?.value ?: 0.0 },
      windMaxKmh = hours.mapNotNull { it.values[FusionVariables.WIND_SPEED]?.value }.maxOrNull(),
    )
  }
}
