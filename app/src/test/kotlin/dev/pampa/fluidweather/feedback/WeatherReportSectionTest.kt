package dev.pampa.fluidweather.feedback

import dev.antigravity.fluidengine.diagnostics.FluidPrivacyScrubber
import dev.antigravity.fluidengine.diagnostics.FluidReportSectionStatus
import dev.antigravity.fluidengine.diagnostics.FluidReportSections
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WeatherReportSectionTest {

  @Before
  fun setUp() {
    FluidReportSections.clear()
  }

  @After
  fun tearDown() {
    FluidReportSections.clear()
  }

  @Test
  fun `formatted weather section contains only technical metadata and passes FluidPrivacyScrubber untouched`() {
    val snapshot = WeatherReportSnapshot(
      barometerAvailable = true,
      samplingMode = "BILANCIATA",
      continuousWhileOpen = false,
      calibrated = true,
      calibrationConfidencePct = 92,
      savedPlacesCount = 3,
      routineWindowsCount = 2,
      configuredProviderKeysCount = 1,
      fusionOverride = "auto",
      widgetStyle = "SKY",
      pampaAccountState = "signed_in",
      iconSet = "dark",
      ariaStatus = "ready=true tools=true page=true protocol=4",
      recentCrashesCount = 1,
      lastCrashType = "IllegalStateException",
    )

    val text = WeatherReportSection.format(snapshot)
    assertEquals(text, FluidPrivacyScrubber.scrub(text))
    assertTrue(text.contains("barometerAvailable=true"))
    assertTrue(text.contains("savedPlacesCount=3"))
    assertTrue(text.contains("configuredProviderKeysCount=1"))
    val unreadable = WeatherReportSection.format(snapshot.copy(configuredProviderKeysCount = null))
    assertTrue(unreadable.contains("configuredProviderKeysCount=unknown"))
    val removed = WeatherReportSection.format(snapshot.copy(configuredProviderKeysCount = 0))
    assertTrue(removed.contains("configuredProviderKeysCount=0"))
    assertTrue(text.contains("pampaAccount=signed_in"))
    assertTrue(text.contains("iconSet=dark"))
    assertTrue(text.contains("lastCrashType=IllegalStateException"))
    // Zero raw timestamps, coordinates, emails or secret markers.
    assertFalse(Regex("\\d{10,}").containsMatchIn(text))
  }

  @Test
  fun `sanitizeFusionOverride allows only ProviderRegistry ids and strips arbitrary dirty input`() {
    assertEquals("auto", WeatherReportSection.sanitizeFusionOverride(null))
    assertEquals("auto", WeatherReportSection.sanitizeFusionOverride("   "))
    assertEquals(ProviderRegistry.MET_NORWAY, WeatherReportSection.sanitizeFusionOverride(ProviderRegistry.MET_NORWAY))
    assertEquals(ProviderRegistry.OPEN_METEO, WeatherReportSection.sanitizeFusionOverride("  open-meteo  "))
    assertEquals("unknown", WeatherReportSection.sanitizeFusionOverride("mario.rossi@example.com"))
    assertEquals("unknown", WeatherReportSection.sanitizeFusionOverride("Via Roma 14 Firenze"))
    assertEquals("unknown", WeatherReportSection.sanitizeFusionOverride("sk-secret-token-1234567890"))
  }

  @Test
  fun `FluidReportSections collects weather section lazily only on submit`() = runBlocking {
    var calls = 0
    FluidReportSections.add(WeatherReportSection.KEY, title = "Weather & sensor status", titleItalian = "Stato meteo e sensore") {
      calls++
      "barometerAvailable=true\nsavedPlacesCount=2"
    }

    assertEquals(0, calls)
    val results = FluidReportSections.collect(keys = listOf(WeatherReportSection.KEY))
    assertEquals(1, calls)
    assertEquals(1, results.size)
    assertEquals(FluidReportSectionStatus.Collected, results.single().status)
    assertTrue(results.single().text.contains("savedPlacesCount=2"))
  }
}
