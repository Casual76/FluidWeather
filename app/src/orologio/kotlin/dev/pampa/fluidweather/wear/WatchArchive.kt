package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearFileStore
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.antigravity.fluidengine.wear.sync.FluidWearStore
import dev.antigravity.fluidengine.wear.sync.FluidWearSync
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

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

  // Un put partito prima del wipe può arrivare a processo morto, quando nessuno lo sorveglia più. Finché un
  // altro meteo non ne ha preso il posto, ogni processo rifà una volta il ritiro già riuscito. In memoria: vale
  // anche se il segnale su disco non si può scrivere.
  @Volatile private var toRepeat = waitForCycle.exists()

  fun known() = knownWatch.exists()

  /** La presenza della capability è indipendente dai dati ancora da ritirare. */
  @Synchronized fun remember(present: Boolean) {
    if (present) knownWatch.createNewFile() else remove(knownWatch)
  }

  fun needsWithdrawal() = toRepeat || withdrawal.exists() || legacyStamp.exists()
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
    val until = event.expiresAtMillis ?: return false
    // Conta quanto dura, non a che ora la data l'orologio: puo' essere avanti sul telefono. Qui vale al massimo da adesso.
    if (event.type != WatchProtocol.REFRESH || until <= now ||
      until - event.createdAtMillis !in 1..WatchProtocol.REFRESH_TTL_MILLIS) return false
    val expires = minOf(until, now + WatchProtocol.REFRESH_TTL_MILLIS)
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

  /** Oltre la durata intera e' una richiesta fatta col telefono avanti: resterebbe la piu' recente fino a quel giorno. */
  private fun live(expiry: Long, now: Long) = expiry - now in 1..WatchProtocol.REFRESH_TTL_MILLIS + DataAge.CLOCK_SKEW_MILLIS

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
      if (live(expiry, now)) fields.first() to Request(expiry, fields.getOrNull(2) != "false") else null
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
    // Da qui non vale neanche l'impronta: il ritiro può cancellare anche il dato già pubblicato dal nuovo account.
    toRepeat = true
    runCatching { withdrawal.createNewFile() }
    return true
  }

  @Synchronized fun withdrawn(version: Long) {
    if (withdrawalVersion != version) return
    // Prima del segnale, che intanto la copre: un arresto qui in mezzo ripete il ritiro.
    forgetStamp()
    remove(legacyStamp)
    remove(withdrawal)
    toRepeat = false
  }

  /** Il meteo pubblicato non c'è più. Con l'impronta ancora valida un contenuto uguale non ripartirebbe. */
  @Synchronized fun forgetStamp() {
    removals++
    // Svuotata sul posto: a disco pieno non si potrebbe riscrivere.
    File(directory, STAMP).let {
      if (it.exists()) try { it.writeBytes(byteArrayOf()) } catch (_: IOException) { remove(it) }
    }
  }

  /** Prima di ogni invio, con un'impronta che non vale per nessun contenuto: anche un put fallito può riuscire più
   * tardi, e nessuno sa più che cosa c'è sul Data Layer. Senza un file il wipe non saprebbe che c'è da ritirare:
   * se non si può creare, l'invio non parte. */
  @Synchronized fun sending(stamp: String, observed: Long): Boolean {
    val file = File(directory, STAMP)
    if (!file.exists()) return saveStamp(stamp, observed)
    if (generation != observed || needsWithdrawal()) return false
    // Sopra quella che c'è, mai più corta: riesce anche a disco pieno.
    RandomAccessFile(file, "rw").use {
      it.write(stamp.encodeToByteArray())
      it.setLength(it.filePointer)
    }
    return true
  }

  /** Con un ritiro ancora da fare nessuna consegna vale. */
  @Synchronized fun stamp() = if (needsWithdrawal()) null else store.read(STAMP)?.decodeToString()

  @Synchronized fun saveStamp(value: String, observed: Long): Boolean {
    if (generation != observed || needsWithdrawal()) return false
    store.write(STAMP, value.encodeToByteArray())
    return true
  }

  /** Un put di questa generazione è riuscito, anche in ritardo: il meteo di prima del wipe non c'è più. */
  @Synchronized fun replaced(observed: Long) {
    if (generation == observed && !needsWithdrawal()) remove(waitForCycle)
  }

  /** Il segnale va tolto per primo, o dopo un arresto qui in mezzo si ritirerebbe un meteo che risulta consegnato.
   * Se intanto è finita una cancellazione ([before] non vale più) può averlo tolto: l'impronta resta vuota. */
  @Synchronized fun published(stamp: String, observed: Long, before: Long) {
    replaced(observed)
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
