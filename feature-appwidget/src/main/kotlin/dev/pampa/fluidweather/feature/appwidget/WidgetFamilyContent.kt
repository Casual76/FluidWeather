package dev.pampa.fluidweather.feature.appwidget

import android.content.res.Resources
import androidx.compose.runtime.Composable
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
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.unit.ColorProvider
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle
import dev.antigravity.fluidengine.widget.EngineWidgetGauge
import dev.antigravity.fluidengine.widget.EngineWidgetPalette
import dev.antigravity.fluidengine.widget.EngineWidgetShape
import dev.antigravity.fluidengine.widget.EngineWidgetTone
import dev.antigravity.fluidengine.widget.engineWidgetTextStyle
import dev.antigravity.fluidengine.widget.resolveEngineWidgetLayout
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.SeaLevelPressureRange
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.feature.appwidget.R as WidgetR
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.WidgetSharedRainFormatter
import dev.pampa.fluidweather.strings.labelRes
import java.time.ZoneId
import java.util.Locale
import androidx.compose.ui.graphics.Color as ComposeColor

// Ondata 2c-3 · Le composable Glance della famiglia Widget 4.0. Stessi due stili del widget di oggi (il cielo dipinto
// con l'inchiostro bianco, o la tavolozza dell'app), stessi testi della Home, nessuna lista pigra e nessun trabocco
// nascosto: ogni taglia ha il suo budget scritto qui, e le prove ne misurano l'altezza naturale.

/** I colori della famiglia per una superficie, risolti una volta. */
internal data class FamilyInk(
  val ink: ColorProvider,
  val secondary: ColorProvider,
  /** Le barre con la pioggia probabile: contrasto grafico >= 3:1 sul fondo. */
  val wetBar: ColorProvider,
  /** Le barre asciutte o incerte: alte quanto la probabilita', nell'inchiostro secondario. */
  val softBar: ColorProvider,
  /** Il velo dietro la finestra asciutta. */
  val band: ColorProvider,
  /** La tavolozza per il quadrante dell'engine. */
  val gauge: EngineWidgetPalette,
  /** Il colore del valore sul quadrante: contrasto grafico >= 3:1 sul fondo (l'accento puro non lo garantisce). */
  val gaugeTone: ColorProvider,
  /** Il tondo scuro dietro le icone a colori, sulle superfici chiare. */
  val iconBadge: ColorProvider?,
  val background: GlanceModifier,
)

/** Sul cielo dipinto tutto e' bianco: il velo di [SkyScene] tiene il contrasto, come nel widget di oggi. */
private val SkyWhite = ColorProvider(ComposeColor.White)
private val SkySecondary = ColorProvider(ComposeColor.White.copy(alpha = 0.85f))
private val SkySoftBar = ColorProvider(ComposeColor.White.copy(alpha = 0.62f))
private val SkyBand = ColorProvider(ComposeColor.White.copy(alpha = 0.16f))
private val SkyHairline = ColorProvider(ComposeColor.White.copy(alpha = 0.22f))

/** La tavolozza del quadrante sul cielo: l'arco e il numero bianchi, i toni fissi chiari che si leggono sul velo scuro. */
internal val SkyGaugePalette: EngineWidgetPalette by lazy {
  fun tone(content: ComposeColor) = EngineWidgetTone(ColorProvider(content.copy(alpha = 0.2f)), ColorProvider(content))
  EngineWidgetPalette(
    background = ColorProvider(ComposeColor.Transparent),
    card = SkyBand,
    hairline = SkyHairline,
    onSurface = SkyWhite,
    onSurfaceVariant = SkySecondary,
    accent = SkyWhite,
    accentContainer = SkyBand,
    onAccentContainer = SkyWhite,
    attention = ColorProvider(FamilyColors.SkyWarning),
    primaryTone = tone(ComposeColor.White),
    secondaryTone = tone(ComposeColor.White),
    warningTone = tone(FamilyColors.SkyWarning),
    dangerTone = tone(FamilyColors.SkyDanger),
    successTone = tone(ComposeColor.White),
    neutralTone = tone(ComposeColor.White),
  )
}

/** I due toni fissi del cielo: chiari, perche' stanno sul velo scuro di [SkyScene]. */
internal object FamilyColors {
  val SkyWarning = ComposeColor(0xFFFFCC80)
  val SkyDanger = ComposeColor(0xFFFFB4A9)
}

internal fun familyInk(surface: WeatherWidgetSurface): FamilyInk = when (surface) {
  is WeatherWidgetSurface.PaintedSky -> FamilyInk(
    ink = SkyWhite,
    secondary = SkySecondary,
    wetBar = SkyWhite,
    softBar = SkySoftBar,
    band = SkyBand,
    gauge = SkyGaugePalette,
    gaugeTone = SkyWhite,
    iconBadge = null,
    background = GlanceModifier.background(ImageProvider(surface.bitmap), contentScale = ContentScale.Crop),
  )
  is WeatherWidgetSurface.AppTheme -> FamilyInk(
    ink = surface.palette.onSurface,
    secondary = surface.palette.onSurfaceVariant,
    wetBar = surface.rangeFill,
    softBar = surface.palette.onSurfaceVariant,
    band = surface.rangeTrack,
    gauge = surface.palette,
    gaugeTone = surface.rangeFill,
    iconBadge = surface.iconBadge,
    background = GlanceModifier.background(surface.palette.background),
  )
}

