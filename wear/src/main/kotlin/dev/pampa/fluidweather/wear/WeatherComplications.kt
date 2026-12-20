package dev.pampa.fluidweather.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.data.ComplicationType.*
import androidx.wear.watchface.complications.datasource.*
import dev.antigravity.fluidengine.wear.tiles.FluidComplications
import dev.antigravity.fluidengine.wear.tiles.FluidWearSurfaces
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.wear.contract.*
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.ALERT_KEY
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.CURRENT_KEY
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.RAIN_KEY
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class CurrentComplicationService : WeatherComplicationService(CURRENT_KEY, SHORT_TEXT)
internal class RainComplicationService : WeatherComplicationService(RAIN_KEY, RANGED_VALUE, SHORT_TEXT)
internal class AlertComplicationService : WeatherComplicationService(ALERT_KEY, SHORT_TEXT)

internal fun refreshComplications(context: Context) {
  FluidWearSurfaces.refresh(context, complications = listOf(
    CurrentComplicationService::class.java, RainComplicationService::class.java, AlertComplicationService::class.java,
  ))
}

internal abstract class WeatherComplicationService(
  private val key: String,
  private vararg val types: ComplicationType,
) : SuspendingTimelineComplicationDataSourceService() {
  private val store get() = (application as WatchApplication).store

  override fun onComplicationActivated(complicationInstanceId: Int, type: ComplicationType) {
    store.setActive(key, complicationInstanceId, true)
  }

  override fun onComplicationDeactivated(complicationInstanceId: Int) {
    store.setActive(key, complicationInstanceId, false)
  }

  override suspend fun onComplicationRequest(request: ComplicationRequest) = withContext(Dispatchers.IO) {
    // Dopo un aggiornamento dell’app lo spazio può essere già attivo senza una nuova attivazione.
    store.setActive(key, request.complicationInstanceId, true, fromRequest = true)
    timeline(request.complicationType, store.weather.value, System.currentTimeMillis())
  }

  override fun getPreviewData(type: ComplicationType): ComplicationData? {
    if (type !in types) return null
    val content = when (key) {
      CURRENT_KEY -> temperature("15°", TemperatureUnit.CELSIUS, R.string.kind_mostly_clear, R.drawable.weather_mostly_clear_day)
      RAIN_KEY -> rainChance(60)
      else -> warning(WatchSeverity.SEVERE, getString(R.string.complication_sample_event))
    }
    return content.dataFor(this, type, null)
  }

  /** Solo le voci a termine possono affermare che c'è un dato, inclusa l'assenza di allerte. */
  internal fun timeline(type: ComplicationType, weather: WatchWeather?, nowMillis: Long): ComplicationDataTimeline {
    if (type !in types) return ComplicationDataTimeline(NoDataComplicationData(), emptyList())
    val page = weatherTimeline(key, type, weather, nowMillis)
    // I dati della voce iniziale e del fallback devono essere istanze distinte.
    // AndroidX inserisce la timeline nel fallback e altrimenti creerebbe un ciclo.
    return ComplicationDataTimeline(page.fallback.dataFor(this, type, page.tap), page.entries.map { (interval, content) ->
      TimelineEntry(interval, content.dataFor(this, type, page.tap))
    })
  }
}

internal data class WeatherTimeline(
  val tap: PendingIntent,
  val fallback: Content,
  val entries: List<Pair<TimeInterval, Content>>,
)

internal fun Context.weatherTimeline(
  key: String, type: ComplicationType, weather: WatchWeather?, nowMillis: Long,
): WeatherTimeline {
  val local = weatherContext(weather)
  val tap = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
  val initial = weather?.complications(nowMillis)?.single { it.key == key }
  val fallback = local.fallback(key, initial?.code, type)
  val now = Instant.ofEpochMilli(nowMillis)
  val entries = mutableListOf<Pair<TimeInterval, Content>>()
  if (weather != null) local.forEachEntry(key, weather, nowMillis) { interval, content ->
    // Anche l’inizio dopo un vuoto deve cambiare i dati di filo.
    if (entries.isEmpty() && interval.start > now) entries += TimeInterval(now, interval.start) to fallback
    entries += interval to content
  }
  return WeatherTimeline(tap, fallback, entries)
}

