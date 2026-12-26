package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.weather.RainForecastPresentation

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.*
import dev.pampa.fluidweather.strings.R
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.delay

/** Current evidence and a qualified future forecast share one compact, non-interactive surface. */
@Composable
fun HomeRainOverview(
  brief: WeatherBrief?,
  locationName: String,
  modifier: Modifier = Modifier,
  /** Injected only by focused UI tests; production follows the consumption clock. */
  nowMillis: Long? = null,
  onOpenSummary: (() -> Unit)? = null,
  showCurrent: Boolean = true,
  /** Detail pages with their own forecast chart only need the shared rain-now status. */
  showForecast: Boolean = true,
  /**
   * Ondata 2c-1 · La timeline 2.0 a passi da 5 minuti sulle prossime due ore ([HomeUiState.nextHours], gia' passata da
   * `NextHoursRainPolicy.shown`): quando c'e' prende il posto della barra dell'ora a periodi del brief.
   */
  nextHours: NextHoursTimeline? = null,
  expandedSources: MutableState<Boolean>? = null,
) {
  var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, nowMillis) {
    if (nowMillis != null) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) { clock = System.currentTimeMillis(); delay(30_000) }
    }
  }
  val now = nowMillis ?: clock
  val locale = LocalConfiguration.current.locales[0]
  val zone = WeatherZones.resolve(brief?.precipitation?.place?.zoneId, null, ZoneId.systemDefault())
  val units = rememberUnitFormatter()
  val current = brief?.current
  val headline = HomeRainPresentation.headline(brief)
  val forecast = HomeRainPresentation.forecast(brief, now)
  val hasForecast = showForecast && forecast.kind != RainForecastKind.NONE
  val shownNextHours = nextHours.takeIf { hasForecast }
  val forecastLeads = headline == RainHeadline.UNAVAILABLE && hasForecast
  val limits = (brief?.precipitation?.limits.orEmpty() + brief?.precipitation?.evidence.orEmpty().flatMap { it.limits }).toSet()
  val evidence = (brief?.precipitation?.evidence.orEmpty() + current?.evidence.orEmpty() +
    brief?.timeline.orEmpty().flatMap { it.evidence }).distinct()
  val sources: MutableState<Boolean> = expandedSources ?: rememberSaveable(locationName) { mutableStateOf(false) }
  var sourcesExpanded by sources
  val headlineText = stringResource(if (forecastLeads) when (forecast.kind) {
    RainForecastKind.DRY -> if (forecast.hasGaps) R.string.rain_quality_forecast_partial_dry else R.string.rain_quality_forecast_dry
    RainForecastKind.WET -> R.string.glance_rain_forecast_wet
    RainForecastKind.UNCERTAIN -> R.string.glance_rain_forecast_uncertain
    RainForecastKind.NONE -> R.string.rain_quality_now_unknown
  } else when (headline) {
    RainHeadline.MODEL_WET -> R.string.home_rain_model_wet
    RainHeadline.MODEL_DRY -> R.string.home_rain_model_dry
    RainHeadline.RADAR_WET -> R.string.glance_rain_radar_wet
    RainHeadline.RADAR_NO_ECHO -> R.string.glance_rain_no_echo
    RainHeadline.WET -> R.string.glance_rain_wet
    RainHeadline.DRY -> R.string.glance_rain_dry
    RainHeadline.CONFLICT -> R.string.glance_rain_conflict
    RainHeadline.UNCERTAIN -> R.string.home_rain_uncertain
    RainHeadline.POSSIBLE -> R.string.home_rain_model_possible
    RainHeadline.UNAVAILABLE -> R.string.rain_quality_now_unknown
  })
  GlassTile(modifier.testTag("home_rain_overview")) {
    // Resolve ink inside the glass palette, including the shared canvas white foreground.
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      if (showCurrent) {
        Text(locationName, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        if (current != null && (current.temperatureC != null || current.kind != null)) {
          val temperature = current.temperatureC?.let { units.degrees(it) }
            ?: stringResource(R.string.home_rain_timeline_unknown)
          val condition = current.kind?.labelRes()?.let { stringResource(it) }
            ?: stringResource(R.string.home_rain_timeline_unknown)
          val description = stringResource(if (current.evidence.any { it.type == WeatherEvidenceType.MODEL })
            R.string.home_rain_current_model else R.string.home_rain_current, temperature, condition)
          Text(stringResource(R.string.glance_rain_current, temperature, condition),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description })
        }
      }
      val isConflictOrUncertain = headline in setOf(RainHeadline.CONFLICT, RainHeadline.UNCERTAIN) ||
        (forecastLeads && forecast.kind == RainForecastKind.UNCERTAIN)
      val isWetHeadline = headline.isWet ||
        (forecastLeads && forecast.kind == RainForecastKind.WET)
      Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isConflictOrUncertain) {
          FluidIcon(
            imageVector = FluidIcons.Warning,
            contentDescription = null,
            tint = WeatherColors.Warning,
            size = 24.dp,
          )
        } else {
          val icon = HomeRainPresentation.icon(brief, isWetHeadline, now, zone.zoneId)
          if (icon != null) {
            AnimatedWeatherIcon(kind = icon.kind, size = 28.dp, night = icon.night)
          } else {
            FluidIcon(
              imageVector = FluidIcons.WaterDrop,
              contentDescription = null,
              tint = colors.onSurfaceVariant,
              size = 24.dp,
            )
          }
        }
        Text(
          headlineText,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
          color = colors.onSurface,
          modifier = Modifier.weight(1f).semantics { heading() }.testTag("home_rain_headline"),
        )
      }
      if (forecastLeads) Text(stringResource(R.string.glance_rain_now_unknown),
        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
      // Col grafico lo dice gia' la sua frase, dallo stesso radar: «possibile arrivo» sopra «probabile dalle» farebbe due livelli.
      HomeRainPresentation.transition(brief, now)?.takeIf { shownNextHours == null }?.let { transition ->
        Text(stringResource(if (transition.arrival) R.string.home_rain_arrival else R.string.home_rain_end,
          TimeFormats.time(transition.startMillis, zone.zoneId, locale), TimeFormats.time(transition.endMillis, zone.zoneId, locale)),
          style = MaterialTheme.typography.titleSmall, color = colors.onSurface,
          modifier = Modifier.testTag("home_rain_transition"))
      }
      // No decorative chart for entirely missing data. Gaps within a useful forecast stay visible.
      if (shownNextHours != null) {
        // La timeline si ferma al primo buco: non ha tratti assenti, ne' da disegnare ne' da spiegare.
        NextHoursRainTimeline(shownNextHours, zone.zoneId, qualityDescription = rainForecastQuality(forecast.copy(hasGaps = false)))
        RainForecastMetrics(shownNextHours.peakPercent, shownNextHours.totalMm?.takeIf { it >= 0.05 }, gapsDrawn = false,
          totalDescription = R.string.next_hours_total)
      } else if (hasForecast) {
        RainTimeline(brief, now, zone.zoneId, forecast)
      }
    }
    // These actions sit on the weather glass. Use nested Liquid Glass on the sky canvas so nothing
    // drops an opaque rectangle inside the rain card; keep white foreground ink for plain actions.
    val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
    val canvas = LocalFluidCanvasBackdrop.current
    MaterialTheme(colorScheme = colors.copy(primary = colors.onSurface)) {
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        if (onOpenSummary != null) {
          if (canvas != null) {
            FluidGlassButton(
              text = stringResource(R.string.weather_summary_ui_title),
              onClick = onOpenSummary,
              backdrop = canvas,
              size = FluidGlassSize.Compact,
              grip = FluidPressGrip.YieldsToScroll,
              modifier = Modifier.testTag("home_summary_open"),
            )
          } else {
            FluidButton(
              text = stringResource(R.string.weather_summary_ui_title),
              onClick = onOpenSummary,
              style = FluidButtonStyle.Tinted,
              grip = FluidPressGrip.YieldsToScroll,
              modifier = Modifier.heightIn(min = 48.dp).testTag("home_summary_open"),
            )
          }
        }
        if (evidence.isNotEmpty() || limits.isNotEmpty()) {
          val expandedLabel = stringResource(if (sourcesExpanded) R.string.home_rain_sources_expanded else R.string.home_rain_sources_collapsed)
          FluidButton(text = stringResource(R.string.glance_rain_details), onClick = { sourcesExpanded = !sourcesExpanded },
            style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll,
            modifier = Modifier.heightIn(min = 48.dp).testTag("home_rain_sources_toggle").semantics { stateDescription = expandedLabel })
        }
      }
    }
    AnimatedVisibility(
      // Senza niente da spiegare non c'e' nemmeno il tasto per richiuderle.
      visible = sourcesExpanded && (evidence.isNotEmpty() || limits.isNotEmpty()),
      enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
      exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
    ) {
      RainSourceDetails(brief, evidence, limits, now, zone, locale)
    }
  }
}