/** Cosa sta nel widget della pioggia a una taglia e a una grandezza del carattere, e quanto resta alle barre. */
internal data class RainPlan(
  /** Il posto e l'eta' in testa (solo da 4×2 in su, finche' c'e' posto). */
  val header: Boolean,
  val summaryLines: Int,
  /** L'eta' in una riga sua: quando i dati sono vecchi e la testa non c'e'. */
  val ageRow: Boolean,
  /** La nota «orari nel fuso del dispositivo», quando serve e c'e' posto. */
  val note: Boolean,
  /** Gli orari sotto le barre. */
  val axis: Boolean,
  val trackDp: Float,
  /** La stima dell'altezza di tutto, margini compresi. */
  val estimatedHeightDp: Float,
)

/** Il budget verticale della pioggia: quanto resta per le barre dopo testi e margini, alla grandezza del carattere. */
internal object RainWidgetLayout {
  const val MIN_TRACK_DP: Float = 14f
  const val MAX_TRACK_DP: Float = 72f

  /** Da qui in su il carattere e' «grande» (il 200% di Android): ogni widget tiene solo le righe essenziali. */
  const val LARGE_FONT_SCALE: Float = 1.6f

  /**
   * Un testo di [sp] occupa al piu' 1,5 volte la sua grandezza (Roboto col margine del carattere, che Glance lascia
   * acceso, misurato a 1,45 nelle prove), moltiplicata per la scala del carattere di sistema. Per eccesso: da Android 14
   * i testi grandi crescono meno della scala, e meglio una barra piu' bassa che un taglio.
   */
  fun lineDp(sp: Float, fontScale: Float): Float = sp * 1.5f * fontScale.coerceAtLeast(1f)

  /**
   * Il piano: si parte da tutto e, finche' le barre non hanno almeno [MIN_TRACK_DP], si rinuncia nell'ordine alla nota del
   * fuso, alla testa (l'eta' scende allora in una riga sua), agli orari sotto le barre e alla seconda riga della frase, che
   * dice l'ora e quanto e' certa. La frase e le barre restano sempre; l'eta' dei dati vecchi pure. [axisFits]: se gli orari
   * non stanno in larghezza, il loro posto e' della frase.
   */
  fun plan(widthDp: Float, heightDp: Float, fontScale: Float, stale: Boolean, note: Boolean = false, axisFits: Boolean = true): RainPlan {
    val wide = widthDp >= RainBarSpan.WIDE_MIN_WIDTH_DP
    val padding = if (wide) 20f else 16f
    val summarySp = if (wide) 14f else 12f
    var header = wide
    var lines = if (wide) 1 else 2
    var withNote = note
    var axis = axisFits
    fun ageRow() = stale && !header
    fun rows(): Float = padding +
      (if (header) lineDp(11f, fontScale) + 2f else 0f) +
      lineDp(summarySp, fontScale) * lines +
      (if (ageRow()) lineDp(WIDGET_LEAST_SP, fontScale) else 0f) +
      (if (withNote) lineDp(WIDGET_LEAST_SP, fontScale) else 0f) +
      (if (axis) lineDp(WIDGET_LEAST_SP, fontScale) + 2f else 0f)
    fun tight() = rows() + MIN_TRACK_DP > heightDp
    if (tight()) withNote = false
    if (tight()) header = false
    if (tight()) axis = false
    if (tight()) lines = 1
    val track = (heightDp - rows()).coerceIn(MIN_TRACK_DP, MAX_TRACK_DP)
    return RainPlan(header, lines, ageRow(), withNote, axis, track, rows() + track)
  }
}

@Composable
internal fun FamilyText(
  text: String,
  color: ColorProvider,
  size: Float,
  weight: FontWeight = FontWeight.Normal,
  modifier: GlanceModifier = GlanceModifier,
  maxLines: Int = 1,
) = Text(
  text = text,
  modifier = modifier,
  style = engineWidgetTextStyle(color = color, size = size.sp, weight = weight),
  maxLines = maxLines,
)

/** «12 min fa», «3 h fa»: le parole del widget di oggi. */
internal fun widgetAgeText(resources: Resources, ageMinutes: Long?): String = when {
  ageMinutes == null -> resources.getString(R.string.widget_quality_age_unknown)
  ageMinutes < 60 -> resources.getString(R.string.widget_quality_age_minutes, ageMinutes)
  ageMinutes < 1440 -> resources.getString(R.string.widget_quality_age_hours, ageMinutes / 60)
  else -> resources.getString(R.string.widget_quality_age_days, ageMinutes / 1440)
}

/** Una frase gia' scelta, con gli orari nel fuso del posto; o la frase del brief di adesso, la stessa della Home. */
internal fun WidgetLine.text(resources: Resources, zone: ZoneId, locale: Locale): String =
  headline?.let { WidgetSharedRainFormatter.headline(resources, it) }
    ?: resources.getString(res, *times.map { TimeFormats.time(it, zone, locale) }.toTypedArray())

private fun locale(resources: Resources): Locale = resources.configuration.locales[0]

