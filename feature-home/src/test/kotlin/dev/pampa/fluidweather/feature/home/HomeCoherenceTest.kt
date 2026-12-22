package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.glassMaterialSource
import dev.antigravity.fluidengine.ui.fluid.rememberCombinedGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.pages.MoonPage
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.pixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La stessa cosa con lo stesso aspetto: etichette e barra sopra un cielo chiaro, quadrante e numero, giorno della Luna. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h740dp-xhdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeCoherenceTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)

  private fun show(content: @Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
      CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }
  }

  /** Il contrasto del bianco col vetro in [box], nel suo punto piu' chiaro che non sia una scritta. */
  private fun Bitmap.whiteOn(box: Rect): Double {
    val points = (box.top.toInt() + 6 until box.bottom.toInt() - 6 step 2).flatMap { y ->
      (box.left.toInt() + 24 until box.right.toInt() - 24 step 2).map { x -> Color(getPixel(x, y)).luminance() }
    }.sorted()
    // La meta' piu' scura e' vetro di sicuro: le scritte e l'icona coprono molto meno.
    return 1.05 / (points[points.size / 2] + 0.05)
  }

  @Test fun `le etichette si leggono anche sopra il bianco`() {
    var under by mutableStateOf(Color.White)
    show {
      val sky = rememberGlassBackdrop()
      Box(Modifier.fillMaxSize().glassBackdropSource(sky).background(under))
      CompositionLocalProvider(LocalFluidCanvasBackdrop provides sky, LocalGlassBackdrop provides sky) {
        Box(Modifier.padding(top = 200.dp, start = 14.dp, end = 14.dp)) {
          HomeDecisionChipRow(listOf(DecisionChipSpec.RainNow(seen = true), DecisionChipSpec.PoorAir(85, AqiBand.VERY_POOR)), {}, HomeScenes.zone)
        }
      }
    }
    // Bianco pieno, neve, coperto, sereno.
    for (color in listOf(Color.White, Color(0xFFDCE6EE), Color(0xFFB4BEC8), Color(0xFF4A90D9))) {
      under = color
      compose.waitForIdle()
      val image = compose.activity.pixels()
      for (tag in listOf("decision_chip_rain_now", "decision_chip_aqi")) {
        val ratio = image.whiteOn(compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot)
        assertTrue("$tag su $color: %.2f".format(ratio), ratio >= 4.5)
      }
    }
  }

  @Test fun `l'etichetta dell'aria dice la fascia della tessera`() {
    var state by mutableStateOf(HomeScenes.state.copy(fusedHours = emptyList()))
    show {
      Column {
        HomeDecisionChipRow(HomeDecisionChips.evaluate(state, HomeScenes.now, HomeScenes.zone).filterIsInstance<DecisionChipSpec.PoorAir>(), {}, HomeScenes.zone)
        WidgetTileContent(HomeWidget.AIR_QUALITY, state)
      }
    }
    for (band in listOf(AqiBand.POOR, AqiBand.VERY_POOR, AqiBand.EXTREMELY_POOR)) {
      state = state.copy(airQuality = state.airQuality!!.copy(band = band))
      val name = text(band.labelRes())
      compose.onNodeWithText("Aria: ${name.lowercase()} (${state.airQuality!!.europeanAqi})").assertExists()
      compose.onNodeWithText(name).assertExists()
    }
  }

  @Test fun `la barra ha un lato solo, scuro, anche sopra il bianco`() {
    var under by mutableStateOf(Color.White)
    show {
      val sky = rememberGlassBackdrop()
      val shade = rememberGlassBackdrop()
      Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().glassMaterialSource(shade).background(BarShade))
        Box(Modifier.fillMaxSize().glassBackdropSource(sky).background(under))
        HomeFloatingBar(
          locationName = "Bologna", isGps = true, backdrop = rememberCombinedGlassBackdrop(sky, shade), menuState = rememberFluidMorphMenuState(),
          locationExpanded = false, onLocationBounds = {}, onLocationTap = {}, onLocationSwipe = {}, onOpenRadar = {}, onOpenReport = {},
          onOpenBenchmark = {}, onOpenSettings = {}, assistant = null, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
        )
      }
    }
    for (color in listOf(Color.White, Color(0xFFB4BEC8), Color(0xFF0B1020))) {
      under = color
      compose.mainClock.advanceTimeBy(2_000)
      compose.waitForIdle()
      val image = compose.activity.pixels()
      for (id in listOf(R.string.radar_title, R.string.home_menu)) {
        val box = compose.onNode(SemanticsMatcher("$id") { node ->
          node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.contains(text(id)) == true
        }).fetchSemanticsNode().boundsInRoot
        // Il simbolo e' la cosa piu' chiara del tasto: se il vetro girasse sarebbe la piu' scura.
        val light = box.deflate(8f).let { b -> (b.top.toInt()..b.bottom.toInt() step 2).flatMap { y -> (b.left.toInt()..b.right.toInt() step 2).map { x -> Color(image.getPixel(x, y)).luminance() } } }.sorted()
        val glass = light[light.size / 2]
        assertTrue("${text(id)} su $color: vetro $glass, simbolo ${light.last()}", light.last() > 0.6f && (light.last() + 0.05f) / (glass + 0.05f) >= 3f)
      }
    }
  }

  @Test fun `nel quadrante della pressione la lancetta e il numero sono la stessa grandezza, e la quota ignota si dice`() {
    var known by mutableStateOf(true)
    show { WidgetTileContent(HomeWidget.PRESSURE, HomeScenes.state.copy(cleaning = HomeScenes.cleaning(known))) }
    val gauge = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNode().config
    val needle = gauge[SemanticsProperties.ProgressBarRangeInfo]
    assertEquals(1013.2f, needle.current, 0.01f)
    assertTrue("${gauge[SemanticsProperties.StateDescription]}", gauge[SemanticsProperties.StateDescription].startsWith("1013"))
    // Gli estremi scritti sono quelli dell'arco.
    for (end in listOf(needle.range.start, needle.range.endInclusive)) assertTrue(gauge[SemanticsProperties.StateDescription].contains("${end.toInt()}"))
    compose.onNodeWithText(text(R.string.tile_pressure_sea)).assertExists()
    known = false
    compose.waitForIdle()
    compose.onNodeWithText(text(R.string.tile_pressure_sea_unsure)).assertExists()
  }

  @Test fun `il giorno della Luna si sceglie con TalkBack e, da destra a sinistra, col verso della scrittura`() {
    var direction by mutableStateOf(LayoutDirection.Ltr)
    show {
      CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Column { MoonPage(HomeScenes.state) }
      }
    }
    val scrubber = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    fun day() = compose.onNode(scrubber).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
    compose.onNode(scrubber).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.waitForIdle()
    assertEquals(1f, day())
    compose.onNode(scrubber).performTouchInput { swipeLeft() }
    val later = day()
    assertTrue("a sinistra si va avanti: $later", later > 1f)
    direction = LayoutDirection.Rtl
    compose.waitForIdle()
    compose.onNode(scrubber).performTouchInput { swipeLeft() }
    assertTrue("da destra a sinistra si torna indietro: ${day()}", day() < later)
  }
}
