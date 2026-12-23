package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.ui.graphics.Color
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.QuantileBand
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.ui.TemperatureColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-1 · FW-08 · Le fasce P10–P90 della pagina oraria e il chip d'accordo fra le fonti: solo dai dati della fusione,
 * con i buchi dove una fascia non c'e', e mai con una fonte sola.
 */
class ForecastBandsTest {

  private val t0 = 1_788_300_000_000L

  private fun hour(i: Int, values: Map<String, FusedValue>) = FusedHour(t0 + i * 3_600_000L, values, null)

  private fun banded(value: Double, p10: Double, p90: Double, sources: Int = 4) = FusedValue(
    value = value,
    contributions = (0 until sources).map { Contribution("p$it", 1.0 / sources, value) },
    band = QuantileBand(p10, value.coerceIn(p10, p90), p90, sources),
  )

  private fun single(value: Double) = FusedValue(value, listOf(Contribution("solo", 1.0, value)))

  @Test
  fun `la fascia della temperatura e' P10 sotto e P90 sopra, ora per ora`() {
    val hours = listOf(
      hour(0, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.0, 11.5))),
      hour(1, mapOf(FusionVariables.TEMPERATURE to banded(11.0, 10.0, 12.0))),
      hour(2, mapOf(FusionVariables.TEMPERATURE to banded(12.0, 10.5, 14.0))),
    )
    val band = ForecastBands.of(hours, FusionVariables.TEMPERATURE)!!
    assertEquals(listOf(9f, 10f, 10.5f), band.lower)
    assertEquals(listOf(11.5f, 12f, 14f), band.upper)
    assertEquals(3, band.finiteCells)
  }

  @Test
  fun `il nastro ha i colori della scala dell'app anche coi gradi Fahrenheit, e resta una riga`() {
    val celsius = listOf(10.0, 20.0, null, 30.0, 32.0)
    val fahrenheit = celsius.map { it?.let { c -> (c * 9 / 5 + 32).toFloat() } }
    val ribbon = ribbon(fahrenheit, height = 4f, scale = 50f..90f, color = temperatureSteps(celsius))
    // Un tratto per ogni coppia di ore vicine: dove un'ora manca, niente.
    assertEquals(listOf(TemperatureColors.at(15.0), TemperatureColors.at(31.0)), ribbon.map { it.color })
    assertTrue(ribbon[0].lower.drop(2).all { it.isNaN() })
    // Attorno alla linea, e mai fuori dall'asse: la scala non si allarga per lui.
    assertEquals(listOf(50f, 66f), ribbon[0].lower.take(2))
    assertEquals(listOf(52f, 70f), ribbon[0].upper.take(2))
    assertEquals(90f, ribbon[1].upper[4])
  }

  @Test
  fun `le ore vicine dello stesso colore fanno un tratto solo del nastro`() {
    val ribbon = ribbon(listOf(1f, 2f, 3f, 4f, 5f), height = 0f, scale = 0f..9f) { if (it in 1..2) Color.Red else Color.Blue }
    assertEquals(listOf(Color.Red, Color.Blue), ribbon.map { it.color })
    assertEquals(listOf(listOf(1f, 2f, 3f), listOf(3f, 4f, 5f)), ribbon.map { band -> band.lower.filter { it.isFinite() } })
  }

  @Test
  fun `un'ora senza fascia e' un buco, non una fascia inventata`() {
    val hours = listOf(
      hour(0, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.0, 11.0))),
      hour(1, mapOf(FusionVariables.TEMPERATURE to single(11.0))),
      hour(2, emptyMap()),
      hour(3, mapOf(FusionVariables.TEMPERATURE to banded(12.0, 11.0, 13.0))),
    )
    val band = ForecastBands.of(hours, FusionVariables.TEMPERATURE)!!
    assertEquals(4, band.lower.size)
    assertTrue(band.lower[1].isNaN() && band.upper[1].isNaN())
    assertTrue(band.lower[2].isNaN() && band.upper[2].isNaN())
    assertEquals(2, band.finiteCells)
  }

  @Test
  fun `con una fonte sola, o una fascia in una sola ora, non si disegna niente`() {
    val single = (0 until 5).map { hour(it, mapOf(FusionVariables.TEMPERATURE to single(10.0 + it))) }
    assertNull(ForecastBands.of(single, FusionVariables.TEMPERATURE))
    val oneCell = listOf(hour(0, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.0, 11.0)))) +
      (1 until 5).map { hour(it, mapOf(FusionVariables.TEMPERATURE to single(10.0))) }
    assertNull(ForecastBands.of(oneCell, FusionVariables.TEMPERATURE))
    assertNull(ForecastBands.of(emptyList(), FusionVariables.TEMPERATURE))
  }

  @Test
  fun `un'istantanea di prima senza fascia salvata la ricava dai contributi veri`() {
    val legacy = FusedValue(
      value = 1.0,
      contributions = listOf(Contribution("a", 0.5, 0.0), Contribution("b", 0.5, 2.0)),
      band = null,
    )
    val hours = (0 until 2).map { hour(it, mapOf(FusionVariables.PRECIPITATION to legacy)) }
    val band = ForecastBands.of(hours, FusionVariables.PRECIPITATION)!!
    val expected = legacy.effectiveBand()!!
    assertEquals(expected.p10.toFloat(), band.lower[0])
    assertEquals(expected.p90.toFloat(), band.upper[0])
  }

  @Test
  fun `la fascia segue le unita' dell'app`() {
    val hours = (0 until 2).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 0.0, 20.0))) }
    val band = ForecastBands.of(hours, FusionVariables.TEMPERATURE) { it * 9.0 / 5.0 + 32.0 }!!
    assertEquals(32f, band.lower[0])
    assertEquals(68f, band.upper[0])
  }

  @Test
  fun `quattro fonti con la fascia stretta sono d'accordo`() {
    val hours = (0 until 6).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.5, 10.7, sources = 4))) }
    assertEquals(SourceAgreement.Agree(4), SourceAgreementRule.temperature(hours, TemperatureUnit.CELSIUS))
  }

  @Test
  fun `con la fascia larga il chip dice di quanto si allontanano, nell'unita' dell'app`() {
    val hours = (0 until 6).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 7.0, 13.0, sources = 5))) }
    assertEquals(SourceAgreement.Spread(5, 3.0), SourceAgreementRule.temperature(hours, TemperatureUnit.CELSIUS))
    val fahrenheit = SourceAgreementRule.temperature(hours, TemperatureUnit.FAHRENHEIT) as SourceAgreement.Spread
    assertEquals(5.4, fahrenheit.halfSpread, 1e-9)
  }

  @Test
  fun `l'accordo e' la mediana delle ore, non l'ora peggiore`() {
    val calm = (0 until 5).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.6, 10.6, sources = 4))) }
    val storm = (5 until 7).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 4.0, 16.0, sources = 3))) }
    assertEquals(SourceAgreement.Agree(4), SourceAgreementRule.temperature(calm + storm, TemperatureUnit.CELSIUS))
  }

  @Test
  fun `il chip compare solo se la fascia si disegna davvero`() {
    // Una sola ora con la fascia: l'accordo si potrebbe calcolare, ma il grafico non ha fascia, e il chip tace.
    val oneBanded = listOf(hour(0, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.8, 10.2)))) +
      (1 until 6).map { hour(it, mapOf(FusionVariables.TEMPERATURE to single(10.0))) }
    val band = ForecastBands.of(oneBanded, FusionVariables.TEMPERATURE)
    assertNull(band)
    assertNull(SourceAgreementRule.forChart(oneBanded, TemperatureUnit.CELSIUS, band))
    val hours = (0 until 6).map { hour(it, mapOf(FusionVariables.TEMPERATURE to banded(10.0, 9.5, 10.7))) }
    assertEquals(
      SourceAgreement.Agree(4),
      SourceAgreementRule.forChart(hours, TemperatureUnit.CELSIUS, ForecastBands.of(hours, FusionVariables.TEMPERATURE)),
    )
  }

  @Test
  fun `una fonte sola non e' d'accordo con nessuno`() {
    val hours = (0 until 6).map { hour(it, mapOf(FusionVariables.TEMPERATURE to single(10.0))) }
    assertNull(SourceAgreementRule.temperature(hours, TemperatureUnit.CELSIUS))
    assertNull(SourceAgreementRule.temperature(emptyList(), TemperatureUnit.CELSIUS))
  }
}
