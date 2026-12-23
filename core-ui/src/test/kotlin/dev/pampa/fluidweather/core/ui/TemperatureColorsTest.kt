package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** La scala della temperatura e' una, assoluta, e non usa l'azzurro della pioggia. */
class TemperatureColorsTest {

  @Test
  fun `una sfumatura ha a ogni grado lo stesso colore di quel grado, qualunque siano gli estremi`() {
    for ((min, max) in listOf(-20.0 to 35.0, 3.0 to 9.0, 12.0 to 27.5)) {
      val stops = TemperatureColors.between(min, max)
      assertEquals(0f, stops.first().first)
      assertEquals(1f, stops.last().first)
      for ((at, color) in stops) assertClose("$min..$max a $at", TemperatureColors.at(min + (max - min) * at), color)
    }
  }

  @Test
  fun `dal gelo al caldo il colore cambia sempre, e oltre gli estremi resta l'ultimo`() {
    val steps = (-30..36 step 2).map { TemperatureColors.at(it.toDouble()) }
    steps.zipWithNext().forEachIndexed { index, (a, b) -> assertTrue("gradino ${-30 + index * 2}", distance(a, b) > 0.005f) }
    assertEquals(TemperatureColors.at(-30.0), TemperatureColors.at(-55.0))
    assertEquals(TemperatureColors.at(38.0), TemperatureColors.at(47.0))
  }

  @Test
  fun `l'azzurro resta alla pioggia`() {
    val rain = listOf(WeatherColors.RainLight, WeatherColors.Rain, WeatherColors.RainHeavy)
    val blues = rain.map { hsv(it)[0] }
    fun blue(color: Color) = hsv(color).let { (hue, saturation) -> saturation > 0.2f && hue in blues.min() - 10f..blues.max() + 10f }
    assertTrue("la prova riconosce la pioggia", rain.all(::blue))
    for (degrees in -40..45) assertTrue("$degrees°", !blue(TemperatureColors.at(degrees.toDouble())))
    for (measure in listOf(WeatherColors.Pressure, WeatherColors.Wind, WeatherColors.Humidity, WeatherColors.Fog)) assertTrue("$measure", !blue(measure))
  }

  @Test
  fun `si stacca dal vetro delle tessere, dal gelo al caldo`() {
    // Il vetro della Home come si vede col sereno, col coperto o la neve, e con la nebbia, il piu' chiaro: oltre i 30° non c'e'.
    for ((tile, hottest) in listOf(Color(0xFF22477D) to 45, Color(0xFF474D59) to 45, Color(0xFF50555F) to 30)) for (degrees in -40..hottest) {
      val contrast = (TemperatureColors.at(degrees.toDouble()).luminance() + 0.05f) / (tile.luminance() + 0.05f)
      assertTrue("$degrees° su $tile: $contrast", contrast >= 3f)
    }
  }

  @Test
  fun `il gran caldo e' rosso, non un altro arancio`() {
    assertTrue("30°", hsv(TemperatureColors.at(30.0))[0] in 20f..35f)
    for (degrees in 37..45) assertTrue("$degrees°", hsv(TemperatureColors.at(degrees.toDouble()))[0] < 13f)
  }

  @Test
  fun `le altre misure non si confondono con un grado della scala`() {
    for (measure in listOf(WeatherColors.Pressure, WeatherColors.Wind, WeatherColors.Humidity)) for (degrees in -40..45) {
      val apart = distance(measure, TemperatureColors.at(degrees.toDouble()))
      assertTrue("$measure e $degrees°: $apart", apart >= 0.1f)
    }
  }

  private fun assertClose(what: String, expected: Color, actual: Color) = assertTrue("$what: $expected e $actual", distance(expected, actual) < 0.02f)

  private fun distance(a: Color, b: Color) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

  private fun hsv(color: Color): FloatArray {
    val argb = color.toArgb()
    val (r, g, b) = listOf(argb shr 16 and 255, argb shr 8 and 255, argb and 255).map { it / 255f }
    val top = maxOf(r, g, b)
    val delta = top - minOf(r, g, b)
    val hue = when {
      delta == 0f -> 0f
      top == r -> 60f * (((g - b) / delta) % 6f)
      top == g -> 60f * ((b - r) / delta + 2f)
      else -> 60f * ((r - g) / delta + 4f)
    }
    return floatArrayOf((hue + 360f) % 360f, if (top == 0f) 0f else delta / top)
  }
}
