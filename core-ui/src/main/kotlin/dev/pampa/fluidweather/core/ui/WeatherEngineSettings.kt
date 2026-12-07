package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.staticCompositionLocalOf
import dev.antigravity.fluidengine.foundation.EngineSettings

/**
 * Le impostazioni reali dell'engine scelte dall'utente (aptica, forza aptica, chiarezza vetro,
 * AMOLED, ecc.), fornite alla radice da `FluidWeatherTheme`.
 *
 * Le schermate che sovrascrivono il tema o l'accento per il proprio canvas (Home sul cielo scuro,
 * Radar, Onboarding) partono sempre da `LocalWeatherEngineSettings.current.copy(...)` invece di
 * costruire un `EngineSettings()` da zero: cosi' l'aptica spenta o la trasparenza del vetro
 * scelta dall'utente restano valide ovunque.
 */
val LocalWeatherEngineSettings = staticCompositionLocalOf { EngineSettings() }
