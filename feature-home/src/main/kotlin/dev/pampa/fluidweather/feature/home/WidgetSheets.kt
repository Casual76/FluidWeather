package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.BlackSheetNote
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.pages.AirQualityPage
import dev.pampa.fluidweather.feature.home.pages.DailyPage
import dev.pampa.fluidweather.feature.home.pages.DetailsPage
import dev.pampa.fluidweather.feature.home.pages.HourlyWeatherSheet
import dev.pampa.fluidweather.feature.home.pages.LabPageBody
import dev.pampa.fluidweather.feature.home.pages.MoonPage
import dev.pampa.fluidweather.feature.home.pages.NowcastPage
import dev.pampa.fluidweather.feature.home.pages.PrecipitationPage
import dev.pampa.fluidweather.feature.home.pages.PressurePage
import dev.pampa.fluidweather.feature.home.pages.SunPage
import dev.pampa.fluidweather.strings.R
import java.time.ZoneId

/**
 * I fogli di dettaglio dei widget su [BlackSheet] (`FluidGlassSheet` 4.0 a detent):
 * restano montati anche durante l'uscita cosi' la molla di discesa si completa intera.
 */
@Composable
internal fun WidgetSheetHost(
  selected: HomeWidget?,
  state: HomeUiState,
  deps: HomeDependencies,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
  onDismiss: () -> Unit,
  /** Ondata 2c-2 · L'ora sotto il dito sui grafici orari (null al rilascio): il cielo della Home la mostra. */
  onSkyHour: (Long?) -> Unit = {},
) {
  // L'orario e' l'unica pagina lunga (fino a 246 ore): vive nel proprio foglio pigro.
  HourlyWeatherSheet(
    state = state,
    visible = selected == HomeWidget.HOURLY,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
    onSkyHour = onSkyHour,
  )

  // Ricordiamo l'ultimo widget non-orario aperto cosi' mentre `visible` passa a false il contenuto
  // resta visibile durante la molla di uscita di `FluidGlassSheet`.
  var lastWidget by remember { mutableStateOf<HomeWidget?>(null) }
  val activeNonHourly = selected?.takeIf { it != HomeWidget.HOURLY }
  if (activeNonHourly != null) lastWidget = activeNonHourly
  val shown = activeNonHourly ?: lastWidget ?: return

  BlackSheet(
    title = stringResource(shown.titleRes),
    visible = activeNonHourly != null,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
  ) {
    WidgetPageBody(shown, state, deps)
  }
}

/**
 * Il corpo di una pagina di dettaglio (tutte tranne l'orario, che e' pigra): lo stesso nel foglio del telefono e nel
 * pannello di destra del tablet (Ondata 2c-3), cosi' le due strade non possono divergere.
 */
@Composable
internal fun WidgetPageBody(shown: HomeWidget, state: HomeUiState, deps: HomeDependencies) {
  // Ondata 2c-1 · Sole e Luna scrivono gli orari nel fuso della localita' e lo dicono da se' (celestial_zone_note):
  // la nota sul fuso qui sarebbe scritta due volte.
  if (shown !in setOf(HomeWidget.PRECIPITATION, HomeWidget.NOWCAST, HomeWidget.SUN, HomeWidget.MOON)) DetailClockNote(state)
  when (shown) {
    HomeWidget.NOWCAST -> if (state.barometerApplies) {
      NowcastPage(state)
    } else {
      BlackSheetNote(stringResource(state.providerPressureNoteRes))
    }
    // Gestita a parte, nel foglio (o nella lista) pigra: qui non ci arriva mai.
    HomeWidget.HOURLY -> Unit
    HomeWidget.DAILY -> DailyPage(state)
    HomeWidget.PRECIPITATION -> PrecipitationPage(state)
    HomeWidget.PRESSURE -> PressurePage(state, { since, temperature -> deps.nowcast.clean(since, temperature) })
    HomeWidget.AIR_QUALITY -> AirQualityPage(state)
    HomeWidget.SUN -> SunPage(state)
    HomeWidget.MOON -> MoonPage(state)
    HomeWidget.DETAILS -> DetailsPage(state)
  }
}

/** Gli orari di ogni pagina sono nel fuso del posto: si dice quando non e' quello del telefono, o quando non si conosce. */
@Composable
internal fun DetailClockNote(state: HomeUiState) {
  val device = ZoneId.systemDefault()
  val resolved = state.resolvedZone
  when {
    resolved.source == WeatherZoneSource.DEVICE_FALLBACK -> BlackSheetNote(stringResource(R.string.quality_device_times, device.id))
    resolved.zoneId != device -> BlackSheetNote(stringResource(R.string.celestial_zone_note, resolved.zoneId.id))
  }
}

/**
 * Ondata 2c-4a · Il foglio delle pagine del Laboratorio sul telefono: lo stesso [BlackSheet] delle tessere, montato anche
 * durante l'uscita perché la molla di discesa si completi.
 */
@Composable
internal fun LabSheetHost(
  selected: HomeLabPage?,
  model: HomeLabModel,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
  onDismiss: () -> Unit,
) {
  var last by remember { mutableStateOf<HomeLabPage?>(null) }
  if (selected != null) last = selected
  val shown = selected ?: last ?: return
  BlackSheet(
    title = stringResource(shown.titleRes),
    visible = selected != null,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
  ) {
    LabPageBody(shown, model)
  }
}
