package dev.pampa.fluidweather.core.ui

import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.platform.testTag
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
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEngine
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.FluidHaptics
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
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

  /** Una pausa del dito, misurata sull'orologio dell'app: un passo di [advance] lo muove di circa 30 ms, non di 16. */
  private fun pauseFor(ms: Long) {
    val end = SystemClock.uptimeMillis() + ms
    while (SystemClock.uptimeMillis() < end) advance(16)
  }

  private val buzzes = mutableListOf<FluidHapticEvent>()
  private val haptics = object : FluidHaptics {
    override val engine = FluidHapticEngine.Platform
    override fun play(event: FluidHapticEvent) { buzzes += event }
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
          LocalFluidHaptics provides haptics,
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
    advance(200)
    assertEquals(0, primaryTaps)
    assertEquals("un tocco a vuoto non vibra", emptyList<FluidHapticEvent>(), buzzes)
    change { primary = GlassAction("Invio") { primaryTaps++ } }
    advance(200)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(200)
    assertEquals(1, primaryTaps)
    assertTrue("$buzzes", FluidHapticEvent.PressClick in buzzes)
  }

  /** I tasti restano sotto il dito: il secondo di due tocchi svelti cadrebbe su un'azione che un attimo prima non c'era. */
  @Test fun afterTheGlassSplitsOrJoinsAQuickTapDoesNotCount() {
    scene()
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertEquals("appena in scena si preme subito", 1, primaryTaps)
    change { secondary = GlassAction("No") { secondaryTaps++ } }
    pauseFor(60)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    pauseFor(200)
    compose.onNodeWithTag(GlassActionTags.Secondary).performClick()
    assertEquals(1 to 0, primaryTaps to secondaryTaps)
    pauseFor(200)
    compose.onNodeWithTag(GlassActionTags.Secondary).performClick()
    assertEquals(1 to 1, primaryTaps to secondaryTaps)

    change { secondary = null }
    pauseFor(60)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertEquals(1, primaryTaps)
    pauseFor(GlassSettleMillis)
    change { primary = GlassAction("Altra scritta") { primaryTaps++ } }
    pauseFor(30)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertEquals("una scritta che cambia non ferma nessuno", 2, primaryTaps)
  }

  /** La stima non dispone i tasti, ma deve dire la verita' su una o due righe e su quanto sono alte. */
  @Test fun theEstimatedHeightIsTheRealOne() {
    val labels = listOf("Avanti" to null, "Sì" to "No", "Consenti la posizione" to "Più tardi", "Avanti" to "Ripristina la copia (17 dic 2026)")
    var row by mutableStateOf(labels[0])
    var scale by mutableStateOf(1f)
    var estimate = 0.dp
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
          val main = GlassAction(row.first) {}
          val side = row.second?.let { GlassAction(it) {} }
          estimate = glassActionRowHeight(main, side, 304.dp)
          GlassActionRow(main, side, Modifier.width(304.dp).testTag("row"))
        }
      }
    }
    for (s in listOf(1f, 1.3f, 2f)) for (l in labels) {
      change { row = l; scale = s }
      compose.waitForIdle()
      val real = bounds("row").let { it.bottom - it.top }
      assertEquals("$l al ${s * 100}%", real.value, estimate.value, 2f)
    }
  }

  @Test fun theTailOfAPageNeverShrinksUntilTheWidthChanges() {
    var height by mutableStateOf(100.dp)
    var width by mutableStateOf(300.dp)
    compose.setContent { Box(Modifier.width(width).testTag("tail").neverShrinks()) { Spacer(Modifier.fillMaxWidth().height(height)) } }
    fun tall() = bounds("tail").let { it.bottom - it.top }.value
    assertEquals(100f, tall(), 0.5f)
    for ((h, expected) in listOf(160.dp to 160f, 80.dp to 160f)) {
      change { height = h }
      compose.waitForIdle()
      assertEquals(expected, tall(), 0.5f)
    }
    change { width = 200.dp }
    compose.waitForIdle()
    assertEquals(80f, tall(), 0.5f)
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