/** La frase piu' completa che sta intera nel suo posto, con la goccia davanti se da sola non direbbe di che cosa parla. */
@Composable
private fun RainWords(
  phrases: List<RainPhrase>,
  ruler: WidgetRuler,
  color: ColorProvider,
  size: Float,
  weight: FontWeight,
  widthDp: Float,
  aged: Boolean = false,
  rows: (Float) -> Int,
) {
  val fitted = ruler.fit(phrases, size, weight, widthDp, aged = aged, rows = rows) ?: FittedPhrase(phrases.last(), WIDGET_LEAST_SP, 1)
  val drop = fitted.phrase.drop
  if (drop == null) {
    FamilyText(fitted.phrase.text, color, fitted.sp, weight, maxLines = fitted.lines)
    return
  }
  Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
    Image(ImageProvider(drop), contentDescription = null, colorFilter = ColorFilter.tint(color), modifier = GlanceModifier.size(ruler.drop(fitted.sp).dp))
    Spacer(GlanceModifier.width(DROP_GAP.dp))
    FamilyText(fitted.phrase.text, color, fitted.sp, weight, maxLines = fitted.lines)
  }
}

@Composable
private fun FamilyRoot(
  ink: FamilyInk,
  bundle: WidgetFamilyBundle,
  target: HomeWidget?,
  description: String,
  horizontalPadding: Float,
  verticalPadding: Float,
  content: @Composable () -> Unit,
) {
  Box(
    modifier = GlanceModifier.fillMaxSize()
      .then(ink.background)
      .cornerRadius(EngineWidgetShape.Container)
      .padding(horizontal = horizontalPadding.dp, vertical = verticalPadding.dp)
      .semantics { contentDescription = description }
      .clickable(actionStartActivity(bundle.target(target))),
  ) {
    content()
  }
}

// ------------------------------------------------------------------------------------ pioggia prossima ora

/**
 * «Pioggia prossima ora»: le barre della timeline della Home (l'ora a 5 minuti nella cella stretta, le 2 ore a 10 da 4×2
 * in su), la finestra asciutta velata, la frase della Home, gli orari veri sull'asse (il widget non e' vivo: «fra 10
 * minuti» invecchierebbe, «14:35» no) e l'eta' quando i dati sono vecchi. Le righe seguono [RainWidgetLayout.plan].
 */
@Composable
internal fun RainNextHourContent(bundle: WidgetFamilyBundle, layoutSize: DpSize = LocalSize.current) {
  val resources = LocalContext.current.resources
  val locale = locale(resources)
  val fontScale = resources.configuration.fontScale
  val large = fontScale >= RainWidgetLayout.LARGE_FONT_SCALE
  val wide = layoutSize.width.value >= RainBarSpan.WIDE_MIN_WIDTH_DP
  val span = RainBarSpan.forWidth(layoutSize.width.value)
  val model = bundle.models.rain.getValue(span)
  val ink = familyInk(bundle.surfaces.getValue(tierFor(layoutSize)))
  val zone = bundle.zone
  val age = widgetAgeText(resources, model.ageMinutes)
  val headlineText = model.headline?.let { WidgetSharedRainFormatter.headline(resources, it) }
  val title = resources.getString(R.string.widget_rain_label)
  val zoneNote = zoneNote(resources, bundle)
  val description = buildList {
    add(listOfNotNull(title, bundle.models.placeName).joinToString(", "))
    headlineText?.let(::add)
    add(model.spokenLine.text(resources, zone, locale))
    if (model.available) {
      add(
        resources.getString(
          R.string.widget_rain_bars_a11y,
          TimeFormats.time(model.bars.first().timestampMillis, zone, locale),
          TimeFormats.time(model.bars.last().timestampMillis + span.barMinutes * 60_000L, zone, locale),
        ),
      )
    }
    zoneNote?.let(::add)
    if (model.dataAtMillis != null) add(resources.getString(R.string.widget_age_a11y, age))
  }.joinToString(". ")
  // La larghezza utile delle frasi: la cella meno i margini.
  val textWidth = layoutSize.width.value - 2 * (if (wide) 12f else 8f)
  val ruler = WidgetRuler(resources)
  val axis = if (model.available) rainAxis(model, span, zone, locale, textWidth, ruler) else emptyList()
  val plan = RainWidgetLayout.plan(
    widthDp = layoutSize.width.value,
    heightDp = layoutSize.height.value,
    fontScale = fontScale,
    stale = model.stale,
    note = zoneNote != null && layoutSize.height.value >= 150f,
    axisFits = axis.isNotEmpty(),
  )
  val words: @Composable (WidgetLine, (Float) -> Int) -> Unit = { line, rows ->
    RainWords(line.phrases(resources, zone, locale, bundle.nowMillis), ruler, ink.ink, if (wide) 14f else 12f, FontWeight.Bold, textWidth, aged = model.stale, rows = rows)
  }
  FamilyRoot(ink, bundle, familyTapTarget(FamilyWidget.RAIN), description, if (wide) 12f else 8f, if (wide) 10f else 8f) {
    Column(GlanceModifier.fillMaxSize()) {
      if (plan.header) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
          val heading = bundle.models.placeName ?: title
          FamilyText(heading, ink.secondary, 11f, FontWeight.Medium, GlanceModifier.defaultWeight())
          // L'eta' dei dati freschi non toglie lettere al nome del posto.
          if (model.dataAtMillis != null && (model.stale || ruler.width(heading, 11f, FontWeight.Medium) + 6f + ruler.width(age, WIDGET_LEAST_SP) <= textWidth)) {
            Spacer(GlanceModifier.width(6.dp))
            FamilyText(age, if (model.stale) ink.ink else ink.secondary, WIDGET_LEAST_SP, if (model.stale) FontWeight.Medium else FontWeight.Normal)
          }
        }
        Spacer(GlanceModifier.height(2.dp))
      }
      if (!model.available) {
        // Senza barre: la previsione del brief o lo stato di adesso, e (col carattere normale) perche' non ci sono barre.
        val now = model.headline?.let { WidgetLine(0, headline = it) }
        val ageRow = if (!plan.header && model.dataAtMillis != null && (model.stale || !large)) ruler.height(WIDGET_LEAST_SP) else 0f
        // Senza barre il posto e' delle parole: due righe se ci stanno, misurate.
        words(now ?: model.line) { sp -> if (!wide && ruler.height(sp, 2) + ageRow <= layoutSize.height.value - 16f) 2 else 1 }
        if (now != null && !large) {
          RainWords(model.line.phrases(resources, zone, locale, bundle.nowMillis), ruler, ink.secondary, WIDGET_LEAST_SP, FontWeight.Normal, textWidth) { 1 }
        }
        if (ageRow > 0f) FamilyText(age, ink.secondary, WIDGET_LEAST_SP)
        if (plan.note && zoneNote != null) FamilyText(zoneNote, ink.secondary, WIDGET_LEAST_SP)
        return@Column
      }
      words(model.line) { plan.summaryLines }
      if (plan.ageRow) FamilyText(age, ink.ink, WIDGET_LEAST_SP, FontWeight.Medium)
      if (plan.note && zoneNote != null) FamilyText(zoneNote, ink.secondary, WIDGET_LEAST_SP)
      Spacer(GlanceModifier.defaultWeight())
      RainBars(model, ink, plan.trackDp)
      if (plan.axis) {
        Spacer(GlanceModifier.height(2.dp))
        RainAxis(axis, ink)
      }
    }
  }
}

