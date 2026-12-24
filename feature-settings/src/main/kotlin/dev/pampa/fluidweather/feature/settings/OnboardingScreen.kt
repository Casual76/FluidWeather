package dev.pampa.fluidweather.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.offset
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassBackdropSource
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidPagerDots
import dev.antigravity.fluidengine.ui.fluid.FluidSwitch
import dev.antigravity.fluidengine.ui.theme.FluidTheme
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.feature.assistant.AiOnboardingPage
import dev.pampa.fluidweather.core.data.OnboardingStore
import dev.pampa.fluidweather.core.data.SamplingSettings
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.SamplingMode
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.sensor.ActivityRecognizer
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.SamplingScheduler
import dev.pampa.fluidweather.core.ui.AnimatedWeatherIcon
import dev.pampa.fluidweather.core.ui.GlassAction
import dev.pampa.fluidweather.core.ui.GlassActionRow
import dev.pampa.fluidweather.core.ui.SkyText
import dev.pampa.fluidweather.core.ui.glassActionRowHeight
import dev.pampa.fluidweather.core.ui.shrinksOutOfSight
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.LocalWeatherEngineSettings
import dev.pampa.fluidweather.core.ui.LocalWeatherGlassLevel
import dev.pampa.fluidweather.core.ui.ProvideWeatherIconClock
import dev.pampa.fluidweather.core.ui.PublishScreenBackdrop
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.core.ui.BackgroundAccessIntents
import dev.pampa.fluidweather.core.ui.alwaysLocationLabel
import dev.pampa.fluidweather.core.ui.alwaysLocationOffer
import dev.pampa.fluidweather.core.ui.rememberAlwaysLocationProposal
import dev.pampa.fluidweather.core.ui.rememberBackgroundAccess
import dev.pampa.fluidweather.core.ui.rememberLocationAccess
import dev.pampa.fluidweather.core.ui.deviceGlassTier
import dev.pampa.fluidweather.core.ui.toSceneQuality
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource

/** Tutto quello che il primo avvio tocca; lo costruisce :app dal suo grafo. */
class OnboardingDependencies(
  val appearanceStore: AppearanceSettingsStore,
  val samplingSettings: SamplingSettingsStore,
  val scheduler: SamplingScheduler,
  val activityRecognizer: ActivityRecognizer,
  val onboardingStore: OnboardingStore,
  val calibrationController: CalibrationController,
  /** La pagina dell'assistente (fase 19): chiavi, microfono, azioni. */
  val assistant: AiAssistant,
  /** Senza barometro non si chiede ne' l'attivita', ne' la cadenza, ne' la taratura. */
  val barometerAvailable: Boolean = true,
  /** Backup cifrato E2E su Account Pampa per proporre il ripristino al primo avvio. */
  val backup: BackupUiController? = null,
)

/**
 * Le pagine, in ordine. Un elenco e non un numero fisso: senza barometro (il tablet su cui si e'
 * visto, 2026-09-26) tre passi su otto parlavano di un sensore che non c'e'.
 */
private enum class OnboardingPage { WELCOME, LOCATION, NOTIFICATIONS, ACTIVITY, GLASS, SAMPLING, BACKGROUND, ASSISTANT, FINISH }

/** Chi la rivede non fa partire niente: l'ultima pagina, che annuncia la taratura, e' solo del primo avvio. */
private fun pagesFor(barometer: Boolean, review: Boolean): List<OnboardingPage> = OnboardingPage.entries.filter { page ->
  (barometer || page !in setOf(OnboardingPage.ACTIVITY, OnboardingPage.SAMPLING, OnboardingPage.BACKGROUND)) &&
    !(review && page == OnboardingPage.FINISH)
}

