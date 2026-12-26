package dev.pampa.fluidweather.core.cycle

import android.content.Context
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.displayTitle
import dev.pampa.fluidweather.strings.featureLabelRes
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.precipitationNounRes
import dev.pampa.fluidweather.strings.windowPhraseRes
import java.time.ZoneId

/**
 * Le parole delle notifiche e della nota del ciclo, separate dalla politica: la politica resta
 * pura e si prova sul computer con un'implementazione di prova, il telefono usa le risorse
 * nella lingua e nelle unita' dell'utente (fase 17).
 */
interface NotificationTexts {
  fun nowcastTitle(): String
  fun nowcastText(window: String, probabilityPercent: Int): String
  fun nowcastBigText(window: String, probabilityPercent: Int, lowPercent: Int, highPercent: Int, factors: String?): String
  fun factorLabel(name: String): String
  fun onsetTitle(kind: WeatherKind?): String
  /** Quando risuona perche' quella in arrivo e' aumentata (D-27); un temporale lo dice gia' col suo nome. */
  fun onsetHeavierTitle(kind: WeatherKind?): String
  /** [here] falso = il giro e' su una localita' salvata: il posto lo dice il titolo, mai «dove sei». */
  fun onsetText(time: String, here: Boolean): String
  /** Quando sullo schermo la pioggia e' solo «possibile». [time] null = gia' da adesso. */
  fun onsetPossibleTitle(kind: WeatherKind?): String
  fun onsetPossibleText(time: String?, here: Boolean): String
  fun endTitle(kind: WeatherKind?): String
  /** Una previsione, non un fatto. */
  fun endText(time: String): String
  fun endedText(): String
  /** «Arancione · Temporali»: il livello per primo, poi il pericolo. */
  fun officialTitle(alert: OfficialAlert): String
  fun officialUntil(untilMillis: Long, zone: ZoneId): String
  fun officialSource(): String
  fun officialVerbatim(): String
  fun summaryTitle(locationName: String?): String

  /** "Dati delle 21:40": il riepilogo esce anche su dati vecchi, ma lo dice. */
  fun summaryDataAge(atMillis: Long, zone: ZoneId): String
  fun kindLabel(kind: WeatherKind?): String?
  fun summaryTemperatures(maxCelsius: Double, minCelsius: Double): String
  fun summaryRain(probabilityPercent: Int, hour: String): String
  fun summaryBarometer(trendHpaPerHour: Double): String
  fun summaryLocalAlert(): String
  fun summaryWatch(): String
  fun summaryRainWindow(probabilityPercent: Int, window: String): String
  fun time(millis: Long, zone: ZoneId): String
  fun hour(millis: Long, zone: ZoneId): String
  fun cycleNoPosition(): String
  fun cycleNote(
    nowMillis: Long,
    zone: ZoneId,
    trigger: CycleTrigger,
    providersResponding: Int?,
    providersTotal: Int?,
    fromSnapshot: Boolean,
    level: AlertLevel?,
    delivered: Int,
  ): String

  /** Solo per un'allerta non ancora cominciata. */
  fun officialFrom(onsetMillis: Long, zone: ZoneId): String = "Inizia: ${time(onsetMillis, zone)}"
  fun officialSent(sentMillis: Long, zone: ZoneId): String = "Emessa: ${time(sentMillis, zone)}"

  // --- Ondata 2b: default JVM-safe per azioni, confronto ieri, momenti, episodi e Live Update ---
  fun actionOpenRadar(): String = "Apri radar"
  fun actionSnooze(): String = "Silenzia 30 min"
  fun actionMarkSeen(): String = "Segna visto"
  fun actionUseful(): String = "Utile"
  fun actionTooFrequent(): String = "Troppo frequente"
  fun actionFollowRain(): String = "Segui la pioggia"
  fun summaryDeltaWarmer(deltaFormatted: String): String = "Oggi $deltaFormatted più caldo di ieri"
  fun summaryDeltaCooler(deltaFormatted: String): String = "Oggi $deltaFormatted più fresco di ieri"
  fun formatTemperatureDelta(absDeltaCelsius: Double): String = "${kotlin.math.round(absDeltaCelsius).toInt()}°"
  fun routineTitle(routineLabel: String): String = "$routineLabel · pioggia in vista"
  fun routineRainText(routineLabel: String, windowLabel: String): String = "Pioggia prevista durante $routineLabel ($windowLabel)"
  fun episodeEtaText(startTime: String, probabilityPercent: Int): String = "Verso le $startTime ($probabilityPercent%)"
  fun episodeEtaEndText(startTime: String, endTime: String, probabilityPercent: Int): String =
    "Tra le $startTime e le $endTime ($probabilityPercent%)"
  /** Senza percentuale se i millimetri dicono piu' di lei. */
  fun episodeNowText(probabilityPercent: Int?): String = "Probabile adesso" + (probabilityPercent?.let { " ($it%)" } ?: ".")
  fun liveRainTitle(): String = "Sto seguendo la pioggia"
  fun liveRainApproaching(etaMinutes: Int): String = "Pioggia in arrivo tra $etaMinutes min"
  fun liveRainApproachingSoon(): String = "Pioggia in arrivo"
  fun liveRainOngoing(etaMinutes: Int): String = "Piove · schiarita tra ~$etaMinutes min"
  fun liveRainOngoingNoEta(): String = "Sta piovendo"
  fun liveRainExpected(etaMinutes: Int): String = "Pioggia prevista adesso · schiarita tra ~$etaMinutes min"
  fun liveRainExpectedNoEta(): String = "Pioggia prevista adesso"
  fun liveRainPossible(): String = "Pioggia possibile adesso"
  fun liveRainClearing(): String = "Pioggia in esaurimento"
  fun liveRainFinished(): String = "La pioggia è passata"
}

