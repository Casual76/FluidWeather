package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Event
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.fluid.icons.History
import dev.antigravity.fluidengine.ui.fluid.icons.Leaderboard
import dev.pampa.fluidweather.core.model.ActivityWindow
import dev.pampa.fluidweather.core.model.CloudLevel
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.WellbeingKind
import dev.pampa.fluidweather.core.model.WellbeingLevel
import dev.pampa.fluidweather.core.model.WellbeingSignal
import dev.pampa.fluidweather.core.model.WellbeingSource
import dev.pampa.fluidweather.core.model.WindLevel
import dev.pampa.fluidweather.core.model.WindowDay
import dev.pampa.fluidweather.core.model.WindowFact
import dev.pampa.fluidweather.core.model.WindowLimit
import dev.pampa.fluidweather.core.model.WindowQuality
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.rainRowLabelRes
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.Instant
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Ondata 2c-4a · Le parole delle schede e delle pagine del Laboratorio. Ogni frase è intera (TalkBack la legge così com'è),
 * le misure passano dal formattatore delle unità dell'utente, gli orari dal fuso della località, e niente «~».
 */

/** Il titolo di una pagina del Laboratorio: lo stesso della sua riga nel Laboratorio. */
internal val HomeLabPage.titleRes: Int
  get() = when (this) {
    HomeLabPage.ACTIVITIES -> R.string.lab_activity_windows_title
    HomeLabPage.YESTERDAY -> R.string.lab_yesterday_title
    HomeLabPage.WELLBEING -> R.string.lab_wellbeing_title
    HomeLabPage.DIARY -> R.string.lab_diary_title
  }

internal fun HomeLabPage.icon() = when (this) {
  HomeLabPage.ACTIVITIES -> FluidIcons.Event
  HomeLabPage.YESTERDAY -> FluidIcons.History
  // Un'icona neutra: la scheda parla del tempo, non della salute.
  HomeLabPage.WELLBEING -> FluidIcons.Tune
  HomeLabPage.DIARY -> FluidIcons.Leaderboard
}

@Composable
@ReadOnlyComposable
internal fun activityName(activity: OutdoorActivity): String = stringResource(
  when (activity) {
    OutdoorActivity.RUN -> R.string.lab_activity_run
    OutdoorActivity.BIKE -> R.string.lab_activity_bike
    OutdoorActivity.LAUNDRY -> R.string.lab_activity_laundry
    OutdoorActivity.GOLDEN_HOUR -> R.string.lab_activity_golden_hour
    OutdoorActivity.STARS -> R.string.lab_activity_stars
  },
)

/** «Oggi», «Domani»; per le stelle «Stanotte», «Domani notte». */
@Composable
@ReadOnlyComposable
internal fun dayLabel(activity: OutdoorActivity, day: WindowDay): String = stringResource(
  when {
    activity == OutdoorActivity.STARS && day == WindowDay.TODAY -> R.string.lab_night_today
    activity == OutdoorActivity.STARS -> R.string.lab_night_tomorrow
    day == WindowDay.TODAY -> R.string.common_today
    else -> R.string.common_tomorrow
  },
)

/**
 * Un orario con la sua preposizione, nel fuso della località: «dalle 8:00», «dalle 11:00», ma «dall'1:00»
 * ([TimePrepositions]). In inglese le due forme sono uguali.
 */
@Composable
@ReadOnlyComposable
private fun timePhrase(millis: Long, zone: ZoneId, plain: Int, elided: Int): String {
  val hour = Instant.ofEpochMilli(millis).atZone(zone).hour
  return stringResource(if (TimePrepositions.elides(hour, TimeFormats.is24Hour())) elided else plain, TimeFormats.time(millis, zone))
}

@Composable
@ReadOnlyComposable
internal fun timeFrom(millis: Long, zone: ZoneId): String = timePhrase(millis, zone, R.string.lab_time_from, R.string.lab_time_from_elided)

@Composable
@ReadOnlyComposable
internal fun timeTo(millis: Long, zone: ZoneId): String = timePhrase(millis, zone, R.string.lab_time_to, R.string.lab_time_to_elided)

@Composable
@ReadOnlyComposable
internal fun timeAt(millis: Long, zone: ZoneId): String = timePhrase(millis, zone, R.string.lab_time_at, R.string.lab_time_at_elided)

/**
 * «dalle 9:20 alle 22:00» nel fuso della località; «da adesso alle 22:00» se la finestra è già cominciata (un orario di
 * inizio che scorre a ogni giro non dice niente).
 */
@Composable
@ReadOnlyComposable
internal fun windowRange(window: ActivityWindow, zone: ZoneId): String = if (window.startsNow) {
  stringResource(R.string.lab_window_from_now, timeTo(window.endMillis, zone))
} else {
  stringResource(R.string.lab_window_from_to, timeFrom(window.startMillis, zone), timeTo(window.endMillis, zone))
}

/** «Bene dalle 9:20 alle 22:00», «Si può fare dalle 14:00 alle 16:00». */
@Composable
@ReadOnlyComposable
internal fun windowHeadline(window: ActivityWindow, zone: ZoneId): String = stringResource(
  if (window.quality == WindowQuality.GOOD) R.string.lab_window_good else R.string.lab_window_fair,
  windowRange(window, zone),
)

/** «asciutto, vento debole, percepiti 14°». */
@Composable
@ReadOnlyComposable
internal fun factsText(facts: List<WindowFact>, units: UnitFormatter): String =
  facts.map { factText(it, units) }.joinToString(stringResource(R.string.lab_fact_separator))

@Composable
@ReadOnlyComposable
internal fun factText(fact: WindowFact, units: UnitFormatter): String = when (fact) {
  WindowFact.Dry -> stringResource(R.string.lab_fact_dry)
  is WindowFact.RainChance -> stringResource(R.string.lab_fact_rain_chance, units.percent(fact.percent / 100.0))
  is WindowFact.Wind -> when (fact.level) {
    WindLevel.CALM -> stringResource(R.string.lab_fact_wind_calm)
    WindLevel.MODERATE -> stringResource(R.string.lab_fact_wind_moderate, units.wind(fact.kmh))
    WindLevel.STRONG -> stringResource(R.string.lab_fact_wind_strong, units.wind(fact.kmh))
  }
  is WindowFact.Gusts -> stringResource(R.string.lab_fact_gusts, units.wind(fact.kmh))
  is WindowFact.FeelsLike -> stringResource(R.string.lab_fact_feels_like, units.degrees(fact.celsius))
  is WindowFact.Temperature -> stringResource(R.string.lab_fact_air_temperature, units.degrees(fact.celsius))
  is WindowFact.HighUv -> stringResource(R.string.lab_fact_high_uv, units.num(fact.index, 0))
  is WindowFact.Humidity -> stringResource(
    if (fact.dry) R.string.lab_fact_dry_air else R.string.lab_fact_humid_air,
    units.percent(fact.percent / 100.0),
  )
  is WindowFact.Clouds -> when (fact.level) {
    CloudLevel.CLEAR -> stringResource(R.string.lab_fact_clear_sky)
    CloudLevel.SOME -> stringResource(R.string.lab_fact_some_clouds, units.percent(fact.percent / 100.0))
    CloudLevel.OVERCAST -> stringResource(R.string.lab_fact_overcast)
  }
  is WindowFact.Darkness -> stringResource(if (fact.full) R.string.lab_fact_full_dark else R.string.lab_fact_partial_dark)
  is WindowFact.Moon -> if (fact.up) {
    stringResource(R.string.lab_fact_moon_up, units.percent(fact.illuminationPercent / 100.0))
  } else {
    stringResource(R.string.lab_fact_moon_down)
  }
}

/** La ragione in parole: «pioggia», «vento», «cielo che non diventa mai buio». */
@Composable
@ReadOnlyComposable
internal fun limitText(limit: WindowLimit): String = stringResource(
  when (limit) {
    WindowLimit.STORM -> R.string.lab_limit_storm
    WindowLimit.RAIN -> R.string.lab_limit_rain
    WindowLimit.WIND -> R.string.lab_limit_wind
    WindowLimit.HEAT -> R.string.lab_limit_heat
    WindowLimit.COLD -> R.string.lab_limit_cold
    WindowLimit.UV -> R.string.lab_limit_uv
    WindowLimit.HUMIDITY -> R.string.lab_limit_humidity
    WindowLimit.NIGHT -> R.string.lab_limit_night
    WindowLimit.CLOUDS -> R.string.lab_limit_clouds
    WindowLimit.MOONLIGHT -> R.string.lab_limit_moonlight
    WindowLimit.BRIGHT_NIGHT -> R.string.lab_limit_bright_night
    WindowLimit.NO_DATA -> R.string.lab_limit_no_data
  },
)

@Composable
@ReadOnlyComposable
internal fun wellbeingLevelText(level: WellbeingLevel): String = stringResource(
  when (level) {
    WellbeingLevel.CALM -> R.string.lab_wellbeing_level_calm
    WellbeingLevel.NOTICEABLE -> R.string.lab_wellbeing_level_noticeable
    WellbeingLevel.STRONG -> R.string.lab_wellbeing_level_strong
  },
)

@Composable
@ReadOnlyComposable
internal fun wellbeingTitle(kind: WellbeingKind): String = stringResource(
  when (kind) {
    WellbeingKind.PRESSURE_DROP -> R.string.lab_wellbeing_pressure_title
    WellbeingKind.TEMPERATURE_SWING -> R.string.lab_wellbeing_swing_title
    WellbeingKind.MUGGINESS -> R.string.lab_wellbeing_heat_title
  },
)

/** La frase breve della scheda per il segnale più forte (che non è tranquillo). */
@Composable
@ReadOnlyComposable
internal fun wellbeingCardText(signal: WellbeingSignal): String {
  val strong = signal.level == WellbeingLevel.STRONG
  return stringResource(
    when (signal.kind) {
      WellbeingKind.PRESSURE_DROP -> if (strong) R.string.lab_wellbeing_card_pressure_strong else R.string.lab_wellbeing_card_pressure
      WellbeingKind.TEMPERATURE_SWING -> if (strong) R.string.lab_wellbeing_card_swing_strong else R.string.lab_wellbeing_card_swing
      WellbeingKind.MUGGINESS -> if (strong) R.string.lab_wellbeing_card_heat_strong else R.string.lab_wellbeing_card_heat
    },
  )
}

/**
 * Il numero di un segnale, nelle unità dell'utente e con la sua frase. Il barometro dice il ritmo («−1,5 hPa/h, cioè
 * −4,5 hPa in 3 ore a questo ritmo»): la pendenza può poggiare su meno di tre ore di storia, e la frase non lo nasconde.
 */
@Composable
@ReadOnlyComposable
internal fun wellbeingDetail(signal: WellbeingSignal, units: UnitFormatter, zone: ZoneId): String = when (signal.kind) {
  WellbeingKind.PRESSURE_DROP -> if (signal.source == WellbeingSource.SENSOR) {
    stringResource(R.string.lab_wellbeing_pressure_sensor, units.pressureRate(signal.value / 3.0), units.pressureDelta(signal.value))
  } else {
    stringResource(
      R.string.lab_wellbeing_pressure_forecast,
      units.pressureDelta(signal.value),
      signal.atMillis?.let { timeFrom(it, zone) } ?: "",
    )
  }
  WellbeingKind.TEMPERATURE_SWING -> stringResource(
    if (signal.towardTomorrow) R.string.lab_wellbeing_swing_tomorrow else R.string.lab_wellbeing_swing_yesterday,
    units.degreesDelta(signal.value, 0),
  )
  WellbeingKind.MUGGINESS -> {
    val time = signal.atMillis?.let { timeAt(it, zone) } ?: ""
    val wetBulb = signal.wetBulbC
    if (wetBulb != null) {
      stringResource(R.string.lab_wellbeing_heat_peak, time, units.degrees(signal.value), units.degrees(wetBulb))
    } else {
      stringResource(R.string.lab_wellbeing_heat_peak_no_wet_bulb, time, units.degrees(signal.value))
    }
  }
}

/** Una temperatura di differenza arrotondata all'intero nelle unità dell'utente, senza segno: «3°». */
internal fun UnitFormatter.wholeDegreesSpan(deltaCelsius: Double): String = temperatureSpan(kotlin.math.abs(deltaCelsius), 0)

/** Vero se la differenza, arrotondata all'intero nelle unità dell'utente, è zero: allora «come ieri». */
internal fun UnitFormatter.roundsToZero(deltaCelsius: Double): Boolean =
  dev.pampa.fluidweather.core.model.UnitMath.temperatureDelta(deltaCelsius, units.temperature).roundToInt() == 0

/** Le ore tipiche con un decimale («2,4»). */
internal fun UnitFormatter.hours1(value: Double): String = num(value, 1)

/** Il nome di una fonte della pioggia: il barometro e i riferimenti hanno il loro nome, i provider quello del registro. */
@Composable
@ReadOnlyComposable
internal fun sourceLabel(providerId: String): String =
  rainRowLabelRes(providerId)?.let { stringResource(it) }
    ?: ProviderRegistry.all.firstOrNull { it.id == providerId }?.label
    ?: providerId
