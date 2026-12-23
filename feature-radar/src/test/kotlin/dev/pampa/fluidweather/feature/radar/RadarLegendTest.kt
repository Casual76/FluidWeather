package dev.pampa.fluidweather.feature.radar

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import dev.pampa.fluidweather.strings.UnitFormatter
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Ogni livello ha la sua legenda, e le tacche stanno dove stanno i colori delle tessere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
class RadarLegendTest {
  private val resources = ApplicationProvider.getApplicationContext<Context>().resources
  private fun scale(layer: RadarLayer, units: UnitPreferences = UnitPreferences.METRIC) =
    legendScale(layer, UnitFormatter(resources, units, Locale.ITALY), resources::getString)

  @Test fun leParoleDellaPioggiaStannoDoveLeMetteLaPalette() {
    val rain = scale(RadarLayer.PRECIPITATION)!!
    val stops = RainViewerPalette.universalBlue.filter { it.dbz >= 10 }
    fun at(dbz: Int) = (stops.indexOfFirst { it.dbz == dbz } + 0.5f) / stops.size
    assertEquals(listOf("debole" to at(20), "forte" to at(40), "grandine" to at(60)), rain.marks.map { it.word to it.at })
    assertEquals(listOf("0,6", "11,5", ""), rain.marks.map { it.value })
    assertEquals("mm/h", rain.unit)
  }

  @Test fun temperaturaEVentoHannoLaLoroNelleUnitaDiChiGuarda() {
    val celsius = scale(RadarLayer.TEMPERATURE)!!
    assertEquals("°C", celsius.unit)
    assertEquals(4f / 7f, celsius.marks.single { it.value == "0°" }.at, 1e-4f)
    val fahrenheit = scale(RadarLayer.TEMPERATURE, UnitPreferences.METRIC.copy(temperature = TemperatureUnit.FAHRENHEIT))!!
    // 40 °F sono 4,4 °C, sulla stessa striscia da -40 a 30 °C.
    assertEquals(44.444f / 70f, fahrenheit.marks.single { it.value == "40°" }.at, 1e-3f)
    val wind = scale(RadarLayer.WIND)!!
    assertEquals("km/h", wind.unit)
    assertEquals(100f / 180f, wind.marks.single { it.value == "100" }.at, 1e-4f)
    assertEquals("km/h", scale(RadarLayer.WIND, UnitPreferences.METRIC.copy(wind = WindUnit.BEAUFORT))!!.unit)
    for (scale in listOf(celsius, fahrenheit, wind)) {
      assertTrue(scale.colors.map { it.first }.let { it == it.sorted() && it.first() == 0f && it.last() == 1f })
      assertTrue(scale.marks.all { it.at in 0f..1f })
    }
    assertNull(scale(RadarLayer.AIR_QUALITY))
  }

  /** Le tessere arrivano gia' dipinte: e' la scala dell'app che segue le loro tinte, da zero in su. */
  @Test fun laTemperaturaHaLeStesseTinteDellaScalaDellApp() {
    fun hue(color: Color) = FloatArray(3).also { android.graphics.Color.colorToHSV(color.toArgb(), it) }[0]
    val legend = scale(RadarLayer.TEMPERATURE)!!.colors
    for (celsius in listOf(0, 10, 20, 25, 30)) {
      val tile = legend.single { (at, _) -> abs(at - (celsius + 40) / 70f) < 1e-4f }.second
      assertEquals("$celsius°", hue(tile), hue(TemperatureColors.at(celsius.toDouble())), 15f)
    }
  }
}
