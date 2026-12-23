package dev.pampa.fluidweather.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.spokenWhen
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** La barra delle allerte dice quando come lo direbbe una persona. Adesso e' martedi' 22 dicembre 2026, le 14:20. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
class AlertWhenTest {
  private val zone = ZoneId.of("Europe/Rome")
  private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private val now = at("2026-12-22T14:20")

  private fun spoken(from: String?, to: String?): String? = OfficialAlert(
    id = "1", source = OfficialAlertSource.METEOALARM, event = "", severity = null, headline = null, description = null,
    instruction = null, areaDescription = null, sender = null, onsetMillis = from?.let(::at), expiresMillis = to?.let(::at), link = null,
  ).spokenWhen(ApplicationProvider.getApplicationContext<Context>(), zone, now)

  @Before @After fun formats() = TimeFormats.invalidate()

  @Test fun quandoFinisce() {
    assertEquals("Fino alle 18:30", spoken("2026-12-22T09:00", "2026-12-22T18:30"))
    assertEquals("Fino alle 21", spoken(null, "2026-12-22T21:00"))
    assertEquals("Fino a mezzanotte", spoken(null, "2026-12-22T23:59"))
    assertEquals("Fino a mezzanotte", spoken(null, "2026-12-22T23:59:59"))
    assertEquals("Fino a mezzanotte", spoken(null, "2026-12-23T00:00"))
    assertEquals("Fino a domani alle 9", spoken(null, "2026-12-23T09:00"))
    assertEquals("Fino a domani all'1", spoken(null, "2026-12-23T01:00"))
    assertEquals("Fino a tutto domani", spoken(null, "2026-12-23T23:59"))
    assertEquals("Fino a tutto giovedì", spoken(null, "2026-12-24T23:59"))
    assertEquals("Fino a lunedì alle 11", spoken(null, "2026-12-28T11:00"))
    assertEquals("un altro martedì", "Fino a martedì 29 dicembre alle 11", spoken(null, "2026-12-29T11:00"))
  }

  @Test fun quandoComincia() {
    assertEquals("Dalle 21", spoken("2026-12-22T21:00", "2026-12-23T18:00"))
    assertEquals("Da mezzanotte", spoken("2026-12-23T00:00", "2026-12-23T18:00"))
    assertEquals("Da domani alle 9", spoken("2026-12-23T09:00", "2026-12-23T18:00"))
    assertEquals("Da giovedì", spoken("2026-12-24T00:00", null))
    assertEquals("Da giovedì all'1:30", spoken("2026-12-24T01:30", null))
    assertNull(spoken("2026-12-22T09:00", null))
  }

  @Config(qualifiers = "en-rUS")
  @Test fun inInglese() {
    assertEquals("Until 6:30\u00A0PM", spoken(null, "2026-12-22T18:30"))
    assertEquals("Until midnight", spoken(null, "2026-12-22T23:59"))
    assertEquals("Until tomorrow at 9\u00A0AM", spoken(null, "2026-12-23T09:00"))
    assertEquals("Through Thursday", spoken(null, "2026-12-24T23:59"))
    assertEquals("From tomorrow at 1\u00A0PM", spoken("2026-12-23T13:00", null))
  }
}
