package dev.pampa.fluidweather.wear

import android.os.Parcel
import android.support.wearable.complications.ComplicationData as WireData
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.data.ComplicationType.*
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import dev.antigravity.fluidengine.wear.tiles.FluidComplications
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.*
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
class ComplicationTest {
  private val app = ApplicationProvider.getApplicationContext<WatchApplication>()
  private val current by lazy { Robolectric.buildService(CurrentComplicationService::class.java).create().get() }
  private val rain by lazy { Robolectric.buildService(RainComplicationService::class.java).create().get() }
  private val warnings by lazy { Robolectric.buildService(AlertComplicationService::class.java).create().get() }
  private val supported get() = mapOf(
    current to listOf(SHORT_TEXT),
    rain to listOf(RANGED_VALUE, SHORT_TEXT),
    warnings to listOf(SHORT_TEXT),
  )

  private fun ComplicationText.read() = getTextAt(app.resources, Instant.EPOCH).toString()

  private fun ComplicationDataTimeline.at(millis: Long): ComplicationData {
    val instant = Instant.ofEpochMilli(millis)
    return timelineEntries.filter { instant >= it.validity.start && instant < it.validity.end }
      .also { assertTrue(it.size <= 1) }.singleOrNull()?.complicationData ?: defaultComplicationData
  }

  private fun ComplicationDataTimeline.short(millis: Long = now) = at(millis) as ShortTextComplicationData

  @Test fun temperatureUsesPhoneLanguageUnitsAndDayOrNightIcon() {
    val day = current.timeline(SHORT_TEXT, weather, now).short()
    assertEquals("15°", day.text.read())
    assertEquals(R.drawable.weather_mostly_clear_day, day.monochromaticImage!!.image.resId)
    assertEquals("Poco nuvoloso, 15°C", day.contentDescription!!.read())
    val cold = weather.copy(location = place.copy(current = place.current!!.copy(temperatureC = -12.0, night = true)))
    val night = current.timeline(SHORT_TEXT, cold, now).short()
    assertEquals("-12°", night.text.read())
    assertEquals(R.drawable.weather_mostly_clear_night, night.monochromaticImage!!.image.resId)
    val fahrenheit = weather.copy(languageTag = "en-US", units = UnitPreferences.forCountry("US"))
    val us = current.timeline(SHORT_TEXT, fahrenheit, now).short()
    assertEquals("59°", us.text.read())
    assertEquals("Mostly clear, 59°F", us.contentDescription!!.read())
    val large = weather.copy(location = place.copy(current = place.current!!.copy(temperatureC = 1e15)))
    assertEquals("—", current.timeline(SHORT_TEXT, large, now).short().text.read())
  }

  @Test fun observationCanExpireBeforeTheForecast() {
    val expiry = now + 60_000
    val early = weather.copy(location = place.copy(current = place.current!!.copy(staleAfterMillis = expiry)))
    for (sample in listOf(early, weather.copy(staleAfterMillis = expiry))) {
      val timeline = current.timeline(SHORT_TEXT, sample, now)
      assertEquals("15°", timeline.short(expiry - 1).text.read())
      assertEquals("—", timeline.short(expiry).text.read())
      assertEquals("—", current.timeline(SHORT_TEXT, sample, expiry).short(expiry).text.read())
      assertEquals("70%", rain.timeline(SHORT_TEXT, sample, expiry).short(expiry).text.read())
      assertEquals("Nessuna", warnings.timeline(SHORT_TEXT, sample, expiry).short(expiry).text.read())
    }
  }

