package dev.pampa.fluidweather.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.ScreenScaffoldDefaults
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.antigravity.fluidengine.foundation.FluidWork
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.*
import dev.pampa.fluidweather.wear.contract.WatchLocation

internal data class WatchSky(val state: SkyState, val body: CelestialBody)

private const val HourMillis = 3_600_000L

internal fun watchSky(place: WatchLocation, at: Long): WatchSky? {
  val current = place.current ?: return null
  val kind = current.kind?.takeUnless { it == WeatherKind.UNKNOWN } ?: return null
  // Il riferimento è l'istante dell'icona. Le ore orientano l'arco, non cambiano l'astro né la condizione.
  val previous = place.hours.lastOrNull { it.timestampMillis < at }
  val rising = previous != null && previous.night != current.night && at - previous.timestampMillis <= HourMillis
  val next = place.hours.firstOrNull { it.timestampMillis > at && it.night != current.night }
  val hoursLeft = next?.let { (it.timestampMillis - at).toDouble() / HourMillis }
  val phase = when {
    current.night -> DayPhase.NIGHT
    rising -> DayPhase.DAWN
    hoursLeft != null && hoursLeft <= 1 -> DayPhase.DUSK
    else -> DayPhase.DAY
  }
  // Senza estremi noti si prende il centro dell'arco. Un solo estremo dà una stima su dodici ore.
  val progress = when {
    rising -> 0.0
    hoursLeft != null -> 1.0 - hoursLeft / 12.0
    else -> 0.5
  }
  return WatchSky(SkyState(phase, kind, null), Celestial.approximate(!current.night, progress))
}

internal fun watchFrameMillis(state: SkyState, conditions: FluidConditions, resumed: Boolean, motion: Boolean): Long =
  when {
    !resumed || !motion || !conditions.known || !conditions.allows(FluidWork.MotionEffects).allowed -> 0L
    state.kind == WeatherKind.CLEAR -> 0L
    LiveSkyPrecipitationPolicy.forScene(state).intensity == 0f -> SceneBudgetPolicy.FPS_15_MILLIS
    conditions.thermal >= FluidThermal.Fair -> SceneBudgetPolicy.FPS_20_MILLIS
    else -> SceneBudgetPolicy.FPS_30_MILLIS
  }

internal val WatchSkyScrim = Color.Black.copy(alpha = 0.72f)

// AppScaffold e FluidWearList leggono entrambi background. Schiarire i ruoli secondari salva luce nel cielo.
internal fun watchSkyColors(colors: ColorScheme) = colors.copy(
  background = Color.Transparent,
  primary = lerp(colors.primary, Color.White, 0.72f),
  error = lerp(colors.error, colors.onSurface, 0.5f),
  onSurfaceVariant = lerp(colors.onSurfaceVariant, Color.White, 0.8f),
)

@Composable
internal fun WatchSkyScene(sky: WatchSky) {
  val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
  val resumed = lifecycle == Lifecycle.State.RESUMED
  val motion = LocalFluidMotionPolicy.current.allowDecorativeMotion
  val conditions = if (resumed && motion && sky.state.kind != WeatherKind.CLEAR) watchConditions() else FluidConditions.Unknown
  val interval = watchFrameMillis(sky.state, conditions, resumed, motion)
  // Una nuova osservazione sostituisce la precedente senza dissolvenze alla frequenza piena dello schermo.
  key(sky) {
    WeatherScene(
      state = sky.state,
      quality = SceneQuality.REDUCED,
      modifier = Modifier.fillMaxSize(),
      running = interval > 0L,
      frameIntervalMillis = interval,
      liveSky = true,
      bodyOverride = sky.body,
    )
  }
  val margin = ScreenScaffoldDefaults.contentPadding.calculateLeftPadding(LocalLayoutDirection.current) + FluidWearDimens.TransportGap
  Spacer(Modifier.fillMaxSize().drawWithCache {
    // Solo i margini esterni al testo lasciano passare più luce, anche in RTL.
    val inset = margin.toPx() / size.width
    val edge = Color.Black.copy(alpha = 0.30f)
    val veil = Brush.horizontalGradient(0f to edge, inset to WatchSkyScrim, 1f - inset to WatchSkyScrim, 1f to edge)
    // FluidWearList attenua la condizione già nella prima schermata piccola.
    val bottom = Brush.verticalGradient(0.68f to Color.Transparent, 0.85f to WatchSkyScrim)
    onDrawBehind {
      drawRect(veil)
      drawRect(bottom)
    }
  })
}

@Composable
private fun watchConditions(): FluidConditions {
  val conditions by FluidDeviceConditions.state.collectAsState()
  if (conditions.known) return conditions
  // Il produttore del telefono (engine-net) richiede accesso alla rete. Sul polso bastano i due segnali di Android.
  val context = LocalContext.current
  val power = remember(context) { context.getSystemService(PowerManager::class.java) } ?: return FluidConditions.Unknown
  var local by remember(power) { mutableStateOf(FluidConditions.Unknown) }
  DisposableEffect(power, context) {
    fun update() {
      local = FluidConditions(
        powerSave = power.isPowerSaveMode,
        thermal = FluidThermal.of(power.currentThermalStatus - PowerManager.THERMAL_STATUS_LIGHT),
      )
    }
    val thermal = PowerManager.OnThermalStatusChangedListener { update() }
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) = update()
    }
    context.registerReceiver(receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
    power.addThermalStatusListener(thermal)
    update()
    onDispose {
      power.removeThermalStatusListener(thermal)
      context.unregisterReceiver(receiver)
    }
  }
  return local
}