@Composable
private fun OnboardingPage.title(barometer: Boolean): String = stringResource(
  when (this) {
    OnboardingPage.WELCOME -> R.string.onb_welcome_title
    OnboardingPage.LOCATION -> R.string.onb_location_title
    OnboardingPage.NOTIFICATIONS -> R.string.onb_notifications_title
    OnboardingPage.ACTIVITY -> R.string.onb_activity_title
    OnboardingPage.GLASS -> R.string.onb_glass_title
    OnboardingPage.SAMPLING -> R.string.onb_sampling_title
    OnboardingPage.BACKGROUND -> R.string.bg_access_title
    OnboardingPage.ASSISTANT -> R.string.onb_ai_title
    OnboardingPage.FINISH -> if (barometer) R.string.onb_calibration_title else R.string.onb_ready_title
  },
)

private enum class LocationStep { ASK, PRECISE, ALWAYS, DONE }

/** Su un tablet le pagine restano della misura di un telefono, centrate: righe da 1100dp non si leggono. */
private val PageMaxWidth = 560.dp

/**
 * Il primo avvio (fase 15, poi 19): otto pagine sopra il cielo del momento — l'app si presenta con la
 * sua faccia (decisione 2026-09-02). Tre passi narrativi coi permessi (posizione, notifiche,
 * attivita'), la scelta del vetro e dell'accuratezza, e l'ultimo passo che fa partire la
 * taratura di dieci minuti IN BACKGROUND: nessuno resta inchiodato a una schermata.
 */
@Composable
fun OnboardingScreen(
  deps: OnboardingDependencies,
  onFinished: () -> Unit,
  /** «Rivedi introduzione» dalle Impostazioni: si guarda e si chiude, senza rifare la taratura. */
  review: Boolean = false,
) {
  val context = LocalContext.current
  val phase = remember { phaseFromClock() }
  val baseSettings = LocalWeatherEngineSettings.current
  FluidTheme(
    settings = remember(baseSettings) {
      baseSettings.copy(
        themeMode = ThemeMode.DARK,
        accentMode = AccentMode.BRAND,
        dynamicColorEnabled = false,
        textScale = 1f,
      )
    },
    brand = WeatherAccent.presetFor(null, phase),
    systemBars = false,
  ) {
    val skyBackdrop = rememberGlassBackdrop()
    val glassTier = remember { deviceGlassTier(context) }
    PublishScreenBackdrop(key = "onboarding", backdrop = skyBackdrop.takeIf { glassTier != GlassLevel.OFF }, active = true)
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0E))) {
      WeatherScene(
        state = SkyState(phase, WeatherKind.PARTLY_CLOUDY, 35.0),
        quality = remember(glassTier) { glassTier.toSceneQuality() },
        liveSky = true,
        zone = ZoneId.systemDefault(),
        // Qui si scrive in bianco da cima a fondo.
        text = remember { SkyText() },
        modifier = Modifier
          .fillMaxSize()
          .glassBackdropSource(skyBackdrop),
      )
      ProvideWeatherIconClock {
        CompositionLocalProvider(
          LocalContentColor provides MaterialTheme.colorScheme.onSurface,
          LocalFluidCanvasBackdrop provides skyBackdrop.takeIf { glassTier != GlassLevel.OFF },
          LocalGlassBackdrop provides skyBackdrop.takeIf { glassTier != GlassLevel.OFF },
          LocalWeatherGlassLevel provides glassTier,
          LocalFluidSurfaceSide provides true,
        ) {
          OnboardingPages(deps, review, onFinished)
        }
      }
    }
  }
}

