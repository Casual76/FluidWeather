package dev.pampa.fluidweather.feature.settings

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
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

private val BadgeOkColor = Color(0xFF2E9A57)
private val BadgeNeededColor = Color(0xFFD9822B)

/** Tutto quello che la categoria "Provider e chiavi" tocca. */
class ProvidersDependencies(
  val providerKeys: ProviderKeysStore,
  val fusionSettings: FusionSettingsStore,
)

/**
 * Provider e chiavi (fase 15, aggiornata a R35): le chiavi dei servizi a registrazione si inseriscono
 * QUI e vivono cifrate in `engine-vault` sul telefono — mai nel codice, mai nei log. La costellazione
 * mostra capsule di stato [FluidGlassBadge]; il salvataggio usa [FluidDropletActionButton] e la
 * rimozione chiede conferma con [FluidConfirmationDialog].
 */
@Composable
fun ProvidersScreen(deps: ProvidersDependencies, onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  val keys by deps.providerKeys.keys.collectAsState(initial = emptyMap())
  val onlyProvider by deps.fusionSettings.onlyProviderId.collectAsState(initial = null)
  var removingProvider by remember { mutableStateOf<ProviderDescriptor?>(null) }

  FluidScreen(title = stringResource(R.string.prov_title), onBack = onBack) {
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
            onSave = { key -> deps.providerKeys.set(descriptor.id, key) },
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
        ProviderRegistry.all.forEachIndexed { index, descriptor ->
          if (index > 0) FluidListDivider()
          val hasKey = keys[descriptor.id] != null
          val (badgeText, badgeColor) = when {
            !descriptor.requiresKey -> stringResource(R.string.prov_keyless) to MaterialTheme.colorScheme.primary
            hasKey -> stringResource(R.string.prov_key_ok) to BadgeOkColor
            else -> stringResource(R.string.prov_key_needed) to BadgeNeededColor
          }
          FluidListRow(
            title = descriptor.label,
            subtitle = stringResource(descriptor.whyRes),
            labels = { FluidGlassBadge(text = badgeText, color = badgeColor) },
          )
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

  val resources = LocalResources.current
  val haptics = rememberFluidHaptics()
  val notifications = LocalFluidNotificationHostState.current
  val removeLabel = stringResource(R.string.common_remove)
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
                notifications?.show(
                  FluidNotification(
                    id = "provider-key-remove-${descriptor.id}",
                    title = descriptor.label,
                    message = resources.getString(R.string.common_error, error.message ?: ""),
                    tone = FluidNotificationTone.Error,
                  ),
                )
              }
            }
          },
        ),
      )
    },
  )
}

@Composable
internal fun KeyRow(
  label: String,
  why: String,
  saved: Boolean,
  onSave: suspend (String) -> Unit,
  onRequestRemove: () -> Unit,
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
        placeholder = if (saved) stringResource(R.string.prov_key_saved) else stringResource(R.string.prov_paste_key),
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