/** Le risorse del telefono: lingua di sistema, unita' scelte dall'utente. */
class ResourceNotificationTexts(
  private val context: Context,
  private val units: () -> UnitFormatter,
) : NotificationTexts {

  private fun s(id: Int, vararg args: Any): String = context.getString(id, *args)

  override fun nowcastTitle() = s(R.string.notif_nowcast_title)

  override fun nowcastText(window: String, probabilityPercent: Int) =
    s(R.string.notif_nowcast_text, s(windowPhraseRes(window)), probabilityPercent)

  override fun nowcastBigText(window: String, probabilityPercent: Int, lowPercent: Int, highPercent: Int, factors: String?): String =
    s(R.string.notif_nowcast_big, s(windowPhraseRes(window)), probabilityPercent, lowPercent, highPercent) +
      (factors?.takeIf { it.isNotBlank() }?.let { s(R.string.notif_nowcast_factors, it) } ?: "")

  override fun factorLabel(name: String) = s(featureLabelRes(name))

  override fun onsetTitle(kind: WeatherKind?) = s(R.string.notif_onset_title, s(kind.precipitationNounRes()))

  override fun onsetHeavierTitle(kind: WeatherKind?) = when (kind) {
    WeatherKind.THUNDERSTORM -> onsetTitle(kind)
    WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> s(R.string.notif_onset_heavier_snow_title)
    WeatherKind.SLEET -> s(R.string.notif_onset_heavier_sleet_title)
    else -> s(R.string.notif_onset_heavier_rain_title)
  }

  override fun onsetText(time: String, here: Boolean) =
    s(if (here) R.string.notif_onset_text else R.string.notif_onset_text_elsewhere, time)

  override fun onsetPossibleTitle(kind: WeatherKind?) = s(R.string.notif_onset_possible_title, s(kind.precipitationNounRes()))

  override fun onsetPossibleText(time: String?, here: Boolean) = when {
    time == null -> s(R.string.notif_onset_possible_now)
    here -> s(R.string.notif_onset_possible_text, time)
    else -> s(R.string.notif_onset_possible_text_elsewhere, time)
  }

  override fun endTitle(kind: WeatherKind?) = s(R.string.notif_end_title, s(kind.precipitationNounRes()))

  override fun endText(time: String) = s(R.string.notif_end_text, time)

  override fun endedText() = s(R.string.notif_ended_text)

  override fun officialTitle(alert: OfficialAlert) = alert.displayTitle(context)

  override fun officialUntil(untilMillis: Long, zone: ZoneId) =
    s(R.string.home_official_alert_until, TimeFormats.dayTime(untilMillis, zone))

  override fun officialFrom(onsetMillis: Long, zone: ZoneId) =
    s(R.string.home_official_alert_from, TimeFormats.dayTime(onsetMillis, zone))

  override fun officialSent(sentMillis: Long, zone: ZoneId) =
    s(R.string.official_alert_sent, TimeFormats.dayTime(sentMillis, zone))

  // Le risorse perdono lo spazio in coda.
  override fun officialSource() = s(R.string.notif_official_source).trimEnd() + " "

  override fun officialVerbatim() = s(R.string.notif_official_verbatim)

  override fun summaryDataAge(atMillis: Long, zone: ZoneId): String =
    s(R.string.summary_data_age, TimeFormats.time(atMillis, zone))

  override fun summaryTitle(locationName: String?) =
    if (locationName != null) s(R.string.summary_title_at, locationName) else s(R.string.summary_title)

  override fun kindLabel(kind: WeatherKind?): String? = kind?.labelRes()?.let { s(it) }

  override fun summaryTemperatures(maxCelsius: Double, minCelsius: Double): String {
    val formatter = units()
    return s(R.string.summary_temps, formatter.degrees(maxCelsius), formatter.degrees(minCelsius))
  }

  override fun summaryRain(probabilityPercent: Int, hour: String) = s(R.string.summary_rain, probabilityPercent, hour)

  override fun summaryBarometer(trendHpaPerHour: Double): String {
    val trend = when {
      trendHpaPerHour <= -0.5 -> R.string.trend_falling
      trendHpaPerHour >= 0.5 -> R.string.trend_rising
      else -> R.string.trend_steady
    }
    return s(R.string.summary_barometer, s(trend), units().pressureRate(trendHpaPerHour))
  }

  override fun summaryLocalAlert() = s(R.string.summary_local_alert)

  override fun summaryWatch() = s(R.string.summary_watch)

  override fun summaryRainWindow(probabilityPercent: Int, window: String) =
    s(R.string.summary_rain_window, probabilityPercent, s(windowPhraseRes(window)))

  override fun time(millis: Long, zone: ZoneId) = TimeFormats.time(millis, zone)

  override fun hour(millis: Long, zone: ZoneId) = TimeFormats.hour(millis, zone)

  override fun cycleNoPosition() = s(R.string.cycle_no_position)

  override fun cycleNote(
    nowMillis: Long,
    zone: ZoneId,
    trigger: CycleTrigger,
    providersResponding: Int?,
    providersTotal: Int?,
    fromSnapshot: Boolean,
    level: AlertLevel?,
    delivered: Int,
  ): String = buildString {
    append(TimeFormats.time(nowMillis, zone))
    append(" · ").append(
      s(
        when (trigger) {
          CycleTrigger.SAMPLING_PASS -> R.string.trigger_pass
          CycleTrigger.SURVEILLANCE_TICK -> R.string.trigger_surveillance
          CycleTrigger.DAILY_SUMMARY -> R.string.trigger_summary
          CycleTrigger.MANUAL -> R.string.trigger_manual
        },
      ),
    )
    if (providersResponding != null && providersTotal != null) {
      append(s(R.string.cycle_providers, providersResponding, providersTotal))
      if (fromSnapshot) append(s(R.string.cycle_snapshot))
    } else {
      append(s(R.string.cycle_no_weather))
    }
    append(s(R.string.cycle_verdict, level?.let { s(it.labelRes()).lowercase() } ?: s(R.string.cycle_verdict_absent)))
    append(context.resources.getQuantityString(R.plurals.cycle_notifications, delivered, delivered))
  }

  override fun actionOpenRadar() = s(R.string.notif_action_open_radar)
  override fun actionSnooze() = s(R.string.notif_action_snooze)
  override fun actionMarkSeen() = s(R.string.notif_action_mark_seen)
  override fun actionUseful() = s(R.string.notif_action_useful)
  override fun actionTooFrequent() = s(R.string.notif_action_too_frequent)
  override fun actionFollowRain() = s(R.string.notif_action_follow_rain)
  override fun summaryDeltaWarmer(deltaFormatted: String) = s(R.string.summary_delta_warmer, deltaFormatted)
  override fun summaryDeltaCooler(deltaFormatted: String) = s(R.string.summary_delta_cooler, deltaFormatted)
  // Un'ampiezza senza segno nell'unita' scelta (°F scala 9/5, senza offset): "4°".
  override fun formatTemperatureDelta(absDeltaCelsius: Double): String = units().temperatureSpan(absDeltaCelsius, decimals = 0)
  override fun routineTitle(routineLabel: String) = s(R.string.notif_routine_title, routineLabel)
  override fun routineRainText(routineLabel: String, windowLabel: String) =
    s(R.string.notif_routine_rain_text, routineLabel, windowLabel)
  override fun episodeEtaText(startTime: String, probabilityPercent: Int) =
    s(R.string.notif_episode_eta_text, startTime, probabilityPercent)
  override fun episodeEtaEndText(startTime: String, endTime: String, probabilityPercent: Int) =
    s(R.string.notif_episode_eta_end_text, startTime, endTime, probabilityPercent)
  override fun episodeNowText(probabilityPercent: Int?) =
    probabilityPercent?.let { s(R.string.notif_episode_now_text, it) } ?: s(R.string.notif_episode_now_plain)
  override fun liveRainTitle() = s(R.string.live_rain_title)
  override fun liveRainApproaching(etaMinutes: Int) = s(R.string.live_rain_approaching, etaMinutes)
  override fun liveRainApproachingSoon() = s(R.string.live_rain_approaching_soon)
  override fun liveRainOngoing(etaMinutes: Int) = s(R.string.live_rain_ongoing, etaMinutes)
  override fun liveRainOngoingNoEta() = s(R.string.live_rain_ongoing_no_eta)
  override fun liveRainExpected(etaMinutes: Int) = s(R.string.live_rain_expected, etaMinutes)
  override fun liveRainExpectedNoEta() = s(R.string.home_rain_model_wet)
  override fun liveRainPossible() = s(R.string.home_rain_model_possible)
  override fun liveRainClearing() = s(R.string.live_rain_clearing)
  override fun liveRainFinished() = s(R.string.live_rain_finished)
}
