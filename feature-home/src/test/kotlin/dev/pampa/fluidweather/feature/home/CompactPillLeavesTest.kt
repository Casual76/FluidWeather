package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.pixels
import java.io.File
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * FW-34 · La pillola in alto se ne va tutta insieme, vetro e scritta. Il vetro vuoto restava sopra la testata per un terzo di
 * secondo (Alessio, 24/12/2026: «sparisce male e non con una animazione»). Con `FLUIDWEATHER_SHOTS` salva il filmato.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h300dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompactPillLeavesTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private var hidden by mutableStateOf(true)
  private var film = "via"
  private var shot = 0

  private fun show(reducedMotion: Boolean = false) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = reducedMotion), systemBars = false) {
        val sky = rememberGlassBackdrop()
        Box(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize().glassBackdropSource(sky).background(Brush.verticalGradient(listOf(Color(0xFF1D5CBF), Color(0xFF6DA3E3)))))
          CompactHeader(-8.0, rememberLazyGridState(1), remember { HeaderCollapseState() }, sky, onTap = {}, hidden = hidden, Modifier.align(Alignment.TopCenter), WeatherKind.CLOUDY)
        }
      }
    }
    frames(30)
  }

  private fun frames(count: Int) = repeat(count) {
    Snapshot.sendApplyNotifications()
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** In scena e ferma. Il vetro sceglie quanto scurirsi leggendo i pixel, quindi si assesta solo dopo che lo si e' disegnato. */
  private fun settled(): Float {
    set(gone = false)
    repeat(3) { frames(30); covered() }
    return covered()
  }

  /** Quanto l'ombra sotto la pillola scurisce il cielo, appena oltre il contenitore. */
  private fun shadow(image: Bitmap = image()): Int = (image.getPixel(1, 116) and 255) - (image.getPixel(image.width / 2, 116) and 255)

  private fun set(gone: Boolean) { hidden = gone; Snapshot.sendApplyNotifications() }

  private fun image(): Bitmap = compose.activity.pixels().let { Bitmap.createBitmap(it, 0, 0, it.width, 160) }.also { strip ->
    System.getenv("FLUIDWEATHER_SHOTS")?.let { File(it, "pillola-$film").apply { mkdirs() } }
      ?.let { folder -> File(folder, "%03d.png".format(shot++)).outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) } }
  }

  /** Quanti punti, su cento, non sono il cielo: il gradiente e' uguale su tutta la riga, il primo a sinistra lo dice. */
  private fun covered(image: Bitmap = image()): Float {
    var count = 0
    for (y in 0 until image.height step 2) for (x in 0 until image.width step 2) {
      val (a, b) = image.getPixel(x, y) to image.getPixel(1, y)
      if (listOf(0, 8, 16).any { abs((a shr it and 255) - (b shr it and 255)) > 8 }) count++
    }
    return count * 400f / (image.width * image.height)
  }

  private fun written() = compose.onAllNodes(hasText("-8°", substring = true)).fetchSemanticsNodes().isNotEmpty()

  @Test fun vetroEScrittaSparisconoInsiemeEInFretta() {
    show()
    val full = settled()
    assertTrue("la pillola c'e': $full", full > 5f && written())
    set(gone = true)
    val film = (1..14).map { frames(1); covered() to written() }
    // Sempre meno, mai una capsula vuota: finche' si vede il vetro c'e' anche la scritta.
    film.zipWithNext { (a, _), (b, _) -> assertTrue("$film", b <= a + 1f) }
    assertTrue("vetro senza scritta: $film", film.none { (glass, text) -> glass > 0.5f && !text })
    assertEquals("dopo due decimi di secondo non copre piu' niente: $film", 0f, film.last().first, 0.05f)
    frames(40)
    assertEquals(0f, covered(), 0.05f)
  }

  /** Sfumando la pagina intera della pillola, l'ombra che esce dal contenitore si tagliava di netto al primo fotogramma. */
  @Test fun ancheLOmbraSfumaConLei() {
    film = "ombra"
    show(); settled()
    val shade = shadow()
    assertTrue("sotto la pillola c'e' un'ombra: $shade", shade >= 4)
    set(gone = true)
    val after = (1..12).map { frames(1); shadow() }
    assertTrue("$shade poi $after", after[2] >= shade / 2 && after.zipWithNext().all { (a, b) -> b <= a + 1 } && after.last() <= 1)
  }

  @Test fun seTornaMentreStaSparendoRiparteDaDovEra() {
    film = "torna"
    show()
    val full = settled()
    set(gone = true); frames(5)
    set(gone = false)
    val back = (1..14).map { frames(1); assertTrue("la scritta c'e' sempre", written()); covered() }
    // Due punti di tolleranza: sfumando su un foglio a parte il bordo dell'ombra passa la soglia un fotogramma prima.
    back.zipWithNext { a, b -> assertTrue("$back", b >= a - 2f) }
    frames(20)
    assertEquals("$back", full, covered(), 1f)
  }

  @Test fun suEGiuDiScattoFinisceSempreGiusta() {
    film = "scatto"
    show()
    settled()
    for (step in listOf(1, 3, 2, 7, 1, 1, 12, 4, 9, 2)) { set(gone = !hidden); frames(step) }
    val full = settled()
    assertTrue("$full", full > 5f && written())
    set(gone = true); frames(1); set(gone = false); frames(1); set(gone = true); frames(14)
    assertEquals(0f, covered(), 0.05f)
    assertTrue(!written())
  }

  @Test fun colMovimentoRidottoSfumaSoltanto() {
    film = "ridotto"
    show(reducedMotion = true); settled()
    fun width() = image().let { strip -> (0 until strip.width).filter { x -> abs((strip.getPixel(x, 60) and 255) - (strip.getPixel(1, 60) and 255)) > 3 }.let { if (it.isEmpty()) 0 else it.last() - it.first() } }
    val before = width()
    set(gone = true); frames(4)
    assertEquals("non si stringe", before.toFloat(), width().toFloat(), 4f)
    frames(10)
    assertEquals(0f, covered(), 0.05f)
  }
}
