package dev.pampa.fluidweather.core.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Orologio condiviso per tutte le icone meteo animate della schermata (`0f..1f`, ciclo continuo).
 *
 * Un'unica `InfiniteTransition` guida fino a 35 icone simultanee (testata, striscia oraria,
 * giornaliero, riepilogo) leggendo la fase soltanto nella fase di disegno: zero ricomposizioni
 * per fotogramma e zero moltiplicazione di coroutine. Tutti i `Brush` e i `Path` vengono allocati
 * una volta sola per taglia dentro `drawWithCache` (zero allocazioni e zero shader per fotogramma).
 */
val LocalWeatherIconPhase = compositionLocalOf<State<Float>?> { null }

private val LocalWeatherIconClockRunning = compositionLocalOf { false }

/** Fase statica equilibrata usata con movimento ridotto o icone congelate (es. card condivisa). */
internal const val WEATHER_ICON_STATIC_PHASE: Float = 0.25f

private const val WEATHER_ICON_CYCLE_MILLIS: Int = 8_000
private const val TWO_PI: Float = (2.0 * PI).toFloat()

/**
 * Fornisce un unico orologio condiviso per tutte le [AnimatedWeatherIcon] discendenti.
 * Quando esiste gia' un orologio genitore attivo lo riusa direttamente (zero salti di fase,
 * zero derive tra Home e fogli, e una sola `InfiniteTransition` per schermata); quando [active]
 * e' falso o il movimento decorativo e' disattivato resta fermo sul fotogramma statico.
 */
@Composable
fun ProvideWeatherIconClock(
  active: Boolean = true,
  content: @Composable () -> Unit,
) {
  val allowMotion = active && LocalFluidMotionPolicy.current.allowDecorativeMotion
  val parentPhase = LocalWeatherIconPhase.current
  val reuseParent = allowMotion && LocalWeatherIconClockRunning.current && parentPhase != null
  val phaseState: State<Float> = when {
    reuseParent -> parentPhase!!
    allowMotion -> {
      val transition = rememberInfiniteTransition(label = "weatherIconClock")
      transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
          animation = tween(durationMillis = WEATHER_ICON_CYCLE_MILLIS, easing = LinearEasing),
          repeatMode = RepeatMode.Restart,
        ),
        label = "weatherIconPhase",
      )
    }
    else -> rememberUpdatedState(WEATHER_ICON_STATIC_PHASE)
  }
  CompositionLocalProvider(
    LocalWeatherIconPhase provides phaseState,
    LocalWeatherIconClockRunning provides allowMotion,
    content = content,
  )
}

@Composable
private fun rememberIconPhase(animated: Boolean): State<Float> {
  if (!animated) return rememberUpdatedState(WEATHER_ICON_STATIC_PHASE)
  val shared = LocalWeatherIconPhase.current
  if (shared != null) return shared
  val transition = rememberInfiniteTransition(label = "weatherIconStandalone")
  return transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = WEATHER_ICON_CYCLE_MILLIS, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "weatherIconStandalonePhase",
  )
}

/**
 * Icona meteo personalizzata multi-livello e animata per [WeatherKind].
 *
 * Sostituisce i segnaposto Material monocromatici con illustrazioni vettoriali a gradienti,
 * riflessi volumetrici e moto organico (raggi solari rotanti, stelle scintillanti, nuvole con
 * parallasse, gocce in caduta continua, fiocchi oscillanti, fulmine con lampo nella nube).
 */
@Composable
fun AnimatedWeatherIcon(
  kind: WeatherKind?,
  size: Dp,
  modifier: Modifier = Modifier,
  night: Boolean = false,
  animated: Boolean = LocalFluidMotionPolicy.current.allowDecorativeMotion,
  contentDescription: String? = null,
) {
  val effectiveAnimated = animated && LocalFluidMotionPolicy.current.allowDecorativeMotion
  val phaseState = rememberIconPhase(effectiveAnimated)
  val semanticsModifier = if (contentDescription != null) {
    Modifier.semantics { this.contentDescription = contentDescription }
  } else {
    Modifier.clearAndSetSemantics { }
  }
  Spacer(
    modifier = modifier
      .size(size)
      .then(semanticsModifier)
      .drawWithCache {
        val scene = buildWeatherSceneCache(kind, night, this.size)
        onDrawBehind {
          scene.draw(this, phaseState.value)
        }
      },
  )
}

/** Icona animata dedicata ad alba e tramonto: disco solare con alone che sorge sopra l'orizzonte. */
@Composable
fun AnimatedTwilightIcon(
  size: Dp,
  modifier: Modifier = Modifier,
  animated: Boolean = LocalFluidMotionPolicy.current.allowDecorativeMotion,
  contentDescription: String? = null,
) {
  val effectiveAnimated = animated && LocalFluidMotionPolicy.current.allowDecorativeMotion
  val phaseState = rememberIconPhase(effectiveAnimated)
  val semanticsModifier = if (contentDescription != null) {
    Modifier.semantics { this.contentDescription = contentDescription }
  } else {
    Modifier.clearAndSetSemantics { }
  }
  Spacer(
    modifier = modifier
      .size(size)
      .then(semanticsModifier)
      .drawWithCache {
        val scene = buildTwilightSceneCache(this.size)
        onDrawBehind {
          scene.draw(this, phaseState.value)
        }
      },
  )
}

