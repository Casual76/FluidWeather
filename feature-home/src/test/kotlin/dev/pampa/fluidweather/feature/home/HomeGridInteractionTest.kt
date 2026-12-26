package dev.pampa.fluidweather.feature.home

import android.os.Looper
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.HomeWidget
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h900dp-mdpi")
class HomeGridInteractionTest {
  @get:Rule val compose = createComposeRule()

  private val edge = FluidEdgeOverscrollState(reducedMotion = false)
  private val state = HomeUiState(loading = false, barometerApplies = false)

  private fun show() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        val grid = rememberLazyGridState()
        val order = HomeWidget.defaultOrder.map { it.id }
        HomeGrid(
          state = state, headerWeather = HomeHeaderWeather(10.0, WeatherKind.CLOUDY),
          onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {}, sharedWithYou = null,
          gridState = grid, quality = rememberFluidGlassQuality(), collapse = remember { HeaderCollapseState() },
          flingBehavior = ScrollableDefaults.flingBehavior(), order = order, overscroll = edge,
          drag = remember { GridDragController(grid) { HomeWidget.visibleIds(order, false).toSet() } },
          onMove = { _, _ -> }, onDrop = {}, onOpenWidget = {}, modifier = Modifier.testTag("grid"),
        )
      }
    }
    compose.waitForIdle()
  }

  @Test fun ilTiroFermoOltreUnSecondoRestaCaricoFinoAlRilascio() {
    var refreshes = 0
    edge.refreshTriggerPx = 76f
    edge.refreshHoldPx = 56f
    edge.onRefresh = { refreshes++ }
    show()
    val grid = compose.onNodeWithTag("grid")
    grid.performTouchInput { down(Offset(5f, 90f)) }
    repeat(10) { grid.performTouchInput { moveBy(Offset(0f, 48f)) } }
    compose.waitForIdle()
    val pulled = edge.offsetPx
    assertTrue(pulled >= edge.refreshTriggerPx)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
    assertEquals(pulled, edge.offsetPx, 0.5f)
    assertEquals(0, refreshes)
    grid.performTouchInput { advanceEventTime(2_000); up() }
    compose.waitForIdle()
    assertEquals(1, refreshes)
  }
}
