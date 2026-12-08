package dev.pampa.fluidweather.lab

import android.content.Context
import dev.antigravity.fluidengine.foundation.lab.FluidExperiment
import dev.antigravity.fluidengine.foundation.lab.FluidExperimentApplies
import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.pampa.fluidweather.strings.R

/**
 * Catalogo del Laboratorio (`FluidLab`, F8.24 / F8.98) di FluidWeather: tutte le funzioni
 * sperimentali sono spente di serie e tradotte tramite risorse Android IT/EN.
 */
object WeatherExperiments {

  /** Nota mattutina opzionale di Aria (`AiAssistOrigin.Background`) in coda al riepilogo del giorno. */
  val MorningAriaBrief: FluidExperiment = FluidExperiment(
    key = "morning_aria_brief",
    titleRes = R.string.lab_morning_aria_title,
    summaryRes = R.string.lab_morning_aria_summary,
    groupRes = R.string.lab_group_assistant,
    defaultEnabled = false,
    applies = FluidExperimentApplies.Immediately,
  )

  /** Telemetria locale dei fotogrammi lenti via `engine-diagnostics` (zero rete, solo sul telefono). */
  val LocalJankTelemetry: FluidExperiment = FluidExperiment(
    key = "local_jank_telemetry",
    titleRes = R.string.lab_local_jank_title,
    summaryRes = R.string.lab_local_jank_summary,
    groupRes = R.string.lab_group_diagnostics,
    defaultEnabled = false,
    applies = FluidExperimentApplies.NextLaunch,
  )

  val all: List<FluidExperiment> = listOf(
    MorningAriaBrief,
    LocalJankTelemetry,
  )
}

object WeatherLab {
  fun create(context: Context): FluidLab = FluidLab.create(context, WeatherExperiments.all)
}
