package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.Immutable
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.antigravity.fluidengine.foundation.FluidWork
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.GlassPolicy

/**
 * Motivo esplicito per cui la scena del cielo o il vetro stanno andando sotto il massimo:
 * viene dichiarato onestamente in Aspetto senza nascondere degradazioni silenziose.
 */
enum class SceneThrottleReason {
  NONE,
  REDUCED_MOTION,
  POWER_SAVE,
  THERMAL_FAIR,
  THERMAL_SERIOUS,
  THERMAL_CRITICAL,
  GLASS_OFF,
}

/**
 * Budget reattivo di cielo e vetro per [WeatherScene] e Home, derivato da [FluidConditions]
 * (`EngineConditions` / `FluidDeviceConditions`), impostazioni utente e moto decorativo.
 *
 * Scala gradualmente: 30 fps (33 ms) -> 20 fps (50 ms, Fair) -> 15 fps (67 ms, Serious o
 * risparmio energetico) -> statico (0 ms, Critical, vetro spento o movimento ridotto).
 */
@Immutable
data class SceneBudget(
  val glassLevel: GlassLevel,
  val quality: SceneQuality,
  /** Passo minimo fra fotogrammi in millisecondi; 0 = scena statica. */
  val frameIntervalMillis: Long,
  val reason: SceneThrottleReason,
) {
  val targetFps: Int
    get() = if (quality == SceneQuality.STATIC || frameIntervalMillis <= 0L) 0 else (1000L / frameIntervalMillis).toInt()
}

object SceneBudgetPolicy {

  const val FPS_30_MILLIS: Long = 33L
  const val FPS_20_MILLIS: Long = 50L
  const val FPS_15_MILLIS: Long = 67L

  fun resolve(
    appearance: AppearanceSettings,
    deviceTier: GlassLevel,
    conditions: FluidConditions,
    decorativeMotionAllowed: Boolean = true,
    fallbackPowerSave: Boolean = false,
  ): SceneBudget {
    val powerSave = if (conditions.known) conditions.powerSave else fallbackPowerSave
    val motionPermit = conditions.allows(FluidWork.MotionEffects)
    val thermal = if (conditions.known) conditions.thermal else FluidThermal.Nominal

    val baseGlass = GlassPolicy.resolve(appearance, powerSave, deviceTier)
    val effectiveGlass = when {
      thermal >= FluidThermal.Critical -> GlassLevel.OFF
      thermal >= FluidThermal.Serious && baseGlass == GlassLevel.FULL -> GlassLevel.REDUCED
      else -> baseGlass
    }

    if (!decorativeMotionAllowed) {
      // Ferma il loop di animazione (`frameIntervalMillis = 0L`) ma conserva la qualita' del
      // fotogramma fisso (`effectiveGlass.toSceneQuality()`), cosi' pioggia e neve restano
      // visibili sul cielo fermo senza alcun costo continuo per fotogramma.
      return SceneBudget(
        glassLevel = effectiveGlass,
        quality = effectiveGlass.toSceneQuality(),
        frameIntervalMillis = 0L,
        reason = SceneThrottleReason.REDUCED_MOTION,
      )
    }

    if (thermal >= FluidThermal.Critical) {
      return SceneBudget(
        glassLevel = GlassLevel.OFF,
        quality = SceneQuality.STATIC,
        frameIntervalMillis = 0L,
        reason = SceneThrottleReason.THERMAL_CRITICAL,
      )
    }

    if (effectiveGlass == GlassLevel.OFF) {
      val reason = when {
        powerSave && appearance.reduceOnPowerSave -> SceneThrottleReason.POWER_SAVE
        else -> SceneThrottleReason.GLASS_OFF
      }
      return SceneBudget(
        glassLevel = GlassLevel.OFF,
        quality = SceneQuality.STATIC,
        frameIntervalMillis = 0L,
        reason = reason,
      )
    }

    if (thermal >= FluidThermal.Serious) {
      return SceneBudget(
        glassLevel = effectiveGlass,
        quality = SceneQuality.REDUCED,
        frameIntervalMillis = FPS_15_MILLIS,
        reason = SceneThrottleReason.THERMAL_SERIOUS,
      )
    }

    // `FluidWork.MotionEffects` blocca il movimento con risparmio energetico anche in carica (F8.20b).
    val powerSaveThrottles = (powerSave && appearance.reduceOnPowerSave) ||
      (conditions.known && !motionPermit.allowed && conditions.powerSave && appearance.reduceOnPowerSave)
    if (powerSaveThrottles) {
      return SceneBudget(
        glassLevel = effectiveGlass,
        quality = SceneQuality.REDUCED,
        frameIntervalMillis = FPS_15_MILLIS,
        reason = SceneThrottleReason.POWER_SAVE,
      )
    }

    if (thermal >= FluidThermal.Fair) {
      return SceneBudget(
        glassLevel = effectiveGlass,
        quality = effectiveGlass.toSceneQuality(),
        frameIntervalMillis = FPS_20_MILLIS,
        reason = SceneThrottleReason.THERMAL_FAIR,
      )
    }

    return SceneBudget(
      glassLevel = effectiveGlass,
      quality = effectiveGlass.toSceneQuality(),
      frameIntervalMillis = FPS_30_MILLIS,
      reason = SceneThrottleReason.NONE,
    )
  }
}
