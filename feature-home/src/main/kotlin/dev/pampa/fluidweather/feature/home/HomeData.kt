package dev.pampa.fluidweather.feature.home

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.data.CalibrationStore
import dev.pampa.fluidweather.core.data.HomeLayoutStore
import dev.pampa.fluidweather.core.data.LearningRepository
import dev.pampa.fluidweather.core.data.LearningStore
import dev.pampa.fluidweather.core.data.NowcastHistoryStore
import dev.pampa.fluidweather.core.data.PressureRepository
import dev.pampa.fluidweather.core.data.SamplingSettingsStore
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.AirQualityNow
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.BarometerReadiness
import dev.pampa.fluidweather.core.model.CalibrationBurst
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.RainNormInput
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.ProviderCurrent
import dev.pampa.fluidweather.core.model.SolarEphemeris
import dev.pampa.fluidweather.core.model.SunTimes
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.ResolvedWeatherZone
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.model.nearestHourToday
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.model.todayRange
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.PhoneGeocoder
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.WeatherGlanceSummary
import dev.pampa.fluidweather.core.weather.AirQualityClient
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.FetchFailureKind
import dev.pampa.fluidweather.core.weather.GeocodingClient
import dev.pampa.fluidweather.core.weather.failureKindOf
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.NowcastUseCase
import dev.pampa.fluidweather.core.weather.RainCorrection
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.learning.NowcastExplanation
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.data.RoutineWindowStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.catch
import dev.pampa.fluidweather.core.weather.WeatherBriefService
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tutto quello che la home tocca; lo costruisce :app dal suo grafo. */
class HomeDependencies(
  /** L'istantanea del ciclo in background e il giro quando serve (fase 11). */
  val snapshotRefresher: WeatherSnapshotRefresher,
  val snapshotStore: WeatherSnapshotStore,
  val samplingSettings: SamplingSettingsStore,
  val locationProvider: LocationProvider,
  val pressureRepository: PressureRepository,
  val nowcastHistory: NowcastHistoryStore,
  val calibrationStore: CalibrationStore,
  val calibrationController: CalibrationController,
  val learningRepository: LearningRepository,
  val learningStore: LearningStore,
  /** Gli stadi 1-5 in un punto solo, condiviso col ciclo in background (fase 19). */
  val nowcast: NowcastUseCase,
  val airQualityClient: AirQualityClient,
  val appearanceStore: AppearanceSettingsStore,
  val layoutStore: HomeLayoutStore,
  val savedLocations: SavedLocationsRepository,
  val selectedPlaceStore: SelectedPlaceStore,
  val geocodingClient: GeocodingClient,
  /** La home deriva l'accento dal meteo e lo consegna al tema dell'app. */
  val onWeatherAccent: (AccentPreset) -> Unit,
  /**
   * Il dispositivo ha un barometro. Senza (il Galaxy Tab S9 su cui si e' visto, 2026-09-26) la
   * tessera del nowcast restava in home a dire "appena cominciata" per sempre: senza sensore la
   * home fa come fuori casa — niente nowcast, la pressione dai provider.
   */
  val barometerAvailable: Boolean = true,
  val weatherBriefService: WeatherBriefService,
  val weatherSummaryGateway: dev.pampa.fluidweather.core.model.WeatherSummaryGateway,
  val dataGeneration: () -> Long,
  val routineWindowStore: RoutineWindowStore,
  /** Optional name lookup, isolated from the weather/local-data load. */
  val resolveLocationName: suspend (Context, Double, Double) -> String? = ::resolveGpsLocationName,
  /** Le allerte ufficiali del punto; un controllo che non riesce (rete, geocoder) e' «non verificabile». */
  val fetchOfficialAlerts: suspend (latitude: Double, longitude: Double, nowMillis: Long) -> CapResolution =
    { _, _, _ -> CapResolution(emptyList(), coverage = AlertCoverage.OFF) },
  /**
   * Ondata 2c-4a · I giudizi della classifica pioggia emessi da [sinceMillis] (il diario «Chi ci ha preso, per te»). Sola
   * lettura dal database locale, niente rete; di serie vuoto (nessun diario).
   */
  val rainVerificationsSince: suspend (sinceMillis: Long) -> List<RainEventVerification> = { emptyList() },
  /**
   * Ondata 2c-4a · La norma della pioggia della cella del punto dalla climatologia locale **già su disco** (niente rete):
   * null se la cella non c'è o ha pochi casi.
   */
  val rainNorm: suspend (latitude: Double, longitude: Double, nowMillis: Long, zone: ZoneId) -> RainNormInput? = { _, _, _, _ -> null },
  /** Le allerte sullo schermo mentre l'Activity rinasce; vive quanto il processo. */
  val alertsMemory: HomeAlertsMemory = HomeAlertsMemory(),
)

/**
 * Le allerte ufficiali che la Home mostrava andandosene. Chi gira il tablet la fa rinascere, e per richiederle serve prima una
 * posizione, che puo' metterci secondi: nel frattempo la barra spariva e il foglio aperto si perdeva. Vale un minuto, il tempo di
 * rinascere: dopo si aspetta il servizio.
 */
class HomeAlertsMemory {
  private class Seen(
    val alerts: List<OfficialAlert>, val unverified: Boolean, val source: OfficialAlertSource?, val point: GeoPoint?, val atMillis: Long, val generation: Long,
  )
  private val seen = mutableMapOf<Long, Seen>()

  internal fun keep(placeId: Long, state: HomeUiState, nowMillis: Long, generation: Long) {
    seen[placeId] = Seen(state.officialAlerts, state.officialAlertsUnverified, state.officialAlertsSource, state.officialAlertsPoint, nowMillis, generation)
  }

  /** Il servizio ha risposto: quello che si era visto prima non serve piu'. */
  internal fun forget(placeId: Long) {
    seen -= placeId
  }

  internal fun recall(placeId: Long, fresh: HomeUiState, nowMillis: Long, generation: Long): HomeUiState {
    val last = seen[placeId]?.takeIf { it.generation == generation && nowMillis - it.atMillis in 0..REBIRTH_MILLIS } ?: return fresh
    return fresh.copy(
      officialAlerts = last.alerts.filter { it.isActive(nowMillis) }, officialAlertsUnverified = last.unverified, officialAlertsSource = last.source,
      officialAlertsPoint = last.point,
    )
  }

