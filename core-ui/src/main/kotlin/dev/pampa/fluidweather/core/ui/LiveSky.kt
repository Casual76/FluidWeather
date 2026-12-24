package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourAround
import dev.pampa.fluidweather.core.model.hourContaining
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

/*
 * Ondata 2c-2 · «Cielo vivo»: tutto cio' che decide lo shader del cielo, in funzioni pure.
 *
 * Lo shader ([LiveSkyShader]) disegna e basta. Quanta nuvola, da dove viene la luce e di che colore, quanto piove e
 * quanto pende la pioggia col vento, quale cielo per l'ora che il dito guarda sul grafico: si decide qui, in Kotlin,
 * senza un pixel, e si prova in `LiveSkyUniformsTest` e `LiveSkyMotionAndTimelineTest`.
 *
 * **La geografia della tela.** La scena guarda verso l'equatore e mette l'est a sinistra: e' la scelta di [Celestial],
 * che fa sorgere il sole a sinistra e tramontare a destra in tutti e due gli emisferi. Il vento e la luce la seguono,
 * cosi' un vento da ovest porta la pioggia verso sinistra (verso est) come porta il sole verso destra. La scena e'
 * un luogo fisico, non un testo: in RTL non si specchia, come non si specchiava il Canvas.
 */

// ------------------------------------------------------------------------------------------------
// Il vento
// ------------------------------------------------------------------------------------------------

/**
 * Il vento sulla tela del cielo vivo.
 *
 * @property eastwardMs u = −v·sin(dir), la componente verso est, in m/s.
 * @property northwardMs w = −v·cos(dir), la componente verso nord, in m/s: sta lungo lo sguardo, non pende niente.
 * @property rainSlant di quanto si sposta di lato una goccia per ogni unita' che scende (+ verso destra).
 * @property snowSlant lo stesso per i fiocchi, che cadono piano e vanno molto piu' di traverso.
 * @property cloudDrift la deriva delle nuvole, in larghezze di tela al secondo (+ verso destra).
 * @property gust da 0 a 1, quanto le raffiche fanno respirare la pendenza.
 */
@Immutable
data class LiveSkyWind(
  val eastwardMs: Float,
  val northwardMs: Float,
  val rainSlant: Float,
  val snowSlant: Float,
  val cloudDrift: Float,
  val gust: Float,
) {
  /**
   * Nessun vento che sposti qualcosa: niente pendenza, niente raffiche, la deriva di sempre. Si confronta coi numeri e
   * non con `equals`, perche' un vento misurato a zero da' componenti −0.0f, che per una data class sono diverse da 0.0f.
   */
  val isCalm: Boolean
    get() = eastwardMs == 0f && northwardMs == 0f && rainSlant == 0f && snowSlant == 0f && gust == 0f &&
      cloudDrift == LiveSkyWindPolicy.DEFAULT_DRIFT

  companion object {
    /** Nessun vento noto: le gocce scendono dritte e le nuvole vanno piano verso destra, come nel Canvas. */
    val Calm = LiveSkyWind(0f, 0f, 0f, 0f, LiveSkyWindPolicy.DEFAULT_DRIFT, 0f)
  }
}

object LiveSkyWindPolicy {

  /** La velocita' di caduta di una goccia media, in m/s: il rapporto col vento e' la pendenza. */
  const val RAIN_FALL_MS = 6.5f

  /** Un fiocco cade a poco piu' di un metro al secondo. */
  const val SNOW_FALL_MS = 1.2f

  /** Oltre i 31° la pioggia smette di sembrare pioggia e sembra un disegno: e' il tetto. */
  const val MAX_RAIN_SLANT = 0.6f

  /** La neve in bufera va di traverso, ma resta neve che cade. */
  const val MAX_SNOW_SLANT = 1.1f

  /** La deriva delle nuvole senza vento noto: un centesimo di tela ogni quattro secondi. */
  const val DEFAULT_DRIFT = 0.0025f

  /** Il tetto della deriva: in una burrasca le nuvole corrono, ma non attraversano lo schermo in un minuto e mezzo. */
  const val MAX_DRIFT = 0.012f

  private const val DRIFT_PER_MS = 0.0006f

  /** Sotto questa componente est-ovest il verso della deriva non vuol dire niente. */
  private const val CALM_MS = 0.3f

  /**
   * Il vento meteorologico ([directionFromDegrees] e' da dove *viene*, in gradi da nord) sulla tela. Numeri non finiti
   * o negativi valgono «non lo so»: senza velocita' e' [LiveSkyWind.Calm], senza direzione nessuna pendenza inventata.
   */
  fun of(speedKmh: Double?, gustKmh: Double?, directionFromDegrees: Double?): LiveSkyWind {
    val speed = speedKmh?.takeIf { it.isFinite() && it >= 0.0 } ?: return LiveSkyWind.Calm
    val gust = gustKmh?.takeIf { it.isFinite() && it >= 0.0 }
      ?.let { ((it - speed) / (speed + 10.0)).coerceIn(0.0, 1.0).toFloat() }
      ?: 0f
    val direction = directionFromDegrees?.takeIf { it.isFinite() }
      ?: return LiveSkyWind(0f, 0f, 0f, 0f, DEFAULT_DRIFT, gust)
    val v = speed / 3.6
    val radians = Math.toRadians(direction)
    val u = (-v * sin(radians)).toFloat()
    val w = (-v * cos(radians)).toFloat()
    // L'est e' a sinistra: la componente che attraversa la tela verso destra e' −u.
    val across = -u
    val drift = if (abs(u) < CALM_MS) DEFAULT_DRIFT else sign(across) * min(MAX_DRIFT, DEFAULT_DRIFT + DRIFT_PER_MS * abs(u))
    return LiveSkyWind(
      eastwardMs = u,
      northwardMs = w,
      rainSlant = (across / RAIN_FALL_MS).coerceIn(-MAX_RAIN_SLANT, MAX_RAIN_SLANT),
      snowSlant = (across / SNOW_FALL_MS).coerceIn(-MAX_SNOW_SLANT, MAX_SNOW_SLANT),
      cloudDrift = drift,
      gust = gust,
    )
  }

