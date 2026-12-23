package dev.pampa.fluidweather.testing

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import org.robolectric.Shadows.shadowOf

/*
 * Un telefono stretto o il testo grande rovinano una scritta in molti modi: la tagliano, la spezzano a meta' parola, la fanno
 * uscire dal suo riquadro, la mettono sopra o sotto un'altra cosa. Qui si guardano tutte le scritte di una schermata due volte:
 * come sono uscite dalla misura (i `Text`), e come sono arrivate sullo schermo ([DrawnText]: anche i numeri animati e gli assi
 * dei grafici, coi ritagli, gli ingrandimenti e quello che le copre), e si dice quali sono rovinate e come.
 *
 * Questi file stanno fuori dai moduli: li compilano i test di chi ne ha bisogno (`sourceSets.test` nei loro `build.gradle`).
 */

private class Written(val node: SemanticsNode, val layout: TextLayoutResult, at: Offset) {
  val text = layout.layoutInput.text.text

  /** Tutto il posto che la scritta ha preso, in coordinate della schermata, anche dove e' ritagliato. */
  val box = Rect(at, layout.size.toSize())

  /** Le righe scritte davvero, in coordinate della schermata; non quelle scorse fuori da una lista. */
  val lines = (0 until layout.lineCount).map { layout.lineBox(it).translate(at) }
    .filter { it.intersect(node.boundsInRoot).height > it.height / 2f }
}

/**
 * Una scritta che per TalkBack dice altro (`clearAndSetSemantics`) non si fa leggere: si prende dal suo modificatore, che pero'
 * e' privato, e si rimisura nella larghezza che ha avuto.
 */
private fun silenced(node: SemanticsNode): Written? {
  val info = node.layoutInfo.getModifierInfo().lastOrNull { it.modifier.javaClass.simpleName in setOf("TextStringSimpleElement", "TextAnnotatedStringElement") }
    ?: return null
  fun field(name: String) = info.modifier.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(info.modifier)
  val text = field("text")
  val size = info.coordinates.size
  val layout = TextMeasurer(field("fontFamilyResolver") as FontFamily.Resolver, node.layoutInfo.density, node.layoutInfo.layoutDirection).measure(
    text as? AnnotatedString ?: AnnotatedString(text as String), field("style") as TextStyle, TextOverflow.Ellipsis, field("softWrap") as Boolean,
    field("maxLines") as Int, constraints = Constraints(maxWidth = size.width, maxHeight = size.height),
  )
  return Written(node, layout, info.coordinates.positionInRoot())
}

/**
 * Dove sta la riga [line] dentro la sua scritta. La semantica rifa' la misura in tutta la larghezza che la scritta poteva
 * prendere: una riga centrata li' risulta piu' a destra di dove e' disegnata.
 */
fun TextLayoutResult.lineBox(line: Int): Rect {
  val width = (getLineRight(line) - getLineLeft(line)).coerceIn(0f, size.width.toFloat())
  val spare = multiParagraph.width - width
  val left = if (spare > 0.5f) getLineLeft(line).coerceAtLeast(0f) / spare * (size.width - width) else 0f
  return Rect(left, getLineTop(line), left + width, getLineBottom(line))
}

/** Le scritte rovinate della schermata, una riga ciascuna; vuoto se si legge tutto. [mayCut]: quelle che possono finire coi puntini. */
fun SemanticsNodeInteractionsProvider.unreadableTexts(mayCut: (String) -> Boolean = { false }): List<String> {
  val nodes = onAllNodes(SemanticsMatcher("ogni nodo") { true }, useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
    .filter { it.layoutInfo.isPlaced }
  return nodes.groupBy { (it.root as ViewRootForTest).view }.flatMap { (view, all) ->
    val written = all.mapNotNull { node ->
      val results = mutableListOf<TextLayoutResult>()
      node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
      results.singleOrNull()?.let { Written(node, it, node.positionInRoot) } ?: silenced(node)
    }.filter { it.text.isNotBlank() }
    written.flatMap { w ->
      listOfNotNull(cut(w)?.takeUnless { mayCut(w.text) }, broken(w), parted(w), escaped(w), glued(w)).map { "«${w.text.oneLine()}»: $it" }
    } + touching(written) + onScreen(view, all, written, mayCut)
  }.distinct()
}

/** Meno di cosi' fra l'inchiostro e quello che ha intorno, e la scritta di fatto non c'e'. */
private const val SEEN = 1.6f

/** La scritta piu' piccola che si legge, in sp del testo normale. */
private const val LEAST_SP = 8f

/** L'attivita' in cui sta [View]. */
private val View.activity: Activity get() = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOf { it as? Activity }

/**
 * Il contrasto di ogni scritta coi pixel che ha intorno, nel punto dove si legge peggio, nell'ordine in cui sono disegnate. Con
 * le tessere sul cielo ha senso solo insieme a [RealGlass].
 */
fun SemanticsNodeInteractionsProvider.textContrasts(): List<Pair<String, Float>> =
  onAllNodes(SemanticsMatcher("ogni nodo") { true }).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view }.distinct().flatMap { view ->
    val picture = view.activity.pixels()
    view.drawnTexts().mapNotNull { text -> text.contrast(picture)?.let { text.text to it } }.also { picture.recycle() }
  }

