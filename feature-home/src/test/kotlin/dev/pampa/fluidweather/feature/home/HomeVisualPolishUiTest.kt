package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasIsGlass
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluidphysics.rememberFluidMorphMenuState
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEngine
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.FluidHaptics
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.AnimatedObservedConditionIcon
import dev.pampa.fluidweather.core.ui.AnimatedTwilightIcon
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.Charts
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.ProvideWeatherIconClock
import dev.pampa.fluidweather.strings.R
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.robolectric.RuntimeEnvironment
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeVisualPolishUiTest {
  @get:Rule val compose = createComposeRule()

  @Test
  fun glassTileForcesDarkSideAndWhiteInkOverLiveBackdropEvenInLightTheme() {
    var observedDarkSide = false
    var observedIsGlass = false
    var observedBackdropNonNull = false
    var observedContentColor = Color.Unspecified
    var clickCount = 0

    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.width(360.dp)) {
          Box(
            Modifier
              .size(360.dp, 200.dp)
              .background(Color(0xFF1A3A6E))
              .glassBackdropSource(backdrop),
          )
          CompositionLocalProvider(LocalFluidCanvasBackdrop provides backdrop) {
            GlassTile(
              onClick = { clickCount++ },
              onClickLabel = "Apri dettagli",
              modifier = Modifier.testTag("test_glass_tile"),
            ) {
              observedDarkSide = LocalFluidSurfaceSide.current == true
              observedIsGlass = LocalFluidCanvasIsGlass.current
              observedBackdropNonNull = LocalGlassBackdrop.current != null
              observedContentColor = LocalContentColor.current
              Text("Testo su vetro")
            }
          }
        }
      }
    }

    compose.onNodeWithTag("test_glass_tile")
      .assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .assert(SemanticsMatcher("onClick label") { it.config[SemanticsActions.OnClick].label == "Apri dettagli" })
      .performClick()

    assertTrue("GlassTile must set LocalFluidSurfaceSide=true on live sky canvas", observedDarkSide)
    assertTrue("GlassTile must set LocalFluidCanvasIsGlass=true on live sky canvas", observedIsGlass)
    assertTrue("GlassTile must publish LocalGlassBackdrop for nested glass controls", observedBackdropNonNull)
    assertEquals(Color.White, observedContentColor)
    assertEquals("GlassTile labelled click must fire exactly once", 1, clickCount)
  }

  @Test
  fun glassTilePreservesRadioButtonRoleDisabledStateAndMergedText() {
    var disabledClicks = 0
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        GlassTile(
          onClick = { disabledClicks++ },
          role = Role.RadioButton,
          enabled = false,
          modifier = Modifier
            .testTag("disabled_radio_tile")
            .semantics { selected = true },
        ) {
          Text("Vetro completo")
          Text("Non disponibile su questo dispositivo")
        }
      }
    }

    compose.onNodeWithTag("disabled_radio_tile")
      .assertIsDisplayed()
      .assertIsNotEnabled()
      .assertIsSelected()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .performClick()

    assertEquals("Disabled GlassTile must not fire onClick", 0, disabledClicks)
  }

  @Test
  fun locationPillSupportsHorizontalSwipeAndTap() {
    val swipes = mutableListOf<Boolean>()
    var tapped = 0
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val menuState = rememberFluidMorphMenuState()
        Box(Modifier.width(360.dp)) {
          HomeFloatingBar(
            locationName = "Bologna",
            isGps = true,
            backdrop = backdrop,
            menuState = menuState,
            locationExpanded = false,
            onLocationBounds = {},
            onLocationTap = { tapped++ },
            onLocationSwipe = { forward -> swipes += forward },
            onOpenRadar = {},
            onOpenReport = {},
            onOpenBenchmark = {},
            onOpenSettings = {},
            assistant = null,
          )
        }
      }
    }

    val pill = compose.onNodeWithText("Bologna").assertIsDisplayed()
    pill.performTouchInput { swipeLeft(startX = right - 12f, endX = left + 12f, durationMillis = 120) }
    compose.waitForIdle()
    pill.performTouchInput { swipeRight(startX = left + 12f, endX = right - 12f, durationMillis = 120) }
    compose.waitForIdle()

    assertEquals("Swipe left then right must deliver forward=true then forward=false", listOf(true, false), swipes)
    assertEquals("Swiping the pill must not trigger a tap", 0, tapped)

    pill.performClick()
    compose.waitForIdle()
    assertEquals("Tapping the pill must invoke onLocationTap", 1, tapped)
  }

  @Test
  fun pressureGaugeHandlesNonFiniteReadingsSafely() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        Column(Modifier.width(200.dp)) {
          Charts.PressureGauge(pressureHpa = Double.NaN, modifier = Modifier.size(160.dp, 56.dp).testTag("gauge_nan"))
          Charts.PressureGauge(pressureHpa = Double.POSITIVE_INFINITY, modifier = Modifier.size(160.dp, 56.dp).testTag("gauge_inf"))
          Charts.PressureGauge(pressureHpa = 1013.2, modifier = Modifier.size(160.dp, 56.dp).testTag("gauge_ok"))
        }
      }
    }
    compose.onNodeWithTag("gauge_nan").assertIsDisplayed()
    compose.onNodeWithTag("gauge_inf").assertIsDisplayed()
    compose.onNodeWithTag("gauge_ok").assertIsDisplayed()
  }

  @Test
  fun homeFloatingBarUsesLightInkOnDarkGlassEvenInsideLightParentTheme() {
    var observedInk = Color.Black
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), systemBars = false) {
        CompositionLocalProvider(LocalContentColor provides Color.Black) {
          FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
              observedInk = LocalContentColor.current
              val backdrop = rememberGlassBackdrop()
              val menuState = rememberFluidMorphMenuState()
              Box(Modifier.width(360.dp)) {
                HomeFloatingBar(
                  locationName = "Bologna",
                  isGps = true,
                  backdrop = backdrop,
                  menuState = menuState,
                  locationExpanded = false,
                  onLocationBounds = {},
                  onLocationTap = {},
                  onLocationSwipe = {},
                  onOpenRadar = {},
                  onOpenReport = {},
                  onOpenBenchmark = {},
                  onOpenSettings = {},
                  assistant = null,
                )
              }
            }
          }
        }
      }
    }

    compose.onNodeWithText("Bologna").assertIsDisplayed()
    assertTrue("Dark-side Home bar ink must be bright white-ish, got $observedInk", observedInk.luminance() > 0.75f)
  }

  @Test
  fun blackSheetPlaysOpenHapticAndStaysSilentOnClose() {
    val events = mutableListOf<FluidHapticEvent>()
    val fakeHaptics = object : FluidHaptics {
      override val engine: FluidHapticEngine = FluidHapticEngine.Off
      override fun play(event: FluidHapticEvent) { events += event }
    }
    var dismissed = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        CompositionLocalProvider(LocalFluidHaptics provides fakeHaptics) {
          BlackSheet(
            title = "Orario",
            visible = true,
            onDismiss = { dismissed = true },
          ) {
            Text("Contenuto foglio")
          }
        }
      }
    }

    compose.waitForIdle()
    assertTrue("Opening BlackSheet must still play FluidHapticEvent.Open", FluidHapticEvent.Open in events)
    events.clear()

    val closeDesc = RuntimeEnvironment.getApplication().getString(R.string.common_close)
    compose.onNodeWithContentDescription(closeDesc).assertIsDisplayed().performClick()
    compose.waitForIdle()

    assertTrue("Clicking close must invoke onDismiss", dismissed)
    assertFalse("Closing BlackSheet must not play FluidHapticEvent.Close", FluidHapticEvent.Close in events)
    assertFalse("Closing BlackSheet via close button must not play FluidHapticEvent.Tap", FluidHapticEvent.Tap in events)
  }

  @Test
  fun routineActionButtonStaysVisibleAndClickableAtDoubleFontScaleOverGlass() {
    var opened = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidCanvasBackdrop provides backdrop,
          LocalGlassBackdrop provides backdrop,
          LocalDensity provides Density(LocalDensity.current.density, 2f),
        ) {
          Box(Modifier.width(360.dp)) {
            HomeRoutineWindows(
              assessments = emptyList(),
              onOpenRoutines = { opened = true },
            )
          }
        }
      }
    }

    val button = compose.onNodeWithTag("home_routines_action").assertIsDisplayed()
    val bounds = button.getUnclippedBoundsInRoot()
    assertTrue("Button height should grow for 200% fontScale: $bounds", (bounds.bottom - bounds.top) >= 44.dp)
    assertTrue("Button width should fit 360dp viewport: $bounds", (bounds.right - bounds.left) <= 360.dp)
    button.performClick()
    assertTrue("onOpenRoutines should be invoked", opened)
  }

  @Test
  fun decisionChipsRenderAsInteractiveGlassPillsAndOpenTargetWidget() {
    var openedWidget: HomeWidget? = null
    val chips = listOf(
      DecisionChipSpec.RainNow(),
      DecisionChipSpec.WindGusts(52.0),
    )
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidCanvasBackdrop provides backdrop,
          LocalGlassBackdrop provides backdrop,
        ) {
          Box(Modifier.width(360.dp)) {
            HomeDecisionChipRow(
              chips = chips,
              onOpenWidget = { openedWidget = it },
              zone = ZoneId.of("Europe/Rome"),
            )
          }
        }
      }
    }

    compose.onNodeWithTag("decision_chip_rain_now").assertIsDisplayed()
    compose.onNodeWithTag("decision_chip_wind").assertIsDisplayed().performClick()
    assertEquals(HomeWidget.DETAILS, openedWidget)
  }

  @Test
  fun animatedWeatherIconsRenderAllKindsAndConditionsUnderSharedClockAndReducedMotion() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        CompositionLocalProvider(
          LocalFluidMotionPolicy provides FluidMotionPolicy(durationScale = 0f),
        ) {
          ProvideWeatherIconClock(active = true) {
            Column(Modifier.fillMaxWidth()) {
              Row {
                WeatherKind.entries.forEach { kind ->
                  AnimatedWeatherIcon(
                    kind = kind,
                    size = 24.dp,
                    night = false,
                    contentDescription = "day_${kind.name}",
                  )
                }
                AnimatedWeatherIcon(kind = null, size = 24.dp, night = true, contentDescription = "night_null")
              }
              Row {
                AnimatedTwilightIcon(size = 24.dp, contentDescription = "twilight_icon")
                ObservedCondition.entries.forEach { condition ->
                  AnimatedObservedConditionIcon(
                    condition = condition,
                    size = 24.dp,
                    contentDescription = "obs_${condition.name}",
                  )
                }
              }
            }
          }
        }
      }
    }

    compose.onNodeWithContentDescription("day_CLEAR").assertIsDisplayed()
    compose.onNodeWithContentDescription("day_THUNDERSTORM").assertIsDisplayed()
    compose.onNodeWithContentDescription("day_UNKNOWN").assertIsDisplayed()
    compose.onNodeWithContentDescription("night_null").assertIsDisplayed()
    compose.onNodeWithContentDescription("twilight_icon").assertIsDisplayed()
    compose.onNodeWithContentDescription("obs_HAIL").assertIsDisplayed()
  }

  @Test
  fun homeHeroAndCompactHeaderRenderAnimatedConditionIconsCleanly() {
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) {
        ProvideWeatherIconClock(active = false) {
          val state = HomeUiState(
            locationName = "Bologna",
            loading = false,
            temperatureC = 18.0,
            kind = WeatherKind.THUNDERSTORM,
            phase = DayPhase.DAY,
            minC = 12.0,
            maxC = 22.0,
          )
          val header = HomeHeaderWeather(18.0, WeatherKind.THUNDERSTORM)
          val collapse = remember { HeaderCollapseState() }
          Column(Modifier.width(360.dp)) {
            HomeWeatherHero(state, header, rememberLazyGridState(), collapse)
            CompactHeader(
              locationName = state.locationName,
              temperatureC = header.temperatureC,
              gridState = rememberLazyGridState(1),
              collapse = collapse,
              backdrop = rememberGlassBackdrop(),
              onTap = {},
              hidden = false,
              kind = header.kind,
              night = false,
            )
          }
        }
      }
    }

    compose.onNodeWithText("Bologna").assertIsDisplayed()
    compose.onNodeWithText("Bologna  ·  18°", useUnmergedTree = true).assertIsDisplayed()
    assertNotNull(compose.onNodeWithContentDescription("18°").assertIsDisplayed())
  }
}
