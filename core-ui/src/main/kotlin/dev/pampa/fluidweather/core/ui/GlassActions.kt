package dev.pampa.fluidweather.core.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSizing
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.fluidGlassId
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.LocalFluidHaptics
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlinx.coroutines.delay

/** Un'azione di [GlassActionRow]. Mentre [loading] e' vero il tasto mostra la rotella e non si preme. */
@Immutable
class GlassAction(
  val label: String,
  val enabled: Boolean = true,
  val loading: Boolean = false,
  val onClick: () -> Unit,
)

object GlassActionTags {
  const val Primary = "glass_action_primary"
  const val Secondary = "glass_action_secondary"
}

/**
 * L'altezza con cui si chiede a un tasto quanto e' largo su una riga. Senza limite (`Constraints.Infinity`) il margine
 * della capsula dell'engine R38 si calcola su un contenuto alto 32.767 px e la larghezza esce enorme: i tasti finirebbero
 * sempre uno sotto l'altro. Basta un'altezza non piu' alta di una riga di testo, che per la larghezza non conta.
 */
private const val SingleLine = 1

/**
 * Quanto aspettano i tasti dopo che sono cambiati. Restano sotto il dito, quindi il secondo di due tocchi svelti cadrebbe su
 * un'azione che prima non c'era: su «Segnala» annullerebbe la segnalazione appena partita.
 */
const val GlassSettleMillis = 400L

/**
 * TalkBack (l'esplorazione al tocco) acceso, seguito mentre cambia. Con lui un dito non cade su un tasto appena cambiato:
 * ogni attivazione e' un doppio tocco sull'elemento appena letto, quindi la pausa dopo un cambio non serve.
 */
@Composable
fun rememberTouchExploration(): Boolean {
  val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
  var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
  DisposableEffect(manager) {
    val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
    manager?.addTouchExplorationStateChangeListener(listener)
    on = manager?.isTouchExplorationEnabled == true
    onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
  }
  return on
}

/**
 * Quali tasti della riga si premono gia'. Aspetta chi e' appena arrivato o vuol dire un'altra cosa, e il principale
 * quando quello accanto se ne va, perche' si allarga sotto il dito che lo cercava. Se accanto ne nasce un altro il
 * principale resta dov'e' e si preme subito. La prima volta non e' un cambio.
 */
private class RowSettle {
  private var shown: Triple<Any?, Boolean, String>? = null
  var main by mutableStateOf(true)
    private set
  var side by mutableStateOf(true)
    private set
  var changes by mutableIntStateOf(0)
    private set

  fun onShown(moment: Any?, split: Boolean, label: String) {
    val was = shown
    shown = Triple(moment, split, label)
    if (was == null || (was.first == moment && was.second == split)) return
    if (was.first != moment || was.third != label || was.second) main = false
    side = false
    changes++
  }

  /** Solo la pausa dell'ultimo cambio sblocca: quella di uno prima finirebbe troppo presto. */
  fun settle(change: Int) {
    if (change != changes) return
    main = true
    side = true
  }
}

/**
 * Le azioni di una pagina che cambiano con lo stato (scelta di Alessio, 2026-12-17): il tasto principale e' sempre lo
 * stesso vetro, che cambia scritta e larghezza, e quello accanto **nasce da lui** e ci rientra. Le animazioni le fa il
 * piano flottante dell'engine: qui si scrive solo lo stato.
 *
 * Va dentro un `FluidGlassContainer` la cui origine non si sposta quando cambia il numero dei tasti: largo quanto il
 * posto se la riga cresce verso il basso, grande quanto la pagina se sta ancorata in fondo.
 *
 * Se le due scritte intere non stanno sulla stessa riga (testo grande, schermo stretto) i tasti vanno uno sotto l'altro.
 * Dopo che il vetro si e' diviso o riunito i tasti cambiati non contano i tocchi per [GlassSettleMillis]. [moment] dice che
 * sono cambiati anche quando restano quanti erano: un altro valore vuol dire un'altra domanda (la pagina del primo avvio).
 * [ready] falso ferma entrambi i tasti, per il dito e per TalkBack, senza vibrare: per esempio mentre la pagina scorre.
 * Va letto da uno stato, cosi' la riga si ricompone quando cambia. [tint] e' la tinta del tasto principale; di serie l'accento.
 */
