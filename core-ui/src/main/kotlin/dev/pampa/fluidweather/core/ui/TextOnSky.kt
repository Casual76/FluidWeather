package dev.pampa.fluidweather.core.ui

import androidx.compose.animation.core.animate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.util.lerp
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import kotlin.math.hypot
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Dove sta il testo bianco scritto direttamente sul cielo, in px della sua tela: da [leftPx] a [rightPx] e giu' fino a
 * [bottomPx]. Lo misura chi scrive e lo legge il cielo mentre si disegna, cosi' la protezione segue i nomi lunghi e il testo
 * grande.
 */
@Stable
class SkyText(
  leftPx: Float = 0f, rightPx: Float = Float.MAX_VALUE, bottomPx: Float = Float.MAX_VALUE, openPx: Float = Float.MAX_VALUE,
  numberTopPx: Float = 0f, numberBottomPx: Float = 0f, numberRightPx: Float = Float.MAX_VALUE,
) {
  var leftPx by mutableFloatStateOf(leftPx)
  var rightPx by mutableFloatStateOf(rightPx)
  var bottomPx by mutableFloatStateOf(bottomPx)

  /** Fin dove e' libero il cielo a destra: il bordo dello schermo, o sul tablet quello del riquadro della testata. */
  var openPx by mutableFloatStateOf(openPx)

  /** La riga del numero grande, la piu' stretta: col testo doppio accanto alle altre non resta posto per il sole. */
  var numberTopPx by mutableFloatStateOf(numberTopPx)
  var numberBottomPx by mutableFloatStateOf(numberBottomPx)
  var numberRightPx by mutableFloatStateOf(numberRightPx)

  /**
   * Sul tablet il riquadro della testata, da sinistra a destra: e' molto piu' largo delle scritte, e un cielo scuro solo attorno a
   * loro era una fascia verticale. Li' si scurisce tutto il riquadro, come fa da se' su un telefono. Null: solo attorno.
   */
  var pane by mutableStateOf<ClosedFloatingPointRange<Float>?>(null)
  internal val shadeLeftPx: Float get() = pane?.start ?: leftPx
  internal val shadeRightPx: Float get() = pane?.endInclusive ?: rightPx

  private val measures get() = listOf(leftPx, rightPx, bottomPx, openPx, numberTopPx, numberBottomPx, numberRightPx)

  /** Prima della prima misura i bordi sono all'infinito. */
  internal val measured: Boolean get() = rightPx < Float.MAX_VALUE && numberRightPx < Float.MAX_VALUE

  internal fun copy(): SkyText = SkyText(leftPx, rightPx, bottomPx, openPx, numberTopPx, numberBottomPx, numberRightPx)

  internal fun sameAs(other: SkyText): Boolean = measures == other.measures

  /** Fin dove arriva, in altezze di una tela alta [height]. */
  internal fun end(height: Float): Float = (bottomPx / height).coerceIn(0f, 1f)
}

/**
 * Il posto dell'astro accanto a un testo che cambia misura. Quando la testata si allarga («Aggiornato…» che compare, una condizione
 * piu' lunga) il cielo libero cambia di colpo; il sole invece ci scivola, da dov'era a dove deve stare.
 */
@Stable
class SkyFollow internal constructor(text: SkyText) {
  private var from = text
  private var to by mutableStateOf(text)
  private var progress by mutableFloatStateOf(1f)

  internal fun place(x: Float, y: Float, width: Float, height: Float): Offset {
    val there = TextOnSky.place(x, y, to, width, height)
    return if (progress >= 1f) there else lerp(TextOnSky.place(x, y, from, width, height), there, progress)
  }

  /**
   * Quanto l'astro sta lontano dalle scritte, in px. Mentre scivola va dalla distanza di prima a quella nuova: misurata dalla
   * scritta gia' larga, il sole che ci passa accanto si spegnerebbe per un attimo.
   */
  internal fun apart(x: Float, y: Float, width: Float, height: Float): Float {
    fun at(text: SkyText) = TextOnSky.apart(TextOnSky.place(x, y, text, width, height), text)
    return if (progress >= 1f) at(to) else lerp(at(from), at(to), progress)
  }

  internal suspend fun follow(text: SkyText, animated: Boolean) = snapshotFlow { text.copy() }.distinctUntilChanged(SkyText::sameAs).collect { next ->
    // Riaperta la Home le misure sono quelle di prima: niente da muovere, e il cielo non si ridisegna.
    if (next.sameAs(to)) {
      progress = 1f
      return@collect
    }
    // La prima misura, e la finestra che cambia larghezza, si prendono subito.
    val glide = animated && to.measured && next.measured && to.openPx == next.openPx
    from = to
    progress = if (glide) 0f else 1f
    to = next
    if (glide) animate(0f, 1f, animationSpec = FluidMotion.color(GLIDE_MILLIS)) { value, _ -> progress = value }
  }

