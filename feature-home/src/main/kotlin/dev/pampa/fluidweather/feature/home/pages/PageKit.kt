package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidChartBand
import dev.antigravity.fluidengine.ui.fluid.FluidChartRangeHighlight
import dev.antigravity.fluidengine.ui.fluid.FluidChartSeries
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidLineChart
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.icons.ExpandLess
import dev.antigravity.fluidengine.ui.fluid.icons.ExpandMore
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.ui.BlackSheetNote
import dev.pampa.fluidweather.core.ui.BlackSheetSectionTitle
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.WordGrid
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.formatNumber
import dev.pampa.fluidweather.strings.keepUnits
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Il corredo delle pagine complete (fase 11b): formattazioni, righe di statistica, le curve nel
 * tempo, le pillole di periodo. Tutto in bianco su nero, come il foglio che le ospita.
 */

internal val PageBlue = WeatherColors.RainLight
internal val PageAmber = WeatherColors.Warning
internal val PageGreen = WeatherColors.Positive
internal val PageRed = WeatherColors.Danger

internal val White = Color.White
internal val Dim = Color.White.copy(alpha = 0.7f)
internal val Faint = Color.White.copy(alpha = 0.5f)

internal fun fmtDate(date: LocalDate): String = TimeFormats.longDate(date)

internal fun fmt1(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

internal fun fmt0(value: Double): String = String.format(Locale.getDefault(), "%.0f", value)

internal fun fmtDuration(millis: Long): String = "${millis / 3_600_000L}h ${(millis / 60_000L) % 60}m"

@Composable
internal fun PageSection(title: String) = BlackSheetSectionTitle(title)

@Composable
internal fun PageNote(text: String) = BlackSheetNote(text)

/** Progressive disclosure keeps methodology available without displacing the actual metric. */
@Composable
internal fun PageDisclosure(
  title: String = stringResource(R.string.quality_method_sources),
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  var expanded by rememberSaveable { mutableStateOf(false) }
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val description = stringResource(if (expanded) R.string.quality_expanded else R.string.quality_collapsed)
  FluidListGroup(modifier = modifier.padding(vertical = 8.dp)) {
    FluidListRow(
      title = title,
      subtitle = "",
      onClick = { expanded = !expanded },
      disclosure = false,
      modifier = Modifier.semantics { stateDescription = description },
      badge = { FluidIcon(if (expanded) FluidIcons.ExpandLess else FluidIcons.ExpandMore, contentDescription = null, size = 20.dp) },
    )
    AnimatedVisibility(
      visible = expanded,
      enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
      exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
    ) {
      Column(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
      )
    }
  }
}

/** Una riga etichetta / valore / dettaglio, allineata come una tabella. */
@Composable
internal fun StatRow(label: String, value: String, detail: String? = null) {
  Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    SideOrBelow(
      start = { Text(label, style = MaterialTheme.typography.bodyMedium, color = Dim) },
      end = { Text(value.keepUnits(), style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), color = White) },
    )
    if (detail != null) {
      Text(detail, style = MaterialTheme.typography.bodySmall, color = Faint)
    }
  }
}

/** Un numero grande con la sua unita' e una didascalia sotto. */
@Composable
internal fun BigStat(value: String, unit: String? = null, caption: String? = null, color: Color = White) {
  Column {
    Row(verticalAlignment = Alignment.Bottom) {
      Text(
        value,
        style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Light,
        color = color,
      )
      if (unit != null) {
        Spacer(Modifier.width(6.dp))
        Text(unit, style = MaterialTheme.typography.titleSmall, color = Dim, modifier = Modifier.padding(bottom = 8.dp))
      }
    }
    if (caption != null) Text(caption, style = MaterialTheme.typography.bodySmall, color = Faint)
  }
}

private val StatCellShape = ContinuousCornerShape(FluidRadius.Control)