  @Test fun rainShowsMaximumAndExpiresOneHourAfterTheVerdict() {
    val timeline = rain.timeline(RANGED_VALUE, weather, now)
    val expiry = now + WatchNowcast.VALID_MILLIS
    val value = timeline.at(expiry - 1) as RangedValueComplicationData
    assertEquals(70f, value.value, 0f)
    assertEquals(RangedValueComplicationData.TYPE_PERCENTAGE, value.valueType)
    assertEquals(0f, value.min, 0f)
    assertEquals(100f, value.max, 0f)
    assertEquals("70%", value.text!!.read())
    assertEquals("Probabilità di pioggia nelle prossime ore, 70%", value.contentDescription!!.read())
    assertEquals(R.drawable.weather_rain_day, value.monochromaticImage!!.image.resId)
    assertEquals(FluidComplications.accentRamp().colors.toList(), value.colorRamp!!.colors.toList())
    assertTrue(value.colorRamp!!.interpolated)
    val expired = timeline.at(expiry) as RangedValueComplicationData
    assertEquals("—", expired.text!!.read())
    assertEquals("Previsione di pioggia non disponibile", expired.contentDescription!!.read())
    assertEquals(0f, expired.value, 0f)
    assertEquals(RangedValueComplicationData.TYPE_UNDEFINED, expired.valueType)
    val short = rain.timeline(SHORT_TEXT, weather, now - 60_000)
    assertEquals("—", short.short(now - 1).text.read())
    assertEquals("70%", short.short().text.read())
    assertEquals(R.drawable.weather_rain_day, short.short().monochromaticImage!!.image.resId)
    assertEquals("—", short.short(expiry).text.read())
  }

  @Test fun zeroRainIsDistinctFromMissingRain() {
    for (chance in listOf(null, 0, 100)) {
      val cast = place.nowcast!!.copy(percent01 = chance, percent13 = null, percent36 = null)
      val payload = weather.copy(location = place.copy(nowcast = cast))
      val ranged = rain.timeline(RANGED_VALUE, payload, now).at(now) as RangedValueComplicationData
      val short = rain.timeline(SHORT_TEXT, payload, now).short()
      val expected = chance?.let { "$it%" } ?: "—"
      assertEquals(if (chance == null) R.drawable.complication_rain_unavailable else R.drawable.weather_rain_day,
        ranged.monochromaticImage!!.image.resId)
      assertEquals(expected, ranged.text!!.read())
      assertEquals(expected, short.text.read())
      assertEquals(ranged.contentDescription!!.read(), short.contentDescription!!.read())
    }
  }

  @Test fun missingPayloadFixOrWeatherNeverInventsAValue() {
    val missing = weather.copy(location = place.copy(current = null, nowcast = null,
      alertsStatus = WatchAlertsStatus.UNAVAILABLE))
    for (sample in listOf(null, weather.copy(location = null), missing)) {
      for ((service, types) in supported) for (type in types) {
        val timeline = service.timeline(type, sample, now)
        assertTrue(timeline.timelineEntries.isEmpty())
        when (val value = timeline.defaultComplicationData) {
          is ShortTextComplicationData -> assertEquals("—", value.text.read())
          is RangedValueComplicationData -> assertEquals("—", value.text!!.read())
          else -> fail(type.name)
        }
      }
    }
  }

  private fun warning(event: String, language: String, severity: WatchSeverity = WatchSeverity.MODERATE): ShortTextComplicationData {
    val sample = weather.copy(languageTag = language, location = place.copy(alerts = listOf(alert.copy(
      event = event, severity = severity))))
    return warnings.timeline(SHORT_TEXT, sample, now).short()
  }

  private fun ShortTextComplicationData.iconName() =
    app.resources.getResourceEntryName(monochromaticImage!!.image.resId)

  @Test fun italianMeteoAlarmEventsUseTheHazardInBothLanguages() {
    val events = italianAlertEvents()
    assertEquals(setOf("Yellow High-temperature Warning"), events.toSet())
    for (event in events) {
      val it = warning(event, "it")
      assertEquals("Caldo", it.text.read())
      assertEquals("complication_alert", it.iconName())
      assertEquals("Allerta moderata in vigore: $event", it.contentDescription!!.read())
      val en = warning(event, "en")
      assertEquals("Heat", en.text.read())
      assertEquals("Moderate weather alert in effect: $event", en.contentDescription!!.read())
    }
  }

