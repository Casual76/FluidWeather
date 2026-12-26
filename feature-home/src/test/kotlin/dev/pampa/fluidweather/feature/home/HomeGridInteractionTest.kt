package dev.pampa.fluidweather.feature.home

import android.os.Looper
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidEdgeOverscrollState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassQuality
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.GridReorder
import dev.pampa.fluidweather.core.ui.HomeWidget
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h900dp-mdpi")
class HomeGridInteractionTest {
  @get:Rule val compose = createComposeRule()

  private val edge = FluidEdgeOverscrollState(reducedMotion = false)
  private val state = HomeUiState(loading = false, barometerApplies = false)

  private var order by mutableStateOf(HomeWidget.defaultOrder.map { it.id })
  private var pending: List<String>? = null
  private val saved = mutableListOf<List<String>>()

  private fun show() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        val grid = rememberLazyGridState()
        HomeGrid(
          state = state, headerWeather = HomeHeaderWeather(10.0, WeatherKind.CLOUDY),
          onOpenRoutines = {}, onOpenSummary = {}, onOpenOfficialAlerts = {}, sharedWithYou = null,
          gridState = grid, quality = rememberFluidGlassQuality(), collapse = remember { HeaderCollapseState() },
          flingBehavior = ScrollableDefaults.flingBehavior(), order = order, overscroll = edge,
          drag = remember { GridDragController(grid) { HomeWidget.visibleIds(order, false).toSet() } },
          onMove = { id, target -> pending = GridReorder.moved(order, id, target) },
          onDrop = { pending?.let { order = it; saved += it }; pending = null },
          onOpenWidget = {}, modifier = Modifier.testTag("grid"),
        )
      }
    }
    compose.waitForIdle()
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h1600dp-mdpi")
  fun spostaUnaTesseraPerVoltaFraQuelleVisibiliESalvaAncheQuelleNascoste() {
    val first = HomeWidget.PRESSURE
    val last = HomeWidget.AIR_QUALITY
    val hidden = HomeWidget.NOWCAST.id
    order = listOf(first.id, hidden, last.id)
    show()
    fun actions(widget: HomeWidget) = compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(widget.titleRes).uppercase())
      .fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf("Sposta dopo"), actions(first).map { it.label })
    assertEquals(listOf("Sposta prima"), actions(last).map { it.label })
    val after = actions(first).single()
    compose.runOnIdle { assertTrue(after.action()) }
    assertEquals(listOf(listOf(hidden, last.id, first.id)), saved)
    val before = actions(first).single()
    assertEquals("Sposta prima", before.label)
    compose.runOnIdle { assertTrue(before.action()) }
    assertEquals(listOf(hidden, first.id, last.id), saved.last())
    assertEquals(2, saved.size)
  }

  @OptIn(ExperimentalTestApi::class)
  @Test fun aggiornaDaTalkBackOCtrlRSenzaSovrapporreDueGiri() {
    var count = 0
    val holder = mutableStateOf(state)
    val home = homeStateHandle(holder) { count++ }
    compose.setContent {
      val refresh = home.refresh.takeUnless { home.state.value.refreshing }
      Box(Modifier.fillMaxSize().testTag("home").homeRefresh(refresh).focusable())
    }
    val node = compose.onNodeWithTag("home")
    fun action() = node.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)?.singleOrNull()
    val first = checkNotNull(action())
    assertEquals("Aggiorna", first.label)
    node.requestFocus()
    node.performKeyInput { pressKey(Key.R) }
    assertEquals(0, count)
    compose.runOnIdle {
      assertTrue(first.action())
      home.refresh()
    }
    assertEquals(1, count)
    assertTrue(action() == null)
    node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.R) } }
    assertEquals(1, count)
    compose.runOnIdle { holder.value = state }
    node.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.R) } }
    assertEquals(2, count)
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
