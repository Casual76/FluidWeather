package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.MoonEphemeris
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.ui.BesideOrUnder
import dev.pampa.fluidweather.core.ui.CelestialCurve
import dev.pampa.fluidweather.strings.TimeFormats
import androidx.compose.ui.platform.LocalConfiguration
import java.time.Instant
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.LocalHomeNow
import dev.pampa.fluidweather.feature.home.LocalMoonDay
import dev.pampa.fluidweather.feature.home.rememberDetailDay
import dev.pampa.fluidweather.feature.home.moonPhaseLabel
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import java.time.DayOfWeek
import java.time.format.TextStyle
import kotlin.math.roundToInt

/**
 * La pagina della luna: lo scrubber dei giorni (trascina per andare avanti e indietro), il
 * disco col terminatore, fase, illuminazione, eta', distanza; sorgere e tramonto dalle
 * effemeridi; le prossime quattro fasi; il calendario del mese con la faccia di ogni giorno.
 */
@Composable
internal fun MoonPage(state: HomeUiState) {
  var chosenDay by (LocalMoonDay.current ?: rememberDetailDay(state.weatherBrief?.precipitation?.place?.id ?: Place.GPS_ID))
  val units = rememberUnitFormatter()
  val now = LocalHomeNow.current ?: System.currentTimeMillis()
  // Ondata 2c-1 · Il giorno scelto si conta sul calendario del posto (a mezzogiorno): intestazione, calendario, righe e
  // curva parlano dello stesso giorno, anche con la localita' in un altro fuso o col cambio d'ora.
  val zone = celestialZone(state)
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val offsetDays = chosenDay?.minus(today.toEpochDay())?.takeIf { it in -ScrubberDays.toLong()..ScrubberDays.toLong() }?.toInt() ?: 0
  fun choose(offset: Int) { chosenDay = today.toEpochDay() + offset }
  val date = today.plusDays(offsetDays.toLong())
  val selected = if (offsetDays == 0) now else date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()

  PageSection(if (offsetDays == 0) stringResource(R.string.common_now) else fmtDate(date))
  DayScrubber(offsetDays = offsetDays, day = if (offsetDays == 0) stringResource(R.string.common_today) else fmtDate(date), onOffsetChange = ::choose)
  val quick = listOf(-1, 0, 1, 7)
  ChipRow(listOf(stringResource(R.string.common_yesterday), stringResource(R.string.common_today), stringResource(R.string.common_tomorrow), stringResource(R.string.moon_plus_7)), quick.indexOf(offsetDays)) { choose(quick[it]) }
  Spacer(Modifier.height(12.dp))

  val age = Moon.ageDays(selected)
  val illumination = Moon.illuminatedFraction(selected)
  val waxing = age < Moon.SYNODIC_MONTH_DAYS / 2
  val distance = MoonEphemeris.distanceKm(selected)
  BesideOrUnder(gap = 18.dp, leading = { Charts.MoonDisc(illuminatedFraction = illumination, waxing = waxing, modifier = Modifier.size(110.dp)) }) {
    Column {
      Text(moonPhaseLabel(Moon.phase(selected)), style = MaterialTheme.typography.titleMedium, color = White)
      Text(stringResource(R.string.moon_illuminated, (illumination * 100).toInt()), style = MaterialTheme.typography.bodySmall, color = Dim)
      Text(stringResource(R.string.moon_age, fmt1(age)), style = MaterialTheme.typography.bodySmall, color = Dim)
      val distanceNote = when {
        distance < MoonEphemeris.PERIGEE_KM + 6_000 -> stringResource(R.string.moon_near_perigee)
        distance > MoonEphemeris.APOGEE_KM - 6_000 -> stringResource(R.string.moon_near_apogee)
        else -> ""
      }
      Text(stringResource(R.string.moon_distance, units.distanceGrouped(distance), distanceNote), style = MaterialTheme.typography.bodySmall, color = Dim)
    }
  }

  PageSection(stringResource(R.string.moon_rise_set))
  val latitude = state.latitude
  val longitude = state.longitude
  if (latitude == null || longitude == null) {
    PageNote(stringResource(R.string.moon_needs_location))
  } else {
    // Ondata 2c-1 · Righe e curva dalla stessa giornata del posto, nel suo fuso: prima le righe leggevano la giornata UTC
    // (che in Italia comincia all'una) e il fuso del telefono. Il giorno scelto si conta sul calendario del posto, a
    // mezzogiorno, cosi' il cambio d'ora non ripete ne' salta un giorno.
    val locale = LocalConfiguration.current.locales[0]
    val localDay = date
    val moonDay = remember(localDay, latitude, longitude, zone) {
      CelestialCurve.day(localDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), latitude, longitude, zone)
    }
    StatGrid(
      listOf(
        stringResource(R.string.moon_rises) to (moonDay.moonrise?.let { TimeFormats.time(it, zone, locale) } ?: stringResource(R.string.moon_no_rise)),
        stringResource(R.string.moon_sets) to (moonDay.moonset?.let { TimeFormats.time(it, zone, locale) } ?: stringResource(R.string.moon_no_set)),
      ),
    )
    // Ondata 2c-1 · L'altezza vera della luna lungo il giorno scelto, nel fuso del posto, col sole tratteggiato.
    if (offsetDays == 0) PageSection(stringResource(R.string.celestial_moon_title))
    CelestialDaySection(moonDay, CelestialFocus.MOON, nowMillis = now)
  }

  PageSection(stringResource(R.string.moon_next_phases))
  // Nel fuso della localita', come le righe e la curva qui sopra.
  val phaseZone = celestialZone(state)
  val phaseLocale = LocalConfiguration.current.locales[0]
  nextPhases(now).forEach { (label, millis) ->
    StatRow(label, TimeFormats.day(millis, phaseZone, phaseLocale), TimeFormats.time(millis, phaseZone, phaseLocale))
  }

  val month = YearMonth.from(date)
  PageSection(stringResource(R.string.moon_calendar_of) + DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault()).format(month).replaceFirstChar { it.uppercase() })
  MonthCalendar(month = month, selected = date, today = today, zone = zone)
  PageDisclosure {
    PageNote(stringResource(R.string.moon_skip_note))
    PageNote(stringResource(R.string.moon_method_note))
  }
}

