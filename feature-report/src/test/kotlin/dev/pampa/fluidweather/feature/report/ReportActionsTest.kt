package dev.pampa.fluidweather.feature.report

import android.Manifest
import android.database.sqlite.SQLiteFullException
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.labelRes
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** «Segnala» e' un tasto solo: inviata la segnalazione si apre in «Un'altra» e «Annulla», e poi torna uno. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h1600dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportActionsTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private class FakeDao : ObservationDao {
    val rows = MutableStateFlow(emptyList<ObservationEntity>())
    var broken = false
    var hideRecent = false
    private var next = 1L
    private fun write() { if (broken) throw SQLiteFullException() }
    /** Una scrittura che aspetta: null, subito. */
    var held: CompletableDeferred<Unit>? = null
    fun skipIds(count: Long) { next += count }
    override suspend fun insert(observation: ObservationEntity): Long {
      held?.await()
      write()
      val id = next++
      rows.value += observation.copy(id = id)
      return id
    }
    override fun changes(): Flow<Long?> = rows.map { null }
    override suspend fun recent(limit: Int, untilMillis: Long) =
      if (hideRecent) emptyList() else rows.value.takeLast(limit).reversed()
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = rows.value.filter { it.timestampMillis in sinceMillis..untilMillis }
    override suspend fun delete(id: Long) { write(); rows.value = rows.value.filterNot { it.id == id } }
    override suspend fun deleteAll() { rows.value = emptyList() }
    override suspend fun maxId() = rows.value.maxOfOrNull { it.id } ?: 0L
    override suspend fun deleteByIds(ids: Collection<Long>) { rows.value = rows.value.filterNot { it.id in ids } }
  }

  private val dao = FakeDao()

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
    // Una segnalazione normale sa dov'e': senza posizione la conferma dice un'altra cosa (ReportLocationTest).
    val app = RuntimeEnvironment.getApplication()
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    shadowOf(app.getSystemService(LocationManager::class.java)).setLastKnownLocation(
      LocationManager.GPS_PROVIDER,
      Location(LocationManager.GPS_PROVIDER).apply { latitude = 43.8; longitude = 11.2; time = System.currentTimeMillis() },
    )
  }

  @After fun stop() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
  }

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  /** Avanza un fotogramma alla volta finche' parte un viaggio nuovo, e lo restituisce. */
  private fun nextJourney(after: Long): String {
    repeat(300) {
      if (FluidGlassContainerDiagnostics.totalJourneys > after) return FluidGlassContainerDiagnostics.lastJourney.toString()
      advance(16)
    }
    return "nessun viaggio"
  }

  /** [inSheet]: dentro il foglio vero, che lascia meno posto. [earlier]: osservazioni gia' in archivio. */
  private fun scene(
    reduced: Boolean = false, fontScale: Float = 1f, inSheet: Boolean = false, earlier: Int = 0,
    setContent: (@Composable () -> Unit) -> Unit = { compose.setContent(it) },
  ) {
    dao.rows.value = List(earlier) {
      ObservationEntity(1_000L + it, 1_700_000_000_000L + it, ObservedCondition.CLEAR.name, null, null, null)
    }
    compose.mainClock.autoAdvance = false
    val context = RuntimeEnvironment.getApplication()
    setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = reduced), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidCanvasBackdrop provides backdrop,
          LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF181E2A)))
            val deps = ReportDependencies(ObservationRepository(dao), LocationProvider(context), kotlinx.coroutines.MainScope())
            if (inSheet) ReportSheet(open = true, deps = deps, onDismiss = {})
            else Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) { ReportContent(deps) }
          }
        }
      }
    }
    advance(1_500)
  }

  private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

  private fun pickRain() {
    compose.onNode(hasText(text(ObservedCondition.RAIN.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .performSemanticsAction(SemanticsActions.OnClick)
    advance(400)
  }

  /** Il foglio alzato fino in cima e scorso fino in fondo, col dito. */
  private fun toTheEndOfTheSheet() {
    val size = compose.onRoot().fetchSemanticsNode().size
    repeat(5) {
      compose.onRoot().performTouchInput { down(Offset(size.width / 2f, size.height * 0.9f)) }
      repeat(12) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -size.height * 0.05f)) }; advance(16) }
      compose.onRoot().performTouchInput { up() }
      advance(1_000)
    }
  }

  private fun press(tag: String) { compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick) }

  private fun top() = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().positionInRoot.y / 2f

  /** Il tasto non si deve muovere: e' li' che sta il dito, ed e' da li' che il vetro si apre e si richiude. */
  private fun assertStill(ms: Long, what: String) {
    val start = top()
    repeat((ms / 16).toInt()) {
      advance(16)
      // Il micro-affondo dell'onda rimpicciolisce il tasto di un paio di dp: e' voluto.
      assertEquals(what, start, top(), 4f)
    }
  }

  @Test fun theButtonStaysUnderTheFingerWhileItSplitsAndComesBack() {
    scene()
    compose.onNodeWithTag(GlassActionTags.Primary).performScrollTo()
    compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    compose.onNodeWithTag(GlassActionTags.Primary).performClick()
    assertStill(3_000, "invio")
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed().performClick()
    assertStill(1_500, "annulla")
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
  }

  /**
   * Il tasto si apre sotto il dito: il secondo di due tocchi svelti cadrebbe su «annulla», e la segnalazione appena partita
   * sparirebbe senza dirlo.
   */
  @Config(qualifiers = "w411dp-h1200dp-xhdpi")
  @Test fun aQuickSecondTapDoesNotUndoTheReport() = secondTap(reduced = true)

  @Config(qualifiers = "w411dp-h1200dp-xhdpi")
  @Test fun aSecondTapDoesNotUndoTheReportWhileTheWaveRuns() = secondTap(reduced = false)

  private fun secondTap(reduced: Boolean) {
    scene(reduced)
    pickRain()
    val finger = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().boundsInRoot.center
    fun tap() = compose.onRoot().performTouchInput { down(finger); up() }
    tap()
    var waited = 0
    while (waited++ < 200 && compose.onAllNodesWithTag(GlassActionTags.Secondary).fetchSemanticsNodes().isEmpty()) advance(16)
    val split = SystemClock.uptimeMillis()
    advance(64)
    val undo = compose.onNodeWithTag(GlassActionTags.Secondary).fetchSemanticsNode().boundsInRoot
    assertTrue("il dito e' finito su «annulla»: $finger in $undo", undo.contains(finger))
    assertTrue("un tocco svelto davvero", SystemClock.uptimeMillis() - split < 300)
    tap()
    advance(2_000)
    assertEquals(1, dao.rows.value.size)
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed()
    tap()
    advance(2_000)
    assertEquals("un tocco voluto annulla", 0, dao.rows.value.size)
  }

  private fun theConfirmationIsInSight(fontScale: Float) {
    scene(inSheet = true, fontScale = fontScale)
    pickRain()
    toTheEndOfTheSheet()
    press(GlassActionTags.Primary)
    advance(3_000)
    for (what in listOf(text(R.string.report_done).uppercase(), text(ObservedCondition.RAIN.labelRes()))) {
      val node = compose.onAllNodesWithText(what, useUnmergedTree = true).fetchSemanticsNodes().first()
      assertEquals("«$what» si vede per intero", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }
    val (said, thanks) = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).fetchSemanticsNodes()
    assertEquals(listOf(text(R.string.report_thanks)), thanks.config[SemanticsProperties.Text].map { it.text })
    assertTrue("${said.config}", said.config[SemanticsProperties.Text].map { it.text }.containsAll(
      listOf(text(R.string.report_done).uppercase(), text(ObservedCondition.RAIN.labelRes()))))
    assertTrue("la conferma non e' tutta un'intestazione", SemanticsProperties.Heading !in said.config)
  }

  @Config(qualifiers = "w360dp-h400dp-xhdpi") @Test fun theConfirmationIsInSightInALowWindow() = theConfirmationIsInSight(1f)
  @Config(qualifiers = "w800dp-h360dp-xhdpi") @Test fun theConfirmationIsInSightInLandscape() = theConfirmationIsInSight(1f)
  @Config(qualifiers = "w360dp-h640dp-xhdpi") @Test fun theConfirmationIsInSightAtDoubleFontScale() = theConfirmationIsInSight(2f)
  @Config(qualifiers = "w360dp-h800dp-xhdpi") @Test fun theConfirmationIsInSightAtDoubleFontScaleOnATallPhone() = theConfirmationIsInSight(2f)

  /** In fondo al foglio, se la coda della pagina si accorcia lo scorrimento si riaggiusta e il tasto salta. */
  private fun stillAtTheEnd(earlier: Int, fontScale: Float = 1f) {
    scene(inSheet = true, earlier = earlier, fontScale = fontScale)
    pickRain()
    toTheEndOfTheSheet()
    val end = furthest()
    press(GlassActionTags.Primary)
    assertStill(3_000, "invio")
    toTheEndOfTheSheet()
    press(GlassActionTags.Secondary)
    assertStill(1_500, "annulla")
    assertEquals(earlier, dao.rows.value.size)
    // Per scegliere di nuovo si risale: il posto tenuto per non far saltare il tasto se ne va senza farsi vedere. Si risale
    // solo di quello: piu' su il foglio si abbassa, cambia larghezza e si rimisura tutto da se'.
    val extra = furthest() - end
    assertTrue("il posto tenuto: $extra", extra > 0)
    // Sotto la coda il foglio ha un margine di 28 dp: l'ultimo pezzo di vuoto esce dalla vista dopo di lui.
    val margin = 56f
    val up = minOf(extra + margin, scrollable().config[SemanticsProperties.VerticalScrollAxisRange].value())
    scrollable().config[SemanticsActions.ScrollBy].action?.invoke(0f, -up)
    advance(1_000)
    assertEquals("nessun vuoto in fondo", end, furthest(), if (up < extra + margin) margin else 2f)
  }

  /**
   * Dopo «Annulla», fermi in fondo, si comincia il gesto «indietro» e ci si ripensa. Il foglio si stringe del 6%: visto
   * dallo schermo la coda sembra piu' corta, ma il posto tenuto non deve andarsene, e i tasti restano dove sono.
   */
  @Config(qualifiers = "w411dp-h731dp-xhdpi")
  @Test fun aPredictiveBackThatIsCancelledLeavesTheButtonsWhereTheyWere() {
    scene(inSheet = true, earlier = 5)
    pickRain()
    toTheEndOfTheSheet()
    press(GlassActionTags.Primary)
    advance(3_000)
    toTheEndOfTheSheet()
    press(GlassActionTags.Secondary)
    advance(1_500)
    val held = furthest()
    val still = top()
    val back = compose.activity.onBackPressedDispatcher
    compose.runOnUiThread { back.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT)) }
    advance(64)
    for (p in listOf(0.1f, 0.2f, 0.3f)) {
      compose.runOnUiThread { back.dispatchOnBackProgressed(BackEventCompat(600f * p, 900f, p, BackEventCompat.EDGE_LEFT)) }
      advance(32)
    }
    compose.runOnUiThread { back.dispatchOnBackCancelled() }
    advance(1_000)
    assertEquals("il posto tenuto", held, furthest(), 2f)
    assertEquals("il tasto", still, top(), 4f)
  }

  /** Fin dove scorre la pagina. */
  private fun furthest() = scrollable().config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

  private fun scrollable() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes().first()

  @Config(qualifiers = "w411dp-h731dp-xhdpi") @Test fun theButtonStaysStillAtTheEndOfTheSheet() = stillAtTheEnd(earlier = 5)
  @Config(qualifiers = "w411dp-h731dp-xhdpi") @Test fun theButtonStaysStillWithAFirstObservation() = stillAtTheEnd(earlier = 0)
  @Config(qualifiers = "w360dp-h800dp-xhdpi") @Test fun theButtonStaysStillAtDoubleFontScale() = stillAtTheEnd(earlier = 5, fontScale = 2f)

  /** L'onda nasce dal tasto: mentre parte, e' lui che affonda. Senza origine partirebbe dal centro della pagina. */
  @Test fun theWaveStartsFromTheButton() {
    scene()
    val rest = width()
    compose.onNodeWithText(RuntimeEnvironment.getApplication().getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    compose.onNodeWithTag(GlassActionTags.Primary).performScrollTo().performClick()
    var smallest = rest
    repeat(40) { advance(16); smallest = minOf(smallest, width()) }
    assertTrue("$rest -> $smallest", smallest < rest - 1f)
  }

  // Il contenitore e non il tasto: il tasto si stringe anche solo perche' lo si preme.
  private fun width() = compose.onNodeWithTag(ReportActionsTag).fetchSemanticsNode().boundsInRoot.width

  private fun reads(id: Int) = compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

  /** Grafica 26 · Se la scrittura non riesce il foglio lo dice, tiene la scelta, e lo stesso tasto riprova. */
  @Test fun aReportThatWasNotSavedSaysSoAndTheSameButtonTriesAgain() {
    scene()
    pickRain()
    dao.broken = true
    press(GlassActionTags.Primary)
    advance(1_000)
    assertTrue(reads(R.string.report_failed))
    assertTrue(reads(R.string.common_retry))
    assertEquals(0, dao.rows.value.size)
    dao.broken = false
    press(GlassActionTags.Primary)
    advance(3_000)
    assertEquals(listOf(ObservedCondition.RAIN.name), dao.rows.value.map { it.condition })
    assertTrue("nessun errore vecchio", !reads(R.string.report_failed) && reads(R.string.report_thanks))
  }

  @Test fun unInvioFallitoNonOffreDiAnnullareUnaPioggiaArrivataIntanto() {
    scene()
    pickRain()
    dao.held = CompletableDeferred()
    press(GlassActionTags.Primary)
    advance(100)
    val previous = ObservationEntity(7L, 1_700_000_000_000L, ObservedCondition.RAIN.name, null, null, null)
    dao.rows.value = listOf(previous)
    dao.broken = true
    dao.held!!.complete(Unit)
    advance(2_000)
    assertTrue(reads(R.string.report_failed) && reads(R.string.common_retry))
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
    assertEquals(listOf(previous), dao.rows.value)
  }

  @Test fun anUndoThatFailedKeepsTheReportOnScreen() {
    scene()
    pickRain()
    press(GlassActionTags.Primary)
    advance(3_000)
    dao.broken = true
    press(GlassActionTags.Secondary)
    advance(1_000)
    assertTrue(reads(R.string.report_undo_failed))
    assertEquals("la segnalazione c'e' ancora, e il foglio la mostra", 1, dao.rows.value.size)
    compose.onNodeWithTag(GlassActionTags.Secondary).assertIsDisplayed()
    dao.broken = false
    press(GlassActionTags.Secondary)
    advance(1_500)
    assertEquals(0, dao.rows.value.size)
  }

  /** Dopo una rotazione la conferma resta: senza, il foglio chiederebbe da capo e la stessa pioggia si manderebbe due volte. */
  @Test fun theConfirmationSurvivesARotation() {
    var onScreen by mutableStateOf(true)
    scene(setContent = { sheet ->
      compose.setContent {
        val holder = rememberSaveableStateHolder()
        if (onScreen) holder.SaveableStateProvider("sheet", sheet)
      }
    })
    pickRain()
    press(GlassActionTags.Primary)
    advance(3_000)
    // Tutto si smonta, e torna solo quello che si e' salvato.
    onScreen = false
    advance(100)
    assertTrue(!reads(R.string.report_thanks))
    onScreen = true
    advance(1_500)
    assertTrue(reads(R.string.report_thanks))
    press(GlassActionTags.Secondary)
    advance(1_500)
    assertEquals("e «Annulla» toglie proprio quella", 0, dao.rows.value.size)
  }

  /** P2-4 · Ruotare in qualunque momento dell'invio: la riga e' una, e il foglio nuovo lo dice invece di richiederla. */
  @Test fun turningThePhoneWhileSendingNeverSendsTwice() {
    var onScreen by mutableStateOf(true)
    scene(setContent = { sheet ->
      compose.setContent {
        val holder = rememberSaveableStateHolder()
        if (onScreen) holder.SaveableStateProvider("sheet", sheet)
      }
    })
    // Appena premuto, a riga scritta con l'onda in partenza, a meta' onda.
    for ((sent, after) in listOf(0L, 64L, 400L).withIndex()) {
      pickRain()
      press(GlassActionTags.Primary)
      advance(after)
      dao.hideRecent = after > 0
      onScreen = false
      advance(100)
      onScreen = true
      advance(1_500)
      assertTrue("dopo $after ms", reads(R.string.report_thanks))
      assertEquals("dopo $after ms", sent + 1, dao.rows.value.size)
      // Il tasto principale adesso e' «Un'altra»: non ne manda una seconda.
      press(GlassActionTags.Primary)
      advance(1_500)
      assertEquals(sent + 1, dao.rows.value.size)
      assertTrue(!reads(R.string.report_thanks))
    }
  }

  /** Il foglio rifatto mentre la scrittura non riesce: lo dice lui, e tiene la scelta. */
  @Test fun aFailureAfterATurnIsStillTold() {
    var onScreen by mutableStateOf(true)
    scene(setContent = { sheet ->
      compose.setContent {
        val holder = rememberSaveableStateHolder()
        if (onScreen) holder.SaveableStateProvider("sheet", sheet)
      }
    })
    pickRain()
    dao.broken = true
    press(GlassActionTags.Primary)
    onScreen = false
    advance(100)
    onScreen = true
    advance(1_500)
    assertTrue(reads(R.string.report_failed))
    // Anche girandolo di nuovo, a messaggio gia' letto.
    onScreen = false
    advance(100)
    onScreen = true
    advance(1_500)
    assertTrue(reads(R.string.report_failed) && reads(R.string.common_retry))
    dao.broken = false
    press(GlassActionTags.Primary)
    advance(3_000)
    assertEquals(listOf(ObservedCondition.RAIN.name), dao.rows.value.map { it.condition })
  }

  @Test fun sendingSplitsTheButtonAndUndoingBringsItBack() {
    val context = RuntimeEnvironment.getApplication()
    scene()
    val main = compose.onNodeWithTag(GlassActionTags.Primary)
    main.performScrollTo().assertIsNotEnabled()
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()

    compose.onNodeWithText(context.getString(ObservedCondition.RAIN.labelRes())).performClick()
    advance(600)
    var seen = FluidGlassContainerDiagnostics.totalJourneys
    main.performClick()
    val split = nextJourney(seen)
    assertEquals(listOf(ObservedCondition.RAIN.name), dao.rows.value.map { it.condition })
    assertTrue(split, "BornFromNeighbour, bornFrom=${GlassActionTags.Primary}" in split && "Matched" in split)
    advance(2_500)
    compose.onNodeWithTag(GlassActionTags.Secondary).performScrollTo().assertIsDisplayed()

    seen = FluidGlassContainerDiagnostics.totalJourneys
    compose.onNodeWithTag(GlassActionTags.Secondary).performClick()
    val joined = nextJourney(seen)
    assertTrue(joined, "MergeIntoNeighbour" in joined && "mergesInto=${GlassActionTags.Primary}" in joined)
    advance(1_000)
    assertTrue(dao.rows.value.isEmpty())
    compose.onNodeWithTag(GlassActionTags.Secondary).assertDoesNotExist()
    assertEquals("ordine dei modificatori", 0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
  }

  /** Il processo muore durante l'invio: al ritorno il foglio guarda in archivio e dice com'e' andata, senza mandarne un'altra. */
  private fun killedWhileSending(saved: Boolean, arrivedMeanwhile: ObservationEntity? = null) {
    var onScreen by mutableStateOf(true)
    dao.hideRecent = true
    scene(earlier = 3, setContent = { sheet ->
      compose.setContent {
        val holder = rememberSaveableStateHolder()
        if (onScreen) holder.SaveableStateProvider("sheet", sheet)
      }
    })
    // Una segnalazione uguale di ieri non e' quella appena mandata.
    dao.rows.value = listOf(ObservationEntity(1L, 1_700_000_000_000L, ObservedCondition.RAIN.name, null, null, null))
    dao.skipIds(1)
    advance(100)
    pickRain()
    dao.held = CompletableDeferred()
    press(GlassActionTags.Primary)
    advance(32)
    onScreen = false
    advance(100)
    // La scrittura finisce dopo il salvataggio dello stato del foglio.
    if (saved) {
      dao.held!!.complete(Unit)
      advance(100)
    }
    Class.forName("dev.pampa.fluidweather.feature.report.ReportScreenKt").getDeclaredField("sending").apply { isAccessible = true }.set(null, null)
    dao.held = null
    dao.hideRecent = false
    arrivedMeanwhile?.let { dao.rows.value += it }
    onScreen = true
    advance(1_500)
  }

  /** Un ripristino, nel frattempo, porta una pioggia vecchia con un numero nuovo: non e' quella appena mandata. */
  @Test fun aRestoredReportIsNotTakenForTheLostOne() {
    killedWhileSending(saved = false, arrivedMeanwhile = ObservationEntity(9L, 1_700_000_100_000L, ObservedCondition.RAIN.name, null, null, null))
    assertTrue(reads(R.string.report_failed) && reads(R.string.common_retry))
  }

  @Test fun aReportSavedJustBeforeTheProcessDiedIsConfirmed() {
    killedWhileSending(saved = true)
    assertTrue(reads(R.string.report_thanks))
    assertEquals(2, dao.rows.value.size)
    press(GlassActionTags.Primary)
    advance(1_500)
    assertEquals("il tasto principale adesso e' «Un'altra»", 2, dao.rows.value.size)
  }

  @Test fun aReportLostWithTheProcessSaysSo() {
    killedWhileSending(saved = false)
    assertTrue(reads(R.string.report_failed) && reads(R.string.common_retry))
    press(GlassActionTags.Primary)
    advance(3_000)
    assertEquals(2, dao.rows.value.size)
    assertTrue(reads(R.string.report_thanks))
  }

  /** Chiuso il foglio mentre parte e riaperto subito, e' un foglio nuovo: segue la segnalazione che sta ancora partendo. */
  private var session by mutableStateOf(1)
  private fun reopenedWhileSending(broken: Boolean) {
    scene(setContent = { sheet -> compose.setContent { androidx.compose.runtime.key(session) { sheet() } } })
    pickRain()
    dao.held = CompletableDeferred()
    press(GlassActionTags.Primary)
    advance(200)
    session = 2
    advance(1_500)
    compose.onNodeWithTag(GlassActionTags.Primary).assertIsNotEnabled()
    dao.broken = broken
    dao.held!!.complete(Unit)
    advance(1_500)
  }

  @Test fun reopeningTheSheetWhileSendingSaysItWasSaved() {
    reopenedWhileSending(broken = false)
    assertTrue(reads(R.string.report_thanks))
    assertEquals(1, dao.rows.value.size)
  }

  @Test fun reopeningTheSheetWhileSendingSaysItWasNotSaved() {
    reopenedWhileSending(broken = true)
    assertTrue(reads(R.string.report_failed) && reads(R.string.common_retry))
    // Detto una volta: chi chiude il foglio e lo riapre ricomincia da capo.
    session = 3
    advance(1_500)
    assertTrue(!reads(R.string.report_failed))
    dao.broken = false
    pickRain()
    press(GlassActionTags.Primary)
    advance(3_000)
    assertEquals(listOf(ObservedCondition.RAIN.name), dao.rows.value.map { it.condition })
  }

  /** Salvata a foglio chiuso, la dice l'elenco: chi lo riapre piu' tardi trova la domanda, non la conferma di allora. */
  @Test fun aReportSavedWhileTheSheetWasClosedDoesNotReopenIt() {
    var open by mutableStateOf(true)
    scene(setContent = { sheet -> compose.setContent { if (open) sheet() } })
    pickRain()
    press(GlassActionTags.Primary)
    open = false
    advance(3_000)
    assertEquals(1, dao.rows.value.size)
    open = true
    advance(1_500)
    assertTrue(!reads(R.string.report_thanks) && reads(R.string.report_question))
  }
}
