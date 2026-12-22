package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronRight
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Science
import dev.pampa.fluidweather.core.model.ActivityOutlook
import dev.pampa.fluidweather.core.model.DayComparison
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.TemperatureTrend
import dev.pampa.fluidweather.core.model.WellbeingLevel
import dev.pampa.fluidweather.core.model.WellbeingReport
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.SourceDiary
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.dataAgeLabel

/*
 * Ondata 2c-4a · La sezione «Dal Laboratorio» in fondo alla griglia della Home: una scheda per funzione accesa, con la
 * risposta in una o due frasi e la pagina completa al tocco (il foglio sul telefono, il pannello di destra sul tablet).
 *
 * Perché qui: la Home è «cosa succede adesso e dopo»; queste quattro funzioni sono letture sopra gli stessi dati, quindi
 * stanno con le tessere e si aprono come loro. Non sono tessere della griglia riordinabile perché una funzione in prova si
 * accende e si spegne: non deve toccare l'ordine salvato, i collegamenti da fuori o i widget. In fondo, perché la testata,
 * le allerte e le routine restano le prime cose da leggere.
 */

private const val LAB_HEADER_KEY = "lab_header"

/** Le schede del Laboratorio nella griglia: sul telefono a tutta riga, sul tablet (quattro colonne) a mezza riga. */
internal fun LazyGridScope.homeLabSection(
  pages: List<HomeLabPage>,
  model: HomeLabModel,
  /** Coi due pannelli, la pagina aperta a destra: la sua scheda si dice «selezionata» a TalkBack. */
  selected: HomeLabPage?,
  twoPane: Boolean,
  onOpen: (HomeLabPage) -> Unit,
) {
  if (pages.isEmpty()) return
  item(key = LAB_HEADER_KEY, span = { GridItemSpan(maxLineSpan) }) {
    HomeLabHeader()
  }
  pages.forEach { page ->
    item(key = page.id, span = { GridItemSpan(if (maxLineSpan >= 4) maxLineSpan / 2 else maxLineSpan) }) {
      HomeLabCard(page = page, model = model, selected = if (twoPane) page == selected else null, onClick = { onOpen(page) })
    }
  }
}

@Composable
private fun HomeLabHeader() {
  val foreground = if (LocalFluidCanvasBackdrop.current != null) Color.White else MaterialTheme.colorScheme.onSurface
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).semantics { heading() },
  ) {
    FluidIcon(FluidIcons.Science, contentDescription = null, tint = WeatherColors.Storm, size = 18.dp)
    Spacer(Modifier.size(8.dp))
    Text(stringResource(R.string.lab_home_section), style = MaterialTheme.typography.titleMedium, color = foreground)
  }
}

@Composable
private fun HomeLabCard(page: HomeLabPage, model: HomeLabModel, selected: Boolean?, onClick: () -> Unit) {
  val title = stringResource(page.titleRes)
  val iconTint = when (page) {
    HomeLabPage.ACTIVITIES -> WeatherColors.Positive
    HomeLabPage.YESTERDAY -> WeatherColors.SunSoft
    HomeLabPage.WELLBEING -> WeatherColors.RainLight
    HomeLabPage.DIARY -> WeatherColors.Storm
  }
  GlassTile(
    onClick = onClick,
    onClickLabel = stringResource(R.string.a11y_open_widget, title),
    highlighted = selected == true,
    modifier = Modifier
      .heightIn(min = 96.dp)
      .testTag("home_lab_${page.id}")
      .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
      FluidIcon(page.icon(), contentDescription = null, tint = iconTint, size = 16.dp)
      Spacer(Modifier.size(6.dp))
      Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(
          fontWeight = FontWeight.SemiBold,
          letterSpacing = 0.6.sp,
        ),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      FluidIcon(
        FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.40f),
        size = 15.dp,
      )
    }
    Spacer(Modifier.size(8.dp))
    val units = rememberUnitFormatter()
    val value: LabValue<*> = when (page) {
      HomeLabPage.ACTIVITIES -> model.activities
      HomeLabPage.YESTERDAY -> model.comparison
      HomeLabPage.WELLBEING -> model.wellbeing
      HomeLabPage.DIARY -> model.diary
    }
    val lines: List<String> = when (page) {
      HomeLabPage.ACTIVITIES -> model.activities.whenReady { activitiesCardLines(it, model) }
      HomeLabPage.YESTERDAY -> model.comparison.whenReady { comparisonCardLines(it, units) }
      HomeLabPage.WELLBEING -> model.wellbeing.whenReady { listOf(wellbeingCardLine(it)) }
      HomeLabPage.DIARY -> model.diary.whenReady { listOf(diaryCardLine(it)) }
    } ?: listOf(stringResource(if (value == LabValue.Unavailable) R.string.lab_unavailable else R.string.lab_card_loading))
    // L'età dei dati, come nel resto della Home, quando è vecchia: le tre schede che leggono la previsione.
    val age = if (page != HomeLabPage.DIARY && value is LabValue.Ready) {
      dataAgeLabel(LocalContext.current.resources, model.dataAtMillis, model.nowMillis, model.zone)
    } else {
      null
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      lines.forEachIndexed { index, line ->
        Text(
          text = line,
          style = if (index == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (index == 0) 1f else 0.8f),
        )
      }
      if (age != null) {
        Text(age, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
      }
    }
  }
}

