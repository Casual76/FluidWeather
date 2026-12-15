package dev.pampa.fluidweather.wear.contract

/** Tetti in unità UTF-16. Si arretra di un posto se il taglio separerebbe i due surrogati. */
private fun String.prefix(limit: Int): String {
  val end = minOf(length, limit)
  return if (end > 0 && this[end - 1].isHighSurrogate()) take(end - 1) else take(end)
}

internal data class Limits(val description: Int = 1200, val instruction: Int = 480, val other: Int = 160)

internal fun WatchAlert.limited(limits: Limits) = copy(
  event = event.prefix(minOf(128, limits.other)),
  area = area?.prefix(limits.other),
  source = source.prefix(minOf(96, limits.other)),
  description = description?.prefix(limits.description),
  instruction = instruction?.prefix(limits.instruction),
)

/** Stessi tetti per il compositore, per chi scrive a mano il modello e per chi lo legge. */
fun WatchWeather.limited(): WatchWeather = copy(
  languageTag = languageTag.prefix(64),
  location = location?.copy(
    name = location.name?.prefix(96),
    zoneId = location.zoneId.prefix(64),
    hours = location.hours.take(WatchWeather.MAX_HOURS),
    days = location.days.take(WatchWeather.MAX_DAYS),
    alerts = location.alerts.take(WatchWeather.MAX_ALERTS).map { it.limited(Limits()) },
  ),
)
