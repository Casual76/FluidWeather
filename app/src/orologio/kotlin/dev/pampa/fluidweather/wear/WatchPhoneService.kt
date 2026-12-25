package dev.pampa.fluidweather.wear

import android.content.Context
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEventBuffer
import dev.antigravity.fluidengine.wear.sync.FluidWearEvent
import dev.antigravity.fluidengine.wear.sync.FluidWearListenerService
import dev.antigravity.fluidengine.wear.sync.FluidWearRole
import dev.pampa.fluidweather.AppGraph
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking

/** Il servizio e i lavori ci sono solo dove c'e' l'orologio: li' [AppGraph.watch] e' sempre questo. */
internal val AppGraph.watchPhone: WatchPhone get() = watch as WatchPhone

/** Il ponte salva e spedisce la ricevuta al ritorno da onEvent. Il giro vive oltre il servizio. */
class WatchPhoneService : FluidWearListenerService() {
  override val role = FluidWearRole.Phone
  private val watch get() = (application as WatchRuntime).graph.watchPhone

  // WearableListenerService smista il buffer sul proprio filo, fino alla conferma.
  private var deliveryGeneration = 0L
  override fun sync() = watch.archive.bridge(deliveryGeneration)

  override fun onCapabilityChanged(info: CapabilityInfo) {
    if (info.name == WatchProtocol.CAPABILITY && playServicesAvailable(this)) {
      runBlocking { watch.detect(announced = info.nodes.isNotEmpty()) }
    }
  }

  override fun onDataChanged(dataEvents: DataEventBuffer) {
    if (!playServicesAvailable(this)) return
    deliveryGeneration = watch.archive.generation
    try {
      super.onDataChanged(dataEvents)
    } catch (_: Exception) {
      // Il polso riconsegna in assenza di ricevuta. L'id sopravvive al processo.
    }
  }

  public override suspend fun onEvent(event: FluidWearEvent): Boolean =
    watch.archive.accept(event, System.currentTimeMillis(), deliveryGeneration) { _, _ ->
      val request = OneTimeWorkRequestBuilder<WatchRefreshWorker>()
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
        .apply {
          if (Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        .build()
      WorkManager.getInstance(this)
        .enqueueUniqueWork("watch-refresh", ExistingWorkPolicy.KEEP, request)
        .result.get(10, TimeUnit.SECONDS)
    }
}

class WatchRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val runtime = applicationContext as? WatchRuntime ?: return Result.failure()
    val graph = runtime.graph
    return try {
      // KEEP può aver fuso più tiri. Anche se il primo è scaduto, rispondi all'ultimo.
      val id = graph.watchPhone.archive.latestRequest(System.currentTimeMillis()) ?: return Result.success()
      if (!runtime.ensureStorageRecovered()) return Result.retry()
      graph.watchPhone.refresh(id)
      Result.success()
    } catch (_: WeatherWipeInvalidatedException) {
      Result.success()
    } catch (_: Exception) {
      currentCoroutineContext().ensureActive()
      Result.retry()
    }
  }
}

internal fun scheduleWatchWithdrawal(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
  val request = OneTimeWorkRequestBuilder<WatchWithdrawalWorker>()
    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
    .build()
  WorkManager.getInstance(context).enqueueUniqueWork("watch-withdraw", policy, request)
}

/** Il segnale durevole appartiene all'archivio. Anche dopo un riavvio il lavoro
 * esce senza toccare Play services se qualcun altro ha già completato il ritiro. */
class WatchWithdrawalWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val graph = (applicationContext as? WatchRuntime)?.graph ?: return Result.failure()
    return if (graph.watchPhone.retryWithdrawal()) Result.success() else Result.retry()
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
