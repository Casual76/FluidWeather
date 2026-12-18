package dev.pampa.fluidweather.feature.settings

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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

/** Quando i tasti del primo avvio rispondono dopo un passaggio di pagina, coi tasti fermi in fondo e con quelli in coda. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingStagePagesTest {
  private var motion = 1f
  @get:Rule val compose = createComposeRule(object : MotionDurationScale { override val scaleFactor get() = motion })

  private lateinit var pager: PagerState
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

  /** Come OnboardingStageTest: 0 benvenuto, [questions] permessi («Consenti» registra, «Più tardi» va avanti), poi la fine. */
  private fun scene(contentHeight: Dp = 900.dp, questions: IntRange = 1..1, fontScale: Float = 1f, initialPage: Int = 0) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val scope = rememberCoroutineScope()
        val state = rememberPagerState(initialPage = initialPage) { questions.last + 2 }.also { pager = it }
        fun go(name: String) {
          taps += "$name@${state.currentPage}"
          scope.launch { state.animateScrollToPage(state.currentPage + 1) }
        }
        CompositionLocalProvider(
          LocalDensity provides Density(LocalDensity.current.density, fontScale),
          LocalFluidCanvasBackdrop provides backdrop,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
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
              modifier = Modifier.fillMaxHeight().fillMaxWidth(),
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

  private fun center(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes()
    .filter { it.layoutInfo.isPlaced }
    .map { it.boundsInRoot }
    .single { it.left >= -1f && it.right <= compose.onRoot().fetchSemanticsNode().boundsInRoot.width + 1f && it.width > 0f }
    .center

  /** Aspetta che il pager si fermi su [page]; restituisce quanto ci ha messo, sull'orologio di Compose. */
  private fun untilSettledOn(page: Int): Long {
    val start = compose.mainClock.currentTime
    var steps = 0
    while ((pager.isScrollInProgress || pager.settledPage != page) && steps++ < 300) advance(16)
    assertEquals(page, pager.settledPage)
    return compose.mainClock.currentTime - start
  }

  /**
   * Tasti fermi in fondo. La scritta e' cambiata al tocco su «Avanti» (targetPage), e mentre la pagina scorre i tocchi non
   * contano (`atRest`). Quanto restano muti, **dopo** che la pagina e' arrivata e si e' fermata?
   */
  private fun deadAfterArrival(): Pair<Long, Long> {
    scene()
    tapAt(center(GlassActionTags.Primary))
    val scrollMs = untilSettledOn(1)
    val arrived = compose.mainClock.currentTime
    // Due fotogrammi perche' la riga si ricomponga con la pagina ferma: un tocco nel fotogramma stesso dell'arrivo
    // arriverebbe prima della ricomposizione e non misurerebbe niente.
    advance(32)
    val finger = center(GlassActionTags.Primary)
    var dead = -1L
    repeat(60) {
      if (dead < 0) {
        tapAt(finger)
        advance(16)
        if ("consenti@1" in taps) dead = compose.mainClock.currentTime - arrived
      }
    }
    return scrollMs to dead
  }

  @Test fun fixedButtonsAnswerSoonAfterThePageArrives() {
    val (scrollMs, dead) = deadAfterArrival()
    // D-13: 400 ms da quando il tasto vuol dire altro (la scritta e' cambiata al tocco), non da quando la pagina e' ferma.
    assertTrue(
      "pagina ferma dopo $scrollMs ms, poi «Consenti» muto altri $dead ms: ${scrollMs + dead} ms dal cambio di scritta",
      dead >= 0 && scrollMs + dead <= 400 + 96,
    )
  }

  /** A 0,5x: la pagina arriva prima dei 400 ms, la pausa finisce 400 ms dopo il cambio di scritta, non dopo l'arrivo. */
  @Test fun fixedButtonsAtHalfAnimationScale() {
    motion = 0.5f
    val (scrollMs, dead) = deadAfterArrival()
    assertTrue(
      "scorrimento $scrollMs ms, poi muto $dead ms: in tutto ${scrollMs + dead} ms dal cambio di scritta",
      dead >= 0 && scrollMs + dead <= 400 + 96,
    )
  }

  /** Senza animazioni: la pagina arriva in un fotogramma, e la pausa deve esserci tutta (controllo, deve passare). */
  @Test fun fixedButtonsWithoutAnimationsStillWait() {
    motion = 0f
    val (scrollMs, dead) = deadAfterArrival()
    assertTrue("scorrimento $scrollMs ms, muto $dead ms", dead >= 400 - 64)
  }

  private val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

  private fun toTheEnd(page: Int) {
    compose.onNode(scrolls and hasAnyDescendant(hasTestTag("end_$page")))
      .performSemanticsActionScrollBy()
    advance(1_000)
  }

  private fun androidx.compose.ui.test.SemanticsNodeInteraction.performSemanticsActionScrollBy() {
    fetchSemanticsNode().config[SemanticsActions.ScrollBy].action?.invoke(0f, 100_000f)
  }

  /** Il pager col dito: [dx] negativo va avanti. */
  private fun swipe(dx: Float) {
    val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
    val from = Offset(root.width / 2f, root.height * 0.3f)
    compose.onRoot().performTouchInput { down(from) }
    repeat(10) { compose.onRoot().performTouchInput { moveBy(Offset(dx / 10f, 0f)) }; advance(16) }
    compose.onRoot().performTouchInput { up() }
  }

  /**
   * Finestra bassa, tasti in coda. Notifiche lette fino in fondo, si torna alla posizione **col dito**, la si legge fino in
   * fondo e si va avanti **col dito**: appena ferma, un tocco svelto dove sta «Più tardi» delle notifiche non deve contare.
   */
  private fun backAndForthBySwipe(scale: Float) {
    motion = scale
    scene(contentHeight = 500.dp, questions = 1..3)
    val inPage = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().isNotEmpty()
    assertTrue("serve la finestra bassa", inPage)
    compose.onAllNodesWithTag(GlassActionTags.Primary).fetchSemanticsNodes().first { it.layoutInfo.isPlaced }
      .config[SemanticsActions.OnClick].action?.invoke()
    untilSettledOn(1); advance(1_000)
    toTheEnd(1)
    tapAt(center(GlassActionTags.Secondary))
    untilSettledOn(2); advance(1_000)
    toTheEnd(2)
    val notifications = center(GlassActionTags.Secondary)
    swipe(+300f)
    untilSettledOn(1); advance(1_000)
    toTheEnd(1)
    swipe(-300f)
    untilSettledOn(2)
    val now = center(GlassActionTags.Secondary)
    advance(96)
    tapAt(now)
    advance(1_500)
    assertEquals(
      "animazioni x$scale: «Più tardi» delle notifiche a $now (prima a $notifications), toccato 96 ms dopo l'arrivo: $taps",
      2, pager.currentPage,
    )
  }

  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun backAndForthBySwipeThenAQuickTapOnLater() = backAndForthBySwipe(1f)

  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun backAndForthBySwipeWithoutAnimations() = backAndForthBySwipe(0f)

  /** Pagina iniziale non 0 (stato ripristinato): i tasti di quella pagina si premono subito, e il primo passaggio aspetta. */
  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun aRestoredPagerStartsOnAPageThatAnswers() {
    scene(contentHeight = 500.dp, questions = 1..3, initialPage = 2)
    toTheEnd(2)
    tapAt(center(GlassActionTags.Primary))
    advance(64)
    assertEquals(listOf("consenti@2"), taps)
  }
}