  /** Il vento di un'ora fusa: velocita' e raffica fuse, la direzione del provider col peso maggiore. */
  fun of(hour: FusedHour?): LiveSkyWind {
    if (hour == null) return LiveSkyWind.Calm
    return of(
      hour.values[FusionVariables.WIND_SPEED]?.value,
      hour.values[FusionVariables.WIND_GUST]?.value,
      hour.windDirectionDeg,
    )
  }
}

// ------------------------------------------------------------------------------------------------
// La precipitazione
// ------------------------------------------------------------------------------------------------

/**
 * Quanto viene giu' e di che cosa.
 *
 * @property intensity da 0 a 1: la frazione di celle con una goccia o un fiocco.
 * @property snow 0 pioggia, 1 neve, 0,5 nevischio (gocce e fiocchi insieme).
 */
@Immutable
data class LiveSkyPrecipitation(val intensity: Float, val snow: Float) {

  /** Quanto il cielo e' da temporale, 0..1: la pioggia, piu' e' forte. */
  val storm: Float get() = intensity * (1f - snow)

  /** Quanto e' da nevicata, 0..1: anche poca neve imbianca il cielo. */
  val whiteness: Float get() = if (intensity <= 0f) 0f else snow * (0.45f + 0.8f * intensity).coerceAtMost(1f)

  companion object {
    val None = LiveSkyPrecipitation(0f, 0f)
  }
}

object LiveSkyPrecipitationPolicy {

  /**
   * La precipitazione da disegnare per uno stato del cielo. Passa da [SkyState.forRendering], quindi un codice di
   * pioggia che la valutazione condivisa dice asciutto non fa piovere; l'intensita' e' quella del Canvas (le gocce del
   * tipo di tempo, scalate dalla forza dell'evidenza), cosi' i due cieli piovono uguale.
   */
  fun forScene(state: SkyState): LiveSkyPrecipitation {
    val rendered = state.forRendering()
    val weight = kindWeight(rendered.kind)
    if (weight <= 0f) return LiveSkyPrecipitation.None
    val strength = rendered.atmosphere?.boundedForPainting()?.precipitationStrength ?: 1f
    val intensity = (weight * strength).coerceIn(0f, 1f)
    if (!(intensity > 0f)) return LiveSkyPrecipitation.None
    return LiveSkyPrecipitation(intensity, snowFraction(rendered.kind))
  }

  /** Le gocce di ogni tipo di tempo, in proporzione a quelle del Canvas (320 nel temporale = 1). */
  fun kindWeight(kind: WeatherKind?): Float = when (kind) {
    WeatherKind.DRIZZLE -> 0.28f
    WeatherKind.RAIN -> 0.53f
    WeatherKind.SLEET -> 0.44f
    WeatherKind.HEAVY_RAIN -> 0.94f
    WeatherKind.THUNDERSTORM -> 1f
    WeatherKind.SNOW -> 0.41f
    WeatherKind.HEAVY_SNOW -> 0.72f
    else -> 0f
  }

  fun snowFraction(kind: WeatherKind?): Float = when (kind) {
    WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> 1f
    WeatherKind.SLEET -> 0.5f
    else -> 0f
  }
}

// ------------------------------------------------------------------------------------------------
// La luce
// ------------------------------------------------------------------------------------------------

/**
 * Da dove arriva la luce sulle nuvole, quanta e di che colore.
 *
 * @property x dove sta la luce sulla tela, da 0 (sinistra, est) a 1 (destra, ovest). Puo' uscire.
 * @property y dove sta in altezza, da 0 (in cima) in giu', nello spazio dell'arco di [Celestial] (0,10–0,46):
 *   sotto l'orizzonte va oltre, e la luce arriva da sotto le nuvole.
 * @property backlight +1 la luce sta oltre le nuvole (controluce, il bordo d'argento), −1 alle spalle di chi guarda.
 * @property power 0 notte senza luna, 1 pieno giorno.
 */
@Immutable
data class LiveSkyLight(val x: Float, val y: Float, val backlight: Float, val power: Float, val tint: Color)

object LiveSkyLighting {

  /** La luna piena illumina le nuvole, ma poco: un quinto del sole basso. */
  const val MOON_MAX_POWER = 0.22f

  /** Fin qui sotto l'orizzonte il sole accende ancora le pance delle nuvole (crepuscolo nautico). */
  private const val UNDERLIGHT_FLOOR_DEG = -8.0

  private const val ARC_TOP = 0.10f
  private const val ARC_BOTTOM = 0.46f

  /**
   * La luce del cielo vivo. Il sole disegnato ([body] di tipo SUN, da [Celestial]) comanda la posizione; sotto
   * l'orizzonte, fino al crepuscolo nautico, conta il sole vero ([sunAltitudeDegrees], [sunAzimuthDegrees]) anche
   * se la luna e' su; poi resta la luna, o il buio. L'azimut con la [latitude] dice se l'astro sta oltre le nuvole o
   * alle spalle: la scena guarda verso l'equatore.
   */
  fun of(body: CelestialBody?, sunAltitudeDegrees: Double?, sunAzimuthDegrees: Double?, latitude: Double?): LiveSkyLight {
    val altitude = sunAltitudeDegrees?.takeIf { it.isFinite() }
    val azimuth = sunAzimuthDegrees?.takeIf { it.isFinite() }
    if (body != null && body.kind == CelestialBody.Kind.SUN) {
      val alt = body.altitudeDegrees.takeIf { it.isFinite() } ?: altitude ?: 45.0
      return LiveSkyLight(body.x, body.y, backlight(azimuth, alt, latitude), sunPower(alt), sunTint(alt))
    }
    if (altitude != null && altitude > UNDERLIGHT_FLOOR_DEG) {
      // Il sole senza disco: una luce dove starebbe, a est o a ovest, e sotto l'orizzonte da sotto le nuvole.
      val x = azimuth?.let { (0.5 - 0.38 * sin(Math.toRadians(it))).toFloat() } ?: 0.5f
      val y = if (altitude < 0.0) {
        ARC_BOTTOM + (-altitude / 6.0).toFloat() * 0.3f
      } else {
        ARC_BOTTOM - (altitude / 60.0).coerceIn(0.0, 1.0).toFloat() * (ARC_BOTTOM - ARC_TOP)
      }
      return LiveSkyLight(x, y, backlight(azimuth, altitude, latitude), sunPower(altitude), sunTint(altitude))
    }
    if (body != null && body.kind == CelestialBody.Kind.MOON) {
      val lit = body.illuminated.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
      val high = smoothstep(0.0, 15.0, body.altitudeDegrees)
      return LiveSkyLight(body.x, body.y, 0f, MOON_MAX_POWER * lit * high, SkyPalette.MoonHalo)
    }
    return LiveSkyLight(0.5f, -0.2f, 0f, 0f, SkyPalette.MoonHalo)
  }

