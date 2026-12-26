package dev.pampa.fluidweather.core.cycle

import android.content.Context
import android.location.Address
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RainEventStore
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.model.WeatherBriefPresentation
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.hourAround
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.model.todayRange
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.Movement
import dev.pampa.fluidweather.core.sensor.PhoneGeocoder
import dev.pampa.fluidweather.core.sensor.movement
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.LocalPrecipitationEvaluator
import dev.pampa.fluidweather.core.weather.MeteoalarmFeeds
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.RoutineWindowEvaluator
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherWipeEpoch
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.withWeatherWipeEpoch
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationMath
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** I segnaposto non certificano mai un controllo, nemmeno con un elenco vuoto. */
internal suspend fun cycleAlerts(enabled: Boolean, resolve: suspend () -> CapResolution?): CapResolution {
  if (!enabled) return CapResolution(emptyList(), coverage = AlertCoverage.OFF)
  return try {
    resolve()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  } ?: CapResolution(emptyList())
}

/** Chi ha chiesto il giro: ogni innesco ha il suo appetito di rete e di GPS. */
enum class CycleTrigger { SAMPLING_PASS, SURVEILLANCE_TICK, DAILY_SUMMARY, MANUAL }

/** Le notifiche che l'app in primo piano mostra come banner invece che in tendina. */
class InAppAlertBus {
  private val presenter = AtomicReference<((AppNotification) -> Deferred<Boolean>)?>(null)

  internal val ready: Boolean get() = presenter.get() != null

  /** L'attesa appartiene alla schermata: se esce prima del primo fotogramma, resta la tendina. */
  suspend fun listen(show: suspend (AppNotification) -> Boolean): Nothing = supervisorScope {
    val present: (AppNotification) -> Deferred<Boolean> = { alert -> async { show(alert) } }
    presenter.set(present)
    try {
      awaitCancellation()
    } finally {
      presenter.compareAndSet(present, null)
    }
  }

  suspend fun emit(notification: AppNotification): Boolean {
    val showing = presenter.get()?.invoke(notification) ?: return false
    return try {
      // Un altro banner o una finestra senza fuoco non devono fermare il giro.
      withTimeoutOrNull(1_500L) { showing.await() } == true
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      false
    } finally {
      showing.cancel()
    }
  }
}

/** Se l'app e' davanti agli occhi dell'utente: lo dice l'Activity, lo legge il ciclo. */
class AppVisibility {
  private val state = MutableStateFlow(false)
  val inForeground: StateFlow<Boolean> = state
  fun set(visible: Boolean) {
    state.value = visible
  }
}

/** Il paese e i nomi d'area di un punto, dal geocoder del telefono: servono alle allerte ufficiali. */
data class PlaceContext(
  val countryCode: String?,
  /** I nomi d'area nella lingua del paese ([MeteoalarmFeeds.areaCandidates]): vuoto se il geocoder non li ha dati. */
  val areaCandidates: List<String>,
  /** Il nome da mostrare, nella lingua del telefono. */
  val locality: String?,
)

class PlaceContextResolver(
  private val lookup: (latitude: Double, longitude: Double, locale: Locale) -> Address?,
) {

  constructor(context: Context) : this({ latitude, longitude, locale ->
    PhoneGeocoder.address(context, latitude, longitude, locale)
  })

  private val cache = mutableMapOf<String, PlaceContext>()

  suspend fun resolve(latitude: Double, longitude: Double): PlaceContext? {
    val phone = Locale.getDefault()
    val key = "%.2f,%.2f,%s".format(Locale.ROOT, latitude, longitude, phone.language)
    synchronized(cache) { cache[key] }?.let { return it }
    suspend fun ask(locale: Locale) = withContext(Dispatchers.IO) {
      runCatching { lookup(latitude, longitude, locale) }.getOrNull()
    }
    val shown = ask(phone) ?: return null
    // Il feed scrive «Toscana», un telefono in inglese «Tuscany»: i nomi si chiedono come li scrive il feed.
    val language = shown.countryCode?.let(MeteoalarmFeeds::areaLanguage)
    val area = if (language == null || language == phone.language) shown else ask(Locale(language, shown.countryCode))
    val result = PlaceContext(
      countryCode = shown.countryCode,
      areaCandidates = MeteoalarmFeeds.areaCandidates(shown.countryCode, area?.adminArea, area?.subAdminArea, area?.locality, latitude, longitude),
      locality = shown.locality ?: shown.subAdminArea ?: shown.adminArea,
    )
    // Senza i nomi d'area si riprova al prossimo giro.
    if (area != null) synchronized(cache) {
      if (cache.size > 32) cache.clear()
      cache[key] = result
    }
    return result
  }
}

/** Esito locale per chi segue il telefono anche se in Home è aperta una città salvata.
 * Punto assente anche quando il ciclo normale ha potuto lavorare su una città di ripiego. */
data class GpsCycle(
  val generation: Long?,
  val point: ResolvedPoint? = null,
  val locality: String? = null,
  val nowcast: NowcastSnapshot? = null,
  val alerts: CapResolution = CapResolution(emptyList()),
  val cadenceMillis: Long = 0L,
  val startedAtMillis: Long = 0L,
)

/** Com'e' andata: per la diagnostica e per i test del ciclo. */
data class CycleOutcome(
  val note: String,
  val snapshot: WeatherSnapshot?,
  val verdict: NowcastVerdict?,
  val delivered: List<AppNotification>,
  /** Anche una localita' salvata senza GPS e senza meteo e' un posto per cui riprovare. */
  val hasPlace: Boolean,
  val gps: GpsCycle? = null,
  /** Il riepilogo di oggi manca ancora: senza dati si ritenta, senza permesso si aspetta Android. */
  val summaryMissing: Boolean = false,
  val summaryBlocked: Boolean = false,
)

/**
 * Il ciclo in background: a ogni passata del barometro (e a ogni minuto di sorveglianza) il
 * meteo si rinfresca, il verdetto si ricalcola e le notifiche escono. E' il "ritmo del
 * barometro" chiesto sul telefono il 2026-09-02: la home trova l'istantanea gia' pronta.
 *
 * Un mutex serializza le passate: worker, allarme esatto e servizio di sorveglianza possono
 * arrivare insieme, e due giri paralleli sullo stesso registro si contraddirebbero.
 */
