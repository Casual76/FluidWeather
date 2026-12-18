package dev.pampa.fluidweather.feature.settings

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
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

/** Mentre la pagina scorre i tasti del primo avvio non contano e non vibrano, col dito e con TalkBack; e le due disposizioni. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingStageReadyTest {
  private var motion = 1f
  @get:Rule val compose = createComposeRule(object : MotionDurationScale { override val scaleFactor get() = motion })

  private lateinit var pager: PagerState
  private val taps = mutableListOf<String>()
  private val buzzes = mutableListOf<FluidHapticEvent>()
  private val haptics = object : FluidHaptics {
    override val engine = FluidHapticEngine.Platform
    override fun play(event: FluidHapticEvent) { buzzes += event }
  }
  private var stageHeight by mutableStateOf<Dp?>(null)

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

  /** Come OnboardingStagePagesTest: 0 benvenuto, [questions] permessi («Consenti» registra, «Più tardi» va avanti), la fine. */
  private fun scene(contentHeight: Dp = 900.dp, questions: IntRange = 1..1) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val scope = rememberCoroutineScope()
        val state = rememberPagerState { questions.last + 2 }.also { pager = it }
        fun go(name: String) {
          taps += "$name@${state.currentPage}"
          scope.launch { state.animateScrollToPage(state.currentPage + 1) }
        }
        CompositionLocalProvider(LocalFluidCanvasBackdrop provides backdrop, LocalFluidHaptics provides haptics) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
            val h = stageHeight
            OnboardingStage(
              pagerState = state,
              title = "Pagina ${state.targetPage}",
              actions = List(questions.last + 2) { page ->
                if (page in questions) {
                  StageActions(GlassAction("Consenti") { taps += "consenti@$page" }, GlassAction("Più tardi") { go("tardi") })
                } else {
                  StageActions(GlassAction("Avanti") { go("avanti") })
                }
              },
              modifier = Modifier.fillMaxWidth().then(if (h == null) Modifier.fillMaxSize() else Modifier.height(h)),
            ) { index ->
              Spacer(Modifier.height(contentHeight))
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

  private fun tapAt(finger: Offset) = compose.onRoot().performTouchInput { down(finger); up() }

  private fun visible(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
    .filter { it.layoutInfo.isPlaced }
    .filter {
      val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
      val b = it.boundsInRoot
      b.width > 0f && b.left >= -1f && b.right <= root.width + 1f && b.top >= -1f && b.bottom <= root.height + 1f
    }

  private fun center(tag: String) = visible(tag).single().boundsInRoot.center

  /** Come il provider d'accessibilita' (performAction ACTION_CLICK): l'azione OnClick del nodo, non unito. */
  private fun talkBack(tag: String) {
    val node = visible(tag).single()
    compose.runOnUiThread { node.config[SemanticsActions.OnClick].action!!.invoke() }
  }

  private fun untilSettledOn(page: Int) {
    var steps = 0
    while ((pager.isScrollInProgress || pager.settledPage != page) && steps++ < 300) advance(16)
    assertEquals(page, pager.settledPage)
  }

  /** TalkBack, tasti fermi: «Avanti», e mentre la pagina scorre un secondo doppio tocco sul principale (ora «Consenti»). */
  @Test fun talkBackWhileThePageSlidesNeitherCountsNorBuzzes() {
    scene()
    talkBack(GlassActionTags.Primary)
    advance(96)
    assertTrue("la pagina scorre ancora", pager.isScrollInProgress)
    buzzes.clear()
    talkBack(GlassActionTags.Primary)
    advance(16)
    assertTrue("il secondo doppio tocco non conta: $taps", "consenti@1" !in taps)
    assertEquals("un doppio tocco che non conta non vibra", emptyList<FluidHapticEvent>(), buzzes)
  }

  /**
   * Dito, tasti fermi, animazioni lente (x2): la pausa finisce 400 ms dopo il tocco e la pagina scorre ancora. Un tocco li'
   * non conta, e non vibra come uno che e' servito. A 1x la finestra e' di circa 30 ms.
   */
  @Test fun aFingerTapWhileThePageStillSlidesIsSilent() {
    motion = 2f
    scene()
    tapAt(center(GlassActionTags.Primary))
    val start = compose.mainClock.currentTime
    while (compose.mainClock.currentTime - start < 480) advance(16)
    assertTrue("la pagina scorre ancora a x2", pager.isScrollInProgress)
    buzzes.clear()
    tapAt(center(GlassActionTags.Primary))
    advance(16)
    assertTrue("non conta: $taps", "consenti@1" !in taps)
    assertEquals("un tocco che non conta non vibra", emptyList<FluidHapticEvent>(), buzzes)
  }

  /**
   * Tasti in coda, pagine corte (i tasti si vedono senza scorrere, e quelli della pagina dopo stanno nello stesso punto).
   * Due tocchi svelti su «Più tardi»: il secondo cade sul «Più tardi» della domanda dopo e non deve contare.
   */
  private fun inPageDoubleLater(scale: Float) {
    motion = scale
    scene(contentHeight = 40.dp, questions = 1..3)
    val inPage = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().isNotEmpty()
    assertTrue("serve la finestra bassa", inPage)
    talkBack(GlassActionTags.Primary)
    untilSettledOn(1); advance(1_000)
    val finger = center(GlassActionTags.Secondary)
    tapAt(finger)
    if (scale == 0f) advance(32) else { untilSettledOn(2); advance(32) }
    assertEquals("ora sulla seconda domanda", 2, pager.currentPage)
    assertEquals("il «Più tardi» dopo sta sotto il dito", finger, center(GlassActionTags.Secondary))
    tapAt(finger)
    advance(1_500)
    assertEquals("animazioni x$scale: $taps", 2, pager.currentPage)
  }

  private val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun inPageQuickDoubleLaterWithoutAnimations() = inPageDoubleLater(0f)

  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun inPageQuickDoubleLaterAfterTheSlide() = inPageDoubleLater(1f)

  /**
   * La finestra cambia (testo, multi-finestra) e i tasti passano da fermi in fondo a in coda e ritorno: in nessun fotogramma
   * se ne vedono due righe, e non si resta senza.
   */
  @Test fun fixedAndInPageNeverShareAFrame() {
    scene(contentHeight = 40.dp, questions = 1..3)
    talkBack(GlassActionTags.Primary)
    untilSettledOn(1); advance(1_000)
    for (h in listOf(250.dp, 800.dp, 250.dp)) {
      stageHeight = h
      Snapshot.sendApplyNotifications()
      repeat(6) {
        advance(16)
        assertEquals("altezza $h, fotogramma $it: principali in vista", 1, visible(GlassActionTags.Primary).size)
      }
    }
  }
}
