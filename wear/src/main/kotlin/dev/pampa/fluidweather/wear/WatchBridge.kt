package dev.pampa.fluidweather.wear

import android.util.LruCache
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import dev.antigravity.fluidengine.wear.sync.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class WatchBridge : FluidWearListenerService() {
  override val role = FluidWearRole.Watch
  override fun sync() = (application as WatchApplication).store.sync

  override fun onDataChanged(dataEvents: DataEventBuffer) {
    // Il dispatch automatico chiama forget senza limite di tempo né conferma di pulizia.
    val cleanup = (application as WatchApplication).cleanup
    runBlocking { cleanup.receive(dataLayer(), dataEvents) }
  }
}

internal class ReceiptCleanup {
  private val cleaned = LruCache<String, Boolean>(FluidWearOutbox.MaxDeliveries)

  suspend fun receive(bridge: FluidWearDataLayer, events: Iterable<DataEvent>) {
    val receipts = events.filter {
      val path = it.dataItem.uri.path ?: return@filter false
      path.startsWith(FluidWearPaths.ReceiptPrefix) &&
        FluidWearPaths.isSafeSegment(path.removePrefix(FluidWearPaths.ReceiptPrefix))
    }
    for (result in bridge.handle(receipts)) {
      if (result !is FluidWearRouted.DeliverySettled) continue
      val id = result.delivery.event.id
      // Una ricevuta tardiva può arrivare dopo la pulizia per scadenza locale.
      cleaned.remove(id)
      forget(bridge, id)
    }
  }

  suspend fun forget(bridge: FluidWearDataLayer, id: String) {
    require(FluidWearPaths.isSafeSegment(id))
    if (cleaned[id] == true) return
    try {
      withTimeout(5_000) { bridge.forget(id) }
      cleaned.put(id, true)
    } catch (_: Exception) {
      // Un errore a metà lascia la coppia ritentabile alla riapertura.
      currentCoroutineContext().ensureActive()
    }
  }
}
