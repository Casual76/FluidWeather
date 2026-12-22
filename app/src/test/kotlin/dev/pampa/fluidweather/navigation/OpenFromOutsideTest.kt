package dev.pampa.fluidweather.navigation

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** L3 · Un collegamento, una scorciatoia o una notifica aprono una pagina sola e non saltano il primo avvio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenFromOutsideTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var nav: NavHostController

  private fun start(route: String) {
    compose.setContent {
      nav = rememberNavController()
      NavHost(nav, startDestination = route) {
        for (page in listOf(Routes.Onboarding, Routes.Home, Routes.Radar, Routes.Settings, Routes.Engine, Routes.Ai)) composable(page) {}
      }
    }
    compose.waitForIdle()
  }

  private fun act(block: NavHostController.() -> Unit) {
    compose.runOnIdle { nav.block() }
    compose.waitForIdle()
  }

  private val here get() = nav.currentDestination?.route

  @Test fun `dieci tocchi sullo stesso collegamento sono una pagina sola`() {
    for (page in listOf(Routes.Radar, Routes.Settings, Routes.Ai, Routes.Engine)) {
      if (!::nav.isInitialized) start(Routes.Home)
      repeat(10) { act { openFromOutside(page) } }
      assertEquals(page, here)
      act { popBackStack() }
      assertEquals("indietro una volta basta", Routes.Home, here)
    }
  }

  @Test fun `una pagina gia' aperta sotto si ritrova, non si raddoppia`() {
    start(Routes.Home)
    act { navigate(Routes.Settings) }
    act { navigate(Routes.Engine) }
    act { openFromOutside(Routes.Settings) }
    assertEquals(Routes.Settings, here)
    act { popBackStack() }
    assertEquals(Routes.Home, here)
  }

  @Test fun `il primo avvio non si salta`() {
    start(Routes.Onboarding)
    for (page in listOf(Routes.Radar, Routes.Settings, Routes.Ai, Routes.Engine)) act { openFromOutside(page) }
    assertEquals(Routes.Onboarding, here)
    assertFalse("sotto non c'e' niente", nav.previousBackStackEntry != null)
  }

  @Test fun `mentre si rivede l'introduzione un collegamento apre la sua pagina`() {
    start(Routes.Home)
    act { navigate(Routes.Onboarding) }
    act { openFromOutside(Routes.Radar) }
    assertEquals(Routes.Radar, here)
  }
}
