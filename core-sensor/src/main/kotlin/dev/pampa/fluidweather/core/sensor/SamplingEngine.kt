package dev.pampa.fluidweather.core.sensor

import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.PressureTrend
import dev.pampa.fluidweather.core.model.SampleSource
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Un giro di campionamento completo: leggi, arricchisci, archivia. E' l'unico pezzo che worker,
 * allarmi, servizio di sorveglianza e raffica manuale condividono, cosi' un campione e' identico
 * qualunque strada l'abbia raccolto.
 */
class SamplingEngine(
  private val barometer: Barometer,
  private val locationProvider: LocationProvider,
  private val activityStore: LatestActivityStore,
  /**
   * Chi misura il movimento (senza Google Play Services): a ogni raffica, mentre il fix arriva, si
   * guarda se il telefono si muove. Null nei test che non hanno sensori: resta l'ultima attivita'.
   */
  private val activityRecognizer: ActivityRecognizer? = null,
  private val repository: PressureRepository,
  private val settingsStore: SamplingSettingsStore,
  private val surveillance: SurveillanceController,
  private val cleaningPipeline: CleaningPipeline,
  /**
   * Cosa succede DOPO ogni passata: il ciclo in background (giro meteo, verdetto, notifiche)
   * si aggancia qui, cosi' il meteo si aggiorna al ritmo del barometro. Un errore li' dentro
   * non tocca il campionamento, che e' gia' in archivio.
   */
  private val afterPass: suspend (SampleSource) -> Unit = {},
  /**
   * La tendenza pulita di chi la sa calcolare come si deve — con la taratura e la quota di casa.
   * Il default resta il calcolo locale, che pero' usa i valori di default della pipeline: era il
   * terzo dei tre segnali puliti diversi che l'app teneva in giro, e la soglia della sorveglianza
   * ci si accendeva sopra.
   */
  private val cleanTrend: (suspend () -> Double?)? = null,
  /** Guardiano condiviso col wipe: una raffica in corso si ferma e non scrive coordinate dopo la cancellazione. */
  private val wipeGuard: DataWipeGuard? = null,
  /** Contatore di boot di sistema (`Settings.Global.BOOT_COUNT`) per distinguere stesso boot da riavvio. */
  private val bootCountProvider: () -> Int? = { null },
) {

  private val collectionMutex = Mutex()

  /** Senza sensore niente raffiche: chi vuole tarare lo sa prima di partire. */
  val barometerAvailable: Boolean get() = barometer.isAvailable

  internal suspend fun snapshotWipeGeneration(): Long? = wipeGuard?.snapshotGeneration()

  internal fun isWipeGenerationCurrent(observed: Long): Boolean =
    wipeGuard == null || wipeGuard.generation() == observed

  internal suspend fun awaitWipeInvalidation(observed: Long) {
    val guard = wipeGuard
    if (guard == null) {
      awaitCancellation()
    } else {
      guard.generationFlow.first { it != observed }
    }
  }

  /** Il giro periodico: raffica o lettura secca secondo la modalita', poi il cambio di marcia. */
  suspend fun runScheduledPass() {
    val guard = wipeGuard
    val observed = guard?.snapshotGeneration()
    val mode = settingsStore.current().mode
    scheduledSensorPass(
      available = barometer.isAvailable,
      collect = {
        collect(
          source = SampleSource.PERIODIC,
          durationSeconds = mode.burstSeconds,
          expectedWipeGeneration = observed,
        )
      },
      completed = {
        if (guard != null && observed != null && guard.generation() != observed) return@scheduledSensorPass
        if (mode.surveillanceCapable && PressureTrend.callsForSurveillance(currentTrend())) {
          if (guard != null && observed != null) {
            guard.writeIfUnchanged(observed) { surveillance.start(observed) }
          } else {
            surveillance.start(observed)
          }
        }
      },
      weatherRefresh = {
        if (guard == null || observed == null || guard.generation() == observed) {
          // Senza barometro la passata finisce qui: dove si e', e se ci si muove, lo si guarda lo stesso, o al ciclo
          // il telefono non sembrerebbe mai fermo.
          if (!barometer.isAvailable) optionalContext { locate(observed) }
          notifyPassCompleted(SampleSource.PERIODIC)
        }
      },
    )
  }

  /**
   * Il gancio per chi campiona per conto suo: errori isolati, cancellazione propagata.
   *
   * [source] dice **chi** ha campionato. Serve perche' il ciclo lo racconti per quello che e':
   * la sorveglianza passava di qui ogni minuto e arrivava travestita da passata periodica, quindi
   * la nota della Diagnostica diceva la cosa sbagliata. (La difesa dai giri troppo frequenti non
   * dipende piu' da questa etichetta — vedi `RefreshBudget` — ma raccontare il falso resta falso.)
   */
  suspend fun notifyPassCompleted(source: SampleSource = SampleSource.PERIODIC) {
    optionalContext { afterPass(source) }
  }

  /**
   * Registra letture per [durationSeconds] (0 = una sola) e restituisce quante ne ha archiviate.
   * Ogni lettura e' inserita appena arriva: una raffica interrotta a meta' lascia in archivio
   * la meta' che esiste.
   *
   * [burstId] si passa da fuori quando piu' chiamate devono comporre **una sola** raffica: e' il
   * caso della taratura, che puo' allungarsi a tratti finche' non ha abbastanza tempo fermo e poi
   * deve poter ritrovare tutti i propri campioni con una query sola.
   *
   * [contextRefreshSeconds] rilegge posizione e attivita' *dentro* la raffica. Vedi il commento
   * sul contesto qui sotto: e' l'eccezione, non la regola.
   */
  suspend fun collect(
    source: SampleSource,
    durationSeconds: Int,
    burstId: String? = null,
    contextRefreshSeconds: Int? = null,
    expectedWipeGeneration: Long? = null,
    onProgress: ((completedSeconds: Int, totalSeconds: Int) -> Unit)? = null,
  ): Int {
    val guard = wipeGuard
    // Fotografa la generazione PRIMA di mettersi in coda su `collectionMutex`: una tranche in attesa
    // del mutex mentre passa un wipe non puo' ereditare la generazione nuova e scrivere dopo il wipe.
    val observedWipeGen = expectedWipeGeneration ?: guard?.snapshotGeneration()
    return collectionMutex.withLock {
      coroutineScope {
        if (!barometer.isAvailable) return@coroutineScope 0
        if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) {
          return@coroutineScope 0
        }
        // Il movimento si misura mentre il fix arriva; poi la velocita' che il fix porta con se' (o la media dal
        // fix precedente) entra nel giudizio. Nei giri che partono da soli viene prima: a telefono fermo la
        // posizione non si chiede nemmeno ([LocationBudget]).
        val motionDeferred = async { measureMotion() }
        val locationDeferred = async {
          optionalContext {
            if (source in USER_SOURCES) {
              locationProvider.snapshot(observedWipeGeneration = observedWipeGen, altitude = true)
            } else {
              val motion = motionDeferred.await()
              noticeJump(observedWipeGen)
              locationProvider.routineFix(movement(motion), observedWipeGen)
            }
          }
        }
        var context = BurstContext(location = null, activity = freshActivity())
        var stored = 0
        if (durationSeconds <= 0) {
          val reading = barometer.single() ?: run {
            locationDeferred.cancel()
            motionDeferred.cancel()
            return@coroutineScope 0
          }
          val location = locationDeferred.await()
          if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) {
            motionDeferred.cancel()
            return@coroutineScope 0
          }
          context = context.copy(activity = judgedActivity(motionDeferred.await(), location, observedWipeGen))
          val sample = reading.toSample(source, burstId = null, location, context.activity)
          val written = if (guard != null && observedWipeGen != null) {
            guard.writeIfUnchanged(observedWipeGen) {
              repository.record(listOf(sample))
              true
            } != null
          } else {
            repository.record(listOf(sample))
            true
          }
          stored = if (written) 1 else 0
        } else {
          val id = burstId ?: UUID.randomUUID().toString()
          // La posizione prima della raffica: costa qualche secondo di attesa, ma tutti i campioni
          // della raffica condividono lo stesso contesto invece di un contesto arrivato a meta'.
          //
          // **Vale finche' la raffica dura venti secondi.** Per i dieci minuti della taratura no: chi
          // cammina, o guida, in quei minuti cambia quota e paese, e ogni campione finirebbe in
          // archivio alla quota di partenza. Non un dato impreciso — un dato *falso*, e nessuna
          // matematica a valle puo' rimediare a un contesto che non e' mai stato registrato.
          val firstFix = locationDeferred.await()
          if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) {
            motionDeferred.cancel()
            return@coroutineScope 0
          }
          context = context.copy(location = firstFix, activity = judgedActivity(motionDeferred.await(), firstFix, observedWipeGen))
          val refresher = contextRefreshSeconds?.takeIf { it > 0 }?.let { seconds ->
            launch {
              while (true) {
                delay(seconds * 1_000L)
                if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) break
                val motion = async { measureMotion() }
                val fix = optionalContext { locationProvider.snapshot(observedWipeGeneration = observedWipeGen, altitude = true) }
                  ?: context.location
                if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) {
                  motion.cancel()
                  break
                }
                context = BurstContext(location = fix, activity = judgedActivity(motion.await(), fix, observedWipeGen))
              }
            }
          }
          val burstJob = launch {
            try {
              withTimeoutOrNull((durationSeconds + BURST_GRACE_SECONDS) * 1_000L) {
                barometer.burst(durationSeconds).collect { reading ->
                  val now = context
                  val sample = reading.toSample(source, id, now.location, now.activity)
                  if (guard != null && observedWipeGen != null) {
                    val written = guard.writeIfUnchanged(observedWipeGen) {
                      repository.record(listOf(sample))
                      true
                    }
                    if (written == null) throw SamplingWipeAbortedException()
                  } else {
                    repository.record(listOf(sample))
                  }
                  stored++
                  onProgress?.invoke(stored, durationSeconds)
                }
              }
            } catch (_: SamplingWipeAbortedException) {
              stored = 0
            }
          }
          // Se un wipe scatta mentre il sensore tace, interrompe subito la raffica senza aspettare il timeout.
          val wipeWatcher = if (guard != null && observedWipeGen != null) {
            launch {
              guard.generationFlow.first { it != observedWipeGen }
              burstJob.cancel(CancellationException("Sampling burst aborted by data wipe"))
            }
          } else {
            null
          }
          try {
            burstJob.join()
          } finally {
            wipeWatcher?.cancel()
            refresher?.cancel()
          }
        }
        if (guard != null && observedWipeGen != null && guard.generation() != observedWipeGen) 0 else stored
      }
    }
  }

  private class SamplingWipeAbortedException : Exception()

  /** Posizione e attivita' di questo momento della raffica. */
  private data class BurstContext(
    val location: LocationSnapshot?,
    val activity: Pair<ActivityKind, Int?>,
  )

  /**
   * La tendenza *pulita* delle ultime tre ore: gli stadi 1-2 mangiano ascensori, viaggi e
   * raffiche impazzite prima che diventino un falso cambio di marcia. Tre ore perche' e' la
   * finestra su cui parlano le soglie della letteratura (1,6 e 3-4 hPa/3h).
   */
  suspend fun currentTrend(): Double? {
    cleanTrend?.let { return optionalContext { it() } }
    val samples = repository.samplesSince(System.currentTimeMillis() - TREND_WINDOW_MILLIS)
    return cleaningPipeline.process(samples).latest?.trendHpaPerHour
  }

  /** Una misura del movimento; un errore dei sensori non ferma il campionamento. */
  private suspend fun measureMotion(): MotionFeatures? {
    val recognizer = activityRecognizer ?: return null
    return try {
      recognizer.measure()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Un sensore che tace non e' un campione perso: l'attivita' resta l'ultima nota (o sconosciuta).
      null
    }
  }

  /** La posizione e il movimento di una passata senza campioni. */
  private suspend fun locate(observedWipeGen: Long?) {
    val motion = measureMotion()
    judgedActivity(motion, locationProvider.routineFix(movement(motion), observedWipeGen), observedWipeGen)
  }

  /** Fermo se lo e' anche nella misura appena fatta, da quando non lo si e' visto muovere. */
  private suspend fun movement(motion: MotionFeatures?): Movement {
    val moved = activityStore.lastMovedMillis()
    return Movement(
      stillSinceMillis = if (motion == null || MotionClassifier.classify(motion).kind != ActivityKind.STILL) null else moved ?: Long.MIN_VALUE,
      inTransitMillis = activityStore.lastInTransitMillis(),
      unknown = motion == null || motion.silent,
      movedMillis = moved,
    )
  }

  /**
   * Un viaggio tutto fra due passate i sensori non lo vedono, il barometro si': se la pressione e' saltata ci si e' mossi, e si
   * richiede dove si e', o la quota di casa finirebbe scritta sulle letture dell'ufficio. Fra una passata e l'altra possono
   * passare ore, se il telefono mette l'app a riposo. Si ricorda come ogni movimento: se la rete adesso tace, la passata dopo
   * richiede e non riusa la posizione di prima. Per un temporale e' una domanda alla rete in piu'.
   */
  private suspend fun noticeJump(observedWipeGen: Long?) {
    val last = repository.latest(1).first().firstOrNull() ?: return
    val now = barometer.single() ?: return
    if (abs(now.pressureHpa - last.pressureHpa) < JUMP_HPA) return
    val guard = wipeGuard
    if (guard != null && observedWipeGen != null) guard.writeIfUnchanged(observedWipeGen) { activityStore.storeMoved(now.timestampMillis) }
    else activityStore.storeMoved(now.timestampMillis)
  }

  /** Giudica la misura con la velocita' del fix, la scrive sotto wipeGuard, e rilegge l'attivita' fresca. */
  private suspend fun judgedActivity(
    motion: MotionFeatures?,
    location: LocationSnapshot?,
    observedWipeGen: Long? = null,
  ): Pair<ActivityKind, Int?> {
    val recognizer = activityRecognizer
    val guard = wipeGuard
    if (recognizer != null && motion != null) {
      try {
        if (guard != null && observedWipeGen != null) {
          guard.writeIfUnchanged(observedWipeGen) {
            recognizer.record(motion, location?.speedMetersPerSecond)
          }
        } else {
          recognizer.record(motion, location?.speedMetersPerSecond)
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // L'archivio dell'attivita' non risponde: vale l'ultima nota.
      }
    }
    return freshActivity()
  }

  private suspend fun freshActivity(): Pair<ActivityKind, Int?> {
    val latest = activityStore.current() ?: return ActivityKind.UNKNOWN to null
    val stale = System.currentTimeMillis() - latest.observedAtMillis > ACTIVITY_FRESHNESS_MILLIS
    return if (stale) ActivityKind.UNKNOWN to null else latest.kind to latest.confidence
  }

  private fun TimedReading.toSample(
    source: SampleSource,
    burstId: String?,
    location: LocationSnapshot?,
    activity: Pair<ActivityKind, Int?>,
  ): PressureSample {
    val here = location?.takeIf { it.isHereAt(timestampMillis) }
    return PressureSample(
      timestampMillis = timestampMillis,
      pressureHpa = pressureHpa,
      source = source,
      burstId = burstId,
      altitudeMeters = location?.altitudeMeters,
      latitude = here?.latitude,
      longitude = here?.longitude,
      activity = activity.first,
      activityConfidence = activity.second,
      elapsedRealtimeNanos = elapsedRealtimeNanos,
      bootCount = bootCountProvider(),
      verticalAccuracyMeters = location?.verticalAccuracyMeters,
      // Una velocita' presa da un lastKnownFix vecchio di ore non deve marcare campioni fermi come VEHICLE.
      speedMetersPerSecond = location?.takeIf { it.isFreshAt(timestampMillis) }?.speedMetersPerSecond,
      horizontalAccuracyMeters = here?.errorAt(timestampMillis),
    )
  }

  companion object {
    /** Un riconoscimento piu' vecchio di cosi' non descrive piu' questo campione. */
    const val ACTIVITY_FRESHNESS_MILLIS = 10 * 60_000L

    /** Le raffiche che qualcuno ha chiesto e sta guardando: li' la posizione si chiede davvero, quota compresa. */
    private val USER_SOURCES = setOf(SampleSource.MANUAL_BURST, SampleSource.CALIBRATION)

    /** Diciassette metri fra una passata e l'altra. */
    private const val JUMP_HPA = 2.0

    /** La finestra della tendenza per il cambio di marcia. */
    private const val TREND_WINDOW_MILLIS = 3 * 60 * 60_000L

    /** Margine oltre la durata nominale prima di considerare il sensore ammutolito. */
    private const val BURST_GRACE_SECONDS = 10
  }
}
