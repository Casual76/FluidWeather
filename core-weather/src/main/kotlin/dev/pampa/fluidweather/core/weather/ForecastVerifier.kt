package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.FUSED_HOUR_MILLIS
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.VerificationSemantics
import dev.pampa.fluidweather.core.model.VerificationStore
import kotlin.math.abs
import dev.pampa.fluidweather.core.data.DataWipeGuard
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * L'evento "piove?" nelle tabelle generali delle verifiche: **legacy**.
 *
 * Qui l'evento pioggia si registrava e si giudicava insieme alle variabili dei provider, con la
 * verita' presa dagli stessi provider in classifica. Oggi vive nelle sue tabelle
 * (`rain_event_pending` / `rain_event_verifications`), giudicato dal pannello dei giudici
 * ([TruthPanelSettler]) e letto dalla [RainBoard]. Le righe vecchie restano nel database, non si
 * giudicano piu' ([ForecastVerifier.settle] le scarta) e non si mostrano: di tutto il vecchio
 * vocabolario (finestre, soglia di pioggia, id del barometro) resta solo il prefisso con cui si
 * riconoscono, perche' la classifica e le sue finestre stanno in [RainBoard] e [RainBoardIds].
 */
object RainEvent {
  const val PREFIX = "rain_event_"

  fun isRainEvent(variable: String): Boolean = variable.startsWith(PREFIX)
}

/**
 * La verifica automatica delle variabili dei provider: ogni fetch semina previsioni "in attesa" a
 * +1/+3/+6/+12/+24 ore, e quando quelle ore sono passate le giudica contro la verita' di
 * riferimento. Sono questi giudizi a muovere i pesi della fusione.
 *
 * La verita' automatica e' la MEDIANA delle analisi dei provider per quell'ora (l'ora appena
 * passata di un fetch fresco e' analisi, non previsione): robusta, senza un giudice unico che
 * possa portare acqua al suo mulino. Serve il quorum di [minTruthOpinions] opinioni — sotto,
 * meglio nessun giudizio che un giudizio di parte — e le opinioni devono essere **del posto della
 * previsione** (entro [SAME_PLACE_KM]): la mediana di Firenze non e' la verita' di Prato.
 *
 * L'evento pioggia non passa piu' di qui: lo iscrive [LocalRoundRegistrar] e lo giudica
 * [TruthPanelSettler].
 */
