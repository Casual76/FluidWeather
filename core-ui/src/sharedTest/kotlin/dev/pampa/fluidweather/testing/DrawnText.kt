package dev.pampa.fluidweather.testing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.TextPaint
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeRect
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.ui.graphics.Color as Ink

/**
 * Un pezzo di scritta com'e' arrivato sullo schermo, da qualunque parte nasca: un `Text`, un numero animato, l'asse di un
 * grafico. [ink] e' dove sta l'inchiostro, [clip] fin dove si puo' disegnare, in px della finestra; [size] la grandezza.
 */
internal class DrawnText(val text: String, val ink: Rect, val clip: Rect, val size: Float, private val again: (Canvas) -> Unit) {

  /**
   * Il contrasto fra l'inchiostro e quello che ha intorno in [picture], nel punto dove si legge peggio: 1 dove una forma lo
   * copre o dove ha lo stesso colore dello sfondo. Null se non c'e' abbastanza inchiostro da guardare.
   */
  fun contrast(picture: Bitmap): Float? {
    val left = floor(ink.left).toInt() - 1
    val top = floor(ink.top).toInt() - 1
    val width = ceil(ink.right).toInt() + 1 - left
    val height = ceil(ink.bottom).toInt() + 1 - top
    if (left < 0 || top < 0 || left + width > picture.width || top + height > picture.height || width <= 0 || height <= 0) return null
    val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    again(Canvas(mask).apply { translate(-left.toFloat(), -top.toFloat()) })
    val drawn = IntArray(width * height).also { mask.getPixels(it, 0, width, 0, 0, width, height) }
    val seen = IntArray(width * height).also { picture.getPixels(it, 0, width, left, top, width, height) }
    mask.recycle()
    val cell = ceil(size).toInt().coerceAtLeast(8)
    return (0 until width step cell).mapNotNull { from ->
      // Il colore vero dell'inchiostro e' nel cuore delle lettere: i bordi sono sfumati. Quelle sottili un cuore non ce l'hanno.
      val solid = mutableListOf<Float>()
      val soft = mutableListOf<Float>()
      val ground = mutableListOf<Float>()
      for (y in 0 until height) for (x in from until minOf(from + cell, width)) {
        val alpha = Color.alpha(drawn[y * width + x])
        val into = when { alpha == 0 -> ground; alpha > 250 -> solid; alpha > 190 -> soft; else -> continue }
        into += Ink(seen[y * width + x]).luminance()
      }
      val on = solid.ifEmpty { soft }.takeIf { solid.size + soft.size >= 6 } ?: return@mapNotNull null
      if (ground.size < 6) return@mapNotNull null
      val (a, b) = (on.average() + 0.05) to (ground.average() + 0.05)
      (maxOf(a, b) / minOf(a, b)).toFloat()
    }.minOrNull()
  }
}

/**
 * Le scritte di questa finestra nell'ordine in cui escono: la si ridisegna su una tela che si segna ogni scritta e lascia
 * perdere il resto (gli shader del vetro una tela senza scheda grafica non li sa fare: per i colori c'e' l'immagine vera).
 */
internal fun View.drawnTexts(): List<DrawnText> {
  val canvas = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
  return TextSpy(canvas).also(::draw).texts.also { canvas.recycle() }
}

@Suppress("DEPRECATION")
private class TextSpy(canvas: Bitmap) : Canvas(canvas) {
  val texts = mutableListOf<DrawnText>()

  override fun drawRect(rect: RectF, paint: Paint) = Unit
  override fun drawRect(rect: android.graphics.Rect, paint: Paint) = Unit
  override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit
  override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) = Unit
  override fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) = Unit
  override fun drawPath(path: Path, paint: Paint) = Unit
  override fun drawPaint(paint: Paint) = Unit
  override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) = Unit
  override fun drawOval(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) = Unit
  override fun drawBitmap(bitmap: Bitmap, src: android.graphics.Rect?, dst: android.graphics.Rect, paint: Paint?) = Unit
  override fun drawBitmap(bitmap: Bitmap, src: android.graphics.Rect?, dst: RectF, paint: Paint?) = Unit
  override fun drawBitmap(bitmap: Bitmap, left: Float, top: Float, paint: Paint?) = Unit

  private fun note(text: String, x: Float, y: Float, paint: Paint, again: Canvas.(Paint) -> Unit) {
    if (text.isBlank() || paint.alpha == 0) return
    val matrix = Matrix().also(::getMatrix)
    fun RectF.onScreen() = also(matrix::mapRect).toComposeRect()
    val bounds = android.graphics.Rect().also { paint.getTextBounds(text, 0, text.length, it) }
    if (bounds.isEmpty) return
    val clip = android.graphics.Rect().also(::getClipBounds)
    val copy = TextPaint(paint).apply { shader = null; colorFilter = null; clearShadowLayer(); color = Color.WHITE }
    texts += DrawnText(
      text, RectF(bounds).apply { offset(x, y) }.onScreen(), if (clip.isEmpty) Rect.Zero else RectF(clip).onScreen(), matrix.mapRadius(paint.textSize),
    ) { it.concat(matrix); it.again(copy) }
  }

  override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
    note(text, x, y, paint) { drawText(text, x, y, it) }
    super.drawText(text, x, y, paint)
  }

  override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
    val part = text.substring(start, end)
    note(part, x, y, paint) { drawText(part, x, y, it) }
    super.drawText(text, start, end, x, y, paint)
  }

  override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
    val part = text.substring(start, end)
    note(part, x, y, paint) { drawText(part, x, y, it) }
    super.drawText(text, start, end, x, y, paint)
  }

  override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) {
    val part = String(text, index, count)
    note(part, x, y, paint) { drawText(part, x, y, it) }
    super.drawText(text, index, count, x, y, paint)
  }

  override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
    val part = String(text, index, count)
    note(part, x, y, paint) { drawTextRun(part, 0, part.length, 0, part.length, x, y, isRtl, it) }
    super.drawTextRun(text, index, count, contextIndex, contextCount, x, y, isRtl, paint)
  }

  override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
    val part = text.substring(start, end)
    note(part, x, y, paint) { drawTextRun(part, 0, part.length, 0, part.length, x, y, isRtl, it) }
    super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
  }
}
