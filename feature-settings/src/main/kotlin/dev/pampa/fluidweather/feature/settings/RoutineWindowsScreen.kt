package dev.pampa.fluidweather.feature.settings

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionPreset
import dev.antigravity.fluidengine.ui.fluid.action.FluidActionState
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.*
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import dev.pampa.fluidweather.core.model.RoutineWindow
import dev.pampa.fluidweather.core.ui.GlassSettleMillis
import dev.pampa.fluidweather.core.ui.rememberTouchExploration
import dev.pampa.fluidweather.strings.*
import dev.pampa.fluidweather.strings.R
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Lo stesso vetro per «+» e per la spunta: cosi' uno diventa l'altra. */
private const val MainActionId = "routine_main"

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineWindowsScreen(store: RoutineWindowStore, onBack: () -> Unit) {
  val locale = LocalConfiguration.current.locales[0]
  val scope = rememberCoroutineScope()
  var windows by remember(store) { mutableStateOf<List<RoutineWindow>?>(null) }
  var readError by remember(store) { mutableStateOf(false) }
  var editingId by rememberSaveable { mutableStateOf<String?>(null) }
  var existing by rememberSaveable { mutableStateOf(false) }
  var existingName by rememberSaveable { mutableStateOf("") }
  var name by rememberSaveable { mutableStateOf("") }
  var days by rememberSaveable { mutableIntStateOf(0) }
  var start by rememberSaveable { mutableIntStateOf(-1) }
  var end by rememberSaveable { mutableIntStateOf(-1) }
  var invalid by rememberSaveable { mutableStateOf(false) }
  var writeError by rememberSaveable { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf(false) }
  var confirmDelete by rememberSaveable { mutableStateOf(false) }
  var pickingStart by rememberSaveable { mutableStateOf<Boolean?>(null) }

  val listState = rememberLazyListState()
  val haptics = rememberFluidHaptics()
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion

  // La barra cambia sotto il dito: il secondo di due tocchi svelti su «+» cadrebbe su Salva, quello su Salva aprirebbe un
  // momento nuovo e quello sulla X uscirebbe dalla pagina. Dopo ogni cambio questi tre aspettano che il vetro sia arrivato.
  val barChangedAt = remember { longArrayOf(-GlassSettleMillis) }
  fun show(id: String?) {
    editingId = id
    barChangedAt[0] = SystemClock.uptimeMillis()
  }
  // Con TalkBack la barra risponde subito: un doppio tocco va a quello che ha appena letto, non a un tasto arrivato sotto il dito.
  val touchExploration = rememberTouchExploration()
  fun fromBar(action: () -> Unit) {
    if (!busy && (touchExploration || SystemClock.uptimeMillis() - barChangedAt[0] >= GlassSettleMillis)) action()
  }

  BackHandler(enabled = editingId != null && !confirmDelete && pickingStart == null) {
    if (!busy) show(null)
  }
  LaunchedEffect(store) {
    try { store.windows.collect { windows = it; readError = false } }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { readError = true }
  }
  fun edit(window: RoutineWindow?) {
    show(window?.id ?: UUID.randomUUID().toString())
    existing = window != null
    existingName = window?.name.orEmpty()
    name = window?.name.orEmpty()
    days = window?.daysOfWeek?.fold(0) { mask, day -> mask or (1 shl (day.value - 1)) } ?: 0
    start = window?.start?.let { it.hour * 60 + it.minute } ?: -1
    end = window?.end?.let { it.hour * 60 + it.minute } ?: -1
    invalid = false
    writeError = false
    confirmDelete = false
    pickingStart = null
  }
  fun showProblem() {
    haptics.play(FluidHapticEvent.Reject)
    scope.launch { if (reducedMotion) listState.scrollToItem(0) else listState.animateScrollToItem(0) }
  }
  fun change(remove: Boolean) {
    val id = editingId ?: return
    val rule = validatedRoutine(id, name, days, start, end)
    if (!remove && rule == null) { invalid = true; showProblem(); return }
    invalid = false
    busy = true
    deleting = remove
    writeError = false
    scope.launch {
      try {
        if (remove) store.remove(id) else store.upsert(requireNotNull(rule))
        show(null)
      } catch (cancelled: CancellationException) { throw cancelled }
      catch (_: Exception) { writeError = true; showProblem() }
      finally {
        busy = false
        deleting = false
      }
    }
  }

  val addLabel = stringResource(R.string.routines_add)
  val saveLabel = stringResource(R.string.routines_save)
  val deleteLabel = stringResource(R.string.routines_delete)
  val startLabel = stringResource(R.string.routines_start)
  val endLabel = stringResource(R.string.routines_end)
  val saveActionState = if (busy && !deleting) FluidActionState.Working() else FluidActionState.Idle

  FluidScreen(
    title = stringResource(R.string.routines_title),
    listState = listState,
    onBack = {
      if (editingId == null) fromBar(onBack) else if (!busy) show(null)
    },
    toolbar = {
      if (editingId != null) {
        close(onClick = { if (!busy) show(null) })
        if (existing) {
          button(
            id = "delete_routine",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            role = FluidButtonRole.Destructive,
            enabled = !busy,
            onClick = { confirmDelete = true },
          )
        }
        confirm(
          onClick = { fromBar { change(false) } },
          label = saveLabel,
          id = MainActionId,
          enabled = !busy,
          action = FluidActionPreset.Save,
          state = saveActionState,
        )
      } else if (windows != null && !readError) {
        primary(
          id = MainActionId,
          icon = FluidIcons.Add,
          label = addLabel,
          onClick = { fromBar { edit(null) } },
        )
      }
    },
  ) {
    // Chiavi ferme: quando l'errore entra in cima il campo del nome resta lui, col fuoco e la tastiera.
    item(key = "routine_description") { Text(stringResource(R.string.routines_description), style = MaterialTheme.typography.bodyMedium) }
    if (readError) item { Text(stringResource(R.string.routines_read_error), color = MaterialTheme.colorScheme.error) }
    if (editingId != null) {
      // Si salva dalla barra, in alto: l'errore sta in cima, dove si torna, e TalkBack lo dice da se'.
      val problem = if (invalid) R.string.routines_invalid else if (writeError) R.string.routines_error else null
      if (problem != null) item(key = "routine_problem") {
        Text(
          stringResource(problem),
          color = MaterialTheme.colorScheme.error,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
      }
      item(key = "routine_name") {
        FluidTextField(
          value = name,
          onValueChange = { name = it },
          label = stringResource(R.string.routines_name),
          enabled = !busy,
          modifier = Modifier.fillMaxWidth(),
          isError = invalid && name.isBlank(),
        )
      }
      item(key = "routine_days") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(stringResource(R.string.routines_days), style = MaterialTheme.typography.titleSmall)
          FluidListGroup {
            FlowRow(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              DayOfWeek.entries.forEach { day ->
                val bit = 1 shl (day.value - 1)
                val checked = days and bit != 0
                FluidCheckbox(
                  checked = checked,
                  onCheckedChange = { days = if (it) days or bit else days and bit.inv() },
                  label = day.getDisplayName(TextStyle.SHORT, locale),
                  contentDescription = day.getDisplayName(TextStyle.FULL, locale),
                  enabled = !busy,
                )
              }
            }
          }
        }
      }
      item(key = "routine_times") {
        FluidListGroup {
          listOf(true, false).forEachIndexed { index, isStart ->
            if (index > 0) FluidListDivider()
            val value = if (isStart) start else end
            FluidListRow(
              title = if (isStart) startLabel else endLabel,
              subtitle = if (value < 0) stringResource(R.string.routines_choose_time) else TimeFormats.clock(value / 60, value % 60, locale),
              onClick = if (busy) null else ({ pickingStart = isStart }),
            )
          }
        }
      }
      if (start >= 0 && end >= 0 && end < start) item(key = "routine_overnight") { Text(stringResource(R.string.routines_overnight)) }
    } else if (windows != null && !readError) {
      // Le azioni stanno solo nella barra, dove il piu' diventa la spunta e il cestino nasce da lei (Alessio, 2026-12-17).
      // A elenco vuoto resta il tasto per esteso: li' e' l'unica cosa da fare.
      if (windows!!.isEmpty()) {
        item { Text(stringResource(R.string.routines_empty)) }
        item { FluidButton(addLabel, onClick = { edit(null) }, fillWidth = true) }
      }
      windows!!.forEach { window ->
        item(key = window.id) {
          FluidListGroup {
            FluidListRow(
              title = window.name,
              subtitle = routineRuleLabel(window, locale) +
                if (window.crossesMidnight) "\n" + stringResource(R.string.routines_overnight) else "",
              onClick = { edit(window) },
            )
          }
        }
      }
    }
  }

  val activePick = pickingStart
  val activeValue = when (activePick) {
    true -> if (start >= 0) start else 8 * 60
    false -> if (end >= 0) end else (if (start >= 0) (start + 60) % (24 * 60) else 9 * 60)
    null -> 8 * 60
  }
  FluidTimePickerSheet(
    visible = activePick != null,
    title = if (activePick == false) endLabel else startLabel,
    initialHour = activeValue / 60,
    initialMinute = activeValue % 60,
    locale = locale,
    onDismissRequest = { pickingStart = null },
    onConfirm = { hour, minute ->
      if (activePick == true) start = hour * 60 + minute
      else if (activePick == false) end = hour * 60 + minute
    },
  )

  FluidConfirmationDialog(
    visible = confirmDelete && editingId != null && existing,
    onDismissRequest = { confirmDelete = false },
    title = stringResource(R.string.routines_delete_confirm, existingName.ifBlank { name }),
    actions = listOf(
      FluidAlertAction(
        label = deleteLabel,
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = { change(true) },
      ),
    ),
  )
}
