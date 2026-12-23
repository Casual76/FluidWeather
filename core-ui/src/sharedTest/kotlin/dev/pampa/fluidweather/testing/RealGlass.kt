@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather.testing

import android.graphics.Bitmap
import android.graphics.HardwareRenderer
import android.graphics.RenderNode
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.glass.backdrop.RuntimeShader
import dev.antigravity.fluidengine.ui.glass.backdrop.SharedRuntimeShaders
import dev.antigravity.fluidengine.ui.glass.field.FluidGlassProbeDiagnostics
import dev.antigravity.fluidengine.ui.glass.field.GlassShaderSources
import java.time.Duration
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * Il vetro come sul telefono. In Robolectric la sonda dell'engine non legge che cosa ha dietro, e il vetro resta quello di
 * serie: le immagini di tessere, barra e tasti sopra il cielo non dicono la verita', e i contrasti nemmeno. Con questa regola,
 * messa prima di quella di Compose, la sonda legge davvero lo sfondo; dopo ogni cambio di scena si chiama [settle]. Il metodo e'
 * della review del lotto 4, coi valori del Tab S9.
 *
 * Qui lo shader di un contenitore porta meno pezzi che sul telefono (due): dal terzo in poi un pezzo resta senza vetro.
 */
class RealGlass : ExternalResource() {
  private val shaders get() = ReflectionHelpers.getStaticField<MutableMap<String, RuntimeShader>>(SharedRuntimeShaders::class.java, "shaders")
  private val installed = mutableListOf<String>()

  override fun before() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassProbeDiagnostics.resetForTesting()
    FluidGlassDiagnostics.warmUpEnabled = false
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    // Il compilatore di Robolectric rifiuta i corpi da otto forme, troppo lunghi per lui: gliene bastano meno.
    for (source in listOf(GlassShaderSources.Body8, GlassShaderSources.BodyFilms8)) {
      val (shapes, shader) = (8 downTo 1).firstNotNullOf { shapes ->
        try {
          shapes to RuntimeShader(source.text.replace("i < 8; ++i", "i < $shapes; ++i"))
        } catch (error: IllegalArgumentException) {
          if (error.message?.contains("program is too large") == true) null else throw error
        }
      }
      if (shapes < 8 && shaders.putIfAbsent(source.text, shader) == null) installed += source.text
    }
    FluidGlassProbeDiagnostics.thumbnailReaderForTesting = ::thumbnail
  }

  override fun after() {
    installed.forEach(shaders::remove)
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassProbeDiagnostics.resetForTesting()
  }

  /** Quante volte la sonda ha letto davvero. */
  val readings: Long get() = FluidGlassProbeDiagnostics.totalReadings

  /**
   * Lascia al vetro il tempo di leggere lo sfondo e di prendere il lato giusto: la sonda legge ogni tanto, e il vetro cambia in
   * mezzo secondo. [fresh]: lo sfondo e' nuovo, e deve averlo letto.
   */
  fun settle(rule: AndroidComposeTestRule<*, *>, fresh: Boolean = true) {
    val before = readings
    rule.mainClock.autoAdvance = false
    for (count in listOf(6, 40, 14)) {
      repeat(count) {
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      }
      // Il disegno e' quello che fa chiedere la lettura dopo.
      rule.activity.pixels().recycle()
    }
    if (fresh) check(readings > before) { "il vetro non ha letto lo sfondo" }
  }

  /** Lo sfondo in 64 x 64 punti, come lo chiede la sonda. */
  private fun thumbnail(layer: GraphicsLayer): ByteArray? {
    val node = RenderNode("sonda").apply { setPosition(0, 0, SIDE, SIDE) }
    val canvas = node.beginRecording()
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(canvas), Size(SIDE.toFloat(), SIDE.toFloat())) { drawLayer(layer) }
    node.endRecording()
    val render = HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap", RenderNode::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    val bitmap = (render.invoke(null, node, SIDE, SIDE) as? Bitmap)?.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    val pixels = IntArray(SIDE * SIDE).also { bitmap.getPixels(it, 0, SIDE, 0, 0, SIDE, SIDE) }
    return ByteArray(pixels.size * 4) { i -> (pixels[i / 4] shr intArrayOf(16, 8, 0, 24)[i % 4]).toByte() }
  }

  private companion object {
    const val SIDE = 64
  }
}
