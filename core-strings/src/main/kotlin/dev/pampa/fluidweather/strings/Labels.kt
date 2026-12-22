package dev.pampa.fluidweather.strings

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.MoonPhase
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertHazard
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.nowcast.cleaning.RejectionReason
import dev.pampa.fluidweather.nowcast.features.ContextTier
import dev.pampa.fluidweather.nowcast.learning.PlattStatus
import dev.pampa.fluidweather.nowcast.learning.PlattVariant
import dev.pampa.fluidweather.nowcast.tide.TideSource
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/*
 * La mappa dai modelli alle parole. I modelli (core-model, nowcast) non conoscono le lingue:
 * portano enum e identificativi, e qui ogni valore trova la sua risorsa. Chi mostra un'etichetta
 * passa di qui, cosi' testata, notifiche e impostazioni dicono la stessa cosa nella stessa lingua.
 */

/**
 * Perche' l'ultima taratura e' andata come e' andata.
 *
 * L'esito viaggia come enum e vive su disco: le parole le mette qui chi le mostra, cosi'
 * sopravvive al riavvio e resta traducibile. `OK` non ha frase — quando e' andata bene non c'e'
 * niente da spiegare.
 */
@StringRes
fun CalibrationOutcome.messageRes(): Int? = when (this) {
  CalibrationOutcome.OK -> null
  CalibrationOutcome.NO_BAROMETER -> R.string.calib_no_barometer
  CalibrationOutcome.START_FAILED -> R.string.calib_start_failed_short
  CalibrationOutcome.NO_READINGS -> R.string.calib_no_readings
  CalibrationOutcome.NO_REFERENCE -> R.string.calib_no_reference
  CalibrationOutcome.TOO_FEW -> R.string.calib_too_few
  CalibrationOutcome.TOO_MUCH_MOVEMENT -> R.string.calib_too_much_movement
}

@StringRes
fun TideSource.pressureCaptionRes(): Int = when (this) {
  TideSource.NONE -> R.string.pressure_no_tide_caption
  TideSource.CLIMATOLOGICAL, TideSource.FITTED -> R.string.pressure_msl_caption
}

@StringRes
fun WeatherKind.labelRes(): Int? = when (this) {
  WeatherKind.CLEAR -> R.string.kind_clear
  WeatherKind.MOSTLY_CLEAR -> R.string.kind_mostly_clear
  WeatherKind.PARTLY_CLOUDY -> R.string.kind_partly_cloudy
  WeatherKind.CLOUDY -> R.string.kind_cloudy
  WeatherKind.FOG -> R.string.kind_fog
  WeatherKind.DRIZZLE -> R.string.kind_drizzle
  WeatherKind.RAIN -> R.string.kind_rain
  WeatherKind.HEAVY_RAIN -> R.string.kind_heavy_rain
  WeatherKind.SLEET -> R.string.kind_sleet
  WeatherKind.SNOW -> R.string.kind_snow
  WeatherKind.HEAVY_SNOW -> R.string.kind_heavy_snow
  WeatherKind.THUNDERSTORM -> R.string.kind_thunderstorm
  WeatherKind.UNKNOWN -> null
}

/** Il nome della precipitazione che sta arrivando o finendo: "Neve in arrivo", non "Pioggia". */
@StringRes
fun WeatherKind?.precipitationNounRes(): Int = when (this) {
  WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> R.string.kind_snow
  WeatherKind.SLEET -> R.string.kind_sleet
  WeatherKind.THUNDERSTORM -> R.string.kind_thunderstorm
  WeatherKind.DRIZZLE -> R.string.kind_drizzle
  else -> R.string.kind_rain
}

@StringRes
fun ObservedCondition.labelRes(): Int = when (this) {
  ObservedCondition.CLEAR -> R.string.kind_clear
  ObservedCondition.PARTLY_CLOUDY -> R.string.observed_partly_cloudy
  ObservedCondition.CLOUDY -> R.string.kind_cloudy
  ObservedCondition.FOG -> R.string.kind_fog
  ObservedCondition.DRIZZLE -> R.string.kind_drizzle
  ObservedCondition.RAIN -> R.string.kind_rain
  ObservedCondition.HEAVY_RAIN -> R.string.kind_heavy_rain
  ObservedCondition.THUNDERSTORM -> R.string.kind_thunderstorm
  ObservedCondition.SNOW -> R.string.kind_snow
  ObservedCondition.HAIL -> R.string.observed_hail
}

