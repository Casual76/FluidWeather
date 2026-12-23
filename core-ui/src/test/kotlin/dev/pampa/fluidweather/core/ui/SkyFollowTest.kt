@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.glass.backdrop.AndroidRuntimeShader
import dev.antigravity.fluidengine.ui.glass.backdrop.RuntimeShader
import dev.antigravity.fluidengine.ui.glass.backdrop.SharedRuntimeShaders
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.testing.pixels
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

/** La testata che si allarga sposta il sole di una trentina di dp: ci deve scivolare, non saltare ne' spegnersi per strada. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkyFollowTest {

  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** «Sereno». */
  private val text = SkyText(110f, 250f, 300f, 360f, 92f, 205f, 247f)
  private val sun = CelestialBody(CelestialBody.Kind.SUN, 0.3f, 0.3f, 1f, true, 40.0)

  /** Le scritte si allargano fino a [right], e dopo ogni fotogramma si guarda [look]. */
  private fun <T> widen(right: Float, look: () -> T): List<T> {
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    val seen = mutableListOf(look())
    compose.runOnUiThread { text.leftPx = 360f - right; text.rightPx = right; Snapshot.sendApplyNotifications() }
    repeat(60) { compose.mainClock.advanceTimeBy(16L); seen += look() }
    return seen
  }

  private fun List<Offset>.steps() = zipWithNext { a, b -> (a - b).getDistance() }

  private fun places(animated: Boolean): List<Offset> {
    lateinit var follow: SkyFollow
    compose.setContent { follow = rememberSkyFollow(text, animated)!! }
    // «Parzialmente nuvoloso», che accanto lascia meno cielo.
    return widen(292f) { follow.place(sun.x, sun.y, 360f, 800f) }.also { places ->
      assertEquals(TextOnSky.place(sun.x, sun.y, text, 360f, 800f), places.last())
      assertTrue("Il sole doveva spostarsi: $places", (places.first() - places.last()).getDistance() > 15f)
    }
  }

  @Test
  fun `il sole scivola al suo posto nuovo`() {
    val steps = places(animated = true).steps()
    assertTrue("Un salto di ${steps.max()} dp", steps.max() < 3f)
  }

  @Test
  fun `col movimento ridotto ci va subito`() {
    assertEquals(1, places(animated = false).steps().count { it > 0f })
  }

  /** Un nome lungo arriva quasi al bordo: il sole gli passa accanto per andare vicino al numero. */
  @Test
  fun `mentre scivola non si spegne`() {
    lateinit var follow: SkyFollow
    compose.setContent { follow = rememberSkyFollow(text, animated = true)!! }
    val sky = SkyPalette.sky(DayPhase.DAY, WeatherKind.CLEAR, 5.0)
    val strengths = widen(345f) { TextOnSky.clear(sun, text, Size(360f, 800f), sky, follow).strength }
    assertEquals("$strengths", 1f, strengths.min(), 0f)
  }

  /** Un foglio copre la Home e si richiude: le scritte sono quelle di prima, e nessuno stato deve cambiare. */
  @Test
  fun `riaperta la Home, se niente e' cambiato il cielo non si ridisegna`() {
    var animated by mutableStateOf(true)
    compose.setContent { rememberSkyFollow(text, animated) }
    compose.waitForIdle()
    compose.runOnUiThread { animated = false; Snapshot.sendApplyNotifications() }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    compose.runOnUiThread { animated = true; Snapshot.sendApplyNotifications() }
    var writes = 0
    val watch = Snapshot.registerGlobalWriteObserver { writes++ }
    try {
      repeat(60) { compose.mainClock.advanceTimeBy(16L) }
    } finally {
      watch.dispose()
    }
    assertEquals(0, writes)
  }

  /** Nella scena vera scivola anche il varco delle nuvole, che dice allo shader dov'e' il sole (`uBody`). */
  @Test
  fun `il varco delle nuvole scivola col sole`() {
    val written = mutableListOf<Offset>()
    val spy = object : android.graphics.RuntimeShader(LiveSkyShader.SOURCE) {
      override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float) {
        if (name == LiveSkyShader.BODY) written += Offset(value1, value2)
        super.setFloatUniform(name, value1, value2, value3)
      }
    }
    val shaders = ReflectionHelpers.getStaticField<MutableMap<String, RuntimeShader>>(SharedRuntimeShaders::class.java, "shaders")
    val before = shaders.put(LiveSkyShader.SOURCE, AndroidRuntimeShader(spy))
    try {
      compose.setContent {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = false), systemBars = false) {
          WeatherScene(SkyState(DayPhase.DAY, WeatherKind.PARTLY_CLOUDY, 45.0), SceneQuality.FULL, Modifier.fillMaxSize(), liveSky = true, zone = ZoneOffset.UTC, bodyOverride = sun, text = text)
        }
      }
      widen(292f) { compose.activity.pixels().recycle() }
      val steps = written.steps()
      assertEquals(TextOnSky.place(sun.x, sun.y, text, 360f, 800f), written.last())
      assertTrue("${written.first()}, ${written.last()}", (written.first() - written.last()).getDistance() > 15f)
      assertTrue("Un salto di ${steps.max()} dp", steps.max() < 6f)
    } finally {
      if (before == null) shaders.remove(LiveSkyShader.SOURCE) else shaders[LiveSkyShader.SOURCE] = before
    }
  }
}
