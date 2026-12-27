package dev.pampa.fluidweather

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.feedback.FluidFeedbackConfig
import dev.antigravity.fluidengine.feedback.FluidFeedbackGitHub
import dev.antigravity.fluidengine.feedback.FluidFeedbackHost
import dev.antigravity.fluidengine.feedback.FluidFeedbackState
import dev.antigravity.fluidengine.feedback.rememberFluidFeedbackState
import dev.antigravity.fluidengine.foundation.EngineConfig
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationDelivery
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidFirstFrame
import dev.antigravity.fluidengine.ui.fluid.fluidGlassModalObscured
import dev.antigravity.fluidengine.ui.fluid.rememberFluidChromeController
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSelectHostState
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationUrgency
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppRequest
import dev.pampa.fluidweather.core.ui.LocalScreenBackdropSink
import dev.pampa.fluidweather.core.ui.LocalTutorialController
import dev.pampa.fluidweather.core.ui.TutorialSurface
import dev.pampa.fluidweather.feature.settings.AppUpdatePrompt
import dev.pampa.fluidweather.feedback.FeedbackStorageBarrier
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.theme.FluidWeatherTheme
import dev.pampa.fluidweather.wear.PhoneWatch
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Da Android 12 l'icona di sistema resta fino al primo disegno. Prima ci sarebbe solo uno sfondo. */
internal fun View.keepSystemSplash(startedAt: Long, contentReady: () -> Boolean) {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
  viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
    override fun onPreDraw(): Boolean {
      if (!contentReady() && SystemClock.elapsedRealtime() - startedAt < 2_000L) return false
      viewTreeObserver.removeOnPreDrawListener(this)
      return true
    }
  })
}

class MainActivity : ComponentActivity() {