@Composable
private fun OnboardingPages(deps: OnboardingDependencies, review: Boolean, onFinished: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val pages = remember(deps.barometerAvailable, review) { pagesFor(deps.barometerAvailable, review) }
  val pagerState = rememberPagerState(pageCount = { pages.size })
  val appearance by deps.appearanceStore.settings.collectAsState(initial = AppearanceSettings())
  val sampling by deps.samplingSettings.settings.collectAsState(initial = SamplingSettings())
  var permissionEpoch by remember { mutableIntStateOf(0) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    permissionEpoch++
  }
  fun granted(permission: String): Boolean =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
  // La pagina della posizione fa una domanda alla volta: la posizione, quella precisa a chi ha dato
  // l'approssimativa, «Consenti sempre». Le ultime due sono facoltative e chi dice di no va avanti.
  var approximateIsFine by rememberSaveable { mutableStateOf(false) }
  val location = rememberLocationAccess()
  val locationStep = when {
    !location.access.granted -> LocationStep.ASK
    // La posizione precisa serve alla quota, cioe' al barometro.
    !location.access.precise && !approximateIsFine && deps.barometerAvailable -> LocationStep.PRECISE
    !location.access.always -> LocationStep.ALWAYS
    else -> LocationStep.DONE
  }
  val alwaysProposal = rememberAlwaysLocationProposal(location)
  val notificationsGranted = remember(permissionEpoch) {
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS)
  }
  val activityGranted = remember(permissionEpoch) { granted(Manifest.permission.ACTIVITY_RECOGNITION) }
  val access = rememberBackgroundAccess()
  val lifecycleOwner = LocalLifecycleOwner.current
  val accountOpen = LocalPampaAccountOpen.current
  val accountStateFlow = remember(context) { PampaAccount.state(context) }
  val accountState by accountStateFlow.collectAsState()
  val currentAccountKey = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  var backupReloadEpoch by remember { mutableIntStateOf(0) }
  var availableBackup by remember { mutableStateOf<BackupRestoreRequest?>(null) }
  var pendingRestore by remember { mutableStateOf<BackupRestoreRequest?>(null) }
  var restoringAccountKey by remember { mutableStateOf<String?>(null) }
  // Messaggio e stato di ripristino completato sono legati all'accountKey: cambiare da A a B non
  // lascia il messaggio di A e non nasconde il pulsante di ripristino per B.
  var restoreMessage by remember { mutableStateOf<Pair<String?, String>?>(null) }
  var restoredAccountKey by remember { mutableStateOf<String?>(null) }
  val restoringBackup = restoringAccountKey != null && restoringAccountKey == currentAccountKey
  val visibleRestoreMessage = restoreMessage?.takeIf { it.first == currentAccountKey }?.second

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        backupReloadEpoch++
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  LaunchedEffect(accountState) {
    restoringAccountKey = null
    pendingRestore = null
    restoreMessage = null
  }

  LaunchedEffect(deps.backup, accountState, backupReloadEpoch) {
    val controller = deps.backup ?: return@LaunchedEffect
    val status = try {
      controller.loadStatus()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      BackupUiStatus.Unavailable
    }
    val nextCandidate = (status as? BackupUiStatus.Available)
      ?.let { avail -> avail.latest?.let { BackupRestoreRequest(avail.accountId, it) } }
    availableBackup = nextCandidate
    if (nextCandidate == null || pendingRestore?.accountId != nextCandidate.accountId) {
      pendingRestore = null
    }
  }

  fun next() {
    scope.launch { pagerState.animateScrollToPage((pagerState.currentPage + 1).coerceAtMost(pages.size - 1)) }
  }

  // Le azioni stanno ferme in fondo, fuori dalle pagine che scorrono (scelta di Alessio, 2026-12-17): il tasto principale
  // e' un vetro solo per tutto il primo avvio e cambia scritta, «Più tardi» e «Ripristina» nascono da lui e ci rientrano.
  val nextLabel = stringResource(R.string.common_next)
  val candidate = availableBackup?.takeIf {
    accountOpen && it.accountId == currentAccountKey && deps.backup != null && restoredAccountKey != it.accountId
  }
  fun finish() {
    scope.launch {
      deps.onboardingStore.setDone(true)
      // Il giro meteo in background si appoggia al lavoro periodico anche senza sensore: la
      // passata non legge niente, ma dopo di lei il meteo si aggiorna.
      deps.scheduler.applyCurrentMode()
      if (deps.barometerAvailable) deps.calibrationController.start()
      onFinished()
    }
  }

  @Composable
  fun locationActions(): StageActions? = when (locationStep) {
    LocationStep.ASK -> StageActions(
      GlassAction(
        stringResource(if (location.canAsk) R.string.onb_allow_location else R.string.location_open_settings),
        onClick = location::request,
      ),
      GlassAction(stringResource(R.string.onb_later), onClick = ::next),
      locationStep,
    )
    LocationStep.PRECISE -> StageActions(
      GlassAction(stringResource(R.string.onb_use_precise)) {
        // Si chiede una volta sola: qualunque sia la risposta, si va avanti.
        approximateIsFine = true
        location.requestPrecise()
      },
      GlassAction(stringResource(R.string.onb_approximate_ok)) { approximateIsFine = true },
      locationStep,
    )
    LocationStep.ALWAYS -> StageActions(
      GlassAction(alwaysLocationLabel()) {
        alwaysProposal.answered()
        location.requestAlways()
      },
      GlassAction(stringResource(R.string.onb_later)) {
        alwaysProposal.answered()
        next()
      },
      locationStep,
    )
    LocationStep.DONE -> null
  }

  @Composable
  fun actionsOf(page: OnboardingPage): StageActions {
    if (page == OnboardingPage.LOCATION) locationActions()?.let { return it }
    val grant: Pair<String, () -> Unit>? = when {
      page == OnboardingPage.NOTIFICATIONS && !notificationsGranted ->
        stringResource(R.string.onb_allow_notifications) to {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
          }
        }
      page == OnboardingPage.ACTIVITY && !activityGranted ->
        stringResource(R.string.onb_allow_activity) to { launcher.launch(Manifest.permission.ACTIVITY_RECOGNITION) }
      page == OnboardingPage.BACKGROUND && !access.unrestrictedBattery ->
        stringResource(R.string.onb_allow_battery) to { BackgroundAccessIntents.requestUnrestrictedBattery(context) }
      else -> null
    }
    if (grant != null) {
      return StageActions(
        GlassAction(grant.first, onClick = grant.second),
        GlassAction(stringResource(R.string.onb_later), onClick = ::next),
      )
    }
    if (review && page == pages.last()) return StageActions(GlassAction(stringResource(R.string.common_close), onClick = onFinished))
    if (page == OnboardingPage.FINISH) return StageActions(GlassAction(stringResource(R.string.onb_begin), onClick = ::finish))
    val restore = candidate?.takeIf { page == OnboardingPage.WELCOME }?.let {
      GlassAction(
        stringResource(R.string.onb_restore_backup, formatBackupDate(it.backup.createdAt)),
        loading = restoringBackup,
      ) {
        val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { key -> key.isNotBlank() }
        if (liveKey == it.accountId) pendingRestore = it
      }
    }
    return StageActions(GlassAction(nextLabel, onClick = ::next), restore)
  }
  // La copia si scopre dopo l'apertura: il suo posto si conta da subito, con la rotella del ripristino e la data di oggi
  // finche' non c'e' la sua.
  val today = remember { formatBackupDate(System.currentTimeMillis()) }
  val expectedDate = candidate?.let { formatBackupDate(it.backup.createdAt) } ?: today
  // Con l'account chiuso la copia non arrivera' mai: nessun posto tenuto per il suo tasto.
  val mayCome = if (deps.backup == null || !accountOpen) null else {
    StageActions(GlassAction(nextLabel) {}, GlassAction(stringResource(R.string.onb_restore_backup, expectedDate), loading = true) {})
  }
  @Composable
  fun titleOf(page: OnboardingPage) = if (page == OnboardingPage.LOCATION && locationStep == LocationStep.ALWAYS) {
    stringResource(R.string.location_always_title)
  } else {
    page.title(deps.barometerAvailable)
  }
  val title = titleOf(pages[pagerState.targetPage])

  Column(
    Modifier
      .fillMaxSize()
      .statusBarsPadding()
      .navigationBarsPadding(),
  ) {
    OnboardingStage(pagerState, title, pages.map { actionsOf(it) }, Modifier.weight(1f), mayCome) { index ->
      when (pages[index]) {
        OnboardingPage.WELCOME -> {
          AnimatedWeatherIcon(
            kind = WeatherKind.PARTLY_CLOUDY,
            size = 64.dp,
            // Senza ancora un posto: l'orologio, come il cielo qui dietro.
            night = !Celestial.sunUp(System.currentTimeMillis(), null, null, ZoneId.systemDefault()),
            modifier = Modifier.padding(bottom = 14.dp),
          )
          Page(
            eyebrow = "FluidWeather",
            title = pages[index].title(deps.barometerAvailable),
            body = if (deps.barometerAvailable) {
              stringResource(R.string.onb_welcome_text)
            } else {
              stringResource(R.string.onb_welcome_text_no_sensor)
            },
          ) {
            visibleRestoreMessage?.let { msg ->
              Text(msg, style = MaterialTheme.typography.bodySmall, color = Color.White)
            }
          }
        }
        OnboardingPage.LOCATION -> Page(
          eyebrow = stringResource(if (deps.barometerAvailable) R.string.onb_step_location else R.string.onb_step_location_of_two),
          title = titleOf(pages[index]),
          body = when (locationStep) {
            LocationStep.PRECISE -> stringResource(R.string.onb_location_approximate_text)
            LocationStep.ALWAYS -> alwaysLocationOffer()
            else -> stringResource(if (deps.barometerAvailable) R.string.onb_location_text else R.string.onb_location_text_no_barometer)
          },
        ) {
          PermissionGranted(locationStep == LocationStep.DONE)
        }
        OnboardingPage.NOTIFICATIONS -> Page(
          eyebrow = stringResource(if (deps.barometerAvailable) R.string.onb_step_notifications else R.string.onb_step_notifications_of_two),
          title = pages[index].title(deps.barometerAvailable),
          body = stringResource(R.string.onb_notifications_text),
        ) {
          PermissionGranted(notificationsGranted)
        }
        OnboardingPage.ACTIVITY -> Page(
          eyebrow = stringResource(R.string.onb_step_activity),
          title = pages[index].title(deps.barometerAvailable),
          body = stringResource(R.string.onb_activity_text),
        ) {
          PermissionGranted(activityGranted)
        }
        OnboardingPage.GLASS -> Page(
          eyebrow = stringResource(R.string.appear_title),
          title = pages[index].title(deps.barometerAvailable),
          body = stringResource(R.string.onb_glass_text),
        ) {
          GlassChoice(appearance, deps.appearanceStore, scope)
        }
        OnboardingPage.SAMPLING -> Page(
          eyebrow = stringResource(R.string.onb_accuracy),
          title = pages[index].title(deps.barometerAvailable),
          body = stringResource(R.string.onb_sampling_text),
        ) {
          Column(Modifier.selectableGroup()) {
            SamplingMode.entries.forEach { mode ->
              ChoiceRow(
                title = mode.label(),
                subtitle = mode.description(),
                selected = sampling.mode == mode,
                onClick = {
                  scope.launch {
                    deps.samplingSettings.setMode(mode)
                    deps.scheduler.apply(mode)
                  }
                },
              )
            }
          }
        }
        // Il campionamento vive in background, e i telefoni che mettono le app a dormire lo
        // fermano senza dirlo: meglio chiederlo qui, una volta, che scoprirlo dopo giorni.
        OnboardingPage.BACKGROUND -> Page(
          eyebrow = stringResource(R.string.onb_step_battery),
          title = pages[index].title(deps.barometerAvailable),
          body = stringResource(R.string.bg_access_desc) +
            if (access.samsung) "\n\n" + stringResource(R.string.onb_samsung_note) else "",
        ) {
          PermissionGranted(access.unrestrictedBattery)
        }
        OnboardingPage.ASSISTANT -> AiOnboardingPage(assistant = deps.assistant)
        OnboardingPage.FINISH -> if (deps.barometerAvailable) {
          Page(
            eyebrow = stringResource(R.string.onb_calibration),
            title = pages[index].title(deps.barometerAvailable),
            body = stringResource(R.string.onb_calibration_text),
          )
        } else {
          Page(
            eyebrow = stringResource(R.string.readiness_no_sensor),
            title = pages[index].title(deps.barometerAvailable),
            body = stringResource(R.string.no_sensor_desc),
          )
        }
      }
    }
    Row(
      horizontalArrangement = Arrangement.Center,
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 18.dp),
    ) {
      // I punti seguono il dito: a meta' scorrimento due punti sono mezzo correnti (`FluidPagerDots`).
      val pageLabelTemplate = stringResource(R.string.onb_page_label)
      FluidPagerDots(
        state = pagerState,
        color = Color.White.copy(alpha = 0.6f),
        activeColor = Color.White.copy(alpha = 0.95f),
        maxVisible = pages.size,
        pageLabel = { page, count -> String.format(pageLabelTemplate, page, count) },
      )
    }
  }

  val restoreTarget = pendingRestore?.takeIf { accountOpen && it.accountId == currentAccountKey }
  if (restoreTarget != null) {
    val formatted = formatBackupDate(restoreTarget.backup.createdAt)
    FluidAlert(
      onDismissRequest = { pendingRestore = null },
      title = stringResource(R.string.data_backup_restore_confirm_title),
      message = stringResource(R.string.data_backup_restore_confirm_desc, formatted),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.common_cancel), onClick = { pendingRestore = null }),
        FluidAlertAction(
          stringResource(R.string.data_backup_restore_action),
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = {
            pendingRestore = null
            val controller = deps.backup ?: return@FluidAlertAction
            val liveKeyAtClick = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
            if (liveKeyAtClick != restoreTarget.accountId) return@FluidAlertAction
            val actionAccountKey = restoreTarget.accountId
            restoringAccountKey = actionAccountKey
            restoreMessage = null
            scope.launch {
              val result = try {
                controller.restore(restoreTarget.accountId, restoreTarget.backup)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                BackupActionResult.Failed
              }
              val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
              if (liveKey == actionAccountKey) {
                restoringAccountKey = null
                if (result is BackupActionResult.Restored) {
                  restoredAccountKey = actionAccountKey
                  restoreMessage = actionAccountKey to context.getString(R.string.onb_restore_done)
                } else {
                  restoreMessage = actionAccountKey to backupResultText(context, result)
                }
              }
            }
          },
        ),
      ),
    )
  }
}

