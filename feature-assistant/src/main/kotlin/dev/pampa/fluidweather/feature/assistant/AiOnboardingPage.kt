package dev.pampa.fluidweather.feature.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAriaMark
import dev.antigravity.fluidengine.aiui.aria.FluidAriaState
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.ui.GlassTile
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.strings.R

/**
 * Pagina di introduzione ad Aria nell'onboarding (D-01 PampAI-first):
 * - nessuna chiave API locale e nessun permesso microfono;
 * - mostra lo stato reale di PampAI/Aria con azione opzionale (`Installa PampAI`, `Aggiorna PampAI`,
 *   `Apri PampAI`) senza mai bloccare il proseguimento.
 */
@Composable
fun AiOnboardingPage(assistant: AiAssistant) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val language = fluidLanguage()
  val status by assistant.session.status.collectAsState()
  var inlineInstallHint by remember { mutableStateOf<String?>(null) }

  LaunchedEffect(assistant, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      assistant.session.refreshStatus()
    }
  }

  val entry = remember(status, language) { AiAssistEntry.of(status, language.tag) }
  val white = Color.White
  // Come le altre pagine del primo avvio: sul cielo il bianco pieno sta a 4,5:1, un bianco velato no.
  val shadow = Shadow(color = Color.Black.copy(alpha = 0.35f), blurRadius = 12f)
  val dim = Color.White.copy(alpha = 0.75f)

  Text(stringResource(R.string.onb_step_ai).uppercase(), style = MaterialTheme.typography.labelMedium.copy(shadow = shadow), color = white)
  Spacer(Modifier.height(10.dp))
  FluidAriaMark(state = FluidAriaState.Idle, size = 36.dp)
  Spacer(Modifier.height(10.dp))
  Text(stringResource(R.string.onb_ai_title), style = MaterialTheme.typography.headlineLarge.copy(shadow = shadow), color = white)
  Spacer(Modifier.height(14.dp))
  Text(stringResource(R.string.onb_ai_text), style = MaterialTheme.typography.bodyLarge.copy(shadow = shadow), color = white)
  Spacer(Modifier.height(22.dp))

  GlassTile(
    accent = if (entry.enabled) WeatherColors.Positive else null,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        if (entry.enabled) {
          FluidIcon(FluidIcons.Check, contentDescription = null, tint = WeatherColors.Positive, size = 20.dp)
          Text(stringResource(R.string.aria_onb_ready), style = MaterialTheme.typography.titleSmall, color = white)
        } else {
          Text(
            text = entry.note ?: stringResource(R.string.aria_status_checking),
            style = MaterialTheme.typography.titleSmall,
            color = white,
          )
        }
      }

      val action = entry.action
      val actionLabel = entry.actionLabel
      if (!entry.enabled && action != null && actionLabel != null) {
        FluidButton(
          text = actionLabel,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          onClick = {
            when (action) {
              AiAssistEntry.ActionInstall, AiAssistEntry.ActionUpdate -> {
                val intent = assistant.assistClient.installIntent()
                if (intent != null) {
                  runCatching { context.startActivity(intent) }
                    .onFailure { inlineInstallHint = AiAssistTexts.installHint(language.tag) }
                } else {
                  inlineInstallHint = AiAssistTexts.installHint(language.tag)
                }
              }
              AiAssistEntry.ActionOpen -> {
                assistant.assistClient.openIntent()?.let { runCatching { context.startActivity(it) } }
              }
            }
          },
        )
      }

      inlineInstallHint?.let { hint ->
        Text(text = hint, style = MaterialTheme.typography.bodySmall, color = dim)
      }
    }
  }
}
