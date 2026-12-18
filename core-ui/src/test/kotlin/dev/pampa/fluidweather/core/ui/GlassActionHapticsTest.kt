package dev.pampa.fluidweather.core.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSizing
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEngine
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.FluidHaptics
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Il doppio tocco di TalkBack suona `PressClick` dalla nostra azione semantica: si confronta col click dell'engine su un
 * `FluidGlassButton` qualunque, e si guarda che il dito non suoni due volte.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassActionHapticsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var primary by mutableStateOf(GlassAction("Avanti") { primaryTaps++ })
  private var secondary by mutableStateOf<GlassAction?>(null)
  private var primaryTaps = 0
  private var referenceTaps = 0

  private val buzzes = mutableListOf<FluidHapticEvent>()
  private val haptics = object : FluidHaptics {
    override val engine = FluidHapticEngine.Platform
    override fun play(event: FluidHapticEvent) { buzzes += event }
  }

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
  }

  @After fun stop() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
  }

  private fun talkBackOn() {
    val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
    shadowOf(manager).setEnabled(true)
    shadowOf(manager).setTouchExplorationEnabled(true)
    shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
  }

  private fun advance(ms: Long) {
    var left = ms
    while (left > 0) {
      compose.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      left -= 16
    }
  }

  private fun change(block: () -> Unit) {
    block()
    Snapshot.sendApplyNotifications()
  }

  private fun scene() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidHaptics provides haptics, LocalFluidCanvasBackdrop provides backdrop) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
            Column {
              FluidGlassContainer(Modifier.width(304.dp)) {
                GlassActionRow(primary, secondary, Modifier.fillMaxWidth())
              }
              // Il riferimento: lo stesso tasto dell'engine, senza la nostra azione semantica.
              FluidGlassContainer(Modifier.width(304.dp)) {
                FluidGlassButton(
                  text = "Riferimento",
                  onClick = { referenceTaps++ },
                  haptic = FluidHapticEvent.Tap,
                  size = FluidGlassSize.Large,
                  sizing = FluidButtonSizing.Flexible,
                  style = FluidGlassButtonStyle.Prominent,
                  modifier = Modifier.testTag("reference"),
                )
              }
            }
          }
        }
      }
    }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    advance(200)
  }

  private fun composeView(): View {
    fun find(view: View): View? {
      if (view.javaClass.name.endsWith("AndroidComposeView")) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return requireNotNull(find(compose.activity.window.decorView))
  }

  private fun talkBackClick(tag: String): Boolean {
    val node = compose.onNodeWithTag(tag).fetchSemanticsNode().id
    var done = false
    compose.runOnUiThread { done = composeView().accessibilityNodeProvider.performAction(node, AccessibilityNodeInfo.ACTION_CLICK, null) }
    return done
  }

  private fun fingerTap(tag: String) {
    val center = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center
    compose.onRoot().performTouchInput { down(center); up() }
  }

  /** Fuori dalla pausa: TalkBack sul nostro tasto suona esattamente come TalkBack su un tasto dell'engine. */
  @Test fun talkBackClickSoundsExactlyLikeTheEngineClick() {
    talkBackOn()
    scene()
    advance(1_000)
    buzzes.clear()
    assertTrue(talkBackClick("reference"))
    advance(64)
    val reference = buzzes.toList()
    buzzes.clear()
    assertTrue(talkBackClick(GlassActionTags.Primary))
    advance(64)
    assertEquals(1, referenceTaps)
    assertEquals(1, primaryTaps)
    assertEquals("engine: $reference", listOf(FluidHapticEvent.PressClick), reference)
    assertEquals("nostro: $buzzes, engine: $reference", reference, buzzes)
  }

  /** Nella pausa TalkBack conta, e suona una volta sola. */
  @Test fun talkBackClickInThePauseBuzzesOnce() {
    talkBackOn()
    secondary = GlassAction("Ripristina") {}
    scene()
    advance(1_000)
    change { secondary = null }
    advance(64)
    buzzes.clear()
    assertTrue(talkBackClick(GlassActionTags.Primary))
    advance(64)
    assertEquals(1, primaryTaps)
    assertEquals(listOf(FluidHapticEvent.PressClick), buzzes)
  }

  /** Il dito non passa dalla nostra azione semantica: un solo click, e gli stessi colpi del tasto dell'engine. */
  @Test fun aFingerTapStillBuzzesOnceLikeTheEngine() {
    scene()
    advance(1_000)
    buzzes.clear()
    fingerTap("reference")
    advance(64)
    val reference = buzzes.toList()
    buzzes.clear()
    fingerTap(GlassActionTags.Primary)
    advance(64)
    assertEquals(1, referenceTaps)
    assertEquals(1, primaryTaps)
    assertEquals("un solo click: $buzzes", 1, buzzes.count { it == FluidHapticEvent.PressClick })
    assertEquals("nostro: $buzzes, engine: $reference", reference, buzzes)
  }

  /** Controllo: nella pausa il dito non conta e non vibra. */
  @Test fun aFingerTapInThePauseIsSilent() {
    secondary = GlassAction("Ripristina") {}
    scene()
    advance(1_000)
    change { secondary = null }
    advance(64)
    buzzes.clear()
    fingerTap(GlassActionTags.Primary)
    advance(64)
    assertEquals(0, primaryTaps)
    assertEquals(emptyList<FluidHapticEvent>(), buzzes)
  }
}