@Composable
private fun RainTimeline(brief: WeatherBrief?, now: Long, zone: ZoneId,
  forecast: RainForecastPresentation) {
  val parts = HomeRainPresentation.timeline(brief, now)
  val locale = LocalConfiguration.current.locales[0]
  val units = rememberUnitFormatter()
  val colors = MaterialTheme.colorScheme
  val title = stringResource(R.string.rain_quality_forecast_title)
  val descriptions = parts.map { part ->
    val label = stringResource(when (part.period?.state) {
      PrecipitationState.WET -> R.string.home_rain_timeline_wet
      PrecipitationState.DRY -> R.string.home_rain_timeline_dry
      PrecipitationState.UNCERTAIN -> R.string.home_rain_timeline_uncertain
      else -> R.string.home_rain_timeline_unknown
    })
    val amount = part.period?.amountMm?.let { units.precipitation(it) }
    val probability = part.period?.probabilityPercent?.let { stringResource(R.string.rain_quality_probability_part, units.percent(it / 100.0)) }
    val interval = accessibleIntervalLabel(LocalContext.current.resources,
      part.interval.startMillis, part.interval.endMillis, zone, locale, now)
    val precision = part.period?.evidence.orEmpty().mapNotNull { it.temporalResolutionMillis }.distinct()
      .map { (it / 60_000L).toInt().coerceAtLeast(1) }.map { pluralStringResource(R.plurals.accessibility_resolution, it, it) }
    interval + ": " + (listOfNotNull(label, amount, probability) + precision).joinToString(" · ")
  }
  val quality = rainForecastQuality(forecast)
  val amountScale = parts.mapNotNull { it.period?.amountMm }.maxOrNull()?.takeIf { it > 0 }
  val hasRain = forecast.kind == RainForecastKind.WET
  val scaleDescription = if (hasRain && amountScale != null)
    stringResource(R.string.rain_quality_amount_bars, units.precipitation(amountScale)) else ""
  Column(Modifier.fillMaxWidth().padding(top = 4.dp).testTag("home_rain_timeline")
    .clearAndSetSemantics { contentDescription = listOf(title, quality,
      scaleDescription, descriptions.joinToString("; ")).filter { it.isNotBlank() }.joinToString(". ") },
    verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(if (hasRain) 40.dp else 12.dp)) {
      val baseline = size.height - 2.dp.toPx()
      parts.forEach { part ->
        val left = (part.interval.startMillis - now) / 3_600_000f * size.width
        val width = (part.interval.endMillis - part.interval.startMillis) / 3_600_000f * size.width
        val inset = minOf(2.dp.toPx(), width / 4)
        val start = left + inset
        val finish = left + width - inset
        val period = part.period
        val amount = period?.amountMm
        when {
          period == null -> drawLine(colors.onSurfaceVariant, Offset(start, baseline), Offset(finish, baseline),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 4.dp.toPx())))
          period.state == PrecipitationState.WET && amount != null && amountScale != null -> {
            val barHeight = ((amount / amountScale).toFloat() * (size.height - 5.dp.toPx())).coerceAtLeast(3.dp.toPx())
            val topY = baseline - barHeight
            drawRoundRect(
              brush = Brush.verticalGradient(
                colors = listOf(WeatherColors.RainLight, WeatherColors.Rain, WeatherColors.RainHeavy),
                startY = topY,
                endY = baseline,
              ),
              topLeft = Offset(start, topY),
              size = Size((finish - start).coerceAtLeast(0f), barHeight),
              cornerRadius = CornerRadius(3.dp.toPx()),
            )
          }
          else -> drawLine(
            if (period.state == PrecipitationState.DRY) WeatherColors.Positive.copy(alpha = 0.72f) else WeatherColors.Warning.copy(alpha = 0.72f),
            Offset(start, baseline),
            Offset(finish, baseline),
            strokeWidth = 3.dp.toPx(),
            cap = StrokeCap.Round,
          )
        }
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      listOf(now, now + 1_800_000L, now + 3_600_000L).forEach {
        Text(TimeFormats.time(it, zone, locale), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
      }
    }
  }
  RainForecastMetrics(forecast.maximumProbabilityPercent, forecast.totalAmountMm, gapsDrawn = forecast.hasGaps)
}