  /** Zero sotto i −7°, pieno sopra i 12°: il sole basso c'e' ma e' filtrato da tutta l'aria. */
  private fun sunPower(altitude: Double): Float = smoothstep(-7.0, 12.0, altitude)

  /** Lo stesso calore del disco di [CelestialPainter]: bianco caldo in alto, arancio basso. */
  private fun sunTint(altitude: Double): Color {
    val warmth = (1.0 - (altitude / 25.0).coerceIn(0.0, 1.0)).toFloat()
    return when {
      warmth <= 0f -> SkyPalette.SunGlowHigh
      warmth >= 1f -> SkyPalette.SunGlowLow
      else -> lerp(SkyPalette.SunGlowHigh, SkyPalette.SunGlowLow, warmth)
    }
  }

  private fun backlight(azimuth: Double?, altitude: Double, latitude: Double?): Float {
    if (azimuth == null || latitude == null || !latitude.isFinite()) return 0f
    val facing = if (latitude >= 0.0) 180.0 else 0.0
    val value = cos(Math.toRadians(azimuth - facing)) * cos(Math.toRadians(altitude.coerceIn(-90.0, 90.0)))
    return value.toFloat().coerceIn(-1f, 1f)
  }

  private fun smoothstep(edge0: Double, edge1: Double, x: Double): Float {
    if (!x.isFinite()) return 0f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
    return (t * t * (3.0 - 2.0 * t)).toFloat()
  }
}

// ------------------------------------------------------------------------------------------------
// La tinta
// ------------------------------------------------------------------------------------------------

/**
 * I colori dello shader, tutti da [SkyPalette] (i crepuscoli continui di `atAltitude` e l'atmosfera condivisa).
 *
 * @property hazeAmount da 0 a 1, il velo: nebbia, pioggia o neve forte (l'aria umida sta gia' nel gradiente).
 * @property headerVeil da 0 a 1, quanto si smorzano le nuvole chiare sotto la testata (il testo bianco).
 * @property textShade per cosa si moltiplicano le nuvole dietro il testo bianco dichiarato ([TextOnSky.shade]).
 * @property textHaze la foschia dietro quel testo, e [textDrop] le gocce.
 * @property textRelief quanto chiaroscuro resta li' alle nuvole ([TextOnSky.relief]).
 */
@Immutable
data class LiveSkyTint(
  val cloudLit: Color,
  val cloudShadow: Color,
  val haze: Color,
  val drop: Color,
  val hazeAmount: Float,
  val headerVeil: Float,
  val textShade: Color,
  val textHaze: Color,
  val textDrop: Color,
  val textRelief: Float,
)

object LiveSkyTinting {

  private val DropBase = Color(0xFFDCE7F3)

  /** Il colore delle gocce, qui e nel Canvas. */
  internal fun drop(sky: SkyPalette.Sky): Color = lerp(DropBase, sky.hazeColor, 0.3f)

  /** La nebbia: un velo forte, a bande. */
  private const val FOG_HAZE = 0.5f

  /** Il velo di una nevicata, che imbianca l'orizzonte, e quello di una pioggia, che lo spegne. */
  private const val SNOW_HAZE = 0.45f
  private const val RAIN_HAZE = 0.12f

  /** Sopra questa luminanza la faccia delle nuvole comincia a togliere contrasto al testo bianco. */
  private const val BRIGHT_CLOUD = 0.55f

  /** Il velo piu' forte: le nuvole bianche sotto la testata restano nuvole, appena piu' grigie. */
  private const val MAX_HEADER_VEIL = 0.3f

  fun of(sky: SkyPalette.Sky, state: SkyState, precipitation: LiveSkyPrecipitation): LiveSkyTint {
    val rendered = state.forRendering()
    val atmosphere = rendered.atmosphere?.boundedForPainting()
    val fog = if (rendered.kind == WeatherKind.FOG) FOG_HAZE else 0f
    // Lo stesso velo del Canvas per le precipitazioni forti, scalato dalla forza dell'evidenza.
    val veil = if (precipitation.intensity > 0f) {
      precipitationVeil(rendered.kind) * (atmosphere?.precipitationStrength ?: 1f)
    } else {
      0f
    }
    // La foschia dell'aria umida e' gia' nel gradiente ([SkyPalette.sky] la mette verso l'orizzonte): ripeterla qui la
    // stenderebbe anche sotto il testo della testata, dove il Canvas non l'ha mai messa.
    val hazeAmount = maxOf(fog, veil, precipitation.whiteness * SNOW_HAZE, precipitation.storm * RAIN_HAZE).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val lit = luminance(sky.cloudColor)
    val headerVeil = ((lit - BRIGHT_CLOUD) / (1f - BRIGHT_CLOUD)).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val drop = drop(sky)
    return LiveSkyTint(
      cloudLit = sky.cloudColor,
      cloudShadow = sky.cloudShadow,
      haze = sky.hazeColor,
      drop = drop,
      hazeAmount = hazeAmount,
      headerVeil = headerVeil * MAX_HEADER_VEIL,
      textShade = TextOnSky.shade(sky),
      textHaze = TextOnSky.shaded(sky, sky.hazeColor),
      textDrop = TextOnSky.shaded(sky, drop),
      textRelief = TextOnSky.relief(precipitation.storm),
    )
  }

