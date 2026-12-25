package dev.pampa.fluidweather.wear

import dev.antigravity.fluidengine.wear.sync.FluidWearStatus
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import dev.pampa.fluidweather.wear.contract.WatchWeather
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Un solo elemento per tutti i nodi. La scadenza del freno non deve aspettare un altro giro. */
internal class WatchPublisher(
  private val archive: WatchArchive,
  private val transport: WatchPayloadTransport,
  private val scheduleWithdrawal: () -> Unit = {},
) {
  private val mutex = Mutex()

  fun hasDeliveredWeather() = try {
    archive.stamp()?.let { Stamp.read(it)?.deliveredWeather } == true
  } catch (_: IOException) {
    false
  }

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
        if (generation != archive.generation || !archive.canPublish(newCycle)) return null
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
        val status = FluidWearStatus(
          key = WatchProtocol.STATUS_KEY, title = "Fluid Weather", value = "",
          updatedAtMillis = weather.generatedAtMillis, staleAfterMillis = weather.staleAfterMillis,
          payload = WatchWeatherCodec.encode(weather).decodeToString(),
        )
        if (!archive.sending(last?.uncertain()?.serialize().orEmpty(), generation)) return null
        val removals = archive.removals
        val saved = stamp.copy(
          locality = stamp.locality ?: last?.locality?.takeIf { weather.locationAvailable },
          deliveredWeather = stamp.deliveredWeather || last?.deliveredWeather == true,
        )
        // Chi chiama può essere annullato a invio riuscito: si registra comunque.
        withContext(NonCancellable) {
          transport.publish(status) { delivered ->
            // Il listener è eseguito da Play services dopo il ritorno da update.
            runCatching {
              if (archive.latePut(generation)) scheduleWithdrawal() else if (delivered) archive.replaced(generation)
            }
          }
          archive.published(saved.serialize(), generation, removals)
        }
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
      // Anche una cancellazione che arriva tardi può portarsi via il meteo appena pubblicato.
      transport.withdraw { runCatching { archive.forgetStamp() } }
      archive.withdrawn(observed)
    }
  }

  private data class Stamp(
    val at: Long, val content: String, val urgent: String, val locality: String?, val deliveredWeather: Boolean,
  ) {
    /** Non è il contenuto di nessun meteo. Restano la località e il fatto di averne già consegnato uno. */
    fun uncertain() = copy(content = "?", urgent = "?")

    fun serialize() = listOf(at, content, urgent, locality ?: "-", deliveredWeather).joinToString(" ")

    companion object {
      fun read(text: String): Stamp? {
        val fields = text.split(' ')
        if (fields.size !in 3..5) return null
        // Le impronte precedenti a W6 testimoniano già un invio.
        return Stamp(fields[0].toLongOrNull() ?: return null, fields[1], fields[2],
          fields.getOrNull(3)?.takeUnless { it == "-" }, fields.getOrNull(4) != "false")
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
          // «Posizione non trovata» era una risposta a chi aspettava, non un giro: il prossimo che la trova non aspetta.
          if (weather.positionMissed) append("?")
        }
        val locality = place?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { digest(it) }
        val content = weather.copy(location = place?.copy(name = null)).fingerprint()
        return Stamp(weather.generatedAtMillis, content, digest(state), locality, place?.weatherAvailable == true)
      }
    }
  }
}
