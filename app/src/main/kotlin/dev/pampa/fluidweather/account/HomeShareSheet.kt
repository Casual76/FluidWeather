package dev.pampa.fluidweather.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaPeople
import dev.antigravity.fluidengine.account.PeopleRowKind
import dev.antigravity.fluidengine.account.ShareKind
import dev.antigravity.fluidengine.account.ShareResult
import dev.antigravity.fluidengine.account.ui.FluidPeopleRow
import dev.antigravity.fluidengine.account.ui.rememberPampaPeopleRow
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.icons.Bedtime
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.antigravity.fluidengine.ui.fluid.output.FluidShareImageFormat
import dev.antigravity.fluidengine.ui.fluid.output.FluidShareImageFrame
import dev.antigravity.fluidengine.ui.fluid.output.rememberFluidShareImageRenderer
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.icons.AcUnit
import dev.pampa.fluidweather.core.ui.icons.Dehaze
import dev.pampa.fluidweather.core.ui.icons.Grain
import dev.pampa.fluidweather.core.ui.icons.Help
import dev.pampa.fluidweather.core.ui.icons.PartlyCloudyDay
import dev.pampa.fluidweather.core.ui.icons.Thunderstorm
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feedback.FeedbackStorageBarrier
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Richiesta di condivisione della previsione attiva dalla Home. */
internal data class ShareForecastRequest(
  val state: HomeUiState,
  val place: Place,
  val resolvedName: String,
  val requestedAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Regole pure sul ciclo di vita del PNG temporaneo in `cacheDir/fluid-share`:
 * - se il foglio ha passato il file a un'altra app, al chooser, agli appunti o alla stampa
 *   (`handedOff == true`), il file **resta su disco** finche' `FluidShareFiles.clean` (all'avvio)
 *   o un wipe remoto non lo puliscono;
 * - se l'utente chiude senza condividere, oppure interviene un wipe o un cambio account (`forced`),
 *   il file viene cancellato subito.
 */
internal object ShareStagingPolicy {
  fun shouldDeleteFileOnDismiss(handedOff: Boolean, forced: Boolean): Boolean = forced || !handedOff
  fun shouldDeleteFileOnDispose(handedOff: Boolean): Boolean = !handedOff
}

/**
 * Host di «Invia previsione» (`FluidShareSheet` + `rememberFluidShareImageRenderer` + `PampaPeople`):
 * - sblocca `FeedbackStorageBarrier` sotto `wipeGuard` dopo eventuali wipe remoti;
 * - renderizza una cartolina PNG pulita fuori dallo schermo (`FluidShareImageFrame`, zero screenshot);
 * - carica `rememberPampaPeopleRow()` solo mentre il foglio e' aperto e legato a richiesta/account/wipe;
 * - invia il JSON compatto tramite `PampaPeople.send` con guardia anti-doppio tocco e feedback visibile;
 * - preserva il PNG dopo un hand-off a un'app esterna (pulizia a scadenza con `FluidShareFiles.clean`),
 *   cancellandolo subito su annullamento, cambio account o wipe remoto.
 */