  /** La luminanza con i pesi di Rec. 709 sui valori sRGB: la stessa formula dello shader. */
  fun luminance(color: Color): Float = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue

  /**
   * La luminanza piu' alta che una nuvola del cielo vivo puo' avere sotto la testata: lo shader taglia ogni nuvola
   * (anche quella scaldata dal sole) alla luminanza della faccia al sole, smorzata del velo.
   */
  fun headerCloudPeak(tint: LiveSkyTint): Float = luminance(tint.cloudLit) * (1f - tint.headerVeil)

  /** La stessa misura per il Canvas di oggi: la cima di un cumulo e' piena, del colore della faccia al sole. */
  fun canvasHeaderCloudPeak(sky: SkyPalette.Sky): Float = luminance(sky.cloudColor)

  private fun precipitationVeil(kind: WeatherKind?): Float = when (kind) {
    WeatherKind.HEAVY_RAIN -> 0.10f
    WeatherKind.THUNDERSTORM -> 0.12f
    WeatherKind.HEAVY_SNOW -> 0.16f
    WeatherKind.SNOW -> 0.07f
    else -> 0f
  }
}

// ------------------------------------------------------------------------------------------------
// Le uniform
// ------------------------------------------------------------------------------------------------

/**
 * Tutte le uniform del cielo vivo tranne il tempo e la tela: un oggetto per ogni cambio di cielo, mai uno per
 * fotogramma. Il disegno le scrive interpolando fra due di questi ([lerp]) senza costruirne di nuovi.
 *
 * @property detail le ottave delle nuvole (5 o 3); @property layers i piani di pioggia o neve (3 o 2).
 */
