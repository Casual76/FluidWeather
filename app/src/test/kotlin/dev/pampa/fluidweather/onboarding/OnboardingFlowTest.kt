package dev.pampa.fluidweather.onboarding

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.feature.settings.OnboardingDependencies
import dev.pampa.fluidweather.feature.settings.OnboardingScreen
import dev.pampa.fluidweather.strings.R
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il primo avvio vero, dalla prima all'ultima pagina: i tasti fermi in fondo chiedono la cosa giusta a ogni passo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingFlowTest {
  @get:Rule val compose = createComposeRule()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph = AppGraph(app)
  private val asked = mutableListOf<Any?>()
  private var finished = 0

  /** Il sistema che non risponde mai: conta solo che cosa gli si chiede. */
  private val registry = object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
        asked += input
      }
    }
  }

  @Before fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    // Gli archivi vivono quanto il processo: un'altra classe puo' averci gia' scritto una taratura.
    runBlocking {
      graph.calibrationStore.clear()
      graph.onboardingStore.setDone(false)
    }
  }

  @After fun stop() = graph.applicationScope.cancel()

  private fun label(id: Int) = app.getString(id)

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun scene(barometer: Boolean, review: Boolean = false) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry) {
        OnboardingScreen(
          OnboardingDependencies(
            appearanceStore = graph.appearanceSettingsStore,
            samplingSettings = graph.samplingSettingsStore,
            scheduler = graph.samplingScheduler,
            activityRecognizer = graph.activityRecognizer,
            onboardingStore = graph.onboardingStore,
            calibrationController = graph.calibrationController,
            assistant = graph.aiAssistant,
            barometerAvailable = barometer,
          ),
          onFinished = { finished++ },
          review = review,
        )
      }
    }
    advance(800)
  }

  private val primary get() = compose.onNodeWithTag(GlassActionTags.Primary)
  private val secondary get() = compose.onNodeWithTag(GlassActionTags.Secondary)
  private fun pane(title: Int) =
    compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(title))).assertExists()

  private fun step(title: Int, main: Int, side: Int? = null) {
    pane(title)
    primary.assertTextEquals(label(main))
    if (side == null) assertEquals(0, compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().size)
    else secondary.assertTextEquals(label(side))
  }

  private fun onwards(withSide: Boolean) {
    (if (withSide) secondary else primary).performClick()
    advance(1_200)
  }

  private fun begin() {
    primary.performClick()
    eventually { advance(32); finished > 0 }
  }

  /** Gli archivi scrivono col tempo della macchina, non con quello finto: a macchina carica un secondo non basta. */
  private fun eventually(done: () -> Boolean) {
    val until = System.nanoTime() + 30_000_000_000L
    while (!done() && System.nanoTime() < until) Thread.sleep(5)
  }

  @Test fun everyPageAsksForItsOwnThingAndTheLastOneStartsTheCalibration() {
    scene(barometer = true)
    step(R.string.onb_welcome_title, R.string.common_next)
    onwards(withSide = false)

    step(R.string.onb_location_title, R.string.onb_allow_location, R.string.onb_later)
    primary.performClick()
    advance(64)
    // La sola precisa, da Android 12, il sistema puo' ignorarla: si chiedono insieme.
    assertEquals(
      listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
      (asked.single() as Array<*>).toList(),
    )
    onwards(withSide = true)

    step(R.string.onb_notifications_title, R.string.onb_allow_notifications, R.string.onb_later)
    primary.performClick()
    advance(64)
    assertEquals(Manifest.permission.POST_NOTIFICATIONS, asked.last())
    onwards(withSide = true)

    step(R.string.onb_activity_title, R.string.onb_allow_activity, R.string.onb_later)
    primary.performClick()
    advance(64)
    assertEquals(Manifest.permission.ACTIVITY_RECOGNITION, asked.last())
    onwards(withSide = true)

    step(R.string.onb_glass_title, R.string.common_next)
    onwards(withSide = false)
    step(R.string.onb_sampling_title, R.string.common_next)
    onwards(withSide = false)
    step(R.string.bg_access_title, R.string.onb_allow_battery, R.string.onb_later)
    onwards(withSide = true)
    step(R.string.onb_ai_title, R.string.common_next)
    onwards(withSide = false)

    step(R.string.onb_calibration_title, R.string.onb_begin)
    begin()
    assertEquals(1, finished)
    assertTrue(runBlocking { graph.onboardingStore.done.first() })
    // Qui il barometro non c'e': la taratura parte e lo scrive. Se nessuno la chiamasse non ci sarebbe nessun esito.
    eventually { runBlocking { graph.calibrationStore.lastOutcome.first() } != null }
    assertNotNull(runBlocking { graph.calibrationStore.lastOutcome.first() })
  }

  /** L2 · «Rivedi introduzione»: le stesse pagine, senza quella che fa partire la taratura, e alla fine si chiude. */
  @Test fun reviewingTheIntroductionClosesWithoutStartingACalibration() {
    scene(barometer = true, review = true)
    val seen = mutableListOf<String>()
    while (finished == 0 && seen.size < 12) {
      seen += compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNodes().last().config[SemanticsProperties.PaneTitle]
      onwards(withSide = compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isNotEmpty())
    }
    assertEquals(1, finished)
    assertEquals("l'ultima e' Aria: $seen", label(R.string.onb_ai_title), seen.last())
    assertFalse("$seen", label(R.string.onb_calibration_title) in seen)
    repeat(20) { Thread.sleep(20) }
    assertNull("la taratura non e' partita", runBlocking { graph.calibrationStore.lastOutcome.first() })
    assertNull(graph.calibrationController.progress.value)
    assertFalse("e il primo avvio resta com'era", runBlocking { graph.onboardingStore.done.first() })
  }

  /** L'approssimativa vale come concessa; quella precisa e «Consenti sempre» si offrono una volta e si possono rifiutare. */
  @Test fun theLocationPageAsksOneThingAtATimeAndTakesNoForAnAnswer() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
    scene(barometer = true)
    onwards(withSide = false)

    step(R.string.onb_location_title, R.string.onb_use_precise, R.string.onb_approximate_ok)
    secondary.performClick()
    advance(1_200)
    pane(R.string.location_always_title)
    secondary.assertTextEquals(label(R.string.onb_later))
    assertTrue("niente si chiede da solo", asked.isEmpty())
    primary.performClick()
    advance(64)
    assertEquals(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), (asked.single() as Array<*>).toList())
    onwards(withSide = true)
    pane(R.string.onb_notifications_title)
  }

  /** La posizione precisa serve alla quota per il barometro: a chi non ce l'ha non si chiede. */
  @Test fun withoutABarometerThePreciseLocationIsNotAskedFor() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
    scene(barometer = false)
    onwards(withSide = false)
    pane(R.string.location_always_title)
    val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
      .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
    assertTrue("$texts", texts.any { "after three hours" in it })
    assertTrue("$texts", texts.none { "barometer" in it.lowercase() })
  }

  /** E la pagina della posizione non la motiva con la quota e la riduzione al mare. */
  @Test fun withoutABarometerTheAltitudeIsNotMentioned() {
    scene(barometer = false)
    onwards(withSide = false)
    val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
      .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }
    assertTrue("$texts", texts.any { label(R.string.onb_location_text_no_barometer) in it })
    assertTrue("$texts", texts.none { "altitude" in it || "sea-level" in it })
  }

  /**
   * Tutto il primo avvio, leggendo ogni pagina fino ai tasti: nessun testo salta e i tasti non mancano
   * mai. [inPage]: la finestra e' cosi' bassa che i tasti scorrono col testo, dalla prima pagina all'ultima. Quando la disposizione si sceglieva pagina per pagina, a ogni passaggio il testo saltava di 80-180 dp.
   */
  private fun nothingJumps(fontScale: Float, inPage: Boolean) {
    RuntimeEnvironment.setFontScale(fontScale)
    scene(barometer = true)
    val titles = listOf(
      R.string.onb_welcome_title, R.string.onb_location_title, R.string.onb_notifications_title, R.string.onb_activity_title,
      R.string.onb_glass_title, R.string.onb_sampling_title, R.string.bg_access_title, R.string.onb_ai_title,
      R.string.onb_calibration_title,
    )
    val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    fun main() = compose.onAllNodesWithTag(GlassActionTags.Primary).fetchSemanticsNodes().size
    fun mainInPage() = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().size
    fun y(title: Int) = compose.onAllNodesWithText(label(title)).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y?.div(2f)
    for ((from, to) in titles.zipWithNext()) {
      compose.onAllNodes(scrolls).fetchSemanticsNodes()
        .forEach { it.config[SemanticsActions.ScrollBy].action?.invoke(0f, 100_000f) }
      advance(1_000)
      val two = compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isNotEmpty()
      (if (two) secondary else primary).performSemanticsAction(SemanticsActions.OnClick)
      var last = y(from)
      repeat(75) {
        advance(16)
        val now = y(from)
        if (now != null) last?.let { assertEquals("$fontScale, ${label(from)} esce senza saltare", it, now, 8f) }
        last = now
        assertTrue("$fontScale, verso ${label(to)}: tasti sempre in scena", main() > 0)
        assertEquals("$fontScale, verso ${label(to)}: la disposizione resta quella", if (inPage) main() else 0, mainInPage())
      }
      pane(to)
    }
  }

  @Config(qualifiers = "it-rIT-w360dp-h380dp-xhdpi")
  @Test fun nothingJumpsInALowWindowAtDoubleFontScale() = nothingJumps(2f, inPage = true)

  @Config(qualifiers = "it-rIT-w800dp-h300dp-xhdpi")
  @Test fun nothingJumpsInLandscapeAtDoubleFontScale() = nothingJumps(2f, inPage = true)

  @Config(qualifiers = "it-rIT-w360dp-h330dp-xhdpi")
  @Test fun nothingJumpsInALowWindow() = nothingJumps(1f, inPage = true)

  @Config(qualifiers = "w360dp-h592dp-xhdpi") @Test fun nothingJumpsAtDoubleFontScale() = nothingJumps(2f, inPage = false)

  @Test fun withoutABarometerThereIsNothingToCalibrate() {
    scene(barometer = false)
    onwards(withSide = false)
    onwards(withSide = true)
    onwards(withSide = true)
    onwards(withSide = false)
    onwards(withSide = false)
    step(R.string.onb_ready_title, R.string.onb_begin)
    begin()
    assertEquals(1, finished)
    advance(500)
    assertNull(runBlocking { graph.calibrationStore.lastOutcome.first() })
  }
}
