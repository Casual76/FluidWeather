package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.SunCalendar
import dev.pampa.fluidweather.core.ui.CelestialCurve
import dev.pampa.fluidweather.core.ui.Charts
import java.time.Instant
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.Twilight
import dev.pampa.fluidweather.feature.home.HomeUiState
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.formatNumber


/**
 * La pagina del sole: alba, tramonto, mezzogiorno solare e altezza massima; i tre crepuscoli
 * mattina e sera; la durata del giorno lungo tutto l'anno per questa latitudine, coi solstizi e
 * gli equinozi. Tutto calcolato sul posto, dalle stesse effemeridi che colorano il cielo.
 *
 * [work]: dove si calcola l'anno. Le prove lo fanno subito, per guardare sempre la pagina finita.
 */
@Composable
fun SunPage(state: HomeUiState, work: CoroutineDispatcher = Dispatchers.Default) {
  val latitude = state.latitude
  val longitude = state.longitude
  if (latitude == null || longitude == null) {
    PageNote(stringResource(R.string.sun_needs_location))
    return
  }
  val now = System.currentTimeMillis()
  val locale = LocalConfiguration.current.locales[0]
  // Ondata 2c-1 · Righe, curva e TalkBack dicono gli stessi orari: tutti dalla giornata del posto, nel suo fuso
  // (prima le righe leggevano la giornata UTC e il fuso del telefono, la curva quelli della localita').
  val zone = celestialZone(state)
  val time: (Long) -> String = { TimeFormats.time(it, zone, locale) }
  val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
  val day = remember(today, latitude, longitude, zone) { CelestialCurve.day(now, latitude, longitude, zone) }
  val yesterday = remember(today, latitude, longitude, zone) {
    CelestialCurve.day(today.minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(), latitude, longitude, zone)
  }
  val civil = remember(day) { day.sunEvents(-6.0) }
  val nautical = remember(day) { day.sunEvents(-12.0) }
  val astronomical = remember(day) { day.sunEvents(-18.0) }

  PageSection(stringResource(R.string.common_today))
  val length = day.daylightMillis
  val delta = (length - yesterday.daylightMillis) / 60_000L
  val noon = day.solarNoon
  StatGrid(
    listOf(
      stringResource(R.string.sun_rise) to (day.sunrise?.let(time) ?: stringResource(R.string.sun_no_rise)),
      stringResource(R.string.sun_set) to (day.sunset?.let(time) ?: stringResource(R.string.sun_no_set)),
      stringResource(R.string.sun_day_length) to fmtDuration(length),
      stringResource(R.string.sun_vs_yesterday) to (if (delta > 0) stringResource(R.string.sun_plus_min, delta) else stringResource(R.string.sun_min, delta)),
      stringResource(R.string.sun_solar_noon) to time(noon.timeMillis),
      stringResource(R.string.sun_max_elevation) to stringResource(R.string.sun_above_horizon, fmt0(noon.altitudeDegrees)),
    ),
  )

  // Ondata 2c-1 · L'altezza vera del sole lungo la giornata del posto, con l'ora d'oro e l'ora blu.
  PageSection(stringResource(R.string.celestial_sun_title))
  CelestialDaySection(day, CelestialFocus.SUN, nowMillis = now)

  PageSection(stringResource(R.string.sun_twilights))
  TwilightRow(stringResource(R.string.sun_civil), civil.rise, day.sunrise, day.sunset, civil.set, time)
  TwilightRow(stringResource(R.string.sun_nautical), nautical.rise, civil.rise, civil.set, nautical.set, time)
  TwilightRow(stringResource(R.string.sun_astronomical), astronomical.rise, nautical.rise, nautical.set, astronomical.set, time)

  PageSection(stringResource(R.string.sun_year_title))
  val year by produceState<List<SunCalendar.DayLength>?>(initialValue = null, today.year, zone, latitude, longitude) {
    value = withContext(work) { SunCalendar.year(today.year, zone, latitude, longitude) }
  }
  val lengths = year
  if (lengths == null) {
    PageNote(stringResource(R.string.sun_year_computing))
  } else {
    YearCurve(lengths.map { it.lengthMillis / 3_600_000.0 }, todayIndex = today.dayOfYear - 1, locale = locale)
    Spacer(Modifier.height(4.dp))
    val longest = lengths.maxByOrNull { it.lengthMillis }
    val shortest = lengths.minByOrNull { it.lengthMillis }
    if (longest != null && shortest != null) {
      AnnualDateRow("sun_longest", stringResource(R.string.sun_longest), TimeFormats.longDate(longest.date, locale), fmtDuration(longest.lengthMillis))
      AnnualDateRow("sun_shortest", stringResource(R.string.sun_shortest), TimeFormats.longDate(shortest.date, locale), fmtDuration(shortest.lengthMillis))
      val twelve = 12 * 3_600_000L
      val firstHalf = lengths.filter { it.date.dayOfYear < 183 }.minByOrNull { abs(it.lengthMillis - twelve) }
      val secondHalf = lengths.filter { it.date.dayOfYear >= 183 }.minByOrNull { abs(it.lengthMillis - twelve) }
      if (firstHalf != null && secondHalf != null) {
        // These dates minimize local sunrise-to-sunset duration around twelve hours;
        // they are not the astronomical equinox instants.
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("sun_twelve_dates")) {
          Text(stringResource(R.string.quality_daylight_twelve), color = Dim,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("sun_twelve_label"))
          Text(TimeFormats.longDate(firstHalf.date, locale), color = White, style = MaterialTheme.typography.titleSmall)
          Text(TimeFormats.longDate(secondHalf.date, locale), color = White, style = MaterialTheme.typography.titleSmall)
        }
      }
    }
  }
  PageDisclosure {
    PageNote(stringResource(R.string.sun_twilight_note))
    PageNote(stringResource(R.string.sun_year_note))
  }
}