  @Test fun nwsAndItalianEventsFitInSevenCharactersInBothLanguages() {
    val cases = listOf(
      Triple("Vento", "Wind", listOf("High Wind Warning", "Wind Advisory", "Allerta rossa per venti forti", "Gale", "gale-force gusts")),
      Triple("Pioggia", "Rain", listOf("Heavy Rain Warning", "Avviso arancione per piogge intense")),
      Triple("Neve", "Snow", listOf("Blizzard Warning", "Snow Squall Warning", "Winter Storm Watch", "Nevicate")),
      Triple("Gelo", "Ice", listOf("Frost Advisory", "Ice Storm Warning", "Freezing Rain Advisory", "Gelo", "icy surfaces", "Moderate icing on ships")),
      Triple("Tempor.", "Storm", listOf("Severe Thunderstorm Watch", "Allerta gialla per temporali")),
      Triple("Nebbia", "Fog", listOf("Dense Fog Advisory", "Nebbia fitta")),
      Triple("Caldo", "Heat", listOf("Excessive Heat Warning", "Caldo estremo")),
      Triple("Freddo", "Cold", listOf("Extreme Cold Watch", "Low-temperature Warning", "Wind Chill Advisory", "Freddo")),
      Triple("Mare", "Coast", listOf("Storm Surge Warning", "Coastal Warning", "Mareggiate", "Moderate coastalevent warning", "Coastal Flood Warning")),
      Triple("Incendi", "Fire", listOf("Fire Weather Watch", "Red Flag Warning", "Forest Fire", "Incendi boschivi")),
      Triple("Piena", "Flood", listOf("Flash Flood Warning", "Flood Statement", "Piena del fiume", "Alluvione")),
      Triple("Valanga", "Aval.", listOf("Avalanche Warning", "Pericolo valanghe", "Moderate avalanches warning")),
    )
    for ((italian, english, events) in cases) for (event in events) {
      for ((language, expected) in listOf("it-IT" to italian, "en-US" to english)) {
        val value = warning(event, language, WatchSeverity.SEVERE)
        assertEquals(event, expected, value.text.read())
        assertTrue(value.text.read().length in 1..7)
        assertTrue(value.contentDescription!!.read().endsWith(event))
        assertEquals("complication_alert_urgent", value.iconName())
      }
    }
  }

  @Test fun unrecognizedEventFallsBackToSeverityAndKeepsOriginalSpeech() {
    val event = "Orange  Train Disruption Statement"
    val it = listOf("Allerta", "Lieve", "Moder.", "Grave", "Estrema")
    val en = listOf("Alert", "Minor", "Moder.", "Severe", "Extreme")
    for ((lang, expected) in listOf("it" to it, "en" to en)) {
      for ((index, severity) in WatchSeverity.entries.withIndex()) {
        val value = warning(event, lang, severity)
        assertEquals(expected[index], value.text.read())
        assertTrue(value.text.read().length in 1..7)
        assertTrue(value.contentDescription!!.read().endsWith(event))
        assertEquals(if (index >= 3) "complication_alert_urgent" else "complication_alert", value.iconName())
      }
    }
  }

  @Test fun onlyAValidCheckCanSayNoAlerts() {
    fun check(status: WatchAlertsStatus, text: String, speech: String, lang: String = "it") {
      val sample = weather.copy(languageTag = lang, location = place.copy(current = null, alertsStatus = status))
      val short = warnings.timeline(SHORT_TEXT, sample, now).short()
      assertEquals(text, short.text.read())
      assertEquals(speech, short.contentDescription!!.read())
      val barred = status == WatchAlertsStatus.OFF || status == WatchAlertsStatus.NOT_COVERED
      assertEquals(if (barred) "complication_alert_disabled" else "complication_alert_outline", short.iconName())
    }
    check(WatchAlertsStatus.OK, "Nessuna", "Nessuna allerta meteo in vigore. Informazione valida fino alle 15:00")
    check(WatchAlertsStatus.OFF, "Spente", "Allerte meteo spente nelle impostazioni")
    check(WatchAlertsStatus.NOT_COVERED, "—", "Allerte meteo: zona non coperta")
    check(WatchAlertsStatus.UNAVAILABLE, "—", "Allerte meteo non disponibili")
    check(WatchAlertsStatus.OK, "None", "No weather alerts in effect. Valid until 15:00", "en-GB")
    check(WatchAlertsStatus.OFF, "Off", "Weather alerts turned off in settings", "en")
    check(WatchAlertsStatus.NOT_COVERED, "—", "Weather alerts: area not covered", "en")
    check(WatchAlertsStatus.UNAVAILABLE, "—", "Weather alerts unavailable", "en")
    val unchecked = weather.copy(location = place.copy(alertsCheckedAtMillis = null, alerts = listOf(alert)))
    assertEquals("—", warnings.timeline(SHORT_TEXT, unchecked, now).short().text.read())
  }

