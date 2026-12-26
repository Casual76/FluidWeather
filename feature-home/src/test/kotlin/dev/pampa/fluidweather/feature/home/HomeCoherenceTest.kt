package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.pages.MoonPage
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.pixels
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La stessa cosa con lo stesso aspetto: etichette sopra il bianco, fascia dell'aria, quadrante e numero, giorno della Luna. La barra e il cielo vero in [GlassOnSkyTest]. */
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

  @OptIn(ExperimentalTestApi::class)
  @Test fun tabEFrecceSulGiornoDellaLuna() {
    var direction by mutableStateOf(LayoutDirection.Ltr)
    show {
      CompositionLocalProvider(LocalLayoutDirection provides direction, LocalHomeNow provides HomeScenes.now) {
        Column {
          Box(Modifier.testTag("prima").size(8.dp).focusable())
          MoonPage(HomeScenes.state)
        }
      }
    }
    val scrubber = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    fun press(key: Key, expected: Float) {
      scrubber.assertIsFocused().performKeyInput { pressKey(key) }
      assertEquals(expected, scrubber.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current)
    }
    compose.onNodeWithTag("prima").requestFocus()
    compose.onNodeWithTag("prima").assertIsFocused().performKeyInput { pressKey(Key.Tab) }
    press(Key.DirectionRight, 1f)
    press(Key.DirectionLeft, 0f)
    direction = LayoutDirection.Rtl
    press(Key.DirectionLeft, 1f)
    scrubber.performSemanticsAction(SemanticsActions.SetProgress) { it(30f) }
    press(Key.DirectionLeft, 30f)
  }

  @Test fun ilCalendarioDiceUnaSolaVoltaDataFaseEOggiOSelezionato() {
    show {
      CompositionLocalProvider(LocalHomeNow provides HomeScenes.now) {
        Column(Modifier.verticalScroll(rememberScrollState())) { MoonPage(HomeScenes.state) }
      }
    }
    val zone = HomeScenes.state.placeZone
    val today = Instant.ofEpochMilli(HomeScenes.now).atZone(zone).toLocalDate()
    fun cell(offset: Long, suffix: String) {
      val day = today.plusDays(offset)
      val noon = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
      val date = TimeFormats.longDate(day, compose.activity.resources.configuration.locales[0])
      val label = "$date, ${text(Moon.phase(noon).labelRes())}$suffix"
      compose.onNodeWithContentDescription(label).assertExists()
      compose.onNodeWithText(day.dayOfMonth.toString()).assertDoesNotExist()
    }
    cell(0, ", Oggi, Selezionato")
    compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
      .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    cell(0, ", Oggi")
    cell(1, ", Selezionato")
    cell(2, "")
  }

  @Test fun laLunaRitrovaLaDataAncheDopoMezzanotteSoloNelloStessoPosto() {
    var visible by mutableStateOf(true)
    var now by mutableStateOf(HomeScenes.now)
    var place by mutableStateOf(7L)
    show {
      val saved = rememberSaveableStateHolder()
      if (visible) saved.SaveableStateProvider("activity") {
        CompositionLocalProvider(LocalHomeNow provides now, LocalMoonDay provides rememberDetailDay(place)) {
          Column { MoonPage(HomeScenes.state) }
        }
      }
    }
    val scrubber = SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
    fun offset() = compose.onNode(scrubber).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
    fun turn() {
      visible = false
      compose.waitForIdle()
      visible = true
      compose.waitForIdle()
    }
    compose.onNode(scrubber).performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
    compose.waitForIdle()
    turn()
    assertEquals(7f, offset())
    now += 24 * 3_600_000L
    turn()
    assertEquals(6f, offset())
    place = 8L
    compose.waitForIdle()
    assertEquals(0f, offset())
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
    // Il giorno si dice per nome, non «zero» e «uno».
    fun said() = compose.onNode(scrubber).fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    val today = said()
    compose.onNode(scrubber).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.waitForIdle()
    assertEquals(1f, day())
    assertTrue("$today, poi ${said()}", today.any(Char::isLetter) && said().any(Char::isLetter) && said() != today)
    compose.onNode(scrubber).performTouchInput { swipeLeft() }
    val later = day()
    assertTrue("a sinistra si va avanti: $later", later > 1f)
    direction = LayoutDirection.Rtl
    compose.waitForIdle()
    compose.onNode(scrubber).performTouchInput { swipeLeft() }
    assertTrue("da destra a sinistra si torna indietro: ${day()}", day() < later)
  }
}
