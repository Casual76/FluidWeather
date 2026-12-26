package dev.pampa.fluidweather

import android.app.Application
import android.os.SystemClock
import android.view.View
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], application = Application::class)
class StartupFrameTest {
  private val view = View(ApplicationProvider.getApplicationContext<Application>())

  @Test fun unaPaginaGiaProntaSiDisegnaSubito() {
    view.keepSystemSplash(SystemClock.elapsedRealtime()) { true }
    assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
  }

  @Test fun soloIlPrimoDisegnoAspettaLaPagina() {
    var ready = false
    view.keepSystemSplash(SystemClock.elapsedRealtime()) { ready }
    assertTrue(view.viewTreeObserver.dispatchOnPreDraw())
    ready = true
    assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
    ready = false
    assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
  }

  @Test fun iDueSecondiPartonoDallAvvio() {
    val start = SystemClock.elapsedRealtime()
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_999))
    view.keepSystemSplash(start) { false }
    assertTrue(view.viewTreeObserver.dispatchOnPreDraw())
    ShadowSystemClock.advanceBy(Duration.ofMillis(1))
    assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
  }

  @Test @Config(sdk = [26, 30])
  fun primaDiAndroid12IlDisegnoRestaLibero() {
    view.keepSystemSplash(SystemClock.elapsedRealtime()) { false }
    assertFalse(view.viewTreeObserver.dispatchOnPreDraw())
  }
}