/** Una griglia a due colonne di schede compatte etichetta / valore dentro i fogli dettaglio; una sola se le parole non ci stanno. */
@Composable
internal fun StatGrid(items: List<Pair<String, String>>) {
  WordGrid(most = 2, gap = 8.dp) {
    items.forEach { (label, value) ->
      Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier
          .clip(StatCellShape)
          .background(White.copy(alpha = 0.06f))
          .padding(horizontal = 12.dp, vertical = 10.dp),
      ) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Faint)
        Text(
          value.keepUnits(),
          style = MaterialTheme.typography.titleMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
          ),
          color = White,
          // Un numero con la sua unita' conta come una parola sola: se non ci sta, la griglia passa a una colonna.
          modifier = if (!value.first().isLetter() && value.count { it == ' ' } == 1) Modifier.width(IntrinsicSize.Max) else Modifier,
        )
      }
    }
  }
}

/**
 * Una grandezza nel tempo: il grafico dell'engine con le ore tonde sotto e i valori accanto. [axis] e' il tratto che l'asse
 * copre comunque, nella stessa unita' di [samples]: un'umidita' ferma all'87% deve sembrare ferma, non una montagna.
 */
@Composable
internal fun TimeCurve(
  samples: List<Pair<Long, Double>>,
  title: String,
  color: Color,
  zone: ZoneId,
  axis: ClosedFloatingPointRange<Float>,
  /** Sotto il grafico, una volta sola; null se il segno sta gia' accanto ai numeri ([sign]). */
  unit: String? = null,
  sign: String = "",
  decimals: Int = 0,
  maxGapMillis: Long = 90 * MINUTE,
) {
  val regular = remember(samples, maxGapMillis, zone) { buildRegularChartSeries(samples, maxGapMillis, zone) }
  if (regular == null) {
    PageNote(stringResource(R.string.page_no_curve))
    return
  }
  HourChart(
    regular = regular,
    series = FluidChartSeries(label = title, color = color),
    height = 104.dp,
    valueText = { chartNumber(it, decimals) + sign },
    deltaText = { from, to -> formatSignedNumber(to - from, decimals, sign.ifEmpty { unit?.let { " $it" }.orEmpty() }) },
    rangeHighlight = FluidChartRangeHighlight.Band,
    contentDescription = title,
    unit = unit,
    axis = axis,
  )
  if (regular.hasGaps) PageNote(stringResource(R.string.quality_curve_gaps, (maxGapMillis / MINUTE).toInt()))
}

/** «1024» e «1013,2»: i decimali solo quando dicono qualcosa. In pollici di mercurio lo dicono anche a 30,04. */
internal fun chartNumber(value: Float, decimals: Int): String =
  formatNumber(value.toDouble(), if (abs(value - Math.round(value)) < 0.5f / 10f.pow(maxOf(decimals, 1))) 0 else decimals, Locale.getDefault())

/** L'asse di una grandezza che non parte da zero (la pressione): i suoi valori, e almeno [span] in tutto. */
internal fun steadyAxis(values: Collection<Double>, span: Double): ClosedFloatingPointRange<Float> {
  val middle = (values.min() + values.max()) / 2
  return minOf(values.min(), middle - span / 2).toFloat()..maxOf(values.max(), middle + span / 2).toFloat()
}

/** Quanto copre almeno l'asse della pressione, in hPa: un cambio di tempo vero ne vale di piu'. */
internal const val PressureAxisHpa = 10.0

/**
 * Da che valore comincia ogni fascia di un quadrante, col suo colore e il nome intero, a capo quando serve. La legenda del
 * quadrante dell'engine sta su una riga sola e a 360 dp lasciava «M» e «Mo».
 */
@Composable
internal fun ThresholdNames(bands: List<Triple<Int, String, Color>>) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
    modifier = Modifier.padding(top = 6.dp).semantics(mergeDescendants = true) {},
  ) {
    bands.forEach { (from, name, color) ->
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(7.dp).background(color, FluidCapsuleShape))
        Text("$from $name", style = MaterialTheme.typography.labelSmall, color = Dim)
      }
    }
  }
}