/** Icona meteo animata per le condizioni osservate in Segnalazione (inclusa la grandine). */
@Composable
fun AnimatedObservedConditionIcon(
  condition: ObservedCondition,
  size: Dp,
  modifier: Modifier = Modifier,
  night: Boolean = false,
  animated: Boolean = LocalFluidMotionPolicy.current.allowDecorativeMotion,
  contentDescription: String? = null,
) {
  if (condition == ObservedCondition.HAIL) {
    val effectiveAnimated = animated && LocalFluidMotionPolicy.current.allowDecorativeMotion
    val phaseState = rememberIconPhase(effectiveAnimated)
    val semanticsModifier = if (contentDescription != null) {
      Modifier.semantics { this.contentDescription = contentDescription }
    } else {
      Modifier.clearAndSetSemantics { }
    }
    Spacer(
      modifier = modifier
        .size(size)
        .then(semanticsModifier)
        .drawWithCache {
          val scene = buildHailSceneCache(this.size)
          onDrawBehind {
            scene.draw(this, phaseState.value)
          }
        },
    )
    return
  }
  val mappedKind = when (condition) {
    ObservedCondition.CLEAR -> WeatherKind.CLEAR
    ObservedCondition.PARTLY_CLOUDY -> WeatherKind.PARTLY_CLOUDY
    ObservedCondition.CLOUDY -> WeatherKind.CLOUDY
    ObservedCondition.FOG -> WeatherKind.FOG
    ObservedCondition.DRIZZLE -> WeatherKind.DRIZZLE
    ObservedCondition.RAIN -> WeatherKind.RAIN
    ObservedCondition.HEAVY_RAIN -> WeatherKind.HEAVY_RAIN
    ObservedCondition.THUNDERSTORM -> WeatherKind.THUNDERSTORM
    ObservedCondition.SNOW -> WeatherKind.SNOW
    ObservedCondition.HAIL -> WeatherKind.SLEET
  }
  AnimatedWeatherIcon(
    kind = mappedKind,
    size = size,
    modifier = modifier,
    night = night,
    animated = animated,
    contentDescription = contentDescription,
  )
}

// --------------------------------------------------------------------------------------- palette

private val SunHighlight = Color(0xFFFFF6C8)
private val SunCore = Color(0xFFFFCA3A)
private val SunEdge = Color(0xFFF5941E)
private val SunHalo = Color(0xFFFFD15C)

private val MoonLight = Color(0xFFF6F8FF)
private val MoonMid = Color(0xFFCED9F5)
private val MoonEdge = Color(0xFF9FB4DF)
private val StarGold = Color(0xFFFFF4C4)

private val CloudBrightTop = Color(0xFFFFFFFF)
private val CloudBrightMid = Color(0xFFE4ECF7)
private val CloudBrightBottom = Color(0xFFBDCAD9)
private val CloudSnowBottom = Color(0xFFB5C7DE)

private val CloudMidTop = Color(0xFFE1E8F2)
private val CloudMidBottom = Color(0xFF96A6BC)

private val StormCloudTop = Color(0xFF8C9BB2)
private val StormCloudLitTop = Color(0xFFA7B3CC)
private val StormCloudBottom = Color(0xFF4F5D75)

private val RainDropLight = Color(0xFFB5E3FF)
private val RainDropMid = Color(0xFF5FAEF8)
private val RainDropDeep = Color(0xFF3A7CE0)
private val HailIce = Color(0xFFD9EEFF)
private val SnowCenter = Color(0xFFE3F2FF)

private val BoltBright = Color(0xFFFFF9D2)
private val BoltGold = Color(0xFFFFB929)
private val CloudShadow = Color.Black.copy(alpha = 0.14f)

private val StormRainIndices = intArrayOf(0, 1, 3)
private val TwilightRayCos = floatArrayOf(
  cos(-155f * PI.toFloat() / 180f),
  cos(-122f * PI.toFloat() / 180f),
  cos(-90f * PI.toFloat() / 180f),
  cos(-58f * PI.toFloat() / 180f),
  cos(-25f * PI.toFloat() / 180f),
)
private val TwilightRaySin = floatArrayOf(
  sin(-155f * PI.toFloat() / 180f),
  sin(-122f * PI.toFloat() / 180f),
  sin(-90f * PI.toFloat() / 180f),
  sin(-58f * PI.toFloat() / 180f),
  sin(-25f * PI.toFloat() / 180f),
)
private val SnowflakeCos = floatArrayOf(
  cos(0.0).toFloat(),
  cos(PI / 3.0).toFloat(),
  cos(2.0 * PI / 3.0).toFloat(),
)
private val SnowflakeSin = floatArrayOf(
  sin(0.0).toFloat(),
  sin(PI / 3.0).toFloat(),
  sin(2.0 * PI / 3.0).toFloat(),
)
private val SunRayCos8 = FloatArray(8) { i -> cos(i * 2.0 * PI / 8.0).toFloat() }
private val SunRaySin8 = FloatArray(8) { i -> sin(i * 2.0 * PI / 8.0).toFloat() }

