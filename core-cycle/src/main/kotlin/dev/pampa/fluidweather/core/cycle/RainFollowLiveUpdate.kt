package dev.pampa.fluidweather.core.cycle

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.antigravity.fluidengine.foundation.live.FluidLiveKind
import dev.antigravity.fluidengine.foundation.live.FluidLiveOrigin
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLivePoint
import dev.antigravity.fluidengine.foundation.live.FluidLiveStage
import dev.antigravity.fluidengine.foundation.live.FluidLiveTime
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdateSink
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.pampa.fluidweather.core.model.DataAge
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Fase della sessione Live Update «Segui la pioggia» (3 tappe su Android 16 `ProgressStyle`): si dice «piove» solo se qualcuno la vede. */
enum class RainFollowStage {
  APPROACHING,
  /** Per tutta l'app adesso e' solo possibile. */
  POSSIBLE,
  /** Prevista per adesso, ma nessuna fonte la vede. */
  EXPECTED,
  RAINING,
  CLEARING,
}

/** Stato puro di una sessione user-started «Segui la pioggia». */
data class RainFollowSnapshot(
  val stage: RainFollowStage,
  val etaMinutes: Int?,
  val progress: Float,
  val locationName: String? = null,
)

/**
 * Costruttore puro del [FluidLiveUpdate] «Segui la pioggia» (Ondata 2b / 3.4):
 * - **rigorosamente avviato dall'utente** (`FluidLiveOrigin.Followed`): su Android 16 (API 36+)
 *   diventa un Live Update promosso con barra a 3 tappe (`Notification.ProgressStyle`: avvicinamento,
 *   pioggia, schiarita) e tasto automatico «Smetti di seguire» (`FluidNotifyEvent.Unfollowed`);
 *   su Android 8–15 degrada automaticamente in una notifica pulita di avanzamento;
 * - nessun colore pieno ne' vista custom: rispetta al 100% le linee guida Android 16 Live Updates.
 */
object RainFollowLiveBuilder {

  const val LIVE_ID: String = "rain-follow"
  const val OPEN_DEEP_LINK: String = "fluidweather://open/radar"

  private const val STAGE_APPROACH_LEN = 35
  private const val STAGE_RAIN_LEN = 45
  private const val STAGE_CLEAR_LEN = 20

  private const val COLOR_APPROACH = 0xFF60A5FA.toInt()
  private const val COLOR_RAIN = 0xFF2563EB.toInt()
  private const val COLOR_CLEAR = 0xFF34D399.toInt()

  fun build(
    snapshot: RainFollowSnapshot,
    title: String,
    text: String,
    nowElapsedMillis: Long,
  ): FluidLiveUpdate {
    val safeProgress = snapshot.progress.coerceIn(0f, 1f)
    val etaMin = snapshot.etaMinutes?.coerceIn(1, 180)
    // Il chip sono minuti: «min» e' lo stesso in italiano e in inglese, e TalkBack non lo legge «metri».
    // Niente «~»: TalkBack lo leggerebbe «tilde»; l'approssimazione la dice gia' il testo («circa»).
    val chip = when {
      snapshot.stage == RainFollowStage.CLEARING || etaMin == null -> null
      else -> "$etaMin min"
    }
    val time = etaMin?.let { FluidLiveTime.until(nowElapsedMillis + it * 60_000L) }
    val fullTitle = snapshot.locationName?.takeIf { it.isNotBlank() }?.let { "$title · $it" } ?: title
    return FluidLiveUpdate(
      id = LIVE_ID,
      kind = FluidLiveKind.custom("rain", promotable = true),
      title = fullTitle,
      text = text,
      progress = safeProgress,
      stages = listOf(
        FluidLiveStage(STAGE_APPROACH_LEN, COLOR_APPROACH),
        FluidLiveStage(STAGE_RAIN_LEN, COLOR_RAIN),
        FluidLiveStage(STAGE_CLEAR_LEN, COLOR_CLEAR),
      ),
      points = listOf(
        FluidLivePoint(STAGE_APPROACH_LEN, COLOR_RAIN),
        FluidLivePoint(STAGE_APPROACH_LEN + STAGE_RAIN_LEN, COLOR_CLEAR),
      ),
      time = time,
      chip = chip,
      open = OPEN_DEEP_LINK,
      origin = FluidLiveOrigin.Followed,
    )
  }
}

