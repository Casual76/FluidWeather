package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.RainForecastPresentation
import dev.pampa.fluidweather.core.weather.RainTimelinePart
import java.time.ZoneId

/** Pure presentation decisions: never infer current rain from the future timeline. */
typealias RainHeadline = BriefRainHeadline
typealias RainTransition = BriefRainTransition

data class RainIcon(val kind: WeatherKind, val night: Boolean)

/**
 * Le decisioni della Home sulla pioggia. Dalla Ondata 2c-3 la prossima ora ([forecast], [timeline], [nextHours]) vive in
 * `core-weather` ([NextHoursRainPolicy]), perche' i widget la leggono allo stesso modo: qui resta la porta della Home.
 */
object HomeRainPresentation {
  fun headline(brief: WeatherBrief?): RainHeadline = WeatherBriefPresentation.headline(brief)

  /** Radar resolution is a window around an absolute instant, never a minute countdown. */
  fun transition(brief: WeatherBrief?, now: Long): RainTransition? = WeatherBriefPresentation.transition(brief, now)

  fun forecast(brief: WeatherBrief?, now: Long): RainForecastPresentation = NextHoursRainPolicy.forecast(brief, now)

  /**
   * Ondata 2c-1 · Una verita' sola nel riquadro: la timeline «prossime 2 ore» ([NextHoursTimeline], ore fuse piu' radar
   * in cache) si mostra solo se il brief ha una previsione e se, nella sua prima ora, non lo contraddice. Altrimenti
   * resta la barra del brief.
   */
  fun nextHours(forecast: RainForecastPresentation, timeline: NextHoursTimeline?): NextHoursTimeline? =
    NextHoursRainPolicy.shown(forecast, timeline)

  /**
   * L'icona accanto al titolo: la pioggia se il titolo dice pioggia, altrimenti la condizione attuale, di notte nella sua
   * versione notturna. Null senza una condizione nota: allora si mette il segno dell'argomento, non un cielo inventato.
   */
  fun icon(brief: WeatherBrief?, wet: Boolean, now: Long, zone: ZoneId): RainIcon? {
    val current = brief?.current?.kind
    val kind = if (wet) current?.takeIf { it.isPrecipitation } ?: WeatherKind.RAIN else current ?: return null
    val point = brief?.precipitation?.coordinates
    return RainIcon(kind, isNightAt(now, point?.latitude, point?.longitude, zone))
  }

  /** Fill holes explicitly; clipped amounts are omitted rather than prorated. */
  fun timeline(brief: WeatherBrief?, now: Long): List<RainTimelinePart> = NextHoursRainPolicy.timeline(brief, now)
}
