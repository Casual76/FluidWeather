package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.ui.CelestialDay
import dev.pampa.fluidweather.core.ui.CelestialSample
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ondata 2c-1 · Quale astro la curva mette in primo piano: il sole nella sua pagina, la luna nella sua. */
internal enum class CelestialFocus { SUN, MOON }

/** Ondata 2c-1 · Il fuso della localita': quello del brief, o quello del telefono se non si sa. */
internal fun celestialZone(state: HomeUiState): ZoneId =
  WeatherZones.resolve(state.weatherBrief?.precipitation?.place?.zoneId, null, ZoneId.systemDefault()).zoneId

/**
 * Ondata 2c-1 · La curva vera del sole e della luna lungo la giornata del posto ([CelestialCurve]), nel **fuso della
 * localita'** ([celestialZone]): l'orizzonte, l'istante di adesso, alba e tramonto (o il sorgere e il tramonto della
 * luna), l'ora d'oro e l'ora blu. Per TalkBack una frase sola con gli orari e l'altezza di adesso. La giornata [day] e'
 * la stessa delle righe della pagina: righe, curva e TalkBack dicono gli stessi orari.
 *
 * @param nowMillis adesso: il segno compare solo se cade nella giornata mostrata.
 */
@Composable
internal fun CelestialDaySection(day: CelestialDay, focus: CelestialFocus, nowMillis: Long) {
  val current = day
  val zone = day.zone
  val device = ZoneId.systemDefault()
  val locale = LocalConfiguration.current.locales[0]
  fun time(millis: Long): String = TimeFormats.time(millis, zone, locale)
  val now = nowMillis.takeIf { it in current.startMillis..current.endMillis }

  // La frase per TalkBack: gli orari della giornata e dov'e' l'astro adesso.
  val parts = buildList {
    if (focus == CelestialFocus.SUN) {
      if (current.sunrise == null && current.sunset == null) add(stringResource(R.string.celestial_part_no_sunrise_sunset))
      current.sunrise?.let { add(stringResource(R.string.celestial_part_sunrise, time(it))) }
      current.sunset?.let { add(stringResource(R.string.celestial_part_sunset, time(it))) }
      current.goldenHours.forEach { add(stringResource(R.string.celestial_part_golden, time(it.startMillis), time(it.endMillis))) }
      current.blueHours.forEach { add(stringResource(R.string.celestial_part_blue, time(it.startMillis), time(it.endMillis))) }
    } else {
      current.moonrise?.let { add(stringResource(R.string.celestial_part_moonrise, time(it))) }
      current.moonset?.let { add(stringResource(R.string.celestial_part_moonset, time(it))) }
    }
    val altitude = now?.let { if (focus == CelestialFocus.SUN) current.sunAt(it) else current.moonAt(it) }
    if (altitude != null) {
      val degrees = abs(altitude).roundToInt().toString()
      add(stringResource(if (altitude >= 0) R.string.celestial_part_now_above else R.string.celestial_part_now_below, degrees))
    }
  }
  val description = stringResource(
    if (focus == CelestialFocus.SUN) R.string.celestial_sun_a11y else R.string.celestial_moon_a11y,
    parts.joinToString(", "),
  )

  Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    CelestialCanvas(
      day = current,
      focus = focus,
      nowMillis = now,
      modifier = Modifier
        .fillMaxWidth()
        .height(120.dp)
        .testTag(if (focus == CelestialFocus.SUN) "celestial_sun_curve" else "celestial_moon_curve")
        .semantics { contentDescription = description },
    )
    // Le ore sotto la curva (del posto): cinque, o tre col testo grande o col formato a 12 ore («12:00 AM»), che
    // altrimenti andrebbero a capo o si accavallerebbero.
    val roomy = LocalDensity.current.fontScale < 1.3f && TimeFormats.is24Hour(locale)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      (if (roomy) listOf(0, 6, 12, 18, 24) else listOf(0, 12, 24)).forEach { hour ->
        val label = if (hour == 24) time(current.endMillis) else time(current.date.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli())
        Text(label, style = MaterialTheme.typography.labelSmall, color = Faint)
      }
    }
    CelestialLegend(current, focus, ::time)
    if (zone != device) PageNote(stringResource(R.string.celestial_zone_note, zone.id))
  }
}