/** La risoluzione della previsione del brief e, se ha buchi, «dati parziali»: la parte di qualita' letta da TalkBack. */
@Composable
private fun rainForecastQuality(forecast: RainForecastPresentation): String {
  val resolution = forecast.resolutionMillis?.let { stringResource(R.string.rain_quality_resolution, rainResolution(it)) }
    ?: stringResource(R.string.rain_quality_resolution_unknown)
  val partial = stringResource(R.string.rain_quality_partial)
  return listOf(resolution, if (forecast.hasGaps) partial else "").filter { it.isNotBlank() }.joinToString(". ")
}

/**
 * I numeri sotto il grafico, tutti **del grafico che si vede**: la probabilita' massima, i millimetri e la chiave dei buchi,
 * solo se il grafico li disegna. Comuni alla barra a periodi e alla timeline.
 */
@Composable
private fun RainForecastMetrics(maximumProbabilityPercent: Double?, totalAmountMm: Double?, gapsDrawn: Boolean,
  @StringRes totalDescription: Int = R.string.rain_quality_total) {
  val units = rememberUnitFormatter()
  // Separate concise values from the chart's interval semantics so each metric is reachable.
  FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    maximumProbabilityPercent?.let {
      RainGlanceMetric(FluidIcons.WaterDrop, units.percent(it / 100.0),
        stringResource(R.string.rain_quality_probability, units.percent(it / 100.0)), "home_rain_probability")
    }
    totalAmountMm?.takeIf { it > 0 }?.let {
      RainGlanceMetric(FluidIcons.WaterDrop, units.precipitation(it),
        stringResource(totalDescription, units.precipitation(it)), "home_rain_amount")
    }
    if (gapsDrawn) RainGapKey()
  }
}

