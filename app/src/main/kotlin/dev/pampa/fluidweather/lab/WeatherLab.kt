package dev.pampa.fluidweather.lab

import android.content.Context
import dev.antigravity.fluidengine.foundation.lab.FluidExperiment
import dev.antigravity.fluidengine.foundation.lab.FluidExperimentApplies
import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.pampa.fluidweather.feature.home.HomeLabPage
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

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

  /** Ondata 2c-4a · «Quando conviene…»: le finestre migliori per corsa, bici, bucato, ora d'oro e stelle. */
  val ActivityWindows: FluidExperiment = forYou("activity_windows", R.string.lab_activity_windows_title, R.string.lab_activity_windows_summary)

  /** Ondata 2c-4a · «Ieri contro oggi, più la norma», solo nello stesso posto. */
  val YesterdayVsToday: FluidExperiment = forYou("yesterday_vs_today", R.string.lab_yesterday_title, R.string.lab_yesterday_summary)

  /** Ondata 2c-4a · «Meteo e benessere»: calo di pressione, sbalzo termico, afa (solo la scheda, nessuna notifica). */
  val Wellbeing: FluidExperiment = forYou("wellbeing", R.string.lab_wellbeing_title, R.string.lab_wellbeing_summary)

  /** Ondata 2c-4a · Il diario «Chi ci ha preso, per te» dalla classifica pioggia. */
  val SourceDiary: FluidExperiment = forYou("source_diary", R.string.lab_diary_title, R.string.lab_diary_summary)

  val all: List<FluidExperiment> = listOf(
    MorningAriaBrief,
    LocalJankTelemetry,
    ActivityWindows,
    YesterdayVsToday,
    Wellbeing,
    SourceDiary,
  )

  /** Le funzioni «Per te» (2c-4a): sola lettura sui dati che l'app ha già, nessuna rete nuova, effetto immediato. */
  private fun forYou(key: String, titleRes: Int, summaryRes: Int): FluidExperiment = FluidExperiment(
    key = key,
    titleRes = titleRes,
    summaryRes = summaryRes,
    groupRes = R.string.lab_group_for_you,
    defaultEnabled = false,
    applies = FluidExperimentApplies.Immediately,
  )
}

object WeatherLab {
  fun create(context: Context): FluidLab = FluidLab.create(context, WeatherExperiments.all)
}

/**
 * Ondata 2c-4a · Quale pagina della Home accende ogni funzione «Per te». La Home non conosce il Laboratorio: riceve solo
 * l'insieme delle pagine accese, che cambia subito quando l'utente muove un interruttore.
 */
object WeatherLabPages {

  val byExperiment: Map<FluidExperiment, HomeLabPage> = mapOf(
    WeatherExperiments.ActivityWindows to HomeLabPage.ACTIVITIES,
    WeatherExperiments.YesterdayVsToday to HomeLabPage.YESTERDAY,
    WeatherExperiments.Wellbeing to HomeLabPage.WELLBEING,
    WeatherExperiments.SourceDiary to HomeLabPage.DIARY,
  )

  /** Le pagine accese adesso, nell'ordine di [HomeLabPage]. */
  fun enabledNow(lab: FluidLab): Set<HomeLabPage> =
    HomeLabPage.entries.filterTo(LinkedHashSet()) { page -> byExperiment.any { (experiment, p) -> p == page && lab.isEnabled(experiment) } }

  /** Le pagine accese, come flusso: il valore subito e poi a ogni cambio. */
  fun enabled(lab: FluidLab): Flow<Set<HomeLabPage>> = lab.state.map { enabledNow(lab) }.distinctUntilChanged()
}
