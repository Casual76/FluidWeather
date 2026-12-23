package dev.pampa.fluidweather

import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEngine
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.FluidHaptics
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.BarometerStateTool
import dev.pampa.fluidweather.core.ai.tools.CalibrationStateTool
import dev.pampa.fluidweather.core.ai.tools.PressureSeriesTool
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.ai.tools.WeatherTool
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.settings.DataPrivacyDependencies
import dev.pampa.fluidweather.feature.settings.DataPrivacyScreen
import dev.pampa.fluidweather.feature.settings.DiagnosticsDependencies
import dev.pampa.fluidweather.feature.settings.DiagnosticsScreen
import dev.pampa.fluidweather.feature.settings.EngineAccuracyDependencies
import dev.pampa.fluidweather.feature.settings.EngineAccuracyScreen
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

/** Quando si e' tarato il barometro lo dicono le impostazioni e Aria, con la stessa data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w400dp-h2400dp-xhdpi")
class CalibrationShownTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val graph: AppGraph
  private val now = System.currentTimeMillis()
  private val hour = 3_600_000L
  private val day = 24 * hour

  init {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    graph = AppGraph(app)
    val hours = (-24..24).map { FusedHour(now + it * hour, mapOf(FusionVariables.PRESSURE_MSL to FusedValue(1013.0, emptyList())), null) }
    runBlocking {
      graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now, emptyList(), FusedForecast(hours, emptyMap()), null))
      graph.calibrationStore.clear()
    }
  }

  @After fun stop() = graph.applicationScope.cancel()

  private fun record(measuredAt: Long?, touchedAt: Long = now) = CalibrationRecord(biasHpa = 1.0, confidence = 0.9, calibratedAtMillis = touchedAt,
    sampleCount = 600, localMslHpa = 1014.0, referenceMslHpa = 1013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1, measuredAtMillis = measuredAt)

  private fun scene(haptics: FluidHaptics? = null, content: @Composable () -> Unit) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        if (haptics == null) content() else CompositionLocalProvider(LocalFluidHaptics provides haptics) { content() }
      }
    }
  }
  private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
  private fun await(what: String, seen: () -> Boolean) {
    repeat(300) {
      compose.mainClock.advanceTimeBy(32)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
      if (seen()) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun engineScreen(haptics: FluidHaptics? = null) = scene(haptics) {
    EngineAccuracyScreen(
      EngineAccuracyDependencies(graph.samplingSettingsStore, graph.samplingScheduler, graph.calibrationStore, graph.calibrationController,
        graph.pressureRepository, graph.nowcastUseCase, graph.learningStore, graph.learningRepository),
      onBack = {},
    )
  }

  /** Ogni giro in background ritocca la taratura: la data del ritocco e' sempre «oggi», e non dice quando si e' misurato. */
  @Test fun leImpostazioniEAriaDiconoQuandoSiEMisurato() {
    val measured = now - 40 * day
    runBlocking {
      graph.calibrationStore.save(record(measured))
      graph.pressureRepository.record((0..180).map { PressureSample(now - it * 600_000L, 1014.0, SampleSource.PERIODIC, altitudeMeters = 0.0, latitude = 43.8, longitude = 11.2) })
    }
    val zone = ZoneId.systemDefault()
    val here = ResolvedPlace("Qui", null, 43.8, 11.2, WeatherSnapshot.GPS_KEY, Place.GPS_ID, isSelected = true, isSaved = false, isGps = true)
    engineScreen()
    await("la data della misura") { shown(TimeFormats.dayTime(measured, zone)) }
    assertFalse(shown(TimeFormats.dayTime(now, zone)))

    val assistant = graph.aiAssistant
    val units = UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN)
    val context = ToolContext({ assistant.dataSources }, { units }, { app.resources }, Locale.ITALIAN, zone, now, here, false, ActionSink.Disabled)
    fun String.line(key: String) = lines().firstOrNull { it.startsWith(key) }.orEmpty()
    val state = runBlocking { CalibrationStateTool().run(JsonObject(emptyMap()), context).text }
    assertTrue(state, TimeFormats.dayTime(measured, zone, Locale.ITALIAN) in state.line("quando"))
    val barometer = runBlocking { BarometerStateTool(assistant.resolver).run(JsonObject(emptyMap()), context).text }
    assertTrue(barometer, TimeFormats.dayTime(measured, zone, Locale.ITALIAN) in barometer.line("taratura"))
  }

  /** Misurata non c'e' niente da dire; presa dal terreno o ignota, chi chiede ad Aria quanto segna il barometro deve saperlo. */
  @Test fun ariaDiceDaDoveVieneLaQuota() {
    fun state(latitude: Double, tool: WeatherTool = BarometerStateTool(graph.aiAssistant.resolver)): String = runBlocking {
      at(latitude)
      val here = ResolvedPlace("Qui", null, 43.8, 11.2, WeatherSnapshot.GPS_KEY, Place.GPS_ID, isSelected = true, isSaved = false, isGps = true)
      val context = ToolContext({ graph.aiAssistant.dataSources }, { UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN) }, { app.resources },
        Locale.ITALIAN, ZoneId.systemDefault(), now, here, false, ActionSink.Disabled)
      tool.run(JsonObject(emptyMap()), context).text.lines().firstOrNull { it.startsWith("quota del posto") }.orEmpty()
    }
    for (tool in listOf(BarometerStateTool(graph.aiAssistant.resolver), PressureSeriesTool(graph.aiAssistant.resolver))) {
      assertEquals(tool.name, "", state(43.8, tool))
      assertTrue(tool.name, "dal terreno" in state(43.9, tool))
      assertTrue(tool.name, "ignota" in state(44.1, tool))
    }
  }

  /** Casa a sessanta metri, e da cinque ore a [latitude]: di 43,9 si sa il terreno, piu' in la' niente. */
  private suspend fun at(latitude: Double) {
    graph.barometerBaselineStore.clear()
    graph.barometerBaselineStore.observeAltitude(60.0, 43.8 to 11.2)
    for ((known, elevation) in listOf(43.8 to 15.0, 43.9 to 75.0)) graph.barometerBaselineStore.observeGround(GroundPoint(known, 11.2, elevation, 30.0, null, now), now)
    graph.pressureRepository.clear()
    graph.pressureRepository.record((0..80).map {
      val away = it < 20
      PressureSample(now - it * 900_000L, if (away) 1_000.0 else 1_007.0, SampleSource.PERIODIC, altitudeMeters = 60.0.takeUnless { away }, latitude = if (away) latitude else 43.8,
        longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85, horizontalAccuracyMeters = 30.0)
    })
  }

  @Test fun laDiagnosticaDiceSeLaQuotaEIgnota() {
    runBlocking { at(44.1) }
    scene {
      DiagnosticsScreen(
        DiagnosticsDependencies(graph.barometer, graph.samplingSettingsStore, graph.pressureRepository, graph.manualBurstController, graph.samplingScheduler, graph.samplingHealth,
          graph.activityRecognizer, graph.nowcastUseCase, graph.fusionCoordinator, graph.locationProvider, graph.aiAssistant, graph.crashLog, graph.lastFixStore,
          graph.notificationLedgerStore, graph.savedLocationsRepository),
        onBack = {}, onOpenHaptics = {},
      )
    }
    val row = hasText(app.getString(R.string.diag_level_msl), substring = true)
    await("il livello del mare") {
      runCatching { compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(row) }
      compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty()
    }
    assertTrue(shown(app.getString(R.string.tile_pressure_sea_unsure)))
    runBlocking {
      at(43.8)
      graph.pressureRepository.record(listOf(PressureSample(now + 1, 1_000.0, SampleSource.PERIODIC, latitude = 43.8, longitude = 11.2, activity = ActivityKind.STILL, activityConfidence = 85)))
    }
    await("misurata") { !shown(app.getString(R.string.tile_pressure_sea_unsure)) }
  }

  private class Felt : FluidHaptics {
    val events = mutableListOf<FluidHapticEvent>()
    override val engine = FluidHapticEngine.entries.first()
    override fun play(event: FluidHapticEvent) { events += event }
  }

  /** L'onda e il colpo partono insieme, e solo per una taratura appena riuscita. */
  @Test fun laTaraturaRiuscitaMentreSiGuardaSiFesteggia() {
    @Suppress("UNCHECKED_CAST")
    val progress = CalibrationController::class.java.getDeclaredField("_progress").apply { isAccessible = true }
      .get(graph.calibrationController) as MutableStateFlow<CalibrationController.Progress?>
    fun celebrated(finish: suspend () -> Unit): Int {
      val before = felt.events.count { it == FluidHapticEvent.Success }
      progress.value = CalibrationController.Progress(1, 600)
      repeat(20) { compose.mainClock.advanceTimeBy(32); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)); Thread.sleep(5) }
      runBlocking { finish() }
      progress.value = null
      repeat(60) { compose.mainClock.advanceTimeBy(32); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)); Thread.sleep(5) }
      return felt.events.count { it == FluidHapticEvent.Success } - before
    }
    runBlocking { graph.calibrationStore.saveMeasured(record(now - day)) }
    engineScreen(felt)
    await("la pagina") { shown(app.getString(R.string.engine_recalibrate)) }
    assertEquals("fallita", 0, celebrated { graph.calibrationStore.setOutcome(CalibrationOutcome.NO_REFERENCE) })
    assertEquals("riuscita", 1, celebrated { graph.calibrationStore.saveMeasured(record(now)) })
  }
  private val felt = Felt()

  /** Chi esporta le letture le vuole tutte, anche quelle prese col telefono avanti che nessun altro legge. */
  @Test fun lEsportazionePortaAncheLeLettureDiDomani() {
    runBlocking {
      graph.pressureRepository.clear()
      graph.pressureRepository.record(listOf(now - hour, now + day).map { PressureSample(it, 1010.0, SampleSource.PERIODIC) })
    }
    scene {
      DataPrivacyScreen(DataPrivacyDependencies(graph.pressureRepository, graph.verificationStore, graph.observationRepository, graph.rainEventStore,
        graph.learningRepository, wipeAll = {}), onBack = {})
    }
    await("i tasti") { shown(app.getString(R.string.data_export_csv)) }
    compose.onAllNodesWithText(app.getString(R.string.data_export))[0].performSemanticsAction(SemanticsActions.OnClick)
    await("quante letture") { shown("Letture: 2.") }
  }

  @Test fun laPaginaDeiDatiDiceCheCosaSiRitrovaSuUnTelefonoNuovo() {
    scene {
      DataPrivacyScreen(DataPrivacyDependencies(graph.pressureRepository, graph.verificationStore, graph.observationRepository, graph.rainEventStore,
        graph.learningRepository, wipeAll = {}), onBack = {})
    }
    await("la nota sul telefono nuovo") { shown(app.getString(R.string.data_new_phone_note)) }
  }
}
