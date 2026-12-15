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
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun WatchSettingsRow(watch: WatchPhone) {
  val context = LocalContext.current
  val status = rememberWatchStatus(watch.status) { watch.detect() }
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

@Composable
internal fun rememberWatchStatus(source: StateFlow<WatchStatus>, detect: suspend () -> Unit): WatchStatus {
  val owner = LocalLifecycleOwner.current
  val status by source.collectAsStateWithLifecycle()
  // Navigation lascia la pagina in STARTED durante la transizione. Si aggiorna
  // la rilevazione al rientro mantenendo visibile l'ultimo esito confermato.
  LaunchedEffect(owner, source) {
    owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { detect() }
  }
  return status
}

internal fun watchSubtitle(status: WatchStatus, storeEnabled: Boolean = WATCH_STORE_ENABLED): Int? = when (status) {
  WatchStatus.NONE -> null
  WatchStatus.MISSING -> if (storeEnabled) R.string.settings_watch_missing else null
  WatchStatus.INSTALLED -> R.string.settings_watch_installed
}
