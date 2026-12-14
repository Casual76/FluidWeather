package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Schedule
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.ui.GlassTile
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
  val canvas = LocalFluidCanvasBackdrop.current
  val foreground = if (canvas != null) Color.White else MaterialTheme.colorScheme.onSurface
  Column(Modifier.fillMaxWidth().testTag("home_routine_windows"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (readFailed) Text(stringResource(R.string.routines_read_error), color = MaterialTheme.colorScheme.error)
    if (!readFailed && assessments.isNotEmpty()) {
      Text(stringResource(R.string.routines_title), style = MaterialTheme.typography.titleMedium, color = foreground)
      (if (expanded) assessments else assessments.take(2)).forEach { assessment ->
        key(assessment.occurrence.routine.id) {
          GlassTile {
            HomeMomentContent(assessment, now, WeatherGlanceSummary.routineUsable(assessment, now))
          }
        }
      }
      if (assessments.size > 2) FluidButton(
        text = stringResource(if (expanded) R.string.routines_less else R.string.routines_more, assessments.size),
        style = FluidButtonStyle.Plain,
        grip = FluidPressGrip.YieldsToScroll,
        onClick = { expanded = !expanded },
      )
    }
    val emptyRoutines = !readFailed && assessments.isEmpty()
    val editLabel = stringResource(if (emptyRoutines) R.string.routines_add else R.string.routines_edit)
    val leadingIcon = if (emptyRoutines) FluidIcons.Add else FluidIcons.Schedule
    if (canvas != null) {
      CompositionLocalProvider(LocalFluidSurfaceSide provides true) {
        FluidGlassButton(
          text = editLabel,
          onClick = onOpenRoutines,
          backdrop = canvas,
          shape = RoutineActionShape,
          sizing = FluidButtonSizing.Flexible,
          grip = FluidPressGrip.YieldsToScroll,
          leading = { FluidIcon(leadingIcon, contentDescription = null, size = 18.dp) },
          modifier = Modifier.testTag("home_routines_action"),
        )
      }
    } else {
      FluidButton(
        text = editLabel,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        leading = { FluidIcon(leadingIcon, contentDescription = null, size = 18.dp) },
        onClick = onOpenRoutines,
        modifier = Modifier.testTag("home_routines_action"),
      )
    }
  }
}