/** Le quattro fasi principali che verranno, in ordine di arrivo. */
@Composable
private fun nextPhases(nowMillis: Long): List<Pair<String, Long>> {
  val age = Moon.ageDays(nowMillis)
  val synodic = Moon.SYNODIC_MONTH_DAYS
  val targets = listOf(
    stringResource(R.string.moon_new) to 0.0,
    stringResource(R.string.moon_first_quarter) to synodic / 4,
    stringResource(R.string.moon_full) to synodic / 2,
    stringResource(R.string.moon_last_quarter) to synodic * 3 / 4,
  )
  return targets.map { (label, targetAge) ->
    val daysTo = ((targetAge - age) % synodic + synodic) % synodic
    label to nowMillis + (daysTo * 86_400_000).toLong()
  }.sortedBy { it.second }
}

/**
 * Lo scrubber: il nastro dei giorni segue il dito, e il tempo corre nel verso della scrittura. Per TalkBack e' un cursore
 * che va avanti e indietro di un giorno e dice [day].
 */
@Composable
private fun DayScrubber(offsetDays: Int, day: String, onOffsetChange: (Int) -> Unit) {
  val current = rememberUpdatedState(offsetDays)
  val choose by rememberUpdatedState(onOffsetChange)
  // Quanto dista il giorno dopo, col segno: a destra, o a sinistra dove si scrive da destra.
  val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
  val stepPx = with(LocalDensity.current) { 22.dp.toPx() } * direction
  val interactions = remember { MutableInteractionSource() }
  val focused by interactions.collectIsFocusedAsState()
  var accumulated by remember { mutableFloatStateOf(0f) }
  // Un giorno per tacca, e una tacca si sente: e' il modo di sapere dove si e' senza guardare.
  val haptics = rememberFluidHaptics()
  val tick = White.copy(alpha = 0.35f)
  val strong = White
  val name = stringResource(R.string.moon_day)
  Canvas(
    Modifier
      .fillMaxWidth()
      .height(48.dp)
      .semantics {
        contentDescription = name
        stateDescription = day
        progressBarRangeInfo = ProgressBarRangeInfo(offsetDays.toFloat(), -ScrubberDays.toFloat()..ScrubberDays.toFloat(), steps = ScrubberDays * 2 - 1)
        setProgress { target ->
          val chosen = target.roundToInt().coerceIn(-ScrubberDays, ScrubberDays)
          (chosen != offsetDays).also { if (it) onOffsetChange(chosen) }
        }
      }
      .then(if (focused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, FluidCapsuleShape) else Modifier)
      .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val step = when (event.key) {
          Key.DirectionRight -> direction
          Key.DirectionLeft -> -direction
          else -> return@onKeyEvent false
        }
        val next = (offsetDays + step).coerceIn(-ScrubberDays, ScrubberDays)
        if (next != offsetDays) onOffsetChange(next)
        true
      }
      .focusable(interactionSource = interactions)
      .pointerInput(stepPx) {
        detectHorizontalDragGestures(
          onDragStart = { accumulated = 0f },
          onHorizontalDrag = { change, delta ->
            change.consume()
            accumulated += delta
            val steps = (accumulated / stepPx).toInt()
            if (steps != 0) {
              choose((current.value - steps).coerceIn(-ScrubberDays, ScrubberDays))
              accumulated -= steps * stepPx
              haptics.play(FluidHapticEvent.Tick)
            }
          },
        )
      },
  ) {
    val centerX = size.width / 2f
    val baseline = size.height - 4.dp.toPx()
    for (tickDay in -ScrubberDays..ScrubberDays) {
      val x = centerX + (tickDay - current.value) * stepPx
      if (x < 0f || x > size.width) continue
      val chosen = tickDay == current.value
      drawLine(
        color = if (chosen) strong else tick,
        start = Offset(x, baseline),
        end = Offset(x, baseline - (if (chosen) 24.dp else if (tickDay % 7 == 0) 16.dp else 9.dp).toPx()),
        strokeWidth = (if (chosen) 3.dp else 1.5.dp).toPx(),
        cap = StrokeCap.Round,
      )
    }
  }
}

