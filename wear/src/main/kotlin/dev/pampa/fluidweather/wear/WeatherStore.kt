package dev.pampa.fluidweather.wear

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import dev.antigravity.fluidengine.wear.sync.*
import dev.pampa.fluidweather.wear.contract.WatchProtocol.STATUS_KEY
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class WatchApplication : Application() {
  internal val store by lazy { WeatherStore(this) }
  internal val cleanup = ReceiptCleanup()
  private val layer by lazy { FluidWearDataLayer(Wearable.getDataClient(this), store.sync) }
  internal val refresh by lazy {
    RefreshController(CoroutineScope(SupervisorJob() + Dispatchers.IO), store.sync, store.weather,
      flush = { layer.flush() }, forget = { cleanup.forget(layer, it) })
  }
}

class WeatherListener : WearableListenerService() {
  override fun onDataChanged(dataEvents: DataEventBuffer) {
    (application as WatchApplication).store.receive(dataEvents)
  }
}

internal class WeatherStore(
  private val context: Context,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  private val directory = context.noBackupFilesDir.resolve(FluidWearSync.DirectoryName)
  private val files = FluidWearFileStore(directory)

  init {
    // Anche il ricevitore di MY_PACKAGE_REPLACED apre l'archivio a schermata chiusa.
    AtomicFile(context.noBackupFilesDir.resolve("meteo-v1.json")).delete()
    // Una scrittura interrotta lascia il suo file provvisorio, col nome del posto.
    directory.listFiles { file -> file.name.endsWith(".nuovo") }?.forEach(::discard)
  }

  val sync = FluidWearSync(FluidWearRole.Watch, files)
  // Non quelli di sync: un ritiro li deve poter ricominciare senza toccare la coda delle richieste.
  private var statuses = load()
  private val current = MutableStateFlow(statuses.get(STATUS_KEY)?.decodeWeather())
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

  /** Il ponte verifica FWS, ma non conosce la versione del JSON. Prima del disco si legge in memoria. */
  suspend fun pull(client: () -> DataClient = { Wearable.getDataClient(context) }) {
    val pending = FluidWearSync(FluidWearRole.Watch, FluidWearMemoryStore())
    val token = synchronized(this) {
      statuses.get(STATUS_KEY)?.takeUnless { it.isTomorrow() }?.let(pending.statuses::put)
      ++revision
    }
    try {
      if (FluidWearDataLayer(client(), pending).pullStatuses() == 0) return
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      return
    }
    synchronized(this) {
      // Anche un ritiro a copia già vuota rende obsoleta la risposta in volo.
      if (token == revision) applyStatus(pending.statuses.get(STATUS_KEY))
    }
  }

  @Synchronized fun receive(events: Iterable<DataEvent>) {
    for (event in events) {
      if (event.dataItem.uri.path != FluidWearPaths.status(STATUS_KEY)) continue
      // Un avviso vecchio o ripetuto non rende obsoleta una lettura in corso.
      when (event.type) {
        DataEvent.TYPE_CHANGED -> {
          val bytes = FluidWearDataLayer.bytesOf(event.dataItem) ?: continue
          val status = (FluidWearFormat.decode(bytes) as? FluidWearDecoded.Status)?.status ?: continue
          if (status.key == STATUS_KEY && applyStatus(status)) revision++
        }
        DataEvent.TYPE_DELETED -> if (applyStatus(null)) revision++
      }
    }
  }

  private fun FluidWearStatus.decodeWeather() =
    (payload?.let { WatchWeatherCodec.decode(it.encodeToByteArray()) } as? WatchWeatherCodec.Ok)
      ?.value?.takeIf { it.generatedAtMillis == updatedAtMillis }

  /** Mandato col telefono avanti: per il confronto delle ore vincerebbe su ogni altro fino a quel giorno. */
  private fun FluidWearStatus.isTomorrow() = updatedAtMillis > clock() + CLOCK_SKEW_MILLIS

  /** Con null è un ritiro. Dice se è una novità rispetto a una lettura già in corso. */
  private fun applyStatus(status: FluidWearStatus?): Boolean {
    if (status == null) {
      withdraw()
      return true
    }
    val next = status.decodeWeather() ?: return false
    if (statuses.get(STATUS_KEY)?.isTomorrow() == true && !status.isTomorrow()) {
      eraseFiles()
      statuses = load()
    }
    if (!statuses.put(status)) return false
    current.value = next
    redraw()
    return true
  }

  /** Il file si toglie invece di riscriverlo: vale anche col disco pieno o se è illeggibile, e il confronto delle ore
   * riparte da zero. Il quadrante viene prima: dopo un arresto qui in mezzo la prossima lettura rifà tutto. */
  private fun withdraw() {
    current.value = null
    try {
      redraw()
    } finally {
      eraseFiles()
      statuses = load()
    }
  }

  private fun eraseFiles() = listOf(STATUSES, "$STATUSES.nuovo").forEach { discard(directory.resolve(it)) }

  private fun discard(file: File) {
    // Se la cartella non lascia togliere il file, se ne toglie il contenuto.
    if (file.exists() && !file.delete()) runCatching { file.writeBytes(byteArrayOf()) }
  }

  private fun load() = FluidWearStatusStore(object : FluidWearStore by files {
    // Un file che non si lascia leggere vale come uno rotto.
    override fun read(name: String) = try { files.read(name) } catch (_: IOException) { null }

    // Il meteo di prima non vale più, neanche se il nuovo non si salva. Di solito tolto quello c'è posto, altrimenti
    // il nuovo resta in memoria e alla riapertura si rilegge il Data Layer.
    override fun write(name: String, bytes: ByteArray) = try {
      files.write(name, bytes)
    } catch (_: IOException) {
      eraseFiles()
      try { files.write(name, bytes) } catch (_: IOException) { eraseFiles() }
    }
  })

  init {
    // Senza meteo il quadrante può mostrare ancora quello di prima: il file non si legge, un ritiro si è interrotto o
    // l'ultimo meteo era rimasto solo in memoria.
    if (current.value == null && (directory.resolve(STATUSES).exists() || slots.all.containsValue(true))) withdraw()
  }

  private companion object {
    const val STATUSES = "stati.fws"
    const val CLOCK_SKEW_MILLIS = 5 * 60_000L
  }
}
