package dev.pampa.fluidweather.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.Typography
import dev.antigravity.fluidengine.foundation.FluidConditions
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.FluidThermal
import dev.antigravity.fluidengine.foundation.FluidWork
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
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
  // Sul quadrante l'ora e il titolo stanno in cima al centro. Restano liberi i due lati dell'arco.
  val body = Celestial.approximate(!current.night, progress)
  val height = (1f - kotlin.math.abs(2f * progress.toFloat() - 1f)).coerceAtLeast(0f)
  val x = 0.10f + 0.11f * height * height * height
  return WatchSky(SkyState(phase, kind, null), body.copy(
    x = if (body.x < 0.5f) x else 1f - x,
    y = 0.39f - 0.20f * height,
  ))
}

internal fun watchFrameMillis(state: SkyState, conditions: FluidConditions, resumed: Boolean, motion: Boolean): Long =
  when {
    !resumed || !motion || !conditions.known || !conditions.allows(FluidWork.MotionEffects).allowed -> 0L
    state.kind == WeatherKind.CLEAR -> 0L
    LiveSkyPrecipitationPolicy.forScene(state).intensity == 0f -> SceneBudgetPolicy.FPS_15_MILLIS
    conditions.thermal >= FluidThermal.Fair -> SceneBudgetPolicy.FPS_20_MILLIS
    else -> SceneBudgetPolicy.FPS_30_MILLIS
  }

// Il Canvas arriva al colore pieno della nuvola. In AGSL lo stesso colore è attenuato da headerVeil.
// Le gocce e i fiocchi lontani formano un velo. Quelli vicini, gli astri e i bordi accesi sono locali.
internal fun watchSkyScrim(state: SkyState): List<Pair<Float, Color>> {
  val palette = SkyPalette.sky(state)
  val u = LiveSkyUniforms.of(palette, state, null, null, LiveSkyWind.Calm, SceneQuality.REDUCED)
  fun peakAbove(color: Color): Color {
    var peak = color
    fun include(layer: Color) {
      val composite = layer.compositeOver(peak)
      if (composite.luminance() > peak.luminance()) peak = composite
    }
    if (u.hazeAmount > 0f) {
      val haze = if (state.kind == WeatherKind.FOG) 1f else 1.25f * u.hazeAmount
      include(u.haze.copy(alpha = haze))
    }
    if (u.precipitation > 0f) {
      if (u.snow < 1f) include(u.drop.copy(alpha = 0.20f))
      if (u.snow > 0f) include(Color.White.copy(alpha = 0.35f))
    }
    return peak
  }

  val field = palette.stops.take(3).map { it.second }.toMutableList()
  if (u.cover > 0f) field += listOf(u.cloudLit, u.cloudShadow)
  val top = field.maxOf { minimumScrim(peakAbove(it), 1f) }
  // L'ora curva è semitrasparente e non usa l'ombra dei caratteri della lista.
  val clock = maxOf(top, minimumScrim(peakAbove(field.first()), 0.75f))
  // Il fondo ha un limite proprio: a 192 dp la condizione è già al 53% di opacità.
  val bottom = palette.stops.takeLast(2).maxOf { minimumScrim(peakAbove(it.second), 0.53f) }
  // Pendenza nulla alle due estremità per non lasciare linee orizzontali.
  return listOf(0.08f to Color.Black.copy(alpha = clock)) + (0..10).map { step ->
    val t = step / 10f
    val alpha = top + (bottom - top) * t * t * (3f - 2f * t)
    (0.46f + 0.39f * t) to Color.Black.copy(alpha = alpha)
  }
}

private fun minimumScrim(peak: Color, opacity: Float): Float {
  val ink = Color.White.copy(alpha = opacity)
  var low = 0
  var high = 255
  while (low < high) {
    val mid = (low + high) / 2
    val background = Color.Black.copy(alpha = mid / 255f).compositeOver(peak)
    val ratio = (ink.compositeOver(background).luminance() + 0.05f) / (background.luminance() + 0.05f)
    if (ratio >= 4.5f) high = mid else low = mid + 1
  }
  return low / 255f
}

internal fun watchSkyColors(colors: ColorScheme) = colors.copy(
  background = Color.Transparent,
  primary = Color.White,
  onBackground = Color.White,
  onSurface = Color.White,
  onSurfaceVariant = Color.White,
  error = Color.White,
)

// L'ombra segue i glifi anche quando la lista scorre davanti al disco del sole. Nessuna lettura dei pixel.
internal fun Typography.overSky(density: Float): Typography {
  val shadow = Shadow(Color.Black, blurRadius = 1.25f * density)
  return copy(
    labelLarge = labelLarge.copy(shadow = shadow),
    titleLarge = titleLarge.copy(shadow = shadow),
    titleMedium = titleMedium.copy(shadow = shadow),
    bodyMedium = bodyMedium.copy(shadow = shadow),
    bodySmall = bodySmall.copy(shadow = shadow),
    numeralMedium = numeralMedium.copy(shadow = shadow),
    numeralSmall = numeralSmall.copy(shadow = shadow),
    numeralExtraSmall = numeralExtraSmall.copy(shadow = shadow),
  )
}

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
  val veil = remember(sky.state) {
    val stops = watchSkyScrim(sky.state)
    if (stops.all { it.second.alpha == 0f }) null else Brush.verticalGradient(*stops.toTypedArray())
  }
  if (veil != null) Spacer(Modifier.fillMaxSize().background(veil))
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
