package dev.pampa.fluidweather.strings

import android.content.res.Resources
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * I momenti detti a voce. Il fuso orario per esteso non si legge mai: lo dice una volta la pagina quando il posto e' lontano.
 */

/** «Oggi alle 17», «Domani all'1», «Mercoledì 23 dicembre alle 17». */
fun spokenMoment(resources: Resources, at: Long, zone: ZoneId, locale: Locale, now: Long = System.currentTimeMillis()): String =
  spokenDay(resources, at, zone, locale, now) + " " + spokenAt(resources, at, zone, locale)

private fun spokenDay(resources: Resources, at: Long, zone: ZoneId, locale: Locale, now: Long): String {
  val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
  return when (ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), date)) {
    -1L -> resources.getString(R.string.common_yesterday)
    0L -> resources.getString(R.string.common_today)
    1L -> resources.getString(R.string.common_tomorrow)
    else -> TimeFormats.longDate(date, locale)
  }
}

/** «alle 17», «all'1», «a mezzanotte»; nell'ora che si ripete col cambio d'ora, quale delle due. */
private fun spokenAt(resources: Resources, at: Long, zone: ZoneId, locale: Locale): String =
  (if (TimeFormats.isMidnight(at, zone)) resources.getString(R.string.alert_at_midnight)
  else TimeFormats.spokenTime(at, zone, locale).let { resources.getString(if (isOneOClock(it)) R.string.alert_at_one else R.string.alert_at, it) }) +
    whichOfTwo(resources, at, zone)

private fun whichOfTwo(resources: Resources, at: Long, zone: ZoneId): String {
  val local = Instant.ofEpochMilli(at).atZone(zone)
  if (zone.rules.getValidOffsets(local.toLocalDateTime()).size < 2) return ""
  val summer = zone.rules.isDaylightSavings(local.toInstant())
  return ", " + resources.getString(if (summer) R.string.accessibility_summer_time else R.string.accessibility_standard_time)
}

/** «Oggi alle 14:20, fino alle 15»; a cavallo della mezzanotte, «Oggi alle 23, fino a domani all'1». */
fun accessibleIntervalLabel(resources: Resources, start: Long, end: Long, zone: ZoneId, locale: Locale, now: Long = System.currentTimeMillis()): String {
  require(end > start)
  val from = spokenMoment(resources, start, zone, locale, now)
  if (end - start < 60_000L) return resources.getString(R.string.accessibility_short_interval, from)
  fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
  val until = if (date(start) == date(end - 1)) {
    val time = TimeFormats.spokenTime(end, zone, locale)
    (if (TimeFormats.isMidnight(end, zone)) resources.getString(R.string.alert_until_midnight)
    else resources.getString(if (isOneOClock(time)) R.string.alert_until_time_one else R.string.alert_until_time, time)) + whichOfTwo(resources, end, zone)
  } else {
    resources.getString(R.string.alert_until_day_time, spokenDay(resources, end, zone, locale, now).let { if (locale.language == "it") it.lowercase(locale) else it }, spokenAt(resources, end, zone, locale))
  }
  return from + ", " + until.replaceFirstChar { it.lowercase(locale) }
}