class ForecastVerifier(
  private val store: VerificationStore,
  private val minTruthOpinions: Int = 3,
  /** L'ora con cui si iscrive e si giudica; null = non si sa ancora, e si aspetta: un giudizio dato troppo presto resta. */
  private val clock: () -> Long? = System::currentTimeMillis,
  private val wipeGuard: DataWipeGuard? = null,
) {
  constructor(store: VerificationStore, minTruthOpinions: Int = 3, clock: () -> Long?) :
    this(store, minTruthOpinions, clock, null)

  /**
   * Le previsioni dei bundle appena arrivati entrano in attesa di giudizio, col punto del bundle:
   * chi le giudichera' usera' solo bundle di li'.
   */
  suspend fun registerPending(fetches: List<ProviderFetch>) {
    val epoch = weatherWipeEpoch(wipeGuard)
    epoch?.checkCurrent()
    val now = clock() ?: return
    val pending = mutableListOf<PendingPrediction>()
    for (fetch in fetches) {
      val bundle = fetch.bundle ?: continue
      for (horizonHours in HORIZONS) {
        val target = now + horizonHours * 3_600_000L
        val point = bundle.at(target) ?: continue
        for (variable in FusionVariables.verified) {
          val value = bundle.valueAt(point.timestampMillis, variable) ?: continue
          pending += PendingPrediction(
            providerId = bundle.providerId,
            variable = variable,
            targetTimestampMillis = point.timestampMillis,
            predictedValue = value,
            issuedAtMillis = now,
            latitude = bundle.latitude,
            longitude = bundle.longitude,
            semanticsVersion = VerificationSemantics.of(variable),
          )
        }
      }
    }
    currentCoroutineContext().ensureActive()
    if (epoch == null) store.addPending(pending) else epoch.write { store.addPending(pending) }
  }

  /**
   * Giudica tutte le previsioni scadute usando come verita' i bundle freschi **dello stesso
   * posto**.
   *
   * Prima la mediana si prendeva dai bundle del giro, ovunque fosse: una previsione seminata a casa
   * e giudicata in ufficio a dieci chilometri spostava i pesi della fusione con la verita' di un
   * altro posto. Le righe scritte prima che il punto si registrasse (latitudine null) si giudicano
   * come allora finche' non scadono. Le righe dell'evento pioggia rimaste nelle tabelle generali si
   * tolgono senza giudizio: la loro verita' era quella circolare, e la classifica pioggia ora vive
   * altrove. Lo stesso per i millimetri registrati prima di [VerificationSemantics.RAIN_INTERVAL].
   */
  suspend fun settle(fetches: List<ProviderFetch>) {
    val epoch = weatherWipeEpoch(wipeGuard)
    epoch?.checkCurrent()
    val now = clock() ?: return
    val due = store.duePending(now)
    currentCoroutineContext().ensureActive()
    epoch?.checkCurrent()
    if (due.isEmpty()) return

    val bundles = fetches.mapNotNull { it.bundle }
    val verifications = mutableListOf<ForecastVerification>()
    val settled = mutableListOf<PendingPrediction>()

    for (prediction in due) {
      if (RainEvent.isRainEvent(prediction.variable) ||
        !VerificationSemantics.isCurrent(prediction.variable, prediction.semanticsVersion)
      ) {
        settled += prediction
        continue
      }
      val nearby = bundles.filter { it.isNear(prediction) }
      val truth = medianTruth(nearby, prediction.variable, prediction.targetTimestampMillis)
      if (truth == null) {
        // Nessun quorum (offline, un altro posto): dopo sei ore la si lascia decadere, senza
        // inventare un giudizio.
        if (now - prediction.targetTimestampMillis > TRUTH_WINDOW_MILLIS) settled += prediction
        continue
      }
      verifications += ForecastVerification(
        providerId = prediction.providerId,
        variable = prediction.variable,
        horizonBucket = HorizonBucket.of(prediction.horizonHours),
        absoluteError = abs(prediction.predictedValue - truth),
        verifiedAtMillis = now,
        semanticsVersion = prediction.semanticsVersion,
      )
      settled += prediction
    }

    currentCoroutineContext().ensureActive()
    suspend fun commit() {
      store.addVerifications(verifications)
      store.removePending(settled)
    }
    if (epoch == null) commit() else epoch.write { commit() }
  }

  private fun medianTruth(bundles: List<ForecastBundle>, variable: String, timestampMillis: Long): Double? {
    val opinions = bundles.mapNotNull { it.valueAt(timestampMillis, variable) }
    if (opinions.size < minTruthOpinions) return null
    val sorted = opinions.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
  }

  /** Per la pioggia l'ora che **finisce** all'istante chiesto: quando si giudica e' gia' caduta tutta, per ogni fornitore. */
  private fun ForecastBundle.valueAt(timestampMillis: Long, variable: String): Double? =
    if (variable == FusionVariables.PRECIPITATION) rainMmFrom(timestampMillis - FUSED_HOUR_MILLIS)
    else at(timestampMillis)?.let { FusionVariables.of(it, variable) }

  /** Il bundle e' del posto della previsione? Una riga senza punto (legacy) accetta tutti. */
  private fun ForecastBundle.isNear(prediction: PendingPrediction): Boolean {
    val latitude = prediction.latitude ?: return true
    val longitude = prediction.longitude ?: return true
    return haversineKm(latitude, longitude, this.latitude, this.longitude) <= SAME_PLACE_KM
  }

  companion object {
    /** Entro quanto un bundle e' "dello stesso posto" della previsione: il raggio del refresher. */
    const val SAME_PLACE_KM: Double = WeatherSnapshotRefresher.MAX_DISTANCE_KM

    private val HORIZONS = listOf(1, 3, 6, 12, 24)

    /** Quanto si aspetta il quorum prima di lasciar decadere una previsione senza giudizio. */
    private const val TRUTH_WINDOW_MILLIS = 6 * 3_600_000L
  }
}
