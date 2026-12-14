package dev.pampa.fluidweather.strings

import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.nowcast.tide.TideSource
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PressurePresentationTest {
  @Test fun noTideDoesNotClaimTideRemoval() {
    assertEquals(R.string.pressure_no_tide_caption, TideSource.NONE.pressureCaptionRes())
    assertEquals(R.string.pressure_msl_caption, TideSource.CLIMATOLOGICAL.pressureCaptionRes())
    assertEquals(R.string.pressure_msl_caption, TideSource.FITTED.pressureCaptionRes())
  }

  @Test fun positiveUncertaintyNeverRoundsToZero() {
    for (unit in PressureUnit.entries) {
      val bound = if (unit == PressureUnit.INHG) "0.001" else "0.1"
      assertEquals("<$bound", pressureSigmaValue(0.01, unit, 1, Locale.US))
      assertEquals("<${bound.replace('.', ',')}", pressureSigmaValue(0.01, unit, 1, Locale.ITALY))
    }
  }

  @Test fun roundingUsesTheConvertedUnitAndRequestedPrecision() {
    assertEquals("±0,1", pressureSigmaValue(0.05, PressureUnit.HPA, 1, Locale.ITALY))
    assertEquals("±0.03", pressureSigmaValue(0.03, PressureUnit.HPA, 2, Locale.US))
    assertEquals("±0.001", pressureSigmaValue(0.03, PressureUnit.INHG, 1, Locale.US))
    assertEquals("<0.1", pressureSigmaValue(0.06, PressureUnit.MMHG, 1, Locale.US))
    assertEquals("±0.0", pressureSigmaValue(0.0, PressureUnit.MBAR, 1, Locale.US))
  }
}
