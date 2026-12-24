package dev.pampa.fluidweather.feature.report

import android.graphics.Bitmap
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.ui.GlassActionTags
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.testing.RealGlass
import dev.pampa.fluidweather.testing.pixels
import dev.pampa.fluidweather.testing.shoot
import dev.pampa.fluidweather.testing.textContrasts
import dev.pampa.fluidweather.testing.unreadableTexts
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers

private const val TABLET = "it-rIT-w1280dp-h762dp-land-mdpi"
private const val PHONE = "it-rIT-w360dp-h800dp-xhdpi"

/** Com'e' fatto il foglio «Segnala» mentre passa l'onda, col suo shader vero, e quando la segnalazione e' partita. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = TABLET)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportSheetLookTest {
  @get:Rule(order = 0) val glass = RealGlass()
  @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

  private object Archive : ObservationDao {
    val rows = MutableStateFlow(emptyList<ObservationEntity>())
    override suspend fun insert(observation: ObservationEntity) = (rows.value.size + 1L).also { rows.value += observation.copy(id = it) }
    override fun changes() = rows.map<List<ObservationEntity>, Long?> { null }
    override suspend fun recent(limit: Int, untilMillis: Long) = rows.value.takeLast(limit).reversed()
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = rows.value
    override suspend fun delete(id: Long) { rows.value = rows.value.filterNot { it.id == id } }
    override suspend fun deleteAll() { rows.value = emptyList() }
    override suspend fun maxId() = rows.value.size.toLong()
    override suspend fun deleteByIds(ids: Collection<Long>) = Unit
  }

  @After fun stop() {
    Archive.rows.value = emptyList()
    ShadowBuild.reset()
  }

  private fun advance(ms: Long) = repeat((ms / 16).toInt()) {
    compose.mainClock.advanceTimeBy(16)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
  }

  private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)
  private val dp get() = compose.density.density

  /** Il foglio in cima, con «Nebbia» scelta. */
  private fun open(fontScale: Float = 1f, reduced: Boolean = false) {
    Archive.rows.value = listOf(ObservationEntity(1L, 1_788_330_000_000L, ObservedCondition.CLEAR.name, null, null, null))
    compose.mainClock.autoAdvance = false
    // Su Robolectric l'engine disegna l'onda di ripiego, senza shader: qui serve quella che si vede sul tablet.
    val root = compose.activity.window.decorView
    ReflectionHelpers.setField(ReflectionHelpers.getField(root, "mAttachInfo"), "mHardwareAccelerated", true)
    val context = RuntimeEnvironment.getApplication()
    compose.setContent {
      FluidTheme(settings = EngineSettings(themeMode = ThemeMode.DARK, reducedMotion = reduced), systemBars = false) {
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidCanvasBackdrop provides backdrop, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop).background(Color(0xFF181E2A)))
            ShadowBuild.setFingerprint("tablet")
            ReportSheet(open = true, deps = ReportDependencies(ObservationRepository(Archive), LocationProvider(context), kotlinx.coroutines.MainScope()), onDismiss = {})
          }
        }
      }
    }
    advance(1_500)
    ShadowBuild.reset()
    val size = compose.onRoot().fetchSemanticsNode().size
    repeat(3) {
      compose.onRoot().performTouchInput { down(Offset(size.width / 2f, size.height * 0.9f)) }
      repeat(12) { compose.onRoot().performTouchInput { moveBy(Offset(0f, -size.height * 0.05f)) }; advance(16) }
      compose.onRoot().performTouchInput { up() }
      advance(1_000)
    }
    compose.onNode(hasText(text(ObservedCondition.FOG.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
      .performSemanticsAction(SemanticsActions.OnClick)
    advance(500)
  }

  private fun send() = compose.onNodeWithTag(GlassActionTags.Primary).performSemanticsAction(SemanticsActions.OnClick)

  private fun tile(condition: ObservedCondition) =
    compose.onNode(hasText(text(condition.labelRes())) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).fetchSemanticsNode().boundsInRoot

  /** Il salto piu' netto fra due righe vicine nel margine a [x]: l'onda sfuma, una striscia no. */
  private fun Bitmap.sharpest(x: Int, from: Int, to: Int): Float =
    (from until to - 2).maxOf { y -> abs(Color(getPixel(x, y)).luminance() - Color(getPixel(x, y + 2)).luminance()) }

  /** KO 4, Tab S9: ogni casella che tocca il bordo si allungava in una striscia fino al bordo del foglio. */
  private fun theWaveLeavesTheMarginsClean(name: String) {
    open()
    val first = tile(ObservedCondition.CLEAR)
    val last = tile(ObservedCondition.FOG)
    val margin = (first.left - 10 * dp).toInt()
    val top = maxOf(first.top, 0f).toInt() + 1
    compose.activity.shoot("segnala/$name-0-prima")
    val still = compose.activity.pixels().sharpest(margin, top, last.bottom.toInt())
    assertTrue("a riposo il margine e' vuoto: $still", still < 0.01f)
    send()
    var worst = 0f
    for (step in 1..24) {
      advance(48)
      val image = compose.activity.pixels()
      val here = image.sharpest(margin, top, last.bottom.toInt())
      if (step % 3 == 0 || here > worst + 0.02f) compose.activity.shoot("segnala/$name-onda-%02d".format(step))
      worst = maxOf(worst, here)
      image.recycle()
    }
    println("$name: a riposo $still, con l'onda $worst")
    assertTrue("strisce nel margine: $worst", worst < 0.03f)
  }

  @Test fun `l'onda non lascia strisce accanto alle caselle, sul tablet`() = theWaveLeavesTheMarginsClean("tablet")
  @Test @Config(qualifiers = PHONE) fun `l'onda non lascia strisce accanto alle caselle, sul telefono`() = theWaveLeavesTheMarginsClean("telefono")

  /** Le righe vuote (di un colore solo fra [area].left e [area].right) sopra e sotto quello che sta in [area]. */
  private fun Bitmap.empty(area: Rect): Pair<Int, Int> {
    val rows = (area.top.toInt() until area.bottom.toInt()).map { y ->
      val line = (area.left.toInt() until area.right.toInt() step 2).map { Color(getPixel(it, y)).luminance() }
      line.max() - line.min() < 0.02f
    }
    return rows.takeWhile { it }.size to rows.takeLastWhile { it }.size
  }

  /**
   * Partita la segnalazione, la conferma sta in mezzo al posto delle caselle: nel foglio del tablet ne restava vuoto piu' di
   * meta'. Dove il foglio e' scorso conta solo quello che si vede.
   */
  private fun theConfirmationFillsTheRoom(name: String, fontScale: Float = 1f) {
    open(fontScale, reduced = true)
    val button = compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().boundsInRoot
    send()
    advance(3_000)
    glass.settle(compose, fresh = false)
    compose.activity.shoot("segnala/$name-dopo")
    assertEquals("il tasto non si muove", button.top, compose.onNodeWithTag(GlassActionTags.Primary).fetchSemanticsNode().boundsInRoot.top, 2 * dp)
    val header = compose.onNodeWithText(text(R.string.report_title)).fetchSemanticsNode().boundsInRoot
    val said = compose.onNodeWithText(text(R.string.report_done).uppercase(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val area = Rect(button.left, header.bottom + 14 * dp, button.right, button.top - 2 * dp)
    val (above, below) = compose.activity.pixels().empty(area)
    println("$name: posto ${area.height}, vuoto sopra $above, sotto $below")
    assertEquals("in mezzo, in orizzontale", area.center.x, said.center.x, 4 * dp)
    assertTrue("in mezzo, in verticale: $above e $below", abs(above - below) < 0.2f * area.height)
    assertTrue("il posto e' usato: $above su ${area.height}", above < 0.45f * area.height)
    assertEquals("", compose.unreadableTexts().joinToString("\n"))
    val poor = compose.textContrasts().filter { it.second < 4.5f }
    assertEquals("", poor.joinToString())
  }

  @Test fun `la conferma sta in mezzo al foglio, sul tablet`() = theConfirmationFillsTheRoom("tablet")
  @Test @Config(qualifiers = PHONE) fun `la conferma sta in mezzo al foglio, sul telefono`() = theConfirmationFillsTheRoom("telefono")
  @Test @Config(qualifiers = "it-rIT-w800dp-h1200dp-mdpi") fun `la conferma sta in mezzo al foglio, sul tablet in piedi`() = theConfirmationFillsTheRoom("tablet-in-piedi")
  @Test fun `la conferma sta in mezzo al foglio, col testo doppio`() = theConfirmationFillsTheRoom("tablet-200", 2f)
}
