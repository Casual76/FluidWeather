package dev.pampa.fluidweather.feature.home

import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyAtmosphereInput
import dev.pampa.fluidweather.core.ui.SkyAtmospherePolicy
import dev.pampa.fluidweather.core.ui.SkyAtmosphereSample
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.testing.pixels
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Quando il cielo si apre, o si copre, le nuvole sfumano: le ultime sparivano in un fotogramma, su un decimo dello schermo. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-mdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkyClearingTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val zone = ZoneId.of("Europe/Rome")
  private val now = LocalDateTime.parse("2026-06-24T17:00").atZone(zone).toInstant().toEpochMilli()

  private fun sky(kind: WeatherKind, cover: Double) =
    SkyState(
      phase = SolarEphemeris.phaseAt(now, 44.5, 11.34), kind = kind, cloudCoverPercent = cover, latitude = 44.5, longitude = 11.34,
      atmosphere = SkyAtmospherePolicy.derive(SkyAtmosphereInput(now, SkyAtmosphereSample(now, now, cloudCoverPercent = cover, relativeHumidityPercent = 85.0, precipitationRateMmPerHour = 0.0))),
    )

  private fun frame() {
    Snapshot.sendApplyNotifications()
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** Quanto schermo cambia di piu' di dieci livelli in un fotogramma solo, oltre a quello che cambia nei due accanto: uno scatto. */
  private fun worstJump(from: SkyState, to: SkyState): Float {
    SystemClock.setCurrentTimeMillis(now)
    var shown by mutableStateOf(from)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = false), systemBars = false) {
        WeatherScene(shown, SceneQuality.FULL, Modifier.fillMaxSize(), running = true, liveSky = true, zone = zone)
      }
    }
    repeat(90) { frame() }
    shown = to
    var before: IntArray? = null
    val changes = (0 until 85).map {
      frame()
      val image = compose.activity.pixels()
      val after = IntArray(image.width * image.height).also { all -> image.getPixels(all, 0, image.width, 0, 0, image.width, image.height) }
      val changed = before?.let { old -> after.indices.count { i -> listOf(0, 8, 16).any { shift -> abs((after[i] shr shift and 255) - (old[i] shr shift and 255)) > 10 } } } ?: 0
      before = after
      changed * 100f / after.size
    }
    return changes.windowed(3).maxOf { (left, middle, right) -> middle - maxOf(left, right) }.also { println("SCATTO $it, massimo ${changes.max()}") }
  }

  @Test fun leUltimeNuvoleSfumano() = worstJump(sky(WeatherKind.PARTLY_CLOUDY, 100.0), sky(WeatherKind.CLEAR, 5.0)).let { assertTrue("in un fotogramma solo cambia il $it%", it < 3f) }
  @Test fun lePrimeNuvoleArrivanoPianPiano() = worstJump(sky(WeatherKind.CLEAR, 5.0), sky(WeatherKind.PARTLY_CLOUDY, 100.0)).let { assertTrue("in un fotogramma solo cambia il $it%", it < 3f) }
}
