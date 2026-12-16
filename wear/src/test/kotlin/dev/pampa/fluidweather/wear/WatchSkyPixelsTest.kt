package dev.pampa.fluidweather.wear

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.wear.compose.foundation.LocalReduceMotion
import dev.antigravity.fluidengine.wear.ambient.FluidAmbientState
import dev.antigravity.fluidengine.wear.components.FluidWearListScope
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.CelestialBody
import dev.pampa.fluidweather.wear.contract.WatchHour
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I pixel del cielo vero: lo shader AGSL, con il sole, le nuvole e il velo. Una cattura su un Canvas
 * software fa passare tutto il processo al disegno di riserva, quindi qui si copia solo la finestra.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w192dp-h192dp-round-watch-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WatchSkyPixelsTest {
  @get:Rule val compose = createEmptyComposeRule()
  private val rome = ZoneId.of("Europe/Rome")
  private val deviceZone = TimeZone.getDefault()
  private val copyMode: String? = System.getProperty("robolectric.pixelCopyRenderMode")
  private lateinit var activity: ComponentActivity
  private var page by mutableStateOf<WeatherPage?>(null)

  /** Lo stato di LiveSkyHealth vive quanto il processo: un'altra classe può averlo già portato sul Canvas. */
  @Suppress("UNCHECKED_CAST")
  private val shaderFailed = Class.forName("dev.pampa.fluidweather.core.ui.LiveSkyHealth")
    .getDeclaredField("failedState").apply { isAccessible = true }.get(null) as MutableState<Boolean>

  @Before fun useTheShader() {
    TimeZone.setDefault(TimeZone.getTimeZone(rome))
    System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    shaderFailed.value = false
  }

  @After fun restore() {
    TimeZone.setDefault(deviceZone)
    if (copyMode == null) System.clearProperty("robolectric.pixelCopyRenderMode")
    else System.setProperty("robolectric.pixelCopyRenderMode", copyMode)
  }

  private fun at(text: String) = LocalDateTime.parse(text).atZone(rome).toInstant().toEpochMilli()

  /** Le ore di Forlì, con la luce vera del giorno scelto. */
  private fun pageAt(text: String, kind: WeatherKind, rises: String, sets: String): WeatherPage {
    val time = at(text)
    fun night(instant: Long) = Instant.ofEpochMilli(instant).atZone(rome).toLocalTime().toString().let { it < rises || it >= sets }
    val hour = time - time % 3_600_000L
    val hours = (0..12).map { WatchHour(hour + it * 3_600_000L, kind, night(hour + it * 3_600_000L), 12.0, 20.0) }
    return weatherPage(activity, weather.copy(
      generatedAtMillis = time, fetchedAtMillis = time, staleAfterMillis = time + 3_600_000L,
      location = place.copy(current = place.current!!.copy(kind = kind, night = night(time)), hours = hours, nowcast = null),
    ), time)
  }

  private fun show(list: RefreshList) {
    val host = Robolectric.buildActivity(ComponentActivity::class.java)
    host.get().requestWindowFeature(Window.FEATURE_NO_TITLE)
    activity = host.setup().get()
    activity.enableEdgeToEdge()
    activity.setContent {
      CompositionLocalProvider(LocalReduceMotion provides true) {
        page?.let { key(it) { WatchScreen(it, FluidAmbientState.preview(false), list) {} } }
      }
    }
    compose.waitForIdle()
  }

  private fun window(): Bitmap {
    compose.waitForIdle()
    val view = activity.window.decorView
    val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    var status = -1
    compose.runOnUiThread {
      PixelCopy.request(activity.window, Rect(0, 0, view.width, view.height), image, { status = it }, Handler(Looper.getMainLooper()))
    }
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(PixelCopy.SUCCESS, status)
    return image
  }

  private fun save(name: String, image: Bitmap) {
    val dir = File(requireNotNull(System.getProperty("wear.captures"))).apply { mkdirs() }
    File(dir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private fun contrast(ink: Color, paper: Color) =
    (maxOf(ink.luminance(), paper.luminance()) + 0.05f) / (minOf(ink.luminance(), paper.luminance()) + 0.05f)

  private val linear = FloatArray(256) { Color(it, it, it).luminance() }

  /** Il contrasto del bianco, opaco quanto [opacity], sopra un pixel. */
  private fun whiteOver(argb: Int, opacity: Float): Float {
    fun luminance(channel: (Int) -> Int) = 0.2126f * linear[channel(argb shr 16 and 255)] +
      0.7152f * linear[channel(argb shr 8 and 255)] + 0.0722f * linear[channel(argb and 255)]
    return (luminance { (it + (255 - it) * opacity).roundToInt() } + 0.05f) / (luminance { it } + 0.05f)
  }

  // I pennelli di riserva si preparano fuori dal filo principale. Fino ad allora ogni riga è uniforme.
  private fun fallbackSky(): Bitmap {
    lateinit var image: Bitmap
    compose.waitUntil(5_000) {
      image = window()
      val w = image.width
      (14..40 step 3).any { y -> (w / 6..w * 5 / 6 step 3).map { image.getPixel(it, w * y / 100) }.distinct().size > 5 }
    }
    return image
  }

  private data class Moment(val name: String, val time: String, val rises: String, val sets: String)

  private val moments = listOf(
    Moment("alba", "2026-12-16T08:10", "07:45", "16:35"),
    Moment("mezzogiorno", "2026-12-16T12:10", "07:45", "16:35"),
    Moment("pomeriggio", "2026-12-16T14:40", "07:45", "16:35"),
    Moment("tramonto", "2026-12-16T16:10", "07:45", "16:35"),
    Moment("notte", "2026-12-16T22:10", "07:45", "16:35"),
    Moment("estate-mattina", "2026-06-21T07:10", "05:30", "21:00"),
    Moment("estate-giorno", "2026-06-21T11:10", "05:30", "21:00"),
    Moment("estate-sera", "2026-06-21T19:10", "05:30", "21:00"),
  )

  private fun contrastOfTheSky(dp: Int, shader: Boolean = true) {
    shaderFailed.value = !shader
    show(object : RefreshList {
      @Composable override fun Content(timePattern: String, onRefresh: () -> Unit, content: FluidWearListScope.() -> Unit) = Unit
    })
    val failures = mutableListOf<String>()
    val still = setOf(WeatherKind.CLEAR, WeatherKind.MOSTLY_CLEAR, WeatherKind.PARTLY_CLOUDY, WeatherKind.CLOUDY, WeatherKind.FOG)
    for (kind in WeatherKind.entries - WeatherKind.UNKNOWN) for (moment in moments) for (day in 0..2) {
      // Le nuvole cambiano forma con la data: tre date, tre forme.
      SystemClock.setCurrentTimeMillis(at("2026-12-16T12:00") + day * 86_400_000L)
      val shown = pageAt(moment.time, kind, moment.rises, moment.sets)
      page = shown
      val body = requireNotNull(shown.sky).body
      val image = if (shader) window() else fallbackSky()
      assertEquals("Disegno scelto", !shader, shaderFailed.value)
      if (day == 0) save("$dp-${if (shader) "agsl" else "canvas"}-${kind.name.lowercase()}-${moment.name}", image)
      val w = image.width
      val pixels = IntArray(w * w).also { image.getPixels(it, 0, w, 0, 0, w, w) }
      // Il disco del sole si allarga da 0,046 a 0,07 quando scende sotto i 25°. La corona è 3,6 volte tanto.
      val low = (1 - body.altitudeDegrees / 25).coerceIn(0.0, 1.0).toFloat()
      val corona = if (body.kind == CelestialBody.Kind.SUN) (0.046f + 0.024f * low) * 3.6f else 0.046f * 2.4f
      var all = 0
      var under = 0
      var worst = 99f
      var where = ""
      for (py in 0 until w step 2) for (px in 0 until w step 2) {
        val x = px.toFloat() / w
        val y = py.toFloat() / w
        if (hypot(x - 0.5f, y - 0.5f) > 0.46f) continue
        // Sul disco e sulla corona il testo si legge per il contorno (WatchScreenTest.textOverLocalHighlights).
        if (hypot(x - body.x, y - body.y) < corona) continue
        // L'elenco sfuma le righe verso il fondo. In cima c'è solo l'ora curva, semitrasparente.
        val opacity = when {
          y > 0.85f -> 0.53f
          y < 0.10f -> 0.75f
          else -> 1f
        }
        val ratio = whiteOver(pixels[py * w + px], opacity)
        all++
        if (ratio < 4.5f) under++
        if (ratio < worst) {
          worst = ratio
          where = String.format(Locale.ROOT, "%.2f,%.2f", x, y)
        }
      }
      // Le stelle, le gocce e i fiocchi vicini sono punti: contano solo se coprono una zona.
      val allowed = if (kind in still && moment.name != "notte") 0f else 0.01f
      val line = String.format(Locale.ROOT, "%s %s %d: minimo %.2f in %s, sotto soglia %.2f%%",
        kind, moment.name, day, worst, where, under * 100f / all)
      println("Pixel $dp $line")
      if (under > all * allowed) failures += line
    }
    assertTrue("${failures.size} cieli:\n" + failures.joinToString("\n"), failures.isEmpty())
  }

  @Test fun whiteTextReadsOnEveryRenderedSkySmall() = contrastOfTheSky(192)

  @Test
  @Config(qualifiers = "it-rIT-w225dp-h225dp-round-watch-xhdpi")
  fun whiteTextReadsOnEveryRenderedSkyLarge() = contrastOfTheSky(225)

  /** Senza AGSL restano i pennelli del telefono, che preparano le nuvole fuori dal filo principale. */
  @Test fun whiteTextReadsOnTheFallbackSky() = contrastOfTheSky(192, shader = false)

  /**
   * Le righe orarie non dicono a parole la condizione: il simbolo deve staccarsi di almeno 3:1 anche
   * sul cielo più chiaro. Il grigio della nebbia e l'azzurro delle gocce sono le tinte più scure.
   */
  @Test fun forecastSymbolsStandOutFromTheRenderedSky() {
    show(R38RefreshList)
    val inks = listOf(Color(0xFF96A6BC), Color(0xFF5FAEF8))
    val failures = mutableListOf<String>()
    for (kind in WeatherKind.entries - WeatherKind.UNKNOWN) {
      val shown = pageAt("2026-06-21T13:40", kind, "05:30", "21:00")
      page = shown
      compose.waitForIdle()
      val index = shown.rows.indexOfFirst { it.style == LineStyle.Forecast } + 1
      compose.onNode(hasScrollToIndexAction()).performScrollToIndex(index + 1)
      val image = window()
      save("icone-${kind.name.lowercase()}", image)
      val row = compose.onNodeWithContentDescription(shown.rows[index].speech).fetchSemanticsNode().boundsInRoot
      // La casella del simbolo è di 40 dp e il disegno ne occupa 30: si legge l'anello che resta.
      val center = row.left + 40
      val ring = (0 until 360 step 5).map { degrees ->
        val turn = Math.toRadians(degrees.toDouble())
        Color(image.getPixel((center + 36 * cos(turn)).toInt(), (row.center.y + 36 * sin(turn)).toInt()))
      }
      val paper = ring.maxBy { it.luminance() }
      val worst = inks.minOf { contrast(it, paper) }
      println("Simboli su $kind: $worst")
      if (worst < 3f) failures += "$kind $worst"
    }
    assertTrue(failures.joinToString("\n"), failures.isEmpty())
  }
}
