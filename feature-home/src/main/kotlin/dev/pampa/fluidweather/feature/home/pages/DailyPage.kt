package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.ExpandLess
import dev.antigravity.fluidengine.ui.fluid.icons.ExpandMore
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.pampa.fluidweather.core.model.DailyAggregate
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.feature.home.DayRangeBar
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.providerMessageRes
import dev.pampa.fluidweather.feature.home.LocalDailyDay
import dev.pampa.fluidweather.feature.home.LocalHomeNow
import dev.pampa.fluidweather.feature.home.rememberDetailDay
import dev.pampa.fluidweather.feature.home.WeatherKindIcon
import dev.pampa.fluidweather.feature.home.dayDegrees
import dev.pampa.fluidweather.feature.home.isNightAt
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.keepUnits
import dev.pampa.fluidweather.strings.labelRes
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Giorno per giorno, fino all'orizzonte del servizio piu' lungo: condizione prevalente di
 * giorno, escursione sulla barra del periodo, pioggia, vento, alba e tramonto. Un tocco sul
 * giorno apre le sue ore con transizione morbida.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DailyPage(state: HomeUiState) {
  var expanded by (LocalDailyDay.current ?: rememberDetailDay(state.weatherBrief?.precipitation?.place?.id ?: Place.GPS_ID))
  val now = LocalHomeNow.current ?: System.currentTimeMillis()
  val zone = celestialZone(state)
  val today = remember(now / 60_000L, zone) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
  // L'aggregato condiviso (fase 19): la stessa aritmetica della home la legge anche l'assistente.
  val days = remember(state.fusedHours, state.providerCurrent, state.latitude, state.longitude, zone, today) {
    DailyAggregate.of(state.fusedHours, zone, state.latitude, state.longitude, today, 10, state.providerCurrent)
  }
  if (days.isEmpty()) {
    PageNote(stringResource(if (state.fusedHours.isEmpty()) state.providerMessageRes else R.string.tile_no_fused_temperature))
    return
  }
  val periodMin = days.mapNotNull { it.minC }.minOrNull()
  val periodMax = days.mapNotNull { it.maxC }.maxOrNull()
  val units = rememberUnitFormatter()
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val locale = Locale.getDefault()
  val dayFormatter = remember(locale) { DateTimeFormatter.ofPattern("EEE d", locale) }

  PageNote(stringResource(R.string.daily_hint))
  Spacer(Modifier.height(6.dp))

  days.forEachIndexed { index, day ->
    val date = day.date
    // La riga racconta il giorno intero; l'elenco di oggi comincia dall'ora in corso.
    val hours = day.hours.overlapping(now)
    val kind = day.kind
    val dayMin = day.minC
    val dayMax = day.maxC
    val popMax = day.precipitationProbabilityMaxPercent
    val mm = day.precipitationMm
    val windMax = day.windMaxKmh
    val isExpanded = expanded == date.toEpochDay()
    val rowStateDesc = stringResource(if (isExpanded) R.string.quality_expanded else R.string.quality_collapsed)

    Column(
      Modifier
        .fillMaxWidth()
        .semantics { stateDescription = rowStateDesc }
        .fluidPressable(
          onClick = { expanded = if (isExpanded) null else date.toEpochDay() },
          pressedScale = 0.99f,
          role = Role.Button,
          grip = FluidPressGrip.YieldsToScroll,
        )
        .padding(vertical = 10.dp),
    ) {
      val dayLabel = if (date == today) stringResource(R.string.common_today) else dayFormatter.format(date).replaceFirstChar { it.titlecase(locale) }
      val low = stringResource(R.string.accessibility_minimum, dayDegrees(units, dayMin))
      val high = stringResource(R.string.accessibility_maximum, dayDegrees(units, dayMax))
      val range: @Composable (Modifier) -> Unit = { modifier ->
        DayRangeBar(
          periodMin = periodMin,
          periodMax = periodMax,
          dayMin = dayMin,
          dayMax = dayMax,
          nowValue = if (date == today) state.temperatureC else null,
          trackColor = White.copy(alpha = 0.16f),
          modifier = modifier.height(6.dp),
        )
      }
      // Col testo grande minima e massima si dicono col loro nome e la barra va sotto, a tutta riga.
      val roomy = LocalDensity.current.fontScale <= DailyOneLineMaxFontScale
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          dayLabel,
          style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
          color = White,
          maxLines = 1,
          modifier = Modifier.widthIn(min = 58.dp),
        )
        WeatherKindIcon(kind, size = 24.dp)
        if (roomy) {
          Text(
            dayDegrees(units, dayMin),
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = Dim,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 30.dp).semantics { contentDescription = low },
          )
          range(Modifier.weight(1f))
          Text(
            dayDegrees(units, dayMax),
            style = MaterialTheme.typography.labelMedium.copy(
              fontWeight = FontWeight.SemiBold,
              fontFeatureSettings = "tnum",
            ),
            color = White,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 30.dp).semantics { contentDescription = high },
          )
        } else {
          Spacer(Modifier.weight(1f))
        }
        FluidIcon(
          imageVector = if (isExpanded) FluidIcons.ExpandLess else FluidIcons.ExpandMore,
          contentDescription = null,
          tint = Faint,
          size = 16.dp,
        )
      }
      if (!roomy) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 2.dp)) {
          Text(stringResource(R.string.daily_max, dayDegrees(units, dayMax)), style = MaterialTheme.typography.labelMedium, color = White,
            modifier = Modifier.semantics { contentDescription = high })
          Text(stringResource(R.string.daily_min, dayDegrees(units, dayMin)), style = MaterialTheme.typography.labelMedium, color = Dim,
            modifier = Modifier.semantics { contentDescription = low })
        }
        range(Modifier.fillMaxWidth().padding(top = 4.dp))
      }
      // La condizione sta qui, intera: nella riga sopra le restavano trenta dp. Accanto alba e tramonto, sotto i numeri: ogni
      // giorno ha le stesse righe, anche quando piove.
      val sunrise = day.sunriseMillis
      val sunset = day.sunsetMillis
      SideOrBelow(
        start = { kind?.labelRes()?.let { Text(stringResource(it), style = MaterialTheme.typography.labelSmall, color = Dim) } },
        end = {
          if (sunrise != null && sunset != null) {
            val sunTimes = stringResource(R.string.a11y_sun_times, TimeFormats.time(sunrise, zone), TimeFormats.time(sunset, zone))
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier.clearAndSetSemantics { contentDescription = sunTimes },
            ) {
              FluidIcon(FluidIcons.WbSunny, contentDescription = null, tint = WeatherColors.Sun, size = 12.dp)
              Text(
                "${TimeFormats.time(sunrise, zone)}–${TimeFormats.time(sunset, zone)}",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = Dim,
              )
            }
          }
        },
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
      )
      val summaryMeta = listOfNotNull(
        popMax?.let { stringResource(R.string.daily_rain, it.roundToInt()) },
        if (mm >= 0.1) units.precipitation(mm) else null,
        windMax?.let { stringResource(R.string.daily_wind, units.wind(it)) },
      ).joinToString(" · ")
      if (summaryMeta.isNotEmpty()) {
        Text(summaryMeta.keepUnits(), style = MaterialTheme.typography.labelSmall, color = Dim)
      }
      AnimatedVisibility(
        visible = isExpanded,
        enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
        exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
      ) {
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          hours.forEach { hour ->
            FlowRow(
              itemVerticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            ) {
              Text(
                TimeFormats.hour(hour.timestampMillis, zone),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = Dim,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.widthIn(min = 44.dp),
              )
              WeatherKindIcon(
                hour.kind,
                size = 18.dp,
                night = isNightAt(hour.timestampMillis, state.latitude, state.longitude, zone),
              )
              Text(
                hour.values[FusionVariables.TEMPERATURE]?.value?.let { units.degrees(it) } ?: "—",
                style = MaterialTheme.typography.bodySmall.copy(
                  fontWeight = FontWeight.Medium,
                  fontFeatureSettings = "tnum",
                ),
                color = White,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 38.dp),
              )
              val pop = hour.values[FusionVariables.PRECIP_PROBABILITY]?.value
              Text(
                if (pop != null && pop >= 5) "${pop.roundToInt()}%" else "",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = PageBlue,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 44.dp),
              )
              val hourMm = hour.values[FusionVariables.PRECIPITATION]?.value
              Text(
                if (hourMm != null && hourMm >= 0.05) units.precipitation(hourMm) else "",
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = Dim,
                maxLines = 1,
              )
            }
          }
        }
      }
    }
    if (index < days.lastIndex) FluidHairline()
  }
}

/** Fin qui giorno, icona, minima, barra e massima stanno su una riga sola a 360 dp. */
private const val DailyOneLineMaxFontScale = 1.3f
