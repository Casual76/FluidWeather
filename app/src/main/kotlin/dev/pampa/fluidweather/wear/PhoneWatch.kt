package dev.pampa.fluidweather.wear

import androidx.compose.runtime.Composable
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.cycle.GpsCycle

/**
 * L'orologio visto dal resto dell'app. C'e' solo nelle build con `-Pfluidweather.orologio=true` (`src/orologio`): senza, `AppGraph.watch`
 * e' null e nell'APK non entrano ne' il codice che gli parla ne' le librerie di Google.
 */
internal interface PhoneWatch {
  fun install()

  /** La Home e' davanti; torna quando la ricerca del polso e' finita. */
  suspend fun foreground()
  fun rememberGps(cycle: GpsCycle)

  /** Sotto DataWipeGuard: solo quello che sta sul telefono. */
  suspend fun clear()

  /** Ad archivio sbloccato: ritira i dati dal polso. */
  fun afterWipe()

  @Composable fun SettingsRow()
}

/** Che cosa trova nell'Application chi si sveglia da solo: il servizio del polso e i suoi lavori. */
internal interface WatchRuntime {
  val graph: AppGraph
  suspend fun ensureStorageRecovered(): Boolean
}
