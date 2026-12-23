package dev.pampa.fluidweather.core.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidNumericText
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.testing.badlySpoken
import dev.pampa.fluidweather.testing.unreadableTexts
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** La prova contro i tagli, provata: ogni modo di rovinare una scritta va visto, e una scritta sana no. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadableTextTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private class Case(val name: String, val sees: String?, val content: @Composable () -> Unit)

  private val ruined = listOf(
    Case("coi puntini", "tagliata") { Text("Parzialmente nuvoloso", Modifier.width(80.dp), maxLines = 1, overflow = TextOverflow.Ellipsis) },
    Case("coi puntini in mezzo", "tagliata") { Text("Parzialmente nuvoloso", Modifier.width(80.dp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
    Case("parola spezzata", "spezzata") { Text("Temporale", Modifier.width(40.dp)) },
    Case("mezza riga sotto il riquadro", "tagliata sotto") { Box(Modifier.height(10.dp).clipToBounds()) { Text("Umidita' 87%", Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) } },
    Case("un terzo della riga sotto il riquadro", "tagliata sotto") { Box(Modifier.height(14.dp).clipToBounds()) { Text("Umidita' 87%", Modifier.wrapContentHeight(Alignment.Top, unbounded = true)) } },
    Case("di lato", "tagliata a destra") { Box(Modifier.width(40.dp).clipToBounds()) { Text("Umidita' 87%", Modifier.wrapContentWidth(Alignment.Start, unbounded = true), softWrap = false) } },
    Case("numero animato piu' largo del riquadro", "tagliata a destra") { Box(Modifier.width(40.dp).clipToBounds()) { FluidNumericText("1013,2", value = 1013.2) } },
    Case("numero animato sopra un'altra scritta", "una sull'altra") { Box { FluidNumericText("1013,2", value = 1013.2); Text("grezza") } },
    Case("la stessa scritta due volte, spostata", "una sull'altra") { Box { Text("10%"); Text("10%", Modifier.offset(x = 6.dp)) } },
    Case("sovrapposte per meta' in altezza", "si toccano") { Box { Text("Umidita'"); Text("Vento", Modifier.offset(y = 11.dp)) } },
    Case("attaccate", "si toccano") { Row { Text("max 1028"); Text("min 1026") } },
    Case("coperta da un riquadro", "non si vede") { Box { Text("Umidita' 87%"); Box(Modifier.size(60.dp, 30.dp).background(Color.Red)) } },
    Case("coperta da un'icona", "non si vede") { Box { Text("Umidita' 87%"); Box(Modifier.offset(x = 20.dp).size(24.dp).background(Color.Yellow)) } },
    Case("disegnata sulla tela, tagliata", "tagliata a destra") { val m = rememberTextMeasurer(); Canvas(Modifier.size(40.dp, 20.dp).clipToBounds()) { drawText(m, "Parzialmente nuvoloso", Offset.Zero, softWrap = false) } },
    Case("bianca sul bianco", "non si vede") { Box(Modifier.background(Color.White)) { Text("Umidita' 87%", color = Color.White) } },
    Case("quasi trasparente", "non si vede") { Box(Modifier.background(Color(0xFF6DA3E3))) { Text("Umidita' 87%", Modifier.alpha(0.2f), color = Color.White) } },
    Case("alta tre punti", "troppo piccola") { Text("Umidita' 87%", fontSize = 3.sp) },
    Case("ingrandita sopra la vicina", "una sull'altra") { Row { Text("Umidita'", Modifier.scale(1.6f)); Text("87%", Modifier.padding(start = 4.dp)) } },
    Case("fuori dallo schermo a sinistra", "tagliata a sinistra") { Text("Umidita' 87%", Modifier.offset(x = (-70).dp)) },
    Case("l'unita' a capo", "lontano dal suo numero") { Text("12 °C", Modifier.width(24.dp)) },
  )

  private val sound = listOf(
    Case("una scritta", null) { Text("Umidita' 87%") },
    Case("su due righe", null) { Text("Parzialmente nuvoloso", Modifier.width(110.dp)) },
    Case("un numero animato", null) { FluidNumericText("1013,2", value = 1013.2) },
    Case("nome e valore", null) { Row { Text("Umidita'"); Text("87%", Modifier.padding(start = 6.dp)) } },
    Case("scorsa a meta' fuori da una lista", null) { Column(Modifier.height(30.dp).verticalScroll(rememberScrollState())) { repeat(9) { Text("Riga $it") } } },
    Case("la stessa due volte nello stesso posto", null) { Box { Text("Pioggia"); Text("Pioggia") } },
    Case("spenta, ma leggibile", null) { Text("Umidita' 87%", Modifier.alpha(0.6f)) },
    Case("scritta sulla tela", null) { val m = rememberTextMeasurer(); Canvas(Modifier.size(200.dp, 20.dp)) { drawText(m, "Parzialmente nuvoloso", Offset.Zero) } },
  )

  @Test
  fun `ogni modo di rovinare una scritta si vede, e una scritta sana no`() {
    var shown by mutableStateOf<Case?>(null)
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT, reducedMotion = true), systemBars = false) {
        Box(Modifier.fillMaxSize().background(Color.White).padding(40.dp)) { shown?.let { key(it.name) { it.content() } } }
      }
    }
    val wrong = (ruined + sound).mapNotNull { case ->
      shown = case
      compose.waitForIdle()
      val seen = compose.unreadableTexts()
      val fine = if (case.sees == null) seen.isEmpty() else seen.any { case.sees in it }
      if (fine) null else "${case.name}: atteso ${case.sees ?: "niente"}, visto $seen"
    }
    assertEquals("", wrong.joinToString("\n"))
  }
}
