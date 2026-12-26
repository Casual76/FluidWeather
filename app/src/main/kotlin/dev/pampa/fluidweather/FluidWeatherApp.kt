package dev.pampa.fluidweather

import android.app.Application
import dev.pampa.fluidweather.core.ui.WidgetPlaceTarget
import dev.pampa.fluidweather.wear.WatchRuntime
import android.content.ComponentName
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaPeople
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsConfig
import dev.antigravity.fluidengine.net.EngineConditions
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.notify.FluidNotifyEvent
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareFiles
import dev.pampa.fluidweather.account.PampaSharedForecastsStore
import dev.pampa.fluidweather.account.SyncStorageGateState
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.lab.WeatherExperiments
import dev.pampa.fluidweather.core.cycle.BackgroundCycle
import dev.pampa.fluidweather.core.cycle.CycleRuntime
import dev.pampa.fluidweather.core.cycle.NotificationActionKeys
import dev.pampa.fluidweather.core.cycle.RainFollowSnapshot
import dev.pampa.fluidweather.core.cycle.RainFollowStage
import dev.pampa.fluidweather.core.cycle.WeatherNotifyChannels
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.SamplingEngine
import dev.pampa.fluidweather.core.sensor.SamplingHealth
import dev.pampa.fluidweather.core.sensor.SamplingScheduler
import dev.pampa.fluidweather.core.sensor.SensorRuntime
import dev.pampa.fluidweather.core.ui.TutorialCatalog
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRuntime
import dev.pampa.fluidweather.feature.appwidget.installAppWidgetUpdates
import dev.pampa.fluidweather.feature.appwidget.matchesWidgetGps
import dev.pampa.fluidweather.feature.appwidget.notifyAppWidgetConfigurationChanged
import dev.pampa.fluidweather.feature.appwidget.widgetRefreshTriggers
import dev.pampa.fluidweather.feedback.WeatherReportSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Il punto in cui il campionamento parte e resta in piedi: il grafo si costruisce qui, la
 * modalita' corrente si riapplica a ogni avvio del processo (worker e allarmi arrivano anche a
 * processo appena nato, e trovano tutto pronto attraverso [SensorRuntime]).
 */
class FluidWeatherApp : Application(), SensorRuntime, CycleRuntime, AppWidgetRuntime, WatchRuntime {

  override lateinit var graph: AppGraph
    private set

  private var lastNotifyLocales: String? = null
  private var lastWidgetConfigSignature: String? = null

  override val samplingEngine: SamplingEngine get() = graph.samplingEngine
  override val samplingScheduler: SamplingScheduler get() = graph.samplingScheduler
  override val samplingHealth: SamplingHealth get() = graph.samplingHealth
  override val latestActivityStore: LatestActivityStore get() = graph.latestActivityStore
  override val calibrationController: CalibrationController get() = graph.calibrationController
  override val backgroundCycle: BackgroundCycle get() = graph.backgroundCycle

  override suspend fun rescheduleDailySummary(recoverToday: Boolean) = graph.rescheduleDailySummary(recoverToday)