  @Test fun noAlertsSpeechUsesThePhoneClockAndTheEndOfTheVisibleInterval() {
    val future = alert.copy(onsetMillis = now + 90_000)
    val sample = weather.copy(languageTag = "en-US", location = place.copy(alerts = listOf(future)))
    val speech = warnings.timeline(SHORT_TEXT, sample, now).short().contentDescription!!.read()
    assertEquals("No weather alerts in effect. Valid until 2:31 PM", speech.replace('\u202f', ' '))
  }

  @Test fun nextRedrawTracksVisibleIntervalsIncludingPartialMinutesAndClockRollback() {
    val future = alert.copy(onsetMillis = now + 60_001, expiresMillis = now + 239_999)
    val sample = weather.copy(staleAfterMillis = now + 499_999, location = place.copy(
      alerts = listOf(future), alertsValidUntilMillis = now + 315_001,
      hours = listOf(place.hours.first().copy(timestampMillis = now + 360_000, night = true))))
    var at = now - 1
    for (minute in listOf(0, 1, 2, 3, 4, 5, 6, 8, 60)) {
      val next = now + minute * 60_000
      assertEquals("minuto $minute", next, app.nextComplicationChange(sample, at))
      at = next
    }
    assertNull(app.nextComplicationChange(sample, at))
    assertNull(app.nextComplicationChange(weather.copy(location = null), now))
    val capped = weather.copy(location = place.copy(alerts = List(WatchWeather.MAX_ALERTS) { future }))
    assertEquals(now + 120_000, app.nextComplicationChange(capped, now))
  }

  @Test fun futureAndOverlappingAlertsChangeWithoutAnotherRequest() {
    val wind = alert.copy(onsetMillis = now + 60_000)
    val snow = alert.copy(event = "Neve", severity = WatchSeverity.EXTREME,
      onsetMillis = now + 120_000, expiresMillis = now + 180_000)
    val sample = weather.copy(location = place.copy(alerts = listOf(wind, snow)))
    val timeline = warnings.timeline(SHORT_TEXT, sample, now - 60_000)
    assertEquals("—", timeline.short(now - 1).text.read())
    assertEquals("Nessuna", timeline.short(now).text.read())
    val first = timeline.short(wind.onsetMillis!!)
    assertEquals("Vento", first.text.read())
    assertEquals("Allerta grave in vigore: Vento forte", first.contentDescription!!.read())
    assertEquals("complication_alert_urgent", first.iconName())
    assertEquals("Neve", timeline.short(snow.onsetMillis!!).text.read())
    assertEquals("Vento", timeline.short(snow.expiresMillis!!).text.read())
    assertEquals("Nessuna", timeline.short(wind.expiresMillis!!).text.read())
    assertEquals("—", timeline.short(place.alertsValidUntilMillis!!).text.read())
    assertEquals("Allerte meteo non disponibili", timeline.short(place.alertsValidUntilMillis!!).contentDescription!!.read())
    assertEquals("—", warnings.timeline(SHORT_TEXT, sample, now + 2_000_000).short(now + 2_000_000).text.read())
  }

  @Test fun theCheckExpiresEvenWithAnAlertStillInForce() {
    val sample = weather.copy(languageTag = "en-GB", location = place.copy(
      alerts = listOf(alert.copy(event = "Strong wind", expiresMillis = null)), alertsValidUntilMillis = now + 60_000))
    val timeline = warnings.timeline(SHORT_TEXT, sample, now)
    assertEquals("Wind", timeline.short().text.read())
    assertEquals("Severe weather alert in effect: Strong wind", timeline.short().contentDescription!!.read())
    assertEquals("—", timeline.short(now + 60_000).text.read())
    assertEquals("Weather alerts unavailable", timeline.short(now + 60_000).contentDescription!!.read())
    assertEquals("Chance of rain in the next few hours, 70%",
      rain.timeline(SHORT_TEXT, sample, now).short().contentDescription!!.read())
  }

