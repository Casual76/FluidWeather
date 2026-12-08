package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.icons.Bedtime
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.pampa.fluidweather.core.ui.icons.AcUnit
import dev.pampa.fluidweather.core.ui.icons.Dehaze
import dev.pampa.fluidweather.core.ui.icons.Grain
import dev.pampa.fluidweather.core.ui.icons.Help
import dev.pampa.fluidweather.core.ui.icons.Navigation
import dev.pampa.fluidweather.core.ui.icons.NightsStay
import dev.pampa.fluidweather.core.ui.icons.PartlyCloudyDay
import dev.pampa.fluidweather.core.ui.icons.Thunderstorm
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.icons.WbTwilight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.MoonPhase
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeThreshold
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.pampa.fluidweather.core.ui.HomeWidget
import kotlin.math.roundToInt
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.ui.stageText
import dev.pampa.fluidweather.core.model.ReadinessStage
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.compassPoint
import dev.pampa.fluidweather.strings.featureLabelRes
import dev.pampa.fluidweather.strings.labelRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

/**
 * Il contenuto vero di ogni tessera. Icone: set Material come segnaposto DICHIARATO — le
 * Meteocons piene e colorate scelte dall'utente arrivano con la loro importazione dedicata.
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
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
    )
    return
  }
  // La sintesi condivisa sopra descrive la pioggia. Qui resta il verdetto barometrico,
  // senza ripubblicare una vecchia osservazione come condizione corrente.
  Text(
    text = stringResource(when (verdict.level) {
      AlertLevel.QUIETE -> R.string.tile_level_quiet
      AlertLevel.SORVEGLIANZA -> R.string.tile_level_watch
      AlertLevel.ALLERTA -> R.string.tile_level_alert
    }),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurface,
  )
  Spacer(Modifier.height(10.dp))
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    verdict.windows.forEach { window ->
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.weight(1f),
      ) {
        Text(
          text = window.window,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        )
        Text(
          text = "${(window.probability * 100).toInt()}%",
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
          text = "${(window.probabilityLow * 100).toInt()}-${(window.probabilityHigh * 100).toInt()}",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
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
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
    )
  }
}

// ------------------------------------------------------------------------------------- orario

/** Larghezza di una colonna della striscia: ora, icona, gradi e pioggia stanno in 54 dp. */
private val HourColumnWidth = 54.dp

/** Quanto la curva della temperatura puo' salire e scendere fra il minimo e il massimo. */
private val HourCurveHeight = 34.dp

/** L'altezza della riga dei gradi che cavalcano la curva: il centro del testo e' sulla linea. */
private val HourTempTextHeight = 22.dp