  override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
    super.onConfigurationChanged(newConfig)
    // Lingua, paese o formato dell'ora cambiati: i formattatori e i default unita' vanno rinfrescati.
    dev.pampa.fluidweather.strings.TimeFormats.invalidate()
    val locales = newConfig.locales.toLanguageTags()
    if (locales != lastNotifyLocales) {
      lastNotifyLocales = locales
      runCatching {
        WeatherNotifyChannels.install(
          context = this,
          launchActivity = MainActivity::class.java,
          onEvent = { event -> handleNotificationEvent(event) },
        )
      }
    }
    if (::graph.isInitialized) {
      val code = newConfig.locales.get(0)?.country ?: java.util.Locale.getDefault().country
      graph.unitsStore.refreshCountry(code)
      val widgetConfig = widgetConfigSignature(newConfig)
      if (widgetConfig != lastWidgetConfigSignature) {
        lastWidgetConfigSignature = widgetConfig
        notifyAppWidgetConfigurationChanged(this, graph.applicationScope)
      }
    }
  }

  // --- AppWidgetRuntime: quel poco del grafo che serve a disegnare il widget di sistema. ---

  override val snapshotStore get() = graph.weatherSnapshotStore
  override val cachedWeatherBriefs: dev.pampa.fluidweather.core.weather.CachedWeatherBriefSource get() = graph.weatherBriefService
  override val savedLocations get() = graph.savedLocationsRepository
  override val nowcastHistory get() = graph.nowcastHistoryStore
  override suspend fun widgetGps() = graph.widgetGps()
  override val unitPreferences get() = graph.notificationUnits
  override val engineSettings get() = graph.engineSettingsStore.settings
  override val appearanceSettings get() = graph.appearanceSettingsStore.settings
  override val weatherAccent get() = graph.weatherAccent
  override val mainActivity get() = ComponentName(this, MainActivity::class.java)
  override suspend fun ensureStorageRecovered(): Boolean = graph.recoverStorageOnStartup()

  // Ondata 2c-3 · La famiglia Widget 4.0: il barometro di qui pulito dalla stessa pipeline della Home.
  override val barometerAvailable: Boolean get() = graph.barometer.isAvailable
  override suspend fun barometerCleaning(sinceMillis: Long) = graph.nowcastUseCase.clean(sinceMillis)

  override fun onCreate() {
    super.onCreate()
    graph = AppGraph(this)
    // Per primo, prima di tutto quello che potrebbe cadere: se cade il resto, la traccia resta.
    graph.crashLog.install(BuildConfig.VERSION_NAME)
    // Diagnostica locale 4.0 (zero rete: `endpoint = null`, rapporti solo sul telefono).
    FluidDiagnostics.install(
      this,
      FluidDiagnosticsConfig(
        appName = "FluidWeather",
        endpoint = null,
        crashes = true,
        systemExits = true,
        frames = graph.lab.isEnabled(WeatherExperiments.LocalJankTelemetry),
      ),
    )
    // Condizioni di rete, calore e risparmio energetico dell'engine 4.0 (luce vetro, aptica continua).
    EngineConditions.install(this)
    // Account Pampa (Fase 7): registra il wipe da remoto e avvia il client per aspetto condiviso e famiglie d'icone.
    PampaAccount.onWiped(this) {
      graph.wipeOnRemoteSignOut()
      // `wipeOnRemoteSignOut()` mantiene su disco il marker `"profile"` finche'
      // `PampaAccountClient.wipeLocked()` non ha scritto durabilmente `CACHE_WIPED` e rilasciato
      // `sessionLock`. `schedulePostWipeRecoveryIfIdle` accoda un singolo tentativo SOLO se
      // `recoverOnStartup()` non e' gia' in esecuzione (impedisce loop fuori backoff su errori
      // ripetuti di `CACHE_WIPED` o di un altro handler `onWiped`).
      graph.backupService.schedulePostWipeRecoveryIfIdle(graph.applicationScope)
    }
    // FW-11 (R36): campanello `sync.data` da Pampa Store -> pull incrementale rapido (Tablet <-> Telefono).
    PampaAccount.client(this).addChangeListener { changed ->
      if (AccountProtocol.What.SYNC_DATA in changed) {
        runCatching {
          // Coda di follow-up, non `request` (KEEP): un avviso arrivato a giro gia' in corso non si perde.
          dev.pampa.fluidweather.account.FluidWeatherSyncWork.requestFollowup(
            context = this@FluidWeatherApp,
            delayMillis = 1_000L,
          )
        }
      }
    }
    // Condivisioni Pampa People («Condivisi con te»): aggiorna lo store in memoria con guardia account/wipe.
    PampaPeople.onReceived(this) { items ->
      mergeReceivedForecastsIfUnchanged(
        wipeGuard = graph.wipeGuard,
        accountIdProvider = {
          (PampaAccount.state(this@FluidWeatherApp).value as? AccountState.SignedIn)
            ?.profile?.id?.takeIf { it.isNotBlank() }
        },
        store = graph.sharedForecasts,
        items = items,
      )
    }
    // Sezione diagnostica dell'app per «Segnala un problema» (engine-feedback, F8.94): solo metadati senza PII.
    WeatherReportSection.install(this, graph)
    // I canali esistono prima della prima notifica: Android li vuole registrati, sempre.
    lastNotifyLocales = resources.configuration.locales.toLanguageTags()
    lastWidgetConfigSignature = widgetConfigSignature(resources.configuration)
    WeatherNotifyChannels.install(
      context = this,
      launchActivity = MainActivity::class.java,
      onEvent = { event -> handleNotificationEvent(event) },
    )
    graph.applicationScope.launch {
      // Prima di qualunque lettura/scheduler/widget: risolve eventuali wipe interrotti, WAL di
      // ripristino provvisorio backup, WAL di rollback sync, svuotamenti cambio account o conferma
      // a freddo dallo Store. In un avvio headless senza UI, riprova sia su qualunque cambio stato
      // di `PampaAccount` sia con backoff esponenziale limitato (1s -> 30s) se lo Store IPC fallisce
      // temporaneamente, cosi' scheduler e `startMonitoring()` non restano mai bloccati per sempre.
      awaitStartupStorageRecovery(
        recover = { graph.recoverStorageOnStartup() },
        backupReady = graph.backupService.startupRecoveryReady,
        syncGate = graph.syncService.storageGateState,
        accountState = PampaAccount.state(this@FluidWeatherApp),
      )
      // Pulizia temporanei di condivisione oltre 24 ore (contratto FluidShareFiles.clean, off-main).
      runCatching { withContext(Dispatchers.IO) { FluidShareFiles.clean(this@FluidWeatherApp) } }
      runCatching { graph.syncService.recoverRecreatedFilesAtStartup() }
      // Ognuno nel suo `runCatching`: senza, bastava che `applyCurrentMode` lanciasse (un file di
      // preferenze corrotto, e prima non c'era un gestore della corruzione) perche' il
      // campionamento non venisse mai schedulato, in silenzio, per sempre.
      runCatching { graph.samplingScheduler.applyCurrentMode() }
      // E subito dopo si verifica che sia davvero armato: applicarlo non basta a sapere che c'e'.
      runCatching { graph.samplingHealth.check() }
      runCatching { graph.rescheduleDailySummary() }
      // La chiave dell'onboarding esce dal file della taratura, dove "cancella tutti i dati" se la
      // portava via insieme al bias e faceva ripartire la presentazione (e quindi la taratura).
      runCatching { graph.onboardingStore.migrateFromCalibrationStore() }
      // Le mappe di Platt di un altro modello (o di altre regole) si azzerano subito, non alla
      // prima ristima: un aggiornamento non deve correggere il modello nuovo con la taratura del vecchio.
      runCatching { graph.plattRefitter.ensureVersion() }
      // Una raffica di taratura rimasta senza riferimento e' ancora tutta in archivio: si ritenta
      // la stima invece di chiedere all'utente altri dieci minuti.
      runCatching { graph.calibrationController.retryPendingEstimate() }
      // Il widget di sistema si ridisegna quando cambiano i dati, il tema o le unita'. Avviato
      // solo dopo `recoverOnStartup()` per non esporre mai dati provvisori di un restore interrotto.
      graph.watch?.install()
      installAppWidgetUpdates(
        context = this@FluidWeatherApp,
        scope = graph.applicationScope,
        snapshotUpdates = graph.weatherSnapshotStore.changes,
        engineSettings = graph.engineSettingsStore.settings,
        unitPreferences = graph.notificationUnits,
        cachedInputUpdates = graph.weatherBriefService.cachedInputUpdates,
        widgetStyles = graph.appearanceSettingsStore.settings.map { it.widgetStyle },
        weatherAccent = graph.weatherAccent,
        // Ondata 2c-3 · L'istante dell'ultimo campione del barometro: il diradamento (un passo ogni venti minuti, solo
        // dove il barometro vale, solo i tre widget che lo leggono) e la protezione dagli errori di Room stanno in
        // feature-appwidget (barometerWidgetTicks, resilientWidgetTrigger).
        barometerSamples = graph.pressureRepository.latest(1).map { samples -> samples.firstOrNull()?.timestampMillis },
        // R2-6 · Una scrittura che lascia l'elenco uguale non ridisegna tutti i widget.
        placeUpdates = widgetRefreshTriggers(
          graph.savedLocationsRepository.places.distinctUntilChanged(),
          // Fuori rete il fix cambia senza una scrittura dell'istantanea.
          combine(graph.lastFixStore.fixes, graph.weatherSnapshotStore.changes) { _, _ ->
            graph.widgetGps()?.let { graph.weatherSnapshotStore.read(WeatherSnapshot.GPS_KEY)?.matchesWidgetGps(it) == true }
          }.distinctUntilChanged(),
        ),
      )
      // Sincronizzazione multi-dispositivo `engine-sync` (Fase 7b): avviata solo dopo
      // `recoverOnStartup()`, con osservazione reattiva di account e store personali.
      graph.syncService.startMonitoring(
        scope = graph.applicationScope,
        accountStates = PampaAccount.state(this@FluidWeatherApp),
        localChangeSignals = listOf(
          graph.savedLocationsRepository.places,
          graph.routineWindowStore.windows,
          graph.unitsStore.overrides,
          // L'adattamento a «Utile»/«Troppo frequente» resta su questo dispositivo: non e' un cambio da sincronizzare.
          graph.notificationSettingsStore.settings.map { it.copy(tooFrequentBias = 0) }.distinctUntilChanged(),
          graph.homeLayoutStore.order,
          graph.appearanceSettingsStore.settings,
          graph.samplingSettingsStore.settings,
          graph.fusionSettingsStore.onlyProviderId,
          graph.aiAssistant.preferences.preferences,
        ),
      )
    }
    // La config remota (fase 18): si rinfresca solo se la copia in cache ha piu' di sei ore,
    // mai davanti al primo fotogramma; un download fallito lascia l'ultima risposta valida.
    graph.applicationScope.launch { runCatching { graph.remoteConfig.refreshIfStale() } }
    graph.applicationScope.launch { runCatching { markKnownTutorialsSeen() } }
  }

  private fun widgetConfigSignature(config: android.content.res.Configuration): String =
    "${config.locales.toLanguageTags()}|${config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK}|${config.fontScale}"

  /**
   * Gestore unificato degli eventi `engine-notify` (Ondata 2b):
   * - `Posticipa` (`SNOOZE_30M`): silenzia le notifiche ordinarie per 30 minuti sotto `wipeGuard`;
   * - `Segna visto` (`MARK_SEEN`): rimuove la notifica dalla tendina;
   * - `Utile` / `Troppo frequente`: aggiorna `tooFrequentBias` (feedback loop) sotto `wipeGuard`;
   * - `Segui la pioggia` (`FOLLOW_RAIN`): avvia esplicitamente il Live Update Android 16;
   * - `Unfollowed` / `LiveDismissed`: ferma subito la sessione «Segui la pioggia».
   */
  private fun handleNotificationEvent(event: FluidNotifyEvent) {
    if (!::graph.isInitialized) return
    when (event) {
      is FluidNotifyEvent.Unfollowed -> graph.rainFollowController.onUnfollowedOrDismissed(event.liveId)
      is FluidNotifyEvent.LiveDismissed -> graph.rainFollowController.onUnfollowedOrDismissed(event.liveId)
      is FluidNotifyEvent.Action -> {
        val messageId = event.messageId
        when (NotificationActionKeys.bare(event.key)) {
          NotificationActionKeys.OPEN_RADAR -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
            // Il radar guarda il posto scelto: quello dell'avviso, o «qui» se intanto e' stato tolto.
            NotificationActionKeys.placeIn(event.key)?.let { placeId ->
              graph.applicationScope.launch {
                val places = runCatching { graph.savedLocationsRepository.listAll() }.getOrNull() ?: return@launch
                WidgetPlaceTarget.resolve(placeId, places)?.let(graph.selectedPlaceStore::select)
              }
            }
            runCatching {
              val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("fluidweather://open/radar"),
                this,
                MainActivity::class.java,
              ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
              startActivity(intent)
            }
          }
          NotificationActionKeys.MARK_SEEN -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
          }
          NotificationActionKeys.SNOOZE_30M -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
            graph.applicationScope.launch(Dispatchers.IO) {
              val observed = graph.wipeGuard.snapshotGeneration()
              val snoozeUntil = System.currentTimeMillis() + NotificationLedger.SNOOZE_MILLIS
              runCatching {
                graph.wipeGuard.writeIfUnchanged(observed) {
                  graph.notificationLedgerStore.update { it.copy(snoozedUntilMillis = snoozeUntil) }
                }
              }
            }
          }
          NotificationActionKeys.FEEDBACK_USEFUL -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
            graph.applicationScope.launch(Dispatchers.IO) {
              val observed = graph.wipeGuard.snapshotGeneration()
              runCatching {
                graph.wipeGuard.writeIfUnchanged(observed) {
                  graph.notificationSettingsStore.adjustTooFrequentBias(-1)
                }
              }
            }
          }
          NotificationActionKeys.FEEDBACK_TOO_FREQUENT -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
            graph.applicationScope.launch(Dispatchers.IO) {
              val observed = graph.wipeGuard.snapshotGeneration()
              runCatching {
                graph.wipeGuard.writeIfUnchanged(observed) {
                  graph.notificationSettingsStore.adjustTooFrequentBias(+1)
                }
              }
            }
          }
          NotificationActionKeys.FOLLOW_RAIN -> {
            runCatching { FluidNotify.get(this).cancel(messageId) }
            graph.applicationScope.launch {
              // Si parte da quello che l'avviso ha appena detto (l'inizio previsto nel registro), non da
              // un numero inventato; il giro successivo del ciclo aggiorna tappe e minuti.
              val ledger = runCatching { graph.notificationLedgerStore.current() }.getOrNull()
              graph.rainFollowController.start(rainFollowStartSnapshot(ledger, System.currentTimeMillis()))
            }
          }
        }
      }
      else -> Unit
    }
  }

  /**
   * La prima tappa di «Segui la pioggia»: in arrivo se l'inizio previsto e' ancora davanti, altrimenti prevista o possibile
   * adesso, come diceva l'avviso. Che piova davvero lo dice poi il ciclo, se qualcuno la vede.
   */
  internal fun rainFollowStartSnapshot(ledger: NotificationLedger?, nowMillis: Long): RainFollowSnapshot {
    // L'ora che si legge in tendina, che puo' essersi spostata da quando ha suonato.
    val minutes = (ledger?.rainOnset?.atMillis ?: ledger?.rainEpisodeEtaMillis)?.let { ((it - nowMillis) / 60_000L).toInt() }?.takeIf { it > 0 }
    return if (minutes != null) {
      RainFollowSnapshot(
        stage = RainFollowStage.APPROACHING,
        etaMinutes = minutes.coerceAtMost(180),
        progress = (1f - (minutes / 120f).coerceIn(0f, 1f)) * 0.35f,
      )
    } else {
      val stage = if (ledger?.rainOnset?.word == OnsetWord.POSSIBLE) RainFollowStage.POSSIBLE else RainFollowStage.EXPECTED
      RainFollowSnapshot(stage = stage, etaMinutes = null, progress = 0.35f)
    }
  }

  /**
   * Chi aggiorna non si rivede spiegare l'app che usa da mesi (fase 21): al primo avvio dopo un
   * aggiornamento, se l'onboarding e' gia' fatto, si segnano visti i suggerimenti delle funzioni
   * che c'erano gia', e restano solo quelli delle novita'. A un'installazione nuova non si tocca
   * niente: li vedra' tutti, uno per volta, mentre incontra le funzioni.
   */
  private suspend fun markKnownTutorialsSeen() {
    val store = graph.tutorialStore
    if (store.currentBaseline() != null) return
    if (graph.onboardingStore.done.first()) {
      // Non `VERSION_CODE`: chi arriva da una versione senza suggerimenti non ha una baseline, e
      // col versionCode di oggi si segnerebbero visti anche quelli usciti nel frattempo. Il
      // confine giusto e' fisso: tutto quello che c'era prima che i suggerimenti esistessero.
      store.markSeen(TutorialCatalog.introducedBefore(TutorialCatalog.WITH_ASSISTANT).map { it.id })
    }
    store.setBaselineVersionCode(BuildConfig.VERSION_CODE)
  }
}