  @Test fun partialMinutesAreNeverRoundedIntoFalseCertainty() {
    val future = alert.copy(onsetMillis = now + 60_001, expiresMillis = now + 239_999)
    val sample = weather.copy(location = place.copy(alerts = listOf(future), alertsValidUntilMillis = now + 315_001))
    val timeline = warnings.timeline(SHORT_TEXT, sample, now)
    assertEquals("Nessuna", timeline.short(now + 59_999).text.read())
    assertEquals("—", timeline.short(now + 60_000).text.read())
    assertEquals("—", timeline.short(now + 119_999).text.read())
    assertEquals("Vento", timeline.short(now + 120_000).text.read())
    assertEquals("—", timeline.short(now + 180_000).text.read())
    assertEquals("Nessuna", timeline.short(now + 240_000).text.read())
    assertEquals("—", timeline.short(now + 300_000).text.read())
    assertTrue(timeline.timelineEntries.all {
      it.validity.start.epochSecond % 60 == 0L && it.validity.end.epochSecond % 60 == 0L
    })
    val short = future.copy(expiresMillis = now + 119_999)
    val gap = warnings.timeline(SHORT_TEXT, weather.copy(location = place.copy(alerts = listOf(short))), now)
    assertEquals("—", gap.short(now + 60_000).text.read())
    assertEquals("Nessuna", gap.short(now + 120_000).text.read())
  }

  @Test fun ambientDropsCurrentAndNowcastBeforeTheLastPartialMinute() {
    val cast = place.nowcast!!.copy(atMillis = now + 1)
    val sample = weather.copy(staleAfterMillis = now + 119_999, location = place.copy(nowcast = cast))
    val temperature = current.timeline(SHORT_TEXT, sample, now)
    assertEquals("15°", temperature.short(now + 59_999).text.read())
    assertEquals("—", temperature.short(now + 60_000).text.read())
    val chance = rain.timeline(SHORT_TEXT, sample, now)
    assertEquals("—", chance.short(now + 59_999).text.read())
    assertEquals("70%", chance.short(now + 60_000).text.read())
    assertEquals("—", chance.short(now + WatchNowcast.VALID_MILLIS).text.read())
  }

  // Il quadrante confronta i dati dopo il passaggio fra processi. AndroidX non espone il convertitore.
  private fun ComplicationDataTimeline.wire(): WireData {
    val convert = MethodHandles.publicLookup().findVirtual(ComplicationDataTimeline::class.java,
      "asWireComplicationData\$watchface_complications_data_source", MethodType.methodType(WireData::class.java))
    val parcel = Parcel.obtain()
    try {
      (convert.invokeWithArguments(this) as WireData).writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      return WireData.CREATOR.createFromParcel(parcel)
    } finally {
      parcel.recycle()
    }
  }

  private fun ComplicationData.visible() = when (this) {
    is ShortTextComplicationData -> text.read() to monochromaticImage?.image?.resId
    is RangedValueComplicationData -> text!!.read() to value
    else -> error(type)
  }

  @Test fun everyVisibleTransitionChangesTheWireDataIncludingTheFirstAlertAfterAGap() {
    val future = alert.copy(onsetMillis = now + 60_001, expiresMillis = now + 239_999)
    val sample = weather.copy(staleAfterMillis = now + 499_999, location = place.copy(
      alerts = listOf(future), alertsValidUntilMillis = now + 315_001,
      hours = listOf(place.hours.first().copy(timestampMillis = now + 360_000, night = true))))
    for ((service, types) in supported) for (type in types) {
      var at = now - 60_000
      var previous = service.timeline(type, sample, at)
      assertEquals(if (type == SHORT_TEXT) ShortTextType else RangedValueType, previous.wire().type)
      var changes = 0
      while (true) {
        val next = app.nextComplicationChange(sample, at) ?: break
        val updated = service.timeline(type, sample, next)
        if (previous.at(next - 1).visible() != updated.at(next).visible()) {
          assertNotEquals("${service.javaClass.simpleName} $type a $next", previous.wire(), updated.wire())
          changes++
        }
        at = next
        previous = updated
      }
      assertEquals(if (service == warnings) 6 else 2, changes)
    }
  }

  @Test fun clockRollbackRebuildsTheTimelineFromTheNewTime() {
    val sample = weather.copy(location = place.copy(alerts = listOf(alert)))
    val requested = now + 1_200_000
    val later = warnings.timeline(SHORT_TEXT, sample, requested)
    assertEquals("Nessuna", later.short(requested).text.read())
    assertTrue(later.timelineEntries.all { it.validity.start.toEpochMilli() >= requested })
    val earlier = warnings.timeline(SHORT_TEXT, sample, now - 60_000)
    assertEquals("—", earlier.short(now - 1).text.read())
    assertNotSame(earlier.defaultComplicationData, earlier.at(now - 1))
    assertEquals("Vento", earlier.short().text.read())
    assertEquals("15°", current.timeline(SHORT_TEXT, weather, weather.fetchedAtMillis!!).short(weather.fetchedAtMillis!!).text.read())
    assertEquals("70%", rain.timeline(SHORT_TEXT, weather, now).short().text.read())
  }

