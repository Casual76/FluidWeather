package dev.pampa.fluidweather.wear

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.work.ExistingWorkPolicy
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.pampai.StorageGuardToken
import dev.pampa.fluidweather.core.cycle.GpsCycle
import dev.pampa.fluidweather.core.cycle.PointSource
import dev.pampa.fluidweather.core.cycle.ResolvedPoint
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.core.weather.withWeatherWipeEpoch
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRefreshBus
import dev.pampa.fluidweather.feature.appwidget.widgetRefreshTriggers
import dev.pampa.fluidweather.strings.sourceLine
import dev.pampa.fluidweather.wear.contract.WatchWeather
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Segue il bus dei widget, senza dipendere dalla presenza di un widget né dal suo posto. */
internal class WatchPhone(
  private val context: Context,
  private val graph: AppGraph,
  transport: WatchPayloadTransport? = null,
  private val clock: () -> Long = System::currentTimeMillis,
  private val scope: CoroutineScope = graph.applicationScope,
  private val captureToken: suspend () -> StorageGuardToken? = { graph.captureStorageGuardToken() },
  private val validToken: (StorageGuardToken) -> Boolean = graph::isStorageGuardTokenValid,
  private val manual: suspend (suspend () -> GpsCycle?) -> GpsCycle? = { graph.backgroundCycle.manualGps(it) },
  private val uptime: () -> Long = SystemClock::elapsedRealtime,
) : PhoneWatch {
  val archive = WatchArchive(context.noBackupFilesDir)
  private val sender = transport ?: DataLayerWatchTransport(context)
  // L'assenza momentanea di nodi nasconde la riga ma non interrompe la raccolta
  // già attiva. Per quella serve la conferma del listener della capability.
  private val state = MutableStateFlow(WatchStatus.NONE)
  private val observer = MutableStateFlow(WatchStatus.NONE)
  val status = state.asStateFlow()
  private val publisher = WatchPublisher(archive, sender) {
    // Il lavoro vale anche a processo morto. Quello che c'è può stare finendo e non rileggere il segnale: lo sostituisce.
    runCatching { scheduleWatchWithdrawal(context, ExistingWorkPolicy.REPLACE) }
    afterWipe()
  }
  private val detection = Mutex()
  private val updates = Mutex()
  private val firstContact = Mutex()
  @Volatile private var last: GpsCycle? = null
  /** L'ultimo giro che sapeva dov'era: vale ancora, coi suoi controlli, se quello dopo non trova la posizione. */
  @Volatile private var located: GpsCycle? = null
  private var deferred: Job? = null
  @Volatile private var searchedGeneration: Long? = null
  @Volatile private var failed = Failed()

  override fun install() {
    scope.launch(Dispatchers.IO) {
      afterWipe()
      if (archive.known()) observer.value = WatchStatus.INSTALLED
      launch {
        observer.collectLatest { watch ->
          if (watch != WatchStatus.INSTALLED) return@collectLatest
          // Durante il wipe la generazione è dispari. Un polso noto può invece tornare
          // raggiungibile a generazione invariata, anche dopo un avvio in sfondo.
          combine(graph.wipeGuard.generationFlow, FluidDeviceConditions.state, state) { generation, device, found ->
            if (generation % 2L == 0L && device.online) generation to found else null
          }.distinctUntilChanged().filterNotNull().collect { startFirstContact() }
        }
      }
      followWatch(
        observer, graph.backgroundCycle.gpsUpdates,
        running = { graph.backgroundCycle.running || firstContact.isLocked },
        sources = {
          listOf(
            graph.lastFixStore.fixes,
            graph.latestActivityStore.latest.map { graph.latestActivityStore.lastInTransitMillis() }.distinctUntilChanged(),
            graph.notificationSettingsStore.settings.map { it.officialAlerts }.distinctUntilChanged(),
          )
        },
        publish = {
          // Il primo segnale del bus alla scoperta del polso può precedere il giro della Home.
          if (publisher.hasDeliveredWeather() ||
            ((it != null || last != null) && graph.locationProvider.hasPermission() && graph.onboardingStore.done.first())) {
            update(it)
          }
        },
      )
    }
  }

  /** [announced] dice che cosa riporta l'evento della capability, null per una ricerca chiesta da noi. */
  suspend fun detect(announced: Boolean? = null): Unit = detection.withLock {
    if (announced == false) {
      // Un evento con insieme vuoto resta valido anche se la lettura dei nodi fallisce.
      observer.value = WatchStatus.NONE
      withContext(Dispatchers.IO) { runCatching { archive.remember(false) } }
    }
    val generation = archive.generation
    val result = try {
      sender.status()
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      // Un timeout non dimostra l’assenza del polso, e non smentisce un evento che ne elenca uno.
      if (announced != true) {
        searchedGeneration = null
        state.value = WatchStatus.NONE
        return@withLock
      }
      WatchStatus.INSTALLED
    }
    state.value = result
    searchedGeneration = generation
    if (result == WatchStatus.INSTALLED) {
      observer.value = result
      withContext(Dispatchers.IO) { runCatching { archive.remember(true) } }
    }
  }

  /** Uscire dalla Home interrompe solo l’attesa dell’Activity. */
  override suspend fun foreground() = startFirstContact().join()

  private fun startFirstContact(): Job {
    val generation = archive.generation
    return scope.launch(Dispatchers.IO) {
      var closed = 0
      var waited: Failed? = null
      while (true) {
        val next = firstContact.withLock { tryFirstContact(generation) }
        when {
          // Dopo il wipe di un cambio di account la generazione è già pari, ma l'archivio si riapre poco dopo.
          // Lo stesso vale per i dati di un altro dispositivo applicati durante il giro.
          next == FirstContact.CLOSED && closed < CLOSED_RETRIES -> delay(CLOSED_MILLIS shl closed++)
          // Finita una pausa basta un giro. Se l'ha già fatto un altro, chi aspettava lascia perdere.
          next == FirstContact.PAUSED && (waited == null || waited === failed) -> {
            waited = failed
            delay(failed.remaining(generation))
          }
          else -> return@launch
        }
      }
    }
  }

  private enum class FirstContact { DONE, CLOSED, PAUSED }

  private suspend fun tryFirstContact(generation: Long): FirstContact {
    if (generation != archive.generation || publisher.hasDeliveredWeather()) return FirstContact.DONE
    if (searchedGeneration == generation && state.value != WatchStatus.INSTALLED) return FirstContact.DONE
    return try {
      withWeatherWipeEpoch(graph.wipeGuard) { origin ->
        val epoch = requireNotNull(origin)
        if (generation != archive.generation || !graph.locationProvider.hasPermission() ||
          !graph.onboardingStore.done.first()) return@withWeatherWipeEpoch FirstContact.DONE
        val token = captureToken() ?: return@withWeatherWipeEpoch FirstContact.CLOSED
        if (searchedGeneration != generation) detect()
        epoch.checkCurrent()
        if (!validToken(token)) return@withWeatherWipeEpoch FirstContact.CLOSED
        if (state.value != WatchStatus.INSTALLED || !FluidDeviceConditions.current.online ||
          !graph.locationProvider.hasPermission()) return@withWeatherWipeEpoch FirstContact.DONE
        // Se il giro è riuscito ma l'invio no, basta rispedire. Se mancava il meteo non cambia nulla e non parte nulla.
        val paused = failed.remaining(generation) > 0
        val cycle = if (paused) reusable(epoch.observed) else {
          // Un giro offline recente può avere solo il fix. Riusa soltanto un giro
          // finito durante l’attesa del mutex, nella stessa generazione.
          val before = last
          try {
            manual {
              epoch.checkCurrent()
              if (last !== before) reusable(epoch.observed) else null
            }
          } finally {
            // Fino alla consegna il giro è andato a vuoto, anche se si interrompe.
            failed = failed.next(generation)
          }
        }
        epoch.checkCurrent()
        if (cycle != null && validToken(token) && graph.locationProvider.hasPermission()) update(cycle)
        when {
          publisher.hasDeliveredWeather() -> FirstContact.DONE
          // Anche update ricontrolla l'archivio, che può chiudersi mentre compone.
          !validToken(token) -> FirstContact.CLOSED
          paused -> FirstContact.PAUSED
          else -> FirstContact.DONE
        }
      }
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      FirstContact.DONE
    }
  }

  /** Con il server fermo ogni rientro o ritorno della rete costerebbe un giro GPS. La pausa cresce a ogni giro a vuoto. */
  private inner class Failed(val generation: Long = -1, val count: Int = 0, val at: Long = 0) {
    private val pause = minOf(PAUSE_MILLIS shl (count - 1).coerceIn(0, 4), MAX_PAUSE_MILLIS)

    fun next(current: Long) = Failed(current, if (current == generation) count + 1 else 1, uptime())

    fun remaining(current: Long) =
      if (count == 0 || current != generation) 0 else (at + pause - uptime()).coerceAtLeast(0)
  }

  suspend fun refresh(id: String) {
    withWeatherWipeEpoch(graph.wipeGuard) { epoch ->
      runWatchRefresh(archive, id, clock, sender) {
        epoch?.checkCurrent()
        observer.value = WatchStatus.INSTALLED
        state.value = WatchStatus.INSTALLED
        withContext(Dispatchers.IO) { runCatching { archive.remember(true) } }
        val recent = reusable(epoch?.observed) ?: manual { reusable(epoch?.observed) }
        epoch?.checkCurrent()
        recent?.let { update(it, force = true) }
      }
    }
  }

  private suspend fun reusable(observed: Long?): GpsCycle? {
    val recent = last ?: return null
    val point = recent.point ?: return null
    val now = clock()
    if (recent.generation != observed || now - recent.startedAtMillis !in 0 until REUSE_MILLIS) return null
    val fix = storedPoint(now) ?: return null
    if (haversineKm(point.latitude, point.longitude, fix.latitude, fix.longitude) > 2.0) return null
    return recent
  }

  /** Anche senza osservatori il ciclo aggiorna questo solo riferimento. Nessuna lettura
   * di file, composizione o chiamata al Data Layer nel percorso del ciclo. */
  override fun rememberGps(cycle: GpsCycle) = synchronized(archive) {
    if (cycle.generation == graph.wipeGuard.generation()) keep(cycle)
  }

  private fun keep(cycle: GpsCycle) {
    last = cycle
    if (cycle.point != null) located = cycle
  }

  /** Sotto DataWipeGuard solo stato locale. Non si prende il mutex di put/delete. */
  override suspend fun clear() = withContext(Dispatchers.IO) {
    synchronized(archive) {
      last = null
      located = null
      deferred?.cancel()
      deferred = null
      archive.clear()
    }
  }

  /** Chiamata ad archivio sbloccato, anche durante il recupero a freddo. */
  override fun afterWipe() {
    if (!archive.needsWithdrawal()) return
    scope.launch(Dispatchers.IO) {
      if (!retryWithdrawal()) {
        // Il segnale rimane su disco anche se non si riesce a registrare il lavoro.
        runCatching { scheduleWatchWithdrawal(context) }
      }
    }
  }

  @Composable override fun SettingsRow() = WatchSettingsRow(this)

  suspend fun retryWithdrawal(): Boolean = publisher.retryWithdrawal()

  internal suspend fun update(cycle: GpsCycle? = null, force: Boolean = false): Unit = updates.withLock {
    if (observer.value != WatchStatus.INSTALLED) return@withLock
    val previous = last
    val job = currentCoroutineContext()[Job]
    val generation = archive.generation
    val (weather, hasGpsCycle) = try {
      val token = captureToken() ?: return@withLock
      withWeatherWipeEpoch(graph.wipeGuard) { origin ->
        val epoch = requireNotNull(origin)
        val data = compose(cycle, epoch.observed, asked = force) ?: return@withWeatherWipeEpoch null
        epoch.checkCurrent()
        check(validToken(token))
        data
      }
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      // Una notifica malformata non cancella il timer. Se è proprio il timer
      // ad aver fallito, conserva la modifica e riprova fra un minuto.
      synchronized(archive) {
        if (generation == archive.generation && job != null && deferred == job) defer(60_000L)
      }
      null
    } ?: return@withLock

    synchronized(archive) {
      if (generation != archive.generation) return@withLock
      if (cycle != null && last === previous) keep(cycle)
    }
    val wait = publisher.update(connected = true, force = force,
      newCycle = hasGpsCycle && weather.locationAvailable, generation = generation) { weather }
    synchronized(archive) {
      if (generation != archive.generation) return@withLock
      if (deferred != job) deferred?.cancel()
      if (wait != null) defer(wait) else deferred = null
    }
  }

  private fun defer(wait: Long) {
    deferred = scope.launch {
      delay(wait)
      update()
    }
  }

  private suspend fun storedPoint(now: Long) = graph.storedGps(now)

  private data class Composed(val weather: WatchWeather, val hasGpsCycle: Boolean)

  private suspend fun compose(cycle: GpsCycle?, observed: Long, asked: Boolean): Composed? {
    // Un wipe può essersi concluso fra la consegna del giro e la cattura del token.
    if (cycle != null && cycle.generation != observed) return null
    val now = clock()
    val permitted = graph.locationProvider.hasPermission()
    val current = if (cycle != null) cycle.point?.takeIf { permitted } else storedPoint(now)
    // Il fix non è arrivato, ma il permesso c'è e un'ultima posizione anche: il meteo già al polso resta
    // fino alla sua scadenza. Senza permesso, o a dati cancellati, si svuota.
    val lost = if (current == null && permitted && publisher.hasDeliveredWeather()) graph.lastFixStore.current() else null
    // Chi ha toccato «Aggiorna» aspetta una risposta: riceve lo stesso meteo, con il suo posto e la sua ora, e il perché.
    if (lost != null && !asked) return null
    val point = current ?: lost?.let { ResolvedPoint(WeatherSnapshot.GPS_KEY, it.latitude, it.longitude, PointSource.LAST_FIX) }
    // Senza posizione vale ancora l'ultimo controllo fatto lì: un tocco non deve togliere dal polso un'allerta in vigore.
    val result = if (lost != null) located?.takeIf { it.generation == observed } else cycle ?: last?.takeIf { it.generation == observed }
    // A processo freddo il primo segnale del bus non ha né verdetto né controllo CAP.
    // Mantieni l'istantanea già consegnata, salvo la perdita della posizione.
    if (result == null && point != null && !archive.stamp().isNullOrBlank()) return null
    val gps = graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)
    val recent = result?.takeIf {
      val previous = it.point
      point != null && previous != null &&
        haversineKm(point.latitude, point.longitude, previous.latitude, previous.longitude) <= 2.0
    }
    val alerts = when {
      !graph.notificationSettingsStore.current().officialAlerts -> WatchAlerts.Off
      recent == null || recent.alerts.coverage == AlertCoverage.OFF -> WatchAlerts.Unavailable
      else -> WatchAlerts.from(recent.alerts, recent.cadenceMillis)
    }
    val brief = if (gps != null && point != null && gps.distanceKmTo(point.latitude, point.longitude) <= 2.0) {
      graph.weatherBriefService.cachedBrief(Place.gps(), GeoPoint(gps.latitude, gps.longitude), gps)
    } else null
    val weather = WatchWeatherComposer.compose(
      snapshot = gps, nowcast = recent?.nowcast, alerts = alerts, units = graph.unitsStore.current(),
      locationName = recent?.locality ?: point?.let { graph.placeContextResolver.resolve(it.latitude, it.longitude)?.locality },
      nowMillis = now, deviceZone = ZoneId.systemDefault(),
      languageTag = context.resources.configuration.locales[0].toLanguageTag(), point = point, brief = brief,
      alertSource = { alert, zone -> listOfNotNull(alert.sourceLine(context, zone), alert.sender).joinToString(" · ") },
    ).copy(positionMissed = lost != null)
    return Composed(weather, hasGpsCycle = recent != null)
  }

  private companion object {
    // I tiri ravvicinati riusano lo stesso giro, sempre entro il passo di campionamento più breve.
    const val REUSE_MILLIS = 3 * 60_000L
    const val PAUSE_MILLIS = 60_000L
    const val MAX_PAUSE_MILLIS = 15 * 60_000L
    // Da un quarto di secondo a mezzo minuto, un minuto in tutto.
    const val CLOSED_MILLIS = 250L
    const val CLOSED_RETRIES = 8
  }
}

/** I segnali intermedi di un giro (nuovo fix, scrittura della previsione) non devono
 * consumare l'invio prima del verdetto e del controllo delle allerte. */
internal suspend fun followWatch(
  status: StateFlow<WatchStatus>,
  cycles: Flow<GpsCycle>,
  running: () -> Boolean,
  sources: () -> List<Flow<*>>,
  publish: suspend (GpsCycle?) -> Unit,
) {
  status.collectLatest { current ->
    if (current != WatchStatus.INSTALLED) return@collectLatest
    coroutineScope {
      launch { cycles.collect { publish(it) } }
      widgetRefreshTriggers(
        AppWidgetRefreshBus.revision, AppWidgetRefreshBus.barometerRevision, *sources().toTypedArray(),
      ).conflate().collect { if (!running()) publish(null) }
    }
  }
}
