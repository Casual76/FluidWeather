package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.pampa.fluidweather.core.model.ActivityOutlook
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.DayComparison
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.RainNormInput
import dev.pampa.fluidweather.core.model.WeatherZoneSource
import dev.pampa.fluidweather.core.model.WellbeingReport
import dev.pampa.fluidweather.core.weather.SourceDiary
import dev.pampa.fluidweather.core.model.ActivityWindows
import dev.pampa.fluidweather.core.model.DayComparisons
import dev.pampa.fluidweather.core.model.Wellbeing
import dev.pampa.fluidweather.core.model.WeatherZones
import dev.pampa.fluidweather.core.weather.SourceDiaries
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** Un valore del Laboratorio: da calcolare, pronto (anche «niente da dire», che è una risposta) o non disponibile. */
sealed interface LabValue<out T> {
  data object Loading : LabValue<Nothing>

  /** Il calcolo o la lettura sono falliti: la scheda dice «non disponibile», la Home resta in piedi. */
  data object Unavailable : LabValue<Nothing>

  data class Ready<T>(val value: T) : LabValue<T>
}

/** Il valore pronto, o null mentre si calcola o se non è disponibile. */
internal fun <T> LabValue<T>.readyOrNull(): T? = (this as? LabValue.Ready<T>)?.value

/**
 * [block] sul valore pronto (anche quando il valore è null, cioè «niente da dire»), o null mentre si calcola: così una
 * scheda distingue «sto facendo i conti» da «non ci sono dati».
 */
internal inline fun <T, R> LabValue<T>.whenReady(block: (T) -> R): R? = (this as? LabValue.Ready<T>)?.let { block(it.value) }

/**
 * Un calcolo del Laboratorio protetto: un'eccezione inattesa (un modello, il disco, il database chiuso dalla cancellazione
 * dei dati) diventa [LabValue.Unavailable], mai un crash della Home. La cancellazione passa.
 */
internal suspend fun <T> labCompute(block: suspend () -> T): LabValue<T> = try {
  LabValue.Ready(block())
} catch (cancelled: CancellationException) {
  throw cancelled
} catch (_: Exception) {
  LabValue.Unavailable
}

/** Una lettura accessoria (la norma della pioggia): se fallisce si va avanti senza, non si perde tutto il confronto. */
private suspend fun <T> readOrNull(block: suspend () -> T): T? = try {
  block()
} catch (cancelled: CancellationException) {
  throw cancelled
} catch (_: Exception) {
  null
}

/** Il diario guarda un mese, più un giorno per i fusi. */
private const val DIARY_LOOKBACK_MILLIS = 31L * 86_400_000L

/** La chiave della lettura del diario: posto al centesimo di grado (un chilometro), fuso e ora. */
private data class DiaryKey(val latitude: Long, val longitude: Long, val zone: ZoneId, val hour: Long)

/** Quello che i conti del Laboratorio leggono dallo stato della Home: un valore intero, confrontabile. */
@Immutable
internal data class LabInputs(
  val pages: Set<HomeLabPage>,
  val hours: List<FusedHour>,
  val archive: DayArchive?,
  val latitude: Double?,
  val longitude: Double?,
  val snapshotZoneId: String?,
  /** La pendenza robusta su 3 h del barometro, solo se il sensore vale per questo posto. */
  val sensorSlope3hHpaPerHour: Double?,
  val dataAtMillis: Long?,
)

/** Le due letture locali del Laboratorio (niente rete): i giudizi della pioggia e la norma della climatologia. */
internal class LabSources(
  val rainVerificationsSince: suspend (sinceMillis: Long) -> List<RainEventVerification>,
  val rainNorm: suspend (latitude: Double, longitude: Double, nowMillis: Long, zone: ZoneId) -> RainNormInput?,
)

/**
 * Ondata 2c-4a · Quello che le schede e le pagine del Laboratorio mostrano, calcolato dai modelli puri sui dati che la Home
 * ha già (ore fuse, archivio delle ore, barometro) e sulle due letture locali.
 *
 * È un contenitore di stati, non un valore: la shell della Home lo crea e non lo legge; lo leggono solo le schede e le
 * pagine, quindi il passo dell'orologio (ogni cinque minuti) e un risultato nuovo ricompongono loro e non tutta la Home.
 * Tutto si scrive dal thread principale (F7.21).
 */
@Stable
class HomeLabModel internal constructor() {
  /** Il fuso della località: i giorni di «oggi» e «domani» e gli orari delle finestre. */
  var zone: ZoneId by mutableStateOf(ZoneId.systemDefault())
    internal set
  var zoneSource: WeatherZoneSource by mutableStateOf(WeatherZoneSource.DEVICE_FALLBACK)
    internal set

  /** L'istante dell'ultimo calcolo: l'età dei dati nelle schede si misura da qui. */
  var nowMillis: Long by mutableLongStateOf(0L)
    internal set

  /** Quando risale il giro dei provider su cui si è calcolato. */
  var dataAtMillis: Long? by mutableStateOf(null)
    internal set

  var activities: LabValue<List<ActivityOutlook>> by mutableStateOf(LabValue.Loading)
    internal set
  var comparison: LabValue<DayComparison?> by mutableStateOf(LabValue.Loading)
    internal set
  var wellbeing: LabValue<WellbeingReport> by mutableStateOf(LabValue.Loading)
    internal set
  var diary: LabValue<SourceDiary?> by mutableStateOf(LabValue.Loading)
    internal set

