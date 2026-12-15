package dev.pampa.fluidweather.wear

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onPreRotaryScrollEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.wear.components.FluidEdgeLevelArc
import dev.antigravity.fluidengine.wear.components.FluidWearList
import dev.antigravity.fluidengine.wear.components.FluidWearListScope
import dev.antigravity.fluidengine.wear.theme.FluidWearDimens
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** FW-22: con R39 basta delegare questo metodo a FluidWearList(onRefresh = …). */
internal interface RefreshList {
  @Composable fun Content(
    label: String,
    timePattern: String,
    onRefresh: () -> Unit,
    content: FluidWearListScope.() -> Unit,
  )
}

internal object R38RefreshList : RefreshList {
  @Composable override fun Content(
    label: String,
    timePattern: String,
    onRefresh: () -> Unit,
    content: FluidWearListScope.() -> Unit,
  ) {
    val context = LocalContext.current
    val threshold = with(LocalDensity.current) { FluidWearDimens.DiscMedium.toPx() }
    val pull = remember(threshold, context) {
      PullGesture(threshold, context.packageManager.hasSystemFeature("android.hardware.rotaryencoder.lowres"))
    }
    val edge = remember { ListStart() }
    val haptics = rememberFluidHaptics()
    val callback by rememberUpdatedState(onRefresh)
    val scope = rememberCoroutineScope()
    var rotaryRelease by remember { mutableStateOf<Job?>(null) }

    fun release() {
      if (pull.release()) {
        haptics.play(FluidHapticEvent.Threshold)
        callback()
      }
    }

    val gestures = Modifier
      .semantics {
        contentDescription = context.getString(R.string.app_name)
        customActions = listOf(CustomAccessibilityAction(label) { callback(); true })
      }
      .onPreRotaryScrollEvent { event ->
        rotaryRelease?.cancel()
        val handled = pull.rotate(event.verticalScrollPixels, edge.atTop)
        rotaryRelease = scope.launch {
          // La corona non ha un evento UP. Una pausa conclude il gesto.
          delay(300)
          release()
        }
        handled
      }
      .pointerInput(pull) {
        awaitEachGesture {
          val start = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
          rotaryRelease?.cancel()
          pull.cancel()
          if (!edge.atTop) return@awaitEachGesture
          var dragging = false
          var lastY = start.position.y
          while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.singleOrNull()
            if (change == null || change.id != start.id || change.isConsumed) {
              pull.cancel()
              break
            }
            if (!change.pressed) {
              if (dragging) change.consume()
              release()
              break
            }
            if (!dragging) {
              val delta = change.position - start.position
              val slop = viewConfiguration.touchSlop
              if (abs(delta.x) > slop || delta.y < -slop || !edge.atTop) break
              if (delta.y <= slop) continue
              dragging = true
              lastY += slop
            }
            pull.drag(change.position.y - lastY)
            lastY = change.position.y
            change.consume()
          }
        }
      }

    val extra = FluidWearDimens.TransportGap * (LocalDensity.current.fontScale - 1f).coerceAtLeast(0f)
    AppScaffold(timeText = {
      if (edge.atTop) TimeText(timeSource = TimeTextDefaults.rememberTimeSource(timePattern))
    }) {
      FluidWearList(title = null, modifier = gestures) {
        // R38 non espone lo stato della colonna. Il riferimento usa il margine reale del suo scaffold.
        item("pull-start") {
          DisposableEffect(edge) { onDispose { edge.atTop = false } }
          Spacer(Modifier.fillMaxWidth().height(FluidWearDimens.RingInset + extra)
            .onGloballyPositioned { edge.observe(it.positionInRoot().y) })
        }
        content()
      }
    }
    PullArc(pull)
  }
}

/** Solo l'arco osserva il livello durante il gesto. Il resto della lista rimane fermo. */
@Composable
private fun PullArc(pull: PullGesture) {
  val progress = pull.progress
  if (progress > 0f) FluidEdgeLevelArc(level = progress, startAngle = -154f, sweepAngle = 36f)
}

private class ListStart {
  private var top = Float.NEGATIVE_INFINITY
  var atTop by mutableStateOf(false)

  fun observe(y: Float) {
    top = maxOf(top, y)
    atTop = y >= top - 1f
  }
}
