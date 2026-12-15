package dev.pampa.fluidweather.wear

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearListenerService
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.pampa.fluidweather.FluidWeatherApp
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking

/** R38 salva e spedisce la ricevuta al ritorno da onEvent. Il giro vive oltre il servizio. */
class WatchPhoneService : FluidWearListenerService() {
  override val role = FluidWearRole.Phone
  private val watch get() = (application as FluidWeatherApp).graph.watch

  // WearableListenerService smista il buffer sul proprio filo, fino alla conferma.
  private var deliveryGeneration = 0L
  override fun sync() = watch.archive.bridge(deliveryGeneration)

  override fun onCapabilityChanged(info: CapabilityInfo) {
    if (info.name == WatchProtocol.CAPABILITY) runBlocking { watch.detect() }
  }

  override fun onDataChanged(dataEvents: DataEventBuffer) {
    deliveryGeneration = watch.archive.generation
    try {
      super.onDataChanged(dataEvents)
    } catch (_: Exception) {
      // Il polso riconsegna in assenza di ricevuta. L'id sopravvive al processo.
    }
  }

  override suspend fun onEvent(event: FluidWearEvent): Boolean =
    watch.archive.accept(event, System.currentTimeMillis(), deliveryGeneration) { id, expiry ->
      val request = OneTimeWorkRequestBuilder<WatchRefreshWorker>()
        .setInputData(workDataOf(EVENT to id, EXPIRY to expiry))
        .apply {
          if (Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        .build()
      WorkManager.getInstance(this)
        .enqueueUniqueWork("watch-refresh-$id", ExistingWorkPolicy.KEEP, request)
        .result.get(10, TimeUnit.SECONDS)
    }
}

private const val EVENT = "event"
private const val EXPIRY = "expiry"

class WatchRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val graph = (applicationContext as? FluidWeatherApp)?.graph ?: return Result.failure()
    val id = inputData.getString(EVENT) ?: return Result.failure()
    if (System.currentTimeMillis() >= inputData.getLong(EXPIRY, 0L)) return Result.success()
    return try {
      if (!graph.recoverStorageOnStartup()) return Result.retry()
      graph.watch.refresh(id)
      Result.success()
    } catch (_: WeatherWipeInvalidatedException) {
      Result.success()
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      Result.retry()
    }
  }
}

internal suspend fun runWatchRefresh(
  archive: WatchArchive,
  id: String,
  clock: () -> Long,
  transport: WatchPayloadTransport,
  refresh: suspend () -> Unit,
) {
  if (archive.pending(id, clock()) && transport.reachable() && archive.pending(id, clock())) refresh()
}
