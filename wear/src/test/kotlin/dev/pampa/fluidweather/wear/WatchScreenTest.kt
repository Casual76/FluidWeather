package dev.pampa.fluidweather.wear

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import dev.antigravity.fluidengine.wear.ambient.FluidAmbientState
import dev.pampa.fluidweather.wear.contract.WatchWeather
import java.io.File
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w192dp-h192dp-round-watch-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class WatchScreenTest {
  @get:Rule val compose = createEmptyComposeRule()
  private var snapshot by mutableStateOf<WatchWeather?>(weather)
  private var fontScale by mutableFloatStateOf(1f)
  private var ambient by mutableStateOf(false)
  private var refresh by mutableStateOf(RefreshState.Idle)
  private var requests = 0
  private lateinit var activity: ComponentActivity

  private val deviceZone = TimeZone.getDefault()

  @Before fun matchWatchAndPhoneZone() {
    TimeZone.setDefault(TimeZone.getTimeZone(place.zoneId))
  }

  @After fun restoreDeviceZone() {
    TimeZone.setDefault(deviceZone)
  }

  private fun show() {
    val host = Robolectric.buildActivity(ComponentActivity::class.java)
    host.get().requestWindowFeature(Window.FEATURE_NO_TITLE)
    activity = host.setup().get()
    activity.enableEdgeToEdge()
    activity.setContent {
      CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).testTag("round")) {
          val page = weatherPage(activity, snapshot, now, refresh)
          WatchScreen(page, FluidAmbientState.preview(ambient, burnInProtectionRequired = true)) { requests++ }
        }
      }
    }
    compose.waitForIdle()
  }

  @Test fun talkBackCanRefreshEvenWhenEmpty() {
    snapshot = null
    show()
    trigger("Apri Fluid Weather sul telefono")
    assertEquals(1, requests)
  }

  private fun trigger(description: String) {
    val node = compose.onNodeWithContentDescription(description)
    val action = node.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
    assertEquals("Aggiorna", action.label)
    compose.runOnIdle { assertTrue(action.action()) }
  }

  @Test fun refreshOnlyOnHeading() {
    show()
    trigger("Adesso")
    compose.onNodeWithContentDescription("Fluid Weather").assertDoesNotExist()
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).assertCountEquals(1)
    assertEquals(1, requests)
  }

  @Test fun queuedStatePersistsAndAnotherPullExplainsTheWait() {
    refresh = RefreshState.Queued
    show()
    compose.mainClock.advanceTimeBy(4000)
    compose.onNodeWithContentDescription("In coda").assertIsDisplayed()
    compose.onNodeWithTag("round").performTouchInput { swipeDown() }
    compose.onNodeWithText("Aggiornamento già in corso").assertIsDisplayed()
    assertEquals(0, requests)
    refresh = RefreshState.Updated
    compose.onNodeWithContentDescription("In coda").assertDoesNotExist()
  }

  @Test fun ambientIncludesAnActiveAlert() {
    snapshot = weather.copy(location = place.copy(alerts = listOf(alert)))
    ambient = true
    show()
    compose.onNodeWithText("14:30").assertIsDisplayed()
    compose.onNodeWithContentDescription("Allerta, Grave. Vento forte").assertIsDisplayed()
  }

  @Test fun touchPullAndNormalScroll() {
    show()
    val screen = compose.onNodeWithTag("round")
    screen.performTouchInput { swipeDown() }
    compose.runOnIdle { assertEquals(1, requests) }
    screen.performTouchInput { swipeUp() }
    compose.waitForIdle()
    screen.performTouchInput { swipeDown() }
    compose.runOnIdle { assertEquals(1, requests) }
  }

  @Test fun rotaryAtTopNeverArmsOrRefreshes() {
    show()
    val screen = compose.onNodeWithTag("round")
    for (delta in listOf(-1f, -100f, -1000f)) {
      screen.performRotaryScrollInput { repeat(6) { rotateToScrollVertically(delta) } }
      compose.mainClock.advanceTimeByFrame()
      compose.onNodeWithTag("pull-arc").assertDoesNotExist()
      compose.mainClock.advanceTimeBy(600)
      compose.runOnIdle { assertEquals(0, requests) }
    }
  }

  @Test fun longOfficialAlertIsReadableThroughTheLastInstruction() {
    val description = "Raffiche lungo la costa. ".repeat(45) + "…"
    val instruction = "Resta al riparo. Non sostare sotto gli alberi."
    val bulletin = alert.copy(description = description, instruction = instruction)
    snapshot = weather.copy(location = place.copy(alerts = listOf(bulletin)))
    fontScale = 1.5f
    show()
    val rows = weatherPage(activity, snapshot, now, refresh).rows
    val list = compose.onNode(hasScrollToIndexAction())
    for (text in listOf(description, instruction)) {
      list.performScrollToIndex(1 + rows.indexOfFirst { it.text == text })
      compose.onNodeWithContentDescription(text).assertIsDisplayed()
    }
  }

  @Test fun smallRound() = captures(192)

  @Test
  @Config(qualifiers = "it-rIT-w225dp-h225dp-round-watch-xhdpi")
  fun largeRound() = captures(225)

  private fun captures(dp: Int) {
    show()
    fun capture(name: String) {
      compose.waitForIdle()
      val image = compose.runOnIdle {
        val content = activity.findViewById<android.view.View>(android.R.id.content)
        Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
          content.draw(Canvas(it))
        }
      }
      val dir = File(requireNotNull(System.getProperty("wear.captures"))).apply { mkdirs() }
      File(dir, "$dp-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
      assertEquals(dp * 2, image.width)
      assertEquals(dp * 2, image.height)
      val pixels = IntArray(image.width * image.height)
      image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
      assertTrue("Scatto vuoto: $name", pixels.count { it and 0xffffff != 0 } > dp)
    }
    capture("completo")
    refresh = RefreshState.Queued
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(4000)
    capture("in-corso")
    refresh = RefreshState.Idle
    snapshot = weather.copy(staleAfterMillis = now)
    capture("vecchio")
    compose.onNodeWithContentDescription("Non aggiornato alle 14:20").assertIsDisplayed()
    snapshot = null
    capture("vuoto")
    // Un ritiro sostituisce la pagina lunga con un avviso. Il gesto parte dalla nuova cima.
    compose.onNodeWithTag("round").performTouchInput { swipeDown() }
    compose.runOnIdle { assertEquals(1, requests) }
    snapshot = weather.copy(location = place.copy(alerts = listOf(alert)))
    capture("allerta")
    compose.onNodeWithContentDescription("Allerta, Grave. Vento forte").assertIsDisplayed()
    val rows = weatherPage(activity, snapshot, now, refresh).rows
    val list = compose.onNode(hasScrollToIndexAction())
    fun scrollTo(key: String) {
      // Il primo elemento della colonna è il margine del gesto, poi le righe della pagina.
      val index = rows.indexOfFirst { it.key == key }
      check(index >= 0)
      list.performScrollToIndex(index + 1)
      compose.waitForIdle()
    }
    scrollTo("alert-0")
    capture("allerta-dettaglio")
    scrollTo("window-1")
    capture("pioggia")
    scrollTo("hour-$now")
    capture("ore")
    scrollTo("day-2026-12-15")
    capture("giorni")
    list.performScrollToIndex(0)
    snapshot = weather
    fontScale = 1.5f
    capture("grande")
    fontScale = 1f
    ambient = true
    capture("ambient")
    snapshot = weather.copy(location = place.copy(alerts = listOf(alert)))
    capture("ambient-allerta")
    compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).assertCountEquals(0)
  }
}
