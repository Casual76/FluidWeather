package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGauge
import dev.antigravity.fluidengine.ui.fluid.FluidGaugeStyle

/** L'arco di ogni quadrante della pressione, in Home e nel widget: quasi tutte le pressioni al livello del mare, record a parte. */
val SeaLevelPressureRange: ClosedFloatingPointRange<Float> = 960f..1050f

/** La pressione al livello del mare: l'arco, il numero e gli estremi scritti sono la stessa grandezza, nell'unita' di chi guarda. */
@Composable
fun PressureGauge(seaLevelHpa: Double, modifier: Modifier = Modifier) {
  val units = rememberUnitFormatter()
  FluidGauge(
    value = seaLevelHpa.toFloat(),
    range = SeaLevelPressureRange,
    style = FluidGaugeStyle.Arc,
    label = units.pressureSymbol(),
    valueText = { units.pressureValue(it.toDouble()) },
    color = WeatherColors.Pressure,
    // Cresce col testo: il numero deve restare dentro l'arco.
    size = 104.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f),
    modifier = modifier,
  )
}
