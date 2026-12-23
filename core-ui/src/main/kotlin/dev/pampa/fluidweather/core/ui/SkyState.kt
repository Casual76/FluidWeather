package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind

/*
 * Lo stato del cielo, in un file senza una riga di Android.
 *
 * Stava dentro WeatherScene.kt, accanto alla composable: ma i pittori (SkyPainters.kt) e questo
 * stato devono poter compilare anche sul computer, dentro il banco di anteprima in tools/skypreview,
 * che disegna gli stessi fotogrammi con Compose Desktop per poterli GUARDARE prima di spedirli.
 */

/** Quanta scena ci si puo' permettere: deciso dal vetro adattivo, non dalla scena stessa. */
enum class SceneQuality { FULL, REDUCED, STATIC }

data class SkyState(
  val phase: DayPhase,
  val kind: WeatherKind?,
  val cloudCoverPercent: Double?,
  /**
   * Dove sei, per sapere dove sta il sole e se c'e' la luna. Null = si ripiega sull'orologio,
   * come gia' fa la fase del giorno quando la posizione non e' ancora arrivata.
   */
  val latitude: Double? = null,
  val longitude: Double? = null,
  /** Shared present assessment, never a forecast arrival. Defaults preserve widget/preview callers. */
  val precipitation: PrecipitationState? = null,
  val assessmentKnown: Boolean = false,
  val atmosphere: SkyAtmosphere? = null,
  /**
   * Altezza solare vera sull'orizzonte (in gradi) per i crepuscoli continui ([SkyPalette.atAltitude]):
   * ora d'oro, cintura di Venere, ora blu senza salti netti. Null = usa [phase] discreta.
   */
  val sunAltitudeDegrees: Double? = null,
  /** Vero mentre il sole sta salendo (alba/mattino), falso mentre scende (tramonto/sera). */
  val solarMorning: Boolean? = null,
)

/**
 * Lo stato come si disegna: ci passa ogni cielo, della Home, dei widget e dell'orologio.
 * Unknown/conflicting input keeps atmosphere but cannot animate a certain rain shower.
 */
fun SkyState.forRendering(): SkyState = assessed().asItsSymbolSays()

/**
 * Il cielo disegna la condizione che si legge accanto: simbolo e copertura possono venire da due fonti, e sotto «Sereno» un 100%
 * farebbe un cielo grigio senza sole. La copertura non passa quella che il simbolo ammette ([SkyPalette.mostCover]).
 */
private fun SkyState.asItsSymbolSays(): SkyState {
  val most = SkyPalette.mostCover(kind) ?: return this
  return copy(
    cloudCoverPercent = cloudCoverPercent?.coerceAtMost(most),
    atmosphere = atmosphere?.let { SkyAtmospherePolicy.thinned(it, (most / 100.0).toFloat()) },
  )
}

private fun SkyState.assessed(): SkyState {
  if (!assessmentKnown) return this
  val wetKinds = setOf(WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.DRIZZLE, WeatherKind.SLEET, WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.THUNDERSTORM)
  val renderedKind = when {
    precipitation == PrecipitationState.WET -> kind?.takeIf { it in wetKinds } ?: WeatherKind.RAIN
    kind in wetKinds -> WeatherKind.CLOUDY
    else -> kind ?: WeatherKind.CLOUDY
  }
  return copy(kind = renderedKind, cloudCoverPercent = cloudCoverPercent ?: SkyPalette.defaultCover(renderedKind))
}

fun sceneMotionAllowed(quality: SceneQuality, decorative: Boolean, running: Boolean, resumed: Boolean): Boolean =
  quality != SceneQuality.STATIC && decorative && running && resumed