/**
 * Le schede di scelta (periodo, giorno) su `FluidGlassTabs` 4.0 con lente liquida adattiva.
 * Quando [selectedIndex] e' fuori intervallo (es. `MoonPage` dopo aver trascinato `DayScrubber`
 * su un giorno fuori dai 4 rapidi), mostra pillole non selezionate cosi' nessuna etichetta
 * appare falsamente attiva e ogni scelta resta cliccabile.
 */
@Composable
internal fun ChipRow(options: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
  if (options.isEmpty()) return
  // Altezza minima fissa (48dp) per evitare salti verticali quando lo scrubber di `MoonPage`
  // attraversa un giorno rapido (`FluidGlassTabs`) e uno arbitrario (`FluidChip` non selezionati).
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp),
    contentAlignment = Alignment.CenterStart,
  ) {
    if (selectedIndex in options.indices) {
      FluidGlassTabs(
        options = options.indices.toList(),
        selected = selectedIndex,
        onSelect = onSelect,
        scrollable = true,
        label = { options[it] },
      )
    } else {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        options.forEachIndexed { index, label ->
          FluidChip(label = label, selected = false, onClick = { onSelect(index) })
        }
      }
    }
  }
}

/** Values and their clocks are selected together, including when a variable has gaps. */
internal fun curveSamples(hours: List<FusedHour>, variable: String): List<Pair<Long, Double>> =
  hours.groupBy { it.timestampMillis }.toSortedMap().mapNotNull { (time, samples) ->
    samples.singleOrNull()?.values?.get(variable)?.value?.takeIf { it.isFinite() }?.let { time to it }
  }

/** Serie ricampionata su griglia temporale regolare per `FluidLineChart`, con `null` sui buchi reali. */
internal data class RegularChartSeries(
  val values: List<Float?>,
  val timestamps: List<Long>,
  val labels: List<String>,
  val hasGaps: Boolean,
)

private const val MINUTE = 60_000L
private const val HOUR = 3_600_000L

/** I passi della griglia: quarti d'ora solo nelle storie corte, poi ore intere. */
private val ChartSteps = listOf(15 * MINUTE, 30 * MINUTE, HOUR, 2 * HOUR, 3 * HOUR, 4 * HOUR, 6 * HOUR, 12 * HOUR, 24 * HOUR)

/**
 * I punti cadono sulle ore tonde del posto, e l'asse sotto dice «15» invece di «14:10»: la prima ora della serie e' la piu'
 * vicina al primo dato, l'ultima al piu' recente, e ogni punto prende il dato piu' vicino.
 */
internal fun buildRegularChartSeries(
  samples: List<Pair<Long, Double>>,
  maxGapMillis: Long,
  zone: ZoneId,
  maxSlots: Int = 72,
  /** Come si scrive una tacca; null per le ore da sole («15»), con la data nelle storie di piu' giorni. */
  labelOf: ((Long, Boolean) -> String)? = null,
): RegularChartSeries? {
  val clean = samples.filter { it.second.isFinite() }.sortedBy { it.first }
  if (clean.size < 2) return null
  val first = clean.first().first
  val last = clean.last().first
  val span = last - first
  if (span <= 0L) return null
  val multiDay = span > 36 * HOUR
  val hasGaps = clean.zipWithNext().any { (a, b) -> b.first - a.first > maxGapMillis }

  val cadence = clean.zipWithNext { a, b -> b.first - a.first }.filter { it in 1..maxGapMillis }.sorted()
    .let { if (it.isEmpty()) 0L else it[(it.size - 1) / 2] }
  val needed = maxOf(span / (maxSlots.coerceAtLeast(2) - 1), cadence, if (span >= 6 * HOUR) HOUR else 0L)
  val step = ChartSteps.firstOrNull { it >= needed } ?: ChartSteps.last()
  // Le ore tonde sono quelle dell'orologio del posto, anche dove il fuso ha la mezz'ora.
  val offset = zone.rules.getOffset(java.time.Instant.ofEpochMilli(first)).totalSeconds * 1_000L
  fun nearestSlot(millis: Long) = Math.floorDiv(millis + offset + step / 2, step)
  val slots = nearestSlot(first)..maxOf(nearestSlot(last), nearestSlot(first) + 1)
  val gapSnapTolerance = minOf(step * 0.45, maxGapMillis * 0.45)

  val timestamps = slots.map { it * step - offset }
  val values = timestamps.map { t ->
    val after = clean.binarySearchBy(t) { it.first }.let { if (it >= 0) it else -it - 1 }
    val right = clean.getOrNull(after)
    val left = clean.getOrNull(if (right?.first == t) after else after - 1)
    val nearest = listOfNotNull(left, right).minBy { abs(it.first - t) }
    val inGap = left != null && right != null && right.first - left.first > maxGapMillis
    nearest.second.toFloat().takeIf { !inGap || abs(nearest.first - t) <= gapSnapTolerance }
  }
  if (values.count { it != null } < 2) return null
  // Di un giorno solo si scrive l'ora come nella pagina Orario: «15:00» col testo grande finiva addosso allo zero dell'asse.
  val label = labelOf ?: { ts, days ->
    val time = if (!days && step >= HOUR) TimeFormats.hour(ts, zone) else TimeFormats.time(ts, zone)
    // Data e ora ognuna intera: a capo si va solo fra le due.
    (if (days) TimeFormats.shortDate(ts, zone).replace(' ', '\u00A0') + " " else "") + time.replace(' ', '\u00A0')
  }
  return RegularChartSeries(values, timestamps, timestamps.map { label(it, multiDay) }, hasGaps)
}