@StringRes
fun AqiBand.labelRes(): Int = when (this) {
  AqiBand.GOOD -> R.string.aqi_good
  AqiBand.FAIR -> R.string.aqi_fair
  AqiBand.MODERATE -> R.string.aqi_moderate
  AqiBand.POOR -> R.string.aqi_poor
  AqiBand.VERY_POOR -> R.string.aqi_very_poor
  AqiBand.EXTREMELY_POOR -> R.string.aqi_extremely_poor
}

/** Un inquinante come si scrive: il modello porta «NO2» e «Ozono», chi legge si aspetta NO₂ e O₃, in ogni lingua. */
fun pollutantName(id: String): String = when (id) {
  "NO2" -> "NO₂"
  "SO2" -> "SO₂"
  "Ozono" -> "O₃"
  else -> id
}

@StringRes
fun NotificationChannelKind.labelRes(): Int = when (this) {
  NotificationChannelKind.NOWCAST_ALERT -> R.string.channel_nowcast_alert
  NotificationChannelKind.PRECIPITATION -> R.string.channel_precipitation
  NotificationChannelKind.OFFICIAL_ALERTS -> R.string.channel_official
  NotificationChannelKind.DAILY_SUMMARY -> R.string.channel_summary
}

@StringRes
fun NotificationChannelKind.descriptionRes(): Int = when (this) {
  NotificationChannelKind.NOWCAST_ALERT -> R.string.channel_nowcast_alert_desc
  NotificationChannelKind.PRECIPITATION -> R.string.channel_precipitation_desc
  NotificationChannelKind.OFFICIAL_ALERTS -> R.string.channel_official_desc
  NotificationChannelKind.DAILY_SUMMARY -> R.string.channel_summary_desc
}

@StringRes
fun OfficialAlertLevel.labelRes(): Int = when (this) {
  OfficialAlertLevel.GREEN -> R.string.alert_level_green
  OfficialAlertLevel.YELLOW -> R.string.alert_level_yellow
  OfficialAlertLevel.ORANGE -> R.string.alert_level_orange
  OfficialAlertLevel.RED -> R.string.alert_level_red
}

@StringRes
fun OfficialAlertHazard.labelRes(): Int = when (this) {
  OfficialAlertHazard.WIND -> R.string.alert_hazard_wind
  OfficialAlertHazard.SNOW_ICE -> R.string.alert_hazard_snow_ice
  OfficialAlertHazard.THUNDERSTORM -> R.string.alert_hazard_thunderstorm
  OfficialAlertHazard.FOG -> R.string.alert_hazard_fog
  OfficialAlertHazard.HIGH_TEMPERATURE -> R.string.alert_hazard_heat
  OfficialAlertHazard.LOW_TEMPERATURE -> R.string.alert_hazard_cold
  OfficialAlertHazard.COASTAL_EVENT -> R.string.alert_hazard_coastal
  OfficialAlertHazard.FOREST_FIRE -> R.string.alert_hazard_fire
  OfficialAlertHazard.AVALANCHE -> R.string.alert_hazard_avalanche
  OfficialAlertHazard.RAIN -> R.string.alert_hazard_rain
  OfficialAlertHazard.FLOOD -> R.string.alert_hazard_flood
  OfficialAlertHazard.RAIN_FLOOD -> R.string.alert_hazard_rain_flood
  OfficialAlertHazard.MARINE -> R.string.alert_hazard_marine
  OfficialAlertHazard.DROUGHT -> R.string.alert_hazard_drought
}

/**
 * «Arancione · Temporali»: il livello per primo, a parole, cosi' il colore non e' l'unica informazione.
 * NWS non usa i colori: vale la gravita' che dichiara, con l'evento come l'ha scritto.
 */