  /**
   * Le funzioni spente tornano a [LabValue.Loading]: riaccendendole non si rivede per un attimo un dato vecchio. Il diario
   * spento dimentica anche la sua lettura.
   */
  internal fun forget(enabled: Set<HomeLabPage>) {
    if (HomeLabPage.ACTIVITIES !in enabled) activities = LabValue.Loading
    if (HomeLabPage.YESTERDAY !in enabled) comparison = LabValue.Loading
    if (HomeLabPage.WELLBEING !in enabled) wellbeing = LabValue.Loading
    if (HomeLabPage.DIARY !in enabled) {
      diary = LabValue.Loading
      diaryKey = null
    }
  }

  /** L'ultima lettura riuscita del diario: un fix GPS a pochi metri, nella stessa ora, non rilegge un mese di giudizi. */
  private var diaryKey: DiaryKey? = null

  /** Un giro di conti per le funzioni accese, a [nowMillis]. Il lavoro sta fuori dal thread principale. */
  internal suspend fun update(
    inputs: LabInputs,
    nowMillis: Long,
    sources: LabSources,
    deviceZone: ZoneId = ZoneId.systemDefault(),
  ) {
    val resolved = WeatherZones.resolve(null, inputs.snapshotZoneId, deviceZone)
    val zone = resolved.zoneId
    this.zone = zone
    zoneSource = resolved.source
    this.nowMillis = nowMillis
    dataAtMillis = inputs.dataAtMillis
    val pages = inputs.pages
    val latitude = inputs.latitude
    val longitude = inputs.longitude
    val hours = inputs.hours

    if (HomeLabPage.ACTIVITIES in pages) {
      activities = labCompute {
        if (latitude == null || longitude == null) {
          emptyList()
        } else {
          withContext(Dispatchers.Default) { ActivityWindows.all(hours, nowMillis, zone, latitude, longitude) }
        }
      }
    }
    if (HomeLabPage.YESTERDAY in pages) {
      comparison = labCompute {
        if (latitude == null || longitude == null) {
          null
        } else {
          val norm = readOrNull { withContext(Dispatchers.IO) { sources.rainNorm(latitude, longitude, nowMillis, zone) } }
          withContext(Dispatchers.Default) {
            DayComparisons.compare(inputs.archive, hours, latitude, longitude, nowMillis, zone, norm)
          }
        }
      }
    }
    if (HomeLabPage.WELLBEING in pages) {
      wellbeing = labCompute {
        if (latitude == null || longitude == null) {
          WellbeingReport(emptyList())
        } else {
          withContext(Dispatchers.Default) {
            Wellbeing.assess(hours, nowMillis, zone, inputs.sensorSlope3hHpaPerHour, inputs.archive, latitude, longitude)
          }
        }
      }
    }
    if (HomeLabPage.DIARY in pages) {
      if (latitude == null || longitude == null) {
        diary = LabValue.Ready(null)
        diaryKey = null
      } else {
        val key = DiaryKey((latitude * 100).roundToLong(), (longitude * 100).roundToLong(), zone, nowMillis / 3_600_000L)
        if (key != diaryKey || diary !is LabValue.Ready) {
          val result = labCompute {
            val rows = withContext(Dispatchers.IO) { sources.rainVerificationsSince(nowMillis - DIARY_LOOKBACK_MILLIS) }
            withContext(Dispatchers.Default) { SourceDiaries.build(rows, nowMillis, zone, latitude, longitude) }
          }
          diary = result
          diaryKey = key.takeIf { result is LabValue.Ready }
        }
      }
    }
  }
}

/** Ogni quanto si rifanno i conti delle schede: le finestre cominciano «adesso», e adesso cambia. */
private const val LAB_CLOCK_MILLIS = 5 * 60_000L

/**
 * I conti del Laboratorio per lo stato della Home. Gira solo mentre la Home è in primo piano e almeno una funzione è
 * accesa; ricomincia quando cambia quello che legge (un'istantanea nuova, un interruttore) e poi ogni cinque minuti.
 */
@Composable
internal fun rememberHomeLabModel(state: HomeUiState, deps: HomeDependencies, pages: Set<HomeLabPage>): HomeLabModel {
  val model = remember { HomeLabModel() }
  val sources = remember(deps) { LabSources(deps.rainVerificationsSince, deps.rainNorm) }
  val inputs = rememberUpdatedState(
    LabInputs(
      pages = pages,
      hours = state.fusedHours,
      archive = state.dayArchive,
      latitude = state.latitude,
      longitude = state.longitude,
      snapshotZoneId = state.snapshotZoneId,
      // Il barometro vale solo dove sei (stessa regola del nowcast): altrove il calo viene dalla previsione.
      sensorSlope3hHpaPerHour = state.cleaning?.dynamics?.slope3hHpaPerHour.takeIf { state.barometerApplies },
      dataAtMillis = state.dataAtMillis,
    ),
  )
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(model, sources, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      snapshotFlow { inputs.value }.distinctUntilChanged().collectLatest { current ->
        model.forget(current.pages)
        if (current.pages.isEmpty()) return@collectLatest
        while (true) {
          model.update(current, System.currentTimeMillis(), sources)
          delay(LAB_CLOCK_MILLIS)
        }
      }
    }
  }
  return model
}
