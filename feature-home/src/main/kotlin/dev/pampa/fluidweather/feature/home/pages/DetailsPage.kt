package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.strings.TimeFormats
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.BesideOrUnder
import dev.pampa.fluidweather.core.ui.PageCharts
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.providerMessageRes
import kotlin.math.roundToInt
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.spokenMoment
import dev.pampa.fluidweather.strings.uvLabelRes
import dev.pampa.fluidweather.strings.visibilityLabelRes
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.compassPoint
import androidx.compose.ui.platform.LocalContext
import java.time.ZoneId

/**
 * Ogni misura del widget Dettagli, estesa: il valore adesso, la sua curva nelle prossime 24
 * ore, e la spiegazione di cosa significa. In fondo, il confronto fra la pressione al mare
 * dei provider e quella del barometro del telefono: lo scarto e' l'indizio del bias del
 * dispositivo che la taratura stima per bene.
 */
@Composable
fun DetailsPage(state: HomeUiState, evaluatedAtMillis: Long = System.currentTimeMillis()) {
  val now = evaluatedAtMillis
  val units = rememberUnitFormatter()
  val context = LocalContext.current
  val current = state.fusedHours.nearestHour(now)?.first
  if (current == null) {
    PageNote(stringResource(state.providerMessageRes))
    return
  }
  val zone = state.placeZone
  val sampleLabel = stringResource(R.string.accessibility_model_sample,
    spokenMoment(context.resources, current.timestampMillis, zone,
      androidx.compose.ui.platform.LocalConfiguration.current.locales[0], now))
  PageNote(stringResource(R.string.quality_forecast_valid,
    TimeFormats.dayTime(current.timestampMillis, zone)))
  val next24 = detailForecastWindow(state.fusedHours, now)
  /** Le prossime 24 ore di una misura, nell'unita' di chi guarda; vuote se non bastano per una curva. */
  fun curve(variable: String, convert: (Double) -> Double = { it }) =
    curveSamples(next24, variable).map { (at, value) -> at to convert(value) }.takeIf { it.size >= 2 }.orEmpty()
  fun value(variable: String): Double? = current.values[variable]?.value?.takeIf { it.isFinite() }
  // Raffica massima e UV medio sono dell'ora intera: vale quella in corso, non l'istante piu' vicino.
  val ongoing = state.fusedHours.hourContaining(now)
  fun hourValue(variable: String): Double? = ongoing?.values?.get(variable)?.value?.takeIf { it.isFinite() }

  // ------------------------------------------------------------------------------- vento
  PageSection(stringResource(R.string.common_wind))
  val wind = value(FusionVariables.WIND_SPEED)
  val gust = hourValue(FusionVariables.WIND_GUST)
  val direction = current.windDirectionDeg
  BesideOrUnder(gap = if (direction != null) 16.dp else 0.dp, leading = {
    if (direction != null) {
      PageCharts.Compass(
        directionFromDeg = direction,
        ringColor = White,
        arrowColor = WeatherColors.Wind,
        modifier = Modifier.size(84.dp),
      )
    } else {
      Spacer(Modifier)
    }
  }) {
    Column {
      BigStat(
        wind?.let { units.windValue(it) } ?: "—",
        units.windSymbol(),
        direction?.let { stringResource(R.string.details_wind_from, compassPoint(context.resources, it), it.toInt()) } ?: stringResource(R.string.details_no_direction),
      )
      if (gust != null) StatRow(stringResource(R.string.details_gusts), units.wind(gust))
    }
  }
  val windUnit = units.units.wind
  val winds = curve(FusionVariables.WIND_SPEED) { UnitMath.wind(it, windUnit) }
  if (winds.isNotEmpty()) {
    Spacer(Modifier.height(6.dp))
    // Fino a 20 km/h almeno: una brezza non deve sembrare una burrasca.
    TimeCurve(winds, stringResource(R.string.common_wind), WeatherColors.Wind, zone, axis = 0f..UnitMath.wind(20.0, windUnit).toFloat(),
      unit = units.windSymbol(), decimals = UnitMath.windDecimals(windUnit, 0))
  }

  // ------------------------------------------------------------------- umidita' e rugiada
  PageSection(stringResource(R.string.details_humidity_title))
  val humidity = value(FusionVariables.HUMIDITY)
  val dewPoint = value(FusionVariables.DEW_POINT)
  val temperature = value(FusionVariables.TEMPERATURE)
  val apparent = if (temperature != null && humidity != null && wind != null) {
    ApparentTemperature.celsius(temperature, humidity, wind)
  } else {
    null
  }
  StatGrid(
    listOf(
      stringResource(R.string.details_rh) to (humidity?.let { "${it.toInt()}%" } ?: "—"),
      stringResource(R.string.details_dew_point) to (dewPoint?.let { units.degrees(it) } ?: "—"),
      stringResource(R.string.common_feels_like) to (apparent?.let { units.degrees(it) } ?: "—"),
      stringResource(R.string.common_temperature) to (value(FusionVariables.TEMPERATURE)?.let { units.degrees(it) } ?: "—"),
    ),
  )
  if (dewPoint != null) {
    Spacer(Modifier.height(6.dp))
    PageNote(
      when {
        dewPoint < 10 -> stringResource(R.string.details_dew_dry)
        dewPoint < 16 -> stringResource(R.string.details_dew_comfortable)
        dewPoint < 21 -> stringResource(R.string.details_dew_humid)
        else -> stringResource(R.string.details_dew_muggy)
      },
    )
  }
  val humidities = curve(FusionVariables.HUMIDITY)
  if (humidities.isNotEmpty()) TimeCurve(humidities, stringResource(R.string.common_humidity), WeatherColors.Humidity, zone, axis = 0f..100f, sign = "%")

  // ------------------------------------------------------------------------------- UV
  PageSection(stringResource(R.string.details_uv))
  val uv = hourValue(FusionVariables.UV_INDEX)?.takeIf { it >= 0.0 }
  if (uv != null) {
    val uvStatus = uvLabel(uv)
    FluidGauge(
      value = uv.toFloat(),
      range = 0f..11f,
      style = FluidGaugeStyle.Capacity,
      label = "${stringResource(R.string.details_uv)} · $uvStatus",
      valueText = { "${it.roundToInt()}" },
      minLabel = "0",
      maxLabel = "11+",
      thresholds = listOf(
        FluidGaugeThreshold(3f, color = WeatherColors.uv(3.0)),
        FluidGaugeThreshold(6f, color = WeatherColors.uv(6.0)),
        FluidGaugeThreshold(8f, color = WeatherColors.uv(8.0)),
        FluidGaugeThreshold(11f, color = WeatherColors.uv(11.0)),
      ),
      color = WeatherColors.uv(0.0),
    )
    ThresholdNames(
      listOf(3 to R.string.uv_threshold_moderate, 6 to R.string.uv_threshold_high, 8 to R.string.uv_threshold_very_high, 11 to R.string.uv_threshold_extreme)
        .map { (from, name) -> Triple(from, stringResource(name), WeatherColors.uv(from.toDouble())) },
    )
    Spacer(Modifier.height(6.dp))
  } else {
    StatRow(stringResource(R.string.quality_hourly_value), "—", null)
  }
  val uvPeak = remainingUvPeak(next24, now, zone)
  if (uvPeak != null) {
    StatRow(stringResource(R.string.quality_uv_available_peak), fmt0(uvPeak.second), stringResource(R.string.quality_uv_from_now, TimeFormats.time(uvPeak.first, zone), uvLabel(uvPeak.second)))
  }
  val uvSamples = supportedUvSamples(next24)
  if (uvSamples.size >= 2) TimeCurve(uvSamples, stringResource(R.string.details_uv), WeatherColors.Sun, zone, axis = 0f..10f)

  // ------------------------------------------------------------------------ visibilita'
  PageSection(stringResource(R.string.common_visibility))
  val visibility = value(FusionVariables.VISIBILITY)
  StatRow(
    stringResource(R.string.quality_hourly_value),
    visibility?.let { units.visibilityMeters(it, 1) } ?: "—",
    visibility?.let { visibilityLabel(it) },
  )
  val visibilities = curve(FusionVariables.VISIBILITY) { UnitMath.distance(it / 1000, units.units.distance) }
  if (visibilities.isNotEmpty()) {
    TimeCurve(visibilities, stringResource(R.string.common_visibility), WeatherColors.Fog, zone, axis = 0f..UnitMath.distance(10.0, units.units.distance).toFloat(),
      unit = units.distanceSymbol(), decimals = 1)
  }

  // ---------------------------------------------------------- pressione: provider vs barometro
  PageSection(stringResource(R.string.details_pressure_title))
  val fusedMsl = value(FusionVariables.PRESSURE_MSL)
  val local = state.cleaning?.latest?.levelHpa.takeIf { state.barometerApplies }
  StatRow(stringResource(R.string.details_pressure_fused), fusedMsl?.let { units.pressure(it, 1) } ?: "—")
  StatRow(stringResource(R.string.details_pressure_local), local?.let { units.pressure(it, 1) } ?: "—")
  if (fusedMsl != null && local != null) {
    StatRow(stringResource(R.string.details_pressure_gap), units.pressureDelta(local - fusedMsl), stringResource(R.string.details_gap_hint))
  }
  if (local != null) state.cleaning?.let { AltitudeNote(it) }
  val pressures = curveSamples(next24, FusionVariables.PRESSURE_MSL)
  if (pressures.size >= 2) PressureCurve(pressures, zone)
  PageDisclosure {
    PageNote(sampleLabel)
    PageNote(stringResource(R.string.quality_forecast_sources, state.providersResponding))
    val sources = current.values.values.flatMap { it.contributions }.map { it.providerId }.distinct()
    if (sources.isNotEmpty()) PageNote(sources.joinToString(" · "))
    PageNote(stringResource(R.string.quality_downloaded,
      state.dataAtMillis?.let { TimeFormats.dayTime(it, ZoneId.systemDefault()) }
        ?: stringResource(R.string.quality_time_unknown)))
    PageSection(stringResource(R.string.common_wind))
    PageNote(stringResource(R.string.details_wind_note))
    PageSection(stringResource(R.string.details_humidity_title))
    PageNote(stringResource(R.string.details_dew_explain).trim())
    if (apparent != null) PageNote(stringResource(R.string.details_feels_note))
    PageSection(stringResource(R.string.details_uv))
    PageNote(stringResource(R.string.details_uv_scale))
    PageSection(stringResource(R.string.details_pressure_title))
    PageNote(stringResource(R.string.details_bias_note))
  }
}

@Composable
private fun uvLabel(uv: Double): String = stringResource(uvLabelRes(uv))

@Composable
private fun visibilityLabel(meters: Double): String = stringResource(visibilityLabelRes(meters))
