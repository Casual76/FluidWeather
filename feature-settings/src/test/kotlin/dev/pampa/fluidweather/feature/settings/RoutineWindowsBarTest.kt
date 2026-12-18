package dev.pampa.fluidweather.feature.settings

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.ui.GlassSettleMillis
import dev.pampa.fluidweather.strings.R
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Le azioni delle fasce stanno solo nella barra: si salva da li', e un errore si vede anche dal fondo della pagina. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoutineWindowsBarTest {
  // La v2: le coroutine della pagina riprendono sul thread principale, come nell'app. Con la prima la scrittura riprendeva
  // sul suo thread e poteva rimettere `busy` a falso fra due tocchi dati insieme.
  @get:Rule val compose = createComposeRule()

  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store = RoutineWindowStore(context)
  private val window =
    RoutineWindow("sera", "Passeggiata", setOf(DayOfWeek.MONDAY), LocalTime.of(20, 0), LocalTime.of(21, 0))

  private var left = 0
  private var backLabel = ""

  private fun label(id: Int) = context.getString(id)

  private fun advance(ms: Long) {
    var left = ms
    while (left > 0) {
      compose.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      left -= 16
    }
  }

  /** Una pausa del dito, misurata sull'orologio dell'app: un passo di [advance] lo muove di circa 30 ms, non di 16. */
  private fun pauseFor(ms: Long) {
    val end = SystemClock.uptimeMillis() + ms
    while (SystemClock.uptimeMillis() < end) advance(16)
  }

  /**
   * La scrittura nell'archivio va su un altro thread, col tempo vero: si aspetta l'orologio da muro, non un numero di giri,
   * perche' con la macchina carica un giro dura molto di piu'. Se non arriva, si dice dove si e' fermata.
   */
  private fun until(condition: () -> Boolean) {
    val start = System.nanoTime()
    val deadline = start + 30_000_000_000L
    while (System.nanoTime() < deadline) {
      if (condition()) return
      advance(32)
      Thread.sleep(10)
    }
    val saved = runBlocking { withTimeoutOrNull(2_000) { store.current().map { it.name } } }
    assertTrue(
      "condizione mai vera in ${(System.nanoTime() - start) / 1_000_000} ms; archivio: $saved; " +
        "nella barra: salva=${barHas(R.string.routines_save)}, aggiungi=${barHas(R.string.routines_add)}",
      condition(),
    )
  }

  private fun scene(fontScale: Float = 1f, vararg saved: RoutineWindow) {
    runBlocking {
      store.clear()
      saved.forEach { store.upsert(it) }
    }
    compose.mainClock.autoAdvance = false
    compose.setContent {
      FluidTheme(settings = EngineSettings(), systemBars = false) {
        backLabel = LocalFluidLabels.current.back
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
          RoutineWindowsScreen(store, onBack = { left++ })
        }
      }
    }
  }

  private fun shown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  private fun inBar(id: Int) = compose.onNodeWithContentDescription(label(id))

  /** Che cosa offre la barra adesso. Il testo della pagina non basta: l'elenco tiene da parte le voci appena uscite. */
  private fun barHas(id: Int) = compose.onAllNodesWithContentDescription(label(id)).fetchSemanticsNodes().isNotEmpty()

  @Test fun twoQuickTapsOnTheBarCountOnce() {
    for (pause in listOf(60L, 160L, 300L)) {
      if (pause == 60L) scene(saved = arrayOf(window)) else runBlocking { store.clear(); store.upsert(window) }
      until { shown("Passeggiata") }
      advance(800)
      inBar(R.string.routines_add).performClick()
      pauseFor(pause)
      compose.onNodeWithContentDescription(label(R.string.routines_save)).performClick()
      advance(800)
      assertTrue("$pause ms: nessun errore appena aperto", !shown(label(R.string.routines_invalid)))
      compose.onNodeWithContentDescription(label(R.string.common_close)).performClick()
      advance(800)

      compose.onNodeWithText("Passeggiata").performClick()
      advance(800)
      val spot = inBar(R.string.routines_save).fetchSemanticsNode().boundsInRoot.center
      inBar(R.string.routines_save).performClick()
      pauseFor(pause)
      // Il secondo tocco cade in quel posto, su quello che c'e': ancora la spunta, gia' il piu', o il vetro fra i due. Cercarlo
      // per nome non va: la scrittura finisce col tempo vero, e fra la domanda e il tocco la spunta puo' andarsene.
      compose.onRoot().performTouchInput { down(spot); up() }
      until { barHas(R.string.routines_add) }
      advance(800)
      assertTrue("$pause ms: dopo il salvataggio resta l'elenco", !barHas(R.string.routines_save))
    }
  }

  /** La X e la freccia indietro stanno nello stesso posto: il secondo tocco svelto uscirebbe dalla pagina. */
  @Test fun twoQuickTapsOnCloseDoNotLeaveThePage() {
    scene(saved = arrayOf(window))
    until { shown("Passeggiata") }
    advance(800)
    compose.onNodeWithText("Passeggiata").performClick()
    pauseFor(60)
    // Aprire e chiudere subito si puo': chiudere non fa danni.
    inBar(R.string.common_close).performClick()
    pauseFor(60)
    assertTrue("si e' chiuso", !barHas(R.string.routines_save))
    val back = compose.onNodeWithContentDescription(backLabel)
    back.performClick()
    assertEquals(0, left)
    pauseFor(GlassSettleMillis)
    back.performClick()
    assertEquals(1, left)
  }

  /** «+» e spunta sono un vetro solo, che resta dov'e' e cambia icona. Il cestino nasce da lui. */
  @Test fun thePlusIsTheCheckmarkAndTheBinIsBornFromIt() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    try {
      fun main() = FluidGlassContainerDiagnostics.lastRest.single { "routine_main" in "${it.id}" }.bounds
      scene(saved = arrayOf(window))
      until { shown("Passeggiata") }
      advance(800)
      val plus = main()
      val before = FluidGlassContainerDiagnostics.totalJourneys
      inBar(R.string.routines_add).performClick()
      advance(800)
      assertTrue(barHas(R.string.routines_save))
      assertEquals(plus, main())
      assertEquals("nessun vetro parte o arriva", before, FluidGlassContainerDiagnostics.totalJourneys)
      inBar(R.string.common_close).performClick()
      advance(800)

      compose.onNodeWithText("Passeggiata").performClick()
      until { FluidGlassContainerDiagnostics.totalJourneys > before }
      val journey = FluidGlassContainerDiagnostics.lastJourney
      assertTrue("$journey", journey.any {
        "delete_routine" in "${it.toId}" && it.change == "BornFromNeighbour" && "routine_main" in "${it.bornFromId}"
      })
    } finally {
      FluidGlassDiagnostics.resetForTesting()
      FluidGlassContainerDiagnostics.resetForTesting()
    }
  }

  @Test fun theProblemDoesNotTakeTheKeyboardAway() {
    scene()
    until { shown(label(R.string.routines_add)) }
    compose.onNodeWithText(label(R.string.routines_add)).performClick()
    advance(800)
    val name = compose.onNode(hasSetTextAction())
    name.performClick()
    name.performTextReplacement("Corsa")
    advance(200)
    name.assertIsFocused()
    inBar(R.string.routines_save).performClick()
    advance(1_000)
    compose.onNodeWithText(label(R.string.routines_invalid)).assertIsDisplayed()
    compose.onNode(hasSetTextAction()).assertIsFocused()
  }

  /** Un nome che l'archivio rifiuta (mezza coppia surrogata): la bozza resta, e l'errore si vede dal fondo. */
  @Config(qualifiers = "w360dp-h420dp-xhdpi")
  /** Con TalkBack la barra risponde subito dopo un cambio: il doppio tocco va a quello che ha appena letto. */
  @Test fun withTalkBackTheBarAnswersRightAfterAChange() {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    shadowOf(manager).setEnabled(true)
    shadowOf(manager).setTouchExplorationEnabled(true)
    scene()
    until { barHas(R.string.routines_add) }
    advance(800)
    fun talkBack(id: Int) {
      val click = inBar(id).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
      compose.runOnUiThread { click() }
    }
    val start = SystemClock.uptimeMillis()
    talkBack(R.string.routines_add)
    var frames = 0
    while (!barHas(R.string.routines_save) && frames++ < 30) advance(16)
    val after = SystemClock.uptimeMillis() - start
    // Altrimenti la prova non direbbe niente: senza TalkBack questo tocco cadrebbe nella pausa.
    assertTrue("la spunta e' arrivata entro la pausa: $after ms", after < GlassSettleMillis)
    talkBack(R.string.routines_save)
    advance(800)
    assertTrue("Salva ha risposto nella pausa: il momento vuoto non va", shown(label(R.string.routines_invalid)))
  }

  @Test fun aFailedWriteShowsTheProblemAtTheTopAndKeepsTheDraft() {
    scene(fontScale = 2f, window)
    until { shown("Passeggiata") }
    compose.onNodeWithText("Passeggiata").performClick()
    advance(800)
    compose.onNode(hasSetTextAction()).performTextReplacement("Corsa\uD800")
    advance(200)
    compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
    advance(1_000)
    // Mentre salva non si chiude: se la scrittura non riesce, la bozza andrebbe persa. Si prova che `busy` diventa vero al
    // tocco, prima che la scrittura parta, e che «chiudi» dato subito dopo non passa. La pausa in mezzo non conta con la v2
    // (nessuna coroutine riprende dentro questo blocco); con la v1 la scrittura che fallisce ci si infilava sempre.
    val (save, close) = listOf(R.string.routines_save, R.string.common_close)
      .map { inBar(it).fetchSemanticsNode().config[SemanticsActions.OnClick].action!! }
    compose.runOnUiThread {
      save()
      Thread.sleep(200)
      close()
    }
    until { shown(label(R.string.routines_error)) }
    advance(1_000)
    compose.onNodeWithText(label(R.string.routines_error)).assertIsDisplayed()
    assertEquals(listOf("Passeggiata"), runBlocking { store.current().map { it.name } })
  }

  /** Schermo diviso a meta' e testo al 200%: dal fondo il campo del nome non si vede piu'. */
  @Config(qualifiers = "w360dp-h420dp-xhdpi")
  @Test fun savingAnIncompleteMomentFromTheBottomShowsTheProblemAtTheTop() {
    scene(fontScale = 2f)
    until { shown(label(R.string.routines_add)) }
    compose.onNodeWithText(label(R.string.routines_add)).performClick()
    advance(800)
    compose.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 10_000f) }
    advance(1_000)
    compose.onNode(hasSetTextAction()).assertIsNotDisplayed()

    compose.onNodeWithContentDescription(label(R.string.routines_save)).performClick()
    advance(1_500)
    compose.onNodeWithText(label(R.string.routines_invalid)).assertIsDisplayed()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    assertEquals(emptyList<RoutineWindow>(), runBlocking { store.current() })
  }

  @Test fun theBarSavesAndDeletesAndThePageDoesNotRepeatItsButtons() {
    scene(saved = arrayOf(window))
    until { shown("Passeggiata") }
    // Con almeno una fascia l'aggiunta sta solo nella barra.
    compose.onAllNodesWithText(label(R.string.routines_add)).assertCountEquals(0)
    compose.onNodeWithText("Passeggiata").performClick()
    advance(800)
    compose.onAllNodesWithText(label(R.string.routines_save)).assertCountEquals(0)
    compose.onNode(hasSetTextAction()).performTextReplacement("Rientro")
    advance(100)
    compose.onNodeWithContentDescription(label(R.string.routines_save)).performClick()
    until { runBlocking { store.current().singleOrNull()?.name == "Rientro" } }
    until { shown("Rientro") && !shown(label(R.string.routines_days)) }

    compose.onNodeWithText("Rientro").performClick()
    advance(800)
    compose.onNodeWithContentDescription(label(R.string.routines_delete)).performClick()
    advance(800)
    assertEquals("chiede conferma", 1, runBlocking { store.current().size })
    compose.onNodeWithText(label(R.string.routines_delete)).performClick()
    until { runBlocking { store.current().isEmpty() } }
    until { shown(label(R.string.routines_empty)) }
  }
}
