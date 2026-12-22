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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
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
 * Ondata 2c-4a · La tessera «Dal Laboratorio» in fondo alla griglia della Home: una riga per funzione accesa, con la
 * risposta in una o due frasi e la pagina completa al tocco (il foglio sul telefono, il pannello di destra sul tablet).
 *
 * Perché qui: la Home è «cosa succede adesso e dopo»; queste quattro funzioni sono letture sopra gli stessi dati, quindi
 * stanno con le tessere e si aprono come loro. Non sono tessere della griglia riordinabile perché una funzione in prova si
 * accende e si spegne: non deve toccare l'ordine salvato, i collegamenti da fuori o i widget. In fondo, perché la testata,
 * le allerte e le routine restano le prime cose da leggere.
 */

private const val LAB_KEY = "lab"

/** La tessera del Laboratorio nella griglia: un titolo solo, e sotto una riga per ogni pagina accesa. */
internal fun LazyGridScope.homeLabSection(
  pages: List<HomeLabPage>,
  model: HomeLabModel,
  /** Coi due pannelli, la pagina aperta a destra: la sua riga si dice «selezionata» a TalkBack. */
  selected: HomeLabPage?,
  twoPane: Boolean,
  onOpen: (HomeLabPage) -> Unit,
) {
  if (pages.isEmpty()) return
  item(key = LAB_KEY, span = { GridItemSpan(maxLineSpan) }) {
    GlassTile {
      TileTitle(stringResource(R.string.lab_home_section), FluidIcons.Science, WeatherColors.Storm, opens = false)
      pages.forEachIndexed { index, page ->
        if (index > 0) FluidHairline(Modifier.padding(vertical = 4.dp))
        HomeLabRow(page = page, model = model, selected = if (twoPane) page == selected else null, onClick = { onOpen(page) })
      }
    }
  }
}

@Composable
private fun HomeLabRow(page: HomeLabPage, model: HomeLabModel, selected: Boolean?, onClick: () -> Unit) {
  val title = stringResource(page.titleRes)
  val opens = stringResource(R.string.a11y_open_widget, title)
  val iconTint = when (page) {
    HomeLabPage.ACTIVITIES -> WeatherColors.Positive
    HomeLabPage.YESTERDAY -> WeatherColors.SunSoft
    HomeLabPage.WELLBEING -> WeatherColors.RainLight
    HomeLabPage.DIARY -> WeatherColors.Storm
  }
  val mark = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
  Column(
    verticalArrangement = Arrangement.spacedBy(6.dp),
    // Un nodo solo per TalkBack, e muto come le tessere: la pagina che si apre ha gia' il suo suono.
    modifier = Modifier
      .fillMaxWidth()
      .testTag("home_lab_${page.id}")
      .semantics(mergeDescendants = true) {
        if (selected != null) this.selected = selected
        onClick(label = opens) { onClick(); true }
      }
      .fluidPressable(onClick = onClick, role = Role.Button, haptic = null, focusShape = ContinuousCornerShape(FluidRadius.Control), grip = FluidPressGrip.YieldsToScroll)
      .drawBehind {
        // Piu' largo della riga: le scritte restano in colonna col titolo della tessera.
        val out = 8.dp.toPx()
        if (selected == true) drawRoundRect(mark, Offset(-out, 0f), Size(size.width + 2 * out, size.height), CornerRadius(FluidRadius.Control.toPx()))
      }
      .heightIn(min = 48.dp)
      .padding(vertical = 8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      FluidIcon(page.icon(), contentDescription = null, tint = iconTint, size = 16.dp)
      Spacer(Modifier.size(6.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
        modifier = Modifier.weight(1f),
      )
      FluidIcon(
        FluidIcons.ChevronRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.40f),
        size = 15.dp,
      )
    }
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
      dataAgeLabel(LocalContext.current.resources, model.dataAtMillis, model.nowMillis)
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
