package dev.pampa.fluidweather.wear

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.antigravity.fluidengine.wear.sync.FluidWearDataLayer
import dev.antigravity.fluidengine.wear.sync.FluidWearListenerService
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class WatchApplication : Application() {
  // Il servizio e l'attività condividono anche la serializzazione delle scritture.
  internal val store by lazy { WeatherStore(this) }
  internal val refresh by lazy {
    val sync = FluidWearSync.get(this, FluidWearRole.Watch)
    val layer by lazy { FluidWearDataLayer(Wearable.getDataClient(this), sync) }
    RefreshController(CoroutineScope(SupervisorJob() + Dispatchers.IO), sync, store.weather,
      flush = { layer.flush() }, forget = { layer.forget(it) })
  }
}

class WeatherListener : WearableListenerService() {
  override fun onDataChanged(dataEvents: DataEventBuffer) {
    // Il buffer vive solo per la durata del callback, già su un filo del servizio.
    (application as WatchApplication).store.receive(dataEvents)
  }
}

class WatchBridge : FluidWearListenerService() {
  override val role = FluidWearRole.Watch
}

/** R38. Il JSON resta quello del telefono anche nel file, senza un secondo formato. */
internal class WeatherStore(context: Context) {
  private val file = AtomicFile(File(context.noBackupFilesDir, "meteo-v1.json"))
  private val current = MutableStateFlow(try {
    decode(file.readFully())
  } catch (_: IOException) {
    null
  })
  val weather = current.asStateFlow()
  private var revision = 0L

  companion object {
    // DataClient.getDataItems richiede un host per indirizzare un percorso su tutti i nodi.
    fun readUri(): Uri = Uri.Builder().scheme("wear").authority("*").path(WatchProtocol.PATH).build()
  }

  /** Anche un risultato tardivo viene chiuso, indipendentemente dalla vita dell'attività. */
  fun pull(context: Context) {
    val token = beginRead()
    try {
      Wearable.getDataClient(context).getDataItems(readUri()).addOnCompleteListener(Dispatchers.IO.asExecutor()) { task ->
        if (!task.isSuccessful) return@addOnCompleteListener
        val buffer = task.result
        try {
          reconcile(token, buffer.takeIf { it.status.isSuccess })
        } finally {
          buffer.release()
        }
      }
    } catch (_: RuntimeException) {
      // Play services assente o non ancora pronto. Non equivale a un ritiro.
    }
  }

  @Synchronized fun beginRead(): Long = ++revision

  /** Una lettura partita prima di una notifica non può annullarla, nemmeno dopo un ritiro. */
  @Synchronized fun reconcile(token: Long, items: Iterable<DataItem>?) {
    if (token != revision || items == null) return
    var found = false
    for (item in items) {
      if (item.uri.path != WatchProtocol.PATH) continue
      found = true
      accept(item)
    }
    if (!found) clear()
  }

  @Synchronized fun receive(events: Iterable<DataEvent>) {
    for (event in events) {
      if (event.dataItem.uri.path != WatchProtocol.PATH) continue
      revision++
      when (event.type) {
        DataEvent.TYPE_CHANGED -> accept(event.dataItem)
        DataEvent.TYPE_DELETED -> clear()
      }
    }
  }

  private fun clear() {
    file.delete()
    current.value = null
  }

  private fun decode(bytes: ByteArray) = (WatchWeatherCodec.decode(bytes) as? WatchWeatherCodec.Ok)?.value

  private fun accept(item: DataItem) {
    val payload = try {
      DataMapItem.fromDataItem(item).dataMap.getString(WatchProtocol.FIELD)
    } catch (_: RuntimeException) {
      null
    } ?: return
    val bytes = payload.encodeToByteArray()
    val next = decode(bytes) ?: return
    val old = current.value
    if (old != null && (next.generatedAtMillis < old.generatedAtMillis || next == old)) return
    try {
      val stream = file.startWrite()
      try {
        stream.write(bytes)
        file.finishWrite(stream)
      } catch (error: IOException) {
        file.failWrite(stream)
        throw error
      }
    } catch (_: IOException) {
      // La copia precedente è ancora integra. Il prossimo avvio rileggerà il Data Layer.
      return
    }
    current.value = next
  }
}
