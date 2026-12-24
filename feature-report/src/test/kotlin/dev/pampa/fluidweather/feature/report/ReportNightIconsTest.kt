package dev.pampa.fluidweather.feature.report

import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import dev.pampa.fluidweather.testing.pixels
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Di notte «Segnala» propone la luna, non il sole: la regola la provano altri, qui si guarda che la schermata la usi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h2400dp-mdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportNightIconsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
  private val zone = TimeZone.getDefault()
  @Before fun rome() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
  @After fun restore() = TimeZone.setDefault(zone)

  private object Empty : ObservationDao {
    override suspend fun insert(observation: ObservationEntity) = 1L
    override fun changes() = flowOf<Long?>(null)
    override suspend fun recent(limit: Int, untilMillis: Long) = emptyList<ObservationEntity>()
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = emptyList<ObservationEntity>()
    override suspend fun delete(id: Long) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun maxId() = 0L
    override suspend fun deleteByIds(ids: Collection<Long>) = Unit
  }

  @Test fun diNotteIlSerenoEIlPocoNuvolosoHannoLaLuna() {
    var at by mutableStateOf("2026-06-15T13:00")
    fun clock() = SystemClock.setCurrentTimeMillis(LocalDateTime.parse(at).atZone(ZoneId.of("Europe/Rome")).toInstant().toEpochMilli())
    clock()
    compose.mainClock.autoAdvance = false
    val dependencies = ReportDependencies(ObservationRepository(Empty), LocationProvider(compose.activity), kotlinx.coroutines.MainScope())
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = true), systemBars = false) {
        key(at) { Column(Modifier.fillMaxSize().background(BlackSheetColor)) { ReportContent(dependencies) } }
      }
    }
    fun icons(): Map<ObservedCondition, List<Int>> {
      repeat(100) {
        compose.mainClock.advanceTimeBy(16)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      }
      val image = compose.activity.pixels()
      return ObservedCondition.entries.associateWith { condition ->
        val box = compose.onNode(hasText(compose.activity.getString(condition.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).fetchSemanticsNode().boundsInRoot
        (box.top.toInt() + 12 until box.top.toInt() + 46).flatMap { y -> (box.left.toInt() + 2 until box.right.toInt() - 2).map { x -> image.getPixel(x, y) } }
      }
    }
    val day = icons()
    at = "2026-06-15T23:30"
    clock()
    val night = icons()
    assertEquals(listOf(ObservedCondition.CLEAR, ObservedCondition.PARTLY_CLOUDY), day.keys.filter { day[it] != night[it] })
  }
}