@Composable
fun GlassActionRow(
  primary: GlassAction,
  secondary: GlassAction?,
  modifier: Modifier = Modifier,
  grip: FluidPressGrip = FluidPressGrip.HoldsFinger,
  moment: Any? = null,
  ready: () -> Boolean = { true },
  tint: Color = Color.Unspecified,
) {
  val ns = rememberFluidGlassNamespace()
  val settle = remember { RowSettle() }
  SideEffect { settle.onShown(moment, secondary != null, primary.label) }
  LaunchedEffect(settle.changes) {
    val change = settle.changes
    delay(GlassSettleMillis)
    settle.settle(change)
  }
  Layout(
    modifier = modifier,
    content = {
      ActionButton(
        primary, FluidGlassButtonStyle.Prominent(tint), grip, { settle.main && ready() }, ready,
        Modifier.layoutId(GlassActionTags.Primary).testTag(GlassActionTags.Primary).fluidGlassId(GlassActionTags.Primary, ns),
      )
      if (secondary != null) {
        ActionButton(
          secondary, FluidGlassButtonStyle.Glass, grip, { settle.side && ready() }, ready,
          Modifier.layoutId(GlassActionTags.Secondary).testTag(GlassActionTags.Secondary)
            .fluidGlassId(GlassActionTags.Secondary, ns),
        )
      }
    },
  ) { measurables, constraints ->
    val gap = FluidMetrics.GlassSpacing.roundToPx()
    val width = constraints.maxWidth
    val main = measurables.first { it.layoutId == GlassActionTags.Primary }
    val side = measurables.firstOrNull { it.layoutId == GlassActionTags.Secondary }
    val sideWidth = side?.maxIntrinsicWidth(SingleLine) ?: 0
    val stacked = side != null && sideWidth + gap + main.maxIntrinsicWidth(SingleLine) > width
    val full = Constraints.fixedWidth(width)
    val sidePlaced = side?.measure(if (stacked) full else Constraints.fixedWidth(sideWidth))
    val mainPlaced = main.measure(
      if (sidePlaced == null || stacked) full else Constraints.fixedWidth(width - sideWidth - gap),
    )
    val height = when {
      sidePlaced == null -> mainPlaced.height
      stacked -> mainPlaced.height + gap + sidePlaced.height
      else -> maxOf(mainPlaced.height, sidePlaced.height)
    }
    layout(width, height) {
      if (stacked) {
        mainPlaced.placeRelative(0, 0)
        sidePlaced?.placeRelative(0, mainPlaced.height + gap)
      } else {
        sidePlaced?.placeRelative(0, (height - sidePlaced.height) / 2)
        mainPlaced.placeRelative(width - mainPlaced.width, (height - mainPlaced.height) / 2)
      }
    }
  }
}

/**
 * Un'azione spenta e' vetro chiaro e non tinto: dentro un contenitore l'engine R38 sbiadisce la scritta ma non il vetro
 * (FW-27), e una capsula d'accento piena sembrerebbe accesa. Mentre lavora resta invece se stessa, con la rotella: e'
 * occupata, non spenta. Un tocco che non conta non vibra come se fosse servito.
 */
