package dev.pampa.fluidweather.feature.settings

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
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
import kotlin.math.abs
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
  /** Le animazioni di sistema spente, o dimezzate: si cambia dentro una prova, prima di [scene]. */
  private var motion = 1f
  @get:Rule val compose = createComposeRule(object : MotionDurationScale { override val scaleFactor get() = motion })

  private var copy by mutableStateOf(false)
  private var width by mutableStateOf(Dp.Unspecified)
  private var height by mutableStateOf(Dp.Unspecified)
  private var scale by mutableStateOf(1f)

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

  /**
   * Pagina 0 benvenuto, [questions] i permessi da dare, poi la fine: come il primo avvio vero, in piccolo. Con [copy] il
   * benvenuto propone anche la copia da ripristinare; [copyMayCome] dice alle pagine che potrebbe arrivare.
   */
  private fun scene(
    fontScale: Float = 1f,
    contentHeight: Dp = 900.dp,
    settle: Boolean = true,
    reduced: Boolean = false,
    questions: IntRange = 1..1,
    copyMayCome: Boolean = false,
  ) {
    scale = fontScale
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = reduced), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val scope = rememberCoroutineScope()
        val state = rememberPagerState { questions.last + 2 }.also { pager = it }
        fun go(name: String) {
          taps += name
          scope.launch { state.animateScrollToPage(state.currentPage + 1) }
        }
        CompositionLocalProvider(
          LocalDensity provides Density(LocalDensity.current.density, scale),
          LocalFluidCanvasBackdrop provides backdrop,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
            OnboardingStage(
              pagerState = state,
              title = "Pagina ${state.targetPage}",
              actions = List(questions.last + 2) { page ->
                if (page in questions && !granted) {
                  StageActions(GlassAction("Consenti la posizione") { taps += "consenti" }, GlassAction("Più tardi") { go("tardi") })
                } else {
                  StageActions(GlassAction("Avanti") { go("avanti") }, if (page == 0 && copy) restore else null)
                }
              },
              modifier = (if (height.isSpecified) Modifier.height(height) else Modifier.fillMaxHeight()).then(if (width.isSpecified) Modifier.width(width) else Modifier.fillMaxWidth()),
              mayCome = if (copyMayCome) StageActions(GlassAction("Avanti") {}, expected) else null,
            ) { index ->
              Spacer(Modifier.height(contentHeight))
              Text("Fine pagina $index", Modifier.testTag("end_$index"))
            }
          }
        }
      }
    }
    if (!settle) return
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    advance(200)
  }

  private var restore by mutableStateOf(GlassAction("Ripristina la copia (17 dic 2026, 21:05)") { taps += "ripristina" })
  private var expected by mutableStateOf(restore)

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

  /** Quanto si sposta al massimo, in un fotogramma, il testo di una pagina piu' corta dello schermo. */
  private fun worstStep(page: Int, ms: Long): Float {
    var last: Float? = null
    var worst = 0f
    repeat((ms / 16).toInt()) {
      val now = compose.onAllNodesWithTag("end_$page").fetchSemanticsNodes().singleOrNull()?.positionInRoot?.y?.div(2f)
      if (now != null) last?.let { worst = maxOf(worst, abs(now - it)) }
      last = now
      advance(16)
    }
    return worst
  }

  @Test fun thePageSlidesInsteadOfJumpingWhenTheButtonsBecomeTwo() {
    scene(contentHeight = 100.dp)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    val change = worstStep(page = 1, ms = 1_500)
    assertTrue("i tasti sono uno sotto l'altro", bounds(GlassActionTags.Secondary).top >= bounds(GlassActionTags.Primary).bottom)
    assertTrue("$change dp in un fotogramma", change < 8f)
    granted = true
    Snapshot.sendApplyNotifications()
    val back = worstStep(page = 1, ms = 1_500)
    assertTrue("$back dp in un fotogramma", back < 8f)
  }

  /** Due tocchi nello stesso punto, come li fa un dito: il secondo dopo [gap] ms. */
  private fun twice(tag: String, gap: Long = 192) {
    val finger = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center
    fun tap() = compose.onRoot().performTouchInput { down(finger); up() }
    tap()
    advance(gap)
    tap()
    advance(1_500)
  }

  /**
   * Fra due permessi i tasti restano due e stanno fermi: se la pagina non scorre, o scorre in fretta, il secondo tocco su
   * «Più tardi» salterebbe una domanda mai vista.
   */
  @Test fun aDoubleTapOnLaterDoesNotSkipAQuestion() {
    motion = 0f
    scene(questions = 1..3, reduced = true)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    twice(GlassActionTags.Secondary)
    assertEquals(listOf("avanti", "tardi"), taps)
    assertEquals(2, pager.currentPage)
  }

  @Test fun aDoubleTapOnNextDoesNotAskForThePermissionWhenTheCopyWasThere() {
    motion = 0.5f
    copy = true
    scene()
    twice(GlassActionTags.Primary, gap = 256)
    assertEquals(listOf("avanti"), taps)
    assertEquals(1, pager.currentPage)
  }

  /** Il dito tiene la pagina a meta': la pausa e' finita da un pezzo, ma non si sa ancora su che pagina si restera'. */
  @Test fun whileAFingerHoldsThePageTheButtonsDoNotAnswer() {
    scene()
    compose.onRoot().performTouchInput { down(Offset(680f, 200f)) }
    repeat(12) { compose.onRoot().performTouchInput { moveBy(Offset(-45f, 0f)) }; advance(16) }
    assertEquals(1, pager.targetPage)
    advance(1_000)
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(64)
    assertEquals(emptyList<String>(), taps)
    compose.onRoot().performTouchInput { up() }
    advance(1_500)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertEquals(listOf("consenti"), taps)
  }

  private val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
  private fun inPage() = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().isNotEmpty()

  /** La copia da ripristinare si scopre dopo l'apertura: il testo non deve saltare quando arriva. */
  @Config(qualifiers = "w360dp-h380dp-xhdpi")
  @Test fun aCopyThatArrivesLateDoesNotRearrangeThePage() {
    scene(fontScale = 2f, contentHeight = 100.dp, copyMayCome = true)
    val before = inPage()
    copy = true
    Snapshot.sendApplyNotifications()
    val step = worstStep(page = 0, ms = 1_500)
    assertEquals(before, inPage())
    assertTrue("$step dp in un fotogramma", step < 8f)
  }

  /** Su un tablet i tasti non sono larghi quanto la finestra, e in una finestra che si allarga si sceglie da capo. */
  @Config(qualifiers = "w800dp-h300dp-xhdpi")
  @Test fun theChoiceFollowsTheWidthOfTheButtonsAndOfTheWindow() {
    scene(fontScale = 2f)
    assertTrue("due righe di tasti in 560 dp: scorrono col testo", inPage())
    width = 360.dp
    Snapshot.sendApplyNotifications()
    advance(500)
    assertTrue(inPage())
    granted = true
    width = 700.dp
    Snapshot.sendApplyNotifications()
    advance(500)
    assertTrue("un tasto solo, in una finestra nuova: resta fermo in fondo", !inPage())
  }

  /** Con «Riduci movimento» il testo va al suo posto subito, e non scivola per mezzo secondo. */
  @Test fun withReducedMotionThePageMovesOnce() {
    scene(contentHeight = 100.dp, reduced = true)
    granted = true
    Snapshot.sendApplyNotifications()
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    val settled = bounds("end_1").top
    granted = false
    Snapshot.sendApplyNotifications()
    advance(64)
    val after = bounds("end_1").top
    assertTrue("$settled -> $after", after < settled - 10.dp)
    advance(1_000)
    assertEquals(after.value, bounds("end_1").top.value, 0.5f)
  }

  @Test fun theFirstFrameAlreadyLeavesRoomForTheButtons() {
    compose.mainClock.autoAdvance = false
    scene(contentHeight = 100.dp, settle = false)
    assertTrue(worstStep(page = 0, ms = 800) < 1f)
  }

  @Config(qualifiers = "w360dp-h260dp-xhdpi")
  @Test fun inAVeryLowWindowTheButtonsScrollWithThePage() {
    scene(fontScale = 2f, contentHeight = 100.dp)
    val pages = compose.onNode(hasScrollToIndexAction()).getUnclippedBoundsInRoot()
    assertTrue("la pagina ha tutta l'altezza: $pages", pages.bottom - pages.top >= 259.dp)
    val column = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    fun toTheEnd(page: Int) {
      compose.onNode(column and hasAnyDescendant(hasTestTag("end_$page")))
        .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
      advance(1_000)
    }
    toTheEnd(0)
    compose.onNodeWithTag(GlassActionTags.Primary).assertIsDisplayed().performClick()
    advance(1_500)
    assertEquals(1, pager.currentPage)
    toTheEnd(1)
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed().performClick()
    advance(1_500)
    assertEquals(listOf("avanti", "tardi"), taps)
    assertEquals(2, pager.currentPage)
  }

  /** Con un tasto solo la finestra basterebbe per tenerlo fermo in fondo, ma la disposizione non cambia sotto gli occhi. */
  @Config(qualifiers = "w360dp-h300dp-xhdpi")
  @Test fun aPermissionGivenInALowWindowDoesNotRearrangeThePage() {
    scene(contentHeight = 300.dp)
    fun withItsPage() = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().size
    assertEquals(1, withItsPage())
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    advance(1_500)
    compose.onNode(scrolls and hasAnyDescendant(hasTestTag("end_1"))).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
    advance(1_000)
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed()
    granted = true
    Snapshot.sendApplyNotifications()
    val step = worstStep(page = 1, ms = 1_500)
    assertTrue("$step dp in un fotogramma", step < 1f)
    assertEquals(1, withItsPage())
    compose.onNodeWithTag(GlassActionTags.Primary).assertIsDisplayed()
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
  }

  /** I mesi non sono larghi uguale, e il posto si conta sulla data di oggi: una riga piu' alta non sposta i tasti nella pagina. */
  @Config(qualifiers = "w360dp-h400dp-xhdpi")
  @Test fun aCopyWiderThanExpectedDoesNotMoveTheButtons() {
    expected = GlassAction("Ripristina la copia (1 dic 2026, 11:00)", loading = true) {}
    restore = GlassAction("Ripristina la copia (28 mag 2026, 23:59)") {}
    scene(fontScale = 1.5f, contentHeight = 100.dp, copyMayCome = true)
    assertTrue("all'inizio", !inPage())
    copy = true
    Snapshot.sendApplyNotifications()
    advance(800)
    assertTrue("quando arriva", !inPage())
    restore = GlassAction(restore.label, loading = true) {}
    Snapshot.sendApplyNotifications()
    advance(800)
    assertTrue("mentre lavora", !inPage())
  }

  /**
   * In una colonna stretta, col testo al doppio, la capsula col suo margine stringe la scritta a una lettera per riga
   * (FW-28): la riga supera la finestra. La pagina e «Avanti» devono restare, e ripristinando non si sposta niente.
   */
  @Config(qualifiers = "w267dp-h760dp-xhdpi")
  @Test fun aButtonTallerThanTheWindowNeverTakesThePageAway() {
    expected = GlassAction("Ripristina la copia (1 dic 2026, 11:00)", loading = true) {}
    restore = GlassAction("Ripristina la copia (28 mag 2026, 23:59)") {}
    scene(fontScale = 2f, copyMayCome = true)
    assertTrue("all'inizio", !inPage())
    fun reachable(moment: String) {
      val page = compose.onNode(scrolls and hasAnyDescendant(hasTestTag("end_0")))
      assertEquals(moment, 1520, page.fetchSemanticsNode().size.height)
      assertTrue(moment, inPage())
      page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -10_000f) }
      advance(1_000)
      page.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, (bounds(GlassActionTags.Primary).top.value - 200f) * 2) }
      advance(1_000)
      compose.onNodeWithTag(GlassActionTags.Primary).assertIsDisplayed()
    }
    // Con la copia arriva la sua data, gia' con la rotella.
    copy = true
    expected = GlassAction(restore.label, loading = true) {}
    Snapshot.sendApplyNotifications()
    advance(800)
    reachable("quando arriva")
    restore = GlassAction(restore.label, loading = true) {}
    Snapshot.sendApplyNotifications()
    advance(800)
    reachable("mentre lavora")
    copy = false
    expected = GlassAction("Ripristina la copia (1 dic 2026, 11:00)", loading = true) {}
    Snapshot.sendApplyNotifications()
    advance(800)
    assertTrue("a ripristino finito", inPage())
    compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)
    assertEquals(listOf("avanti"), taps)
  }

  /**
   * A 420 dpi i due margini di 28 dp fanno 148 px, non 147. Con un pixel di troppo la stima teneva una parola su una riga
   * che la capsula manda a capo, e con la rotella la riga vera prendeva tutta la pagina.
   */
  @Config(qualifiers = "w292dp-h593dp-420dpi")
  @Test fun theRowIsMeasuredAtTheSamePixelAsTheButtons() {
    expected = GlassAction("Ripristina la copia (1 dic 2026, 11:00)", loading = true) {}
    restore = GlassAction("Ripristina la copia (28 mag 2026, 23:59)") {}
    width = (765 / 2.625f).dp
    height = (1555 / 2.625f).dp
    scene(fontScale = 2f, copyMayCome = true)
    copy = true
    expected = GlassAction(restore.label, loading = true) {}
    Snapshot.sendApplyNotifications()
    advance(800)
    restore = expected
    Snapshot.sendApplyNotifications()
    advance(800)
    val page = compose.onNode(scrolls and hasAnyDescendant(hasTestTag("end_0"))).fetchSemanticsNode().size.height
    assertTrue("$page px di pagina", page >= 315)
  }

  /** La scelta si rifa' quando cambia una qualsiasi misura della finestra, non solo la larghezza. */
  @Test fun theChoiceIsMadeAgainWhenHeightOrTextSizeChange() {
    scene(fontScale = 1f, contentHeight = 100.dp)
    assertTrue(!inPage())
    height = 260.dp
    Snapshot.sendApplyNotifications()
    advance(500)
    assertTrue("bassa", inPage())
    height = 420.dp
    Snapshot.sendApplyNotifications()
    advance(500)
    assertTrue("di nuovo alta", !inPage())
    scale = 3f
    Snapshot.sendApplyNotifications()
    advance(500)
    assertTrue("testo molto grande", inPage())
  }

  @Test fun theNewPageIsAnnouncedEvenIfTheButtonIsTheSame() {
    scene()
    fun pane(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, name)
    compose.onNode(pane("Pagina 0")).assertExists()
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    advance(1_500)
    compose.onNode(pane("Pagina 1")).assertExists()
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