/** Quanti giorni si va avanti e indietro da oggi. */
private const val ScrubberDays = 30

@Composable
private fun MonthCalendar(month: YearMonth, selected: LocalDate, today: LocalDate, zone: ZoneId) {
  val locale = LocalConfiguration.current.locales[0]
  val todayLabel = stringResource(R.string.common_today)
  val selectedLabel = stringResource(R.string.a11y_selected)
  val first = month.atDay(1)
  val leading = first.dayOfWeek.value - 1 // lunedi' = 0
  val cells = List(leading) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
  Row(Modifier.fillMaxWidth()) {
    // Le iniziali dei giorni nella lingua del telefono, da lunedi'.
    DayOfWeek.entries.forEach { dayOfWeek ->
      val it = dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.getDefault())
      Text(it, style = MaterialTheme.typography.labelSmall, color = Faint, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
    }
  }
  cells.chunked(7).forEach { week ->
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
      week.forEach { day ->
        if (day == null) {
          Box(Modifier.weight(1f).height(18.dp))
        } else {
          val noon = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
          val age = Moon.ageDays(noon)
          val spoken = listOfNotNull(
            TimeFormats.longDate(day, locale), moonPhaseLabel(Moon.phase(noon)),
            todayLabel.takeIf { day == today }, selectedLabel.takeIf { day == selected },
          ).joinToString(", ")
          Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken }, horizontalAlignment = Alignment.CenterHorizontally) {
            Charts.MoonDisc(
              illuminatedFraction = Moon.illuminatedFraction(noon),
              waxing = age < Moon.SYNODIC_MONTH_DAYS / 2,
              modifier = Modifier.size(18.dp),
            )
            Text(
              "${day.dayOfMonth}",
              style = MaterialTheme.typography.labelSmall,
              color = when (day) {
                selected -> MaterialTheme.colorScheme.primary
                today -> White
                else -> Faint
              },
            )
          }
        }
      }
      repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
    }
  }
}
