@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather.core.ui

import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.glass.quality.android.FluidGlassResources
import dev.antigravity.fluidengine.ui.glass.quality.android.glassWindowFor
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Le icone vanno al passo del cielo, e si fermano quando non serve. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class WeatherIconClockTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var active by mutableStateOf(true)
  private var reduced by mutableStateOf(false)
  private var interval by mutableStateOf(SceneBudgetPolicy.FPS_30_MILLIS)
  private var clock: WeatherIconClock? = null
  private val scroll = ScrollState(0)
  private var page: View? = null
  private val app = object : LifecycleOwner {
    override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
  }

  private fun pass(millis: Long) {
    compose.mainClock.advanceTimeBy(millis, ignoreFrameDuration = true)
    shadowOf(Looper.getMainLooper()).idle()
  }

  /**
   * Quante volte in mezzo secondo le icone chiedono di ridisegnarsi. Il mezzo secondo e' quello di Robolectric, che coi
   * fotogrammi corre un po' piu' di quello di Compose e senza sta fermo: il conto sta basso, mai alto.
   */
  private fun redraws(): Int {
    repeat(50) { pass(4) }
    val running = clock ?: return 0
    val end = SystemClock.uptimeMillis() + 500
    val phases = generateSequence { running.phase.also { pass(4) }.takeIf { SystemClock.uptimeMillis() < end } }
    return phases.take(200).zipWithNext().count { (a, b) -> a != b }
  }

  private fun marked(): Int = page!!.let { FluidGlassResources.get(it.context).renderState(glassWindowFor(it, true)).ambient.marks }

  private fun scrollTo(value: Int) = compose.runOnUiThread {
    runBlocking { scroll.scrollTo(value) }
    Snapshot.sendApplyNotifications()
    // Senza uno schermo vero nessuno chiede il posizionamento nuovo.
    val content = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
    (content.getChildAt(0) as RootForTest).measureAndLayoutForTest()
  }

  @Test fun `stesso passo del cielo, ferme se non si vedono, col movimento ridotto e con l'app dietro`() {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = reduced), systemBars = false) {
        CompositionLocalProvider(LocalLifecycleOwner provides app) {
          ProvideWeatherIconClock(active = active, frameIntervalMillis = interval) {
            clock = LocalWeatherIconClock.current
            page = LocalView.current
            Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
              repeat(3) { AnimatedWeatherIcon(WeatherKind.CLEAR, 24.dp) }
              Spacer(Modifier.height(4_000.dp))
            }
          }
        }
      }
    }
    val before = marked()
    redraws().let { assertTrue("30 al secondo: $it in mezzo", it in 8..16) }
    // L'engine sa che non e' la pagina a muoversi, e il battito e' quello del cielo.
    assertTrue("fotogrammi segnati all'engine: ${marked() - before}", marked() - before >= 8)
    val beat = LiveSkyMotion.sharedBeat.atNanos
    redraws()
    assertTrue("il battito del cielo e' fermo", LiveSkyMotion.sharedBeat.atNanos > beat)
    interval = 67L
    redraws().let { assertTrue("15 al secondo: $it in mezzo", it in 4..8) }
    interval = 0L
    assertEquals("budget fermo", 0, redraws())
    interval = SceneBudgetPolicy.FPS_30_MILLIS

    reduced = true
    assertEquals("movimento ridotto", 0, redraws())
    reduced = false
    active = false
    assertEquals("coperte", 0, redraws())
    active = true
    redraws().let { assertTrue("riprendono: $it", it >= 8) }

    scrollTo(2_000)
    assertEquals("fuori dallo schermo", 0, redraws())
    scrollTo(0)
    redraws().let { assertTrue("riprendono: $it", it >= 8) }
    app.lifecycle.currentState = Lifecycle.State.STARTED
    assertEquals("app dietro", 0, redraws())
  }
}