// ------------------------------------------------------------------------------- cached primitives

private fun interface CachedIconScene {
  fun draw(scope: DrawScope, phase: Float)
}

private class CachedSun(val radius: Float) {
  val haloBaseRadius: Float = radius * 2.05f
  val haloBrush: Brush = Brush.radialGradient(
    colors = listOf(SunHalo.copy(alpha = 0.42f), SunCore.copy(alpha = 0.14f), Color.Transparent),
    center = Offset.Zero,
    radius = haloBaseRadius.coerceAtLeast(1f),
  )
  val rayStroke: Float = (radius * 0.24f).coerceAtLeast(1.4f)
  val rayInner: Float = radius * 1.28f
  val rayBrush: Brush = Brush.radialGradient(
    colors = listOf(SunCore, SunCore, SunEdge),
    center = Offset.Zero,
    radius = (radius * 1.72f).coerceAtLeast(1f),
  )
  val coreBrush: Brush = Brush.radialGradient(
    colors = listOf(SunHighlight, SunCore, SunEdge),
    center = Offset(-radius * 0.28f, -radius * 0.28f),
    radius = (radius * 1.35f).coerceAtLeast(1f),
  )

  fun draw(scope: DrawScope, center: Offset, phase: Float) {
    val wave = sin(phase * 2f * TWO_PI)
    val pulse = 1f + 0.07f * wave
    val outer = radius * (1.64f + 0.06f * wave)
    scope.translate(center.x, center.y) {
      scale(pulse, pulse, pivot = Offset.Zero) {
        drawCircle(brush = haloBrush, radius = haloBaseRadius, center = Offset.Zero)
      }
      rotate(degrees = phase * 360f, pivot = Offset.Zero) {
        for (i in 0 until 8) {
          val cx = SunRayCos8[i]
          val sy = SunRaySin8[i]
          drawLine(
            brush = rayBrush,
            start = Offset(cx * rayInner, sy * rayInner),
            end = Offset(cx * outer, sy * outer),
            strokeWidth = rayStroke,
            cap = StrokeCap.Round,
          )
        }
      }
      drawCircle(brush = coreBrush, radius = radius, center = Offset.Zero)
    }
  }
}

private class CachedMoon(val radius: Float) {
  val glowBaseRadius: Float = radius * 1.85f
  val glowBrush: Brush = Brush.radialGradient(
    colors = listOf(MoonMid.copy(alpha = 0.34f), Color.Transparent),
    center = Offset.Zero,
    radius = glowBaseRadius.coerceAtLeast(1f),
  )
  val crescentPath: Path = Path().apply {
    val topX = radius * 0.24f
    val topY = -radius * 0.94f
    val botX = radius * 0.56f
    val botY = radius * 0.82f
    moveTo(topX, topY)
    cubicTo(
      -radius * 1.05f,
      -radius * 0.82f,
      -radius * 1.02f,
      radius * 1.02f,
      botX,
      botY,
    )
    cubicTo(
      -radius * 0.24f,
      radius * 0.56f,
      -radius * 0.32f,
      -radius * 0.42f,
      topX,
      topY,
    )
    close()
  }
  val crescentBrush: Brush = Brush.linearGradient(
    colors = listOf(MoonLight, MoonMid, MoonEdge),
    start = Offset(-radius, -radius),
    end = Offset(radius * 0.6f, radius),
  )

  fun draw(scope: DrawScope, center: Offset, phase: Float) {
    val glowScale = 1f + 0.05f * sin(phase * TWO_PI)
    val swayDeg = sin(phase * TWO_PI) * 4f
    scope.translate(center.x, center.y) {
      scale(glowScale, glowScale, pivot = Offset.Zero) {
        drawCircle(brush = glowBrush, radius = glowBaseRadius, center = Offset.Zero)
      }
      rotate(degrees = -16f + swayDeg, pivot = Offset.Zero) {
        drawPath(path = crescentPath, brush = crescentBrush)
      }
    }
  }
}

private class CachedStar {
  val unitPath: Path = Path().apply {
    val inner = 0.28f
    moveTo(0f, -1f)
    lineTo(inner, -inner)
    lineTo(1f, 0f)
    lineTo(inner, inner)
    lineTo(0f, 1f)
    lineTo(-inner, inner)
    lineTo(-1f, 0f)
    lineTo(-inner, -inner)
    close()
  }

  fun draw(scope: DrawScope, center: Offset, radius: Float, phase: Float, offset: Float) {
    val wave = 0.5f + 0.5f * sin(((phase * 2f + offset) % 1f) * TWO_PI)
    val r = radius * (0.65f + 0.45f * wave)
    val alpha = 0.42f + 0.58f * wave
    scope.translate(center.x, center.y) {
      scale(r, r, pivot = Offset.Zero) {
        drawPath(path = unitPath, color = StarGold, alpha = alpha)
      }
    }
  }
}

