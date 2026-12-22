package dev.pampa.fluidweather.nowcast.cleaning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationMathTest {

  @Test
  fun `la mediana ignora gli sbalzi e il bias e' locale ridotta meno riferimento`() {
    // Seicento letture a 1013.0 con qualche sbalzo: la mediana resta 1013.0.
    val pressures = List(600) { if (it % 100 == 0) 1015.5 else 1013.0 }
    val record = CalibrationMath.estimate(
      stationPressures = pressures,
      altitudeMeters = 0.0,
      temperatureCelsius = 15.0,
      referenceMslHpa = 1012.2,
      nowMillis = 1_700_000_000_000L,
    )!!
    assertEquals(1013.0, record.localMslHpa, 1e-9)
    assertEquals(0.8, record.biasHpa, 1e-9)
    assertEquals(600, record.sampleCount)
    assertEquals(CalibrationMath.CONFIDENCE_WITH_ALTITUDE, record.confidence, 1e-9)
  }

  @Test
  fun `con la quota la riduzione al mare fa la differenza, e senza quota la fiducia crolla`() {
    val withAltitude = CalibrationMath.estimate(List(600) { 1008.0 }, altitudeMeters = 41.0, temperatureCelsius = 20.0, referenceMslHpa = 1013.0, nowMillis = 0L)!!
    // 41 m valgono circa 4,9 hPa: la lettura ridotta sta vicino al riferimento, il bias e' piccolo.
    assertTrue(kotlin.math.abs(withAltitude.biasHpa) < 0.5)
    val withoutAltitude = CalibrationMath.estimate(List(600) { 1008.0 }, altitudeMeters = null, temperatureCelsius = null, referenceMslHpa = 1013.0, nowMillis = 0L)!!
    assertEquals(-5.0, withoutAltitude.biasHpa, 1e-9)
    assertEquals(CalibrationMath.CONFIDENCE_WITHOUT_ALTITUDE, withoutAltitude.confidence, 1e-9)
  }

  @Test
  fun `poche letture poca fiducia, nessuna lettura nessuna stima`() {
    val few = CalibrationMath.estimate(List(60) { 1013.0 }, 0.0, 15.0, 1013.0, 0L)!!
    assertEquals(CalibrationMath.CONFIDENCE_WITH_ALTITUDE * 0.1, few.confidence, 1e-9)
    assertNull(CalibrationMath.estimate(emptyList(), 0.0, 15.0, 1013.0, 0L))
  }

  @Test
  fun `ogni confronto sposta il bias di un ventesimo del residuo e alza la fiducia di un passo`() {
    val record = CalibrationMath.estimate(List(600) { 1013.0 }, 0.0, 15.0, 1012.2, 0L)!!
    // Il locale corretto legge ancora 0,4 hPa sopra il riferimento: il bias sale di 0,02.
    val refined = CalibrationMath.refine(record, localMslHpa = 1012.6, referenceMslHpa = 1012.2, nowMillis = 1L)
    assertEquals(record.biasHpa + 0.02, refined.biasHpa, 1e-9)
    assertEquals(record.confidence + CalibrationMath.CONFIDENCE_STEP, refined.confidence, 1e-9)
    var current = refined
    repeat(200) { current = CalibrationMath.refine(current, 1012.2, 1012.2, 2L) }
    assertEquals(CalibrationMath.MAX_CONFIDENCE, current.confidence, 1e-9)
    assertEquals(refined.biasHpa, current.biasHpa, 1e-9)
  }

  @Test
  fun `una taratura fatta senza quota la prende tutta la prima volta che si conosce`() {
    // A sessanta metri senza saperlo: il bias si e' preso i sette hPa della quota.
    val blind = CalibrationMath.estimate(List(600) { 1006.0 }, altitudeMeters = null, temperatureCelsius = null, referenceMslHpa = 1013.0, nowMillis = 0L)!!
    val local = SeaLevel.reduce(1006.0 - blind.biasHpa, 60.0)
    assertTrue("contata due volte: $local", local > 1019.0)
    val known = CalibrationMath.refine(blind, local, 1013.0, 1L, altitudeMeters = 60.0)
    assertEquals(60.0, known.altitudeMeters!!, 0.0)
    assertEquals(1013.0, SeaLevel.reduce(1006.0 - known.biasHpa, 60.0), 0.1)
    // Da li' in poi si lima come sempre.
    val next = CalibrationMath.refine(known, 1013.4, 1013.0, 2L, altitudeMeters = 61.0)
    assertEquals(known.biasHpa + 0.02, next.biasHpa, 1e-9)
    assertEquals(60.0, next.altitudeMeters!!, 0.0)
  }
}
