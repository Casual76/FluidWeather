package dev.pampa.fluidweather.core.data

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * L'ora di cui si puo' fidare chi cancella per eta'.
 *
 * Quella del telefono salta: la data messa avanti di un anno per un gioco rende vecchio tutto, e una pulizia in quel
 * momento svuota gli archivi per sempre. Questa avanza solo con due fonti che il quadrante non tocca: l'ora scritta nelle
 * risposte dei servizi e il tempo passato dall'accensione. Puo' restare indietro (il telefono riacceso dopo settimane e
 * ancora senza rete), mai avanti: nel dubbio non si cancella.
 */
class ProvenClock(
  context: Context,
  private val clock: () -> Long = System::currentTimeMillis,
  private val uptime: () -> Long = SystemClock::elapsedRealtime,
) {
  private val store by lazy { context.getSharedPreferences("proven_clock", Context.MODE_PRIVATE) }

  /** L'ultima ora detta da ogni servizio in questo processo, e a che punto dell'accensione; null = da uno qualsiasi. */
  private val said = ConcurrentHashMap<String, Pair<Long, Long>>()
  @Volatile private var last: Pair<Long, Long>? = null

  /** Il servizio [from] ha appena risposto e per lui sono le [serviceMillis]. */
  @Synchronized fun heard(serviceMillis: Long, from: String? = null) {
    val up = uptime()
    last = serviceMillis to up
    if (from != null) said[from] = serviceMillis to up
    val known = proven(up)
    // Un quadrante sbagliato o un servizio con l'ora storta non bastano da soli: fra i due vale il piu' indietro.
    val both = minOf(serviceMillis, clock())
    val next = if (known == null || serviceMillis < known - TOLERANCE_MILLIS) both else maxOf(known, both)
    val sinceWritten = up - store.getLong(UPTIME, 0L)
    // Finche' il telefono resta acceso l'ora scritta avanza da se': non serve riscriverla a ogni risposta.
    if (known != null && abs(next - known) <= TOLERANCE_MILLIS && sinceWritten in 0 until REWRITE_MILLIS) return
    store.edit().putLong(MILLIS, next).putLong(UPTIME, up).apply()
  }

  /** L'ora con cui decidere che cosa e' scaduto; null finche' nessuno l'ha confermata, e allora non scade niente. */
  fun expiryNow(): Long? = proven(uptime())?.let { minOf(it, clock()) }

  /**
   * L'ora secondo l'ultimo servizio che ha risposto, o secondo [from]: per dire quanto e' vecchio un dato vale solo l'ora di chi
   * l'ha fatto. Null se in questo avvio non ha risposto.
   */
  fun serviceNow(from: String? = null): Long? = (if (from == null) last else said[from])?.let { (millis, up) -> millis + uptime() - up }

  /**
   * Di quanto il telefono e' avanti sui servizi, o su [from]; negativo se e' indietro. Al minuto, perche' qualche secondo di
   * differenza c'e' sempre e balla a ogni risposta. Zero se in questo avvio non ha risposto nessuno.
   */
  fun phoneAheadMillis(from: String? = null): Long =
    serviceNow(from)?.let { ((clock() - it) / 60_000.0).roundToLong() * 60_000L } ?: 0L

  /** Vero se in questo avvio un servizio ha detto la stessa ora del telefono. */
  fun confirmed(): Boolean = serviceNow() != null && abs(phoneAheadMillis()) <= TOLERANCE_MILLIS

  /** Quando si e' acceso il telefono; null se la sua ora non e' confermata, e allora non si puo' dire. */
  fun bootedAtMillis(): Long? {
    val now = clock()
    val confirmed = serviceNow() ?: proven(uptime()) ?: return null
    return if (abs(confirmed - now) <= TOLERANCE_MILLIS) now - uptime() else null
  }

  /** Dopo un riavvio il contatore riparte da zero: da allora e' passato almeno il tempo di questa accensione. */
  private fun proven(up: Long): Long? {
    if (!store.contains(MILLIS)) return null
    val writtenAt = store.getLong(UPTIME, 0L)
    return store.getLong(MILLIS, 0L) + if (up >= writtenAt) up - writtenAt else up
  }

  private companion object {
    const val MILLIS = "millis"
    const val UPTIME = "uptime"

    /** Le ore dei servizi sono al secondo e arrivano in ritardo: sotto i cinque minuti e' la stessa ora. */
    const val TOLERANCE_MILLIS = 5 * 60_000L
    const val REWRITE_MILLIS = 3_600_000L
  }
}
