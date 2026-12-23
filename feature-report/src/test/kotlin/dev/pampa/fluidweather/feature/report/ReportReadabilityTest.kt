package dev.pampa.fluidweather.feature.report

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.Duration
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val IT = "it-rIT-w360dp-h2400dp-xhdpi"
private const val EN = "en-rUS-w360dp-h2400dp-xhdpi"

/** «Segnala» a 360 dp: come `HomeReadabilityTest`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = IT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportReadabilityTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val language = Locale.getDefault()
  @After fun restore() = Locale.setDefault(language)

  private object Seen : ObservationDao {
    private val rows = listOf(ObservedCondition.THUNDERSTORM, ObservedCondition.PARTLY_CLOUDY).mapIndexed { i, condition ->
      ObservationEntity(i + 1L, 1_788_330_000_000L, condition.name, 40.7, 14.5, "Castellammare di Stabia")
    }
    override suspend fun insert(observation: ObservationEntity) = 1L
    override fun changes() = flowOf<Long?>(2L)
    override suspend fun recent(limit: Int, untilMillis: Long) = rows
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = rows
    override suspend fun delete(id: Long) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun maxId() = 2L
    override suspend fun deleteByIds(ids: Collection<Long>) = Unit
  }

  private fun everythingReads(locale: Locale) {
    Locale.setDefault(locale)
    val activity = compose.activity
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, LocalConfiguration.current.fontScale)) {
          Column(Modifier.fillMaxSize().background(BlackSheetColor).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            ReportContent(ReportDependencies(ObservationRepository(Seen), LocationProvider(activity), kotlinx.coroutines.MainScope()))
          }
        }
      }
    }
    fun advance() = repeat(100) {
      compose.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }
    advance()
    compose.onNode(hasText(activity.getString(ObservedCondition.PARTLY_CLOUDY.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .performSemanticsAction(SemanticsActions.OnClick)
    advance()
    activity.shoot("segnala-${locale.language}-${(activity.resources.configuration.fontScale * 100).toInt()}")
    assertEquals("Scritte che non si leggono intere", "", (compose.unreadableTexts() + compose.badlySpoken()).joinToString("\n"))
  }

  @Test fun `in italiano`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.15f) fun `in italiano, testo appena piu' grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 1.3f) fun `in italiano, testo grande`() = everythingReads(Locale.ITALY)
  @Test @Config(fontScale = 2f) fun `in italiano, testo doppio`() = everythingReads(Locale.ITALY)
  @Test @Config(qualifiers = EN) fun `in inglese`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 1.3f) fun `in inglese, testo grande`() = everythingReads(Locale.US)
  @Test @Config(qualifiers = EN, fontScale = 2f) fun `in inglese, testo doppio`() = everythingReads(Locale.US)
}