@Composable
private fun ActionButton(
  action: GlassAction,
  style: FluidGlassButtonStyle,
  grip: FluidPressGrip,
  settled: () -> Boolean,
  ready: () -> Boolean,
  modifier: Modifier,
) {
  val haptics = LocalFluidHaptics.current
  FluidGlassButton(
    text = action.label,
    onClick = { if (!action.loading && settled()) action.onClick() },
    haptic = if (!action.loading && settled()) FluidHapticEvent.Tap else null,
    enabled = action.enabled,
    size = FluidGlassSize.Large,
    sizing = FluidButtonSizing.Flexible,
    grip = grip,
    style = if (action.enabled) style else FluidGlassButtonStyle.Glass,
    leading = if (action.loading) {
      { FluidSpinner(size = 18.dp, color = LocalContentColor.current) }
    } else {
      null
    },
    modifier = when {
      action.loading -> Modifier.semantics { disabled(); progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.then(modifier)
      // TalkBack preme il tasto che ha appena detto, non quello che e' arrivato sotto un dito: il suo doppio tocco conta anche
      // nella pausa, ma non quando la riga non e' pronta. Fuori, sopra al tocco dell'engine, prende il posto della sua azione,
      // e suona il suo stesso click.
      action.enabled -> Modifier.semantics {
        onClick {
          if (!ready()) return@onClick false
          haptics.play(FluidHapticEvent.PressClick)
          action.onClick()
          true
        }
      }.then(modifier)
      else -> modifier
    },
  )
}

/** Il margine ai lati della scritta in un tasto `Large`. Per tenerla su una riga l'engine scende fino alla curva. */
private val LabelSide = 24.dp

/** La rotella di un tasto `Large` che lavora, e lo spazio prima della scritta. Si arrotondano al pixel uno alla volta. */
private val Spinner = 22.dp
private val SpinnerGap = 8.dp

/** Quanto la curva di una capsula alta [height] entra dai lati, all'altezza di un contenuto alto [content]. */
private fun curveSide(height: Float, content: Float): Float {
  val r = height / 2
  val d = (content / 2).coerceIn(0f, r)
  return r - sqrt(r * r - d * d)
}

/**
 * Quanto sara' alta una [GlassActionRow] larga [width], prima di metterla in scena: serve a scegliere l'impaginazione una
 * volta per tutte, non a disporre i tasti. La misura vera dell'engine (`fluidCapsuleLabelPadding`) non e' pubblica, quindi
 * qui si rifanno i suoi conti: se cambiano, `theEstimatedHeightIsTheRealOne` se ne accorge.
 */
@Composable
fun glassActionRowHeight(primary: GlassAction, secondary: GlassAction?, width: Dp): Dp {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
  return remember(primary.label, primary.loading, secondary?.label, secondary?.loading, width, density, style, measurer) {
    with(density) {
      // L'engine arrotonda l'altezza minima prima di contare la curva.
      val button = FluidGlassSize.Large.buttonHeight.roundToPx().toFloat()
      val clearance = 2.dp.toPx()
      fun spinner(action: GlassAction) = if (action.loading) Spinner.roundToPx() + SpinnerGap.roundToPx() else 0
      fun wide(action: GlassAction) = measurer.measure(action.label, style).size.width + spinner(action) + LabelSide.roundToPx() * 2
      fun tall(action: GlassAction, room: Int): Float {
        // L'interlinea dello stile, non quella disegnata: col testo grande di Android la riga disegnata e' piu' alta.
        val single = maxOf(style.lineHeight.toDp(), if (action.loading) Spinner else 0.dp)
        val line = single.toPx()
        val least = ceil(curveSide(maxOf(button, line), line) + clearance).toInt()
        // Dalla R39 (P-84) una scritta a capo tiene sopra e sotto il margine che la taglia lascia a una riga col testo di serie.
        val margin = ((FluidGlassSize.Large.buttonHeight.toPx() - single.toSp().value.dp.toPx()) / 2).toInt().coerceAtLeast(0)
        val one = measurer.measure(action.label, style).size
        if (one.width + spinner(action) <= room - least * 2) return maxOf(button, one.height.toFloat())
        fun wrapped(side: Int) = measurer.measure(
          action.label, style, constraints = Constraints(maxWidth = (room - side * 2 - spinner(action)).coerceAtLeast(1)),
        ).size.height
        var side = maxOf(LabelSide.roundToPx(), least)
        var text = wrapped(side)
        // Piu' righe fanno una capsula piu' tonda, che chiede piu' margine: l'engine rifa' il conto due volte.
        repeat(2) {
          val need = ceil(curveSide(maxOf(button, text + margin * 2f), (text - line * 0.4f).coerceAtLeast(0f)) + clearance).toInt()
          if (need > side) {
            side = need
            text = wrapped(side)
          }
        }
        return maxOf(button, text + margin * 2f)
      }
      val room = width.roundToPx()
      val gap = FluidMetrics.GlassSpacing.roundToPx()
      when {
        secondary == null -> tall(primary, room)
        wide(secondary) + gap + wide(primary) > room -> tall(primary, room) + gap + tall(secondary, room)
        else -> maxOf(tall(secondary, wide(secondary)), tall(primary, room - gap - wide(secondary)))
      }.toDp()
    }
  }
}

/**
 * Si accorcia solo dove non si vede. Per la coda di una pagina che scorre, dove stanno i tasti: se si accorciasse sotto gli
 * occhi, a chi e' sceso fino in fondo lo scorrimento si riaggiusterebbe e i tasti salterebbero sotto il dito. Il posto in
 * piu' se ne va man mano che, risalendo, esce dalla vista; se cambia la larghezza, subito. Quanto se ne vede si conta nelle
 * misure della coda, non in quelle dello schermo: un foglio che si stringe col gesto «indietro» non la fa sembrare piu' corta.
 */
fun Modifier.shrinksOutOfSight(): Modifier = this then ShrinksOutOfSight

private object ShrinksOutOfSight : ModifierNodeElement<ShrinksOutOfSightNode>() {
  override fun create() = ShrinksOutOfSightNode()
  override fun update(node: ShrinksOutOfSightNode) = Unit
  override fun hashCode() = System.identityHashCode(this)
  override fun equals(other: Any?) = other === this
}

private class ShrinksOutOfSightNode : Modifier.Node(), LayoutModifierNode, GlobalPositionAwareModifierNode {
  private var width = -1
  private var natural = 0
  private var held = 0

  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    natural = placeable.height
    held = if (width == placeable.width) maxOf(held, natural) else natural
    width = placeable.width
    return layout(width, held.coerceAtMost(constraints.maxHeight)) { placeable.place(0, 0) }
  }

  // Una pagina del pager riusata per un'altra non si porta dietro il posto della prima.
  override fun onReset() {
    width = -1
    natural = 0
    held = 0
  }

  override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
    if (held == natural) return
    // Tagliato da chi scorre, non dalla finestra: un foglio a mezza altezza continua sotto il bordo.
    val root = coordinates.findRootCoordinates()
    val shown = root.localBoundingBoxOf(coordinates)
    val seen = if (shown.isEmpty) 0 else ceil(coordinates.localPositionOf(root, shown.bottomLeft).y).toInt()
    val keep = maxOf(natural, seen)
    if (keep < held) {
      held = keep
      invalidateMeasurement()
    }
  }
}
