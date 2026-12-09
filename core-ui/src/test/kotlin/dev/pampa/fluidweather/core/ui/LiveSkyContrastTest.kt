package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-2 · Il contrasto del testo della testata (bianco) sopra il cielo vivo, misurato come WCAG 2.x: il rapporto
 * fra la luminanza relativa del bianco e quella del composito vero sotto il testo.
 *
 * Il composito si rifa' qui, passo per passo, con la stessa aritmetica dei due disegni (i commenti dicono quale riga):
 * il gradiente di [SkyPalette], il bagliore dell'astro di [CelestialPainter] (lo stesso strato nei due casi), poi le
 * nuvole e la foschia. Per ogni caso e ogni altezza del testo si prende il punto **peggiore**: la nuvola piu' chiara che
 * il disegno puo' fare, a ogni opacita' fra il bordo e il cuore, con la foschia al massimo delle sue bande.
 *
 * La regola: il cielo vivo non scende mai sotto il Canvas di prima, in nessun caso e a nessuna altezza; e dove il Canvas
 * stava sopra 3:1 resta sopra 3:1. Le gocce e i fiocchi non entrano nel campo: sono punti che passano, e nei due disegni
 * hanno la stessa opacita' massima (fiocchi 0,9 bianchi; gocce 0,46 nello shader, fino a 0,67 nel Canvas).
 */
class LiveSkyContrastTest {

  private data class Rgb(val r: Double, val g: Double, val b: Double)

  private data class Case(val name: String, val state: SkyState, val body: CelestialBody?)

  /** Le righe del testo della testata, in frazioni dell'altezza: dal nome del luogo all'eta' dei dati. */
  private val textHeights = listOf(0.06f, 0.12f, 0.18f, 0.24f, 0.30f, 0.34f)

  private val sun = { altitude: Double -> CelestialBody(CelestialBody.Kind.SUN, 0.5f, 0.22f, 1f, true, altitude) }

  private val cases = listOf(
    Case("giorno", state(WeatherKind.PARTLY_CLOUDY, 45.0, altitude = 40.0), sun(40.0)),
    Case("coperto", state(WeatherKind.CLOUDY, 95.0, altitude = 30.0), sun(30.0)),
    Case("ora d'oro", state(WeatherKind.PARTLY_CLOUDY, 40.0, altitude = 5.0), sun(5.0)),
    Case("tramonto", state(WeatherKind.PARTLY_CLOUDY, 40.0, altitude = -1.0), sun(-1.0)),
    Case("neve", state(WeatherKind.SNOW, 95.0, altitude = 20.0), sun(20.0)),
    Case("neve forte", state(WeatherKind.HEAVY_SNOW, 100.0, altitude = 15.0), sun(15.0)),
    Case("nebbia", state(WeatherKind.FOG, 90.0, altitude = 20.0), sun(20.0)),
    Case(
      "foschia",
      state(WeatherKind.PARTLY_CLOUDY, 50.0, altitude = 25.0).copy(
        atmosphere = SkyAtmosphere(cloudCoverage = 0.5f, cloudDepth = 0.3f, haze = 0.8f, diffuseLight = 0.4f),
      ),
      sun(25.0),
    ),
    Case("pioggia forte", state(WeatherKind.HEAVY_RAIN, 100.0, altitude = 25.0), sun(25.0)),
    Case(
      "notte",
      state(WeatherKind.PARTLY_CLOUDY, 40.0, altitude = -30.0),
      CelestialBody(CelestialBody.Kind.MOON, 0.5f, 0.22f, 1f, true, 40.0),
    ),
  )