/**
 * Le ore sotto una curva che va da [start] a [end]: solo ore intere (oltre il giorno e mezzo anche le date, a mezzanotte),
 * ognuna sul suo punto, quante ne stanno senza toccarsi.
 */
@Composable
internal fun TimeAxis(start: Long, end: Long, zone: ZoneId, modifier: Modifier = Modifier) {
  val style = MaterialTheme.typography.labelSmall
  val measurer = rememberTextMeasurer()
  BoxWithConstraints(modifier.fillMaxWidth()) {
    val width = constraints.maxWidth
    val density = LocalDensity.current
    val ticks = remember(start, end, zone, width, style, density) {
      val gap = with(density) { AxisGap.toPx() }
      wholeHourTicks(start, end, zone) { labels ->
        val spans = labels.map { (at, text) ->
          val own = measurer.measure(text, style, maxLines = 1, density = density).size.width
          val left = ((at - start).toFloat() / (end - start) * width - own / 2f).coerceIn(0f, maxOf(0f, (width - own).toFloat()))
          left to left + own
        }
        spans.zipWithNext().all { (a, b) -> b.first - a.second >= gap }
      }
    }
    Layout(content = { ticks.forEach { (_, text) -> Text(text, style = style, color = Faint, maxLines = 1, softWrap = false) } }) { labels, bounds ->
      val placed = labels.map { it.measure(Constraints()) }
      layout(width, placed.maxOfOrNull { it.height } ?: 0) {
        placed.forEachIndexed { i, label ->
          val center = (ticks[i].first - start).toFloat() / (end - start) * bounds.maxWidth
          label.placeRelative((center - label.width / 2f).roundToInt().coerceIn(0, maxOf(0, bounds.maxWidth - label.width)), 0)
        }
      }
    }
  }
}

/** Fra due etichette dell'asse: abbastanza da leggerle come due. */
private val AxisGap = 20.dp

/** Le ore intere fra [start] e [end] col passo piu' fitto che [fits] accetta; in una storia di pochi minuti, i quarti d'ora. */
internal fun wholeHourTicks(start: Long, end: Long, zone: ZoneId, fits: (List<Pair<Long, String>>) -> Boolean): List<Pair<Long, String>> {
  val multiDay = end - start > 36 * HOUR
  val midnight = java.time.Instant.ofEpochMilli(start).atZone(zone).toLocalDate().atStartOfDay(zone)
  fun ticks(minutes: Long): List<Pair<Long, String>> = generateSequence(0L) { it + minutes }
    // Sull'orologio del posto: col cambio d'ora le tacche restano sulle ore tonde.
    .map { midnight.toLocalDateTime().plusMinutes(it).atZone(zone).toInstant().toEpochMilli() }
    .takeWhile { it <= end }.filter { it >= start }.distinct()
    .map { at -> at to if (multiDay && TimeFormats.isMidnight(at, zone)) TimeFormats.shortDate(at, zone) else TimeFormats.time(at, zone) }
    .toList()
  val hours = if (multiDay) listOf(6L, 12L, 24L, 48L, 72L, 168L, 336L) else listOf(1L, 2L, 3L, 4L, 6L, 8L, 12L)
  val minutes = if (end - start < 4 * HOUR) listOf(30L, 15L, 5L, 1L) else emptyList()
  return (hours.asSequence().map { it * 60 } + minutes).map(::ticks).firstOrNull { it.size >= 2 && fits(it) } ?: ticks(60).take(1)
}

