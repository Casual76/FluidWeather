package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursOutlook

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidScrubber
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Ondata 2c-1 · I passi da 5 minuti delle prossime due ore per la home, ricalcolati al minuto. Le ore dei modelli passano
 * dalla stessa soglia di freschezza delle notifiche ([DataAge.hoursForDecisions]): un giro troppo vecchio non decide la
 * pioggia dei prossimi minuti. Il barometro entra solo dove e' il telefono ([HomeUiState.barometerApplies]).
 */
@Composable
internal fun rememberNextHoursTimeline(state: HomeUiState, nowMillis: Long): NextHoursTimeline? {
  val minute = nowMillis / 60_000L
  return remember(state.fusedHours, state.dataAtMillis, state.radarReading, state.verdict, state.cleaning, state.barometerApplies, minute) {
    val local = state.barometerApplies
    // Ondata 2c-3 · La stessa strada dei widget e del riquadro rapido (NextHoursTimelineModel.build): una funzione sola.
    NextHoursTimelineModel.build(
      nowMillis = minute * 60_000L,
      fusedHours = state.fusedHours,
      dataAtMillis = state.dataAtMillis,
      radar = state.radarReading,
      verdict = state.verdict.takeIf { local },
      barometerHistoryHours = if (local) state.cleaning?.historyHours ?: 0.0 else 0.0,
    )
  }
}

/**
 * Ondata 2c-1 · La timeline «prossime 2 ore» 2.0: una barra per ogni tratto con un valore solo ([NextHoursTimeline.blocks]:
 * un'ora, o meno se il radar vede un cambio), alta quanto la probabilita', la finestra asciutta evidenziata, e sotto lo
 * scrubber dell'engine ([FluidScrubber]) che la percorre a tratti, con un `Tick` per tratto e un `Threshold` quando il dito
 * entra o esce dalla finestra asciutta.
 *
 * **TalkBack.** Il riassunto in testa e' una frase («Finestra asciutta dalle 14:20 alle 15:05»); lo scrubber e' uno slider
 * a tratti che annuncia ogni tratto per intero (ore, tra quanti minuti, asciutto o pioggia, probabilita', intensita',
 * radar) e ha le azioni per avanzare e tornare di uno. Il disegno e' decorativo.
 */
