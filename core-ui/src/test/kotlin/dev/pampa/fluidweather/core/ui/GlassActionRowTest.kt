package dev.pampa.fluidweather.core.ui

import android.os.Looper
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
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
  private var moment by mutableStateOf(0)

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

  private val buzzes = mutableListOf<FluidHapticEvent>()
  private val haptics = object : FluidHaptics {
    override val engine = FluidHapticEngine.Platform
    override fun play(event: FluidHapticEvent) { buzzes += event }
  }

  private fun change(block: () -> Unit) {
    block()
    Snapshot.sendApplyNotifications()
  }

  /** Con [atTheBottom] la riga sta in fondo a un vetro alto quanto la pagina, come nel primo avvio. */
  private fun scene(fontScale: Float = 1f, direction: LayoutDirection = LayoutDirection.Ltr, atTheBottom: Boolean = false) {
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
            if (atTheBottom) {
              FluidGlassContainer(Modifier.size(304.dp, 600.dp)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                  GlassActionRow(primary, secondary, Modifier.fillMaxWidth(), moment = moment)
                }
              }
            } else {
              FluidGlassContainer(Modifier.width(304.dp)) {
                GlassActionRow(primary, secondary, Modifier.fillMaxWidth(), moment = moment)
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

  private fun tapMain() = compose.onNodeWithTag(GlassActionTags.Primary).performClick()
  private fun tapSide() = compose.onNodeWithTag(GlassActionTags.Secondary).performClick()

  /** I tasti restano sotto il dito: il secondo di due tocchi svelti cadrebbe su un'azione che un attimo prima non c'era. */
  @Test fun afterTheGlassSplitsOrJoinsAQuickTapDoesNotCount() {
    scene()
    tapMain()
    assertEquals("appena in scena si preme subito", 1, primaryTaps)
    change {
      primary = GlassAction("Un'altra") { primaryTaps++ }
      secondary = GlassAction("Annulla") { secondaryTaps++ }
    }
    advance(32)
    buzzes.clear()
    tapMain()
    tapSide()
    advance(GlassSettleMillis - 96)
    tapSide()
    assertEquals(1 to 0, primaryTaps to secondaryTaps)
    assertEquals("un tocco che non conta non vibra", emptyList<FluidHapticEvent>(), buzzes)
    advance(112)
    tapSide()
    tapMain()
    assertEquals(2 to 1, primaryTaps to secondaryTaps)
    assertTrue("$buzzes", FluidHapticEvent.PressClick in buzzes)

    change {
      primary = GlassAction("Segnala") { primaryTaps++ }
      secondary = null
    }
    advance(32)
    tapMain()
    assertEquals(2, primaryTaps)
    advance(GlassSettleMillis)
    change { primary = GlassAction("Segnala: pioggia") { primaryTaps++ } }
    advance(32)
    tapMain()
    assertEquals("una scritta che cambia e basta non ferma nessuno", 3, primaryTaps)
  }

  /** «Avanti» resta «Avanti» anche se accanto nasce «Ripristina»: aspetta solo chi e' appena arrivato. */
  @Test fun aButtonThatDoesNotChangeKeepsAnswering() {
    scene()
    change { secondary = GlassAction("No") { secondaryTaps++ } }
    advance(32)
    tapMain()
    tapSide()
    assertEquals(1 to 0, primaryTaps to secondaryTaps)
  }

  private fun center(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.center
  private fun touch(at: Offset) = compose.onRoot().performTouchInput { down(at); up() }

  /** «Ripristina» se ne va e «Avanti» si allarga dove stava il dito: quel tocco era per il tasto che non c'e' piu'. */
  @Test fun whenTheSideButtonGoesTheMainOneWaitsWhereItWas() {
    secondary = GlassAction("Ripristina la copia (17 dic 2026, 21:05)") { secondaryTaps++ }
    scene(atTheBottom = true)
    advance(1_000)
    val finger = center(GlassActionTags.Secondary)
    change { secondary = null }
    advance(32)
    val main = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().boundsInRoot
    assertTrue("il dito e' ora su «Avanti»: $finger in $main", main.contains(finger))
    touch(finger)
    advance(64)
    assertEquals(0, primaryTaps)
    advance(GlassSettleMillis)
    touch(finger)
    assertEquals(1, primaryTaps)
  }

  /** TalkBack preme il tasto che ha appena detto: nella pausa il suo doppio tocco conta, una volta. */
  @Test fun talkBackCountsDuringThePause() {
    secondary = GlassAction("Ripristina") { secondaryTaps++ }
    scene()
    advance(1_000)
    change { secondary = null }
    advance(64)
    val node = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode()
    assertTrue("si dice premibile", SemanticsProperties.Disabled !in node.config)
    node.config[SemanticsActions.OnClick].action?.invoke()
    advance(32)
    assertEquals(1, primaryTaps)
    // Mentre lavora no: si dice occupato, e il doppio tocco non parte di nuovo.
    change { primary = GlassAction("Avanti", loading = true) { primaryTaps++ } }
    advance(64)
    val busy = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode()
    assertTrue("si dice occupato", SemanticsProperties.Disabled in busy.config)
    busy.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
    advance(32)
    assertEquals(1, primaryTaps)
  }

  /** LazyColumn riusa le righe: una riga nuova non eredita il posto tenuto per un'altra. */
  @Test fun aReusedListRowDoesNotInheritTheHeldTail() {
    val wrong = mutableListOf<String>()
    lateinit var list: LazyListState
    compose.setContent {
      list = rememberLazyListState()
      LazyColumn(Modifier.size(300.dp, 400.dp), state = list) {
        items(60, contentType = { 0 }) { i ->
          Spacer(Modifier.testTag("row_$i").fillMaxWidth().shrinksOutOfSight().height(if (i % 5 == 0) 300.dp else 60.dp))
        }
      }
    }
    compose.waitForIdle()
    for (target in 1 until 50 step 3) {
      compose.runOnIdle { runBlocking { list.scrollToItem(target) } }
      compose.waitForIdle()
      val tall = bounds("row_$target").let { it.bottom - it.top }.value
      val expected = if (target % 5 == 0) 300f else 60f
      if (abs(tall - expected) > 0.5f) wrong += "riga $target: $tall invece di $expected"
    }
    assertEquals(emptyList<String>(), wrong)
  }

  /** Un secondo cambio poco prima che finisca la pausa del primo: aspetta i suoi 400 ms, non quel che resta degli altri. */
  @Test fun aSecondChangeJustBeforeThePauseEndsStillWaits() {
    secondary = GlassAction("Più tardi") { secondaryTaps++ }
    scene()
    for (gap in GlassSettleMillis - 64..GlassSettleMillis step 16) {
      change { moment++ }
      advance(gap)
      change { moment++ }
      advance(32)
      touch(center(GlassActionTags.Secondary))
      assertEquals("$gap ms fra i due cambi", 0, primaryTaps + secondaryTaps)
      advance(1_000)
    }
  }

  /** Due tasti prima e due dopo, ma per un'altra domanda: il secondo tocco su «Più tardi» ne salterebbe una. */
  @Test fun anotherMomentMakesBothButtonsWait() {
    secondary = GlassAction("Più tardi") { secondaryTaps++ }
    scene()
    change { moment = 1 }
    advance(32)
    tapMain()
    tapSide()
    assertEquals(0 to 0, primaryTaps to secondaryTaps)
    advance(GlassSettleMillis)
    tapMain()
    tapSide()
    assertEquals(1 to 1, primaryTaps to secondaryTaps)
  }

  /** La stima rifa' i conti dell'engine: deve dire la verita' su quante righe e quanto alte, anche strette e con la rotella. */
  @Test fun theEstimatedHeightIsTheRealOne() {
    val labels = listOf("Avanti" to null, "Sì" to "No", "Consenti la posizione" to "Più tardi", "Avanti" to "Ripristina la copia (17 dic 2026)",
      "Avanti" to "Ripristina la copia (17 dic 2026, 21:05)", "Allow location" to "Later", "Allow notifications" to "Later",
      "Allow recognition" to "Later", "Allow in background" to "Later", "Next" to "Restore backup (Dec 17, 2026)")
    var row by mutableStateOf(labels[0])
    var scale by mutableStateOf(1f)
    var room by mutableStateOf(304.dp)
    var busy by mutableStateOf(false)
    var estimate = 0.dp
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
          val main = GlassAction(row.first, loading = busy && row.second == null) {}
          val side = row.second?.let { GlassAction(it, loading = busy) {} }
          estimate = glassActionRowHeight(main, side, room)
          GlassActionRow(main, side, Modifier.width(room).testTag("row"))
        }
      }
    }
    val wrong = mutableListOf<String>()
    for (b in listOf(false, true)) for (w in listOf(304, 240, 192, 160)) for (s in listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) for (l in labels) {
      change { row = l; scale = s; room = w.dp; busy = b }
      compose.waitForIdle()
      val real = bounds("row").let { it.bottom - it.top }
      if (abs(real.value - estimate.value) > 1.5f) wrong += "$l al ${s * 100}% in $w dp, rotella $b: vera $real, stima $estimate"
    }
    assertTrue("${wrong.size} stime sbagliate\n" + wrong.joinToString("\n"), wrong.isEmpty())
  }

  /** La larghezza a cui due tasti passano da una riga a due si sbaglia anche per un pixel: rotella e spazio si arrotondano da soli. */
  @Test fun theEstimateTurnsAtTheSamePixelAsTheRow() {
    var density by mutableStateOf(2f)
    var scale by mutableStateOf(1f)
    var room by mutableStateOf(0)
    val main = GlassAction("Avanti", loading = true) {}
    val side = GlassAction("No") {}
    var estimate = 0.dp
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
          val width = with(LocalDensity.current) { room.toDp() }
          estimate = glassActionRowHeight(main, side, width)
          GlassActionRow(main, side, Modifier.width(width).testTag("row"))
        }
      }
    }
    fun real(px: Int): Float {
      change { room = px }
      compose.waitForIdle()
      return compose.onNodeWithTag("row").fetchSemanticsNode().size.height / density
    }
    val wrong = mutableListOf<String>()
    for (d in listOf(1.5f, 2f, 2.25f, 2.4375f, 2.5625f, 2.6875f, 2.8125f, 3f)) for (s in listOf(0.85f, 1f)) {
      change { density = d; scale = s }
      // Il primo pixel a cui la riga vera sta su una riga sola.
      var low = (120 * d).toInt()
      var high = (240 * d).toInt()
      assertTrue("$d $s", real(low) > 90f && real(high) < 90f)
      while (high - low > 1) ((low + high) / 2).let { if (real(it) > 90f) low = it else high = it }
      for (px in high - 2..high + 1) {
        val height = real(px)
        if (abs(height - estimate.value) > 1.5f) wrong += "densita' $d, testo $s, $px px: vera $height, stima $estimate"
      }
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  /** Anche la soglia di una scritta sola: l'engine arrotonda l'altezza minima, e la curva cambia di un pixel. */
  @Config(qualifiers = "w800dp-h1200dp-xhdpi")
  @Test fun theEstimateWrapsAtTheSamePixelAsTheButton() {
    var density by mutableStateOf(2f)
    var scale by mutableStateOf(1f)
    var busy by mutableStateOf(false)
    var room by mutableStateOf(0)
    var label = 0
    var estimate = 0
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
          val main = GlassAction("Consenti la posizione", loading = busy) {}
          val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
          label = rememberTextMeasurer().measure(main.label, style).size.width
          with(LocalDensity.current) {
            estimate = glassActionRowHeight(main, null, room.toDp()).roundToPx()
            GlassActionRow(main, null, Modifier.width(room.toDp()).testTag("row"))
          }
        }
      }
    }
    val wrong = mutableListOf<String>()
    for (d in listOf(1.5f, 1.75f, 2f, 2.25f, 2.4375f, 2.625f, 2.75f, 2.8125f, 3f, 3.125f, 3.375f)) {
      for (s in listOf(0.85f, 1f, 1.3f, 1.5f, 1.8f, 2f)) for (b in listOf(false, true)) {
        change { density = d; scale = s; busy = b }
        compose.waitForIdle()
        // Il margine di una riga sola va da 4 dp circa, col testo di serie, a piu' di 20 col testo doppio.
        val start = label + if (b) (30 * d).roundToInt() else 0
        fun real(px: Int): Int {
          change { room = px }
          compose.waitForIdle()
          return compose.onNodeWithTag("row").fetchSemanticsNode().size.height
        }
        var low = start
        var high = start + (64 * d).toInt()
        val single = real(high)
        assertTrue("$d $s $b", real(low) > single)
        while (high - low > 1) ((low + high) / 2).let { if (real(it) > single) low = it else high = it }
        for (px in low - 1..high + 1) real(px).let { if (it != estimate) wrong += "densita' $d, testo $s, rotella $b, $px px: vera $it, stima $estimate" }
      }
    }
    assertTrue("${wrong.size}\n" + wrong.joinToString("\n"), wrong.isEmpty())
  }

  /** In fondo alla pagina niente si sposta; il posto in piu' se ne va risalendo, quando non si vede. */
  @Test fun theTailOfAPageShrinksOnlyOutOfSight() {
    var tail by mutableStateOf(300.dp)
    var width by mutableStateOf(300.dp)
    val scroll = ScrollState(0)
    compose.setContent {
      Column(Modifier.size(width, 400.dp).verticalScroll(scroll)) {
        Spacer(Modifier.height(500.dp))
        Spacer(Modifier.testTag("tail").fillMaxWidth().shrinksOutOfSight().height(tail))
      }
    }
    fun max() = compose.runOnIdle { scroll.maxValue } / 2
    fun scrollTo(y: Int) = compose.runOnIdle { scroll.dispatchRawDelta(y * 2f - scroll.value) }
    fun top() = bounds("tail").top.value
    assertEquals(400, max())
    scrollTo(400)
    val before = top()
    change { tail = 100.dp }
    compose.waitForIdle()
    assertEquals("in fondo non si muove", before, top(), 0.5f)
    assertEquals(400, max())
    scrollTo(340)
    assertEquals("il vuoto uscito dalla vista non torna", 340, max())
    scrollTo(0)
    assertEquals(200, max())
    change { tail = 250.dp }
    assertEquals("crescere si puo' sempre", 350, max())

    scrollTo(350)
    change { tail = 100.dp }
    assertEquals(350, max())
    change { width = 200.dp }
    assertEquals("un'altra larghezza, un'altra misura", 200, max())
  }

  /** Il pager riusa le pagine: una pagina nuova non si porta dietro il posto tenuto per un'altra. */
  @Test fun aReusedPageDoesNotInheritTheHeldTail() {
    lateinit var pager: PagerState
    compose.setContent {
      pager = rememberPagerState { 12 }
      HorizontalPager(pager, Modifier.size(300.dp, 600.dp)) { page ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
          Spacer(Modifier.height(100.dp))
          Spacer(Modifier.testTag("tail_$page").fillMaxWidth().shrinksOutOfSight().height(if (page % 4 == 0) 300.dp else 60.dp))
        }
      }
    }
    for (page in 1 until 12) {
      compose.runOnIdle { runBlocking { pager.scrollToPage(page) } }
      compose.waitForIdle()
      val tall = bounds("tail_$page").let { it.bottom - it.top }.value
      assertEquals("pagina $page", if (page % 4 == 0) 300f else 60f, tall, 0.5f)
    }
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