/** Il ridisegno usa gli stessi confini del quadrante, inclusi i minuti lasciati vuoti. */
internal fun Context.nextComplicationChange(
  weather: WatchWeather?,
  nowMillis: Long,
  keys: Set<String> = setOf(CURRENT_KEY, RAIN_KEY, ALERT_KEY),
): Long? {
  if (weather?.location == null) return null
  var next: Long? = null
  fun consider(time: Instant) {
    val at = time.toEpochMilli()
    if (at > nowMillis && at < (next ?: Long.MAX_VALUE)) next = at
  }
  for (key in keys) {
    forEachEntry(key, weather, nowMillis) { interval, _ ->
      consider(interval.start)
      consider(interval.end)
    }
  }
  return next
}

private fun Context.forEachEntry(
  key: String,
  weather: WatchWeather,
  nowMillis: Long,
  emit: (TimeInterval, Content) -> Unit,
) {
  val place = weather.location ?: return
  // TIME_SET ricostruisce le voci dal nuovo istante anche se l’ora torna indietro.
  val start = when (key) {
    RAIN_KEY -> place.nowcast?.atMillis
    ALERT_KEY -> place.alertsCheckedAtMillis?.let { maxOf(it, weather.generatedAtMillis) }
    else -> weather.fetchedAtMillis
  } ?: return

  // In ambient può passare un minuto prima del prossimo disegno. Lascia «—» nei
  // minuti parziali fra due stati, senza anticipare gli inizi ancora futuri.
  fun add(at: Long, end: Long, content: Content?) {
    if (content == null) return
    val startTime = Instant.ofEpochMilli(at)
    val minute = startTime.truncatedTo(ChronoUnit.MINUTES)
    // Il quadrante scarta timeline uguali. A ogni ridisegno togli la parte trascorsa.
    val from = if (at <= nowMillis) Instant.ofEpochMilli(nowMillis)
      else if (minute < startTime) minute.plusSeconds(60) else startTime
    val until = Instant.ofEpochMilli(end).truncatedTo(ChronoUnit.MINUTES)
    if (from < until) emit(TimeInterval(from, until), content)
  }

  var at = start
  while (true) {
    val spec = weather.complications(at).single { it.key == key }
    val end = spec.staleAfterMillis ?: break
    if (end <= at) break
    if (spec.code != "unavailable") {
      val content = content(spec, place, weather.units.temperature, at)
      val current = place.current
      // La fase della testata si riferisce alla generazione. Le ore possono
      // includere anche l'ultima mezz'ora precedente, già superata dal telefono.
      val change = if (key == CURRENT_KEY && current != null) place.hours.firstOrNull {
        it.timestampMillis > weather.generatedAtMillis && it.timestampMillis in at until end && it.night != current.night
      } else null
      add(at, change?.timestampMillis ?: end, content)
      if (change != null && current != null) {
        add(change.timestampMillis, end, content?.copy(icon = conditionFor(current.kind).icon(change.night)))
      }
    }
    // A elenco saturo anche un intervallo senza conferma può precedere un avviso.
    if (key != ALERT_KEY) break
    at = end
  }
}

private fun Context.fallback(key: String, code: String?, type: ComplicationType): Content = when (key) {
  CURRENT_KEY -> Content("—", getString(R.string.no_weather))
  RAIN_KEY -> Content("—", getString(R.string.no_rain),
    if (type == RANGED_VALUE) R.drawable.complication_rain_unavailable else R.drawable.weather_rain_day)
  else -> when (code) {
    "off" -> alertStatus(R.string.complication_off, R.string.complication_off_speech, barred = true)
    "not-covered" -> alertStatus(null, R.string.complication_uncovered_speech, barred = true)
    else -> alertStatus(null, R.string.complication_unavailable_speech)
  }
}