class BackgroundCycle(
  private val locationProvider: LocationProvider,
  private val savedLocations: SavedLocationsRepository,
  private val refresher: WeatherSnapshotRefresher,
  private val pressureRepository: PressureRepository,
  private val cleaningPipeline: CleaningPipeline,
  private val calibrationStore: CalibrationStore,
  private val learningRepository: LearningRepository,
  private val samplingSettings: SamplingSettingsStore,
  private val notificationSettings: NotificationSettingsStore,
  private val ledgerStore: NotificationLedgerStore,
  private val nowcastHistory: NowcastHistoryStore,
  /** Serve solo alla pulizia: la tabella delle verifiche non ha nessun altro che la sfoltisca. */
  private val verificationStore: RoomVerificationStore,
  private val nowcastUseCase: NowcastUseCase,
  /** L'ultimo fix e l'ultima volta in auto o in bici: decidono se il telefono e' ancora "qui". */
  private val lastFixStore: LastFixStore,
  private val latestActivityStore: LatestActivityStore,
  /** Serve solo alla pulizia delle verifiche della pioggia. */
  private val rainEventStore: RainEventStore,
  private val officialAlerts: OfficialAlertsClient,
  private val placeContext: PlaceContextResolver,
  private val notifier: SystemNotifier,
  private val inAppAlerts: InAppAlertBus,
  private val appVisibility: AppVisibility,
  private val texts: NotificationTexts,
  /** L'ora con cui gli archivi scadono; null = non si sa, e non si cancella niente. */
  private val expiryNow: () -> Long?,
  /** Rimette al loro posto le letture del barometro prese con l'ora sbagliata ([PressureRepository.redate]). */
  private val redateReadings: suspend () -> Unit = {},
  private val clock: () -> Long = System::currentTimeMillis,
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  /**
   * C'e' almeno un trasporto di rete acceso.
   *
   * Solo un risparmio, mai una dichiarazione: la UI non dira' mai "sei offline" per colpa di
   * questo. "C'e' un trasporto" non e' "i provider hanno risposto" — possono essere raggiungibili
   * e rispondere tutti 500, o limitare la frequenza, o essere bloccati da un firewall. Qui il
   * predicato e' volutamente il piu' stupido possibile (proprio niente acceso: modalita' aereo),
   * perche' cosi' un falso negativo e' impossibile e un falso positivo lo gestisce comunque il
   * giro che fallisce.
   *
   * Il default e' `true`: nessun test esistente cambia comportamento.
   */
  private val networkLikelyAvailable: () -> Boolean = { true },
  /**
   * Il lavoro che non ha fretta e non e' di nessun innesco in particolare: oggi il giudice della
   * pioggia e la climatologia del posto. Si chiama a ogni giro, dopo tutto il resto: chi la passa
   * e' responsabile di limitarsi (l'ora, e' un suo throttle persistito) — qui si limita solo
   * quanto puo' tenere il mutex.
   */
  private val afterCycle: suspend () -> Unit = {},
  /**
   * La ristima delle mappe di Platt, col tempo di adesso. Le regole (ogni sei ore, per versione, la
   * prova fuori campione) stanno in `PlattRefitPolicy` e nel `PlattRefitter` che il grafo passa
   * qui: il ciclo dice soltanto "e' un buon momento", non decide niente.
   */
  private val plattRefit: suspend (Long) -> Unit = {},
  /** Guardiano condiviso con `wipeAllData` / `wipeOnRemoteSignOut`: impedisce a un ciclo avviato prima del wipe di scrivere dopo. */
  private val wipeGuard: DataWipeGuard? = null,
  /** Nota opzionale di Aria (`AiAssistOrigin.Background`) per arricchire il riepilogo del mattino senza bloccarlo. */
  private val morningAriaEnricher: (suspend (AppNotification, Long) -> String?)? = null,
  /** Condizioni dispositivo (`EngineConditions` / `FluidDeviceConditions`) per la cadenza adattiva (Ondata 2b). */
  private val deviceConditions: () -> AdaptiveRefreshContext? = { null },
  /** Finestre di routine configurate dall'utente per gli avvisi contestuali in background (Ondata 2b). */
  private val routineWindowsProvider: (suspend () -> List<RoutineWindow>)? = null,
  /** Lettura radar opzionale per episodi pioggia 0–6 h e Live Update «Segui la pioggia». */
  private val radarReadingProvider: (suspend (Double, Double) -> RadarReading?)? = null,
  /** Controller user-started del Live Update Android 16 «Segui la pioggia» (aggiornato solo se gia' avviato). */
  private val rainFollowController: RainFollowController? = null,
  /** Solo memoria: registra il risultato prima di svegliare chi attende il mutex. */
  private val rememberGps: (GpsCycle) -> Unit = {},
) {

  private val mutex = Mutex()

  // Nessun replay di dati personali. I lettori non trattengono il mutex del ciclo.
  private val completed = MutableSharedFlow<GpsCycle>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  val gpsUpdates: SharedFlow<GpsCycle> = completed
  val running: Boolean get() = mutex.isLocked

  /**
   * Con gpsOnly il chiamante usa direttamente l'esito, senza un secondo segnale sul bus. [retry]: e' un nuovo tentativo di chi
   * l'ha gia' chiesto, non l'ora scelta dall'utente.
   */
  suspend fun run(trigger: CycleTrigger, gpsOnly: Boolean = false, retry: Boolean = false): CycleOutcome = mutex.withLock {
    runLocked(trigger, gpsOnly, retry)
  }

  /** Ricontrolla dopo la coda del ciclo e, se il giro va in rete, subito prima della consegna. */
  internal suspend fun runScheduledSummary(slot: SummarySlot, retry: Boolean, defer: suspend (Long) -> Unit): Boolean = mutex.withLock {
    val scheduled = slot.takeIf { it.atMillis > 0L }
    val generation = wipeGuard?.snapshotGeneration()
    val choice = notificationSettings.summaryChoice()
    if (!choice.settings.dailySummary) return@withLock false
    val ledger = ledgerStore.current()
    val now = clock()
    val zone = zone()
    if (scheduled != null && !scheduled.matches(choice, ledger.summaryEpochDay, now, zone)) return@withLock false
    val blocked = scheduled != null && scheduled.atMillis == ledger.summaryBlockedAtMillis
    val again = retry || blocked
    val bannerReady = appVisibility.inForeground.value && inAppAlerts.ready
    if (scheduled != null && (blocked || !bannerReady) && !notifier.canPostSummary()) {
      if (!blocked) {
        suspend fun remember() = ledgerStore.update { it.copy(summaryBlockedAtMillis = scheduled.atMillis) }
        if (wipeGuard == null || generation == null) remember() else wipeGuard.writeIfUnchanged(generation) { remember() }
      }
      return@withLock false
    }
    if (scheduled != null && again) {
      val delay = DailySummaryAlarm.retryDelay(choice, scheduled.atMillis, now, zone) ?: return@withLock false
      if (delay > 0L) {
        defer(delay)
        return@withLock false
      }
    }
    val result = runLocked(CycleTrigger.DAILY_SUMMARY, gpsOnly = false, retry = again, slot = scheduled)
    result.summaryMissing && !result.summaryBlocked
  }

  /** Durante l'attesa può essere finito proprio il giro che serviva al polso. */
  suspend fun manualGps(reuse: suspend () -> GpsCycle?): GpsCycle? = mutex.withLock {
    reuse() ?: runLocked(CycleTrigger.MANUAL, gpsOnly = true).gps
  }

  private suspend fun runLocked(trigger: CycleTrigger, gpsOnly: Boolean, retry: Boolean = false, slot: SummarySlot? = null): CycleOutcome =
    try {
      withWeatherWipeEpoch(wipeGuard) { epoch ->
        val outcome = runInEpoch(trigger, epoch, gpsOnly, retry, slot)
        epoch?.checkCurrent()
        outcome.gps?.let {
          rememberGps(it)
          if (!gpsOnly) completed.tryEmit(it)
        }
        // Per ultima, a notifiche consegnate; mai mentre il polso aspetta la risposta.
        if (!gpsOnly) pruneArchivesIfDue()
        outcome
      }
    } catch (_: WeatherWipeInvalidatedException) {
      CycleOutcome(texts.cycleNoPosition(), null, null, emptyList(), hasPlace = false)
    }

  private suspend fun runInEpoch(trigger: CycleTrigger, epoch: WeatherWipeEpoch?, gpsOnly: Boolean, retry: Boolean, slot: SummarySlot?): CycleOutcome {
    val now = clock()
    epoch?.checkCurrent()
    // Anche senza un posto: una sessione scaduta toglie la sua notifica solo se qualcuno la guarda.
    rainFollowController?.isFollowing()
    val point = resolvePoint(now, epoch, gpsOnly, asked = trigger == CycleTrigger.MANUAL)
    epoch?.checkCurrent()
    if (point == null) {
      val summaryMissing = trigger == CycleTrigger.DAILY_SUMMARY && notificationSettings.current().dailySummary &&
        ledgerStore.current().summaryEpochDay != Instant.ofEpochMilli(now).atZone(zone()).toLocalDate().toEpochDay()
      val outcome = CycleOutcome(
        texts.cycleNoPosition(), null, null, emptyList(), hasPlace = false, gps = GpsCycle(epoch?.observed), summaryMissing = summaryMissing,
      )
      // Il polso chiede solo «qui»: se manca, non vuol dire che manchino le localita' salvate.
      if (!gpsOnly) record(now, outcome, epoch)
      return outcome
    }
    val (key, latitude, longitude) = point

    // 1) Il giro meteo, ma solo se serve davvero: un'istantanea abbastanza giovane vale quanto
    // un giro nuovo, e costa zero. La soglia e' un fatto dei dati, non di chi ha chiamato
    // (vedi RefreshBudget), cosi' vale anche per i chiamanti che non esistono ancora. Ondata 2b:
    // la soglia si adatta a batteria/rete e al regime barico (alta pressione stabile 60-75 min,
    // fronte o pioggia 15 min).
    val cadenceMillis = samplingSettings.current().mode.cadenceMinutes * 60_000L
    val here = key == WeatherSnapshot.GPS_KEY
    val cached = refresher.fresh(key, latitude, longitude, maxAgeMillis = DataAge.SHOWABLE_AGE_MILLIS)
    // Il contesto costa una lettura del barometro e una pulizia: serve solo quando l'eta' della cache
    // cade dove le soglie adattive possono cambiare la risposta (fra il pavimento e il tetto).
    val cachedAge = cached?.ageMillis(now)
    val adaptiveCtx = if (cachedAge != null && cachedAge > RefreshBudget.MIN_REFRESH_INTERVAL_MILLIS &&
      cachedAge <= RefreshBudget.POWER_SAVE_CALM_INTERVAL_MILLIS
    ) {
      buildAdaptiveRefreshContext(here, now, cached)
    } else {
      null
    }
    val enough = RefreshBudget.enoughMillis(trigger, cadenceMillis, adaptiveCtx)
    epoch?.checkCurrent()
    val snapshot = when {
      cached != null && cached.ageMillis(now) <= enough -> cached
      // Senza nemmeno un trasporto acceso il giro fallirebbe dopo dieci timeout in parallelo.
      !networkLikelyAvailable() -> cached
      else -> try {
        refresher.refresh(key, latitude, longitude)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: cached
    }
    epoch?.checkCurrent()
    // Dopo la rete, che dice che ore sono davvero, e prima del verdetto, che quelle letture altrimenti non le vede.
    if (here) redateIfNeeded(epoch)

    // 2) Il verdetto locale (stadi 1-5) dal caso d'uso condiviso con la home (fase 19): barometro
    // pulito + contesto dell'opinione piu' completa; lo storico dei verdetti si scrive qui.
    //
    // **Solo se il punto e' dove sei.** Senza permesso di posizione il ciclo ripiega sulla prima
    // localita' salvata, e allora il barometro di questo telefono non parla di quel posto: un
    // verdetto calcolato li' sarebbe un'allerta per una citta' dove il sensore non c'e', e
    // finirebbe anche nello storico e nella classifica del benchmark.
    val nowcast = if (here) nowcastUseCase.evaluate(
      snapshot, now, calibrationProgress = null, record = true, pointLatitude = latitude, pointLongitude = longitude,
    ) else null
    val cleaning = nowcast?.cleaning
    val features = nowcast?.features
    val explanation = nowcast?.explanation
    val verdict = explanation?.verdict
    // L'iscrizione alla classifica pioggia e la riga dell'archivio da cui si impara non si fanno
    // piu' qui: le scrive il registratore dei giri (`LocalRoundRegistrar`), dal gancio del refresher,
    // con lo stesso istante del giro per il barometro, i provider e i riferimenti. Quando `refresh`
    // torna il giro e' gia' iscritto; qui resta quello che dipende dal verdetto di questo passo.
    val registeredNow = snapshot?.predictionsRegisteredAtMillis?.let { abs(now - it) < 5 * 60_000L } == true
    if (explanation != null && features != null && registeredNow) {
      refineCalibration(cleaning, snapshot, now, epoch)
    }
    epoch?.checkCurrent()
    // La ristima non dipende da questo verdetto ne' da questo giro: legata al giro iscritto adesso
    // saltava ogni volta che il ciclo non coincideva con un giro dei provider. Il passo di sei ore
    // e la versione li decide la politica, non il ciclo.
    if (here) {
      try {
        plattRefit(now)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Non blocca il resto del ciclo.
      }
    }
    epoch?.checkCurrent()

    // 3) Le allerte ufficiali, solo se il canale e' acceso: niente rete per niente.
    val settings = notificationSettings.current()
    val context = if (settings.officialAlerts || trigger == CycleTrigger.DAILY_SUMMARY) {
      try {
        placeContext.resolve(latitude, longitude)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
    } else {
      null
    }
    val capResolution = cycleAlerts(settings.officialAlerts) {
      context?.let { officialAlerts.forPointResolved(latitude, longitude, it.countryCode, it.areaCandidates) }
    }
    val alerts: List<OfficialAlert> = capResolution.active
    epoch?.checkCurrent()

    // 4) La politica decide, il registro ricorda, la consegna sceglie il mezzo.
    // Stessa soglia della riga in testata: l'app e il centro notifiche devono essere d'accordo su
    // cosa vuol dire "fresco", e un numero solo e' l'unico modo perche' lo restino.
    // Col GPS la chiave porta dove si e': in un'altra citta' non si racconta la fine della pioggia di quella di prima.
    val ledger = ledgerStore.current().forPlace(summaryPlaceKey(key, latitude, longitude), now, ::sameRainPlace)
    // Gli orari scritti sono quelli del posto di cui si parla; fascia silenziosa e giorno restano del telefono.
    val placeZone = WeatherZones.resolve(point.zoneId, snapshot?.zoneId, zone()).zoneId
    val locationName = point.placeName ?: context?.locality
    // Le ore fuse servono a decidere l'inizio e la fine della pioggia. Dopo la correzione
    // del giro a vuoto qui puo' arrivare la previsione IN CACHE, e annunciare "pioggia alle
    // 16" leggendo un bundle di cinque ore fa sarebbe una bugia con l'orologio sbagliato.
    // Il barometro invece continua: quello e' il sensore di questo telefono e non aspetta
    // nessuno — ed e' proprio quando manca la rete che serve di piu'.
    val modelHours = DataAge.hoursForDecisions(snapshot?.fused?.hours.orEmpty(), snapshot?.fetchedAtMillis, now)
    // Chi sta gia' prendendo la pioggia non ha bisogno che il telefono gliela annunci.
    val rainingNow = nowcast?.observation?.rainingNow == true
    // Il radar costa tile e batteria a ogni giro (in sorveglianza, ogni minuto): si legge solo se
    // puo' cambiare qualcosa — un episodio aperto, «Segui la pioggia» avviato, pioggia in atto o
    // possibile nelle prossime ore secondo le ore fuse — o se l'ultima lettura vede piovere: finche' non se ne fa un'altra
    // widget, orologio e Aria continuerebbero a dirlo anche a rovescio finito.
    val rainSeenBefore = snapshot?.rain?.radarSeesRain(now) == true
    val radarWorthReading = rainFollowController?.isFollowing() == true || rainSeenBefore ||
      (settings.precipitation && (ledger.rainEpisodeActive || rainingNow || rainPossibleSoon(modelHours, now)))
    val radarReading = if (radarWorthReading && radarReadingProvider != null) {
      try {
        radarReadingProvider.invoke(latitude, longitude)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
    } else {
      null
    }
    // Radar e barometro entrano nelle ore qui, una volta per tutti: notifiche, riepilogo, widget, orologio, Aria e Home
    // leggono poi le stesse.
    val spot = GeoPoint(latitude, longitude)
    val sense = { before: RainCorrection ->
      val barometer = if (here) before.withBarometer(now, verdict, cleaning?.historyHours ?: 0.0) else before
      if (radarReading != null) barometer.withRadar(now, radarReading) else barometer
    }
    val weather = if (snapshot == null) null else try {
      refresher.correctRain(key, spot, sense) ?: snapshot
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      snapshot
    }
    val decisionHours = DataAge.hoursForDecisions(weather?.hoursAt(now).orEmpty(), weather?.fetchedAtMillis, now)
    // Senza nemmeno un'istantanea parlano i sensori da soli.
    val rain = if (weather != null) weather.rain else sense(RainCorrection(now, spot))
    val shownSteps = NextHoursTimelineModel.fuse(now, weather?.fused?.hours.orEmpty(), rain, horizonMinutes = 180, dataAtMillis = weather?.fetchedAtMillis)
    // Con un giro vecchio si avvisa solo di cio' che i sensori vedono anche da soli, con le parole dello schermo.
    val shortRangeSteps = if (modelHours.isNotEmpty() || NextHoursTimelineModel.fuse(now, emptyList(), rain).any { it.level == RainLevel.LIKELY }) shownSteps else emptyList()
    val routineAssessments = if (settings.precipitation && settings.routineMoments && routineWindowsProvider != null && weather != null) {
      try {
        val windows = routineWindowsProvider.invoke()
        if (windows.isEmpty()) {
          emptyList()
        } else {
          // Il posto deve essere quello dell'istantanea: un Place inventato con un id diverso farebbe
          // dire al valutatore LOCATION_MISMATCH, e una localita' sparita non merita avvisi.
          val placeForRoutine = if (here) {
            Place(
              id = Place.GPS_ID,
              name = context?.locality.orEmpty(),
              region = null,
              latitude = latitude,
              longitude = longitude,
              zoneId = weather.zoneId,
            )
          } else {
            savedLocations.places.first().firstOrNull { !it.isGps && WeatherSnapshot.keyFor(it.id) == key }
          }
          if (placeForRoutine == null) emptyList() else RoutineWindowEvaluator().evaluate(
            windows = windows,
            place = placeForRoutine,
            coordinates = GeoPoint(latitude, longitude),
            snapshot = weather,
            evaluatedAtMillis = now,
            deviceZone = zone(),
            limit = 4,
          )
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        emptyList()
      }
    } else {
      emptyList()
    }

    val decision = AlertPolicy.decide(
      texts = texts,
      inputs = AlertInputs(
        nowMillis = now,
        zone = zone(),
        settings = settings,
        ledger = ledger,
        verdict = verdict,
        fusedHours = decisionHours,
        officialAlerts = alerts,
        rainingNow = rainingNow,
        shortRangeSteps = shortRangeSteps,
        rainSeenBefore = rainSeenBefore,
        routineAssessments = routineAssessments,
        cancelledOfficialLineages = capResolution.cancelledLineages,
        officialArea = capResolution.area,
        officialCheckedAtMillis = capResolution.downloadedAtMillis,
        placeName = point.placeName,
        placeId = point.placeId,
        placeZone = placeZone,
        modelHours = weather?.fused?.hours.orEmpty(),
      ),
    )
    epoch?.checkCurrent()
    // Il registro di ciascuna notifica si aggiorna SOLO se `deliver(...)` ha confermato la consegna:
    // un invio rifiutato o fallito non deve mai bruciare la memoria dell'evento ne' silenziare un
    // ripiego ad alta priorita' (es. allerta barometro se il canale Precipitazioni e' spento in Android).
    var rainBannerOnly = false
    suspend fun send(notification: AppNotification) = deliver(notification) { banner ->
      if (banner.id == AlertPolicy.PRECIPITATION_ID && !AlertPolicy.ownsRainAlert(ledger)) {
        rainBannerOnly = true
      } else {
        notifier.refresh(banner)
      }
    }
    val delivery = deliverDecision(
      decision = decision,
      deliver = { notification ->
        if (epoch != null) epoch.write { send(notification) } else send(notification)
      },
      cancel = { id ->
        if (epoch != null) epoch.write { notifier.cancel(id) } else notifier.cancel(id)
      },
      refresh = { notification ->
        if (epoch != null) epoch.write { notifier.refresh(notification) } else notifier.refresh(notification)
      },
      isShowing = notifier::isShowing,
      restore = { notification ->
        if (epoch != null) epoch.write { notifier.restore(notification) } else notifier.restore(notification)
      },
    )
    val delivered = delivery.delivered.toMutableList()
    var nextLedger = if (rainBannerOnly) delivery.ledger.copy(rainTrayPlaceKey = ledger.rainTrayPlaceKey) else delivery.ledger
    // Aggiorna il Live Update «Segui la pioggia» SOLO se gia' avviato esplicitamente dall'utente. Dice cio' che dice la Home:
    // lo stesso titolo, con la lettura del radar appena fatta, e le stesse ore ([RainOutlook]).
    rainFollowController?.takeIf { it.isFollowing() }?.let { controller ->
      val place = if (here) Place.gps() else savedLocations.places.first().firstOrNull { WeatherSnapshot.keyFor(it.id) == key }
      val brief = place?.let { LocalPrecipitationEvaluator().evaluate(it, spot, weather, radarReading?.let(RadarSample::Ok), now) }
      val hours = weather?.hoursAt(now).orEmpty()
      val timeline = NextHoursTimelineModel.of(shownSteps)
      val seen = WeatherBriefPresentation.headline(NextHoursRainPolicy.agreed(brief, now, timeline, hours)).seen
      val follow = rainFollowSnapshotFor(
        outlook = RainOutlook.of(timeline?.let { NextHoursRainPolicy.near(brief, now, it) }, decisionHours, now),
        rainingNow = seen,
        fellThisHour = seen || hours.hourContaining(now)?.soFar != null,
        episodeStillActive = nextLedger.rainEpisodeActive,
        episodeEtaMillis = nextLedger.rainEpisodeEtaMillis,
        locationName = locationName,
      )
      when (follow) {
        RainFollowDecision.Keep -> Unit
        RainFollowDecision.Finish -> controller.finishEpisode()
        is RainFollowDecision.Show -> controller.updateIfFollowing(follow.snapshot)
      }
    }

    // 5) Il riepilogo, quando e' la sua ora e non e' gia' uscito oggi.
    var summaryMissing = false
    var summaryBlocked = false
    if (trigger == CycleTrigger.DAILY_SUMMARY && settings.dailySummary) {
      val today = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate().toEpochDay()
      if (nextLedger.summaryEpochDay != today) {
        // «Oggi 4° piu' fresco di ieri» ha senso solo per lo stesso posto: dopo un viaggio si tace,
        // anche col GPS (la chiave porta dove si era, [summaryPlaceKey]).
        val placeKey = summaryPlaceKey(key, latitude, longitude)
        val yesterdayMax = DailySummary.yesterdayMaxC(snapshot?.dayArchive, latitude, longitude, now, placeZone) ?: if (
          nextLedger.lastSummaryMaxTempDay == today - 1L && sameSummaryPlace(nextLedger.lastSummaryPlaceKey, placeKey)
        ) {
          nextLedger.lastSummaryMaxTempC
        } else {
          null
        }
        val summaryHours = weather?.hoursAt(now) ?: emptyList()
        val summary = DailySummary.compose(
          nowMillis = now,
          zone = placeZone,
          hours = summaryHours,
          verdict = verdict,
          pressureTrendHpaPerHour = cleaning?.latest?.trendHpaPerHour,
          locationName = locationName,
          placeId = point.placeId,
          texts = texts,
          dataAtMillis = snapshot?.fetchedAtMillis,
          phoneZone = zone(),
          yesterdayMaxTempC = yesterdayMax,
          current = snapshot?.context?.current,
        )
        // L'ora l'ha scelta l'utente, e vale anche in fascia silenziosa e se il telefono la sveglia tardi. Un nuovo
        // tentativo no: aspetta che la fascia finisca.
        val disturbs = retry && settings.isQuietHour(Instant.ofEpochMilli(now).atZone(zone()).hour)
        summaryMissing = summary == null || disturbs
        if (summary != null && !disturbs) {
          val enriched = enrichDailySummaryWithAria(summary, now, morningAriaEnricher)
          suspend fun postSummary(): Boolean {
            if (slot != null) {
              val choice = notificationSettings.summaryChoice()
              val at = clock()
              val local = zone()
              if (!slot.matches(choice, nextLedger.summaryEpochDay, at, local)) return false
              if (retry && choice.settings.isQuietHour(Instant.ofEpochMilli(at).atZone(local).hour)) {
                summaryMissing = true
                return false
              }
            }
            val delivered = deliver(enriched)
            if (!delivered) {
              summaryMissing = true
              summaryBlocked = true
              nextLedger = nextLedger.copy(summaryBlockedAtMillis = slot?.atMillis ?: now)
            }
            return delivered
          }
          val posted = if (epoch != null) epoch.write { postSummary() } else postSummary()
          if (posted) {
            delivered += enriched
            val todayMax = summaryHours.todayRange(now, placeZone, snapshot?.context?.current).second
            nextLedger = nextLedger.copy(
              summaryEpochDay = today,
              summaryBlockedAtMillis = null,
              lastSummaryMaxTempC = todayMax ?: nextLedger.lastSummaryMaxTempC,
              lastSummaryMaxTempDay = if (todayMax != null) today else nextLedger.lastSummaryMaxTempDay,
              lastSummaryPlaceKey = if (todayMax != null) placeKey else nextLedger.lastSummaryPlaceKey,
            )
          }
        }
      }
    }

    val note = texts.cycleNote(
      nowMillis = now,
      zone = zone(),
      trigger = trigger,
      providersResponding = snapshot?.providersResponding,
      providersTotal = snapshot?.fetches?.size,
      fromSnapshot = snapshot != null && snapshot === cached,
      level = verdict?.level,
      delivered = delivered.size,
    )
    val gps = if (here) {
      GpsCycle(epoch?.observed, point, context?.locality, nowcast, capResolution, cadenceMillis, now)
    } else GpsCycle(epoch?.observed)
    val outcome = CycleOutcome(
      note, weather, verdict, delivered, hasPlace = true, gps = gps, summaryMissing = summaryMissing, summaryBlocked = summaryBlocked,
    )
    // Il «Posticipa» lo scrive l'utente dalla notifica, anche mentre questo giro e' in corso, e la data della pulizia puo'
    // scriverla l'apertura dell'app: qui non cambiano, quindi valgono quelli sul disco adesso, non quelli di inizio giro.
    val writeLedger: (NotificationLedger) -> NotificationLedger = { onDisk ->
      nextLedger.copy(
        lastCycleAtMillis = now, lastCycleNote = note, lastCyclePlaceKey = key, snoozedUntilMillis = onDisk.snoozedUntilMillis,
        archivesPrunedAtMillis = onDisk.archivesPrunedAtMillis,
        officialAlertsUnverified = capResolution.coverage == AlertCoverage.UNKNOWN,
      )
    }
    if (epoch != null) {
      epoch.write { ledgerStore.update(writeLedger) }
    } else {
      ledgerStore.update(writeLedger)
    }

    // 6) Per ultimo il lavoro senza fretta: a notifiche consegnate e registro scritto, un giudice
    // lento non puo' ritardare niente a nessuno. Ma tiene il mutex, quindi ha un tetto: un giro di
    // rete appeso non deve bloccare tutti i cicli che verranno.
    epoch?.checkCurrent()
    try {
      withTimeoutOrNull(AFTER_CYCLE_TIMEOUT_MILLIS) { afterCycle() }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Non invalida l'esito gia' completato del ciclo.
    }
    return outcome
  }

  private suspend fun redateIfNeeded(epoch: WeatherWipeEpoch?) {
    try {
      if (!pressureRepository.hasFutureSamples()) return
      if (epoch != null) epoch.write { redateReadings() } else redateReadings()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Si riprova al prossimo giro: intanto quelle letture non le guarda nessuno.
    }
  }

  private val pruning = Mutex()

  /**
   * La pulizia degli archivi, una volta al giorno: in un giro qualsiasi, anche senza posizione e col riepilogo spento, e
   * all'apertura dell'app (senza barometro il ciclo non parte). Quanto si tiene lo dice ogni archivio, con la sua costante.
   *
   * Chi ha l'app da mesi puo' avere milioni di righe da togliere: si va a pezzi, ognuno per conto suo sotto il guardiano
   * delle cancellazioni (tenerlo per tutta la pulizia fermerebbe anche la Home), e dopo [PRUNE_BUDGET_MILLIS] si smette. La
   * data si scrive solo quando si arriva in fondo, quindi il giro dopo riprende da dov'era.
   *
   * L'ora e' quella provata ([expiryNow]), non quella del telefono: chi sposta la data avanti non perde niente.
   */
  suspend fun pruneArchivesIfDue() {
    if (!pruning.tryLock()) return
    try {
      withWeatherWipeEpoch(wipeGuard) { epoch ->
        val now = expiryNow() ?: return@withWeatherWipeEpoch
        val last = ledgerStore.current().archivesPrunedAtMillis
        if (last != null && now - last in 0 until PRUNE_INTERVAL_MILLIS) return@withWeatherWipeEpoch
        suspend fun <T : Any> guarded(block: suspend () -> T): T = if (epoch != null) epoch.write { block() } else block()
        // Ognuno toglie un pezzo e dice quante righe erano; chi fa tutto in una volta dice zero.
        val archives = listOf<suspend () -> Int>(
          // Prima si rimettono a posto le date: una lettura di oggi presa col telefono indietro di un anno non e' vecchia.
          { guarded { redateReadings() }; 0 },
          { guarded { pressureRepository.prune(now) } },
          { guarded { verificationStore.prune(now) } },
          { guarded { nowcastHistory.prune(now) }; 0 },
          { guarded { learningRepository.prune(now) }; 0 },
          { guarded { rainEventStore.prune(now) }; 0 },
          { refresher.prune(now); 0 },
        )
        val finished = withTimeoutOrNull(PRUNE_BUDGET_MILLIS) {
          for (pruneChunk in archives) {
            try {
              while (pruneChunk() > 0) yield()
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) {
              // Un archivio illeggibile non ferma gli altri: si riprova domani.
            }
          }
          true
        }
        if (finished == true) guarded { ledgerStore.update { it.copy(archivesPrunedAtMillis = now) } }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Il giro e' gia' riuscito: una pulizia fallita non lo rovina.
    } finally {
      pruning.unlock()
    }
  }

  /**
   * Un confronto l'ora fra locale corretto e riferimento: il bias insegue, la fiducia sale.
   *
   * Si controlla l'eta' dell'**istantanea**, non solo quella dell'ora prevista dentro: guardare
   * `hourAround` e basta lasciava passare un giro di dodici ore prima, perche' una previsione
   * vecchia contiene comunque un'ora vicina ad adesso. Offline il bias inseguiva cosi' un
   * riferimento che non descriveva piu' niente, un ventesimo di residuo per volta, per giorni.
   *
   * Meglio non limare che limare storto: una taratura non aggiornata resta valida, una taratura
   * spostata verso un riferimento sbagliato no, e nessuno se ne accorge. Vale anche per la quota: cento metri
   * non saputi sono dodici hPa, e il bias li inseguirebbe.
   */
  private suspend fun refineCalibration(
    cleaning: CleaningResult?,
    snapshot: WeatherSnapshot?,
    now: Long,
    epoch: WeatherWipeEpoch?,
  ) {
    val record = try {
      calibrationStore.current()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    } ?: return
    val fresh = snapshot?.takeIf { it.ageMillis(now) <= REFINE_MAX_SNAPSHOT_AGE_MILLIS } ?: return
    val hour = fresh.fused.hourAround(now) ?: return
    val reference = hour.values[FusionVariables.PRESSURE_MSL]?.value ?: return
    val refined = refinedCalibration(record, cleaning, reference, now) ?: return
    try {
      if (epoch != null) epoch.write { calibrationStore.save(refined) } else calibrationStore.save(refined)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Una mancata scrittura di affinamento non deve bloccare il ciclo.
    }
  }

  /** In primo piano il banner in-app, altrimenti la tendina (decisione 2026-09-02). */
  private suspend fun deliver(notification: AppNotification, refresh: (AppNotification) -> Unit = notifier::refresh): Boolean {
    if (!appVisibility.inForeground.value || !inAppAlerts.emit(notification)) return notifier.post(notification)
    // La tendina non ne riceve una nuova, ma quella che c'e' gia' non deve restare al livello di prima.
    refresh(notification.copy(onlyAlertOnce = true))
    return true
  }

  private suspend fun buildAdaptiveRefreshContext(
    here: Boolean,
    nowMillis: Long,
    cached: WeatherSnapshot?,
  ): AdaptiveRefreshContext? {
    val base = deviceConditions() ?: return null
    val recentSamples = if (here) {
      try {
        pressureRepository.samplesSince(nowMillis - 6 * 3_600_000L)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        emptyList()
      }
    } else {
      emptyList()
    }
    val cleaning = if (recentSamples.size >= 2) {
      runCatching { cleaningPipeline.process(recentSamples, allowWindowTideFit = false) }.getOrNull()
    } else {
      null
    }
    val cachedWet = cached?.hoursAt(nowMillis)?.hourContaining(nowMillis)?.rainLevel == RainLevel.LIKELY
    return base.copy(
      pressureTrendHpaPerHour = cleaning?.latest?.trendHpaPerHour ?: cleaning?.dynamics?.slope3hHpaPerHour,
      barometricRegime = cleaning?.dynamics?.regime,
      rainingNow = base.rainingNow || cachedWet,
    )
  }

  /**
   * Dove fare il giro: il posto del telefono se lo si puo' dire, altrimenti la prima localita'
   * salvata. La decisione e' di [PointResolver] (pura, provata); qui si raccolgono solo i fatti.
   *
   * Il fix nuovo in background spesso non arriva: senza l'ultimo fix recente il giro finiva sulla
   * localita' salvata, dove il barometro non parla, e la classifica perdeva il caso.
   *
   * [asked]: l'ha chiesto qualcuno adesso. Gli altri giri seguono una passata del barometro, che la posizione l'ha
   * appena presa: la si riusa, una domanda sola per giro.
   */
  private suspend fun resolvePoint(now: Long, epoch: WeatherWipeEpoch?, gpsOnly: Boolean, asked: Boolean): ResolvedPoint? {
    val permitted = locationProvider.hasPermission()
    val movement = try {
      latestActivityStore.movement(now)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      Movement(unknown = true)
    }
    val current = when {
      !permitted -> null
      asked -> locationProvider.snapshot(timeoutMillis = LOCATION_TIMEOUT_MILLIS, observedWipeGeneration = epoch?.observed)
      else -> locationProvider.routineFix(movement, epoch?.observed)
    }
    epoch?.checkCurrent()
    val lastFix = try {
      lastFixStore.current()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    epoch?.checkCurrent()
    return PointResolver.resolve(
      nowMillis = now,
      locationPermitted = permitted,
      currentFix = current?.let { FixSample(it.latitude, it.longitude, it.fixedAtMillis ?: now) },
      lastFix = lastFix?.let { FixSample(it.latitude, it.longitude, it.fixedAtMillis) },
      lastInTransitMillis = movement.inTransitMillis,
      firstSavedPlace = if (gpsOnly) null else savedLocations.places.first().firstOrNull { !it.isGps },
    )
  }

  /** Un giro senza posizione. */
  private suspend fun record(now: Long, outcome: CycleOutcome, epoch: WeatherWipeEpoch?) {
    val writeLedger: (NotificationLedger) -> NotificationLedger = {
      it.copy(lastCycleAtMillis = now, lastCycleNote = outcome.note, lastCyclePlaceKey = NotificationLedger.NO_PLACE)
    }
    if (epoch != null) epoch.write { ledgerStore.update(writeLedger) } else ledgerStore.update(writeLedger)
  }

  /** Cosa fare della sessione «Segui la pioggia» dopo un giro. */
  internal sealed interface RainFollowDecision {
    /** Nessun dato utile in questo giro: la notifica resta com'e' (non si inventa una fine). */
    data object Keep : RainFollowDecision
    data object Finish : RainFollowDecision
    data class Show(val snapshot: RainFollowSnapshot) : RainFollowDecision
  }

  companion object {
    /**
     * Oltre tre ore un giro non e' piu' un riferimento con cui correggere un barometro: e' lo
     * stesso numero che usa la taratura iniziale, e per la stessa ragione.
     */
    private const val REFINE_MAX_SNAPSHOT_AGE_MILLIS = 3 * 3_600_000L

    /** Un'istantanea piu' vecchia di cosi' non si mostra nemmeno come ripiego. */

    private const val LOCATION_TIMEOUT_MILLIS = 15_000L

    /**
     * Il tetto del lavoro di [afterCycle]: sono fino a otto richieste del giudice e due della
     * climatologia, con quindici secondi di connessione e trenta di lettura ciascuna. Tre minuti
     * bastano a una rete lenta e non tengono il mutex per una rete appesa.
     */
    private const val AFTER_CYCLE_TIMEOUT_MILLIS = 3 * 60_000L

    /** Un giorno meno un'ora: il giro che capita poco prima delle ventiquattr'ore non fa slittare la pulizia di un giro. */
    private const val PRUNE_INTERVAL_MILLIS = 23 * 3_600_000L

    /** Quanto puo' durare la pulizia in un giro: a pezzi da cinquemila righe ne toglie centinaia di migliaia. */
    private const val PRUNE_BUDGET_MILLIS = 5_000L
    private const val MAX_ARIA_BRIEF_CODE_POINTS = 220
    private val CONTROL_AND_FORMAT = Regex("[\\p{Cc}\\p{Cf}]")
    private val MULTI_SPACE = Regex("\\s+")

    /** Entro questa distanza il GPS di oggi e quello di ieri sono «lo stesso posto» per il riepilogo. */
    private const val SUMMARY_SAME_PLACE_KM = 25.0
    private const val SUMMARY_GPS_PREFIX = WeatherSnapshot.GPS_KEY + "@"

    /**
     * Il posto del riepilogo per il confronto con ieri. Una localita' salvata e' la sua chiave; il GPS
     * ha una chiave sola (`gps`) ovunque si sia, quindi porta anche le coordinate (due decimali, ~1 km).
     */
    internal fun summaryPlaceKey(key: String, latitude: Double, longitude: Double): String =
      if (key == WeatherSnapshot.GPS_KEY && latitude.isFinite() && longitude.isFinite()) {
        "%s%.2f,%.2f".format(Locale.ROOT, SUMMARY_GPS_PREFIX, latitude, longitude)
      } else {
        key
      }

    /** Stesso posto: stessa localita' salvata, o GPS entro [SUMMARY_SAME_PLACE_KM]. Senza dati, no. */
    internal fun sameSummaryPlace(previous: String?, current: String): Boolean {
      if (previous == null) return false
      if (previous == current) return true
      val a = summaryGpsPoint(previous) ?: return false
      val b = summaryGpsPoint(current) ?: return false
      return haversineKm(a.first, a.second, b.first, b.second) <= SUMMARY_SAME_PLACE_KM
    }

    /** Come sopra per la memoria della pioggia; i registri scritti prima delle coordinate dicono solo «gps». */
    internal fun sameRainPlace(previous: String, current: String): Boolean =
      previous == WeatherSnapshot.GPS_KEY && current.startsWith(SUMMARY_GPS_PREFIX) || sameSummaryPlace(previous, current)

    private fun summaryGpsPoint(key: String): Pair<Double, Double>? {
      if (!key.startsWith(SUMMARY_GPS_PREFIX)) return null
      val parts = key.removePrefix(SUMMARY_GPS_PREFIX).split(',')
      if (parts.size != 2) return null
      val lat = parts[0].toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
      val lon = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
      return lat to lon
    }

    /** La taratura limata su [referenceHpa]; null se la lettura e' vecchia o ridotta al mare con la quota di un altro posto. */
    internal fun refinedCalibration(record: CalibrationRecord, cleaning: CleaningResult?, referenceHpa: Double, nowMillis: Long): CalibrationRecord? {
      val local = cleaning?.calibrationPoint
        ?.takeIf { abs(it.timestampMillis - nowMillis) <= 30 * 60_000L } ?: return null
      return CalibrationMath.refine(record, local.seaLevelPressureHpa, referenceHpa, nowMillis, local.reductionAltitudeMeters)
    }

    private const val RADAR_LOOK_HORIZON_MILLIS: Long = 3 * 3_600_000L
    private const val FOLLOW_MINUTES: Int = 180

    /** Le ore fuse dicono pioggia possibile ([RainLevels.POSSIBLE_PERCENT] o quantita' > 0) da adesso alle prossime tre ore? */
    internal fun rainPossibleSoon(hours: List<dev.pampa.fluidweather.core.model.FusedHour>, nowMillis: Long): Boolean =
      hours.any { hour ->
        hour.timestampMillis in (nowMillis - 3_600_000L)..(nowMillis + RADAR_LOOK_HORIZON_MILLIS) &&
          ((hour.values[FusionVariables.PRECIP_PROBABILITY]?.value?.takeIf { it.isFinite() } ?: 0.0) >= RainLevels.POSSIBLE_PERCENT ||
            (hour.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() } ?: 0.0) > 0.0)
      }

    /**
     * Pura: la tappa di «Segui la pioggia», dalla stessa risposta di schermo e avvisi ([RainOutlook]). Si chiude solo quando
     * e' asciutto, non ne arriva altra e l'episodio e' finito ([RainEpisodeTracker]): non quando l'avviso si ritira perche' la
     * fine non si vede piu'. Con i dati mancanti (radar in errore, istantanea vecchia) si aspetta. [rainingNow]: il titolo
     * della Home dice che qualcuno la vede ([dev.pampa.fluidweather.core.model.BriefRainHeadline.seen]); altrimenti e' «prevista». [fellThisHour]: qualcuno l'ha
     * vista in quest'ora; se no non puo' essere «in esaurimento».
     */
    internal fun rainFollowSnapshotFor(
      outlook: RainOutlook,
      rainingNow: Boolean,
      fellThisHour: Boolean,
      episodeStillActive: Boolean,
      locationName: String?,
      episodeEtaMillis: Long? = null,
    ): RainFollowDecision {
      val now = outlook.nowMillis
      fun minutesTo(atMillis: Long) = ((atMillis - now) / 60_000L).toInt()
      fun show(stage: RainFollowStage, etaMinutes: Int?, progress: Float) =
        RainFollowDecision.Show(RainFollowSnapshot(stage = stage, etaMinutes = etaMinutes, progress = progress, locationName = locationName))
      fun approaching(etaMinutes: Int) = show(RainFollowStage.APPROACHING, etaMinutes, (1f - (etaMinutes / 120f).coerceIn(0f, 1f)) * 0.35f)
      val possible = show(RainFollowStage.POSSIBLE, null, 0.35f)
      val fading = if (fellThisHour) show(RainFollowStage.CLEARING, null, 0.85f) else possible
      // Oltre tre ore un conto alla rovescia non dice piu' niente.
      val toRain = outlook.arriving?.let { minutesTo(it.startMillis) }?.takeIf { it <= FOLLOW_MINUTES }
      return when {
        outlook.now == RainLevel.LIKELY -> {
          val remaining = outlook.nextDry?.let { minutesTo(it.startMillis) }?.takeIf { it <= FOLLOW_MINUTES }?.coerceAtLeast(5)
          val progress = if (remaining != null) 0.35f + (1f - (remaining / 120f).coerceIn(0f, 1f)) * 0.45f else 0.55f
          val stage = if (fellThisHour && remaining != null && remaining <= 15) RainFollowStage.CLEARING else if (rainingNow) RainFollowStage.RAINING else RainFollowStage.EXPECTED
          show(stage, remaining, progress)
        }
        outlook.now == RainLevel.UNKNOWN -> RainFollowDecision.Keep
        outlook.now == RainLevel.POSSIBLE && fellThisHour -> fading
        toRain != null -> if (toRain > 0) approaching(toRain) else possible
        // Asciutto prima dell'inizio annunciato: la pioggia non e' ancora venuta, quindi non «finisce».
        episodeStillActive && episodeEtaMillis != null && episodeEtaMillis > now -> approaching(minutesTo(episodeEtaMillis).coerceIn(1, FOLLOW_MINUTES))
        outlook.now == RainLevel.POSSIBLE -> possible
        // Asciutto dopo l'inizio, ma l'episodio e' ancora nell'isteresi: si mostra la schiarita, non la fine.
        episodeStillActive -> fading
        else -> RainFollowDecision.Finish
      }
    }

    internal data class DeliveryOutcome(
      val delivered: List<AppNotification>,
      val ledger: NotificationLedger,
      val cancelledIds: List<Int>,
    )

    internal suspend fun deliverDecision(
      decision: AlertDecision,
      deliver: suspend (AppNotification) -> Boolean,
      cancel: suspend (Int) -> Unit,
      refresh: suspend (AppNotification) -> Unit = {},
      isShowing: suspend (Int) -> Boolean = { true },
      restore: suspend (AppNotification) -> Boolean = { false },
    ): DeliveryOutcome {
      val delivered = mutableListOf<AppNotification>()
      val cancelled = mutableListOf<Int>()
      var nextLedger = decision.baseLedger
      var cancelNowcast = decision.cancelNowcastAlert
      for (item in decision.planned) {
        val posted = deliver(item.notification)
        if (posted) {
          delivered += item.notification
          nextLedger = item.applyToLedger(nextLedger)
          if (item.cancelNowcastOnDeliver) cancelNowcast = true
        } else {
          val fallback = item.fallbackOnUndelivered
          if (fallback != null) {
            val fallbackPosted = deliver(fallback.notification)
            if (fallbackPosted) {
              delivered += fallback.notification
              nextLedger = fallback.applyToLedger(nextLedger)
            }
          }
        }
      }
      if (cancelNowcast) {
        cancel(AlertPolicy.NOWCAST_ID)
        cancelled += AlertPolicy.NOWCAST_ID
      }
      if (decision.cancelPrecipitationAlert) {
        cancel(AlertPolicy.PRECIPITATION_ID)
        cancelled += AlertPolicy.PRECIPITATION_ID
      }
      for (officialId in decision.cancelOfficialNotificationIds) {
        cancel(officialId)
        cancelled += officialId
      }
      for ((key, id) in decision.withdrawn) {
        val mark = nextLedger.officialLineages[key] ?: continue
        nextLedger = nextLedger.copy(officialLineages = nextLedger.officialLineages + (key to mark.copy(withdrawn = isShowing(id))))
        cancel(id)
        cancelled += id
      }
      decision.refreshed.forEach { refresh(it) }
      for (item in decision.restored) if (restore(item.notification)) nextLedger = item.applyToLedger(nextLedger)
      return DeliveryOutcome(delivered = delivered, ledger = nextLedger, cancelledIds = cancelled)
    }

    internal suspend fun enrichDailySummaryWithAria(
      summary: AppNotification,
      nowMillis: Long,
      enricher: (suspend (AppNotification, Long) -> String?)?,
    ): AppNotification {
      if (enricher == null) return summary
      val ariaNote = try {
        enricher.invoke(summary, nowMillis)?.let { formatAriaBriefNote(it) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: return summary
      val existingBig = summary.bigText?.takeIf { it.isNotBlank() } ?: summary.text
      return summary.copy(bigText = "$existingBig\n\n$ariaNote")
    }

    internal fun formatAriaBriefNote(raw: String, maxCodePoints: Int = MAX_ARIA_BRIEF_CODE_POINTS): String? {
      val cleaned = raw
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .replace(CONTROL_AND_FORMAT, "")
        .replace(MULTI_SPACE, " ")
        .trim()
      if (cleaned.isEmpty()) return null
      val prefixed = if (cleaned.startsWith("Aria:", ignoreCase = true)) cleaned else "Aria: $cleaned"
      if (prefixed.codePointCount(0, prefixed.length) <= maxCodePoints) return prefixed
      val endOffset = prefixed.offsetByCodePoints(0, maxCodePoints)
      return prefixed.substring(0, endOffset).trimEnd()
    }
  }
}