/** Quello che si vede solo dopo il disegno: ritagli, scritte coperte, invisibili o minuscole, e una sull'altra. */
private fun onScreen(view: View, nodes: List<SemanticsNode>, written: List<Written>, mayCut: (String) -> Boolean): List<String> {
  if (view.width == 0 || view.height == 0) return emptyList()
  val drawn = view.drawnTexts()
  if (drawn.isEmpty()) return emptyList()
  val picture = view.activity.pixels(height = ceil(drawn.maxOf { it.ink.bottom }).toInt() + 2)
  val density = view.resources.displayMetrics.density
  val scrollers = nodes.filter { SemanticsProperties.VerticalScrollAxisRange in it.config || SemanticsProperties.HorizontalScrollAxisRange in it.config }
  // Di chi e' ogni pezzo: del `Text` che lo contiene, se no del nodo piu' piccolo che ha intorno (un numero animato, un grafico).
  fun owner(text: DrawnText): Any? = written.filter { text.text.trim() in it.text && it.box.inflate(2f).contains(text.ink.center) }
    .minByOrNull { (it.box.center - text.ink.center).getDistance() }
    ?: nodes.filter { Rect(it.positionInRoot, it.size.toSize()).contains(text.ink.center) }.minByOrNull { it.size.width.toLong() * it.size.height }?.id
  val owners = drawn.map(::owner)
  fun name(i: Int) = ((owners[i] as? Written)?.text ?: drawn[i].text).oneLine()

  val alone = drawn.flatMapIndexed { i, text ->
    val slack = maxOf(1.5f, text.ink.height * 0.06f)
    // Quello che una lista ha fatto scorrere fuori non e' rovinato: il ritaglio e' il suo bordo.
    fun scrolled(edge: (Rect) -> Float, vertical: Boolean) = scrollers.any { node ->
      (if (vertical) SemanticsProperties.VerticalScrollAxisRange else SemanticsProperties.HorizontalScrollAxisRange) in node.config &&
        abs(edge(node.boundsInRoot) - edge(text.clip)) < 2f
    }
    // Le schede dell'engine ridisegnano le scritte sotto la lente, ritagliate da lei: conta la copia nel riquadro piu' grande.
    val lens = drawn.any { it.text == text.text && (it.ink.center - text.ink.center).getDistance() < 0.7f * text.ink.height && it.clip.area > text.clip.area }
    if (lens) return@flatMapIndexed emptyList()
    val sides = listOfNotNull(
      "sopra".takeIf { text.clip.top - text.ink.top > slack && !scrolled(Rect::top, true) },
      "sotto".takeIf { text.ink.bottom - text.clip.bottom > slack && !scrolled(Rect::bottom, true) },
      "a sinistra".takeIf { text.clip.left - text.ink.left > slack && !scrolled(Rect::left, false) },
      "a destra".takeIf { text.ink.right - text.clip.right > slack && !scrolled(Rect::right, false) },
    )
    val whole = text.clip.inflate(slack).let { text.ink.left >= it.left && text.ink.right <= it.right && text.ink.top >= it.top && text.ink.bottom <= it.bottom }
    listOfNotNull(
      sides.takeIf { it.isNotEmpty() && !mayCut(name(i)) }?.let { "tagliata ${it.joinToString(" e ")}" },
      "troppo piccola".takeIf { text.size < LEAST_SP * density },
      text.takeIf { whole }?.contrast(picture)?.takeIf { it < SEEN }?.let { "non si vede (%.2f:1)".format(Locale.ROOT, it) },
    ).map { "«${name(i)}»: $it" }
  }
  val pairs = drawn.indices.flatMap { i ->
    (i + 1 until drawn.size).mapNotNull { j ->
      val (a, b) = drawn[i] to drawn[j]
      val over = a.ink.intersect(b.ink)
      when {
        over.width < 1.5f || over.height < 0.15f * minOf(a.ink.height, b.ink.height) -> null
        owners[i] is Written && owners[i] == owners[j] -> null
        // La stessa scritta disegnata due volte nello stesso posto e' una sola: le schede dell'engine la ripetono sotto la lente.
        a.text == b.text && (a.ink.topLeft - b.ink.topLeft).getDistance() < 1.5f -> null
        a.ink.intersect(a.clip).intersect(b.ink.intersect(b.clip)).let { it.width < 1.5f || it.height < 1.5f } -> null
        else -> "«${name(i)}» e «${name(j)}»: una sull'altra"
      }
    }
  }
  picture.recycle()
  return alone + pairs
}

