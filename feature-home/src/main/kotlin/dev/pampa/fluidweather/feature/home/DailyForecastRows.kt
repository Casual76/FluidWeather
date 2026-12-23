package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter

/** Stateless rows shared by the production Daily tile and layout regressions. */
data class DailyForecastRow(val id: String, val day: String, val minC: Double?, val maxC: Double?,
  val kind: WeatherKind?, val nowC: Double? = null)

@Composable
fun DailyForecastRows(rows: List<DailyForecastRow>, periodMin: Double?, periodMax: Double?, compact: Boolean = false) {
  val units = rememberUnitFormatter()
  @Composable fun Range(row: DailyForecastRow, modifier: Modifier) =
    DayRangeBar(periodMin, periodMax, row.minC, row.maxC, row.nowC, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
      listOf(WeatherColors.Rain, WeatherColors.Warning), modifier)
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    rows.forEach { row ->
      if (compact) Row(Modifier.fillMaxWidth().testTag("daily_row_${row.id}").semantics(mergeDescendants = true) {},
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = row.day,
          style = MaterialTheme.typography.bodySmall.copy(
            fontWeight = if (row.nowC != null) FontWeight.SemiBold else FontWeight.Medium,
          ),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.width(50.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)),
        )
        WeatherKindIcon(row.kind, size = 22.dp)
        Text(
          text = dayDegrees(units, row.minC),
          style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.End,
          maxLines = 1,
          modifier = Modifier.widthIn(min = 28.dp),
        )
        Range(row, Modifier.weight(1f).height(6.dp))
        Text(
          text = dayDegrees(units, row.maxC),
          style = MaterialTheme.typography.labelMedium.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
          ),
          textAlign = TextAlign.End,
          maxLines = 1,
          modifier = Modifier.widthIn(min = 28.dp),
        )
      } else Column(Modifier.fillMaxWidth().testTag("daily_row_${row.id}").semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Day gets the full available width. Values flow as complete labelled phrases.
        Text(
          text = row.day,
          style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
          modifier = Modifier.testTag("daily_day_${row.id}"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          WeatherKindIcon(row.kind, size = 22.dp)
          // Corte, cosi' minima e massima stanno su una riga; TalkBack le dice per esteso.
          val low = stringResource(R.string.accessibility_minimum, dayDegrees(units, row.minC))
          val high = stringResource(R.string.accessibility_maximum, dayDegrees(units, row.maxC))
          Text(stringResource(R.string.daily_min, dayDegrees(units, row.minC)),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("daily_min_${row.id}").semantics { contentDescription = low })
          Text(stringResource(R.string.daily_max, dayDegrees(units, row.maxC)),
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.testTag("daily_max_${row.id}").semantics { contentDescription = high })
        }
        Range(row, Modifier.fillMaxWidth().height(6.dp))
      }
    }
  }
}

/** Un giorno non coperto per intero non ha una massima: un trattino, non quella delle ore che ci sono. */
internal fun dayDegrees(units: UnitFormatter, celsius: Double?): String = celsius?.let { units.degrees(it) } ?: "—"

/** La barra dell'escursione, o il suo posto vuoto quando il giorno non e' coperto. */
@Composable
internal fun DayRangeBar(periodMin: Double?, periodMax: Double?, dayMin: Double?, dayMax: Double?, nowValue: Double?,
  trackColor: Color, colors: List<Color>, modifier: Modifier) {
  if (periodMin == null || periodMax == null || dayMin == null || dayMax == null) Spacer(modifier)
  else Charts.RangeBar(periodMin = periodMin, periodMax = periodMax, dayMin = dayMin, dayMax = dayMax, nowValue = nowValue,
    trackColor = trackColor, barBrushColors = colors, modifier = modifier)
}