  private val graph: AppGraph get() = (application as FluidWeatherApp).graph

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    FluidNotify.get(this).handleIntent(intent)
    requestOf(intent)?.let { openRequest.value = it }
  }

  /**
   * Cosa chiede questo intent, letto col vocabolario condiviso ([AppDeepLink]).
   *
   * Prima qui c'era una mappa a mano di due sole parole, e il widget di sistema era l'unico a
   * parlarla: ogni "apri" dell'assistente federato — che scriveva gli id italiani di `OpenTarget`
   * — finiva sulla home nuda senza che nessuno se ne accorgesse.
   */
  private fun requestOf(intent: Intent?): AppRequest? =
    AppDeepLink.parse(intent?.data)?.let { AppRequest(it, ++requestSerial) }

  /**
   * La destinazione chiesta dall'ultimo intent.
   *
   * E' uno stato e non una lettura secca di `intent` perche' un tocco sul widget mentre l'app e'
   * gia' viva arriva a [onNewIntent], non a [onCreate]: leggendo solo qui, il secondo tocco non
   * farebbe niente e sembrerebbe un widget rotto.
   *
   * E si **azzera quando e' stata servita**: finche' restava scritta, bastava andare sul Radar e
   * tornare indietro perche' la home la rileggesse e riaprisse da sola il pannello di mezz'ora
   * prima. Un baco che il vecchio launchMode teneva nascosto, perche' `onNewIntent` non veniva
   * mai chiamato e la destinazione la scriveva solo `onCreate`.
   */
  private val openRequest = mutableStateOf<AppRequest?>(null)

  /** Il numero di serie delle richieste: vedi [AppRequest]. */
  private var requestSerial = 0L

  private val activeFeedbackState = AtomicReference<FluidFeedbackState?>(null)
  private val pendingFeedbackDispose = AtomicReference<CompletableDeferred<Unit>?>(null)
  private val remoteWipeUiTrigger = mutableLongStateOf(0L)
  private var unregisterWipeHook: (() -> Unit)? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    val startedAt = SystemClock.elapsedRealtime()
    super.onCreate(savedInstanceState)
    remoteWipeUiTrigger.longValue = graph.remoteWipeEpoch.value
    unregisterWipeHook = graph.registerRemoteWipeUiHook {
      // FW-03 (R36): azzera lo stato feedback e attende la cancellazione cooperativa + cleanup di
      // eventuali export/salvataggi in volo prima che il wipe prosegua.
      val feedback = activeFeedbackState.get()
      if (feedback != null) {
        withTimeoutOrNull(2_000L) {
          try {
            feedback.resetAndAwaitExports()
          } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
          } catch (_: Exception) {
            // Best-effort: `resetOnWipe()` e `FeedbackStorageBarrier.sealStrict()` proteggono comunque il wipe.
          }
        }
      }
      val disposeSignal = CompletableDeferred<Unit>()
      withContext(Dispatchers.Main.immediate) {
        activeFeedbackState.get()?.resetOnWipe()
        when {
          isDestroyed -> disposeSignal.complete(Unit)
          lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) -> {
            pendingFeedbackDispose.set(disposeSignal)
            remoteWipeUiTrigger.longValue = graph.remoteWipeEpoch.value
          }
          else -> {
            // In STOPPED il segnale si completa in onDestroy() DOPO che finish() ha davvero
            // smontato il Recomposer e cancellato lo scope di FluidFeedbackHost, mai prima.
            pendingFeedbackDispose.set(disposeSignal)
            if (!isFinishing) {
              finish()
            }
          }
        }
      }
      if (Looper.myLooper() != Looper.getMainLooper()) {
        withTimeoutOrNull(2_000L) { disposeSignal.await() }
      }
    }
    enableEdgeToEdge()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
      // `enableEdgeToEdge()` lo riaccende a ogni cambio di configurazione (F6B.12 / GalleryActivity).
      addOnConfigurationChangedListener {
        window.decorView.post { window.isNavigationBarContrastEnforced = false }
      }
    }
    fluidFirstFrame()
    var contentReady = false
    // Dopo una rotazione l'icona non c'e' piu': aspettare terrebbe ferma la pagina di prima.
    if (lastNonConfigurationInstance == null) window.decorView.keepSystemSplash(startedAt) { contentReady }
    if (AppDeepLink.shouldConsumeLaunchIntent(savedInstanceState == null, intent?.flags ?: 0)) {
      FluidNotify.get(this).handleIntent(intent)
      openRequest.value = requestOf(intent)
    }
    val graph = graph
    setContent {
      val accent by graph.weatherAccent.collectAsState()
      val initialSettings = remember(graph) { graph.engineSettingsStore.lastKnown() }
      val engineSettings by graph.engineSettingsStore.settings.collectAsState(initial = initialSettings)
      val appearance by graph.appearanceSettingsStore.settings.collectAsState(initial = AppearanceSettings())
      val onboardingDone by graph.onboardingStore.done.collectAsState(initial = null)
      val startupReady by graph.backupService.startupRecoveryReady.collectAsState()
      val syncGate by graph.syncService.storageGateState.collectAsState()
      val accountState by PampaAccount.state(applicationContext).collectAsState()
      val pendingSwitchAccountId = (accountState as? AccountState.SignedIn)
        ?.profile?.id
        ?.takeIf { it.isNotBlank() && syncGate.boundAccountId != null && syncGate.boundAccountId != it }
      val allStorageReady = startupReady && syncGate.ready && syncGate.accountConfirmed && pendingSwitchAccountId == null
      val lifecycleOwner = LocalLifecycleOwner.current
      LaunchedEffect(graph, lifecycleOwner, allStorageReady, pendingSwitchAccountId) {
        if (!allStorageReady) {
          lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val wakeups = Channel<Unit>(Channel.CONFLATED)
            // Osserva SOLO callback `PampaAccount.onWiped` esterni a `recoverOnStartup()` (mai
            // `remoteWipeEpoch` ne' re-entry durante recovery, che azzererebbero il backoff).
            val watchWipe = launch(start = CoroutineStart.UNDISPATCHED) {
              graph.externalRemoteWipeCompleted.drop(1).collect { wakeups.trySend(Unit) }
            }
            val watchAccount = launch(start = CoroutineStart.UNDISPATCHED) {
              PampaAccount.state(applicationContext).drop(1).collect { wakeups.trySend(Unit) }
            }
            try {
              var retryDelayMs = 500L
              while (true) {
                val backupOk = graph.backupService.startupRecoveryReady.value || graph.backupService.recoverOnStartup()
                val syncOk = if (backupOk) {
                  graph.syncService.storageGateState.value.ready || graph.syncService.recoverPendingSyncStorage()
                } else {
                  false
                }
                val confirmedOk = if (backupOk && syncOk) {
                  graph.syncService.storageGateState.value.accountConfirmed ||
                    graph.syncService.confirmStartupAccountIfBound()
                } else {
                  false
                }
                val liveAcc = (PampaAccount.state(applicationContext).value as? AccountState.SignedIn)
                  ?.profile?.id
                  ?.takeIf { it.isNotBlank() }
                val boundAcc = graph.syncService.storageGateState.value.boundAccountId
                val switchNeeded = liveAcc != null && boundAcc != null && boundAcc != liveAcc
                if (backupOk && syncOk && confirmedOk && !switchNeeded) break
                if (backupOk && syncOk && switchNeeded) {
                  // Svuotamento solo locale (IPC Store + Room/DataStore, ZERO rete relay).
                  graph.syncService.completeAccountSwitchLocallyIfNeeded(liveAcc)
                  val afterGate = graph.syncService.storageGateState.value
                  if (afterGate.ready && afterGate.accountConfirmed &&
                    (afterGate.boundAccountId == null || afterGate.boundAccountId == liveAcc)
                  ) {
                    break
                  }
                }
                withTimeoutOrNull(retryDelayMs) { wakeups.receive() }
                retryDelayMs = (retryDelayMs * 2L).coerceAtMost(5_000L)
              }
            } finally {
              watchWipe.cancel()
              watchAccount.cancel()
            }
          }
        }
      }
      val remote by graph.remoteConfig.config.collectAsState(initial = EngineConfig.Fallback)
      val settings: EngineSettings? = engineSettings
      val done: Boolean? = onboardingDone
      val gate = remember(remote) { ReleaseGate.of(remote) }
      // 2.2.1 · Se dopo qualche secondo non si e' ancora aperta, l'app dice che cosa aspetta: prima restava vuota.
      val held by produceState<StartupHeld?>(null, allStorageReady) {
        value = null
        if (allStorageReady) return@produceState
        delay(STARTUP_HELD_NOTICE_MILLIS)
        value = withContext(Dispatchers.IO) {
          if (graph.syncService.remoteExitPendingAtStartup || graph.backupService.isFinishingRemoteExit()) StartupHeld.RemoteExit
          else StartupHeld.Storage
        }
      }
      val why = held
      if (settings != null && !allStorageReady && why != null) {
        FluidWeatherTheme(settings = settings, brand = accent, glassMotionLight = appearance.glassMotionLight) {
          val context = LocalContext.current
          StartupHeldScreen(why, onOpenStore = remember(why) { pampaStoreOpener(context) })
        }
      } else if (settings == null || done == null || !allStorageReady) {
        // Scaduto il tempo resta il fondo di fluidFirstFrame(), senza aprire dati ancora da confermare.
        Box(Modifier.fillMaxSize())
        return@setContent
      } else if (gate != null) {
        // Il manifest ha detto di fermarsi (fase 18): niente home, solo la frase e l'aggiornamento.
        FluidWeatherTheme(
          settings = settings,
          brand = accent,
          glassMotionLight = appearance.glassMotionLight,
        ) {
          ReleaseGateScreen(gate = gate, updates = graph.updateDependencies())
        }
      } else {
        FluidWeatherTheme(
          settings = settings,
          brand = accent,
          glassMotionLight = appearance.glassMotionLight,
        ) {
          ContinuousSamplingEffect(graph)
          graph.watch?.let { WatchHomeEffect(done, it) }
          // Host 4.0 alla radice: ogni `FluidScreen` delle impostazioni registra il proprio
          // fondale in `chromeController`, cosi' fogli (`FluidGlassSheet`), conferme
          // (`FluidConfirmationDialog`), menu `toolbar { }` e `FluidSelect` rifrangono dal vivo.
          // La Home continua a fornire il proprio host scuro sopra `WeatherScene`.
          val chromeController = rememberFluidChromeController()
          val screenBackdrops = remember { LinkedHashMap<Any, GlassBackdropState>() }
          val fallbackScreenBackdrop = remember { mutableStateOf<GlassBackdropState?>(null) }
          val publishScreenBackdrop: (Any, GlassBackdropState?) -> Unit = remember {
            { key, backdrop ->
              if (backdrop != null) {
                screenBackdrops.remove(key)
                screenBackdrops[key] = backdrop
              } else {
                screenBackdrops.remove(key)
              }
              fallbackScreenBackdrop.value = screenBackdrops.values.lastOrNull()
            }
          }
          val rootBackdrop = chromeController.activeBackdrop.value ?: fallbackScreenBackdrop.value
          val rootModalHost = rememberFluidGlassModalHostState()
          val selectHost = rememberFluidSelectHostState()
          // Con l'app in primo piano un'allerta e' un banner di vetro in cima, non una notifica
          // di sistema (decisione 2026-09-02): l'host sta alla radice, sopra la navigazione.
          val notificationHost = rememberFluidNotificationHostState()
          InAppAlertsEffect(graph, notificationHost)
          CrashNoticeEffect(graph, notificationHost)
          DamagedKeysNoticeEffect(graph, notificationHost)
          CompositionLocalProvider(
            LocalFluidChromeController provides chromeController,
            LocalScreenBackdropSink provides publishScreenBackdrop,
            LocalFluidGlassModalHostState provides rootModalHost,
            LocalFluidNotificationHostState provides notificationHost,
            LocalTutorialController provides graph.tutorialController,
          ) {
            val remoteWipeEpoch by graph.remoteWipeEpoch.collectAsState()
            val effectiveWipeEpoch = maxOf(remoteWipeEpoch, remoteWipeUiTrigger.longValue)
            var savedWipeEpoch by rememberSaveable { mutableLongStateOf(effectiveWipeEpoch) }
            // Su wipe da remoto (in primo piano, al ritorno da background o al ripristino da Bundle),
            // `activeWipeEpoch` cambia subito nel frame corrente: smonta il vecchio `key(...)`,
            // cancella eventuali export ZIP in corso in `FluidFeedbackHost`, azzera `shareItem` e
            // scarta la bozza eventualmente presente nel Bundle della vecchia epoca.
            val activeWipeEpoch = maxOf(savedWipeEpoch, effectiveWipeEpoch)
            if (savedWipeEpoch != activeWipeEpoch) {
              SideEffect { savedWipeEpoch = activeWipeEpoch }
            }
            key(activeWipeEpoch) {
              val feedbackState = rememberFluidFeedbackState(
                config = remember {
                  FluidFeedbackConfig(
                    appName = "FluidWeather",
                    github = FluidFeedbackGitHub(owner = "Casual76", repo = "FluidWeather"),
                  )
                },
              )
              DisposableEffect(feedbackState) {
                activeFeedbackState.set(feedbackState)
                onDispose {
                  activeFeedbackState.compareAndSet(feedbackState, null)
                  pendingFeedbackDispose.getAndSet(null)?.complete(Unit)
                }
              }
              LaunchedEffect(feedbackState, feedbackState.isOpen) {
                if (feedbackState.isOpen) {
                  val observed = graph.wipeGuard.snapshotGeneration()
                  withContext(Dispatchers.IO) {
                    graph.wipeGuard.writeIfUnchanged(observed) {
                      FeedbackStorageBarrier.unsealIfNeeded(applicationContext)
                    }
                  }
                }
              }
              FluidFeedbackHost(state = feedbackState) {
                Box(Modifier.fillMaxSize()) {
                  // 1. Navigazione, selettori `FluidSelect` e tutorial: oscurati a TalkBack quando un
                  // modale radice (`FluidConfirmationDialog`, `FluidTimePickerSheet`, `AppUpdatePrompt`)
                  // blocca la pagina, e posizionati sotto modali/banner cosi' una tendina non puo' mai
                  // coprire avvisi di aggiornamento o allerte meteo.
                  Box(Modifier.fillMaxSize().fluidGlassModalObscured()) {
                    TutorialSurface(backdrop = rootBackdrop) {
                      FluidSelectHost(state = selectHost, modifier = Modifier.fillMaxSize()) {
                        FluidWeatherNavHost(
                          graph = graph,
                          startAtOnboarding = !done,
                          request = openRequest.value,
                          onRequestConsumed = { openRequest.value = null },
                        )
                      }
                    }
                  }
                  // 2. Host dei modali di vetro radice sopra pagina e selettori.
                  FluidGlassModalHost(
                    state = rootModalHost,
                    backdrop = rootBackdrop,
                  )
                  // 3. Banner di notifica in-app sempre in cima, con vetro vivo anche sopra Home e Radar.
                  FluidNotificationHost(
                    state = notificationHost,
                    backdrop = rootBackdrop,
                    modifier = Modifier.align(Alignment.TopCenter),
                  )
                  // Il controllo degli aggiornamenti all'apertura: una versione nuova sul canale
                  // scelto si fa avanti da sola, invece di aspettare che qualcuno la vada a cercare.
                  // Non all'onboarding: chi installa adesso ha gia' l'ultima.
                  val updates = remember(graph) { graph.updateDependencies() }
                  AppUpdatePrompt(deps = updates, enabled = done)
                }
              }
            }
          }
        }
      }
      // Basta la prima pagina composta, anche un avviso o la presentazione. Il meteo puo' arrivare dopo.
      SideEffect { contentReady = true }
    }
  }

  // Il ciclo in background legge questo per scegliere il mezzo: banner o tendina.
  override fun onStart() {
    super.onStart()
    graph.appVisibility.set(true)
    // Ogni volta che l'app torna davanti: prima risolve eventuali WAL provvisori, wipe interrotti
    // o cambi account sync pendenti, poi verifica campionamento e giudice pioggia cosi' nessuno legge mai dati non confermati.
    graph.applicationScope.launch {
      if (!graph.recoverStorageOnStartup()) return@launch
      runCatching { graph.samplingHealth.check(foreground = true) }
      runCatching { graph.rainTruthMaintenance.runIfDue() }
      // Senza barometro il ciclo in background non parte: gli archivi si puliscono almeno da qui.
      runCatching { graph.backgroundCycle.pruneArchivesIfDue() }
    }
    // Rilegge stato account, aspetto condiviso e famiglia d'icone dallo Store al ritorno in primo piano.
    graph.applicationScope.launch {
      try {
        PampaAccount.refresh(applicationContext)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Stato locale/cache resta valido fino al prossimo refresh o broadcast.
      }
    }
  }

  override fun onStop() {
    graph.appVisibility.set(false)
    super.onStop()
  }

  override fun onDestroy() {
    unregisterWipeHook?.invoke()
    unregisterWipeHook = null
    activeFeedbackState.set(null)
    pendingFeedbackDispose.getAndSet(null)?.complete(Unit)
    super.onDestroy()
  }
}