  /** Come un processo nuovo. */
  fun clear() = seen.clear()

  private companion object {
    const val REBIRTH_MILLIS = 60_000L
  }
}

data class HomeUiState(
  val loading: Boolean = true,
  val hasLocation: Boolean = true,
  val locationName: String? = null,
  val latitude: Double? = null,
  val longitude: Double? = null,
  val temperatureC: Double? = null,
  val kind: WeatherKind? = null,
  val maxC: Double? = null,
  val minC: Double? = null,
  val cloudCover: Double? = null,
  val phase: DayPhase = DayPhase.DAY,
  /** Il cielo di adesso non ha piu' il sole: in testata c'e' l'icona di notte ([atTime]). */
  val night: Boolean = false,
  val verdict: NowcastVerdict? = null,
  val providersResponding: Int = 0,
  /**
   * Le ore fuse (passato recente incluso): la dispensa di tutti i widget. Dopo [atTime] portano gia' la correzione di radar
   * e barometro, la stessa di tutta l'app ([WeatherSnapshot.hoursAt]).
   */
  val fusedHours: List<FusedHour> = emptyList(),
  val airQuality: AirQualityNow? = null,
  /** Il segnale barometrico pulito (stadi 1-3): pressione e nowcast ci leggono dentro. */
  val cleaning: CleaningResult? = null,
  /** L'ultima lettura grezza del sensore, senza correzioni: il compatto della Pressione. */
  val latestRawPressureHpa: Double? = null,
  val sunTimesToday: SunTimes.Times? = null,
  /** La pioggia OSSERVATA nelle ore passate (analisi dell'opinione piu' completa): la verita' dello storico. */
  val observedPrecipitation: List<Pair<Long, Double>> = emptyList(),
  /** I verdetti delle ultime 24 ore, dallo storico: la pagina del nowcast li disegna. */
  val verdictHistory: List<NowcastVerdictRecord> = emptyList(),
  /** A che punto e' il barometro: la barra unica (raffica, poi storia) finche' non c'e' verdetto. */
  val readiness: BarometerReadiness? = null,
  /** Vero mentre il gesto di aggiornamento rifa' il giro: lo legge la rotella in cima. */
  val refreshing: Boolean = false,
  /**
   * Vero solo quando la localita' scelta e' quella dove sei.
   *
   * Il barometro e' quello del telefono: misura la pressione **qui**, non a duecento chilometri.
   * Prima il verdetto si calcolava comunque e — peggio — al modello arrivava il contesto meteo
   * della citta' lontana insieme al segnale di questo sensore: sensore di qui, contesto di la'.
   * Era il motivo per cui i numeri del nowcast cambiavano cambiando posto, che e' proprio la cosa
   * che non doveva succedere. Fuori casa il nowcast non c'e' e la pressione la danno i provider.
   */
  val barometerApplies: Boolean = true,
  /** Il dispositivo ha un barometro: decide perche' la pressione viene dai provider, e come dirlo. */
  val sensorAvailable: Boolean = true,
  /**
   * Quando risale il giro dei provider che sta in scena; null = non c'e' nessun giro in scena.
   *
   * Un campo solo, non uno stato: la soglia oltre cui diventa una frase e' una decisione di
   * presentazione ([dev.pampa.fluidweather.core.model.DataAge]), non un fatto dei dati. E niente
   * flag "l'ultimo giro e' fallito": l'unico caso in cui differirebbe dall'eta' e' "fallito ma il
   * dato e' ancora fresco", e li' la cosa giusta da dire e' niente.
   */
  val dataAtMillis: Long? = null,
  /** Il verdetto spiegato: grezzo, ricalibrato, analoghi (fase 16). */
  val nowcastExplanation: NowcastExplanation? = null,
  val dayLengthTodayMillis: Long? = null,
  val dayLengthYesterdayMillis: Long? = null,
  val weatherBrief: WeatherBrief? = null,
  val routineReadError: Boolean = false,
  /** Allerte ufficiali attive (MeteoAlarm / NWS) per la localita' in scena. */
  val officialAlerts: List<OfficialAlert> = emptyList(),
  /** L'ultimo controllo non ha potuto dire niente del posto: il silenzio non vuol dire «nessuna allerta». */
  val officialAlertsUnverified: Boolean = false,
  /** Il servizio del paese; null se non c'e' o se il paese non si sa. */
  val officialAlertsSource: OfficialAlertSource? = null,
  /** Dove si e' fatto il controllo che le ha trovate: vedi [at]. */
  val officialAlertsPoint: GeoPoint? = null,
  /** Radar e barometro di qui, dall'istantanea: li applica [atTime]. */
  val rain: RainCorrection? = null,
  /** Ondata 2c-4a · Le ore passate dei giorni scorsi, dello stesso posto (dall'istantanea): ieri contro oggi, benessere. */
  val dayArchive: DayArchive? = null,
  /** Ondata 2c-4a · Il fuso dell'istantanea (quello dei provider): vedi [placeZone]. */
  val snapshotZoneId: String? = null,
  /** La temperatura attuale dell'istantanea: rientra in massima e minima di oggi. */
  val providerCurrent: ProviderCurrent? = null,
  /** Il grafico «prossime 2 ore» del riquadro, gia' passato dalla sua politica ([atTime]); null se non si mostra. */
  val nextHours: NextHoursTimeline? = null,
  /** La pioggia delle prossime ore, la stessa delle notifiche: la calcola [atTime], la leggono i chip. */
  val rainOutlook: RainOutlook? = null,
  /** Il motivo del vuoto solo quando manca la previsione. */
  val providerFailure: FetchFailureKind? = null,
) {
  /** Il fuso del posto in scena, uno per tutta la Home: «oggi» e gli orari sono i suoi, non quelli del telefono. */
  val placeZone: ZoneId get() = resolvedZone.zoneId

  /** [placeZone] e da dove si sa: se il posto non lo dice si usa quello del telefono, e lo si scrive. */
  val resolvedZone: ResolvedWeatherZone
    get() = WeatherZones.resolve(weatherBrief?.precipitation?.place?.zoneId, snapshotZoneId, ZoneId.systemDefault())
}

