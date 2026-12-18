package dev.pampa.fluidweather.onboarding

import android.app.Application
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * Finestra bassa, tasti in coda a ogni pagina, animazioni spente. Il pager conserva lo scorrimento di una pagina gia' vista:
 * chi torna indietro di una pagina trova la successiva ancora in fondo, con il suo «Più tardi» nello stesso punto. Due tocchi
 * svelti non devono saltare la domanda dopo: i tasti di una pagina appena arrivata aspettano come quelli che cambiano.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingRevisitTest {
  @get:Rule val compose = createComposeRule(object : MotionDurationScale { override val scaleFactor = 0f })

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph = AppGraph(app)
  private val registry = object : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
      override fun <I, O> onLaunch(code: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) = Unit
    }
  }

  @Before fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    runBlocking { graph.calibrationStore.clear(); graph.onboardingStore.setDone(false) }
  }

  @After fun stop() = graph.applicationScope.cancel()

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun pane(title: Int) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, app.getString(title))
  private fun on(title: Int) = compose.onAllNodes(pane(title)).fetchSemanticsNodes().isNotEmpty()
  private val scrolls = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

  /** Solo la pagina in vista: quella dopo e' gia' composta (non piazzata) e l'utente non la tocca. */
  private fun scrollPagesToTheEnd() {
    val placed = compose.onAllNodes(scrolls).fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }
    assertEquals("una sola pagina in vista", 1, placed.size)
    placed.single().config[SemanticsActions.ScrollBy].action?.invoke(0f, 100_000f)
    advance(1_000)
  }

  /** Il «Più tardi» che si vede: le pagine uscite possono restare nell'albero. */
  private fun visibleLater(): Offset {
    val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
    val height = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
    val seen = compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes()
      .filter { it.layoutInfo.isPlaced }
      .map { it.boundsInRoot }
      .filter { it.left >= -1f && it.right <= width + 1f && it.top >= 0f && it.bottom <= height && it.width > 0f }
    assertEquals("un solo «Più tardi» in vista: $seen", 1, seen.size)
    return seen.single().center
  }

  private fun backOnePage() {
    val pager = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
      .fetchSemanticsNodes().filter { it.layoutInfo.isPlaced }
      .first { it.config.getOrNull(SemanticsActions.ScrollToIndex) != null || it.config.getOrNull(SemanticsActions.PageLeft) != null }
    val toIndex = pager.config.getOrNull(SemanticsActions.ScrollToIndex)?.action
    if (toIndex != null) toIndex(1) else pager.config[SemanticsActions.PageLeft].action?.invoke()
    advance(1_500)
  }

  private fun revisitThenDoubleLater(fontScale: Float, revisit: Boolean = true) {
    RuntimeEnvironment.setFontScale(fontScale)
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
            barometerAvailable = true,
          ),
          onFinished = {},
        )
      }
    }
    advance(800)
    val inPage = compose.onAllNodes(hasTestTag(GlassActionTags.Primary) and hasAnyAncestor(scrolls)).fetchSemanticsNodes().isNotEmpty()
    assertTrue("serve la finestra bassa: tasti nella pagina", inPage)
    compose.onAllNodesWithTag(GlassActionTags.Primary).fetchSemanticsNodes().first().config[SemanticsActions.OnClick].action?.invoke()
    advance(1_500)
    assertTrue("posizione", on(R.string.onb_location_title))

    // Posizione: in fondo, «Più tardi» una volta sola.
    scrollPagesToTheEnd()
    var notificationsLater: Offset? = null
    if (revisit) {
      val first = visibleLater()
      compose.onRoot().performTouchInput { down(first); up() }
      advance(1_500)
      assertTrue("notifiche", on(R.string.onb_notifications_title))
      // Notifiche: si legge fino in fondo, poi si torna alla posizione per ripensarci.
      scrollPagesToTheEnd()
      notificationsLater = visibleLater()
      backOnePage()
      assertTrue("di nuovo posizione", on(R.string.onb_location_title))
    }

    // Due tocchi svelti su «Più tardi»: la seconda pagina e' ancora in fondo, col suo «Più tardi» nello stesso punto.
    val finger = visibleLater()
    // Senza questo la prova non direbbe niente: il secondo tocco deve cadere proprio sul «Più tardi» delle notifiche.
    if (revisit) assertEquals("il «Più tardi» delle notifiche sta sotto il dito", finger, notificationsLater)
    compose.onRoot().performTouchInput { down(finger); up() }
    advance(192)
    compose.onRoot().performTouchInput { down(finger); up() }
    advance(1_500)
    val skipped = on(R.string.onb_activity_title)
    assertEquals(
      "«Più tardi» di posizione a $finger, quello delle notifiche a $notificationsLater: il secondo tocco salta le notifiche",
      false, skipped,
    )
  }

  @Config(qualifiers = "it-rIT-w360dp-h330dp-xhdpi") @Test fun lowWindow() = revisitThenDoubleLater(1f)
  @Config(qualifiers = "it-rIT-w900dp-h280dp-xhdpi") @Test fun wideLowWindow() = revisitThenDoubleLater(1f)
  /** Controllo: senza tornare indietro la pagina dopo parte dall'alto e il secondo tocco cade sul testo. */
  @Config(qualifiers = "it-rIT-w360dp-h330dp-xhdpi") @Test fun lowWindowWithoutRevisit() = revisitThenDoubleLater(1f, revisit = false)
}
