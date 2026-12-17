package dev.pampa.fluidweather.wear

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.antigravity.fluidengine.wear.sync.FluidWearDataLayer
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class WatchApplication : Application() {
  // Il servizio e l'attività condividono anche la serializzazione delle scritture.
  internal val store by lazy { WeatherStore(this) }
  private val sync by lazy { FluidWearSync.get(this, FluidWearRole.Watch) }
  private val client by lazy { Wearable.getDataClient(this) }
  internal val layer by lazy {
    WatchDataLayer(sync,
      read = { uri, filter -> client.getDataItems(uri, filter) },
      delete = { uri, filter -> client.deleteDataItems(uri, filter) })
  }
  internal val refresh by lazy {
    RefreshController(CoroutineScope(SupervisorJob() + Dispatchers.IO), sync, store.weather,
      flush = { FluidWearDataLayer(client, sync).flush() }, forget = layer::forget)
  }
}

class WeatherListener : WearableListenerService() {
  override fun onDataChanged(dataEvents: DataEventBuffer) {
    // Il buffer vive solo per la durata del callback, già su un filo del servizio.
    (application as WatchApplication).store.receive(dataEvents)
  }
}

class WatchBridge : WearableListenerService() {
  override fun onDataChanged(dataEvents: DataEventBuffer) {
    // Il callback gira sul filo del servizio. Tienilo vivo fino alla pulizia degli elementi.
    val layer = (application as WatchApplication).layer
    runBlocking { layer.receive(dataEvents) }
  }
}

/** R38. Il JSON resta quello del telefono anche nel file, senza un secondo formato. */
internal class WeatherStore(
  private val context: Context,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val file = AtomicFile(File(context.noBackupFilesDir, "meteo-v1.json"))
  private val current = MutableStateFlow(try {
    decode(file.readFully())
  } catch (_: IOException) {
    null
  })
  val weather = current.asStateFlow()
  private var revision = 0L

  private val slots = context.getSharedPreferences("complication-slots", Context.MODE_PRIVATE)

  // Attivazioni e rimozioni annunciate dal sistema, spazio per spazio.
  private val changes = mutableMapOf<String, Int>()

  @Synchronized fun slotChanges(): Map<String, Int> = changes.toMap()

  @Synchronized fun setActive(key: String, id: Int, active: Boolean, fromRequest: Boolean = false) {
    val slot = "$key/$id"
    if (!fromRequest) changes.merge(slot, 1, Int::plus)
    mark(slot, active, onlyNew = fromRequest)
  }

  /** L'elenco del sistema corregge una rimozione vecchia, non quella arrivata mentre lo si leggeva. */
  @Synchronized fun confirmActive(key: String, id: Int, seen: Map<String, Int>) {
    val slot = "$key/$id"
    // Uno spazio scoperto solo adesso, per esempio dopo un aggiornamento, non aveva ancora la riprova.
    if (mark(slot, true, onlyNew = changes[slot] != seen[slot])) context.scheduleRetry(failures)
  }

  private fun mark(slot: String, active: Boolean, onlyNew: Boolean): Boolean {
    // Una richiesta già in volo può arrivare dopo la disattivazione. Solo una nuova
    // attivazione esplicita può riaprire quello spazio.
    if (slots.contains(slot) && (onlyNew || slots.getBoolean(slot, false) == active)) return false
    slots.edit().putBoolean(slot, active).apply()
    schedule()
    return true
  }

  private var failures = 0

  /** Il ridisegno in corso, o l'ultimo finito. Chi legge aspetta che redraw() abbia messo il nuovo al posto del vecchio. */
  @get:Synchronized var running: Job? = null
    private set

  /** Da Wear OS 6 restituisce il lavoro da attendere. Prima la richiesta passa al sistema e non dice quando finisce. */
  @Synchronized fun redraw(failed: Int = 0): Job? {
    val active = schedule()
    if (Build.VERSION.SDK_INT < 36) {
      refreshComplications(context)
      return null
    }
    // Il nuovo ridisegno copre quello ancora in attesa: a gestore muto non si accumulano.
    running?.cancel()
    failures = failed
    // Armata prima di chiedere: vale anche se il gestore non risponde o il processo si ferma a metà.
    if (active) context.scheduleRetry(failed)
    return CoroutineScope(Dispatchers.IO).launch {
      try {
        updateWearSlots(context, this@WeatherStore)
        synchronized(this@WeatherStore) { if (isActive) context.scheduleRetry(null) }
      } catch (failure: Throwable) {
        ensureActive()
        // La libreria del sistema è facoltativa: può mancare anche la classe.
        Log.w("FluidWeather", "Aggiornamento diretto delle complicazioni non riuscito", failure)
      }
    }.also { running = it }
  }

  /** Dice se sul quadrante c'è almeno una nostra complicazione. Senza, nessun risveglio. */
  private fun schedule(): Boolean {
    val keys = slots.all.filterValues { it == true }.keys.mapTo(mutableSetOf()) { it.substringBefore('/') }
    context.scheduleComplications(context.nextComplicationChange(current.value, clock(), keys))
    if (keys.isEmpty()) context.scheduleRetry(null)
    return keys.isNotEmpty()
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
    if (!found && (current.value != null || file.baseFile.exists())) clear()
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
    redraw()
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
    redraw()
  }
}