/**
 * Un controllo non riuscito non e' «nessuna allerta»: lo si dice, e quelle gia' mostrate restano finche' valgono. [askedAt]: dove si e'
 * chiesto; le coordinate della Home intanto possono essere passate a quelle dell'istantanea.
 */
internal fun HomeUiState.withOfficialAlerts(found: CapResolution, nowMillis: Long, askedAt: GeoPoint? = homePoint(latitude, longitude)): HomeUiState {
  val unverified = found.coverage == AlertCoverage.UNKNOWN
  val alerts = if (unverified && found.active.isEmpty()) officialAlerts else found.active
  return copy(officialAlerts = alerts.filter { it.isActive(nowMillis) }, officialAlertsUnverified = unverified, officialAlertsSource = found.source,
    officialAlertsPoint = if (unverified && found.active.isEmpty()) officialAlertsPoint else askedAt)
}

/**
 * La Home sta in quel punto. L'aria e le allerte trovate altrove non lo seguono: a Milano si leggerebbe quella di Bologna finche' il servizio tace.
 * Tre chilometri: la posizione approssimata di Android salta da una cella all'altra di due (2,83 in diagonale) anche a chi sta fermo.
 */
internal fun HomeUiState.at(latitude: Double, longitude: Double): HomeUiState {
  val moved = homePoint(this.latitude, this.longitude)
    ?.let { haversineKm(it.latitude, it.longitude, latitude, longitude) > WeatherSnapshotRefresher.MAX_DISTANCE_KM } == true
  val here = copy(latitude = latitude, longitude = longitude, hasLocation = true, airQuality = airQuality.takeUnless { moved })
  val found = officialAlertsPoint ?: return here
  if (haversineKm(found.latitude, found.longitude, latitude, longitude) <= WeatherSnapshotRefresher.MAX_DISTANCE_KM) return here
  return here.copy(officialAlerts = emptyList(), officialAlertsUnverified = false, officialAlertsSource = null, officialAlertsPoint = null)
}

/**
 * Cio' che dipende dall'ora oltre che dai dati: le ore con radar e barometro, il grafico delle prossime due ore, massima e
 * minima di oggi, il giorno e la notte. Si applica allo stato caricato, una volta: la correzione ([HomeUiState.rain]) esce gia' spesa.
 */
fun HomeUiState.atTime(nowMillis: Long): HomeUiState {
  val (min, max) = fusedHours.todayRange(nowMillis, placeZone, providerCurrent)
  val timeline = NextHoursTimelineModel.build(nowMillis, fusedHours, dataAtMillis, rain)
  val hours = rain?.applyTo(fusedHours, nowMillis) ?: fusedHours
  val brief = NextHoursRainPolicy.agreed(weatherBrief, nowMillis, timeline, hours)
  return copy(
    phase = if (latitude != null && longitude != null) SolarEphemeris.phaseAt(nowMillis, latitude, longitude) else phase,
    night = !Celestial.sunUp(nowMillis, latitude, longitude, placeZone),
    minC = min,
    maxC = max,
    kind = NextHoursRainPolicy.conditionNow(brief, hours.kindAt(nowMillis) ?: kind),
    fusedHours = hours,
    rain = null,
    nextHours = NextHoursRainPolicy.shown(weatherBrief, nowMillis, timeline),
    rainOutlook = RainOutlook.of(timeline?.let { NextHoursRainPolicy.near(weatherBrief, nowMillis, it) },
      if (dataAtMillis == null) hours else DataAge.hoursForDecisions(hours, dataAtMillis, nowMillis), nowMillis),
    weatherBrief = brief,
  )
}

/** La percepita della tessera Dettagli parte dalla temperatura fusa anche con il riepilogo in testata. */
fun HomeUiState.detailsApparentC(nowMillis: Long): Double? {
  val hour = fusedHours.nearestHour(nowMillis)?.first ?: return null
  return ApparentTemperature.celsius(
    temperatureC ?: return null,
    hour.values[FusionVariables.HUMIDITY]?.value ?: return null,
    hour.values[FusionVariables.WIND_SPEED]?.value ?: return null,
  )
}

internal data class HomeHeaderWeather(val temperatureC: Double?, val kind: WeatherKind?)

/** Arancione o rossa: la barra sale subito sotto la testata. */
internal val HomeUiState.hasSevereAlert: Boolean get() = officialAlerts.any { it.isSafetyCritical }

/** L'allerta piu' grave ancora valida, dove ce ne sta una sola. */
fun HomeUiState.leadOfficialAlert(nowMillis: Long): OfficialAlert? =
  sortOfficialAlerts(officialAlerts).firstOrNull { it.isActive(nowMillis) }

internal fun HomeUiState.forPlace(placeId: Long, nowMillis: Long): HomeUiState {
  // A Home aperta un'allerta sparisce alla sua scadenza, senza aspettare un altro giro.
  if (officialAlerts.any { !it.isActive(nowMillis) }) {
    return copy(officialAlerts = officialAlerts.filter { it.isActive(nowMillis) }).forPlace(placeId, nowMillis)
  }
  val brief = weatherBrief ?: return this
  val assessment = brief.precipitation
  // Il GPS balla di qualche metro a ogni lettura: finche' il riepilogo nuovo non arriva, quello di qui accanto vale ancora.
  val here = homePoint(latitude, longitude)
  val there = assessment.coordinates
  val moved = here != there && (here == null || there == null || haversineKm(here.latitude, here.longitude, there.latitude, there.longitude) > 2.0)
  if (assessment.place?.id != placeId || moved) {
    return copy(weatherBrief = null)
  }
  if (brief.current != null && WeatherGlanceSummary.current(brief, nowMillis) == null) {
    return copy(weatherBrief = brief.copy(current = null))
  }
  return this
}