/**
 * La striscia oraria: UNO scorrimento solo, con la curva della temperatura dentro — i gradi
 * di ogni ora sono appoggiati sulla curva, cosi' la curva dice da sola cos'e' e scorre con le
 * ore. La prima versione la disegnava fissa sotto la striscia, e sul telefono non si capiva
 * cosa fosse ne' perche' non si muovesse (2026-09-02).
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
  val zone = ZoneId.systemDefault()
  val units = rememberUnitFormatter()
  val temps = remember(hours) { hours.map { it.values.getValue(FusionVariables.TEMPERATURE).value } }
  val min = temps.min()
  val max = temps.max()
  val span = (max - min).takeIf { it > 1e-9 } ?: 1.0
  val sunrise = state.sunTimesToday?.sunriseMillis
  val sunset = state.sunTimesToday?.sunsetMillis
  val onSurface = MaterialTheme.colorScheme.onSurface
  val textShadow = remember { Shadow(color = Color.Black.copy(alpha = 0.55f), blurRadius = 6f) }
  // Con la scala del testo di sistema i gradi crescono: la riga e le colonne crescono con loro.
  val density = LocalDensity.current
  val tempTextHeight = with(density) { MaterialTheme.typography.titleSmall.lineHeight.toDp() }.coerceAtLeast(HourTempTextHeight)
  val hourColumnWidth = HourColumnWidth * density.fontScale.coerceIn(1f, 1.6f)
  val insetPx = with(density) { tempTextHeight.toPx() / 2f }

  Column(Modifier.horizontalScroll(rememberScrollState())) {
    // Riga 1: l'ora e l'icona (alba e tramonto prendono il posto dell'icona nella loro ora).
    Row {
      hours.forEach { hour ->
        Column(Modifier.width(hourColumnWidth), horizontalAlignment = Alignment.CenterHorizontally) {
          Text(
            text = TimeFormats.hour(hour.timestampMillis, zone),
            style = MaterialTheme.typography.labelSmall,
            color = onSurface.copy(alpha = 0.6f),
          )
          Spacer(Modifier.height(4.dp))
          val isSunEdge = listOfNotNull(sunrise, sunset)
            .any { abs(it - hour.timestampMillis) < 30 * 60_000L }
          if (isSunEdge) {
            Icon(
              imageVector = FluidIcons.WbTwilight,
              contentDescription = null,
              tint = WeatherColors.Twilight,
              modifier = Modifier.size(20.dp),
            )
          } else {
            WeatherKindIcon(hour.kind, size = 20.dp, night = isNightAt(hour.timestampMillis, state.latitude, state.longitude))
          }
        }
      }
    }
    Spacer(Modifier.height(4.dp))

    // Riga 2: la curva monotona Fritsch-Carlson in `drawWithCache`, con i gradi sopra.
    Box(
      Modifier
        .width(hourColumnWidth * hours.size)
        .height(HourCurveHeight + tempTextHeight),
    ) {
      Charts.SmoothLine(
        values = temps,
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = 2.dp,
        insetPx = insetPx,
        modifier = Modifier
          .matchParentSize()
          .padding(horizontal = hourColumnWidth / 2),
      )
      Row {
        temps.forEach { temperature ->
          val normalized = ((temperature - min) / span).toFloat()
          Column(
            modifier = Modifier
              .width(hourColumnWidth)
              .padding(top = HourCurveHeight * (1f - normalized)),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Text(
              text = units.degrees(temperature),
              style = MaterialTheme.typography.titleSmall.copy(shadow = textShadow),
              color = onSurface,
              modifier = Modifier.height(tempTextHeight),
            )
          }
        }
      }
    }

    // Riga 3: la probabilita' di pioggia, solo dove conta.
    Row {
      hours.forEach { hour ->
        val pop = hour.values[FusionVariables.PRECIP_PROBABILITY]?.value
        Column(Modifier.width(hourColumnWidth), horizontalAlignment = Alignment.CenterHorizontally) {
          Text(
            text = if (pop != null && pop >= 5) "${pop.toInt()}%" else " ",
            style = MaterialTheme.typography.labelSmall,
            color = WeatherColors.RainLight,
          )
        }
      }
    }
  }
}

// --------------------------------------------------------------------------------- giornaliero

/** Il giornaliero della home, precalcolato: raggruppare 246 ore non e' lavoro da composizione. */
private class DailyTileModel(
  val days: List<Triple<java.time.LocalDate, List<Double>, dev.pampa.fluidweather.core.model.WeatherKind?>>,
  val periodMin: Double,
  val periodMax: Double,
  val today: java.time.LocalDate,
) {
  companion object {
    fun of(hours: List<dev.pampa.fluidweather.core.model.FusedHour>, zone: ZoneId, nowMillis: Long): DailyTileModel? {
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
  val zone = remember { ZoneId.systemDefault() }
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
  val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
  val compact = androidx.compose.ui.platform.LocalDensity.current.fontScale <= 1.4f
  val formatter = remember(locale, compact) { DateTimeFormatter.ofPattern(if (compact) "EEE" else "EEEE d MMMM", locale) }
  DailyForecastRows(model.days.map { (date, temps, kind) ->
    DailyForecastRow(date.toString(),
      if (date == model.today) stringResource(R.string.common_today) + (if (compact) "" else " \u00b7 " + formatter.format(date)) else formatter.format(date),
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
  Spacer(Modifier.height(6.dp))
  Text(
    text = units.pressureValue(raw, 1),
    style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Light),
    color = MaterialTheme.colorScheme.onSurface,
  )
  Text(
    text = stringResource(R.string.tile_pressure_raw, units.pressureSymbol()),
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
  )
  val trend = state.cleaning?.latest?.trendHpaPerHour
  if (trend != null) {
    Spacer(Modifier.height(8.dp))
    Text(
      text = when {
        trend <= -0.5 -> stringResource(R.string.tile_trend_falling, units.pressureRate(trend))
        trend >= 0.5 -> stringResource(R.string.tile_trend_rising, units.pressureRate(trend))
        else -> stringResource(R.string.tile_trend_steady)
      },
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
    )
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
  Spacer(Modifier.height(6.dp))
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
      size = 46.dp,
    )
    Spacer(Modifier.width(10.dp))
    Column {
      Text(
        text = stringResource(air.band.labelRes()),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = "EAQI ${air.europeanAqi}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
      )
    }
  }
  val dominant = air.dominantPollutant
  if (dominant != null) {
    Spacer(Modifier.height(8.dp))
    Text(
      text = stringResource(R.string.tile_air_dominant, dominant),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    )
  }
}

// --------------------------------------------------------------------------------------- sole

@Composable
private fun SunTile(state: HomeUiState) {
  val times = state.sunTimesToday
  if (times?.sunriseMillis == null || times.sunsetMillis == null) {
    EmptyTileBody(
      if (state.hasLocation) stringResource(R.string.tile_sun_no_crossing) else stringResource(R.string.tile_needs_location),
    )
    return
  }
  val zone = ZoneId.systemDefault()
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
      .height(88.dp)
      .semantics { contentDescription = arcDescription },
  )
  Spacer(Modifier.height(6.dp))
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
    Column {
      Text(stringResource(R.string.sun_rise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
      Text(
        TimeFormats.time(times.sunriseMillis!!, zone),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      val length = state.dayLengthTodayMillis
      val delta = if (length != null && state.dayLengthYesterdayMillis != null) {
        (length - state.dayLengthYesterdayMillis!!) / 60_000L
      } else {
        null
      }
      Text(stringResource(R.string.sun_length), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
      Text(
        text = length?.let { stringResource(R.string.duration_hm, it / 3_600_000L, (it / 60_000L) % 60) } ?: "—",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      if (delta != null && delta != 0L) {
        Text(
          text = if (delta > 0) stringResource(R.string.sun_delta_plus, delta) else stringResource(R.string.sun_delta, delta),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
        )
      }
    }
    Column(horizontalAlignment = Alignment.End) {
      Text(stringResource(R.string.sun_set), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
      Text(
        TimeFormats.time(times.sunsetMillis!!, zone),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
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
  val zone = ZoneId.systemDefault()

  val moonDescription = stringResource(R.string.a11y_moon, moonPhaseLabel(phase))
  Row(verticalAlignment = Alignment.CenterVertically) {
    Charts.MoonDisc(
      illuminatedFraction = illumination,
      waxing = waxing,
      modifier = Modifier
        .size(64.dp)
        .semantics { contentDescription = moonDescription },
    )
    Spacer(Modifier.width(14.dp))
    Column {
      Text(
        text = moonPhaseLabel(phase),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = stringResource(R.string.moon_illuminated, (illumination * 100).toInt()),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
      )
      Text(
        text = stringResource(R.string.moon_full_in, TimeFormats.shortDate(nextFull, zone)),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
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
  val apparent = if (state.temperatureC != null && humidity != null && wind != null) {
    ApparentTemperature.celsius(state.temperatureC, humidity, wind)
  } else {
    null
  }

  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Row {
      DetailStat(stringResource(R.string.common_wind), wind?.let { units.wind(it) }, Modifier.weight(1f)) {
        val direction = hour.windDirectionDeg
        if (direction != null) {
          Icon(
            imageVector = FluidIcons.Navigation,
            // "da NE", non "NE": la freccia punta DOVE VA il vento, il nome cardinale dice
            // DA DOVE VIENE. Senza la preposizione grafica e voce si contraddicono.
            contentDescription = context.getString(R.string.a11y_wind_from, compassPoint(context.resources, direction)),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            // L'icona punta in su; il vento VIENE da direction: la freccia indica dove va.
            modifier = Modifier
              .size(14.dp)
              .rotate((direction + 180).toFloat()),
          )
        }
      }
      DetailStat(stringResource(R.string.common_humidity), humidity?.let { "${it.toInt()}%" }, Modifier.weight(1f))
      DetailStat("UV", value(FusionVariables.UV_INDEX)?.let { String.format(Locale.ROOT, "%.0f", it) }, Modifier.weight(1f))
    }
    Row {
      DetailStat(
        stringResource(R.string.common_visibility),
        value(FusionVariables.VISIBILITY)?.let { units.visibilityMeters(it) },
        Modifier.weight(1f),
      )
      DetailStat(stringResource(R.string.details_dew_short), value(FusionVariables.DEW_POINT)?.let { units.degrees(it) }, Modifier.weight(1f))
      DetailStat(stringResource(R.string.common_feels_like), apparent?.let { units.degrees(it) }, Modifier.weight(1f))
    }
  }
}

@Composable
private fun DetailStat(
  label: String,
  value: String?,
  modifier: Modifier = Modifier,
  trailing: (@Composable () -> Unit)? = null,
) {
  // Un solo nodo per TalkBack: "Vento, 12 km/h" invece di due frammenti.
  Column(modifier.semantics(mergeDescendants = true) {}) {
    Text(
      text = label.uppercase(),
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = value ?: "—",
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      if (trailing != null) {
        Spacer(Modifier.width(4.dp))
        trailing()
      }
    }
  }
}

// -------------------------------------------------------------------------------------- utili

@Composable
private fun EmptyTileBody(message: String) {
  Spacer(Modifier.height(8.dp))
  Text(
    text = message,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
  )
}

/**
 * Segnaposto Material dichiarato: le Meteocons colorate arrivano con la loro importazione.
 *
 * [night] sceglie la luna al posto del sole per il sereno e il poco nuvoloso: le righe orarie di
 * notte disegnavano un sole coi raggi alle due di mattina, lo stesso difetto che aveva il widget.
 */
@Composable
internal fun WeatherKindIcon(kind: WeatherKind?, size: androidx.compose.ui.unit.Dp, night: Boolean = false) {
  val (icon, tint) = kindIconAndTint(kind, night)
  Icon(
    imageVector = icon,
    contentDescription = kind?.labelRes()?.let { stringResource(it) },
    tint = tint,
    modifier = Modifier.size(size),
  )
}

private fun kindIconAndTint(kind: WeatherKind?, night: Boolean = false): Pair<ImageVector, Color> = when (kind) {
  WeatherKind.CLEAR -> if (night) FluidIcons.Bedtime to WeatherColors.Moon else FluidIcons.WbSunny to WeatherColors.Sun
  WeatherKind.MOSTLY_CLEAR -> if (night) FluidIcons.Bedtime to WeatherColors.Moon else FluidIcons.WbSunny to WeatherColors.SunSoft
  WeatherKind.PARTLY_CLOUDY -> if (night) FluidIcons.NightsStay to WeatherColors.CloudLight else FluidIcons.PartlyCloudyDay to WeatherColors.CloudLight
  WeatherKind.CLOUDY -> FluidIcons.Cloud to WeatherColors.Cloud
  WeatherKind.FOG -> FluidIcons.Dehaze to WeatherColors.Fog
  WeatherKind.DRIZZLE -> FluidIcons.Grain to WeatherColors.RainLight
  WeatherKind.RAIN -> FluidIcons.WaterDrop to WeatherColors.Rain
  WeatherKind.HEAVY_RAIN -> FluidIcons.WaterDrop to WeatherColors.RainHeavy
  WeatherKind.SLEET -> FluidIcons.Grain to WeatherColors.Sleet
  WeatherKind.SNOW -> FluidIcons.AcUnit to WeatherColors.Snow
  WeatherKind.HEAVY_SNOW -> FluidIcons.AcUnit to WeatherColors.SnowHeavy
  WeatherKind.THUNDERSTORM -> FluidIcons.Thunderstorm to WeatherColors.Storm
  else -> FluidIcons.Help to WeatherColors.Unknown
}

/** La pressione di una localita' lontana: quella fusa dei provider, col nome della fonte. */
@Composable
private fun ProviderPressureBody(state: HomeUiState) {
  val nowMillis = remember(state.fusedHours) { System.currentTimeMillis() }
  val hour = remember(state.fusedHours, nowMillis) {
    state.fusedHours.minByOrNull { kotlin.math.abs(it.timestampMillis - nowMillis) }
  }
  val pressure = hour?.values?.get(FusionVariables.PRESSURE_MSL)?.value
  if (pressure == null) {
    EmptyTileBody(stringResource(R.string.common_waiting_providers))
    return
  }
  val units = rememberUnitFormatter()
  Spacer(Modifier.height(6.dp))
  Text(
    text = units.pressureValue(pressure, 1),
    style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Light),
    color = MaterialTheme.colorScheme.onSurface,
  )
  Text(
    text = stringResource(R.string.tile_pressure_provider, units.pressureSymbol()),
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
  )
  Spacer(Modifier.height(8.dp))
  Text(
    text = stringResource(state.providerPressureNoteRes),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
  )
}

/**
 * E' notte a quell'ora, li'? Con le coordinate risponde l'effemeride; senza, l'orologio — la stessa
 * regola di ripiego del cielo, che non deve mai restare senza risposta.
 */
internal fun isNightAt(timestampMillis: Long, latitude: Double?, longitude: Double?): Boolean {
  if (latitude != null && longitude != null) {
    return SolarEphemeris.phaseAt(timestampMillis, latitude, longitude) == DayPhase.NIGHT
  }
  val hour = java.time.Instant.ofEpochMilli(timestampMillis).atZone(java.time.ZoneId.systemDefault()).hour
  return hour >= 21 || hour < 6
}
