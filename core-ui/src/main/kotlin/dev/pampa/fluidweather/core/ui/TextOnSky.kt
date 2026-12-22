package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Dove sta il testo bianco scritto direttamente sul cielo, in px della sua tela: da [leftPx] a [rightPx] e giu' fino a
 * [bottomPx]. Lo misura chi scrive e lo legge il cielo mentre si disegna, cosi' la protezione segue i nomi lunghi e il testo
 * grande.
 */
@Stable
class SkyText(leftPx: Float = 0f, rightPx: Float = Float.MAX_VALUE, bottomPx: Float = Float.MAX_VALUE) {
  var leftPx by mutableFloatStateOf(leftPx)
  var rightPx by mutableFloatStateOf(rightPx)
  var bottomPx by mutableFloatStateOf(bottomPx)

  /** Fin dove arriva, in altezze di una tela alta [height]. */
  internal fun end(height: Float): Float = (bottomPx / height).coerceIn(0f, 1f)
}

/**
 * Il cielo dove ci si scrive sopra in bianco. Non un velo scuro: e' il cielo a farsi piu' profondo in alto, come una coltre
 * piu' carica o un azzurro piu' fondo, e a tornare chiaro verso l'orizzonte.
 *
 * - Il gradiente ([deepen]) tiene la sua forma e scende tutto insieme, finche' il punto piu' chiaro dietro il testo non lascia
 *   il bianco a 4,5:1. Se ci sta gia', non cambia.
 * - Le nuvole, la foschia e la pioggia si moltiplicano per un colore ([shade]) che porta la loro faccia piu' chiara a quella
 *   luminanza, tirandola verso la tinta del cielo: restano nuvole, con le loro ombre.
 * - Il sole e la luna passano a fianco del testo ([beside]), e la luce del sole si stringe quanto basta a non arrivarci sotto
 *   ([clear]): l'alone resta tondo e intero.
 */
object TextOnSky {

  /** La luminanza relativa (WCAG) piu' alta sotto il bianco pieno: 1,05 / (0,175 + 0,05) = 4,67. */
  const val MAX_LUMINANCE = 0.175f

  /** Sotto il testo il cielo torna quello di sempre in questo tratto, in altezze di tela. Lo stesso numero sta nello shader. */
  const val RELEASE = 0.34f

  /** Quanto il cielo sta sotto il testo che arriva a [end]: 1 fin li', poi sfuma a 0 in [RELEASE]. */
  fun under(y: Float, end: Float): Float {
    val t = ((y - end) / RELEASE).coerceIn(0f, 1f)
    return 1f - t * t * (3f - 2f * t)
  }

  /** Il gradiente di [sky] col testo fino a [end]. Lo stesso oggetto dove non serve. */
  fun deepen(sky: SkyPalette.Sky, end: Float): SkyPalette.Sky {
    if (end <= 0f) return sky
    val brightest = behind(sky, end).luminance()
    if (brightest <= MAX_LUMINANCE) return sky
    val heights = (0..STEPS).map { it * (end + RELEASE).coerceAtMost(1f) / STEPS } + sky.stops.map { it.first }.filter { it > end + RELEASE }
    return sky.copy(
      stops = heights.map { y ->
        val color = skyColorAt(sky, y)
        val under = under(y, end)
        y to if (under < 0.002f) color else atLuminance(color, color.luminance() * (1f + (MAX_LUMINANCE / brightest - 1f) * under))
      },
    )
  }

  /** Il punto piu' chiaro di [sky] dietro il testo che arriva a [end]. */
  private fun behind(sky: SkyPalette.Sky, end: Float): Color = (0..STEPS).map { skyColorAt(sky, it * end / STEPS) }.maxBy { it.luminance() }

