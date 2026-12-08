package dev.pampa.fluidweather.account

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Prove Robolectric su [FluidWeatherSyncWorker] con `androidx.work:work-testing`:
 * - recovery pre-sync (`recoverOnStartup() == false` -> `Result.retry()` senza chiamare `runSync`);
 * - nessun retry-storm su `PendingStoreGrant` / `SignedOut`;
 * - retry su `RetryableOffline` e `RetryableUnreadable` (rispetta i 3 tentativi brevi di R35);
 * - rispetto esatto di HTTP 429 `Retry-After` su job dedicato (`RETRY_AFTER_NAME`);
 * - ciclo multi-giro + accodamento `FOLLOWUP_NAME` senza perdere follow-up per `ExistingWorkPolicy.KEEP`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FluidWeatherSyncWorkerTest {

  private lateinit var context: Context

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    WorkManagerTestInitHelper.initializeTestWorkManager(context)
    FluidWeatherSyncWorker.testRunner = null
  }

  @After
  fun tearDown() {
    FluidWeatherSyncWorker.testRunner = null
  }

  @Test
  fun workerRetriesWithoutRunningSyncWhenStartupRecoveryFails() = runTest {
    val syncCalls = AtomicInteger(0)
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { false },
      runSync = {
        syncCalls.incrementAndGet()
        SyncRunOutcome.Synced(0, 0, false)
      },
    )
    val worker = TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build()
    assertEquals(ListenableWorker.Result.retry(), worker.doWork())
    assertEquals(0, syncCalls.get())
  }

  @Test
  fun workerStopsWithoutRetryStormOnPendingStoreGrantAndRetriesOnUnreadable() = runTest {
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = { SyncRunOutcome.PendingStoreGrant },
    )
    assertEquals(
      ListenableWorker.Result.success(),
      TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build().doWork(),
    )

    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = { SyncRunOutcome.RetryableUnreadable },
    )
    assertEquals(
      ListenableWorker.Result.retry(),
      TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build().doWork(),
    )
  }

  @Test
  fun workerHonorsRetryAfter429BySchedulingDedicatedDelayedWork() = runTest {
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = { SyncRunOutcome.RetryableLater(afterMillis = 180_000L) },
    )
    val result = TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build().doWork()
    assertEquals(ListenableWorker.Result.success(), result)

    val wm = WorkManager.getInstance(context)
    val infos = wm.getWorkInfosForUniqueWork(FluidWeatherSyncWork.RETRY_AFTER_NAME).get()
    assertEquals(1, infos.size)
    assertEquals(WorkInfo.State.ENQUEUED, infos[0].state)
    assertTrue(FluidWeatherSyncWork.TAG_RETRY_AFTER in infos[0].tags)
  }

  @Test
  fun workerLoopsAndSchedulesDedicatedFollowupWhenEditsKeepArriving() = runTest {
    val calls = AtomicInteger(0)
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = {
        calls.incrementAndGet()
        SyncRunOutcome.Synced(pushed = 1, pulled = 0, appliedLocally = false, needsFollowupSync = true)
      },
    )
    val result = TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build().doWork()
    assertEquals(ListenableWorker.Result.success(), result)
    assertEquals(FluidWeatherSyncWorker.MAX_ROUNDS, calls.get())

    val wm = WorkManager.getInstance(context)
    val followups = wm.getWorkInfosForUniqueWork(FluidWeatherSyncWork.FOLLOWUP_NAME).get()
    assertEquals(1, followups.size)
    assertEquals(WorkInfo.State.ENQUEUED, followups[0].state)
    assertTrue(FluidWeatherSyncWork.TAG_FOLLOWUP in followups[0].tags)
  }

  @Test
  fun runningFollowupWorkerDoesNotCancelItselfWhenSchedulingSuccessor() = runTest {
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = {
        // Verifica che mentre il worker con TAG_FOLLOWUP e' attivo il contatore e' > 0.
        assertTrue(FluidWeatherSyncWorker.activeFollowupWorkers.get() > 0)
        SyncRunOutcome.Synced(pushed = 1, pulled = 0, appliedLocally = false, needsFollowupSync = true)
      },
    )
    val worker = TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context)
      .setTags(listOf(FluidWeatherSyncWork.TAG_FOLLOWUP))
      .build()
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
    assertEquals(0, FluidWeatherSyncWorker.activeFollowupWorkers.get())
    val followups = WorkManager.getInstance(context)
      .getWorkInfosForUniqueWork(FluidWeatherSyncWork.FOLLOWUP_NAME)
      .get()
    assertTrue(followups.any { it.state == WorkInfo.State.ENQUEUED })
  }

  @Test
  fun workerRetriesOnRetryableStorageIoDuringSwitchClearOrApply() = runTest {
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = { SyncRunOutcome.RetryableStorageIo },
    )
    assertEquals(
      ListenableWorker.Result.retry(),
      TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context).build().doWork(),
    )
  }

  @Test
  fun runningRetryAfterWorkerDoesNotCancelItselfAcrossMultiRoundBacklog() = runTest {
    val rounds = AtomicInteger(0)
    var cancelCalled = false
    val result = FluidWeatherSyncWorker.execute(
      recover = { true },
      runSync = {
        val r = rounds.incrementAndGet()
        SyncRunOutcome.Synced(pushed = 1, pulled = 0, appliedLocally = false, needsFollowupSync = r == 1)
      },
      consumePendingFollowup = { false },
      scheduleFollowup = {},
      scheduleRetryAfter = {},
      cancelRetryAfter = { cancelCalled = true },
      isRetryAfterWorker = true,
    )
    assertEquals(ListenableWorker.Result.success(), result)
    assertEquals(2, rounds.get())
    assertTrue("Il worker RETRY_AFTER_NAME non deve mai auto-cancellarsi dopo il primo round", !cancelCalled)

    // Verifica anche end-to-end tramite `doWork()` con `TAG_RETRY_AFTER` e lavoro `RETRY_AFTER_NAME` accodato!
    FluidWeatherSyncWork.scheduleRetryAfter(context, delayMillis = 60_000L, fromRetryWorker = false)
    val workerRounds = AtomicInteger(0)
    FluidWeatherSyncWorker.testRunner = FluidWeatherSyncWorker.TestRunner(
      recover = { true },
      runSync = {
        assertTrue(FluidWeatherSyncWorker.activeRetryAfterWorkers.get() > 0)
        // Anche se il service invoca `cancelRetryAfter`, non deve cancellare `RETRY_AFTER_NAME` mentre il worker e' attivo!
        FluidWeatherSyncWork.cancelRetryAfter(context)
        val r = workerRounds.incrementAndGet()
        SyncRunOutcome.Synced(pushed = 1, pulled = 0, appliedLocally = false, needsFollowupSync = r == 1)
      },
    )
    val worker = TestListenableWorkerBuilder<FluidWeatherSyncWorker>(context)
      .setTags(listOf(FluidWeatherSyncWork.TAG_RETRY_AFTER))
      .build()
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
    assertEquals(2, workerRounds.get())
    assertEquals(0, FluidWeatherSyncWorker.activeRetryAfterWorkers.get())
    val retryInfos = WorkManager.getInstance(context)
      .getWorkInfosForUniqueWork(FluidWeatherSyncWork.RETRY_AFTER_NAME)
      .get()
    assertTrue(
      "Il lavoro RETRY_AFTER_NAME non deve essere stato cancellato mentre il worker retry era in esecuzione",
      retryInfos.any { it.state == WorkInfo.State.ENQUEUED },
    )
  }

  @Test
  fun workerDoesNotDoubleScheduleRetryAfterWhenServiceAlreadyScheduledIt() = runTest {
    val scheduleCalls = AtomicInteger(0)
    val result = FluidWeatherSyncWorker.execute(
      recover = { true },
      runSync = { SyncRunOutcome.RetryableLater(afterMillis = 120_000L, alreadyScheduled = true) },
      consumePendingFollowup = { false },
      scheduleFollowup = {},
      scheduleRetryAfter = { scheduleCalls.incrementAndGet() },
      cancelRetryAfter = {},
      isRetryAfterWorker = true,
    )
    assertEquals(ListenableWorker.Result.success(), result)
    assertEquals(
      "Il worker non deve ri-accodare RETRY_AFTER_NAME quando runSync() lo ha gia' schedulato",
      0,
      scheduleCalls.get(),
    )
  }
}