@Composable
internal fun WatchHomeEffect(onboardingDone: Boolean, watch: PhoneWatch) {
  if (!onboardingDone) return
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, watch) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      watch.foreground()
    }
  }
}

/**
 * Il toggle "continuo mentre l'app e' aperta", legato allo stato STARTED: in background il
 * monitor si sospende da solo, riaperta l'app riparte. Il monitor decide poi se fare qualcosa
 * guardando l'impostazione.
 */
@Composable
private fun ContinuousSamplingEffect(graph: AppGraph) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      graph.continuousMonitor.run()
    }
  }
}

/**
 * Se l'ultimo avvio si e' chiuso da solo, l'app lo dice una volta e indica dove guardare. Senza,
 * chi la sta provando puo' solo dire "e' crashata", che non basta a nessuno per capire.
 */
@Composable
private fun CrashNoticeEffect(graph: AppGraph, host: FluidNotificationHostState) {
  val crashes by graph.crashLog.records.collectAsState()
  val title = stringResource(R.string.crash_banner_title)
  val text = stringResource(R.string.crash_banner_text)
  LaunchedEffect(crashes.firstOrNull()?.atMillis) {
    val latest = crashes.firstOrNull() ?: return@LaunchedEffect
    // Due guardie, ognuna per la sua ragione: il flag in memoria perche' l'avviso e' una cosa
    // dell'apertura (un errore catturato mentre l'app e' aperta ha gia' il suo messaggio sullo
    // schermo), il segno su file perche' una caduta si annuncia UNA volta e non a ogni riapertura.
    if (graph.crashLog.unannounced()?.atMillis != latest.atMillis) return@LaunchedEffect
    if (!graph.crashNoticeShown.compareAndSet(false, true)) return@LaunchedEffect
    graph.crashLog.markAnnounced(latest.atMillis)
    host.show(
      FluidNotification(
        id = "crash-${latest.atMillis}",
        title = title,
        message = text,
        tone = FluidNotificationTone.Warning,
        durationMillis = 7_000L,
      ),
    )
  }
}

