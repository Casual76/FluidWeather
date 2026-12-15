package dev.pampa.fluidweather.wear

import dev.pampa.fluidweather.wear.contract.WatchWeather
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Un solo elemento per tutti i nodi. La scadenza del freno non deve aspettare un altro giro. */
internal class WatchPublisher(
  private val archive: WatchArchive,
  private val transport: WatchPayloadTransport,
) {
  private val mutex = Mutex()

  /** Restituisce i millisecondi di attesa se c'è un cambiamento da inviare più tardi. */
  suspend fun update(
    connected: Boolean,
    force: Boolean = false,
    newCycle: Boolean = false,
    generation: Long = archive.generation,
    compose: suspend () -> WatchWeather,
  ): Long? {
    if (!connected) return null
    return try {
      val weather = compose()
      val stamp = Stamp.of(weather)
      mutex.withLock {
        if (generation != archive.generation) return null
        withdrawIfNeeded()
        if (newCycle) archive.newCycle(generation)
        if (generation != archive.generation || !archive.canPublish()) return null
        val last = archive.stamp()?.let { Stamp.read(it) }
        if (!force && last != null && stamp.urgent == last.urgent) {
          if (stamp.content == last.content) return null
          val elapsed = stamp.at - last.at
          if (elapsed in 0 until WATCH_INTERVAL_MILLIS) return WATCH_INTERVAL_MILLIS - elapsed
        }
        // Un singolo esito negativo non significa che l'app sia stata rimossa.
        if (!transport.reachable() || generation != archive.generation) return null
        val payload = WatchWeatherCodec.encode(weather).decodeToString()
        // Anche se il processo muore dentro putDataItem il wipe sa cosa ritirare.
        if (last == null && !archive.saveStamp("", generation)) return null
        transport.publish(payload)
        archive.saveStamp(stamp.serialize(), generation)
        null
      }
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      // Un feed, codec o trasporto guasto non chiude l'osservatore e non consuma l'invio.
      null
    }
  }

  /** Il wipe locale non aspetta mai questo mutex. Il ritiro attende invece il termine
   * di eventuali put già avviati e riprova se nel frattempo è passato un altro wipe. */
  suspend fun retryWithdrawal(): Boolean = mutex.withLock {
    try {
      withdrawIfNeeded()
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
    }
    !archive.needsWithdrawal()
  }

  private suspend fun withdrawIfNeeded() {
    val observed = archive.generation
    if (archive.needsWithdrawal()) {
      transport.withdraw()
      archive.withdrawn(observed)
    }
  }

  private data class Stamp(val at: Long, val content: String, val urgent: String) {
    fun serialize() = "$at $content $urgent"

    companion object {
      fun read(text: String): Stamp? {
        val fields = text.split(' ')
        if (fields.size != 3) return null
        return Stamp(fields[0].toLongOrNull() ?: return null, fields[1], fields[2])
      }

      fun of(weather: WatchWeather): Stamp {
        val place = weather.location
        // Il solo nuovo download cambia l'impronta normale. Un inizio o una fine CAP
        // cambia anche quella urgente, perfino se il testo del feed è identico.
        val state = buildString {
          append(place?.weatherAvailable)
          append(place?.alertsStatus)
          place?.alerts?.forEach { append(it); append(it.inForce(weather.generatedAtMillis)) }
        }
        val urgent = MessageDigest.getInstance("SHA-256").digest(state.encodeToByteArray()).toHexString()
        return Stamp(weather.generatedAtMillis, weather.fingerprint(), urgent)
      }
    }
  }
}
