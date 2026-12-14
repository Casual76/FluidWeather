package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidNumericText
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.MoonPhase
import dev.pampa.fluidweather.core.model.ReadinessStage
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.AnimatedTwilightIcon
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.icons.Dehaze
import dev.pampa.fluidweather.core.ui.icons.Navigation
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.ui.stageText
import dev.pampa.fluidweather.feature.home.pages.celestialZone
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.compassPoint
import dev.pampa.fluidweather.strings.featureLabelRes
import dev.pampa.fluidweather.strings.labelRes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val SubTileShape = ContinuousCornerShape(12.dp)

/**
 * Il contenuto delle tessere della Home: strumenti meteo personalizzati con icone animate
 * multi-livello ([AnimatedWeatherIcon]), indicatori semantici e tipografia tabulare.
 */
@Composable
internal fun WidgetTileContent(widget: HomeWidget, state: HomeUiState) {
  when (widget) {
    HomeWidget.NOWCAST -> NowcastTile(state)
    HomeWidget.HOURLY -> HourlyTile(state)
    HomeWidget.DAILY -> DailyTile(state)
    HomeWidget.PRECIPITATION -> PrecipitationTile(state)
    HomeWidget.PRESSURE -> PressureTile(state)
    HomeWidget.AIR_QUALITY -> AirQualityTile(state)
    HomeWidget.SUN -> SunTile(state)
    HomeWidget.MOON -> MoonTile(state)
    HomeWidget.DETAILS -> DetailsTile(state)
  }
}

// ------------------------------------------------------------------------------------ nowcast

