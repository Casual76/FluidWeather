package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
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
 * La regola: almeno 4,5:1 per ogni scritta, con ogni tempo e a ogni ora, anche sulla nuvola e sulla goccia che passano. I
 * fiocchi non entrano nel campo: sono punti bianchi. I pixel veri li guarda `HeaderOnSkyTest`, in feature-home.
 */
class LiveSkyContrastTest {

  private data class Rgb(val r: Double, val g: Double, val b: Double)

  private fun text(left: Float, right: Float, bottom: Float, numberTop: Float, numberBottom: Float, numberRight: Float, open: Float = Float.MAX_VALUE) =
    SkyText(left, right, bottom).also { it.numberTopPx = numberTop; it.numberBottomPx = numberBottom; it.numberRightPx = numberRight; it.openPx = open }

  /** Un telefono di 360 x 800 dp, con «Parzialmente nuvoloso» in testata; e col testo doppio, che arriva piu' giu' e ai bordi. */
  private val phone = Size(360f, 800f)
  private val texts = listOf(text(68f, 292f, 300f, 92f, 205f, 247f), text(20f, 340f, 520f, 146f, 259f, 262f))

  /** Un tablet coricato, con la testata nel riquadro di sinistra. */
  private val tablet = Size(1280f, 800f)
  private val leftPane = text(130f, 354f, 260f, 74f, 168f, 300f, open = 484f)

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
        for ((at, height) in listOf(0.12f to 0.46f, 0.3f to 0.3f, 0.5f to 0.1f, 0.5f to 0.3f, 0.88f to 0.46f)) {
          val body = CelestialBody(CelestialBody.Kind.SUN, at, height, 1f, true, altitude)
          val sun = TextOnSky.clear(body, text, phone, deep)
          val uniforms = LiveSkyUniforms.of(sky, state, body, 180.0, LiveSkyWind.Calm, SceneQuality.FULL)
          for (drop in listOf(uniforms.textDrop, WeatherTints(deep, text, phone.height, storm = 0f).drop(text.leftPx, text.bottomPx))) {
            assertTrue("$name, goccia $drop", ratioWithWhite(rgb(drop)) >= 4.5)
          }
          for (step in 0..10) {
            val y = end * step / 10f
            val under = listOf(rgb(skyColorAt(deep, y)), rgb(lit(skyColorAt(deep, y), sun, deep)))
            val live = under.minOf { liveWorst(uniforms, it, y) }
            val canvas = under.minOf { canvasWorst(sky, state, it, y) }
            if (min(live, canvas) < 4.5) fail("$name, sole a $at, testo a $y: cielo vivo $live, Canvas $canvas")
          }
        }
      }
    }
  }

  /** Mentre un tempo diventa un altro, i colori del gradiente e le uniform vanno ognuno per la sua strada: nemmeno li' si perde il testo. */
  @Test
  fun `e nemmeno mentre un tempo diventa un altro`() {
    val text = texts.first()
    val end = text.end(phone.height)
    for (altitude in listOf(-30.0, -4.0, 5.0, 40.0)) {
      val skies = kinds.map { kind ->
        val state = state(kind, 45.0, altitude).copy(cloudCoverPercent = null).forRendering()
        val sky = SkyPalette.sky(state)
        Triple(kind, sky, LiveSkyUniforms.of(sky, state, CelestialBody(CelestialBody.Kind.SUN, 0.5f, 0.3f, 1f, true, altitude), 180.0, LiveSkyWind.Calm, SceneQuality.FULL))
      }
      for ((from, a, before) in skies) for ((to, b, after) in skies) for (t in listOf(0.25f, 0.5f, 0.75f)) {
        fun fade(x: Color, y: Color) = Color(x.red + (y.red - x.red) * t, x.green + (y.green - x.green) * t, x.blue + (y.blue - x.blue) * t)
        val sky = b.copy(
          stops = a.stops.zip(b.stops) { (_, x), (at, y) -> at to fade(x, y) }, cloudColor = fade(a.cloudColor, b.cloudColor), hazeColor = fade(a.hazeColor, b.hazeColor),
        )
        val deep = TextOnSky.deepen(sky, end)
        val uniforms = LiveSkyUniforms.lerp(before, after, t)
        for (y in listOf(0f, end / 2, end)) {
          val live = liveWorst(uniforms, rgb(skyColorAt(deep, y)), y)
          if (live < 4.5) fail("Da $from a $to, al ${(t * 100).toInt()}%, sole a $altitude°, testo a $y: $live")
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

  /** Coltre e foschia dei telefoni senza shader: tornando chiare troppo in fretta facevano una riga sotto la testata. */
  @Test
  fun `senza shader la foschia si schiarisce piano sotto il testo`() {
    for (kind in listOf(WeatherKind.CLOUDY, WeatherKind.SNOW, WeatherKind.FOG)) {
      val sky = SkyPalette.sky(state(kind, 95.0, altitude = 40.0))
      val tints = WeatherTints(sky, texts.first(), phone.height, storm = 0f)
      val light = (0..20).map { tints.haze(phone.height * it / 20f).luminance() }
      val step = light.zipWithNext { a, b -> kotlin.math.abs(b - a) }.max()
      // Un quarto di tutto lo schiarimento: in cinque ventesimi, cioe' un quarto di schermo, non e' ancora finito.
      assertTrue("$kind: in un ventesimo di tela fa ${step / (light.max() - light.min())} dello schiarimento", step < 0.25f * (light.max() - light.min()))
    }
  }

  @Test
  fun `dall'alba al tramonto il sole passa accanto al testo, sempre visibile e senza salti`() {
    val zone = java.time.ZoneId.of("Europe/Rome")
    for (day in listOf("2026-06-21", "2026-12-21")) for ((canvas, text) in texts.map { phone to it } + (tablet to leftPane)) {
      val start = java.time.LocalDate.parse(day).atStartOfDay(zone).toInstant().toEpochMilli()
      val suns = (0 until 24 * 60).mapNotNull { minute -> Celestial.at(start + minute * 60_000L, 44.5, 11.34, zone)?.takeIf { it.kind == CelestialBody.Kind.SUN } }
        .map { TextOnSky.clear(it, text, canvas, SkyPalette.sky(state(WeatherKind.CLEAR, 5.0, altitude = it.altitudeDegrees))) }
      assertTrue(suns.size > 500)
      val places = suns.map { it.x * canvas.width to CelestialPainter.screenY(it.y, canvas.width, canvas.height) * canvas.height }
      val radius = 0.046f * canvas.minDimension
      suns.zip(places).forEach { (sun, at) ->
        val where = "$day su $canvas: $at"
        assertEquals(where, 1f, sun.strength, 0f)
        assertTrue(where, sun.clear * canvas.minDimension >= radius - 0.1f)
        assertTrue(where, at.first + radius <= minOf(text.openPx, canvas.width) && at.second - radius > 24f)
        // Sopra le tessere, che cominciano dove finisce la testata.
        assertTrue(where, at.second <= text.bottomPx + 1f)
      }
      places.zipWithNext { a, b -> assertTrue("$day su $canvas: da $a a $b", kotlin.math.hypot(a.first - b.first, a.second - b.second) < 2f) }
      // Da est a ovest, e piu' in alto a mezzogiorno.
      assertTrue(places.first().first < places.last().first)
      assertTrue(places.minOf { it.second } < places.first().second - 5f)
    }
  }

  @Test
  fun `dove il testo prende tutto lo schermo il sole non si vede`() {
    val sky = SkyPalette.sky(state(WeatherKind.CLEAR, 5.0, altitude = 40.0))
    assertEquals(0f, TextOnSky.clear(CelestialBody(CelestialBody.Kind.SUN, 0.5f, 0.2f, 1f, true, 40.0), SkyText(), phone, sky).strength, 0f)
  }

  /** Se il posto manca davvero, si spegne quanto manca: mai di colpo. */
  @Test
  fun `il sole vicino alle scritte si spegne piano`() {
    val sky = SkyPalette.sky(state(WeatherKind.CLEAR, 5.0, altitude = 40.0))
    val strengths = (200..358).map { right ->
      TextOnSky.clear(CelestialBody(CelestialBody.Kind.SUN, 0.5f, 0.3f, 1f, true, 40.0), text(20f, 359f, 300f, 92f, 205f, right.toFloat()), phone, sky).strength
    }
    assertTrue("$strengths", strengths.first() == 1f && strengths.last() < 0.1f)
    strengths.zipWithNext { a, b -> assertTrue("$a, $b", b <= a && a - b < 0.1f) }
  }

  @Test
  fun `le nuvole tornano luminose appena fuori dal testo, e ogni tempo ha le sue`() {
    val text = texts.first()
    assertEquals(1f, TextOnSky.behind(180f, 290f, text, phone.height), 0f)
    assertEquals(0f, TextOnSky.behind(180f, 470f, text, phone.height), 0f)
    assertTrue(TextOnSky.behind(355f, 150f, text, phone.height) < 0.75f)
    fun cloud(kind: WeatherKind) = SkyPalette.sky(state(kind, 90.0, altitude = 40.0).copy(cloudCoverPercent = null)).cloudColor.luminance()
    val order = listOf(WeatherKind.SNOW, WeatherKind.CLOUDY, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.THUNDERSTORM).map(::cloud)
    order.zipWithNext { lighter, darker -> assertTrue("$order", lighter > darker * 1.08f) }
  }

  /** La luce larga del sole (`CelestialPainter.drawSun`, passo 1) dove il testo le sta piu' vicino. */
  private fun lit(paper: Color, sun: CelestialBody, sky: SkyPalette.Sky): Color =
    if (sun.strength <= 0f) paper else SunLight(sun, sky).over(paper, sun.x - sun.clear, sun.y)

  // ---------------------------------------------------------------------------------------- il Canvas

  /**
   * Il Canvas (Android 12 e prima, o senza shader): un cumulo pieno ha la faccia del colore delle nuvole, poi il velo verticale
   * di FogLayer, 0,22 -> 0,42 a meta' tela, e quello piatto delle precipitazioni forti di PrecipitationField.
   */
  private fun canvasWorst(sky: SkyPalette.Sky, state: SkyState, under: Rgb, y: Float): Double {
    val lit = times(rgb(sky.cloudColor), TextOnSky.shade(sky))
    val haze = times(rgb(sky.hazeColor), TextOnSky.shade(sky, sky.hazeColor))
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

  /**
   * Lo shader, riga per riga, nel suo punto peggiore dietro il testo: li' text = 1 e band = 1, quindi nessuna nuvola supera
   * uCloudLit nemmeno accanto al sole, e poi mix(uCloudLit, cloud, uText.w) * uTextShade non supera uCloudLit * uTextShade.
   */
  private fun liveWorst(u: LiveSkyUniforms, under: Rgb, y: Float): Double {
    val candidates = if (u.cover > 0.001f) listOf(under, over(under, times(rgb(u.cloudLit), u.textShade), 0.95)) else listOf(under)
    // La foschia: hazeAmount * (0,35 + 0,65 * smoothstep(0,15, 1, y)) * bande, con le bande al massimo (1,25).
    val amount = (u.hazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, y.toDouble())) * 1.25).coerceIn(0.0, 1.0)
    return candidates.minOf { ratioWithWhite(over(it, rgb(u.textHaze), amount)) }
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
