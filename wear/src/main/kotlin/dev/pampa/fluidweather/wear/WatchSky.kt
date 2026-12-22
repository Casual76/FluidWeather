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
import dev.pampa.fluidweather.wear.contract.WatchWeather
import java.time.Instant
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.hypot

internal data class WatchSky(val state: SkyState, val body: CelestialBody)

private const val HourMillis = 3_600_000L
private const val SkyStepMillis = HourMillis / 4

/**
 * La fase della testata vale quando il telefono genera il dato. Da quando arriva un'ora successiva vale la sua,
 * come nella complicazione: icona, cielo e quadrante cambiano insieme.
 */
internal fun WatchWeather.nightAt(at: Long): Boolean {
  val place = location ?: return false
  return (place.hours.lastOrNull { it.timestampMillis in generatedAtMillis + 1..at }?.night ?: place.current?.night) == true
}

/** Il cielo di [at], a passi di un quarto d'ora: l'astro avanza senza ridisegnare la scena ogni minuto. */
internal fun watchSky(data: WatchWeather, at: Long): WatchSky? {
  val place = data.location ?: return null
  val kind = place.current?.kind?.takeUnless { it == WeatherKind.UNKNOWN } ?: return null
  val time = at - at % SkyStepMillis
  val night = data.nightAt(time)
  val (phase, progress) = place.light(night, time)
  // Sul quadrante l'ora e il titolo stanno in cima al centro. Restano liberi i due lati dell'arco.
  val body = Celestial.approximate(!night, progress, time)
  val height = (1f - kotlin.math.abs(2f * progress.toFloat() - 1f)).coerceAtLeast(0f)
  val x = 0.10f + 0.11f * height * height * height
  return WatchSky(SkyState(phase, kind, null), body.copy(
    x = if (body.x < 0.5f) x else 1f - x,
    y = 0.39f - 0.20f * height,
  ))
}

/**
 * Fase e tratto percorso del giorno (o della notte) in corso, senza coordinate. Gli estremi si leggono dalle ore, a metà
 * fra le due che cambiano fase. Quello che manca si ricava per simmetria dal mezzogiorno, che nell'ora solare del
 * posto cade vicino alle 12. Se il cambio è oltre l'ultima ora, quell'ora è il minimo. Dove l'ora ufficiale è lontana
 * da quella solare (Galizia, Cina occidentale) l'astro può stare fino a un terzo di arco fuori posto: è un disegno.
 */
private fun WatchLocation.light(night: Boolean, at: Long): Pair<DayPhase, Double> {
  val offset = watchZone().rules.getStandardOffset(Instant.ofEpochMilli(at)).totalSeconds * 1000L
  val half = 12 * HourMillis
  val shift = if (night) 0L else half
  val center = Math.floorDiv(at + offset + half - shift, 2 * half) * 2 * half + shift - offset
  val began = hours.lastOrNull { it.timestampMillis <= at && it.night != night }
    ?.let { minOf(it.timestampMillis + HourMillis / 2, at) }
  val ends = hours.firstOrNull { it.timestampMillis > at && it.night != night }
    ?.let { maxOf(it.timestampMillis - HourMillis / 2, at) }
  val end = ends ?: maxOf(hours.lastOrNull()?.timestampMillis ?: at, center + half / 2, began?.let { 2 * center - it } ?: at)
  // Il secondo limite serve solo se le ore si contraddicono e il cambio precede il centro.
  val start = began ?: minOf(2 * center - end, end - 2 * HourMillis)
  val phase = when {
    night -> DayPhase.NIGHT
    at <= start || (at - start <= HourMillis && (began != null || ends != null)) -> DayPhase.DAWN
    ends != null && ends - at <= HourMillis -> DayPhase.DUSK
    else -> DayPhase.DAY
  }
  return phase to ((at - start).toDouble() / maxOf(end - start, HourMillis)).coerceIn(0.0, 1.0)
}

internal fun watchFrameMillis(state: SkyState, conditions: FluidConditions, resumed: Boolean, motion: Boolean): Long =
  when {
    !resumed || !motion || !conditions.known || !conditions.allows(FluidWork.MotionEffects).allowed -> 0L
    state.kind == WeatherKind.CLEAR -> 0L
    LiveSkyPrecipitationPolicy.forScene(state).intensity == 0f -> SceneBudgetPolicy.FPS_15_MILLIS
    conditions.thermal >= FluidThermal.Fair -> SceneBudgetPolicy.FPS_20_MILLIS
    else -> SceneBudgetPolicy.FPS_30_MILLIS
  }

/**
 * Il velo che porta il testo bianco a 4,5:1 su tutto il quadrante, altezza per altezza: gradiente, luce larga del
 * sole, nuvole accese, foschia. Il disco e la corona sono locali, come le gocce e i fiocchi vicini: lì il testo si
 * legge per il suo contorno.
 */