@Composable
internal fun NextHoursRainTimeline(
  timeline: NextHoursTimeline,
  zone: ZoneId,
  modifier: Modifier = Modifier,
  /** La risoluzione del dato, per TalkBack in coda al riassunto. */
  qualityDescription: String? = null,
) {
  val locale = LocalConfiguration.current.locales[0]
  val units = rememberUnitFormatter()
  val haptics = rememberFluidHaptics()
  val colors = MaterialTheme.colorScheme
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val steps = timeline.steps
  val blocks = timeline.blocks
  val window = timeline.dryWindow
  var selected by remember { mutableIntStateOf(0) }
  val index = selected.coerceIn(0, blocks.lastIndex)
  fun clock(millis: Long): String = TimeFormats.time(millis, zone, locale)
  fun time(i: Int): String = clock(steps[i].timestampMillis)

  val stateLabels = mapOf(
    NextHoursState.DRY to stringResource(R.string.next_hours_step_dry),
    NextHoursState.UNCERTAIN to stringResource(R.string.next_hours_step_uncertain),
    NextHoursState.WET to stringResource(R.string.next_hours_step_wet),
  )
  val probabilityFormat = stringResource(R.string.next_hours_probability)
  val rateFormat = stringResource(R.string.next_hours_rate)
  val radarWord = stringResource(R.string.next_hours_radar)
  val nowFormat = stringResource(R.string.next_hours_step_now_a11y)
  val laterFormat = stringResource(R.string.next_hours_step_a11y)
  val descriptions = remember(timeline, units, locale, zone, stateLabels, probabilityFormat, rateFormat, radarWord, nowFormat, laterFormat) {
    blocks.map { block ->
      val step = steps[block.first]
      val end = timeline.endMillis(block.last)
      val span = if (end > step.timestampMillis) time(block.first) + "–" + clock(end) else time(block.first)
      val details = buildList {
        add(stateLabels.getValue(step.state))
        add(String.format(locale, probabilityFormat, units.percent(step.probabilityPercent / 100.0)))
        step.rateMmPerHour?.takeIf { it >= 0.05 }?.let { add(String.format(locale, rateFormat, units.precipitation(it))) }
        if (step.radar) add(radarWord)
      }.joinToString(", ")
      if (step.leadMinutes == 0) String.format(locale, nowFormat, span, details)
      else String.format(locale, laterFormat, span, step.leadMinutes, details)
    }
  }

  val (summary, summarySpoken) = when (timeline.outlook) {
    // «Per le prossime 2 ore» solo se i passi le coprono davvero; altrimenti l'orizzonte vero.
    NextHoursOutlook.ALL_DRY -> (if (timeline.coversFullHorizon) stringResource(R.string.next_hours_all_dry)
      else stringResource(R.string.next_hours_dry_until, time(steps.lastIndex))).let { it to it }
    NextHoursOutlook.ALL_WET -> (if (timeline.coversFullHorizon) stringResource(R.string.next_hours_all_wet)
      else stringResource(R.string.next_hours_wet_until, time(steps.lastIndex))).let { it to it }
    NextHoursOutlook.UNCERTAIN -> stringResource(R.string.next_hours_uncertain).let { it to it }
    NextHoursOutlook.RAIN_NOW -> stringResource(R.string.next_hours_rain_now).let { it to it }
    NextHoursOutlook.RAIN_LATER -> stringResource(R.string.next_hours_rain_later, time(timeline.firstWetIndex ?: 0)).let { it to it }
    NextHoursOutlook.DRY_WINDOW -> {
      val w = window!!
      stringResource(R.string.next_hours_dry_window, clock(w.startMillis), clock(w.endMillis)) to
        stringResource(R.string.next_hours_dry_window_a11y, clock(w.startMillis), clock(w.endMillis))
    }
  }

  val select: (Int) -> Unit = { target ->
    val next = target.coerceIn(0, blocks.lastIndex)
    if (next != index && NextHoursTimelineModel.crossesWindowEdge(blocks[index].first, blocks[next].first, window)) {
      haptics.play(FluidHapticEvent.Threshold)
    }
    selected = next
  }

  Column(
    modifier.fillMaxWidth().padding(top = 4.dp).testTag("home_next_hours"),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Text(
      stringResource(R.string.next_hours_title),
      style = MaterialTheme.typography.labelMedium,
      color = colors.onSurfaceVariant,
      modifier = Modifier.semantics { heading() },
    )
    Text(
      summary,
      style = MaterialTheme.typography.titleSmall,
      color = colors.onSurface,
      modifier = Modifier
        .testTag("home_next_hours_summary")
        .clearAndSetSemantics {
          contentDescription = listOfNotNull(summarySpoken, qualityDescription?.takeIf { it.isNotBlank() }).joinToString(". ")
        },
    )
    // Il tratto sotto il dito, per chi guarda; TalkBack lo sente dallo scrubber.
    Text(
      descriptions[index],
      style = MaterialTheme.typography.bodySmall,
      color = colors.onSurfaceVariant,
      modifier = Modifier.testTag("home_next_hours_readout").clearAndSetSemantics { },
    )
    val ink = colors.onSurface
    val faint = colors.onSurfaceVariant
    Canvas(
      Modifier
        .fillMaxWidth()
        .height(44.dp)
        .testTag("home_next_hours_bars")
        .clearAndSetSemantics { },
    ) {
      val n = steps.size
      val slot = size.width / n
      fun left(i: Int): Float = if (rtl) size.width - (i + 1) * slot else i * slot
      val baseline = size.height - 3.dp.toPx()
      // La finestra asciutta: un velo smeraldo morbido + bordo superiore luminoso dietro le sue barre.
      if (window != null) {
        val start = minOf(left(window.firstIndex), left(window.lastIndex))
        val end = maxOf(left(window.firstIndex), left(window.lastIndex)) + slot
        drawRoundRect(
          color = WeatherColors.Positive.copy(alpha = 0.16f),
          topLeft = Offset(start, 2.dp.toPx()),
          size = Size(end - start, size.height - 2.dp.toPx()),
          cornerRadius = CornerRadius(6.dp.toPx()),
        )
        drawLine(
          color = WeatherColors.Positive.copy(alpha = 0.72f),
          start = Offset(start + 3.dp.toPx(), 2.dp.toPx()),
          end = Offset(end - 3.dp.toPx(), 2.dp.toPx()),
          strokeWidth = 2.dp.toPx(),
          cap = StrokeCap.Round,
        )
      }
      val inset = minOf(1.2.dp.toPx(), slot / 4f)
      val usable = size.height - 9.dp.toPx()
      blocks.forEachIndexed { i, block ->
        val step = steps[block.first]
        val x = minOf(left(block.first), left(block.last)) + inset
        val width = (slot * (block.last - block.first + 1) - 2 * inset).coerceAtLeast(1.5f)
        val isSelected = i == index
        when (step.state) {
          NextHoursState.DRY -> drawLine(
            color = if (isSelected) WeatherColors.Positive else WeatherColors.Positive.copy(alpha = 0.45f),
            start = Offset(x, baseline),
            end = Offset(x + width, baseline),
            strokeWidth = (if (isSelected) 3.dp else 2.dp).toPx(),
            cap = StrokeCap.Round,
          )
          else -> {
            val height = ((step.probabilityPercent / 100.0).toFloat() * usable).coerceAtLeast(3.5.dp.toPx())
            val topY = baseline - height
            val barAlpha = if (isSelected) 1f else 0.78f
            val brush = if (step.state == NextHoursState.WET) {
              Brush.verticalGradient(
                colors = listOf(
                  WeatherColors.RainLight.copy(alpha = barAlpha),
                  WeatherColors.Rain.copy(alpha = barAlpha),
                  WeatherColors.RainHeavy.copy(alpha = barAlpha),
                ),
                startY = topY,
                endY = baseline,
              )
            } else {
              Brush.verticalGradient(
                colors = listOf(
                  WeatherColors.Warning.copy(alpha = barAlpha * 0.90f),
                  WeatherColors.Warning.copy(alpha = barAlpha * 0.50f),
                ),
                startY = topY,
                endY = baseline,
              )
            }
            drawRoundRect(
              brush = brush,
              topLeft = Offset(x, topY),
              size = Size(width, height),
              cornerRadius = CornerRadius(minOf(width / 2f, 2.5.dp.toPx())),
            )
          }
        }
      }
      // Il tratto scelto: guida verticale luminosa e pallino indicatore in cima.
      val cx = (left(blocks[index].first) + left(blocks[index].last) + slot) / 2f
      drawLine(
        color = ink.copy(alpha = 0.35f),
        start = Offset(cx, 5.dp.toPx()),
        end = Offset(cx, baseline),
        strokeWidth = 1.dp.toPx(),
      )
      drawCircle(color = ink, radius = 2.5.dp.toPx(), center = Offset(cx, 3.dp.toPx()))
    }
    // Con un tratto solo non c'e' niente da percorrere.
    if (blocks.size > 1) FluidScrubber(
      position = { index.toFloat() },
      onSeek = { select(it.roundToInt()) },
      modifier = Modifier.fillMaxWidth().testTag("home_next_hours_scrubber"),
      valueRange = 0f..blocks.lastIndex.toFloat(),
      step = 1f,
      marks = window?.let { w -> blocks.indices.filter { w.firstIndex in blocks[it] || w.lastIndex in blocks[it] }.map { it.toFloat() } }.orEmpty(),
      onScrub = { select(it.roundToInt()) },
      contentDescription = stringResource(R.string.next_hours_scrubber_a11y),
      valueDescription = { value, _ -> descriptions[value.roundToInt().coerceIn(0, blocks.lastIndex)] },
      keyStep = 1f,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      listOf(0, steps.lastIndex / 2, steps.lastIndex).distinct().forEach {
        Text(time(it), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
      }
    }
  }
}
