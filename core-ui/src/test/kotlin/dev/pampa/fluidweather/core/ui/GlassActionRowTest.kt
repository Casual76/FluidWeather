package dev.pampa.fluidweather.core.ui

import android.os.Looper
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il tasto accanto nasce dal principale e ci rientra, e la riga regge testo al 200%, RTL e scritte lunghe. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassActionRowTest {
  @get:Rule val compose = createComposeRule()

  private var primary by mutableStateOf(GlassAction("Avanti") { primaryTaps++ })
  private var secondary by mutableStateOf<GlassAction?>(null)
  private var primaryTaps = 0
  private var secondaryTaps = 0

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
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

  private fun scene(fontScale: Float = 1f, direction: LayoutDirection = LayoutDirection.Ltr) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalDensity provides Density(LocalDensity.current.density, fontScale),
          LocalLayoutDirection provides direction,
          LocalFluidCanvasBackdrop provides backdrop,
        ) {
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

  private fun bounds(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

  @Test fun theSecondButtonIsBornFromTheFirstAndGoesBackIntoIt() {
    scene()
    assertEquals(0L, FluidGlassContainerDiagnostics.totalJourneys)

    change {
      primary = GlassAction("Consenti") { primaryTaps++ }
      secondary = GlassAction("Più tardi") { secondaryTaps++ }
    }
    advance(64)
    val out = FluidGlassContainerDiagnostics.lastJourney
    assertTrue("$out", out.any { it.fromId == GlassActionTags.Primary && it.toId == GlassActionTags.Primary && it.change == "Matched" })
    assertTrue("$out", out.any { it.toId == GlassActionTags.Secondary && it.change == "BornFromNeighbour" && it.bornFromId == GlassActionTags.Primary })
    advance(1_000)

    change {
      primary = GlassAction("Avanti") { primaryTaps++ }
      secondary = null
    }
    advance(64)
    val back = FluidGlassContainerDiagnostics.lastJourney
    assertTrue("$back", back.any { it.fromId == GlassActionTags.Secondary && it.change == "MergeIntoNeighbour" && it.mergesIntoId == GlassActionTags.Primary })
    advance(1_000)
    assertEquals(1, FluidGlassContainerDiagnostics.lastRest.size)
    assertEquals("ordine dei modificatori", 0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
  }

  @Test fun shortLabelsShareTheRowAndEachButtonKeepsItsAction() {
    secondary = GlassAction("No") { secondaryTaps++ }
    scene()
    val main = bounds(GlassActionTags.Primary)
    val side = bounds(GlassActionTags.Secondary)
    assertTrue("$side $main", side.right < main.left && main.right <= 304.5.dp)
    assertTrue("scritte su una riga: $side $main", listOf(main, side).all { it.bottom - it.top < 60.dp })
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    compose.onNodeWithTag(GlassActionTags.Secondary).performClick()
    advance(64)
    assertEquals(1 to 1, primaryTaps to secondaryTaps)
  }

  @Test fun rightToLeftMirrorsTheRow() {
    secondary = GlassAction("No") { secondaryTaps++ }
    scene(direction = LayoutDirection.Rtl)
    assertTrue(bounds(GlassActionTags.Secondary).left > bounds(GlassActionTags.Primary).right)
  }

  @Test fun longLabelsAtDoubleFontScaleGoOneBelowTheOther() {
    primary = GlassAction("Consenti il riconoscimento") { primaryTaps++ }
    secondary = GlassAction("Più tardi") { secondaryTaps++ }
    scene(fontScale = 2f)
    val main = bounds(GlassActionTags.Primary)
    val side = bounds(GlassActionTags.Secondary)
    assertTrue("$main $side", side.top >= main.bottom)
    assertTrue("$main $side", listOf(main, side).all { it.bottom - it.top >= 48.dp && it.right <= 304.5.dp })
  }

  @Test fun aLoadingActionCannotBePressed() {
    primary = GlassAction("Invio", loading = true) { primaryTaps++ }
    scene()
    compose.onNodeWithTag(GlassActionTags.Primary).assertIsNotEnabled()
      .assertRangeInfoEquals(ProgressBarRangeInfo.Indeterminate).performClick()
    assertEquals(0, primaryTaps)
  }

  /** Dentro un contenitore l'engine non sbiadisce il vetro di un tasto spento: la tinta d'accento lo farebbe sembrare acceso. */
  @Test fun aDisabledActionIsNotTintedAndGetsItsTintWhenItTurnsOn() {
    fun tint() = FluidGlassContainerDiagnostics.lastRest.single { it.id == GlassActionTags.Primary }.drawnTint
    secondary = GlassAction("No") { secondaryTaps++ }
    primary = GlassAction("Scegli", enabled = false) { primaryTaps++ }
    scene()
    val off = tint()
    val plain = FluidGlassContainerDiagnostics.lastRest.single { it.id == GlassActionTags.Secondary }.drawnTint
    assertEquals("spento e' vetro chiaro come quello accanto", plain, off)
    compose.onNodeWithTag(GlassActionTags.Primary).assertIsNotEnabled().performClick()
    assertEquals(0, primaryTaps)

    change { primary = GlassAction("Segnala") { primaryTaps++ } }
    advance(1_000)
    val on = tint()
    assertNotEquals(off, on)
    change { primary = GlassAction("Segnala", loading = true) { primaryTaps++ } }
    advance(1_000)
    assertEquals("al lavoro non e' spento", on, tint())
  }
}
