package dev.pampa.fluidweather.wear

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import dev.pampa.fluidweather.freshRecomposer
import java.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchSettingsRowTest {
  @Test fun loStatoRestaVisibileInStartedESiRicontrollaAlRientro() {
    val source = MutableStateFlow(WatchStatus.INSTALLED)
    val states = mutableListOf<WatchStatus>()
    var detects = 0
    val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    val jobs = Job()
    fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    try {
      controller.get().setContent(freshRecomposer(jobs)) {
        val status = rememberWatchStatus(source) { detects++ }
        SideEffect { states += status }
      }
      frame()
      assertEquals(1, detects)
      assertEquals(WatchStatus.INSTALLED, states.last())
      controller.pause()
      frame()
      assertEquals(WatchStatus.INSTALLED, states.last())
      controller.resume()
      frame()
      assertEquals(2, detects)
      assertFalse(states.contains(WatchStatus.NONE))
    } finally {
      controller.pause().stop().destroy()
      jobs.cancel()
    }
  }
}