/** Sotto quest'altezza la pagina non si leggerebbe: i tasti smettono di stare fermi e scorrono con lei. */
private val MinReadablePage = 200.dp
/** Quanto puo' restarne se una riga si rivela piu' alta del previsto: circa due righe di testo alla scala piu' grande. */
private val LeastPage = 120.dp
private val PageSide = 28.dp
private val ActionsAbove = 12.dp

/** Le azioni di una pagina del primo avvio. [question] cambia quando la stessa pagina chiede un'altra cosa. */
internal class StageActions(val primary: GlassAction, val secondary: GlassAction? = null, val question: Any? = null)

/** Dove stanno i tasti in questa finestra. Dalla coda della pagina non tornano fermi in fondo. */
private class StageChoice(var inPage: Boolean)

/**
 * Le pagine che scorrono e, sopra di loro e ferme in fondo, le azioni di quella mostrata.
 *
 * Il vetro e' grande quanto le pagine e non quanto i tasti: la sua origine resta ferma quando si passa da una a due
 * righe, e il secondo tasto nasce dal principale invece di arrivare da solo. Mentre una pagina scorre la riga e' gia'
 * quella d'arrivo, quindi i tocchi non contano: il secondo di due svelti su «Avanti» cadrebbe su «Consenti». La pausa di
 * [GlassActionRow] parte dal tocco, quando la scritta cambia; con le animazioni spente la pagina non scorre, e li' e' lei che
 * ferma il secondo tocco.
 *
 * In una finestra troppo bassa ogni pagina porta invece i suoi tasti in coda al testo, e scorrono insieme. Si sceglie una volta
 * per finestra, con la riga piu' alta di tutte ([actions], e [mayCome] che puo' ancora arrivare): deciderlo pagina per pagina
 * faceva saltare il testo e sparire i tasti a ogni passaggio. Una riga che poi si rivela piu' alta, per esempio per la data
 * della copia, toglie qualche dp alla pagina e basta, finche' ne resta [LeastPage]: sotto, i tasti vanno in coda e ci restano.
 * Succede in una colonna stretta col testo grande, dove la capsula dell'engine puo' stringere la scritta a una lettera per
 * riga (FW-28). Li' i tasti di una pagina aspettano da quando la pagina si ferma.
 *
 * [title] e' la pagina mostrata per TalkBack: il tasto principale resta lo stesso, quindi il fuoco non si muove e senza un
 * annuncio il cambio di pagina non si sentirebbe.
 */
