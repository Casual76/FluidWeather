package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.strings.R
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** H6, grafica 25 · Niente trovato, niente rete e servizio che non risponde sono tre cose diverse, e lo si dice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class LocationSearchTest {
  @get:Rule val compose = createComposeRule()

  private val asked = mutableListOf<String>()
  private var answer: suspend () -> List<Place> = { emptyList() }

  private fun scene(
    places: List<Place> = listOf(Place.gps()),
    sharedPlaces: HomeSharedPlacesSlot = HomeSharedPlacesSlot(),
    room: Dp = Dp.Infinity,
    onSave: () -> Unit = {},
  ) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        Box(Modifier.heightIn(max = room)) {
          LocationPaneContent(
            places = places, selectedId = Place.GPS_ID, search = { asked += it; answer() },
            sharedPlaces = sharedPlaces, onDismiss = {}, onSelect = {}, onSaveAndSelect = { _, _ -> onSave() }, onRemove = {},
          )
        }
      }
    }
    settle()
  }

  private fun settle() {
    compose.mainClock.advanceTimeBy(1_000)
    compose.waitForIdle()
  }

  private fun type(text: String) {
    compose.onNode(hasSetTextAction()).performTextReplacement(text)
    settle()
  }

  private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
  private fun reads(id: Int) = compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
  fun annunciaLaRicercaEPoiQuantiRisultatiSonoArrivati() {
    val reply = CompletableDeferred<List<Place>>()
    answer = { reply.await() }
    scene()
    type("Pri")
    val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    compose.onNodeWithContentDescription("Ricerca in corso").assert(polite)
    reply.complete(listOf(Place(1L, "Primo", null, 0.0, 0.0)))
    settle()
    compose.onNodeWithContentDescription("1 risultato").assert(polite)
    compose.onNodeWithContentDescription("Ricerca in corso").assertDoesNotExist()
    type("P")
    compose.onNodeWithContentDescription("1 risultato").assertDoesNotExist()
  }

  @Test @Config(qualifiers = "it-rIT-w360dp-h800dp-xhdpi")
  fun iComandiDiconoIlPostoEPerGliOmonimiAncheLaRegione() {
    scene(
      places = listOf(
        Place(1L, "Primo", "Zona A", 0.0, 0.0),
        Place(2L, "Doppio", "Zona B", 0.0, 0.0),
        Place(3L, "Doppio", "Zona C", 0.0, 0.0),
      ),
      sharedPlaces = HomeSharedPlacesSlot(canWrite = true, onShareToPampa = {}),
    )
    for (name in listOf("Primo", "Doppio, Zona B", "Doppio, Zona C")) {
      compose.onNodeWithContentDescription("Rimuovi $name").assertIsDisplayed()
      compose.onNodeWithContentDescription("Salva $name in Luoghi Pampa").assertIsDisplayed()
    }
  }

  /** E-392 · Telefono girato, tastiera aperta e testo doppio: sopra la tastiera resta meno di un campo, e il pannello scorre. */
  @Test @Config(qualifiers = "it-rIT-w800dp-h360dp-xhdpi", fontScale = 2f)
  fun conPocoSpazioIlPannelloScorreENonSiChiudeLApp() {
    answer = { listOf(Place(1L, "Primo", "Zona A", 0.0, 0.0)) }
    scene(room = 44.dp)
    type("Pri")
    // Col dito, dal pannello: il risultato si raggiunge.
    var swipes = 0
    while (swipes++ < 12 && !compose.onNodeWithText("Zona A").isDisplayed()) {
      compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
      settle()
    }
    compose.onNodeWithText("Zona A").assertIsDisplayed()
  }

  /** Spenti e al loro posto: toccarne uno salverebbe la citta' di prima, toglierli farebbe saltare l'elenco a ogni lettera. */
  @Test fun cambiandoTestoIPrimiRisultatiNonSiToccanoPiu() {
    var saved = 0
    scene(onSave = { saved++ })
    answer = { listOf(Place(1L, "Primo", "Zona A", 0.0, 0.0)) }
    type("Pri")
    compose.onNodeWithText("Zona A").assertIsDisplayed()
    compose.onNode(hasSetTextAction()).performTextReplacement("Alt")
    compose.mainClock.advanceTimeBy(64)
    compose.waitForIdle()
    assertEquals(listOf("Pri"), asked)
    compose.onNodeWithText("Zona A").assertIsNotEnabled().performClick()
    assertEquals(0, saved)
    answer = { listOf(Place(2L, "Altro", "Zona B", 0.0, 0.0)) }
    settle()
    compose.onNodeWithText("Zona A").assertDoesNotExist()
    compose.onNodeWithText("Zona B").assertIsEnabled().performClick()
    assertEquals(1, saved)
  }

  /** Scorsa fra le salvate, la riga dell'esito non e' composta: lo dice l'elenco. */
  @Test fun ancheNienteTrovatoSiAnnunciaDallElenco() {
    scene()
    type("Xyzzy")
    compose.onNodeWithContentDescription(text(R.string.loc_search_empty))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
  }

  @Test fun `un nome che non esiste lo dice, e non offre di riprovare`() {
    scene()
    type("Xyzzy")
    compose.onNodeWithText(text(R.string.loc_search_empty)).assertIsDisplayed()
    assertTrue(!reads(R.string.common_retry))
    // Chi corregge il nome non trova piu' il messaggio di prima.
    answer = { listOf(Place(1L, "Firenze", "Toscana", 43.77, 11.25)) }
    type("Firenze")
    assertTrue(!reads(R.string.loc_search_empty))
    compose.onNodeWithText("Toscana").assertIsDisplayed()
  }

  @Test fun `senza rete lo dice e un tocco riprova la stessa ricerca`() {
    scene()
    answer = { throw UnknownHostException() }
    type("Firenze")
    compose.onNodeWithText(text(R.string.loc_search_offline)).assertIsDisplayed()
    answer = { listOf(Place(1L, "Firenze", "Toscana", 43.77, 11.25)) }
    compose.onNodeWithText(text(R.string.loc_search_offline)).performClick()
    settle()
    assertEquals(listOf("Firenze", "Firenze"), asked)
    assertTrue(!reads(R.string.loc_search_offline))
    compose.onNodeWithText("Toscana").assertIsDisplayed()
  }

  @Test fun `se il servizio non risponde non da' la colpa alla connessione`() {
    scene()
    answer = { throw IllegalStateException("HTTP 503") }
    type("Firenze")
    compose.onNodeWithText(text(R.string.loc_search_failed)).assertIsDisplayed()
    assertTrue(reads(R.string.common_retry))
    assertTrue(!reads(R.string.loc_search_offline) && !reads(R.string.loc_search_empty))
  }

  @Test fun `una lettera sola non cerca e non dice niente`() {
    scene()
    type("F")
    assertTrue(asked.isEmpty())
    assertTrue(!reads(R.string.loc_search_empty))
  }
}
