package dev.pampa.fluidweather.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.strings.R

@Composable
internal fun WatchSettingsRow(watch: WatchPhone) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(owner, watch) {
    owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { watch.detect() }
  }
  val status by watch.status.collectAsStateWithLifecycle()
  FluidListRow(
    title = stringResource(R.string.settings_watch_title),
    subtitle = stringResource(when (status) {
      WatchStatus.NONE -> R.string.settings_watch_none
      WatchStatus.MISSING -> R.string.settings_watch_missing
      WatchStatus.INSTALLED -> R.string.settings_watch_installed
    }),
  )
  if (WATCH_STORE_ENABLED && status != WatchStatus.NONE) {
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.settings_watch_store),
      subtitle = "Pampa Store",
      onClick = { openWatchStore { context.startActivity(it) } },
    )
  }
}
