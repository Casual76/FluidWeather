package dev.pampa.fluidweather.feature.appwidget

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import androidx.compose.ui.unit.DpSize
import androidx.glance.text.FontWeight
import kotlin.math.ceil

/**
 * Quanto sono larghe e alte le scritte di un widget, misurate col carattere del telefono e alla grandezza scelta nelle
 * impostazioni. Un widget non sa disporsi da solo: qui si decide prima che cosa ci sta, e il resto non si scrive.
 */
internal class WidgetRuler(resources: Resources) {
  private val metrics = resources.displayMetrics
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

  private fun paint(sp: Float, weight: FontWeight): Paint = paint.apply {
    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
    typeface = when (weight) {
      FontWeight.Bold -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
      FontWeight.Medium -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
      else -> Typeface.DEFAULT
    }
  }

  /** In dp, con un filo di margine per gli arrotondamenti del launcher. */
  fun width(text: String, sp: Float, weight: FontWeight = FontWeight.Normal): Float = paint(sp, weight).measureText(text) / metrics.density + 1f

  /** L'altezza in dp di [lines] righe, coi margini del carattere che i widget tengono accesi. */
  fun height(sp: Float, lines: Int = 1): Float = paint(sp, FontWeight.Normal).fontMetricsInt.let {
    (it.bottom - it.top + (lines - 1) * (it.descent - it.ascent + it.leading)) / metrics.density
  }

  /** Quanto e' grande davvero una scritta di [sp], in dp. */
  fun physical(sp: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics) / metrics.density

  /** La grandezza che col testo di oggi si vede come [sp] col testo normale: la piu' piccola per la temperatura. */
  fun asAtNormalScale(sp: Float): Float = steps(sp, 1f).lastOrNull { physical(it) >= sp } ?: sp

  /** In quante righe sta [text] largo [room] dp senza spezzare parole; null se una parola sola e' piu' larga. */
  fun lines(text: String, sp: Float, weight: FontWeight, room: Float): Int? {
    var lines = 1
    var line = ""
    for (word in text.split(' ')) {
      if (width(word, sp, weight) > room) return null
      val longer = if (line.isEmpty()) word else "$line $word"
      if (width(longer, sp, weight) <= room) line = longer else { lines++; line = word }
    }
    return lines
  }

  /** La prima di [texts] che sta in una riga di [room] dp; l'ultima se non ce ne sta nessuna. */
  fun firstThatFits(texts: List<String>, sp: Float, weight: FontWeight, room: Float): String = texts.firstOrNull { width(it, sp, weight) <= room } ?: texts.last()
}

/** Le grandezze da [from] in giu' fino a [least], mezzo punto alla volta. */
internal fun steps(from: Float, least: Float): Sequence<Float> = generateSequence(from) { (it - 0.5f).takeIf { next -> next >= least } }

/** Sotto questa grandezza nel widget non si scrive niente. */
internal const val WIDGET_LEAST_SP = 11f

/** Una scritta che ha trovato il suo posto: grandezza e righe. */
internal data class FittedText(val sp: Float, val lines: Int)

/** Che cosa mostra il widget del meteo a una taglia, coi testi di adesso. Quello che non ci sta intero non c'e'. */
internal data class WeatherPlan(
  /** Null nella cella piu' piccola quando il testo e' grande e serve posto per dire quanto sono vecchi i dati. */
  val place: FittedText?,
  val heroSp: Float,
  /** La riga accanto (o sotto) la temperatura: la condizione, o da che ora vale la temperatura. */
  val status: FittedText?,
  val range: Boolean,
  val ageBesideHero: Boolean,
  val hourCount: Int,
  val hourSp: Float,
  /** L'aria fra le parti: meno quando serve posto. */
  val gapDp: Float,
  val dayCount: Int,
  val footer: Boolean,
)

/** I testi veri da far stare, e che cosa non si puo' togliere. */
internal data class WeatherTexts(
  val place: String,
  val temperature: String,
  val condition: String,
  /** «Alle 15:00»: la temperatura e' di una previsione, e va detto. Null se e' di adesso. */
  val validTime: String?,
  val range: String,
  val age: String,
  val stale: Boolean,
  val hours: List<String>,
  /** Le stesse ore come si scrivono sopra i gradi: «11 PM» e' piu' largo di «12°». */
  val hourNames: List<String>,
  val days: Int,
)

/**
 * Le rinunce, in ordine, quando il testo e' grande: la condizione (c'e' l'icona), massima e minima, l'eta' dei dati freschi,
 * qualche giorno, le ore. La temperatura resta sempre, mai piu' piccola di com'e' col testo normale, e cresce solo se c'e'
 * posto; restano anche l'eta' dei dati vecchi e l'ora di una previsione.
 */
