package dev.pampa.fluidweather.core.data

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * La mutua esclusione fra "cancella tutti i dati" e chi scrive in background (registratore dei
 * giri, giudice della verita', ristima di Platt, climatologia locale, campionamento, backup).
 *
 * Il problema: chi scrive legge lo stato, fa un lavoro lungo (una rete, un calcolo) e poi scrive.
 * Se nel frattempo l'utente cancella tutto, la scrittura arriva dopo la cancellazione e resuscita
 * dati che la persona ha chiesto di perdere: uno stato che nessuno vede ma che e' stato salvato.
 * Qui ogni scrittore fotografa la [generation] prima del lavoro e scrive con [writeIfUnchanged]:
 * se nel frattempo e' passata una cancellazione la scrittura si salta, e chi chiama riparte da zero.
 *
 * **Il lucchetto copre solo le scritture, mai la rete e mai `PampaAccount.refresh()`.** Un giro di
 * rete sotto il mutex bloccherebbe la cancellazione, e richiamare `PampaAccount.refresh()` sotto il
 * mutex invertirebbe l'ordine di lock con `PampaAccountClient.sessionLock`. Il mutex non e'
 * rientrante: nessun blocco protetto ne chiama un altro.
 */
/** Domini di backup tracciati individualmente durante un wipe per gestire senza ambiguità anche wipe parziali. */
enum class WipeDomain {
  OBSERVATIONS,
  PLACES,
  ROUTINES,
  UNITS,
  NOTIFICATIONS,
  HOME_LAYOUT,
  APPEARANCE,
  SAMPLING,
  FUSION_ONLY,
  ARIA_PREFS,
}

/** Fotografia atomica della generazione archivio e delle generazioni per-dominio sotto [DataWipeGuard]. */
class WipeState internal constructor(
  val archive: Long,
  internal val domains: LongArray,
) {
  /** Domini NON cancellati rispetto a [current]: sono gli unici su cui un rollback puo' agire senza resuscitare dati cancellati. */
  fun unClearedDomainsComparedTo(current: WipeState): Set<WipeDomain> {
    val result = HashSet<WipeDomain>(WipeDomain.entries.size)
    for (domain in WipeDomain.entries) {
      if (current.domains[domain.ordinal] == domains[domain.ordinal]) {
        result += domain
      }
    }
    return result
  }

  /** Vero solo se TUTTI i domini di backup sono stati cancellati (wipe remoto completo riuscito). */
  fun allDomainsClearedIn(current: WipeState): Boolean =
    WipeDomain.entries.all { current.domains[it.ordinal] != domains[it.ordinal] }

  /** Vero solo se ne' l'archivio ne' alcun dominio personale sono avanzati rispetto a [other]. */
  fun sameAs(other: WipeState): Boolean =
    archive == other.archive && domains.contentEquals(other.domains)
}

class DataWipeGuard {

  private val generation = AtomicLong(0L)
  private val domainGenerations = AtomicLongArray(WipeDomain.entries.size)
  private val generationState = MutableStateFlow(0L)
  private val mutex = Mutex()

  private fun copyDomainGenerations(): LongArray =
    LongArray(WipeDomain.entries.size) { domainGenerations.get(it) }

  /** Flusso reattivo della generazione: permette alle raffiche lunghe di interrompersi subito al wipe. */
  val generationFlow: StateFlow<Long> = generationState.asStateFlow()

  /** La generazione di adesso (non bloccante): sicura per check rapidi; se parte durante un wipe sara' invalidata a fine wipe. */
  fun generation(): Long = generation.get()

  /** Fotografia non bloccante corrente (usata all'inizializzazione del servizio backup). */
  fun currentWipeStateSnapshot(): WipeState =
    WipeState(archive = generation.get(), domains = copyDomainGenerations())

  /**
   * Fotografa la generazione attendendo l'eventuale cancellazione in corso: chi inizia un ciclo o un
   * ripristino non legge mai dati parzialmente cancellati a meta' di [wipe].
   */
  suspend fun snapshotGeneration(): Long = mutex.withLock { generation.get() }

  /** Fotografa atomicamente generazione archivio e generazioni per-dominio sotto lo stesso mutex. */
  suspend fun snapshotWipeState(): WipeState = mutex.withLock {
    WipeState(archive = generation.get(), domains = copyDomainGenerations())
  }

  /**
   * Esegue [write] se, da quando e' stata letta [observed], nessuna cancellazione e' passata;
   * altrimenti ritorna null senza scrivere. Attende una cancellazione in corso.
   */
  suspend fun <T> writeIfUnchanged(observed: Long, write: suspend () -> T): T? =
    mutex.withLock {
      if (generation.get() != observed) null else write()
    }

  /**
   * Esegue [block] sotto il mutex consegnando la fotografia [WipeState] corrente, cosi' un rollback
   * post-commit puo' distinguere con precisione per-dominio quali store sono gia' stati svuotati da
   * un wipe (anche parziale) e quali invece vanno ancora annullati per non lasciare dati di A a B.
   */
  suspend fun <T> withWipeState(block: suspend (current: WipeState) -> T): T = mutex.withLock {
    block(WipeState(archive = generation.get(), domains = copyDomainGenerations()))
  }

  /**
   * Cancella: alza la generazione archivio PRIMA di [clear] (invalidando subito ogni lavoro gia'
   * partito) e la rialza DOPO [clear] dentro lo stesso mutex.
   *
   * [includeProfile] distingue il wipe completo da remoto (`true`: segna tutti i domini solo se
   * [clear] termina senza errori) dal wipe solo-archivio locale (`false`: segna solo `OBSERVATIONS`
   * se [clear] termina senza errori).
   */
  suspend fun wipe(includeProfile: Boolean = true, clear: suspend () -> Unit) {
    wipeWithDomainMarkers { markCleared ->
      clear()
      if (includeProfile) {
        WipeDomain.entries.forEach(markCleared)
      } else {
        markCleared(WipeDomain.OBSERVATIONS)
      }
    }
  }

  /**
   * Variante per-dominio usata da `AppGraph.wipeInternal`: ogni store svuotato con successo chiama
   * `markCleared(domain)` dentro il mutex. Se un passo fallisce e lancia eccezione, i soli domini
   * effettivamente svuotati risultano marcati: un rollback concorrente non resuscita mai domini gia'
   * cancellati e ripulisce comunque ogni dominio in cui la cancellazione e' fallita.
   */
  suspend fun wipeWithDomainMarkers(
    clear: suspend (markCleared: (WipeDomain) -> Unit) -> Unit,
  ) {
    wipeWithDomainMarkersIf(shouldWipe = { true }, clear = clear)
  }

  /**
   * Come [wipeWithDomainMarkers], ma rivaluta [shouldWipe] DENTRO il mutex PRIMA di incrementare la
   * generazione o eseguire [clear]: consente di completare in modo idempotente un wipe interrotto
   * solo se il marker e' ancora presente sotto lock, senza mai cancellare dati aggiunti dopo un
   * wipe gia' completato da un altro thread.
   */
  suspend fun wipeWithDomainMarkersIf(
    shouldWipe: suspend () -> Boolean,
    clear: suspend (markCleared: (WipeDomain) -> Unit) -> Unit,
  ): Boolean = withContext(NonCancellable) {
    mutex.withLock {
      if (!shouldWipe()) return@withLock false
      generationState.value = generation.incrementAndGet()
      val markedInThisWipe = BooleanArray(WipeDomain.entries.size)
      val markCleared: (WipeDomain) -> Unit = { domain ->
        val idx = domain.ordinal
        if (!markedInThisWipe[idx]) {
          markedInThisWipe[idx] = true
          domainGenerations.incrementAndGet(idx)
        }
      }
      try {
        clear(markCleared)
      } finally {
        generationState.value = generation.incrementAndGet()
      }
      true
    }
  }
}
