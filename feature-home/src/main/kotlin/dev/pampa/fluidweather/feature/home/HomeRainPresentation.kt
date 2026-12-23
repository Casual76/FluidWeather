package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.RainForecastPresentation
import dev.pampa.fluidweather.core.weather.RainTimelinePart
import java.time.ZoneId

/** Pure presentation decisions: never infer current rain from the future timeline. */
typealias RainHeadline = BriefRainHeadline
typealias RainTransition = BriefRainTransition

data class RainIcon(val kind: WeatherKind, val night: Boolean)

/**
 * Le decisioni della Home sulla pioggia. Dalla Ondata 2c-3 la prossima ora ([forecast], [timeline]) vive in `core-weather`
 * ([NextHoursRainPolicy]), perche' i widget la leggono allo stesso modo: qui resta la porta della Home.
 */
object HomeRainPresentation {
  fun headline(brief: WeatherBrief?): RainHeadline = WeatherBriefPresentation.headline(brief)

  /** Radar resolution is a window around an absolute instant, never a minute countdown. */
  fun transition(brief: WeatherBrief?, now: Long): RainTransition? = WeatherBriefPresentation.transition(brief, now)

  fun forecast(brief: WeatherBrief?, now: Long): RainForecastPresentation = NextHoursRainPolicy.forecast(brief, now)

  /**
   * L'icona accanto al titolo: la pioggia se il titolo dice pioggia, altrimenti la condizione attuale, di notte nella sua
   * versione notturna. Null senza una condizione nota: allora si mette il segno dell'argomento, non un cielo inventato.
   */
  fun icon(brief: WeatherBrief?, wet: Boolean, now: Long, zone: ZoneId): RainIcon? {
    val current = brief?.current?.kind
    val kind = if (wet) current?.takeIf { it.isPrecipitation } ?: WeatherKind.RAIN else current ?: return null
    return RainIcon(kind, night(brief, now, zone))
  }

  /** E' notte nel posto di [brief]? La regola di tutte le icone ([isNightAt]). */
  fun night(brief: WeatherBrief?, now: Long, zone: ZoneId): Boolean =
    brief?.precipitation?.coordinates.let { isNightAt(now, it?.latitude, it?.longitude, zone) }

  /** Fill holes explicitly; clipped amounts are omitted rather than prorated. */
  fun timeline(brief: WeatherBrief?, now: Long): List<RainTimelinePart> = NextHoursRainPolicy.timeline(brief, now)
}
