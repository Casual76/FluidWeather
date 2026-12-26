package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.DailyAggregate
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.DayComparisons
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationActionSpec
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.ProviderCurrent
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.model.todayRange
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Il riepilogo giornaliero: il tempo di oggi in una riga, dal fuso, con confronto rispetto a ieri
 * («Oggi 4° piu' fresco di ieri»), segnale del barometro e 3 azioni rapide (`Apri radar`,
 * `Posticipa`, `Segna visto`). Puro: il ciclo lo chiama all'ora scelta e lo consegna.
 */
object DailySummary {

  /** Scarto minimo di temperatura massima rispetto a ieri per menzionarlo nel riepilogo (°C). */
  const val YESTERDAY_DELTA_MIN_CELSIUS: Double = 2.0

  /**
   * La massima di ieri dalle ore conservate di questo posto, se coprono il giorno. Vale piu' di quella annotata col
   * riepilogo di ieri, che le versioni di prima calcolavano sulle sole ore rimaste.
   */
  fun yesterdayMaxC(archive: DayArchive?, latitude: Double, longitude: Double, nowMillis: Long, zone: ZoneId): Double? {
    val here = archive?.takeIf { it.isNear(latitude, longitude) } ?: return null
    return DayComparisons.dayMaxC(here.temperatures, Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().minusDays(1), zone)
  }

  fun compose(
    nowMillis: Long,
    zone: ZoneId,
    hours: List<FusedHour>,
    verdict: NowcastVerdict?,
    pressureTrendHpaPerHour: Double?,
    locationName: String?,
    texts: NotificationTexts,
    /**
     * Quando risale il giro dei provider da cui viene questo riepilogo.
     *
     * Ha un default perche' i test lo omettono: il riepilogo dichiara l'eta' solo quando c'e'
     * qualcosa da dichiarare. Senza rete da stanotte il riepilogo esce lo stesso — le temperature
     * di ieri sera per oggi valgono ancora qualcosa — ma non finge che siano di stamattina.
     */
    dataAtMillis: Long? = null,
    /** Il giro l'ha fatto il telefono: la sua ora si dice nel fuso del telefono, non in quello del posto. */
    phoneZone: ZoneId = zone,
    /** Temperatura massima di ieri (dal ledger o dalle ore passate): abilita «Oggi X° piu' fresco/caldo di ieri». */
    yesterdayMaxTempC: Double? = null,
    /** La temperatura attuale dell'istantanea: rientra in massima e minima, come in tutta l'app. */
    current: ProviderCurrent? = null,
    placeId: Long = Place.GPS_ID,
  ): AppNotification? {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val todayHours = hours.filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == today }
    if (todayHours.isEmpty()) return null

    val (todayMin, todayMax) = hours.todayRange(nowMillis, zone, current)
    val rainiest = todayHours.overlapping(nowMillis)
      .maxByOrNull { it.values[FusionVariables.PRECIP_PROBABILITY]?.value ?: 0.0 }
    val rainProbability = rainiest?.values?.get(FusionVariables.PRECIP_PROBABILITY)?.value

    val parts = mutableListOf<String>()
    texts.kindLabel(DailyAggregate.kindOf(todayHours, zone))?.let { parts += it }
    if (todayMax != null && todayMin != null) {
      parts += texts.summaryTemperatures(todayMax, todayMin)
    }
    if (rainProbability != null && rainProbability >= RainLevels.POSSIBLE_PERCENT) {
      parts += texts.summaryRain(rainProbability.roundToInt(), texts.hour(rainiest.timestampMillis, zone))
    }
    if (parts.isEmpty()) return null

    val deltaLine = if (todayMax != null && yesterdayMaxTempC != null && yesterdayMaxTempC.isFinite()) {
      val delta = todayMax - yesterdayMaxTempC
      if (abs(delta) >= YESTERDAY_DELTA_MIN_CELSIUS) {
        val formatted = texts.formatTemperatureDelta(abs(delta))
        if (delta > 0) texts.summaryDeltaWarmer(formatted) else texts.summaryDeltaCooler(formatted)
      } else {
        null
      }
    } else {
      null
    }

    val barometer = buildString {
      if (pressureTrendHpaPerHour != null) append(texts.summaryBarometer(pressureTrendHpaPerHour))
      if (verdict != null && verdict.level != AlertLevel.QUIETE) {
        if (isNotEmpty()) append(" · ")
        val strongest = verdict.windows.maxByOrNull { it.probability }
        append(if (verdict.level == AlertLevel.ALLERTA) texts.summaryLocalAlert() else texts.summaryWatch())
        if (strongest != null) append(texts.summaryRainWindow((strongest.probability * 100).toInt(), strongest.window))
      }
    }

    val text = parts.joinToString(" · ")
    val age = dataAtMillis
      ?.takeIf { DataAge.of(it, nowMillis) != DataFreshness.FRESH }
      ?.let { texts.summaryDataAge(it, phoneZone) }
    val tail = listOfNotNull(deltaLine, barometer.takeIf { it.isNotBlank() }, age).joinToString("\n")
    val actions = listOf(
      NotificationActionSpec(NotificationActionKeys.OPEN_RADAR, texts.actionOpenRadar(), opensApp = true),
      NotificationActionSpec(NotificationActionKeys.SNOOZE_30M, texts.actionSnooze(), opensApp = false),
      NotificationActionSpec(NotificationActionKeys.MARK_SEEN, texts.actionMarkSeen(), opensApp = false),
    )
    return AppNotification(
      channel = NotificationChannelKind.DAILY_SUMMARY,
      id = AlertPolicy.SUMMARY_ID,
      openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.DAILY_SUMMARY, placeId),
      title = texts.summaryTitle(locationName),
      text = text,
      bigText = if (tail.isNotBlank()) "$text\n$tail" else text,
      actions = actions,
      // A mezzanotte «Oggi» diventa ieri.
      expiresAtMillis = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
    )
  }
}