/**
 * Ciclo di avvio a freddo (anche headless/background senza `MainActivity`):
 * riprova `recover()` sia immediatamente a ogni variazione di backup/sync/account sia dopo un
 * backoff esponenziale limitato ([initialRetryDelayMs] -> [maxRetryDelayMs]) se Pampa Store IPC
 * ha fallito temporaneamente al primo tentativo.
 */
internal suspend fun awaitStartupStorageRecovery(
  recover: suspend () -> Boolean,
  backupReady: StateFlow<Boolean>,
  syncGate: StateFlow<SyncStorageGateState>,
  accountState: StateFlow<AccountState>,
  initialRetryDelayMs: Long = 1_000L,
  maxRetryDelayMs: Long = 30_000L,
) {
  var retryDelayMs = initialRetryDelayMs
  while (!recover()) {
    val prevBackup = backupReady.value
    val prevSync = syncGate.value
    val prevAcc = accountState.value
    withTimeoutOrNull(retryDelayMs) {
      combine(backupReady, syncGate, accountState) { backupOk, gate, acc ->
        val liveId = (acc as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
        val switchPending = liveId != null && gate.boundAccountId != null && gate.boundAccountId != liveId
        val readyNow = backupOk && gate.ready && gate.accountConfirmed && !switchPending
        val changed = backupOk != prevBackup || gate != prevSync || acc != prevAcc
        readyNow || changed
      }.first { it }
    }
    retryDelayMs = (retryDelayMs * 2L).coerceAtMost(maxRetryDelayMs)
  }
}

/**
 * Unisce gli item ricevuti da `PampaPeople.onReceived` solo se nessun wipe e' intervenuto prima
 * o durante la sincronizzazione con [wipeGuard]: se la generazione cambia tra l'arrivo della
 * callback e `snapshotGeneration()`, gli item pre-wipe vengono scartati fail-closed.
 */
internal suspend fun mergeReceivedForecastsIfUnchanged(
  wipeGuard: DataWipeGuard,
  accountIdProvider: () -> String?,
  store: PampaSharedForecastsStore,
  items: List<dev.antigravity.fluidengine.account.SharedItem>,
) {
  if (items.isEmpty()) return
  val genBefore = wipeGuard.generation()
  val gen = wipeGuard.snapshotGeneration()
  if (gen != genBefore) return
  val liveAccountId = accountIdProvider()?.takeIf { it.isNotBlank() } ?: return
  if (wipeGuard.generation() != gen) return
  store.mergeIncoming(liveAccountId, gen, items)
}
