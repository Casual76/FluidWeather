package dev.pampa.fluidweather.feature.appwidget

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.background
import androidx.glance.color.ColorProvider as DayNightColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.unit.ColorProvider
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.antigravity.fluidengine.ui.theme.fluidColorScheme
import dev.antigravity.fluidengine.widget.EngineWidgetPalette
import dev.antigravity.fluidengine.widget.EngineWidgetShape
import dev.antigravity.fluidengine.widget.EngineWidgetTone
import dev.antigravity.fluidengine.widget.engineWidgetIsDark
import dev.antigravity.fluidengine.widget.engineWidgetTextStyle
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.feature.appwidget.R as WidgetR
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.labelRes
import kotlin.math.pow
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * Superficie e tavolozza cromatica del widget (D-06):
 * - [PaintedSky] (default): cielo atmosferico dipinto con testo bianco ad alto contrasto.
 * - [AppTheme]: superficie e colori derivati dal catalogo completo dell'app (`WeatherAccent.palettes`
 *   + `fluidColorScheme`), con badge scuro verificato per icone meteo multicolore e barre di
 *   temperatura con contrasto grafico garantito >= 3:1 su ogni combinazione di tema e accento.
 */
sealed interface WeatherWidgetSurface {
  data class PaintedSky(val bitmap: android.graphics.Bitmap) : WeatherWidgetSurface
  data class AppTheme internal constructor(
    val palette: EngineWidgetPalette,
    /** Badge scuro verificato dietro alle icone meteo multicolore (>= 4.5:1 su sole/nuvole/pioggia). */
    val iconBadge: ColorProvider,
    /** Traccia neutra della barra temperatura. */
    val rangeTrack: ColorProvider,
    /** Riempimento della barra temperatura con contrasto >= 3:1 contro traccia e superficie. */
    val rangeFill: ColorProvider,
    /** Colori risolti giorno/notte, utili per verifiche automatiche di contrasto. */
    internal val resolvedColors: ResolvedAppThemeColors,
  ) : WeatherWidgetSurface
}

internal data class ResolvedAppThemeColors(
  val dayBackground: ComposeColor,
  val nightBackground: ComposeColor,
  val dayOnSurface: ComposeColor,
  val nightOnSurface: ComposeColor,
  val dayIconBadge: ComposeColor,
  val nightIconBadge: ComposeColor,
  val dayRangeTrack: ComposeColor,
  val nightRangeTrack: ComposeColor,
  val dayRangeFill: ComposeColor,
  val nightRangeFill: ComposeColor,
)

internal fun relativeLuminance(color: ComposeColor): Double {
  fun channel(v: Float): Double =
    if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
  return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
}

internal fun contrastRatio(a: ComposeColor, b: ComposeColor): Double {
  val l1 = relativeLuminance(a)
  val l2 = relativeLuminance(b)
  val hi = maxOf(l1, l2)
  val lo = minOf(l1, l2)
  return (hi + 0.05) / (lo + 0.05)
}

internal fun ensureGraphicContrast(
  foreground: ComposeColor,
  against: List<ComposeColor>,
  isDark: Boolean,
  minRatio: Double = 3.2,
): ComposeColor {
  if (against.all { contrastRatio(foreground, it) >= minRatio }) return foreground
  val target = if (isDark) ComposeColor.White else ComposeColor(0xFF101318)
  var lo = 0f
  var hi = 1f
  var best = target
  repeat(14) {
    val mid = (lo + hi) * 0.5f
    val candidate = lerp(foreground, target, mid)
    if (against.all { contrastRatio(candidate, it) >= minRatio }) {
      best = candidate
      hi = mid
    } else {
      lo = mid
    }
  }
  return best
}

/**
 * Risolve lo schema Material del widget usando esattamente `WeatherAccent.palettes` come
 * `FluidWeatherTheme`, garantendo parita' anche per preferenze legacy salvate come `#rrggbb`.
 */
