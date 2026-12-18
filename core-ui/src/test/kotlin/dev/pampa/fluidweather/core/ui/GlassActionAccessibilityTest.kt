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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEngine
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.FluidHaptics
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * TalkBack passa dal provider vero di AndroidComposeView (performAction ACTION_CLICK), non da
 * `config[OnClick]` del nodo unito. Si guarda che cosa vede e che cosa fa un servizio d'accessibilita'.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassActionAccessibilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private var primary by mutableStateOf(GlassAction("Avanti") { primaryTaps++ })
  private var secondary by mutableStateOf<GlassAction?>(null)
  private var primaryTaps = 0
  private var secondaryTaps = 0

  private val buzzes = mutableListOf<FluidHapticEvent>()
  private val haptics = object : FluidHaptics {
    override val engine = FluidHapticEngine.Platform
    override fun play(event: FluidHapticEvent) { buzzes += event }
  }

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    // TalkBack acceso, come lo vede Compose: servizio attivo ed esplorazione al tocco.
    val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
    shadowOf(manager).setEnabled(true)
    shadowOf(manager).setTouchExplorationEnabled(true)
    shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
  }

  @After fun stop() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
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
            FluidGlassContainer(Modifier.width(304.dp)) {
              GlassActionRow(primary, secondary, Modifier.fillMaxWidth())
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
    return requireNotNull(find(compose.activity.window.decorView)) { "AndroidComposeView non trovata" }
  }

  private fun id(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().id
  private fun info(tag: String): AccessibilityNodeInfo {
    val node = id(tag)
    return requireNotNull(composeView().accessibilityNodeProvider.createAccessibilityNodeInfo(node)) { "nessun nodo per $tag" }
  }
  private fun talkBackClick(tag: String): Boolean {
    val node = id(tag)
    var done = false
    compose.runOnUiThread { done = composeView().accessibilityNodeProvider.performAction(node, AccessibilityNodeInfo.ACTION_CLICK, null) }
    return done
  }
  private fun AccessibilityNodeInfo.canClick() = actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
  private fun AccessibilityNodeInfo.said() = "${text ?: ""}|${contentDescription ?: ""}"

  /** Nella pausa (il vicino se n'e' appena andato) il doppio tocco di TalkBack, dal provider vero, conta una volta. */
  @Test fun theRealProviderClicksDuringThePause() {
    secondary = GlassAction("Ripristina") { secondaryTaps++ }
    scene()
    advance(1_000)
    change { secondary = null }
    advance(64)
    val node = info(GlassActionTags.Primary)
    assertTrue("acceso: ${node.isEnabled}", node.isEnabled)
    assertTrue("ACTION_CLICK: ${node.actionList}", node.canClick())
    assertTrue("performAction restituisce vero", talkBackClick(GlassActionTags.Primary))
    advance(32)
    assertEquals(1, primaryTaps)
  }

  /** Un solo nodo premibile per tasto, anche nell'albero non unito: la nostra azione e quella dell'engine stanno insieme. */
  @Test fun oneClickableNodePerButton() {
    secondary = GlassAction("Più tardi") { secondaryTaps++ }
    scene()
    advance(1_000)
    val unmerged = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
    assertEquals("nodi premibili: ${unmerged.map { it.config }}", 2, unmerged.size)
    // E sono proprio quelli dei due tasti.
    val tagged = setOf(id(GlassActionTags.Primary), id(GlassActionTags.Secondary))
    assertEquals(tagged, unmerged.map { it.id }.toSet())
    assertTrue(unmerged.all { it.config.getOrNull(SemanticsActions.OnClick)?.label == null })
  }

  /** Mentre lavora: spento per TalkBack, e il doppio tocco non fa niente. Spento davvero (enabled = false): lo stesso. */
  @Test fun loadingAndDisabledAreNotPressableByTalkBack() {
    scene()
    advance(1_000)
    change { primary = GlassAction("Avanti", loading = true) { primaryTaps++ } }
    advance(64)
    val busy = info(GlassActionTags.Primary)
    assertFalse("occupato: si dice spento", busy.isEnabled)
    assertFalse("occupato: performAction", talkBackClick(GlassActionTags.Primary))
    advance(32)
    assertEquals(0, primaryTaps)

    change { primary = GlassAction("Segnala", enabled = false) { primaryTaps++ } }
    advance(600)
    val off = info(GlassActionTags.Primary)
    assertFalse("spento", off.isEnabled)
    assertFalse("spento: performAction", talkBackClick(GlassActionTags.Primary))
    advance(32)
    assertEquals(0, primaryTaps)

    change { primary = GlassAction("Segnala") { primaryTaps++ } }
    advance(600)
    assertTrue(talkBackClick(GlassActionTags.Primary))
    advance(32)
    assertEquals(1, primaryTaps)
  }

  /**
   * Fuori dalla pausa il doppio tocco di TalkBack faceva il click dell'engine (`fluidPressable`: «le stesse due azioni per il
   * puntatore, la tastiera e TalkBack»), col suo colpo. Ora prende la nostra scorciatoia: si guarda se il colpo resta.
   */
  @Test fun talkBackClickStillBuzzesLikeTheEngineClick() {
    scene()
    advance(1_000)
    buzzes.clear()
    assertTrue(talkBackClick(GlassActionTags.Primary))
    advance(64)
    assertEquals(1, primaryTaps)
    assertEquals("colpi", listOf(FluidHapticEvent.PressClick), buzzes)
  }
}
