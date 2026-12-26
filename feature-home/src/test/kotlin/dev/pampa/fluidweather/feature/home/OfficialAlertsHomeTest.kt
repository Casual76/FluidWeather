package dev.pampa.fluidweather.feature.home

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.spokenWhen
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** H5, Grafica 2 e 27 · Le allerte in Home: livello scritto, in ordine di gravita', via quando scadono. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfficialAlertsHomeTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val now = 1_781_517_600_000L
  private val hour = 3_600_000L

  private fun alert(color: String, type: String, severity: String? = "Moderate", expires: Long? = now + 6 * hour) = OfficialAlert(
    id = "$color-$type", source = OfficialAlertSource.METEOALARM, event = "$color $type Warning", severity = severity,
    headline = "$color $type Warning issued for Italy - Toscana", description = null, instruction = null,
    areaDescription = "Toscana", sender = null, onsetMillis = now, expiresMillis = expires, link = null,
  )

  private val expiring = alert("Red", "Rain", expires = now + hour)
  private val lasting = alert("Yellow", "Wind")

  @Test fun aHomeApertaLAllertaScadutaSparisceAlMinutoDopo() {
    val state = HomeUiState(officialAlerts = listOf(lasting, expiring))
    assertEquals(2, state.forPlace(Place.GPS_ID, now).officialAlerts.size)
    assertEquals(listOf(lasting), state.forPlace(Place.GPS_ID, now + hour).officialAlerts)
    assertTrue(state.forPlace(Place.GPS_ID, now + 6 * hour).officialAlerts.isEmpty())
  }

  @Test fun laCartolinaPortaLaPiuGraveAncoraValida() {
    val state = HomeUiState(officialAlerts = listOf(lasting, expiring))
    assertEquals(expiring, state.leadOfficialAlert(now))
    assertEquals(lasting, state.leadOfficialAlert(now + hour))
    assertNull(state.leadOfficialAlert(now + 6 * hour))
  }

  @Test fun arancioneERossaSalgonoSottoLaTestata() {
    // Nei feed veri un'allerta arancione arriva anche con gravita' «Moderate».
    assertTrue(HomeUiState(officialAlerts = listOf(lasting, alert("Orange", "Thunderstorm"))).hasSevereAlert)
    assertFalse(HomeUiState(officialAlerts = listOf(lasting)).hasSevereAlert)
  }

  private fun scene(block: @androidx.compose.runtime.Composable () -> Unit) = compose.setContent {
    FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) { Column(Modifier.width(332.dp)) { block() } }
  }

  @Test fun laBarraArancioneStaSottoLaTestataEPrimaDellaPioggia() {
    var state by mutableStateOf(HomeUiState(locationName = "Firenze", loading = false, officialAlerts = listOf(alert("Orange", "Thunderstorm"))))
    scene {
      HomeHeader(state, HomeHeaderWeather(12.0, null), rememberLazyGridState(), remember { HeaderCollapseState() }, {}, {}, {})
    }
    val bar = compose.onNodeWithTag("home_official_alert_banner").getUnclippedBoundsInRoot()
    assertTrue(bar.top > compose.onNodeWithText("Firenze", useUnmergedTree = true).getUnclippedBoundsInRoot().top)
    assertTrue(bar.bottom <= compose.onNodeWithTag("home_rain_overview").getUnclippedBoundsInRoot().top)
    // La gialla resta piu' in basso, fuori dalla testata.
    state = state.copy(officialAlerts = listOf(lasting))
    compose.onNodeWithTag("home_official_alert_banner").assertDoesNotExist()
  }

  /** Il pericolo piu' lungo, a 360 dp e col testo doppio: niente si taglia. */
  private fun titleIsWhole(fontScale: Float) {
    RuntimeEnvironment.setFontScale(fontScale)
    scene { OfficialAlertBanner(listOf(alert("Orange", "Rain-flood"), lasting), ZoneId.of("Europe/Rome")) {} }
    val layouts = mutableListOf<TextLayoutResult>()
    val title = compose.onNodeWithText("Arancione · Pioggia e alluvioni", useUnmergedTree = true).fetchSemanticsNode()
    title.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
    val shown = layouts.single()
    assertFalse("titolo tagliato a $fontScale", shown.didOverflowHeight || shown.isLineEllipsized(shown.lineCount - 1))
    compose.onNodeWithText("· +1 altra", substring = true, useUnmergedTree = true).assertExists()
  }

  @Test fun ilTitoloSiLeggeIntero() = titleIsWhole(1f)
  @Test fun ilTitoloSiLeggeInteroColTestoDoppio() = titleIsWhole(2f)

  // --- un controllo non riuscito ---

  @Test fun unControlloNonRiuscitoTieneLeAllerteAncoraValideELoDice() {
    val state = HomeUiState(officialAlerts = listOf(lasting, expiring))
    val lost = state.withOfficialAlerts(CapResolution(emptyList()), now + hour)
    assertTrue(lost.officialAlertsUnverified)
    assertEquals("quella scaduta no", listOf(lasting), lost.officialAlerts)
    val fine = lost.withOfficialAlerts(CapResolution(emptyList(), coverage = AlertCoverage.COVERED), now + hour)
    assertFalse(fine.officialAlertsUnverified)
    assertTrue("un controllo riuscito che non ne trova le toglie", fine.officialAlerts.isEmpty())
    val off = state.withOfficialAlerts(CapResolution(emptyList(), coverage = AlertCoverage.OFF), now)
    assertFalse(off.officialAlertsUnverified)
  }

  @Test fun leAllerteDiUnAltroPostoNonSeguonoChiSiSposta() {
    val bologna = HomeUiState(latitude = 44.5, longitude = 11.34).withOfficialAlerts(CapResolution(listOf(lasting), coverage = AlertCoverage.COVERED), now)
    assertEquals("a un chilometro sono le stesse", listOf(lasting), bologna.at(44.509, 11.34).officialAlerts)
    // Il controllo dopo non riesce, e le tiene: restano quelle di Bologna.
    val kept = bologna.at(44.509, 11.34).withOfficialAlerts(CapResolution(emptyList()), now)
    assertEquals(listOf(lasting), kept.officialAlerts)
    val milan = kept.at(45.46, 9.19)
    assertTrue(milan.officialAlerts.isEmpty())
    assertFalse("di Milano non si sa ancora niente", milan.officialAlertsUnverified)
    assertEquals(45.46, milan.latitude!!, 0.0)
  }

  @Test fun lAriaDiUnAltroPostoNonSegueChiSiSposta() {
    val bologna = HomeScenes.state.copy(latitude = 44.5, longitude = 11.34)
    assertEquals(bologna.airQuality, bologna.at(44.509, 11.34).airQuality)
    assertEquals(null, bologna.at(45.46, 9.19).airQuality)
  }

  @Test fun siMandaAlServizioDelPosto() {
    val italy = HomeUiState().withOfficialAlerts(CapResolution(emptyList(), source = OfficialAlertSource.METEOALARM), now)
    assertEquals("meteoalarm.org", officialAlertsSite(italy.officialAlertsSource))
    assertEquals("weather.gov", officialAlertsSite(OfficialAlertSource.NWS))
    // Senza geocoder il paese non si sa: Toronto non e' su weather.gov, ne' Il Cairo su meteoalarm.org.
    assertNull(officialAlertsSite(italy.withOfficialAlerts(CapResolution(emptyList()), now).officialAlertsSource))
  }

  // --- quando comincia, da dove viene, quando e' stata emessa ---

  private val zone = ZoneId.of("Europe/Rome")
  private val soon = System.currentTimeMillis()
  private val future = lasting.copy(
    onsetMillis = soon + 5 * hour, expiresMillis = soon + 9 * hour, sentMillis = soon - hour, link = "https://meteoalarm.org?geocode=EMMA_ID:IT009",
  )
  private fun text(id: Int, vararg args: Any) = compose.activity.getString(id, *args)
  private fun seen(text: String) = compose.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  /** Livello, pericolo e quando: area, fonte, emissione e orari per esteso stanno nel foglio. */
  @Test fun laBarraDiceSoloPericoloEQuando() {
    var shown by mutableStateOf(future)
    scene { OfficialAlertBanner(listOf(shown), zone) {} }
    val starts = shown.spokenWhen(compose.activity, zone, System.currentTimeMillis())!!
    assertTrue(starts, starts.startsWith("Da"))
    assertTrue(starts, seen(starts))
    assertFalse("l'area sta nel foglio", seen("Toscana"))
    assertFalse("la fonte sta nel foglio", seen("EUMETNET"))
    assertFalse("l'emissione sta nel foglio", seen(TimeFormats.dayTime(future.sentMillis!!, zone)))
    shown = future.copy(onsetMillis = soon - hour)
    compose.waitForIdle()
    assertTrue("gia' cominciata: dice la fine", seen("Fino a"))
  }

  @Test fun ilFoglioPortaFonteEmissioneInizioELAvvisoSuiRitardi() {
    var unverified by mutableStateOf(false)
    compose.setContent {
      FluidTheme(settings = EngineSettings(reducedMotion = true), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        val host = rememberFluidGlassModalHostState()
        Box(Modifier.fillMaxSize()) {
          CompositionLocalProvider(LocalFluidCanvasBackdrop provides backdrop, LocalFluidGlassModalHostState provides host) {
            OfficialAlertsSheet(visible = true, state = HomeUiState(officialAlerts = listOf(future), officialAlertsUnverified = unverified, snapshotZoneId = zone.id), onDetentChange = {}, onDismiss = {})
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    compose.waitForIdle()
    assertTrue(seen("EUMETNET – MeteoAlarm"))
    assertTrue(seen(TimeFormats.dayTime(future.sentMillis!!, zone)))
    assertTrue(seen(TimeFormats.dayTime(future.onsetMillis!!, zone)))
    assertTrue(seen(text(R.string.official_alert_delay)))
    assertFalse(seen(text(R.string.home_official_alerts_kept)))
    unverified = true
    compose.waitForIdle()
    assertTrue("non sono fresche: si dice", seen(text(R.string.home_official_alerts_kept)))
  }

  /** Il colore del livello, contato sui pixel: e' la prima cosa che si vede e nessun testo la controlla. */
  @Test fun ogniLivelloHaIlSuoColoreNellaBarra() {
    var shown by mutableStateOf(alert("Yellow", "Wind"))
    scene { OfficialAlertBanner(listOf(shown), zone) {} }
    for (level in listOf(OfficialAlertLevel.YELLOW, OfficialAlertLevel.ORANGE, OfficialAlertLevel.RED)) {
      shown = alert(level.name.lowercase().replaceFirstChar { it.uppercase() }, "Wind")
      compose.waitForIdle()
      val pixels = screen()
      val counts = OfficialAlertLevel.entries.associateWith { candidate -> pixels.count { it == candidate.argb.toInt() } }
      assertTrue("$level: $counts", counts.getValue(level) > 100)
      assertEquals("solo il suo: $counts", 1, counts.count { it.value > 100 })
    }
  }

  private fun screen(): IntArray {
    System.setProperty("robolectric.pixelCopyRenderMode", "hardware")
    val view = compose.activity.window.decorView
    val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    var status = -1
    PixelCopy.request(
      compose.activity.window, Rect(0, 0, view.width, view.height), image, { status = it }, Handler(Looper.getMainLooper()),
    )
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(PixelCopy.SUCCESS, status)
    return IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
  }

  @Test fun lAvvisoDelBarometroSiTocca() {
    var opened = 0
    scene { BarometerAlertRow(NowcastVerdict(listOf(WindowVerdict("0-1h", 0.7, 0.6, 0.8, emptyList())), AlertLevel.ALLERTA)) { opened++ } }
    compose.onNodeWithText("Avviso del barometro").assertExists()
    compose.onNodeWithTag("home_barometer_alert").performClick()
    assertEquals(1, opened)
    val label = compose.onNodeWithTag("home_barometer_alert").fetchSemanticsNode().config[SemanticsActions.OnClick].label
    assertTrue("TalkBack dice dove porta: $label", label!!.contains("Pressione"))
  }
}
