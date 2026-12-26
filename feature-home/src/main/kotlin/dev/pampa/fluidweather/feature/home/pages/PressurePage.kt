package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.strings.TimeFormats
import java.time.ZoneId
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidChartRangeHighlight
import dev.antigravity.fluidengine.ui.fluid.FluidChartSeries
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.model.PressureTrend
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.providerMessageRes
import dev.pampa.fluidweather.feature.home.rememberHomeNow
import dev.pampa.fluidweather.feature.home.providerPressureNoteRes
import dev.pampa.fluidweather.nowcast.cleaning.AltitudeSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.cleaning.RejectionReason
import dev.pampa.fluidweather.nowcast.tide.TideSource
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.pressureCaptionRes

private val PeriodHours = listOf(12, 24, 72, 168)

/**
 * Quante ore di previsione mostrare a chi guarda una localita' lontana.
 *
 * Due giorni: e' l'orizzonte su cui la pressione dei modelli dice ancora qualcosa di leggibile a
 * occhio (i passaggi di fronte durano ore, non minuti), e sono abbastanza punti perche' la curva
 * abbia una forma senza diventare una riga di rumore.
 */
/**
 * La pagina della pressione: il livello adesso e le soglie classiche applicate alle ultime tre
 * ore, la serie grezza e quella pulita sul periodo scelto (dall'archivio del telefono, rigiocato
 * dalla stessa pipeline del banco), la marea sottratta, cosa e' stato scartato e da quale
 * stadio, e lo stato della taratura del dispositivo.
 */
