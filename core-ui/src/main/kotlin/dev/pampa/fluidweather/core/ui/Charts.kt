package dev.pampa.fluidweather.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * I grafici della griglia: Canvas puro, niente librerie. Curve morbide alla Catmull-Rom (una
 * temperatura non e' una spezzata), barre per le probabilita', range per il giornaliero, arco
 * per il sole, disco col terminatore per la luna.
 */
object Charts {

  /** Timestamp axis with explicit breaks. No interpolation across missing acquisition periods. */
  @Composable
  fun TimeLine(values: List<Double>, timestamps: List<Long>, maxGapMillis: Long,
    modifier: Modifier = Modifier, color: Color) {
    val segments = timedLineGeometry(timestamps, maxGapMillis)
    Canvas(modifier) {
      if (timestamps.size != values.size || segments.isEmpty() || values.any { !it.isFinite() }) return@Canvas
      val min = values.min()
      val span = (values.max() - min).takeIf { it > 1e-9 } ?: 1.0
      fun point(sample: Pair<Int, Float>) = Offset(sample.second * size.width,
        size.height * (0.08f + (1f - ((values[sample.first] - min) / span).toFloat()) * 0.84f))
      segments.forEach { segment ->
        val first = point(segment.first())
        if (segment.size == 1) {
          drawCircle(color, 2.dp.toPx(), first)
        } else {
          val path = Path().apply {
            moveTo(first.x, first.y)
            segment.drop(1).forEach { val p = point(it); lineTo(p.x, p.y) }
          }
          val last = point(segment.last())
          val area = Path().apply {
            addPath(path); lineTo(last.x, size.height); lineTo(first.x, size.height); close()
          }
          drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = .25f), color.copy(alpha = 0f))))
          drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
      }
    }
  }

  /**
   * Tangenti cubiche monotone di Fritsch-Carlson (1980): la curva passa esattamente per ogni punto
   * senza mai creare gobbe o rimbalzi oltre gli estremi locali (a differenza di Catmull-Rom su
   * pianerottoli o gradini termici).
   */
  internal fun monotoneCubicTangents(xs: FloatArray, ys: FloatArray): FloatArray {
    val n = xs.size
    if (n < 2) return FloatArray(n)
    val deltas = FloatArray(n - 1) { i ->
      val dx = xs[i + 1] - xs[i]
      if (abs(dx) < 1e-6f) 0f else (ys[i + 1] - ys[i]) / dx
    }
    val tangents = FloatArray(n)
    tangents[0] = deltas[0]
    tangents[n - 1] = deltas[n - 2]
    for (i in 1 until n - 1) {
      val d0 = deltas[i - 1]
      val d1 = deltas[i]
      tangents[i] = if (d0 == 0f || d1 == 0f || (d0 > 0f) != (d1 > 0f)) 0f else (d0 + d1) * 0.5f
    }
    for (i in 0 until n - 1) {
      val d = deltas[i]
      if (abs(d) < 1e-6f) {
        tangents[i] = 0f
        tangents[i + 1] = 0f
      } else {
        val alpha = tangents[i] / d
        val beta = tangents[i + 1] / d
        val norm = hypot(alpha, beta)
        if (norm > 3f) {
          val tau = 3f / norm
          tangents[i] = tau * alpha * d
          tangents[i + 1] = tau * beta * d
        }
      }
    }
    return tangents
  }

  /**
   * La curva morbida monotona (Fritsch-Carlson) con riempimento sfumato sotto, spessore in `dp`
   * e geometria memorizzata in `drawWithCache` cosi' lo scorrimento non rialloca mai i tracciati.
   */
  @Composable
  fun SmoothLine(
    values: List<Double>,
    modifier: Modifier = Modifier,
    color: Color,
    fill: Boolean = true,
    strokeWidth: Dp = 2.dp,
    /**
     * Margine verticale esatto, in px, sopra e sotto la curva. Null = respiro proporzionale
     * (8% per lato). Il valore esatto serve a chi allinea altro alla curva — i gradi che la
     * cavalcano nella striscia oraria — e deve sapere dove passa davvero.
     */
    insetPx: Float? = null,
    /** Un punto evidenziato sulla curva (oggi nell'anno, adesso nel giorno). */
    markerIndex: Int? = null,
  ) {
    Spacer(
      modifier.drawWithCache {
        if (values.size < 2 || values.any { !it.isFinite() } || size.width <= 0f || size.height <= 0f) {
          return@drawWithCache onDrawBehind {}
        }
        val min = values.min()
        val max = values.max()
        val span = (max - min).takeIf { it > 1e-9 } ?: 1.0
        val stepX = size.width / (values.size - 1)
        val topPad = insetPx ?: size.height * 0.08f
        val chartHeight = (if (insetPx != null) size.height - 2f * insetPx else size.height * 0.84f).coerceAtLeast(1f)
        val xs = FloatArray(values.size) { it * stepX }
        val ys = FloatArray(values.size) { index ->
          val normalized = ((values[index] - min) / span).toFloat()
          topPad + (1f - normalized) * chartHeight
        }
        val tangents = monotoneCubicTangents(xs, ys)

        val path = Path().apply {
          moveTo(xs[0], ys[0])
          for (i in 0 until values.size - 1) {
            val dx = xs[i + 1] - xs[i]
            val c1x = xs[i] + dx / 3f
            val c1y = ys[i] + tangents[i] * dx / 3f
            val c2x = xs[i + 1] - dx / 3f
            val c2y = ys[i + 1] - tangents[i + 1] * dx / 3f
            cubicTo(c1x, c1y, c2x, c2y, xs[i + 1], ys[i + 1])
          }
        }
        val fillPath = if (fill) {
          Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
          }
        } else {
          null
        }
        val fillBrush = if (fill) {
          Brush.verticalGradient(
            colors = listOf(color.copy(alpha = 0.36f), color.copy(alpha = 0.08f), color.copy(alpha = 0f)),
          )
        } else {
          null
        }
        val glowStroke = Stroke(width = strokeWidth.toPx() * 2.5f, cap = StrokeCap.Round)
        val stroke = Stroke(width = strokeWidth.toPx(), cap = StrokeCap.Round)
        val markerCenter = markerIndex?.takeIf { it in values.indices }?.let { Offset(xs[it], ys[it]) }
        val haloRadius = 7.dp.toPx()
        val outerRadius = 4.dp.toPx()
        val innerRadius = 2.dp.toPx()

        onDrawBehind {
          if (fillPath != null && fillBrush != null) {
            drawPath(fillPath, brush = fillBrush)
          }
          drawPath(path, color = color.copy(alpha = 0.24f), style = glowStroke)
          drawPath(path, color = color, style = stroke)
          if (markerCenter != null) {
            drawCircle(color = color.copy(alpha = 0.28f), radius = haloRadius, center = markerCenter)
            drawCircle(color = color, radius = outerRadius, center = markerCenter)
            drawCircle(color = Color.White, radius = innerRadius, center = markerCenter)
          }
        }
      },
    )
  }

  /** Barre di probabilita' [0..100]: piene quanto serve, mai invisibili quando non e' zero. */
  @Composable
  fun ProbabilityBars(
    percentages: List<Double>,
    modifier: Modifier = Modifier,
    color: Color,
  ) {
    Canvas(modifier) {
      if (percentages.isEmpty()) return@Canvas
      val gap = 6f
      val barWidth = (size.width - gap * (percentages.size - 1)) / percentages.size
      percentages.forEachIndexed { index, percent ->
        val fraction = (percent / 100.0).toFloat().coerceIn(0f, 1f)
        val height = if (percent > 0) (size.height * fraction).coerceAtLeast(4f) else 3f
        val alpha = if (percent > 0) 1f else 0.25f
        drawRoundRect(
          color = color.copy(alpha = alpha),
          topLeft = Offset(index * (barWidth + gap), size.height - height),
          size = androidx.compose.ui.geometry.Size(barWidth, height),
          cornerRadius = androidx.compose.ui.geometry.CornerRadius(barWidth / 3f),
        )
      }
    }
  }

  /**
   * La barra dei range del giornaliero: il segmento del giorno dentro l'intervallo del periodo,
   * col pallino di "adesso" quando e' il giorno di oggi.
   */
  @Composable
  fun RangeBar(
    periodMin: Double,
    periodMax: Double,
    dayMin: Double,
    dayMax: Double,
    nowValue: Double?,
    modifier: Modifier = Modifier,
    trackColor: Color,
    barBrushColors: List<Color>,
  ) {
    Canvas(modifier) {
      val span = (periodMax - periodMin).takeIf { it > 1e-9 } ?: 1.0
      val radius = size.height / 2f
      fun xOf(value: Double): Float =
        (((value - periodMin) / span).toFloat().coerceIn(0f, 1f)) * (size.width - size.height) + radius

      drawLine(
        color = trackColor,
        start = Offset(radius, size.height / 2),
        end = Offset(size.width - radius, size.height / 2),
        strokeWidth = size.height,
        cap = StrokeCap.Round,
      )
      drawLine(
        brush = Brush.horizontalGradient(barBrushColors, startX = xOf(dayMin), endX = xOf(dayMax)),
        start = Offset(xOf(dayMin), size.height / 2),
        end = Offset(xOf(dayMax), size.height / 2),
        strokeWidth = size.height,
        cap = StrokeCap.Round,
      )
      if (nowValue != null) {
        val center = Offset(xOf(nowValue), size.height / 2)
        drawCircle(
          color = Color.Black.copy(alpha = 0.35f),
          radius = radius * 1.15f,
          center = center,
        )
        drawCircle(
          color = Color.White,
          radius = radius * 0.80f,
          center = center,
        )
      }
    }
  }

  /** L'arco del sole: la giornata come semicerchio luminoso, con arco percorso dorato e sole vivo. */
  @Composable
  fun SunArc(
    dayProgress: Float?,
    modifier: Modifier = Modifier,
    arcColor: Color,
    sunColor: Color,
  ) {
    Canvas(modifier) {
      val strokePx = 2.5.dp.toPx()
      val glowRadius = 22.dp.toPx()
      val inset = 12.dp.toPx()
      val baseline = size.height - 6.dp.toPx()
      val radius = minOf(size.width / 2f - inset, baseline - inset)
      if (radius <= 0f) return@Canvas
      val center = Offset(size.width / 2f, baseline)

      // Orizzonte delicato con sfumatura laterale
      drawLine(
        brush = Brush.horizontalGradient(
          colors = listOf(
            Color.Transparent,
            arcColor.copy(alpha = 0.24f),
            arcColor.copy(alpha = 0.24f),
            Color.Transparent,
          ),
        ),
        start = Offset(0f, baseline),
        end = Offset(size.width, baseline),
        strokeWidth = 1.25.dp.toPx(),
      )

      // Arco completo (parte futura tratteggiata/delicata)
      val fullPath = Path()
      var degrees = 180f
      while (degrees <= 360f) {
        val rad = degrees * PI.toFloat() / 180f
        val pt = Offset(center.x + radius * cos(rad), center.y + radius * sin(rad))
        if (degrees == 180f) fullPath.moveTo(pt.x, pt.y) else fullPath.lineTo(pt.x, pt.y)
        degrees += 3f
      }
      drawPath(
        path = fullPath,
        color = arcColor.copy(alpha = 0.26f),
        style = Stroke(
          width = strokePx,
          cap = StrokeCap.Round,
          pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
        ),
      )

      // Segni luminosi di alba e tramonto sull'orizzonte
      drawCircle(color = WeatherColors.Twilight.copy(alpha = 0.72f), radius = 2.8.dp.toPx(), center = Offset(center.x - radius, baseline))
      drawCircle(color = WeatherColors.Twilight.copy(alpha = 0.72f), radius = 2.8.dp.toPx(), center = Offset(center.x + radius, baseline))

      if (dayProgress != null) {
        val clamped = dayProgress.coerceIn(0f, 1f)
        val endDeg = 180f + 180f * clamped
        val elapsedPath = Path()
        val fillPath = Path()
        var d = 180f
        while (d <= endDeg) {
          val rad = d * PI.toFloat() / 180f
          val pt = Offset(center.x + radius * cos(rad), center.y + radius * sin(rad))
          if (d == 180f) {
            elapsedPath.moveTo(pt.x, pt.y)
            fillPath.moveTo(pt.x, baseline)
            fillPath.lineTo(pt.x, pt.y)
          } else {
            elapsedPath.lineTo(pt.x, pt.y)
            fillPath.lineTo(pt.x, pt.y)
          }
          d += 3f
        }
        val sunRad = endDeg * PI.toFloat() / 180f
        val sun = Offset(center.x + radius * cos(sunRad), center.y + radius * sin(sunRad))
        elapsedPath.lineTo(sun.x, sun.y)
        fillPath.lineTo(sun.x, sun.y)
        fillPath.lineTo(sun.x, baseline)
        fillPath.close()

        // Luce dorata diffusa sotto la parte di giornata gia' percorsa
        drawPath(
          path = fillPath,
          brush = Brush.verticalGradient(
            colors = listOf(sunColor.copy(alpha = 0.24f), WeatherColors.Twilight.copy(alpha = 0.03f)),
            startY = baseline - radius,
            endY = baseline,
          ),
        )
        drawPath(
          path = elapsedPath,
          brush = Brush.horizontalGradient(
            colors = listOf(WeatherColors.Twilight, sunColor),
            startX = center.x - radius,
            endX = center.x + radius,
          ),
          style = Stroke(width = strokePx * 1.15f, cap = StrokeCap.Round),
        )

        // Corona + disco solare luminoso
        drawCircle(
          brush = Brush.radialGradient(
            listOf(sunColor.copy(alpha = 0.55f), sunColor.copy(alpha = 0.12f), Color.Transparent),
            center = sun,
            radius = glowRadius,
          ),
          radius = glowRadius,
          center = sun,
        )
        drawCircle(color = sunColor, radius = 5.5.dp.toPx(), center = sun)
        drawCircle(color = Color(0xFFFFF8D6), radius = 3.dp.toPx(), center = sun)
      }
    }
  }

  /**
   * Quadrante barometrico compatto (970..1040 hPa): arco a gradiente atmosferico con tacche
   * essenziali e cursore luminoso della pressione corrente.
   */
  @Composable
  fun PressureGauge(
    pressureHpa: Double,
    modifier: Modifier = Modifier,
    minHpa: Double = 975.0,
    maxHpa: Double = 1045.0,
    accentColor: Color = WeatherColors.RainLight,
  ) {
    Canvas(modifier) {
      val span = maxHpa - minHpa
      val strokePx = 4.dp.toPx()
      val pad = 8.dp.toPx()
      val radius = minOf(size.width / 2f - pad, size.height - pad * 1.3f)
      if (radius <= 0f) return@Canvas
      val center = Offset(size.width / 2f, size.height - pad * 0.65f)

      // Arco di fondo con tacche sottili
      val trackPath = Path()
      var deg = 180f
      while (deg <= 360f) {
        val rad = deg * PI.toFloat() / 180f
        val p = Offset(center.x + radius * cos(rad), center.y + radius * sin(rad))
        if (deg == 180f) trackPath.moveTo(p.x, p.y) else trackPath.lineTo(p.x, p.y)
        deg += 4f
      }
      drawPath(
        path = trackPath,
        brush = Brush.horizontalGradient(
          colors = listOf(
            WeatherColors.Rain.copy(alpha = 0.42f),
            WeatherColors.Positive.copy(alpha = 0.42f),
            WeatherColors.Twilight.copy(alpha = 0.48f),
          ),
          startX = center.x - radius,
          endX = center.x + radius,
        ),
        style = Stroke(width = strokePx, cap = StrokeCap.Round),
      )

      // 7 tacche di riferimento lungo il quadrante (incluso il centro 1010/1013 hPa)
      for (i in 0..6) {
        val tickDeg = 180f + i * 30f
        val rad = tickDeg * PI.toFloat() / 180f
        val innerR = radius - strokePx * 1.45f
        val outerR = radius - strokePx * 0.65f
        drawLine(
          color = Color.White.copy(alpha = if (i == 3) 0.55f else 0.25f),
          start = Offset(center.x + innerR * cos(rad), center.y + innerR * sin(rad)),
          end = Offset(center.x + outerR * cos(rad), center.y + outerR * sin(rad)),
          strokeWidth = (if (i == 3) 1.6.dp else 1.dp).toPx(),
          cap = StrokeCap.Round,
        )
      }

      // Cursore luminoso sulla pressione attuale (solo se finita e intervallo valido)
      if (!pressureHpa.isFinite() || !span.isFinite() || span <= 0.0) return@Canvas
      val fraction = ((pressureHpa - minHpa) / span).toFloat().coerceIn(0f, 1f)
      val markerRad = (180f + 180f * fraction) * PI.toFloat() / 180f
      val marker = Offset(center.x + radius * cos(markerRad), center.y + radius * sin(markerRad))
      drawCircle(
        brush = Brush.radialGradient(
          colors = listOf(accentColor.copy(alpha = 0.55f), Color.Transparent),
          center = marker,
          radius = 10.dp.toPx(),
        ),
        radius = 10.dp.toPx(),
        center = marker,
      )
      drawCircle(color = accentColor, radius = 4.2.dp.toPx(), center = marker)
      drawCircle(color = Color.White, radius = 2.1.dp.toPx(), center = marker)
    }
  }

  /**
   * La luna della pagina: la stessa fotografia e la stessa ombra di fase del cielo, cosi' le due
   * lune sono la stessa, con un delicato alone lunare intorno al disco.
   *
   * [moonColor] resta per compatibilita' con chi lo passa: la fotografia ha i suoi colori.
   */
  @Composable
  fun MoonDisc(
    illuminatedFraction: Double,
    waxing: Boolean,
    modifier: Modifier = Modifier,
    moonColor: Color = Color(0xFFE8E4D8),
    shadowColor: Color = Color(0xFF11141C),
  ) {
    val moon = ImageBitmap.imageResource(R.drawable.moon_nearside)
    Canvas(modifier) {
      val radius = minOf(size.width, size.height) / 2f * 0.90f
      val center = Offset(size.width / 2f, size.height / 2f)
      val illum = illuminatedFraction.coerceIn(0.0, 1.0).toFloat()
      if (illum > 0.04f) {
        drawCircle(
          brush = Brush.radialGradient(
            colors = listOf(
              WeatherColors.Moon.copy(alpha = 0.22f * illum),
              Color.Transparent,
            ),
            center = center,
            radius = radius * 1.24f,
          ),
          radius = radius * 1.24f,
          center = center,
        )
      }
      MoonPainter.disc(
        scope = this,
        image = moon,
        center = center,
        radius = radius,
        illuminated = illum,
        waxing = waxing,
        shadow = shadowColor,
      )
      // Un filo di bordo per staccare dal cielo della tessera.
      drawCircle(
        color = Color.White.copy(alpha = 0.16f),
        radius = radius,
        center = center,
        style = Stroke(width = 1.5.dp.toPx()),
      )
    }
  }
}
