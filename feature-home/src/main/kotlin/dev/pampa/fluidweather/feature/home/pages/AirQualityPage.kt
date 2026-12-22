package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.strings.TimeFormats
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidChartRangeHighlight
import dev.antigravity.fluidengine.ui.fluid.FluidChartSeries
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.ui.fluid.FluidLineChart
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.aqiColor
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.strings.labelRes
import kotlin.math.roundToInt

/**
 * La pagina della qualita' dell'aria: l'indice europeo con la sua scala, gli inquinanti uno a
 * uno col sotto-indice sulla LORO scala (e' cosi' che si capisce chi domina), la previsione
 * dell'indice ora per ora, e i pollini per specie.
 */
@Composable
internal fun AirQualityPage(state: HomeUiState) {
  val air = state.airQuality
  if (air == null) {
    PageNote(stringResource(R.string.aq_unavailable_point))
    return
  }

  PageSection(stringResource(R.string.aq_index_title))
  val aqiBandLabel = stringResource(air.band.labelRes())
  val aqiThresholds = listOf(
    FluidGaugeThreshold(21f, label = stringResource(R.string.aqi_fair), color = WeatherColors.aqi(AqiBand.FAIR)),
    FluidGaugeThreshold(41f, label = stringResource(R.string.aqi_moderate), color = WeatherColors.aqi(AqiBand.MODERATE)),
    FluidGaugeThreshold(61f, label = stringResource(R.string.aqi_poor), color = WeatherColors.aqi(AqiBand.POOR)),
    FluidGaugeThreshold(81f, label = stringResource(R.string.aqi_very_poor), color = WeatherColors.aqi(AqiBand.VERY_POOR)),
    FluidGaugeThreshold(101f, label = stringResource(R.string.aqi_extremely_poor), color = WeatherColors.aqi(AqiBand.EXTREMELY_POOR)),
  )
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    FluidGauge(
      value = air.europeanAqi.toFloat(),
      range = 0f..120f,
      style = FluidGaugeStyle.Arc,
      label = aqiBandLabel,
      valueText = { "${it.roundToInt()}" },
      minLabel = "0",
      maxLabel = "120",
      thresholds = aqiThresholds,
      color = WeatherColors.aqi(AqiBand.GOOD),
    )
  }

  PageSection(stringResource(R.string.aq_pollutants_now))
  if (air.pollutants.isEmpty()) {
    PageNote(stringResource(R.string.aq_no_concentrations))
  } else {
    Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
      Text(stringResource(R.string.aq_col_pollutant), style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.weight(1f))
      Text("µg/m³", style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.width(64.dp))
      Text(stringResource(R.string.aq_col_subindex), style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.width(84.dp))
      Text(stringResource(R.string.aq_col_band), style = MaterialTheme.typography.labelSmall, color = Faint, modifier = Modifier.width(88.dp))
    }
    air.pollutants.sortedByDescending { it.subIndex }.forEach { pollutant ->
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(
          pollutant.name + if (pollutant.name == air.dominantPollutant) stringResource(R.string.aq_dominant_suffix) else "",
          style = MaterialTheme.typography.bodyMedium,
          color = White,
          modifier = Modifier.weight(1f),
        )
        Text(fmt1(pollutant.valueUgm3), style = MaterialTheme.typography.bodyMedium, color = Dim, modifier = Modifier.width(64.dp))
        Text(fmt0(pollutant.subIndex), style = MaterialTheme.typography.bodyMedium, color = White, modifier = Modifier.width(84.dp))
        Text(
          stringResource(pollutant.band.labelRes()),
          style = MaterialTheme.typography.bodySmall,
          color = aqiColor(pollutant.band),
          modifier = Modifier.width(88.dp),
        )
      }
    }
  }

  PageSection(stringResource(R.string.aq_forecast))
  val forecast = air.forecast
  if (forecast.size >= 2) {
    val zone = state.placeZone
    val aqiSeries = remember(forecast, zone) {
      buildRegularChartSeries(
        samples = forecast.map { it.timestampMillis to it.europeanAqi.toDouble() },
        maxGapMillis = 3 * 3_600_000L,
        zone = zone,
        maxSlots = 48,
      )
    }
    if (aqiSeries != null) {
      FluidLineChart(
        series = listOf(FluidChartSeries(label = stringResource(R.string.aq_index_title), color = WeatherColors.Warning)),
        points = listOf(aqiSeries.values),
        xLabels = aqiSeries.labels,
        fill = false,
        startAtZero = true,
        showLegend = false,
        height = 124.dp,
        valueText = { "${it.roundToInt()}" },
        deltaText = { from, to -> formatSignedNumber(to - from, 0, "") },
        rangeHighlight = FluidChartRangeHighlight.Band,
        contentDescription = stringResource(R.string.aq_forecast),
      )
    }
    val worst = forecast.maxByOrNull { it.europeanAqi }
    if (worst != null) {
      StatRow(stringResource(R.string.aq_worst_ahead), "${worst.europeanAqi} · ${stringResource(AqiBand.of(worst.europeanAqi).labelRes())}", TimeFormats.day(worst.timestampMillis, zone) + " " + TimeFormats.time(worst.timestampMillis, zone))
    }
  } else {
    PageNote(stringResource(R.string.aq_no_forecast))
  }

  PageSection(stringResource(R.string.aq_pollen))
  val pollen = air.pollen
  if (pollen == null) {
    PageNote(stringResource(R.string.aq_pollen_europe))
  } else if (!pollen.any) {
    PageNote(stringResource(R.string.aq_no_pollen))
  } else {
    listOf(
      stringResource(R.string.pollen_alder) to pollen.alder,
      stringResource(R.string.pollen_birch) to pollen.birch,
      stringResource(R.string.pollen_grass) to pollen.grass,
      stringResource(R.string.pollen_olive) to pollen.olive,
      stringResource(R.string.pollen_ragweed) to pollen.ragweed,
    ).forEach { (name, value) ->
      if (value != null) {
        StatRow(name, stringResource(R.string.aq_grains, value.toInt()), pollenLevel(value))
      }
    }
  }
  PageDisclosure {
    PageNote(stringResource(R.string.aq_explain))
    PageNote(stringResource(R.string.aq_averaging_note))
    PageNote(stringResource(R.string.aq_pollen_thresholds))
  }
}

@Composable
private fun pollenLevel(value: Double): String = when {
  value <= 0.0 -> stringResource(R.string.pollen_none)
  value < 10 -> stringResource(R.string.pollen_low)
  value < 50 -> stringResource(R.string.pollen_moderate)
  value < 100 -> stringResource(R.string.pollen_high)
  else -> stringResource(R.string.pollen_very_high)
}
