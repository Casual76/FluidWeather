package dev.pampa.fluidweather.core.sensor

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.util.Consumer
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.LastFix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class LocationSnapshot(
  val latitude: Double,
  val longitude: Double,
  val altitudeMeters: Double?,
  /**
   * Quando il sistema ha preso il fix (`Location.time`), non quando lo abbiamo letto: l'ultima
   * posizione nota che il fallback restituisce puo' avere ore, e chi decide se e' "qui" ha bisogno
   * dell'eta' vera. Null se il sistema non la dichiara.
   */
  val fixedAtMillis: Long? = null,
  /**
   * Quanto veloce si muoveva il telefono, in metri al secondo, secondo la miglior stima: la
   * velocita' del fix, se il provider la da' (il GPS si', la rete no), altrimenti quella media dal
   * fix precedente ([TravelSpeed]). Null se non si sa. Serve a [MotionClassifier]: Android non ha
   * un riconoscimento dell'attivita' fuori da Google Play, e "in auto" si capisce da qui.
   */
  val speedMetersPerSecond: Double? = null,
  /** Accuratezza verticale dichiarata dal fix GPS (metri, 1 sigma, API 26+); null se assente. */
  val verticalAccuracyMeters: Double? = null,
  /** Accuratezza orizzontale dichiarata (metri); null se assente. */
  val accuracyMeters: Double? = null,
  /** Dopo questo fix il telefono si e' mosso, o non si sa: va bene per il meteo, non per dire dove si e' letta la pressione. */
  val outdated: Boolean = false,
) {

  /**
   * Il fix e' "di adesso"? [LocationProvider.snapshot] ripiega sull'ultima posizione nota quando il
   * fix nuovo non arriva, e quella puo' avere ore o giorni: le coordinate sono buone per mostrare
   * il meteo, ma un giro fatto li' non e' un giro "del telefono qui" e non deve iscrivere niente
   * alla classifica del barometro. Senza istante dichiarato (il sistema non l'ha dato) vale come
   * fresco: e' il caso del fix appena chiesto, non dell'ultima posizione, che l'istante ce l'ha.
   */
  fun isFreshAt(nowMillis: Long): Boolean {
    val fixedAt = fixedAtMillis ?: return true
    return nowMillis - fixedAt in -CLOCK_SKEW_MILLIS..FRESH_MAX_AGE_MILLIS
  }

  /** Se dice ancora dov'e' il telefono: scriverci la pressione letta altrove farebbe del dislivello un temporale. */
  fun isHereAt(nowMillis: Long): Boolean = !outdated || isFreshAt(nowMillis)

  /** Quanto puo' sbagliare adesso: chi si e' mosso puo' aver camminato da allora. */
  fun errorAt(nowMillis: Long): Double? {
    val walked = if (outdated && fixedAtMillis != null) (nowMillis - fixedAtMillis).coerceAtLeast(0L) / 1_000.0 * WALKING_SPEED else 0.0
    return accuracyMeters?.plus(walked)
  }

  companion object {
    /** Un fix "di adesso": dieci minuti, il passo piu' lento del campionamento. */
    const val FRESH_MAX_AGE_MILLIS: Long = 10 * 60_000L

    /** Un passo svelto, in metri al secondo. */
    private const val WALKING_SPEED = 1.5

    /** Quanto un fix puo' sembrare dal futuro ed essere ancora buono: l'orologio si corregge a salti. */
    const val CLOCK_SKEW_MILLIS: Long = 5 * 60_000L
  }
}

