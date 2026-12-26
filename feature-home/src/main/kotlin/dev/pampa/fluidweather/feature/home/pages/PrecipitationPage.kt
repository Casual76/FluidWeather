package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.reachEndOf
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.feature.home.*
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.spokenMoment
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

/** Shared present evidence is separate from the browsable model forecast. */
@Composable
fun PrecipitationPage(state: HomeUiState) {
  HomeRainOverview(state.weatherBrief, state.locationName ?: stringResource(R.string.summary_place_unknown),
    showCurrent = false, showForecast = false, expandedSources = LocalPrecipitationDetail.current?.overviewExpanded)
  PrecipitationForecastSamples(state)
}

/** Default: six hours, one chart, no expanded table or diagnostic prose. Also used by the home tile. */
@Composable
internal fun PrecipitationForecastSamples(state: HomeUiState, compact: Boolean = false) {
  val now = System.currentTimeMillis()
  val zone = state.placeZone
  // Dall'ora in corso: la pioggia delle 14 e' quella che cade fino alle 15.
  val start = state.fusedHours.hourContaining(now)?.timestampMillis ?: (now - Math.floorMod(now, ForecastRainSamples.HOUR))
  val upcoming = state.fusedHours.filter { it.timestampMillis >= start }
  val locale = LocalConfiguration.current.locales[0]
  val next6 = ForecastRainSamples.slots(upcoming, start, start + 6 * ForecastRainSamples.HOUR)
  if (compact) {
    // Sul vetro, non sul foglio nero: il grigio dei titoli delle pagine li' non si legge.
    Text(stringResource(R.string.precip_next_6h), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(bottom = 4.dp))
    Text(stringResource(R.string.home_forecast_rain_peak, probability(next6.mapNotNull { it.probability }.maxOrNull())),
      style = MaterialTheme.typography.titleMedium)
    ProbabilityChart(next6, zone, compact = true)
    return
  }

  // Every original position remains reachable; only one small window is composed at a time. «Oggi» e' il giorno intero, come
  // nella pagina dei giorni: cio' che resta lo dice «Prossime 6 ore».
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
  val end = upcoming.maxOfOrNull { it.timestampMillis }?.plus(ForecastRainSamples.HOUR) ?: start
  val all = ForecastRainSamples.slots(state.fusedHours, state.fusedHours.map { it.timestampMillis }.filter { it >= midnight }.minOrNull() ?: start, end)
  val days = all.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
    .filterKeys { it == today || state.fusedHours.reachEndOf(it, zone) }.toSortedMap()
  val detail = LocalPrecipitationDetail.current ?: rememberPrecipitationDetail(state.weatherBrief?.precipitation?.place?.id ?: Place.GPS_ID)
  var selectedDay by detail.day
  var window by detail.window
  var hoursExpanded by detail.hoursExpanded
  var sourcesExpanded by detail.sourcesExpanded
  val day = days.keys.firstOrNull { it.toEpochDay() == selectedDay }
  val daySlots = day?.let { days[it] }.orEmpty()
  val windows = daySlots.chunked(6)
  // Di oggi si apre la finestra di adesso; il mattino e' una pagina indietro.
  fun choose(date: LocalDate) {
    if (date == day) return
    selectedDay = date.toEpochDay()
    window = days.getValue(date).indexOfFirst { it.at == start }.coerceAtLeast(0) / 6
  }
  val page = window.coerceIn(0, (windows.size - 1).coerceAtLeast(0))
  val slots = if (day == null) next6 else windows[page]
  val period = if (day == null) stringResource(R.string.precip_next_6h) else TimeFormats.longDate(day, locale)

  if (days.isNotEmpty()) LazyRow(
    modifier = Modifier.fillMaxWidth().testTag("precip_day_selector"),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    contentPadding = PaddingValues(vertical = 4.dp),
  ) {
    item {
      FluidChip(stringResource(R.string.precip_next_6h), selected = day == null,
        onClick = { selectedDay = null }, modifier = Modifier.testTag("precip_next_six"))
    }
    itemsIndexed(days.keys.toList(), key = { _, date -> date.toString() }) { index, date ->
      val label = if (date == today) stringResource(R.string.precip_quality_today) else TimeFormats.shortDate(date, locale)
      val fullDate = TimeFormats.longDate(date, locale)
      FluidChip(label, selected = day == date,
        onClick = { choose(date) }, modifier = Modifier.testTag("precip_day_$index")
          .semantics { contentDescription = fullDate })
    }
  }
  val summarySlots = if (day == null) next6 else daySlots
  FluidCard(Modifier.testTag("precip_forecast_summary"), animateContent = false) {
    Text(period, style = MaterialTheme.typography.titleMedium)
    Text(probability(summarySlots.mapNotNull { it.probability }.maxOrNull()),
      style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.testTag("precip_forecast_peak"))
    Text(stringResource(R.string.precip_quality_peak), style = MaterialTheme.typography.bodyMedium)
    val available = summarySlots.count { it.probability != null }
    if (available != summarySlots.size) Text(stringResource(R.string.precip_quality_coverage, available, summarySlots.size),
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SampleSum(summarySlots)
  }
  Spacer(Modifier.height(12.dp))
  if (day != null) {
    Text(stringResource(R.string.precip_quality_window,
      TimeFormats.time(slots.first().at, zone, locale), TimeFormats.time(slots.last().at, zone, locale)),
      style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      FluidButton(stringResource(R.string.precip_quality_earlier), { window = page - 1 }, enabled = page > 0,
        style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("precip_earlier"))
      FluidButton(stringResource(R.string.precip_quality_later), { window = page + 1 }, enabled = page < windows.lastIndex,
        style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("precip_later"))
    }
  }
  ProbabilityChart(slots, zone)
  if (slots.any { it.probability != null } && slots.any { it.probability == null }) Text(stringResource(R.string.precip_quality_legend),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

  val hoursDescription = stringResource(if (hoursExpanded) R.string.precip_quality_expanded else R.string.precip_quality_collapsed)
  val sourcesDescription = stringResource(if (sourcesExpanded) R.string.precip_quality_expanded else R.string.precip_quality_collapsed)
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  FluidButton(stringResource(if (hoursExpanded) R.string.precip_quality_hide_hours else R.string.precip_quality_show_hours),
    { hoursExpanded = !hoursExpanded }, style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll,
    modifier = Modifier.testTag("precip_hours_toggle").semantics { stateDescription = hoursDescription })
  AnimatedVisibility(
    visible = hoursExpanded,
    enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
    exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
  ) {
    Column { HourTable(slots, zone) }
  }

  FluidButton(stringResource(R.string.precip_quality_sources), { sourcesExpanded = !sourcesExpanded },
    style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll,
    modifier = Modifier.testTag("precip_sources_toggle").semantics { stateDescription = sourcesDescription })
  AnimatedVisibility(
    visible = sourcesExpanded,
    enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
    exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
  ) {
    ForecastSources(state, zone)
  }
}

private fun probability(value: Double?): String = precipitationProbability(value)

@Composable
private fun SampleSum(slots: List<ForecastRainSlot>) {
  val sum = ForecastRainSamples.sum(slots)
  val units = rememberUnitFormatter()
  val amountText = sum.value?.let { precipitationSampleValue(it, units) + " " + units.precipitationSymbol() }
  val accessible = if (sum.value == null) stringResource(R.string.accessibility_sample_unknown, sum.positions)
    else stringResource(R.string.accessibility_sample_sum, amountText!!, sum.available, sum.positions)
  Column(Modifier.padding(top = 12.dp).clearAndSetSemantics { contentDescription = accessible }) {
    SideOrBelow(
      start = { Text(stringResource(R.string.precip_quality_sample_sum), style = MaterialTheme.typography.bodyMedium) },
      end = { Text(amountText ?: "\u2014", style = MaterialTheme.typography.titleMedium) },
    )
    if (sum.available != sum.positions) Text(stringResource(R.string.precip_quality_amount_coverage, sum.available, sum.positions),
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Fixed 0–100% scale, elapsed-time x positions, missing crosses and an explicit zero mark. */
@Composable
private fun ProbabilityChart(slots: List<ForecastRainSlot>, zone: ZoneId, compact: Boolean = false) {
  if (slots.isEmpty()) return
  if (slots.none { it.probability != null }) {
    Text(stringResource(R.string.precip_quality_probability_unknown), style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("precip_empty"))
    return
  }
  val locale = LocalConfiguration.current.locales[0]
  val unknown = stringResource(R.string.home_rain_timeline_unknown)
  val resources = LocalContext.current.resources
  val labels = slots.map { slot -> stringResource(R.string.accessibility_probability_sample,
    spokenMoment(resources, slot.at, zone, locale), slot.probability?.let(::probability) ?: unknown) }
  val colors = MaterialTheme.colorScheme
  Column(Modifier.fillMaxWidth()) {
    if (!compact) Text(stringResource(R.string.precip_quality_scale), style = MaterialTheme.typography.labelSmall,
      color = colors.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(if (compact) 68.dp else 104.dp)
      .testTag("precip_probability_chart").semantics { contentDescription = labels.joinToString("; ") }) {
      val baseline = size.height - 6.dp.toPx()
      val top = 6.dp.toPx()
      val span = (slots.last().at - slots.first().at + ForecastRainSamples.HOUR).toFloat()
      val cell = ForecastRainSamples.HOUR / span * size.width
      for (fraction in listOf(0f, 0.5f, 1f)) {
        val y = baseline - (baseline - top) * fraction
        drawLine(colors.onSurface.copy(alpha = if (fraction == 0f) 0.18f else 0.08f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
      }
      slots.forEach { slot ->
        val x = (slot.at - slots.first().at) / span * size.width + cell * 0.2f
        val width = (cell * 0.6f).coerceAtLeast(3.dp.toPx())
        val p = slot.probability
        when {
          p == null -> {
            val center = x + width / 2
            val half = 3.dp.toPx()
            drawLine(colors.onSurfaceVariant, Offset(center - half, baseline - half), Offset(center + half, baseline + half), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(colors.onSurfaceVariant, Offset(center - half, baseline + half), Offset(center + half, baseline - half), 1.8.dp.toPx(), StrokeCap.Round)
          }
          p == 0.0 -> drawCircle(WeatherColors.RainLight.copy(alpha = 0.65f), 2.2.dp.toPx(), Offset(x + width / 2, baseline))
          else -> {
            val height = ((baseline - top) * p.toFloat() / 100f).coerceAtLeast(2.dp.toPx())
            val barTop = baseline - height
            drawRoundRect(
              brush = Brush.verticalGradient(
                colors = listOf(WeatherColors.RainLight, WeatherColors.Rain, WeatherColors.RainHeavy),
                startY = barTop,
                endY = baseline,
              ),
              topLeft = Offset(x, barTop),
              size = Size(width, height),
              cornerRadius = CornerRadius(minOf(width / 2f, 5.dp.toPx())),
            )
          }
        }
      }
    }
    if (!compact) BoxWithConstraints(Modifier.fillMaxWidth()) {
      val valueStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
      val hourStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
      val measurer = rememberTextMeasurer()
      // Col testo grande si scrive sotto una barra ogni due o tre, invece di tagliare i numeri: le ore ci sono tutte nella tabella.
      val widest = slots.maxOf { maxOf(measurer.measure(probability(it.probability), valueStyle).size.width,
        measurer.measure(TimeFormats.hour(it.at, zone, locale), hourStyle).size.width) } + with(LocalDensity.current) { 6.dp.toPx() }
      val every = ceil(widest * slots.size / constraints.maxWidth).toInt().coerceAtLeast(1)
      Row(Modifier.fillMaxWidth()) {
        slots.forEachIndexed { index, slot ->
          Column(Modifier.weight(1f).wrapContentWidth(unbounded = true), horizontalAlignment = Alignment.CenterHorizontally) {
            if (index % every != 0) return@Column
            Text(probability(slot.probability), style = valueStyle, modifier = Modifier.testTag("precip_bar_value_$index"),
              color = colors.onSurface, maxLines = 1, softWrap = false)
            Text(TimeFormats.hour(slot.at, zone, locale), style = hourStyle, color = colors.onSurfaceVariant, maxLines = 1, softWrap = false)
          }
        }
      }
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      listOf(slots.first().at, slots.last().at).distinct().forEach {
        Text(TimeFormats.hour(it, zone, locale), style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          color = colors.onSurfaceVariant, maxLines = 1, softWrap = false)
      }
    }
  }
}

@Composable
private fun HourTable(slots: List<ForecastRainSlot>, zone: ZoneId) {
  val locale = LocalConfiguration.current.locales[0]
  val units = rememberUnitFormatter()
  val unknown = stringResource(R.string.home_rain_timeline_unknown)
  Text(stringResource(R.string.precip_quality_hour_columns), style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
  FluidListGroup(Modifier.testTag("precip_hour_table")) {
    slots.forEachIndexed { index, slot ->
      if (index > 0) FluidListDivider()
      val p = slot.probability?.let(::probability) ?: unknown
      val amount = slot.amount?.let { precipitationSampleValue(it, units) + " " + units.precipitationSymbol() } ?: unknown
      val description = stringResource(R.string.accessibility_probability_sample, spokenMoment(LocalContext.current.resources, slot.at, zone, locale), p) + "; " +
        stringResource(R.string.accessibility_amount_sample, amount)
      FluidListRow(title = TimeFormats.time(slot.at, zone, locale),
        subtitle = stringResource(R.string.precip_quality_hour_values, p, amount),
        modifier = Modifier.testTag("precip_hour_$index").clearAndSetSemantics { contentDescription = description })
    }
  }
}

@Composable
private fun ForecastSources(state: HomeUiState, zone: ZoneId) {
  val locale = LocalConfiguration.current.locales[0]
  val providers = state.fusedHours.flatMap { hour ->
    listOf(FusionVariables.PRECIPITATION, FusionVariables.PRECIP_PROBABILITY)
      .flatMap { hour.values[it]?.contributions.orEmpty() }
  }.map { it.providerId }.distinct().sorted()
  FluidCard(Modifier.testTag("precip_sources_details"), animateContent = false) {
    Text(stringResource(R.string.precip_quality_sources), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.precip_quality_method), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.precip_quality_provider_list,
      providers.joinToString().ifEmpty { stringResource(R.string.home_rain_timeline_unknown) }),
      style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.precip_quality_download,
      state.dataAtMillis?.let { TimeFormats.dayTime(it, zone, locale) }
        ?: stringResource(R.string.home_rain_timeline_unknown)), style = MaterialTheme.typography.bodySmall)
    Text(stringResource(R.string.precip_quality_interval_limit), style = MaterialTheme.typography.bodySmall)
    state.verdict?.let { verdict ->
      PageSection(stringResource(R.string.accessibility_diagnostic))
      verdict.windows.forEach { window ->
        StatRow(windowLabel(window.window), "${(window.probability * 100).toInt()}%",
          stringResource(R.string.precip_local_barometer))
      }
      Text(stringResource(R.string.precip_windows_note), style = MaterialTheme.typography.bodySmall)
    }
  }
}
