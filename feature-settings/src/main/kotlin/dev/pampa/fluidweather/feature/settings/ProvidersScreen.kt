package dev.pampa.fluidweather.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionPreset
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionState
import dev.antigravity.fluidengine.ui.fluid.action.FluidDropletActionButton
import dev.antigravity.fluidengine.ui.fluid.action.rememberFluidActionRunner
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Save
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.data.FusionSettingsStore
import dev.pampa.fluidweather.core.data.ProviderKeysStatus
import dev.pampa.fluidweather.core.data.ProviderKeysStore
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.weather.ProviderDescriptor
import dev.pampa.fluidweather.core.weather.ProviderRegistry
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tutto quello che la categoria "Provider e chiavi" tocca. */
class ProvidersDependencies(
  val providerKeys: ProviderKeysStore,
  val fusionSettings: FusionSettingsStore,
)

/**
 * Provider e chiavi (fase 15, aggiornata a R35): le chiavi dei servizi a registrazione si inseriscono
 * QUI e vivono cifrate in `engine-vault` sul telefono — mai nel codice, mai nei log. Sotto,
 * i servizi che rispondono davvero; il salvataggio usa [FluidDropletActionButton] e la
 * rimozione chiede conferma con [FluidConfirmationDialog].
 */
@Composable
fun ProvidersScreen(deps: ProvidersDependencies, onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  // null finche' non si sa: ne' «salvata» ne' «incolla la chiave».
  val saved by deps.providerKeys.state.collectAsState(initial = null)
  val keys = saved?.keys.orEmpty()
  val status = saved?.status ?: ProviderKeysStatus.Ready
  val onlyProvider by deps.fusionSettings.onlyProviderId.collectAsState(initial = null)
  var removingProvider by remember { mutableStateOf<ProviderDescriptor?>(null) }
  var removingAll by remember { mutableStateOf(false) }
  val unreadable = stringResource(R.string.prov_key_unreadable)
  // Quando non si leggono, le chiavi risultano assenti: la riga non deve dire che non ce ne sono.
  val unknown = when {
    status == ProviderKeysStatus.Unreadable -> unreadable
    saved == null -> ""
    else -> null
  }
  val resources = LocalResources.current
  val haptics = rememberFluidHaptics()
  val notifications = LocalFluidNotificationHostState.current
  // In un compito suo: `show` aspetta che la card compaia, e il tasto non deve restare al lavoro per questo.
  fun tell(id: String, title: String, message: Int) {
    val card = FluidNotification(id = id, title = title, message = resources.getString(message), tone = FluidNotificationTone.Error)
    scope.launch { notifications?.show(card) }
  }

  FluidScreen(title = stringResource(R.string.prov_title), onBack = onBack) {
    if (status != ProviderKeysStatus.Ready) {
      item(key = "keys-trouble") {
        KeysTroubleGroup(
          status = status,
          onRetry = deps.providerKeys::retry,
          onRemoveAll = { removingAll = true },
          onUnderstood = { scope.launch { deps.providerKeys.acknowledgeDamage() } },
        )
      }
    }
    item { FluidSectionHeader(title = stringResource(R.string.prov_keys)) }
    item {
      TutorialSlot(screen = TutorialScreen.PROVIDERS)
      FluidListGroup(modifier = Modifier.fluidTutorialAnchor("providers_keys")) {
        ProviderRegistry.all.filter { it.requiresKey }.forEachIndexed { index, descriptor ->
          if (index > 0) FluidListDivider()
          KeyRow(
            label = descriptor.label,
            why = stringResource(descriptor.whyRes),
            saved = keys[descriptor.id] != null,
            unknown = unknown,
            onSave = { key ->
              try {
                deps.providerKeys.set(descriptor.id, key)
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                // Il tasto dice da solo che non e' riuscito (e vibra), ma per un secondo: qui resta scritto.
                tell("provider-key-save-${descriptor.id}", descriptor.label, R.string.prov_key_not_saved)
                throw error
              }
            },
            onRequestRemove = { removingProvider = descriptor },
          )
        }
      }
    }
    item {
      FluidSectionFootnote(text = stringResource(R.string.prov_keys_note))
    }

    item { FluidSectionHeader(title = stringResource(R.string.prov_constellation)) }
    item {
      FluidListGroup {
        // Quelli che rispondono davvero: chi vuole una chiave ci entra quando la chiave c'e'.
        ProviderRegistry.all.filter { !it.requiresKey || keys[it.id] != null }.forEachIndexed { index, descriptor ->
          if (index > 0) FluidListDivider()
          FluidListRow(title = descriptor.label, subtitle = stringResource(descriptor.whyRes))
        }
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.prov_override)) }
    item {
      FluidListGroup {
        val chosen = onlyProvider
        if (chosen == null) {
          FluidListRow(
            title = stringResource(R.string.prov_full_fusion),
            subtitle = stringResource(R.string.prov_full_fusion_desc),
          )
        } else {
          FluidListRow(
            title = stringResource(R.string.prov_only, ProviderRegistry.all.firstOrNull { it.id == chosen }?.label ?: chosen),
            subtitle = stringResource(R.string.prov_only_desc),
            labels = {
              FluidButton(
                text = stringResource(R.string.prov_back_to_fusion),
                style = FluidButtonStyle.Tinted,
                onClick = { scope.launch { deps.fusionSettings.setOnlyProvider(null) } },
              )
            },
          )
        }
      }
    }
  }

  val removeLabel = stringResource(R.string.common_remove)
  FluidConfirmationDialog(
    visible = removingAll,
    onDismissRequest = { removingAll = false },
    title = stringResource(R.string.prov_keys_closed_confirm),
    actions = listOf(
      FluidAlertAction(
        label = removeLabel,
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = {
          scope.launch {
            try {
              deps.providerKeys.startOver()
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (error: Exception) {
              haptics.play(FluidHapticEvent.Error)
              tell("provider-keys-start-over", resources.getString(R.string.prov_keys), R.string.prov_keys_not_removed)
            }
          }
        },
      ),
    ),
  )
  FluidConfirmationDialog(
    item = removingProvider,
    onDismissRequest = { removingProvider = null },
    title = { descriptor -> resources.getString(R.string.prov_remove_key_confirm, descriptor.label) },
    actions = { descriptor ->
      listOf(
        FluidAlertAction(
          label = removeLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            scope.launch {
              try {
                withContext(NonCancellable) { deps.providerKeys.set(descriptor.id, null) }
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (error: Exception) {
                haptics.play(FluidHapticEvent.Error)
                tell("provider-key-remove-${descriptor.id}", descriptor.label, R.string.prov_key_not_removed)
              }
            }
          },
        ),
      )
    },
  )
}

