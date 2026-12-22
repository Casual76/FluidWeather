package dev.pampa.fluidweather.strings

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

/** Un valore che si arrotonda a zero si scrive «0», non «-0»: poco sotto lo zero Home e widget scrivevano «-0°». */
class NumberFormatTest {
  @Test fun aRoundedZeroHasNoSign() {
    assertEquals("0", formatNumber(-0.3, 0, Locale.ITALIAN))
    assertEquals("0", formatNumber(-0.0, 0, Locale.ITALIAN))
    assertEquals("0,0", formatNumber(-0.04, 1, Locale.ITALIAN))
    assertEquals("0.00", formatNumber(-0.004, 2, Locale.US))
  }

  @Test fun realNegativesKeepIt() {
    assertEquals("-1", formatNumber(-0.5, 0, Locale.ITALIAN))
    assertEquals("-0,3", formatNumber(-0.3, 1, Locale.ITALIAN))
    assertEquals("-12", formatNumber(-12.4, 0, Locale.ITALIAN))
    assertEquals("0", formatNumber(0.4, 0, Locale.ITALIAN))
  }
}