private class CachedCloud(
  val width: Float,
  topColor: Color,
  bottomColor: Color,
) {
  val height: Float = width * 0.54f
  val baseHeight: Float = height * 0.50f
  val baseTop: Float = height * 0.02f
  val left: Float = -width * 0.50f
  val shadowTopLeft: Offset = Offset(left + width * 0.06f, baseTop + baseHeight * 0.52f)
  val shadowSize: Size = Size(width * 0.88f, baseHeight * 0.56f)
  val baseTopLeft: Offset = Offset(left, baseTop)
  val baseSize: Size = Size(width, baseHeight)
  val baseCorner: CornerRadius = CornerRadius(baseHeight * 0.5f)
  val leftLobe: Offset = Offset(-width * 0.24f, height * 0.02f)
  val crown: Offset = Offset(-width * 0.02f, -height * 0.14f)
  val rightLobe: Offset = Offset(width * 0.24f, height * 0.06f)
  val leftRadius: Float = width * 0.22f
  val crownRadius: Float = width * 0.29f
  val rightRadius: Float = width * 0.20f
  val highlightCenter: Offset = Offset(crown.x - width * 0.06f, crown.y - width * 0.10f)
  val highlightRadius: Float = width * 0.20f

  val cloudBrush: Brush = Brush.verticalGradient(
    colors = listOf(topColor, bottomColor),
    startY = -height * 0.55f,
    endY = (baseTop + baseHeight).coerceAtLeast(-height * 0.55f + 1f),
  )
  val specularBrush: Brush = Brush.radialGradient(
    colors = listOf(Color.White.copy(alpha = 0.36f), Color.Transparent),
    center = highlightCenter,
    radius = highlightRadius.coerceAtLeast(1f),
  )

  fun draw(scope: DrawScope, center: Offset) {
    scope.translate(center.x, center.y) {
      drawRoundRect(
        color = CloudShadow,
        topLeft = shadowTopLeft,
        size = shadowSize,
        cornerRadius = baseCorner,
      )
      drawCircle(brush = cloudBrush, radius = leftRadius, center = leftLobe)
      drawCircle(brush = cloudBrush, radius = crownRadius, center = crown)
      drawCircle(brush = cloudBrush, radius = rightRadius, center = rightLobe)
      drawRoundRect(
        brush = cloudBrush,
        topLeft = baseTopLeft,
        size = baseSize,
        cornerRadius = baseCorner,
      )
      drawCircle(brush = specularBrush, radius = highlightRadius, center = highlightCenter)
    }
  }
}

// ------------------------------------------------------------------------------- scene builders

