package dev.pampa.fluidweather.feature.report

import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.strings.labelRes
import java.time.Duration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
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

/** «Segnala» e' un tasto solo: inviata la segnalazione si apre in «Un'altra» e «Annulla», e poi torna uno. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportActionsTest {
  @get:Rule val compose = createComposeRule()

  private class FakeDao : ObservationDao {
    val rows = MutableStateFlow(emptyList<ObservationEntity>())
    private var next = 1L
    override suspend fun insert(observation: ObservationEntity): Long {
      val id = next++
      rows.value += observation.copy(id = id)
      return id
    }
    override fun recent(limit: Int): Flow<List<ObservationEntity>> = rows.map { it.takeLast(limit).reversed() }
    override suspend fun since(sinceMillis: Long) = rows.value.filter { it.timestampMillis >= sinceMillis }
    override suspend fun delete(id: Long) { rows.value = rows.value.filterNot { it.id == id } }
    override suspend fun deleteAll() { rows.value = emptyList() }
    override suspend fun maxId() = rows.value.maxOfOrNull { it.id } ?: 0L
    override suspend fun deleteByIds(ids: Collection<Long>) { rows.value = rows.value.filterNot { it.id in ids } }
  }

  private val dao = FakeDao()

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
  }

  @After fun stop() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
  }

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** Avanza un fotogramma alla volta finche' parte un viaggio nuovo, e lo restituisce. */
  private fun nextJourney(after: Long): String {
    repeat(300) {
      if (FluidGlassContainerDiagnostics.totalJourneys > after) return FluidGlassContainerDiagnostics.lastJourney.toString()
      advance(16)
    }
    return "nessun viaggio"
  }

  private fun scene() {
    val context = RuntimeEnvironment.getApplication()
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidCanvasBackdrop provides backdrop) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF181E2A)))
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
              ReportContent(ReportDependencies(ObservationRepository(dao), LocationProvider(context)))
            }
          }
        }
      }
    }
    compose.mainClock.autoAdvance = false
    advance(1_500)
  }

  private fun top() = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().positionInRoot.y / 2f

  /** Il tasto non si deve muovere: e' li' che sta il dito, ed e' da li' che il vetro si apre e si richiude. */
  private fun assertStill(ms: Long, what: String) {
    val start = top()
    repeat((ms / 16).toInt()) {
      advance(16)
      // Il micro-affondo dell'onda rimpicciolisce il tasto di un paio di dp: e' voluto.
      assertEquals(what, start, top(), 4f)
    }
  }

  @Test fun theButtonStaysUnderTheFingerWhileItSplitsAndComesBack() {
    scene()
    compose.onNodeWithTag(GlassActionTags.Primary).performScrollTo()
    compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertStill(3_000, "invio")
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed().performClick()
    assertStill(1_500, "annulla")
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
  }

  /** L'onda nasce dal tasto: mentre parte, e' lui che affonda. Senza origine partirebbe dal centro della pagina. */
  @Test fun theWaveStartsFromTheButton() {
    scene()
    val rest = width()
    compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    compose.onNodeWithTag(GlassActionTags.Primary).performScrollTo().performClick()
    var smallest = rest
    repeat(40) { advance(16); smallest = minOf(smallest, width()) }
    assertTrue("$rest -> $smallest", smallest < rest - 1f)
  }

  // Il contenitore e non il tasto: il tasto si stringe anche solo perche' lo si preme.
  private fun width() = compose.onNodeWithTag(ReportActionsTag).fetchSemanticsNode().boundsInRoot.width

  @Test fun sendingSplitsTheButtonAndUndoingBringsItBack() {
    val context = RuntimeEnvironment.getApplication()
    scene()
    val main = compose.onNodeWithTag(GlassActionTags.Primary)
    main.performScrollTo().assertIsNotEnabled()
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()

    compose.onNodeWithText(context.getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    var seen = FluidGlassContainerDiagnostics.totalJourneys
    main.performClick()
    val split = nextJourney(seen)
    assertEquals(listOf(ObservedCondition.RAIN.name), dao.rows.value.map { it.condition })
    assertTrue(split, "BornFromNeighbour, bornFrom=${GlassActionTags.Primary}" in split && "Matched" in split)
    advance(2_500)
    compose.onNodeWithTag(GlassActionTags.Secondary).performScrollTo().assertIsDisplayed()

    seen = FluidGlassContainerDiagnostics.totalJourneys
    compose.onNodeWithTag(GlassActionTags.Secondary).performClick()
    val joined = nextJourney(seen)
    assertTrue(joined, "MergeIntoNeighbour" in joined && "mergesInto=${GlassActionTags.Primary}" in joined)
    advance(1_000)
    assertTrue(dao.rows.value.isEmpty())
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
    assertEquals("ordine dei modificatori", 0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
  }
}
