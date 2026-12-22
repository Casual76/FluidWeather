package dev.pampa.fluidweather

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.antigravity.fluidengine.ui.glass.backdrop.rememberFluidRuntimeShader
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.LiveSkyTimeline
import dev.pampa.fluidweather.core.ui.SceneQuality
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherScene
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Ondata 2c-2 · Il ripiego del cielo vivo. Sotto Android 13 `rememberFluidRuntimeShader` da' null, e la Home chiede il
 * cielo vivo lo stesso (`liveSky = true`): deve restare il Canvas di sempre, disegnato davvero, e «Il cielo nel tempo»
 * deve ritingerlo con l'ora scelta. Grafica nativa di Robolectric: i pixel sono quelli di Skia.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveSkyCanvasFallbackTest {

  private val latitude = 43.83
  private val longitude = 11.2
  private val zone = ZoneId.of("Europe/Rome")

  /** 2024-03-20T11:00:00Z: equinozio, mezzogiorno a Sesto Fiorentino. */
  private val noon = 1_710_932_400_000L

  @Test
  fun `sotto Android 13 lo shader del cielo vivo non c'e'`() {
    var shader: Any? = Unit
    render { shader = rememberFluidRuntimeShader("half4 main(float2 p) { return half4(1.0); }") }
    assertNull(shader)
  }

  @Test
  fun `senza shader il cielo e' il Canvas, e lo scrub lo ritinge con l'ora scelta`() {
    val day = skyAt(noon)
    val night = skyAt(noon + 12 * 3_600_000L)
    // Il Canvas ha disegnato: la tela e' piena, niente buchi trasparenti.
    for (pixel in day + night) assertEquals(0xFF, pixel ushr 24)
    // Mezzogiorno sereno: il gradiente azzurro. Mezzanotte: il cielo notturno, molto piu' scuro.
    val dayLuma = day.map(::luma).average()
    val nightLuma = night.map(::luma).average()
    assertTrue("giorno $dayLuma, notte $nightLuma", dayLuma > nightLuma + 0.3)
    for (pixel in day) assertTrue("azzurro: ${Integer.toHexString(pixel)}", (pixel and 0xFF) > (pixel ushr 16 and 0xFF))
  }

  /** Tre punti del cielo sotto la fascia dell'astro, con l'anteprima dell'istante [at]. */
  private fun skyAt(at: Long): List<Int> {
    val moment = LiveSkyTimeline.at(at, listOf(FusedHour(at, emptyMap(), WeatherKind.CLEAR)), latitude, longitude, zone)
    assertNotNull(moment)
    val bitmap = render {
      WeatherScene(
        state = SkyState(DayPhase.DAY, WeatherKind.CLEAR, 0.0, latitude, longitude, sunAltitudeDegrees = 45.0),
        quality = SceneQuality.FULL,
        modifier = Modifier.fillMaxSize(),
        running = false,
        liveSky = true,
        zone = zone,
        preview = moment,
      )
    }
    val y = (bitmap.height * 0.62f).toInt()
    return listOf(bitmap.getPixel(4, y), bitmap.getPixel(bitmap.width - 5, y), bitmap.getPixel(bitmap.width / 2, (bitmap.height * 0.7f).toInt()))
  }

  private fun render(content: @Composable () -> Unit): Bitmap {
    val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    activity.setContent { content() }
    shadowOf(Looper.getMainLooper()).idle()
    val root = activity.window.decorView
    if (root.width == 0 || root.height == 0) {
      root.measure(
        View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
      )
      root.layout(0, 0, 360, 640)
      shadowOf(Looper.getMainLooper()).idle()
    }
    val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
    root.draw(Canvas(bitmap))
    return bitmap
  }

  private fun luma(pixel: Int): Double {
    val r = (pixel ushr 16 and 0xFF) / 255.0
    val g = (pixel ushr 8 and 0xFF) / 255.0
    val b = (pixel and 0xFF) / 255.0
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }
}
