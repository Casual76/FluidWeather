package dev.pampa.fluidweather.wear

import android.graphics.drawable.Icon
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.data.ComplicationType.*
import androidx.wear.watchface.complications.datasource.ComplicationDataTimeline
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import dev.antigravity.fluidengine.wear.tiles.FluidComplications
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.*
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
    current to listOf(SHORT_TEXT, MONOCHROMATIC_IMAGE, SMALL_IMAGE),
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

  @Test fun observationCanExpireBeforeTheForecastInAllThreeFormats() {
    val expiry = now + 15_000
    val early = weather.copy(location = place.copy(current = place.current!!.copy(staleAfterMillis = expiry)))
    for (sample in listOf(early, weather.copy(staleAfterMillis = expiry))) {
      val timeline = current.timeline(SHORT_TEXT, sample, now)
      assertEquals("15°", timeline.short(expiry - 1).text.read())
      assertEquals("—", timeline.short(expiry).text.read())
      assertEquals("—", current.timeline(SHORT_TEXT, sample, expiry).short(expiry).text.read())
      fun icon(value: ComplicationData): Icon = when (value) {
        is MonochromaticImageComplicationData -> value.monochromaticImage.image
        is SmallImageComplicationData -> value.smallImage.image
        else -> error(value.type)
      }
      for (type in listOf(MONOCHROMATIC_IMAGE, SMALL_IMAGE)) {
        val images = current.timeline(type, sample, now)
        assertEquals(R.drawable.weather_mostly_clear_day, icon(images.at(expiry - 1)).resId)
        assertEquals(R.drawable.complication_dash, icon(images.at(expiry)).resId)
      }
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
          is MonochromaticImageComplicationData -> assertEquals(R.drawable.complication_dash, value.monochromaticImage.image.resId)
          is SmallImageComplicationData -> assertEquals(R.drawable.complication_dash, value.smallImage.image.resId)
          else -> fail(type.name)
        }
      }
    }
  }

  @Test fun onlyAValidCheckCanSayNoAlerts() {
    fun check(status: WatchAlertsStatus, text: String, speech: String, lang: String = "it") {
      val sample = weather.copy(languageTag = lang, location = place.copy(current = null, alertsStatus = status))
      val short = warnings.timeline(SHORT_TEXT, sample, now).short()
      assertEquals(text, short.text.read())
      assertEquals(speech, short.contentDescription!!.read())
      assertEquals(R.drawable.complication_alert_outline, short.monochromaticImage!!.image.resId)
    }
    check(WatchAlertsStatus.OK, "Nessuna", "Nessuna allerta")
    check(WatchAlertsStatus.OFF, "Spente", "Allerte spente")
    check(WatchAlertsStatus.NOT_COVERED, "Fuori", "Zona non coperta")
    check(WatchAlertsStatus.UNAVAILABLE, "—", "Allerte non disponibili")
    check(WatchAlertsStatus.OK, "None", "No alerts", "en")
    check(WatchAlertsStatus.OFF, "Off", "Alerts off", "en")
    check(WatchAlertsStatus.NOT_COVERED, "Outside", "Area not covered", "en")
    check(WatchAlertsStatus.UNAVAILABLE, "—", "Alerts unavailable", "en")
    val unchecked = weather.copy(location = place.copy(alertsCheckedAtMillis = null, alerts = listOf(alert)))
    assertEquals("—", warnings.timeline(SHORT_TEXT, unchecked, now).short().text.read())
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
    assertEquals("G Vento", first.text.read())
    assertEquals("Allerta grave per Vento forte", first.contentDescription!!.read())
    assertEquals(R.drawable.complication_alert, first.monochromaticImage!!.image.resId)
    assertEquals("E Neve", timeline.short(snow.onsetMillis!!).text.read())
    assertEquals("G Vento", timeline.short(snow.expiresMillis!!).text.read())
    assertEquals("Nessuna", timeline.short(wind.expiresMillis!!).text.read())
    assertEquals("—", timeline.short(place.alertsValidUntilMillis!!).text.read())
    assertEquals("Allerte non disponibili", timeline.short(place.alertsValidUntilMillis!!).contentDescription!!.read())
    assertEquals("—", warnings.timeline(SHORT_TEXT, sample, now + 2_000_000).short(now + 2_000_000).text.read())
  }

  @Test fun theCheckExpiresEvenWithAnAlertStillInForce() {
    val sample = weather.copy(languageTag = "en-GB", location = place.copy(
      alerts = listOf(alert.copy(event = "Strong wind", expiresMillis = null)), alertsValidUntilMillis = now + 30_000))
    val timeline = warnings.timeline(SHORT_TEXT, sample, now)
    assertEquals("S Stro…", timeline.short().text.read())
    assertEquals("Weather alert, severe, Strong wind", timeline.short().contentDescription!!.read())
    assertEquals("—", timeline.short(now + 30_000).text.read())
    assertEquals("Alerts unavailable", timeline.short(now + 30_000).contentDescription!!.read())
    assertEquals("Chance of rain in the next few hours, 70%",
      rain.timeline(SHORT_TEXT, sample, now).short().contentDescription!!.read())
  }

  @Test fun partialSecondsAreNeverRoundedIntoFalseCertainty() {
    val future = alert.copy(onsetMillis = now + 1234, expiresMillis = now + 3456)
    val sample = weather.copy(location = place.copy(alerts = listOf(future), alertsValidUntilMillis = now + 3520))
    val timeline = warnings.timeline(SHORT_TEXT, sample, now)
    assertEquals("Nessuna", timeline.short(now + 999).text.read())
    assertEquals("—", timeline.short(now + 1000).text.read())
    assertEquals("G Vento", timeline.short(now + 2000).text.read())
    assertEquals("—", timeline.short(now + 3000).text.read())
    assertTrue(timeline.timelineEntries.all { it.validity.start.epochSecond < it.validity.end.epochSecond })
  }

  @Test fun allSeveritiesKeepCompleteSpeechAndFitSevenCharacters() {
    val event = "Gelo🥶 nella notte"
    for (lang in listOf("it", "en")) {
      val labels = WatchSeverity.entries.map { severity ->
        val sample = weather.copy(languageTag = lang,
          location = place.copy(alerts = listOf(alert.copy(event = event, severity = severity))))
        val value = warnings.timeline(SHORT_TEXT, sample, now).short()
        assertTrue(value.contentDescription!!.read().contains(event))
        val label = value.text.read()
        assertTrue(label.length in 1..7)
        assertEquals(label, label.encodeToByteArray().decodeToString())
        label
      }
      assertEquals(WatchSeverity.entries.size, labels.distinct().size)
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
    assertEquals("G Vento", (warnings.getPreviewData(SHORT_TEXT) as ShortTextComplicationData).text.read())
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
