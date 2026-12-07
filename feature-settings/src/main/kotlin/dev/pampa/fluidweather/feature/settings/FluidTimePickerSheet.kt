package dev.pampa.fluidweather.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidTimeWheel
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Schedule
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.LocalTime
import java.util.Locale

private val TimePickerDetents: Set<FluidSheetDetent> = setOf(
  FluidSheetDetent.Medium,
  FluidSheetDetent.Large,
)

/**
 * Selettore d'orario nativo Fluid Engine 4.0: [FluidTimeWheel] dentro un [FluidGlassSheet] a detent
 * (con ripiego pulito su [FluidAlert] in assenza di host modale). Sostituisce il vecchio
 * `android.app.TimePickerDialog` di piattaforma sia nelle routine sia nel riepilogo giornaliero.
 *
 * - La bozza sopravvive alla rotazione tramite [TimePickerSession.Saver];
 * - «Conferma» e «Annulla» ignorano tocchi durante l'animazione di uscita (`!visible` o gia' consegnato);
 * - il tasto di conferma dichiara esplicitamente l'orario che verra' salvato (`Conferma · HH:mm`)
 *   e resta disabilitato finche' il dito trascina la ruota, eliminando ogni ambiguita'.
 */
@Composable
internal fun FluidTimePickerSheet(
  visible: Boolean,
  title: String,
  initialHour: Int,
  initialMinute: Int,
  onDismissRequest: () -> Unit,
  onConfirm: (hour: Int, minute: Int) -> Unit,
  locale: Locale = LocalConfiguration.current.locales[0],
) {
  val session = rememberSaveable(saver = TimePickerSession.Saver) { TimePickerSession() }
  session.sync(visible, title, initialHour, initialMinute)

  var wheelTouching by remember { mutableStateOf(false) }

  val currentVisible by rememberUpdatedState(visible)
  val currentConfirm by rememberUpdatedState(onConfirm)
  val currentDismiss by rememberUpdatedState(onDismissRequest)

  LaunchedEffect(visible) {
    if (!visible) wheelTouching = false
  }

  val shownTitle = session.title
  val draft = session.time
  val formattedClock = TimeFormats.clock(draft.hour, draft.minute, locale)
  val use24Hour = TimeFormats.is24Hour(locale)
  val confirmLabel = stringResource(R.string.common_confirm)
  val confirmActionLabel = "$confirmLabel · $formattedClock"
  val cancelLabel = stringResource(R.string.common_cancel)
  val canInteract = visible && !session.delivered

  val wheelModifier = Modifier
    .fillMaxWidth()
    .pointerInput(Unit) {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          wheelTouching = event.changes.any { it.pressed }
        }
      }
    }

  val onConfirmClick: () -> Unit = {
    if (currentVisible && !session.delivered && !wheelTouching) {
      session.delivered = true
      val chosen = session.time
      currentConfirm(chosen.hour, chosen.minute)
      currentDismiss()
    }
  }

  val onCancelClick: () -> Unit = {
    if (currentVisible && !session.delivered) {
      currentDismiss()
    }
  }

  if (LocalFluidGlassModalHostState.current != null) {
    FluidGlassSheet(
      visible = visible,
      onDismissRequest = onCancelClick,
      detents = TimePickerDetents,
      dragIndicator = true,
      paneTitle = shownTitle,
    ) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = shownTitle,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = formattedClock,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
          )
        }
        Spacer(Modifier.height(12.dp))
        Box(wheelModifier) {
          FluidTimeWheel(
            time = draft,
            onTimeChange = { session.time = it },
            use24Hour = use24Hour,
            locale = locale,
            enabled = canInteract,
            modifier = Modifier.fillMaxWidth(),
          )
        }
        Spacer(Modifier.height(16.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          FluidButton(
            text = cancelLabel,
            style = FluidButtonStyle.Plain,
            enabled = canInteract,
            onClick = onCancelClick,
            modifier = Modifier.weight(1f),
          )
          FluidButton(
            text = confirmActionLabel,
            style = FluidButtonStyle.Filled,
            enabled = canInteract && !wheelTouching,
            onClick = onConfirmClick,
            modifier = Modifier.weight(1f),
          )
        }
        Spacer(Modifier.height(8.dp))
      }
    }
  } else if (visible) {
    FluidAlert(
      onDismissRequest = onCancelClick,
      title = shownTitle,
      icon = FluidIcons.Schedule,
      actions = listOf(
        FluidAlertAction(
          label = confirmActionLabel,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = onConfirmClick,
        ),
        FluidAlertAction(label = cancelLabel, onClick = onCancelClick),
      ),
    ) {
      Box(wheelModifier) {
        FluidTimeWheel(
          time = draft,
          onTimeChange = { session.time = it },
          use24Hour = use24Hour,
          locale = locale,
          enabled = canInteract,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
}

/**
 * Sincronizza titolo e ora iniziale al passaggio `false -> true` cosi' il primo fotogramma e' gia'
 * pronto, l'uscita del foglio mantiene l'ultimo orario visibile senza scatti e la rotazione dello
 * schermo conserva la bozza in corso ([Saver]).
 */
internal class TimePickerSession(
  initialWasVisible: Boolean = false,
  initialTitle: String = "",
  initialTime: LocalTime = LocalTime.of(8, 0),
  initialDelivered: Boolean = false,
) {
  private var wasVisible = initialWasVisible
  var title by mutableStateOf(initialTitle)
  var time by mutableStateOf(initialTime)
  var delivered by mutableStateOf(initialDelivered)

  fun sync(visible: Boolean, title: String, initialHour: Int, initialMinute: Int) {
    if (visible && !wasVisible) {
      this.title = title
      this.time = LocalTime.of(initialHour.coerceIn(0, 23), initialMinute.coerceIn(0, 59))
      this.delivered = false
    } else if (visible) {
      this.title = title
    }
    wasVisible = visible
  }

  internal fun saveState(): List<Any> = listOf(wasVisible, title, time.hour, time.minute, delivered)

  companion object {
    internal fun restoreState(saved: List<Any>): TimePickerSession = TimePickerSession(
      initialWasVisible = saved[0] as Boolean,
      initialTitle = saved[1] as String,
      initialTime = LocalTime.of(
        (saved[2] as Int).coerceIn(0, 23),
        (saved[3] as Int).coerceIn(0, 59),
      ),
      initialDelivered = saved[4] as Boolean,
    )

    val Saver: Saver<TimePickerSession, Any> = listSaver(
      save = { it.saveState() },
      restore = { restoreState(it) },
    )
  }
}
