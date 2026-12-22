package dev.pampa.fluidweather.testing

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionInRoot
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
import java.io.File
import org.robolectric.Shadows.shadowOf

/*
 * Un telefono stretto o il testo grande rovinano una scritta in quattro modi: la tagliano, la spezzano a meta' parola, la
 * fanno uscire dal suo riquadro o la appiccicano a quella accanto. Qui si guardano tutte le scritte di una schermata, cosi'
 * come sono uscite dalla misura, e si dice quali sono rovinate e come.
 *
 * Questo file sta fuori dai moduli: lo compilano i test di chi ne ha bisogno (`sourceSets.test` nei loro `build.gradle`).
 */

private class Written(val node: SemanticsNode, val layout: TextLayoutResult, at: Offset) {
  val text = layout.layoutInput.text.text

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
  val written = onAllNodes(SemanticsMatcher("ogni nodo") { true }, useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)
    .filter { it.layoutInfo.isPlaced }
    .mapNotNull { node ->
      val results = mutableListOf<TextLayoutResult>()
      node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
      results.singleOrNull()?.let { Written(node, it, node.positionInRoot) } ?: silenced(node)
    }
    .filter { it.text.isNotBlank() }
  val problems = written.flatMap { w ->
    listOfNotNull(cut(w)?.takeUnless { mayCut(w.text) }, broken(w), escaped(w), glued(w)).map { "«${w.text.oneLine()}»: $it" }
  }
  return (problems + touching(written)).distinct()
}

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

/** La finestra com'e' disegnata, vetro e cielo compresi. */
fun Activity.pixels(): Bitmap {
  System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
  val view = window.decorView
  val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
  var status = -1
  PixelCopy.request(window, android.graphics.Rect(0, 0, view.width, view.height), image, { status = it }, Handler(Looper.getMainLooper()))
  shadowOf(Looper.getMainLooper()).idle()
  check(status == PixelCopy.SUCCESS) { "PixelCopy: $status" }
  return image
}

/** Dove finiscono le immagini da guardare; senza, le prove girano e basta. */
private val shots: File? = System.getenv("FLUIDWEATHER_SHOTS")?.let(::File)

/** Salva la finestra in `$FLUIDWEATHER_SHOTS/<nome>.png`, tagliata a [height] px. */
fun Activity.shoot(name: String, height: Int = Int.MAX_VALUE) {
  val dir = shots ?: return
  val image = pixels().let { Bitmap.createBitmap(it, 0, 0, it.width, minOf(it.height, height)) }
  File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
