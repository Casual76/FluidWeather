package dev.pampa.fluidweather.core.cycle

import android.content.Context
import android.location.Geocoder
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.data.LastFixStore
import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.NotificationLedgerStore
import dev.pampa.fluidweather.core.data.NotificationSettingsStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.RoomVerificationStore
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.RainEventStore
import dev.pampa.fluidweather.core.model.hourAround
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.weather.OfficialAlertsClient
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherWipeEpoch
import dev.pampa.fluidweather.core.weather.WeatherWipeInvalidatedException
import dev.pampa.fluidweather.core.weather.withWeatherWipeEpoch
import dev.pampa.fluidweather.nowcast.cleaning.CalibrationMath
import dev.pampa.fluidweather.nowcast.cleaning.CleaningPipeline
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Chi ha chiesto il giro: ogni innesco ha il suo appetito di rete e di GPS. */
enum class CycleTrigger { SAMPLING_PASS, SURVEILLANCE_TICK, DAILY_SUMMARY, MANUAL }

/** Le notifiche che l'app in primo piano mostra come banner invece che in tendina. */
class InAppAlertBus {
  private val flow = MutableSharedFlow<AppNotification>(extraBufferCapacity = 8)
  val events: SharedFlow<AppNotification> = flow
  fun emit(notification: AppNotification): Boolean = flow.tryEmit(notification)
}

/** Se l'app e' davanti agli occhi dell'utente: lo dice l'Activity, lo legge il ciclo. */
class AppVisibility {
  private val state = MutableStateFlow(false)
  val inForeground: StateFlow<Boolean> = state
  fun set(visible: Boolean) {
    state.value = visible
  }
}

/** Il paese e i nomi d'area di un punto, dal geocoder del telefono: servono alle allerte ufficiali. */
data class PlaceContext(
  val countryCode: String?,
  val areaCandidates: List<String>,
  val locality: String?,
)

class PlaceContextResolver(private val context: Context) {

  private val cache = mutableMapOf<String, PlaceContext>()

  suspend fun resolve(latitude: Double, longitude: Double): PlaceContext? {
    val key = "%.2f,%.2f".format(Locale.ROOT, latitude, longitude)
    synchronized(cache) { cache[key] }?.let { return it }
    val resolved = withContext(Dispatchers.IO) {
      runCatching {
        @Suppress("DEPRECATION")
        Geocoder(context, Locale.getDefault()).getFromLocation(latitude, longitude, 1)?.firstOrNull()
      }.getOrNull()
    } ?: return null
    val result = PlaceContext(
      countryCode = resolved.countryCode,
      areaCandidates = listOfNotNull(resolved.adminArea, resolved.subAdminArea, resolved.locality),
      locality = resolved.locality ?: resolved.subAdminArea ?: resolved.adminArea,
    )
    synchronized(cache) {
      if (cache.size > 32) cache.clear()
      cache[key] = result
    }
    return result
  }
}

/** Com'e' andata: per la diagnostica e per i test del ciclo. */
data class CycleOutcome(
  val note: String,
  val snapshot: WeatherSnapshot?,
  val verdict: NowcastVerdict?,
  val delivered: List<AppNotification>,
)

/**
 * Il ciclo in background: a ogni passata del barometro (e a ogni minuto di sorveglianza) il
 * meteo si rinfresca, il verdetto si ricalcola e le notifiche escono. E' il "ritmo del
 * barometro" chiesto sul telefono il 2026-09-02: la home trova l'istantanea gia' pronta.
 *
 * Un mutex serializza le passate: worker, allarme esatto e servizio di sorveglianza possono
 * arrivare insieme, e due giri paralleli sullo stesso registro si contraddirebbero.
 */
