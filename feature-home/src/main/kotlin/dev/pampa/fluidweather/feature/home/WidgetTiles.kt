package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.fluidweather.core.model.DailyAggregate
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.MoonPhase
import dev.pampa.fluidweather.core.model.ReadinessStage
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.ui.AnimatedTwilightIcon
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.BesideOrUnder
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.PressureGauge
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.WordGrid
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
import dev.pampa.fluidweather.strings.featureLabelRes
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.pollutantName
import dev.pampa.fluidweather.strings.spokenWindFrom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val SubTileShape = ContinuousCornerShape(FluidRadius.Control)

/**
 * Il fondo dei riquadri dentro una tessera: piu' scuro del vetro, cosi' le scritte piccole restano sopra 4,5:1 anche col cielo
 * chiaro dietro. Fuori dai riquadri le scritte secondarie sono bianche come le altre: le distingue la taglia.
 */
internal val SubTileFill = Color.Black.copy(alpha = 0.14f)

/** Quanto e' bianca una scritta secondaria dentro un riquadro. */
private const val SubTileInk = 0.85f

/** Le percentuali di pioggia scritte piccole: l'azzurro della pioggia, schiarito finche' si legge sul vetro col cielo chiaro. */
private val ChanceInk = lerp(WeatherColors.RainLight, Color.White, 0.4f)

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
      color = MaterialTheme.colorScheme.onSurface,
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
      .background(SubTileFill)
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
  WordGrid(most = 3, gap = 8.dp) {
    verdict.windows.forEach { window ->
      val pct = window.displayPercent ?: return@forEach
      val barAccent = when {
        window.probability >= 0.65 -> WeatherColors.Danger
        window.probability >= 0.35 -> WeatherColors.Warning
        else -> WeatherColors.RainLight
      }
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
          .clip(SubTileShape)
          .background(SubTileFill)
          .padding(horizontal = 8.dp, vertical = 9.dp),
      ) {
        Text(
          text = window.window,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = SubTileInk),
          modifier = Modifier.width(IntrinsicSize.Max),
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
          Box(
            Modifier
              .fillMaxWidth(window.probability.toFloat().coerceIn(0f, 1f))
              .height(4.dp)
              .clip(FluidCapsuleShape)
              .background(barAccent),
          )
        }
        Spacer(Modifier.height(4.dp))
        Text(
          text = "${(window.probabilityLow * 100).toInt()}–${(window.probabilityHigh * 100).toInt()}%",
          style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = SubTileInk),
          modifier = Modifier.width(IntrinsicSize.Max),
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
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
}

// ------------------------------------------------------------------------------------- orario

/** Larghezza base di una colonna oraria: ora, icona animata, gradi e pioggia respirano in 58 dp. */
private val HourColumnWidth = 58.dp

/** Quanto la curva della temperatura puo' salire e scendere fra il minimo e il massimo. */
private val HourCurveHeight = 28.dp

/** L'altezza della riga dei gradi, che stanno sopra la curva e la seguono. */
private val HourTempTextHeight = 22.dp

/** Fra i gradi e la linea: il punto di «adesso» non tocca le cifre. */
private val HourCurveGap = 4.dp

