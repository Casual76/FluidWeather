package dev.pampa.fluidweather.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.accessibleIntervalLabel
import dev.pampa.fluidweather.strings.spokenMoment
import dev.pampa.fluidweather.strings.spokenWindFrom
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TalkBack dice le ore come una persona: prima leggeva «17:00 +01:00 [Europe/Rome]». Adesso e' sabato 24 ottobre 2026, le 14:20. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
class SpokenTimeTest {
  private val zone = ZoneId.of("Europe/Rome")
  private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private val now = at("2026-10-24T14:20")
  private val resources = ApplicationProvider.getApplicationContext<Context>().resources
  private fun moment(text: String, locale: Locale = Locale.ITALY) = spokenMoment(resources, at(text), zone, locale, now)
  private fun interval(from: Long, to: Long) = accessibleIntervalLabel(resources, from, to, zone, Locale.ITALY, now)

  @Before fun formats() = TimeFormats.invalidate()

  @Test fun iMomenti() {
    assertEquals("Oggi alle 17", moment("2026-10-24T17:00"))
    assertEquals("Oggi alle 14:20", moment("2026-10-24T14:20"))
    assertEquals("Domani all'1", moment("2026-10-25T01:00"))
    assertEquals("Domani a mezzanotte", moment("2026-10-25T00:00"))
    assertEquals("Ieri alle 9", moment("2026-10-23T09:00"))
    assertEquals("Lunedì 26 ottobre alle 8", moment("2026-10-26T08:00"))
  }

  @Test fun gliIntervalli() {
    assertEquals("Oggi alle 14:20, fino alle 15", interval(now, at("2026-10-24T15:00")))
    assertEquals("Oggi alle 22, fino a mezzanotte", interval(at("2026-10-24T22:00"), at("2026-10-25T00:00")))
    assertEquals("Oggi alle 23, fino a domani all'1", interval(at("2026-10-24T23:00"), at("2026-10-25T01:00")))
    assertEquals("Oggi alle 14:20, per meno di un minuto", interval(now, now + 8_000L))
  }

  /** Alle 3 del 25 ottobre l'orologio torna alle 2: le due mezze ore delle 2:30 si dicono diverse. */
  @Test fun lOraCheSiRipete() {
    val first = at("2026-10-25T02:30")
    assertEquals("Domani alle 2:30, ora legale, fino alle 2:30, ora solare", interval(first, first + 3_600_000L))
  }

  @Config(qualifiers = "en-rUS")
  @Test fun inInglese() {
    assertEquals("Today at 5\u00A0PM", moment("2026-10-24T17:00", Locale.US))
    assertEquals("Today at 2:20\u00A0PM, until 3\u00A0PM", accessibleIntervalLabel(resources, now, at("2026-10-24T15:00"), zone, Locale.US, now))
  }

  @Test fun ilVento() {
    assertEquals("da nord-est", spokenWindFrom(resources, 40.0))
    assertEquals("da nord", spokenWindFrom(resources, 350.0))
  }
}