class BackgroundCycle(
  private val locationProvider: LocationProvider,
  private val savedLocations: SavedLocationsRepository,
  private val refresher: WeatherSnapshotRefresher,
  private val pressureRepository: PressureRepository,
  private val cleaningPipeline: CleaningPipeline,
  private val calibrationStore: CalibrationStore,
  private val learningRepository: LearningRepository,
  private val samplingSettings: SamplingSettingsStore,
  private val notificationSettings: NotificationSettingsStore,
  private val ledgerStore: NotificationLedgerStore,
  private val nowcastHistory: NowcastHistoryStore,
  /** Serve solo alla potatura: la tabella delle verifiche non ha nessun altro che la sfoltisca. */
  private val verificationStore: RoomVerificationStore,
  private val nowcastUseCase: NowcastUseCase,
  /** L'ultimo fix e l'ultima volta in auto o in bici: decidono se il telefono e' ancora "qui". */
  private val lastFixStore: LastFixStore,
  private val latestActivityStore: LatestActivityStore,
  /** Serve solo alla potatura delle verifiche della pioggia. */
  private val rainEventStore: RainEventStore,
  private val officialAlerts: OfficialAlertsClient,
  private val placeContext: PlaceContextResolver,
  private val notifier: SystemNotifier,
  private val inAppAlerts: InAppAlertBus,
  private val appVisibility: AppVisibility,
  private val texts: NotificationTexts,
  private val clock: () -> Long = System::currentTimeMillis,
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  /**
   * C'e' almeno un trasporto di rete acceso.
   *
   * Solo un risparmio, mai una dichiarazione: la UI non dira' mai "sei offline" per colpa di
   * questo. "C'e' un trasporto" non e' "i provider hanno risposto" — possono essere raggiungibili
   * e rispondere tutti 500, o limitare la frequenza, o essere bloccati da un firewall. Qui il
   * predicato e' volutamente il piu' stupido possibile (proprio niente acceso: modalita' aereo),
   * perche' cosi' un falso negativo e' impossibile e un falso positivo lo gestisce comunque il
   * giro che fallisce.
   *
   * Il default e' `true`: nessun test esistente cambia comportamento.
   */
  private val networkLikelyAvailable: () -> Boolean = { true },
  /**
   * Il lavoro che non ha fretta e non e' di nessun innesco in particolare: oggi il giudice della
   * pioggia e la climatologia del posto. Si chiama a ogni giro, dopo tutto il resto: chi la passa
   * e' responsabile di limitarsi (l'ora, e' un suo throttle persistito) — qui si limita solo
   * quanto puo' tenere il mutex.
   */
  private val afterCycle: suspend () -> Unit = {},
  /**
   * La ristima delle mappe di Platt, col tempo di adesso. Le regole (ogni sei ore, per versione, la
   * prova fuori campione) stanno in `PlattRefitPolicy` e nel `PlattRefitter` che il grafo passa
   * qui: il ciclo dice soltanto "e' un buon momento", non decide niente.
   */
  private val plattRefit: suspend (Long) -> Unit = {},
  /** Guardiano condiviso con `wipeAllData` / `wipeOnRemoteSignOut`: impedisce a un ciclo avviato prima del wipe di scrivere dopo. */
  private val wipeGuard: DataWipeGuard? = null,
  /** Nota opzionale di Aria (`AiAssistOrigin.Background`) per arricchire il riepilogo del mattino senza bloccarlo. */
  private val morningAriaEnricher: (suspend (AppNotification, Long) -> String?)? = null,
) {

  private val mutex = Mutex()

  suspend fun run(trigger: CycleTrigger): CycleOutcome = mutex.withLock {
    try {
      withWeatherWipeEpoch(wipeGuard) { epoch ->
        runInEpoch(trigger, epoch)
      }
    } catch (_: WeatherWipeInvalidatedException) {
      CycleOutcome(texts.cycleNoPosition(), null, null, emptyList())
    }
  }

  private suspend fun runInEpoch(trigger: CycleTrigger, epoch: WeatherWipeEpoch?): CycleOutcome {
    val now = clock()
    epoch?.checkCurrent()
    val point = resolvePoint(now, epoch)
    epoch?.checkCurrent()
    if (point == null) {
      val outcome = CycleOutcome(texts.cycleNoPosition(), null, null, emptyList())
      record(now, outcome, epoch)
      return outcome
    }
    val (key, latitude, longitude) = point

    // 1) Il giro meteo, ma solo se serve davvero: un'istantanea abbastanza giovane vale quanto
    // un giro nuovo, e costa zero. La soglia e' un fatto dei dati, non di chi ha chiamato
    // (vedi RefreshBudget), cosi' vale anche per i chiamanti che non esistono ancora.
    val cadenceMillis = samplingSettings.current().mode.cadenceMinutes * 60_000L
    val enough = RefreshBudget.enoughMillis(trigger, cadenceMillis)
    val cached = refresher.fresh(key, latitude, longitude, maxAgeMillis = DataAge.SHOWABLE_AGE_MILLIS)
    epoch?.checkCurrent()
    val snapshot = when {
      cached != null && cached.ageMillis(now) <= enough -> cached
      // Senza nemmeno un trasporto acceso il giro fallirebbe dopo dieci timeout in parallelo.
      !networkLikelyAvailable() -> cached
      else -> try {
        refresher.refresh(key, latitude, longitude)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: cached
    }
    epoch?.checkCurrent()

    // 2) Il verdetto locale (stadi 1-5) dal caso d'uso condiviso con la home (fase 19): barometro
    // pulito + contesto dell'opinione piu' completa; lo storico dei verdetti si scrive qui.
    //
    // **Solo se il punto e' dove sei.** Senza permesso di posizione il ciclo ripiega sulla prima
    // localita' salvata, e allora il barometro di questo telefono non parla di quel posto: un
    // verdetto calcolato li' sarebbe un'allerta per una citta' dove il sensore non c'e', e
    // finirebbe anche nello storico e nella classifica del benchmark.
    val here = key == WeatherSnapshot.GPS_KEY
    val nowcast = if (here) nowcastUseCase.evaluate(
      snapshot, now, calibrationProgress = null, record = true, pointLatitude = latitude, pointLongitude = longitude,
    ) else null
    val cleaning = nowcast?.cleaning
    val features = nowcast?.features
    val explanation = nowcast?.explanation
    val verdict = explanation?.verdict
    // L'iscrizione alla classifica pioggia e la riga dell'archivio da cui si impara non si fanno
    // piu' qui: le scrive il registratore dei giri (`LocalRoundRegistrar`), dal gancio del refresher,
    // con lo stesso istante del giro per il barometro, i provider e i riferimenti. Quando `refresh`
    // torna il giro e' gia' iscritto; qui resta quello che dipende dal verdetto di questo passo.
    val registeredNow = snapshot?.predictionsRegisteredAtMillis?.let { abs(now - it) < 5 * 60_000L } == true
    if (explanation != null && features != null && registeredNow) {
      refineCalibration(cleaning, snapshot, now, epoch)
    }
    epoch?.checkCurrent()
    // La ristima non dipende da questo verdetto ne' da questo giro: legata al giro iscritto adesso
    // saltava ogni volta che il ciclo non coincideva con un giro dei provider. Il passo di sei ore
    // e la versione li decide la politica, non il ciclo.
    if (here) {
      try {
        plattRefit(now)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Non blocca il resto del ciclo.
      }
    }
    epoch?.checkCurrent()

    // 3) Le allerte ufficiali, solo se il canale e' acceso: niente rete per niente.
    val settings = notificationSettings.current()
    val context = if (settings.officialAlerts || trigger == CycleTrigger.DAILY_SUMMARY) {
      try {
        placeContext.resolve(latitude, longitude)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
    } else {
      null
    }
    val alerts: List<OfficialAlert> = if (settings.officialAlerts && context != null) {
      try {
        officialAlerts.forPoint(latitude, longitude, context.countryCode, context.areaCandidates)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        emptyList()
      }
    } else {
      emptyList()
    }
    epoch?.checkCurrent()

    // 4) La politica decide, il registro ricorda, la consegna sceglie il mezzo.
    // Stessa soglia della riga in testata: l'app e il centro notifiche devono essere d'accordo su
    // cosa vuol dire "fresco", e un numero solo e' l'unico modo perche' lo restino.
    val ledger = ledgerStore.current()
    val decision = AlertPolicy.decide(
      texts = texts,
      inputs = AlertInputs(
        nowMillis = now,
        zone = zone(),
        settings = settings,
        ledger = ledger,
        verdict = verdict,
        // Le ore fuse servono a decidere l'inizio e la fine della pioggia. Dopo la correzione
        // del giro a vuoto qui puo' arrivare la previsione IN CACHE, e annunciare "pioggia alle
        // 16" leggendo un bundle di cinque ore fa sarebbe una bugia con l'orologio sbagliato.
        // Il barometro invece continua: quello e' il sensore di questo telefono e non aspetta
        // nessuno — ed e' proprio quando manca la rete che serve di piu'.
        fusedHours = DataAge.hoursForDecisions(snapshot?.fused?.hours.orEmpty(), snapshot?.fetchedAtMillis, now),
        officialAlerts = alerts,
        // Chi sta gia' prendendo la pioggia non ha bisogno che il telefono gliela annunci.
        rainingNow = nowcast?.observation?.rainingNow == true,
      ),
    )
    epoch?.checkCurrent()
    val delivered = mutableListOf<AppNotification>()
    // Aggiorna il ledger di ciascuna notifica SOLO se `deliver(...)` ha confermato la consegna
    // (`posted == true`): un invio rifiutato o fallito non deve mai bruciare la memoria dell'evento
    // ne' silenziare un ripiego ad alta priorita' (es. allerta barometro se il canale Precipitazioni
    // e' stato disattivato dall'utente nelle impostazioni di sistema).
    var nextLedger = decision.baseLedger
    var cancelNowcast = decision.cancelNowcastAlert
    for (item in decision.planned) {
      val posted = if (epoch != null) epoch.write { deliver(item.notification) } else deliver(item.notification)
      if (posted) {
        delivered += item.notification
        nextLedger = item.applyToLedger(nextLedger)
        if (item.cancelNowcastOnDeliver) cancelNowcast = true
      } else {
        val fallback = item.fallbackOnUndelivered
        if (fallback != null) {
          val fallbackPosted = if (epoch != null) epoch.write { deliver(fallback.notification) } else deliver(fallback.notification)
          if (fallbackPosted) {
            delivered += fallback.notification
            nextLedger = fallback.applyToLedger(nextLedger)
          }
        }
      }
    }
    if (cancelNowcast) {
      if (epoch != null) epoch.write { notifier.cancel(AlertPolicy.NOWCAST_ID) }
      else notifier.cancel(AlertPolicy.NOWCAST_ID)
    }

    // 5) La potatura degli archivi, una volta al giorno.
    //
    // Qui e non in un lavoro suo: il ramo del riepilogo gira gia' esattamente una volta al giorno
    // e tiene gia' il mutex, quindi non serve ne' un altro schedulatore ne' un'altra sveglia. Le
    // quattro funzioni erano tutte scritte e nessuna aveva un chiamante: `pressure_samples`
    // cresceva per sempre, ed e' proprio l'archivio su cui vive l'offline.
    if (trigger == CycleTrigger.DAILY_SUMMARY) pruneArchives(now, epoch)

    // 6) Il riepilogo, quando e' la sua ora e non e' gia' uscito oggi.
    if (trigger == CycleTrigger.DAILY_SUMMARY && settings.dailySummary) {
      val today = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate().toEpochDay()
      if (nextLedger.summaryEpochDay != today) {
        val summary = DailySummary.compose(
          nowMillis = now,
          zone = zone(),
          hours = snapshot?.fused?.hours ?: emptyList(),
          verdict = verdict,
          pressureTrendHpaPerHour = cleaning?.latest?.trendHpaPerHour,
          locationName = context?.locality,
          texts = texts,
          dataAtMillis = snapshot?.fetchedAtMillis,
        )
        if (summary != null) {
          val enriched = enrichDailySummaryWithAria(summary, now, morningAriaEnricher)
          val posted = if (epoch != null) epoch.write { deliver(enriched) } else deliver(enriched)
          if (posted) {
            delivered += enriched
            nextLedger = nextLedger.copy(summaryEpochDay = today)
          }
        }
      }
    }

    val note = texts.cycleNote(
      nowMillis = now,
      zone = zone(),
      trigger = trigger,
      providersResponding = snapshot?.providersResponding,
      providersTotal = snapshot?.fetches?.size,
      fromSnapshot = snapshot != null && snapshot === cached,
      level = verdict?.level,
      delivered = delivered.size,
    )
    val outcome = CycleOutcome(note, snapshot, verdict, delivered)
    if (epoch != null) {
      epoch.write { ledgerStore.update { nextLedger.copy(lastCycleAtMillis = now, lastCycleNote = note) } }
    } else {
      ledgerStore.update { nextLedger.copy(lastCycleAtMillis = now, lastCycleNote = note) }
    }

    // 7) Per ultimo il lavoro senza fretta: a notifiche consegnate e registro scritto, un giudice
    // lento non puo' ritardare niente a nessuno. Ma tiene il mutex, quindi ha un tetto: un giro di
    // rete appeso non deve bloccare tutti i cicli che verranno.
    epoch?.checkCurrent()
    try {
      withTimeoutOrNull(AFTER_CYCLE_TIMEOUT_MILLIS) { afterCycle() }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Non invalida l'esito gia' completato del ciclo.
    }
    return outcome
  }

  /**
   * Le cinque potature, ognuna col suo motivo scritto dove vive la costante.
   *
   * Una per una sotto [WeatherWipeEpoch]: un errore di disco su un archivio non blocca gli altri,
   * ma un wipe concorrente o una cancellazione interrompono subito la potatura.
   */
  private suspend fun pruneArchives(now: Long, epoch: WeatherWipeEpoch?) {
    suspend fun safePrune(block: suspend () -> Unit) {
      try {
        if (epoch != null) epoch.write { block() } else block()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Non blocca gli altri archivi ne' il riepilogo.
      }
    }
    safePrune { pressureRepository.prune(now) }
    safePrune { nowcastHistory.prune(now) }
    safePrune { learningRepository.prune(now) }
    safePrune { verificationStore.prune(now) }
    safePrune { rainEventStore.prune(now) }
  }

  /**
   * Un confronto l'ora fra locale corretto e riferimento: il bias insegue, la fiducia sale.
   *
   * Si controlla l'eta' dell'**istantanea**, non solo quella dell'ora prevista dentro: guardare
   * `hourAround` e basta lasciava passare un giro di dodici ore prima, perche' una previsione
   * vecchia contiene comunque un'ora vicina ad adesso. Offline il bias inseguiva cosi' un
   * riferimento che non descriveva piu' niente, un ventesimo di residuo per volta, per giorni.
   *
   * Meglio non limare che limare storto: una taratura non aggiornata resta valida, una taratura
   * spostata verso un riferimento sbagliato no, e nessuno se ne accorge.
   */
  private suspend fun refineCalibration(
    cleaning: dev.pampa.fluidweather.nowcast.cleaning.CleaningResult?,
    snapshot: WeatherSnapshot?,
    now: Long,
    epoch: WeatherWipeEpoch?,
  ) {
    val record = try {
      calibrationStore.current()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    } ?: return
    val local = cleaning?.cleaned?.lastOrNull()?.takeIf { abs(it.timestampMillis - now) <= 30 * 60_000L } ?: return
    val fresh = snapshot?.takeIf { it.ageMillis(now) <= REFINE_MAX_SNAPSHOT_AGE_MILLIS } ?: return
    val hour = fresh.fused.hourAround(now) ?: return
    val reference = hour.values[FusionVariables.PRESSURE_MSL]?.value ?: return
    val refined = CalibrationMath.refine(record, local.seaLevelPressureHpa, reference, now)
    try {
      if (epoch != null) epoch.write { calibrationStore.save(refined) } else calibrationStore.save(refined)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Una mancata scrittura di affinamento non deve bloccare il ciclo.
    }
  }

  /** In primo piano il banner in-app, altrimenti la tendina (decisione 2026-09-02). */
  private fun deliver(notification: AppNotification): Boolean =
    if (appVisibility.inForeground.value) inAppAlerts.emit(notification) else notifier.post(notification)

  /**
   * Dove fare il giro: il posto del telefono se lo si puo' dire, altrimenti la prima localita'
   * salvata. La decisione e' di [PointResolver] (pura, provata); qui si raccolgono solo i fatti.
   *
   * Il fix nuovo in background spesso non arriva: senza l'ultimo fix recente il giro finiva sulla
   * localita' salvata, dove il barometro non parla, e la classifica perdeva il caso.
   */
  private suspend fun resolvePoint(now: Long, epoch: WeatherWipeEpoch?): ResolvedPoint? {
    val permitted = locationProvider.hasPermission()
    val current = if (permitted) {
      locationProvider.snapshot(
        timeoutMillis = LOCATION_TIMEOUT_MILLIS,
        observedWipeGeneration = epoch?.observed,
      )
    } else {
      null
    }
    epoch?.checkCurrent()
    val lastFix = try {
      lastFixStore.current()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    val lastInTransit = try {
      latestActivityStore.lastInTransitMillis()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    epoch?.checkCurrent()
    return PointResolver.resolve(
      nowMillis = now,
      locationPermitted = permitted,
      currentFix = current?.let { FixSample(it.latitude, it.longitude, it.fixedAtMillis ?: now) },
      lastFix = lastFix?.let { FixSample(it.latitude, it.longitude, it.fixedAtMillis) },
      lastInTransitMillis = lastInTransit,
      firstSavedPlace = savedLocations.places.first().firstOrNull { !it.isGps },
    )
  }

  private suspend fun record(now: Long, outcome: CycleOutcome, epoch: WeatherWipeEpoch?) {
    if (epoch != null) {
      epoch.write { ledgerStore.update { it.copy(lastCycleAtMillis = now, lastCycleNote = outcome.note) } }
    } else {
      ledgerStore.update { it.copy(lastCycleAtMillis = now, lastCycleNote = outcome.note) }
    }
  }

  companion object {
    /**
     * Oltre tre ore un giro non e' piu' un riferimento con cui correggere un barometro: e' lo
     * stesso numero che usa la taratura iniziale, e per la stessa ragione.
     */
    private const val REFINE_MAX_SNAPSHOT_AGE_MILLIS = 3 * 3_600_000L

    /** Un'istantanea piu' vecchia di cosi' non si mostra nemmeno come ripiego. */

    private const val LOCATION_TIMEOUT_MILLIS = 15_000L

    /**
     * Il tetto del lavoro di [afterCycle]: sono fino a otto richieste del giudice e due della
     * climatologia, con quindici secondi di connessione e trenta di lettura ciascuna. Tre minuti
     * bastano a una rete lenta e non tengono il mutex per una rete appesa.
     */
    private const val AFTER_CYCLE_TIMEOUT_MILLIS = 3 * 60_000L
    private const val MAX_ARIA_BRIEF_CODE_POINTS = 220
    private val CONTROL_AND_FORMAT = Regex("[\\p{Cc}\\p{Cf}]")
    private val MULTI_SPACE = Regex("\\s+")

    internal suspend fun enrichDailySummaryWithAria(
      summary: AppNotification,
      nowMillis: Long,
      enricher: (suspend (AppNotification, Long) -> String?)?,
    ): AppNotification {
      if (enricher == null) return summary
      val ariaNote = try {
        enricher.invoke(summary, nowMillis)?.let { formatAriaBriefNote(it) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      } ?: return summary
      val existingBig = summary.bigText?.takeIf { it.isNotBlank() } ?: summary.text
      return summary.copy(bigText = "$existingBig\n\n$ariaNote")
    }

    internal fun formatAriaBriefNote(raw: String, maxCodePoints: Int = MAX_ARIA_BRIEF_CODE_POINTS): String? {
      val cleaned = raw
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .replace(CONTROL_AND_FORMAT, "")
        .replace(MULTI_SPACE, " ")
        .trim()
      if (cleaned.isEmpty()) return null
      val prefixed = if (cleaned.startsWith("Aria:", ignoreCase = true)) cleaned else "Aria: $cleaned"
      if (prefixed.codePointCount(0, prefixed.length) <= maxCodePoints) return prefixed
      val endOffset = prefixed.offsetByCodePoints(0, maxCodePoints)
      return prefixed.substring(0, endOffset).trimEnd()
    }
  }
}