/**
 * Dodici posti in due gruppi da sei: ogni contenitore di Glance resta sotto i suoi dieci figli, e Glance sa dividere la riga
 * solo in parti uguali. I posti dello stesso tratto si toccano e fanno una barra sola. Se la timeline finisce prima, i posti
 * che mancano restano vuoti: l'asse e' il tempo, non i dati.
 */
@Composable
private fun RainBars(model: RainWidgetModel, ink: FamilyInk, trackDp: Float) {
  val slots: List<RainBar?> = model.bars.take(RainWidgetModels.BAR_COUNT) +
    List((RainWidgetModels.BAR_COUNT - model.bars.size).coerceAtLeast(0)) { null }
  val half = RainWidgetModels.BAR_COUNT / 2
  Row(GlanceModifier.fillMaxWidth().height(trackDp.dp)) {
    listOf(0 until half, half until slots.size).forEach { group ->
      Row(GlanceModifier.defaultWeight().fillMaxHeight()) {
        group.forEach { index ->
          val bar = slots[index]
          if (bar == null) {
            Spacer(GlanceModifier.defaultWeight().fillMaxHeight())
            return@forEach
          }
          Column(
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
              .then(if (bar.inDryWindow) GlanceModifier.background(ink.band) else GlanceModifier),
            verticalAlignment = Alignment.Vertical.Bottom,
          ) {
            val first = slots.getOrNull(index - 1)?.block != bar.block
            val last = slots.getOrNull(index + 1)?.block != bar.block
            Box(GlanceModifier.fillMaxWidth().height((trackDp * bar.heightFraction).coerceAtLeast(2f).dp)
              .padding(start = if (first) 1.5.dp else 0.dp, end = if (last) 1.5.dp else 0.dp)) {
              // La maschera arrotondata tinta: gli angoli restano anche su Android 8-11, dove cornerRadius non c'e'.
              Image(
                provider = ImageProvider(when {
                  first && last -> WidgetR.drawable.widget_pill_mask
                  first -> WidgetR.drawable.widget_bar_start_mask
                  last -> WidgetR.drawable.widget_bar_end_mask
                  else -> WidgetR.drawable.widget_bar_middle_mask
                }),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = ColorFilter.tint(if (bar.state == NextHoursState.WET) ink.wetBar else ink.softBar),
                modifier = GlanceModifier.fillMaxSize(),
              )
            }
          }
        }
      }
    }
  }
}

/** Gli orari veri sotto le barre: inizio, meta' e fine, o quanti ne stanno senza toccarsi. */
private fun rainAxis(model: RainWidgetModel, span: RainBarSpan, zone: ZoneId, locale: Locale, widthDp: Float, ruler: WidgetRuler): List<String> {
  val first = model.bars.first().timestampMillis
  val end = first + span.horizonMinutes * 60_000L
  val all = listOf(first, first + (end - first) / 2, end).map { TimeFormats.time(it, zone, locale) }
  return listOf(all, listOf(all.first(), all.last())).firstOrNull { times ->
    times.sumOf { ruler.width(it, WIDGET_LEAST_SP).toDouble() } + AXIS_GAP * (times.size - 1) <= widthDp
  }.orEmpty()
}

/** Con RTL si specchiano con le barre. */
@Composable
private fun RainAxis(times: List<String>, ink: FamilyInk) {
  Row(GlanceModifier.fillMaxWidth()) {
    times.forEachIndexed { index, time ->
      if (index > 0) Spacer(GlanceModifier.defaultWeight())
      FamilyText(time, ink.secondary, WIDGET_LEAST_SP)
    }
  }
}