fun OfficialAlert.displayTitle(context: Context): String {
  val levelRes = if (source == OfficialAlertSource.METEOALARM) level.labelRes() else when (severityRank()) {
    4 -> R.string.alert_severity_extreme
    3 -> R.string.alert_severity_severe
    2 -> R.string.alert_severity_moderate
    1 -> R.string.alert_severity_minor
    else -> null
  }
  val hazardText = hazard?.let { context.getString(it.labelRes()) } ?: event
  return if (levelRes == null) hazardText else "${context.getString(levelRes)} · $hazardText"
}

/** «Inizia: … · Scade: …», nel fuso del posto; l'inizio solo finche' deve venire. Null se non si sa niente dei due. */
fun OfficialAlert.whenLine(context: Context, zone: ZoneId, nowMillis: Long): String? = listOfNotNull(
  onsetMillis?.takeIf { it > nowMillis }?.let { context.getString(R.string.home_official_alert_from, TimeFormats.dayTime(it, zone)) },
  expiresMillis?.let { context.getString(R.string.home_official_alert_until, TimeFormats.dayTime(it, zone)) },
).joinToString(" · ").takeIf { it.isNotEmpty() }

/**
 * Quando vale, detto come si parla: «Fino alle 18:30», «Da domani alle 9», «Fino a tutto giovedì». E' la riga della barra
 * in Home; gli orari per esteso li dice [whenLine] nel foglio. Chi deve ancora cominciare dice l'inizio, gli altri la fine.
 */
fun OfficialAlert.spokenWhen(context: Context, zone: ZoneId, nowMillis: Long): String? {
  fun day(date: LocalDate): String {
    val ahead = ChronoUnit.DAYS.between(Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate(), date)
    // Da una settimana in poi il solo nome del giorno ne indicherebbe due.
    return if (ahead == 1L) context.getString(R.string.alert_tomorrow) else TimeFormats.spokenDay(date, withDate = ahead > 6)
  }
  val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
  onsetMillis?.takeIf { it > nowMillis }?.let { millis ->
    val start = Instant.ofEpochMilli(millis).atZone(zone)
    val date = start.toLocalDate()
    val time = TimeFormats.spokenTime(millis, zone)
    return when {
      start.toLocalTime() == LocalTime.MIDNIGHT ->
        if (date == today.plusDays(1)) context.getString(R.string.alert_from_midnight) else context.getString(R.string.alert_from_day, day(date))
      date == today -> context.getString(if (isOneOClock(time)) R.string.alert_from_time_one else R.string.alert_from_time, time)
      else -> context.getString(R.string.alert_from_day_time, day(date), atTime(context, time))
    }
  }
  return expiresMillis?.let { millis ->
    // «23:59» e «00:00 del giorno dopo» sono la stessa fine della giornata.
    val end = Instant.ofEpochMilli(millis).atZone(zone)
    val endOfDay = end.toLocalTime().let { it == LocalTime.MIDNIGHT || it >= LocalTime.of(23, 59) }
    val date = if (end.toLocalTime() == LocalTime.MIDNIGHT) end.toLocalDate().minusDays(1) else end.toLocalDate()
    val time = TimeFormats.spokenTime(millis, zone)
    when {
      endOfDay ->
        if (date == today) context.getString(R.string.alert_until_midnight) else context.getString(R.string.alert_until_day_end, day(date))
      date == today -> context.getString(if (isOneOClock(time)) R.string.alert_until_time_one else R.string.alert_until_time, time)
      else -> context.getString(R.string.alert_until_day_time, day(date), atTime(context, time))
    }
  }
}

/** «alle 9», «all'1». */
private fun atTime(context: Context, time: String): String =
  context.getString(if (isOneOClock(time)) R.string.alert_at_one else R.string.alert_at, time)

internal fun isOneOClock(time: String) = time.startsWith("1") && time.getOrNull(1)?.isDigit() != true

/**
 * «EUMETNET – MeteoAlarm · Emessa: …». I termini di MeteoAlarm (§5, letti il 22/12/2026) chiedono fonte e ora di
 * emissione dove si ridistribuisce un'allerta: foglio, notifica, cartolina, messaggio a un amico, orologio. La barra in
 * Home dice solo livello, pericolo e quando, e porta al foglio con un tocco (scelta di Alessio, lotto 4).
 */
fun OfficialAlert.sourceLine(context: Context, zone: ZoneId): String = listOfNotNull(
  source.label,
  sentMillis?.let { context.getString(R.string.official_alert_sent, TimeFormats.dayTime(it, zone)) },
).joinToString(" · ")