/**
 * Attività per attività: la finestra di oggi, oppure (se oggi è finito) quella di domani detta «domani», oppure «per oggi
 * è finita» o «nessuna ora buona». La scelta è pura ([ActivityCards.pick]).
 */
@Composable
private fun activitiesCardLines(outlooks: List<ActivityOutlook>, model: HomeLabModel): List<String> {
  val picks = outlooks.map { it to ActivityCards.pick(it) }.filter { it.second != ActivityCardPick.NoData }
  if (picks.isEmpty()) return listOf(stringResource(R.string.lab_activities_empty))
  return picks.map { (outlook, pick) ->
    val night = outlook.activity == OutdoorActivity.STARS
    val answer = when (pick) {
      is ActivityCardPick.Today -> windowHeadline(pick.window, model.zone)
      is ActivityCardPick.Tomorrow -> stringResource(
        if (night) R.string.lab_card_activity_tomorrow_night else R.string.lab_card_activity_tomorrow,
        windowHeadline(pick.window, model.zone),
      )
      is ActivityCardPick.NoneToday ->
        stringResource(if (night) R.string.lab_card_activity_none_tonight else R.string.lab_card_activity_none)
      ActivityCardPick.DoneForToday ->
        stringResource(if (night) R.string.lab_card_activity_done_tonight else R.string.lab_card_activity_done)
      ActivityCardPick.NoData -> stringResource(R.string.lab_card_activity_no_data)
    }
    stringResource(R.string.lab_card_activity_line, activityName(outlook.activity), answer)
  }
}

@Composable
private fun comparisonCardLines(comparison: DayComparison?, units: UnitFormatter): List<String> {
  if (comparison == null || (comparison.maxDelta == null && comparison.nowDelta == null && comparison.rainNorm == null)) {
    return listOf(stringResource(R.string.lab_yesterday_empty))
  }
  val lines = mutableListOf<String>()
  comparison.maxDelta?.let { lines += maxDeltaSentence(it.deltaC, it.trend, units) }
  comparison.nowDelta?.let { lines += nowDeltaSentence(it.deltaC, it.trend, units) }
  comparison.rainNorm?.let { lines += rainNormSentence(it.trend) }
  return lines.take(2)
}

@Composable
internal fun maxDeltaSentence(deltaC: Double, trend: TemperatureTrend, units: UnitFormatter): String = when {
  trend == TemperatureTrend.SIMILAR || units.roundsToZero(deltaC) -> stringResource(R.string.lab_yesterday_max_similar)
  deltaC < 0 -> stringResource(R.string.lab_yesterday_max_cooler, units.wholeDegreesSpan(deltaC))
  else -> stringResource(R.string.lab_yesterday_max_warmer, units.wholeDegreesSpan(deltaC))
}

@Composable
internal fun nowDeltaSentence(deltaC: Double, trend: TemperatureTrend, units: UnitFormatter): String = when {
  trend == TemperatureTrend.SIMILAR || units.roundsToZero(deltaC) -> stringResource(R.string.lab_yesterday_now_similar)
  deltaC < 0 -> stringResource(R.string.lab_yesterday_now_cooler, units.wholeDegreesSpan(deltaC))
  else -> stringResource(R.string.lab_yesterday_now_warmer, units.wholeDegreesSpan(deltaC))
}

@Composable
internal fun rainNormSentence(trend: dev.pampa.fluidweather.core.model.RainTrend): String = stringResource(
  when (trend) {
    dev.pampa.fluidweather.core.model.RainTrend.WETTER -> R.string.lab_norm_wetter
    dev.pampa.fluidweather.core.model.RainTrend.DRIER -> R.string.lab_norm_drier
    dev.pampa.fluidweather.core.model.RainTrend.TYPICAL -> R.string.lab_norm_typical
  },
)

@Composable
private fun wellbeingCardLine(report: WellbeingReport): String {
  if (!report.hasData) return stringResource(R.string.lab_wellbeing_empty)
  val top = report.signals.first()
  return if (top.level == WellbeingLevel.CALM) stringResource(R.string.lab_wellbeing_card_calm) else wellbeingCardText(top)
}

@Composable
private fun diaryCardLine(diary: SourceDiary?): String {
  if (diary == null || diary.week.fewData) return stringResource(R.string.lab_diary_few_data)
  val leader = diary.week.leaderId ?: return stringResource(R.string.lab_diary_no_leader)
  return stringResource(R.string.lab_diary_card_week, sourceLabel(leader), diary.week.wins[leader] ?: 0, diary.week.decidedDays)
}