private fun Context.alertStatus(@StringRes label: Int?, @StringRes description: Int, barred: Boolean = false) =
  Content(label?.let(::getString) ?: "—", getString(description),
    if (barred) R.drawable.complication_alert_disabled else R.drawable.complication_alert_outline)

private fun Context.content(
  spec: WatchComplicationSpec,
  place: WatchLocation,
  unit: TemperatureUnit,
  at: Long,
): Content? = when (spec.key) {
  CURRENT_KEY -> spec.number?.let {
    val value = "${it.roundToInt()}°"
    if (value.length > FluidComplications.ShortTextMaxChars) null
    else temperature(value, unit, conditionFor(place.current?.kind).label, weatherIcon(requireNotNull(spec.iconCode)))
  }
  RAIN_KEY -> spec.number?.let { rainChance(it.toInt()) }
  else -> if (spec.code == "none") {
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(resources.configuration.locales[0])
    val until = Instant.ofEpochMilli(requireNotNull(spec.staleAfterMillis)).atZone(place.watchZone()).format(clock)
    Content(getString(R.string.complication_none), getString(R.string.complication_none_speech, until),
      R.drawable.complication_alert_outline)
  } else {
    place.alerts.filter { it.inForce(at) }.maxByOrNull { it.severity.rank }?.let { warning(it.severity, it.event) }
  }
}

private fun Context.temperature(
  value: String,
  unit: TemperatureUnit,
  @StringRes label: Int,
  @DrawableRes icon: Int,
): Content {
  val scale = if (unit == TemperatureUnit.CELSIUS) "C" else "F"
  return Content(value, getString(R.string.complication_temperature, getString(label), value + scale), icon)
}

private fun Context.rainChance(chance: Int) = Content(
  "$chance%", getString(R.string.complication_chance, "$chance%"), R.drawable.weather_rain_day, chance,
)

private fun Context.warning(level: WatchSeverity, event: String): Content {
  val locale = resources.configuration.locales[0]
  val severity = getString(severityLabel(level)).let { if (locale.language == "it") it.lowercase(locale) else it }
  val speech = if (level == WatchSeverity.UNKNOWN) getString(R.string.complication_unknown_level, event)
    else getString(R.string.complication_warning, severity, event)
  val icon = if (level.rank >= WatchSeverity.SEVERE.rank) R.drawable.complication_alert_urgent
    else R.drawable.complication_alert
  return Content(getString(hazardLabel(event, level)), speech, icon)
}

/** FluidComplications.dataFor aggiunge un titolo, ricava il parlato dal riepilogo e usa 0–1.
 * Ogni voce della timeline ha invece icona e parlato propri, senza titolo, e la pioggia è una percentuale. */
internal data class Content(
  val value: String,
  val speech: String,
  @param:DrawableRes val icon: Int? = null,
  val percent: Int? = null,
) {
  fun dataFor(context: Context, type: ComplicationType, tap: PendingIntent?): ComplicationData {
    val text = PlainComplicationText.Builder(value).build()
    val spoken = PlainComplicationText.Builder(speech).build()
    val mono = icon?.let { MonochromaticImage.Builder(Icon.createWithResource(context, it)).build() }
    return when (type) {
      SHORT_TEXT -> ShortTextComplicationData.Builder(text, spoken)
        .setMonochromaticImage(mono).setTapAction(tap).build()
      RANGED_VALUE -> RangedValueComplicationData.Builder(percent?.toFloat() ?: 0f, 0f, 100f, spoken)
        .apply { if (percent != null) setValueType(RangedValueComplicationData.TYPE_PERCENTAGE) }
        .setText(text).setMonochromaticImage(mono)
        .setColorRamp(FluidComplications.accentRamp()).setTapAction(tap).build()
      else -> NoDataComplicationData()
    }
  }
}
