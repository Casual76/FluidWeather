package dev.pampa.fluidweather.wear

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import dev.antigravity.fluidengine.wear.sync.FluidWearDataLayer
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** R39 (FW-19): solo l'adattatore passa a FluidWearStatus("meteo-dati", …, payload = payload). */
internal interface WatchPayloadTransport {
  suspend fun status(): WatchStatus
  suspend fun reachable(): Boolean
  suspend fun publish(payload: String)
  suspend fun withdraw()
}

internal enum class WatchStatus { NONE, MISSING, INSTALLED }

internal fun watchStatus(connected: Set<String>, capable: Set<String>): WatchStatus = when {
  connected.isEmpty() -> WatchStatus.NONE
  connected.any { it in capable } -> WatchStatus.INSTALLED
  else -> WatchStatus.MISSING
}

internal class DataLayerWatchTransport(private val context: Context) : WatchPayloadTransport {
  // Nessun client alla costruzione del grafo. L'elenco dei nodi serve solo nelle Impostazioni.
  private suspend fun capable() = Wearable.getCapabilityClient(context)
    .getCapability(WatchProtocol.CAPABILITY, CapabilityClient.FILTER_REACHABLE).waitForResult()
    .nodes.mapTo(mutableSetOf()) { it.id }

  override suspend fun status(): WatchStatus {
    val nodes = Wearable.getNodeClient(context).connectedNodes.waitForResult().mapTo(mutableSetOf()) { it.id }
    return if (nodes.isEmpty()) WatchStatus.NONE else watchStatus(nodes, capable())
  }

  override suspend fun reachable() = capable().isNotEmpty()

  override suspend fun publish(payload: String) {
    Wearable.getDataClient(context).putDataItem(request(payload)).waitForResult()
  }

  override suspend fun withdraw() {
    Wearable.getDataClient(context).deleteDataItems(withdrawUri()).waitForResult()
  }

  private suspend fun <T> Task<T>.waitForResult(): T = withContext(Dispatchers.IO) {
    Tasks.await(this@waitForResult, 10, TimeUnit.SECONDS)
  }

  companion object {
    fun request(payload: String): PutDataRequest = PutDataMapRequest.create(WatchProtocol.PATH).apply {
      dataMap.putString(WatchProtocol.FIELD, payload)
    }.asPutDataRequest().setUrgent()

    fun withdrawUri() = FluidWearDataLayer.wildcard(WatchProtocol.PATH)
  }
}
