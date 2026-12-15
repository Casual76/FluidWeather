package dev.pampa.fluidweather.wear.contract

import java.text.BreakIterator
import java.util.Locale

/** I tetti includono il segno di taglio. Ci si ferma prima del grafema che non entra. */
private fun String.shortened(limit: Int): String {
  if (length <= limit) return this
  val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
  boundaries.setText(this)
  var end = boundaries.preceding(limit)
  // La JVM 17 può ancora separare gli emoji uniti da ZWJ e i modificatori di carnagione.
  while (end > 0 && (this[end - 1] == '\u200D' || this[end] == '\u200D' ||
      codePointAt(end) in 0x1F3FB..0x1F3FF)) {
    end = boundaries.preceding(end)
  }
  return take(end) + "…"
}

internal data class Limits(val description: Int = 1200, val instruction: Int = 480, val other: Int = 160)

/** Alla prima descrizione spetta il tetto intero, alla quinta la metà. Anche nei tagli successivi. */
internal fun List<WatchAlert>.limited(limits: Limits): List<WatchAlert> = mapIndexed { index, alert ->
  alert.copy(
    event = alert.event.shortened(minOf(128, limits.other)),
    area = alert.area?.shortened(limits.other),
    source = alert.source.shortened(minOf(96, limits.other)),
    description = alert.description?.shortened(limits.description * (8 - index) / 8),
    instruction = alert.instruction?.shortened(limits.instruction),
  )
}

/** Stessi tetti per il compositore, per chi scrive a mano il modello e per chi lo legge. */
fun WatchWeather.limited(): WatchWeather = copy(
  languageTag = languageTag.take(64),
  location = location?.copy(
    name = location.name?.shortened(96),
    zoneId = location.zoneId.take(64),
    current = location.current?.takeIf { location.weatherAvailable },
    hours = location.hours.filter { it.temperatureC?.isFinite() == true }
      .distinctBy { it.timestampMillis }.sortedBy { it.timestampMillis }.take(WatchWeather.MAX_HOURS),
    days = location.days.distinctBy { it.date }.take(WatchWeather.MAX_DAYS),
    alerts = if (location.alertsStatus == WatchAlertsStatus.OK) {
      location.alerts.sortedByDescending { it.severity.rank }.take(WatchWeather.MAX_ALERTS).limited(Limits())
    } else emptyList(),
  ),
)