internal fun HomeUiState.headerWeather(nowMillis: Long): HomeHeaderWeather {
  val current = weatherBrief?.current
  val hour = fusedHours.nearestHourToday(nowMillis, placeZone)
  return HomeHeaderWeather(
    current?.temperatureC ?: if (hour == null) temperatureC else hour.values[FusionVariables.TEMPERATURE]?.value,
    current?.kind ?: NextHoursRainPolicy.conditionNow(weatherBrief, if (hour == null) kind else fusedHours.kindAt(nowMillis)),
  )
}

/** Il foglio e il pannello del tablet seguono lo stesso orologio della Home. */
internal val LocalHomeNow = compositionLocalOf<Long?> { null }

/**
 * L'ora della Home: scatta ogni minuto e quando arriva qualcosa di nuovo. Senza il secondo scatto quello che si e' appena
 * scaricato sarebbe «del futuro» fino al minuto dopo, e la testata passerebbe dalla temperatura attuale a quella dell'ora.
 */
@Composable
internal fun rememberHomeNow(arrived: HomeUiState): Long {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var minute by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (true) {
        minute = System.currentTimeMillis()
        delay(60_000L - minute % 60_000L)
      }
    }
  }
  return remember(minute, arrived.weatherBrief, arrived.dataAtMillis) { System.currentTimeMillis() }
}

internal val HomeUiState.providerMessageRes: Int
  get() = when {
    loading -> R.string.common_waiting_providers
    !hasLocation -> R.string.tile_needs_location
    providerFailure == FetchFailureKind.NETWORK -> R.string.radar_trouble_network
    providerFailure == FetchFailureKind.PROVIDER -> R.string.common_providers_unavailable
    else -> R.string.widget_no_recent_data
  }

/** C'e' ancora qualcosa da dire da adesso in avanti: le sole ore passate, conservate dal giro prima, sono una Home vuota. */
private fun HomeUiState.hasHoursAhead(): Boolean = fusedHours.overlapping(System.currentTimeMillis()).isNotEmpty()

internal fun HomeUiState.finishLoad(error: Throwable?, online: Boolean): HomeUiState = copy(
  loading = false,
  refreshing = false,
  providerFailure = when {
    hasHoursAhead() -> null
    !online -> FetchFailureKind.NETWORK
    error != null -> failureKindOf(error)
    else -> FetchFailureKind.PROVIDER
  },
)

/** Il primo valore e' la rete all'apertura. Al ritorno si aspetta l'esito del giro gia' in corso. */
internal suspend fun retryHomeOnReconnect(online: Flow<Boolean>, home: Flow<HomeUiState>, retry: () -> Unit) {
  online.distinctUntilChanged().drop(1).collectLatest { connected ->
    if (connected && !home.first { !it.loading }.hasHoursAhead()) retry()
  }
}

/** Quanto si aspetta al massimo un fix per un giro silenzioso: la ripresa non deve inchiodarsi. */
private const val SILENT_FIX_TIMEOUT_MILLIS = 5_000L

/** La cadenza di ripiego quando le impostazioni non rispondono: la bilanciata. */
private const val DEFAULT_CADENCE_MILLIS = 15 * 60_000L

/**
 * Il caricamento della home: posizione -> l'ISTANTANEA del ciclo in background, subito -> il
 * giro dei provider solo se l'istantanea e' piu' vecchia della cadenza del barometro -> verdetto
 * locale (fasi 2-5, col contesto dell'opinione piu' completa) -> nome del posto. Poi la home
 * resta in ascolto: ogni istantanea nuova scritta dal ciclo la aggiorna mentre e' aperta.
 * Ogni passo aggiorna lo stato appena sa qualcosa: il cielo cambia colore prima dell'ultimo
 * dettaglio.
 */