@StringRes
fun SamplingMode.labelRes(): Int = when (this) {
  SamplingMode.MASSIMA -> R.string.sampling_massima
  SamplingMode.BILANCIATA -> R.string.sampling_bilanciata
  SamplingMode.RISPARMIO -> R.string.sampling_risparmio
  SamplingMode.MINIMA -> R.string.sampling_minima
}

@StringRes
fun SamplingMode.descriptionRes(): Int = when (this) {
  SamplingMode.MASSIMA -> R.string.sampling_massima_desc
  SamplingMode.BILANCIATA -> R.string.sampling_bilanciata_desc
  SamplingMode.RISPARMIO -> R.string.sampling_risparmio_desc
  SamplingMode.MINIMA -> R.string.sampling_minima_desc
}

@StringRes
fun GlassLevel.labelRes(): Int = when (this) {
  GlassLevel.FULL -> R.string.glass_full
  GlassLevel.REDUCED -> R.string.glass_reduced
  GlassLevel.OFF -> R.string.glass_off
}

@StringRes
fun GlassLevel.descriptionRes(): Int = when (this) {
  GlassLevel.FULL -> R.string.glass_full_desc
  GlassLevel.REDUCED -> R.string.glass_reduced_desc
  GlassLevel.OFF -> R.string.glass_off_desc
}

@StringRes
fun MoonPhase.labelRes(): Int = when (this) {
  MoonPhase.NEW -> R.string.moon_new
  MoonPhase.WAXING_CRESCENT -> R.string.moon_waxing_crescent
  MoonPhase.FIRST_QUARTER -> R.string.moon_first_quarter
  MoonPhase.WAXING_GIBBOUS -> R.string.moon_waxing_gibbous
  MoonPhase.FULL -> R.string.moon_full
  MoonPhase.WANING_GIBBOUS -> R.string.moon_waning_gibbous
  MoonPhase.LAST_QUARTER -> R.string.moon_last_quarter
  MoonPhase.WANING_CRESCENT -> R.string.moon_waning_crescent
}

@StringRes
fun AlertLevel.labelRes(): Int = when (this) {
  AlertLevel.QUIETE -> R.string.level_quiet
  AlertLevel.SORVEGLIANZA -> R.string.level_watch
  AlertLevel.ALLERTA -> R.string.level_alert
}

@StringRes
fun SampleSource.labelRes(): Int = when (this) {
  SampleSource.PERIODIC -> R.string.sample_source_periodic
  SampleSource.SURVEILLANCE -> R.string.sample_source_surveillance
  SampleSource.MANUAL_BURST -> R.string.sample_source_manual
  SampleSource.CONTINUOUS -> R.string.sample_source_continuous
  SampleSource.CALIBRATION -> R.string.sample_source_calibration
}

@StringRes
fun RejectionReason.labelRes(): Int = when (this) {
  RejectionReason.ANOMALOUS_VARIANCE -> R.string.reject_variance
  RejectionReason.VEHICLE -> R.string.reject_vehicle
  RejectionReason.ALTITUDE_CHANGE -> R.string.reject_altitude
  RejectionReason.NON_WEATHER_JUMP -> R.string.reject_jump
}

@StringRes
fun RejectionReason.shortLabelRes(): Int = when (this) {
  RejectionReason.ANOMALOUS_VARIANCE -> R.string.reject_short_variance
  RejectionReason.VEHICLE -> R.string.reject_short_vehicle
  RejectionReason.ALTITUDE_CHANGE -> R.string.reject_short_altitude
  RejectionReason.NON_WEATHER_JUMP -> R.string.reject_short_jump
}

/** Le finestre del verdetto ("0-1h", "1-3h", "3-6h") come titolo: "Entro un'ora". */
@StringRes
fun windowLabelRes(window: String): Int = when (window) {
  "0-1h" -> R.string.window_0_1
  "1-3h" -> R.string.window_1_3
  "3-6h" -> R.string.window_3_6
  else -> R.string.window_other
}