private fun buildWeatherSceneCache(kind: WeatherKind?, night: Boolean, size: Size): CachedIconScene {
  val w = size.width
  val h = size.height
  val s = size.minDimension
  if (s <= 0f) return CachedIconScene { _, _ -> }

  return when (kind) {
    WeatherKind.CLEAR -> if (night) {
      val moon = CachedMoon(s * 0.30f)
      val star = CachedStar()
      val moonCenter = Offset(w * 0.47f, h * 0.52f)
      val s1 = Offset(w * 0.78f, h * 0.25f)
      val s2 = Offset(w * 0.84f, h * 0.50f)
      val s3 = Offset(w * 0.24f, h * 0.24f)
      val r1 = s * 0.085f
      val r2 = s * 0.055f
      val r3 = s * 0.050f
      CachedIconScene { scope, phase ->
        moon.draw(scope, moonCenter, phase)
        star.draw(scope, s1, r1, phase, 0.0f)
        star.draw(scope, s2, r2, phase, 0.37f)
        star.draw(scope, s3, r3, phase, 0.68f)
      }
    } else {
      val sun = CachedSun(s * 0.24f)
      val center = Offset(w * 0.5f, h * 0.5f)
      CachedIconScene { scope, phase -> sun.draw(scope, center, phase) }
    }

    WeatherKind.MOSTLY_CLEAR -> if (night) {
      val moon = CachedMoon(s * 0.22f)
      val star = CachedStar()
      val cloud = CachedCloud(s * 0.56f, CloudMidTop, CloudMidBottom)
      val moonCenter = Offset(w * 0.56f, h * 0.38f)
      val starCenter = Offset(w * 0.82f, h * 0.24f)
      val starRadius = s * 0.06f
      val cloudBaseX = w * 0.42f
      val cloudY = h * 0.68f
      val driftAmp = s * 0.032f
      CachedIconScene { scope, phase ->
        moon.draw(scope, moonCenter, phase)
        star.draw(scope, starCenter, starRadius, phase, 0.2f)
        cloud.draw(scope, Offset(cloudBaseX + sin(phase * TWO_PI) * driftAmp, cloudY))
      }
    } else {
      val sun = CachedSun(s * 0.21f)
      val cloud = CachedCloud(s * 0.56f, CloudBrightTop, CloudBrightBottom)
      val sunCenter = Offset(w * 0.56f, h * 0.42f)
      val cloudBaseX = w * 0.40f
      val cloudY = h * 0.68f
      val driftAmp = s * 0.032f
      CachedIconScene { scope, phase ->
        sun.draw(scope, sunCenter, phase)
        cloud.draw(scope, Offset(cloudBaseX + sin(phase * TWO_PI) * driftAmp, cloudY))
      }
    }

    WeatherKind.PARTLY_CLOUDY -> if (night) {
      val moon = CachedMoon(s * 0.20f)
      val star = CachedStar()
      val cloud = CachedCloud(s * 0.76f, CloudMidTop, CloudMidBottom)
      val moonCenter = Offset(w * 0.65f, h * 0.33f)
      val starCenter = Offset(w * 0.24f, h * 0.22f)
      val starRadius = s * 0.055f
      val cloudBaseX = w * 0.46f
      val cloudY = h * 0.64f
      val driftAmp = s * 0.038f
      CachedIconScene { scope, phase ->
        moon.draw(scope, moonCenter, phase)
        star.draw(scope, starCenter, starRadius, phase, 0.5f)
        cloud.draw(scope, Offset(cloudBaseX + sin(phase * TWO_PI) * driftAmp, cloudY))
      }
    } else {
      val sun = CachedSun(s * 0.19f)
      val cloud = CachedCloud(s * 0.76f, CloudBrightTop, CloudBrightBottom)
      val sunCenter = Offset(w * 0.64f, h * 0.34f)
      val cloudBaseX = w * 0.46f
      val cloudY = h * 0.63f
      val driftAmp = s * 0.038f
      CachedIconScene { scope, phase ->
        sun.draw(scope, sunCenter, phase)
        cloud.draw(scope, Offset(cloudBaseX + sin(phase * TWO_PI) * driftAmp, cloudY))
      }
    }

    WeatherKind.CLOUDY -> {
      val backCloud = CachedCloud(s * 0.62f, CloudMidTop.copy(alpha = 0.92f), CloudMidBottom.copy(alpha = 0.92f))
      val frontCloud = CachedCloud(s * 0.78f, CloudBrightTop, CloudBrightBottom)
      val backBaseX = w * 0.60f
      val backY = h * 0.43f
      val frontBaseX = w * 0.44f
      val frontY = h * 0.62f
      val backAmp = s * 0.035f
      val frontAmp = s * 0.042f
      CachedIconScene { scope, phase ->
        backCloud.draw(scope, Offset(backBaseX + sin(phase * TWO_PI + 1.2f) * backAmp, backY))
        frontCloud.draw(scope, Offset(frontBaseX + sin(phase * TWO_PI) * frontAmp, frontY))
      }
    }

    WeatherKind.FOG -> {
      val cloud = CachedCloud(s * 0.72f, CloudMidTop, CloudMidBottom)
      val stroke = (s * 0.068f).coerceAtLeast(1.5f)
      val halfSpans = FloatArray(3) { i -> s * (0.31f - i * 0.035f) }
      val ribbonYs = FloatArray(3) { i -> h * (0.65f + i * 0.115f) }
      val ribbonBrushes = Array(3) { i ->
        val hs = halfSpans[i].coerceAtLeast(1f)
        Brush.horizontalGradient(
          colors = listOf(
            WeatherColors.Fog.copy(alpha = 0.18f),
            CloudBrightMid,
            WeatherColors.Fog.copy(alpha = 0.18f),
          ),
          startX = -hs,
          endX = hs,
        )
      }
      val centerX = w * 0.50f
      val cloudY = h * 0.40f
      val cloudAmp = s * 0.025f
      val shiftAmp = s * 0.055f
      CachedIconScene { scope, phase ->
        cloud.draw(scope, Offset(centerX + sin(phase * TWO_PI) * cloudAmp, cloudY))
        for (i in 0 until 3) {
          val dir = if (i % 2 == 0) 1f else -1f
          val shift = sin(phase * TWO_PI + i * 1.4f) * shiftAmp * dir
          val hs = halfSpans[i]
          val alpha = 0.55f + 0.25f * (0.5f + 0.5f * sin(phase * TWO_PI + i * 1.8f))
          scope.translate(centerX + shift, ribbonYs[i]) {
            drawLine(
              brush = ribbonBrushes[i],
              start = Offset(-hs, 0f),
              end = Offset(hs, 0f),
              strokeWidth = stroke,
              cap = StrokeCap.Round,
              alpha = alpha,
            )
          }
        }
      }
    }

    WeatherKind.DRIZZLE -> buildRainSceneCache(size, drops = 3, heavy = false, drizzle = true)
    WeatherKind.RAIN -> buildRainSceneCache(size, drops = 4, heavy = false, drizzle = false)
    WeatherKind.HEAVY_RAIN -> buildRainSceneCache(size, drops = 5, heavy = true, drizzle = false)

    WeatherKind.SLEET -> {
      val cloud = CachedCloud(s * 0.78f, CloudMidTop, CloudMidBottom)
      val topY = h * 0.58f
      val travel = h * 0.32f
      val dropStroke = (s * 0.056f).coerceAtLeast(1.3f)
      val flakeRadius = s * 0.068f
      val swayAmp = s * 0.03f
      val bobAmp = s * 0.015f
      val cloudX = w * 0.50f
      val cloudY = h * 0.42f
      CachedIconScene { scope, phase ->
        for (i in 0 until 4) {
          val local = (phase * 3f + i * 0.25f) % 1f
          val x = w * (0.27f + i * 0.16f)
          val y = topY + local * travel
          val fade = rainFadeEnvelope(local)
          if (i % 2 == 0) {
            scope.drawLine(
              color = RainDropMid.copy(alpha = fade),
              start = Offset(x + s * 0.02f, y - s * 0.10f),
              end = Offset(x - s * 0.02f, y),
              strokeWidth = dropStroke,
              cap = StrokeCap.Round,
            )
          } else {
            val sway = sin((local + i * 0.3f) * TWO_PI) * swayAmp
            scope.drawSnowflake(
              center = Offset(x + sway, y),
              radius = flakeRadius,
              rotationDeg = local * 180f,
              alpha = fade,
            )
          }
        }
        cloud.draw(scope, Offset(cloudX, cloudY + sin(phase * TWO_PI) * bobAmp))
      }
    }

    WeatherKind.SNOW -> buildSnowSceneCache(size, flakes = 4, heavy = false)
    WeatherKind.HEAVY_SNOW -> buildSnowSceneCache(size, flakes = 6, heavy = true)

    WeatherKind.THUNDERSTORM -> {
      val cloudNormal = CachedCloud(s * 0.80f, StormCloudTop, StormCloudBottom)
      val cloudLit = CachedCloud(s * 0.80f, StormCloudLitTop, StormCloudBottom)
      val radianceCenter = Offset(w * 0.52f, h * 0.54f)
      val radianceRadius = s * 0.42f
      val radianceBrush = Brush.radialGradient(
        colors = listOf(
          BoltGold.copy(alpha = 0.48f),
          WeatherColors.Storm.copy(alpha = 0.24f),
          Color.Transparent,
        ),
        center = radianceCenter,
        radius = radianceRadius.coerceAtLeast(1f),
      )
      val boltPath = Path().apply {
        moveTo(w * 0.55f, h * 0.47f)
        lineTo(w * 0.43f, h * 0.69f)
        lineTo(w * 0.53f, h * 0.69f)
        lineTo(w * 0.45f, h * 0.92f)
        lineTo(w * 0.64f, h * 0.63f)
        lineTo(w * 0.54f, h * 0.63f)
        close()
      }
      val boltBrush = Brush.verticalGradient(
        colors = listOf(BoltBright, BoltGold),
        startY = h * 0.47f,
        endY = (h * 0.92f).coerceAtLeast(h * 0.47f + 1f),
      )
      val cloudCenter = Offset(w * 0.50f, h * 0.40f)
      val topY = h * 0.58f
      val travel = h * 0.32f
      val stroke = (s * 0.052f).coerceAtLeast(1.2f)
      val dropDy = s * 0.11f
      val dropDx = s * 0.025f
      val slantAmp = s * 0.04f
      CachedIconScene { scope, phase ->
        val flash = lightningIntensity(phase)
        for (idx in StormRainIndices.indices) {
          val i = StormRainIndices[idx]
          val local = (phase * 5f + i * 0.27f) % 1f
          val x = w * (0.26f + i * 0.16f) - local * slantAmp
          val y = topY + local * travel
          val fade = rainFadeEnvelope(local) * 0.85f
          scope.drawLine(
            color = RainDropMid.copy(alpha = fade),
            start = Offset(x, y - dropDy),
            end = Offset(x - dropDx, y),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
          )
        }
        if (flash > 0.05f) {
          scope.drawCircle(
            brush = radianceBrush,
            radius = radianceRadius,
            center = radianceCenter,
            alpha = flash,
          )
        }
        (if (flash > 0.3f) cloudLit else cloudNormal).draw(scope, cloudCenter)
        scope.drawPath(path = boltPath, brush = boltBrush, alpha = 0.68f + 0.32f * flash)
      }
    }

    WeatherKind.UNKNOWN, null -> {
      val cloud = CachedCloud(s * 0.70f, CloudMidTop.copy(alpha = 0.82f), CloudMidBottom.copy(alpha = 0.72f))
      val centerX = w * 0.50f
      val baseY = h * 0.54f
      val bobAmp = s * 0.025f
      CachedIconScene { scope, phase ->
        cloud.draw(scope, Offset(centerX, baseY + sin(phase * TWO_PI) * bobAmp))
      }
    }
  }
}