/** Lo stato della home e il gesto che lo rifa': quello che serve alla schermata. */
class HomeStateHandle(
  val state: State<HomeUiState>,
  /** Rifa' tutto adesso, posizione compresa. Non si aspetta: lo stato racconta come va. */
  val refresh: () -> Unit,
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
fun rememberHomeState(deps: HomeDependencies, place: Place, active: Boolean = true): HomeStateHandle {
  val context = LocalContext.current
  // Different locations have different holders: no frame can pair a new name with old weather.
  val holder = remember(deps, place) { mutableStateOf(HomeUiState(
    phase = phaseFromClock(), locationName = place.name.takeIf { it.isNotBlank() },
    latitude = homePoint(place.latitude, place.longitude)?.latitude,
    longitude = homePoint(place.latitude, place.longitude)?.longitude,
    sensorAvailable = deps.barometerAvailable,
    barometerApplies = place.isGps && deps.barometerAvailable,
  ).let { deps.alertsMemory.recall(place.id, it, System.currentTimeMillis(), deps.dataGeneration()) }) }
  DisposableEffect(deps, place) {
    onDispose { deps.alertsMemory.keep(place.id, holder.value, System.currentTimeMillis(), deps.dataGeneration()) }
  }
  var briefSnapshot by remember(deps, place) { mutableStateOf<WeatherSnapshot?>(null) }
  var invalidatedBefore by remember(deps) { mutableStateOf<Long?>(null) }
  var wiped by remember(deps, place) { mutableStateOf(false) }
  val key = if (place.isGps) WeatherSnapshot.GPS_KEY else WeatherSnapshot.keyFor(place.id)
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  // Cresce a ogni pull to refresh, ed e' la chiave che fa ripartire il caricamento da capo.
  var reloads by remember { mutableIntStateOf(0) }
  var reconnects by remember { mutableIntStateOf(0) }

  LaunchedEffect(deps, place, reloads, reconnects, active, lifecycle, wiped) {
    if (!active || wiped) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      coroutineScope {
        // Il corpo qui sotto scrive in `value` come prima: e' lo stesso caricamento, spostato.
        val loadGeneration = deps.dataGeneration()
        var value by GenerationHomeState(holder, deps.dataGeneration, loadGeneration, currentCoroutineContext())
        value = value.copy(loading = true, refreshing = reloads > 0, providerFailure = null)
        launch {
          retryHomeOnReconnect(FluidDeviceConditions.state.map { it.online }, snapshotFlow { holder.value }) {
            if (!wiped && deps.dataGeneration() == loadGeneration) reconnects++
          }
        }
        val now = System.currentTimeMillis()
        val key = if (place.isGps) WeatherSnapshot.GPS_KEY else WeatherSnapshot.keyFor(place.id)

        // 0) Quello che si sa gia', PRIMA di chiedere qualcosa a chiunque — GPS compreso.
        //
        // Era il difetto piu' grosso dell'offline, e si vedeva anche online: la posizione si risolveva
        // per prima, e con un fix lento erano fino a dieci secondi di testata a "—" con un'istantanea
        // perfetta sul disco. Senza fix del tutto (al chiuso, permesso negato, modalita' aereo) si
        // usciva subito e la schermata restava **vuota**. Ma l'istantanea porta dentro di se' le
        // proprie coordinate: per dipingere il cielo e sapere che ore sono non serve il GPS.
        //
        // E si legge con `lastKnown`, senza limite di distanza: cosa vale la pena mostrare lo decide
        // l'eta' dichiarata in testata, non un taglio muto a tre chilometri.
        val known = homeReadSnapshot(deps.dataGeneration, loadGeneration,
          read = { homeCatching { deps.snapshotRefresher.lastKnown(key) }.getOrNull() },
          accepts = {
            homeSnapshotMatches(place, homePoint(if (place.isGps) it.latitude else place.latitude,
              if (place.isGps) it.longitude else place.longitude), it) &&
              (invalidatedBefore == null || it.fetchedAtMillis > invalidatedBefore!!) &&
              it.ageMillis(now) <= DataAge.SHOWABLE_AGE_MILLIS
          },
          backfill = { if (!place.isGps) deps.savedLocations.backfillZoneId(place.id, it.zoneId) },
        )
        if (!homeReadIsCurrent(deps.dataGeneration, loadGeneration)) return@coroutineScope
        if (deps.dataGeneration() == loadGeneration) briefSnapshot = known?.copy(rain = null)
        if (known != null) {
          value = value.at(known.latitude, known.longitude)
            .copy(phase = SolarEphemeris.phaseAt(now, known.latitude, known.longitude))
            .applySnapshot(known, now, deps)
        }

        // 1) GPS o localita' scelta: da qui in poi il caricamento non sa la differenza.
        // Il fix puo' essere l'ultima posizione nota, di ore fa: il meteo si aggiorna li' lo stesso, ma
        // il giro non si iscrive alla classifica come "dov'e' il telefono" (null = la regola di sempre).
        var registerHere: Boolean? = null
        val resolved: Triple<Double, Double, String?>? = if (place.isGps) {
          homeCatching { deps.locationProvider.snapshot() }.getOrNull()
            ?.let { fix ->
              if (!fix.isFreshAt(System.currentTimeMillis())) registerHere = false
              Triple(fix.latitude, fix.longitude, null)
            }
        } else {
          Triple(place.latitude, place.longitude, place.name)
        }
        val validResolved = resolved?.takeIf { homePoint(it.first, it.second) != null }
        val latitude: Double
        val longitude: Double
        val presetName: String?
        // Senza fix ma con un'istantanea si continua con le coordinate di quella — **ma senza rifare
        // il giro**. Aggiornare la posizione di ieri e chiamarla "dove sei" sarebbe il meteo di un
        // altro posto con l'etichetta giusta: meglio un dato vecchio, dichiarato.
        var canRefresh = true
        when {
          validResolved != null -> {
            latitude = validResolved.first
            longitude = validResolved.second
            presetName = validResolved.third
          }
          known != null -> {
            latitude = known.latitude
            longitude = known.longitude
            presetName = null
            canRefresh = false
          }
          else -> {
            value = value.copy(loading = false, refreshing = false, hasLocation = false)
            return@coroutineScope
          }
        }
        if (!homeReadIsCurrent(deps.dataGeneration, loadGeneration)) return@coroutineScope
        if (presetName != null) value = value.copy(locationName = presetName)

        val phase = SolarEphemeris.phaseAt(now, latitude, longitude)
        value = value.at(latitude, longitude).copy(phase = phase)

        // 2) Il giro di rete si rifa' solo se serve: istantanea piu' vecchia della cadenza del
        //    barometro, o presa troppo lontano da qui.
        val cadenceMillis = homeCatching { deps.samplingSettings.current().mode.cadenceMinutes * 60_000L }
          .getOrDefault(DEFAULT_CADENCE_MILLIS)
        if (!homeReadIsCurrent(deps.dataGeneration, loadGeneration)) return@coroutineScope
        val cached = known?.takeIf { homeSnapshotMatches(place, homePoint(latitude, longitude), it) && (invalidatedBefore == null || it.fetchedAtMillis > invalidatedBefore!!) }
        if (known != null && cached == null) {
          // Drop weather from A when GPS resolves B, retaining this device's local archive.
          value = HomeUiState(locationName = presetName, latitude = latitude, longitude = longitude,
            phase = phase, sensorAvailable = deps.barometerAvailable,
            barometerApplies = place.isGps && deps.barometerAvailable,
            cleaning = value.cleaning, latestRawPressureHpa = value.latestRawPressureHpa,
            verdictHistory = value.verdictHistory, readiness = value.readiness,
            // Quelle rimaste dopo [at] sono di qui.
            officialAlerts = value.officialAlerts, officialAlertsUnverified = value.officialAlertsUnverified,
            officialAlertsSource = value.officialAlertsSource, officialAlertsPoint = value.officialAlertsPoint)
          briefSnapshot = null
        }
        val needsRefresh = cached == null || cached.fused.hours.overlapping(now).isEmpty() ||
          cached.ageMillis(now) !in -WeatherSnapshotRefresher.CLOCK_SKEW_MILLIS..cadenceMillis
        val attempt = if (canRefresh && needsRefresh) {
          homeCatching { deps.snapshotRefresher.refresh(key, latitude, longitude, registerPredictions = registerHere) }
        } else null
        val snapshotCandidate = attempt?.getOrNull() ?: cached
        val snapshot = homeCatching { deps.snapshotRefresher.lastKnown(key) }.getOrNull()
          ?.takeIf { homeSnapshotMatches(place, homePoint(latitude, longitude), it) && (invalidatedBefore == null || it.fetchedAtMillis > invalidatedBefore!!) }
          ?: snapshotCandidate?.takeIf { homeSnapshotMatches(place, homePoint(latitude, longitude), it) && (invalidatedBefore == null || it.fetchedAtMillis > invalidatedBefore!!) }
        if (!homeReadIsCurrent(deps.dataGeneration, loadGeneration)) return@coroutineScope
        briefSnapshot = snapshot?.copy(rain = null)
        if (!place.isGps && snapshot != null) deps.savedLocations.backfillZoneId(place.id, snapshot.zoneId)
        if (!homeReadIsCurrent(deps.dataGeneration, loadGeneration)) return@coroutineScope
        if (snapshot != null && snapshot !== known) value = value.applySnapshot(snapshot, now, deps)

        value = value.withSunOf(place, snapshot, latitude, longitude, now)

        // Il verdetto locale (stadi 1-5) dal caso d'uso condiviso col ciclo in background (fase 19):
        // barometro pulito + contesto dell'opinione piu' completa (dall'istantanea), registrato nello
        // storico. **Solo dove sei**: su una citta' lontana questo sensore non ha niente da dire, e
        // registrarne il verdetto sporcherebbe anche lo storico con previsioni di un altro posto.
        if (place.isGps && deps.barometerAvailable) {
          val nowcast = homeCatching { withContext(Dispatchers.Default) { deps.nowcast.evaluate(
            snapshot = snapshot,
            nowMillis = now,
            calibrationProgress = deps.calibrationController.progress.value?.let { it.completedSeconds to it.totalSeconds },
            record = true,
            pointLatitude = latitude,
            pointLongitude = longitude,
            failOnLocalReadError = true,
          ) } }.getOrNull()
          // Ordinary local failures preserve the last local fields and cannot abort
          // weather work. homeCatching still propagates structured cancellation.
          if (nowcast != null) {
            homeCatching { deps.snapshotStore.correctRain(key, GeoPoint(latitude, longitude)) {
              it.withBarometer(now, nowcast.verdict, nowcast.historyHours)
            } }
            val history = homeCatching { deps.nowcastHistory.since(now - 24 * 3_600_000L) }.getOrElse { value.verdictHistory }
            value = value.copy(
              barometerApplies = true,
              verdict = nowcast.verdict,
              cleaning = nowcast.cleaning,
              latestRawPressureHpa = nowcast.latestRawPressureHpa,
              verdictHistory = history,
              nowcastExplanation = nowcast.explanation,
              readiness = nowcast.readiness,
            )
          }
        } else {
          value = value.copy(
            barometerApplies = false,
            verdict = null,
            cleaning = null,
            latestRawPressureHpa = null,
            verdictHistory = emptyList(),
            nowcastExplanation = null,
            readiness = null,
          )
        }

        // Forecast/local acquisition is complete even if local acquisition failed.
        // Auxiliary air/name lookups must not hold the refresh indicator open.
        value = value.finishLoad(attempt?.exceptionOrNull(), FluidDeviceConditions.current.online)

        val air = homeCatching { deps.airQualityClient.now(latitude, longitude) }.getOrNull()
        if (air != null && homeReadIsCurrent(deps.dataGeneration, loadGeneration)) {
          value = value.copy(airQuality = air)
        }

        val official = homeCatching { deps.fetchOfficialAlerts(latitude, longitude, now) }.getOrNull() ?: CapResolution(emptyList())
        if (homeReadIsCurrent(deps.dataGeneration, loadGeneration)) {
          value = value.withOfficialAlerts(official, now, homePoint(latitude, longitude))
          if (official.coverage != AlertCoverage.UNKNOWN) deps.alertsMemory.forget(place.id)
        }

        if (presetName == null) {
          val name = homeCatching { deps.resolveLocationName(context, latitude, longitude) }.getOrNull()
          if (name != null) value = value.copy(locationName = name)
        }

        // La raffica di taratura, se gira, muove la barra in tempo reale.
        launch {
          deps.calibrationController.progress.collect { progress ->
            val current = value.readiness ?: return@collect
            val calibrated = current.calibrated || (progress == null && homeCatching { deps.calibrationStore.current() }.getOrNull() != null)
            value = value.copy(
              readiness = current.copy(
                calibrationRunning = progress != null,
                calibrationCompletedSeconds = progress?.completedSeconds ?: 0,
                calibrationTotalSeconds = progress?.totalSeconds ?: CalibrationBurst.DURATION_SECONDS,
                calibrationWaiting = progress?.waitingForStillness == true,
                calibrated = calibrated,
              ),
            )
          }
        }


      }
    }
  }

  // Observe invalidation even while covered/paused. A wipe cannot resurrect in-flight inputs.
  LaunchedEffect(deps, place, reloads) {
    val observed = deps.dataGeneration()
    while (true) {
      if (deps.dataGeneration() != observed) {
        invalidatedBefore = System.currentTimeMillis()
        wiped = true
        briefSnapshot = null
        holder.value = HomeUiState(loading = false,
          locationName = place.name.takeIf { it.isNotBlank() },
          sensorAvailable = deps.barometerAvailable, barometerApplies = place.isGps && deps.barometerAvailable)
        return@LaunchedEffect
      }
      delay(1_000L)
    }
  }
  LaunchedEffect(deps, place, reloads) {
    var hadStoredData = deps.snapshotStore.revisions.value.isNotEmpty()
    var observed = deps.dataGeneration()
    deps.snapshotStore.revisions.collect { updates ->
      val readGeneration = deps.dataGeneration()
      // StateFlow may conflate the empty map with a new post-wipe write. The epoch
      // change still invalidates the old holder before reading any replacement.
      if ((updates.isEmpty() && hadStoredData) || readGeneration != observed) {
        invalidatedBefore = System.currentTimeMillis()
        wiped = true
        briefSnapshot = null
        holder.value = HomeUiState(loading = false, locationName = place.name.takeIf { it.isNotBlank() },
          latitude = homePoint(place.latitude, place.longitude)?.latitude,
          longitude = homePoint(place.latitude, place.longitude)?.longitude,
          sensorAvailable = deps.barometerAvailable, barometerApplies = place.isGps && deps.barometerAvailable)
      }
      observed = readGeneration
      hadStoredData = updates.isNotEmpty()
      if (updates[key] == null) return@collect
      val fresh = try {
        homeCatching { deps.snapshotRefresher.lastKnown(key) }.getOrNull()
      } catch (cancelled: CancellationException) {
        // A store read invalidated by clear is cancelled independently of its observer.
        // A cancelled composition must still propagate cancellation immediately.
        currentCoroutineContext().ensureActive()
        return@collect
      } ?: return@collect
      currentCoroutineContext().ensureActive()
      if (deps.dataGeneration() != readGeneration) return@collect
      val recovering = wiped
      val missingPoint = homePoint(holder.value.latitude, holder.value.longitude) == null
      val point = homeSnapshotRecoveryPoint(place,
        homePoint(holder.value.latitude, holder.value.longitude), fresh, recovering)
      if (!recovering && invalidatedBefore != null && fresh.fetchedAtMillis <= invalidatedBefore!!) return@collect
      if (!homeSnapshotMatches(place, point, fresh)) return@collect
      if (!place.isGps) deps.savedLocations.backfillZoneId(place.id, fresh.zoneId)
      currentCoroutineContext().ensureActive()
      if (deps.dataGeneration() != readGeneration) return@collect
      // Senza la correzione della pioggia: il brief non la legge, e la Home stessa la scrive quando il brief cambia.
      briefSnapshot = fresh.copy(rain = null)
      val now = System.currentTimeMillis()
      holder.value = holder.value.copy(
        latitude = fresh.latitude, longitude = fresh.longitude, hasLocation = true,
        phase = SolarEphemeris.phaseAt(now, fresh.latitude, fresh.longitude),
      ).applySnapshot(fresh, now, deps)
      if (recovering) {
        // The guarded store read is from the current epoch; old pre-wipe commits are
        // rejected upstream. Re-arm consumers without extending any source clock.
        invalidatedBefore = null
        wiped = false
        reloads++
      } else if (missingPoint) {
        // Re-arm the load that returned without a fix. Snapshot clocks remain unchanged.
        reloads++
      }
    }
  }

  val briefController = remember(deps) { HomeBriefController(deps.weatherBriefService::brief, generation = deps.dataGeneration,
    cachedRadar = deps.weatherBriefService::cachedRadarSample) }
  LaunchedEffect(deps, place, lifecycle, active, wiped) {
    if (!active || wiped) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      snapshotFlow { HomeBriefInput(place, homePoint(holder.value.latitude, holder.value.longitude), briefSnapshot) }
        .combine(deps.routineWindowStore.windows.recoverHomeRoutines { failed ->
          holder.value = holder.value.copy(routineReadError = failed)
        }) { input, windows -> input.copy(windows = windows) }
        .collectLatest { input ->
          briefController.consume(input, latestSnapshot = {
            // Store notifications conflate equal fetch timestamps; read content at each consumption.
            deps.snapshotRefresher.lastKnown(key)?.takeIf { invalidatedBefore == null || it.fetchedAtMillis > invalidatedBefore!! }
          }, latestWindows = {
            readLatestHomeRoutines(deps.routineWindowStore::current) { failed ->
              holder.value = holder.value.copy(routineReadError = failed)
            }
          }) { brief -> holder.value = holder.value.copy(weatherBrief = brief) }
        }
    }
  }

  // Ondata 2c-1 · La lettura del radar gia' in cache per il brief di adesso, senza chiedere niente alla rete: entra nelle ore
  // di tutta l'app ([WeatherSnapshotStore.correctRain]) e da li' torna qui. Segue ogni brief nuovo (anche quello che arriva
  // col radar dopo quello subito).
  LaunchedEffect(deps, place, lifecycle, active, wiped) {
    if (!active || wiped) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      snapshotFlow { holder.value.weatherBrief to homePoint(holder.value.latitude, holder.value.longitude) }
        .distinctUntilChanged()
        .collectLatest { (brief, point) ->
          val observed = deps.dataGeneration()
          val reading = if (brief == null || point == null) null else try {
            (deps.weatherBriefService.cachedRadarSample(point) as? RadarSample.Ok)?.reading
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            null
          }
          if (reading != null && point != null && deps.dataGeneration() == observed) {
            homeCatching { deps.snapshotStore.correctRain(key, point) { it.withRadar(System.currentTimeMillis(), reading) } }
          }
        }
    }
  }

  // Local history is a separate read-only consumer: GPS/network cannot delay or stop it.
  LaunchedEffect(deps, place, lifecycle, active, wiped) {
    if (!active || wiped || !homeLocalApplies(place, deps.barometerAvailable)) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      val observed = deps.dataGeneration()
      val local = HomeLocalHydration(
        generation = deps.dataGeneration,
        cleaning = { deps.nowcast.clean(it, failOnLocalReadError = true) },
        rawPressure = { since -> deps.pressureRepository.samplesSince(since)
          .maxByOrNull { it.timestampMillis }?.pressureHpa },
        history = deps.nowcastHistory::since,
        readiness = { now -> deps.nowcast.readiness(now,
          deps.calibrationController.progress.value?.let { it.completedSeconds to it.totalSeconds },
          failOnLocalReadError = true) },
      )
      // Room invalidations recover promptly after sampling starts; timer also picks up verdict
      // writes and ages readiness when no new samples arrive. Observation failure keeps polling.
      val samples = deps.pressureRepository.latest(1).map { Unit }.catch { failure ->
        if (failure is CancellationException) throw failure
        emit(Unit)
      }
      val calibration = deps.calibrationController.progress.map { it != null }
        .distinctUntilChanged().map { Unit }
      local.consume(merge(samples, calibration), observed) { reading ->
        holder.value = reading.applyTo(holder.value)
      }
    }
  }

  return remember(holder) { homeStateHandle(holder) { wiped = false; reloads++ } }
}