/** 2.2.1 · Il file delle chiavi era rovinato e adesso e' da parte: chi le aveva inserite lo deve sapere. */
@Composable
internal fun DamagedKeysNoticeEffect(graph: AppGraph, host: FluidNotificationHostState) {
  val title = stringResource(R.string.prov_keys_lost_title)
  val text = stringResource(R.string.prov_keys_lost_banner)
  LaunchedEffect(graph, host) {
    graph.providerKeysStore.damaged.first { it }
    if (!graph.keysNoticeShown.compareAndSet(false, true)) return@LaunchedEffect
    host.show(
      FluidNotification(
        id = DAMAGED_KEYS_NOTICE,
        title = title,
        message = text,
        tone = FluidNotificationTone.Warning,
        durationMillis = 9_000L,
      ),
    )
  }
}

/** «Servizi e chiavi» lo dice gia' in cima: li' l'avviso non deve comparire sopra, e se c'e' se ne va. */
@Composable
internal fun DamagedKeysOnPageEffect(graph: AppGraph) {
  val host = LocalFluidNotificationHostState.current
  LaunchedEffect(graph, host) {
    graph.providerKeysStore.damaged.first { it }
    graph.keysNoticeShown.set(true)
    host?.cancel(DAMAGED_KEYS_NOTICE)
  }
}

