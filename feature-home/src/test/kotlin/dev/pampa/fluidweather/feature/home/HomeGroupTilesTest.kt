package dev.pampa.fluidweather.feature.home

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** «I tuoi momenti» e «Dal Laboratorio»: una tessera, un titolo solo che TalkBack dice come intestazione, e tutto si tocca ancora. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
class HomeGroupTilesTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun label(id: Int, vararg args: Any) = compose.activity.getString(id, *args)
  private fun heading(name: String) = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasContentDescription(name))

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
      val sky = rememberGlassBackdrop()
      CompositionLocalProvider(LocalFluidCanvasBackdrop provides sky, LocalGlassBackdrop provides sky, content = content)
    }
  }

  private fun moments(readFailed: Boolean = false, empty: Boolean = false, onOpen: () -> Unit = {}) = show {
    Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
      HomeRoutineWindows(if (empty || readFailed) emptyList() else HomeScenes.manyMoments.weatherBrief!!.routines, readFailed, onOpen)
    }
  }

  @Test
  fun `con piu' momenti il titolo c'e' una volta, e ogni tasto delle informazioni apre il suo`() {
    moments()
    heading(label(R.string.routines_title)).assertIsDisplayed()
    compose.onAllNodesWithText(label(R.string.routines_title).uppercase()).assertCountEquals(1)
    val names = HomeScenes.manyMoments.weatherBrief!!.routines.map { it.occurrence.routine.id }
    compose.onNodeWithText(names[2]).assertDoesNotExist()
    compose.onNodeWithText(label(R.string.routines_more, 4)).performScrollTo().performClick()
    for (name in names) {
      compose.onNodeWithTag("moment_metadata_$name", useUnmergedTree = true).assertDoesNotExist()
      compose.onNodeWithTag("moment_details_$name").performScrollTo().performClick()
      compose.onNodeWithTag("moment_metadata_$name", useUnmergedTree = true).assertExists()
    }
    compose.onNodeWithText(label(R.string.routines_less)).performScrollTo().performClick()
    compose.onNodeWithText(names[2]).assertDoesNotExist()
  }

  @Test
  fun `se i momenti non si leggono la tessera lo dice sotto il suo titolo`() {
    var opened = 0
    moments(readFailed = true) { opened++ }
    heading(label(R.string.routines_title)).assertIsDisplayed()
    compose.onNodeWithText(label(R.string.routines_read_error)).assertIsDisplayed()
    compose.onNodeWithTag("home_routines_action").performClick()
    assertEquals(1, opened)
  }

  @Test
  fun `senza momenti resta solo il tasto per aggiungerne uno`() {
    var opened = 0
    moments(empty = true) { opened++ }
    heading(label(R.string.routines_title)).assertDoesNotExist()
    compose.onNodeWithText(label(R.string.routines_add)).performClick()
    assertEquals(1, opened)
  }

  @Test
  fun `il Laboratorio e' una tessera con una riga per pagina, e ogni riga apre la sua`() {
    val opened = mutableListOf<HomeLabPage>()
    show {
      LazyVerticalGrid(GridCells.Fixed(2)) { homeLabSection(HomeLabPage.entries, HomeScenes.lab, HomeLabPage.WELLBEING, twoPane = true) { opened += it } }
    }
    heading(label(R.string.lab_home_section)).assertIsDisplayed()
    for (page in HomeLabPage.entries) {
      val row = compose.onNodeWithTag("home_lab_${page.id}").assertHasClickAction()
      val config = row.fetchSemanticsNode().config
      assertEquals(label(R.string.a11y_open_widget, label(page.titleRes)), config.getOrNull(SemanticsActions.OnClick)?.label)
      row.performClick()
    }
    compose.onNodeWithTag("home_lab_${HomeLabPage.WELLBEING.id}").assertIsSelected()
    assertEquals(HomeLabPage.entries.toList(), opened)
  }
}
