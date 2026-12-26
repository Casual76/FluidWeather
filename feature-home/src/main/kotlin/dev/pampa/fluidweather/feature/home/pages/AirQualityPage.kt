package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.strings.TimeFormats
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidChartRangeHighlight
import dev.antigravity.fluidengine.ui.fluid.FluidChartSeries
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.LocalHomeNow
import dev.pampa.fluidweather.feature.home.rememberHomeNow
import dev.pampa.fluidweather.feature.home.aqiColor
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.pollutantName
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

  val now = LocalHomeNow.current ?: rememberHomeNow(state)
  val current = air.isCurrentAt(now)
  val zone = state.placeZone
  PageSection(stringResource(R.string.aq_index_title))
  if (!current) PageNote(stringResource(R.string.aq_reading_time, TimeFormats.dayTime(air.observedAtMillis, zone)))
  val aqiBandLabel = stringResource(air.band.labelRes())
  val aqiThresholds = listOf(
    FluidGaugeThreshold(21f, color = WeatherColors.aqi(AqiBand.FAIR)),
    FluidGaugeThreshold(41f, color = WeatherColors.aqi(AqiBand.MODERATE)),
    FluidGaugeThreshold(61f, color = WeatherColors.aqi(AqiBand.POOR)),
    FluidGaugeThreshold(81f, color = WeatherColors.aqi(AqiBand.VERY_POOR)),
    FluidGaugeThreshold(101f, color = WeatherColors.aqi(AqiBand.EXTREMELY_POOR)),
  )
  // Col testo grande «Extremely poor» non sta dentro l'arco: si scrive sotto.
  val inside = LocalDensity.current.fontScale <= 1.3f
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    FluidGauge(
      value = air.europeanAqi.toFloat(),
      range = 0f..120f,
      style = FluidGaugeStyle.Arc,
      label = aqiBandLabel.takeIf { inside },
      valueText = { "${it.roundToInt()}" },
      minLabel = "0",
      maxLabel = "120",
      thresholds = aqiThresholds,
      color = WeatherColors.aqi(AqiBand.GOOD),
    )
    if (!inside) Text(aqiBandLabel, style = MaterialTheme.typography.titleMedium, color = White, textAlign = TextAlign.Center)
  }
  ThresholdNames(listOf(0 to AqiBand.GOOD, 21 to AqiBand.FAIR, 41 to AqiBand.MODERATE, 61 to AqiBand.POOR, 81 to AqiBand.VERY_POOR, 101 to AqiBand.EXTREMELY_POOR)
    .map { (from, band) -> Triple(from, stringResource(band.labelRes()), WeatherColors.aqi(band)) })

  PageSection(stringResource(if (current) R.string.aq_pollutants_now else R.string.aq_pollutants))
  if (air.pollutants.isEmpty()) {
    PageNote(stringResource(R.string.aq_no_concentrations))
  } else {
    BoxWithConstraints {
      // La tabella finche' le sue colonne ci stanno intere; col testo piu' grande una lista, con ogni numero accanto al suo nome.
      val table = maxWidth >= PollutantTableWidth * LocalDensity.current.fontScale
      Column(Modifier.fillMaxWidth()) {
        if (table) {
          PollutantRow { index ->
            val name = if (index == 1) "µg/m³" else stringResource(listOf(R.string.aq_col_pollutant, 0, R.string.aq_col_subindex, R.string.aq_col_band)[index])
            Text(name, style = MaterialTheme.typography.labelSmall, color = Faint)
          }
        }
        air.pollutants.sortedByDescending { it.subIndex }.forEach { pollutant ->
          val band = stringResource(pollutant.band.labelRes())
          val dominant = if (pollutant.name == air.dominantPollutant) stringResource(R.string.aq_dominant_suffix) else ""
          if (table) {
            PollutantRow(Modifier.padding(vertical = 5.dp)) { index ->
              when (index) {
                0 -> Text(pollutantName(pollutant.name) + dominant, style = MaterialTheme.typography.bodyMedium, color = White)
                1 -> Text(fmt1(pollutant.valueUgm3), style = MaterialTheme.typography.bodyMedium, color = Dim)
                2 -> Text(fmt0(pollutant.subIndex), style = MaterialTheme.typography.bodyMedium, color = White)
                else -> Text(band, style = MaterialTheme.typography.bodySmall, color = aqiColor(pollutant.band))
              }
            }
          } else {
            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
              SideOrBelow(
                start = { Text(pollutantName(pollutant.name), style = MaterialTheme.typography.bodyMedium, color = White) },
                end = { Text(band, style = MaterialTheme.typography.titleSmall, color = aqiColor(pollutant.band)) },
              )
              // Ogni numero col suo nome: concentrazione, sotto-indice, e chi decide l'indice del punto.
              Text(
                "${fmt1(pollutant.valueUgm3)} µg/m³\u00A0· ${stringResource(R.string.aq_col_subindex)}\u00A0${fmt0(pollutant.subIndex)}$dominant",
                style = MaterialTheme.typography.bodySmall,
                color = Dim,
              )
            }
          }
        }
      }
    }
  }

  PageSection(stringResource(R.string.aq_forecast))
  val forecast = air.forecast
  val worst = forecast.filter { it.timestampMillis > now }.maxByOrNull { it.europeanAqi }
  if (worst != null) {
    val aqiSeries = remember(forecast, zone) {
      buildRegularChartSeries(
        samples = forecast.map { it.timestampMillis to it.europeanAqi.toDouble() },
        maxGapMillis = 3 * 3_600_000L,
        zone = zone,
        maxSlots = 48,
      )
    }
    if (aqiSeries != null) {
      HourChart(
        regular = aqiSeries,
        series = FluidChartSeries(label = stringResource(R.string.aq_index_title), color = White),
        height = 124.dp,
        valueText = { "${it.roundToInt()}" },
        deltaText = { from, to -> formatSignedNumber(to - from, 0, "") },
        rangeHighlight = FluidChartRangeHighlight.Band,
        contentDescription = stringResource(R.string.aq_forecast),
        // Almeno la prima fascia.
        axis = 0f..20f,
        // Ogni ora col colore della sua fascia, lo stesso del quadrante.
        colorOf = { at ->
          val worse = aqiSeries.values[at - 1]?.let { before -> aqiSeries.values[at]?.let { maxOf(before, it) } }
          worse?.let { WeatherColors.aqi(AqiBand.of(it.roundToInt())) }
        },
      )
    }
    StatRow(stringResource(R.string.aq_worst_ahead), "${worst.europeanAqi} · ${stringResource(AqiBand.of(worst.europeanAqi).labelRes())}", TimeFormats.day(worst.timestampMillis, zone) + " " + TimeFormats.time(worst.timestampMillis, zone))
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

/** Le quattro colonne: nome, concentrazione, sotto-indice, banda. Larghe quanto il testo che portano. */
@Composable
private fun PollutantRow(modifier: Modifier = Modifier, cell: @Composable (index: Int) -> Unit) {
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.weight(1f)) { cell(0) }
    listOf(64.dp, 84.dp, 88.dp).forEachIndexed { index, width -> Box(Modifier.width(width * LocalDensity.current.fontScale)) { cell(index + 1) } }
  }
}

/** Col testo normale; cresce con lui. */
private val PollutantTableWidth = 300.dp
