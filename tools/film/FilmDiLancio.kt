package dev.pampa.fluidweather

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.PrecipitationAccumulation
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.SkyText
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.pixels
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le immagini ferme per il film di lancio: 1440 x 3120, dati inventati. Fuori dalla suite: si copia qui solo per scattarle. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT-w360dp-h780dp-xxxhdpi", instrumentedPackages = ["dev.pampa.fluidweather"])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FilmDiLancio {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private val app = ApplicationProvider.getApplicationContext<Application>()
  private var graph: AppGraph? = null
  private var under by mutableStateOf<SkyText?>(null)
  private val zone = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val now = LocalDateTime.of(2027, 5, 18, 10, 20).atZone(zone).toInstant().toEpochMilli()
  private val town = Place(7, "Bologna", "Emilia-Romagna", 44.4949, 11.3426, "Europe/Rome")
  private val out = File(System.getenv("FLUIDWEATHER_SHOTS") ?: "build/film", "film").apply { mkdirs() }

  @Before fun start() {
    TimeZone.setDefault(TimeZone.getTimeZone(zone))
    SystemClock.setCurrentTimeMillis(now)
    for (scheme in listOf("http", "https")) {
      System.setProperty("$scheme.proxyHost", "127.0.0.1")
      System.setProperty("$scheme.proxyPort", "9")
    }
  }

  @After fun stop() { graph?.applicationScope?.cancel() }

  private fun pass(millis: Long) = repeat((millis / 16).toInt()) {
    Snapshot.sendApplyNotifications()
    compose.mainClock.advanceTimeByFrame()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun await(what: String, seen: () -> Boolean) {
    repeat(600) {
      pass(32)
      if (runCatching(seen).getOrDefault(false)) return
      Thread.sleep(10)
    }
    throw AssertionError("non si vede: $what")
  }

  private fun save(name: String) = compose.activity.pixels().let { image ->
    println("SCATTO $name ${image.width}x${image.height}")
    File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  /** La barra di stato e quella dei gesti: qui non ci sono, ma il loro posto si'. */
  private fun bars() {
    val insets = WindowInsetsCompat.Builder()
      .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 34 * 4, 0, 0))
      .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 16 * 4))
      .build()
    ViewCompat.dispatchApplyWindowInsets(compose.activity.window.decorView, insets)
  }

  private fun hours() = (-24..120).map { h ->
    val at = now - now.mod(hour) + h * hour
    val clock = java.time.Instant.ofEpochMilli(at).atZone(zone).hour
    val warm = 18.0 + 6.5 * sin((clock - 9) * PI / 12)
    fun value(v: Double, spread: Double) = FusedValue(v, listOf(
      Contribution("open-meteo", 0.4, v - spread), Contribution("met-norway", 0.3, v), Contribution("openweathermap", 0.3, v + spread),
    ))
    FusedHour(
      at,
      mapOf(
        FusionVariables.TEMPERATURE to value(warm, 0.6),
        FusionVariables.PRECIP_PROBABILITY to value(0.0, 0.0),
        FusionVariables.PRECIPITATION to value(0.0, 0.0),
        FusionVariables.WIND_SPEED to value(8.0 + 5 * sin((clock - 8) * PI / 12), 1.0),
        FusionVariables.WIND_GUST to value(17.0, 2.0),
        FusionVariables.HUMIDITY to value(56.0 - 14 * sin((clock - 9) * PI / 12), 2.0),
        FusionVariables.DEW_POINT to value(9.0, 0.5),
        FusionVariables.VISIBILITY to value(30_000.0, 0.0),
        FusionVariables.UV_INDEX to value(if (clock in 7..19) 6.0 * sin((clock - 6) * PI / 14) else 0.0, 0.0),
        FusionVariables.PRESSURE_MSL to value(1019.0, 0.3),
        FusionVariables.CLOUD_COVER to value(4.0, 2.0),
      ),
      WeatherKind.CLEAR,
      windDirectionDeg = 60.0,
    )
  }

  /** I quarti d'ora di Open-Meteo, asciutti: senza, la Home dice onestamente che la pioggia di adesso non e' verificata. */
  private fun dry(): ForecastBundle {
    val quarter = now - now.mod(900_000L)
    return ForecastBundle(ProviderRegistry.OPEN_METEO, now, town.latitude, town.longitude, emptyList(), minutely = (-4..24).map { MinutePoint(quarter + it * 900_000L, 0.0) },
      minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING))
  }

  /** Quello che si tocca, coi suoi bordi in pixel: il raggio si completa a mano guardando il codice. */
  private fun commands(name: String) {
    val list = JSONArray()
    compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { node ->
      val box = node.boundsInRoot
      if (box.width <= 0f || box.height <= 0f) return@forEach
      val said = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
      list.put(JSONObject().put("nome", said?.take(60) ?: "").put("x", box.left).put("y", box.top).put("larghezza", box.width).put("altezza", box.height))
    }
    File(out, "$name.json").writeText(list.toString(2))
  }

  @Test fun orario() {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_BACKGROUND_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
    val graph = AppGraph(app).also { graph = it }
    runBlocking {
      graph.onboardingStore.setDone(true)
      graph.lastFixStore.clear()
      graph.savedLocationsRepository.save(town)
      graph.weatherSnapshotStore.write(WeatherSnapshot(WeatherSnapshot.keyFor(town.id), town.latitude, town.longitude, now, emptyList(), FusedForecast(hours(), emptyMap()), dry(), zoneId = zone.id))
    }
    graph.selectedPlaceStore.select(town.id)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), systemBars = false) {
        val behind = under
        if (behind != null) {
          WeatherScene(SkyState(DayPhase.DAY, WeatherKind.CLEAR, 4.0, town.latitude, town.longitude), SceneQuality.FULL, Modifier.fillMaxSize(), liveSky = true, zone = zone, text = behind)
        } else {
          Box(Modifier.fillMaxSize()) { FluidWeatherNavHost(graph, startAtOnboarding = false) }
        }
      }
    }
    bars()
    await("le ore") { compose.onAllNodes(hasText("Bologna"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodes(hasText("°", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size > 6 }
    pass(3_000)
    glass.settle(compose)
    save("home-intera"); commands("home-comandi")
    // Il cielo sotto le scritte e' un po' piu' scuro: per rifarlo da solo servono i loro bordi.
    val words = listOf("Bologna", "20°", "Sereno").map { word -> compose.onAllNodes(hasText(word), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot } +
      compose.onAllNodes(hasText("Max", substring = true), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
    println("SCRITTE $words")
    val number = words[1]
    val sky = SkyText(words.minOf { it.left }, words.maxOf { it.right }, words.maxOf { it.bottom }, 1440f, number.top, number.bottom, number.right)
    compose.onAllNodes(hasText(app.getString(R.string.widget_hourly).uppercase()) and hasClickAction()).onFirst().performSemanticsAction(SemanticsActions.OnClick)
    pass(2_500)
    glass.settle(compose)
    save("orario-meta"); commands("orario-meta-comandi")
    // Il dito prende la maniglia e porta il foglio in cima.
    compose.onRoot().performTouchInput { down(Offset(720f, 1520f)); repeat(24) { moveBy(Offset(0f, -55f), 16) }; up() }
    pass(2_500)
    glass.settle(compose)
    save("orario-intera"); commands("orario-comandi")
    under = sky
    pass(3_000)
    save("home-cielo")
  }

  @Test fun cielo() {
    val moments = listOf(
      "giorno" to LocalDateTime.of(2027, 5, 18, 11, 0), "tramonto" to LocalDateTime.of(2027, 5, 18, 20, 32), "notte" to LocalDateTime.of(2027, 5, 18, 23, 30),
    )
    var moment by mutableStateOf(moments.first().second)
    compose.mainClock.autoAdvance = false
    compose.setContent {
      val phase = when (moment.hour) { 11 -> DayPhase.DAY; 20 -> DayPhase.DUSK; else -> DayPhase.NIGHT }
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT), systemBars = false) {
        androidx.compose.runtime.key(moment) {
          WeatherScene(SkyState(phase, WeatherKind.CLEAR, 4.0, town.latitude, town.longitude), SceneQuality.FULL, Modifier.fillMaxSize(), liveSky = true, zone = zone)
        }
      }
    }
    for ((name, at) in moments) {
      SystemClock.setCurrentTimeMillis(at.atZone(zone).toInstant().toEpochMilli())
      moment = at
      pass(3_000)
      save("cielo-$name")
    }
  }
}
