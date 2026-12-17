package dev.pampa.fluidweather.core.ui

import android.os.SystemClock
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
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
import kotlin.math.sqrt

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
 * Quanto aspettano i tasti dopo che il vetro si e' diviso o riunito. Restano sotto il dito, quindi il secondo di due tocchi
 * svelti cadrebbe su un'azione che prima non c'era: su «Segnala» annullerebbe la segnalazione appena partita.
 */
const val GlassSettleMillis = 400L

/** Da quando la riga ha i tasti che ha. La prima volta non e' un cambio: si preme subito. */
private class RowSettle {
  private var split: Boolean? = null
  private var changedAt = 0L

  fun onShown(nowSplit: Boolean) {
    if (split != null && split != nowSplit) changedAt = SystemClock.uptimeMillis()
    split = nowSplit
  }

  val settled get() = changedAt == 0L || SystemClock.uptimeMillis() - changedAt >= GlassSettleMillis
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
 * Dopo che il vetro si e' diviso o riunito i tocchi non contano per [GlassSettleMillis].
 */
@Composable
fun GlassActionRow(
  primary: GlassAction,
  secondary: GlassAction?,
  modifier: Modifier = Modifier,
  grip: FluidPressGrip = FluidPressGrip.HoldsFinger,
) {
  val ns = rememberFluidGlassNamespace()
  val settle = remember { RowSettle() }
  SideEffect { settle.onShown(secondary != null) }
  Layout(
    modifier = modifier,
    content = {
      ActionButton(
        primary, FluidGlassButtonStyle.Prominent, grip, settle,
        Modifier.layoutId(GlassActionTags.Primary).testTag(GlassActionTags.Primary).fluidGlassId(GlassActionTags.Primary, ns),
      )
      if (secondary != null) {
        ActionButton(
          secondary, FluidGlassButtonStyle.Glass, grip, settle,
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
 * occupata, non spenta, e un tocco non vibra come se fosse servito.
 */
@Composable
private fun ActionButton(
  action: GlassAction,
  style: FluidGlassButtonStyle,
  grip: FluidPressGrip,
  settle: RowSettle,
  modifier: Modifier,
) {
  FluidGlassButton(
    text = action.label,
    onClick = { if (!action.loading && settle.settled) action.onClick() },
    haptic = if (action.loading) null else FluidHapticEvent.Tap,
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
    modifier = if (action.loading) {
      Modifier.semantics { disabled(); progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.then(modifier)
    } else {
      modifier
    },
  )
}

/** Il margine ai lati della scritta in un tasto `Large`. Per tenerla su una riga l'engine scende fino alla curva. */
private val LabelSide = 24.dp

/** Quanto la curva di una capsula alta [height] entra all'altezza di una riga alta [line], piu' i 2 dp che l'engine lascia. */
private fun curveSide(height: Dp, line: Dp): Dp {
  val r = maxOf(height, line).value / 2
  return (r - sqrt(r * r - line.value * line.value / 4) + 2).dp
}

/**
 * Quanto sara' alta una [GlassActionRow] larga [width], prima di metterla in scena. E' una stima sul testo: serve a
 * scegliere l'impaginazione una volta per tutte, non a disporre i tasti.
 */
@Composable
fun glassActionRowHeight(primary: GlassAction, secondary: GlassAction?, width: Dp): Dp {
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val style = MaterialTheme.typography.bodyLarge
  return remember(primary.label, secondary?.label, width, density, style, measurer) {
    with(density) {
      fun wide(label: String) = measurer.measure(label, style).size.width.toDp() + LabelSide * 2
      fun tall(label: String, room: Dp): Dp {
        val line = measurer.measure(label, style).size
        val text = if (line.width.toDp() + curveSide(FluidGlassSize.Large.buttonHeight, line.height.toDp()) * 2 <= room) {
          line.height
        } else {
          measurer.measure(label, style, constraints = Constraints(maxWidth = (room - LabelSide * 2).roundToPx().coerceAtLeast(1))).size.height
        }
        return maxOf(FluidGlassSize.Large.buttonHeight, text.toDp())
      }
      val gap = FluidMetrics.GlassSpacing
      val side = secondary?.label
      when {
        side == null -> tall(primary.label, width)
        wide(side) + gap + wide(primary.label) > width -> tall(primary.label, width) + gap + tall(side, width)
        else -> maxOf(tall(side, wide(side)), tall(primary.label, width - gap - wide(side)))
      }
    }
  }
}

/**
 * Non si accorcia finche' la larghezza resta la stessa. Per la coda di una pagina che scorre, dove stanno i tasti: se si
 * accorciasse, a chi e' sceso fino in fondo lo scorrimento si riaggiusterebbe e i tasti salterebbero sotto il dito.
 */
@Composable
fun Modifier.neverShrinks(): Modifier {
  val held = remember { intArrayOf(-1, 0) }
  return layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    held[1] = if (held[0] == placeable.width) maxOf(held[1], placeable.height) else placeable.height
    held[0] = placeable.width
    layout(placeable.width, held[1].coerceAtMost(constraints.maxHeight)) { placeable.place(0, 0) }
  }
}
