package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.ActivityDayOutlook
import dev.pampa.fluidweather.core.model.ActivityOutlook
import dev.pampa.fluidweather.core.model.DayComparison
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.model.WellbeingKind
import dev.pampa.fluidweather.core.model.WellbeingLevel
import dev.pampa.fluidweather.core.model.WellbeingReport
import dev.pampa.fluidweather.core.model.WellbeingSignal
import dev.pampa.fluidweather.core.model.WellbeingSource
import dev.pampa.fluidweather.core.model.Wellbeing
import dev.pampa.fluidweather.core.model.WindowLimit
import dev.pampa.fluidweather.core.model.WindowQuality
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.DiaryPeriod
import dev.pampa.fluidweather.core.weather.SourceDiaries
import dev.pampa.fluidweather.core.weather.SourceDiary
import dev.pampa.fluidweather.feature.home.HomeLabModel
import dev.pampa.fluidweather.feature.home.HomeLabPage
import dev.pampa.fluidweather.feature.home.LabValue
import dev.pampa.fluidweather.feature.home.activityName
import dev.pampa.fluidweather.feature.home.dayLabel
import dev.pampa.fluidweather.feature.home.factsText
import dev.pampa.fluidweather.feature.home.hours1
import dev.pampa.fluidweather.feature.home.limitText
import dev.pampa.fluidweather.feature.home.maxDeltaSentence
import dev.pampa.fluidweather.feature.home.nowDeltaSentence
import dev.pampa.fluidweather.feature.home.rainNormSentence
import dev.pampa.fluidweather.feature.home.sourceLabel
import dev.pampa.fluidweather.feature.home.wellbeingDetail
import dev.pampa.fluidweather.feature.home.wellbeingLevelText
import dev.pampa.fluidweather.feature.home.wellbeingTitle
import dev.pampa.fluidweather.feature.home.windowHeadline
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.ZoneId

/*
 * Ondata 2c-4a · Le pagine delle funzioni del Laboratorio. Lo stesso corpo nel foglio del telefono e nel pannello di
 * destra del tablet, come le pagine delle tessere. Righe in colonna (titolo, valore, dettaglio) e non affiancate: al 200%
 * del carattere e in RTL le frasi lunghe vanno a capo invece di schiacciarsi.
 */

/** Il corpo della pagina [page]. */
@Composable
internal fun LabPageBody(page: HomeLabPage, model: HomeLabModel) {
  Column(Modifier.fillMaxWidth().testTag("lab_page_${page.id}")) {
    when (page) {
      HomeLabPage.ACTIVITIES -> ready(model.activities, model) { ActivitiesPage(it, model) }
      HomeLabPage.YESTERDAY -> ready(model.comparison, model) { YesterdayPage(it) }
      HomeLabPage.WELLBEING -> ready(model.wellbeing, model) { WellbeingPage(it, model) }
      HomeLabPage.DIARY -> ready(model.diary, model) { DiaryPage(it) }
    }
  }
}

@Composable
private fun <T> ready(value: LabValue<T>, model: HomeLabModel, content: @Composable (T) -> Unit) {
  when (value) {
    LabValue.Loading -> PageNote(stringResource(R.string.lab_card_loading))
    LabValue.Unavailable -> PageNote(stringResource(R.string.lab_unavailable))
    is LabValue.Ready -> {
      LabZoneNote(model)
      content(value.value)
    }
  }
}

/**
 * Il fuso degli orari e dei giorni della pagina, come nelle altre pagine di dettaglio: detto quando non è quello del
 * telefono, o quando la località non ne ha uno e si usa quello del telefono.
 */
@Composable
private fun LabZoneNote(model: HomeLabModel) {
  val device = ZoneId.systemDefault()
  when {
    model.zoneSource == WeatherZoneSource.DEVICE_FALLBACK -> PageNote(stringResource(R.string.quality_device_times, device.id))
    model.zone != device -> PageNote(stringResource(R.string.celestial_zone_note, model.zone.id))
  }
}

/** Una riga di pagina: il titolo sopra, il valore (che può andare a capo) e il dettaglio sotto. */
@Composable
private fun LabRow(title: String, value: String, detail: String? = null) {
  Column(
    Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp)
      .semantics(mergeDescendants = true) {},
  ) {
    Text(title, style = MaterialTheme.typography.bodyMedium, color = Dim)
    Text(value, style = MaterialTheme.typography.titleSmall, color = White)
    if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Faint)
  }
}

// --------------------------------------------------------------------------------- quando conviene