/** La legenda sotto la curva: i tratti colorati con gli orari, che vanno a capo col testo grande. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CelestialLegend(day: CelestialDay, focus: CelestialFocus, time: (Long) -> String) {
  if (focus != CelestialFocus.SUN) return
  // Decorativa per TalkBack: gli stessi orari li dice gia' la curva, a parole e senza trattini da leggere.
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.clearAndSetSemantics { },
  ) {
    if (day.goldenHours.isNotEmpty()) {
      LegendItem(PageAmber, stringResource(R.string.celestial_golden_hour), day.goldenHours.joinToString(" · ") { time(it.startMillis) + "–" + time(it.endMillis) })
    }
    if (day.blueHours.isNotEmpty()) {
      LegendItem(PageBlue, stringResource(R.string.celestial_blue_hour), day.blueHours.joinToString(" · ") { time(it.startMillis) + "–" + time(it.endMillis) })
    }
  }
}

@Composable
private fun LegendItem(color: Color, label: String, value: String) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(10.dp).padding(1.dp)) {
      Canvas(Modifier.size(8.dp)) { drawCircle(color.copy(alpha = 0.85f)) }
    }
    Box(Modifier.width(6.dp))
    Column {
      Text(label, style = MaterialTheme.typography.labelSmall, color = Faint)
      Text(value, style = MaterialTheme.typography.bodySmall, color = Dim)
    }
  }
}

/**
 * Il disegno: le fasce dell'ora d'oro e dell'ora blu, l'orizzonte, la curva dell'astro in primo piano (piena sopra
 * l'orizzonte, velata sotto) e quella dell'altro, il segno di adesso. Da destra a sinistra si specchia, come le ore sotto.
 */
@Composable
private fun CelestialCanvas(day: CelestialDay, focus: CelestialFocus, nowMillis: Long?, modifier: Modifier) {
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val primaryColor = if (focus == CelestialFocus.SUN) PageAmber else White
  val secondaryColor = Faint
  val primary = if (focus == CelestialFocus.SUN) day.sun else day.moon
  val secondary = if (focus == CelestialFocus.SUN) day.moon else day.sun
  Canvas(modifier.clipToBounds()) {
    val all = day.sun + day.moon
    val top = maxOf(20.0, all.maxOf { it.altitudeDegrees }) + 4.0
    val bottom = minOf(-20.0, all.minOf { it.altitudeDegrees }) - 4.0
    fun x(millis: Long): Float {
      val f = day.fractionOf(millis) * size.width
      return if (rtl) size.width - f else f
    }
    fun y(altitude: Double): Float = ((top - altitude) / (top - bottom) * size.height).toFloat()
    val horizon = y(0.0)

    if (focus == CelestialFocus.SUN) {
      day.blueHours.forEach { band(x(it.startMillis), x(it.endMillis), PageBlue.copy(alpha = 0.22f)) }
      day.goldenHours.forEach { band(x(it.startMillis), x(it.endMillis), PageAmber.copy(alpha = 0.22f)) }
    }
    drawLine(Faint, Offset(0f, horizon), Offset(size.width, horizon), strokeWidth = 1.dp.toPx())

    val secondaryPath = curve(secondary, ::x, ::y)
    drawPath(
      secondaryPath, secondaryColor.copy(alpha = 0.45f),
      style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))),
    )
    val primaryPath = curve(primary, ::x, ::y)
    // Sotto l'orizzonte la curva c'e' (l'astro c'e'), ma velata; sopra, piena.
    clipRect(top = horizon) { drawPath(primaryPath, primaryColor.copy(alpha = 0.35f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round)) }
    clipRect(bottom = horizon) { drawPath(primaryPath, primaryColor, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)) }

    val events = if (focus == CelestialFocus.SUN) listOfNotNull(day.sunrise, day.sunset) else listOfNotNull(day.moonrise, day.moonset)
    events.forEach { drawCircle(primaryColor, 3.dp.toPx(), Offset(x(it), horizon)) }

    if (nowMillis != null) {
      val nowX = x(nowMillis)
      drawLine(Dim, Offset(nowX, 0f), Offset(nowX, size.height), strokeWidth = 1.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
      val altitude = if (focus == CelestialFocus.SUN) day.sunAt(nowMillis) else day.moonAt(nowMillis)
      if (altitude != null) {
        val at = Offset(nowX, y(altitude))
        drawCircle(White, 6.dp.toPx(), at)
        drawCircle(primaryColor, 4.5.dp.toPx(), at)
      }
    }
  }
}

private fun DrawScope.band(from: Float, to: Float, color: Color) {
  val start = minOf(from, to)
  drawRect(color, Offset(start, 0f), Size(abs(to - from), size.height))
}

private fun curve(samples: List<CelestialSample>, x: (Long) -> Float, y: (Double) -> Float): Path = Path().apply {
  samples.forEachIndexed { i, sample ->
    if (i == 0) moveTo(x(sample.timeMillis), y(sample.altitudeDegrees)) else lineTo(x(sample.timeMillis), y(sample.altitudeDegrees))
  }
}
