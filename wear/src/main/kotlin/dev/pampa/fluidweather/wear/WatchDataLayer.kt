package dev.pampa.fluidweather.wear

import android.net.Uri
import android.util.LruCache
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataItemBuffer
import dev.antigravity.fluidengine.wear.sync.FluidWearDataLayer
import dev.antigravity.fluidengine.wear.sync.FluidWearOutbox
import dev.antigravity.fluidengine.wear.sync.FluidWearPaths
import dev.antigravity.fluidengine.wear.sync.FluidWearRouted
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** R38, fino a FW-24. Tutte le operazioni su più nodi hanno host esplicito e percorso letterale. */
internal class WatchDataLayer(
  private val sync: FluidWearSync,
  private val read: (Uri, Int) -> Task<DataItemBuffer>,
  private val delete: (Uri, Int) -> Task<Int>,
) {
  // Condivisa da WatchBridge e resume() per la vita del processo. Un timeout resta ritentabile.
  private val cleaned = LruCache<String, Boolean>(FluidWearOutbox.MaxDeliveries)

  private fun allNodes(path: String): Uri = Uri.Builder().scheme("wear").authority("*").path(path).build()

  /** Anche un risultato tardivo viene chiuso, indipendentemente dalla vita dell'attività. */
  fun pull(store: WeatherStore) {
    val token = store.beginRead()
    try {
      read(allNodes(WatchProtocol.PATH), DataClient.FILTER_LITERAL)
        .addOnCompleteListener(Dispatchers.IO.asExecutor()) { task ->
          if (!task.isSuccessful) return@addOnCompleteListener
          val buffer = task.result
          try {
            store.reconcile(token, buffer.takeIf { it.status.isSuccess })
          } finally {
            buffer.release()
          }
        }
    } catch (_: RuntimeException) {
      // Play services assente o non ancora pronto. Non equivale a un ritiro.
    }
  }

  /** Il buffer è valido solo nel callback. Il ponte controlla che id e tipo coincidano con il percorso. */
  suspend fun receive(events: Iterable<DataEvent>) {
    val closed = events.mapNotNull { event ->
      if (event.type != DataEvent.TYPE_CHANGED) return@mapNotNull null
      val item = event.dataItem
      val path = item.uri.path ?: return@mapNotNull null
      if (!path.startsWith(FluidWearPaths.ReceiptPrefix)) return@mapNotNull null
      if (!FluidWearPaths.isSafeSegment(path.removePrefix(FluidWearPaths.ReceiptPrefix))) return@mapNotNull null
      val bytes = FluidWearDataLayer.bytesOf(item) ?: return@mapNotNull null
      (sync.route(path, bytes) as? FluidWearRouted.DeliverySettled)?.delivery?.event?.id
    }
    for (id in closed) {
      // Una ricevuta tardiva può arrivare dopo la pulizia per scadenza locale.
      cleaned.remove(id)
      forget(id)
    }
  }

  /** Sia per le ricevute sia per la scadenza locale. Nessuna cancellazione per prefisso. */
  suspend fun forget(id: String) {
    require(FluidWearPaths.isSafeSegment(id))
    if (cleaned[id] == true) return
    withContext(Dispatchers.IO) {
      try {
        val event = delete(allNodes(FluidWearPaths.event(id)), DataClient.FILTER_LITERAL)
        val receipt = delete(allNodes(FluidWearPaths.receipt(id)), DataClient.FILTER_LITERAL)
        Tasks.await(Tasks.whenAll(event, receipt), 5, TimeUnit.SECONDS)
        cleaned.put(id, true)
      } catch (_: Exception) {
        // Un Task annullato da Play services non annulla il servizio. La coda è già aggiornata.
        currentCoroutineContext().ensureActive()
      }
    }
  }
}