  /** Il colore per cui moltiplicare nuvole, foschia e pioggia sotto il testo; bianco (niente) se sono gia' scure. */
  fun shade(sky: SkyPalette.Sky): Color {
    fun peak(of: (Color) -> Float) = maxOf(of(sky.cloudColor), of(sky.hazeColor), of(sky.cloudShadow))
    val brightest = Color(peak(Color::red), peak(Color::green), peak(Color::blue))
    val excess = 1f - MAX_LUMINANCE / brightest.luminance().coerceAtLeast(MAX_LUMINANCE)
    if (excess <= 0f) return Color.White
    val target = atLuminance(mix(brightest, atLuminance(skyColorAt(sky, SKY_HUE_AT), MAX_LUMINANCE), SKY_HUE * excess), MAX_LUMINANCE, CLOUD_FULLER)
    return Color(
      (target.red / brightest.red).coerceAtMost(1f), (target.green / brightest.green).coerceAtMost(1f), (target.blue / brightest.blue).coerceAtMost(1f),
    )
  }

  /**
   * L'astro a fianco del testo: sale da una parte e scende dall'altra, e attraversa dietro i numeri solo intorno a mezzogiorno.
   * L'altezza resta quella vera.
   */
  fun beside(body: CelestialBody): CelestialBody {
    val from = ((body.x - 0.5f) / ARC_HALF).coerceIn(-1f, 1f)
    return body.copy(x = 0.5f + SIDE * (1f - (1f - abs(from)).pow(16)) * (if (from < 0f) -1f else 1f))
  }

  /** [body] che sa quanto e' lontano da [text] su una tela di [size], e che [sky] ci sta dietro; dietro le scritte non si vede. */
  fun clear(body: CelestialBody, text: SkyText, size: Size, sky: SkyPalette.Sky): CelestialBody {
    val x = body.x * size.width
    val y = CelestialPainter.screenY(body.y, size.width, size.height) * size.height
    val away = hypot(x - x.coerceIn(text.leftPx, maxOf(text.leftPx, text.rightPx)), maxOf(0f, y - text.bottomPx)) / size.minDimension
    return body.copy(clear = away, paper = behind(sky, text.end(size.height)), strength = ((away - TOUCHING) / (APART - TOUCHING)).coerceIn(0f, 1f))
  }

  /** [color] portato alla luminanza [target] tenendo la tinta: verso il bianco se schiarisce, piu' pieno se scurisce. */
  private fun atLuminance(color: Color, target: Float, fullness: Float = FULLER): Color {
    val linear = color.convert(ColorSpaces.LinearSrgb)
    val now = color.luminance()
    fun build(channel: (Float) -> Float) =
      Color(channel(linear.red), channel(linear.green), channel(linear.blue), colorSpace = ColorSpaces.LinearSrgb).convert(ColorSpaces.Srgb)
    if (now <= target) {
      val t = if (now >= 1f) 0f else (target - now) / (1f - now)
      return build { it + (1f - it) * t }
    }
    val fuller = 1f + fullness * (1f - target / now)
    fun deep(channel: Float) = (now + (channel - now) * fuller).coerceAtLeast(0f)
    val scale = target / (0.2126f * deep(linear.red) + 0.7152f * deep(linear.green) + 0.0722f * deep(linear.blue))
    return build { (deep(it) * scale).coerceIn(0f, 1f) }
  }

  private fun mix(a: Color, b: Color, t: Float): Color =
    Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)

  /** In quanti passi si campiona il gradiente protetto: abbastanza da non vedere le giunture. */
  private const val STEPS = 16
  /** Un cielo che si scurisce si fa anche piu' colorato: un grigio appena azzurro diventa ardesia. */
  private const val FULLER = 0.5f
  /** Quanto le nuvole prendono la tinta del cielo che hanno dietro, e da che altezza la si legge. */
  private const val SKY_HUE = 0.5f
  private const val CLOUD_FULLER = 0.3f
  private const val SKY_HUE_AT = 0.2f
  /** Da che distanza dal testo l'astro comincia a vedersi, e da quale e' pieno, in lati corti della tela (il disco e' 0,05). */
  private const val TOUCHING = 0.04f
  private const val APART = 0.075f
  /** Meta' della corsa dell'astro ([Celestial] va da 0,12 a 0,88) e quanto se ne sta lontano dal centro. */
  private const val ARC_HALF = 0.38f
  private const val SIDE = 0.41f
}