@Composable
private fun NowcastTile(state: HomeUiState) {
  val verdict = state.verdict
  if (verdict == null) {
    val readiness = state.readiness
    if (readiness == null) {
      EmptyTileBody(stringResource(R.string.tile_nowcast_waiting))
      return
    }
    // La barra unica chiesta sul telefono: raffica iniziale, poi le ore di storia.
    Spacer(Modifier.height(6.dp))
    Text(readiness.stageText(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    Spacer(Modifier.height(8.dp))
    FluidProgressBar(progress = { readiness.overallFraction })
    Spacer(Modifier.height(6.dp))
    Text(
      text = when {
        readiness.calibrationRunning -> stringResource(R.string.tile_calibration_running)
        // Il contatore fermo con una ragione e una via d'uscita: la pagina ha i tasti.
        readiness.stage == ReadinessStage.BLOCKED -> stringResource(R.string.tile_blocked_hint)
        else -> stringResource(R.string.tile_history_needed, readiness.requiredHours.toInt())
      },
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
    )
    return
  }
  val levelAccent = when (verdict.level) {
    AlertLevel.QUIETE -> WeatherColors.Positive
    AlertLevel.SORVEGLIANZA -> WeatherColors.Warning
    AlertLevel.ALLERTA -> WeatherColors.Danger
  }
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(7.dp),
    modifier = Modifier
      .clip(FluidCapsuleShape)
      .background(levelAccent.copy(alpha = 0.16f))
      .padding(horizontal = 10.dp, vertical = 4.dp),
  ) {
    Box(Modifier.size(7.dp).clip(FluidCapsuleShape).background(levelAccent))
    Text(
      text = stringResource(when (verdict.level) {
        AlertLevel.QUIETE -> R.string.tile_level_quiet
        AlertLevel.SORVEGLIANZA -> R.string.tile_level_watch
        AlertLevel.ALLERTA -> R.string.tile_level_alert
      }),
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
  Spacer(Modifier.height(10.dp))
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    verdict.windows.forEach { window ->
      val pct = (window.probability * 100).toInt().coerceIn(0, 100)
      val barAccent = when {
        window.probability >= 0.65 -> WeatherColors.Danger
        window.probability >= 0.35 -> WeatherColors.Warning
        else -> WeatherColors.RainLight
      }
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .weight(1f)
          .clip(SubTileShape)
          .background(Color.White.copy(alpha = 0.07f))
          .padding(horizontal = 8.dp, vertical = 9.dp),
      ) {
        Text(
          text = window.window,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
          maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        FluidNumericText(
          text = "$pct%",
          value = pct.toDouble(),
          style = MaterialTheme.typography.titleLarge.copy(
            fontWeight = FontWeight.SemiBold,
            fontFeatureSettings = "tnum",
          ),
          color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(4.dp))
        Box(
          Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(FluidCapsuleShape)
            .background(Color.White.copy(alpha = 0.12f)),
        ) {
          val fillFraction = window.probability.toFloat().coerceIn(0.06f, 1f)
          Box(
            Modifier
              .fillMaxWidth(fillFraction)
              .height(4.dp)
              .clip(FluidCapsuleShape)
              .background(barAccent),
          )
        }
        Spacer(Modifier.height(4.dp))
        Text(
          text = "${(window.probabilityLow * 100).toInt()}–${(window.probabilityHigh * 100).toInt()}%",
          style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
          maxLines = 1,
        )
      }
    }
  }
  val topFactor = verdict.windows.firstOrNull { it.window == "1-3h" }?.topFactors?.firstOrNull()
  if (topFactor != null) {
    Spacer(Modifier.height(8.dp))
    Text(
      text = stringResource(R.string.tile_top_factor, stringResource(featureLabelRes(topFactor.name))),
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
    )
  }
}

// ------------------------------------------------------------------------------------- orario

/** Larghezza base di una colonna oraria: ora, icona animata, gradi e pioggia respirano in 58 dp. */
private val HourColumnWidth = 58.dp

/** Quanto la curva della temperatura puo' salire e scendere fra il minimo e il massimo. */
private val HourCurveHeight = 34.dp

/** L'altezza della riga dei gradi che cavalcano la curva: il centro del testo e' sulla linea. */
private val HourTempTextHeight = 22.dp

/**
 * La striscia oraria: UNO scorrimento solo, con la curva della temperatura dentro — i gradi
 * di ogni ora sono appoggiati sulla curva e l'ora corrente e' evidenziata da una capsula morbida.
 */
@Composable
private fun HourlyTile(state: HomeUiState) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val hourStamp by produceState(
    initialValue = System.currentTimeMillis() / 1_800_000L,
    state.fusedHours,
    lifecycle,
  ) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        val now = System.currentTimeMillis()
        value = now / 1_800_000L
        val nextHalfHourMs = 1_800_000L - (now % 1_800_000L) + 1_000L
        delay(nextHalfHourMs.coerceAtLeast(1_000L))
      }
    }
  }
  val hours = remember(state.fusedHours, hourStamp) {
    val now = hourStamp * 1_800_000L
    state.fusedHours
      .filter {
        it.timestampMillis >= now - 30 * 60_000L && it.values[FusionVariables.TEMPERATURE] != null
      }
      .take(24)
  }
  if (hours.isEmpty()) {
    EmptyTileBody(stringResource(R.string.common_waiting_providers))
    return
  }
  val zone = celestialZone(state)
  val units = rememberUnitFormatter()
  val temps = remember(hours) { hours.map { it.values.getValue(FusionVariables.TEMPERATURE).value } }
  val min = temps.min()
  val max = temps.max()
  val span = (max - min).takeIf { it > 1e-9 } ?: 1.0
  val sunrise = state.sunTimesToday?.sunriseMillis
  val sunset = state.sunTimesToday?.sunsetMillis
  val onSurface = MaterialTheme.colorScheme.onSurface
  val textShadow = remember { Shadow(color = Color.Black.copy(alpha = 0.55f), blurRadius = 6f) }
  // Scala fino a 2.0x cosi' gli orari 12h (es. "12 AM") non vanno mai su due righe al 200%.
  val density = LocalDensity.current
  val tempTextHeight = with(density) { MaterialTheme.typography.titleSmall.lineHeight.toDp() }.coerceAtLeast(HourTempTextHeight)
  val hourColumnWidth = HourColumnWidth * density.fontScale.coerceIn(1f, 2f)
  val insetPx = with(density) { tempTextHeight.toPx() / 2f }

  Box(Modifier.horizontalScroll(rememberScrollState())) {
    // Evidenziazione morbida sulla prima colonna ("adesso")
    Box(
      Modifier
        .width(hourColumnWidth)
        .matchParentSize()
        .padding(horizontal = 3.dp)
        .clip(SubTileShape)
        .background(Color.White.copy(alpha = 0.09f)),
    )
    Column {
      // Riga 1: l'ora e l'icona animata (alba e tramonto mostrano l'icona dedicata del crepuscolo).
      Row(Modifier.padding(top = 4.dp)) {
        hours.forEachIndexed { index, hour ->
          Column(Modifier.width(hourColumnWidth), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = TimeFormats.hour(hour.timestampMillis, zone),
              style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                fontFeatureSettings = "tnum",
              ),
              color = onSurface.copy(alpha = if (index == 0) 0.95f else 0.65f),
              maxLines = 1,
              softWrap = false,
            )
            Spacer(Modifier.height(5.dp))
            val isSunEdge = listOfNotNull(sunrise, sunset)
              .any { abs(it - hour.timestampMillis) < 30 * 60_000L }
            if (isSunEdge) {
              AnimatedTwilightIcon(size = 24.dp)
            } else {
              WeatherKindIcon(
                kind = hour.kind,
                size = 24.dp,
                night = isNightAt(hour.timestampMillis, state.latitude, state.longitude, zone),
              )
            }
          }
        }
      }
      Spacer(Modifier.height(5.dp))

      // Riga 2: la curva monotona Fritsch-Carlson con alone luminoso e punto di adesso.
      Box(
        Modifier
          .width(hourColumnWidth * hours.size)
          .height(HourCurveHeight + tempTextHeight),
      ) {
        Charts.SmoothLine(
          values = temps,
          color = MaterialTheme.colorScheme.primary,
          strokeWidth = 2.25.dp,
          insetPx = insetPx,
          markerIndex = 0,
          modifier = Modifier
            .matchParentSize()
            .padding(horizontal = hourColumnWidth / 2),
        )
        Row {
          temps.forEachIndexed { index, temperature ->
            val normalized = ((temperature - min) / span).toFloat()
            Column(
              modifier = Modifier
                .width(hourColumnWidth)
                .padding(top = HourCurveHeight * (1f - normalized)),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              Text(
                text = units.degrees(temperature),
                style = MaterialTheme.typography.titleSmall.copy(
                  fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Medium,
                  fontFeatureSettings = "tnum",
                  shadow = textShadow,
                ),
                color = onSurface,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.height(tempTextHeight),
              )
            }
          }
        }
      }

      // Riga 3: la probabilita' di pioggia, solo dove conta.
      Row(Modifier.padding(bottom = 4.dp)) {
        hours.forEach { hour ->
          val pop = hour.values[FusionVariables.PRECIP_PROBABILITY]?.value
          Column(Modifier.width(hourColumnWidth), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = if (pop != null && pop >= 5) "${pop.toInt()}%" else " ",
              style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
              ),
              color = WeatherColors.RainLight,
              maxLines = 1,
              softWrap = false,
            )
          }
        }
      }
    }
  }
}

