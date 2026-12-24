package dev.pampa.fluidweather.feature.home

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.ui.LocalUnits
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeHeaderUiTest {
  @get:Rule val compose = createComposeRule()

  @Test fun lightRtlAtDoubleFontScale() = verifyHeaders(ThemeMode.LIGHT, LayoutDirection.Rtl)
  @Test fun darkLtrAtDoubleFontScale() = verifyHeaders(ThemeMode.DARK, LayoutDirection.Ltr)

  private fun verifyHeaders(theme: ThemeMode, direction: LayoutDirection) {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = theme), systemBars = false) {
        CompositionLocalProvider(
          LocalUnits provides UnitPreferences.forCountry("US"),
          LocalLayoutDirection provides direction,
          LocalDensity provides Density(LocalDensity.current.density, 2f),
        ) {
          val state = HomeUiState(locationName = "Bologna", loading = false, temperatureC = 7.0)
          val header = HomeHeaderWeather(40.0, null)
          val collapse = remember { HeaderCollapseState() }
          Column(Modifier.width(360.dp)) {
            Box(Modifier.padding(horizontal = 14.dp)) {
              HomeWeatherHero(state, header, rememberLazyGridState(), collapse)
            }
            CompactHeader(header.temperatureC, rememberLazyGridState(1), collapse,
              rememberGlassBackdrop(), onTap = {}, hidden = false)
          }
        }
      }
    }
    val hero = compose.onNodeWithContentDescription("104°").assertIsDisplayed()
    // La pillola dice com'e' adesso, non dove: il nome del posto resta uno solo.
    compose.onNodeWithText("104°", useUnmergedTree = true).assertIsDisplayed()
    compose.onAllNodesWithText("Bologna", substring = true, useUnmergedTree = true).assertCountEquals(1)
    val bounds = hero.getUnclippedBoundsInRoot()
    val width = bounds.right - bounds.left
    assertTrue("No margin for the numeral: $bounds", width < 332.dp && width > 0.dp)
  }

  /** La pillola compatta compare per lente, dal piano flottante, non scivolando dal bordo. Come se ne va: [CompactPillLeavesTest]. */
  @Test @Config(sdk = [35]) fun theCompactPillAppearsAsGlass() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    try {
      var hidden by mutableStateOf(true)
      compose.setContent {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalUnits provides UnitPreferences.forCountry("IT")) {
            Box(Modifier.fillMaxSize()) {
              Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF24406A)))
              CompactHeader(7.0, rememberLazyGridState(1), remember { HeaderCollapseState() }, backdrop,
                onTap = {}, hidden = hidden, modifier = Modifier.align(Alignment.TopCenter).testTag("header"))
            }
          }
        }
      }
      compose.waitForIdle()
      compose.mainClock.autoAdvance = false
      fun advance(ms: Long) = repeat((ms / 16).toInt()) {
        compose.mainClock.advanceTimeBy(16)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      }
      fun changes() = FluidGlassContainerDiagnostics.lastJourney.map { it.change }
      fun room() = compose.onNodeWithTag("header").getUnclippedBoundsInRoot()
      advance(200)
      val empty = room()
      hidden = false
      Snapshot.sendApplyNotifications()
      advance(64)
      assertEquals(listOf("Materialize"), changes())
      advance(1_000)
      assertEquals("il contenitore non cambia misura con la pillola", empty, room())
      val pill = compose.onNodeWithText("7°").assertIsDisplayed().getUnclippedBoundsInRoot()
      assertTrue("centrata: $pill", abs((pill.left + pill.right).value / 2 - 180f) < 1f)
      // Il contenitore e' largo quanto la Home: chi se ne va resta disegnato dov'era, non nell'angolo di un riquadro vuoto.
      val glass = FluidGlassContainerDiagnostics.lastRest.single().bounds
      assertEquals(pill.left.value, glass.left / compose.density.density, 1f)
      // Via, e di nuovo dentro: ogni volta nasce per lente.
      hidden = true
      Snapshot.sendApplyNotifications()
      advance(400)
      compose.onNodeWithText("7°").assertDoesNotExist()
      hidden = false
      Snapshot.sendApplyNotifications()
      advance(64)
      assertEquals(listOf("Materialize"), changes())
    } finally {
      FluidGlassDiagnostics.resetForTesting()
      FluidGlassContainerDiagnostics.resetForTesting()
    }
  }
}
