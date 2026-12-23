package dev.pampa.fluidweather.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType
import dev.antigravity.fluidengine.wear.components.FluidWearListStatus
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.Moon
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.ui.CelestialBody
import dev.pampa.fluidweather.wear.contract.*
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.asin
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
class WeatherPageTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private fun page(value: WatchWeather? = weather, at: Long = now) = weatherPage(context, value, at)
  private fun WeatherPage.line(key: String) = rows.single { it.key == key }
  private val WeatherPage.notice get() = (status as FluidWearListStatus.Notice).text

  @Test fun belowZeroKeepsItsMinusNowAndInTheDays() {
    val cold = page(weather.copy(location = place.copy(
      current = place.current!!.copy(minC = -5.0, maxC = -1.0), days = place.days.map { it.copy(minC = -12.0, maxC = 3.0) },
    )))
    assertEquals("↑\u00A0-1°   ↓\u00A0-5°", cold.line("range").text)
    val days = cold.rows.filter { it.key.startsWith("day-") }
    assertTrue("$days", days.isNotEmpty() && days.all { it.text.endsWith("↑\u00A03°   ↓\u00A0-12°") })
  }

  @Test fun skyDisappearsWithTheFirstExpiryOrLossOfPosition() {
    val early = weather.copy(location = place.copy(current = place.current!!.copy(staleAfterMillis = now + 1)))
    assertNotNull(page(early).sky)
    assertNull(page(early, now + 1).sky)
    assertNull(page(weather, weather.staleAfterMillis!!).sky)
    assertNull(page(weather.copy(location = null)).sky)
    assertNull(page(null).sky)
  }

  /** Le ore che il telefono manda da Forlì, con giorno e notte calcolati dal sole vero. */
  private fun atForli(at: Long): WatchWeather {
    fun night(time: Long) = SolarEphemeris.elevationDegrees(time, 44.22, 12.04) < -0.83
    val first = -Math.floorDiv(1_800_000L - at, 3_600_000L) * 3_600_000L
    val hours = (0 until WatchWeather.MAX_HOURS).map { first + it * 3_600_000L }
    return weather.copy(generatedAtMillis = at, fetchedAtMillis = at, staleAfterMillis = at + 3_600_000L,
      location = place.copy(current = place.current!!.copy(kind = WeatherKind.CLEAR, night = night(at)), nowcast = null,
        hours = hours.map { WatchHour(it, WeatherKind.CLEAR, night(it), 12.0, 20.0) }))
  }

  @Test fun theSunMovesForwardCloseToItsRealArcInEverySeason() {
    for (date in listOf("2026-03-20", "2026-06-21", "2026-09-23", "2026-12-16")) {
      val midnight = java.time.LocalDate.parse(date).atStartOfDay(java.time.ZoneId.of("Europe/Rome")).toInstant().toEpochMilli()
      val day = (0 until 24 * 4).map { midnight + it * 900_000L }
        .filter { !atForli(it).location!!.current!!.night }
      var before = -1.0
      for ((index, time) in day.withIndex()) {
        val body = page(atForli(time), time).sky!!.body
        assertEquals(CelestialBody.Kind.SUN, body.kind)
        // L'altezza finta è mezza campana da 55°: se ne ricava il tratto dell'arco percorso.
        val half = asin((body.altitudeDegrees / 55.0).coerceIn(0.0, 1.0)) / Math.PI
        val progress = if (body.x < 0.5f) half else 1 - half
        val real = index / (day.size - 1.0)
        val clock = java.time.Instant.ofEpochMilli(time).atZone(java.time.ZoneId.of("Europe/Rome")).toLocalTime()
        assertTrue("$date $clock torna indietro da $before a $progress", progress >= before - 0.001)
        assertEquals("$date $clock", real, progress, 0.13)
        before = progress
      }
    }
  }

  @Test fun dawnAndDuskOnlyTouchTheEndsOfTheDay() {
    fun phase(time: String): DayPhase {
      val at = ZonedDateTime.parse("$time[Europe/Rome]").toInstant().toEpochMilli()
      return page(atForli(at), at).sky!!.state.phase
    }
    assertEquals(DayPhase.DAWN, phase("2026-06-21T05:45:00+02:00"))
    assertEquals(DayPhase.DAY, phase("2026-06-21T07:30:00+02:00"))
    assertEquals(DayPhase.DAY, phase("2026-06-21T19:15:00+02:00"))
    assertEquals(DayPhase.DUSK, phase("2026-06-21T20:45:00+02:00"))
    assertEquals(DayPhase.NIGHT, phase("2026-06-21T22:00:00+02:00"))
    assertEquals(DayPhase.DAWN, phase("2026-12-16T08:00:00+01:00"))
    assertEquals(DayPhase.DAY, phase("2026-12-16T12:00:00+01:00"))
    assertEquals(DayPhase.DUSK, phase("2026-12-16T16:15:00+01:00"))
  }

  /** La complicazione cambia icona alla prima ora notturna: l'app aperta nello stesso minuto deve dire lo stesso. */
  @Test fun afterSunsetTheIconTheSkyAndTheComplicationAgree() {
    val sunset = ZonedDateTime.parse("2026-12-16T17:00:00+01:00").toInstant().toEpochMilli()
    val sent = sunset - 40 * 60_000L
    val data = atForli(sent)
    assertFalse(data.location!!.current!!.night)
    assertEquals(R.drawable.weather_clear_day, page(data, sunset - 1).line("temperature").icon)
    assertNotEquals(DayPhase.NIGHT, page(data, sunset - 1).sky!!.state.phase)
    fun dial(at: Long) = context.weatherTimeline(WatchComplicationSpec.CURRENT_KEY, ComplicationType.SHORT_TEXT, data, at)
      .entries.first().second.icon
    assertEquals(dial(sunset - 60_000L), page(data, sunset - 60_000L).line("temperature").icon)
    for (at in listOf(sunset, sunset + 7 * 60_000L)) {
      val page = page(data, at)
      assertEquals(dial(at), page.line("temperature").icon)
      assertEquals(R.drawable.weather_clear_night, page.line("temperature").icon)
      assertEquals(page.line("hour-$sunset").icon, page.line("temperature").icon)
      assertEquals(DayPhase.NIGHT, page.sky!!.state.phase)
      assertEquals(CelestialBody.Kind.MOON, page.sky.body.kind)
    }
  }

  @Test fun theSkyMovesEveryQuarterOfAnHourWithTheRealMoon() {
    val at = ZonedDateTime.parse("2026-12-16T22:00:00+01:00").toInstant().toEpochMilli()
    val data = atForli(at)
    assertEquals(page(data, at).sky, page(data, at + 14 * 60_000L).sky)
    assertNotEquals(page(data, at).sky, page(data, at + 15 * 60_000L).sky)
    for (day in 0L until 30L) {
      val night = at + day * 86_400_000L
      val body = page(atForli(night), night).sky!!.body
      assertEquals("giorno $day", Moon.illuminatedFraction(night).toFloat().coerceAtLeast(0.06f), body.illuminated, 0.01f)
    }
  }

  @Test fun noDataNoFixAndNoWeatherAreDifferent() {
    assertEquals("Apri Fluid Weather sul telefono", page(null).notice)
    assertTrue(page(weather.copy(location = null)).notice.contains("Posizione non disponibile"))
    val device = java.time.Instant.ofEpochMilli(weather.fetchedAtMillis!!).atZone(java.time.ZoneId.systemDefault())
    val stamp = device.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    assertTrue(page(weather.copy(location = null)).notice.contains(stamp))
    val missing = page(weather.copy(location = place.copy(current = null)))
    assertTrue(missing.notice.contains("Meteo non disponibile"))
    assertEquals("Nessuna allerta", missing.line("alerts-status").text)
  }

  @Test fun staleCurrentAndForecastKeepTheData() {
    for (old in listOf(weather.copy(staleAfterMillis = now),
      weather.copy(location = place.copy(current = place.current!!.copy(staleAfterMillis = now))))) {
      assertEquals("Non aggiornato alle 14:20", page(old).notice)
      assertEquals("15°", page(old).line("temperature").text)
    }
  }

  @Test fun orderHoursAndNowcastUseWatchClock() {
    val rows = page(at = now + 1).rows
    assertEquals(listOf("Adesso", "Pioggia", "Prossime ore", "Prossimi giorni", "Allerte"),
      rows.filter { it.style == LineStyle.Section }.map { it.text })
    val hours = rows.filter { it.key.startsWith("hour-") }
    assertEquals(12, hours.size)
    assertTrue(hours.first().speech.contains("14:30"))
    assertTrue(hours.first().speech.contains("35%"))
    assertTrue(rows.any { it.speech.contains("70%") })
    assertTrue(rows.any { it.speech.contains("14:32") })
    assertTrue(rows.any { it.speech.contains("14:45") })
    assertTrue(rows.any { it.speech.contains("Osservazione") })
    assertTrue(rows.all { it.speech.isNotBlank() })
  }

  /** Le ore sotto hanno la loro percentuale: manca solo la stima fresca. Senza nemmeno quella, manca la previsione. */
  @Test fun missingNowcastDoesNotDenyTheHourlyChances() {
    val later = now + 3_600_000
    assertTrue(page(at = later).rows.any { it.key.startsWith("hour-") && it.speech.contains("35%") })
    assertEquals("Manca solo il dettaglio delle prossime 6 ore", page(at = later).line("rain-status").text)
    val dry = weather.copy(location = place.copy(nowcast = null, hours = place.hours.map { it.copy(rainPercent = null) }))
    assertEquals("Previsione di pioggia non disponibile", page(dry).line("rain-status").text)
  }

  @Test fun validCheckIsRequiredAndCapTimesAreIndependent() {
    fun status(location: WatchLocation, at: Long = now) = page(weather.copy(location = location), at).line("alerts-status").text
    assertEquals("Allerte spente", status(place.copy(alertsStatus = WatchAlertsStatus.OFF)))
    assertEquals("Zona non coperta", status(place.copy(alertsStatus = WatchAlertsStatus.NOT_COVERED)))
    assertEquals("Allerte non disponibili", status(place.copy(alertsStatus = WatchAlertsStatus.UNAVAILABLE)))
    assertEquals("Allerte non disponibili", status(place, now - 1))
    assertEquals("Allerte non disponibili", status(place, place.alertsValidUntilMillis!!))
    val withAlert = place.copy(alerts = listOf(alert))
    assertEquals("Nessuna allerta", status(withAlert, alert.expiresMillis!!))
    val rows = page(weather.copy(location = withAlert)).rows
    assertTrue(rows.any { it.key == "highlight" && it.speech.contains("Vento forte") })
    assertTrue(rows.any { it.text == alert.description })
    assertTrue(rows.any { it.text == alert.instruction })
    assertTrue(rows.any { it.speech.contains(alert.source) })
    assertTrue(rows.any { it.speech.contains(alert.area!!) })
  }

  @Test fun cappedListStillDisplaysKnownFutureAlertsUntilTheCheckExpires() {
    val future = List(WatchWeather.MAX_ALERTS) { alert.copy(onsetMillis = now + 60_000, event = "Vento $it") }
    val sample = weather.copy(location = place.copy(alerts = future))
    val rows = page(sample).rows
    assertFalse(rows.any { it.key == "highlight" || it.text == "Nessuna allerta" })
    assertEquals(WatchWeather.MAX_ALERTS, rows.count { it.style == LineStyle.Warning })
    assertTrue(page(sample, now + 60_000).rows.any { it.key == "highlight" })
    assertEquals("Allerte non disponibili", page(sample, alert.expiresMillis!!).line("alerts-status").text)
    assertEquals("Allerte non disponibili", page(sample, place.alertsValidUntilMillis!!).line("alerts-status").text)
  }

  @Test fun phoneLanguageAndUnitsWinOverWatch() {
    val en = page(weather.copy(languageTag = "en-US", units = UnitPreferences.forCountry("US")))
    assertEquals("Now", en.rows.first { it.style == LineStyle.Section }.text)
    assertEquals("59°", en.line("temperature").text)
    assertTrue(en.line("temperature").speech.contains("°F"))
    assertTrue(en.line("wind").speech.contains("9 mph"))
    assertEquals("Refresh", en.refreshLabel)
    assertEquals("Aggiorna", page().refreshLabel)
    assertEquals("15°", page().line("temperature").text)
  }

  @Test fun everyConditionSeverityAndBothIconVariants() {
    val codes = listOf("clear", "mostly-clear", "partly-cloudy", "cloudy", "fog", "drizzle", "rain",
      "heavy-rain", "sleet", "snow", "heavy-snow", "thunderstorm", "unknown")
    assertEquals(codes.size, WeatherKind.entries.size)
    val italian = listOf("Sereno", "Poco nuvoloso", "Parzialmente nuvoloso", "Nuvoloso", "Nebbia", "Pioviggine",
      "Pioggia", "Pioggia forte", "Pioggia gelata", "Neve", "Neve forte", "Temporale", "Condizioni sconosciute")
    val english = listOf("Clear", "Mostly clear", "Partly cloudy", "Cloudy", "Fog", "Drizzle", "Rain",
      "Heavy rain", "Freezing rain", "Snow", "Heavy snow", "Thunderstorm", "Unknown conditions")
    val ids = codes.mapIndexed { index, code ->
      val kind = WeatherKind.entries[index]
      val condition = conditionFor(kind)
      assertEquals(code, condition.code)
      for (night in listOf(false, true)) {
        val res = condition.icon(night)
        val payload = weather.copy(languageTag = "en-GB",
          location = place.copy(current = place.current!!.copy(kind = kind, night = night)))
        val wire = payload.complications(now).single { it.key == WatchComplicationSpec.CURRENT_KEY }
        assertEquals("$code-${if (night) "night" else "day"}", wire.iconCode)
        assertEquals(res, weatherIcon(wire.iconCode!!))
        assertEquals(english[index], page(payload).line("condition").text)
        assertTrue(context.getDrawable(res) is android.graphics.drawable.VectorDrawable)
      }
      context.getString(condition.label)
    }
    assertEquals(italian, ids)
    assertEquals(conditionFor(WeatherKind.UNKNOWN), conditionFor(null))
    assertEquals(listOf("Gravità sconosciuta", "Lieve", "Moderata", "Grave", "Estrema"),
      WatchSeverity.entries.map { context.getString(severityLabel(it)) })
  }

  @Test fun newHourAndCapTransitionsDoNotWaitForNextMinute() {
    val withAlert = weather.copy(location = place.copy(alerts = listOf(alert.copy(onsetMillis = now + 2345))))
    assertEquals(now + 2345, nextChange(withAlert, now))
    assertEquals(now + 2345, nextChange(withAlert, now + 1))
    val stale = weather.copy(location = place.copy(current = place.current!!.copy(staleAfterMillis = now + 8765)))
    assertEquals(now + 8765, nextChange(stale, now + 1))
  }

  /** Alle 17:40 la pioggia delle 17 cade ancora: la riga resta fino alla fine della sua ora. */
  @Test fun theCurrentHourStaysUntilItEnds() {
    val end = now + 3_600_000
    for (at in listOf(now, now + 31 * 60_000, end - 1)) {
      assertEquals("hour-$now", page(at = at).rows.first { it.key.startsWith("hour-") }.key)
    }
    assertEquals(end, nextChange(weather, end - 1))
    assertEquals("hour-$end", page(at = end).rows.first { it.key.startsWith("hour-") }.key)
  }

  @Test fun uppercaseMonthFromDeviceIsLowercasedOnlyInItalian() {
    val date = ZonedDateTime.parse("2026-12-17T14:30:00+01:00")
    assertEquals("17 dic, 14:30", date.watchDateTime(DateTimeFormatter.ofPattern("d 'Dic', HH:mm", Locale.ITALY)))
    assertEquals("17 Dec, 2:30 PM", date.watchDateTime(DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.US)))
    val at = date.toInstant().toEpochMilli()
    val sample = weather.copy(location = place.copy(hours = listOf(place.hours.first().copy(timestampMillis = at))))
    val it = page(sample).line("hour-$at")
    val en = page(sample.copy(languageTag = "en-US")).line("hour-$at")
    assertTrue(it.text, it.text.startsWith("17 dic, 14:30"))
    assertTrue(it.speech, it.speech.startsWith("17 dic, 14:30"))
    assertTrue(en.text, en.text.startsWith("17 Dec, 2:30"))
  }

  @Test fun naturalSpeechAndLocalizedTimeFormats() {
    val it = page(weather.copy(location = place.copy(alerts = listOf(alert))))
    assertEquals(1, it.rows.count { it.speech.contains("Poco nuvoloso") })
    assertTrue(it.line("day-2026-12-15").speech.contains("martedì", ignoreCase = true))
    assertTrue(it.line("window-0").speech.contains("entro un’ora"))
    assertEquals("Fonte Meteoalarm", it.line("alert-0-source").text)
    val us = page(weather.copy(languageTag = "en-US")).line("time").text
    val uk = page(weather.copy(languageTag = "en-GB")).line("time").text
    assertTrue(us, us.contains("2:20") && us.contains("PM", ignoreCase = true))
    assertTrue(uk, uk.contains("14:20"))
    assertTrue(page(at = now + 86_400_000).notice.contains("15 dic"))
    assertFalse(page(at = now + 86_400_000).notice.contains("alle 15 dic"))
  }

  @Test fun payloadKeepsItsOwnTimeZoneAndWindUnits() {
    val original = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
      checkWindAndTime()
    } finally {
      TimeZone.setDefault(original)
    }
  }

  private fun checkWindAndTime() {
    val spellings = mapOf(
      WindUnit.KMH to "14 km/h",
      WindUnit.MS to "3,9 m/s",
      WindUnit.MPH to "9 mph",
      WindUnit.KNOTS to "8 kn",
      WindUnit.BEAUFORT to "3 Bft",
    )
    for ((unit, expected) in spellings) {
      val local = page(weather.copy(units = weather.units.copy(wind = unit)))
      assertEquals("Vento $expected", local.line("wind").text)
      assertEquals("Dati delle 14:20", local.line("time").text)
    }
  }

  @Test fun queueAndOutcomeLabelsChangeWithPayload() {
    fun labels(language: String) = RefreshState.entries.map {
      weatherPage(context, weather.copy(languageTag = language), now, it).feedback
    }
    assertEquals(listOf(null, "In coda", "Aggiornato", "Posizione non trovata", "Non riuscito"), labels("it-IT"))
    assertEquals(listOf(null, "Queued", "Updated", "Location not found", "Refresh failed"), labels("en-US"))
  }

  @Test fun translationsAndCapability() {
    fun names(dir: String): Set<String> {
      val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/res/$dir/strings.xml")).getElementsByTagName("string")
      return (0 until nodes.length).map { nodes.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
    }
    assertEquals(names("values"), names("values-it"))
    assertEquals(listOf(WatchProtocol.CAPABILITY), context.resources.getStringArray(R.array.android_wear_capabilities).toList())
  }
}
