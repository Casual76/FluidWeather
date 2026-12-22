package dev.pampa.fluidweather.core.data

import android.app.Application
import androidx.room.Room
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NowcastIssueRecord
import dev.pampa.fluidweather.core.model.NowcastOutcomeRecord
import dev.pampa.fluidweather.core.model.LastFix
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.PendingCalibrationBurst
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.core.model.VerificationSemantics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * P1 · Le righe «del futuro», archivio per archivio. Le ha scritte il telefono quando era avanti di un anno: chi chiede «da
 * allora in poi» o «l'ultima» non le vede, chi esporta le ha tutte, e niente si cancella.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FutureRowsTest {
  private val app = RuntimeEnvironment.getApplication()
  private val db = Room.inMemoryDatabaseBuilder(app, FluidWeatherDatabase::class.java).allowMainThreadQueries().build()
  private val now = 1_781_517_600_000L
  private val minute = 60_000L
  private val day = 24 * 60 * minute
  private val year = 365 * day
  private val clock = { now }
  /** Una riga di un'ora fa, una col telefono avanti di pochi minuti (l'ora si corregge cosi'), una di un anno avanti. */
  private val written = listOf(now - 60 * minute, now + 2 * minute, now + year)
  private val visible = written.take(2)

  @After fun close() = db.close()

  private fun reading(at: Long, hpa: Double = 1013.0) = PressureSample(at, hpa, SampleSource.PERIODIC)

  @Test fun `le letture del barometro`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    archive.record(written.mapIndexed { i, at -> reading(at, 1000.0 + i * 10) })
    assertEquals(visible, archive.samplesSince(0L).map { it.timestampMillis })
    assertEquals(visible.max(), archive.latestSampleMillis())
    assertEquals(visible.reversed(), archive.latest(10).first().map { it.timestampMillis })
    assertEquals("la normale", 1005.0, archive.averageStationPressureSince(0L)!!, 0.01)
    assertEquals("la marea", 2, archive.halfHourlyStationarySamplesSince(0L).size)
    assertTrue(archive.hasFutureSamples())
    assertEquals("l'esportazione", written, archive.allSamples().map { it.timestampMillis })
  }

  @Test fun `la storia dei verdetti riprende subito`() = runBlocking {
    val history = NowcastHistoryStore(db.nowcastHistoryDao(), clock)
    fun verdict(at: Long) = NowcastVerdictRecord(at, 0.1, 0.1, 0.1, "QUIETE")
    assertTrue(history.record(verdict(now + year)))
    assertTrue("quello di un anno avanti non e' «appena scritto»", history.record(verdict(now)))
    assertEquals(listOf(now), history.since(0L).map { it.timestampMillis })
  }

  @Test fun `l'archivio da cui si impara`() = runBlocking {
    val learning = LearningRepository(db.learningDao(), clock)
    for (at in written) {
      learning.recordIssue(NowcastIssueRecord(at, List(20) { 0.0 }, 0.1, 0.1, 0.1, "v3", "FRESH", at))
      learning.recordOutcome(NowcastOutcomeRecord(at, "0-1h", false))
    }
    assertEquals(visible, learning.issuesSince(0L).map { it.issuedAtMillis })
    assertEquals(visible, learning.outcomesSince(0L).map { it.issuedAtMillis })
    assertEquals(written, learning.issuesSince(0L, Long.MAX_VALUE).map { it.issuedAtMillis })
    assertEquals(written, learning.outcomesSince(0L, Long.MAX_VALUE).map { it.issuedAtMillis })
  }

  @Test fun `le segnalazioni`() = runBlocking {
    val reports = ObservationRepository(db.observationDao(), clock = clock)
    for (at in written) reports.record(ObservedCondition.RAIN, at, null, null, null)
    assertEquals(visible, reports.since(0L).map { it.timestampMillis })
    assertEquals(visible.reversed(), reports.recent(10).first().map { it.timestampMillis })
    assertEquals("la copia di sicurezza", written, reports.since(0L, Long.MAX_VALUE).map { it.timestampMillis })
  }

  @Test fun `i giudizi sui servizi e sulla pioggia`() = runBlocking {
    val checks = RoomVerificationStore(db.verificationDao(), clock)
    val bucket = HorizonBucket.entries.first()
    checks.addVerifications(written.map {
      ForecastVerification("open-meteo", FusionVariables.TEMPERATURE, bucket, 1.0, it, VerificationSemantics.of(FusionVariables.TEMPERATURE))
    })
    assertEquals(visible, checks.allVerifications(0L).map { it.verifiedAtMillis })
    assertEquals("i pesi", visible, checks.verificationsFor(FusionVariables.TEMPERATURE, bucket).map { it.verifiedAtMillis })

    val rain = RoomRainEventStore(db.rainEventDao(), clock)
    rain.settle(written.map { RainEventVerification(RainEventPending("gps", 43.8, 11.2, it, "barometro", "0-1h", it, 0.4, "v3", "FRESH"), false, 0.0, 3, "pannello", it) })
    assertEquals(visible, rain.verifications("v3", 0L).map { it.prediction.issuedAtMillis })
    assertEquals("l'esportazione", 3, rain.allVerifications().size)
  }

  @Test fun `l'ultima posizione e l'ultima attivita'`() = runBlocking {
    val fixes = LastFixStore(app, clock)
    fixes.record(LastFix(41.9, 12.5, now + year))
    fixes.asked(now + year, gps = true)
    fixes.stillAt(now + year)
    assertNull(fixes.current())
    assertEquals("e si puo' chiedere di nuovo", LocationAsks(null, emptyList(), null, null), fixes.asks())
    fixes.record(LastFix(43.8, 11.2, now))
    assertEquals(LastFix(43.8, 11.2, now), fixes.current())
    // Fermi nello stesso punto, col telefono prima avanti e poi a posto: si e' li' da adesso, non dall'anno prossimo.
    fixes.clear()
    fixes.record(LastFix(43.8, 11.2, now + year))
    fixes.record(LastFix(43.8, 11.2, now))
    assertEquals(now, fixes.asks().sameSpotSinceMillis)

    val activity = LatestActivityStore(app, clock)
    activity.store(LatestActivity(ActivityKind.IN_VEHICLE, 90, now + year), inTransit = true)
    assertNull(activity.current())
    assertNull("in auto l'anno prossimo", activity.lastInTransitMillis())
    assertNull(activity.lastMovedMillis())
    activity.store(LatestActivity(ActivityKind.IN_VEHICLE, 90, now), inTransit = true)
    assertEquals(now, activity.lastInTransitMillis())
    assertEquals(now, activity.lastMovedMillis())
  }

  @Test fun `la taratura e il registro degli avvisi`() = runBlocking {
    val tuning = CalibrationStore(app, clock)
    val record = CalibrationRecord(biasHpa = 3.0, confidence = 0.9, calibratedAtMillis = now, sampleCount = 600, localMslHpa = 1016.0,
      referenceMslHpa = 1013.0, altitudeMeters = 0.0, segmentCount = 1, spreadHpa = 0.1, measuredAtMillis = now + year)
    tuning.setPendingBurst(PendingCalibrationBurst("vecchia", now - day, now - day))
    tuning.saveMeasured(record)
    assertEquals(record.copy(measuredAtMillis = null), tuning.current())
    assertEquals("si mostra l'ultimo ritocco", now, tuning.current()!!.shownAtMillis)
    assertNull(tuning.pendingBurst.first())
    tuning.save(record.copy(measuredAtMillis = now - day))
    assertEquals(now - day, tuning.current()!!.shownAtMillis)

    val ledger = NotificationLedgerStore(app, clock)
    ledger.update { NotificationLedger(nowcastAlertAtMillis = now + year, lastCycleNote = "nota") }
    assertEquals(NotificationLedger(lastCycleNote = "nota"), ledger.current())
  }

  // --- Rimetterle al loro posto ---

  private fun aboard(boot: Int?, at: Long, bootedAt: Long, error: Long = 0L) =
    reading(at + error).copy(elapsedRealtimeNanos = (at - bootedAt) * 1_000_000L, bootCount = boot)

  @Test fun `le letture col telefono avanti o indietro tornano dov'erano, anche dopo un riavvio`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    val booted6 = now - 20 * day
    val booted7 = now - 2 * day
    val right = listOf(aboard(6, now - 10 * day, booted6), aboard(7, now - day, booted7), aboard(7, now - 3 * minute, booted7, error = 3 * minute))
    archive.record(right + listOf(
      aboard(6, now - 9 * day, booted6, error = year),
      aboard(7, now - 40 * minute, booted7, error = year),
      aboard(7, now - 30 * minute, booted7, error = -year),
    ))
    archive.redate(booted7, bootCount = 7)
    assertEquals(
      (right.map { it.timestampMillis } + listOf(now - 9 * day, now - 40 * minute, now - 30 * minute)).sorted(),
      archive.allSamples().map { it.timestampMillis },
    )
    assertFalse(archive.hasFutureSamples())
  }

  @Test fun `chi non si sa quando e' stato acceso resta dov'e', e non si legge`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    val lost = listOf(reading(now + year), aboard(5, now - day, now - 2 * day, error = year), reading(now + year + 1).copy(bootCount = 5))
    archive.record(lost)
    archive.redate(now - day, bootCount = 7)
    archive.redate(now - day, bootCount = null)
    assertEquals(lost.map { it.timestampMillis }.sorted(), archive.allSamples().map { it.timestampMillis })
    assertEquals(emptyList<PressureSample>(), archive.samplesSince(0L))
  }

  /** Avanti di un'ora per un po', poi un riavvio con l'ora giusta: fanno fede i dieci giorni buoni, non le ultime letture. */
  @Test fun `le letture buone di un'accensione non seguono quelle sbagliate`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    val hour = 60 * minute
    for ((ahead, lasted) in listOf(hour to 3 * hour, hour to 30 * minute, 40 * minute to hour, day to 26 * hour)) {
      archive.clear()
      val booted6 = now - 10 * day
      val times = (1L..960L).map { booted6 + it * 15 * minute }.filter { it < now - 2 * minute }
      archive.record(times.map { aboard(6, it, booted6, error = if (it > now - lasted) ahead else 0L) })
      archive.redate(now - 2 * minute, bootCount = 7)
      assertEquals("$ahead per $lasted", times, archive.allSamples().map { it.timestampMillis })
    }
  }

  @Test fun `se non e' chiaro quando e' cominciata un'accensione non si muove niente`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    val booted = now - 3 * day
    val rows = listOf(aboard(6, now - 2 * day, booted), aboard(6, now - day, booted, error = -60 * minute), aboard(6, now - 60 * minute, booted, error = year))
    archive.record(rows)
    archive.redate(now - minute, bootCount = 7)
    assertEquals(rows.map { it.timestampMillis }, archive.allSamples().map { it.timestampMillis })
  }

  /** Lasciate li', arrivato quel giorno si mescolerebbero a quelle buone. */
  @Test fun `le righe di domani che non si possono piu' ridatare escono`() = runBlocking {
    val archive = PressureRepository(db.pressureDao(), clock)
    archive.record(written.map { reading(it) })
    archive.dropFuture()
    assertEquals(visible, archive.allSamples().map { it.timestampMillis })
    var time = now + day
    val history = NowcastHistoryStore(db.nowcastHistoryDao()) { time }
    history.record(NowcastVerdictRecord(time, 0.9, 0.9, 0.9, "ALLERTA"))
    time = now
    history.record(NowcastVerdictRecord(time, 0.1, 0.1, 0.1, "QUIETE"))
    history.dropFuture()
    time = now + day
    assertEquals(listOf(now), history.since(0L).map { it.timestampMillis })
  }

  @Test fun `una segnalazione fatta col telefono avanti o indietro porta l'ora dei servizi`() = runBlocking {
    for (ahead in listOf(day, -day, 20 * minute, 0L)) {
      var off = ahead
      val reports = ObservationRepository(db.observationDao(), clock = { now + off }, phoneAhead = { off })
      reports.clear()
      val written = reports.record(ObservedCondition.RAIN, now + off, null, null, null)
      assertEquals(now, written.timestampMillis)
      assertEquals("si vede subito", listOf(now), reports.recent(5).first().map { it.timestampMillis })
      off = 0L
      assertEquals("e resta li'", listOf(now), reports.since(now - minute).map { it.timestampMillis })
    }
  }
}