/** Fra due orari dell'asse, in dp. */
private const val AXIS_GAP = 10f

// ------------------------------------------------------------------------------------------- barometro

/**
 * «Barometro»: il quadrante dell'engine ([EngineWidgetGauge], l'arco aperto in basso) con la pressione al livello del mare
 * nelle unita' scelte, e la tendenza a 3 ore con le soglie della pagina Pressione. Il sensore dove vale, i provider
 * altrove: la fonte si dice sempre. Col carattere grande nella cella stretta il quadrante lascia il posto al numero (i
 * testi dentro l'arco non ci starebbero), e restano le righe essenziali.
 */
@Composable
internal fun BarometerContent(bundle: WidgetFamilyBundle, layoutSize: DpSize = LocalSize.current) {
  val resources = LocalContext.current.resources
  val fontScale = resources.configuration.fontScale.coerceAtLeast(1f)
  val large = fontScale >= RainWidgetLayout.LARGE_FONT_SCALE
  val units = UnitFormatter(resources, bundle.units)
  val model = bundle.models.barometer
  val ink = familyInk(bundle.surfaces.getValue(tierFor(layoutSize)))
  val wide = layoutSize.width.value >= 220f
  val title = resources.getString(R.string.widget_baro_label)
  val decimals = UnitMath.pressureDecimals(bundle.units.pressure, 0)
  val valueText = model.pressureHpa?.let { units.pressureValue(it, decimals) } ?: "—"
  val deltaText = model.delta3hHpa?.let { resources.getString(R.string.widget_baro_delta_3h, units.pressureDelta(it)) }
    ?: resources.getString(R.string.widget_baro_no_trend)
  val shortDelta = model.delta3hHpa?.let { "${directionArrow(model.direction)} ${units.pressureDelta(it)}" } ?: deltaText
  val directionText = when (model.direction) {
    PressureDirection.FALLING -> resources.getString(R.string.widget_baro_falling)
    PressureDirection.RISING -> resources.getString(R.string.widget_baro_rising)
    PressureDirection.STEADY -> resources.getString(R.string.widget_baro_steady)
    null -> null
  }
  val tendencyText = when (model.tendency) {
    PressureTendency.STORM -> resources.getString(R.string.widget_baro_storm)
    PressureTendency.CHANGE -> resources.getString(R.string.widget_baro_change)
    else -> null
  }
  val sourceText = when (model.source) {
    PressureSource.SENSOR -> resources.getString(if (model.altitudeUnknown) R.string.widget_baro_source_no_altitude else R.string.widget_baro_source_sensor)
    PressureSource.PROVIDERS -> resources.getString(R.string.widget_baro_source_providers)
    null -> null
  }
  val age = widgetAgeText(resources, model.ageMinutes)
  val description = buildList {
    add(title)
    if (model.isEmpty) add(resources.getString(R.string.widget_baro_empty))
    else add(units.pressure(model.pressureHpa!!, decimals))
    directionText?.let(::add)
    add(deltaText)
    tendencyText?.let(::add)
    sourceText?.let(::add)
    if (model.observedAtMillis != null) add(resources.getString(R.string.widget_age_a11y, age))
  }.joinToString(". ")
  // Nella cella stretta sei: «1016 hPa» al 200% ci sta per un pelo.
  val padding = if (wide) 12f else 6f
  FamilyRoot(ink, bundle, familyTapTarget(FamilyWidget.BAROMETER), description, padding, 8f) {
    if (model.isEmpty) {
      Column(GlanceModifier.fillMaxSize()) {
        if (!large) FamilyText(title, ink.secondary, 11f, FontWeight.Medium)
        FamilyText(resources.getString(R.string.widget_baro_empty), ink.ink, if (large) WIDGET_LEAST_SP else 13f, FontWeight.Bold, maxLines = if (wide && large) 1 else 2)
        FamilyText(resources.getString(WidgetR.string.widget_reference_empty), ink.secondary, WIDGET_LEAST_SP)
      }
      return@FamilyRoot
    }
    val gaugeLayout = resolveEngineWidgetLayout(layoutSize, fontScale = fontScale)
    val symbol = units.pressureSymbol()
    val ruler = WidgetRuler(resources)
    // Col testo grande il numero dentro l'arco lo coprirebbe: si scrive fuori.
    val numberInside = fontScale <= NUMBER_INSIDE_MAX_FONT_SCALE
    // E le parole «quota ignota» non ci stanno: al numero resta un «circa».
    val value = if (model.altitudeUnknown && !numberInside) "≈$valueText" else valueText
    if (!wide && !numberInside) {
      // La cella stretta col carattere grande: il numero e una riga (l'eta' se i dati sono vecchi, se no la tendenza).
      val room = layoutSize.width.value - padding * 2
      val sizes = generateSequence(18f) { (it - 1f).takeIf { next -> next >= WIDGET_LEAST_SP } }
      val (number, numberSize) = listOf("$value $symbol", value).firstNotNullOfOrNull { text ->
        sizes.firstOrNull { ruler.width(text, it, FontWeight.Bold) <= room }?.let { text to it }
      } ?: (value to WIDGET_LEAST_SP)
      val arrow = directionArrow(model.direction)
      // L'unita' sta col numero o, se non ci sta, sotto.
      val trend = listOfNotNull(
        shortDelta,
        model.delta3hHpa?.let { if (number == value) "$symbol $arrow" else "$arrow ${units.pressureDeltaValue(it)}" },
        directionText,
      )
      Column(
        GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.Vertical.CenterVertically,
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
      ) {
        FamilyText(number, ink.ink, numberSize, FontWeight.Bold)
        FamilyText(if (model.stale) age else ruler.firstThatFits(trend, WIDGET_LEAST_SP, FontWeight.Medium, room), ink.ink, WIDGET_LEAST_SP, FontWeight.Medium)
      }
    } else if (!wide) {
      // La cella stretta: il quadrante pieno e, sotto, la tendenza (l'eta' solo quando i dati sono vecchi, la quota solo se e' ignota).
      val notes = listOfNotNull(age.takeIf { model.stale }, resources.getString(R.string.widget_baro_no_altitude).takeIf { model.altitudeUnknown })
      val textLines = 1 + notes.size
      val gaugeSize = (layoutSize.height.value - 16f - RainWidgetLayout.lineDp(11f, fontScale) * textLines - 2f)
        .coerceIn(48f, minOf(layoutSize.width.value - 16f, 120f))
      Column(GlanceModifier.fillMaxSize(), horizontalAlignment = Alignment.Horizontal.CenterHorizontally) {
        EngineWidgetGauge(
          value = model.pressureHpa!!.toFloat(),
          range = SeaLevelPressureRange,
          palette = ink.gauge,
          layout = gaugeLayout,
          valueText = valueText,
          style = FluidGaugeStyle.Arc,
          label = symbol,
          tone = ink.gaugeTone,
          size = gaugeSize.dp,
        )
        // Nella cella stretta la tendenza in breve («↓ −1,8 hPa»): la frase intera la dice TalkBack.
        FamilyText(shortDelta, ink.ink, 11f, FontWeight.Medium)
        notes.forEach { FamilyText(it, ink.ink, WIDGET_LEAST_SP) }
      }
    } else {
      val height = layoutSize.height.value - 16f
      val gaugeSize = if (numberInside) height.coerceIn(48f, 110f) else 64f
      Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        EngineWidgetGauge(
          value = model.pressureHpa!!.toFloat(),
          range = SeaLevelPressureRange,
          palette = ink.gauge,
          layout = gaugeLayout,
          valueText = if (numberInside) valueText else "",
          style = FluidGaugeStyle.Arc,
          label = symbol.takeIf { numberInside },
          tone = ink.gaugeTone,
          size = gaugeSize.dp,
        )
        Spacer(GlanceModifier.width(10.dp))
        // Il nome lo dicono il launcher e TalkBack: le righe vanno alla pressione. In ordine d'importanza, finche' ce ne stanno.
        val room = layoutSize.width.value - 24f - gaugeSize - 10f
        class Line(val text: String, val size: Float, val weight: FontWeight, val color: ColorProvider)
        val wanted = listOfNotNull(
          Line(ruler.firstThatFits(listOf("$value $symbol", value), 15f, FontWeight.Bold, room), 15f, FontWeight.Bold, ink.ink).takeIf { !numberInside },
          Line(directionText ?: title, 15f, FontWeight.Bold, ink.ink).takeIf { numberInside },
          Line(age, WIDGET_LEAST_SP, FontWeight.Medium, ink.ink).takeIf { model.stale },
          Line(ruler.firstThatFits(listOf(deltaText, shortDelta), 12f, FontWeight.Normal, room), 12f, FontWeight.Normal, ink.ink),
          tendencyText?.let { Line(it, WIDGET_LEAST_SP, FontWeight.Medium, ink.ink) },
          sourceText?.let {
            // Se la riga intera non ci sta, che la quota e' ignota si deve vedere lo stesso.
            val wordings = listOfNotNull(it, resources.getString(R.string.widget_baro_no_altitude).takeIf { model.altitudeUnknown })
            Line(ruler.firstThatFits(wordings, WIDGET_LEAST_SP, FontWeight.Normal, room), WIDGET_LEAST_SP, FontWeight.Normal, ink.secondary)
          },
          Line(age, WIDGET_LEAST_SP, FontWeight.Normal, ink.secondary).takeIf { !model.stale && model.observedAtMillis != null },
        )
        var spare = height
        val lines = wanted.filter { line ->
          val rows = ruler.lines(line.text, line.size, line.weight, room)
          (rows == 1 && ruler.height(line.size) <= spare).also { if (it) spare -= ruler.height(line.size) }
        }
        Column(GlanceModifier.defaultWeight()) {
          lines.forEach { FamilyText(it.text, it.color, it.size, it.weight) }
        }
      }
    }
  }
}