/**
 * Dove la sessione «Segui la pioggia» sopravvive alla morte del processo: Android puo' chiudere
 * l'app a sessione aperta, e senza memoria la notifica viva resterebbe in tendina col conto alla
 * rovescia fermo, senza che nessuno la aggiorni o la chiuda. Con la memoria il giro successivo la
 * ritrova, la aggiorna (stesso id: la sostituisce) o la chiude.
 */
interface RainFollowMemory {
  /** L'istante (UTC) in cui l'utente ha avviato la sessione, se e' ancora aperta. */
  fun load(): Long?

  /** Salva l'avvio della sessione, o `null` per chiuderla. */
  fun save(startedAtMillis: Long?)

  /** Durante lo svuotamento occorre sapere se la cancellazione e' riuscita. */
  fun clearForWipe() = save(null)

  /** Nessuna memoria (test e chiamanti che non la vogliono). */
  object None : RainFollowMemory {
    override fun load(): Long? = null
    override fun save(startedAtMillis: Long?) = Unit
  }
}

/** [RainFollowMemory] su `SharedPreferences` privati: un solo numero, letto al primo uso (mai in avvio). */
class SharedPrefsRainFollowMemory(context: Context) : RainFollowMemory {
  private val prefs by lazy { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

  override fun load(): Long? = prefs.getLong(KEY_STARTED_AT, -1L).takeIf { it > 0L }

  override fun save(startedAtMillis: Long?) {
    prefs.edit().apply {
      if (startedAtMillis == null) remove(KEY_STARTED_AT) else putLong(KEY_STARTED_AT, startedAtMillis)
    }.apply()
  }

  override fun clearForWipe() {
    if (!prefs.edit().remove(KEY_STARTED_AT).commit()) throw IOException("Sessione pioggia non cancellata")
  }

  private companion object {
    const val PREFS = "rain_follow"
    const val KEY_STARTED_AT = "started_at"
  }
}

/**
 * Controller della sessione user-started «Segui la pioggia».
 * Non parte MAI da solo in background: solo dopo [start] esplicito da UI o azione notifica,
 * e si ferma su [stop], su `FluidNotifyEvent.Unfollowed` («Smetti di seguire»), su fine episodio,
 * su wipe remoto (`onWipe`) o, al piu' tardi, dopo [MAX_SESSION_MILLIS].
 */
class RainFollowController(
  private val sinkProvider: () -> FluidLiveUpdateSink?,
  private val texts: NotificationTexts,
  private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
  private val wallClock: () -> Long = System::currentTimeMillis,
  private val memory: RainFollowMemory = RainFollowMemory.None,
  /**
   * Dove gira ogni chiamata al sink. In produzione ogni chiamata va in coda sul main, accodata sotto
   * [lock]: l'ordine in cui l'engine le esegue e' quello deciso qui.
   *
   * Nata per la R36, il cui `onMain` eseguiva subito una chiamata dal main e scavalcava una
   * pubblicazione del ciclo gia' in coda da un altro thread (un «Smetti di seguire» riaccendeva la
   * notifica a sessione chiusa; segnalato come FW-14). Dalla R37 l'engine rispetta l'ordine d'arrivo
   * fra main e altri thread, purche' la prima chiamata sia tornata prima della seconda: qui lo e'
   * sempre, perche' le chiamate partono sotto [lock]. La coda resta per scelta, non per ripiego:
   * tiene l'ordine in un posto solo dell'app senza dipendere dal conteggio interno dell'engine, non
   * fa girare il lavoro dell'engine (e il `NotificationManager`) col [lock] preso sul main mentre il
   * ciclo lo aspetta, ed e' compatibile con la R37 (un blocco dell'app che gira sul main trova la
   * coda dell'engine vuota e va subito, o si mette dietro a cio' che un altro thread ha gia' chiesto).
   */
  private val sinkQueue: (() -> Unit) -> Unit = { it() },
  private val inTray: () -> Boolean? = { null },
  private val cancelPrevious: () -> Unit = {},
) {
  constructor(
    context: Context,
    texts: NotificationTexts,
    memory: RainFollowMemory = SharedPrefsRainFollowMemory(context),
  ) : this(
    sinkProvider = liveSinkOf(context.applicationContext),
    texts = texts,
    memory = memory,
    sinkQueue = mainQueue(),
    inTray = {
      context.getSystemService(NotificationManager::class.java)?.activeNotifications?.any {
        it.tag == LIVE_TAG && it.id == LIVE_NOTIFICATION_ID
      }
    },
    cancelPrevious = { context.getSystemService(NotificationManager::class.java)?.cancel(LIVE_TAG, LIVE_NOTIFICATION_ID) },
  )

  private val lock = Any()
  private var restored = false
  private var inherited = false
  private var startedAtMillis: Long? = null
  private val _following = MutableStateFlow(false)
  val following: StateFlow<Boolean> = _following.asStateFlow()

  /** Vero se l'utente ha avviato la sessione e non e' ancora scaduta. Una sessione scaduta si chiude qui. */
  fun isFollowing(): Boolean = synchronized(lock) {
    restoreLocked()
    val since = startedAtMillis ?: return false
    // Una sessione cominciata «domani» e' di quando il telefono era avanti: durerebbe fino ad allora.
    if (wallClock() - since in -DataAge.CLOCK_SKEW_MILLIS until MAX_SESSION_MILLIS) return true
    startedAtMillis = null
    memory.save(null)
    _following.value = false
    removeLive()
    false
  }

  /** Avviato esplicitamente dall'utente (tasto «Segui la pioggia»). */
  fun start(snapshot: RainFollowSnapshot) {
    synchronized(lock) {
      restored = true
      val now = wallClock()
      startedAtMillis = now
      memory.save(now)
      _following.value = true
      publishSnapshot(snapshot)
    }
  }

  /**
   * Aggiorna il Live Update SOLO se la sessione e' gia' stata avviata dall'utente. Controllo e
   * pubblicazione stanno sotto lo stesso lucchetto di [stop]/[close]: un wipe o «Smetti di seguire»
   * arrivati in mezzo non possono far ripubblicare una notifica che nessuno toglierebbe piu'.
   */
  fun updateIfFollowing(snapshot: RainFollowSnapshot) {
    if (!isFollowing()) return
    synchronized(lock) {
      if (startedAtMillis == null) return
      publishSnapshot(snapshot)
    }
  }

  /** Chiude la sessione al termine naturale della pioggia, con un breve esito. */
  fun finishEpisode() {
    synchronized(lock) {
      if (!close()) return
      // L'engine non conosce ancora la notifica pubblicata dal processo precedente.
      if (inherited) return removeLive()
      val outcome = FluidLiveOutcome.succeeded(texts.liveRainFinished())
      onSink { finish(RainFollowLiveBuilder.LIVE_ID, outcome) }
    }
  }

  /** Chiude la sessione in silenzio (stop manuale, wipe). Toglie la notifica anche se la memoria era gia' vuota. */
  fun stop() {
    synchronized(lock) {
      close()
      removeLive()
    }
  }

  /**
   * Chiamato da `FluidNotifyConfig.onEvent` su `FluidNotifyEvent.Unfollowed` o `LiveDismissed`. La
   * rimozione esplicita, accodata dopo ogni pubblicazione gia' decisa, copre un aggiornamento del
   * ciclo partito un attimo prima dell'evento.
   */
  fun onUnfollowedOrDismissed(liveId: String) {
    if (liveId != RainFollowLiveBuilder.LIVE_ID) return
    synchronized(lock) {
      close()
      removeLive()
    }
  }

  fun onWipe() {
    synchronized(lock) {
      restored = true
      startedAtMillis = null
      _following.value = false
      try {
        memory.clearForWipe()
      } finally {
        // Anche quella del processo di prima, che l'engine non conosce.
        inherited = true
        removeLive()
      }
    }
  }

  /** Vero se c'era una sessione aperta da chiudere. */
  private fun close(): Boolean = synchronized(lock) {
    restoreLocked()
    val wasOpen = startedAtMillis != null
    startedAtMillis = null
    memory.save(null)
    _following.value = false
    wasOpen
  }

  private fun restoreLocked() {
    if (!restored) {
      restored = true
      startedAtMillis = runCatching { memory.load() }.getOrNull()
      inherited = startedAtMillis != null
    }
    // Finche' la notifica e' quella del processo di prima, «Smetti di seguire» la toglie senza richiamare l'app.
    if (inherited && runCatching { inTray() }.getOrNull() == false) {
      startedAtMillis = null
      inherited = false
      memory.save(null)
    }
    _following.value = startedAtMillis != null
  }

  private fun removeLive() {
    if (inherited) {
      runCatching { sinkQueue { runCatching { cancelPrevious() } } }
      inherited = false
    }
    onSink { remove(RainFollowLiveBuilder.LIVE_ID) }
  }

  private fun publishSnapshot(snapshot: RainFollowSnapshot) {
    val eta = snapshot.etaMinutes?.coerceIn(1, 180)
    val line = when (snapshot.stage) {
      RainFollowStage.APPROACHING -> eta?.let { texts.liveRainApproaching(it) } ?: texts.liveRainApproachingSoon()
      RainFollowStage.POSSIBLE -> texts.liveRainPossible()
      RainFollowStage.EXPECTED -> eta?.let { texts.liveRainExpected(it) } ?: texts.liveRainExpectedNoEta()
      RainFollowStage.RAINING -> eta?.let { texts.liveRainOngoing(it) } ?: texts.liveRainOngoingNoEta()
      RainFollowStage.CLEARING -> texts.liveRainClearing()
    }
    val update = RainFollowLiveBuilder.build(
      snapshot = snapshot,
      title = texts.liveRainTitle(),
      text = line,
      nowElapsedMillis = elapsedClock(),
    )
    inherited = false
    onSink { publish(update) }
  }

  /** Accoda [action] sul sink: chiamare sotto [lock], cosi' l'ordine della coda e' quello logico. */
  private fun onSink(action: FluidLiveUpdateSink.() -> Unit) {
    runCatching { sinkQueue { runCatching { sinkProvider()?.action() } } }
  }

  companion object {
    // Identita' usata da FluidLiveUpdates anche quando non ha piu' la sessione in memoria.
    private const val LIVE_TAG = "fluid.live/" + RainFollowLiveBuilder.LIVE_ID
    private const val LIVE_NOTIFICATION_ID = 0x5F1D

    /** Una pioggia si segue per ore, non per giorni: oltre questo la sessione si chiude da sola. */
    const val MAX_SESSION_MILLIS: Long = 6 * 3_600_000L
  }
}

/**
 * Il sink delle attivita' vive di `engine-notify`, letto a ogni uso (l'engine puo' non essere ancora
 * installato al primo tocco). Funzione di file e non lambda nel costruttore secondario: li' `runCatching`
 * si risolverebbe sull'istanza non ancora costruita.
 */
/**
 * La coda del main thread: anche dal main si accoda, per restare dietro alle chiamate gia' in coda.
 * Compatibile con l'`onMain` della R37 (FW-14), che rispetta lo stesso ordine d'arrivo.
 */
private fun mainQueue(): (() -> Unit) -> Unit {
  val handler = Handler(Looper.getMainLooper())
  return { block -> if (!handler.post(block)) throw IOException("Coda delle notifiche chiusa") }
}

private fun liveSinkOf(appContext: Context): () -> FluidLiveUpdateSink? = {
  try {
    FluidNotify.get(appContext).liveUpdates
  } catch (_: Exception) {
    null
  }
}