@Composable
private fun ActivitiesPage(outlooks: List<ActivityOutlook>, model: HomeLabModel) {
  val units = rememberUnitFormatter()
  if (outlooks.none { it.hasData }) {
    PageNote(stringResource(R.string.lab_activities_empty))
  } else {
    outlooks.forEach { outlook ->
      PageSection(activityName(outlook.activity))
      outlook.days.forEach { day -> ActivityDayRow(outlook, day, model, units) }
    }
  }
  Column(Modifier.padding(top = 12.dp)) { PageNote(stringResource(R.string.lab_activities_note)) }
}

@Composable
private fun ActivityDayRow(outlook: ActivityOutlook, day: ActivityDayOutlook, model: HomeLabModel, units: UnitFormatter) {
  val title = dayLabel(outlook.activity, day.day)
  val best = day.best
  when {
    best != null -> {
      val facts = factsText(best.facts, units)
      val reason = if (best.quality == WindowQuality.FAIR) day.limit?.let { stringResource(R.string.lab_window_fair_reason, limitText(it)) } else null
      LabRow(title, windowHeadline(best, model.zone), listOfNotNull(facts.takeIf { it.isNotEmpty() }, reason).joinToString(". "))
    }
    day.finished -> LabRow(
      title,
      stringResource(if (outlook.activity == OutdoorActivity.STARS) R.string.lab_window_finished_night else R.string.lab_window_finished),
    )
    day.hoursConsidered == 0 || day.limit == WindowLimit.NO_DATA -> LabRow(title, stringResource(R.string.lab_window_no_data))
    else -> LabRow(
      title,
      stringResource(R.string.lab_window_none),
      day.limit?.let { stringResource(R.string.lab_window_none_reason, limitText(it)) },
    )
  }
}

// ---------------------------------------------------------------------------------- ieri contro oggi

@Composable
private fun YesterdayPage(comparison: DayComparison?) {
  val units = rememberUnitFormatter()
  if (comparison == null || (comparison.maxDelta == null && comparison.nowDelta == null && comparison.yesterdayRainMm == null)) {
    PageNote(stringResource(R.string.lab_yesterday_empty))
  }
  if (comparison != null) {
    comparison.maxDelta?.let { delta ->
      LabRow(
        stringResource(R.string.common_today),
        maxDeltaSentence(delta.deltaC, delta.trend, units),
        stringResource(R.string.lab_yesterday_highs, units.degrees(delta.todayC), units.degrees(delta.yesterdayC)),
      )
    }
    comparison.nowDelta?.let { delta ->
      LabRow(
        stringResource(R.string.common_now),
        nowDeltaSentence(delta.deltaC, delta.trend, units),
        stringResource(R.string.lab_yesterday_now_values, units.degrees(delta.todayC), units.degrees(delta.yesterdayC)),
      )
    }
    comparison.yesterdayRainMm?.let { mm ->
      LabRow(
        stringResource(R.string.common_yesterday),
        if (mm < 0.1) stringResource(R.string.lab_yesterday_no_rain) else stringResource(R.string.lab_yesterday_rain, units.precipitation(mm)),
      )
    }
    comparison.rainNorm?.let { norm ->
      PageSection(stringResource(R.string.lab_norm_title))
      LabRow(
        stringResource(R.string.widget_precipitation),
        rainNormSentence(norm.trend),
        stringResource(R.string.lab_norm_hours, norm.todayWetHours.toString(), units.hours1(norm.typicalWetHours)),
      )
    }
  }
  Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    PageNote(stringResource(R.string.lab_yesterday_note))
    PageNote(stringResource(R.string.lab_norm_note))
  }
}

// ---------------------------------------------------------------------------------------- benessere

@Composable
private fun WellbeingPage(report: WellbeingReport, model: HomeLabModel) {
  val units = rememberUnitFormatter()
  PageNote(stringResource(R.string.lab_wellbeing_disclaimer))
  if (!report.hasData) {
    Column(Modifier.padding(top = 8.dp)) { PageNote(stringResource(R.string.lab_wellbeing_empty)) }
    return
  }
  // L'ordine fisso dei tipi nella pagina (la scheda mette davanti il più forte): si ritrova ogni cosa al suo posto.
  WellbeingKind.entries.forEach { kind ->
    val signal = report.of(kind) ?: return@forEach
    PageSection(wellbeingTitle(kind))
    WellbeingSignalRow(signal, units, model)
    PageNote(wellbeingThreshold(kind, units))
  }
}

