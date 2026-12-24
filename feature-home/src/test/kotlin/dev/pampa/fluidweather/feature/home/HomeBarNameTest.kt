package dev.pampa.fluidweather.feature.home

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.testing.shoot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il nome del posto nella barra, col tasto di Aria accanto com'e' di serie: scorrendo la Home e' l'unico punto dove si legge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h200dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeBarNameTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** Quante lettere si leggono di ogni nome. */
  private fun read(vararg names: String): Map<String, Int> {
    var name by mutableStateOf(names.first())
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
          Box(Modifier.fillMaxSize().background(Color(0xFF1D3C6F)).padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
            HomeFloatingBar(
              locationName = name, isGps = true, backdrop = rememberGlassBackdrop(), menuState = rememberFluidMorphMenuState(), locationExpanded = false,
              onLocationBounds = {}, onLocationTap = {}, onLocationSwipe = {}, onOpenRadar = {}, onOpenReport = {}, onOpenBenchmark = {}, onOpenSettings = {},
              assistant = HomeAssistantSlot(visible = true, barButton = { backdrop, modifier -> FluidGlassIconButton(onClick = {}, size = HomeBarHeight, modifier = modifier, backdrop = backdrop) {} }),
            )
          }
        }
      }
    }
    return names.associateWith {
      name = it
      compose.waitForIdle()
      compose.activity.shoot("barra-${compose.activity.resources.configuration.run { "$screenWidthDp-${(fontScale * 100).toInt()}" }}-${it.take(6)}")
      val layout = mutableListOf<TextLayoutResult>()
      compose.onNode(hasText(it), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layout)
      layout.single().run { if (isLineEllipsized(0)) getLineEnd(0, visibleEnd = true) else it.length }
    }.also { println("NOMI ${compose.activity.resources.configuration.run { "$screenWidthDp al ${(fontScale * 100).toInt()}%" }}: $it") }
  }

  private fun reads(atLeast: Int) = read("Bologna", "La mia posizione", "Castellammare di Stabia").forEach { (name, letters) ->
    assertTrue("«${name.take(letters)}» di «$name»", letters >= minOf(atLeast, name.length))
  }

  @Test fun a360() = reads(14)
  @Test @Config(fontScale = 1.15f) fun a360TestoAppenaPiuGrande() = reads(11)
  @Test @Config(fontScale = 1.3f) fun a360TestoGrande() = reads(11)
  @Test @Config(fontScale = 2f) fun a360TestoDoppio() = reads(11)
  /** La densita' dell'S25. */
  @Test @Config(qualifiers = "w360dp-h200dp-xxhdpi") fun a360Fitto() = reads(14)
  @Test @Config(qualifiers = "w360dp-h200dp-xxhdpi", fontScale = 1.3f) fun a360FittoTestoGrande() = reads(11)
  @Test @Config(qualifiers = "w320dp-h200dp-xhdpi", fontScale = 1.3f) fun a320TestoGrande() = reads(6)
  @Test @Config(qualifiers = "w411dp-h200dp-xhdpi") fun a411() = reads(16)
}
