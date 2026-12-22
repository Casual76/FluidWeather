package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import dev.antigravity.fluidengine.ui.fluid.icons.Schedule
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.strings.*
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.delay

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
  Column(Modifier.fillMaxWidth().testTag("home_routine_windows"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (readFailed) GlassTile { Text(stringResource(R.string.routines_read_error), color = MaterialTheme.colorScheme.error) }
    if (!readFailed && assessments.isNotEmpty()) {
      SkyHeading(stringResource(R.string.routines_title))
      (if (expanded) assessments else assessments.take(2)).forEach { assessment ->
        key(assessment.occurrence.routine.id) {
          GlassTile {
            HomeMomentContent(assessment, now, WeatherGlanceSummary.routineUsable(assessment, now))
          }
        }
      }
      if (assessments.size > 2) RoutineAction(
        text = stringResource(if (expanded) R.string.routines_less else R.string.routines_more, assessments.size),
        onClick = { expanded = !expanded },
      )
    }
    val emptyRoutines = !readFailed && assessments.isEmpty()
    RoutineAction(
      text = stringResource(if (emptyRoutines) R.string.routines_add else R.string.routines_edit),
      icon = if (emptyRoutines) FluidIcons.Add else FluidIcons.Schedule,
      onClick = onOpenRoutines,
      modifier = Modifier.testTag("home_routines_action"),
    )
  }
}

/** Un tasto sotto i momenti: lo stesso vetro scuro delle etichette della testata, che si legge su ogni cielo. */
@Composable
private fun RoutineAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null) {
  GlassTile(modifier, onClick = onClick, tint = DarkSkyTint) {
    Row(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.align(Alignment.CenterHorizontally),
    ) {
      if (icon != null) FluidIcon(icon, contentDescription = null, size = 18.dp)
      Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
    }
  }
}