@Composable
private fun WellbeingSignalRow(signal: WellbeingSignal, units: UnitFormatter, model: HomeLabModel) {
  val level = wellbeingLevelText(signal.level)
  val color = when (signal.level) {
    WellbeingLevel.CALM -> PageGreen
    WellbeingLevel.NOTICEABLE -> PageAmber
    WellbeingLevel.STRONG -> PageRed
  }
  val source = stringResource(
    when (signal.source) {
      WellbeingSource.SENSOR -> R.string.lab_wellbeing_source_sensor
      WellbeingSource.FORECAST -> R.string.lab_wellbeing_source_forecast
      WellbeingSource.ARCHIVE -> R.string.lab_wellbeing_source_archive
    },
  )
  val detail = wellbeingDetail(signal, units, model.zone)
  val spoken = stringResource(R.string.lab_wellbeing_signal_a11y, level, detail)
  Column(
    Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp)
      // Il livello non è solo un colore: TalkBack lo dice insieme alla frase.
      .semantics(mergeDescendants = true) { contentDescription = "$spoken. $source" },
  ) {
    Text(level, style = MaterialTheme.typography.titleSmall, color = color)
    Text(detail, style = MaterialTheme.typography.bodyMedium, color = White)
    Text(source, style = MaterialTheme.typography.bodySmall, color = Faint)
  }
}

/** Le soglie spiegate, nelle unità dell'utente. */
@Composable
private fun wellbeingThreshold(kind: WellbeingKind, units: UnitFormatter): String = when (kind) {
  WellbeingKind.PRESSURE_DROP -> stringResource(
    R.string.lab_wellbeing_pressure_threshold,
    units.pressureValue(-Wellbeing.PRESSURE_STRONG_HPA_3H, 1) + " " + units.pressureSymbol(),
    units.pressureValue(-Wellbeing.PRESSURE_NOTICEABLE_HPA_3H, 1) + " " + units.pressureSymbol(),
  )
  WellbeingKind.TEMPERATURE_SWING -> stringResource(
    R.string.lab_wellbeing_swing_threshold,
    units.temperatureSpan(Wellbeing.SWING_NOTICEABLE_C, 0),
    units.temperatureSpan(Wellbeing.SWING_STRONG_C, 0),
  )
  WellbeingKind.MUGGINESS -> stringResource(
    R.string.lab_wellbeing_heat_threshold,
    units.degrees(Wellbeing.HEAT_INDEX_NOTICEABLE_C),
    units.degrees(Wellbeing.WET_BULB_NOTICEABLE_C),
    units.degrees(Wellbeing.HEAT_INDEX_STRONG_C),
    units.degrees(Wellbeing.WET_BULB_STRONG_C),
  )
}

// ------------------------------------------------------------------------------------------- diario

@Composable
private fun DiaryPage(diary: SourceDiary?) {
  if (diary == null) {
    PageNote(stringResource(R.string.lab_diary_few_data))
  } else {
    DiaryPeriodSection(stringResource(R.string.lab_diary_week), diary.week)
    DiaryPeriodSection(stringResource(R.string.lab_diary_month), diary.month)
    diary.streak?.let { streak ->
      LabRow(
        stringResource(R.string.lab_diary_streak_title),
        stringResource(
          if (streak.current) R.string.lab_diary_streak else R.string.lab_diary_streak_past,
          sourceLabel(streak.providerId),
          streak.days,
        ),
      )
    }
    if (diary.days.isNotEmpty()) {
      PageSection(stringResource(R.string.lab_diary_recent_days))
      diary.days.take(SourceDiaries.MIN_DECIDED_MONTH * 2).forEach { day ->
        val date = TimeFormats.shortDate(day.date)
        val winner = day.winnerId?.let { sourceLabel(it) } ?: stringResource(R.string.lab_diary_tie)
        Text(
          stringResource(R.string.lab_diary_day_a11y, date, winner),
          style = MaterialTheme.typography.bodyMedium,
          color = if (day.winnerId == null) Dim else White,
          modifier = Modifier.padding(vertical = 3.dp),
        )
      }
    }
  }
  Column(Modifier.padding(top = 12.dp)) { PageNote(stringResource(R.string.lab_diary_note)) }
}

@Composable
private fun DiaryPeriodSection(title: String, period: DiaryPeriod) {
  PageSection(title)
  val leader = period.leaderId
  val headline = when {
    period.fewData -> stringResource(R.string.lab_diary_few_data)
    leader == null -> stringResource(R.string.lab_diary_no_leader)
    else -> stringResource(R.string.lab_diary_leader, sourceLabel(leader), period.wins[leader] ?: 0, period.decidedDays)
  }
  Text(headline, style = MaterialTheme.typography.titleSmall, color = White, modifier = Modifier.padding(vertical = 4.dp))
  if (!period.fewData && period.wins.isNotEmpty()) {
    Text(stringResource(R.string.lab_diary_days_won), style = MaterialTheme.typography.bodySmall, color = Faint)
    period.wins.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).forEach { (id, wins) ->
      StatRow(sourceLabel(id), wins.toString())
    }
  }
}