private val Rect.area get() = width * height

private fun String.oneLine() = replace('\n', '⏎')

private fun cut(w: Written): String? {
  val layout = w.layout
  val whole = layout.multiParagraph
  val cut = whole.didExceedMaxLines || whole.height > layout.size.height + 1 ||
    (0 until layout.lineCount).any { layout.isLineEllipsized(it) || layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 2 }
  return if (cut) "tagliata" else null
}

/** Si va a capo a uno spazio o dopo il trattino di una parola composta, mai dentro una parola, un numero o una misura («km/h»). */
private fun broken(w: Written): String? {
  val text = w.text
  val breaks = (0 until w.layout.lineCount - 1).map { w.layout.getLineEnd(it) }.filter { it in 1 until text.length }
  val bad = breaks.firstOrNull {
    !text[it - 1].isWhitespace() && !text[it].isWhitespace() && !(text[it - 1] in "-–—" && text[it].isLetter())
  } ?: return null
  return "spezzata in «${text.substring(0, bad).takeLastWhile { !it.isWhitespace() }}» e «${text.substring(bad).takeWhile { !it.isWhitespace() }}»"
}

/** Un numero su una riga e la sua unita' su quella dopo. */
private val Parted = Regex("""\d\s+(°[CF]?|%|km/h|mph|m/s|kn|mm|cm|in|hPa|mbar|mmHg|inHg|kPa|km|mi|m|ft|h|min|µg/m³|AM|PM)\b?$""")

private fun parted(w: Written): String? = (1 until w.layout.lineCount).firstNotNullOfOrNull { line ->
  val at = w.layout.getLineStart(line)
  val unit = w.text.substring(at).takeWhile { !it.isWhitespace() }.trimEnd(',', '.', ';', ')')
  if (Parted.containsMatchIn(w.text.substring(0, at) + unit)) "ha «$unit» a capo, lontano dal suo numero" else null
}

/** «35%· vento»: Android toglie gli spazi in testa alle risorse, e il separatore resta attaccato. */
private fun glued(w: Written): String? =
  if (w.text.contains(Regex("[^\\s\u00A0]·|·[^\\s\u00A0]"))) "ha un separatore attaccato" else null

/** Fuori dal suo riquadro di lato (in una fila che scorre e' normale). */
private fun escaped(w: Written): String? {
  val scrolls = generateSequence(w.node) { it.parent }.any { SemanticsProperties.HorizontalScrollAxisRange in it.config }
  if (scrolls) return null
  val seen = w.node.boundsInRoot
  return if (seen.height > 1f && seen.width < w.node.size.width - 1) "esce dal suo riquadro" else null
}

/**
 * Due scritte sulla stessa riga senza nemmeno uno spazio in mezzo, o una sull'altra. La stessa scritta due volte e' una sola:
 * le schede dell'engine la disegnano anche sotto la lente.
 */
