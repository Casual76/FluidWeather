package dev.pampa.fluidweather.account

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaPeople
import dev.antigravity.fluidengine.account.ShareResult
import dev.antigravity.fluidengine.account.SharedItem
import dev.antigravity.fluidengine.account.ui.AttributionAction
import dev.antigravity.fluidengine.account.ui.FluidAttribution
import dev.antigravity.fluidengine.account.ui.FluidQuickReply
import dev.antigravity.fluidengine.account.ui.FluidSharedWithYou
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Stato in memoria delle previsioni ricevute tramite `PampaPeople` («Condivisi con te»), sempre
 * etichettato con `accountId` e generazione `DataWipeGuard`:
 * - un wipe remoto o un cambio account A -> B svuota immediatamente la lista;
 * - nessun item di A puo' mai apparire sotto B.
 */
internal data class AccountScopedSharedItems(
  val accountId: String? = null,
  val wipeGeneration: Long = 0L,
  val items: List<SharedItem> = emptyList(),
)

internal class PampaSharedForecastsStore(
  private val wipeGuard: DataWipeGuard,
) {
  private val lock = Any()
  private val _state = MutableStateFlow(AccountScopedSharedItems(wipeGeneration = wipeGuard.generation()))
  val state: StateFlow<AccountScopedSharedItems> = _state.asStateFlow()

  fun clear() {
    synchronized(lock) {
      _state.value = AccountScopedSharedItems(accountId = null, wipeGeneration = wipeGuard.generation(), items = emptyList())
    }
  }

  /** Aggiorna la lista ricevuta solo se `expectedGeneration` coincide ancora col `DataWipeGuard`. */
  fun replace(accountId: String?, expectedGeneration: Long, items: List<SharedItem>) {
    val valid = items
      .filter { SharedWeatherPayload.decode(it.payload) != null }
      .distinctBy { it.id }
      .sortedByDescending { it.receivedAt }
      .take(MAX_VISIBLE_ITEMS)
    synchronized(lock) {
      if (wipeGuard.generation() != expectedGeneration || accountId.isNullOrBlank()) return
      _state.value = AccountScopedSharedItems(accountId = accountId, wipeGeneration = expectedGeneration, items = valid)
    }
  }

  /** Unisce nuovi item consegnati da `PampaPeople.onReceived` senza mai mescolare account diversi. */
  fun mergeIncoming(accountId: String?, expectedGeneration: Long, incoming: List<SharedItem>) {
    if (accountId.isNullOrBlank() || incoming.isEmpty()) return
    val decoded = incoming.filter { SharedWeatherPayload.decode(it.payload) != null }
    if (decoded.isEmpty()) return
    synchronized(lock) {
      if (wipeGuard.generation() != expectedGeneration) return
      val current = _state.value
      val base = if (current.accountId == accountId && current.wipeGeneration == expectedGeneration) current.items else emptyList()
      val merged = (decoded + base)
        .distinctBy { it.id }
        .sortedByDescending { it.receivedAt }
        .take(MAX_VISIBLE_ITEMS)
      _state.value = AccountScopedSharedItems(accountId = accountId, wipeGeneration = expectedGeneration, items = merged)
    }
  }

  fun removeLocal(itemId: String, expectedAccountId: String?) {
    synchronized(lock) {
      val current = _state.value
      if (current.accountId != expectedAccountId) return
      _state.value = current.copy(items = current.items.filterNot { it.id == itemId })
    }
  }

  suspend fun refresh(context: Context, expectedAccountId: String?) {
    if (expectedAccountId.isNullOrBlank()) {
      clear()
      return
    }
    val genBefore = wipeGuard.snapshotGeneration()
    val fetched = try {
      withContext(Dispatchers.IO) { PampaPeople.received(context) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return
    }
    val liveId = (PampaAccount.state(context).value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
    if (liveId == expectedAccountId && wipeGuard.generation() == genBefore) {
      replace(expectedAccountId, genBefore, fetched)
    }
  }

  companion object {
    const val MAX_VISIBLE_ITEMS: Int = 8

    /** Id deterministico disgiunto da GPS per salvare una localita' ricevuta. */
    fun deterministicSharedPlaceId(name: String, lat: Double, lon: Double): Long {
      val key = "pampa-received:${name.trim().lowercase()}:${SharedWeatherPayload.round2(lat)}:${SharedWeatherPayload.round2(lon)}"
      val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
      val raw = ByteBuffer.wrap(digest, 0, 8).long and Long.MAX_VALUE
      return if (raw < 1_000_000L) raw + 1_000_000L else raw
    }
  }
}

/**
 * Controller a livello di schermata Home per «Condivisi con te»:
 * - vive **fuori** dalla `LazyVerticalGrid` cosi' i fogli dettaglio/risposta non si perdono mai
 *   allo scroll e l'IPC non riparte ad ogni rientro della riga nella griglia;
 * - espone [visibleItems] per omettere del tutto lo slot griglia (zero gap da 12 dp) quando vuoto;
 * - evita il doppio refresh all'avvio saltando l'`ON_RESUME` iniziale (rinfresca solo dopo `ON_PAUSE`).
 */
@Stable
internal class HomeSharedForecastsUi(
  val visibleItems: List<SharedItem>,
  val hasOpenSheet: Boolean,
  val gridSection: @Composable () -> Unit,
  val overlaySheets: @Composable () -> Unit,
)

/** Esito onesto del salvataggio di una localita' ricevuta tramite `PampaPeople`. */
internal enum class SaveSharedPlaceOutcome {
  SAVED,
  ALREADY_PRESENT,
  FAILED,
}

@Composable
internal fun rememberHomeSharedForecastsUi(
  store: PampaSharedForecastsStore,
  wipeGuard: DataWipeGuard,
  remoteWipeEpoch: StateFlow<Long>,
  onSavePlace: suspend (Place) -> SaveSharedPlaceOutcome,
): HomeSharedForecastsUi {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val notificationHost = LocalFluidNotificationHostState.current
  val accountStateFlow = remember(context) { PampaAccount.state(context) }
  val accountState by accountStateFlow.collectAsState()
  val currentAccountId = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  val wipeEpoch by remoteWipeEpoch.collectAsState()
  val scoped by store.state.collectAsState()
  val visibleItems = remember(scoped, currentAccountId, wipeEpoch) {
    if (currentAccountId != null && scoped.accountId == currentAccountId && scoped.wipeGeneration == wipeGuard.generation()) {
      scoped.items
    } else {
      emptyList()
    }
  }

  // Si salva solo il numero: dopo una rotazione il foglio riapre la previsione che sta ancora in memoria, quindi dello stesso
  // account e della stessa generazione, e con lei torna la risposta gia' scritta.
  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  var replyId by rememberSaveable { mutableStateOf<String?>(null) }
  var selectedItem by remember(currentAccountId, wipeEpoch) { mutableStateOf(visibleItems.firstOrNull { it.id == selectedId }) }
  var replyTarget by remember(currentAccountId, wipeEpoch) { mutableStateOf(visibleItems.firstOrNull { it.id == replyId }) }
  SideEffect {
    selectedId = selectedItem?.id
    replyId = replyTarget?.id
  }
  var savingPlace by remember(selectedItem?.id) { mutableStateOf(false) }
  var savedPlaceOutcome by remember(selectedItem?.id) { mutableStateOf<SaveSharedPlaceOutcome?>(null) }
  var sendingReply by remember(currentAccountId, wipeEpoch) { mutableStateOf(false) }

  fun showNotice(message: String, warning: Boolean) {
    val host = notificationHost ?: return
    scope.launch {
      host.show(
        FluidNotification(
          id = "shared-forecast-${System.currentTimeMillis()}",
          title = context.getString(R.string.shared_forecast_sheet_title),
          message = message,
          tone = if (warning) FluidNotificationTone.Warning else FluidNotificationTone.Info,
          durationMillis = 4_000L,
        ),
      )
    }
  }

  LaunchedEffect(currentAccountId, wipeEpoch) {
    if (currentAccountId == null) {
      store.clear()
      selectedItem = null
      replyTarget = null
    } else {
      store.refresh(context, currentAccountId)
    }
  }

  // Rinfresca solo al ritorno da background (dopo ON_PAUSE/ON_STOP), evitando il doppio IPC all'avvio.
  DisposableEffect(lifecycleOwner, currentAccountId) {
    var pausedSinceCompose = false
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> pausedSinceCompose = true
        Lifecycle.Event.ON_RESUME -> {
          if (pausedSinceCompose && currentAccountId != null) {
            pausedSinceCompose = false
            scope.launch { store.refresh(context, currentAccountId) }
          }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  fun handleAttribution(item: SharedItem, action: AttributionAction) {
    when (action) {
      AttributionAction.REPLY -> {
        selectedItem = null
        replyTarget = item
      }
      AttributionAction.OPEN_CONVERSATION -> {
        if (selectedItem?.id != item.id) {
          // Dal menu della riga apre il foglio con la previsione e le risposte gia' ricevute.
          replyTarget = null
          selectedItem = item
        } else {
          showNotice(context.getString(R.string.shared_forecast_conversation_hint), warning = false)
        }
      }
      AttributionAction.REMOVE -> {
        selectedItem = null
        store.removeLocal(item.id, currentAccountId)
        scope.launch {
          try {
            withContext(Dispatchers.IO) { PampaPeople.hide(context, item.id, muteSender = false) }
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            // Fallimento rete ignorato; il refresh riallinea la vista.
          }
          store.refresh(context, currentAccountId)
        }
      }
      AttributionAction.MUTE_SENDER -> {
        selectedItem = null
        store.removeLocal(item.id, currentAccountId)
        scope.launch {
          try {
            withContext(Dispatchers.IO) { PampaPeople.hide(context, item.id, muteSender = true) }
          } catch (ce: CancellationException) {
            throw ce
          } catch (_: Exception) {
            // Fallimento rete ignorato; il refresh riallinea la vista.
          }
          store.refresh(context, currentAccountId)
        }
      }
    }
  }

  val openItem = selectedItem?.takeIf { item -> visibleItems.any { it.id == item.id } }
  val decoded = remember(openItem?.payload) { openItem?.let { SharedWeatherPayload.decode(it.payload) } }
  val activeReply = replyTarget?.takeIf { currentAccountId != null }

  return HomeSharedForecastsUi(
    visibleItems = visibleItems,
    hasOpenSheet = (openItem != null && decoded != null) || activeReply != null,
    gridSection = {
      FluidSharedWithYou(
        items = visibleItems,
        onOpen = { selectedItem = it },
        onAttribution = ::handleAttribution,
      )
    },
    overlaySheets = {
      val zone = remember { ZoneId.systemDefault() }

      FluidGlassSheet(
        item = openItem?.takeIf { decoded != null },
        onDismissRequest = { selectedItem = null },
        detents = remember { setOf(FluidSheetDetent.Medium, FluidSheetDetent.Large) },
        paneTitle = stringResource(R.string.shared_forecast_sheet_title),
      ) { item ->
        val payload = SharedWeatherPayload.decode(item.payload) ?: return@FluidGlassSheet
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          FluidAttribution(
            from = item.from,
            onAction = { action -> handleAttribution(item, action) },
          )
          SharedForecastBody(payload, zone)
          if (item.replies.isNotEmpty()) {
            FluidSectionHeader(stringResource(R.string.shared_forecast_replies_title))
            FluidListGroup {
              item.replies.forEachIndexed { idx, reply ->
                if (idx > 0) FluidListDivider()
                val safeFrom = SharedWeatherPayload.sanitizeText(reply.from, 80).ifEmpty { "—" }
                val safeText = SharedWeatherPayload.sanitizeText(reply.text, 240).ifEmpty { "—" }
                FluidListRow(
                  title = safeFrom,
                  subtitle = safeText,
                  disclosure = false,
                )
              }
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            if (payload.lat != null && payload.lon != null) {
              val isDone = savedPlaceOutcome == SaveSharedPlaceOutcome.SAVED ||
                savedPlaceOutcome == SaveSharedPlaceOutcome.ALREADY_PRESENT
              FluidButton(
                text = when (savedPlaceOutcome) {
                  SaveSharedPlaceOutcome.SAVED -> stringResource(R.string.shared_forecast_place_saved)
                  SaveSharedPlaceOutcome.ALREADY_PRESENT -> stringResource(R.string.shared_forecast_place_already_saved)
                  else -> stringResource(R.string.shared_forecast_save_place)
                },
                style = FluidButtonStyle.Tinted,
                enabled = !isDone && !savingPlace,
                onClick = {
                  if (savingPlace || isDone) return@FluidButton
                  savingPlace = true
                  val saved = Place(
                    id = PampaSharedForecastsStore.deterministicSharedPlaceId(payload.place, payload.lat, payload.lon),
                    name = payload.place,
                    region = null,
                    latitude = payload.lat,
                    longitude = payload.lon,
                  )
                  scope.launch {
                    try {
                      val outcome = onSavePlace(saved)
                      savedPlaceOutcome = outcome
                      if (outcome == SaveSharedPlaceOutcome.FAILED) {
                        showNotice(context.getString(R.string.shared_forecast_save_failed), warning = true)
                      }
                    } finally {
                      savingPlace = false
                    }
                  }
                },
                modifier = Modifier.weight(1f),
              )
            }
            FluidButton(
              text = stringResource(R.string.common_close),
              style = FluidButtonStyle.Plain,
              onClick = { selectedItem = null },
            )
          }
          Spacer(Modifier.height(8.dp))
        }
      }

      FluidQuickReply(
        visible = activeReply != null,
        to = activeReply?.from?.name.orEmpty(),
        quoted = activeReply?.title.orEmpty(),
        onSend = { text ->
          val target = activeReply ?: return@FluidQuickReply
          if (sendingReply) return@FluidQuickReply
          val expectedAccountId = currentAccountId
          val expectedGen = wipeGuard.generation()
          sendingReply = true
          replyTarget = null
          scope.launch {
            try {
              val res = try {
                withContext(Dispatchers.IO) {
                  val liveId = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
                  if (liveId == null || liveId != expectedAccountId || wipeGuard.generation() != expectedGen) {
                    ShareResult.SignedOut
                  } else {
                    PampaPeople.reply(context, target.id, text)
                  }
                }
              } catch (ce: CancellationException) {
                throw ce
              } catch (_: Exception) {
                ShareResult.NoPeople
              }
              when (res) {
                is ShareResult.Queued -> {
                  showNotice(context.getString(R.string.shared_forecast_reply_sent), warning = false)
                  store.refresh(context, expectedAccountId)
                }
                else -> {
                  showNotice(context.getString(R.string.shared_forecast_reply_failed), warning = true)
                }
              }
            } finally {
              sendingReply = false
            }
          }
        },
        onDismissRequest = { replyTarget = null },
      )
    },
  )
}

/** La previsione ricevuta, con la fonte dell'allerta e l'ora in cui e' stata emessa: i termini di MeteoAlarm le chiedono. */
@Composable
internal fun ColumnScope.SharedForecastBody(payload: SharedWeatherPayload, zone: ZoneId) {
  val units = rememberUnitFormatter()
  Text(
    text = payload.place,
    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    color = MaterialTheme.colorScheme.onSurface,
  )
  Row(verticalAlignment = Alignment.Bottom) {
    payload.tempC?.let { temp ->
      Text(
        text = units.degrees(temp),
        style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Light),
        color = MaterialTheme.colorScheme.onSurface,
      )
      Spacer(Modifier.width(12.dp))
    }
    Column {
      payload.kind?.labelRes()?.let { kindRes ->
        Text(
          text = stringResource(kindRes),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
      }
      if (payload.minC != null && payload.maxC != null) {
        Text(
          text = stringResource(R.string.share_card_range, units.degrees(payload.minC), units.degrees(payload.maxC)),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      payload.precipPct?.let { pct ->
        Text(
          text = stringResource(R.string.share_card_rain_chance, pct),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
  payload.summary?.let { summary ->
    Text(
      text = summary,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
  }
  payload.alertSource?.let { source ->
    Text(
      text = listOfNotNull(
        source, payload.alertSentMillis?.let { stringResource(R.string.official_alert_sent, TimeFormats.dayTime(it, zone)) },
      ).joinToString(" · "),
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
  Text(
    text = stringResource(R.string.share_card_footer_time, TimeFormats.dayTime(payload.atMillis, zone)),
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}
