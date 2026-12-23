package dev.pampa.fluidweather.wear

import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.wear.compose.foundation.LocalReduceMotion
import dev.antigravity.fluidengine.wear.ambient.FluidAmbientState
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val EN = "en-rUS-w192dp-h192dp-round-watch-xhdpi"

/** L'orologio piu' piccolo, da 192 dp, dalla prima riga all'ultima e sempre acceso: come `HomeReadabilityTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w192dp-h192dp-round-watch-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchReadabilityTest {
  @get:Rule val compose = createEmptyComposeRule()
  private val zone = TimeZone.getDefault()
  private val language = Locale.getDefault()
  @Before fun rome() = TimeZone.setDefault(TimeZone.getTimeZone(place.zoneId))
  @After fun restore() { TimeZone.setDefault(zone); Locale.setDefault(language) }

  /** Una freccia a fine riga: il suo numero e' andato a capo, e non si sa piu' di che cosa parla. */
  private fun looseArrows() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
    val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.single()
    val text = layout.layoutInput.text.text
    (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }.filter { it.endsWith("↑") || it.endsWith("↓") }.map { "«$text»: a fine riga c'e' «$it»" }
  }

  private fun everythingReads(locale: Locale) {
    Locale.setDefault(locale)
    val long = weather.copy(languageTag = locale.toLanguageTag(), location = place.copy(
      name = "Castellammare di Stabia", current = place.current!!.copy(temperatureC = -12.0, minC = -5.0, maxC = 3.0, kind = WeatherKind.THUNDERSTORM), alerts = listOf(alert),
      days = place.days.map { it.copy(minC = -5.0, maxC = 3.0) },
    ))
    val problems = listOf(false, true).flatMap { ambient ->
      val host = Robolectric.buildActivity(ComponentActivity::class.java)
      host.get().requestWindowFeature(Window.FEATURE_NO_TITLE)
      val activity = host.setup().get()
      activity.enableEdgeToEdge()
      val page = weatherPage(activity, long, now, RefreshState.Idle)
      activity.setContent {
        CompositionLocalProvider(
          LocalReduceMotion provides true, LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale),
        ) { WatchScreen(page, FluidAmbientState.preview(ambient)) { InteractivePage(page) {} } }
      }
      val name = "orologio-${locale.language}-${(activity.resources.configuration.fontScale * 100).toInt()}"
      val found = if (ambient) {
        compose.waitForIdle()
        activity.shoot("$name-sempre-acceso")
        compose.unreadableTexts().map { "sempre acceso: $it" }
      } else (0..page.rows.size step 2).flatMap { row ->
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(row)
        compose.waitForIdle()
        if (row < 12) activity.shoot("$name-$row")
        compose.unreadableTexts() + compose.badlySpoken() + looseArrows()
      }
      host.pause().stop().destroy()
      found
    }
    assertEquals("Scritte che non si leggono intere", "", problems.distinct().joinToString("\n"))
  }

  @Test fun `in italiano`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.15f) fun `in italiano, testo appena piu' grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `in italiano, testo grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `in italiano, testo doppio`() = everythingReads(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `in inglese`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `in inglese, testo doppio`() = everythingReads(Locale.US)
}