/**
 * Un `FluidLineChart` con le ore sotto che non si toccano. L'engine scrive un'etichetta ogni tante caselle, a partire dalla
 * prima, e l'ultima, se non ci sta, la spinge verso sinistra addosso a quella prima. Qui si sceglie un passo che le lascia il
 * suo posto, e lo si chiede all'engine allargando la prima etichetta con spazi che non si vedono.
 */
@Composable
internal fun HourChart(
  regular: RegularChartSeries,
  series: FluidChartSeries,
  height: Dp,
  valueText: (Float) -> String,
  deltaText: (Float, Float) -> String,
  rangeHighlight: FluidChartRangeHighlight,
  contentDescription: String,
  /** Il tratto che l'asse copre anche se i valori stanno tutti in mezzo. */
  axis: ClosedFloatingPointRange<Float>,
  /** L'unita' sta sotto il grafico, una volta sola, invece che accanto a ogni numero dell'asse. */
  unit: String? = null,
  bands: List<FluidChartBand> = emptyList(),
  /** Il colore del tratto che finisce a ogni casella, in un nastro sottile attorno alla linea; null lo salta. */
  colorOf: ((Int) -> Color?)? = null,
  onScrub: ((IntRange?) -> Unit)? = null,
) {
  val style = MaterialTheme.typography.labelSmall
  val measurer = rememberTextMeasurer()
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val density = LocalDensity.current
    val width = constraints.maxWidth
    val reach = (regular.values.filterNotNull() + axis.start + axis.endInclusive + bands.flatMap { it.lower + it.upper }).filter { it.isFinite() }
    val labels = remember(regular, width, style, density) {
      fun widthOf(text: String) = measurer.measure(text, style, softWrap = false, maxLines = 1, density = density).size.width
      val gap = with(density) { 6.dp.toPx() }
      // L'engine sceglie da se' quante tacche mettere, da due a sei: la colonna dei valori e' larga quanto la piu' larga.
      val scales = (1..5).map { parts -> axisTicks(reach.min().toDouble(), reach.max().toDouble(), parts).maxOf { widthOf(valueText(it.toFloat())) } }
      fun slot(scale: Int) = (width - gap * 2f - scale) / regular.labels.size
      spacedLabels(regular.labels, slot(scales.max())..slot(scales.min()), gap, ::widthOf)
    }
    // Il nastro e' alto uguale in ogni grafico: la scala e' quella delle tacche che l'engine fa stare in [height].
    val parts = with(density) { (height.toPx() / (style.lineHeight.toPx() * 2.4f)).toInt().coerceIn(2, 6) - 1 }
    val ticks = axisTicks(reach.min().toDouble(), reach.max().toDouble(), parts)
    val scale = ticks.first().toFloat()..ticks.last().toFloat()
    val colors = colorOf?.let { ribbon(regular.values, (scale.endInclusive - scale.start) * (RibbonHeight / height), scale, it) }.orEmpty()
    FluidLineChart(
      series = listOf(series),
      points = listOf(regular.values),
      xLabels = labels,
      fill = false,
      startAtZero = false,
      showLegend = false,
      height = height,
      valueText = valueText,
      deltaText = deltaText,
      rangeHighlight = rangeHighlight,
      scaleLabel = unit,
      onScrub = onScrub,
      contentDescription = contentDescription,
      // L'engine allarga la scala fin dove arrivano le fasce: questa, che non si vede, le dice fin dove.
      bands = bands + colors + FluidChartBand(List(labels.size) { axis.start }, List(labels.size) { axis.endInclusive }, alpha = 0f),
    )
  }
}

