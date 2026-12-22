package dev.pampa.fluidweather.feature.radar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlass
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.fluidGlass
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter
import kotlin.math.roundToInt

/** Una tacca della legenda: a che punto della striscia sta (0..1), il valore e, se ne ha una, la parola. */
internal data class LegendMark(val at: Float, val value: String, val word: String? = null)

/** La scala di un livello: l'unita', i colori veri delle sue tessere coi loro posti sulla striscia (0..1) e le tacche. */
internal class LegendScale(val unit: String, val colors: List<Pair<Float, Color>>, val marks: List<LegendMark>)

/** Da dove si disegna la tabella di RainViewer: a 5 dBZ non si vede ancora niente. */
private val RainStops = RainViewerPalette.universalBlue.filter { it.dbz >= 10 }

/** Le parole della pioggia, dove le mette la palette: 20, 40 e 60 dBZ. */
private val RainWords = setOf(R.string.radar_legend_light, R.string.radar_legend_heavy, R.string.radar_legend_hail)

/**
 * I colori delle tessere `temp_new` (gradi Celsius) e `wind_new` (metri al secondo), dalla tabella di OpenWeatherMap
 * (openweathermap.org/map_legend.md). Oltre i 30 gradi il colore non cambia piu'; del vento si mostra fino a
 * 50 m/s, 180 km/h: piu' su ci sono solo gli uragani.
 */
private val OwmTemperature = listOf(
  -40.0 to Color(130, 22, 146), -30.0 to Color(130, 87, 219), -20.0 to Color(32, 140, 236), -10.0 to Color(32, 196, 232),
  0.0 to Color(35, 221, 221), 10.0 to Color(194, 255, 40), 20.0 to Color(255, 240, 40), 25.0 to Color(255, 194, 40), 30.0 to Color(252, 128, 20),
)
private val OwmWind = listOf(
  0.0 to Color(255, 255, 255, 0), 1.0 to Color(255, 255, 255, 0), 5.0 to Color(238, 206, 206, 102), 15.0 to Color(179, 100, 188, 179),
  25.0 to Color(63, 33, 59, 204), 50.0 to Color(116, 76, 172, 230),
)

/** La scala di [layer] nelle unita' di chi guarda; null se il livello non ha tessere. [word] legge una risorsa. */
internal fun legendScale(layer: RadarLayer, units: UnitFormatter, word: (Int) -> String): LegendScale? {
  /** Tacche tonde nell'unita' di chi guarda, al loro posto fra gli estremi [stops] portati in quella unita'. */
  fun scale(unit: String, stops: List<Pair<Double, Color>>, convert: (Double) -> Double, round: List<Int>, label: (Int) -> String): LegendScale {
    val from = stops.first().first
    val span = stops.last().first - from
    val low = convert(from)
    val high = convert(stops.last().first)
    return LegendScale(
      unit, stops.map { (value, color) -> ((value - from) / span).toFloat() to color },
      round.map { LegendMark(((it - low) / (high - low)).toFloat(), label(it)) },
    )
  }
  return when (layer) {
    RadarLayer.PRECIPITATION -> LegendScale(
      "${units.precipitationSymbol()}/h",
      RainStops.mapIndexed { i, stop -> (i + 0.5f) / RainStops.size to Color(stop.argb) },
      RainStops.mapIndexedNotNull { i, stop ->
        val name = stop.labelRes?.takeIf { it in RainWords } ?: return@mapIndexedNotNull null
        // Quanti millimetri fa la grandine non lo dice il radar: resta la parola.
        val rate = if (name == R.string.radar_legend_hail) "" else units.precipitationValue(RadarObservations.millimetresPerHour(stop.dbz), 1)
        LegendMark((i + 0.5f) / RainStops.size, rate, word(name))
      },
    )
    RadarLayer.TEMPERATURE -> scale(
      units.temperatureSymbol(), OwmTemperature, { UnitMath.temperature(it, units.units.temperature) },
      if (units.units.temperature == TemperatureUnit.CELSIUS) listOf(-40, -20, 0, 20) else listOf(-40, 0, 40, 80),
    ) { units.num(it.toDouble(), 0) + "°" }
    RadarLayer.WIND -> {
      // I gradi Beaufort non sono una scala a passi uguali: la striscia resta in chilometri orari.
      val unit = units.units.wind.takeIf { it != WindUnit.BEAUFORT } ?: WindUnit.KMH
      scale(
        if (unit == units.units.wind) units.windSymbol() else word(R.string.unit_kmh), OwmWind, { UnitMath.wind(it * 3.6, unit) },
        when (unit) {
          WindUnit.MS -> listOf(0, 15, 30, 45)
          WindUnit.MPH, WindUnit.KNOTS -> listOf(0, 30, 60, 90)
          else -> listOf(0, 50, 100, 150)
        },
      ) { units.num(it.toDouble(), 0) }
    }
    RadarLayer.AIR_QUALITY -> null
  }
}