/** Fin qui il numero sta dentro l'arco del quadrante. */
private const val NUMBER_INSIDE_MAX_FONT_SCALE = 1.2f

// ------------------------------------------------------------------------------------- adesso (1×1)

/**
 * «Adesso» (1×1): l'icona e la temperatura del widget di oggi. Nella cella piu' piccola la temperatura sola; in quella
 * quadrata una sotto l'altra, e quando i dati sono vecchi l'eta' prende il posto dell'icona (l'icona e' la cosa che si
 * perde con meno danno). Da 2×1 c'e' anche il cielo a parole. Col carattere grande restano le cose che ci stanno, e
 * TalkBack dice tutto.
 */
@Composable
internal fun CompactNowContent(bundle: WidgetFamilyBundle, layoutSize: DpSize = LocalSize.current) {
  val resources = LocalContext.current.resources
  val locale = locale(resources)
  val large = resources.configuration.fontScale >= RainWidgetLayout.LARGE_FONT_SCALE
  val units = UnitFormatter(resources, bundle.units)
  val model = bundle.models.compactNow
  val ink = familyInk(bundle.surfaces.getValue(tierFor(layoutSize)))
  val temperature = model.temperatureC?.let { units.degrees(it) } ?: "—"
  val condition = model.kind?.labelRes()?.let(resources::getString)
  val age = widgetAgeText(resources, model.ageMinutes)
  val description = buildList {
    add(resources.getString(R.string.widget_now_label))
    bundle.models.placeName?.let(::add)
    if (model.isEmpty) add(resources.getString(WidgetR.string.widget_reference_empty))
    else add(listOfNotNull(temperature, condition).joinToString(", "))
    model.forecastAtMillis?.let {
      add(resources.getString(R.string.widget_now_forecast_a11y, TimeFormats.time(it, bundle.zone, locale)))
      zoneNote(resources, bundle)?.let(::add)
    }
    if (model.ageMinutes != null || model.stale) add(resources.getString(R.string.widget_age_a11y, age))
  }.joinToString(". ")
  val width = layoutSize.width.value
  val height = layoutSize.height.value
  val textColor = if (model.stale) ink.secondary else ink.ink
  val ruler = WidgetRuler(resources)
  val padding = if (width < 48f) 0f else 6f
  /** La temperatura piu' grande che ci sta, mai piu' piccola di com'e' col testo normale. */
  fun degreesSp(base: Float, room: Float): Float = generateSequence(base) { (it - 0.5f).takeIf { next -> next >= WIDGET_LEAST_SP } }
    .firstOrNull { ruler.width(temperature, it, FontWeight.Bold) <= room && ruler.height(it) <= height - 2f } ?: WIDGET_LEAST_SP
  FamilyRoot(ink, bundle, familyTapTarget(FamilyWidget.NOW), description, padding, if (large) 1f else 4f) {
    when {
      width >= 100f -> {
        val icon = if (large) 16f else 22f
        val room = width - padding * 2
        // Coi dati vecchi l'eta' vale piu' dell'icona; il cielo a parole solo se ci sta tutto (l'icona lo dice gia').
        val extra = if (model.stale) age else condition
        val least = ruler.asAtNormalScale(18f).coerceAtLeast(WIDGET_LEAST_SP)
        fun fitsWith(iconWidth: Float) = extra != null &&
          iconWidth + ruler.width(temperature, least, FontWeight.Bold) + 6f + ruler.width(extra, WIDGET_LEAST_SP, FontWeight.Medium) <= room
        val showIcon = !model.stale || fitsWith(icon + 6f)
        val showExtra = fitsWith(if (showIcon) icon + 6f else 0f)
        val beside = (if (showIcon) icon + 6f else 0f) + (if (showExtra) 6f + ruler.width(extra!!, WIDGET_LEAST_SP, FontWeight.Medium) else 0f)
        Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Vertical.CenterVertically) {
          if (showIcon) {
            WeatherIcon(model.iconRes, icon.toInt(), ink.iconBadge, preserveOuterSize = true)
            Spacer(GlanceModifier.width(6.dp))
          }
          FamilyText(temperature, textColor, degreesSp(18f, room - beside), FontWeight.Bold)
          if (showExtra) {
            Spacer(GlanceModifier.width(6.dp))
            FamilyText(extra!!, ink.secondary, WIDGET_LEAST_SP, if (model.stale) FontWeight.Medium else FontWeight.Normal, GlanceModifier.defaultWeight())
          }
        }
      }
      height >= 60f -> Column(
        GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.Vertical.CenterVertically,
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
      ) {
        // Col carattere grande due righe non stanno: la temperatura sola (piu' chiara se vecchia), l'eta' la dice TalkBack.
        if (!model.stale && !large) WeatherIcon(model.iconRes, 18, ink.iconBadge, preserveOuterSize = true)
        val degrees = degreesSp(16f, width - padding * 2)
        FamilyText(temperature, textColor, degrees, FontWeight.Bold)
        if (model.stale && ruler.height(degrees) + ruler.height(WIDGET_LEAST_SP) <= height - 8f && ruler.width(age, WIDGET_LEAST_SP, FontWeight.Medium) <= width - padding * 2) {
          FamilyText(age, ink.ink, WIDGET_LEAST_SP, FontWeight.Medium)
        }
      }
      // La cella piu' piccola (40 dp): la temperatura sola, che e' la risposta; l'icona non ci starebbe accanto.
      else -> Row(
        GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.Vertical.CenterVertically,
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
      ) {
        // «−12°» col testo doppio e' piu' largo della cella: resta il numero, senza il segno dei gradi.
        val degrees = temperature.takeIf { ruler.width(it, WIDGET_LEAST_SP, FontWeight.Bold) <= width - 2f } ?: temperature.removeSuffix("°")
        FamilyText(degrees, textColor, degreesSp(13f, width - 4f), FontWeight.Bold)
      }
    }
  }
}