@Composable
internal fun OnboardingStage(
  pagerState: PagerState,
  title: String,
  actions: List<StageActions>,
  modifier: Modifier = Modifier,
  mayCome: StageActions? = null,
  page: @Composable ColumnScope.(Int) -> Unit,
) {
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  var actionsHeight by remember { mutableIntStateOf(0) }
  // Il posto dei tasti in fondo alle pagine: la prima misura vale subito, le altre scivolano col vetro che cresce.
  val reserved = remember { Animatable(0f) }
  LaunchedEffect(actionsHeight, reducedMotion) {
    if (reserved.value == 0f || reducedMotion) reserved.snapTo(actionsHeight.toFloat())
    else reserved.animateTo(actionsHeight.toFloat(), FluidMotion.standard())
  }

  @Composable
  fun Actions(index: Int, modifier: Modifier, inPage: Boolean) = GlassActionRow(
    primary = actions[index].primary,
    secondary = actions[index].secondary,
    modifier = modifier.fillMaxWidth().padding(vertical = ActionsAbove),
    // Fermi in fondo, la riga cambia senso al tocco, con la pagina d'arrivo: la pausa parte da li'. In coda ogni pagina ha i
    // suoi, e il momento nuovo e' quando la pagina arriva: tornando indietro la pagina dopo resta scorsa in fondo, e il suo
    // «Più tardi» puo' stare proprio sotto il dito.
    moment = Triple(index, actions[index].question, inPage && pagerState.settledPage == index),
    // Mentre una pagina scorre la riga e' gia' quella d'arrivo: i tocchi non contano, e non vibrano.
    ready = { !pagerState.isScrollInProgress },
    // Di giorno, all'alba e al tramonto il cielo dietro schiarisce il vetro: con la tinta della pagina il bianco della scritta
    // non arriva a 4,5:1.
    tint = lerp(MaterialTheme.colorScheme.primary, Color.Black, 0.15f),
  )

  BoxWithConstraints(modifier.semantics { paneTitle = title }) {
    // Al pixel, coi due margini arrotondati uno alla volta come fa `padding`: uno in meno puo' mandare a capo una parola.
    val room = with(LocalDensity.current) { (minOf(maxWidth, PageMaxWidth).roundToPx() - PageSide.roundToPx() * 2).toDp() }
    val tallest = (actions + listOfNotNull(mayCome)).maxOf { glassActionRowHeight(it.primary, it.secondary, room) }
    val left = maxHeight - tallest - ActionsAbove * 2
    // Un permesso dato toglie un tasto e una copia ne aggiunge uno, ma la scelta non si rifa'.
    val choice = remember(maxWidth, maxHeight, LocalDensity.current) { StageChoice(inPage = left < MinReadablePage) }
    if (left < LeastPage) choice.inPage = true
    val actionsInPage = choice.inPage

    HorizontalPager(
      state = pagerState,
      modifier = Modifier
        .fillMaxSize()
        // Letta qui, in misura: gia' il primo fotogramma lascia il posto ai tasti, e mentre scivola non si ricompone niente.
        .layout { measurable, constraints ->
          val bottom = when {
            actionsInPage -> 0
            reserved.value == 0f -> actionsHeight
            else -> reserved.value.roundToInt()
          }
          val pages = measurable.measure(constraints.offset(vertical = -bottom))
          layout(pages.width, constraints.maxHeight) { pages.place(0, 0) }
        },
    ) { index ->
      Column(
        Modifier
          .fillMaxSize()
          .wrapContentWidth(Alignment.CenterHorizontally)
          .widthIn(max = PageMaxWidth)
          .verticalScroll(rememberScrollState())
          .padding(horizontal = PageSide, vertical = 32.dp),
        // Coi tasti in coda si parte dall'alto: al centro, un testo corto salirebbe quando la riga diventa di due.
        verticalArrangement = if (actionsInPage) Arrangement.Top else Arrangement.Center,
      ) {
        page(index)
        if (actionsInPage) {
          Spacer(Modifier.height(16.dp))
          FluidGlassContainer(Modifier.fillMaxWidth().shrinksOutOfSight()) { Actions(index, Modifier, inPage = true) }
        }
      }
    }
    if (!actionsInPage) FluidGlassContainer(Modifier.fillMaxSize()) {
      Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Actions(
          pagerState.targetPage,
          Modifier.widthIn(max = PageMaxWidth).onSizeChanged { actionsHeight = it.height }.padding(horizontal = PageSide),
          inPage = false,
        )
      }
    }
  }
}