internal fun resolveWidgetColorScheme(
  context: Context,
  settings: EngineSettings,
  weatherAccent: AccentPreset?,
  launcherIsDark: Boolean,
): ColorScheme {
  val resolvedDark = engineWidgetIsDark(settings, launcherIsDark)
  val dynamic = if (
    settings.dynamicColorEnabled &&
    settings.accentMode == AccentMode.DYNAMIC &&
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
  ) {
    if (resolvedDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
  } else {
    null
  }
  return fluidColorScheme(
    settings = settings,
    isDark = resolvedDark,
    brand = weatherAccent ?: WeatherAccent.Amethyst,
    presets = WeatherAccent.palettes,
    dynamicScheme = dynamic,
  )
}

/** Costruisce la superficie «Tema app» con contrasto garantito giorno/notte su ogni preset. */
fun appThemeWidgetSurface(
  context: Context,
  settings: EngineSettings,
  weatherAccent: AccentPreset? = null,
): WeatherWidgetSurface.AppTheme {
  val dayScheme = resolveWidgetColorScheme(context, settings, weatherAccent, launcherIsDark = false)
  val nightScheme = resolveWidgetColorScheme(context, settings, weatherAccent, launcherIsDark = true)
  val dayIsDark = engineWidgetIsDark(settings, launcherIsDark = false)
  val nightIsDark = engineWidgetIsDark(settings, launcherIsDark = true)
  return appThemeWidgetSurfaceOf(dayScheme, nightScheme, dayIsDark, nightIsDark)
}

internal fun appThemeWidgetSurfaceOf(
  dayScheme: ColorScheme,
  nightScheme: ColorScheme,
  dayIsDark: Boolean,
  nightIsDark: Boolean,
): WeatherWidgetSurface.AppTheme {
  fun pair(select: ColorScheme.() -> ComposeColor): ColorProvider =
    DayNightColorProvider(day = dayScheme.select(), night = nightScheme.select())

  fun tone(container: ColorScheme.() -> ComposeColor, content: ColorScheme.() -> ComposeColor) =
    EngineWidgetTone(container = pair(container), content = pair(content))

  fun tintedTone(content: ColorScheme.() -> ComposeColor) = EngineWidgetTone(
    container = DayNightColorProvider(
      day = dayScheme.content().copy(alpha = 0.16f).compositeOver(dayScheme.surfaceContainerLow),
      night = nightScheme.content().copy(alpha = 0.16f).compositeOver(nightScheme.surfaceContainerLow),
    ),
    content = pair(content),
  )

  fun fixedTone(lightContent: ComposeColor, darkContent: ComposeColor) = EngineWidgetTone(
    container = DayNightColorProvider(
      day = lightContent.copy(alpha = 0.16f).compositeOver(dayScheme.surfaceContainerLow),
      night = darkContent.copy(alpha = 0.16f).compositeOver(nightScheme.surfaceContainerLow),
    ),
    content = DayNightColorProvider(day = lightContent, night = darkContent),
  )

  val palette = EngineWidgetPalette(
    background = pair { background },
    card = pair { surfaceContainerLow },
    hairline = DayNightColorProvider(
      day = dayScheme.onSurface.copy(alpha = 0.12f).compositeOver(dayScheme.background),
      night = nightScheme.onSurface.copy(alpha = 0.12f).compositeOver(nightScheme.background),
    ),
    onSurface = pair { onSurface },
    onSurfaceVariant = pair { onSurfaceVariant },
    accent = pair { primary },
    accentContainer = pair { primaryContainer },
    onAccentContainer = pair { onPrimaryContainer },
    attention = pair { error },
    primaryTone = tone({ primaryContainer }, { onPrimaryContainer }),
    secondaryTone = tone({ secondaryContainer }, { onSecondaryContainer }),
    warningTone = fixedTone(ComposeColor(0xFFB64000), ComposeColor(0xFFFFB74D)),
    dangerTone = tintedTone { error },
    successTone = fixedTone(ComposeColor(0xFF1B5E20), ComposeColor(0xFF81C784)),
    neutralTone = tone({ surfaceContainerHigh }, { onSurfaceVariant }),
  )

  // Badge scuro lievemente tinto con l'accento: assicura contrasto >= 5:1 contro sole giallo,
  // nuvola bianca/azzurra, pioggia e luna in tutti i temi e preset (inclusi Arancio e Verde in chiaro).
  fun badgeColor(scheme: ColorScheme): ComposeColor {
    val base = ComposeColor(0xFF1D2A3C)
    val tinted = scheme.primary.copy(alpha = 0.10f).compositeOver(base)
    return ensureGraphicContrast(
      foreground = tinted,
      against = IconHighlightSamples,
      isDark = false,
      minRatio = 4.8,
    )
  }

  fun trackColor(scheme: ColorScheme, isDark: Boolean): ComposeColor =
    scheme.onSurface.copy(alpha = if (isDark) 0.18f else 0.14f).compositeOver(scheme.background)

  fun fillColor(scheme: ColorScheme, track: ComposeColor, isDark: Boolean): ComposeColor =
    ensureGraphicContrast(
      foreground = scheme.primary,
      against = listOf(track, scheme.background),
      isDark = isDark,
      minRatio = 3.2,
    )

  val dayBadge = badgeColor(dayScheme)
  val nightBadge = badgeColor(nightScheme)
  val dayTrack = trackColor(dayScheme, dayIsDark)
  val nightTrack = trackColor(nightScheme, nightIsDark)
  val dayFill = fillColor(dayScheme, dayTrack, dayIsDark)
  val nightFill = fillColor(nightScheme, nightTrack, nightIsDark)

  return WeatherWidgetSurface.AppTheme(
    palette = palette,
    iconBadge = DayNightColorProvider(day = dayBadge, night = nightBadge),
    rangeTrack = DayNightColorProvider(day = dayTrack, night = nightTrack),
    rangeFill = DayNightColorProvider(day = dayFill, night = nightFill),
    resolvedColors = ResolvedAppThemeColors(
      dayBackground = dayScheme.background,
      nightBackground = nightScheme.background,
      dayOnSurface = dayScheme.onSurface,
      nightOnSurface = nightScheme.onSurface,
      dayIconBadge = dayBadge,
      nightIconBadge = nightBadge,
      dayRangeTrack = dayTrack,
      nightRangeTrack = nightTrack,
      dayRangeFill = dayFill,
      nightRangeFill = nightFill,
    ),
  )
}

/** Colori chiave dei vettori meteo (`ic_weather_*`): sole, pioggia, nuvola ombra, nuvola chiara. */
internal val IconHighlightSamples = listOf(
  ComposeColor(0xFFFFCF54), // sole
  ComposeColor(0xFF7BCCFF), // gocce di pioggia
  ComposeColor(0xFFC7D4E5), // bordo nuvola
  ComposeColor(0xFFFFFFFF), // nuvola
)

/** Compatibilita' con i punti che passano direttamente la bitmap del cielo dipinto. */
@Composable
fun WeatherWidgetContent(
  model: AppWidgetModel,
  units: UnitFormatter,
  nowMillis: Long,
  target: Intent,
  sky: android.graphics.Bitmap,
) = WeatherWidgetContent(model, units, nowMillis, target, WeatherWidgetSurface.PaintedSky(sky))

/** Production Glance content shared by the launcher, the showcase and the debug RemoteViews host. */
@Composable
fun WeatherWidgetContent(
  model: AppWidgetModel,
  units: UnitFormatter,
  nowMillis: Long,
  target: Intent,
  surface: WeatherWidgetSurface,
  /** Taglia del bucket responsive scelto dal launcher; in produzione coincide con `LocalSize.current`. */
  layoutSize: DpSize = LocalSize.current,
) {
  val resources = LocalContext.current.resources
  val density = WidgetDensity.of(layoutSize.width.value, layoutSize.height.value)
  val ink: ColorProvider = when (surface) {
    is WeatherWidgetSurface.PaintedSky -> ColorProvider(ComposeColor.White)
    is WeatherWidgetSurface.AppTheme -> surface.palette.onSurface
  }
  val secondary: ColorProvider = when (surface) {
    is WeatherWidgetSurface.PaintedSky -> ColorProvider(ComposeColor.White.copy(alpha = 0.85f))
    is WeatherWidgetSurface.AppTheme -> surface.palette.onSurfaceVariant
  }
  val separatorColor: ColorProvider = when (surface) {
    is WeatherWidgetSurface.PaintedSky -> ColorProvider(ComposeColor.White.copy(alpha = 0.22f))
    is WeatherWidgetSurface.AppTheme -> surface.palette.hairline
  }
  val iconBadge: ColorProvider? = (surface as? WeatherWidgetSurface.AppTheme)?.iconBadge
  val place = model.placeName ?: resources.getString(R.string.place_my_location)
  val condition = model.kind?.labelRes()?.let(resources::getString) ?: "\u2014"
  val age = widgetAgeMinutes(model.dataAtMillis, nowMillis)
  val ageText = when {
    age == null -> resources.getString(R.string.widget_quality_age_unknown)
    age < 60 -> resources.getString(R.string.widget_quality_age_minutes, age)
    age < 1440 -> resources.getString(R.string.widget_quality_age_hours, age / 60)
    else -> resources.getString(R.string.widget_quality_age_days, age / 1440)
  }
  val stale = age == null || age >= 90
  val validTime = if (model.usesHourlyForecast) model.forecastAtMillis?.let {
    resources.getString(
      R.string.widget_quality_valid_time,
      TimeFormats.time(it, model.zone, resources.configuration.locales[0]).replace(' ', NBSP),
    )
  } ?: resources.getString(R.string.widget_quality_valid_time_unknown) else null
  val temperature = model.temperatureC?.takeIf { it.isFinite() }?.let { units.degrees(it) } ?: "\u2014"
  val ruler = WidgetRuler(resources)
  val plan = planWeather(
    ruler, layoutSize, density,
    WeatherTexts(
      place = place, temperature = temperature, condition = condition, validTime = validTime,
      range = rangeText(model.todayMinC, model.todayMaxC, units), age = ageText, stale = stale,
      hours = model.hours.take(density.hourCount).map { hourDegrees(it, units) },
      hourNames = model.hours.take(density.hourCount).map { TimeFormats.hour(it.timestampMillis, model.zone, resources.configuration.locales[0]) },
      days = model.days.size,
    ),
    badge = if (iconBadge == null) 0f else 6f,
  )
  val backgroundModifier = when (surface) {
    is WeatherWidgetSurface.PaintedSky -> GlanceModifier.background(ImageProvider(surface.bitmap), contentScale = ContentScale.Crop)
    is WeatherWidgetSurface.AppTheme -> GlanceModifier.background(surface.palette.background)
  }
  Column(
    modifier = GlanceModifier.fillMaxSize()
      .then(backgroundModifier)
      .cornerRadius(EngineWidgetShape.Container)
      .padding(horizontal = density.padding.dp, vertical = density.verticalPadding(layoutSize.height.value).dp)
      .clickable(actionStartActivity(target)),
  ) {
    if (model.isEmpty) {
      Label(place, ink, 13f, FontWeight.Medium)
      Label("\u2014", ink, 32f)
      val explained = resources.getString(WidgetR.string.widget_reference_empty)
      val room = layoutSize.width.value - density.padding * 2
      Label(explained, secondary, WIDGET_LEAST_SP, maxLines = ruler.lines(explained, WIDGET_LEAST_SP, FontWeight.Normal, room) ?: 1)
      return@Column
    }
    // Il nome ha tutta la riga fino all'icona, e se serve due righe.
    plan.place?.let {
      Row(GlanceModifier.fillMaxWidth(), verticalAlignment = if (it.lines > 1) Alignment.Vertical.Top else Alignment.Vertical.CenterVertically) {
        Label(place, ink, it.sp, FontWeight.Medium, GlanceModifier.defaultWeight(), maxLines = it.lines)
        // Nella cella compatta 110x110 il badge mantiene l'ingombro originale di 14 dp.
        WeatherIcon(model.iconRes, if (density.compact) 14 else 22, iconBadge, preserveOuterSize = density.compact)
      }
    }
    if (density.compact) {
      Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        Label(temperature, ink, plan.heroSp, modifier = GlanceModifier.defaultWeight())
        if (plan.place == null) WeatherIcon(model.iconRes, 14, iconBadge, preserveOuterSize = true)
      }
      if (plan.status != null && validTime != null) Label(validTime, secondary, plan.status.sp)
      if (plan.range) RangeLine(model, units, ink)
      if (plan.ageBesideHero) Label(ageText, secondary, WIDGET_LEAST_SP)
    } else {
      Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        Label(temperature, ink, plan.heroSp)
        Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.Horizontal.End) {
          plan.status?.let {
            Label(
              validTime ?: condition,
              ink,
              it.sp,
              modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity(widgetIntent(target, HomeWidget.NOWCAST))),
              maxLines = it.lines,
              align = TextAlign.End,
            )
          }
          if (plan.range) RangeLine(model, units, secondary)
          if (plan.ageBesideHero) Label(ageText, secondary, WIDGET_LEAST_SP)
        }
      }
      if (plan.hourCount > 0) {
        Spacer(GlanceModifier.height(plan.gapDp.dp))
        Separator(separatorColor)
        Spacer(GlanceModifier.height(plan.gapDp.dp))
        HourStrip(model, units, ink, secondary, iconBadge, target, plan)
      }
      if (plan.dayCount > 0) {
        Column(GlanceModifier.fillMaxWidth()) {
          Spacer(GlanceModifier.height(plan.gapDp.dp))
          Separator(separatorColor)
          val days = model.days.take(plan.dayCount)
          val domain = widgetRangeDomain(days)
          val names = days.map { it.date.format(java.time.format.DateTimeFormatter.ofPattern("EEE", resources.configuration.locales[0])) }
          val lows = days.map { day -> day.minC?.takeIf(Double::isFinite)?.let(units::degrees) ?: "\u2014" }
          val highs = days.map { day -> day.maxC?.takeIf(Double::isFinite)?.let(units::degrees) ?: "\u2014" }
          // Le colonne sono larghe quanto la loro scritta piu' lunga: «mar» e «mer» restano due giorni diversi.
          val nameWidth = names.maxOf { ruler.width(it, WIDGET_LEAST_SP, FontWeight.Medium) } + 6f
          val lowWidth = lows.maxOf { ruler.width(it, WIDGET_LEAST_SP) } + 6f
          val highWidth = highs.maxOf { ruler.width(it, WIDGET_LEAST_SP) }
          val rowHeight = maxOf(28f, ruler.height(WIDGET_LEAST_SP))
          val bar = layoutSize.width.value - density.padding * 2 - nameWidth - lowWidth - highWidth - (if (iconBadge == null) 18 else 24) - 4 - 6
          days.forEachIndexed { index, day ->
            Row(
              GlanceModifier.fillMaxWidth().height(rowHeight.dp)
                .clickable(actionStartActivity(widgetIntent(target, HomeWidget.DAILY))),
              verticalAlignment = Alignment.Vertical.CenterVertically,
            ) {
              Label(names[index], ink, WIDGET_LEAST_SP, FontWeight.Medium, GlanceModifier.width(nameWidth.dp))
              WeatherIcon(day.iconRes, 18, iconBadge)
              Spacer(GlanceModifier.width(4.dp))
              Label(lows[index], secondary, WIDGET_LEAST_SP, modifier = GlanceModifier.width(lowWidth.dp))
              RangeBar(day, domain, surface, bar.coerceAtLeast(2f), GlanceModifier.defaultWeight())
              Spacer(GlanceModifier.width(6.dp))
              Label(highs[index], ink, WIDGET_LEAST_SP, modifier = GlanceModifier.width(highWidth.dp))
            }
          }
        }
      }
      // A short age only: full source/timestamps stay in app details.
      if (plan.footer) {
        Spacer(GlanceModifier.defaultWeight())
        Label(ageText, if (stale) ink else secondary, WIDGET_LEAST_SP, if (stale) FontWeight.Medium else FontWeight.Normal)
      }
    }
  }
}

