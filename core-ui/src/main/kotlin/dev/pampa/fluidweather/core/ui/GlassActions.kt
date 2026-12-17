package dev.pampa.fluidweather.core.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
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
 * Le azioni di una pagina che cambiano con lo stato (scelta di Alessio, 2026-12-17): il tasto principale e' sempre lo
 * stesso vetro, che cambia scritta e larghezza, e quello accanto **nasce da lui** e ci rientra. Le animazioni le fa il
 * piano flottante dell'engine: qui si scrive solo lo stato.
 *
 * Va dentro un `FluidGlassContainer` la cui origine non si sposta quando cambia il numero dei tasti: largo quanto il
 * posto se la riga cresce verso il basso, grande quanto la pagina se sta ancorata in fondo.
 *
 * Se le due scritte intere non stanno sulla stessa riga (testo grande, schermo stretto) i tasti vanno uno sotto l'altro.
 */
@Composable
fun GlassActionRow(
  primary: GlassAction,
  secondary: GlassAction?,
  modifier: Modifier = Modifier,
  grip: FluidPressGrip = FluidPressGrip.HoldsFinger,
) {
  val ns = rememberFluidGlassNamespace()
  Layout(
    modifier = modifier,
    content = {
      ActionButton(
        primary, FluidGlassButtonStyle.Prominent, grip,
        Modifier.layoutId(GlassActionTags.Primary).testTag(GlassActionTags.Primary).fluidGlassId(GlassActionTags.Primary, ns),
      )
      if (secondary != null) {
        ActionButton(
          secondary, FluidGlassButtonStyle.Glass, grip,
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
 * (FW-27), e una capsula d'accento piena sembrerebbe accesa. Quando si accende, la tinta arriva col morph. Mentre lavora
 * resta invece se stessa, con la rotella: e' occupata, non spenta.
 */
@Composable
private fun ActionButton(action: GlassAction, style: FluidGlassButtonStyle, grip: FluidPressGrip, modifier: Modifier) {
  FluidGlassButton(
    text = action.label,
    onClick = { if (!action.loading) action.onClick() },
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
