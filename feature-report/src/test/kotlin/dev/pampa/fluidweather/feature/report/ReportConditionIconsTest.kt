package dev.pampa.fluidweather.feature.report

import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.ObservedCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportConditionIconsTest {

  @Test
  fun `ogni condizione osservabile ha una propria icona FluidIcons peso 500 distinta e valida`() {
    val icons = ObservedCondition.entries.map { condition -> condition to conditionIcon(condition) }
    assertEquals(ObservedCondition.entries.size, icons.size)

    // Ogni condizione usa una sagoma distinta (es. PARTLY_CLOUDY != CLOUDY, RAIN != HEAVY_RAIN).
    val names = icons.map { (_, vector) -> vector.name }.toSet()
    assertEquals(
      "Tutte le condizioni devono avere icone distinte",
      ObservedCondition.entries.size,
      names.size,
    )

    icons.forEach { (condition, vector) ->
      assertTrue("${condition.name}: atteso nome FluidIcons.*, trovato ${vector.name}", vector.name.startsWith("FluidIcons."))
      assertEquals(24.dp, vector.defaultWidth)
      assertEquals(24.dp, vector.defaultHeight)
      assertTrue("${condition.name}: tracciato vuoto", vector.root.size > 0)
    }
  }
}
