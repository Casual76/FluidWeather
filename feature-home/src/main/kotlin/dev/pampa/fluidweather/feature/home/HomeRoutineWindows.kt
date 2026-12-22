package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.strings.*
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.delay

/** Forma a raggio continuo per il tasto momenti: non taglia il testo su due righe al 200% di fontScale. */
private val RoutineActionShape = ContinuousCornerShape(FluidRadius.Card)

/** A separate non-draggable grid item after the principal rain answer. */
@Composable
fun HomeRoutineWindows(assessments: List<RoutineWindowAssessment>, readFailed: Boolean = false, onOpenRoutines: () -> Unit) {
  var expanded by rememberSaveable { mutableStateOf(false) }
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) { now = System.currentTimeMillis(); delay(1_000) }
    }
  }
  if (!readFailed && assessments.isEmpty()) {
    // Da solo sul cielo: lo stesso vetro scuro delle etichette della testata, che si legge anche sopra il bianco.
    GlassTile(Modifier.testTag("home_routines_action"), onClick = onOpenRoutines, tint = DarkSkyTint) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.align(Alignment.CenterHorizontally),
      ) {
        FluidIcon(FluidIcons.Add, contentDescription = null, size = 18.dp)
        Text(stringResource(R.string.routines_add), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
      }
    }
    return
  }
  GlassTile(Modifier.testTag("home_routine_windows")) {
    TileTitle(stringResource(R.string.routines_title), FluidIcons.Star, WeatherColors.SunSoft, opens = false)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      if (readFailed) {
        Text(stringResource(R.string.routines_read_error), color = MaterialTheme.colorScheme.error)
      } else {
        (if (expanded) assessments else assessments.take(2)).forEachIndexed { index, assessment ->
          key(assessment.occurrence.routine.id) {
            if (index > 0) FluidHairline()
            HomeMomentContent(assessment, now, WeatherGlanceSummary.routineUsable(assessment, now))
          }
        }
      }
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        RoutineAction(
          text = stringResource(R.string.routines_edit), icon = FluidIcons.Edit, onClick = onOpenRoutines,
          modifier = Modifier.testTag("home_routines_action"),
        )
        // Accanto al vetro, il tasto piano del riquadro della pioggia: bianco, perche' sta su una tessera.
        if (!readFailed && assessments.size > 2) MaterialTheme(MaterialTheme.colorScheme.copy(primary = MaterialTheme.colorScheme.onSurface)) {
          FluidButton(
            text = stringResource(if (expanded) R.string.routines_less else R.string.routines_more, assessments.size),
            style = FluidButtonStyle.Plain,
            grip = FluidPressGrip.YieldsToScroll,
            onClick = { expanded = !expanded },
            modifier = Modifier.heightIn(min = 48.dp),
          )
        }
      }
    }
  }
}

/** Il tasto dei momenti dentro la loro tessera, di vetro. */
@Composable
private fun RoutineAction(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val leading = @Composable { FluidIcon(icon, contentDescription = null, size = 18.dp) }
  val canvas = LocalFluidCanvasBackdrop.current
  if (canvas != null) {
    CompositionLocalProvider(LocalFluidSurfaceSide provides true) {
      FluidGlassButton(
        text = text,
        onClick = onClick,
        backdrop = canvas,
        shape = RoutineActionShape,
        size = FluidGlassSize.Compact,
        sizing = FluidButtonSizing.Fitted,
        grip = FluidPressGrip.YieldsToScroll,
        leading = leading,
        modifier = modifier,
      )
    }
  } else {
    FluidButton(
      text = text,
      style = FluidButtonStyle.Tinted,
      fillWidth = false,
      grip = FluidPressGrip.YieldsToScroll,
      leading = leading,
      onClick = onClick,
      modifier = modifier,
    )
  }
}
