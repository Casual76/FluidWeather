package dev.pampa.fluidweather

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.notify.FluidNotify
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHost
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSelectHost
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
import dev.pampa.fluidweather.core.ui.LocalTutorialController
import dev.pampa.fluidweather.core.ui.TutorialSurface
import dev.pampa.fluidweather.feature.settings.AppUpdatePrompt
import dev.pampa.fluidweather.navigation.FluidWeatherNavHost
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.theme.FluidWeatherTheme
import androidx.compose.runtime.remember
import dev.antigravity.fluidengine.foundation.EngineConfig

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

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window.isNavigationBarContrastEnforced = false
      // `enableEdgeToEdge()` lo riaccende a ogni cambio di configurazione (F6B.12 / GalleryActivity).
      addOnConfigurationChangedListener {
        window.decorView.post { window.isNavigationBarContrastEnforced = false }
      }
    }
    fluidFirstFrame()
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
      val remote by graph.remoteConfig.config.collectAsState(initial = EngineConfig.Fallback)
      val settings: EngineSettings? = engineSettings
      val done: Boolean? = onboardingDone
      val gate = remember(remote) { ReleaseGate.of(remote) }
      if (settings == null || done == null) {
        // Il primo fotogramma lascia visibile il fondo gia' dipinto sulla finestra da
        // `fluidFirstFrame()`: niente rettangolo nero opaco che lampeggerebbe in tema chiaro.
        Box(Modifier.fillMaxSize())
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
          // Host 4.0 alla radice: ogni `FluidScreen` delle impostazioni registra il proprio
          // fondale in `chromeController`, cosi' fogli (`FluidGlassSheet`), conferme
          // (`FluidConfirmationDialog`), menu `toolbar { }` e `FluidSelect` rifrangono dal vivo.
          // La Home continua a fornire il proprio host scuro sopra `WeatherScene`.
          val chromeController = rememberFluidChromeController()
          val rootModalHost = rememberFluidGlassModalHostState()
          val selectHost = rememberFluidSelectHostState()
          // Con l'app in primo piano un'allerta e' un banner di vetro in cima, non una notifica
          // di sistema (decisione 2026-09-02): l'host sta alla radice, sopra la navigazione.
          val notificationHost = rememberFluidNotificationHostState()
          InAppAlertsEffect(graph, notificationHost)
          CrashNoticeEffect(graph, notificationHost)
          CompositionLocalProvider(
            LocalFluidChromeController provides chromeController,
            LocalFluidGlassModalHostState provides rootModalHost,
            LocalFluidNotificationHostState provides notificationHost,
            LocalTutorialController provides graph.tutorialController,
          ) {
            Box(Modifier.fillMaxSize()) {
              // 1. Navigazione, selettori `FluidSelect` e tutorial: oscurati a TalkBack quando un
              // modale radice (`FluidConfirmationDialog`, `FluidTimePickerSheet`, `AppUpdatePrompt`)
              // blocca la pagina, e posizionati sotto modali/banner cosi' una tendina non puo' mai
              // coprire avvisi di aggiornamento o allerte meteo.
              Box(Modifier.fillMaxSize().fluidGlassModalObscured()) {
                TutorialSurface(backdrop = chromeController.activeBackdrop.value) {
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
                backdrop = chromeController.activeBackdrop.value,
              )
              // 3. Banner di notifica in-app sempre in cima.
              FluidNotificationHost(
                state = notificationHost,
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

  // Il ciclo in background legge questo per scegliere il mezzo: banner o tendina.
  override fun onStart() {
    super.onStart()
    graph.appVisibility.set(true)
    // Ogni volta che l'app torna davanti: se il campionamento tace da ore (Samsung l'ha messa in
    // sospensione, il bucket l'ha rinviato), qui riparte da capo con una passata subito.
    graph.applicationScope.launch { graph.samplingHealth.check(foreground = true) }
    // Il giudice della pioggia e la climatologia del posto: al piu' una volta l'ora (il freno e' su
    // disco), cosi' anche chi apre l'app ogni tanto vede le sue righe giudicate.
    graph.applicationScope.launch { runCatching { graph.rainTruthMaintenance.runIfDue() } }
  }

  override fun onStop() {
    graph.appVisibility.set(false)
    super.onStop()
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

/** Le notifiche decise dal ciclo mentre l'app e' aperta, come banner dell'engine. */
@Composable
private fun InAppAlertsEffect(graph: AppGraph, host: FluidNotificationHostState) {
  // Il banner e' l'unico a vibrare: con l'app davanti la notifica di sistema non parte, quindi
  // questo e' il solo momento in cui l'allerta si sente sotto le dita (fase 20).
  val haptics = rememberFluidHaptics()
  LaunchedEffect(graph, host) {
    graph.inAppAlerts.events.collect { alert ->
      when (alert.urgency) {
        NotificationUrgency.WATCH -> haptics.play(FluidHapticEvent.AlertWatch)
        NotificationUrgency.ALARM -> haptics.play(FluidHapticEvent.AlertAlarm)
        NotificationUrgency.CLEAR -> haptics.play(FluidHapticEvent.AlertClear)
        NotificationUrgency.INFO -> Unit
      }
      host.show(
        FluidNotification(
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
        ),
      )
    }
  }
}
