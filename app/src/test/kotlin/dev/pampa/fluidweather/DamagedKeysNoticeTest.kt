@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import java.io.File
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le chiavi rovinate: l'avviso a comparsa porta a «Servizi e chiavi», e li' non resta sopra il titolo che dice la stessa cosa. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w400dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DamagedKeysNoticeTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val notices = FluidNotificationHostState()
  private lateinit var graph: AppGraph

  @Before fun start() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    // Il segno che lascia la cassaforte quando mette da parte il file.
    File(app.noBackupFilesDir, "provider_keys_da_parte").apply { mkdirs() }.resolve("da-dire").createNewFile()
    graph = AppGraph(app)
    runBlocking { graph.onboardingStore.setDone(true) }
  }

  @After fun stop() = graph.applicationScope.cancel()

  private fun pass(millis: Long) = repeat((millis / 16).toInt()) {
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      pass(32)
      if (runCatching(seen).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun shown(text: Int) =
    compose.onAllNodes(hasText(app.getString(text), substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  @Test fun nellaPaginaCheLoDiceLAvvisoSeNeVa() {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        DamagedKeysNoticeEffect(graph, notices)
        CompositionLocalProvider(LocalFluidNotificationHostState provides notices) {
          Box(Modifier.fillMaxSize()) {
            FluidWeatherNavHost(graph, startAtOnboarding = false, request = AppRequest(AppDestination.Screen(AppScreen.SETTINGS), 1L))
            FluidNotificationHost(notices, Modifier.align(Alignment.TopCenter), null)
          }
        }
      }
    }
    await("l'avviso, nelle impostazioni") { shown(R.string.prov_keys_lost_banner) }
    compose.onAllNodes(hasClickAction() and hasText(app.getString(R.string.prov_title)))[0]
      .performSemanticsAction(SemanticsActions.OnClick)
    await("la pagina") { shown(R.string.prov_keys_note) }
    // Molto prima dei nove secondi che resterebbe da solo.
    pass(1_500)
    assertFalse("l'avviso e' ancora sopra la pagina", shown(R.string.prov_keys_lost_banner))
    assertTrue(graph.keysNoticeShown.get())
  }
}
