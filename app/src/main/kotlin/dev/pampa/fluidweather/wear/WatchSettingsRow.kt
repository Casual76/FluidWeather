package dev.pampa.fluidweather.wear

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.strings.R

@Composable
internal fun WatchSettingsRow(watch: WatchPhone) {
  val context = LocalContext.current
  val owner = LocalLifecycleOwner.current
  var status by remember(owner, watch) { mutableStateOf(WatchStatus.NONE) }
  LaunchedEffect(owner, watch) {
    owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      watch.detect()
      try {
        watch.status.collect { status = it }
      } finally {
        status = WatchStatus.NONE
      }
    }
  }
  val subtitle = watchSubtitle(status) ?: return
  FluidListDivider()
  FluidListRow(
    title = stringResource(R.string.settings_watch_title),
    subtitle = stringResource(subtitle),
  )
  if (WATCH_STORE_ENABLED) {
    FluidListDivider()
    FluidListRow(
      title = stringResource(R.string.settings_watch_store),
      subtitle = "Pampa Store",
      onClick = { openWatchStore { context.startActivity(it) } },
    )
  }
}

internal fun watchSubtitle(status: WatchStatus): Int? = when (status) {
  WatchStatus.NONE -> null
  WatchStatus.MISSING -> R.string.settings_watch_missing
  WatchStatus.INSTALLED -> R.string.settings_watch_installed
}