/**
 * La legenda del livello in vista: nome e unita', i colori veri delle tessere e le tacche al loro posto. Una sola per tutti i
 * livelli. Col testo grande si allarga, cosi' le parole restano intere. [map]: il colore della mappa, che si vede dove le
 * tessere sono trasparenti.
 */
@Composable
internal fun RadarLegend(layer: RadarLayer, waiting: Boolean, map: Color, backdrop: GlassBackdropState, modifier: Modifier = Modifier) {
  val units = rememberUnitFormatter()
  val resources = LocalContext.current.resources
  val scale = remember(layer, units, resources) { legendScale(layer, units, resources::getString) } ?: return
  val ink = MaterialTheme.colorScheme.onSurface
  val style = MaterialTheme.typography.labelSmall
  val name = "${stringResource(layer.labelRes)} (${scale.unit})"
  Column(
    modifier = modifier
      .widthIn(max = 264.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
      .fluidGlass(FluidGlass.Regular, ContinuousCornerShape(FluidRadius.Group), backdrop)
      .padding(horizontal = 12.dp, vertical = 10.dp),
  ) {
    Text(if (waiting) stringResource(R.string.radar_frame_loading, name) else name, style = style, color = ink)
    Spacer(Modifier.height(6.dp))
    if (layer == RadarLayer.PRECIPITATION) {
      Row(Modifier.fillMaxWidth()) {
        scale.colors.forEach { (_, color) ->
          Box(Modifier.weight(1f).padding(horizontal = 0.5.dp).height(8.dp).background(color, ContinuousCornerShape(2.dp)))
        }
      }
    } else {
      Box(
        Modifier.fillMaxWidth().height(8.dp).clip(ContinuousCornerShape(2.dp)).background(map)
          .background(Brush.horizontalGradient(*scale.colors.toTypedArray())),
      )
    }
    Spacer(Modifier.height(4.dp))
    Marks(scale.marks) { mark ->
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        mark.word?.let { Text(it, style = style, color = ink, maxLines = 1) }
        if (mark.value.isNotEmpty()) Text(mark.value, style = style.copy(fontWeight = FontWeight.Normal), color = ink, maxLines = 1)
      }
    }
  }
}

/** Ogni tacca centrata sul suo punto; ai bordi, e se due si toccherebbero, si sposta il minimo che basta. */
@Composable
private fun Marks(marks: List<LegendMark>, content: @Composable (LegendMark) -> Unit) {
  Layout(content = { marks.forEach { content(it) } }, modifier = Modifier.fillMaxWidth()) { measurables, constraints ->
    val placed = measurables.map { it.measure(Constraints()) }
    val gap = 6.dp.roundToPx()
    val x = IntArray(placed.size) { (marks[it].at * constraints.maxWidth - placed[it].width / 2f).roundToInt().coerceAtLeast(0) }
    for (i in 1 until x.size) x[i] = maxOf(x[i], x[i - 1] + placed[i - 1].width + gap)
    var right = constraints.maxWidth
    for (i in x.indices.reversed()) {
      x[i] = minOf(x[i], right - placed[i].width)
      right = x[i] - gap
    }
    layout(constraints.maxWidth, placed.maxOfOrNull { it.height } ?: 0) { placed.forEachIndexed { i, p -> p.place(x[i], 0) } }
  }
}