@Composable
private fun Page(eyebrow: String, title: String, body: String, extra: (@Composable () -> Unit)? = null) {
  val shadow = Shadow(color = Color.Black.copy(alpha = 0.35f), blurRadius = 12f)
  Text(eyebrow.uppercase(), style = MaterialTheme.typography.labelMedium.copy(shadow = shadow), color = Color.White)
  Spacer(Modifier.height(8.dp))
  Text(title, style = MaterialTheme.typography.headlineLarge.copy(shadow = shadow), color = Color.White, fontWeight = FontWeight.SemiBold)
  Spacer(Modifier.height(14.dp))
  Text(body, style = MaterialTheme.typography.bodyLarge.copy(shadow = shadow), color = Color.White)
  if (extra != null) {
    Spacer(Modifier.height(28.dp))
    extra()
  }
}

@Composable
private fun PermissionGranted(granted: Boolean) {
  if (!granted) return
  Row(verticalAlignment = Alignment.CenterVertically) {
    FluidIcon(FluidIcons.Check, contentDescription = null, tint = Color.White, size = 20.dp)
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.onb_granted), style = MaterialTheme.typography.bodyMedium, color = Color.White)
  }
}

@Composable
private fun GlassChoice(
  appearance: AppearanceSettings,
  store: AppearanceSettingsStore,
  scope: kotlinx.coroutines.CoroutineScope,
) {
  ToggleRow(stringResource(R.string.appear_glass_auto), appearance.autoGlass) { scope.launch { store.setAutoGlass(it) } }
  Column(Modifier.selectableGroup()) {
    GlassLevel.entries.forEach { level ->
      ChoiceRow(
        title = level.label(),
        subtitle = level.description(),
        selected = !appearance.autoGlass && appearance.manualLevel == level,
        onClick = { scope.launch { store.setManualLevel(level) } },
      )
    }
  }
  Spacer(Modifier.height(8.dp))
  ToggleRow(stringResource(R.string.appear_glass_power_save), appearance.reduceOnPowerSave) { scope.launch { store.setReduceOnPowerSave(it) } }
}

