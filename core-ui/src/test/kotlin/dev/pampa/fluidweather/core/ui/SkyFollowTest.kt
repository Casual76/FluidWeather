package dev.pampa.fluidweather.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** La testata che si allarga sposta il sole di una trentina di dp: ci deve scivolare, non saltare. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-w360dp-h800dp-mdpi")
class SkyFollowTest {

  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  /** «Sereno», e poi «Parzialmente nuvoloso», che accanto lascia meno cielo. */
  private val text = SkyText(110f, 250f, 300f, 360f, 92f, 205f, 247f)

  private fun widen(animated: Boolean): List<Offset> {
    lateinit var follow: SkyFollow
    compose.setContent { follow = rememberSkyFollow(text, animated)!! }
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    fun sun() = follow.place(0.3f, 0.3f, 360f, 800f)
    val places = mutableListOf(sun())
    compose.runOnUiThread { text.leftPx = 68f; text.rightPx = 292f; Snapshot.sendApplyNotifications() }
    repeat(60) { compose.mainClock.advanceTimeBy(16L); places += sun() }
    assertEquals(TextOnSky.place(0.3f, 0.3f, text, 360f, 800f), places.last())
    assertTrue("Il sole doveva spostarsi: $places", (places.first() - places.last()).getDistance() > 15f)
    return places
  }

  private fun List<Offset>.steps() = zipWithNext { a, b -> (a - b).getDistance() }

  @Test
  fun `il sole scivola al suo posto nuovo`() {
    val steps = widen(animated = true).steps()
    assertTrue("Un salto di ${steps.max()} dp", steps.max() < 3f)
  }

  @Test
  fun `col movimento ridotto ci va subito`() {
    assertEquals(1, widen(animated = false).steps().count { it > 0f })
  }
}