internal fun watchSkyScrim(sky: WatchSky): List<Pair<Float, Color>> {
  val palette = SkyPalette.sky(sky.state)
  val u = LiveSkyUniforms.of(palette, sky.state, sky.body, null, LiveSkyWind.Calm, SceneQuality.REDUCED)
  val sun = if (sky.body.kind == CelestialBody.Kind.SUN) SunLight(sky.body, palette) else null

  // Il Canvas arriva al colore pieno della nuvola. In AGSL lo stesso colore è attenuato da headerVeil.
  fun Color.underWeather(): Color {
    var peak = this
    fun include(layer: Color) {
      val composite = layer.compositeOver(peak)
      if (composite.luminance() > peak.luminance()) peak = composite
    }
    if (u.hazeAmount > 0f) {
      val haze = if (sky.state.kind == WeatherKind.FOG) 1f else 1.25f * u.hazeAmount
      include(u.haze.copy(alpha = haze))
    }
    if (u.precipitation > 0f) {
      if (u.snow < 1f) include(u.drop.copy(alpha = 0.20f))
      if (u.snow > 0f) include(Color.White.copy(alpha = 0.35f))
    }
    return peak
  }

  fun brightest(y: Float): Color {
    val air = skyColorAt(palette, y)
    var peak = air
    for (step in 0..VeilSteps) {
      val x = step / VeilSteps.toFloat()
      val far = hypot(x - sky.body.x, y - sky.body.y)
      if (hypot(x - 0.5f, y - 0.5f) > 0.5f || (sun != null && far < sun.coronaRadius)) continue
      var point = sun?.over(air, x, y) ?: air
      if (u.cover > 0f) {
        // Come nello shader: vicino all'astro le nuvole si accendono, sotto la testata non c'è più il loro limite.
        val light = u.lightPower * 0.35f * exp(-7f * far * far) * smoothstep(0.36f, 0.48f, y)
        fun lit(cloud: Float, tint: Float) = (cloud + tint * light).coerceAtMost(1f)
        val cloud = Color(lit(u.cloudLit.red, u.lightTint.red), lit(u.cloudLit.green, u.lightTint.green),
          lit(u.cloudLit.blue, u.lightTint.blue), 1f - smoothstep(0.50f, 0.64f, y)).compositeOver(point)
        if (cloud.luminance() > point.luminance()) point = cloud
      }
      if (point.luminance() > peak.luminance()) peak = point
    }
    return peak.underWeather()
  }

  var floor = 0f
  return (0..VeilSteps).map { step ->
    val y = step / VeilSteps.toFloat()
    // L'ora curva è semitrasparente. Verso il fondo l'elenco sfuma le righe: a 192 dp la condizione è al 53%.
    val ink = 0.75f + 0.25f * smoothstep(0.08f, 0.35f, y) - 0.47f * smoothstep(0.46f, 0.85f, y)
    val alpha = minimumScrim(brightest(y), ink)
    // Dove finiscono le nuvole una fascia più chiara sembrerebbe una luce: da lì in giù il velo non si schiarisce.
    if (y >= 0.35f) floor = maxOf(floor, alpha)
    y to Color.Black.copy(alpha = maxOf(floor, alpha))
  }
}

private const val VeilSteps = 20

private fun smoothstep(from: Float, to: Float, x: Float): Float {
  val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
  return t * t * (3f - 2f * t)
}

private fun minimumScrim(peak: Color, opacity: Float): Float {
  val ink = Color.White.copy(alpha = opacity)
  var low = 0
  var high = 255
  while (low < high) {
    val mid = (low + high) / 2
    val background = Color.Black.copy(alpha = mid / 255f).compositeOver(peak)
    val ratio = (ink.compositeOver(background).luminance() + 0.05f) / (background.luminance() + 0.05f)
    // Il margine su 4,5 copre i punti fra un campione e l'altro.
    if (ratio >= 4.8f) high = mid else low = mid + 1
  }
  return low / 255f
}

internal fun watchSkyColors(colors: ColorScheme) = colors.copy(
  background = Color.Transparent,
  primary = Color.White,
  onBackground = Color.White,
  onSurface = Color.White,
  onSurfaceVariant = Color.White,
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
  // Un altro tempo sostituisce la scena senza dissolvenze alla frequenza piena dello schermo. Se cambia solo l'astro,
  // le nuvole continuano da dove sono.
  key(sky.state) {
    WeatherScene(
      state = sky.state,
      quality = SceneQuality.REDUCED,
      modifier = Modifier.fillMaxSize(),
      running = interval > 0L,
      frameIntervalMillis = interval,
      liveSky = true,
      bodyOverride = sky.body,
      zone = ZoneId.systemDefault(),
    )
  }
  val veil = remember(sky) {
    val stops = watchSkyScrim(sky)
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