/**
 * La striscia oraria: UNO scorrimento solo, con la curva della temperatura dentro — i gradi
 * di ogni ora stanno appena sopra la curva, mai attraversati, e l'ora corrente e' evidenziata da una capsula morbida.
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
    // Dall'ora in corso: le ore passate di oggi servono a massima e minima, non qui.
    state.fusedHours.overlapping(hourStamp * 1_800_000L)
      .filter { it.values[FusionVariables.TEMPERATURE] != null }
      .take(24)
  }
  if (hours.isEmpty()) {
    EmptyTileBody(stringResource(state.providerMessageRes))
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
  // Ogni ora ha il colore della sua temperatura; i punti della curva sono a distanze uguali, come i colori della sfumatura.
  val temperatureLine = remember(temps) {
    temps.map(TemperatureColors::at).let { if (it.size > 1) Brush.horizontalGradient(it) else SolidColor(it.first()) }
  }
  val onSurface = MaterialTheme.colorScheme.onSurface
  val textShadow = remember { Shadow(color = Color.Black.copy(alpha = 0.55f), blurRadius = 6f) }
  // Scala fino a 2.0x cosi' gli orari 12h (es. "12 AM") non vanno mai su due righe al 200%.
  val density = LocalDensity.current
  val degreesStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
  val measurer = rememberTextMeasurer()
  val tempTextHeight = with(density) { measurer.measure("0°", degreesStyle).size.height.toDp() }.coerceAtLeast(HourTempTextHeight)
  val hourColumnWidth = HourColumnWidth * density.fontScale.coerceIn(1f, 2f)

  Box(Modifier.horizontalScroll(rememberScrollState())) {
    // Tutta la striscia su un fondo solo, e la prima colonna ("adesso") un gradino piu' giu'.
    Box(Modifier.matchParentSize().clip(SubTileShape).background(SubTileFill)) {
      Box(Modifier.width(hourColumnWidth).fillMaxHeight().padding(horizontal = 3.dp).clip(SubTileShape).background(SubTileFill))
    }
    Column {
      // Riga 1: l'ora e l'icona animata.
      Row(Modifier.padding(top = 4.dp)) {
        hours.forEachIndexed { index, hour ->
          Column(Modifier.width(hourColumnWidth), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = TimeFormats.hour(hour.timestampMillis, zone),
              style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                fontFeatureSettings = "tnum",
              ),
              color = if (index == 0) onSurface else onSurface.copy(alpha = SubTileInk),
              maxLines = 1,
              softWrap = false,
            )
            Spacer(Modifier.height(5.dp))
            if (showsTwilight(hour, sunrise, sunset)) {
              AnimatedTwilightIcon(size = 24.dp, contentDescription = hour.kind?.labelRes()?.let { stringResource(it) })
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

      // Riga 2: la curva monotona Fritsch-Carlson coi colori della temperatura e il punto di adesso.
      Box(
        Modifier
          .width(hourColumnWidth * hours.size)
          .height(tempTextHeight + HourCurveGap * 2 + HourCurveHeight),
      ) {
        Charts.SmoothLine(
          values = temps,
          color = TemperatureColors.at(temps.first()),
          degrees = temperatureLine,
          fill = false,
          strokeWidth = 2.5.dp,
          insetPx = with(density) { HourCurveGap.toPx() },
          markerIndex = 0,
          modifier = Modifier
            .matchParentSize()
            .padding(start = hourColumnWidth / 2, end = hourColumnWidth / 2, top = tempTextHeight),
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
              text = if (pop != null && pop >= 5) "${pop.roundToInt()}%" else " ",
              style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
              ),
              color = ChanceInk,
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

@Composable
private fun DailyTile(state: HomeUiState) {
  val zone = celestialZone(state)
  // La chiave e' il giorno, non l'istante: il conto si rifa' solo a mezzanotte, anche senza un giro nuovo.
  val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone).toLocalDate()
  // Gli stessi giorni della pagina: da oggi in poi, con la stessa icona e gli stessi estremi.
  val days = remember(state.fusedHours, state.providerCurrent, zone, today) {
    DailyAggregate.of(state.fusedHours, zone, state.latitude, state.longitude, today, 10, state.providerCurrent)
  }
  if (days.isEmpty()) {
    EmptyTileBody(stringResource(state.providerMessageRes))
    return
  }
  val locale = LocalConfiguration.current.locales[0]
  val compact = LocalDensity.current.fontScale <= 1.4f
  val formatter = remember(locale, compact) { DateTimeFormatter.ofPattern(if (compact) "EEE" else "EEEE d MMMM", locale) }
  DailyForecastRows(days.map { day ->
    val formattedDay = formatter.format(day.date).replaceFirstChar { it.titlecase(locale) }
    DailyForecastRow(day.date.toString(),
      if (day.date == today) stringResource(R.string.common_today) + (if (compact) "" else " \u00b7 " + formattedDay) else formattedDay,
      day.minC, day.maxC, day.kind, if (day.date == today) state.temperatureC else null)
  }, days.mapNotNull { it.minC }.minOrNull(), days.mapNotNull { it.maxC }.maxOrNull(), compact = compact)
}

// ------------------------------------------------------------------------------ precipitazioni

@Composable
private fun PrecipitationTile(state: HomeUiState) {
  // This tile is the next-hours forecast; rain-now evidence is already in the home summary.
  dev.pampa.fluidweather.feature.home.pages.PrecipitationForecastSamples(state, compact = true)
}

// ---------------------------------------------------------------------- pressione (compatto)

/**
 * La pressione al livello del mare, la stessa grandezza nell'arco e nel numero: quella del barometro dove vale, altrove quella
 * prevista dai servizi, e sotto si dice quale delle due. Se del posto non si sa la quota si dice anche quello.
 */