@Composable
private fun rainResolution(millis: Long): String = when {
  millis % 3_600_000L == 0L -> stringResource(R.string.rain_quality_hours, millis / 3_600_000L)
  millis % 60_000L == 0L -> stringResource(R.string.rain_quality_minutes, millis / 60_000L)
  else -> stringResource(R.string.rain_quality_seconds, millis / 1_000L)
}

/** Source clocks are separate rows; computation time is never called a source update. */
@Composable
private fun RainSourceDetails(brief: WeatherBrief?, evidence: List<WeatherEvidence>, limits: Set<WeatherEvidenceLimit>,
  now: Long, zone: ResolvedWeatherZone, locale: Locale) {
  val units = rememberUnitFormatter()
  val colors = MaterialTheme.colorScheme
  fun at(time: Long) = TimeFormats.dayTime(time, zone.zoneId, locale)
  Column(Modifier.fillMaxWidth().testTag("home_rain_sources_details"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    FluidHairline()
    Text(stringResource(R.string.rain_quality_zone, zone.zoneId.id), style = MaterialTheme.typography.labelMedium, color = colors.onSurface)
    if (zone.source == WeatherZoneSource.DEVICE_FALLBACK) SourceText(stringResource(R.string.home_rain_zone_fallback, zone.zoneId.id))
    evidence.groupBy { it.sourceId to it.type }.forEach { (key, sources) ->
      val type = stringResource(when (key.second) {
        WeatherEvidenceType.MODEL -> R.string.home_rain_source_model
        WeatherEvidenceType.RADAR_ESTIMATE -> R.string.home_rain_source_radar
        WeatherEvidenceType.MEASUREMENT -> R.string.home_rain_source_measurement
      })
      Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(vertical = 4.dp)) {
        Text("$type · ${key.first}", style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
        val times = sources.mapNotNull { it.sourceTimestampMillis }.distinct().sorted()
        SourceText(if (times.isEmpty()) stringResource(R.string.rain_quality_source_time_unknown)
          else stringResource(R.string.rain_quality_source_time, times.joinToString(" / ") { at(it) }))
        if (times.isNotEmpty() && sources.any { it.sourceTimestampMillis == null })
          SourceText(stringResource(R.string.rain_quality_source_time_unknown))
        sources.map { it.downloadedAtMillis }.distinct().forEach { downloaded ->
          SourceText(if (downloaded == null) stringResource(R.string.rain_quality_download_unknown)
            else stringResource(R.string.rain_quality_download_time, if (downloaded <= now)
              stringResource(R.string.rain_quality_source_age, at(downloaded), (now - downloaded) / 60_000L) else at(downloaded)))
        }
        val intervals = sources.mapNotNull { it.effectiveInterval }.distinct().sortedBy { it.startMillis }
        if (intervals.isNotEmpty()) SourceText(stringResource(R.string.rain_quality_intervals,
          intervals.joinToString(" / ") { at(it.startMillis) + "–" + TimeFormats.time(it.endMillis, zone.zoneId, locale) }))
        val resolutionLabels = sources.mapNotNull { it.temporalResolutionMillis }.distinct().sorted().map { rainResolution(it) }
        SourceText(if (resolutionLabels.isEmpty()) stringResource(R.string.rain_quality_resolution_unknown)
          else stringResource(R.string.rain_quality_source_resolution, resolutionLabels.joinToString(" / ")))
        val spatial = sources.mapNotNull { it.spatialResolutionMeters }.distinct()
        if (spatial.isNotEmpty()) SourceText(stringResource(R.string.rain_quality_source_space,
          spatial.joinToString(" / ") { units.distance(it / 1_000.0, decimals = 1) }))
      }
    }
    brief?.precipitation?.radarAvailability?.takeIf { it != RadarAvailability.AVAILABLE }?.let { radar ->
      SourceText(stringResource(when (radar) {
        RadarAvailability.OUTSIDE -> R.string.home_rain_radar_outside
        RadarAvailability.UNKNOWN -> R.string.home_rain_radar_unknown
        else -> R.string.home_rain_radar_unavailable
      }))
    }
    if (brief?.timeline?.any { it.role == PrecipitationPeriodRole.FORECAST } == true)
      SourceText(stringResource(R.string.rain_quality_forecast_notice))
    (limits + evidence.flatMap { it.limits }).mapNotNull { limit -> when (limit) {
      WeatherEvidenceLimit.STALE -> R.string.home_rain_stale
      WeatherEvidenceLimit.UNKNOWN_PROVENANCE -> R.string.routines_provenance_unknown
      WeatherEvidenceLimit.PARTIAL_COVERAGE -> R.string.routines_partial
      WeatherEvidenceLimit.LOCATION_MISMATCH -> R.string.routines_mismatch
      WeatherEvidenceLimit.MISSING_COORDINATES -> R.string.rain_quality_no_coordinates
      WeatherEvidenceLimit.POSSIBLY_INTERPOLATED -> R.string.rain_quality_interpolated
      WeatherEvidenceLimit.COARSE_TIME_RESOLUTION -> R.string.rain_quality_coarse_time
      WeatherEvidenceLimit.COARSE_SPATIAL_RESOLUTION -> R.string.rain_quality_coarse_space
      WeatherEvidenceLimit.CONFLICTING_SIGNALS -> R.string.home_rain_conflict_limit
      WeatherEvidenceLimit.TRANSITION_EXPIRED -> R.string.rain_quality_transition_expired
      WeatherEvidenceLimit.FUTURE_DIVERGENCE -> R.string.rain_quality_future_divergence
      WeatherEvidenceLimit.MODEL_ONLY -> if (brief?.timeline?.any { it.role == PrecipitationPeriodRole.FORECAST } == true) null else R.string.rain_quality_model_recent
      WeatherEvidenceLimit.RADAR_GROUND_UNCERTAINTY -> R.string.rain_quality_radar_recent
      WeatherEvidenceLimit.RADAR_UNAVAILABLE -> R.string.home_rain_radar_unavailable
      WeatherEvidenceLimit.RADAR_SUPPORT_UNKNOWN -> R.string.home_rain_radar_unknown
    } }.distinct().forEach { SourceText(stringResource(it)) }
  }
}

@Composable
private fun SourceText(text: String) {
  Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