private fun buildRainSceneCache(size: Size, drops: Int, heavy: Boolean, drizzle: Boolean): CachedIconScene {
  val w = size.width
  val h = size.height
  val s = size.minDimension
  val speed = if (heavy) 5f else if (drizzle) 3f else 4f
  val topY = h * 0.57f
  val travel = h * 0.34f
  val dropLen = s * (if (heavy) 0.17f else if (drizzle) 0.09f else 0.13f)
  val dropStroke = (s * (if (heavy) 0.068f else if (drizzle) 0.050f else 0.060f)).coerceAtLeast(1.4f)
  val slant = s * (if (heavy) 0.065f else 0.045f)
  val dropEndX = -slant * 0.35f
  val colorTop = if (heavy) RainDropMid else RainDropLight
  val colorBot = if (heavy) RainDropDeep else RainDropMid
  val dropBrush = Brush.linearGradient(
    colors = listOf(colorTop.copy(alpha = 0.9f), colorBot),
    start = Offset(0f, -dropLen),
    end = Offset(dropEndX, 0f),
  )
  val dropStart = Offset(0f, -dropLen)
  val dropEnd = Offset(dropEndX, 0f)
  val xBases = FloatArray(drops) { i -> w * (0.28f + (0.48f * i / (drops - 1).coerceAtLeast(1))) }
  val cloud = CachedCloud(
    width = s * 0.78f,
    topColor = if (heavy) StormCloudTop else CloudMidTop,
    bottomColor = if (heavy) StormCloudBottom else CloudMidBottom,
  )
  val cloudX = w * 0.50f
  val cloudY = h * 0.42f
  val bobAmp = s * 0.018f
  return CachedIconScene { scope, phase ->
    for (i in 0 until drops) {
      val local = (phase * speed + i.toFloat() / drops) % 1f
      val x = xBases[i] - local * slant
      val y = topY + local * travel
      val fade = rainFadeEnvelope(local)
      scope.translate(x, y) {
        drawLine(
          brush = dropBrush,
          start = dropStart,
          end = dropEnd,
          strokeWidth = dropStroke,
          cap = StrokeCap.Round,
          alpha = fade,
        )
      }
    }
    cloud.draw(scope, Offset(cloudX, cloudY + sin(phase * TWO_PI) * bobAmp))
  }
}

