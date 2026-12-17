package dev.pampa.fluidweather.feature.settings

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ui.GlassAction
import dev.pampa.fluidweather.core.ui.GlassActionTags
import java.time.Duration
import kotlinx.coroutines.launch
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

/** Il primo avvio: i tasti restano fermi in fondo mentre le pagine scorrono, e «Più tardi» nasce dal principale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingStageTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var pager: PagerState
  private var granted by mutableStateOf(false)
  private val taps = mutableListOf<String>()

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

  /** Pagina 0 benvenuto, pagina 1 un permesso da dare, pagina 2 la fine: come il primo avvio vero, in piccolo. */
  private fun scene(fontScale: Float = 1f) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val scope = rememberCoroutineScope()
        val state = rememberPagerState { 3 }.also { pager = it }
        fun go(name: String) {
          taps += name
          scope.launch { state.animateScrollToPage(state.currentPage + 1) }
        }
        val asking = state.targetPage == 1 && !granted
        CompositionLocalProvider(
          LocalDensity provides Density(LocalDensity.current.density, fontScale),
          LocalFluidCanvasBackdrop provides backdrop,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
            OnboardingStage(
              pagerState = state,
              primary = if (asking) GlassAction("Consenti la posizione") { taps += "consenti" } else GlassAction("Avanti") { go("avanti") },
              secondary = if (asking) GlassAction("Più tardi") { go("tardi") } else null,
              modifier = Modifier.fillMaxSize(),
            ) { index ->
              Spacer(Modifier.height(900.dp))
              Text("Fine pagina $index", Modifier.testTag("end_$index"))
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

  @Test fun moreChoicesAreBornFromTheMainButtonWhichStaysAtTheBottom() {
    scene()
    val before = bounds(GlassActionTags.Primary)

    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(96)
    val out = FluidGlassContainerDiagnostics.lastJourney
    assertTrue("$out", out.any { it.fromId == GlassActionTags.Primary && it.toId == GlassActionTags.Primary && it.change == "Matched" })
    assertTrue("$out", out.any { it.change == "BornFromNeighbour" && it.bornFromId == GlassActionTags.Primary })
    advance(1_500)
    assertEquals(1, pager.currentPage)
    val later = bounds(GlassActionTags.Secondary)
    assertEquals(before.bottom.value, maxOf(later.bottom, bounds(GlassActionTags.Primary).bottom).value, 1f)

    granted = true
    Snapshot.sendApplyNotifications()
    advance(96)
    val back = FluidGlassContainerDiagnostics.lastJourney
    assertTrue("$back", back.any { it.change == "MergeIntoNeighbour" && it.mergesIntoId == GlassActionTags.Primary })
    advance(1_500)
    assertEquals(before.bottom.value, bounds(GlassActionTags.Primary).bottom.value, 1f)
    assertEquals(0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
  }

  @Test fun aQuickSecondTapWhileThePageMovesDoesNotAskForThePermission() {
    scene()
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(64)
    assertTrue("la pagina si muove", pager.isScrollInProgress)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    assertEquals(listOf("avanti"), taps)
    assertEquals(1, pager.currentPage)

    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(64)
    assertEquals(listOf("avanti", "consenti"), taps)
  }

  /**
   * Ancorata in fondo, la riga cresce verso l'alto: per l'engine il tasto principale deve **salire** quanto sale sullo
   * schermo. Con un contenitore grande quanto i tasti risulterebbe fermo, e il viaggio partirebbe dal posto sbagliato.
   */
  @Test fun whenTheRowGrowsTheEngineSeesTheMainButtonRise() {
    scene(fontScale = 2f)
    fun inGlass() = FluidGlassContainerDiagnostics.lastRest.single { it.id == GlassActionTags.Primary }.bounds.top / 2f
    fun onScreen() = bounds(GlassActionTags.Primary).top.value
    val glass = inGlass()
    val screen = onScreen()
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    assertTrue("i tasti sono uno sotto l'altro", bounds(GlassActionTags.Secondary).top >= bounds(GlassActionTags.Primary).bottom)
    assertTrue("sale: $screen -> ${onScreen()}", onScreen() < screen - 40f)
    assertEquals(onScreen() - screen, inGlass() - glass, 1f)
  }

  @Test fun theButtonsNeverCoverTheEndOfThePageAtDoubleFontScale() {
    scene(fontScale = 2f)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    // Non `performScrollTo`: con l'orologio fermo aspetta per sempre uno scorrimento animato.
    compose.onNode(
      SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and hasAnyDescendant(hasTestTag("end_1")),
    ).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
    advance(1_000)
    val top = minOf(bounds(GlassActionTags.Primary).top, bounds(GlassActionTags.Secondary).top)
    assertTrue("${bounds("end_1")} sopra $top", bounds("end_1").bottom <= top)
  }
}
