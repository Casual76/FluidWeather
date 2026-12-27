package dev.pampa.fluidweather

import android.content.Context
import androidx.work.await
import dev.antigravity.fluidengine.account.PampaAccount
import dev.pampa.fluidweather.feature.home.HomeAlertsMemory
import dev.pampa.fluidweather.wear.PhoneWatch
import dev.pampa.fluidweather.wear.phoneWatch
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.foundation.lab.FluidLab
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.storage.EngineFirstUseStore
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.pampa.fluidweather.account.PampaSharedForecastsStore
import dev.pampa.fluidweather.feedback.FeedbackStorageBarrier
import dev.pampa.fluidweather.lab.WeatherExperiments
import dev.pampa.fluidweather.lab.WeatherLab
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import dev.pampa.fluidweather.core.cycle.networkLikelyAvailable
import dev.pampa.fluidweather.core.data.CrashLog
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.FluidWeatherDatabase
import dev.pampa.fluidweather.core.data.WipeDomain
import dev.pampa.fluidweather.core.cycle.AppVisibility
import dev.pampa.fluidweather.core.cycle.BackgroundCycle
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.DailySummaryAlarm
import dev.pampa.fluidweather.core.cycle.DailySummaryWork
import dev.pampa.fluidweather.core.cycle.InAppAlertBus
import dev.pampa.fluidweather.core.cycle.PlaceContextResolver
import dev.pampa.fluidweather.core.cycle.ResolvedPoint
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.cycle.resolveStoredGps
import dev.pampa.fluidweather.account.FluidWeatherBackupGateway
import dev.pampa.fluidweather.account.FluidWeatherBackupSource
import dev.pampa.fluidweather.account.FluidWeatherSyncService
import dev.pampa.fluidweather.account.PampaBackupService
import dev.pampa.fluidweather.account.SystemBackupAccountPort
import dev.pampa.fluidweather.account.UrlConnectionBackupHttp
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.ai.summary.DeterministicWeatherSummaryGateway
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.core.weather.radar.RadarSampler
import dev.pampa.fluidweather.core.weather.radar.RadarTileStore
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.LocalClimatologyStore
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.SummaryChoice
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.OnboardingStore
import dev.pampa.fluidweather.core.data.TutorialStore
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NowcastOutcomeRecord
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.RainMaintenanceStore
import dev.pampa.fluidweather.core.data.RoomRainEventStore
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.data.BarometerBaselineStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.FusionSettingsStore
import dev.pampa.fluidweather.core.data.HomeLayoutStore
import dev.pampa.fluidweather.core.data.ProvenClock
import dev.pampa.fluidweather.core.data.ProviderKeysStore
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.data.listFilesStrict
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.TutorialController
import dev.pampa.fluidweather.core.weather.AirQualityClient
import dev.pampa.fluidweather.core.weather.ForecastFusion
import dev.pampa.fluidweather.core.weather.ForecastVerifier
import dev.pampa.fluidweather.core.weather.FusionCoordinator
import dev.pampa.fluidweather.core.weather.GeocodingClient
import dev.pampa.fluidweather.core.weather.LocalClimatology
import dev.pampa.fluidweather.core.weather.LocalRoundRegistrar
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.PlattRefitter
import dev.pampa.fluidweather.core.weather.PointWeatherClient
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.ProviderScoreboard
import dev.pampa.fluidweather.core.weather.RainTruthMaintenance
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.TruthPanelSettler
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.core.weather.WeatherRepository
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherWipeEpoch
import dev.pampa.fluidweather.core.weather.asLocalEvaluator
import dev.pampa.fluidweather.core.weather.buildWeatherClients
import java.io.File
import dev.pampa.fluidweather.core.sensor.ActivityRecognizer
import dev.pampa.fluidweather.core.sensor.Barometer
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.SamplingHealth
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationReferenceSample
import dev.pampa.fluidweather.core.sensor.ContinuousMonitor
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.ManualBurstController
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SamplingScheduler
import dev.pampa.fluidweather.core.sensor.SurveillanceController
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.learning.AnalogPolicy
import dev.pampa.fluidweather.nowcast.learning.NowcastEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.data.UnitsStore
import dev.pampa.fluidweather.core.data.UnreadablePreferenceException
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.strings.UnitFormatter
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.feature.settings.ReleaseSettingsStore
import dev.pampa.fluidweather.feature.radar.RadarDependencies
import dev.pampa.fluidweather.feature.settings.UpdateDependencies

/**
 * La DI dell'app, a mano: un grafo costruito una volta nell'Application. Niente framework —
 * ogni dipendenza si legge, si segue e si sostituisce con un costruttore.
 */