// Anche due comandi prima della prossima ricomposizione avviano un giro solo.
internal fun homeStateHandle(holder: MutableState<HomeUiState>, reload: () -> Unit) =
  HomeStateHandle(state = holder, refresh = {
    val current = holder.value
    if (!current.loading && !current.refreshing) {
      holder.value = current.copy(loading = true, refreshing = true)
      reload()
    }
  })

/** Le ore fuse dell'istantanea dentro lo stato, e l'accento che ne viene. */
private fun HomeUiState.applySnapshot(
  snapshot: WeatherSnapshot,
  nowMillis: Long,
  deps: HomeDependencies,
): HomeUiState {
  val applied = withSnapshot(snapshot, nowMillis)
  if (snapshot.fused.hours.isNotEmpty()) deps.onWeatherAccent(WeatherAccent.presetFor(applied.kind, phase))
  return applied
}

/** Il sole di oggi e di ieri, per il «piu' corto/lungo di ieri»: giorni del posto, non del telefono. */
internal fun HomeUiState.withSunOf(place: Place, snapshot: WeatherSnapshot?, latitude: Double, longitude: Double, nowMillis: Long): HomeUiState {
  val zone = WeatherZones.resolve(place.zoneId, snapshot?.zoneId, ZoneId.systemDefault()).zoneId
  val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
  val sunToday = SunTimes.forDay(today, zone, latitude, longitude)
  return copy(
    sunTimesToday = sunToday,
    dayLengthTodayMillis = sunToday.lengthMillis,
    dayLengthYesterdayMillis = SunTimes.forDay(today.minusDays(1), zone, latitude, longitude).lengthMillis,
  )
}