/**
 * Che cosa e' successo alle chiavi salvate (2.2.1), in cima alla pagina: se adesso non si aprono si riprova da soli, e
 * toglierle lo decide solo la persona; se il file era rovinato, vanno reinserite.
 */
@Composable
internal fun KeysTroubleGroup(
  status: ProviderKeysStatus,
  onRetry: () -> Unit,
  onRemoveAll: () -> Unit,
  onUnderstood: () -> Unit,
) {
  FluidListGroup {
    when (status) {
      ProviderKeysStatus.Ready -> Unit
      ProviderKeysStatus.Unreadable, ProviderKeysStatus.Unwritable -> KeysTrouble(
        title = stringResource(if (status == ProviderKeysStatus.Unreadable) R.string.prov_keys_closed_title else R.string.prov_keys_refused_title),
        text = stringResource(if (status == ProviderKeysStatus.Unreadable) R.string.prov_keys_closed_desc else R.string.prov_keys_refused_desc),
      ) {
        FluidButton(text = stringResource(R.string.common_retry), style = FluidButtonStyle.Tinted, onClick = onRetry)
        FluidButton(text = stringResource(R.string.prov_keys_closed_remove), style = FluidButtonStyle.Plain, onClick = onRemoveAll)
      }
      ProviderKeysStatus.Damaged -> KeysTrouble(
        title = stringResource(R.string.prov_keys_lost_title),
        text = stringResource(R.string.prov_keys_lost_desc),
      ) {
        FluidButton(text = stringResource(R.string.tut_ok), style = FluidButtonStyle.Tinted, onClick = onUnderstood)
      }
    }
  }
}

/** Prima che cosa e' successo, poi i tasti: «Rimuovi le chiavi» non si tocca prima di averlo letto. */
@Composable
private fun KeysTrouble(title: String, text: String, actions: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth()) {
    FluidListRow(title = title, subtitle = text)
    FlowRow(
      modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { actions() }
  }
}

@Composable
internal fun KeyRow(
  label: String,
  why: String,
  saved: Boolean,
  onSave: suspend (String) -> Unit,
  onRequestRemove: () -> Unit,
  /** Che cosa scrivere nel campo quando non si sa se la chiave c'e'; null = lo dice [saved]. */
  unknown: String? = null,
) {
  var input by remember { mutableStateOf("") }
  val saveRunner = rememberFluidActionRunner(preset = FluidActionPreset.Save)
  val saveLabel = stringResource(R.string.common_save)
  val saving = saveRunner.isRunning
  val showSaveAction = input.isNotBlank() || saveRunner.state != FluidActionState.Idle

  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
    Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.padding(4.dp))
    val field: @Composable (Modifier) -> Unit = { fieldModifier ->
      FluidTextField(
        value = input,
        onValueChange = { if (!saving) input = it.trim() },
        placeholder = when {
          saved -> stringResource(R.string.prov_key_saved)
          unknown != null -> unknown
          else -> stringResource(R.string.prov_paste_key)
        },
        // I puntini e l'occhio sono dell'engine: parte nascosto a ogni apertura e non ricorda di essere stato mostrato.
        secret = true,
        enabled = !saving,
        modifier = fieldModifier,
      )
    }
    val action: @Composable () -> Unit = {
      if (showSaveAction) {
        FluidDropletActionButton(
          preset = FluidActionPreset.Save,
          state = saveRunner.state,
          label = saveLabel,
          icon = FluidIcons.Save,
          size = FluidGlassSize.Compact,
          resetAfterMillis = 1_200L,
          onReset = { saveRunner.reset() },
          onClick = {
            val candidate = input.trim()
            if (candidate.isNotBlank()) {
              saveRunner.run {
                // Completa la scrittura cifrata sul vault anche se la riga esce dal viewport durante lo scorrimento.
                withContext(NonCancellable) { onSave(candidate) }
                if (input == candidate) input = ""
              }
            }
          },
        )
      } else if (saved) {
        FluidButton(
          text = stringResource(R.string.common_remove),
          style = FluidButtonStyle.Plain,
          onClick = onRequestRemove,
        )
      }
    }
    // Col testo grande il tasto accanto lascerebbe al campo mezza parola: va sotto.
    if (LocalDensity.current.fontScale > 1.3f) {
      field(Modifier.fillMaxWidth())
      action()
    } else {
      Row(verticalAlignment = Alignment.CenterVertically) {
        field(Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        action()
      }
    }
  }
}