@Composable
internal fun HomeForecastShareHost(
  request: ShareForecastRequest?,
  wipeGuard: DataWipeGuard,
  remoteWipeEpoch: StateFlow<Long>,
  onDismiss: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val renderer = rememberFluidShareImageRenderer()
  val units = rememberUnitFormatter()
  val zone = remember { ZoneId.systemDefault() }
  val notificationHost = LocalFluidNotificationHostState.current
  val accountStateFlow = remember(context) { PampaAccount.state(context) }
  val accountState by accountStateFlow.collectAsState()
  val currentAccountId = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  val wipeEpoch by remoteWipeEpoch.collectAsState()

  var stagedFile by remember { mutableStateOf<File?>(null) }
  var handedOff by remember { mutableStateOf(false) }
  var shareItem by remember { mutableStateOf<FluidShareItem?>(null) }
  var payload by remember { mutableStateOf<SharedWeatherPayload?>(null) }
  var shareTitle by remember { mutableStateOf("") }
  var sendingToPeople by remember { mutableStateOf(false) }
  var observedAccountId by remember { mutableStateOf(currentAccountId) }
  var observedWipeEpoch by remember { mutableStateOf(wipeEpoch) }

  fun showShareNotice(message: String, warning: Boolean) {
    val host = notificationHost ?: return
    scope.launch {
      host.show(
        FluidNotification(
          id = "share-forecast-${System.currentTimeMillis()}",
          title = context.getString(R.string.share_forecast_action),
          message = message,
          tone = if (warning) FluidNotificationTone.Warning else FluidNotificationTone.Info,
          durationMillis = 4_000L,
        ),
      )
    }
  }

  fun cleanupAndDismiss(forceDelete: Boolean = false) {
    val file = stagedFile
    val shouldDelete = ShareStagingPolicy.shouldDeleteFileOnDismiss(handedOff = handedOff, forced = forceDelete)
    stagedFile = null
    handedOff = false
    shareItem = null
    payload = null
    sendingToPeople = false
    if (file != null && shouldDelete) {
      scope.launch(Dispatchers.IO) { runCatching { file.delete() } }
    }
    onDismiss()
  }

  // Su wipe remoto o cambio account chiude subito il foglio (anche se il render e' in volo) e rimuove il PNG temporaneo.
  LaunchedEffect(currentAccountId, wipeEpoch) {
    val changed = currentAccountId != observedAccountId || wipeEpoch != observedWipeEpoch
    observedAccountId = currentAccountId
    observedWipeEpoch = wipeEpoch
    if (changed && (request != null || stagedFile != null || shareItem != null)) {
      cleanupAndDismiss(forceDelete = true)
    }
  }

  DisposableEffect(Unit) {
    onDispose {
      if (ShareStagingPolicy.shouldDeleteFileOnDispose(handedOff)) {
        stagedFile?.let { f -> runCatching { f.delete() } }
      }
    }
  }

  val conditionFallback = stringResource(R.string.share_forecast_action)

  LaunchedEffect(request) {
    val old = stagedFile
    val oldHandedOff = handedOff
    stagedFile = null
    handedOff = false
    shareItem = null
    payload = null
    sendingToPeople = false
    if (old != null && !oldHandedOff) {
      withContext(Dispatchers.IO) { runCatching { old.delete() } }
    }
    if (request == null) return@LaunchedEffect

    val genBefore = wipeGuard.snapshotGeneration()
    val accountBefore = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }

    // Post-wipe nella stessa sessione di processo: rimuove il file sigillo da 0 byte sotto wipeGuard.
    val unsealed = try {
      withContext(Dispatchers.IO) {
        wipeGuard.writeIfUnchanged(genBefore) {
          FeedbackStorageBarrier.unsealIfNeeded(context.applicationContext)
          true
        } == true
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Exception) {
      false
    }
    if (!unsealed) {
      if (wipeGuard.generation() == genBefore) {
        showShareNotice(context.getString(R.string.share_forecast_failed), warning = true)
      }
      cleanupAndDismiss(forceDelete = true)
      return@LaunchedEffect
    }

    val st = request.state
    val kind = st.weatherBrief?.current?.kind ?: st.kind
    val conditionText = kind?.labelRes()?.let { context.getString(it) } ?: conditionFallback
    val temp = st.weatherBrief?.current?.temperatureC ?: st.temperatureC
    val title = buildString {
      append(request.resolvedName)
      if (temp != null) append(" · ").append(units.degrees(temp))
      append(" · ").append(conditionText)
    }
    val builtPayload = SharedWeatherPayload.fromHomeState(
      state = st,
      place = request.place,
      placeLabel = request.resolvedName,
      summary = conditionText,
      nowMillis = request.requestedAtMillis,
    )
    shareTitle = title
    payload = builtPayload

    val safeName = "fluidweather-forecast-${request.requestedAtMillis}.png"
    val rendered = try {
      renderer.renderToFile(FluidShareImageFormat.Square, safeName) {
        ForecastSharePostcard(
          placeName = request.resolvedName,
          tempText = temp?.let { units.degrees(it) } ?: "—",
          conditionText = conditionText,
          kind = kind,
          night = st.phase == DayPhase.NIGHT,
          rangeText = run {
            val minC = st.minC
            val maxC = st.maxC
            if (minC != null && maxC != null) {
              stringResource(R.string.share_card_range, units.degrees(minC), units.degrees(maxC))
            } else {
              null
            }
          },
          precipPct = builtPayload.precipPct,
          alertHeadline = st.officialAlerts.firstOrNull()?.event,
          updatedText = stringResource(R.string.share_card_footer_time, TimeFormats.dayTime(builtPayload.atMillis, zone)),
        )
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (_: Throwable) {
      null
    }

    val liveAccountNow = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
    val stillValid = wipeGuard.generation() == genBefore && liveAccountNow == accountBefore
    if (!stillValid) {
      if (rendered != null) {
        withContext(Dispatchers.IO) { runCatching { rendered.delete() } }
      }
      cleanupAndDismiss(forceDelete = true)
      return@LaunchedEffect
    }

    if (rendered != null) {
      stagedFile = rendered
      shareItem = FluidShareItem.file(context, rendered, "image/png", title = title)
    } else {
      showShareNotice(context.getString(R.string.share_forecast_failed), warning = true)
      cleanupAndDismiss(forceDelete = true)
    }
  }

  // Carica la fila persone solo quando il foglio e' aperto, con chiave su richiesta, account e wipe.
  val peopleRow = if (shareItem != null && request != null) {
    key(request.requestedAtMillis, currentAccountId, wipeEpoch) {
      rememberPampaPeopleRow()
    }
  } else {
    emptyList()
  }

  FluidShareSheet(
    item = shareItem,
    onDismissRequest = { cleanupAndDismiss(forceDelete = false) },
    onShared = { handedOff = true },
    people = if (peopleRow.isNotEmpty() && payload != null) {
      { _, dismiss ->
        FluidPeopleRow(
          entries = peopleRow,
          onPick = { entry ->
            if (sendingToPeople) return@FluidPeopleRow
            val currentPayload = payload ?: return@FluidPeopleRow
            val currentTitle = shareTitle
            val expectedAccountId = currentAccountId
            val expectedGen = wipeGuard.generation()
            sendingToPeople = true
            scope.launch {
              try {
                val liveBefore = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                if (liveBefore == null || liveBefore != expectedAccountId || wipeGuard.generation() != expectedGen) {
                  cleanupAndDismiss(forceDelete = true)
                  return@launch
                }
                val res = try {
                  withContext(Dispatchers.IO) {
                    val liveOnIo = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                    if (liveOnIo != expectedAccountId || wipeGuard.generation() != expectedGen) {
                      ShareResult.SignedOut
                    } else if (entry.kind == PeopleRowKind.DEVICES) {
                      PampaPeople.sendToMyDevices(context, address = "fluidweather://open/home", title = currentTitle)
                    } else {
                      PampaPeople.send(context, to = entry.id, kind = ShareKind.COPY, title = currentTitle, payload = currentPayload.encode())
                    }
                  }
                } catch (ce: CancellationException) {
                  throw ce
                } catch (_: Exception) {
                  ShareResult.NoPeople
                }
                when (res) {
                  is ShareResult.Queued -> {
                    val msg = if (entry.kind == PeopleRowKind.DEVICES) {
                      context.getString(R.string.share_forecast_sent_devices)
                    } else {
                      context.getString(R.string.share_forecast_sent, entry.name)
                    }
                    showShareNotice(msg, warning = false)
                    dismiss()
                  }
                  ShareResult.SignedOut -> {
                    showShareNotice(context.getString(R.string.share_forecast_signed_out), warning = true)
                  }
                  ShareResult.NotAllowed, ShareResult.UnknownPerson, ShareResult.NoPeople -> {
                    showShareNotice(context.getString(R.string.share_forecast_not_allowed), warning = true)
                  }
                }
              } finally {
                sendingToPeople = false
              }
            }
          },
        )
      }
    } else {
      null
    },
  )
}

@Composable
private fun ForecastSharePostcard(
  placeName: String,
  tempText: String,
  conditionText: String,
  kind: WeatherKind?,
  night: Boolean,
  rangeText: String?,
  precipPct: Int?,
  alertHeadline: String?,
  updatedText: String,
) {
  FluidShareImageFrame(signature = "FluidWeather") {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(4.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Text(
        text = placeName,
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurface,
      )
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          text = tempText,
          style = MaterialTheme.typography.displayLarge.copy(fontWeight = FontWeight.Light),
          color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(14.dp))
        Icon(
          imageVector = shareKindIcon(kind, night),
          contentDescription = null,
          tint = shareKindTint(kind),
          modifier = Modifier.size(40.dp),
        )
      }
      Text(
        text = conditionText,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      if (rangeText != null) {
        Text(
          text = rangeText,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (precipPct != null && precipPct >= 20) {
        Text(
          text = stringResource(R.string.share_card_rain_chance, precipPct),
          style = MaterialTheme.typography.bodyMedium,
          color = WeatherColors.RainLight,
        )
      }
      if (!alertHeadline.isNullOrBlank()) {
        Text(
          text = alertHeadline,
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = WeatherColors.Warning,
        )
      }
      Spacer(Modifier.height(4.dp))
      Text(
        text = updatedText,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

private fun shareKindIcon(kind: WeatherKind?, night: Boolean) = when (kind) {
  WeatherKind.CLEAR, WeatherKind.MOSTLY_CLEAR -> if (night) FluidIcons.Bedtime else FluidIcons.WbSunny
  WeatherKind.PARTLY_CLOUDY -> FluidIcons.PartlyCloudyDay
  WeatherKind.CLOUDY -> FluidIcons.Cloud
  WeatherKind.FOG -> FluidIcons.Dehaze
  WeatherKind.DRIZZLE, WeatherKind.SLEET -> FluidIcons.Grain
  WeatherKind.RAIN, WeatherKind.HEAVY_RAIN -> FluidIcons.WaterDrop
  WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> FluidIcons.AcUnit
  WeatherKind.THUNDERSTORM -> FluidIcons.Thunderstorm
  WeatherKind.UNKNOWN, null -> FluidIcons.Help
}

private fun shareKindTint(kind: WeatherKind?) = when (kind) {
  WeatherKind.CLEAR, WeatherKind.MOSTLY_CLEAR -> WeatherColors.Sun
  WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.DRIZZLE -> WeatherColors.Rain
  WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> WeatherColors.Snow
  WeatherKind.THUNDERSTORM -> WeatherColors.Storm
  else -> WeatherColors.Cloud
}
