package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationActionSpec
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * Il riepilogo giornaliero: il tempo di oggi in una riga, dal fuso, con confronto rispetto a ieri
 * («Oggi 4° piu' fresco di ieri»), segnale del barometro e 3 azioni rapide (`Apri radar`,
 * `Posticipa`, `Segna visto`). Puro: il ciclo lo chiama all'ora scelta e lo consegna.
 */
object DailySummary {

  /** Scarto minimo di temperatura massima rispetto a ieri per menzionarlo nel riepilogo (°C). */
  const val YESTERDAY_DELTA_MIN_CELSIUS: Double = 2.0

  fun todayMaxTemperatureC(nowMillis: Long, zone: ZoneId, hours: List<FusedHour>): Double? {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return hours
      .filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == today }
      .mapNotNull { it.values[FusionVariables.TEMPERATURE]?.value?.takeIf { v -> v.isFinite() } }
      .maxOrNull()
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
    /** Temperatura massima di ieri (dal ledger o dalle ore passate): abilita «Oggi X° piu' fresco/caldo di ieri». */
    yesterdayMaxTempC: Double? = null,
  ): AppNotification? {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val todayHours = hours.filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == today }
    if (todayHours.isEmpty()) return null

    val temperatures = todayHours.mapNotNull { it.values[FusionVariables.TEMPERATURE]?.value?.takeIf { v -> v.isFinite() } }
    val daytime = todayHours.filter { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).hour in 8..20 }
      .ifEmpty { todayHours }
    val kind = daytime.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    val rainiest = todayHours
      .filter { it.timestampMillis >= nowMillis - 3_600_000L }
      .maxByOrNull { it.values[FusionVariables.PRECIP_PROBABILITY]?.value ?: 0.0 }
    val rainProbability = rainiest?.values?.get(FusionVariables.PRECIP_PROBABILITY)?.value

    val parts = mutableListOf<String>()
    texts.kindLabel(kind)?.let { parts += it }
    val todayMax = temperatures.maxOrNull()
    val todayMin = temperatures.minOrNull()
    if (todayMax != null && todayMin != null) {
      parts += texts.summaryTemperatures(todayMax, todayMin)
    }
    if (rainProbability != null && rainProbability >= 30 && rainiest != null) {
      parts += texts.summaryRain(rainProbability.toInt(), texts.hour(rainiest.timestampMillis, zone))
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
      ?.let { texts.summaryDataAge(it, zone) }
    val tail = listOfNotNull(deltaLine, barometer.takeIf { it.isNotBlank() }, age).joinToString("\n")
    val actions = listOf(
      NotificationActionSpec(NotificationActionKeys.OPEN_RADAR, texts.actionOpenRadar(), opensApp = true),
      NotificationActionSpec(NotificationActionKeys.SNOOZE_30M, texts.actionSnooze(), opensApp = false),
      NotificationActionSpec(NotificationActionKeys.MARK_SEEN, texts.actionMarkSeen(), opensApp = false),
    )
    return AppNotification(
      channel = NotificationChannelKind.DAILY_SUMMARY,
      id = AlertPolicy.SUMMARY_ID,
      title = texts.summaryTitle(locationName),
      text = text,
      bigText = if (tail.isNotBlank()) "$text\n$tail" else text,
      actions = actions,
      // A mezzanotte «Oggi» diventa ieri.
      expiresAtMillis = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
    )
  }
}