class AppGraph internal constructor(
  context: Context,
  /** Solo per le prove, al posto di [phoneWatch]. */
  watchForTest: ((AppGraph) -> PhoneWatch)?,
  http: EngineHttp? = null,
  /** Solo per le prove, al posto di quella di [pampaAccountOpen]. */
  pampaAccountOpenForTest: StateFlow<Boolean>? = null,
  rainFollowMemory: dev.pampa.fluidweather.core.cycle.RainFollowMemory =
    dev.pampa.fluidweather.core.cycle.SharedPrefsRainFollowMemory(context),
  /** L'ora del telefono, che chi lo usa puo' spostare: una sola per tutto cio' che scrive e che legge. */
  private val clock: () -> Long = System::currentTimeMillis,
) {
  constructor(context: Context) : this(context, null)

  private val appContext: Context = context.applicationContext

  /**
   * L'unico posto da cui si legge se l'app puo' parlare di Account Pampa: la interfaccia lo riceve da
   * `LocalPampaAccountOpen`. Falso quando l'account e' chiuso al pubblico e nessuno e' entrato, e per chi e' fuori anche finche'
   * Pampa Store non risponde, a ogni avvio; vero se la persona e' dentro, se l'account e' aperto, se lo Store non c'e' o e' vecchio
   * e non dice niente. La regola e' dell'engine, e cambia ad app aperta.
   */
  val pampaAccountOpen: StateFlow<Boolean> by lazy { pampaAccountOpenForTest ?: PampaAccount.accountVisible(appContext) }

  /** Vive quanto il processo: quello che parte qui non ha nessuno da cui essere cancellato. */
  val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private val database = FluidWeatherDatabase.build(context)

  /**
   * Cancellare tutto e scrivere in background non si incrociano: chi scrive fotografa la generazione
   * prima del lavoro e, se nel frattempo e' passata una cancellazione, non scrive. Vedi [DataWipeGuard].
   */
  val wipeGuard = DataWipeGuard()

  /** Gate attivo durante un ripristino backup provvisorio, apply/switch sync o rollback fallito (sospende emissioni UI). */
  private val storageProvisional = MutableStateFlow(false)
  private val provisionalLock = Any()
  private var backupProvisionalActive: Boolean = false
  private var syncProvisionalActive: Boolean = false

  private fun updateBackupProvisional(active: Boolean) {
    synchronized(provisionalLock) {
      backupProvisionalActive = active
      storageProvisional.value = backupProvisionalActive || syncProvisionalActive
    }
  }

  private fun updateSyncProvisional(active: Boolean) {
    synchronized(provisionalLock) {
      syncProvisionalActive = active
      storageProvisional.value = backupProvisionalActive || syncProvisionalActive
    }
  }

  /** Contatore monotono dei callback `PampaAccount.onWiped` completati senza errori in questo processo. */
  private val remoteWipeCallbacksCounter = AtomicLong(0L)
  private val externalRemoteWipeCounter = AtomicLong(0L)
  private val _externalRemoteWipeCompleted = MutableStateFlow(0L)
  /** Avanza solo su callback `PampaAccount.onWiped` esterni a `recoverOnStartup()` (preserva il backoff). */
  val externalRemoteWipeCompleted: StateFlow<Long> = _externalRemoteWipeCompleted

  /** Barriera di durabilita' SQLite (sovrascrivibile nei test di fault injection sul checkpoint). */
  internal var databaseSyncAction: () -> Unit = { database.syncToDiskStrict() }

  /** L'ora per tutto cio' che scade: quella del telefono puo' saltare, e cancellare per un salto non si rimedia. */
  val provenClock = ProvenClock(context, clock)

  val pressureRepository = PressureRepository(database.pressureDao(), clock)
  val nowcastHistoryStore = NowcastHistoryStore(database.nowcastHistoryDao(), clock)
  val observationRepository = ObservationRepository(
    dao = database.observationDao(),
    wipeGuard = wipeGuard,
    provisionalGate = storageProvisional,
    clock = clock,
    phoneAhead = { provenClock.phoneAheadMillis() },
  )
  // Apprendimento on-device (fase 16): l'archivio da cui si impara e le mappe di ricalibrazione.
  val learningRepository = LearningRepository(database.learningDao(), clock)
  val learningStore = LearningStore(context)

  val samplingSettingsStore = SamplingSettingsStore(context, provisionalGate = storageProvisional)
  val engineSettingsStore = EngineSettingsStore(context)
  val calibrationStore = CalibrationStore(context, clock)
  val onboardingStore = OnboardingStore(context)

  /** Il quaderno degli errori (1.0.3): un'app in prova senza computer attaccato, quando cade, non
   * lascerebbe niente. La Diagnostica lo mostra e lo fa copiare. */
  val crashLog = CrashLog(File(context.filesDir, "diagnostics/crash-log.txt"))

  /** Il banner della caduta si mostra una volta per avvio, non a ogni ricomposizione. */
  val crashNoticeShown = java.util.concurrent.atomic.AtomicBoolean(false)

  /** Lo stesso per l'avviso delle chiavi rovinate: una volta per avvio, finche' la persona non risponde nella pagina. */
  val keysNoticeShown = java.util.concurrent.atomic.AtomicBoolean(false)

  /** Cosa e' gia' stato spiegato (fase 21), e il controllore che la UI osserva. */
  val tutorialStore = TutorialStore(context)
  val tutorialController = TutorialController(
    seen = tutorialStore.seen.stateIn(applicationScope, SharingStarted.Eagerly, emptySet()),
    disabled = tutorialStore.disabledAll.stateIn(applicationScope, SharingStarted.Eagerly, false),
    onSeen = { id -> applicationScope.launch { tutorialStore.markSeen(id) } },
    onDisabled = { disabled -> applicationScope.launch { tutorialStore.setDisabledAll(disabled) } },
    onReplay = { applicationScope.launch { tutorialStore.resetAll() } },
  )
  val latestActivityStore = LatestActivityStore(context, clock)

  // La classifica pioggia (verifiche oneste): le sue righe in Room, l'ultimo fix GPS e la
  // climatologia del posto su file a parte — sono dati di posizione, e "Dati e privacy" deve poterli
  // cancellare da soli.
  val rainEventStore = RoomRainEventStore(database.rainEventDao(), clock)
  val lastFixStore = LastFixStore(context, clock)
  val localClimatologyStore = LocalClimatologyStore(context)
  private val rainMaintenanceStore = RainMaintenanceStore(context)

  val barometer = Barometer(context)
  // Ogni fix che legge lo ricorda: in background il fix nuovo non sempre arriva, e l'ultimo recente
  // dice ancora dov'e' il telefono (vedi PointResolver).
  val locationProvider = LocationProvider(
    context, lastFixStore, wipeGuard = wipeGuard, clock = clock,
    altitudeNear = if (!barometer.isAvailable) null else { latitude, longitude, radius ->
      pressureRepository.altitudeNear(latitude, longitude, radius, known = barometerBaselineStore.current())
    },
    groundNear = { latitude, longitude -> barometerBaselineStore.current().knowsGroundAt(latitude, longitude) },
  )
  private val surveillanceController = SurveillanceController(context)

  // Un solo EngineHttp per tutta l'app, con lo User-Agent descrittivo che MET Norway pretende
  // e gli altri apprezzano: lo usano i provider (fase 6), l'updater e la config remota (fase 18).
  private val engineHttp = http ?: EngineHttp(userAgent = Release.userAgent)

  // Il rilascio (fase 18): l'aggiornamento in-app e la meta' remota dell'engine leggono lo
  // stesso manifest.json del Pampa Store; il canale seguito e' una scelta dell'utente.
  val updater = fluidWeatherUpdater(appContext, engineHttp)
  val remoteConfig = fluidWeatherRemoteConfig(appContext, engineHttp)
  val firstUseStore = EngineFirstUseStore(appContext)
  val lab: FluidLab = WeatherLab.create(appContext)
  internal val sharedForecasts: PampaSharedForecastsStore = PampaSharedForecastsStore(wipeGuard)
  val releaseSettings = ReleaseSettingsStore(
    appContext,
    defaultChannel = ReleaseSettingsStore.channelFromName(BuildConfig.DEFAULT_UPDATE_CHANNEL),
  )

  fun updateDependencies() = UpdateDependencies(
    appVersion = BuildConfig.VERSION_NAME,
    updater = updater,
    releaseSettings = releaseSettings,
    remoteConfig = remoteConfig,
  )

  // Il livello provider (fase 6): cache per-URL nella cacheDir.
  // La chiave di OpenWeatherMap sta anche negli indirizzi delle tessere che la mappa tiene su disco: se ne va con lei.
  val providerKeysStore = ProviderKeysStore(context, forgetCopies = { withContext(Dispatchers.IO) { deleteMapCacheStrict(appContext.filesDir) } })
  private val providerHttp = ProviderHttp(
    http = engineHttp,
    cache = UrlCache(File(context.cacheDir, "providers"), clock, provenClock::expiryNow),
    clock = clock,
    wipeGuard = wipeGuard,
    // FW-10 (R36): richieste HTTP condizionali con ETag/If-Modified-Since e gestione 304 Not Modified.
    conditionalRequests = true,
    onServiceTime = { host, millis -> provenClock.heard(millis, host) },
  )
  val weatherRepository = WeatherRepository(
    clients = buildWeatherClients(providerHttp),
    keysStore = providerKeysStore,
  )
  val airQualityClient = AirQualityClient(providerHttp)

  /** La climatologia della pioggia del posto: si scarica una volta a cella, si rinnova ogni sei mesi. */
  val localClimatology = LocalClimatology(providerHttp, localClimatologyStore, wipeGuard = wipeGuard, clock = clock)

  // Radar (fase 12): i fotogrammi RainViewer e il "adesso" dei pin in una chiamata sola.
  val rainViewerClient = RainViewerClient(providerHttp)
  val radarTiles = RadarTileStore(
    File(appContext.cacheDir, "radar-tiles"), engineHttp, wipeGuard = wipeGuard, expiryNow = provenClock::expiryNow,
  )
  val radarSampler = RadarSampler(
    frames = { rainViewerClient.frames() },
    tiles = radarTiles,
    // L'eta' di un fotogramma si misura con l'ora di chi l'ha fatto, non con quella del telefono.
    clock = { radarNow() ?: clock() },
    prune = { radarTiles.prune() },
    phoneAhead = { provenClock.phoneAheadMillis(RainViewerClient.MAPS_HOST) },
  )
  private fun radarNow(): Long? = provenClock.serviceNow(RainViewerClient.MAPS_HOST)

  val radarAssessmentCache = dev.pampa.fluidweather.core.weather.RadarAssessmentCache(
    File(appContext.cacheDir, "radar-assessment-inputs"), wipeGuard, clock = clock)
  val weatherBriefService = dev.pampa.fluidweather.core.weather.WeatherBriefService(
    scope = applicationScope,
    radarLoader = { latitude, longitude -> radarSampler.samplePhoneTime(latitude, longitude) },
    radarCache = radarAssessmentCache,
    wipeGuard = wipeGuard,
    clock = clock,
  )
  val pointWeatherClient = PointWeatherClient(providerHttp)

  // Fusione e punteggi (fase 7): verifiche in Room, pesi in cascata, override dell'utente.
  val verificationStore = RoomVerificationStore(database.verificationDao(), clock)
  val fusionSettingsStore = FusionSettingsStore(context, provisionalGate = storageProvisional)
  val fusionCoordinator = FusionCoordinator(
    repository = weatherRepository,
    // La pioggia non passa piu' di qui: la iscrive il registratore dei giri e la giudica il pannello.
    verifier = ForecastVerifier(store = verificationStore, clock = provenClock::expiryNow, wipeGuard = wipeGuard),
    fusion = ForecastFusion(
      ProviderScoreboard(
        store = verificationStore,
        clock = clock,
        rainVerifications = { since ->
          rainEventStore.verifications(dev.pampa.fluidweather.nowcast.verdict.ModelVersions.TAG, since)
        },
      ),
    ),
    fusionSettings = fusionSettingsStore,
    clock = clock,
    wipeGuard = wipeGuard,
  )

  /** Stadi 1-2 del nowcast: puro JVM, gli stessi bit che girano nel banco di prova. */
  val cleaningPipeline = CleaningPipeline()

  /** La memoria lenta del barometro: la quota di casa e la normale a trenta giorni. */
  val barometerBaselineStore = BarometerBaselineStore(appContext)

  /** Gli stadi 1-5 in un punto solo (fase 19): lo usano la home, il ciclo in background e l'assistente. */
  val nowcastUseCase: NowcastUseCase = NowcastUseCase(
    pressureRepository = pressureRepository,
    cleaningPipeline = cleaningPipeline,
    calibrationStore = calibrationStore,
    learningRepository = learningRepository,
    learningStore = learningStore,
    nowcastHistory = nowcastHistoryStore,
    baselineStore = barometerBaselineStore,
    // Modello v3 a 42 feature per livello di contesto (allineato a `ModelVersions.TAG` e
    // `PlattRefitPolicy.VERSION`) con analoghi spenti: riattiva il corpus Platt in produzione.
    engine = NowcastEngine.v3(analogPolicy = AnalogPolicy.OFF),
    // Lo stesso campionatore dell'assistente, gia' costruito prima del nowcast.
    radarObservation = { latitude, longitude ->
      RadarObservations.of(weatherBriefService.radarSample(latitude, longitude))
    },
    sensorAvailable = { barometer.isAvailable },
    // Il livello di contesto (NONE contro NONE_NOCLIMA) chiede solo se la cella e' su disco: niente rete.
    climatologyAvailable = { latitude, longitude -> localClimatology.cached(latitude, longitude) != null },
    localClimate = { latitude, longitude -> localClimatology.cached(latitude, longitude) },
    lastFix = lastFixStore::current,
    wipeGuard = wipeGuard,
  )

  /**
   * L'iscrizione di un giro del posto del telefono alla classifica pioggia: barometro, provider e
   * riferimenti sullo stesso istante. Lo chiama il refresher appena il giro e' scritto.
   */
  val localRoundRegistrar = LocalRoundRegistrar(
    evaluator = nowcastUseCase.asLocalEvaluator(),
    store = rainEventStore,
    recordIssue = { learningRepository.recordIssue(it) },
    climatology = { latitude, longitude -> localClimatology.cached(latitude, longitude) },
    sensorAvailable = { barometer.isAvailable },
    clock = clock,
    wipeGuard = wipeGuard,
    // Un giro datato domani si giudicherebbe con la pioggia di un altro giorno.
    phoneAhead = { provenClock.phoneAheadMillis() },
  )

  /**
   * Il giudice della pioggia: tre modelli fuori classifica, un giorno dopo la finestra. L'esito dei
   * giri del barometro torna all'apprendimento (fase 16), chiavato sull'istante del giro.
   */
  val truthPanelSettler = TruthPanelSettler(
    http = providerHttp,
    store = rainEventStore,
    observations = { since -> observationRepository.since(since) },
    onBarometerOutcome = { roundId, window, rained ->
      learningRepository.recordOutcome(NowcastOutcomeRecord(roundId, window, rained))
    },
    clock = provenClock::expiryNow,
    wipeGuard = wipeGuard,
  )

  /**
   * La ristima delle mappe di Platt per variante di contesto: ogni sei ore, con la prova fuori
   * campione. Dopo ogni ristima lo stato dell'apprendimento in cache si butta.
   */
  val plattRefitter = PlattRefitter(
    learningRepository = learningRepository,
    learningStore = learningStore,
    onRefit = { nowcastUseCase.invalidateLearning() },
    wipeGuard = wipeGuard,
    clock = clock,
  )

  val activityRecognizer = ActivityRecognizer(context, latestActivityStore)

  val samplingEngine = SamplingEngine(
    barometer = barometer,
    locationProvider = locationProvider,
    activityStore = latestActivityStore,
    activityRecognizer = activityRecognizer,
    repository = pressureRepository,
    settingsStore = samplingSettingsStore,
    surveillance = surveillanceController,
    cleaningPipeline = cleaningPipeline,
    // La soglia della sorveglianza legge la stessa tendenza del verdetto, non una sua cugina.
    cleanTrend = { nowcastUseCase.cleanTrend(hours = 3, nowMillis = clock()) },
    // Il meteo al ritmo del barometro: dopo ogni passata, il ciclo (costruito qui sotto).
    afterPass = { source ->
      backgroundCycle.run(
        if (source == SampleSource.SURVEILLANCE) CycleTrigger.SURVEILLANCE_TICK else CycleTrigger.SAMPLING_PASS,
      )
    },
    wipeGuard = wipeGuard,
    bootCountProvider = ::bootCount,
  )

  private suspend fun redateReadings() {
    provenClock.bootedAtMillis()?.let { pressureRepository.redate(it, bootCount()) }
    if (provenClock.confirmed()) {
      pressureRepository.dropFuture()
      nowcastHistoryStore.dropFuture()
    }
  }

  /** Quante volte si e' acceso questo telefono. */
  private fun bootCount(): Int? = try {
    android.provider.Settings.Global.getInt(appContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
      .takeIf { it >= 0 }
  } catch (_: Exception) {
    null
  }

  val samplingScheduler = SamplingScheduler(context, samplingSettingsStore)

  /**
   * Il cane da guardia del campionamento: verifica che il meccanismo sia ancora armato e che
   * l'archivio riceva ancora qualcosa. Senza, un lavoro periodico cancellato dal sistema fermava
   * la storia barometrica per sempre e l'unico rimedio era cancellare i dati dell'app.
   */
  val samplingHealth = SamplingHealth(
    context = appContext,
    settingsStore = samplingSettingsStore,
    repository = pressureRepository,
    scheduler = samplingScheduler,
  )
  val manualBurstController = ManualBurstController(samplingEngine, applicationScope)
  val continuousMonitor = ContinuousMonitor(samplingEngine, samplingSettingsStore)

  // Fondamenta UI (fase 8): aspetto, layout della griglia, accento derivato dal meteo.
  val appearanceSettingsStore = AppearanceSettingsStore(context, provisionalGate = storageProvisional)
  val homeLayoutStore = HomeLayoutStore(context, provisionalGate = storageProvisional)
  // Le unita' scelte (fase 17): le legge la UI, e le notifiche quando devono scrivere un numero.
  val unitsStore = UnitsStore(context, provisionalGate = storageProvisional)
  val routineWindowStore = RoutineWindowStore(context, provisionalGate = storageProvisional)
  val weatherAccent = MutableStateFlow<AccentPreset?>(null)

  // Localita' (fase 10): salvate su Room, selezione persistita, ricerca keyless.
  val savedLocationsRepository = SavedLocationsRepository(
    dao = database.savedLocationsDao(),
    wipeGuard = wipeGuard,
    provisionalGate = storageProvisional,
  )
  /** Le allerte che la Home mostrava, mentre l'Activity rinasce. */
  val homeAlertsMemory = HomeAlertsMemory()

  val selectedPlaceStore = SelectedPlaceStore()
  val geocodingClient = GeocodingClient(providerHttp)

  fun radarDependencies() = RadarDependencies(
    engineSettings = engineSettingsStore,
    rainViewer = rainViewerClient,
    pointWeather = pointWeatherClient,
    savedLocations = savedLocationsRepository,
    selectedPlaceStore = selectedPlaceStore,
    locationProvider = locationProvider,
    providerKeys = providerKeysStore,
    radarSampler = radarSampler,
    serviceNow = ::radarNow,
  )

  // Ciclo in background e notifiche (fase 11): l'istantanea che la home legge subito, i
  // quattro canali, la memoria di cio' che e' gia' stato detto.
  val weatherSnapshotStore = WeatherSnapshotStore(File(context.filesDir, "snapshots"), wipeGuard = wipeGuard)
  val snapshotRefresher = WeatherSnapshotRefresher(
    coordinator = fusionCoordinator,
    store = weatherSnapshotStore,
    onGpsRoundRegistered = { round -> localRoundRegistrar.register(round) },
    clock = clock,
    wipeGuard = wipeGuard,
    expiryNow = provenClock::expiryNow,
  )

  /** Giudizio e climatologia della pioggia, al piu' una volta l'ora: dal ciclo e all'apertura dell'app. */
  val rainTruthMaintenance = RainTruthMaintenance(
    settler = truthPanelSettler,
    climatology = localClimatology,
    throttle = rainMaintenanceStore,
    homePoint = { weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)?.let { it.latitude to it.longitude } },
    clock = clock,
  )

  /** Il telefono e' ancora dove l'ha visto l'ultimo fix? Una risposta sola per orologio e widget, la stessa del ciclo. */
  suspend fun storedGps(nowMillis: Long = clock()): ResolvedPoint? = resolveStoredGps(
    nowMillis, locationProvider.hasPermission(), lastFixStore.current(), latestActivityStore.lastInTransitMillis(),
  )

  /**
   * Il widget sta dov'e' il ciclo: quando la posizione vale ancora e, fra un giro e l'altro, dove l'ha messo l'ultimo.
   * In viaggio la posizione invecchia prima del giro dopo, e un ridisegno a meta' non deve saltare altrove.
   */
  suspend fun widgetGps(nowMillis: Long = clock()): GeoPoint? {
    if (!locationProvider.hasPermission()) return null
    val fix = lastFixStore.current() ?: return null
    val point = GeoPoint(fix.latitude, fix.longitude)
    if (resolveStoredGps(nowMillis, true, fix, latestActivityStore.lastInTransitMillis()) != null) return point
    val ledger = notificationLedgerStore.current()
    val sinceCycle = nowMillis - (ledger.lastCycleAtMillis ?: return null)
    return point.takeIf {
      ledger.lastCyclePlaceKey == WeatherSnapshot.GPS_KEY &&
        sinceCycle in 0..(samplingSettingsStore.current().mode.cadenceMinutes + LATE_CYCLE_MINUTES) * 60_000L
    }
  }

  val officialAlertsClient = OfficialAlertsClient(providerHttp, clock)
  val placeContextResolver = PlaceContextResolver(context)
  val notificationSettingsStore = NotificationSettingsStore(context, provisionalGate = storageProvisional, clock = clock)
  val notificationLedgerStore = NotificationLedgerStore(context, clock)
  val systemNotifier = SystemNotifier(context, clock)
  // Le unita' dei testi delle notifiche, tenute pronte da un collettore: la lambda viene
  // chiamata anche dal Main (la prova del ciclo dalle impostazioni), e li' un `runBlocking` su
  // una lettura del DataStore blocca la schermata.
  val notificationUnits = unitsStore.preferencesIn(applicationScope)
  val notificationTexts = ResourceNotificationTexts(context) {
    UnitFormatter(context.resources, notificationUnits.value)
  }
  val inAppAlerts = InAppAlertBus()
  val appVisibility = AppVisibility()
  /** Sessione Live Update Android 16 «Segui la pioggia» (strictly user-started, Ondata 2b / 3.4). */
  val rainFollowController = dev.pampa.fluidweather.core.cycle.RainFollowController(
    context = appContext,
    texts = notificationTexts,
    memory = rainFollowMemory,
  )
  /** L'orologio; null nelle build senza ([PhoneWatch]). */
  internal val watch: PhoneWatch? = if (watchForTest != null) watchForTest(this) else phoneWatch(appContext, this)
  val backgroundCycle = BackgroundCycle(
    rememberGps = { watch?.rememberGps(it) },
    locationProvider = locationProvider,
    savedLocations = savedLocationsRepository,
    refresher = snapshotRefresher,
    pressureRepository = pressureRepository,
    cleaningPipeline = cleaningPipeline,
    calibrationStore = calibrationStore,
    learningRepository = learningRepository,
    samplingSettings = samplingSettingsStore,
    notificationSettings = notificationSettingsStore,
    ledgerStore = notificationLedgerStore,
    nowcastHistory = nowcastHistoryStore,
    verificationStore = verificationStore,
    nowcastUseCase = nowcastUseCase,
    lastFixStore = lastFixStore,
    latestActivityStore = latestActivityStore,
    rainEventStore = rainEventStore,
    officialAlerts = officialAlertsClient,
    placeContext = placeContextResolver,
    notifier = systemNotifier,
    inAppAlerts = inAppAlerts,
    appVisibility = appVisibility,
    texts = notificationTexts,
    expiryNow = provenClock::expiryNow,
    redateReadings = ::redateReadings,
    clock = clock,
    // Solo un risparmio: con tutto spento non si sveglia un giro che aspetterebbe dieci timeout.
    networkLikelyAvailable = { networkLikelyAvailable(appContext) },
    afterCycle = { rainTruthMaintenance.runIfDue() },
    plattRefit = { plattRefitter.runIfDue(it) },
    wipeGuard = wipeGuard,
    morningAriaEnricher = { summary, _ ->
      if (!lab.isEnabled(WeatherExperiments.MorningAriaBrief)) {
        null
      } else if (!aiAssistant.remoteEnabled.first()) {
        null
      } else if (!aiAssistant.preferences.current().includePageByDefault) {
        null
      } else {
        val page = AiAssistPage(
          title = summary.title,
          lines = (summary.bigText ?: summary.text).lines().filter { it.isNotBlank() },
        )
        val prompt = if (java.util.Locale.getDefault().language.equals("it", ignoreCase = true)) {
          "Scrivi un'unica breve frase pratica (max 140 caratteri) su come organizzare la giornata basandoti solo sui fatti del riepilogo."
        } else {
          "Write one short practical sentence (max 140 chars) for the day based strictly on the summary facts."
        }
        aiAssistant.session.askBackground(prompt, page)
      }
    },
    deviceConditions = {
      val cond = dev.antigravity.fluidengine.foundation.FluidDeviceConditions.current
      if (!cond.known) {
        null
      } else {
        dev.pampa.fluidweather.core.cycle.AdaptiveRefreshContext(
          powerSave = cond.powerSave,
          meteredOrDataSaver = cond.dataSaver || cond.lowData || (cond.metered && cond.roaming),
          charging = cond.charging,
        )
      }
    },
    routineWindowsProvider = { routineWindowStore.current() },
    radarReadingProvider = { lat, lon ->
      (weatherBriefService.radarSample(lat, lon) as? dev.pampa.fluidweather.core.weather.radar.RadarSample.Ok)?.reading
    },
    rainFollowController = rainFollowController,
  )

  // Taratura iniziale (fase 15): dieci minuti in un foreground service, riferimento dai provider.
  val calibrationController = CalibrationController(
    context = appContext,
    engine = samplingEngine,
    repository = pressureRepository,
    store = calibrationStore,
    reference = { observedWipeGen -> calibrationReference(observedWipeGen) },
    scope = applicationScope,
    wipeGuard = wipeGuard,
    redateReadings = ::redateReadings,
    pastReference = ::calibrationReference,
  )

  /**
   * La pressione al mare dei provider ad [atMillis], per il punto del telefono: il riferimento. Le ore fuse coprono anche
   * le ultime ventiquattro.
   *
   * Porta con se' **il suo dove**, non solo il suo quanto: la taratura confronta ogni tratto fermo
   * col riferimento piu' vicino nel tempo e nello spazio, e senza coordinate non potrebbe.
   *
   * Eredita [observedWipeGeneration] dalla taratura chiamante (tramite [WeatherWipeEpoch]), cosi'
   * un wipe concorrente annulla sia la lettura GPS sia l'eventuale `snapshotRefresher.refresh(...)`
   * senza mai salvare uno snapshot con coordinate pre-wipe nella nuova generazione.
   */
  private suspend fun calibrationReference(
    observedWipeGeneration: Long?,
    atMillis: Long = clock(),
  ): CalibrationReferenceSample? {
    val observed = observedWipeGeneration ?: wipeGuard.snapshotGeneration()
    if (wipeGuard.generation() != observed) return null
    val epoch = WeatherWipeEpoch(wipeGuard, observed)
    return withContext(epoch) {
      val now = clock()
      val here = try {
        locationProvider.snapshot(observedWipeGeneration = observed)
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      if (!epoch.isCurrent()) return@withContext null
      val snapshot = if (here != null) {
        snapshotRefresher.fresh(WeatherSnapshot.GPS_KEY, here.latitude, here.longitude, maxAgeMillis = REFERENCE_MAX_AGE_MILLIS)
          ?: try {
            // Un giro del posto del telefono si iscrive alla classifica solo con un fix di adesso:
            // l'ultima posizione nota di ore fa aggiorna il riferimento, non la classifica.
            snapshotRefresher.refresh(
              WeatherSnapshot.GPS_KEY,
              here.latitude,
              here.longitude,
              registerPredictions = if (here.isFreshAt(now)) null else false,
            )
          } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
      } else {
        weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)?.takeIf { it.ageMillis(now) in -DataAge.CLOCK_SKEW_MILLIS..REFERENCE_MAX_AGE_MILLIS }
      } ?: return@withContext null
      if (!epoch.isCurrent()) return@withContext null
      val hour = snapshot.fused.nearestHour(atMillis)?.first ?: return@withContext null
      if (abs(hour.timestampMillis - atMillis) > 90 * 60_000L) return@withContext null
      val msl = hour.values[FusionVariables.PRESSURE_MSL]?.value ?: return@withContext null
      CalibrationReferenceSample(
        atMillis = atMillis,
        mslHpa = msl,
        temperatureCelsius = hour.values[FusionVariables.TEMPERATURE]?.value,
        latitude = here?.latitude ?: snapshot.latitude,
        longitude = here?.longitude ?: snapshot.longitude,
      )
    }
  }

  // Ecosistema IA PampAI-first (D-01): superficie «Chiedi ad Aria» via AiAssistClient + tool federati v2.
  val aiAssistant: AiAssistant = AiAssistant(
    context = appContext,
    scope = applicationScope,
    radarSampler = radarSampler,
    remoteConfig = remoteConfig,
    reportError = { error, label -> crashLog.record(error, label) },
    provisionalGate = storageProvisional,
    wipeGuard = wipeGuard,
    sources = { radarSampler ->
      AiDataSources(
        snapshotRefresher = snapshotRefresher,
        snapshotStore = weatherSnapshotStore,
        nowcast = nowcastUseCase,
        pressureRepository = pressureRepository,
        nowcastHistory = nowcastHistoryStore,
        samplingSettings = samplingSettingsStore,
        calibrationStore = calibrationStore,
        calibrationController = calibrationController,
        locationProvider = locationProvider,
        savedLocations = savedLocationsRepository,
        selectedPlaceStore = selectedPlaceStore,
        geocodingClient = geocodingClient,
        airQualityClient = airQualityClient,
        officialAlerts = officialAlertsClient,
        placeContext = PlaceContextResolver(appContext),
        verificationStore = verificationStore,
        fusionSettings = fusionSettingsStore,
        providerKeys = providerKeysStore,
        weatherRepository = weatherRepository,
        rainViewer = rainViewerClient,
        radarSampler = radarSampler,
        observations = observationRepository,
        rainEventStore = rainEventStore,
        barometerAvailable = { barometer.isAvailable },
        notificationSettings = notificationSettingsStore,
        notificationLedger = notificationLedgerStore,
        manualBurst = manualBurstController,
        unitsStore = unitsStore,
        weatherBriefService = weatherBriefService,
        routineWindowStore = routineWindowStore,
        generation = wipeGuard::generation,
      )
    },
  )

  /** Riepilogo rapido della Home: 100% deterministico sui fatti meteo locali (nessun LLM BYOK). */
  val weatherSummaryService = DeterministicWeatherSummaryGateway()

  /**
   * Epoca monotona dei wipe da remoto confermati (persistita in `noBackupFilesDir`): permette a
   * `MainActivity` (anche dopo stop o ricreazione da `Bundle`) di smontare e azzerare subito
   * bozze, `shareItem` ed eventuali export ZIP in volo in `FluidFeedbackHost`.
   */
  private val remoteWipeEpochFile = File(appContext.noBackupFilesDir, "remote-wipe-epoch")
  private val _remoteWipeEpoch = MutableStateFlow(readRemoteWipeEpoch())
  val remoteWipeEpoch: StateFlow<Long> = _remoteWipeEpoch

  private val remoteWipeUiHooks = CopyOnWriteArrayList<suspend () -> Unit>()

  init {
    // Processo nuovo: rimuove eventuali file sigillo da 0 byte lasciati da un wipe precedente.
    runCatching { FeedbackStorageBarrier.unsealIfNeeded(appContext) }
  }

  fun registerRemoteWipeUiHook(hook: suspend () -> Unit): () -> Unit {
    remoteWipeUiHooks.add(hook)
    return { remoteWipeUiHooks.remove(hook) }
  }

  private fun readRemoteWipeEpoch(): Long =
    runCatching { remoteWipeEpochFile.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() }.getOrNull() ?: 0L

  private fun bumpRemoteWipeEpochStrict(): Long {
    val next = _remoteWipeEpoch.value + 1L
    persistRemoteWipeEpochStrict(remoteWipeEpochFile, next)
    _remoteWipeEpoch.value = next
    return next
  }

  /** Porta condivisa fra backup E2E (`sync.backup`) e sincronizzazione live (`engine-sync`). */
  internal val backupGateway: FluidWeatherBackupGateway = object : FluidWeatherBackupGateway {
      override suspend fun readPlaces() = savedLocationsRepository.listAll()
      override suspend fun readSelectedPlaceId() = selectedPlaceStore.current()
      override suspend fun readSelectionVersion() = selectedPlaceStore.version()
      override suspend fun readSelectionSnapshot() = selectedPlaceStore.snapshot()
      override suspend fun restoreSelectedPlaceId(placeId: Long) = selectedPlaceStore.select(placeId)
      override suspend fun replacePlaces(places: List<dev.pampa.fluidweather.core.model.Place>) {
        savedLocationsRepository.replaceAll(places)
        selectedPlaceStore.resetToGpsIfMissing(
          validPlaceIds = places.mapTo(HashSet()) { it.id },
          preCommitVersion = selectedPlaceStore.version(),
        )
      }
      override suspend fun replacePlacesReturningSelectionVersion(
        places: List<dev.pampa.fluidweather.core.model.Place>,
        preCommitSelectionVersion: Long,
      ): Long {
        savedLocationsRepository.replaceAll(places)
        return selectedPlaceStore.resetToGpsIfMissing(
          validPlaceIds = places.mapTo(HashSet()) { it.id },
          preCommitVersion = preCommitSelectionVersion,
        )
      }

      override suspend fun recoverRecreatedFiles(
        preferences: FluidWeatherBackupSource.DecodedPreferences?,
        mergeRoutines: (List<RoutineWindow>) -> List<RoutineWindow>,
      ) {
        routineWindowStore.recoverIfNeeded(mergeRoutines)
        unitsStore.recoverIfNeeded(preferences?.units)
        notificationSettingsStore.recoverIfNeeded(preferences?.notifications)
        appearanceSettingsStore.recoverIfNeeded(preferences?.appearance, preferences?.layout)
        samplingSettingsStore.recoverIfNeeded(preferences?.sampling, preferences?.fusionOnlyProviderId)
        aiAssistant.preferences.recoverIfNeeded(preferences?.ariaIncludePage)
      }

      override suspend fun readRoutines() = routineWindowStore.currentForSync()
      override suspend fun replaceRoutines(routines: List<dev.pampa.fluidweather.core.model.RoutineWindow>) =
        routineWindowStore.replaceAll(routines)

      override suspend fun readObservations() = observationRepository.allForBackup()
      override suspend fun readMaxObservationId() = observationRepository.maxId()
      override suspend fun mergeObservations(observations: List<dev.pampa.fluidweather.core.model.Observation>) =
        observationRepository.mergeAll(observations)

      override suspend fun replaceObservations(observations: List<dev.pampa.fluidweather.core.model.Observation>) =
        observationRepository.replaceAll(observations)

      override suspend fun readUnitOverrides() = unitsStore.currentOverridesForSync()
      override suspend fun replaceUnitOverrides(overrides: dev.pampa.fluidweather.core.model.UnitOverrides) =
        unitsStore.replaceOverrides(overrides)

      override suspend fun readNotificationSettings() = notificationSettingsStore.currentForSync()
      override suspend fun replaceNotificationSettings(settings: dev.pampa.fluidweather.core.model.NotificationSettings) =
        notificationSettingsStore.replace(settings)

      override suspend fun readHomeLayoutOrder() = homeLayoutStore.currentForSync()
      override suspend fun replaceHomeLayoutOrder(order: List<String>) = homeLayoutStore.setOrder(order)

      override suspend fun readAppearanceSettings() = appearanceSettingsStore.currentForSync()
      override suspend fun replaceAppearanceSettings(settings: dev.pampa.fluidweather.core.model.AppearanceSettings) =
        appearanceSettingsStore.replace(settings)

      override suspend fun readSamplingSettings() = samplingSettingsStore.currentForSync()
      override suspend fun replaceSamplingSettings(settings: dev.pampa.fluidweather.core.data.SamplingSettings) =
        samplingSettingsStore.replace(settings)

      override suspend fun readFusionOnlyProviderId() = fusionSettingsStore.currentOnlyProviderIdForSync()?.let {
        FluidWeatherBackupSource.sanitizeProviderId(it) ?: throw UnreadablePreferenceException("Fonte non riconosciuta")
      }
      override suspend fun replaceFusionOnlyProviderId(providerId: String?) =
        fusionSettingsStore.setOnlyProvider(providerId)

      override suspend fun readAriaIncludePageByDefault() = aiAssistant.preferences.currentForSync().includePageByDefault
      override suspend fun replaceAriaIncludePageByDefault(include: Boolean) =
        aiAssistant.preferences.setIncludePageByDefault(include)

      override suspend fun afterRestore() {
        rescheduleDailySummary()
        samplingScheduler.applyCurrentMode()
      }

      override suspend fun syncStorageStrict() {
        withContext(Dispatchers.IO) { databaseSyncAction() }
      }

      override suspend fun rollbackPlacesAndSelection(
        snapshotPlaces: List<dev.pampa.fluidweather.core.model.Place>,
        writtenPlaces: List<dev.pampa.fluidweather.core.model.Place>,
        previousSelectedPlaceId: Long,
        expectedSelectionVersion: Long,
      ) {
        val survivingIds = savedLocationsRepository.rollbackRestored(snapshotPlaces, writtenPlaces)
        selectedPlaceStore.rollbackSelection(expectedSelectionVersion, previousSelectedPlaceId, survivingIds)
      }

      override suspend fun rollbackRoutines(
        snapshotRoutines: List<dev.pampa.fluidweather.core.model.RoutineWindow>,
        writtenRoutines: List<dev.pampa.fluidweather.core.model.RoutineWindow>,
      ) = routineWindowStore.rollbackRestored(snapshotRoutines, writtenRoutines)

      override suspend fun rollbackObservations(insertedIds: Set<Long>) =
        observationRepository.rollbackRestored(insertedIds)

      override suspend fun rollbackObservationsSince(
        minExclusiveId: Long,
        writtenObservations: List<dev.pampa.fluidweather.core.model.Observation>,
      ) = observationRepository.rollbackRestoredSince(minExclusiveId, writtenObservations)

      override suspend fun rollbackUnitOverrides(
        expected: dev.pampa.fluidweather.core.model.UnitOverrides,
        previous: dev.pampa.fluidweather.core.model.UnitOverrides,
      ) = unitsStore.rollbackOverrides(expected, previous)

      override suspend fun rollbackNotificationSettings(
        expected: dev.pampa.fluidweather.core.model.NotificationSettings,
        previous: dev.pampa.fluidweather.core.model.NotificationSettings,
      ) = notificationSettingsStore.rollback(expected, previous)

      override suspend fun rollbackHomeLayoutOrder(expected: List<String>, previous: List<String>) =
        homeLayoutStore.rollback(expected, previous)

      override suspend fun rollbackAppearanceSettings(
        expected: dev.pampa.fluidweather.core.model.AppearanceSettings,
        previous: dev.pampa.fluidweather.core.model.AppearanceSettings,
      ) = appearanceSettingsStore.rollback(expected, previous)

      override suspend fun rollbackSamplingSettings(
        expected: dev.pampa.fluidweather.core.data.SamplingSettings,
        previous: dev.pampa.fluidweather.core.data.SamplingSettings,
      ) = samplingSettingsStore.rollback(expected, previous)

      override suspend fun rollbackFusionOnlyProviderId(expected: String?, previous: String?) =
        fusionSettingsStore.rollbackOnlyProvider(expected, previous)

      override suspend fun rollbackAriaIncludePageByDefault(expected: Boolean, previous: Boolean) =
        aiAssistant.preferences.rollbackIncludePageByDefault(expected, previous)

      override suspend fun mergeSyncedPlacesReturningSelectionVersion(
        capturedPlaces: List<dev.pampa.fluidweather.core.model.Place>,
        syncedPlaces: List<dev.pampa.fluidweather.core.model.Place>,
        maxPlaces: Int,
        replaceForeignLocal: Boolean,
        preCommitSelectionVersion: Long,
        beforeCommit: (List<dev.pampa.fluidweather.core.model.Place>, List<dev.pampa.fluidweather.core.model.Place>) -> Unit,
      ): Pair<dev.pampa.fluidweather.core.data.PlacesSyncMergeResult, Long> {
        val result = savedLocationsRepository.mergeSynced(
          captured = capturedPlaces,
          synced = syncedPlaces,
          maxPlaces = maxPlaces,
          replaceForeignLocal = replaceForeignLocal,
          beforeCommit = beforeCommit,
        )
        val selectionVersion = if (result.applied) {
          selectedPlaceStore.resetToGpsIfMissing(
            validPlaceIds = result.survivingIds,
            preCommitVersion = preCommitSelectionVersion,
          )
        } else {
          selectedPlaceStore.version()
        }
        return result to selectionVersion
      }

      override suspend fun mergeSyncedRoutines(
        capturedRoutines: List<dev.pampa.fluidweather.core.model.RoutineWindow>,
        syncedRoutines: List<dev.pampa.fluidweather.core.model.RoutineWindow>,
        maxRoutines: Int,
        replaceForeignLocal: Boolean,
        renamedCapturedIds: Map<String, String>,
        beforeCommit: (List<dev.pampa.fluidweather.core.model.RoutineWindow>, List<dev.pampa.fluidweather.core.model.RoutineWindow>) -> Unit,
      ) = routineWindowStore.mergeSynced(
        captured = capturedRoutines,
        synced = syncedRoutines,
        maxRoutines = maxRoutines,
        replaceForeignLocal = replaceForeignLocal,
        renamedCapturedIds = renamedCapturedIds,
        beforeCommit = beforeCommit,
      )

      override suspend fun mergeSyncedUnitOverrides(
        captured: dev.pampa.fluidweather.core.model.UnitOverrides,
        remote: dev.pampa.fluidweather.core.model.UnitOverrides,
        baseline: dev.pampa.fluidweather.core.model.UnitOverrides?,
        replaceForeignLocal: Boolean,
        beforeCommit: (dev.pampa.fluidweather.core.model.UnitOverrides, dev.pampa.fluidweather.core.model.UnitOverrides) -> Unit,
      ) = unitsStore.mergeSynced(captured, remote, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedNotificationSettings(
        captured: dev.pampa.fluidweather.core.model.NotificationSettings,
        remote: dev.pampa.fluidweather.core.model.NotificationSettings,
        baseline: dev.pampa.fluidweather.core.model.NotificationSettings?,
        replaceForeignLocal: Boolean,
        beforeCommit: (dev.pampa.fluidweather.core.model.NotificationSettings, dev.pampa.fluidweather.core.model.NotificationSettings) -> Unit,
      ) = notificationSettingsStore.mergeSynced(captured, remote, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedHomeLayoutOrder(
        captured: List<String>,
        remote: List<String>,
        baseline: List<String>?,
        replaceForeignLocal: Boolean,
        beforeCommit: (List<String>, List<String>) -> Unit,
      ) = homeLayoutStore.mergeSynced(captured, remote, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedAppearanceSettings(
        captured: dev.pampa.fluidweather.core.model.AppearanceSettings,
        remote: dev.pampa.fluidweather.core.model.AppearanceSettings,
        baseline: dev.pampa.fluidweather.core.model.AppearanceSettings?,
        replaceForeignLocal: Boolean,
        beforeCommit: (dev.pampa.fluidweather.core.model.AppearanceSettings, dev.pampa.fluidweather.core.model.AppearanceSettings) -> Unit,
      ) = appearanceSettingsStore.mergeSynced(captured, remote, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedSamplingSettings(
        captured: dev.pampa.fluidweather.core.data.SamplingSettings,
        remote: dev.pampa.fluidweather.core.data.SamplingSettings,
        baseline: dev.pampa.fluidweather.core.data.SamplingSettings?,
        replaceForeignLocal: Boolean,
        beforeCommit: (dev.pampa.fluidweather.core.data.SamplingSettings, dev.pampa.fluidweather.core.data.SamplingSettings) -> Unit,
      ) = samplingSettingsStore.mergeSynced(captured, remote, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedFusionOnlyProviderId(
        captured: String?,
        remote: String?,
        hasBaseline: Boolean,
        baseline: String?,
        replaceForeignLocal: Boolean,
        beforeCommit: (String?, String?) -> Unit,
      ) = fusionSettingsStore.mergeSynced(captured, remote, hasBaseline, baseline, replaceForeignLocal, beforeCommit)

      override suspend fun mergeSyncedAriaIncludePageByDefault(
        captured: Boolean,
        remote: Boolean,
        baseline: Boolean?,
        replaceForeignLocal: Boolean,
        beforeCommit: (Boolean, Boolean) -> Unit,
      ) = aiAssistant.preferences.mergeSyncedIncludePageByDefault(captured, remote, baseline, replaceForeignLocal, beforeCommit)
  }

  /**
   * Sorgente di backup cifrato E2E per Account Pampa (`PampaBackupSource` / `PampaBackupFormat`):
   * serializza e ripristina localita', Momenti, segnalazioni utente e preferenze senza mai toccare
   * chiavi API del vault, archivi grezzi del barometro o cache.
   */
  val backupSource: FluidWeatherBackupSource = FluidWeatherBackupSource(
    gateway = backupGateway,
    appVersion = BuildConfig.VERSION_NAME,
    appId = appContext.packageName,
    syncIds = { syncService.syncIds() },
  )

  /** Client produzione `sync.backup` (`KeyPurpose.BACKUP` + `GET/PUT /v1/backups`). */
  internal val backupService: PampaBackupService = PampaBackupService(
    source = backupSource,
    account = SystemBackupAccountPort(
      context = appContext,
      remoteWipeCallbacksCompleted = remoteWipeCallbacksCounter::get,
    ),
    http = UrlConnectionBackupHttp(),
    stateDir = appContext.noBackupFilesDir,
    wipeGuard = wipeGuard,
    provisionalRestoreGate = null,
    onProvisionalChanged = ::updateBackupProvisional,
    onCompleteInterruptedWipe = { allowRetireProfileMarker, expectedWipeGen ->
      completeInterruptedWipeIfPending(
        allowRetireProfileMarker = allowRetireProfileMarker,
        expectedWipeGenForProfileRetire = expectedWipeGen,
      )
    },
    isSharedPersonalStoreCleanForAccount = { accountId ->
      !syncService.needsSwitchResetFor(accountId)
    },
    ensureSharedStoreOwnerForRestore = { accountId ->
      syncService.ensureOwnerBoundForBackupRestore(accountId)
    },
    isSharedPersonalStoreOwnedBy = { accountId ->
      syncService.isOwnedByAccountCleanly(accountId)
    },
    storageStateVersion = { syncService.storageStateVersion() },
    recoverBeforeRestore = { accountId -> syncService.recoverBeforeRestore(accountId) },
    onRestored = { accountId, restored -> syncService.rememberRestored(accountId, restored) },
  )

  /** Client live multi-dispositivo `engine-sync` (`KeyPurpose.APP` + `/v1/sync/{collection}`). */
  internal val syncService: FluidWeatherSyncService = FluidWeatherSyncService.forApp(
    context = appContext,
    gateway = backupGateway,
    wipeGuard = wipeGuard,
    isStorageReady = { backupService.startupRecoveryReady.value },
    provisionalSequence = { backupService.provisionalSequence() },
    onSyncProvisionalChanged = ::updateSyncProvisional,
    onAccountSwitchClear = {
      runCatching { manualBurstController.cancel() }
      runCatching { calibrationController.cancel() }
      watch?.clear()
    },
    afterAccountSwitchClear = { watch?.afterWipe() },
    manualSyncScope = applicationScope,
  )

  /**
   * Seqlock combinato lock-free di backup + sync:
   * - bit 0 = `1` (dispari) se ALMENO UNO tra backup o sync e' in finestra provvisoria;
   * - bit superiori = somma monotona delle finestre completate di entrambi.
   */
  internal fun combinedProvisionalSequence(): Long {
    val b = backupService.provisionalSequence()
    val s = syncService.syncProvisionalSequence()
    val odd = ((b and 1L) != 0L) || ((s and 1L) != 0L)
    return (((b ushr 1) + (s ushr 1)) shl 1) or (if (odd) 1L else 0L)
  }

  /** Vero solo quando backup, sync, conferma account a freddo ed eventuale cambio account `A -> B` sono tutti puliti. */
  internal fun isAllStorageReady(): Boolean {
    if (!backupService.startupRecoveryReady.value) return false
    if (syncService.isSyncProvisional() || syncService.hasPendingStorageRecovery()) return false
    val gate = syncService.storageGateState.value
    if (!gate.ready || !gate.accountConfirmed) return false
    val cached = dev.antigravity.fluidengine.account.PampaAccount.state(appContext).value
    val liveId = (cached as? dev.antigravity.fluidengine.account.AccountState.SignedIn)
      ?.profile?.id?.takeIf { it.isNotBlank() }
    if (liveId != null && gate.boundAccountId != null && gate.boundAccountId != liveId) return false
    return true
  }

  /**
   * Fotografa un [dev.pampa.fluidweather.pampai.StorageGuardToken] legato all'account attivo e alle
   * generazioni correnti (wipe, sync, seqlock) per proteggere una chiamata PampAI dalla creazione di
   * `context()` fino a `describe()`, `run()` e `BridgeActionSink.perform()`.
   */
  internal fun captureStorageGuardToken(): dev.pampa.fluidweather.pampai.StorageGuardToken? {
    if (!isAllStorageReady()) return null
    val seqBefore = combinedProvisionalSequence()
    if ((seqBefore and 1L) != 0L) return null
    val wipeGen = wipeGuard.generation()
    val syncVer = syncService.storageStateVersion()
    val cached = dev.antigravity.fluidengine.account.PampaAccount.state(appContext).value
    val accountId = (cached as? dev.antigravity.fluidengine.account.AccountState.SignedIn)
      ?.profile?.id?.takeIf { it.isNotBlank() }
    if (accountId != null && syncService.needsSwitchResetFor(accountId)) return null
    val seqAfter = combinedProvisionalSequence()
    if (seqAfter != seqBefore ||
      wipeGuard.generation() != wipeGen ||
      syncService.storageStateVersion() != syncVer ||
      !isAllStorageReady()
    ) {
      return null
    }
    return dev.pampa.fluidweather.pampai.StorageGuardToken(
      accountId = accountId,
      wipeGen = wipeGen,
      syncStateVersion = syncVer,
      combinedProvisionalSeq = seqBefore,
    )
  }

  /** Verifica che account, wipe, sync e seqlock siano ancora identici al token fotografato in `context()`. */
  internal fun isStorageGuardTokenValid(token: dev.pampa.fluidweather.pampai.StorageGuardToken): Boolean {
    if (!isAllStorageReady()) return false
    if (wipeGuard.generation() != token.wipeGen) return false
    if (syncService.storageStateVersion() != token.syncStateVersion) return false
    val curSeq = combinedProvisionalSequence()
    if ((curSeq and 1L) != 0L || curSeq != token.combinedProvisionalSeq) return false
    val cached = dev.antigravity.fluidengine.account.PampaAccount.state(appContext).value
    val liveId = (cached as? dev.antigravity.fluidengine.account.AccountState.SignedIn)
      ?.profile?.id?.takeIf { it.isNotBlank() }
    if (liveId != token.accountId) return false
    if (liveId != null && syncService.needsSwitchResetFor(liveId)) return false
    return true
  }

  /**
   * Recovery unificato di avvio (backup + sync, rigorosamente sequenziale senza annidamento di
   * mutex e SENZA rete relay): completa eventuali wipe interrotti, WAL di ripristino backup, WAL
   * di rollback apply sync e svuotamenti locali per cambio account (`A -> B`) prima di esporre gli
   * store personali a Home, widget, `DailySummaryReceiver` o `WeatherToolHostProvider`.
   */
  internal suspend fun recoverStorageOnStartup(): Boolean {
    if (!backupService.recoverOnStartup()) return false
    if (!syncService.recoverPendingSyncStorage()) return false
    // A processo freddo, se lo store locale e' legato a un account A, esige conferma LIVE dallo
    // Store (IPC locale, zero rete relay!) PRIMA di aprire la UI o i reader esterni (impedisce di
    // esporre i dati di A mentre lo Store e' gia' passato a B e l'IPC e' ancora in ritardo!).
    if (!syncService.confirmStartupAccountIfBound()) return false
    val cached = dev.antigravity.fluidengine.account.PampaAccount.state(appContext).value
    if (cached is dev.antigravity.fluidengine.account.AccountState.SignedIn) {
      val id = cached.profile.id.takeIf { it.isNotBlank() }
      if (id != null && syncService.needsSwitchResetFor(id)) {
        if (!syncService.completeAccountSwitchLocallyIfNeeded(id)) return false
        if (syncService.needsSwitchResetFor(id)) return false
      }
    }
    return isAllStorageReady()
  }

  /** Dati e privacy: via tutto l'archivio locale; le impostazioni restano. */
  suspend fun wipeAllData() = wipeInternal(includePersonalProfile = false, keepProfileMarker = true)

  /**
   * Uscita da remoto confermata da Pampa Store (`PampaAccount.onWiped`): dentro la STESSA sezione
   * critica di [wipeGuard] cancella archivi, localita' salvate, Momenti, chiavi API nel vault,
   * ultima attivita'/transiti, crash log, file temporanei feedback/condivisione, stato locale
   * backup e preferenze personali del profilo. Qualsiasi file residuo non eliminabile propaga
   * `IOException` cosi' R2 ripete il wipe invece di segnarlo completato.
   *
   * Mantiene intenzionalmente su disco il marker `"profile"` (`keepProfileMarker = true`) finche'
   * `PampaAccountClient.wipeLocked()` non ha scritto durabilmente `CACHE_WIPED` e rilasciato
   * `sessionLock`: il ritiro avviene solo dentro `backupService.recoverOnStartup()` dopo la
   * conferma dallo Store, chiudendo la finestra di crash fra fine handler e scrittura di `CACHE_WIPED`.
   */
  suspend fun wipeOnRemoteSignOut() {
    wipeInternal(includePersonalProfile = true, keepProfileMarker = true)
    remoteWipeCallbacksCounter.incrementAndGet()
    if (!backupService.isInStartupRecovery()) {
      _externalRemoteWipeCompleted.value = externalRemoteWipeCounter.incrementAndGet()
    }
  }

  /**
   * Completa in modo idempotente un wipe interrotto rivalutando il marker su disco DENTRO
   * `DataWipeGuard.mutex` (`wipeWithDomainMarkersIf`): se un altro thread ha gia' completato il
   * wipe e rimosso il marker, ritorna `false` senza toccare eventuali dati aggiunti nel frattempo.
   * Un marker `"profile"` osservato sotto il guardiano viene ritirato SOLO se
   * [allowRetireProfileMarker] e' `true` (Store confermato per un wipe di profilo), chiudendo ogni
   * TOCTOU fra una lettura `"archive"` fuori lock e una promozione concorrente a `"profile"`.
   */
  suspend fun completeInterruptedWipeIfPending(
    allowRetireProfileMarker: Boolean = false,
    expectedWipeGenForProfileRetire: Long? = null,
  ): Boolean = withContext(NonCancellable) {
    var ranProfile = false
    var observedGenBeforeIncrement = -1L
    val ran = try {
      wipeGuard.wipeWithDomainMarkersIf(
        shouldWipe = {
          observedGenBeforeIncrement = wipeGuard.generation()
          backupService.readWipeMarkerModeInsideGuard() != null
        },
      ) { markCleared ->
        val markerProfile = backupService.readWipeMarkerModeInsideGuard() ?: return@wipeWithDomainMarkersIf
        val freshWipeInterleaved = expectedWipeGenForProfileRetire != null &&
          observedGenBeforeIncrement != expectedWipeGenForProfileRetire
        val keepThisMarker = markerProfile && (!allowRetireProfileMarker || freshWipeInterleaved)
        ranProfile = wipeInternalInsideGuard(
          includePersonalProfile = markerProfile,
          markCleared = markCleared,
          keepMarker = keepThisMarker,
          keepProfileMarker = false,
        )
      }
    } finally {
      watch?.afterWipe()
    }
    if (ran) {
      nowcastUseCase.invalidateLearning()
      if (ranProfile) {
        rescheduleAfterProfileWipeBestEffort()
      }
    }
    ran
  }

  private suspend fun wipeInternal(
    includePersonalProfile: Boolean,
    keepProfileMarker: Boolean,
  ) = withContext(NonCancellable) {
    // Sotto un unico lucchetto del guardiano e sotto NonCancellable: uno scope Compose che muore
    // non puo' mai annullare un wipe fra il `DELETE` Room e il relativo `markCleared(...)`.
    // Il marker durevole DEVE essere persistito prima della prima scrittura distruttiva: se fallisce,
    // il wipe esce immediatamente con zero mutazioni sugli store. Se esisteva un marker profilo
    // incompleto, anche un wipe locale viene promosso a profilo completo e mantiene il marker profilo
    // finche' `recoverOnStartup()` non verifica `CACHE_WIPED` con lo Store.
    var effectiveProfile = includePersonalProfile
    try {
      wipeGuard.wipeWithDomainMarkers { markCleared ->
        effectiveProfile = wipeInternalInsideGuard(
          includePersonalProfile = includePersonalProfile,
          markCleared = markCleared,
          keepMarker = false,
          keepProfileMarker = keepProfileMarker,
        )
      }
    } finally {
      watch?.afterWipe()
    }
    // La cache dell'apprendimento da un'ora teneva in vita le mappe appena cancellate.
    nowcastUseCase.invalidateLearning()
    if (effectiveProfile) {
      rescheduleAfterProfileWipeBestEffort()
    }
  }

  private suspend fun rescheduleAfterProfileWipeBestEffort() {
    try {
      rescheduleDailySummary()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      // Riallineamento allarme best-effort a wipe gia' completato.
    }
    try {
      samplingScheduler.applyCurrentMode()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      // Riallineamento WorkManager best-effort a wipe gia' completato.
    }
  }

  private suspend fun wipeInternalInsideGuard(
    includePersonalProfile: Boolean,
    markCleared: (WipeDomain) -> Unit,
    keepMarker: Boolean,
    keepProfileMarker: Boolean,
  ): Boolean {
    val effectiveProfile = backupService.beginWipeMarkerStrict(includeProfile = includePersonalProfile)
    val shouldKeepMarker = keepMarker || (keepProfileMarker && effectiveProfile)
    if (shouldKeepMarker) {
      backupService.markRecoveryPending()
    }
    var firstError: Throwable? = null
    val clearedDomains = linkedSetOf<WipeDomain>()
    // I domini su Room (`OBSERVATIONS`, `PLACES`) vengono marcati in `DataWipeGuard` SOLO dopo il
    // successo di `databaseSyncAction()` (`PRAGMA wal_checkpoint(FULL)`): se il checkpoint fallisce,
    // nessun `restore()` concorrente puo' vedere `allDomainsClearedIn == true` ed eliminare il WAL.
    val pendingRoomDomains = linkedSetOf<WipeDomain>()
    fun recordDomainCleared(domain: WipeDomain, requiresSqliteCheckpoint: Boolean = false) {
      if (requiresSqliteCheckpoint) {
        pendingRoomDomains += domain
      } else {
        clearedDomains += domain
        markCleared(domain)
      }
    }
    suspend fun runStep(block: suspend () -> Unit): Boolean = try {
      block()
      true
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (failure: Throwable) {
      if (firstError == null) firstError = failure else firstError?.addSuppressed(failure)
      false
    }

    runStep { withContext(Dispatchers.IO) { rainFollowController.onWipe() } }
    runStep { surveillanceController.stop(clearSnooze = effectiveProfile) }
    runStep { manualBurstController.cancel() }
    runStep { calibrationController.cancel() }
    runStep { watch?.clear() }
    runStep { weatherBriefService.clear() }
    runStep { pressureRepository.clear() }
    runStep { verificationStore.clear() }
    runStep { nowcastHistoryStore.clear() }
    if (runStep { observationRepository.clear() }) {
      recordDomainCleared(WipeDomain.OBSERVATIONS, requiresSqliteCheckpoint = true)
    }
    runStep { calibrationStore.clear() }
    runStep { barometerBaselineStore.clear() }
    runStep { learningRepository.clear() }
    runStep { learningStore.clear() }
    // Le righe della classifica pioggia e tutto cio' che dice dove sei stato: l'ultimo fix,
    // l'ultima attivita'/transito e le climatologie per cella (svuota anche il freno del giudice).
    runStep { rainEventStore.clear() }
    runStep { lastFixStore.clear() }
    runStep { latestActivityStore.clear() }
    runStep { localClimatologyStore.clear() }
    runStep { notificationLedgerStore.update { NotificationLedger() } }
    runStep { systemNotifier.clear() }
    runStep { weatherSnapshotStore.clear() }
    runStep { deleteDirectoryStrict(File(appContext.cacheDir, "providers")) }
    runStep { radarTiles.clear() }
    runStep { deleteMapCacheStrict(appContext.filesDir) }
    // Sempre, non solo uscendo dall'account: chi cancella tutto, magari prima di dare via il telefono, non se le aspetta li'.
    runStep { providerKeysStore.clear() }
    runStep { aiAssistant.clearOnWipe(strict = effectiveProfile) }
    runStep { sharedForecasts.clear() }
    runStep { FluidDiagnostics.get()?.clear() }
    if (effectiveProfile) {
      runStep { lab.resetAll() }
      if (runStep {
          savedLocationsRepository.clear()
          selectedPlaceStore.select(dev.pampa.fluidweather.core.model.Place.GPS_ID)
        }
      ) {
        recordDomainCleared(WipeDomain.PLACES, requiresSqliteCheckpoint = true)
      }
      if (runStep { routineWindowStore.clear() }) recordDomainCleared(WipeDomain.ROUTINES)
      if (runStep { fusionSettingsStore.setOnlyProvider(null) }) recordDomainCleared(WipeDomain.FUSION_ONLY)
      if (runStep { homeLayoutStore.setOrder(emptyList()) }) recordDomainCleared(WipeDomain.HOME_LAYOUT)
      if (runStep { unitsStore.resetAll() }) recordDomainCleared(WipeDomain.UNITS)
      if (runStep { appearanceSettingsStore.replace(dev.pampa.fluidweather.core.model.AppearanceSettings()) }) {
        recordDomainCleared(WipeDomain.APPEARANCE)
      }
      if (runStep { samplingSettingsStore.replace(dev.pampa.fluidweather.core.data.SamplingSettings()) }) {
        recordDomainCleared(WipeDomain.SAMPLING)
      }
      if (runStep { notificationSettingsStore.replace(dev.pampa.fluidweather.core.model.NotificationSettings()) }) {
        recordDomainCleared(WipeDomain.NOTIFICATIONS)
      }
      if (runStep { aiAssistant.preferences.setIncludePageByDefault(true) }) {
        recordDomainCleared(WipeDomain.ARIA_PREFS)
      }
      runStep { crashLog.clearStrict() }
      runStep { syncService.wipeLocalSyncStateStrict() }
      // Persiste in modo stretto l'epoca del wipe (propaga IOException se fallisce cosi' R2 ripete
      // il wipe) e chiude/smonta l'eventuale UI di feedback PRIMA di sigillare cache/share.
      runStep { bumpRemoteWipeEpochStrict() }
      remoteWipeUiHooks.forEach { hook ->
        try {
          hook()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // Prosegue sempre con la cancellazione e il sigillo stretto su disco.
        }
      }
      runStep { FeedbackStorageBarrier.sealStrict(appContext) }
    }
    // Barriera di durabilita' SQLite (`PRAGMA wal_checkpoint(FULL)`) PRIMA di marcare i domini
    // Room in `DataWipeGuard`, potare il WAL e ritirare il marker di wipe: evita che un blackout
    // annulli le DELETE Room dopo la rimozione del journal WAL o del marker di wipe.
    val dbSynced = runStep { withContext(Dispatchers.IO) { databaseSyncAction() } }
    if (dbSynced) {
      for (domain in pendingRoomDomains) {
        clearedDomains += domain
        markCleared(domain)
      }
      runStep { backupService.clearLocalStateStrict(clearedDomains) }
    }
    if (firstError == null && !shouldKeepMarker) {
      runStep { backupService.finishWipeMarkerStrict() }
    }
    if (firstError != null || shouldKeepMarker) {
      backupService.markRecoveryPending()
    }
    firstError?.let { throw it }
    return effectiveProfile
  }

  private fun deleteDirectoryStrict(dir: File) {
    if (!dir.exists()) return
    if (!dir.deleteRecursively() || dir.exists()) {
      throw java.io.IOException("Impossibile eliminare la cartella ${dir.name}")
    }
  }

  /**
   * 2.2.1 · L'archivio di MapLibre: le tessere viste sulla mappa del radar, cioe' i posti guardati, con l'indirizzo da cui
   * venivano. Quello di OpenWeatherMap contiene la chiave dell'utente. Lo tiene la libreria per conto suo in `filesDir`, col
   * giornale di SQLite accanto.
   */
  private fun deleteMapCacheStrict(filesDir: File) {
    filesDir.listFilesStrict().filter { it.name.startsWith(MAP_CACHE_FILE) }.forEach { file ->
      if (!file.delete() && file.exists()) throw IOException("Impossibile eliminare l'archivio della mappa ${file.name}")
    }
  }

  private val summarySchedule = Mutex()

  suspend fun rescheduleDailySummary(recoverToday: Boolean = true): Unit = summarySchedule.withLock {
    val choice = notificationSettingsStore.summaryChoice()
    val settings = choice.settings
    if (!settings.dailySummary) {
      DailySummaryAlarm.cancel(appContext)
      return@withLock
    }
    val now = clock()
    val zone = java.time.ZoneId.systemDefault()
    DailySummaryAlarm.schedule(appContext, settings.summaryHour, settings.summaryMinute, zone, now)
    if (recoverToday) recoverSummary(choice, now, zone, onlyBlocked = false)
  }

  /** Anche quando il permesso torna dalla finestra di Android senza riavviare il processo. */
  suspend fun retryBlockedSummary() = summarySchedule.withLock {
    recoverSummary(notificationSettingsStore.summaryChoice(), clock(), java.time.ZoneId.systemDefault(), onlyBlocked = true)
  }

  private suspend fun recoverSummary(choice: SummaryChoice, now: Long, zone: java.time.ZoneId, onlyBlocked: Boolean) {
    if (!choice.settings.dailySummary) return
    val ledger = notificationLedgerStore.current()
    val due = DailySummaryAlarm.dueToday(choice, ledger.summaryEpochDay, now, zone) ?: return
    if (ledger.summaryBlockedAtMillis == due) {
      if (!systemNotifier.canPostSummary()) return
      val delay = DailySummaryAlarm.retryDelay(choice, due, now, zone) ?: return
      DailySummaryWork.enqueueRun(appContext, due, zone.id, delay, resumed = true).await()
    } else if (!onlyBlocked) {
      DailySummaryWork.enqueueRun(appContext, due, zone.id).await()
    }
  }

  internal companion object {
    /**
     * Oltre tre ore un'istantanea non e' piu' un riferimento per tarare un barometro: la pressione
     * al mare si muove piano, ma non e' immobile, e un bias sbagliato resta sbagliato per giorni.
     */
    const val REFERENCE_MAX_AGE_MILLIS = 3 * 3_600_000L

    /** Il nome che MapLibre da' al suo archivio (`FileSource`, `libmaplibre.so`). */
    const val MAP_CACHE_FILE = "mbgl-offline.db"

    /** Di quanto un giro puo' tardare sulla sua cadenza prima che il widget smetta di fidarsi del precedente. */
    private const val LATE_CYCLE_MINUTES = 15

    /**
     * Persiste atomicamente l'epoca di remote wipe (`fsync` + `ATOMIC_MOVE`, nessun fallback non
     * atomico); lancia [IOException] se la scrittura, lo spostamento atomico o la verifica fallisce.
     */
    fun persistRemoteWipeEpochStrict(target: File, epoch: Long) {
      val parent = target.parentFile
      if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
        throw IOException("Impossibile creare la cartella per ${target.name}")
      }
      val temp = File.createTempFile("${target.name}.", ".tmp", parent)
      try {
        FileOutputStream(temp).use { out ->
          out.write(epoch.toString().toByteArray(Charsets.UTF_8))
          out.flush()
          out.fd.sync()
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        if (parent != null && parent.isDirectory) {
          FileChannel.open(parent.toPath(), StandardOpenOption.READ).use { it.force(true) }
        }
      } finally {
        if (temp.exists()) temp.delete()
      }
      val verified = runCatching { target.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()?.toLongOrNull() }.getOrNull()
      if (verified != epoch) {
        throw IOException("Impossibile verificare la persistenza di ${target.name}")
      }
    }
  }
}