/** Le ore fuse dell'istantanea dentro lo stato: testata, cielo, dispensa dei widget. */
fun HomeUiState.withSnapshot(snapshot: WeatherSnapshot, nowMillis: Long): HomeUiState {
  val fused = snapshot.fused
  // Un'istantanea senza ore non ha niente da dire, e "niente da dire" non vuol dire "cancella
  // quello che c'era": prima azzerava temperatura, tipo, min/max e nuvole, e la home si svuotava
  // sotto gli occhi. Si aggiorna solo l'eta', che e' l'unica cosa che quel giro ha davvero detto.
  if (fused.hours.isEmpty()) return copy(dataAtMillis = snapshot.fetchedAtMillis, dayArchive = snapshot.dayArchive ?: dayArchive)
  val zone = copy(snapshotZoneId = snapshot.zoneId).placeZone
  val nowValues = fused.hours.nearestHourToday(nowMillis, zone)?.values
  return copy(
    dataAtMillis = snapshot.fetchedAtMillis,
    temperatureC = nowValues?.get(FusionVariables.TEMPERATURE)?.value,
    kind = fused.hours.kindAt(nowMillis),
    providerCurrent = snapshot.context?.current,
    cloudCover = nowValues?.get(FusionVariables.CLOUD_COVER)?.value,
    providersResponding = snapshot.providersResponding,
    providerFailure = null,
    fusedHours = fused.hours,
    rain = snapshot.rain,
    dayArchive = snapshot.dayArchive,
    snapshotZoneId = snapshot.zoneId,
    observedPrecipitation = snapshot.context?.let { context ->
      val until = minOf(nowMillis, context.fetchedAtMillis)
      context.hourly.filter { it.timestampMillis <= until }
        .mapNotNull { point -> point.precipitationMm?.let { point.timestampMillis to it } }
    } ?: observedPrecipitation,
  )
}

