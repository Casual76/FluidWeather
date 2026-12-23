package dev.pampa.fluidweather.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.testing.pixels
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La barra di un giorno, com'e' disegnata: i colori sono quelli dei suoi gradi, non del periodo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class RangeBarTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  @Test fun `ha i colori dei gradi del giorno, e da destra a sinistra si specchia`() {
    var direction by mutableStateOf(LayoutDirection.Ltr)
    compose.setContent {
      CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Charts.RangeBar(periodMin = -10.0, periodMax = 30.0, dayMin = 10.0, dayMax = 20.0, nowValue = null, trackColor = Color.Black, modifier = Modifier.size(200.dp, 10.dp))
      }
    }
    for (next in LayoutDirection.entries) {
      direction = next
      compose.waitForIdle()
      val image = compose.activity.pixels()
      for (degrees in listOf(11, 15, 19)) {
        val x = 5 + (degrees + 10) / 40f * 190
        val seen = Color(image.getPixel((if (next == LayoutDirection.Rtl) 200 - x else x).toInt(), 5))
        val scale = TemperatureColors.at(degrees.toDouble())
        val apart = maxOf(abs(seen.red - scale.red), abs(seen.green - scale.green), abs(seen.blue - scale.blue))
        assertTrue("$next, $degrees°: $seen invece di $scale", apart < 0.06f)
      }
    }
  }
}
