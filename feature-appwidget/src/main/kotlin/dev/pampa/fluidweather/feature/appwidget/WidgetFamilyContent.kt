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
   * fuso, alla seconda riga della frase, alla testa (l'eta' scende allora in una riga sua) e agli orari sotto le barre.
   * La frase e le barre restano sempre; l'eta' dei dati vecchi pure. [axisFits]: se gli orari non stanno in larghezza, il
   * loro posto e' della frase.
   */
  fun plan(widthDp: Float, heightDp: Float, fontScale: Float, stale: Boolean, note: Boolean = false, axisFits: Boolean = true): RainPlan {
    val wide = widthDp >= RainBarSpan.WIDE_MIN_WIDTH_DP
    val padding = if (wide) 20f else 16f
    val summarySp = if (wide) 14f else 12f
    var header = wide
    var lines = if (wide || stale) 1 else 2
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
    if (tight()) lines = 1
    if (tight()) header = false
    if (tight()) axis = false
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

/**
 * R2-5 · L'etichetta corta di una frase con orari, senza gli orari: la si puo' tagliare coi puntini, perche' gli orari si
 * scrivono a parte e restano interi. Null per le frasi senza orari (quelle si tagliano come sono).
 */
internal fun WidgetLine.shortLabelRes(): Int? = if (headline != null || times.isEmpty()) null else when (res) {
  R.string.next_hours_dry_until, R.string.widget_rain_no_until -> R.string.widget_short_dry_until
  R.string.next_hours_wet_until -> R.string.widget_short_rain_until
  R.string.next_hours_rain_later, R.string.widget_rain_yes_at -> R.string.widget_short_rain_from
  R.string.next_hours_dry_window, R.string.next_hours_dry_window_a11y -> R.string.widget_short_dry_window
  else -> null
}

/** La parola che resta quando non ci sta nient'altro, e se senza l'ora non direbbe quando. */
private fun WidgetLine.word(resources: Resources): Pair<String, Boolean>? = when (shortLabelRes()) {
  R.string.widget_short_rain_from -> resources.getString(R.string.kind_rain) to true
  R.string.widget_short_rain_until -> resources.getString(R.string.kind_rain) to false
  R.string.widget_short_dry_until, R.string.widget_short_dry_window -> resources.getString(R.string.widget_short_dry_window) to false
  else -> null
}

/**
 * R2-5 · Una frase che puo' contenere orari, mai coi puntini: intera se ci sta, se no l'etichetta corta e l'orario (accanto, o
 * sotto con due righe), se no la parola sola e l'orario, o [brief]. Un orario non resta mai senza dire di che cosa: se non ci
 * sta nemmeno la parola, davanti c'e' la goccia. Le larghezze sono quelle vere ([WidgetRuler]).
 */
@Composable
private fun TimedText(
  line: WidgetLine,
  resources: Resources,
  zone: ZoneId,
  locale: Locale,
  color: ColorProvider,
  size: Float,
  weight: FontWeight,
  lines: Int,
  widthDp: Float,
  brief: List<String> = emptyList(),
) {
  val ruler = WidgetRuler(resources)
  val full = line.text(resources, zone, locale)
  ruler.lines(full, size, weight, widthDp)?.takeIf { it <= lines }?.let {
    FamilyText(full, color, size, weight, maxLines = it)
    return
  }
  val label = line.shortLabelRes()?.let(resources::getString)
  val times = line.times.joinToString("–") { TimeFormats.time(it, zone, locale) }
  val word = line.word(resources)
  fun fits(text: String, textWeight: FontWeight = weight) = ruler.width(text, size, textWeight) <= widthDp
  when {
    label != null && ruler.width(label, size, weight) + ruler.width(" $times", size, FontWeight.Bold) <= widthDp ->
      Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        FamilyText(label, color, size, weight)
        FamilyText(" $times", color, size, FontWeight.Bold)
      }
    label != null && lines >= 2 && fits(label) && fits(times, FontWeight.Bold) -> Stacked(label, times, color, size, weight)
    word != null && word.second && fits("${word.first} $times", FontWeight.Bold) -> FamilyText("${word.first} $times", color, size, FontWeight.Bold)
    word != null && word.second && lines >= 2 && fits(word.first) && fits(times, FontWeight.Bold) -> Stacked(word.first, times, color, size, weight)
    brief.any { fits(it, FontWeight.Bold) } -> FamilyText(brief.first { fits(it, FontWeight.Bold) }, color, size, FontWeight.Bold)
    word != null && word.second -> Row(verticalAlignment = Alignment.Vertical.CenterVertically) {
      if (ruler.width(times, size, FontWeight.Bold) + 19f <= widthDp) {
        Image(ImageProvider(WidgetR.drawable.ic_drop_filled), contentDescription = null, colorFilter = ColorFilter.tint(color), modifier = GlanceModifier.size(16.dp))
        Spacer(GlanceModifier.width(3.dp))
      }
      FamilyText(times, color, size, FontWeight.Bold)
    }
    word != null -> FamilyText(word.first, color, size, FontWeight.Bold)
    // Una frase senza orari piu' lunga del posto: tante righe quante ne ha.
    else -> FamilyText(full, color, size, weight, maxLines = lines)
  }
}