  private companion object {
    const val GLIDE_MILLIS = 700
  }
}

@Composable
internal fun rememberSkyFollow(text: SkyText?, animated: Boolean): SkyFollow? {
  if (text == null) return null
  // Una copia: il posto cambia quando lo dice [SkyFollow.follow], non col testo a meta' fotogramma.
  val follow = remember(text) { SkyFollow(text.copy()) }
  LaunchedEffect(follow, animated) { follow.follow(text, animated) }
  return follow
}

/**
 * Il cielo dove ci si scrive sopra in bianco. Non un velo scuro: e' il cielo a farsi piu' profondo in alto, come una coltre
 * piu' carica o un azzurro piu' fondo, e a tornare chiaro verso l'orizzonte.
 *
 * - Il gradiente ([deepen]) tiene la sua forma e scende tutto insieme, finche' il punto piu' chiaro dietro il testo non lascia
 *   il bianco a 4,5:1. Se ci sta gia', non cambia.
 * - Le nuvole dietro le scritte sono nuvole in ombra ([shade], [relief]): la loro faccia piu' chiara arriva a quella luminanza e
 *   il resto le sta vicino, perche' una nuvola scura a chiazze sembra un temporale. Appena sotto e di lato tornano luminose.
 * - Il sole e la luna passano nel cielo libero a destra del testo ([place]), e la luce del sole si stringe quanto basta a non
 *   arrivare sotto le scritte: l'alone resta tondo e intero.
 */
object TextOnSky {

  /** La luminanza relativa (WCAG) piu' alta sotto il bianco pieno: 1,05 / (0,175 + 0,05) = 4,67. */
  const val MAX_LUMINANCE = 0.175f

  /** Sotto il testo il gradiente torna quello di sempre in questo tratto, in altezze di tela. */
  const val RELEASE = 0.34f

  /** Quanto il gradiente sta sotto il testo che arriva a [end]: 1 fin li', poi sfuma a 0 in [RELEASE]. */
  fun under(y: Float, end: Float): Float = 1f - smooth((y - end) / RELEASE)

  /** Quanto una nuvola nel punto ([x], [y]), in px, sta dietro [text]: 1 dietro le scritte, 0 dove e' libera. Lo shader fa lo stesso. */
  internal fun behind(x: Float, y: Float, text: SkyText, height: Float): Float {
    val aside = maxOf(text.shadeLeftPx - x, x - text.shadeRightPx, 0f) / (SIDE * height)
    val below = maxOf(y - text.bottomPx, 0f) / (BELOW * height)
    return 1f - smooth(hypot(aside, below))
  }