@Composable
private fun Label(
  text: String,
  color: ColorProvider,
  size: Float,
  weight: FontWeight = FontWeight.Normal,
  modifier: GlanceModifier = GlanceModifier,
  maxLines: Int = 1,
  align: TextAlign? = null,
) = Text(
  text,
  modifier = modifier,
  style = engineWidgetTextStyle(color = color, size = size.sp, weight = weight).copy(textAlign = align),
  maxLines = maxLines,
)

@Composable
internal fun WeatherIcon(
  icon: Int,
  size: Int,
  badge: ColorProvider?,
  preserveOuterSize: Boolean = false,
) {
  if (badge == null) {
    Image(
      provider = ImageProvider(icon),
      contentDescription = null,
      modifier = GlanceModifier.size(size.dp),
    )
  } else {
    val outer = if (preserveOuterSize) size else size + if (size <= 16) 4 else 6
    val inner = if (preserveOuterSize) (size - 3).coerceAtLeast(10) else size
    Box(
      modifier = GlanceModifier.size(outer.dp),
      contentAlignment = Alignment.Center,
    ) {
      // Drawable ovale tinto via ColorFilter: resta circolare anche su Android 8-11 (API 26-30),
      // dove Glance ignora `cornerRadius`.
      Image(
        provider = ImageProvider(WidgetR.drawable.widget_badge_circle),
        contentDescription = null,
        colorFilter = ColorFilter.tint(badge),
        modifier = GlanceModifier.fillMaxSize(),
      )
      Image(
        provider = ImageProvider(icon),
        contentDescription = null,
        modifier = GlanceModifier.size(inner.dp),
      )
    }
  }
}

