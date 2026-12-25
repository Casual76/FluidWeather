package dev.pampa.fluidweather

import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Il filo di Compose, nuovo: il suo e' uno per tutto il processo, resta legato alla prima prova, e se una lo lascia a meta' non riparte piu'. */
internal fun freshUiDispatcher(): AndroidUiDispatcher = ReflectionHelpers.callConstructor(
  AndroidUiDispatcher::class.java, ClassParameter.from(Choreographer::class.java, Choreographer.getInstance()),
  ClassParameter.from(Handler::class.java, Handler(Looper.getMainLooper())),
)

/** Per `setContent` senza la regola di Compose: chi lo usa gira finche' vive [job]. */
internal fun freshRecomposer(job: CoroutineContext): Recomposer {
  val ui = freshUiDispatcher()
  val main = ui + ui.frameClock
  return Recomposer(main).also { CoroutineScope(main + job).launch(start = CoroutineStart.UNDISPATCHED) { it.runRecomposeAndApplyChanges() } }
}