@Composable
private fun PressureTile(state: HomeUiState) {
  // Fuori casa il sensore non c'entra: la pressione al livello del mare e' una variabile che i
  // provider danno ora per ora, e la si dichiara per quello che e'.
  if (!state.barometerApplies) {
    val hour = state.fusedHours.nearestHour(System.currentTimeMillis())?.first
    val forecast = hour?.values?.get(FusionVariables.PRESSURE_MSL)?.value?.takeIf { it.isFinite() }
    if (forecast == null) EmptyTileBody(stringResource(state.providerMessageRes))
    else PressureReading(forecast, stringResource(R.string.widget_baro_source_providers), stringResource(state.providerPressureNoteRes))
    return
  }
  val latest = state.cleaning?.latest
  if (latest == null) {
    // Senza la quota il quadrante, che e' al livello del mare, non c'entra: resta la lettura del sensore com'e'.
    val units = rememberUnitFormatter()
    val raw = state.latestRawPressureHpa
    if (raw != null) Text(units.pressureValue(raw, 1), style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
    EmptyTileBody(if (raw == null) stringResource(R.string.tile_no_barometer_reading) else stringResource(R.string.tile_pressure_raw, units.pressureSymbol()))
    return
  }
  val trend = latest.trendHpaPerHour
  PressureReading(
    latest.levelHpa,
    stringResource(if (state.cleaning.altitudeKnown) R.string.tile_pressure_sea else R.string.tile_pressure_sea_unsure),
    stringResource(
      if (trend <= -0.5) R.string.tile_trend_falling else if (trend >= 0.5) R.string.tile_trend_rising else R.string.tile_trend_steady,
      rememberUnitFormatter().pressureRate(trend),
    ),
  )
}

@Composable
private fun PressureReading(seaLevelHpa: Double, what: String, note: String) {
  PressureGauge(seaLevelHpa, Modifier.fillMaxWidth())
  Spacer(Modifier.height(6.dp))
  Text(what, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
  Spacer(Modifier.height(4.dp))
  Text(note, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium), color = MaterialTheme.colorScheme.onSurface)
}

// ------------------------------------------------------------------- qualita' aria (compatto)

internal fun aqiColor(band: AqiBand): Color = WeatherColors.aqi(band)

@Composable
private fun AirQualityTile(state: HomeUiState) {
  val now = LocalHomeNow.current
  // Un'aria di ore fa non e' quella di adesso: la pagina la mostra con la sua ora.
  val air = state.airQuality?.takeIf { now == null || it.isCurrentAt(now) }
  if (air == null) {
    EmptyTileBody(stringResource(if (state.airQuality == null) R.string.tile_air_unavailable else R.string.widget_no_recent_data))
    return
  }
  Spacer(Modifier.height(4.dp))
  BesideOrUnder(gap = 12.dp, leading = {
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
      // Cresce col testo: il numero deve restare dentro l'anello.
      size = 54.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f),
    )
  }) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = stringResource(air.band.labelRes()),
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        // Il colore della fascia sta nell'anello: scritto cosi' piccolo sul vetro non arriva a 3:1.
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = "EAQI ${air.europeanAqi}",
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface,
      )
    }
  }
  val dominant = air.dominantPollutant
  if (dominant != null) {
    Spacer(Modifier.height(10.dp))
    Text(
      text = stringResource(R.string.tile_air_dominant, pollutantName(dominant)),
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier
        .clip(FluidCapsuleShape)
        .background(SubTileFill)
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
      stringResource(if (!state.hasLocation) R.string.tile_needs_location else if (times == null) R.string.common_loading else R.string.tile_sun_no_crossing),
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
  // Sulle tessere larghe del tablet gli orari restano sotto le punte dell'arco.
  Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { Column(Modifier.widthIn(max = 220.dp * LocalDensity.current.fontScale)) {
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
          Text(stringResource(R.string.sun_rise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
          Text(
            TimeFormats.time(times.sunriseMillis!!, zone),
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
          )
        }
        Column(horizontalAlignment = Alignment.End) {
          Text(stringResource(R.string.sun_set), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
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
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
    } else {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Column {
          Text(stringResource(R.string.sun_rise), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
          Text(TimeFormats.time(times.sunriseMillis!!, zone), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        Column {
          Text(stringResource(R.string.sun_set), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
          Text(TimeFormats.time(times.sunsetMillis!!, zone), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        }
        if (length != null) {
          Column {
            Text(stringResource(R.string.sun_length), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
              text = stringResource(R.string.duration_hm, length / 3_600_000L, (length / 60_000L) % 60),
              style = MaterialTheme.typography.titleSmall,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }
        }
      }
    }
  } }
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
  BesideOrUnder(gap = 12.dp, leading = {
    Charts.MoonDisc(
      illuminatedFraction = illumination,
      waxing = waxing,
      modifier = Modifier
        .size(68.dp)
        .semantics { contentDescription = moonDescription },
    )
  }) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Text(
        text = moonPhaseLabel(phase),
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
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
            .fillMaxWidth(illumination.toFloat().coerceIn(0f, 1f))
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
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = stringResource(R.string.moon_full_in, TimeFormats.shortDate(nextFull, zone)),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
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
    EmptyTileBody(stringResource(state.providerMessageRes))
    return
  }
  fun value(variable: String): Double? = hour.values[variable]?.value
  val units = rememberUnitFormatter()
  val context = LocalContext.current

  val wind = value(FusionVariables.WIND_SPEED)
  val humidity = value(FusionVariables.HUMIDITY)
  val uv = state.fusedHours.hourContaining(now)?.values?.get(FusionVariables.UV_INDEX)?.value
  val apparent = state.detailsApparentC(now)
  val dewPoint = value(FusionVariables.DEW_POINT)

  WordGrid(most = 3, gap = 8.dp) {
    DetailStat(
      label = stringResource(R.string.common_wind),
      value = wind?.let { units.wind(it) },
      leading = {
        val direction = hour.windDirectionDeg
        if (direction != null) {
          FluidIcon(
            imageVector = FluidIcons.Navigation,
            // "da NE", non "NE": la freccia punta DOVE VA il vento, il nome cardinale dice
            // DA DOVE VIENE. Senza la preposizione grafica e voce si contraddicono.
            contentDescription = spokenWindFrom(context.resources, direction),
            tint = WeatherColors.Wind,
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
      leading = {
        FluidIcon(
          imageVector = FluidIcons.WaterDrop,
          contentDescription = null,
          tint = WeatherColors.Humidity,
          size = 13.dp,
        )
      },
    )
    DetailStat(
      label = "UV",
      value = uv?.let { String.format(Locale.ROOT, "%.0f", it) },
      leading = {
        if (uv != null) {
          Box(Modifier.size(8.dp).clip(FluidCapsuleShape).background(WeatherColors.uv(uv)))
        }
      },
    )
    DetailStat(
      label = stringResource(R.string.common_visibility),
      value = value(FusionVariables.VISIBILITY)?.let { units.visibilityMeters(it) },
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
      value = dewPoint?.let { units.degrees(it) },
      leading = {
        FluidIcon(
          imageVector = FluidIcons.WaterDrop,
          contentDescription = null,
          tint = dewPoint?.let(TemperatureColors::at) ?: WeatherColors.Fog,
          size = 13.dp,
        )
      },
    )
    DetailStat(
      label = stringResource(R.string.common_feels_like),
      value = apparent?.let { units.degrees(it) },
      leading = {
        FluidIcon(
          imageVector = FluidIcons.Thermostat,
          contentDescription = null,
          tint = apparent?.let(TemperatureColors::at) ?: WeatherColors.Fog,
          size = 13.dp,
        )
      },
    )
  }
}

@Composable
private fun DetailStat(label: String, value: String?, leading: @Composable () -> Unit) {
  // Un solo nodo per TalkBack: "Vento, 12 km/h" invece di due frammenti. A tutta riga (testo grande) il valore sta accanto
  // al suo nome, negli altri casi sotto.
  SideOrBelow(
    start = {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.width(IntrinsicSize.Max),
      ) {
        leading()
        Text(
          text = label.uppercase(),
          style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
          color = MaterialTheme.colorScheme.onSurface.copy(alpha = SubTileInk),
        )
      }
    },
    end = {
      Text(
        text = value ?: "—",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.width(IntrinsicSize.Max),
      )
    },
    belowGap = 4.dp,
    besideFrom = 200.dp,
    modifier = Modifier
      .clip(SubTileShape)
      .background(SubTileFill)
      .padding(horizontal = 8.dp, vertical = 8.dp)
      .semantics(mergeDescendants = true) {},
  )
}

// -------------------------------------------------------------------------------------- utili

@Composable
private fun EmptyTileBody(message: String) {
  Spacer(Modifier.height(8.dp))
  Text(
    text = message,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurface,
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

/** L'alba e il tramonto hanno la loro icona, a mezz'ora da loro; ma non nascondono la pioggia o il temporale di quell'ora. */
internal fun showsTwilight(hour: FusedHour, sunriseMillis: Long?, sunsetMillis: Long?): Boolean =
  hour.kind?.isPrecipitation != true && listOfNotNull(sunriseMillis, sunsetMillis).any { abs(it - hour.timestampMillis) < 30 * 60_000L }

/** E' notte a quell'ora, li'? La stessa regola del cielo della Home ([Celestial.sunUp]). */
internal fun isNightAt(
  timestampMillis: Long,
  latitude: Double?,
  longitude: Double?,
  zone: ZoneId,
): Boolean = !Celestial.sunUp(timestampMillis, latitude, longitude, zone)
