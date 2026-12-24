@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.graphics.HardwareRenderer
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.aiui.aria.AriaPearl
import dev.antigravity.fluidengine.aiui.aria.LocalAriaPearlProbe
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.LiveSkyMotion
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.drawnTexts
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Quanti fotogrammi disegna la Home ferma, e chi li chiede. Senza la regola di Compose, che ha un orologio suo: qui i
 * fotogrammi sono quelli veri del `Choreographer`, uno ogni 17 ms (uno schermo a 60).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeFramesTest {
  @get:Rule val glass = RealGlass()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var graph: AppGraph
  private lateinit var home: ActivityController<ComponentActivity>
  private val hour = 3_600_000L
  private val vsync = Duration.ofMillis(17)
  private val proxy = listOf("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort").associateWith { System.getProperty(it) }
  private val frameDelay = ShadowChoreographer.getFrameDelay()
  private var pearl: AriaPearl? = null

  @Before fun start() {
    for (scheme in listOf("http", "https")) {
      System.setProperty("$scheme.proxyHost", "127.0.0.1")
      System.setProperty("$scheme.proxyPort", "9")
    }
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    ShadowView.setUseRealDrawTraversals(true)
    ShadowChoreographer.setPaused(true)
    ShadowChoreographer.setFrameDelay(vsync)
    graph = AppGraph(app)
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
    }
  }

  @After fun stop() {
    home.pause().stop().destroy()
    graph.applicationScope.cancel()
    Choreographer.getInstance().removeFrameCallback(metronome)
    ShadowView.setUseRealDrawTraversals(false)
    ShadowChoreographer.setPaused(false)
    ShadowChoreographer.setFrameDelay(frameDelay)
    proxy.forEach { (key, value) -> if (value == null) System.clearProperty(key) else System.setProperty(key, value) }
  }

  /** Tiene lo schermo al suo passo: in Robolectric il fotogramma dopo cade 17 ms dopo che qualcuno l'ha chiesto. */
  private val metronome = object : Choreographer.FrameCallback {
    override fun doFrame(frameTimeNanos: Long) = Choreographer.getInstance().postFrameCallback(this)
  }

  /** Se qualcuno, oltre al metronomo, ha chiesto il prossimo fotogramma: anche senza disegnare tiene svegli processore e schermo. */
  private fun asked(): Boolean = ReflectionHelpers.getField<Array<Any>>(Choreographer.getInstance(), "mCallbackQueues").any { queue ->
    generateSequence(ReflectionHelpers.getField<Any?>(queue, "mHead")) { ReflectionHelpers.getField<Any?>(it, "next") }
      .any { ReflectionHelpers.getField<Any?>(it, "action") !== metronome }
  }

  /** Le attese dei cicli sullo stesso orologio dei fotogrammi: di suo Compose le affida a quello vero, che qui non c'entra. */
  @OptIn(InternalCoroutinesApi::class)
  private class Clocked(private val to: CoroutineDispatcher) : CoroutineDispatcher(), Delay {
    private val handler = Handler(Looper.getMainLooper())

    override fun dispatch(context: CoroutineContext, block: Runnable) = to.dispatch(context, block)

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
      handler.postDelayed({ continuation.resume(Unit) {} }, timeMillis)
    }
  }

  private fun pass(frames: Int) = repeat(frames) {
    shadowOf(Looper.getMainLooper()).idleFor(vsync)
    Snapshot.sendApplyNotifications()
  }

  private fun open(kind: WeatherKind) {
    val now = System.currentTimeMillis()
    val hours = (-24..48).map { FusedHour(now + it * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(-2.0, emptyList())), kind) }
    val noon = 180.0 - (now % (24 * hour)) * 360.0 / (24 * hour)
    runBlocking { graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 5.0, noon, now, emptyList(), FusedForecast(hours, emptyMap()), null)) }
    home = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    Choreographer.getInstance().postFrameCallback(metronome)
    // Uno nuovo: quello di Compose e' uno per tutto il processo, e resta legato al Choreographer della prima prova.
    val ui = ReflectionHelpers.callConstructor(
      AndroidUiDispatcher::class.java, ClassParameter.from(Choreographer::class.java, Choreographer.getInstance()),
      ClassParameter.from(Handler::class.java, Handler(Looper.getMainLooper())),
    )
    val main = Clocked(ui) + ui.frameClock
    val recomposer = Recomposer(main)
    CoroutineScope(main + graph.applicationScope.coroutineContext[Job]!!).launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
    home.get().setContent(recomposer) {
      CompositionLocalProvider(LocalAriaPearlProbe provides { pearl = it }) {
        FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK), systemBars = false) { FluidWeatherNavHost(graph, startAtOnboarding = false, request = null) }
      }
    }
    pass(1)
    val view = home.get().window.decorView
    // I pixel non servono, e disegnarli davvero costa un secondo e mezzo a fotogramma: la vista registra, e basta.
    ReflectionHelpers.getField<HardwareRenderer>(ReflectionHelpers.getField(view, "mAttachInfo"), "mThreadedRenderer").stop()
    repeat(600) {
      pass(2)
      if (view.drawnTexts().count { "-2°" in it.text } > 5) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vedono le ore")
  }

  /** Che cosa e' successo a ogni vsync, una lettera per ciascuno, e quanti ne ha chiesti qualcuno. */
  private class Seen(val line: String, val asked: Int) {
    val drawn = line.count { it != '.' && it != '?' }
    override fun toString() = "disegnati $drawn su ${line.length}, chiesti $asked: $line"
  }

  /** S il cielo e le icone, P la perla di Aria, B insieme, x un altro, ? un passo che non si disegna, . niente. */
  private fun watch(frames: Int): Seen {
    var draws = 0
    var asked = 0
    val observer = home.get().window.decorView.viewTreeObserver
    val listener = ViewTreeObserver.OnDrawListener { draws++ }
    observer.addOnDrawListener(listener)
    val line = buildString {
      repeat(frames) {
        val (beat, steps, drawn) = Triple(LiveSkyMotion.sharedBeat.atNanos, pearl!!.steps, draws)
        if (asked()) asked++
        pass(1)
        val sky = LiveSkyMotion.sharedBeat.atNanos != beat
        val aria = pearl!!.steps != steps
        append(when {
          draws == drawn -> if (sky || aria) '?' else '.'
          sky && aria -> 'B'
          sky -> 'S'
          aria -> 'P'
          else -> 'x'
        })
      }
    }
    observer.removeOnDrawListener(listener)
    return Seen(line, asked).also(::println)
  }

  /**
   * Un secondo di solo respiro: ogni sei o sette la perla fa un gesto, e quello si muove a ogni fotogramma. Il cielo le si riaccoda
   * entro un secondo dalla fine del gesto, quindi anche il secondo prima deve essere calmo.
   */
  private fun calm(): Seen {
    repeat(8) {
      val gestures = pearl!!.steps - pearl!!.breaths
      pass(70)
      val seen = watch(60)
      if (pearl!!.steps - pearl!!.breaths == gestures) return seen
    }
    throw AssertionError("la perla non sta mai calma")
  }

  /** La Home aperta, ferma e senza la rotella: qui la rete non c'e', e il primo giro ci mette un po' ad arrendersi. */
  private fun still() {
    FluidGlassDiagnostics.forceAmbientForTesting(false)
    open(WeatherKind.CLOUDY)
    repeat(120) {
      pass(30)
      if (watch(12).drawn <= 7) return
      Thread.sleep(250)
    }
    throw AssertionError("la Home non si ferma mai")
  }

  /**
   * Il cielo e le icone vanno a trenta, e la perla di Aria pure, ognuno col suo orologio: insieme fanno trenta, non sessanta,
   * da qualunque fotogramma parta lei.
   */
  @Test fun fermaLaHomeVaATrentaAncheConLaPerlaDiAria() {
    still()
    for (late in 0..3) {
      FluidGlassDiagnostics.forceAmbientForTesting(false)
      pass(20 + late)
      FluidGlassDiagnostics.forceAmbientForTesting(true)
      // Il cielo si accoda agli altri una volta al secondo, non di piu'.
      pass(80)
      val seen = calm()
      assertTrue("il cielo si muove: $seen", seen.line.count { it == 'S' || it == 'B' } >= 25)
      assertTrue("la perla respira: $seen", seen.line.count { it == 'P' || it == 'B' } >= 25)
      assertTrue("$seen", seen.drawn <= 34)
    }
  }

  /** Fra un fotogramma e l'altro lo schermo dorme: la rotella nascosta chiedeva ogni vsync senza disegnare niente. */
  @Test fun fermaLaHomeNonChiedeFotogrammiCheNonDisegna() {
    still()
    val seen = watch(60)
    assertTrue("$seen", seen.asked <= 40)
  }
}
