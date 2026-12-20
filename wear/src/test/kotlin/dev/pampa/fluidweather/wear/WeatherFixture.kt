package dev.pampa.fluidweather.wear

import android.content.Context
import dev.antigravity.fluidengine.wear.sync.*
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.wear.contract.*
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import java.time.Instant
import java.time.LocalDate

internal val now = Instant.parse("2026-12-15T13:30:00Z").toEpochMilli()
internal val alert = WatchAlert("Vento forte", WatchSeverity.SEVERE, now - 60_000, now + 900_000,
  "Romagna", "Meteoalarm", "Attenzione alle raffiche…", "  Ripararsi. ")
internal val place = WatchLocation(
  "Forlì", "Europe/Rome",
  WatchCurrent(15.0, 13.0, WeatherKind.MOSTLY_CLEAR, false, 6.0, 18.0, 14.0, 54.0),
  (-1..13).map { WatchHour(now + it * 3_600_000L, WeatherKind.PARTLY_CLOUDY, it > 2, 15.0 - it, 35.0) },
  (0L..6L).map { WatchDay(LocalDate.of(2026, 12, 15).plusDays(it), WeatherKind.RAIN, 8.0, 16.0, 65.0) },
  WatchNowcast(now, 10, 70, 30, true, now + 120_000, now + 900_000),
  emptyList(), WatchAlertsStatus.OK, now, now + 1_800_000,
)
internal val weather = WatchWeather(now, now - 600_000, UnitPreferences.METRIC, "it-IT", place, now + 3_600_000)

/** Gli stessi cap:event del feed salvato dal client sul telefono. */
internal fun italianAlertEvents(): List<String> {
  val feed = File("../core-weather/src/test/resources/meteoalarm-italy.xml")
  val events = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    .parse(feed).getElementsByTagName("cap:event")
  return List(events.length) { events.item(it).textContent }
}

internal fun WatchWeather.status(payload: String? = WatchWeatherCodec.encode(this).decodeToString()) =
  FluidWearStatus(WatchProtocol.STATUS_KEY, "Fluid Weather", "", updatedAtMillis = generatedAtMillis,
    staleAfterMillis = staleAfterMillis, payload = payload)

internal fun Context.savedStatuses() = FluidWearSync(FluidWearRole.Watch,
  FluidWearFileStore(noBackupFilesDir.resolve(FluidWearSync.DirectoryName))).statuses