internal fun planWeather(
  ruler: WidgetRuler,
  size: DpSize,
  density: WidgetDensity,
  texts: WeatherTexts,
  /** Quanto cresce un'icona col tondo scuro del tema dell'app dietro. */
  badge: Float,
): WeatherPlan {
  val width = size.width.value - density.padding * 2
  val height = size.height.value - density.verticalPadding(size.height.value) * 2
  val heroBase = if (density.compact) 32f else if (size.height.value < 180) 36f else 44f
  val heroLeast = ruler.asAtNormalScale(heroBase)
  val icon = if (density.compact) 14f else 22f
  val placeRoom = width - icon - PLACE_GAP - if (density.compact) 0f else badge

  fun place(spare: Float): FittedText {
    val base = if (density.compact) 13f else 17f
    // Una riga; se no due parole intere una sotto l'altra, dove c'e' l'altezza; se no una riga coi puntini, con piu' nome possibile.
    steps(base, WIDGET_LEAST_SP).firstOrNull { ruler.width(texts.place, it, FontWeight.Medium) <= placeRoom && ruler.height(it) <= spare }
      ?.let { return FittedText(it, 1) }
    steps(base, WIDGET_LEAST_SP).firstOrNull { ruler.lines(texts.place, it, FontWeight.Medium, placeRoom) == 2 && ruler.height(it, 2) <= spare }
      ?.let { return FittedText(it, 2) }
    return FittedText(WIDGET_LEAST_SP, 1)
  }
  /** La temperatura piu' grande che sta in [tall] dp accanto a [beside] dp di altro. */
  fun hero(tall: Float, beside: Float) = steps(heroBase, heroLeast)
    .firstOrNull { ruler.height(it) <= tall && ruler.width(texts.temperature, it) + beside <= width } ?: heroLeast

  if (density.compact) {
    // Un dp per gli arrotondamenti: qui le righe riempiono tutto.
    var spare = height - ruler.height(heroLeast) - 1f
    fun take(text: String): Boolean = (ruler.height(WIDGET_LEAST_SP) <= spare && ruler.width(text, WIDGET_LEAST_SP) <= width)
      .also { if (it) spare -= ruler.height(WIDGET_LEAST_SP) }
    // Quanto sono vecchi i dati, o di che ora e' la previsione; poi il nome del posto; poi il resto. Se per scrivere il nome
    // intero servono due righe, quelle vengono per ultime.
    val age = texts.stale && take(texts.age)
    var valid = !age && texts.validTime != null && take(texts.validTime)
    val row = maxOf(ruler.height(WIDGET_LEAST_SP), icon)
    val named = row <= spare
    if (named) spare -= row
    if (age && texts.validTime != null) valid = take(texts.validTime)
    val range = texts.validTime == null && !texts.stale && take(texts.range)
    val name = if (named) place(spare + row) else null
    if (name != null) spare -= (maxOf(ruler.height(name.sp, name.lines), icon) - row).coerceAtLeast(0f)
    return WeatherPlan(
      name, hero(ruler.height(heroLeast) + spare.coerceAtLeast(0f), if (named) 0f else icon + PLACE_GAP),
      if (valid) FittedText(WIDGET_LEAST_SP, 1) else null, range, age,
      hourCount = 0, hourSp = WIDGET_LEAST_SP, gapDp = 2f, dayCount = 0, footer = false,
    )
  }

  // La colonna accanto alla temperatura.
  val side = width - ruler.width(texts.temperature, heroLeast) - HERO_GAP
  val wantsCondition = size.width.value >= 220 && size.height.value >= 180 || size.height.value < 150
  val statusText = texts.validTime ?: texts.condition.takeIf { wantsCondition }
  val status = statusText?.let { text ->
    listOf(12f, WIDGET_LEAST_SP).firstNotNullOfOrNull { sp -> ruler.lines(text, sp, FontWeight.Normal, side)?.takeIf { it <= 2 }?.let { FittedText(sp, it) } }
  }
  val footerAllowed = density.showFooter
  val detail = ruler.height(WIDGET_LEAST_SP)
  val rangeFits = ruler.width(texts.range, WIDGET_LEAST_SP) <= side
  val ageFits = ruler.width(texts.age, WIDGET_LEAST_SP) <= side

  val hourName = texts.hourNames.maxOfOrNull { ruler.width(it, WIDGET_LEAST_SP) } ?: 0f
  val hourWidest = { sp: Float -> maxOf(hourName, texts.hours.maxOfOrNull { ruler.width(it, sp, FontWeight.Medium) } ?: 0f) }
  /** Quanto si stringe prima di togliere qualcosa: 0 niente, 1 l'aria fra le parti, 2 anche le ore e il nome del posto. */
  data class Choice(val hours: Boolean, val days: Int, val squeeze: Int, val footer: Boolean, val status: FittedText?, val range: Boolean)
  fun gapOf(choice: Choice) = if (choice.squeeze == 0) 4f else 2f
  fun hourSpOf(choice: Choice) = if (choice.squeeze == 2) WIDGET_LEAST_SP else 13f
  fun topOf(choice: Choice) = maxOf(ruler.height(if (choice.squeeze == 2) WIDGET_LEAST_SP else 17f), icon + badge)

  fun heightOf(choice: Choice): Float {
    val gap = gapOf(choice)
    val ageHere = texts.stale && !choice.footer
    val beside = (choice.status?.let { ruler.height(it.sp, it.lines) } ?: 0f) + (if (choice.range) detail else 0f) + (if (ageHere) detail else 0f)
    val strip = if (!choice.hours) 0f else
      1f + gap * 2 + detail + gap * 2 + HOUR_ICON + badge + ruler.height(hourSpOf(choice))
    val list = if (choice.days == 0) 0f else 1f + gap + choice.days * maxOf(DAY_ROW, detail)
    return topOf(choice) + maxOf(ruler.height(heroLeast), beside) + strip + list + (if (choice.footer) detail else 0f)
  }

  val choices = sequence {
    val sides = listOfNotNull(
      (status to rangeFits), (status to false).takeIf { texts.validTime != null }, (null to rangeFits).takeIf { texts.validTime == null }, (null to false),
    ).distinct()
    // Un po' d'aria in meno costa meno dell'eta' dei dati; le scritte piu' piccole, di piu'.
    val tries = listOf(0 to true, 1 to true, 0 to false, 1 to false, 2 to true, 2 to false).filter { (_, footer) -> footerAllowed || !footer }
    val wantHours = density.hourCount > 0 && texts.hours.isNotEmpty()
    for (hours in if (wantHours) listOf(true, false) else listOf(false)) {
      for (days in (if (hours) density.dayCount.coerceAtMost(texts.days) else 0) downTo 0) {
        for ((shown, range) in sides) for ((squeeze, footer) in tries) yield(Choice(hours, days, squeeze, footer, shown, range))
      }
    }
  }
  // Meno ore, piuttosto che ore che si toccano.
  val columns = (density.hourCount downTo minOf(3, density.hourCount)).firstOrNull { it > 0 && hourWidest(WIDGET_LEAST_SP) + HOUR_GAP <= width / it } ?: density.hourCount
  val best = choices.firstOrNull { choice ->
    heightOf(choice) <= height &&
      (!choice.hours || hourWidest(hourSpOf(choice)) + HOUR_GAP <= width / columns) &&
      !(texts.stale && !choice.footer && !ageFits)
  } ?: Choice(hours = false, days = 0, squeeze = 2, footer = false, status = status.takeIf { texts.validTime != null }, range = false)
  val left = height - heightOf(best)
  val name = place(topOf(best) + left.coerceAtLeast(0f))
  val nameExtra = (ruler.height(name.sp, name.lines) - topOf(best)).coerceAtLeast(0f)
  val besideWidth = listOfNotNull(
    best.status?.let { shown -> statusText!!.let { text -> if (shown.lines == 1) ruler.width(text, shown.sp) else text.split(' ').maxOf { ruler.width(it, shown.sp) } } },
    texts.range.takeIf { best.range }?.let { ruler.width(it, WIDGET_LEAST_SP) },
    texts.age.takeIf { texts.stale && !best.footer }?.let { ruler.width(it, WIDGET_LEAST_SP) },
  ).maxOrNull()
  return WeatherPlan(
    place = name,
    heroSp = hero(ruler.height(heroLeast) + (left - nameExtra).coerceAtLeast(0f), besideWidth?.let { ceil(it) + HERO_GAP } ?: 0f),
    status = best.status,
    range = best.range,
    ageBesideHero = texts.stale && !best.footer,
    hourCount = if (best.hours) columns else 0,
    hourSp = hourSpOf(best),
    gapDp = gapOf(best),
    dayCount = best.days,
    footer = best.footer,
  )
}

private const val PLACE_GAP = 4f
private const val HERO_GAP = 8f
private const val HOUR_ICON = 20f
/** L'aria fra un'ora e quella accanto. */
private const val HOUR_GAP = 3f
private const val DAY_ROW = 28f