@Composable
private fun RangeLine(model: AppWidgetModel, units: UnitFormatter, ink: ColorProvider) {
  Label(rangeText(model.todayMinC, model.todayMaxC, units), ink, WIDGET_LEAST_SP)
}

private fun rangeText(min: Double?, max: Double?, units: UnitFormatter): String =
  "\u2191${max?.takeIf { it.isFinite() }?.let { units.degrees(it) } ?: "\u2014"}  \u2193${min?.takeIf { it.isFinite() }?.let { units.degrees(it) } ?: "\u2014"}"

private fun hourDegrees(hour: AppWidgetHour, units: UnitFormatter): String = hour.temperatureC?.takeIf { it.isFinite() }?.let { units.degrees(it) } ?: "\u2014"

@Composable
private fun HourStrip(
  model: AppWidgetModel,
  units: UnitFormatter,
  ink: ColorProvider,
  secondary: ColorProvider,
  iconBadge: ColorProvider?,
  target: Intent,
  plan: WeatherPlan,
) {
  val locale = LocalContext.current.resources.configuration.locales[0]
  Row(
    GlanceModifier.fillMaxWidth().clickable(actionStartActivity(widgetIntent(target, HomeWidget.HOURLY))),
  ) {
    model.hours.take(plan.hourCount).forEach { hour ->
      Column(GlanceModifier.defaultWeight(), horizontalAlignment = Alignment.Horizontal.CenterHorizontally) {
        Label(TimeFormats.hour(hour.timestampMillis, model.zone, locale), secondary, WIDGET_LEAST_SP)
        Spacer(GlanceModifier.height(plan.gapDp.dp))
        WeatherIcon(hour.iconRes, 20, iconBadge)
        Spacer(GlanceModifier.height(plan.gapDp.dp))
        Label(hourDegrees(hour, units), ink, plan.hourSp, FontWeight.Medium)
      }
    }
  }
}

