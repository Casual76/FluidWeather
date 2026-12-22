package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Il contrasto del testo bianco scritto sul cielo ([TextOnSky]), misurato come WCAG 2.x: il rapporto fra la luminanza
 * relativa del bianco e quella del composito vero sotto il testo.
 *
 * Il composito si rifa' qui, passo per passo, con la stessa aritmetica dei due disegni (i commenti dicono quale riga): il
 * gradiente, la luce del sole che arriva fino al testo, poi le nuvole e la foschia. Per ogni cielo e ogni altezza del testo si
 * prende il punto **peggiore**: la nuvola piu' chiara che il disegno puo' fare, a ogni opacita' fra il bordo e il cuore, con
 * la foschia al massimo delle sue bande.
 *
 * La regola: almeno 4,5:1 per ogni scritta, con ogni tempo e a ogni ora, anche sulla nuvola che passa. Le gocce e i fiocchi
 * non entrano nel campo: sono punti che passano. I pixel veri li guarda `HeaderOnSkyTest`, in feature-home.
 */
class LiveSkyContrastTest {

  private data class Rgb(val r: Double, val g: Double, val b: Double)

  /** Un telefono di 360 x 800 dp, con «Parzialmente nuvoloso» in testata; e col testo doppio, che arriva piu' giu' e ai bordi. */
  private val phone = Size(360f, 800f)
  private val texts = listOf(SkyText(68f, 292f, 300f), SkyText(20f, 340f, 520f))

  private val kinds = WeatherKind.entries
  private val covers = listOf(5.0, 45.0, 95.0)
  private val altitudes = listOf(-30.0, -10.0, -4.0, -1.0, 2.0, 5.0, 10.0, 20.0, 40.0, 68.0)
  private val atmospheres = listOf(null, SkyAtmosphere(cloudCoverage = 0.5f, cloudDepth = 0.3f, haze = 0.8f, diffuseLight = 0.4f))

  private fun everySky(check: (name: String, state: SkyState, altitude: Double) -> Unit) {
    for (kind in kinds) for (cover in covers) for (altitude in altitudes) for (atmosphere in atmospheres) {
      check("$kind al $cover%, sole a $altitude°${if (atmosphere != null) ", foschia" else ""}",
        state(kind, cover, altitude).copy(atmosphere = atmosphere).forRendering(), altitude)
    }
  }

  @Test
  fun `il testo sul cielo ha sempre almeno 4,5 a 1`() {
    everySky { name, state, altitude ->
      val sky = SkyPalette.sky(state)
      for (text in texts) {
        val end = text.end(phone.height)
        val deep = TextOnSky.deepen(sky, end)
        val shade = TextOnSky.shade(sky)
        for (at in listOf(0.12f, 0.3f, 0.46f, 0.5f, 0.6f, 0.88f)) {
          val sun = TextOnSky.clear(TextOnSky.beside(CelestialBody(CelestialBody.Kind.SUN, at, 0.2f, 1f, true, altitude)), text, phone, deep)
          val uniforms = LiveSkyUniforms.of(sky, state, sun, 180.0, LiveSkyWind.Calm, SceneQuality.FULL)
          for (step in 0..10) {
            val y = end * step / 10f
            val under = listOf(rgb(skyColorAt(deep, y)), rgb(lit(skyColorAt(deep, y), sun, deep)))
            val live = under.minOf { liveWorst(uniforms, shade, it, y) }
            val canvas = under.minOf { canvasWorst(sky, state, shade, it, y) }
            if (min(live, canvas) < 4.5) fail("$name, sole a $at, testo a $y: cielo vivo $live, Canvas $canvas")
          }
        }
      }
    }
  }

  @Test
  fun `dove il testo si legge gia' il cielo non cambia`() {
    val night = SkyPalette.sky(state(WeatherKind.PARTLY_CLOUDY, 40.0, altitude = -30.0).forRendering())
    assertSame(night, TextOnSky.deepen(night, 0.4f))
    assertEquals(Color.White, TextOnSky.shade(night))
    val noon = SkyPalette.sky(state(WeatherKind.CLEAR, 5.0, altitude = 60.0).forRendering())
    assertSame(noon, TextOnSky.deepen(noon, 0f))
    val deep = TextOnSky.deepen(noon, 0.3f)
    for (y in listOf(0.7f, 0.85f, 1f)) assertEquals(skyColorAt(noon, y).luminance(), skyColorAt(deep, y).luminance(), 2e-3f)
  }

  @Test
  fun `il cielo si schiarisce verso l'orizzonte senza gradini`() {
    everySky { name, state, _ ->
      val sky = SkyPalette.sky(state)
      val deep = TextOnSky.deepen(sky, 0.4f)
      val before = (0..100).map { skyColorAt(sky, it / 100f).luminance() }
      val after = (0..100).map { skyColorAt(deep, it / 100f).luminance() }
      for (i in 1..100) {
        // I colori hanno 8 bit per canale: mezzo passo sono 0,005 di luminanza.
        assertTrue("$name, a $i%: ${after[i]} contro ${before[i]}", after[i] <= before[i] + 6e-3)
        assertTrue("$name, gradino a $i%", kotlin.math.abs(after[i] - after[i - 1]) <= kotlin.math.abs(before[i] - before[i - 1]) + 0.05)
      }
    }
  }

