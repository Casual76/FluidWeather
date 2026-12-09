package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ondata 2c-3 · La strada unica dalle ore in cache alla timeline «prossime 2 ore» ([NextHoursTimelineModel.build]), che la
 * Home, i widget e il riquadro rapido condividono: le ore fresche entrano, quelle di un giro vecchio no.
 */
class NextHoursTimelineBuildTest {

  private val now = 1_788_330_000_000L

  private val hours = (0..3).map { h ->
    FusedHour(
      timestampMillis = now + h * 3_600_000L,
      values = mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(if (h == 0) 10.0 else 80.0, emptyList())),
      kind = null,
    )
  }

  @Test
  fun `con un giro fresco la timeline e' quella della fusione a passi di 5 minuti`() {
    val built = NextHoursTimelineModel.build(now, hours, now - 10 * 60_000L, null, null, 0.0)
    val manual = NextHoursTimelineModel.of(NextHoursTimelineModel.fuse(now, hours, null, null, 0.0))
    assertEquals(manual, built)
    assertEquals(NextHoursTimelineModel.HORIZON_MINUTES, built!!.horizonMinutes)
  }

  @Test
  fun `con un giro vecchio le ore non decidono, e senza radar non c'e' timeline`() {
    val old = now - DataAge.STALE_AFTER_MILLIS
    assertNull(NextHoursTimelineModel.build(now, hours, old, null, null, 0.0))
    assertNull(NextHoursTimelineModel.build(now, hours, null, null, null, 0.0))
  }
}
