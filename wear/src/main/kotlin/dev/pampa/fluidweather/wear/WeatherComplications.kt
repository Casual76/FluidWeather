package dev.pampa.fluidweather.wear

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.icu.text.BreakIterator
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
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class CurrentComplicationService : WeatherComplicationService(CURRENT_KEY, SHORT_TEXT, MONOCHROMATIC_IMAGE, SMALL_IMAGE)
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
  override suspend fun onComplicationRequest(request: ComplicationRequest) = withContext(Dispatchers.IO) {
    val weather = (application as WatchApplication).store.weather.value
    timeline(request.complicationType, weather, System.currentTimeMillis())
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
    val local = weatherContext(weather)
    val tap = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    val place = weather?.location
    val initial = weather?.complications(nowMillis)?.single { it.key == key }
    val fallback = local.fallback(key, initial?.code).dataFor(local, type, tap)
    if (place == null || initial == null) return ComplicationDataTimeline(fallback, emptyList())

    // Una lieve differenza tra gli orologi può far arrivare il controllo prima del suo inizio.
    val start = when (key) {
      RAIN_KEY -> place.nowcast?.atMillis
      ALERT_KEY -> place.alertsCheckedAtMillis
      else -> null
    }
    var at = maxOf(nowMillis, start ?: nowMillis)
    val entries = mutableListOf<TimelineEntry>()
    while (true) {
      val spec = if (at == nowMillis) initial else weather.complications(at).single { it.key == key }
      val end = spec.staleAfterMillis ?: break
      if (end <= at || spec.code == "unavailable") break
      // AndroidX trasmette secondi interi. Per una transizione fra due secondi
      // il secondo incerto resta al valore di ripiego, mai al dato scaduto o futuro.
      val from = Instant.ofEpochMilli(at).let {
        Instant.ofEpochSecond(it.epochSecond + if (at > nowMillis && it.nano != 0) 1 else 0)
      }
      val until = Instant.ofEpochSecond(Instant.ofEpochMilli(end).epochSecond)
      if (from < until) {
        val content = local.content(spec, place, weather.units.temperature, at)
        if (content != null) entries += TimelineEntry(TimeInterval(from, until), content.dataFor(local, type, tap))
      }
      if (key != ALERT_KEY) break
      // La scadenza della specifica è il prossimo confine CAP o la fine del controllo.
      at = end
    }
    return ComplicationDataTimeline(fallback, entries)
  }
}

private fun Context.fallback(key: String, code: String?): Content = when (key) {
  CURRENT_KEY -> Content("—", getString(R.string.no_weather))
  RAIN_KEY -> Content("—", getString(R.string.no_rain), R.drawable.weather_rain_day)
  else -> when (code) {
    "off" -> alertStatus(R.string.complication_off, R.string.alerts_off)
    "not-covered" -> alertStatus(R.string.complication_uncovered, R.string.alerts_uncovered)
    else -> alertStatus(null, R.string.alerts_unavailable)
  }
}

private fun Context.alertStatus(@StringRes label: Int?, @StringRes description: Int) =
  Content(label?.let(::getString) ?: "—", getString(description), R.drawable.complication_alert_outline)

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
    alertStatus(R.string.complication_none, R.string.alerts_none)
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
  val severity = getString(severityLabel(level)).lowercase(resources.configuration.locales[0])
  val code = when (level) {
    WatchSeverity.UNKNOWN -> "?"
    WatchSeverity.MINOR -> getString(R.string.complication_minor)
    WatchSeverity.MODERATE -> getString(R.string.complication_moderate)
    else -> severity.take(1).uppercase()
  }
  val name = event.trim().replace(Regex("\\s+"), " ")
  val room = FluidComplications.ShortTextMaxChars - code.length - 1
  val short = when {
    name.length <= room -> name
    name[room].isWhitespace() -> name.take(room)
    else -> {
      val boundaries = BreakIterator.getCharacterInstance().apply { setText(name) }
      name.take(boundaries.preceding(room)).trimEnd() + "…"
    }
  }
  val speech = if (level == WatchSeverity.UNKNOWN) getString(R.string.complication_unknown_level, name)
    else getString(R.string.complication_warning, severity, name)
  return Content("$code $short".trimEnd(), speech, R.drawable.complication_alert)
}

/** Adattatore FW-20 per R38. Il quadrante decide la tinta delle immagini monocromatiche. */
private data class Content(
  val value: String,
  val speech: String,
  @param:DrawableRes val icon: Int? = null,
  val percent: Int? = null,
) {
  fun dataFor(context: Context, type: ComplicationType, tap: PendingIntent?): ComplicationData {
    val text = PlainComplicationText.Builder(value).build()
    val spoken = PlainComplicationText.Builder(speech).build()
    val image = Icon.createWithResource(context, icon ?: R.drawable.complication_dash)
    val mono = MonochromaticImage.Builder(image).build()
    return when (type) {
      SHORT_TEXT -> ShortTextComplicationData.Builder(text, spoken)
        .setMonochromaticImage(mono.takeIf { icon != null }).setTapAction(tap).build()
      RANGED_VALUE -> RangedValueComplicationData.Builder(percent?.toFloat() ?: 0f, 0f, 100f, spoken)
        .apply { if (percent != null) setValueType(RangedValueComplicationData.TYPE_PERCENTAGE) }
        .setText(text).setMonochromaticImage(mono)
        .setColorRamp(FluidComplications.accentRamp()).setTapAction(tap).build()
      MONOCHROMATIC_IMAGE -> MonochromaticImageComplicationData.Builder(mono, spoken).setTapAction(tap).build()
      SMALL_IMAGE -> SmallImageComplicationData.Builder(SmallImage.Builder(image, SmallImageType.ICON).build(), spoken)
        .setTapAction(tap).build()
      else -> NoDataComplicationData()
    }
  }
}