private fun buildSnowSceneCache(size: Size, flakes: Int, heavy: Boolean): CachedIconScene {
  val w = size.width
  val h = size.height
  val s = size.minDimension
  val topY = h * 0.57f
  val travel = h * 0.34f
  val speed = if (heavy) 2f else 1f
  val flakeRadius = s * (if (heavy) 0.068f else 0.075f)
  val swayAmp = s * 0.048f
  val xBases = FloatArray(flakes) { i -> w * (0.25f + 0.52f * i / (flakes - 1).coerceAtLeast(1)) }
  val cloud = CachedCloud(s * 0.78f, CloudBrightTop, CloudSnowBottom)
  val cloudX = w * 0.50f
  val cloudY = h * 0.41f
  val driftAmp = s * 0.022f
  return CachedIconScene { scope, phase ->
    for (i in 0 until flakes) {
      val local = (phase * speed + i.toFloat() / flakes) % 1f
      val sway = sin((local * 2f + i * 0.7f) * PI.toFloat()) * swayAmp
      val y = topY + local * travel
      val fade = rainFadeEnvelope(local)
      scope.drawSnowflake(
        center = Offset(xBases[i] + sway, y),
        radius = flakeRadius,
        rotationDeg = local * 120f + i * 35f,
        alpha = fade,
      )
    }
    cloud.draw(scope, Offset(cloudX + sin(phase * TWO_PI) * driftAmp, cloudY))
  }
}

private fun buildHailSceneCache(size: Size): CachedIconScene {
  val w = size.width
  val h = size.height
  val s = size.minDimension
  if (s <= 0f) return CachedIconScene { _, _ -> }
  val topY = h * 0.57f
  val travel = h * 0.33f
  val r = s * 0.056f
  val diamondPath = Path().apply {
    moveTo(0f, -r)
    lineTo(r * 0.85f, 0f)
    lineTo(0f, r)
    lineTo(-r * 0.85f, 0f)
    close()
  }
  val highlightOffset = Offset(-r * 0.15f, -r * 0.2f)
  val highlightRadius = r * 0.34f
  val slantAmp = s * 0.04f
  val cloud = CachedCloud(s * 0.78f, StormCloudTop, StormCloudBottom)
  val cloudCenter = Offset(w * 0.50f, h * 0.41f)
  return CachedIconScene { scope, phase ->
    for (i in 0 until 4) {
      val local = (phase * 4f + i * 0.24f) % 1f
      val x = w * (0.28f + i * 0.15f) - local * slantAmp
      val y = topY + local * travel
      val fade = rainFadeEnvelope(local)
      scope.translate(x, y) {
        drawPath(diamondPath, color = HailIce, alpha = fade)
        drawCircle(Color.White, radius = highlightRadius, center = highlightOffset, alpha = fade * 0.9f)
      }
    }
    cloud.draw(scope, cloudCenter)
  }
}