/**
 * Una fotografia della posizione per arricchire i campioni. Senza permesso o senza fix entro il
 * timeout restituisce null: un campione senza quota vale piu' di nessun campione.
 *
 * E' il `LocationManager` di Android, non Google Play Services (libreria proprietaria, fuori da
 * un'app GPL-3.0). Il comportamento e' quello di prima: il fix nuovo ha il suo budget, e se non
 * arriva si ripiega sull'ultima posizione nota ([LocationFallback]); lo stesso permesso preciso o
 * approssimato; e una posizione simulata (l'emulatore, un'app di test) passa dal provider `gps` o
 * `network` come una vera.
 *
 * Ogni fix letto si ricorda in [lastFixStore]: in background il fix nuovo spesso non arriva, e
 * l'ultimo di un'ora fa e' quello che permette al ciclo di dire ancora "il telefono e' qui" (vedi
 * `PointResolver`) invece di perdere il giro del barometro.
 *
 * Due modi di chiederla: [snapshot] per chi usa l'app e la sta aspettando, [routineFix] per i giri che partono da soli.
 */
class LocationProvider(
  private val context: Context,
  private val lastFixStore: LastFixStore? = null,
  private val clock: () -> Long = System::currentTimeMillis,
  private val wipeGuard: DataWipeGuard? = null,
  /**
   * La quota gia' misurata attorno a un punto, se la si conosce: latitudine, longitudine, raggio in metri. Null dove non
   * c'e' il barometro: la quota serve solo a lui, e un giro da solo non accende il GPS per cercarla.
   */
  private val altitudeNear: (suspend (Double, Double, Double) -> Double?)? = null,
  /** Se di un punto si sa gia' il terreno, dalla previsione: al barometro basta per capire quanto si e' saliti. */
  private val groundNear: suspend (Double, Double) -> Boolean = { _, _ -> false },
  /** Una domanda a un provider di Android; le prove mettono la loro, per contarle. */
  private val request: (suspend (provider: String) -> LocationSnapshot?)? = null,
) {

  /** L'ultimo fix intero: nell'archivio va senza quota. Vale per la generazione in cui e' stato letto. */
  @Volatile private var latest: Pair<Long?, LocationSnapshot>? = null

  private val manager: LocationManager? = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

  fun hasPermission(): Boolean = hasFine() || hasCoarse()

  private fun hasFine(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

  private fun hasCoarse(): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

  /** [altitude]: chi tara il barometro ha bisogno anche della quota, e la aspetta. */
  suspend fun snapshot(
    timeoutMillis: Long = 10_000,
    observedWipeGeneration: Long? = null,
    altitude: Boolean = false,
  ): LocationSnapshot? = read(observedWipeGeneration) { observed ->
    val fix = LocationFallback.firstFix(
      current = { freshFix(LocationFallback.currentBudgetMillis(timeoutMillis), LocationPlan::freshStages, observed) },
      lastKnown = { lastKnownFix() },
      totalTimeoutMillis = timeoutMillis,
    )?.let { withTravelSpeed(it).copy(outdated = !it.isFreshAt(clock())) }
    if (fix == null || !altitude || fix.altitudeMeters != null || !fix.isFreshAt(clock())) fix
    else measuredAltitude(fix, timeoutMillis, observed) ?: fix.copy(altitudeMeters = knownAltitude(fix))
  }

  /**
   * La posizione per un giro che parte da solo: chiede solo se [LocationBudget] dice che serve, altrimenti rida' l'ultima
   * con la sua eta'.
   *
   * La quota serve al barometro: dieci metri sono 1,2 hPa. Se il fix non la porta si usa quella gia' misurata li'. In un
   * posto nuovo prima si aspetta il terreno, che arriva con la previsione; solo se non arriva, o se la posizione e' di
   * sole celle, la si chiede al GPS, dentro lo stesso tetto.
   */
  suspend fun routineFix(movement: Movement, observedWipeGeneration: Long? = null): LocationSnapshot? = read(observedWipeGeneration) { observed ->
    val now = clock()
    val stored = stored { current() }
    // Quella che il sistema ha gia' in memoria, magari chiesta da un'altra app, non costa niente.
    val newest = LastKnown.newest(
      listOfNotNull(
        latest?.takeIf { it.first == observed }?.second,
        lastKnownFix(),
        stored?.let {
          LocationSnapshot(it.latitude, it.longitude, altitudeMeters = null, fixedAtMillis = it.fixedAtMillis, accuracyMeters = it.accuracyMeters)
        },
      ).filter { now - (it.fixedAtMillis ?: now) >= -LocationSnapshot.CLOCK_SKEW_MILLIS },
    )
    // Chiesta da un'altra app: e' nuova anche per noi, e la velocita' si conta dall'ultima nostra.
    val known = if (newest != null && (newest.fixedAtMillis ?: 0L) > (stored?.fixedAtMillis ?: Long.MAX_VALUE)) withTravelSpeed(newest) else newest
    val past = past()
    val answer = LocationBudget.decide(now, known?.fixedAtMillis, movement, past)
    val fresh = if (answer == LocationBudget.Answer.REUSE) null else {
      val gps = answer == LocationBudget.Answer.ASK_WITH_GPS
      val timeout = if (gps) GPS_TIMEOUT_MILLIS else NETWORK_TIMEOUT_MILLIS
      withTimeoutOrNull(timeout) {
        freshFix(timeout, { enabled, fine -> LocationPlan.routineStages(enabled, fine, gps) }, observed, routine = true)
      }
    }
    if (fresh != null) {
      val fix = withTravelSpeed(fresh)
      if (altitudeNear == null || fix.altitudeMeters != null || (fix.speedMetersPerSecond ?: 0.0) >= MotionClassifier.TRANSIT_SPEED) return@read fix
      // Fermo da prima, la quota e' ancora quella anche se la posizione adesso e' di sole celle. Un viaggio tutto fra due
      // passate pero' i sensori non lo vedono: se le due posizioni dicono due posti, la quota e' di quello di prima.
      val unmoved = known?.takeIf {
        it.fixedAtMillis != null && movement.stillSinceMillis != null && movement.stillSinceMillis <= it.fixedAtMillis && mayBeSameSpot(it, fix)
      }
      (unmoved?.altitudeMeters ?: knownAltitude(fix))?.let { return@read fix.copy(altitudeMeters = it) }
      val asks = past()
      val waited = asks.sameSpotSinceMillis?.let { now - it >= GROUND_WAIT_MILLIS } == true && stored != null &&
        TravelSpeed.distanceMeters(stored.latitude, stored.longitude, fix.latitude, fix.longitude) <= ALTITUDE_RADIUS_METERS
      val due = waited && !knowsGround(fix) && LocationBudget.gpsDue(clock(), fix.fixedAtMillis, movement, asks)
      return@read (if (due) measuredAltitude(fix, GPS_TIMEOUT_MILLIS, observed, routine = true) else null) ?: fix
    }
    val fixedAt = known?.fixedAtMillis
    when {
      known == null || fixedAt == null || now - fixedAt < JUST_NOW_MILLIS -> known
      movement.stillSinceMillis != null && movement.stillSinceMillis <= fixedAt -> {
        // Ancora qui: la prossima velocita' media si conta da adesso, non da quando il fix fu preso.
        guarded(observed) { stored { stillAt(now) } }
        // L'archivio dei fix non tiene la quota: a processo nuovo si ritrova dai campioni.
        known.copy(speedMetersPerSecond = null, altitudeMeters = known.altitudeMeters ?: knownAltitude(known), outdated = false)
      }
      // Ci si e' mossi: la quota di allora oggi sarebbe falsa, e la velocita' vale finche' il fix e' di adesso.
      else -> known.copy(
        altitudeMeters = null, verticalAccuracyMeters = null,
        speedMetersPerSecond = known.speedMetersPerSecond?.takeIf { now - fixedAt < LocationBudget.REUSE_MILLIS },
        outdated = !LocationBudget.settled(now, fixedAt, movement, past),
      )
    }
  }

  private companion object {
    /** Il fix preso all'inizio di questo stesso giro: vale tutto, quota e velocita' comprese. */
    const val JUST_NOW_MILLIS = 60_000L

    const val NETWORK_TIMEOUT_MILLIS = 10_000L

    /** Un GPS spento da ore ci mette mezzo minuto: accenderlo per meno sarebbe batteria sprecata. */
    const val GPS_TIMEOUT_MILLIS = 30_000L

    /** Fin dove vale la quota misurata prima. Una posizione che sbaglia di piu' potrebbe essere sull'altro versante. */
    const val ALTITUDE_RADIUS_METERS = GroundPoint.SPOT_METERS

    /** Il tempo di un giro del meteo in un posto nuovo. */
    const val GROUND_WAIT_MILLIS = 20 * 60_000L
  }

  /** Come nella pulizia del segnale: Android dichiara l'errore di due volte su tre, al doppio ci si puo' credere. */
  private fun mayBeSameSpot(before: LocationSnapshot, now: LocationSnapshot): Boolean =
    TravelSpeed.distanceMeters(before.latitude, before.longitude, now.latitude, now.longitude) <=
      maxOf(ALTITUDE_RADIUS_METERS, 2 * ((before.accuracyMeters ?: 0.0) + (now.accuracyMeters ?: 0.0)))

  private suspend fun past(): LocationBudget.Past = stored { asks() }
    ?.let { LocationBudget.Past(it.atMillis, it.gpsAtMillis, it.sameSpotSinceMillis) } ?: LocationBudget.Past()

  private suspend fun knownAltitude(fix: LocationSnapshot): Double? = try {
    if ((fix.accuracyMeters ?: 0.0) > ALTITUDE_RADIUS_METERS) null else altitudeNear?.invoke(fix.latitude, fix.longitude, ALTITUDE_RADIUS_METERS)
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  }

  private suspend fun knowsGround(fix: LocationSnapshot): Boolean = try {
    groundNear(fix.latitude, fix.longitude)
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    false
  }

  /** [fix] con la quota presa adesso dal GPS; null se il GPS non risponde. La velocita' resta quella di [fix]. */
  private suspend fun measuredAltitude(
    fix: LocationSnapshot,
    timeoutMillis: Long,
    observed: Long?,
    routine: Boolean = false,
  ): LocationSnapshot? = withTimeoutOrNull(timeoutMillis) { freshFix(timeoutMillis, LocationPlan::altitudeStages, observed, routine) }
    ?.takeIf { it.altitudeMeters != null }
    ?.let { it.copy(speedMetersPerSecond = it.speedMetersPerSecond ?: fix.speedMetersPerSecond) }

  private suspend fun <T> stored(read: suspend LastFixStore.() -> T): T? = try {
    lastFixStore?.read()
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    null
  }

  /** Scrive solo se dal giro [observed] non e' passata una cancellazione dei dati. */
  private suspend fun guarded(observed: Long?, write: suspend () -> Unit) {
    val guard = wipeGuard
    if (guard != null && observed != null) guard.writeIfUnchanged(observed) { write() } else write()
  }

  private suspend fun read(
    observedWipeGeneration: Long?,
    find: suspend (observed: Long?) -> LocationSnapshot?,
  ): LocationSnapshot? {
    if (!hasPermission() || manager == null) return null
    val guard = wipeGuard
    val observed = observedWipeGeneration ?: guard?.snapshotGeneration()
    if (guard != null && observed != null && guard.generation() != observed) return null
    return try {
      val fix = find(observed) ?: return null
      // Se e' passato un wipe durante l'acquisizione del fix, non scrive in `lastFixStore` e NON
      // restituisce le coordinate pre-wipe al chiamante (es. taratura o ciclo meteo).
      val store = lastFixStore
      if (guard != null && observed != null) {
        if (store != null) {
          val record = LastFix(fix.latitude, fix.longitude, fix.fixedAtMillis ?: clock(), fix.accuracyMeters)
          val stillCurrent = try {
            guard.writeIfUnchanged(observed) {
              store.record(record)
              true
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // Un errore disco su lastFixStore non cancella il fix, se il wipe non e' passato.
            if (guard.generation() == observed) true else null
          }
          if (stillCurrent == null) return null
        } else if (guard.generation() != observed) {
          return null
        }
      } else if (store != null) {
        try {
          store.record(LastFix(fix.latitude, fix.longitude, fix.fixedAtMillis ?: clock(), fix.accuracyMeters))
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // Un ultimo fix non scritto non invalida il fix appena letto.
        }
      }
      latest = observed to fix
      fix
    } catch (_: SecurityException) {
      // Il permesso puo' sparire fra il check e la chiamata (revoca dalle impostazioni).
      null
    }
  }

  /**
   * Il fix nuovo: prima il basso consumo (rete, e il "fused" dove c'e'), poi il GPS se serve e se
   * c'e' il permesso preciso. Ogni gruppo ha il suo pezzo del tempo e dentro il gruppo vince il
   * primo che risponde: il Wi-Fi non aspetta il GPS. Ogni domanda si segna, anche se resta senza risposta.
   */
  private suspend fun freshFix(
    budgetMillis: Long,
    stages: (enabled: Set<String>, fineGranted: Boolean) -> List<LocationPlan.Stage>,
    observed: Long?,
    /** Un giro da solo: solo i suoi GPS contano nel tetto del giorno. */
    routine: Boolean = false,
  ): LocationSnapshot? {
    val manager = manager ?: return null
    val enabled = runCatching { manager.getProviders(true).toSet() }.getOrDefault(emptySet())
    for (stage in stages(enabled, hasFine())) {
      val share = (budgetMillis * stage.share).toLong().coerceAtLeast(1L)
      // Senza il provider di rete anche `fused` accende il GPS (vedi [LocationPlan.routineStages]).
      guarded(observed) { stored { asked(clock(), gps = routine && LocationPlan.NETWORK !in stage.providers) } }
      val fix = withTimeoutOrNull(share) {
        LocationRace.first(stage.providers.map { provider -> suspend { if (request != null) request(provider) else requestCurrent(manager, provider) } })
      }
      if (fix != null) return fix
    }
    return null
  }

  /** Un fix da un provider solo; un annullamento chiude anche la richiesta al sistema (niente batteria sprecata). */
  private suspend fun requestCurrent(manager: LocationManager, provider: String): LocationSnapshot? =
    suspendCancellableCoroutine { continuation ->
      val signal = CancellationSignal()
      continuation.invokeOnCancellation { signal.cancel() }
      try {
        LocationManagerCompat.getCurrentLocation(
          manager,
          provider,
          signal,
          ContextCompat.getMainExecutor(context),
          Consumer<Location?> { location ->
            if (continuation.isActive) continuation.resumeWith(Result.success(location?.toSnapshot()))
          },
        )
      } catch (_: SecurityException) {
        if (continuation.isActive) continuation.resumeWith(Result.success(null))
      } catch (_: IllegalArgumentException) {
        // Un provider che il telefono non ha (o non ha piu'): non e' un fix, non e' un errore.
        if (continuation.isActive) continuation.resumeWith(Result.success(null))
      }
    }

  /** L'ultima posizione nota: la piu' recente fra quelle che i provider hanno in memoria. */
  private suspend fun lastKnownFix(): LocationSnapshot? {
    val manager = manager ?: return null
    currentCoroutineContext().ensureActive()
    val providers = LocationPlan.lastKnownProviders(runCatching { manager.allProviders }.getOrDefault(emptyList()), hasFine())
    return LastKnown.newest(
      providers.mapNotNull { provider ->
        runCatching { manager.getLastKnownLocation(provider) }.getOrNull()?.toSnapshot()
      },
    )
  }

  /**
   * Aggiunge la velocita' se il fix non l'aveva: la media dal fix precedente, che sta in
   * [lastFixStore] prima che questo lo sostituisca. Va letta *prima* di `record`.
   */
  private suspend fun withTravelSpeed(fix: LocationSnapshot): LocationSnapshot {
    if (fix.speedMetersPerSecond != null) return fix
    val previous = stored { current()?.let { it.copy(fixedAtMillis = maxOf(it.fixedAtMillis, asks().stillAtMillis ?: it.fixedAtMillis)) } }
      ?: return fix
    val speed = TravelSpeed.between(previous, fix.latitude, fix.longitude, fix.fixedAtMillis ?: clock())
    return if (speed == null) fix else fix.copy(speedMetersPerSecond = speed)
  }

  private fun Location.toSnapshot() = LocationSnapshot(
    latitude = latitude,
    longitude = longitude,
    altitudeMeters = if (hasAltitude()) altitude else null,
    fixedAtMillis = time.takeIf { it > 0L },
    speedMetersPerSecond = if (hasSpeed()) speed.toDouble() else null,
    // Solo con la sua quota: una copiata si riconosce perche' non ha un errore, e nessuno la prende per misurata.
    verticalAccuracyMeters = if (hasAltitude() && hasVerticalAccuracy()) {
      verticalAccuracyMeters.toDouble().takeIf { it.isFinite() && it > 0.0 }
    } else {
      null
    },
    accuracyMeters = if (hasAccuracy()) accuracy.toDouble() else null,
  )
}

/**
 * Il primo fix utile: quello nuovo se arriva, altrimenti l'ultimo noto.
 *
 * Prima i due stavano sotto UN timeout solo: se il fix nuovo restava appeso (succede coi servizi
 * di localizzazione in risparmio energetico) scadeva tutto e anche l'ultima posizione nota, che e'
 * istantanea, andava persa: il giro del barometro moriva per un fix che il telefono aveva.
 * Adesso il fix nuovo ha il suo budget e l'ultimo noto il suo, e la somma non supera mai il
 * totale, cosi' i chiamanti con un tetto (5 s) lo mantengono.
 *
 * Un'eccezione del fix nuovo (tranne [SecurityException], che e' una revoca da segnalare) vale
 * "non e' arrivato" e ripiega sull'ultimo noto. Pura e senza Android: si prova con il tempo virtuale.
 */
internal object LocationFallback {

  /** Quanto si aspetta l'ultima posizione nota: e' una lettura locale, due secondi sono generosi. */
  const val LAST_KNOWN_TIMEOUT_MILLIS: Long = 2_000L

  /** Il tempo che resta al fix nuovo su un totale di [totalTimeoutMillis] (il resto e' dell'ultimo noto). */
  fun currentBudgetMillis(totalTimeoutMillis: Long): Long =
    (totalTimeoutMillis - LAST_KNOWN_TIMEOUT_MILLIS).coerceAtLeast(totalTimeoutMillis / 2)

  suspend fun <T : Any> firstFix(
    current: suspend () -> T?,
    lastKnown: suspend () -> T?,
    totalTimeoutMillis: Long,
  ): T? {
    val currentBudget = currentBudgetMillis(totalTimeoutMillis)
    val lastKnownBudget = (totalTimeoutMillis - currentBudget).coerceAtLeast(0L)
    attempt(currentBudget, current)?.let { return it }
    return attempt(lastKnownBudget, lastKnown)
  }

  private suspend fun <T : Any> attempt(budgetMillis: Long, read: suspend () -> T?): T? =
    try {
      withTimeoutOrNull(budgetMillis) { read() }
    } catch (security: SecurityException) {
      throw security
    } catch (failure: Exception) {
      // Un annullamento del chiamante si propaga; un fix fallito e' solo "niente fix".
      currentCoroutineContext().ensureActive()
      null
    }
}