@Immutable
data class LiveSkyUniforms(
  val cover: Float,
  val cloudDepth: Float,
  val cloudDrift: Float,
  val precipitation: Float,
  val snow: Float,
  val rainSlant: Float,
  val snowSlant: Float,
  val gust: Float,
  val lightX: Float,
  val lightY: Float,
  val backlight: Float,
  val lightPower: Float,
  val lightTint: Color,
  val cloudLit: Color,
  val cloudShadow: Color,
  val haze: Color,
  val drop: Color,
  val hazeAmount: Float,
  val headerVeil: Float,
  val textShade: Color,
  val textHaze: Color,
  val textDrop: Color,
  val textRelief: Float,
  /** Dov'e' l'astro nell'arco di [Celestial], e quanto le nuvole gli fanno posto (0..1). */
  val bodyX: Float,
  val bodyY: Float,
  val gap: Float,
  val detail: Float,
  val layers: Float,
) {

  /** C'e' qualcosa che si muove: senza, il cielo vivo e' un fotogramma solo e il ciclo non parte. */
  val hasMotion: Boolean
    get() = cover > MOTION_EPSILON || precipitation > MOTION_EPSILON || hazeAmount >= FOG_MOTION

  /**
   * Quanto puo' coprire al piu' una nuvola all'altezza [y] della tela: la fine dello shader, per chi mette un velo sotto il testo
   * e deve sapere fin dove arrivano.
   */
  fun cloudReach(y: Float): Float {
    if (cover <= MOTION_EPSILON) return 0f
    val closed = closed(cover)
    val far = smoothstep(0.28f, 0.85f, y)
    return cloudFade(y - THICKEST * 0.5f * (1f - far * (1f - closed)), closed)
  }

  companion object {

    /** Di quanto il cuore piu' denso di una nuvola supera la sua densita' media. */
    private const val THICKEST = 0.35f

    /** Quanto il cielo e' chiuso, 0..1: da qui in su le nuvole sono una coltre continua. Come `closed` nello shader. */
    internal fun closed(cover: Float): Float = smoothstep(0.62f, 0.86f, cover)

    /** Come le nuvole si sciolgono verso l'orizzonte: la coltre scende fino in fondo. Come nello shader. */
    internal fun cloudFade(y: Float, closed: Float): Float = 1f - smoothstep(0.34f, 0.86f + 0.34f * closed, y)

    private fun smoothstep(from: Float, to: Float, x: Float): Float = ((x - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

    /** Pioggia, neve e coperto hanno il loro banco di nuvole, come nel Canvas, qualunque copertura dica il dato. */
    const val WET_COVER_FLOOR = 0.75f

    private const val MOTION_EPSILON = 0.001f

    private const val STORM_DIMS = 0.75f

    /** Le bande della nebbia scorrono: sopra questo velo il cielo ha ancora qualcosa da muovere. */
    private const val FOG_MOTION = 0.3f

    /**
     * Le uniform per uno stato del cielo gia' pronto per il disegno ([SkyState.forRendering]) e la sua tavolozza.
     * [body] e [sunAzimuthDegrees] danno la luce, [wind] la pendenza e la deriva, [quality] (dal [SceneBudget]) il
     * dettaglio. Ne escono solo numeri finiti.
     */
    fun of(
      sky: SkyPalette.Sky,
      state: SkyState,
      body: CelestialBody?,
      sunAzimuthDegrees: Double?,
      wind: LiveSkyWind,
      quality: SceneQuality,
    ): LiveSkyUniforms {
      val rendered = state.forRendering()
      val atmosphere = rendered.atmosphere?.boundedForPainting()
      val precipitation = LiveSkyPrecipitationPolicy.forScene(rendered)
      val light = LiveSkyLighting.of(body, rendered.sunAltitudeDegrees, sunAzimuthDegrees, rendered.latitude)
      val tint = LiveSkyTinting.of(sky, rendered, precipitation)
      val full = quality == SceneQuality.FULL
      val drift = if (wind.isCalm) {
        LiveSkyWindPolicy.DEFAULT_DRIFT * (atmosphere?.windSpeedFactor ?: 1f)
      } else {
        wind.cloudDrift
      }
      return LiveSkyUniforms(
        cover = coverOf(rendered, atmosphere),
        cloudDepth = unit(atmosphere?.cloudDepth ?: sky.gloom),
        cloudDrift = finite(drift),
        precipitation = unit(precipitation.intensity),
        snow = unit(precipitation.snow),
        rainSlant = finite(wind.rainSlant),
        snowSlant = finite(wind.snowSlant),
        gust = unit(wind.gust),
        lightX = finite(light.x),
        lightY = finite(light.y),
        backlight = finite(light.backlight).coerceIn(-1f, 1f),
        // Sotto un temporale il sole non scalda le nuvole.
        lightPower = unit(light.power * (1f - STORM_DIMS * precipitation.storm)),
        lightTint = light.tint,
        cloudLit = tint.cloudLit,
        cloudShadow = tint.cloudShadow,
        haze = tint.haze,
        drop = tint.drop,
        hazeAmount = unit(tint.hazeAmount),
        headerVeil = unit(tint.headerVeil),
        textShade = tint.textShade,
        textHaze = tint.textHaze,
        textDrop = tint.textDrop,
        textRelief = unit(tint.textRelief),
        bodyX = finite(body?.x ?: 0f),
        bodyY = finite(body?.y ?: 0f),
        gap = if (body == null) 0f else gapOf(rendered.kind),
        detail = if (full) 5f else 3f,
        layers = if (full) 3f else 2f,
      )
    }

    /** Da [a] a [b]: diritto, componente per componente; fuori da 0..1 si resta agli estremi. */
    fun lerp(a: LiveSkyUniforms, b: LiveSkyUniforms, t: Float): LiveSkyUniforms {
      if (!(t > 0f)) return a
      if (t >= 1f) return b
      return LiveSkyUniforms(
        cover = mix(a.cover, b.cover, t),
        cloudDepth = mix(a.cloudDepth, b.cloudDepth, t),
        cloudDrift = mix(a.cloudDrift, b.cloudDrift, t),
        precipitation = mix(a.precipitation, b.precipitation, t),
        snow = mix(a.snow, b.snow, t),
        rainSlant = mix(a.rainSlant, b.rainSlant, t),
        snowSlant = mix(a.snowSlant, b.snowSlant, t),
        gust = mix(a.gust, b.gust, t),
        lightX = mix(a.lightX, b.lightX, t),
        lightY = mix(a.lightY, b.lightY, t),
        backlight = mix(a.backlight, b.backlight, t),
        lightPower = mix(a.lightPower, b.lightPower, t),
        lightTint = mix(a.lightTint, b.lightTint, t),
        cloudLit = mix(a.cloudLit, b.cloudLit, t),
        cloudShadow = mix(a.cloudShadow, b.cloudShadow, t),
        haze = mix(a.haze, b.haze, t),
        drop = mix(a.drop, b.drop, t),
        hazeAmount = mix(a.hazeAmount, b.hazeAmount, t),
        headerVeil = mix(a.headerVeil, b.headerVeil, t),
        textShade = Color(
          shadeBetween(a.cloudLit.red, a.textShade.red, b.cloudLit.red, b.textShade.red, t),
          shadeBetween(a.cloudLit.green, a.textShade.green, b.cloudLit.green, b.textShade.green, t),
          shadeBetween(a.cloudLit.blue, a.textShade.blue, b.cloudLit.blue, b.textShade.blue, t),
        ),
        textHaze = mix(a.textHaze, b.textHaze, t),
        textDrop = mix(a.textDrop, b.textDrop, t),
        textRelief = mix(a.textRelief, b.textRelief, t),
        bodyX = mix(a.bodyX, b.bodyX, t),
        bodyY = mix(a.bodyY, b.bodyY, t),
        gap = mix(a.gap, b.gap, t),
        detail = mix(a.detail, b.detail, t),
        layers = mix(a.layers, b.layers, t),
      )
    }

    /**
     * L'ombra di un canale delle nuvole dietro il testo, a meta' fra due cieli: quella che porta a meta' strada le nuvole gia' in
     * ombra. Interpolando la faccia e l'ombra ognuna per conto suo, nel passaggio il loro prodotto era piu' chiaro dei due estremi.
     */
    internal fun shadeBetween(litA: Float, shadeA: Float, litB: Float, shadeB: Float, t: Float): Float {
      val lit = mix(litA, litB, t)
      return if (lit <= 0f) 1f else (mix(litA * shadeA, litB * shadeB, t) / lit).coerceAtMost(1f)
    }

    /**
     * Con poche nuvole il sole e la luna si vedono sempre: intorno a loro le nuvole si diradano. Il sereno di nuvole non ne ha, ma il
     * varco e' gia' li' quando arrivano.
     */
    internal fun gapOf(kind: WeatherKind?): Float =
      if (kind == WeatherKind.CLEAR || kind == WeatherKind.MOSTLY_CLEAR || kind == WeatherKind.PARTLY_CLOUDY) 1f else 0f

    /** Un cielo con poche nuvole non e' mai una coltre, qualunque copertura dica il dato: sotto questa [closed] e' zero. */
    const val OPEN_COVER_CEILING = 0.62f

    /**
     * La copertura da disegnare. Segue il Canvas nelle sue scelte: il sereno, la nebbia e un tempo sconosciuto non
     * hanno nuvole; pioggia, neve e coperto hanno almeno il loro banco, e poco nuvoloso non si chiude. Sotto il 10% non c'e' nuvola da disegnare.
     */
    internal fun coverOf(state: SkyState, atmosphere: SkyAtmosphere?): Float {
      val kind = state.kind
      if (kind == null || kind == WeatherKind.CLEAR || kind == WeatherKind.UNKNOWN || kind == WeatherKind.FOG) return 0f
      val raw = atmosphere?.cloudCoverage
        ?: (state.cloudCoverPercent?.takeIf { it.isFinite() } ?: SkyPalette.defaultCover(kind)).div(100.0).toFloat()
      val visible = unit((raw - 0.1f) / 0.9f)
      val floor = when (kind) {
        WeatherKind.MOSTLY_CLEAR -> 0.08f
        WeatherKind.PARTLY_CLOUDY -> 0.25f
        else -> WET_COVER_FLOOR
      }
      return maxOf(visible, floor).coerceAtMost(if (gapOf(kind) > 0f) OPEN_COVER_CEILING else 1f)
    }

    private fun unit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    // `+ 0f` porta -0.0 a +0.0: le uniform sono data class confrontate con Float.compare, e un -0.0 farebbe ripartire
    // la transizione verso un cielo identico.
    private fun finite(value: Float): Float = if (value.isFinite()) value + 0f else 0f
    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    private fun mix(a: Color, b: Color, t: Float): Color =
      Color(mix(a.red, b.red, t), mix(a.green, b.green, t), mix(a.blue, b.blue, t), mix(a.alpha, b.alpha, t))
  }
}

// ------------------------------------------------------------------------------------------------
// Il passo e le transizioni
// ------------------------------------------------------------------------------------------------

/** Che cosa sta cambiando il cielo: il meteo, il dito sul grafico orario, o il ritorno ad «adesso». */
enum class SkyTransition { WEATHER, SCRUB, RELEASE }

object LiveSkyMotion {

  /** Il cielo non insegue i 120 Hz: mai piu' di un fotogramma ogni 16 ms. */
  const val MIN_FRAME_MILLIS = 16L

  /** Lo scrub ritinge quasi subito: il cielo segue il dito, non lo rincorre. */
  const val SCRUB_MILLIS = 160

  /** Il ritorno ad adesso: morbido, ma breve. */
  const val RELEASE_MILLIS = 900

  /** Il meteo che cambia: la stessa dissolvenza di sempre del Canvas. */
  const val WEATHER_MILLIS = 1200

  /**
   * Il passo fra due fotogrammi del cielo vivo, in ms; 0 = fotogramma fisso, nessun ciclo. E' il passo del
   * [SceneBudget] (33, 50, 67 ms) quando la scena puo' muoversi ([sceneMotionAllowed]: non ferma per il budget, niente
   * movimento ridotto, visibile e in primo piano) e c'e' qualcosa da muovere; altrimenti fermo.
   */
  fun frameIntervalMillis(
    quality: SceneQuality,
    budgetIntervalMillis: Long,
    decorativeMotion: Boolean,
    running: Boolean,
    resumed: Boolean,
    hasMotion: Boolean,
  ): Long {
    if (!sceneMotionAllowed(quality, decorativeMotion, running, resumed)) return 0L
    if (budgetIntervalMillis <= 0L || !hasMotion) return 0L
    return budgetIntervalMillis.coerceAtLeast(MIN_FRAME_MILLIS)
  }

  /** L'ultimo fotogramma chiesto dalle animazioni d'ambiente: il cielo e le icone tengono lo stesso battito. */
  class Beat {
    var atNanos: Long = 0L

    /** Il passo di chi l'ha chiesto. */
    internal var stepNanos: Long = Long.MAX_VALUE

    /** Se il battito aspetta ancora che la finestra lo disegni. */
    private var waiting = false
    private var windowNanos = 0L

    /** Gli ultimi due fotogrammi che la finestra ha disegnato per qualcun altro. */
    private var otherNanos = 0L
    private var otherBeforeNanos = 0L

    /** Se si sta aspettando qualcun altro, e l'ultima volta che e' successo. */
    private var holding = false
    private var heldNanos = -HOLD_AGAIN_NANOS

    internal fun take(now: Long, step: Long) {
      atNanos = now
      stepNanos = step
      waiting = true
      holding = false
    }

    /** La finestra disegna il fotogramma di [nanos]; chi la ascolta puo' essere piu' d'uno. */
    fun drawn(nanos: Long) {
      if (nanos == windowNanos) return
      windowNanos = nanos
      if (waiting) {
        waiting = false
        return
      }
      otherBeforeNanos = otherNanos
      otherNanos = nanos
    }

    /**
     * Se conviene aspettare chi disegna gia', piu' o meno al nostro passo: la perla di Aria respira a trenta con un orologio
     * suo, e trenta suoi piu' trenta nostri fanno sessanta. Si salta un fotogramma, e da li' si va insieme. Una volta al secondo
     * e non di piu': chi disegna a ogni vsync (uno scorrimento), visto fra un nostro fotogramma e l'altro, sembra lo stesso.
     */
    internal fun holds(now: Long, step: Long): Boolean {
      if (!holding && now - heldNanos in 0L..<HOLD_AGAIN_NANOS) return false
      val pace = otherNanos - otherBeforeNanos
      if (otherNanos <= atNanos || pace !in OTHER_PACE_NANOS..step * 3 / 2 || now - otherNanos !in 0L..<pace - EARLY_NANOS) return false
      if (!holding) heldNanos = now
      holding = true
      return true
    }
  }

  internal val sharedBeat = Beat()

  /**
   * Il prossimo fotogramma da disegnare, almeno [stepNanos] dopo [lastNanos]. In mezzo dorme: chiedere tutti i vsync per
   * scartarne tre su quattro tiene svegli processore e schermo, e sul polso e' batteria. Si sveglia un po' prima, cosi'
   * il primo vsync utile e' lo stesso di chi li guarda tutti.
   *
   * Chi condivide [beat] disegna insieme: il cielo a 30 e le icone a 30, ognuno per conto suo, farebbero 60 fotogrammi al
   * secondo. Il primo che trova passato il passo dal battito decide il fotogramma, gli altri prendono lo stesso. Chi ha un passo
   * piu' lungo entra nei fotogrammi di chi l'ha corto: aspettando il suo passo dal battito degli altri non disegnerebbe mai.
   *
   * [draw] scrive dentro il fotogramma, prima che la finestra lo disegni: scritto appena dopo, si vedrebbe solo in quello
   * seguente, che cosi' sarebbe un fotogramma in piu'.
   */
  suspend fun nextFrame(
    lastNanos: Long,
    stepNanos: Long,
    sleep: suspend (Long) -> Unit,
    frame: suspend ((Long) -> Boolean) -> Boolean,
    beat: Beat = sharedBeat,
    draw: (Long) -> Unit = {},
  ): Long {
    val nap = stepNanos / 1_000_000L - WAKE_EARLY_MILLIS
    if (nap > 0L) sleep(nap)
    var drawn = 0L
    while (!frame { now ->
        val early = now - lastNanos < stepNanos || (now > beat.atNanos && now - beat.atNanos < minOf(stepNanos, beat.stepNanos))
        val due = !early && (now == beat.atNanos || !beat.holds(now, stepNanos))
        if (due) {
          drawn = now
          beat.take(now, stepNanos)
          draw(now)
        }
        due
      }
    ) Unit
    return drawn
  }

  /** Sotto questo ritmo non e' un respiro: e' qualcosa che si muove davvero. */
  private const val OTHER_PACE_NANOS = 25_000_000L

  /** Un vsync puo' cadere un po' prima del previsto. */
  private const val EARLY_NANOS = 4_000_000L

  private const val HOLD_AGAIN_NANOS = 1_000_000_000L
  private const val WAKE_EARLY_MILLIS = 8L

  /**
   * Se il ciclo dei fotogrammi deve girare per cio' che c'e' in cielo: il cielo d'arrivo si muove, o il passaggio e' in
   * corso e quello di partenza si muoveva (la pioggia che sfuma verso il sereno continua a cadere finche' sfuma).
   */
  fun needsMotion(targetHasMotion: Boolean, fromHasMotion: Boolean, transitioning: Boolean): Boolean =
    targetHasMotion || (transitioning && fromHasMotion)

  fun transition(previewing: Boolean, wasPreviewing: Boolean): SkyTransition = when {
    previewing -> SkyTransition.SCRUB
    wasPreviewing -> SkyTransition.RELEASE
    else -> SkyTransition.WEATHER
  }

  /**
   * Se un passaggio si anima. Il meteo come sempre, solo a scena viva; lo scrub e il ritorno ad adesso anche a cielo
   * in pausa (la griglia scorsa, il foglio aperto a meta'), perche' li ha chiesti il dito. Mai col movimento ridotto,
   * a scena ferma per il budget o fuori dal ciclo di vita.
   */
  fun transitionAnimated(
    transition: SkyTransition,
    sceneAnimated: Boolean,
    quality: SceneQuality,
    decorativeMotion: Boolean,
    resumed: Boolean,
  ): Boolean {
    if (!decorativeMotion || quality == SceneQuality.STATIC || !resumed) return false
    return when (transition) {
      SkyTransition.WEATHER -> sceneAnimated
      SkyTransition.SCRUB, SkyTransition.RELEASE -> true
    }
  }

  /** La durata del passaggio, 0 = istantaneo. */
  fun transitionMillis(transition: SkyTransition, animated: Boolean): Int {
    if (!animated) return 0
    return when (transition) {
      SkyTransition.WEATHER -> WEATHER_MILLIS
      SkyTransition.SCRUB -> SCRUB_MILLIS
      SkyTransition.RELEASE -> RELEASE_MILLIS
    }
  }
}

/**
 * Il tempo del cielo vivo.
 *
 * Due problemi che il Canvas non aveva. Il primo: il tempo che cresce perde precisione in un `float` dello shader (a
 * un'ora la pioggia si sposta di mezzo pixel alla volta), quindi lo shader riceve un tempo che ricomincia ogni
 * [PERIOD_SECONDS], e tutto cio' che si muove gira un numero intero di volte in quel periodo: al giro non salta niente.
 * Il secondo: la posizione delle nuvole non puo' essere `tempo × vento`, perche' un vento nuovo (un'ora scelta col dito)
 * le farebbe saltare di schermi interi. Si integra: ogni fotogramma aggiunge la sua strada.
 *
 * Non e' uno stato di Compose: vive nel disegno, cambia solo quando il disegno avanza, e non costruisce oggetti.
 */
class LiveSkyClock {

  private var lastSeconds = Float.NaN
  private var shift = 0.0

  /**
   * Quanto si sono spostate le nuvole, in larghezze di tela, al tempo di scena [seconds] con la deriva [drift].
   * Il primo fotogramma fissa l'origine; un fotogramma fermo, un salto all'indietro o una pausa oltre il secondo non
   * spostano niente.
   */
  fun cloudShift(seconds: Float, drift: Float): Float {
    val last = lastSeconds
    lastSeconds = seconds
    if (!last.isNaN() && seconds.isFinite() && drift.isFinite()) {
      val step = seconds - last
      if (step > 0f && step <= MAX_STEP_SECONDS) shift = (shift + drift * step) % WRAP_WIDTHS
    }
    return shift.toFloat()
  }

  companion object {

    /** Il periodo del tempo dello shader: deve restare uguale a `PERIOD` nella sorgente AGSL. */
    const val PERIOD_SECONDS = 120f

    private const val MAX_STEP_SECONDS = 1f

    /** Dopo mille larghezze di tela (quasi un giorno di burrasca a schermo acceso) la deriva ricomincia. */
    private const val WRAP_WIDTHS = 1000.0

    /** Il tempo di scena dentro il periodo dello shader. */
    fun shaderSeconds(seconds: Float): Float {
      if (!seconds.isFinite() || seconds <= 0f) return 0f
      return seconds % PERIOD_SECONDS
    }
  }
}

// ------------------------------------------------------------------------------------------------
// Shader o Canvas
// ------------------------------------------------------------------------------------------------

enum class SkyRenderPath { SHADER, CANVAS }

object LiveSkyRenderPath {

  /**
   * Lo shader solo dove il cielo vivo e' chiesto (la Home) e c'e' davvero: sotto Android 13, o se il compilatore del
   * dispositivo rifiuta la sorgente, `rememberFluidRuntimeShader` da' null e resta il Canvas di sempre, intatto. Se il
   * cielo vivo ha gia' fallito una volta in questo processo ([failed]), resta il Canvas per sempre.
   */
  fun choose(liveSky: Boolean, shaderAvailable: Boolean, failed: Boolean = false): SkyRenderPath =
    if (liveSky && shaderAvailable && !failed) SkyRenderPath.SHADER else SkyRenderPath.CANVAS
}

// ------------------------------------------------------------------------------------------------
// Il cielo nel tempo
// ------------------------------------------------------------------------------------------------

/** Il cielo di un istante: lo stato da dipingere e il suo vento. */
@Immutable
data class LiveSkyMoment(val atMillis: Long, val state: SkyState, val wind: LiveSkyWind)

/**
 * «Il cielo nel tempo»: quale cielo per l'istante t, dalle ore fuse.
 *
 * Mentre il dito scorre il grafico orario, il cielo della Home si ritinge con l'ora scelta: il sole di quell'ora
 * (altezza vera, alba o tramonto), la copertura, la pioggia e il vento di quell'ora. E' una **anteprima chiesta**: la
 * regola del cielo di adesso (il futuro non fa piovere il presente) resta intatta, perche' questo cielo si mostra solo
 * finche' il dito lo tiene, e al rilascio torna adesso.
 */
object LiveSkyTimeline {

  private const val WET_MM_PER_HOUR = 0.1
  private const val TEN_MINUTES = 10 * 60_000L

  private val WetKinds = setOf(
    WeatherKind.DRIZZLE, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.SLEET,
    WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.THUNDERSTORM,
  )

  /** Il vento di adesso: quello dell'ora fusa entro un'ora e mezza, altrimenti calma. */
  fun windNow(hours: List<FusedHour>, nowMillis: Long): LiveSkyWind =
    LiveSkyWindPolicy.of(hours.hourAround(nowMillis))

  /**
   * Il cielo dell'istante [timeMillis], o null se non c'e' un'ora fusa entro un'ora e mezza: allora resta adesso,
   * mai un cielo inventato. Senza coordinate la fase la dice l'orologio di [zone], come fa [Celestial].
   */
  fun at(
    timeMillis: Long,
    hours: List<FusedHour>,
    latitude: Double?,
    longitude: Double?,
    zone: ZoneId,
  ): LiveSkyMoment? {
    // Il cielo di un istante e' quello della sua ora: la pioggia delle 14 cade fino alle 15.
    val hour = hours.hourContaining(timeMillis) ?: hours.hourAround(timeMillis) ?: return null
    fun value(variable: String): Double? = hour.values[variable]?.value?.takeIf { it.isFinite() }
    val rate = value(FusionVariables.PRECIPITATION)?.takeIf { it >= 0.0 }
    val wet = rate?.let { it >= WET_MM_PER_HOUR } ?: (hour.kind in WetKinds)
    val kind = kindFor(hour.kind, wet, value(FusionVariables.TEMPERATURE))
    val cloud = value(FusionVariables.CLOUD_COVER)?.takeIf { it in 0.0..100.0 }

    val lat = latitude?.takeIf { it.isFinite() }
    val lon = longitude?.takeIf { it.isFinite() }
    val altitude = if (lat != null && lon != null) SolarEphemeris.elevationDegrees(timeMillis, lat, lon) else null
    val morning = if (altitude != null && lat != null && lon != null) {
      SolarEphemeris.elevationDegrees(timeMillis + TEN_MINUTES, lat, lon) > altitude
    } else {
      null
    }
    val phase = if (lat != null && lon != null) SolarEphemeris.phaseAt(timeMillis, lat, lon) else clockPhase(timeMillis, zone)

    // La stessa regia dell'atmosfera di adesso, con l'ora scelta come se fosse appena arrivata.
    val atmosphere = SkyAtmospherePolicy.derive(
      SkyAtmosphereInput(
        nowMillis = timeMillis,
        current = SkyAtmosphereSample(
          validAtMillis = hour.timestampMillis,
          downloadedAtMillis = timeMillis,
          cloudCoverPercent = cloud,
          relativeHumidityPercent = value(FusionVariables.HUMIDITY),
          visibilityMeters = value(FusionVariables.VISIBILITY),
          windSpeedKmh = value(FusionVariables.WIND_SPEED),
          precipitationRateMmPerHour = rate,
        ),
        precipitation = if (wet) SkyPresentPrecipitation(PrecipitationState.WET, timeMillis, timeMillis, rate) else null,
      ),
    )
    val state = SkyState(
      phase = phase,
      kind = kind,
      cloudCoverPercent = cloud,
      latitude = latitude,
      longitude = longitude,
      precipitation = if (wet) PrecipitationState.WET else PrecipitationState.DRY,
      assessmentKnown = true,
      atmosphere = atmosphere,
      sunAltitudeDegrees = altitude,
      solarMorning = morning,
    )
    return LiveSkyMoment(timeMillis, state, LiveSkyWindPolicy.of(hour))
  }

  /**
   * L'istante sotto il dito: con un dito il punto, con due il secondo (la fine dell'intervallo, dove la capsula del
   * grafico arriva); al rilascio, o fuori dai punti, nessuno.
   */
  fun scrubbedInstant(range: IntRange?, times: List<Long>): Long? = range?.let { times.getOrNull(it.last) }

  /**
   * Il tipo di tempo di un'ora. Un codice di pioggia con zero millimetri e' nuvoloso; i millimetri senza un codice
   * bagnato diventano pioggia, nevischio o neve secondo la temperatura; un codice bagnato resta il suo.
   */
  private fun kindFor(kind: WeatherKind?, wet: Boolean, temperatureC: Double?): WeatherKind? {
    if (wet) {
      if (kind in WetKinds) return kind
      return when {
        temperatureC == null -> WeatherKind.RAIN
        temperatureC <= 0.5 -> WeatherKind.SNOW
        temperatureC <= 2.0 -> WeatherKind.SLEET
        else -> WeatherKind.RAIN
      }
    }
    return if (kind in WetKinds) WeatherKind.CLOUDY else kind
  }

  /** Senza coordinate: giorno dalle 7 alle 18 dell'orologio locale, come il cielo senza posizione di [Celestial]. */
  private fun clockPhase(timeMillis: Long, zone: ZoneId): DayPhase {
    val hour = Instant.ofEpochMilli(timeMillis).atZone(zone).hour
    return if (hour in 7..18) DayPhase.DAY else DayPhase.NIGHT
  }
}
