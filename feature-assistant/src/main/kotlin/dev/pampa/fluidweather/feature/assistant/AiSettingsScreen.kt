package dev.pampa.fluidweather.feature.assistant

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentState
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAriaMark
import dev.antigravity.fluidengine.aiui.aria.FluidAriaState
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.ai.AriaPreferences
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.launch

/** Cosa serve alla pagina Impostazioni → Aria e PampAI. */
class AiSettingsDependencies(
  val assistant: AiAssistant,
  val onOpenDiagnostics: () -> Unit,
)

/**
 * Impostazioni → Aria e PampAI (D-01 PampAI-first, F9.11):
 * - stato del collegamento con PampAI (`AiAssistEntry.of(status)`) e azione contestuale;
 * - permessi di accesso/pagina e preferenza di inclusione della pagina;
 * - riepilogo degli strumenti federati esposti ad Aria;
 * - zero campi per chiavi API, zero selezione modelli locale, zero permesso microfono.
 */
@Composable
fun AiSettingsScreen(deps: AiSettingsDependencies, onBack: () -> Unit) {
  val assistant = deps.assistant
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val language = fluidLanguage()

  val status by assistant.session.status.collectAsState()
  val remoteOn by assistant.remoteEnabled.collectAsState(initial = true)
  val prefs by assistant.preferences.preferences.collectAsState(initial = AriaPreferences())
  var installHint by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(assistant, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      assistant.session.refreshStatus()
    }
  }

  val consentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) {
    scope.launch { assistant.session.refreshStatus() }
  }

  val entry = remember(status, language) { AiAssistEntry.of(status, language.tag) }
  val notAuthorized = status?.error?.code == AiAssistError.NotAuthorized
  val hostFound = status?.hostPackage != null && !notAuthorized

  fun runEntryAction(action: String) {
    when (action) {
      AiAssistEntry.ActionInstall, AiAssistEntry.ActionUpdate -> {
        val intent = assistant.assistClient.installIntent()
        if (intent != null) {
          runCatching { context.startActivity(intent) }
            .onFailure { installHint = AiAssistTexts.installHint(language.tag) }
        } else {
          installHint = AiAssistTexts.installHint(language.tag)
        }
      }
      AiAssistEntry.ActionOpen -> {
        assistant.assistClient.openIntent()?.let { runCatching { context.startActivity(it) } }
      }
    }
  }

  FluidScreen(title = stringResource(R.string.aria_settings_title), onBack = onBack) {
    item(key = "aria-tutorial") {
      TutorialSlot(screen = TutorialScreen.AI)
      Spacer(Modifier.fluidTutorialAnchor("ai_state_group").fillMaxWidth().height(1.dp))
    }

    item(key = "aria-status-header") {
      FluidSectionHeader(title = stringResource(R.string.aria_status_section))
    }

    item(key = "aria-status-card") {
      FluidListGroup {
        Column(
          modifier = Modifier.fillMaxWidth().padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
          ) {
            FluidAriaMark(
              state = when {
                !remoteOn -> FluidAriaState.Idle
                status == null -> FluidAriaState.Thinking
                entry.enabled -> FluidAriaState.Idle
                else -> FluidAriaState.Error
              },
              size = 30.dp,
              animated = remoteOn && entry.enabled,
            )
            Column(Modifier.weight(1f)) {
              Text(
                text = when {
                  !remoteOn -> stringResource(R.string.ai_suspended_remote)
                  status == null -> stringResource(R.string.aria_status_checking)
                  entry.enabled -> stringResource(R.string.aria_status_ready)
                  else -> entry.note ?: stringResource(R.string.aria_status_unavailable)
                },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
              if (remoteOn && entry.enabled) {
                Text(
                  text = stringResource(R.string.aria_status_ready_desc),
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }

          if (remoteOn) {
            when {
              entry.enabled && hostFound -> {
                FluidButton(
                  text = stringResource(R.string.aria_action_open_pampai),
                  style = FluidButtonStyle.Tinted,
                  fillWidth = true,
                  onClick = {
                    assistant.assistClient.openIntent()?.let { runCatching { context.startActivity(it) } }
                  },
                )
              }
              entry.action != null && entry.actionLabel != null -> {
                FluidButton(
                  text = entry.actionLabel!!,
                  style = FluidButtonStyle.Tinted,
                  fillWidth = true,
                  onClick = { runEntryAction(entry.action!!) },
                )
              }
            }
          }
        }
      }
    }

    if (remoteOn && hostFound) {
      item(key = "aria-consent-header") {
        FluidSectionHeader(title = stringResource(R.string.aria_consent_section))
      }
      item(key = "aria-consent-group") {
        FluidListGroup {
          FluidToggleRow(
            title = stringResource(R.string.aria_include_page_default),
            subtitle = stringResource(R.string.aria_include_page_default_desc),
            checked = prefs.includePageByDefault,
            onCheckedChange = { include ->
              scope.launch { assistant.preferences.setIncludePageByDefault(include) }
            },
          )
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.aria_consent_app),
            subtitle = "",
            meta = consentLabel(status?.appConsent),
          )
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.aria_consent_page),
            subtitle = "",
            meta = consentLabel(status?.pageConsent),
          )
          val needsAsk = status?.appConsent == AiAssistConsentState.NotAsked ||
            status?.pageConsent == AiAssistConsentState.NotAsked
          if (needsAsk) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.aria_consent_manage),
              subtitle = "",
              disclosure = true,
              onClick = {
                assistant.assistClient.consentIntent(page = true)?.let { intent ->
                  runCatching { consentLauncher.launch(intent) }
                }
              },
            )
          } else if (hostFound) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.aria_consent_manage_in_pampai),
              subtitle = "",
              disclosure = true,
              onClick = {
                assistant.assistClient.openIntent()?.let { runCatching { context.startActivity(it) } }
              },
            )
          }
        }
      }
    }

    item(key = "aria-tools-header") {
      FluidSectionHeader(title = stringResource(R.string.aria_tools_section))
    }
    item(key = "aria-tools-card") {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.aria_tools_title, assistant.registry.tools.size),
          subtitle = stringResource(R.string.aria_tools_desc),
        )
      }
      FluidSectionFootnote(stringResource(R.string.aria_what_sees_footnote))
    }

    item(key = "aria-diagnostics") {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.diag_title),
          subtitle = stringResource(R.string.ai_diagnostics_link),
          onClick = deps.onOpenDiagnostics,
        )
      }
    }
  }

  FluidGlassSheet(
    visible = installHint != null,
    onDismissRequest = { installHint = null },
    detents = setOf(FluidSheetDetent.Medium),
    paneTitle = stringResource(R.string.aria_settings_title),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text(
        text = stringResource(R.string.aria_settings_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = installHint.orEmpty(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FluidButton(
        text = stringResource(R.string.aria_what_sees_done),
        onClick = { installHint = null },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
      )
    }
  }
}

@Composable
private fun consentLabel(state: AiAssistConsentState?): String = when (state) {
  AiAssistConsentState.Allowed -> stringResource(R.string.aria_consent_allowed)
  AiAssistConsentState.Denied -> stringResource(R.string.aria_consent_denied)
  AiAssistConsentState.NotAsked, null -> stringResource(R.string.aria_consent_not_asked)
}
