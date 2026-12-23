package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** Le curve raccontano le loro ore e la loro misura: ogni valore tiene il suo orologio, e l'asse non ingrandisce il rumore. */
class CurvePointsTest {
  @Test fun pressureValuesRetainTheirClocksAcrossSeventeenHourGap() {
    val hours = listOf(FusedHour(0, mapOf(VARIABILE to FusedValue(1020.0, emptyList())), null),
      FusedHour(3_600_000, emptyMap(), null),
      FusedHour(17 * 3_600_000L, mapOf(VARIABILE to FusedValue(1017.0, emptyList())), null),
      FusedHour(19 * 3_600_000L, mapOf(VARIABILE to FusedValue(1016.0, emptyList())), null))
    assertEquals(listOf(0L to 1020.0, 17 * 3_600_000L to 1017.0, 19 * 3_600_000L to 1016.0), curveSamples(hours, VARIABILE))
  }
  @Test fun invalidOrAmbiguousCurveClocksAreNotInterpolated() {
    val hours = listOf(FusedHour(0, mapOf(VARIABILE to FusedValue(Double.NaN, emptyList())), null),
      FusedHour(1, mapOf(VARIABILE to FusedValue(1.0, emptyList())), null),
      FusedHour(1, mapOf(VARIABILE to FusedValue(2.0, emptyList())), null),
      FusedHour(2, mapOf(VARIABILE to FusedValue(3.0, emptyList())), null))
    assertEquals(listOf(2L to 3.0), curveSamples(hours, VARIABILE))
  }

  /** «max 87% … min 87%» non e' una montagna: l'asse copre sempre un tratto che ha senso per quella misura. */
  @Test fun `una grandezza ferma resta ferma`() {
    val still = steadyAxis(listOf(1015.8, 1016.0, 1016.2), PressureAxisHpa)
    assertEquals(1011f, still.start, 0.01f)
    assertEquals(1021f, still.endInclusive, 0.01f)
    // Un cambio vero occupa l'asse da solo.
    assertEquals(1000f..1020f, steadyAxis(listOf(1000.0, 1020.0), PressureAxisHpa))
  }

  private companion object {
    const val VARIABILE = "temperature_2m"
  }
}
