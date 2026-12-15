package dev.pampa.fluidweather.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.PutDataRequest
import com.google.android.gms.wearable.Wearable
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

/** La variante Light controlla soltanto la disponibilità, senza richiedere interventi all'utente. */
internal fun playServicesAvailable(context: Context): Boolean = try {
  GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
} catch (_: RuntimeException) {
  false
}

internal class DataLayerWatchTransport(
  private val context: Context,
  private val dataClient: () -> DataClient = { Wearable.getDataClient(context) },
  private val available: () -> Boolean = { playServicesAvailable(context) },
) : WatchPayloadTransport {
  private suspend fun capable() = Wearable.getCapabilityClient(context)
    .getCapability(WatchProtocol.CAPABILITY, CapabilityClient.FILTER_REACHABLE).waitForResult()
    .nodes.mapTo(mutableSetOf()) { it.id }

  override suspend fun status(): WatchStatus {
    if (!available()) return WatchStatus.NONE
    val nodes = Wearable.getNodeClient(context).connectedNodes.waitForResult().mapTo(mutableSetOf()) { it.id }
    return if (nodes.isEmpty()) WatchStatus.NONE else watchStatus(nodes, capable())
  }

  override suspend fun reachable() = available() && capable().isNotEmpty()

  override suspend fun publish(payload: String) = mutate { putDataItem(request(payload)) }

  override suspend fun withdraw() = mutate { deleteDataItems(withdrawUri(), DataClient.FILTER_LITERAL) }

  // Un timeout locale non ferma un Task di Play services. Il mutex del pubblicatore
  // resta preso fino alla fine effettiva del put, così il delete non può sorpassarlo.
  private suspend fun mutate(operation: DataClient.() -> Task<*>) {
    withContext(Dispatchers.IO + NonCancellable) {
      check(available())
      Tasks.await(dataClient().operation())
    }
  }

  private suspend fun <T> Task<T>.waitForResult(): T = withContext(Dispatchers.IO) {
    Tasks.await(this@waitForResult, 10, TimeUnit.SECONDS)
  }

  companion object {
    fun request(payload: String): PutDataRequest = PutDataMapRequest.create(WatchProtocol.PATH).apply {
      dataMap.putString(WatchProtocol.FIELD, payload)
    }.asPutDataRequest().setUrgent()

    fun withdrawUri(): Uri = Uri.Builder().scheme(PutDataRequest.WEAR_URI_SCHEME)
      .authority("*").path(WatchProtocol.PATH).build()
  }
}