/** Le stesse finestre dentro una frase: "pioggia probabile entro un'ora". */
@StringRes
fun windowPhraseRes(window: String): Int = when (window) {
  "0-1h" -> R.string.window_phrase_0_1
  "1-3h" -> R.string.window_phrase_1_3
  "3-6h" -> R.string.window_phrase_3_6
  else -> R.string.window_phrase_other
}

/**
 * I nomi delle feature del modello ([dev.pampa.fluidweather.nowcast.features.FeatureExtractorV3.names])
 * sono il contratto del modello addestrato e non cambiano; qui diventano parole.
 */
@StringRes
fun featureLabelRes(name: String): Int = when (name) {
  "tendenza-1h" -> R.string.feature_trend_1h
  "tendenza-3h" -> R.string.feature_trend_3h
  "tendenza-6h" -> R.string.feature_trend_6h
  "tendenza-12h" -> R.string.feature_trend_12h
  "accelerazione-3h" -> R.string.feature_acceleration_3h
  "anomalia-livello" -> R.string.feature_level_anomaly
  "caduta-3h" -> R.string.feature_fall_3h
  "caduta-con-aria-umida" -> R.string.feature_fall_moist_air
  "umidita" -> R.string.feature_humidity
  "spread-rugiada" -> R.string.feature_dew_spread
  "copertura" -> R.string.feature_cloud_cover
  "cielo-coperto" -> R.string.feature_overcast
  "aria-satura" -> R.string.feature_saturated_air
  "vento" -> R.string.feature_wind
  "rotazione-vento-3h" -> R.string.feature_wind_rotation_3h
  "pioggia-ultima-ora" -> R.string.feature_rain_last_hour
  "pioggia-ultime-3h" -> R.string.feature_rain_last_3h
  "tendenza-provider-3h" -> R.string.feature_provider_trend_3h
  "ora-sin", "ora-cos" -> R.string.feature_hour
  // Le ventidue del v3 (FeatureExtractorV3.TAIL). Le baseline esistono una volta per finestra, ma ogni
  // modello di finestra vede solo la sua: la parola e' la stessa.
  "eta-contesto-ore" -> R.string.feature_context_age
  "piove-adesso" -> R.string.feature_raining_now
  "pioggia-ultime-6h" -> R.string.feature_rain_last_6h
  "ore-da-ultima-pioggia" -> R.string.feature_hours_since_rain
  "tendenza-nuvole-3h" -> R.string.feature_cloud_trend_3h
  "tendenza-rugiada-3h" -> R.string.feature_dew_trend_3h
  "tendenza-temperatura-3h" -> R.string.feature_temperature_trend_3h
  "giorno-sin", "giorno-cos" -> R.string.feature_season
  "convezione-pomeridiana" -> R.string.feature_afternoon_convection
  "clima-0-1h", "clima-1-3h", "clima-3-6h" -> R.string.feature_local_climatology
  "persistenza-0-1h", "persistenza-1-3h", "persistenza-3-6h" -> R.string.feature_local_persistence
  "regola-barometrica-0-1h", "regola-barometrica-1-3h", "regola-barometrica-3-6h" -> R.string.feature_barometric_rule
  "livello-mare" -> R.string.feature_sea_level
  "normale-assente" -> R.string.feature_normal_missing
  "clima-locale" -> R.string.feature_local_tables
  else -> R.string.feature_unknown
}

/**
 * Le righe locali e di riferimento della classifica pioggia: il barometro, la sua ombra, "sempre 0%"
 * e la climatologia non hanno un descrittore di provider, e il nome lo mette chi le mostra.
 *
 * Gli id sono quelli di [RainBoardIds], l'unica fonte: prima ce n'erano due copie scritte a mano
 * (qui e in `ForecastVerifier`) e nessun legame fra loro. Un provider vero restituisce null: la sua
 * etichetta sta nel registro dei provider, che questo modulo non vede.
 */
@StringRes
fun rainRowLabelRes(id: String): Int? = when (id) {
  RainBoardIds.BAROMETER -> R.string.your_barometer
  RainBoardIds.BAROMETER_SOLO -> R.string.ref_barometer_solo
  RainBoardIds.ALWAYS_ZERO -> R.string.ref_always_zero
  RainBoardIds.CLIMATOLOGY -> R.string.ref_climatology
  else -> null
}