@Composable
private fun ChoiceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
  GlassTile(
    onClick = onClick,
    role = Role.RadioButton,
    accent = if (selected) MaterialTheme.colorScheme.primary else null,
    highlighted = selected,
    modifier = Modifier
      .padding(vertical = 4.dp)
      .semantics { this.selected = selected },
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.fillMaxWidth(),
    ) {
      Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = Color.White)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.78f))
      }
      if (selected) {
        Spacer(Modifier.width(8.dp))
        FluidIcon(FluidIcons.Check, contentDescription = stringResource(R.string.common_chosen), tint = Color.White, size = 20.dp)
      }
    }
  }
}

@Composable
private fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
  Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier
      .fillMaxWidth()
      .padding(vertical = 6.dp),
  ) {
    // Il nome lo dice l'interruttore, una volta sola.
    Text(title, style = MaterialTheme.typography.bodyMedium, color = Color.White, modifier = Modifier.weight(1f).semantics { hideFromAccessibility() })
    FluidSwitch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = title })
  }
}

/** Senza posizione il cielo non mente ne' spegne: fase grossolana dall'orologio locale. */
private fun phaseFromClock(): DayPhase = when (LocalTime.now().hour) {
  in 6..7 -> DayPhase.DAWN
  in 8..17 -> DayPhase.DAY
  in 18..19 -> DayPhase.DUSK
  else -> DayPhase.NIGHT
}