private const val DAMAGED_KEYS_NOTICE = "provider-keys-damaged"

/** Le notifiche decise dal ciclo mentre l'app e' aperta, come banner dell'engine. */
@Composable
private fun InAppAlertsEffect(graph: AppGraph, host: FluidNotificationHostState) {
  // Il banner e' l'unico a vibrare: con l'app davanti la notifica di sistema non parte, quindi
  // questo e' il solo momento in cui l'allerta si sente sotto le dita (fase 20).
  val haptics = rememberFluidHaptics()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(graph, host, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      launch { runCatching { graph.retryBlockedSummary() } }
      graph.inAppAlerts.listen { alert ->
        val banner = FluidNotification(
          id = "${alert.channel.id}-${alert.id}-${System.currentTimeMillis()}",
          title = alert.title,
          message = alert.text,
          tone = when (alert.channel) {
            NotificationChannelKind.NOWCAST_ALERT, NotificationChannelKind.OFFICIAL_ALERTS ->
              FluidNotificationTone.Warning
            NotificationChannelKind.PRECIPITATION, NotificationChannelKind.DAILY_SUMMARY ->
              FluidNotificationTone.Info
          },
          durationMillis = 9_000L,
        )
        val shown = try {
          host.show(banner) == FluidNotificationDelivery.Presented
        } catch (cancelled: CancellationException) {
          host.cancel(banner.id)
          throw cancelled
        }
        if (shown) {
          when (alert.urgency) {
            NotificationUrgency.WATCH -> haptics.play(FluidHapticEvent.AlertWatch)
            NotificationUrgency.ALARM -> haptics.play(FluidHapticEvent.AlertAlarm)
            NotificationUrgency.CLEAR -> haptics.play(FluidHapticEvent.AlertClear)
            NotificationUrgency.INFO -> Unit
          }
        }
        shown
      }
    }
  }
}
