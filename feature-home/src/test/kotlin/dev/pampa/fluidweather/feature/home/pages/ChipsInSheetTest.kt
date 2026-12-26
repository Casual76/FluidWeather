package dev.pampa.fluidweather.feature.home.pages

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasIsGlass
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.ui.DetailSheetDetents
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.drawnTexts
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il foglio e i chip veri, a meta' su un fondo scuro e a tutta altezza sopra il bianco. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w480dp-h1400dp-mdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChipsInSheetTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private var mark by mutableStateOf(Color.Red)
  private var onSheet = false

  private fun open(title: Int, large: Boolean, page: @Composable () -> Unit) {
    var visible by mutableStateOf(false)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val host = rememberFluidGlassModalHostState()
        Box(Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(if (large) Color.White else BlackSheetColor))
          // Come in Home. Con l'host di ripiego i chip potevano campionare il cielo invece del foglio.
          CompositionLocalProvider(
            LocalFluidCanvasBackdrop provides backdrop, LocalGlassBackdrop provides backdrop, LocalFluidGlassModalHostState provides host,
          ) {
            if (visible) BlackSheet(
              title = stringResource(title), onDismiss = {},
              detents = if (large) setOf(FluidSheetDetent.Large) else DetailSheetDetents,
            ) {
              val sheet = LocalFluidCanvasBackdrop.current
              val ownGlass = LocalFluidCanvasIsGlass.current && sheet != null && sheet !== backdrop
              SideEffect { onSheet = ownGlass }
              // Il cambio di colore chiede un nuovo disegno e permette di riconoscerlo nella fotografia.
              // Disegnato per ultimo, il segno non prende l'ombra dei chip della prima fila.
              Spacer(Modifier.size(8.dp).testTag("segno").zIndex(1f).drawBehind { drawRect(mark) })
              page()
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    // Il fondale dev'essere gia' registrato quando si apre il foglio.
    compose.waitForIdle()
    compose.mainClock.autoAdvance = false
    visible = true
    glass.settle(compose)
    assertTrue("Il foglio non ha il suo vetro", onSheet)
  }

  /** «Prossime 6 ore» compare anche nel riepilogo. Conta solo l'inchiostro dentro il suo chip. */
  private fun read(name: String, chips: Map<String, String?>) {
    mark = if (mark == Color.Red) Color.Green else Color.Red
    glass.settle(compose, fresh = false)
    val image = compose.activity.pixels()
    try {
      val center = compose.onNodeWithTag("segno").fetchSemanticsNode().boundsInWindow.center
      assertEquals("Il foglio non si e' ridisegnato", mark.toArgb(), image.getPixel(center.x.toInt(), center.y.toInt()))
      compose.activity.shoot("chip/$name")
      val drawn = compose.activity.window.decorView.drawnTexts()
      for ((label, tag) in chips) {
        val chip = if (tag == null) compose.onNodeWithText(label) else compose.onNodeWithTag(tag)
        val bounds = chip.assertIsDisplayed().fetchSemanticsNode().boundsInWindow
        val ink = drawn.filter { it.text == label && bounds.contains(it.ink.center) }
        assertTrue("$name «$label» non disegnata nel chip", ink.isNotEmpty())
        val ratio = ink.mapNotNull { it.contrast(image) }.minOrNull()
          ?: throw AssertionError("$name «$label» contrasto non misurabile")
        assertTrue("$name «$label» contrasto $ratio", ratio >= 4.5f)
      }
    } finally {
      image.recycle()
    }
  }

  private fun days(large: Boolean) {
    val zone = ZoneId.of("Europe/Rome")
    val today = LocalDate.of(2026, 6, 21)
    val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val hour = 3_600_000L
    val now = midnight + 13 * hour
    SystemClock.setCurrentTimeMillis(now)
    val state = HomeUiState(
      loading = false, dataAtMillis = now, snapshotZoneId = zone.id,
      fusedHours = List(24 * 3) { h ->
        FusedHour(midnight + h * hour, mapOf(
          FusionVariables.PRECIP_PROBABILITY to FusedValue(20.0, emptyList()),
          FusionVariables.PRECIPITATION to FusedValue(0.0, emptyList()),
        ), WeatherKind.CLOUDY)
      },
    )
    val chips = mapOf(
      compose.activity.getString(R.string.precip_next_6h) to "precip_next_six",
      compose.activity.getString(R.string.precip_quality_today) to "precip_day_0",
      TimeFormats.shortDate(today.plusDays(1), Locale.ITALY) to "precip_day_1",
      TimeFormats.shortDate(today.plusDays(2), Locale.ITALY) to "precip_day_2",
    )
    open(R.string.widget_precipitation, large) { PrecipitationPage(state) }
    val size = if (large) "intero" else "meta"
    compose.onNodeWithTag("precip_next_six").assertIsSelected()
    read("precipitazioni-$size", chips)
    compose.onNodeWithTag("precip_day_0").performSemanticsAction(SemanticsActions.OnClick)
    glass.settle(compose, fresh = false)
    compose.onNodeWithTag("precip_day_0").assertIsSelected()
    read("precipitazioni-$size-oggi", chips)
  }

  @Test fun iGiorniPrimaEDopoIlTocco() = days(large = false)
  @Test fun iGiorniAFoglioIntero() = days(large = true)

  @Test fun laFilaSenzaUnaScelta() {
    val labels = listOf(R.string.common_yesterday, R.string.common_today, R.string.common_tomorrow, R.string.moon_plus_7)
      .map { compose.activity.getString(it) }
    open(R.string.widget_moon, large = false) { ChipRow(labels, selectedIndex = -1) {} }
    read("luna", labels.associateWith { null })
  }
}
