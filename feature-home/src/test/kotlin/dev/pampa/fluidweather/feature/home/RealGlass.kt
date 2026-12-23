@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather.feature.home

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
import androidx.compose.ui.test.junit4.ComposeTestRule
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
 * Il vetro come sul telefono anche in Robolectric, dove di serie non legge che cosa ha dietro e quindi non cambia mai lato: coi
 * ganci di prova dell'engine la sonda legge lo sfondo vero. Il metodo e' della review del lotto 4, coi valori del Tab S9.
 *
 * Qui lo shader di un contenitore porta meno pezzi che sul telefono (due): dal terzo in poi un pezzo resta senza vetro.
 */
class RealGlass : ExternalResource() {
  private val cache get() = ReflectionHelpers.getStaticField<MutableMap<String, RuntimeShader>>(SharedRuntimeShaders::class.java, "shaders")
  private val installed = mutableListOf<String>()

  override fun before() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassProbeDiagnostics.resetForTesting()
    FluidGlassDiagnostics.warmUpEnabled = false
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    for (source in listOf(GlassShaderSources.Body8, GlassShaderSources.BodyFilms8)) for (pieces in 8 downTo 1) {
      try {
        val shader = RuntimeShader(source.text.replace("i < 8; ++i", "i < $pieces; ++i"))
        if (pieces < 8 && cache.putIfAbsent(source.text, shader) == null) installed += source.text
        break
      } catch (error: IllegalArgumentException) {
        if (pieces == 1 || error.message?.contains("program is too large") != true) throw error
      }
    }
    FluidGlassProbeDiagnostics.thumbnailReaderForTesting = ::thumbnail
  }

  override fun after() {
    installed.forEach(cache::remove)
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassProbeDiagnostics.resetForTesting()
  }

  /** Quante volte la sonda ha letto davvero. */
  val readings: Long get() = FluidGlassProbeDiagnostics.totalReadings

  fun frames(count: Int, compose: ComposeTestRule) = repeat(count) {
    Snapshot.sendApplyNotifications()
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** La miniatura dello sfondo che la sonda guarda: 64 x 64 punti, disegnati dal processore. */
  private fun thumbnail(layer: GraphicsLayer): ByteArray? {
    val side = 64
    val node = RenderNode("sonda").apply { setPosition(0, 0, side, side) }
    try {
      CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(node.beginRecording()), Size(side.toFloat(), side.toFloat())) { drawLayer(layer) }
    } finally {
      node.endRecording()
    }
    val render = HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap", RenderNode::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
    val bitmap = (render.invoke(null, node, side, side) as? Bitmap)?.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    val pixels = IntArray(side * side).also { bitmap.getPixels(it, 0, side, 0, 0, side, side) }
    return ByteArray(side * side * 4) { i -> (pixels[i / 4] shr intArrayOf(16, 8, 0, 24)[i % 4]).toByte() }
  }
}
