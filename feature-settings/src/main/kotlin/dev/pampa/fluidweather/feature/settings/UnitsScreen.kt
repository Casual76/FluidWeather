package dev.pampa.fluidweather.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.fluidweather.core.data.UnitsStore
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitOverrides
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.keepUnits
import kotlinx.coroutines.launch

class UnitsDependencies(val unitsStore: UnitsStore)

/** Valore non-null per [FluidSelect] cosi' "Come il paese del telefono" (`unit == null`) risulta selezionato. */
private data class UnitChoice<T : Enum<T>>(val unit: T?)

/**
 * Unita' (fase 17, aggiornata a R35): cinque selettori compatti [FluidSelect] GOOEY dentro un solo
 * gruppo, ognuno con "Come il paese del telefono" in testa che dichiara l'unita' attiva, piu' il
 * comando «Ripristina» nella barra dichiarata quando almeno una famiglia e' personalizzata.
 */
@Composable
fun UnitsScreen(deps: UnitsDependencies, onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  val overrides by deps.unitsStore.overrides.collectAsState(initial = UnitOverrides())
  val country = LocalConfiguration.current.locales[0].country
  val defaults = remember(country) { UnitPreferences.forCountry(country) }
  val hasOverrides = overrides != UnitOverrides()
  val resetLabel = stringResource(R.string.units_reset)

  FluidScreen(
    title = stringResource(R.string.units_title),
    onBack = onBack,
    toolbar = {
      if (hasOverrides) {
        text(
          id = "reset_units",
          text = resetLabel,
          onClick = { scope.launch { deps.unitsStore.resetAll() } },
        )
      }
    },
  ) {
    item {
      FluidListGroup {
        UnitSelectRow(
          label = stringResource(R.string.units_temperature),
          options = TemperatureUnit.entries,
          selected = overrides.temperature,
          default = defaults.temperature,
          name = { stringResource(it.nameRes()) },
          symbol = { stringResource(it.symbolRes()) },
          onSelect = { scope.launch { deps.unitsStore.setTemperature(it) } },
        )
        FluidListDivider()
        UnitSelectRow(
          label = stringResource(R.string.units_wind),
          options = WindUnit.entries,
          selected = overrides.wind,
          default = defaults.wind,
          name = { stringResource(it.nameRes()) },
          symbol = { stringResource(it.symbolRes()) },
          onSelect = { scope.launch { deps.unitsStore.setWind(it) } },
        )
        FluidListDivider()
        UnitSelectRow(
          label = stringResource(R.string.units_pressure),
          options = PressureUnit.entries,
          selected = overrides.pressure,
          default = defaults.pressure,
          name = { stringResource(it.nameRes()) },
          symbol = { stringResource(it.symbolRes()) },
          onSelect = { scope.launch { deps.unitsStore.setPressure(it) } },
        )
        FluidListDivider()
        UnitSelectRow(
          label = stringResource(R.string.units_precipitation),
          options = PrecipitationUnit.entries,
          selected = overrides.precipitation,
          default = defaults.precipitation,
          name = { stringResource(it.nameRes()) },
          symbol = { stringResource(it.symbolRes()) },
          onSelect = { scope.launch { deps.unitsStore.setPrecipitation(it) } },
        )
        FluidListDivider()
        UnitSelectRow(
          label = stringResource(R.string.units_distance),
          options = DistanceUnit.entries,
          selected = overrides.distance,
          default = defaults.distance,
          name = { stringResource(it.nameRes()) },
          symbol = { stringResource(it.symbolRes()) },
          onSelect = { scope.launch { deps.unitsStore.setDistance(it) } },
        )
      }
    }
    item {
      FluidSectionFootnote(text = stringResource(R.string.units_note))
    }
  }
}

@Composable
private fun <T : Enum<T>> UnitSelectRow(
  label: String,
  options: List<T>,
  selected: T?,
  default: T,
  name: @Composable (T) -> String,
  symbol: @Composable (T) -> String,
  onSelect: (T?) -> Unit,
) {
  val defaultName = stringResource(R.string.units_default_name)
  val defaultDetail = stringResource(R.string.units_auto, symbol(default)).keepUnits()
  val selectOptions = buildList {
    add(
      FluidSelectOption(
        value = UnitChoice<T>(null),
        label = defaultDetail,
        supportingText = defaultName,
      ),
    )
    options.forEach { option ->
      add(
        FluidSelectOption(
          value = UnitChoice(option),
          label = "${name(option)} (${symbol(option)})",
          supportingText = symbol(option),
        ),
      )
    }
  }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    FluidSelect(
      options = selectOptions,
      selected = UnitChoice(selected),
      onSelect = { onSelect(it.unit) },
      label = label,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

private fun TemperatureUnit.nameRes(): Int = when (this) {
  TemperatureUnit.CELSIUS -> R.string.unit_name_celsius
  TemperatureUnit.FAHRENHEIT -> R.string.unit_name_fahrenheit
}

private fun TemperatureUnit.symbolRes(): Int = when (this) {
  TemperatureUnit.CELSIUS -> R.string.unit_celsius
  TemperatureUnit.FAHRENHEIT -> R.string.unit_fahrenheit
}

private fun WindUnit.nameRes(): Int = when (this) {
  WindUnit.KMH -> R.string.unit_name_kmh
  WindUnit.MS -> R.string.unit_name_ms
  WindUnit.MPH -> R.string.unit_name_mph
  WindUnit.KNOTS -> R.string.unit_name_knots
  WindUnit.BEAUFORT -> R.string.unit_name_beaufort
}

private fun WindUnit.symbolRes(): Int = when (this) {
  WindUnit.KMH -> R.string.unit_kmh
  WindUnit.MS -> R.string.unit_ms
  WindUnit.MPH -> R.string.unit_mph
  WindUnit.KNOTS -> R.string.unit_knots
  WindUnit.BEAUFORT -> R.string.unit_beaufort
}

private fun PressureUnit.nameRes(): Int = when (this) {
  PressureUnit.HPA -> R.string.unit_name_hpa
  PressureUnit.MBAR -> R.string.unit_name_mbar
  PressureUnit.MMHG -> R.string.unit_name_mmhg
  PressureUnit.INHG -> R.string.unit_name_inhg
}

private fun PressureUnit.symbolRes(): Int = when (this) {
  PressureUnit.HPA -> R.string.unit_hpa
  PressureUnit.MBAR -> R.string.unit_mbar
  PressureUnit.MMHG -> R.string.unit_mmhg
  PressureUnit.INHG -> R.string.unit_inhg
}

private fun PrecipitationUnit.nameRes(): Int = when (this) {
  PrecipitationUnit.MM -> R.string.unit_name_mm
  PrecipitationUnit.INCH -> R.string.unit_name_inch
}

private fun PrecipitationUnit.symbolRes(): Int = when (this) {
  PrecipitationUnit.MM -> R.string.unit_mm
  PrecipitationUnit.INCH -> R.string.unit_inch
}

private fun DistanceUnit.nameRes(): Int = when (this) {
  DistanceUnit.KM -> R.string.unit_name_km
  DistanceUnit.MILES -> R.string.unit_name_mi
}

private fun DistanceUnit.symbolRes(): Int = when (this) {
  DistanceUnit.KM -> R.string.unit_km
  DistanceUnit.MILES -> R.string.unit_mi
}
