package dev.pampa.fluidweather.feature.assistant

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.ai.AriaDiagnosticsRecord
import dev.pampa.fluidweather.strings.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Stato diagnostico in memoria del ponte Aria/PampAI (zero chiavi, zero testi delle domande). */
@Immutable
class AiDiagnosticsData(
  val status: AiAssistStatus?,
  val remoteEnabled: Boolean,
  val exposedToolsCount: Int,
  val requests: List<AriaDiagnosticsRecord>,
)

@Composable
fun rememberAiDiagnostics(assistant: AiAssistant): AiDiagnosticsData {
  val status by assistant.session.status.collectAsState()
  val remoteEnabled by assistant.remoteEnabled.collectAsState(initial = true)
  val requests by assistant.session.diagnostics.collectAsState()
  return AiDiagnosticsData(
    status = status,
    remoteEnabled = remoteEnabled,
    exposedToolsCount = assistant.registry.tools.size,
    requests = requests,
  )
}

private val DIAG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

/** Sezione "Aria e PampAI" della Diagnostica: stato del ponte, protocollo, strumenti e richieste. */
fun LazyListScope.aiDiagnosticsSection(data: AiDiagnosticsData) {
  item(key = "diag-aria-header") {
    FluidSectionHeader(title = stringResource(R.string.diag_ai_section))
  }
  item(key = "diag-aria-status") {
    val language = fluidLanguage()
    val entry = AiAssistEntry.of(data.status, language.tag)
    val stateLabel = when {
      !data.remoteEnabled -> stringResource(R.string.ai_suspended_remote)
      data.status == null -> stringResource(R.string.aria_status_checking)
      entry.enabled -> stringResource(R.string.aria_status_ready)
      else -> entry.note ?: stringResource(R.string.aria_status_unavailable)
    }
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.diag_ai_state),
        subtitle = stateLabel,
        meta = data.status?.protocol?.let { stringResource(R.string.aria_diag_protocol, it) },
      )
      data.status?.hostPackage?.let { host ->
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.aria_diag_host),
          subtitle = host,
        )
      }
      if (data.status?.tasks?.isNotEmpty() == true) {
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.aria_diag_scopes),
          subtitle = buildList {
            addAll(data.status.tasks.sorted())
            if (data.status.tools) add("tools")
            if (data.status.page) add("page")
          }.joinToString(", "),
        )
      }
      FluidListDivider()
      FluidListRow(
        title = stringResource(R.string.aria_diag_tools),
        subtitle = stringResource(R.string.aria_diag_tools_value, data.exposedToolsCount),
      )
    }
  }
  item(key = "diag-aria-recent") {
    FluidListGroup {
      if (data.requests.isEmpty()) {
        FluidListRow(
          title = stringResource(R.string.aria_diag_recent),
          subtitle = stringResource(R.string.aria_diag_none),
        )
      } else {
        data.requests.take(8).forEachIndexed { index, record ->
          if (index > 0) FluidListDivider()
          val time = Instant.ofEpochMilli(record.atMillis).atZone(ZoneId.systemDefault()).format(DIAG_TIME_FMT)
          val scopeTag = stringResource(
            if (record.includedPage) R.string.aria_diag_with_page else R.string.aria_diag_without_page,
          )
          val err = record.errorCode
          FluidListRow(
            title = if (err == null) {
              stringResource(R.string.aria_diag_row_ok, record.stepsCount, record.durationMillis)
            } else {
              stringResource(R.string.aria_diag_row_err, err, record.durationMillis)
            },
            subtitle = "$time · $scopeTag",
          )
        }
      }
    }
  }
}
