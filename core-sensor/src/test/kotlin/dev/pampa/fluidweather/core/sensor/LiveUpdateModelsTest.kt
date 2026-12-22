package dev.pampa.fluidweather.core.sensor

import android.content.Intent
import dev.antigravity.fluidengine.foundation.live.FluidLiveOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdateModelsTest {

  @Test
  fun calibrationLiveUpdateIsUserPromotableWithRealignedCountdownAndCancelAction() {
    var cancelled = false
    val now = 100_000L
    val update = buildCalibrationLiveUpdate(
      progress = CalibrationController.Progress(completedSeconds = 150, totalSeconds = 600),
      nowElapsedMillis = now,
      title = "Taratura del barometro in corso",
      runningText = "2:30 di 10:00",
      waitingText = "In attesa di un momento fermo",
      cancelLabel = "Annulla",
      onCancel = { cancelled = true },
    )

    assertEquals(CALIBRATION_LIVE_ID, update.id)
    assertEquals(FluidLiveOrigin.User, update.origin)
    assertTrue(update.wantsPromotion)
    assertEquals(25, update.percent)
    assertEquals("2:30 di 10:00", update.text)
    assertNotNull(update.time)
    assertTrue(update.time!!.countsDown)
    // Ancora riallineata ai 450 s residui veri, non all'avvio del servizio.
    assertEquals(now + 450_000L, update.time!!.anchorMillis)
    assertEquals(CALIBRATION_OPEN_URI, update.open)
    assertEquals(1, update.actions.size)
    assertTrue(update.actions.first().destructive)
    update.actions.first().onClick()
    assertTrue(cancelled)
  }

  @Test
  fun calibrationEstimationPhaseDropsCountdownToPreventNegativeTimer() {
    val update = buildCalibrationLiveUpdate(
      progress = CalibrationController.Progress(completedSeconds = 600, totalSeconds = 600),
      nowElapsedMillis = 700_000L,
      title = "Taratura del barometro in corso",
      runningText = "10:00 di 10:00",
      waitingText = "In attesa di un momento fermo",
      cancelLabel = "Annulla",
      onCancel = {},
    )

    assertTrue(update.wantsPromotion)
    assertEquals(100, update.percent)
    assertNull(update.time)
    assertFalse(update.indeterminate)
  }

  @Test
  fun calibrationWaitingForStillnessBecomesIndeterminateWithoutCountdown() {
    val update = buildCalibrationLiveUpdate(
      progress = CalibrationController.Progress(
        completedSeconds = 30,
        totalSeconds = 60,
        waitingForStillness = true,
      ),
      nowElapsedMillis = 500_000L,
      title = "Taratura del barometro in corso",
      runningText = "0:30 di 1:00",
      waitingText = "In attesa di un momento fermo",
      cancelLabel = "Annulla",
      onCancel = {},
    )

    assertTrue(update.wantsPromotion)
    assertEquals("In attesa di un momento fermo", update.text)
    assertNull(update.progress)
    assertNull(update.time)
    assertTrue(update.indeterminate)
  }

  @Test
  fun surveillanceLiveUpdateNeverRequestsPromotionAndUsesElapsedChronometer() {
    var stopped = false
    val update = buildSurveillanceLiveUpdate(
      startedAtElapsedMillis = 12_345L,
      title = "Sorveglianza barometrica attiva",
      text = "La pressione sta cambiando in fretta",
      stopLabel = "Ferma per ora",
      onStop = { stopped = true },
    )

    assertEquals(SURVEILLANCE_LIVE_ID, update.id)
    assertEquals(FluidLiveOrigin.Others, update.origin)
    assertFalse(update.wantsPromotion)
    assertNull(update.progress)
    assertFalse(update.indeterminate)
    assertNotNull(update.time)
    assertFalse(update.time!!.countsDown)
    assertTrue(update.time!!.running)
    assertEquals(SURVEILLANCE_OPEN_URI, update.open)
    assertEquals(1, update.actions.size)
    update.actions.first().onClick()
    assertTrue(stopped)
  }

  @Test
  fun surveillanceSnoozeSuppressesImmediateRestartUntilExpiry() {
    assertTrue(SurveillanceSnooze.isSnoozedUntil(untilMillis = 10_000L, nowMillis = 9_999L))
    assertFalse(SurveillanceSnooze.isSnoozedUntil(untilMillis = 10_000L, nowMillis = 10_000L))
    assertFalse(SurveillanceSnooze.isSnoozedUntil(untilMillis = 0L, nowMillis = 10_000L))
    // Fermata col telefono avanti di un anno: rimessa l'ora, la sorveglianza non resta zitta fino ad allora.
    assertTrue(SurveillanceSnooze.isSnoozedUntil(SurveillanceSnooze.DEFAULT_DURATION_MILLIS, nowMillis = 0L))
    assertFalse(SurveillanceSnooze.isSnoozedUntil(365L * 24 * 3_600_000L, nowMillis = 0L))
  }

  @Test
  fun bootReceiverMatchesBootUpdateAndExactAlarmGrant() {
    assertTrue(BootReceiver.isRearmAction(Intent.ACTION_BOOT_COMPLETED))
    assertTrue(BootReceiver.isRearmAction(Intent.ACTION_MY_PACKAGE_REPLACED))
    assertTrue(BootReceiver.isRearmAction("android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"))
    assertTrue(BootReceiver.isRearmAction(Intent.ACTION_TIME_CHANGED))
    assertFalse(BootReceiver.isRearmAction(Intent.ACTION_TIMEZONE_CHANGED))
    assertFalse(BootReceiver.isRearmAction(null))
  }
}