  @Test
  fun `il testo della testata non ha mai meno contrasto che col Canvas di prima`() {
    val report = StringBuilder(
      "rapporto minimo del bianco su y = 0,06..0,34, Canvas -> cielo vivo: " +
        "nuvola, sole lontano | nuvola, sole dietro il testo | cielo sgombro\n",
    )
    for (case in cases) {
      val rendered = case.state.forRendering()
      val sky = SkyPalette.sky(rendered)
      val uniforms = LiveSkyUniforms.of(sky, rendered, case.body, 180.0, LiveSkyWind.Calm, SceneQuality.FULL)
      // [scenario][0 = Canvas, 1 = cielo vivo]: 0 nuvola e sole lontano, 1 nuvola e sole dietro, 2 sgombro.
      val worst = Array(3) { doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE) }
      for (y in textHeights) {
        for (sunBehind in listOf(false, true)) {
          val under = under(sky, rendered, case.body, y, sunBehind)
          val canvas = canvasWorst(sky, rendered, under, y)
          val live = liveWorst(uniforms, under, y)
          val scenario = if (sunBehind) 1 else 0
          worst[scenario][0] = min(worst[scenario][0], canvas)
          worst[scenario][1] = min(worst[scenario][1], live)
          assertTrue("${case.name} y=$y sole=${sunBehind}: cielo vivo $live < Canvas $canvas", live >= canvas - 1e-9)
          if (canvas >= 3.0) assertTrue("${case.name} y=$y: sotto 3:1 ($live)", live >= 3.0)
          // E fra una nuvola e l'altra: il cielo sgombro sotto il testo non si vela piu' di prima.
          val canvasClear = canvasClear(sky, rendered, under, y)
          val liveClear = liveClear(uniforms, under, y)
          if (!sunBehind) {
            worst[2][0] = min(worst[2][0], canvasClear)
            worst[2][1] = min(worst[2][1], liveClear)
          }
          assertTrue("${case.name} y=$y sereno: cielo vivo $liveClear < Canvas $canvasClear", liveClear >= canvasClear - 1e-9)
        }
      }
      report.append(case.name)
      for (scenario in worst) report.append(" | %.2f -> %.2f".format(java.util.Locale.ROOT, scenario[0], scenario[1]))
      report.append('\n')
    }
    println(report)
  }

  @Test
  fun `di giorno sotto le nuvole bianche il cielo vivo migliora davvero il contrasto`() {
    val case = cases.first { it.name == "giorno" }
    val rendered = case.state.forRendering()
    val sky = SkyPalette.sky(rendered)
    val uniforms = LiveSkyUniforms.of(sky, rendered, case.body, 180.0, LiveSkyWind.Calm, SceneQuality.FULL)
    val under = under(sky, rendered, case.body, 0.12f, sunBehind = false)
    assertTrue(uniforms.headerVeil > 0f)
    assertTrue(liveWorst(uniforms, under, 0.12f) > canvasWorst(sky, rendered, under, 0.12f) + 0.2)
  }

  // ------------------------------------------------------------------------------------- lo strato fermo

  /** Sotto le nuvole: il gradiente e, se il sole sta dietro il testo, il bagliore largo in `Screen` al suo centro. */
  private fun under(sky: SkyPalette.Sky, state: SkyState, body: CelestialBody?, y: Float, sunBehind: Boolean): Rgb {
    val gradient = gradientAt(sky, y)
    if (!sunBehind || body == null || body.kind != CelestialBody.Kind.SUN) return gradient
    // CelestialPainter.drawSun, passo 1: glow con alpha 0,55 * visibility * wide (wide = 1 sul telefono).
    val warmth = (1.0 - (body.altitudeDegrees / 25.0).coerceIn(0.0, 1.0)).toFloat()
    val glow = rgb(lerp(SkyPalette.SunGlowHigh, SkyPalette.SunGlowLow, warmth))
    val optical = sky.atmosphere
    val transmission = optical?.let { 1f - it.cloudCoverage * it.cloudDepth } ?: 1f
    val visibility = ((1f - sky.gloom * 0.85f) * transmission).coerceIn(0.025f, 1f)
    return screen(gradient, glow, 0.55 * visibility)
  }

  // ---------------------------------------------------------------------------------------- il Canvas

  /** Il Canvas di prima: un cumulo pieno ha la faccia del colore delle nuvole, poi nebbia e velo della pioggia. */
  private fun canvasWorst(sky: SkyPalette.Sky, state: SkyState, under: Rgb, y: Float): Double {
    val lit = rgb(sky.cloudColor)
    val clouds = state.kind != null && state.kind !in setOf(WeatherKind.CLEAR, WeatherKind.UNKNOWN, WeatherKind.FOG)
    // drawCumulus: corpi fino a 0,97, poi le luci 0,85 e 0,55 sopra: in cima quasi opaco.
    val layers = if (clouds) listOf(under, over(under, lit, 0.99)) else listOf(under)
    return layers.minOf { ratioWithWhite(veiled(sky, state, it, y)) }
  }

  /** Il Canvas dove sotto il testo non passa nessuna nuvola: solo nebbia e velo. */
  private fun canvasClear(sky: SkyPalette.Sky, state: SkyState, under: Rgb, y: Float): Double =
    ratioWithWhite(veiled(sky, state, under, y))

  /**
   * Sopra le nuvole del Canvas: il velo verticale di FogLayer, 0,22 -> 0,42 a meta' tela (le bande, che lo alzano ancora,
   * non contano: piu' severo), e il velo piatto delle precipitazioni forti di PrecipitationField.
   */
  private fun veiled(sky: SkyPalette.Sky, state: SkyState, under: Rgb, y: Float): Rgb {
    val haze = rgb(sky.hazeColor)
    val fog = if (state.kind == WeatherKind.FOG) 0.22 + (0.42 - 0.22) * (y / 0.5) else 0.0
    val veil = when (state.kind) {
      WeatherKind.HEAVY_RAIN -> 0.10
      WeatherKind.THUNDERSTORM -> 0.12
      WeatherKind.HEAVY_SNOW -> 0.16
      WeatherKind.SNOW -> 0.07
      else -> 0.0
    } * (state.atmosphere?.boundedForPainting()?.precipitationStrength ?: 1f)
    return over(over(under, haze, fog), haze, veil)
  }

  /** Lo shader dove sotto il testo non passa nessuna nuvola: solo la foschia, con le bande al massimo. */
  private fun liveClear(u: LiveSkyUniforms, under: Rgb, y: Float): Double {
    val amount = (u.hazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, y.toDouble())) * 1.25).coerceIn(0.0, 1.0)
    return ratioWithWhite(over(under, rgb(u.haze), amount))
  }

  // ----------------------------------------------------------------------------------- il cielo vivo

  /** Lo shader, riga per riga, nel suo punto peggiore sotto il testo. */
  private fun liveWorst(u: LiveSkyUniforms, under: Rgb, y: Float): Double {
    val lit = rgb(u.cloudLit)
    val tint = rgb(u.lightTint)
    val candidates = mutableListOf(under)
    if (u.cover > 0.001f) {
      // lit = 1 (la faccia piu' chiara); vicino all'astro (near = 1) e col bordo d'argento al massimo (rim = 1 a d = 0,5).
      for ((near, silver, alpha) in listOf(Triple(0.0, 0.0, 0.95), Triple(1.0, 0.0, 0.95), Triple(1.0, max(u.backlight, 0f).toDouble(), 0.475))) {
        val add = u.lightPower * (near * 0.35 + silver * 0.6)
        var cloud = clamp(Rgb(lit.r + tint.r * add, lit.g + tint.g * add, lit.b + tint.b * add))
        // header = 1 - smoothstep(0.18, 0.40, y); cap = uCloudLit * (1 - uHeaderVeil * header); band = 1 - smoothstep(0.36, 0.48, y).
        val header = 1.0 - smoothstep(0.18, 0.40, y.toDouble())
        val k = 1.0 - u.headerVeil * header
        val band = 1.0 - smoothstep(0.36, 0.48, y.toDouble())
        val capped = Rgb(min(cloud.r, lit.r * k), min(cloud.g, lit.g * k), min(cloud.b, lit.b * k))
        cloud = Rgb(mix(cloud.r, capped.r, band), mix(cloud.g, capped.g, band), mix(cloud.b, capped.b, band))
        candidates += over(under, cloud, alpha)
      }
    }
    // La foschia: hazeAmount * (0,35 + 0,65 * smoothstep(0,15, 1, y)) * bande, con le bande al massimo (1,25).
    val haze = rgb(u.haze)
    val amount = (u.hazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, y.toDouble())) * 1.25).coerceIn(0.0, 1.0)
    return candidates.minOf { ratioWithWhite(over(it, haze, amount)) }
  }

  // ------------------------------------------------------------------------------------------- aiuti

  private fun state(kind: WeatherKind, cover: Double, altitude: Double) = SkyState(
    phase = DayPhase.DAY,
    kind = kind,
    cloudCoverPercent = cover,
    latitude = 43.8,
    longitude = 11.2,
    sunAltitudeDegrees = altitude,
    solarMorning = false,
  )

  /** Le fermate del gradiente interpolate in sRGB, come `Brush.verticalGradient`. */
  private fun gradientAt(sky: SkyPalette.Sky, y: Float): Rgb {
    val stops = sky.stops
    if (y <= stops.first().first) return rgb(stops.first().second)
    for (i in 1 until stops.size) {
      val (at, color) = stops[i]
      if (y <= at) {
        val (before, from) = stops[i - 1]
        val t = ((y - before) / (at - before)).toDouble()
        val a = rgb(from)
        val b = rgb(color)
        return Rgb(mix(a.r, b.r, t), mix(a.g, b.g, t), mix(a.b, b.b, t))
      }
    }
    return rgb(stops.last().second)
  }

  private fun rgb(c: Color) = Rgb(c.red.toDouble(), c.green.toDouble(), c.blue.toDouble())
  private fun over(dst: Rgb, src: Rgb, a: Double) = Rgb(mix(dst.r, src.r, a), mix(dst.g, src.g, a), mix(dst.b, src.b, a))
  private fun screen(dst: Rgb, src: Rgb, a: Double) =
    Rgb(dst.r + src.r * a - dst.r * src.r * a, dst.g + src.g * a - dst.g * src.g * a, dst.b + src.b * a - dst.b * src.b * a)
  private fun clamp(c: Rgb) = Rgb(c.r.coerceIn(0.0, 1.0), c.g.coerceIn(0.0, 1.0), c.b.coerceIn(0.0, 1.0))
  private fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t
  private fun smoothstep(e0: Double, e1: Double, x: Double): Double {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
  }

  /** La luminanza relativa di WCAG 2.x. */
  private fun luminance(c: Rgb): Double {
    fun channel(v: Double) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * channel(c.r) + 0.7152 * channel(c.g) + 0.0722 * channel(c.b)
  }

  private fun ratioWithWhite(background: Rgb): Double = 1.05 / (luminance(background) + 0.05)
}
