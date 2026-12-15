package dev.pampa.fluidweather.wear

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import dev.pampa.fluidweather.BuildConfig

/** Attivare solo dopo la release di passaggio coordinata del Pampa Store. */
internal const val WATCH_STORE_ENABLED = false

internal fun openWatchStore(
  appId: String = BuildConfig.APPLICATION_ID,
  debug: Boolean = BuildConfig.DEBUG,
  launch: (Intent) -> Unit,
) {
  try {
    launch(Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://watch/$appId"))
      .setPackage(if (debug) "com.pampa.store.debug" else "com.pampa.store"))
  } catch (_: ActivityNotFoundException) {
    try {
      launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Casual76/Pampa-store/releases/latest")))
    } catch (_: ActivityNotFoundException) {
      // Un telefono senza browser non ha altre destinazioni.
    }
  }
}