@Composable
private fun Stacked(label: String, times: String, color: ColorProvider, size: Float, weight: FontWeight) =
  Column(GlanceModifier.fillMaxWidth()) {
    FamilyText(label, color, size, weight)
    FamilyText(times, color, size, FontWeight.Bold)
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
        if (headlineText != null) {
          FamilyText(headlineText, ink.ink, if (wide) 14f else 12f, FontWeight.Bold, maxLines = if (large) 1 else plan.summaryLines)
          if (!large) {
            TimedText(model.line, resources, zone, locale, ink.secondary, WIDGET_LEAST_SP, FontWeight.Normal,
              if (layoutSize.height.value >= 150f) 2 else 1, textWidth)
          }
        } else {
          TimedText(model.line, resources, zone, locale, ink.ink, if (wide) 14f else 12f, FontWeight.Bold,
            if (large) 1 else plan.summaryLines, textWidth)
        }
        if (!plan.header && model.dataAtMillis != null && (model.stale || !large)) FamilyText(age, ink.secondary, WIDGET_LEAST_SP)
        if (plan.note && zoneNote != null) FamilyText(zoneNote, ink.secondary, WIDGET_LEAST_SP)
        return@Column
      }
      TimedText(model.line, resources, zone, locale, ink.ink, if (wide) 14f else 12f, FontWeight.Bold, plan.summaryLines, textWidth)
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
    PressureSource.SENSOR -> resources.getString(R.string.widget_baro_source_sensor)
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
    if (!wide && !numberInside) {
      // La cella stretta col carattere grande: il numero e una riga (l'eta' se i dati sono vecchi, se no la tendenza).
      val room = layoutSize.width.value - padding * 2
      val sizes = generateSequence(18f) { (it - 1f).takeIf { next -> next >= WIDGET_LEAST_SP } }
      val (number, numberSize) = listOf("$valueText $symbol", valueText).firstNotNullOfOrNull { text ->
        sizes.firstOrNull { ruler.width(text, it, FontWeight.Bold) <= room }?.let { text to it }
      } ?: (valueText to WIDGET_LEAST_SP)
      val arrow = directionArrow(model.direction)
      // L'unita' sta col numero o, se non ci sta, sotto.
      val trend = listOfNotNull(
        shortDelta,
        model.delta3hHpa?.let { if (number == valueText) "$symbol $arrow" else "$arrow ${units.pressureDeltaValue(it)}" },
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
      // La cella stretta: il quadrante pieno e, sotto, la tendenza (e l'eta' solo quando i dati sono vecchi).
      val textLines = 1 + if (model.stale) 1 else 0
      val gaugeSize = (layoutSize.height.value - 16f - RainWidgetLayout.lineDp(11f, fontScale) * textLines - 2f)
        .coerceIn(48f, minOf(layoutSize.width.value - 16f, 120f))
      Column(GlanceModifier.fillMaxSize(), horizontalAlignment = Alignment.Horizontal.CenterHorizontally) {
        EngineWidgetGauge(
          value = model.pressureHpa!!.toFloat(),
          range = BarometerWidgetModel.GaugeRange,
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
        if (model.stale) FamilyText(age, ink.ink, WIDGET_LEAST_SP)
      }
    } else {
      val height = layoutSize.height.value - 16f
      val gaugeSize = if (numberInside) height.coerceIn(48f, 110f) else 64f
      Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Vertical.CenterVertically) {
        EngineWidgetGauge(
          value = model.pressureHpa!!.toFloat(),
          range = BarometerWidgetModel.GaugeRange,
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
          Line(ruler.firstThatFits(listOf("$valueText $symbol", valueText), 15f, FontWeight.Bold, room), 15f, FontWeight.Bold, ink.ink).takeIf { !numberInside },
          Line(directionText ?: title, 15f, FontWeight.Bold, ink.ink).takeIf { numberInside },
          Line(age, WIDGET_LEAST_SP, FontWeight.Medium, ink.ink).takeIf { model.stale },
          Line(ruler.firstThatFits(listOf(deltaText, shortDelta), 12f, FontWeight.Normal, room), 12f, FontWeight.Normal, ink.ink),
          tendencyText?.let { Line(it, WIDGET_LEAST_SP, FontWeight.Medium, ink.ink) },
          sourceText?.let { Line(it, WIDGET_LEAST_SP, FontWeight.Normal, ink.secondary) },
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
 * «Pioggia sì/no» (2×1): la goccia piena se piove (o pioverà nelle due ore), vuota se no, e la risposta con l'orario
 * («Pioggia dalle 14:35», «Niente pioggia fino alle 16:05»). Da due righe in su anche la frase della Home (o la nota del
 * fuso, quando gli orari sono del telefono); nella cella 1×1 la goccia sola. Col carattere grande una riga sola.
 */
@Composable
internal fun CompactRainContent(bundle: WidgetFamilyBundle, layoutSize: DpSize = LocalSize.current) {
  val resources = LocalContext.current.resources
  val locale = locale(resources)
  val large = resources.configuration.fontScale >= RainWidgetLayout.LARGE_FONT_SCALE
  val model = bundle.models.compactRain
  val ink = familyInk(bundle.surfaces.getValue(tierFor(layoutSize)))
  val zone = bundle.zone
  val line = model.line.text(resources, zone, locale)
  val detail = model.detail?.text(resources, zone, locale)
  val age = widgetAgeText(resources, model.ageMinutes)
  val zoneNote = zoneNote(resources, bundle)
  val description = buildList {
    add(resources.getString(R.string.widget_rain_answer_label))
    bundle.models.placeName?.let(::add)
    add(line)
    detail?.takeIf { it != line }?.let(::add)
    zoneNote?.let(::add)
    if (model.ageMinutes != null) add(resources.getString(R.string.widget_age_a11y, age))
  }.joinToString(". ")
  val icon = if (model.answer == RainAnswer.YES) WidgetR.drawable.ic_drop_filled else WidgetR.drawable.ic_drop
  val iconTint = if (model.answer == RainAnswer.YES) ink.wetBar else ink.secondary
  val width = layoutSize.width.value
  val height = layoutSize.height.value
  // Nella striscia di 40 dp coi dati vecchi due righe stanno solo strette: 11 sp, e un solo dp di margine.
  val tightStale = width >= 100f && height < 64f && model.stale && !large
  FamilyRoot(
    ink, bundle, familyTapTarget(FamilyWidget.RAIN_ANSWER), description,
    if (width < 100f) 2f else 8f, if (tightStale || large) 1f else 2f,
  ) {
    if (width < 100f) {
      // La cella 1×1: la goccia sola (piena se piove, vuota se no) e, se c'e' posto, la parola. La frase la dice TalkBack.
      Column(
        GlanceModifier.fillMaxSize(),
        verticalAlignment = Alignment.Vertical.CenterVertically,
        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
      ) {
        Image(
          provider = ImageProvider(icon),
          contentDescription = null,
          colorFilter = ColorFilter.tint(iconTint),
          modifier = GlanceModifier.size(20.dp),
        )
        if (height >= 60f && !large) FamilyText(shortAnswer(resources, model, zone, locale), ink.ink, 11f, FontWeight.Bold)
      }
      return@FamilyRoot
    }
    Row(GlanceModifier.fillMaxSize(), verticalAlignment = Alignment.Vertical.CenterVertically) {
      Image(
        provider = ImageProvider(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(iconTint),
        modifier = GlanceModifier.size(if (large) 18.dp else 22.dp),
      )
      Spacer(GlanceModifier.width(8.dp))
      Column(GlanceModifier.defaultWeight()) {
        // La larghezza utile: la cella meno i margini, la goccia e lo spazio.
        val textWidth = width - 16f - (if (large) 18f else 22f) - 8f
        val ruler = WidgetRuler(resources)
        var spare = height - 4f
        /** Una riga sotto la risposta, solo se c'e' posto e ci sta tutta. */
        fun fits(text: String, weight: FontWeight = FontWeight.Normal) =
          ruler.width(text, WIDGET_LEAST_SP, weight) <= textWidth && ruler.height(WIDGET_LEAST_SP) <= spare
        val size = if (large || (model.stale && height < 64f)) WIDGET_LEAST_SP else 13f
        // La goccia dice gia' «pioggia»: se la frase non ci sta restano «Sì 16:15», o l'ora sola.
        val brief = listOfNotNull(
          shortAnswer(resources, model, zone, locale),
          model.atMillis?.takeIf { model.answer == RainAnswer.YES }?.let { TimeFormats.time(it, zone, locale) },
          shortAnswer(resources, model.copy(atMillis = null), zone, locale),
        )
        val rows = if (ruler.height(size, 2) + (if (model.stale) ruler.height(WIDGET_LEAST_SP) else 0f) <= spare) 2 else 1
        TimedText(model.line, resources, zone, locale, ink.ink, size, FontWeight.Bold, rows, textWidth, brief)
        spare -= ruler.height(size, rows)
        if (model.stale && fits(age, FontWeight.Medium)) {
          FamilyText(age, ink.ink, WIDGET_LEAST_SP, FontWeight.Medium)
          spare -= ruler.height(WIDGET_LEAST_SP)
        }
        // Poi la nota del fuso quando gli orari sono del telefono, se no la frase della Home.
        val more = zoneNote ?: detail?.takeIf { it != line }
        if (more != null && fits(more)) FamilyText(more, ink.secondary, WIDGET_LEAST_SP)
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

/** La risposta piu' corta: «Sì 14:35», «Sì», «No», «Forse», «—». */
internal fun shortAnswer(resources: Resources, model: CompactRainModel, zone: ZoneId, locale: Locale): String = when (model.answer) {
  RainAnswer.YES -> listOfNotNull(
    resources.getString(R.string.widget_rain_short_yes),
    model.atMillis?.let { TimeFormats.time(it, zone, locale) },
  ).joinToString(" ")
  RainAnswer.NO -> resources.getString(R.string.widget_rain_short_no)
  RainAnswer.MAYBE -> resources.getString(R.string.widget_rain_short_maybe)
  RainAnswer.UNKNOWN -> "—"
}
