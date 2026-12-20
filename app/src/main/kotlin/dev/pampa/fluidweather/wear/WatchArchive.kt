package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearFileStore
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.antigravity.fluidengine.wear.sync.FluidWearStore
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.io.File
import java.io.IOException

/** Solo impronte, identificativi e ricevute, mai il meteo o le coordinate. Tutto fuori dal backup. */
internal class WatchArchive(root: File) {
  private val directory = File(root, FluidWearSync.DirectoryName)
  private val store = FluidWearFileStore(directory)
  // Anche l’impronta vuota precede un possibile put sul vecchio percorso.
  private val legacyStamp = File(directory, "impronta")
  // Questi due segnali vuoti sopravvivono alla cancellazione anche se Play services è spento.
  private val withdrawal = File(root, "watch-withdraw")
  private val waitForCycle = File(root, "watch-await-cycle")
  private val knownWatch = File(root, "watch-known")
  private val registrations = Any()
  @Volatile var generation = 0L
    private set

  // Anche un put tardivo può chiedere un altro ritiro mentre il primo è in volo.
  @Volatile var withdrawalVersion = 0L
    private set

  fun known() = knownWatch.exists()

  /** La presenza della capability è indipendente dai dati ancora da ritirare. */
  @Synchronized fun remember(present: Boolean) {
    if (present) knownWatch.createNewFile() else remove(knownWatch)
  }

  fun needsWithdrawal() = withdrawal.exists() || legacyStamp.exists()
  fun awaitsCycle() = waitForCycle.exists()
  fun canPublish(newCycle: Boolean = false) = !needsWithdrawal() && (newCycle || !awaitsCycle())

  // Quante volte il meteo pubblicato può essere sparito dal Data Layer.
  @Volatile var removals = 0L
    private set

  /** Il ponte tiene in memoria il registro. Ogni consegna lo rilegge e le scritture di un
   * servizio ancora in volo dopo un wipe non possono ricreare l'archivio precedente. */
  @Synchronized fun bridge(observed: Long = generation): FluidWearSync {
    return FluidWearSync(FluidWearRole.Phone, object : FluidWearStore {
      override fun read(name: String) = synchronized(this@WatchArchive) {
        if (generation == observed) store.read(name) else null
      }
      override fun write(name: String, bytes: ByteArray) = synchronized(this@WatchArchive) {
        if (generation == observed) store.write(name, bytes)
      }
    })
  }

  /** Anche due eventi nello stesso DataEventBuffer possono precedere la prima conferma dell'engine. */
  fun accept(
    event: FluidWearEvent,
    now: Long,
    observed: Long = generation,
    enqueue: (String, Long) -> Unit,
  ): Boolean = synchronized(registrations) {
    val expires = event.expiresAtMillis ?: return false
    if (event.type != WatchProtocol.REFRESH || expires <= now ||
      expires - event.createdAtMillis !in 1..WatchProtocol.REFRESH_TTL_MILLIS) return false
    synchronized(this) {
      if (observed != generation) return false
      val pending = requests(now)
      if (pending[event.id]?.queued == true) return true
      // Il worker può partire prima che enqueue ritorni. Una consegna ripetuta
      // dopo un arresto in questa finestra deve ancora passare per KEEP.
      pending[event.id] = Request(expires, queued = false)
      writeRequests(pending)
    }
    try {
      // Si serializzano solo gli eventi. Una cancellazione non aspetta WorkManager.
      enqueue(event.id, expires)
    } catch (failure: Exception) {
      synchronized(this) {
        if (observed == generation) writeRequests(requests(now) - event.id)
      }
      throw failure
    }
    synchronized(this) {
      if (observed != generation) return false
      writeRequests(requests(now) + (event.id to Request(expires, queued = true)))
    }
    true
  }

  private data class Request(val expiry: Long, val queued: Boolean)

  private fun writeRequests(requests: Map<String, Request>) {
    val lines = requests.entries.joinToString("\n") { (id, request) ->
      "$id ${request.expiry} ${request.queued}"
    }
    store.write(REQUESTS, lines.encodeToByteArray())
  }

  @Synchronized fun latestRequest(now: Long) = requests(now).maxByOrNull { it.value.expiry }?.key

  @Synchronized fun pending(id: String, now: Long) = id in requests(now)

  private fun requests(now: Long): MutableMap<String, Request> =
    store.read(REQUESTS)?.decodeToString().orEmpty().lineSequence().mapNotNull { line ->
      val fields = line.split(' ')
      val expiry = fields.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
      // Le righe precedenti avevano solo id e scadenza, scritti a lavoro già accodato.
      if (expiry > now) fields.first() to Request(expiry, fields.getOrNull(2) != "false") else null
    }.toMap(mutableMapOf())

  @Synchronized fun clear() {
    generation++
    withdrawalVersion++
    if (!known() && !directory.exists() && !withdrawal.exists()) return
    waitForCycle.createNewFile()
    if (directory.exists()) {
      withdrawal.createNewFile()
      if (!directory.deleteRecursively()) throw IOException("Archivio orologio non cancellato")
    }
  }

  @Synchronized fun latePut(observed: Long): Boolean {
    if (generation == observed) return false
    withdrawalVersion++
    withdrawal.createNewFile()
    // Il ritiro può cancellare anche il dato già pubblicato dal nuovo account.
    store.write(STAMP, byteArrayOf())
    return true
  }

  @Synchronized fun withdrawn(version: Long) {
    if (withdrawalVersion != version) return
    // Prima del segnale: un arresto qui in mezzo ripete il ritiro, ma non lascia credere che il meteo sia ancora al polso.
    forgetStamp()
    remove(legacyStamp)
    remove(withdrawal)
  }

  /** Il meteo pubblicato non c'è più. Con l'impronta ancora valida un contenuto uguale non ripartirebbe. */
  @Synchronized fun forgetStamp() {
    removals++
    if (store.read(STAMP) != null) store.write(STAMP, byteArrayOf())
  }

  @Synchronized fun stamp() = store.read(STAMP)?.decodeToString()

  @Synchronized fun saveStamp(value: String, observed: Long): Boolean {
    if (generation != observed || needsWithdrawal()) return false
    store.write(STAMP, value.encodeToByteArray())
    return true
  }

  /** Il meteo nuovo ha preso il posto di quello di prima del wipe: solo adesso gli avvii smettono di ritirarlo.
   * Il segnale va tolto per primo, o dopo un arresto qui in mezzo si ritirerebbe un meteo che risulta consegnato.
   * Se intanto è finita una cancellazione ([before] non vale più) può averlo tolto: l'impronta resta vuota. */
  @Synchronized fun published(stamp: String, observed: Long, before: Long) {
    if (generation != observed || needsWithdrawal()) return
    remove(waitForCycle)
    if (removals == before) saveStamp(stamp, observed)
  }

  private fun remove(file: File) {
    if (file.exists() && !file.delete()) throw IOException("Impossibile rimuovere ${file.name}")
  }

  private companion object {
    const val REQUESTS = "aggiorna"
    const val STAMP = "impronta-stato"
  }
}
