package dev.pampa.fluidweather.core.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.pampa.fluidweather.core.model.GlassLevel

/**
 * Canale leggero per le schermate fuori da `FluidScreen` (Home, Radar, Onboarding) che vogliono
 * pubblicare il proprio fondale di vetro verso l'host radice (`FluidNotificationHost`, `TutorialSurface`,
 * `FluidGlassModalHost` in `MainActivity`), cosi' anche banner e avvisi radice rifrangono dal vivo.
 */
val LocalScreenBackdropSink = staticCompositionLocalOf<((Any, GlassBackdropState?) -> Unit)?> { null }

/**
 * Livello effettivo di vetro della schermata corrente (`FULL`, `REDUCED`, `OFF`), usato dalle
 * tessere per adattare risoluzione di cattura e cadenza di ricampionamento alla fascia del
 * dispositivo e al risparmio energetico.
 */
val LocalWeatherGlassLevel = staticCompositionLocalOf { GlassLevel.FULL }

/** Registra [backdrop] finche' questa schermata e' attiva e visibile. */
@Composable
fun PublishScreenBackdrop(key: Any, backdrop: GlassBackdropState?, active: Boolean = true) {
  val sink = LocalScreenBackdropSink.current ?: return
  DisposableEffect(sink, key, backdrop, active) {
    sink(key, if (active) backdrop else null)
    onDispose { sink(key, null) }
  }
}

/**
 * La misura del dispositivo per la modalita' automatica del vetro. Euristica di primo avvio,
 * dichiarata e migliorabile (fase 17 la raffinera' col frame time): la lente vera esiste solo
 * dai RuntimeShader (API 33), il blur da RenderEffect (API 31), sotto e' opaco comunque.
 */
fun deviceGlassTier(context: Context): GlassLevel {
  val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
  return when {
    Build.VERSION.SDK_INT >= 33 && !activityManager.isLowRamDevice -> GlassLevel.FULL
    Build.VERSION.SDK_INT >= 31 -> GlassLevel.REDUCED
    else -> GlassLevel.OFF
  }
}

fun isPowerSaveActive(context: Context): Boolean =
  (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode

/** Il livello del vetro deciso -> quanta scena animare. */
fun GlassLevel.toSceneQuality(): SceneQuality = when (this) {
  GlassLevel.FULL -> SceneQuality.FULL
  GlassLevel.REDUCED -> SceneQuality.REDUCED
  GlassLevel.OFF -> SceneQuality.STATIC
}

/** Il livello del vetro deciso -> il tetto di qualita' per FluidGlassQuality dell'engine. */
fun GlassLevel.toGlassCeiling(): Float = when (this) {
  GlassLevel.FULL -> 1f
  GlassLevel.REDUCED -> 0.5f
  GlassLevel.OFF -> 0f
}
