package dev.pampa.fluidweather.onboarding

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

  @Before fun start() = WorkManagerTestInitHelper.initializeTestWorkManager(app)

  @After fun stop() = graph.applicationScope.cancel()

  private fun label(id: Int) = app.getString(id)

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun scene(barometer: Boolean) {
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
    repeat(200) {
      if (finished > 0) return
      advance(32)
      Thread.sleep(5)
    }
  }

  @Test fun everyPageAsksForItsOwnThingAndTheLastOneStartsTheCalibration() {
    scene(barometer = true)
    step(R.string.onb_welcome_title, R.string.common_next)
    onwards(withSide = false)

    step(R.string.onb_location_title, R.string.onb_allow_location, R.string.onb_later)
    primary.performClick()
    advance(64)
    assertEquals(listOf<Any?>(Manifest.permission.ACCESS_FINE_LOCATION), asked)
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
    repeat(100) { if (runBlocking { graph.calibrationStore.lastOutcome.first() } == null) Thread.sleep(20) }
    assertNotNull(runBlocking { graph.calibrationStore.lastOutcome.first() })
  }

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