private fun touching(written: List<Written>): List<String> = buildList {
  val density = written.firstOrNull()?.node?.layoutInfo?.density?.density ?: return@buildList
  written.forEachIndexed { i, a ->
    for (j in i + 1 until written.size) {
      val b = written[j]
      if (a.text != b.text && a.lines.any { la -> b.lines.any { lb -> la.touches(lb, 2f * density) } }) {
        add("«${a.text.oneLine()}» e «${b.text.oneLine()}»: si toccano")
      }
    }
  }
}

private fun Rect.touches(other: Rect, gap: Float): Boolean {
  if (width < 1f || other.width < 1f) return false
  val sameRow = minOf(bottom, other.bottom) - maxOf(top, other.top) > 0.5f * minOf(height, other.height)
  return sameRow && maxOf(left, other.left) - minOf(right, other.right) < gap
}

/** Un orario per le macchine, un codice, un buco nella frase: a voce non vogliono dire niente. */
private val Machine = Regex("""\[\w+/\w+]|[+−-]\d\d:\d\d|\d{4}-\d\d-\d\d|%\d|\bnull\b|\bNaN\b""")

/** Una parola gridata in mezzo a una frase («MODELLO»); nei titoli scritti in maiuscolo invece e' solo un carattere. */
private val Shouted = Regex("""\b(?!EUMETNET|AMOLED)\p{Lu}{5,}\b""")

/** Che cosa TalkBack non saprebbe dire: tasti senza un nome, e frasi scritte per le macchine invece che per chi ascolta. */
fun SemanticsNodeInteractionsProvider.badlySpoken(): List<String> =
  onAllNodes(SemanticsMatcher("ogni nodo") { true }).fetchSemanticsNodes(atLeastOneRootRequired = false)
    .filter { it.layoutInfo.isPlaced && SemanticsProperties.HideFromAccessibility !in it.config }
    .flatMap { node ->
      val config = node.config
      val described = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + listOfNotNull(config.getOrNull(SemanticsProperties.StateDescription))
      val written = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + listOfNotNull(config.getOrNull(SemanticsProperties.EditableText)?.text)
      val named = (described + written).any { it.isNotBlank() }
      val label = config.getOrNull(SemanticsActions.OnClick)?.label
      ((described + written + listOfNotNull(label)).filter { Machine.containsMatchIn(it) } + described.filter { Shouted.containsMatchIn(it) }).map { "«${it.oneLine()}»: non si dice cosi'" } +
        listOfNotNull("un tasto senza nome in ${node.boundsInRoot}".takeIf { SemanticsActions.OnClick in config && !named && node.size.width > 0 })
    }.distinct()

/** La finestra com'e' disegnata, vetro e cielo compresi, fino a [height] px dalla cima. */
fun Activity.pixels(height: Int = Int.MAX_VALUE): Bitmap {
  System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
  val view = window.decorView
  val image = Bitmap.createBitmap(view.width, minOf(view.height, height), Bitmap.Config.ARGB_8888)
  var status = -1
  PixelCopy.request(window, android.graphics.Rect(0, 0, image.width, image.height), image, { status = it }, Handler(Looper.getMainLooper()))
  shadowOf(Looper.getMainLooper()).idle()
  check(status == PixelCopy.SUCCESS) { "PixelCopy: $status" }
  return image
}

/** Quanti punti hanno il giallo pieno del sole delle icone, che la luna non ha: dice se un'icona e' di giorno o di notte. */
fun Bitmap.sunPoints(): Int {
  val points = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
  val hsv = FloatArray(3)
  return points.count { argb -> android.graphics.Color.colorToHSV(argb, hsv); hsv[0] in 25f..52f && hsv[1] > 0.55f && hsv[2] > 0.8f }
}

/** Dove finiscono le immagini da guardare; senza, le prove girano e basta. */
private val shots: File? = System.getenv("FLUIDWEATHER_SHOTS")?.let(::File)

/** Salva la finestra in `$FLUIDWEATHER_SHOTS/<nome>.png`, tagliata a [height] px. */
fun Activity.shoot(name: String, height: Int = Int.MAX_VALUE) {
  val dir = shots ?: return
  val image = pixels().let { Bitmap.createBitmap(it, 0, 0, it.width, minOf(it.height, height)) }
  File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