  @Test fun cappedListGapsStayUnknownButLaterWarningsStillAppear() {
    val future = List(WatchWeather.MAX_ALERTS) { alert.copy(onsetMillis = now + 60_000) }
    val timeline = warnings.timeline(SHORT_TEXT, weather.copy(location = place.copy(alerts = future)), now)
    assertEquals("—", timeline.short(now).text.read())
    assertEquals("Vento", timeline.short(now + 60_000).text.read())
    assertEquals("—", timeline.short(alert.expiresMillis!!).text.read())
  }

  @Test fun firstDayNightTransitionChangesOnlyTheIcon() {
    for (night in listOf(false, true)) {
      val turn = now + 120_000
      val condition = place.current!!.copy(night = night)
      val hours = listOf(place.hours.first().copy(timestampMillis = now - 60_000, night = !night),
        place.hours.first().copy(timestampMillis = now + 60_000, night = night),
        place.hours.first().copy(timestampMillis = turn, night = !night))
      val sample = weather.copy(location = place.copy(current = condition, hours = hours))
      val timeline = current.timeline(SHORT_TEXT, sample, now)
      val symbol = conditionFor(condition.kind)
      assertEquals(symbol.icon(night), timeline.short(turn - 1).monochromaticImage!!.image.resId)
      assertEquals(symbol.icon(!night), timeline.short(turn).monochromaticImage!!.image.resId)
      assertEquals("15°", timeline.short(turn).text.read())
      assertEquals("—", timeline.short(weather.staleAfterMillis!!).text.read())
      val after = current.timeline(SHORT_TEXT, sample, turn + 1)
      assertEquals(symbol.icon(!night), after.short(turn + 1).monochromaticImage!!.image.resId)
      assertEquals(1, current.timeline(SHORT_TEXT, sample.copy(staleAfterMillis = turn), now).timelineEntries.size)
    }
  }

  @Test fun previewsAndImmutableTapForEveryAdvertisedType() {
    for ((service, types) in supported) {
      for (type in types) {
        val preview = requireNotNull(service.getPreviewData(type))
        assertEquals(type, preview.type)
        assertNull(preview.tapAction)
        val timeline = service.timeline(type, weather, now)
        for (value in listOf(timeline.at(now), timeline.defaultComplicationData)) {
          assertEquals(type, value.type)
          val tap = requireNotNull(value.tapAction)
          assertTrue(tap.isImmutable)
          assertEquals(WatchActivity::class.java.name, shadowOf(tap).savedIntent.component!!.className)
        }
      }
      assertNull(service.getPreviewData(LONG_TEXT))
    }
    assertEquals("15°", (current.getPreviewData(SHORT_TEXT) as ShortTextComplicationData).text.read())
    assertEquals("60%", (rain.getPreviewData(SHORT_TEXT) as ShortTextComplicationData).text.read())
    assertEquals("Vento", (warnings.getPreviewData(SHORT_TEXT) as ShortTextComplicationData).text.read())
  }

  @Test fun serviceReadsTheFileAtWatchTimeWithoutLaunchingActivity() = runBlocking {
    val time = System.currentTimeMillis()
    val old = weather.copy(generatedAtMillis = time - 7_200_000, fetchedAtMillis = time - 7_300_000,
      staleAfterMillis = time - 3_600_000, location = place.copy(nowcast = place.nowcast!!.copy(atMillis = time - 30_000)))
    app.noBackupFilesDir.resolve("meteo-v1.json").writeBytes(WatchWeatherCodec.encode(old))
    fun request() = ComplicationRequest(1, SHORT_TEXT, false)
    assertEquals("—", current.onComplicationRequest(request()).short(time).text.read())
    val fresh = rain.onComplicationRequest(request())
    assertEquals("70%", fresh.short(System.currentTimeMillis()).text.read())
  }
}