// --------------------------------------------------------------------------------- giornaliero

/** Il giornaliero della home, precalcolato: raggruppare 246 ore non e' lavoro da composizione. */
private class DailyTileModel(
  val days: List<Triple<java.time.LocalDate, List<Double>, WeatherKind?>>,
  val periodMin: Double,
  val periodMax: Double,
  val today: java.time.LocalDate,
) {
  companion object {
    fun of(hours: List<FusedHour>, zone: ZoneId, nowMillis: Long): DailyTileModel? {
      val byDay = hours
        .groupBy { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() }
        .toSortedMap()
        .entries
        .take(10)
      if (byDay.isEmpty()) return null
      val days = byDay.mapNotNull { (date, list) ->
        val temps = list.mapNotNull { it.values[FusionVariables.TEMPERATURE]?.value }
        if (temps.isEmpty()) {
          null
        } else {
          val kind = list.mapNotNull { it.kind }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
          Triple(date, temps, kind)
        }
      }
      val all = days.flatMap { it.second }
      if (all.isEmpty()) return null
      return DailyTileModel(days, all.min(), all.max(), Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate())
    }
  }
}

@Composable
private fun DailyTile(state: HomeUiState) {
  val zone = celestialZone(state)
  // L'ora al passo dell'ora, non del fotogramma: `System.currentTimeMillis()` in composizione
  // rendeva la chiave sempre diversa, e con lei si rifacevano raggruppamento e ordinamento.
  val hourStamp = remember(state.fusedHours) { System.currentTimeMillis() / 3_600_000L }
  val model = remember(state.fusedHours, zone, hourStamp) {
    DailyTileModel.of(state.fusedHours, zone, hourStamp * 3_600_000L)
  }
  if (model == null) {
    EmptyTileBody(stringResource(R.string.common_waiting_providers))
    return
  }
  val locale = LocalConfiguration.current.locales[0]
  val compact = LocalDensity.current.fontScale <= 1.4f
  val formatter = remember(locale, compact) { DateTimeFormatter.ofPattern(if (compact) "EEE" else "EEEE d MMMM", locale) }
  DailyForecastRows(model.days.map { (date, temps, kind) ->
    val formattedDay = formatter.format(date).replaceFirstChar { it.titlecase(locale) }
    DailyForecastRow(date.toString(),
      if (date == model.today) stringResource(R.string.common_today) + (if (compact) "" else " \u00b7 " + formattedDay) else formattedDay,
      temps.min(), temps.max(), kind, if (date == model.today) state.temperatureC else null)
  }, model.periodMin, model.periodMax, compact = compact)
}

