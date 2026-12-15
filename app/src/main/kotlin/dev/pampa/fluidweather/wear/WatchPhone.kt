package dev.pampa.fluidweather.wear

import android.content.Context
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.GpsCycle
import dev.pampa.fluidweather.core.cycle.resolveStoredGps
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.core.weather.withWeatherWipeEpoch
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRefreshBus
import dev.pampa.fluidweather.feature.appwidget.widgetRefreshTriggers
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
) {
  val archive = WatchArchive(context.noBackupFilesDir)
  private val sender = transport ?: DataLayerWatchTransport(context)
  private val state = MutableStateFlow(WatchStatus.NONE)
  val status = state.asStateFlow()
  private val publisher = WatchPublisher(archive, sender) { state.value = WatchStatus.NONE }
  private val updates = Mutex()
  @Volatile private var last: GpsCycle? = null
  private var deferred: Job? = null

  /** Il primo contatto arriva dal manifest, dalla pagina Impostazioni o da «aggiorna».
   * Un telefono senza orologio non interroga Play services a ogni avvio o passata. */
  fun install() {
    graph.applicationScope.launch(Dispatchers.IO) {
      publisher.retryWithdrawal()
      if (archive.known()) detect()
      followWatch(
        status, graph.backgroundCycle.gpsUpdates,
        running = { graph.backgroundCycle.running },
        sources = {
          listOf(
            graph.lastFixStore.fixes,
            graph.latestActivityStore.latest.map { graph.latestActivityStore.lastInTransitMillis() }.distinctUntilChanged(),
            graph.notificationSettingsStore.settings.map { it.officialAlerts }.distinctUntilChanged(),
          )
        },
        publish = { update(it) },
      )
    }
  }

  suspend fun detect() {
    state.value = try {
      sender.status()
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      WatchStatus.NONE
    }
  }

  suspend fun refresh(id: String) {
    withWeatherWipeEpoch(graph.wipeGuard) { epoch ->
      runWatchRefresh(archive, id, System::currentTimeMillis, sender) {
        epoch?.checkCurrent()
        state.value = WatchStatus.INSTALLED
        val outcome = graph.backgroundCycle.run(CycleTrigger.MANUAL, gpsOnly = true)
        epoch?.checkCurrent()
        outcome.gps?.let { update(it, force = true) }
      }
    }
  }

  suspend fun clear() = withContext(Dispatchers.IO) {
    last = null
    publisher.clear()
  }

  private suspend fun update(cycle: GpsCycle? = null, force: Boolean = false): Unit = updates.withLock {
    val connected = status.value == WatchStatus.INSTALLED
    if (!connected || (cycle != null && cycle.generation != graph.wipeGuard.generation())) return@withLock
    val token = runCatching { graph.captureStorageGuardToken() }.getOrNull() ?: return@withLock
    if (cycle != null) last = cycle
    val wait = publisher.update(connected, force, newCycle = cycle?.point != null) {
      withWeatherWipeEpoch(graph.wipeGuard) { epoch ->
        val weather = compose(cycle)
        epoch?.checkCurrent()
        check(graph.isStorageGuardTokenValid(token))
        weather
      }
    }
    if (deferred != currentCoroutineContext()[Job]) deferred?.cancel()
    deferred = wait?.let {
      graph.applicationScope.launch(Dispatchers.IO) {
        delay(it)
        update()
      }
    }
  }

  private suspend fun compose(cycle: GpsCycle?): WatchWeather {
    val now = System.currentTimeMillis()
    val permitted = graph.locationProvider.hasPermission()
    val point = if (cycle != null) cycle.point?.takeIf { permitted } else {
      resolveStoredGps(now, permitted, graph.lastFixStore.current(), graph.latestActivityStore.lastInTransitMillis())
    }
    val gps = graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)
    val recent = last?.takeIf { result ->
      val previous = result.point
      result.generation == graph.wipeGuard.generation() && point != null && previous != null &&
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
    return WatchWeatherComposer.compose(
      snapshot = gps, nowcast = recent?.nowcast, alerts = alerts, units = graph.unitsStore.current(),
      locationName = recent?.locality ?: point?.let { graph.placeContextResolver.resolve(it.latitude, it.longitude)?.locality },
      nowMillis = now, deviceZone = ZoneId.systemDefault(),
      languageTag = context.resources.configuration.locales[0].toLanguageTag(), point = point, brief = brief,
    )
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