@Composable
internal fun PressurePage(state: HomeUiState, clean: suspend (sinceMillis: Long, temperatureC: Double?) -> CleaningResult?) {
  // Su una localita' lontana il barometro di questo telefono non parla di quel posto: archivio,
  // marea sottratta e taratura sarebbero una pagina su un altro luogo. Al suo posto la pressione
  // che i provider prevedono qui, dichiarata per quello che e'.
  if (!state.barometerApplies) {
    ProviderPressurePage(state)
    return
  }
  var period by remember { mutableIntStateOf(0) }
  val units = rememberUnitFormatter()
  val periodLabels = listOf(stringResource(R.string.period_12h), stringResource(R.string.period_24h), stringResource(R.string.period_3d), stringResource(R.string.period_7d))
  val duration = PeriodHours[period] * 3_600_000L
  val fromHome = duration <= NowcastUseCase.HISTORY_WINDOW_MILLIS
  val series = if (fromHome) state.cleaning else key(period) {
    // Cambiando periodo non mostrare la curva precedente mentre si legge l'archivio.
    produceState<CleaningResult?>(null, state.cleaning) {
      value = withContext(Dispatchers.Default) {
        clean(System.currentTimeMillis() - duration, state.temperatureC)
      }
    }.value
  }
  val minute = rememberHomeNow(state)
  val shown = remember(series, duration, minute) {
    // Anche a sensore fermo la finestra scorre. Un nuovo campione puo' arrivare fra due scatti del minuto.
    val now = System.currentTimeMillis()
    val window = (now - duration)..now
    series?.copy(
      cleaned = series.cleaned.filter { it.timestampMillis in window },
      filtered = series.filtered.filter { it.timestampMillis in window },
      rejected = series.rejected.filter { it.point.timestampMillis in window },
      discardedBursts = series.discardedBursts.filter { it.timestampMillis in window },
    )
  }

  // «Adesso» e' quello della tessera, qualunque periodo sia scelto.
  val current = state.cleaning
  val latest = current?.latest
  TutorialSlot(screen = TutorialScreen.WIDGET_PRESSURE)
  Box(Modifier.fluidTutorialAnchor("pressure_values")) {
    PageSection(stringResource(R.string.common_now))
  }
  if (latest == null) {
    PageNote(stringResource(R.string.pressure_no_series))
    state.latestRawPressureHpa?.let { StatRow(stringResource(R.string.pressure_last_raw), units.pressure(it, 1)) }
  } else {
    BigStat(units.pressureValue(latest.levelHpa, 1), units.pressureSymbol(), stringResource(current.tide.source.pressureCaptionRes()))
    Spacer(Modifier.height(8.dp))
    AltitudeNote(current)
    val threeHoursAgo = current.filtered
      .minByOrNull { abs(it.timestampMillis - (latest.timestampMillis - 3 * 3_600_000L)) }
      ?.takeIf { abs(it.timestampMillis - (latest.timestampMillis - 3 * 3_600_000L)) <= 45 * 60_000L }
    val delta3h = threeHoursAgo?.let { latest.levelHpa - it.levelHpa }
    StatGrid(
      listOf(
        stringResource(R.string.pressure_raw_station) to (state.latestRawPressureHpa?.let { units.pressure(it, 1) } ?: "—"),
        stringResource(R.string.pressure_trend) to units.pressureRate(latest.trendHpaPerHour, 2),
        stringResource(R.string.pressure_uncertainty) to units.pressureSigma(latest.levelSigmaHpa),
        stringResource(R.string.pressure_last_3h) to (delta3h?.let { units.pressureDelta(it) } ?: "—"),
      ),
    )
    if (delta3h != null) {
      Spacer(Modifier.height(8.dp))
      Text(
        text = when {
          abs(delta3h) >= 3.0 -> stringResource(R.string.pressure_storm)
          abs(delta3h) >= 1.6 -> stringResource(R.string.pressure_change)
          else -> stringResource(R.string.pressure_normal)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = if (abs(delta3h) >= 1.6) PageAmber else Dim,
      )
    }
  }

  PageSection(stringResource(R.string.pressure_period))
  ChipRow(periodLabels, period) { period = it }
  Spacer(Modifier.height(6.dp))

  if (shown == null || shown.cleaned.size < 2) {
    PageNote(
      if (period == 0) stringResource(R.string.pressure_not_enough_12h) else stringResource(R.string.pressure_computing),
    )
  } else {
    if (shown.filtered.size >= 2) {
      PageSection(stringResource(R.string.pressure_clean_msl))
      PressureFluidChart(
        samples = shown.filtered.map { it.timestampMillis to UnitMath.pressure(it.levelHpa, units.units.pressure) },
        maxGapMillis = 30 * 60_000L,
        zone = state.placeZone,
        seriesLabel = stringResource(R.string.pressure_clean_msl),
        unitSymbol = units.pressureSymbol(),
        decimals = units.pressureChartDecimals() + 1,
      )
    }
    PageDisclosure(title = stringResource(R.string.quality_pressure_signal)) {
      PageSection(stringResource(R.string.pressure_raw_station))
      PressureCurve(shown.cleaned.map { it.timestampMillis to it.stationPressureHpa }, state.placeZone, maxGapMillis = 30 * 60_000L)
      StatRow(stringResource(R.string.pressure_points), "${shown.cleaned.size}", stringResource(R.string.pressure_of_aggregates, shown.cleaned.size + shown.rejected.size))
      val altitudes = shown.cleaned.mapNotNull { it.altitudeMeters }
      if (shown.altitudeSource == AltitudeSource.TERRAIN) {
        StatRow(stringResource(R.string.pressure_altitude_used), stringResource(R.string.pressure_meters, fmt0(shown.reductionAltitudeMeters)), stringResource(R.string.pressure_altitude_source_terrain))
      } else if (altitudes.isNotEmpty() && shown.altitudeKnown) {
        StatRow(stringResource(R.string.pressure_altitude_used), stringResource(R.string.pressure_meters, fmt0(altitudes.average())), stringResource(R.string.pressure_altitude_source))
      }

      PageSection(stringResource(R.string.pressure_tide))
      val tide = shown.tide
      StatRow(stringResource(R.string.pressure_tide_model), tideSourceLabel(tide.source))
      StatRow(stringResource(R.string.pressure_tide_amplitudes), "S1 ${units.pressure(tide.s1AmplitudeHpa, 1)} · S2 ${units.pressure(tide.s2AmplitudeHpa, 1)}", stringResource(R.string.pressure_tide_kinds))
      if (tide.source != TideSource.NONE) {
        StatRow(stringResource(R.string.pressure_tide_push), units.pressureDelta(tide.tideAtLatestHpa, 2), stringResource(R.string.pressure_tide_subtracted))
      }
      PageNote(
        stringResource(R.string.pressure_tide_note),
      )

      PageSection(stringResource(R.string.pressure_rejected_title))
      val counts = shown.rejectionCounts()
      if (counts.isEmpty() && shown.discardedBursts.isEmpty()) {
        PageNote(stringResource(R.string.pressure_rejected_none))
      } else {
        counts.forEach { (reason, count) -> StatRow(rejectionLabel(reason), "$count") }
        if (shown.discardedBursts.isNotEmpty()) {
          StatRow(stringResource(R.string.pressure_rejected_variance), "${shown.discardedBursts.size}", stringResource(R.string.pressure_stage_1))
        }
      }
    }
  }

  PageDisclosure {
    PageSection(stringResource(R.string.pressure_thresholds))
    PageNote(
      stringResource(R.string.pressure_thresholds_note, fmt1(PressureTrend.SURVEILLANCE_THRESHOLD_HPA_PER_HOUR)),
    )

    PageSection(stringResource(R.string.engine_calibration_title))
    PageNote(
      stringResource(R.string.pressure_bias_note),
    )
  }
}

/**
 * La pressione di una localita' lontana: quella prevista dai provider, ora per ora.
 *
 * Non e' la pagina di sopra con meno righe: gli stadi 1-5 (pulizia, marea, taratura, incertezza)
 * sono il sensore di questo telefono, e il sensore e' dove sei tu. Qui c'e' un'altra cosa — una
 * previsione — e va detto, altrimenti si legge un numero credendolo una misura.
 */
@Composable
fun ProviderPressurePage(state: HomeUiState) {
  val units = rememberUnitFormatter()
  // L'ora al passo dell'ora, come nella pagina orario: `System.currentTimeMillis()` in
  // composizione cambierebbe la chiave ad ogni fotogramma e rifarebbe tutto.
  val hourStamp = remember(state.fusedHours) { System.currentTimeMillis() / 3_600_000L }
  val series = remember(state.fusedHours, hourStamp) {
    pressureForecastSeries(state.fusedHours, hourStamp * 3_600_000L)
  }

  if (series.isEmpty()) {
    PageSection(stringResource(R.string.quality_hourly_value))
    PageNote(stringResource(state.providerMessageRes))
    PageSection(stringResource(R.string.pressure_provider_title))
    PageNote(stringResource(state.providerPressureNoteRes))
    return
  }

  val (firstMillis, current) = series.first()
  PageSection(stringResource(R.string.quality_forecast_valid,
    TimeFormats.dayTime(firstMillis, state.placeZone,
      androidx.compose.ui.platform.LocalConfiguration.current.locales[0])))
  BigStat(
    units.pressureValue(current, 1),
    units.pressureSymbol(),
    stringResource(R.string.pressure_provider_caption),
  )
  Spacer(Modifier.height(8.dp))
  // Three hours after the explicitly dated forecast sample. Missing endpoints stay unknown.
  val outlook = threeHourPressureOutlook(series)
  val delta3h = outlook?.changeHpa
  StatGrid(
    listOf(
      stringResource(R.string.pressure_provider_next3h) to (outlook?.let { units.pressure(it.pressureHpa, 1) } ?: "\u2014"),
      stringResource(R.string.pressure_trend) to (outlook?.let { units.pressureRate(it.rateHpaPerHour, 2) } ?: "\u2014"),
      stringResource(R.string.pressure_provider_hours) to "${series.size}",
    ),
  )
  if (delta3h != null) {
    Spacer(Modifier.height(8.dp))
    Text(
      text = when {
        abs(delta3h) >= 3.0 -> stringResource(R.string.pressure_storm)
        abs(delta3h) >= 1.6 -> stringResource(R.string.pressure_change)
        else -> stringResource(R.string.pressure_normal)
      },
      style = MaterialTheme.typography.bodyMedium,
      color = if (abs(delta3h) >= 1.6) PageAmber else Dim,
    )
  }

  PageSection(stringResource(R.string.pressure_provider_series))
  PressureFluidChart(
    samples = series.map { it.first to UnitMath.pressure(it.second, units.units.pressure) },
    maxGapMillis = 90 * 60_000L,
    zone = state.placeZone,
    seriesLabel = stringResource(R.string.pressure_provider_series),
    unitSymbol = units.pressureSymbol(),
    decimals = units.pressureChartDecimals() + 1,
  )

  PageDisclosure {
    PageSection(stringResource(R.string.pressure_provider_title))
    PageNote(stringResource(if (state.sensorAvailable) R.string.pressure_provider_note else R.string.tile_no_barometer_device))
  }
}

@Composable
private fun PressureFluidChart(
  samples: List<Pair<Long, Double>>,
  maxGapMillis: Long,
  zone: ZoneId,
  seriesLabel: String,
  unitSymbol: String,
  decimals: Int,
) {
  val units = rememberUnitFormatter().units
  val regular = remember(samples, maxGapMillis, zone) {
    buildRegularChartSeries(samples = samples, maxGapMillis = maxGapMillis, zone = zone, maxSlots = 72)
  }
  if (regular == null) {
    PageNote(stringResource(R.string.page_no_curve))
    return
  }
  var scrubRange by remember(regular) { mutableStateOf<IntRange?>(null) }
  HourChart(
    regular = regular,
    series = FluidChartSeries(label = seriesLabel, color = WeatherColors.Pressure),
    height = 148.dp,
    valueText = { chartNumber(it, decimals) },
    deltaText = { from, to -> formatSignedNumber(to - from, decimals, " $unitSymbol") },
    rangeHighlight = FluidChartRangeHighlight.Signed,
    contentDescription = seriesLabel,
    unit = unitSymbol,
    axis = steadyAxis(samples.map { it.second }, UnitMath.pressure(PressureAxisHpa, units.pressure)),
    onScrub = { scrubRange = it },
  )
  // Sotto al grafico cosi' la comparsa durante lo scrub a due dita non sposta mai il grafico sotto le dita.
  val activeRange = scrubRange
  if (activeRange != null && activeRange.first != activeRange.last) {
    val startVal = regular.values.getOrNull(activeRange.first)
    val endVal = regular.values.getOrNull(activeRange.last)
    val startTs = regular.timestamps.getOrNull(activeRange.first)
    val endTs = regular.timestamps.getOrNull(activeRange.last)
    if (startVal != null && endVal != null && startTs != null && endTs != null) {
      val delta = endVal - startVal
      val deltaStr = formatSignedNumber(delta, decimals, " $unitSymbol")
      val spanStr = formatChartSpan(endTs - startTs)
      Spacer(Modifier.height(4.dp))
      Text(
        text = stringResource(R.string.pressure_compare_interval, deltaStr, spanStr),
        style = MaterialTheme.typography.titleSmall,
        color = WeatherColors.Pressure,
      )
    }
  }
  if (regular.hasGaps) {
    PageNote(stringResource(R.string.quality_curve_gaps, (maxGapMillis / 60_000).toInt()))
  }
}

/** La pressione nel tempo dentro un'altra pagina: [samples] in hPa, scritti nell'unita' di chi guarda. */
@Composable
internal fun PressureCurve(samples: List<Pair<Long, Double>>, zone: ZoneId, maxGapMillis: Long = 90 * 60_000L) {
  val units = rememberUnitFormatter()
  val shown = samples.map { (at, hpa) -> at to UnitMath.pressure(hpa, units.units.pressure) }
  TimeCurve(shown, stringResource(R.string.widget_pressure), WeatherColors.Pressure, zone,
    axis = steadyAxis(shown.map { it.second }, UnitMath.pressure(PressureAxisHpa, units.units.pressure)),
    unit = units.pressureSymbol(), decimals = units.pressureChartDecimals() + 1, maxGapMillis = maxGapMillis)
}

/** Quanto fidarsi del livello del mare di qui; niente se la quota e' misurata. */
@Composable
internal fun AltitudeNote(cleaning: CleaningResult) {
  val note = when (cleaning.altitudeSource) {
    AltitudeSource.MEASURED -> return
    AltitudeSource.TERRAIN -> R.string.pressure_altitude_terrain
    AltitudeSource.UNKNOWN -> R.string.pressure_altitude_unknown
  }
  PageNote(stringResource(note))
  Spacer(Modifier.height(8.dp))
}

@Composable
private fun rejectionLabel(reason: RejectionReason): String = stringResource(reason.labelRes())