  @Test
  fun `il sole sta a fianco del testo, tondo, e dietro le scritte non si vede`() {
    val text = texts.first()
    fun at(x: Float) = TextOnSky.clear(TextOnSky.beside(CelestialBody(CelestialBody.Kind.SUN, x, 0.2f, 1f, true, 40.0)), text, phone, SkyPalette.sky(state(WeatherKind.CLEAR, 5.0, altitude = 40.0)))
    for (x in listOf(0.12f, 0.3f, 0.7f, 0.88f)) {
      val sun = at(x)
      assertEquals("$x", 1f, sun.strength, 0f)
      // Il disco sta tutto fuori dalle scritte e dentro lo schermo.
      assertTrue("$x: ${sun.x}", sun.clear > 0.06f && sun.x in 0.06f..0.94f)
    }
    assertEquals(0f, at(0.5f).strength, 0f)
  }

  /** La luce larga del sole (`CelestialPainter.drawSun`, passo 1) dove il testo le sta piu' vicino. */
  private fun lit(paper: Color, sun: CelestialBody, sky: SkyPalette.Sky): Color =
    if (sun.strength <= 0f) paper else SunLight(sun, sky).over(paper, sun.x - sun.clear, sun.y)

  // ---------------------------------------------------------------------------------------- il Canvas

  /**
   * Il Canvas (Android 12 e prima, o senza shader): un cumulo pieno ha la faccia del colore delle nuvole, poi il velo verticale
   * di FogLayer, 0,22 -> 0,42 a meta' tela, e quello piatto delle precipitazioni forti di PrecipitationField.
   */
  private fun canvasWorst(sky: SkyPalette.Sky, state: SkyState, shade: Color, under: Rgb, y: Float): Double {
    val lit = times(rgb(sky.cloudColor), shade)
    val haze = times(rgb(sky.hazeColor), shade)
    val fog = if (state.kind == WeatherKind.FOG) min(0.22 + (0.42 - 0.22) * (y / 0.5), 0.42) else 0.0
    val veil = when (state.kind) {
      WeatherKind.HEAVY_RAIN -> 0.10
      WeatherKind.THUNDERSTORM -> 0.12
      WeatherKind.HEAVY_SNOW -> 0.16
      WeatherKind.SNOW -> 0.07
      else -> 0.0
    }
    return listOf(under, over(under, lit, 0.99)).minOf { ratioWithWhite(over(over(it, haze, fog), haze, veil)) }
  }

  // ----------------------------------------------------------------------------------- il cielo vivo

  /** Lo shader, riga per riga, nel suo punto peggiore sotto il testo. */
  private fun liveWorst(u: LiveSkyUniforms, shade: Color, under: Rgb, y: Float): Double {
    val lit = rgb(u.cloudLit)
    val tint = rgb(u.lightTint)
    val candidates = mutableListOf(under)
    if (u.cover > 0.001f) {
      // lit = 1 (la faccia piu' chiara); vicino all'astro (near = 1) e col bordo d'argento al massimo (rim = 1 a d = 0,5).
      for ((near, silver, alpha) in listOf(Triple(0.0, 0.0, 0.95), Triple(1.0, 0.0, 0.95), Triple(1.0, max(u.backlight, 0f).toDouble(), 0.475))) {
        val add = u.lightPower * (near * 0.35 + silver * 0.6)
        val cloud = clamp(Rgb(lit.r + tint.r * add, lit.g + tint.g * add, lit.b + tint.b * add))
        // Sotto il testo text = 1: cap = uCloudLit, band = 1, e poi tutto per uTextShade.
        candidates += over(under, times(Rgb(min(cloud.r, lit.r), min(cloud.g, lit.g), min(cloud.b, lit.b)), shade), alpha)
      }
    }
    // La foschia: hazeAmount * (0,35 + 0,65 * smoothstep(0,15, 1, y)) * bande, con le bande al massimo (1,25).
    val amount = (u.hazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, y.toDouble())) * 1.25).coerceIn(0.0, 1.0)
    return candidates.minOf { ratioWithWhite(over(it, times(rgb(u.haze), shade), amount)) }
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

  private fun times(c: Rgb, by: Color) = Rgb(c.r * by.red, c.g * by.green, c.b * by.blue)
  private fun rgb(c: Color) = Rgb(c.red.toDouble(), c.green.toDouble(), c.blue.toDouble())
  private fun over(dst: Rgb, src: Rgb, a: Double) = Rgb(mix(dst.r, src.r, a), mix(dst.g, src.g, a), mix(dst.b, src.b, a))
  private fun clamp(c: Rgb) = Rgb(c.r.coerceIn(0.0, 1.0), c.g.coerceIn(0.0, 1.0), c.b.coerceIn(0.0, 1.0))
  private fun mix(a: Double, b: Double, t: Double) = a + (b - a) * t
  private fun smoothstep(e0: Double, e1: Double, x: Double): Double {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)
  }

  private fun luminance(c: Rgb): Double {
    fun channel(v: Double) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * channel(c.r) + 0.7152 * channel(c.g) + 0.0722 * channel(c.b)
  }

  private fun ratioWithWhite(background: Rgb): Double = 1.05 / (luminance(background) + 0.05)
}