  /** Il gradiente di [sky] col testo fino a [end]. Lo stesso oggetto dove non serve. */
  fun deepen(sky: SkyPalette.Sky, end: Float): SkyPalette.Sky {
    if (end <= 0f) return sky
    val brightest = paper(sky, end).luminance()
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
  private fun paper(sky: SkyPalette.Sky, end: Float): Color = (0..STEPS).map { skyColorAt(sky, it * end / STEPS) }.maxBy { it.luminance() }

  /**
   * Il colore per cui moltiplicare [part] di [sky] (le nuvole, la foschia) dietro il testo; bianco (niente) se e' gia' scura. Col
   * bel tempo la porta verso la tinta del cielo: una nuvola in ombra in un cielo azzurro e' azzurra, sotto una coltre e' grigia.
   */
  fun shade(sky: SkyPalette.Sky, part: Color = sky.cloudColor): Color {
    val excess = 1f - MAX_LUMINANCE / part.luminance().coerceAtLeast(MAX_LUMINANCE)
    if (excess <= 0f) return Color.White
    val air = atLuminance(skyColorAt(sky, SKY_HUE_AT), MAX_LUMINANCE)
    val target = atLuminance(mix(part, air, (1f - sky.gloom) * excess), MAX_LUMINANCE, CLOUD_FULLER)
    fun ratio(dark: Float, light: Float) = if (light <= 0f) 1f else (dark / light).coerceAtMost(1f)
    return Color(ratio(target.red, part.red), ratio(target.green, part.green), ratio(target.blue, part.blue))
  }

  /** [part] di [sky] com'e' dietro il testo. */
  fun shaded(sky: SkyPalette.Sky, part: Color): Color = shade(sky, part).let { Color(part.red * it.red, part.green * it.green, part.blue * it.blue) }

  /** Quanto chiaroscuro resta alle nuvole dietro il testo: poco, ma tutto in un temporale ([storm] 1), che scuro lo e' davvero. */
  fun relief(storm: Float): Float = lerp(RELIEF, 1f, storm * storm)

  /**
   * Dove si disegna l'astro, in px: ([x], [y]) e' il suo posto nell'arco di [Celestial]. Senza [text] e' quello di sempre. Con un
   * testo e' lo stesso arco, stretto nel cielo libero alla sua destra: da sinistra a destra in tutta la giornata, piu' in alto
   * quanto piu' e' alto davvero, e mai dietro le scritte. Se accanto alle righe larghe non ci sta, sta accanto al numero.
   */
  fun place(x: Float, y: Float, text: SkyText?, width: Float, height: Float): Offset {
    val natural = CelestialPainter.screenY(y, width, height) * height
    if (text == null) return Offset(x * width, natural)
    val side = minOf(width, height)
    val edge = minOf(text.openPx, width) - EDGE * side
    val top = CelestialPainter.screenY(ARC_TOP, width, height) * height
    val bottom = CelestialPainter.screenY(ARC_BOTTOM, width, height) * height
    // Basso, ma sopra le tessere che cominciano dove finisce la testata.
    val beside = text.rightPx + APART * side <= edge
    val from = (if (beside) text.rightPx else text.numberRightPx) + APART * side
    val high = if (beside) top + ABOVE * height else text.numberTopPx + NUMBER_INSET * side
    val low = if (beside) minOf(bottom, text.bottomPx) else text.numberBottomPx - NUMBER_INSET * side
    val along = (x - ARC_LEFT) / (1f - 2f * ARC_LEFT)
    val sunk = (natural - top) / (bottom - top)
    return Offset(lerp(minOf(from, edge), edge, along), lerp(minOf(high, low), low, sunk))
  }

  /**
   * [body] al suo posto accanto a [text] su una tela di [size], e quanto ne e' lontano, che dice fin dove puo' arrivare la sua
   * luce ([SunLight]); [sky] e' il cielo che ci sta dietro. Dove il testo prende tutto lo schermo non si vede. [follow]: chi lo
   * porta al suo posto.
   */
  fun clear(body: CelestialBody, text: SkyText, size: Size, sky: SkyPalette.Sky, follow: SkyFollow? = null): CelestialBody {
    val at = follow?.place(body.x, body.y, size.width, size.height) ?: place(body.x, body.y, text, size.width, size.height)
    val away = (follow?.apart(body.x, body.y, size.width, size.height) ?: apart(at, text)) / size.minDimension
    return body.copy(
      x = at.x / size.width, y = CelestialPainter.arcY(at.y / size.height, size.width, size.height),
      clear = away, paper = paper(sky, text.end(size.height)), strength = (away / TOUCHING).coerceIn(0f, 1f),
    )
  }

  /**
   * Quanto il punto [at] sta lontano dalle scritte di [text], in px. Dal loro bordo, o dentro la riga del numero dalle sue cifre e
   * dalle righe sopra e sotto: vale la piu' larga, perche' una riga che finisce appena prima di lui non gli sta accanto.
   */
  internal fun apart(at: Offset, text: SkyText): Float {
    val out = hypot(maxOf(at.x - text.rightPx, 0f), maxOf(at.y - text.bottomPx, 0f))
    return maxOf(out, minOf(at.x - text.numberRightPx, at.y - text.numberTopPx, text.numberBottomPx - at.y))
  }

  /** [color] portato alla luminanza [target] tenendo la tinta: verso il bianco se schiarisce, piu' pieno se scurisce. */
  internal fun atLuminance(color: Color, target: Float, fullness: Float = FULLER): Color {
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

  private fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

  /** In quanti passi si campiona il gradiente protetto: abbastanza da non vedere le giunture. */
  private const val STEPS = 16
  /** Un cielo che si scurisce si fa anche piu' colorato: un grigio appena azzurro diventa ardesia. */
  private const val FULLER = 0.5f
  /** Da che altezza si legge la tinta del cielo che una nuvola ha dietro. */
  private const val SKY_HUE_AT = 0.2f
  private const val CLOUD_FULLER = 0.3f
  private const val RELIEF = 0.32f
  /** In quanto le nuvole tornano luminose, di lato e sotto il testo, in altezze di tela: gli stessi numeri dello shader. */
  private const val SIDE = 0.22f
  private const val BELOW = 0.2f

  /** L'arco di [Celestial]: da est a ovest, e dallo zenit all'orizzonte. */
  private const val ARC_LEFT = 0.12f
  private const val ARC_TOP = 0.10f
  private const val ARC_BOTTOM = 0.46f
  /** Quanto il centro dell'astro sta lontano dal testo e dal bordo, in lati corti della tela (il disco e' 0,046, basso 0,07). */
  private const val APART = 0.075f
  private const val EDGE = 0.08f
  private const val TOUCHING = 0.045f
  /** Accanto al numero: quanto resta dentro la sua riga. */
  private const val NUMBER_INSET = 0.055f
  /** Quanto sta piu' giu' del punto piu' alto dell'arco: li' ci sono l'ora e le icone di Android. */
  private const val ABOVE = 0.015f
}