/** I sedici punti della rosa dei venti nella lingua corrente, da dove il vento VIENE. */
fun compassPoint(resources: Resources, degrees: Double): String {
  val names = resources.getString(R.string.compass_points).split(',')
  val index = ((degrees % 360 + 360) % 360 / 22.5 + 0.5).toInt() % 16
  return names.getOrElse(index) { "" }
}

/** «da nord-est»: la rosa dei venti per chi ascolta, che di «NE» sentirebbe due lettere. */
fun spokenWindFrom(resources: Resources, degrees: Double): String {
  val names = resources.getString(R.string.compass_spoken).split(',')
  return resources.getString(R.string.a11y_from_point, names.getOrElse((((degrees % 360 + 360) % 360) / 45.0 + 0.5).toInt() % 8) { "" })
}

/** La fascia dell'indice UV secondo la scala OMS: le stesse soglie della pagina dei dettagli. */
@StringRes
fun uvLabelRes(uv: Double): Int = when {
  uv < 3 -> R.string.uv_low
  uv < 6 -> R.string.uv_moderate
  uv < 8 -> R.string.uv_high
  uv < 11 -> R.string.uv_very_high
  else -> R.string.uv_extreme
}

/** La visibilita' a parole: le stesse soglie della pagina dei dettagli. */
@StringRes
fun visibilityLabelRes(meters: Double): Int = when {
  meters >= 10_000 -> R.string.visibility_excellent
  meters >= 4_000 -> R.string.visibility_good
  meters >= 1_000 -> R.string.visibility_reduced
  else -> R.string.details_visibility_fog
}

/** Come si sente il punto di rugiada: secco, comodo, umido, afoso. */
@StringRes
fun dewPointLabelRes(dewPointC: Double): Int = when {
  dewPointC < 10 -> R.string.details_dew_dry
  dewPointC < 16 -> R.string.details_dew_comfortable
  dewPointC < 21 -> R.string.details_dew_humid
  else -> R.string.details_dew_muggy
}

/** Il livello di contesto a parole: quanto contesto dei provider ha il verdetto, e se la climatologia c'e'. */
@StringRes
fun ContextTier.labelRes(): Int = when (this) {
  ContextTier.FRESH -> R.string.nowcast_tier_fresh
  ContextTier.STALE -> R.string.nowcast_tier_stale
  ContextTier.NONE -> R.string.nowcast_tier_none
  ContextTier.NONE_NOCLIMA -> R.string.nowcast_tier_none_noclima
}

/** La famiglia di mappe di Platt (un regime di contesto) a parole. */
@StringRes
fun PlattVariant.labelRes(): Int = when (this) {
  PlattVariant.FRESH -> R.string.learning_variant_fresh
  PlattVariant.STALE -> R.string.learning_variant_stale
  PlattVariant.NONE -> R.string.learning_variant_none
  // Il modello arricchito (P5) non ha ancora mappe: finche' non le ha, dice come il regime senza contesto.
  PlattVariant.ENHANCED -> R.string.learning_variant_none
}

/**
 * Perche' una mappa di Platt e' attiva o no. Lo stato viaggia su disco come nome ([PlattStatus.name])
 * e qui trova le parole; `null` per un nome che questa versione non conosce (scritto da una piu' nuova).
 * ACTIVE non ha una frase fissa: la pagina mostra il guadagno fuori campione.
 */
@StringRes
fun plattStatusLabelRes(status: String): Int? = when (runCatching { PlattStatus.valueOf(status) }.getOrNull()) {
  PlattStatus.ACTIVE -> R.string.learning_active_gain
  PlattStatus.NO_OUT_OF_SAMPLE_GAIN -> R.string.learning_reason_no_gain
  PlattStatus.TOO_FEW_SAMPLES -> R.string.learning_reason_too_few
  PlattStatus.TOO_FEW_WET -> R.string.learning_reason_too_few_wet
  PlattStatus.TOO_FEW_DRY -> R.string.learning_reason_too_few_dry
  PlattStatus.GUARD_TOO_FEW_TEST -> R.string.learning_reason_guard_test
  PlattStatus.GUARD_TRAIN_TOO_SMALL -> R.string.learning_reason_guard_train
  PlattStatus.NOT_CONVERGED -> R.string.learning_reason_not_converged
  null -> null
}
