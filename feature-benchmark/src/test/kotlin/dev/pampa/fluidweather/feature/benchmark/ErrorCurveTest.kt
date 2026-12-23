package dev.pampa.fluidweather.feature.benchmark

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.ui.LocalUnits
import dev.pampa.fluidweather.core.weather.DailyError
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La curva dell'errore di una fonte: un errore quasi uguale tutti i giorni deve sembrare uguale, non un'altalena. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ErrorCurveTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val language = Locale.getDefault()
  @After fun restore() = Locale.setDefault(language)

  /** [days] giorni dal 27 dicembre, senza verifiche il 2 e il 3 gennaio: un errore quasi uguale ogni giorno, attorno a quello di [shown]. */
  private fun show(locale: Locale, units: UnitPreferences, vararg shown: Pair<String, Double>, days: Int = 14) {
    Locale.setDefault(locale)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalUnits provides units, LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
          Column(Modifier.fillMaxSize().background(BlackSheetColor).padding(20.dp)) {
            shown.forEach { (variable, mae) ->
              ErrorCurve((0 until days).filter { it !in 6..7 }.map { DailyError(20_814L + it, mae * (1 + 0.1 * (it % 3 - 1)), 40) }, variable, variable)
            }
          }
        }
      }
    }
    compose.waitForIdle()
    compose.activity.shoot("fonti-${locale.language}-${(compose.activity.resources.configuration.fontScale * 100).toInt()}")
    assertEquals("", compose.unreadableTexts().joinToString("\n"))
  }

  private fun texts(): List<String> = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].joinToString("") }

  private fun startsFromZero() {
    show(Locale.ITALY, UnitPreferences.METRIC, FusionVariables.TEMPERATURE to 1.2)
    assertTrue("l'asse comincia da zero: ${texts()}", "0,0°" in texts())
    // A cavallo dell'anno ogni giorno ha il suo mese.
    val days = texts().filter { it.firstOrNull()?.isDigit() == true && !it.endsWith("°") }
    assertTrue("$days", days.size >= 3 && days.all { Regex("(2[7-9]|3[01]) \u2003\u2003 dic|\\d \u2003\u2003 gen").matches(it) } && days.any { it.endsWith("dic") } && days.any { it.endsWith("gen") })
    // I due giorni senza verifiche restano un buco: fra il 1° e il 4 gennaio la linea bianca non c'e'.
    val image = compose.activity.pixels()
    val white = (0 until image.width).filter { x -> (0 until image.height).any { y -> Color(image.getPixel(x, y)).luminance() > 0.9f } }
    val gap = white.zipWithNext { a, b -> b - a }.max()
    assertTrue("il buco e' di $gap punti su ${white.last() - white.first()}", gap > (white.last() - white.first()) * 0.15f)
  }

  @Test fun `parte da zero, coi buchi e col mese`() = startsFromZero()
  @Test @Config(fontScale = 2f) fun `parte da zero, coi buchi e col mese, testo doppio`() = startsFromZero()

  /** I primi giorni d'uso le date ci stanno intere: «27 dic», e «Dec 27» in America. */
  @Test fun `con pochi giorni ogni data sta su una riga`() {
    show(Locale.ITALY, UnitPreferences.METRIC, FusionVariables.TEMPERATURE to 1.2, days = 4)
    assertTrue("${texts()}", texts().containsAll(listOf("27 dic", "28 dic", "29 dic", "30 dic")))
  }

  /** L'errore si converte prima di disegnarlo: le tacche sono numeri tondi in miglia, non i chilometri tondi tradotti. */
  private fun roundTicks() {
    show(Locale.US, UnitPreferences.forCountry("US"), FusionVariables.TEMPERATURE to 1.2, FusionVariables.WIND_SPEED to 4.2, FusionVariables.PRESSURE_MSL to 0.4, FusionVariables.PRECIPITATION to 0.18)
    for ((unit, most) in listOf("°" to 1.2 * 1.8, " mph" to 4.2 / 1.609344, " inHg" to 0.4 * 0.02953, " in" to 0.18 / 25.4)) {
      val ticks = texts().filter { it.endsWith(unit) }.mapNotNull { it.removeSuffix(unit).toDoubleOrNull() }.sorted()
      assertTrue("$unit: $ticks", ticks.size >= 2 && ticks.first() == 0.0 && ticks.last() >= most)
      val step = ticks[1] / 10.0.pow(floor(log10(ticks[1])))
      assertTrue("$unit: $ticks", listOf(1.0, 2.0, 2.5, 5.0).any { abs(it - step) < 1e-6 })
    }
  }

  @Test @Config(qualifiers = "en-rUS-w360dp-h1000dp-xhdpi") fun `in unita' americane le tacche sono tonde`() = roundTicks()
  @Test @Config(qualifiers = "en-rUS-w360dp-h1000dp-xhdpi", fontScale = 2f) fun `in unita' americane le tacche sono tonde, testo doppio`() = roundTicks()
}
