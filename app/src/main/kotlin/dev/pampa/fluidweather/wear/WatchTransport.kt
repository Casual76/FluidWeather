package dev.pampa.fluidweather.wear

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.Wearable
import dev.antigravity.fluidengine.wear.sync.FluidWearDataLayer
import dev.antigravity.fluidengine.wear.sync.FluidWearFormat
import dev.antigravity.fluidengine.wear.sync.FluidWearPaths
import dev.antigravity.fluidengine.wear.sync.FluidWearStatus
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withContext

internal interface WatchPayloadTransport {
  suspend fun status(): WatchStatus
  suspend fun reachable(): Boolean
  suspend fun publish(status: FluidWearStatus, onLateCompletion: () -> Unit = {})
  suspend fun withdraw(onLateCompletion: () -> Unit = {})
}

internal enum class WatchStatus { NONE, MISSING, INSTALLED }

internal fun watchStatus(connected: Set<String>, capable: Set<String>): WatchStatus = when {
  connected.isEmpty() -> WatchStatus.NONE
  connected.any { it in capable } -> WatchStatus.INSTALLED
  else -> WatchStatus.MISSING
}

/** Solo un’assenza stabile può essere ricordata per tutta la generazione. */
internal fun usablePlayServices(result: Int): Boolean = when (result) {
  ConnectionResult.SUCCESS -> true
  ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID,
  ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> false
  else -> error("Play services temporaneamente non disponibili ($result)")
}

/** La variante Light controlla soltanto la disponibilità, senza richiedere interventi all'utente. */
private fun availability(context: Context) =
  GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context)

internal fun playServicesAvailable(context: Context): Boolean = try {
  availability(context) == ConnectionResult.SUCCESS
} catch (_: RuntimeException) {
  false
}

internal class DataLayerWatchTransport(
  private val context: Context,
  private val dataClient: () -> DataClient = { Wearable.getDataClient(context) },
  private val available: () -> Boolean = { usablePlayServices(availability(context)) },
  private val mutationTimeoutMillis: Long = 60_000L,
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

  override suspend fun publish(status: FluidWearStatus, onLateCompletion: () -> Unit) =
    mutate(onLateCompletion) {
      putDataItem(FluidWearDataLayer.requestFor(FluidWearPaths.status(status.key), FluidWearFormat.encode(status)))
    }

  override suspend fun withdraw(onLateCompletion: () -> Unit) = mutate(onLateCompletion) {
    // Il wipe deve raggiungere anche un orologio che legge ancora il vecchio elemento.
    Tasks.whenAll(
      deleteDataItems(FluidWearDataLayer.wildcard(FluidWearPaths.status(WatchProtocol.STATUS_KEY)), DataClient.FILTER_LITERAL),
      deleteDataItems(FluidWearDataLayer.wildcard("/fluidweather/watch/v1/meteo"), DataClient.FILTER_LITERAL),
    )
  }

  // Un Task di Play services può terminare anche dopo il timeout locale. Si libera
  // il mutex dopo un minuto e si sorveglia l'operazione: un put si ritira se è passato un
  // wipe, dopo una cancellazione si ripubblica.
  private suspend fun mutate(onLateCompletion: () -> Unit, operation: DataClient.() -> Task<*>) {
    withContext(Dispatchers.IO + NonCancellable) {
      check(available())
      val task = dataClient().operation()
      try {
        Tasks.await(task, mutationTimeoutMillis, TimeUnit.MILLISECONDS)
      } catch (timeout: TimeoutException) {
        task.addOnCompleteListener(Dispatchers.IO.asExecutor()) { onLateCompletion() }
        throw timeout
      }
    }
  }

  private suspend fun <T> Task<T>.waitForResult(): T = withContext(Dispatchers.IO) {
    Tasks.await(this@waitForResult, 10, TimeUnit.SECONDS)
  }
}