// ------------------------------------------------------------------------------- pioggia sì/no (2×1)

/**
 * «Pioggia sì/no» (2×1): la goccia piena se piove (o pioverà nelle due ore), vuota se no, e una risposta sola, con quanto e'
 * certa e l'orario («Probabile dalle 14:35», «Asciutto fino alle 16:05»). Sotto, se c'e' posto, l'eta' dei dati vecchi e quello
 * che la risposta non dice: la nota del fuso, o quando smette. Nella cella 1×1 la goccia sola.
 */
@Composable
internal fun CompactRainContent(bundle: WidgetFamilyBundle, layoutSize: DpSize = LocalSize.current) {
  val resources = LocalContext.current.resources
  val locale = locale(resources)
  val large = resources.configuration.fontScale >= RainWidgetLayout.LARGE_FONT_SCALE
  val model = bundle.models.compactRain
  val ink = familyInk(bundle.surfaces.getValue(tierFor(layoutSize)))
  val zone = bundle.zone
  val answer = model.answerLine.phrases(resources, zone, locale, bundle.nowMillis)
  val age = widgetAgeText(resources, model.ageMinutes)
  val zoneNote = zoneNote(resources, bundle)
  val description = buildList {
    add(resources.getString(R.string.widget_rain_answer_label))
    bundle.models.placeName?.let(::add)
    add(answer.first().text)
    model.after?.let { add(it.copy(res = R.string.next_hours_dry_window_a11y).text(resources, zone, locale)) }
    zoneNote?.let(::add)
    if (model.ageMinutes != null) add(resources.getString(R.string.widget_age_a11y, age))
  }.joinToString(". ")
  val width = layoutSize.width.value
  val single = width < 100f
  // Dove il posto e' poco i margini si stringono, non le parole.
  val roomy = width >= 150f && !large
  val padding = if (single) 2f else if (roomy) 8f else 3f
  val drop = if (single) 20f else if (roomy) 22f else 15f
  val gap = if (roomy) 8f else 4f
  FamilyRoot(ink, bundle, familyTapTarget(FamilyWidget.RAIN_ANSWER), description, padding, 0f) {
    Row(
      GlanceModifier.fillMaxSize(),
      verticalAlignment = Alignment.Vertical.CenterVertically,
      horizontalAlignment = if (single) Alignment.Horizontal.CenterHorizontally else Alignment.Horizontal.Start,
    ) {
      Image(
        provider = ImageProvider(if (model.answer == RainAnswer.YES) WidgetR.drawable.ic_drop_filled else WidgetR.drawable.ic_drop),
        contentDescription = null,
        colorFilter = ColorFilter.tint(if (model.answer == RainAnswer.YES) ink.wetBar else ink.secondary),
        modifier = GlanceModifier.size(drop.dp),
      )
      if (single) return@Row
      Spacer(GlanceModifier.width(gap.dp))
      Column(GlanceModifier.defaultWeight()) {
        val textWidth = width - 2 * padding - drop - gap
        val ruler = WidgetRuler(resources)
        val row = ruler.height(WIDGET_LEAST_SP)
        val height = layoutSize.height.value
        // La goccia dice gia' «pioggia»: le frasi che la ripetono non servono.
        val short = answer.dropWhile { it.drop == null }.ifEmpty { answer }
        fun fit(below: Float) = ruler.fit(short, 13f, FontWeight.Bold, textWidth, dropShown = true, aged = below > 0f) { sp ->
          (3 downTo 1).firstOrNull { ruler.height(sp, it) + below <= height } ?: 0
        }
        // Prima si lascia il posto all'eta' dei dati vecchi.
        val fitted = (if (model.stale) fit(below = row) else null) ?: fit(below = 0f) ?: FittedPhrase(short.last(), WIDGET_LEAST_SP, 1)
        FamilyText(fitted.phrase.text, ink.ink, fitted.sp, FontWeight.Bold, maxLines = fitted.lines)
        var spare = height - ruler.height(fitted.sp, fitted.lines)
        if (model.stale && row <= spare && ruler.width(age, WIDGET_LEAST_SP, FontWeight.Medium) <= textWidth) {
          FamilyText(age, ink.ink, WIDGET_LEAST_SP, FontWeight.Medium)
          spare -= row
        }
        // La nota del fuso, o quando smette: solo con l'ora, perche' «Asciutto» da solo smentirebbe la risposta.
        val more = if (zoneNote != null) listOf(RainPhrase(zoneNote)) else {
          model.after?.phrases(resources, zone, locale, bundle.nowMillis).orEmpty().filter { it.text.any(Char::isDigit) }
        }
        ruler.fit(more, WIDGET_LEAST_SP, FontWeight.Normal, textWidth) { sp -> (2 downTo 1).firstOrNull { ruler.height(sp, it) <= spare } ?: 0 }
          ?.let { FamilyText(it.phrase.text, ink.secondary, WIDGET_LEAST_SP, maxLines = it.lines) }
      }
    }
  }
}

/** La nota «Orari nel fuso del dispositivo» (la stessa della Home), quando il posto non ha un fuso suo. */
internal fun zoneNote(resources: Resources, bundle: WidgetFamilyBundle): String? =
  if (bundle.zoneFallback) resources.getString(R.string.home_rain_zone_fallback, bundle.zone.id) else null

/** La freccia della tendenza, la stessa della tessera Pressione della Home. */
internal fun directionArrow(direction: PressureDirection?): String = when (direction) {
  PressureDirection.FALLING -> "↓"
  PressureDirection.RISING -> "↑"
  PressureDirection.STEADY -> "→"
  null -> ""
}