private fun buildTwilightSceneCache(size: Size): CachedIconScene {
  val w = size.width
  val h = size.height
  val s = size.minDimension
  if (s <= 0f) return CachedIconScene { _, _ -> }
  val horizonY = h * 0.68f
  val centerX = w * 0.50f
  val sunRadius = s * 0.22f
  val glowRadius = s * 0.44f
  val liftAmp = s * 0.025f
  val sunBaseY = horizonY - s * 0.04f
  val rayStroke = (s * 0.055f).coerceAtLeast(1.3f)
  val rayInner = sunRadius * 1.28f
  val rayOuter = sunRadius * 1.66f
  val rayColor = SunCore.copy(alpha = 0.88f)
  val glowBrush = Brush.radialGradient(
    colors = listOf(WeatherColors.Twilight.copy(alpha = 0.48f), Color.Transparent),
    center = Offset.Zero,
    radius = glowRadius.coerceAtLeast(1f),
  )
  val domePath = Path().apply {
    moveTo(centerX - sunRadius, horizonY)
    cubicTo(
      centerX - sunRadius,
      horizonY - sunRadius * 1.28f,
      centerX + sunRadius,
      horizonY - sunRadius * 1.28f,
      centerX + sunRadius,
      horizonY,
    )
    close()
  }
  val domeBrush = Brush.verticalGradient(
    colors = listOf(SunHighlight, SunCore, WeatherColors.Twilight),
    startY = horizonY - sunRadius,
    endY = horizonY.coerceAtLeast(horizonY - sunRadius + 1f),
  )
  val horizonBrush = Brush.horizontalGradient(
    colors = listOf(
      Color.Transparent,
      WeatherColors.Twilight.copy(alpha = 0.92f),
      SunHighlight.copy(alpha = 0.95f),
      WeatherColors.Twilight.copy(alpha = 0.92f),
      Color.Transparent,
    ),
    startX = w * 0.12f,
    endX = (w * 0.88f).coerceAtLeast(w * 0.12f + 1f),
  )
  val horizonStart = Offset(w * 0.12f, horizonY)
  val horizonEnd = Offset(w * 0.88f, horizonY)
  val horizonStroke = (s * 0.055f).coerceAtLeast(1.5f)
  val reflectionStart = Offset(w * 0.28f, horizonY + s * 0.11f)
  val reflectionEnd = Offset(w * 0.72f, horizonY + s * 0.11f)
  val reflectionStroke = (s * 0.042f).coerceAtLeast(1.2f)
  val reflectionColor = WeatherColors.Twilight.copy(alpha = 0.45f)

  return CachedIconScene { scope, phase ->
    val sunY = sunBaseY + sin(phase * TWO_PI) * liftAmp
    scope.translate(centerX, sunY) {
      drawCircle(brush = glowBrush, radius = glowRadius, center = Offset.Zero)
      for (i in TwilightRayCos.indices) {
        val cx = TwilightRayCos[i]
        val sy = TwilightRaySin[i]
        drawLine(
          color = rayColor,
          start = Offset(cx * rayInner, sy * rayInner),
          end = Offset(cx * rayOuter, sy * rayOuter),
          strokeWidth = rayStroke,
          cap = StrokeCap.Round,
        )
      }
    }
    scope.drawPath(path = domePath, brush = domeBrush)
    scope.drawLine(
      brush = horizonBrush,
      start = horizonStart,
      end = horizonEnd,
      strokeWidth = horizonStroke,
      cap = StrokeCap.Round,
    )
    scope.drawLine(
      color = reflectionColor,
      start = reflectionStart,
      end = reflectionEnd,
      strokeWidth = reflectionStroke,
      cap = StrokeCap.Round,
    )
  }
}

private fun DrawScope.drawSnowflake(center: Offset, radius: Float, rotationDeg: Float, alpha: Float) {
  val stroke = (radius * 0.34f).coerceAtLeast(1.1f)
  val color = Color.White.copy(alpha = alpha)
  rotate(degrees = rotationDeg, pivot = center) {
    for (i in 0 until 3) {
      val dx = SnowflakeCos[i] * radius
      val dy = SnowflakeSin[i] * radius
      drawLine(
        color = color,
        start = Offset(center.x - dx, center.y - dy),
        end = Offset(center.x + dx, center.y + dy),
        strokeWidth = stroke,
        cap = StrokeCap.Round,
      )
    }
  }
  drawCircle(color = SnowCenter.copy(alpha = alpha * 0.9f), radius = stroke * 0.72f, center = center)
}

/** Envelope morbida per gocce e fiocchi: compaiono sotto la nuvola e svaniscono in fondo. */
internal fun rainFadeEnvelope(localPhase: Float): Float {
  val p = localPhase.coerceIn(0f, 1f)
  return when {
    p < 0.18f -> p / 0.18f
    p > 0.78f -> (1f - p) / 0.22f
    else -> 1f
  }
}

/** Doppio lampo realistico dentro il ciclo 0..1 del temporale. */
internal fun lightningIntensity(phase: Float): Float {
  val p = ((phase % 1f) + 1f) % 1f
  val first = pulse(p, start = 0.14f, peak = 0.18f, end = 0.26f)
  val second = pulse(p, start = 0.28f, peak = 0.31f, end = 0.37f) * 0.85f
  val third = pulse(p, start = 0.66f, peak = 0.69f, end = 0.75f) * 0.70f
  return maxOf(first, second, third)
}

private fun pulse(p: Float, start: Float, peak: Float, end: Float): Float = when {
  p <= start || p >= end -> 0f
  p < peak -> (p - start) / (peak - start)
  else -> (end - p) / (end - peak)
}