private val RibbonHeight = 11.dp

/** Le tacche dell'engine fra [lo] e [hi]: numeri tondi (1, 2, 5, 10), in circa [parts] parti. */
private fun axisTicks(lo: Double, hi: Double, parts: Int): List<Double> {
  if (hi <= lo) return listOf(lo)
  val unit = 10.0.pow(floor(log10((hi - lo) / parts)))
  val step = unit * listOf(1, 2, 5, 10).first { it * unit >= (hi - lo) / parts * 0.999 }
  return (floor(lo / step + 1e-6).toInt()..ceil(hi / step - 1e-6).toInt()).map { it * step }
}

/**
 * [labels] con la prima allargata fino al passo che non spinge l'ultima addosso alla penultima. [gap] e [slot], la larghezza di
 * una casella, sono dell'engine; di [slot] si sa solo fra quali valori sta, perche' dipende dalle tacche che sceglie lui.
 */
internal fun spacedLabels(labels: List<String>, slot: ClosedFloatingPointRange<Float>, gap: Float, widthOf: (String) -> Int): List<String> {
  val widths = labels.map { it.split(' ').maxOf(widthOf) }
  fun fits(stride: Int, slot: Float) = (widths.indices step stride).all { widths[it] <= stride * slot - gap }
  for (stride in 1 until labels.size) {
    if (!fits(stride, slot.start)) continue
    // L'ultima etichetta sta nel suo posto se dopo di lei ne resta mezzo.
    if ((labels.size - 1) % stride + 0.5f < stride / 2f - gap / slot.endInclusive) continue
    // L'engine si ferma al primo passo che gli va bene: se e' questo non c'e' altro da fare.
    if ((1 until stride).none { fits(it, slot.endInclusive) }) return labels
    // Tanti spazi quanti ne servono perche' al passo prima la prima etichetta non ci stia, e a questo si'.
    val first = labels.first().split(' ')
    val padded = generateSequence(1) { it + 1 }.map { n -> first.first().padStart(first.first().length + n / 2, '\u00A0').let { it.padEnd(it.length + n - n / 2, '\u00A0') } }
      .first { widthOf(it) > (stride - 1) * slot.endInclusive - gap + 1f }
    if (widthOf(padded) <= stride * slot.start - gap - 1f) return listOf((listOf(padded) + first.drop(1)).joinToString(" ")) + labels.drop(1)
  }
  // Nessun passo va bene per tutte le larghezze possibili: vale quella di mezzo.
  val middle = (slot.start + slot.endInclusive) / 2f
  return if (slot.start < slot.endInclusive) spacedLabels(labels, middle..middle, gap, widthOf) else labels
}

/** Scompone una durata tra due punti del grafico in `(ore, minuti)` con minimo 1 minuto. */
internal fun chartSpanHoursAndMinutes(millis: Long): Pair<Long, Long> {
  val totalMin = (abs(millis) / 60_000L).coerceAtLeast(1L)
  return (totalMin / 60L) to (totalMin % 60L)
}

/** Formatta una durata tra due punti di un grafico usando le risorse localizzate. */
@Composable
internal fun formatChartSpan(millis: Long): String {
  val (hours, mins) = chartSpanHoursAndMinutes(millis)
  return when {
    hours == 0L -> stringResource(R.string.chart_span_minutes, mins)
    mins == 0L -> stringResource(R.string.chart_span_hours, hours)
    else -> stringResource(R.string.duration_hm, hours, mins)
  }
}

internal fun formatSignedNumber(delta: Float, decimals: Int, suffix: String): String {
  val sign = when {
    delta > 0f -> "+"
    delta < 0f -> "−"
    else -> ""
  }
  val pattern = if (decimals <= 0) "%.0f" else "%.${decimals}f"
  return sign + String.format(Locale.getDefault(), pattern, abs(delta)) + suffix
}