private fun widgetIntent(base: Intent, widget: HomeWidget): Intent {
  val placeId = when (val destination = AppDeepLink.parse(base.data)) {
    is AppDestination.Home -> destination.placeId
    is AppDestination.Widget -> destination.placeId
    else -> null
  }
  return Intent(base).setData(AppDeepLink.uri(AppDestination.Widget(widget, placeId)))
}

@Composable
private fun Separator(color: ColorProvider) = Box(
  GlanceModifier.fillMaxWidth().height(1.dp).background(color),
) {}

/**
 * I colori della barra di un giorno, dalla scala della temperatura dell'app: un tratto ogni 6 dp, al piu' otto (una riga di
 * Glance porta dieci figli).
 */
internal fun widgetRangeColors(minC: Double, maxC: Double, widthDp: Float): List<ComposeColor> {
  val count = (widthDp / 6f).toInt().coerceIn(1, 8)
  return List(count) { TemperatureColors.at(minC + (maxC - minC) * (it + 0.5) / count) }
}

/** Vector-like Glance boxes: no per-size or per-day bitmap allocation. */
@Composable
private fun RangeBar(
  day: AppWidgetDay,
  domain: ClosedFloatingPointRange<Double>?,
  surface: WeatherWidgetSurface,
  /** Quanto resta alla barra, in dp, fra i numeri. */
  width: Float,
  modifier: GlanceModifier,
) {
  Box(modifier.height(7.dp), contentAlignment = Alignment.CenterStart) {
    val line = GlanceModifier.fillMaxWidth().height(5.dp)
    when (surface) {
      is WeatherWidgetSurface.PaintedSky -> Image(
        provider = ImageProvider(WidgetR.drawable.widget_temperature_track),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = line,
      )
      is WeatherWidgetSurface.AppTheme -> Tinted(WidgetR.drawable.widget_pill_mask, surface.rangeTrack, line)
    }
    val low = day.minC
    val high = day.maxC
    val fractions = widgetRangeFractions(day, domain)
    if (fractions != null && low != null && high != null) {
      Row(GlanceModifier.fillMaxWidth()) {
        val barWidth = (width * (fractions.second - fractions.first)).coerceAtLeast(4f).coerceAtMost(width)
        val offset = (width * fractions.first).coerceAtMost(width - barWidth)
        if (offset > 0f) Spacer(GlanceModifier.width(offset.dp))
        Box(GlanceModifier.width(barWidth.dp).height(7.dp), contentAlignment = Alignment.Center) {
          // Sul tema chiaro il giallo si perderebbe nel fondo, e sul cielo di giorno il rosso e il viola: la barra ha un bordo scuro,
          // sul tema quello delle icone, sul cielo quello delle barre dell'app, e tiene i suoi colori.
          when (surface) {
            is WeatherWidgetSurface.PaintedSky -> Image(
              provider = ImageProvider(WidgetR.drawable.widget_bar_rim),
              contentDescription = null,
              contentScale = ContentScale.FillBounds,
              modifier = GlanceModifier.fillMaxSize(),
            )
            is WeatherWidgetSurface.AppTheme -> Tinted(WidgetR.drawable.widget_pill_mask, surface.iconBadge, GlanceModifier.fillMaxSize())
          }
          Row {
            val colors = widgetRangeColors(low, high, barWidth)
            colors.forEachIndexed { index, color ->
              val mask = when {
                colors.size == 1 -> WidgetR.drawable.widget_pill_mask
                index == 0 -> WidgetR.drawable.widget_bar_start_mask
                index == colors.lastIndex -> WidgetR.drawable.widget_bar_end_mask
                else -> WidgetR.drawable.widget_bar_middle_mask
              }
              Tinted(mask, ColorProvider(color), GlanceModifier.width(((barWidth - 2) / colors.size).dp).height(5.dp))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun Tinted(mask: Int, color: ColorProvider, modifier: GlanceModifier) = Image(
  provider = ImageProvider(mask),
  contentDescription = null,
  contentScale = ContentScale.FillBounds,
  colorFilter = ColorFilter.tint(color),
  modifier = modifier,
)
