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
  private val scheduleWithdrawal: () -> Unit = {},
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
        // Il Geocoder può non rispondere. Confronta solo nomi noti e conserva
        // l'ultima impronta del nome anche se intanto cambia il resto del meteo.
        val moved = stamp.locality != null && stamp.locality != last?.locality
        if (!force && !moved && last != null && stamp.urgent == last.urgent) {
          if (stamp.content == last.content) return null
          val elapsed = stamp.at - last.at
          if (elapsed in 0 until WATCH_INTERVAL_MILLIS) return WATCH_INTERVAL_MILLIS - elapsed
        }
        // Un singolo esito negativo non significa che l'app sia stata rimossa.
        if (!transport.reachable() || generation != archive.generation) return null
        val payload = WatchWeatherCodec.encode(weather).decodeToString()
        // Anche se il processo muore dentro putDataItem il wipe sa cosa ritirare.
        if (last == null && !archive.saveStamp("", generation)) return null
        transport.publish(payload) {
          // Il listener è eseguito da Play services dopo il ritorno da update.
          runCatching { if (archive.latePut(generation)) scheduleWithdrawal() }
        }
        val saved = if (weather.locationAvailable && stamp.locality == null) stamp.copy(locality = last?.locality) else stamp
        archive.saveStamp(saved.serialize(), generation)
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
    val observed = archive.withdrawalVersion
    if (archive.needsWithdrawal()) {
      transport.withdraw()
      archive.withdrawn(observed)
    }
  }

  private data class Stamp(val at: Long, val content: String, val urgent: String, val locality: String?) {
    fun serialize() = listOfNotNull(at.toString(), content, urgent, locality).joinToString(" ")

    companion object {
      fun read(text: String): Stamp? {
        val fields = text.split(' ')
        if (fields.size !in 3..4) return null
        return Stamp(fields[0].toLongOrNull() ?: return null, fields[1], fields[2], fields.getOrNull(3))
      }

      private fun digest(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toHexString()

      fun of(weather: WatchWeather): Stamp {
        val place = weather.location
        // Il solo nuovo download cambia l'impronta normale. Un inizio o una fine CAP
        // cambia anche quella urgente, perfino se il testo del feed è identico.
        val state = buildString {
          append(place?.weatherAvailable)
          append(place?.alertsStatus)
          place?.alerts?.forEach { append(it); append(it.inForce(weather.generatedAtMillis)) }
        }
        val locality = place?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { digest(it) }
        val content = weather.copy(location = place?.copy(name = null)).fingerprint()
        return Stamp(weather.generatedAtMillis, content, digest(state), locality)
      }
    }
  }
}
