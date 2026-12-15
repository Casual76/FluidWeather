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
  // Questi due segnali vuoti sopravvivono alla cancellazione anche se Play services è spento.
  private val withdrawal = File(root, "watch-withdraw")
  private val waitForCycle = File(root, "watch-await-cycle")
  @Volatile var generation = 0L
    private set

  fun known() = directory.exists() || waitForCycle.exists() || withdrawal.exists()
  fun needsWithdrawal() = withdrawal.exists()
  fun canPublish() = !needsWithdrawal() && !waitForCycle.exists()

  /** R38 tiene in memoria il registro. Ogni consegna lo rilegge e le scritture di un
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
  @Synchronized fun accept(
    event: FluidWearEvent,
    now: Long,
    observed: Long = generation,
    enqueue: (String, Long) -> Unit,
  ): Boolean {
    if (observed != generation) return false
    val expires = event.expiresAtMillis ?: return false
    if (event.type != WatchProtocol.REFRESH || expires <= now ||
      expires - event.createdAtMillis !in 1..WatchProtocol.REFRESH_TTL_MILLIS) return false
    val requests = requests(now)
    if (event.id in requests) return true
    enqueue(event.id, expires)
    requests[event.id] = expires
    store.write(REQUESTS, requests.entries.joinToString("\n") { "${it.key} ${it.value}" }.encodeToByteArray())
    return true
  }

  @Synchronized fun pending(id: String, now: Long) = id in requests(now)

  private fun requests(now: Long): MutableMap<String, Long> =
    store.read(REQUESTS)?.decodeToString().orEmpty().lineSequence().mapNotNull { line ->
      val expiry = line.substringAfter(' ').toLongOrNull() ?: return@mapNotNull null
      if (expiry > now) line.substringBefore(' ') to expiry else null
    }.toMap(mutableMapOf())

  @Synchronized fun clear() {
    generation++
    if (!known()) return
    waitForCycle.createNewFile()
    if (directory.exists()) {
      withdrawal.createNewFile()
      if (!directory.deleteRecursively()) throw IOException("Archivio orologio non cancellato")
    }
  }

  fun withdrawn() = remove(withdrawal)
  fun newCycle() = remove(waitForCycle)
  fun stamp() = store.read(STAMP)?.decodeToString()
  fun saveStamp(value: String) = store.write(STAMP, value.encodeToByteArray())

  private fun remove(file: File) {
    if (file.exists() && !file.delete()) throw IOException("Impossibile rimuovere ${file.name}")
  }

  private companion object {
    const val REQUESTS = "aggiorna"
    const val STAMP = "impronta"
  }
}