// ------------------------------------------------------------------------------ precipitazioni

@Composable
private fun PrecipitationTile(state: HomeUiState) {
  // This tile is the next-hours forecast; rain-now evidence is already in the home summary.
  dev.pampa.fluidweather.feature.home.pages.PrecipitationForecastSamples(state, compact = true)
}

// ---------------------------------------------------------------------- pressione (compatto)

@Composable
private fun PressureTile(state: HomeUiState) {
  // Fuori casa il sensore non c'entra: la pressione al livello del mare e' una variabile che i
  // provider danno ora per ora, e la si dichiara per quello che e'.
  if (!state.barometerApplies) {
    ProviderPressureBody(state)
    return
  }
  val raw = state.latestRawPressureHpa
  if (raw == null) {
    EmptyTileBody(stringResource(R.string.tile_no_barometer_reading))
    return
  }
  val units = rememberUnitFormatter()
  val trend = state.cleaning?.latest?.trendHpaPerHour
  val trendColor = when {
    trend != null && trend <= -0.5 -> WeatherColors.Warning
    trend != null && trend >= 0.5 -> WeatherColors.Positive
    else -> WeatherColors.RainLight
  }
  Charts.PressureGauge(
    pressureHpa = state.cleaning?.latest?.levelHpa ?: raw,
    accentColor = trendColor,
    modifier = Modifier
      .fillMaxWidth()
      .height(52.dp),
  )
  Spacer(Modifier.height(4.dp))
  FluidNumericText(
    text = units.pressureValue(raw, 1),
    value = raw,
    style = MaterialTheme.typography.headlineMedium.copy(
      fontWeight = FontWeight.Light,
      fontFeatureSettings = "tnum",
    ),
    color = MaterialTheme.colorScheme.onSurface,
  )
  Text(
    text = stringResource(R.string.tile_pressure_raw, units.pressureSymbol()),
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
  )
  if (trend != null) {
    Spacer(Modifier.height(6.dp))
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
      Box(Modifier.size(6.dp).clip(FluidCapsuleShape).background(trendColor))
      Text(
        text = when {
          trend <= -0.5 -> stringResource(R.string.tile_trend_falling, units.pressureRate(trend))
          trend >= 0.5 -> stringResource(R.string.tile_trend_rising, units.pressureRate(trend))
          else -> stringResource(R.string.tile_trend_steady)
        },
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

// ------------------------------------------------------------------- qualita' aria (compatto)

internal fun aqiColor(band: AqiBand): Color = WeatherColors.aqi(band)

@Composable
private fun AirQualityTile(state: HomeUiState) {
  val air = state.airQuality
  if (air == null) {
    EmptyTileBody(stringResource(R.string.tile_air_unavailable))
    return
  }
  val bandColor = aqiColor(air.band)
  Spacer(Modifier.height(4.dp))
  Row(verticalAlignment = Alignment.CenterVertically) {
    FluidGauge(
      value = air.europeanAqi.toFloat(),
      range = 0f..120f,
      style = FluidGaugeStyle.Ring,
      label = stringResource(air.band.labelRes()),
      valueText = { "${it.roundToInt()}" },
      thresholds = listOf(
        FluidGaugeThreshold(21f, color = WeatherColors.aqi(AqiBand.FAIR)),
        FluidGaugeThreshold(41f, color = WeatherColors.aqi(AqiBand.MODERATE)),
        FluidGaugeThreshold(61f, color = WeatherColors.aqi(AqiBand.POOR)),
        FluidGaugeThreshold(81f, color = WeatherColors.aqi(AqiBand.VERY_POOR)),
        FluidGaugeThreshold(101f, color = WeatherColors.aqi(AqiBand.EXTREMELY_POOR)),
      ),
      color = WeatherColors.aqi(AqiBand.GOOD),
      size = 54.dp,
    )
    Spacer(Modifier.width(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = stringResource(air.band.labelRes()),
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = bandColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = "EAQI ${air.europeanAqi}",
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
      )
    }
  }
  val dominant = air.dominantPollutant
  if (dominant != null) {
    Spacer(Modifier.height(10.dp))
    Text(
      text = stringResource(R.string.tile_air_dominant, dominant),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier
        .clip(FluidCapsuleShape)
        .background(Color.White.copy(alpha = 0.08f))
        .padding(horizontal = 10.dp, vertical = 4.dp),
    )
  }
}

// --------------------------------------------------------------------------------------- sole

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SunTile(state: HomeUiState) {
  val times = state.sunTimesToday
  if (times?.sunriseMillis == null || times.sunsetMillis == null) {
    EmptyTileBody(
      if (state.hasLocation) stringResource(R.string.tile_sun_no_crossing) else stringResource(R.string.tile_needs_location),
    )
    return
  }
  val zone = celestialZone(state)
  val now = System.currentTimeMillis()
  val progress = ((now - times.sunriseMillis!!).toFloat() /
    (times.sunsetMillis!! - times.sunriseMillis!!).toFloat()).takeIf { it in 0f..1f }

  val arcDescription = stringResource(
    R.string.a11y_sun_arc,
    TimeFormats.time(times.sunriseMillis!!, zone),
    TimeFormats.time(times.sunsetMillis!!, zone),
  )
  Charts.SunArc(
    dayProgress = progress,
    arcColor = MaterialTheme.colorScheme.onSurface,
    sunColor = WeatherColors.Sun,
    modifier = Modifier
      .fillMaxWidth()
      .height(84.dp)
      .semantics { contentDescription = arcDescription },
  )
  Spacer(Modifier.height(6.dp))
  val length = state.dayLengthTodayMillis
  val delta = if (length != null && state.dayLengthYesterdayMillis != null) {
    (length - state.dayLengthYesterdayMillis!!) / 60_000L
  } else {
    null
  }
  // Adattivo sulle tessere strette o con testo grande (ESITI #5): mai troncamenti di alba/tramonto.
  val compactFooter = LocalDensity.current.fontScale <= 1.25f
  if (compactFooter) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Column {
        Text(stringResource(R.string.sun_rise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(
          TimeFormats.time(times.sunriseMillis!!, zone),
          style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          softWrap = false,
        )
      }
      Column(horizontalAlignment = Alignment.End) {
        Text(stringResource(R.string.sun_set), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(
          TimeFormats.time(times.sunsetMillis!!, zone),
          style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
    if (length != null) {
      Spacer(Modifier.height(4.dp))
      val deltaText = delta?.takeIf { it != 0L }?.let {
        " · " + if (it > 0) stringResource(R.string.sun_delta_plus, it) else stringResource(R.string.sun_delta, it)
      }.orEmpty()
      Text(
        text = stringResource(R.string.sun_length) + " " +
          stringResource(R.string.duration_hm, length / 3_600_000L, (length / 60_000L) % 60) + deltaText,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  } else {
    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(12.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Column {
        Text(stringResource(R.string.sun_rise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(TimeFormats.time(times.sunriseMillis!!, zone), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
      }
      Column {
        Text(stringResource(R.string.sun_set), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Text(TimeFormats.time(times.sunsetMillis!!, zone), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
      }
      if (length != null) {
        Column {
          Text(stringResource(R.string.sun_length), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
          Text(
            text = stringResource(R.string.duration_hm, length / 3_600_000L, (length / 60_000L) % 60),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
          )
        }
      }
    }
  }
}

// --------------------------------------------------------------------------------------- luna

@Composable
internal fun moonPhaseLabel(phase: MoonPhase): String = stringResource(phase.labelRes())

@Composable
private fun MoonTile(state: HomeUiState) {
  val now = System.currentTimeMillis()
  val phase = Moon.phase(now)
  val illumination = Moon.illuminatedFraction(now)
  val waxing = Moon.ageDays(now) < Moon.SYNODIC_MONTH_DAYS / 2
  val nextFull = Moon.nextFullMoonMillis(now)
  val zone = celestialZone(state)

  val moonDescription = stringResource(R.string.a11y_moon, moonPhaseLabel(phase))
  Row(verticalAlignment = Alignment.CenterVertically) {
    Charts.MoonDisc(
      illuminatedFraction = illumination,
      waxing = waxing,
      modifier = Modifier
        .size(68.dp)
        .semantics { contentDescription = moonDescription },
    )
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Text(
        text = moonPhaseLabel(phase),
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      // Barra di illuminazione lunare sottile e luminosa
      Box(
        Modifier
          .fillMaxWidth()
          .height(4.dp)
          .clip(FluidCapsuleShape)
          .background(Color.White.copy(alpha = 0.12f)),
      ) {
        Box(
          Modifier
            .fillMaxWidth(illumination.toFloat().coerceIn(0.05f, 1f))
            .height(4.dp)
            .clip(FluidCapsuleShape)
            .background(
              Brush.horizontalGradient(listOf(WeatherColors.Moon.copy(alpha = 0.7f), Color.White)),
            ),
        )
      }
      Text(
        text = stringResource(R.string.moon_illuminated, (illumination * 100).toInt()),
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
      )
      Text(
        text = stringResource(R.string.moon_full_in, TimeFormats.shortDate(nextFull, zone)),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.60f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

// ----------------------------------------------------------------------------------- dettagli

@Composable
private fun DetailsTile(state: HomeUiState) {
  val now = System.currentTimeMillis()
  val hour = state.fusedHours.nearestHour(now)?.first
  if (hour == null) {
    EmptyTileBody(stringResource(R.string.common_waiting_providers))
    return
  }
  fun value(variable: String): Double? = hour.values[variable]?.value
  val units = rememberUnitFormatter()
  val context = LocalContext.current

  val wind = value(FusionVariables.WIND_SPEED)
  val humidity = value(FusionVariables.HUMIDITY)
  val uv = value(FusionVariables.UV_INDEX)
  val apparent = if (state.temperatureC != null && humidity != null && wind != null) {
    ApparentTemperature.celsius(state.temperatureC, humidity, wind)
  } else {
    null
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      DetailStat(
        label = stringResource(R.string.common_wind),
        value = wind?.let { units.wind(it) },
        modifier = Modifier.weight(1f),
        leading = {
          val direction = hour.windDirectionDeg
          if (direction != null) {
            FluidIcon(
              imageVector = FluidIcons.Navigation,
              // "da NE", non "NE": la freccia punta DOVE VA il vento, il nome cardinale dice
              // DA DOVE VIENE. Senza la preposizione grafica e voce si contraddicono.
              contentDescription = context.getString(R.string.a11y_wind_from, compassPoint(context.resources, direction)),
              tint = WeatherColors.RainLight,
              size = 13.dp,
              // L'icona punta in su; il vento VIENE da direction: la freccia indica dove va.
              modifier = Modifier.rotate((direction + 180).toFloat()),
            )
          }
        },
      )
      DetailStat(
        label = stringResource(R.string.common_humidity),
        value = humidity?.let { "${it.toInt()}%" },
        modifier = Modifier.weight(1f),
        leading = {
          FluidIcon(
            imageVector = FluidIcons.WaterDrop,
            contentDescription = null,
            tint = WeatherColors.Rain,
            size = 13.dp,
          )
        },
      )
      DetailStat(
        label = "UV",
        value = uv?.let { String.format(Locale.ROOT, "%.0f", it) },
        modifier = Modifier.weight(1f),
        leading = {
          if (uv != null) {
            Box(Modifier.size(8.dp).clip(FluidCapsuleShape).background(WeatherColors.uv(uv)))
          }
        },
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      DetailStat(
        label = stringResource(R.string.common_visibility),
        value = value(FusionVariables.VISIBILITY)?.let { units.visibilityMeters(it) },
        modifier = Modifier.weight(1f),
        leading = {
          FluidIcon(
            imageVector = FluidIcons.Dehaze,
            contentDescription = null,
            tint = WeatherColors.Fog,
            size = 13.dp,
          )
        },
      )
      DetailStat(
        label = stringResource(R.string.details_dew_short),
        value = value(FusionVariables.DEW_POINT)?.let { units.degrees(it) },
        modifier = Modifier.weight(1f),
        leading = {
          FluidIcon(
            imageVector = FluidIcons.WaterDrop,
            contentDescription = null,
            tint = WeatherColors.RainLight.copy(alpha = 0.85f),
            size = 13.dp,
          )
        },
      )
      DetailStat(
        label = stringResource(R.string.common_feels_like),
        value = apparent?.let { units.degrees(it) },
        modifier = Modifier.weight(1f),
        leading = {
          FluidIcon(
            imageVector = FluidIcons.Thermostat,
            contentDescription = null,
            tint = WeatherColors.SunSoft,
            size = 13.dp,
          )
        },
      )
    }
  }
}

@Composable
private fun DetailStat(
  label: String,
  value: String?,
  modifier: Modifier = Modifier,
  leading: (@Composable () -> Unit)? = null,
) {
  // Un solo nodo per TalkBack: "Vento, 12 km/h" invece di due frammenti.
  Column(
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = modifier
      .clip(SubTileShape)
      .background(Color.White.copy(alpha = 0.06f))
      .padding(horizontal = 9.dp, vertical = 8.dp)
      .semantics(mergeDescendants = true) {},
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      if (leading != null) leading()
      Text(
        text = label.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    Text(
      text = value ?: "—",
      style = MaterialTheme.typography.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
      ),
      color = MaterialTheme.colorScheme.onSurface,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

// -------------------------------------------------------------------------------------- utili

@Composable
private fun EmptyTileBody(message: String) {
  Spacer(Modifier.height(8.dp))
  Text(
    text = message,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
  )
}

/**
 * Icona meteo personalizzata multi-livello e animata ([AnimatedWeatherIcon]).
 *
 * [night] sceglie la luna con stelle al posto del sole per il sereno e il poco nuvoloso.
 */
@Composable
internal fun WeatherKindIcon(
  kind: WeatherKind?,
  size: Dp,
  night: Boolean = false,
  animated: Boolean = LocalFluidMotionPolicy.current.allowDecorativeMotion,
) {
  AnimatedWeatherIcon(
    kind = kind,
    size = size,
    night = night,
    animated = animated,
    contentDescription = kind?.labelRes()?.let { stringResource(it) },
  )
}

/** La pressione di una localita' lontana: quella fusa dei provider, col quadrante barometrico. */
@Composable
private fun ProviderPressureBody(state: HomeUiState) {
  val nowMillis = remember(state.fusedHours) { System.currentTimeMillis() }
  val hour = remember(state.fusedHours, nowMillis) {
    state.fusedHours.minByOrNull { abs(it.timestampMillis - nowMillis) }
  }
  val pressure = hour?.values?.get(FusionVariables.PRESSURE_MSL)?.value?.takeIf { it.isFinite() }
  if (pressure == null) {
    EmptyTileBody(stringResource(R.string.common_waiting_providers))
    return
  }
  val units = rememberUnitFormatter()
  Charts.PressureGauge(
    pressureHpa = pressure,
    accentColor = WeatherColors.RainLight,
    modifier = Modifier
      .fillMaxWidth()
      .height(52.dp),
  )
  Spacer(Modifier.height(4.dp))
  FluidNumericText(
    text = units.pressureValue(pressure, 1),
    value = pressure,
    style = MaterialTheme.typography.headlineMedium.copy(
      fontWeight = FontWeight.Light,
      fontFeatureSettings = "tnum",
    ),
    color = MaterialTheme.colorScheme.onSurface,
  )
  Text(
    text = stringResource(R.string.tile_pressure_provider, units.pressureSymbol()),
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
  )
  Spacer(Modifier.height(6.dp))
  Text(
    text = stringResource(state.providerPressureNoteRes),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.80f),
    maxLines = 2,
    overflow = TextOverflow.Ellipsis,
  )
}

/**
 * E' notte a quell'ora, li'? Con le coordinate risponde l'effemeride; senza, l'orologio nel fuso
 * della localita' — la stessa regola di ripiego del cielo.
 */
internal fun isNightAt(
  timestampMillis: Long,
  latitude: Double?,
  longitude: Double?,
  zone: ZoneId = ZoneId.systemDefault(),
): Boolean {
  if (latitude != null && longitude != null) {
    return SolarEphemeris.phaseAt(timestampMillis, latitude, longitude) == DayPhase.NIGHT
  }
  val hour = Instant.ofEpochMilli(timestampMillis).atZone(zone).hour
  return hour >= 21 || hour < 6
}