/**
 * La nota sotto la pressione dei provider. Il motivo per cui il barometro non parla e' diverso:
 * altrove il sensore e' qui e non la', senza sensore semplicemente non c'e' (tablet, 2026-09-26).
 */
internal val HomeUiState.providerPressureNoteRes: Int
  get() = if (sensorAvailable) R.string.tile_barometer_here_only else R.string.tile_no_barometer_device

// Niente piu' tetto di 90 minuti, e la stessa ora per il valore e per il tipo.
//
// Il tetto c'era solo sui valori, non sul tipo: con un'istantanea di due ore fa la testata scriveva
// "—" e sotto continuava a dire "Sereno". Ed era anche il vero motivo per cui la home sembrava
// vuota senza rete. Ora si mostra l'ultimo dato che c'e' e a dire quanto e' vecchio ci pensa la
// riga della testata: e' la decisione presa — nessun tetto, ma sempre datato. La condizione pero' vale
// per l'ora in corso, non per la piu' vicina: solo fuori dalle ore si prende l'ultima che si sa.
private fun List<FusedHour>.kindAt(nowMillis: Long): WeatherKind? =
  (hourContaining(nowMillis) ?: nearestHour(nowMillis)?.first)?.kind

/** Senza posizione il cielo non mente ne' spegne: fase grossolana dall'orologio locale. */
private fun phaseFromClock(): DayPhase {
  val hour = LocalTime.now().hour
  return when (hour) {
    in 6..7 -> DayPhase.DAWN
    in 8..17 -> DayPhase.DAY
    in 18..19 -> DayPhase.DUSK
    else -> DayPhase.NIGHT
  }
}

/** Il nome del posto GPS per la Home e per chi prepara i dati dell'orologio sul telefono. */
suspend fun resolveGpsLocationName(context: Context, latitude: Double, longitude: Double): String? =
  withContext(Dispatchers.IO) {
    homeCatching { PhoneGeocoder.placeName(context, latitude, longitude) }.getOrNull()
  }

/** La scelta cambia solo dopo la scrittura in archivio. */
internal suspend fun changeSavedPlace(
  write: suspend () -> Boolean,
  onFailure: suspend () -> Unit,
  onSuccess: () -> Unit,
) {
  if (homeCatching { write() }.getOrDefault(false)) onSuccess() else onFailure()
}

/** Ordinary failures may degrade gracefully; structured cancellation must always propagate. */
private inline fun <T> homeCatching(block: () -> T): Result<T> = try {
  Result.success(block())
} catch (cancelled: CancellationException) {
  throw cancelled
} catch (failure: Exception) {
  Result.failure(failure)
}

/** Protect legacy async writes against wipe as well as coroutine cancellation. */
private class GenerationHomeState(
  private val holder: androidx.compose.runtime.MutableState<HomeUiState>,
  private val generation: () -> Long,
  private val observed: Long,
  private val context: kotlin.coroutines.CoroutineContext,
) {
  operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): HomeUiState = holder.value
  operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: HomeUiState) {
    context.ensureActive()
    if (generation() == observed) holder.value = value
  }
}
