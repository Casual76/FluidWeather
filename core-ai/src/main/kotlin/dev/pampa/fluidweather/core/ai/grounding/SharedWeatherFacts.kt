package dev.pampa.fluidweather.core.ai.grounding

import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.RoutineWindowEvaluator
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.strings.WeatherBriefFormatter
import java.time.ZoneId

/** Risultato strutturato di [sharedWeatherFactsOutcome]: distingue dati coerenti da contesto invalidato. */
data class SharedWeatherFactsOutcome(
  val text: String,
  val invalidated: Boolean = false,
)

/** No duplicate precipitation algorithm: both Home and Aria tools call F2 and the same F4 evaluator. */
suspend fun sharedWeatherFacts(place: ResolvedPlace, resolver: WeatherPlaceResolver, ctx: ToolContext): String =
  sharedWeatherFactsOutcome(place, resolver, ctx).text

suspend fun sharedWeatherFactsOutcome(
  place: ResolvedPlace,
  resolver: WeatherPlaceResolver,
  ctx: ToolContext,
): SharedWeatherFactsOutcome {
  val sources = ctx.sources
  val generation = sources.generation()
  val windows = sources.routineWindowStore.current()
  val snapshot = resolver.snapshot(place)
  val point = GeoPoint(place.latitude, place.longitude)
  val domain = Place(
    place.placeId ?: PlaceResolver.adHocId(place.latitude, place.longitude),
    place.name,
    place.region,
    place.latitude,
    place.longitude,
    place.zoneId,
  )
  val brief = sources.weatherBriefService.brief(domain, point, snapshot)
  val latest = sources.snapshotStore.read(place.snapshotKey)
  if (generation != sources.generation() || latest?.copy(rain = null) != snapshot?.copy(rain = null) || windows != sources.routineWindowStore.current()) {
    val msg = if (ctx.isItalian) {
      "Il contesto o i dati sono cambiati. Ripeti la domanda per una risposta aggiornata."
    } else {
      "The context or data changed. Ask again for an updated answer."
    }
    return SharedWeatherFactsOutcome(text = msg, invalidated = true)
  }
  val now = ctx.clock()
  val displayPlace = domain.copy(zoneId = WeatherZones.validId(domain.zoneId) ?: consultedSnapshotZone(place, snapshot))
  val chart = NextHoursRainPolicy.shown(brief, now, snapshot?.nextHoursAt(now))
  val enriched = NextHoursRainPolicy.agreed(brief, chart)!!.copy(
    precipitation = brief.precipitation.copy(place = displayPlace),
    routines = RoutineWindowEvaluator().evaluate(windows, domain, point, snapshot, now, ZoneId.systemDefault(), Int.MAX_VALUE),
  )
  val document = WeatherBriefFormatter.document(ctx.resources, enriched, place.label, ctx.units, ctx.locale, now)
  return SharedWeatherFactsOutcome(text = document.render(), invalidated = false)
}

/** Context metadata can itself belong to another point; it must pass the same distance bound. */
internal fun consultedSnapshotZone(place: ResolvedPlace, snapshot: WeatherSnapshot?): String? {
  val local = snapshot?.takeIf {
    it.placeKey == place.snapshotKey && it.distanceKmTo(place.latitude, place.longitude) <= 2.0
  } ?: return null
  return WeatherZones.validId(local.zoneId) ?: local.context?.takeIf {
    haversineKm(it.latitude, it.longitude, place.latitude, place.longitude) <= 2.0
  }?.zoneId?.let(WeatherZones::validId)
}