/** Le ore di luce lungo l'anno, coi due estremi scritti, i mesi sotto e il punto di oggi. */
@Composable
private fun YearCurve(hours: List<Double>, todayIndex: Int, locale: Locale) {
  val most = formatNumber(hours.max(), 1, locale) + " h"
  val least = formatNumber(hours.min(), 1, locale) + " h"
  // Il grafico e' un disegno: a TalkBack si racconta con i suoi due estremi.
  val description = stringResource(R.string.a11y_curve, least, most)
  val style = MaterialTheme.typography.labelSmall
  Column(Modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Text(stringResource(R.string.common_max_prefix) + most, style = style, color = Faint, modifier = Modifier.padding(end = 12.dp))
      Text(stringResource(R.string.common_min_prefix) + least, style = style, color = Faint)
    }
    Charts.SmoothLine(values = hours, color = PageAmber, markerIndex = todayIndex, modifier = Modifier.fillMaxWidth().height(96.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      Month.entries.forEach { Text(it.getDisplayName(TextStyle.NARROW, locale), style = style, color = Faint) }
    }
  }
}

@Composable
private fun TwilightRow(label: String, morningFrom: Long?, morningTo: Long?, eveningFrom: Long?, eveningTo: Long?, time: (Long) -> String) {
  BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
    val stacked = maxWidth < 480.dp && LocalDensity.current.fontScale >= 1.3f
    Column {
      Text(label, style = MaterialTheme.typography.bodyMedium, color = Dim)
      Row(Modifier.fillMaxWidth()) {
        listOf(Triple(R.string.sun_morning, morningFrom, morningTo), Triple(R.string.sun_evening, eveningFrom, eveningTo)).forEach { (title, from, to) ->
          Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.labelSmall, color = Faint)
            Text(if (from != null && to != null) time(from) + (if (stacked) "\n– " else "–") + time(to) else "—",
              style = MaterialTheme.typography.bodyMedium, color = White)
          }
        }
      }
    }
  }
}

@Composable
private fun AnnualDateRow(tag: String, label: String, date: String, duration: String) {
  Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
    Text(label, color = Dim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("${tag}_label"))
    Text(date, color = White, style = MaterialTheme.typography.titleSmall)
    Text(duration, color = Faint, style = MaterialTheme.typography.bodySmall)
  }
}
