package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.DeviceCalibration
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.nowcast.acquisition.AggregatedPoint
import dev.pampa.fluidweather.nowcast.acquisition.BurstAggregator
import dev.pampa.fluidweather.nowcast.acquisition.DiscardedBurst
import dev.pampa.fluidweather.nowcast.tide.TidalModel
import dev.pampa.fluidweather.nowcast.tide.TidalSummary
import dev.pampa.fluidweather.nowcast.tide.TideEstimator
import dev.pampa.fluidweather.nowcast.tide.ZeroTide
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.max

/** Un punto sopravvissuto alla pulizia, nelle due valute: alla stazione e al livello del mare. */
data class CleanPoint(
  val timestampMillis: Long,
  /** Dopo la correzione del bias del dispositivo. */
  val stationPressureHpa: Double,
  /** Ridotta con la quota *stabilizzata* del punto: e' la serie su cui ragiona tutto il resto. */
  val seaLevelPressureHpa: Double,
  val noiseSigmaHpa: Double,
  /** La quota grezza del campione (diagnostica); la riduzione usa [reductionAltitudeMeters]. */
  val altitudeMeters: Double?,
  /** La quota che la riduzione ha davvero usato, dopo mediana mobile e isteresi. */
  val reductionAltitudeMeters: Double = 0.0,
  /** Le coordinate servono allo stadio 3: la marea e' agganciata al sole del posto. */
  val latitude: Double?,
  val longitude: Double?,
  /**
   * Qui la serie ha cambiato livello per una ragione non meteorologica (un piano diverso, un
   * trasloco, la quota di riduzione che si e' spostata). Il filtro lo sa e riapre la sua
   * incertezza invece di leggere il gradino come una tendenza.
   */
  val levelStep: Boolean = false,
  val altitudeSource: AltitudeSource = AltitudeSource.MEASURED,
  /** Con quali altri punti si confronta il livello ([SEA_RULER]). */
  val ruler: Int = SEA_RULER,
  internal val stay: Int = 0,
  /** [altitudeMeters] e' del GPS, e non copiata da un campione di prima. */
  val fromGps: Boolean = false,
  internal val taught: Boolean = false,
  /** Si sa dov'e', e non a chilometri. */
  val located: Boolean = false,
  /** La pressione e' saltata qui, e non si sa perche': un piano diverso, o un groppo. */
  internal val unexplained: Boolean = false,
  /** Orologio monotono del sensore quando disponibile (usato da Kalman e pendenze contro salti NTP). */
  val elapsedRealtimeNanos: Long? = null,
  /** Contatore di boot (`Settings.Global.BOOT_COUNT`) per distinguere stesso boot da riavvio. */
  val bootCount: Int? = null,
) {
  /** Il righello e' cambiato per un salto inspiegato, non perche' si e' cambiato posto. */
  internal val leapt: Boolean get() = ruler < 0
}

data class CleaningResult(
  val cleaned: List<CleanPoint>,
  val filtered: List<FilteredPoint>,
  val rejected: List<RejectedPoint>,
  val discardedBursts: List<DiscardedBurst>,
  /** Cosa lo stadio 3 ha sottratto, e da quale modello: la diagnostica lo dichiara. */
  val tide: TidalSummary,
  /** La quota con cui la riduzione ha lavorato in fondo alla serie: la Diagnostica la mostra. */
  val reductionAltitudeMeters: Double = 0.0,
  /** Pendenze robuste multi-scala (30-60 min, 3 h, 6 h) e curvatura barica d²P/dt². */
  val dynamics: BarometricDynamics? = null,
  /** Il righello a cui vale la quota misurata, dove si e' adesso. */
  internal val floor: Int = SEA_RULER,
) {
  /** L'ultima stima disponibile: livello e tendenza con le loro incertezze. */
  val latest: FilteredPoint? get() = filtered.lastOrNull()

  /**
   * Da dove viene la quota dell'ultimo punto. Sconosciuta, il livello e' quello che la pressione segnava prima di arrivare
   * li': la tendenza regge, il valore e' una stima e non deve insegnare niente a nessuno.
   */
  val altitudeSource: AltitudeSource
    get() {
      val here = cleaned.lastOrNull() ?: return AltitudeSource.UNKNOWN
      if (here.altitudeSource != AltitudeSource.MEASURED || here.ruler == floor) return here.altitudeSource
      // A un altro piano, o comunque dopo un salto che nessuno spiega, vale solo una quota presa dal GPS da allora.
      val since = cleaned.asReversed().takeWhile { it.ruler == here.ruler }
      return if (since.any { it.fromGps }) AltitudeSource.MEASURED else AltitudeSource.UNKNOWN
    }

  val altitudeKnown: Boolean get() = altitudeSource != AltitudeSource.UNKNOWN

  /** I punti con una quota loro, misurata o copiata, dell'ultimo posto dove ce l'hanno. */
  val altitudesHere: List<CleanPoint>
    get() = cleaned.filter { it.altitudeMeters != null }.let { points -> points.filter { it.stay == points.last().stay } }

  /**
   * La lettura di adesso, se si puo' confrontare col riferimento per tarare: solo a quota misurata qui, non presunta ne'
   * presa dal terreno. Dopo un salto inspiegato si potrebbe essere a un altro piano: decide il GPS. Cento metri sbagliati sono
   * dodici hPa, e la taratura li inseguirebbe in silenzio.
   */
  val calibrationPoint: CleanPoint?
    get() {
      val jump = cleaned.indexOfLast { it.unexplained }
      return cleaned.lastOrNull()?.takeIf { it.ruler == SEA_RULER && floor == SEA_RULER && it.taught && (jump < 0 || cleaned.drop(jump).any { point -> point.fromGps }) }
    }

  /**
   * L'ampiezza in ore della serie pulita: sono le "13 ore di storia" della barra del barometro.
   *
   * Vive qui perche' la stessa espressione era scritta in tre punti diversi (il caso d'uso, la
   * schermata del motore, la tessera) — tre copie di un numero che l'utente legge come uno solo, e
   * che quando resta a zero fa sembrare l'app rotta.
   *
   * Zero con un punto solo non e' un ripiego: **e' la verita'**. I seicento campioni di una
   * raffica condividono un `burstId` e diventano un punto aggregato, quindi subito dopo la
   * taratura l'ampiezza e' davvero nulla. Chi lo mostra deve dirlo con parole, non con uno zero.
   */
  val historyHours: Double
    get() = filtered.takeIf { it.size >= 2 }
      ?.let { (it.last().timestampMillis - it.first().timestampMillis) / 3_600_000.0 }
      ?: 0.0

  /** Quanti punti ha mangiato ogni stadio: e' lo "stato di ogni stadio" della diagnostica. */
  fun rejectionCounts(): Map<RejectionReason, Int> {
    val counts = rejected.groupingBy { it.reason }.eachCount().toMutableMap()
    if (discardedBursts.isNotEmpty()) {
      counts[RejectionReason.ANOMALOUS_VARIANCE] =
        (counts[RejectionReason.ANOMALOUS_VARIANCE] ?: 0) + discardedBursts.size
    }
    return counts
  }
}

/**
 * Stadi 1-2 della pipeline: dai campioni grezzi a una serie pulita, ridotta al livello del mare
 * e filtrata, con ogni scarto motivato. L'ordine degli stadi non e' decorativo:
 *
 *  1. aggregazione (mediana + MAD per raffica, scarto varianza anomala);
 *  2. screening su attivita' e quota GPS — *prima* della riduzione, perche' sono fatti sul
 *     contesto del punto, non sul suo valore;
 *  3. bias del dispositivo e riduzione al livello del mare con la quota **stabilizzata**;
 *  4. screening dei salti non-meteo sulla serie *ridotta*, con dichiarazione dei gradini veri;
 *  5. de-tidalizzazione S1/S2 (stadio 3): la marea atmosferica si sottrae *dopo* lo screening —
 *     varia al piu' di ~0,6 hPa/h, ben sotto la soglia dei salti — e *prima* del filtro, cosi'
 *     la tendenza stimata e' quella sinottica, non il calo pomeridiano fisiologico;
 *  6. filtro di Kalman su livello + tendenza della serie de-tidalizzata.
 *
 * **La quota, e perche' non e' piu' quella del singolo campione.** La GPS e' ellissoidica e balla
 * di piu' o meno dieci metri; a 0,12 hPa/m sono 1,2 hPa iniettati punto per punto nella serie
 * ridotta — piu' grandi del segnale sinottico che stiamo cercando di leggere, e troppo piccoli
 * perche' lo screening dei salti li veda a cadenza di quindici minuti. Ridurre ogni punto con la
 * *sua* quota voleva dire credere al rumore del GPS. Adesso la quota di riduzione e' una traccia:
 * mediana mobile piu' isteresi, cosi' il ballonzolamento sparisce e un piano diverso — o un
 * trasloco vero — viene comunque seguito, dichiarando un gradino invece di far finta di niente.
 * Un offset costante rispetto alla quota vera resta innocuo: al nowcast interessa la tendenza, e
 * il bias assoluto si stima contro le stazioni di riferimento.
 */
class CleaningPipeline(
  private val aggregator: BurstAggregator = BurstAggregator(),
  private val screener: SampleScreener = SampleScreener(),
  private val kalman: PressureKalmanFilter = PressureKalmanFilter(),
  /**
   * Il meteo vero piu' violento (groppi, derecho) resta sotto ~6 hPa/h su scale di decine di
   * minuti; le soglie classiche di allerta sono ~1,3 hPa/h (3-4 hPa su 3 h). Un ascensore di
   * tre piani fa ~1 hPa in 20 secondi, cioe' ~180 hPa/h. Dieci hPa/h passa il meteo estremo e
   * boccia la meccanica.
   */
  private val maxWeatherRateHpaPerHour: Double = 10.0,
  /**
   * La soglia assoluta che protegge il campionamento fitto: fra due letture a 10 s, 0,05 hPa di
   * rumore sono gia' 18 hPa/h — un tasso enorme su un salto insignificante. Sotto mezzo hPa non
   * e' un salto, e' rumore.
   */
  private val minJumpHpa: Double = 0.5,
  /**
   * Il tetto assoluto, che il solo tasso non sa mettere: due hPa fra due punti dentro la mezz'ora
   * sono ~17 metri di dislivello o un guasto, mai un fronte. A cadenza BILANCIATA il tasso da
   * solo lascerebbe passare fino a 2,5 hPa.
   */
  private val maxStepHpa: Double = 2.0,
  private val maxStepWindowMillis: Long = 30 * 60_000L,
  /**
   * Un gradino vero **dura**. Tre punti d'accordo fra loro distribuiti su almeno dieci minuti
   * sono un piano diverso; gli stessi tre punti dentro quaranta secondi sono un ascensore, e
   * restano scartati.
   */
  private val stepPointsToConfirm: Int = 3,
  private val stepPersistenceMillis: Long = 10 * 60_000L,
  private val stepAgreementHpa: Double = 0.6,
  /** La quota di riduzione si sposta solo quando la mediana mobile si sposta *davvero*. */
  altitudeStepMeters: Double = 15.0,
  altitudeMedianWindowMillis: Long = 45 * 60_000L,
  /**
   * Lo stadio 3. Null spegne la de-tidalizzazione (utile nei test e nei confronti A/B del
   * banco di prova); il default e' la cascata fit locale -> prior climatologico -> zero.
   */
  private val tideEstimator: TideEstimator? = TideEstimator(),
) {

  private val altitudeTracker = AltitudeTracker(altitudeStepMeters, altitudeMedianWindowMillis)

  fun process(
    samples: List<PressureSample>,
    calibration: DeviceCalibration = DeviceCalibration(),
    /** La temperatura reale alla stazione, quando i provider (fase 6) la portano. */
    temperatureCelsius: Double? = null,
    /**
     * La quota di casa, quella imparata dalla taratura e tenuta da parte fra un giro e l'altro.
     * Null = si ripiega sulla mediana della finestra, che pero' cambia quando la finestra scorre:
     * passarla e' quello che rende la serie *la stessa* fra un refresh e il successivo.
     */
    referenceAltitudeMeters: Double? = null,
    /** Dove quella quota e' stata misurata; null se non si sa. */
    referencePlace: Pair<Double, Double>? = null,
    /** Terreno e quota dei posti dove si e' stati. */
    grounds: List<GroundPoint> = emptyList(),
    /**
     * La pressione al mare secondo la previsione, a un istante; null se non lo copre. Mentre ci si sposta il barometro non
     * distingue la salita dal tempo: li' vale solo il tempo che vedono anche i fornitori.
     */
    forecast: (Long) -> Double? = { null },
    /**
     * Le coordinate del posto, per quando i campioni non ne hanno.
     *
     * Lo stadio 3 aggancia la marea atmosferica al sole del luogo: senza coordinate ripiegava su
     * "nessuna marea", e passare da nessuna marea al prior climatologico — o viceversa, quando il
     * permesso di posizione va e viene — sposta la serie di un hPa e mezzo di colpo. L'app le
     * coordinate ce l'ha comunque, nell'istantanea del meteo: non c'e' motivo di fingere di no.
     */
    latitude: Double? = null,
    longitude: Double? = null,
    /**
     * Modello di marea stimato dall'archivio multi-giorno (es. ultimi 30 giorni in `NowcastUseCase`):
     * se fornito, sostituisce il fit sulla sola finestra breve di 24 h (che non raggiunge mai i 5 giorni
     * richiesti da [TideEstimator]). Null = stima locale sulla serie passata (comportamento storico).
     */
    tidalModelOverride: TidalModel? = null,
    /**
     * Se falso (es. grafico 7 giorni in viaggio senza fit di casa valido), usa il prior
     * climatologico invece di fittare armoniche S1/S2 su una finestra potenzialmente in movimento.
     */
    allowWindowTideFit: Boolean = true,
  ): CleaningResult {
    val aggregation = aggregator.aggregate(samples)
    val screening = screener.screen(aggregation.points)

    val reduced = reduce(screening.accepted, calibration, temperatureCelsius, referenceAltitudeMeters, referencePlace, grounds)
    val rejected = screening.rejected.toMutableList()
    // Chi arriva si riconosce prima di cercare i salti: l'ultima lettura per strada farebbe scartare le prime di casa.
    val moving = movingIn(aggregation.points)
    val passing = passing(reduced.map { it.second }, moving)
    val (arriving, still) = reduced.partition { it.second.timestampMillis in passing }
    // Il gradino di chi arriva passa al primo punto da fermi.
    val settled = if (arriving.isEmpty()) still else still.mapIndexed { i, (raw, point) ->
      raw to point.copy(levelStep = i > 0 && still[i - 1].second.let { it.reductionAltitudeMeters != point.reductionAltitudeMeters || it.ruler != point.ruler })
    }
    val cleaned = markLeaps((screenJumps(settled, rejected) + arriving.map { it.second }).sortedBy { it.timestampMillis }, moving, passing, forecast)

    val located = if (latitude == null || longitude == null) {
      cleaned
    } else {
      cleaned.map { if (it.latitude == null || it.longitude == null) it.copy(latitude = latitude, longitude = longitude) else it }
    }
    val tide: TidalModel = tidalModelOverride
      ?: if (tideEstimator != null && located.isNotEmpty()) tideEstimator.estimate(located, allowFit = allowWindowTideFit) else ZeroTide

    fun expectedAt(timestampMillis: Long) = forecast(timestampMillis)?.minus(tide.tideAt(timestampMillis))
    val floor = floorOf(cleaned, forecast)
    // Senza nemmeno un posto misurato, la serie sta sul mare del terreno.
    val sea = if (cleaned.any { it.ruler == floor }) floor else cleaned.lastOrNull { it.altitudeSource == AltitudeSource.TERRAIN && !it.leapt }?.ruler
    val measured = kalman.filter(
      cleaned.map {
        Measurement(
          timestampMillis = it.timestampMillis,
          valueHpa = it.seaLevelPressureHpa - tide.tideAt(it.timestampMillis),
          noiseSigmaHpa = it.noiseSigmaHpa,
          levelStep = it.levelStep,
          ruler = it.ruler,
          expectedHpa = expectedAt(it.timestampMillis),
          monotonicNanos = it.elapsedRealtimeNanos,
          bootCount = it.bootCount,
        )
      },
      sea ?: SEA_RULER,
    )
    // Anzi, su quello della previsione, se c'e': al ventesimo piano il terreno sbaglia di otto hPa.
    val gap = if (sea == floor) null else measured.mapNotNull { point -> expectedAt(point.timestampMillis)?.minus(point.levelHpa) }.takeIf { it.isNotEmpty() }?.average()
    val filtered = if (gap == null) measured else measured.map { it.copy(levelHpa = it.levelHpa + gap) }

    val dynamics = BarometricDynamics.compute(cleaned, tide)

    return CleaningResult(
      cleaned = cleaned,
      filtered = filtered,
      rejected = rejected,
      discardedBursts = aggregation.discardedBursts,
      tide = TidalSummary(
        source = tide.source,
        s1AmplitudeHpa = tide.s1AmplitudeHpa,
        s2AmplitudeHpa = tide.s2AmplitudeHpa,
        tideAtLatestHpa = cleaned.lastOrNull()?.let { tide.tideAt(it.timestampMillis) } ?: 0.0,
      ),
      reductionAltitudeMeters = cleaned.lastOrNull()?.reductionAltitudeMeters ?: referenceAltitudeMeters ?: medianAltitude(screening.accepted),
      dynamics = dynamics,
      floor = floor,
    )
  }

  /**
   * La finestra puo' cominciare in ufficio, o al decimo piano, senza che nessuna posizione lo dica: la quota di casa sembra
   * quella, e casa un salto inspiegato. Fra i livelli dello stesso posto quello giusto torna con la previsione.
   */
  private fun floorOf(cleaned: List<CleanPoint>, forecast: (Long) -> Double?): Int {
    val here = cleaned.lastOrNull() ?: return SEA_RULER
    val levels = cleaned.filter { it.stay == here.stay }.groupBy { it.ruler }.filter { (ruler, points) -> ruler <= SEA_RULER && points.size >= MIN_FLOOR_POINTS }
    if (levels.size < 2 || SEA_RULER !in levels || levels.getValue(SEA_RULER).any { it.fromGps }) return SEA_RULER
    val off = levels.mapValues { (_, points) -> abs(points.map { it.seaLevelPressureHpa - (forecast(it.timestampMillis) ?: return SEA_RULER) }.average()) }
    val best = off.minByOrNull { it.value }!!
    return if (off.getValue(SEA_RULER) - best.value > HILL_HPA) best.key else SEA_RULER
  }

  /**
   * Stima la sola marea S1/S2 su una finestra lunga (es. 5..30 giorni) senza far girare il filtro di
   * Kalman sull'intero mese: restituisce [dev.pampa.fluidweather.nowcast.tide.FittedTide] se la serie
   * soddisfa copertura e credibilita' di [TideEstimator], altrimenti il fallback climatologico/zero.
   */
  fun estimateTide(
    samples: List<PressureSample>,
    calibration: DeviceCalibration = DeviceCalibration(),
    temperatureCelsius: Double? = null,
    referenceAltitudeMeters: Double? = null,
    referencePlace: Pair<Double, Double>? = null,
    grounds: List<GroundPoint> = emptyList(),
    latitude: Double? = null,
    longitude: Double? = null,
  ): TidalModel {
    val estimator = tideEstimator ?: return ZeroTide
    if (samples.isEmpty()) return ZeroTide
    val aggregation = aggregator.aggregate(samples)
    val screening = screener.screen(aggregation.points)
    val reduced = reduce(screening.accepted, calibration, temperatureCelsius, referenceAltitudeMeters, referencePlace, grounds)
    // Un righello solo, quello con piu' letture: il dislivello fra casa e ufficio, ogni giorno alla stessa ora, sembra una marea.
    val cleaned = screenJumps(reduced, mutableListOf()).groupBy { it.ruler }.values.maxByOrNull { it.size } ?: return ZeroTide
    val located = if (latitude == null || longitude == null) {
      cleaned
    } else {
      cleaned.map { if (it.latitude == null || it.longitude == null) it.copy(latitude = latitude, longitude = longitude) else it }
    }
    return estimator.estimate(located)
  }

  /** Bias e riduzione al livello del mare, punto per punto. */
  private fun reduce(
    points: List<AggregatedPoint>,
    calibration: DeviceCalibration,
    temperatureCelsius: Double?,
    referenceAltitudeMeters: Double?,
    referencePlace: Pair<Double, Double>? = null,
    grounds: List<GroundPoint> = emptyList(),
  ): List<Pair<AggregatedPoint, CleanPoint>> {
    val temperature = temperatureCelsius ?: SeaLevel.STANDARD_TEMPERATURE_CELSIUS
    val altitudes = points.map(::usableAltitude)
    val track = altitudeTracker.track(points, altitudes, referenceAltitudeMeters, referencePlace, grounds)
    return points.mapIndexed { index, point ->
      val stand = track.stands[index]
      val station = point.pressureHpa - calibration.biasHpa
      point to CleanPoint(
        timestampMillis = point.timestampMillis,
        stationPressureHpa = station,
        seaLevelPressureHpa = SeaLevel.reduce(station, track.meters[index], temperature),
        noiseSigmaHpa = measurementSigma(point),
        altitudeMeters = altitudes[index],
        reductionAltitudeMeters = track.meters[index],
        latitude = point.latitude,
        longitude = point.longitude,
        // La quota di riduzione che si sposta e' un gradino annunciato: il filtro non deve leggerlo come tendenza, e
        // non c'e' bisogno che lo indovini. Lo e' anche un cambio di righello.
        levelStep = index > 0 && (track.meters[index] != track.meters[index - 1] || stand.ruler != track.stands[index - 1].ruler),
        altitudeSource = stand.source,
        ruler = stand.ruler,
        stay = stand.stay,
        fromGps = altitudes[index] != null && point.verticalAccuracyMeters != null,
        taught = stand.taught,
        located = point.latitude != null && (point.horizontalAccuracyMeters ?: 0.0) <= GroundPoint.SPOT_METERS,
        elapsedRealtimeNanos = point.elapsedRealtimeNanos,
        bootCount = point.bootCount,
      )
    }
  }

  /**
   * L'incertezza da consegnare al filtro, che non e' il MAD.
   *
   * Il MAD e' ~0,675 sigma per rumore gaussiano: passarlo cosi' com'e' faceva credere al Kalman
   * di essere il cinquanta per cento piu' preciso di quanto fosse. E una lettura secca —
   * sorveglianza, monitor continuo, modalita' MINIMA — non ha nessuna mediana dietro: entrava
   * con spread 0,0, cioe' come la misura piu' affidabile della serie, che e' l'esatto contrario
   * del vero.
   */
  private fun measurementSigma(point: AggregatedPoint): Double {
    val floor = if (point.sampleCount >= MIN_BURST_SAMPLES) BURST_SIGMA_FLOOR_HPA else SINGLE_SIGMA_FLOOR_HPA
    return max(MAD_TO_SIGMA * point.spreadHpa, floor)
  }

  private fun usableAltitude(point: AggregatedPoint): Double? {
    val alt = point.altitudeMeters?.takeIf { it.isFinite() } ?: return null
    val vAcc = point.verticalAccuracyMeters?.takeIf { it.isFinite() && it > 0.0 }
    if (vAcc != null && vAcc > MAX_USABLE_VERTICAL_ACCURACY_METERS) return null
    return alt
  }

  /**
   * Il confronto e' sempre con l'ultimo punto *tenuto*. Un punto incoerente col meteo viene messo
   * da parte; ma se i punti messi da parte si mettono d'accordo fra loro **e durano**
   * ([stepPointsToConfirm] punti distribuiti su almeno [stepPersistenceMillis]), allora non e' un
   * guasto: e' la serie che vive a un livello nuovo. Si dichiara il gradino e si riparte da li',
   * invece di aspettare che il tempo trascorso riporti il tasso sotto soglia — che per otto hPa
   * voleva dire quasi un'ora di serie buttata.
   *
   * L'ascensore non passa da questa porta: tre letture identiche dentro quaranta secondi sono
   * d'accordo fra loro ma non durano, e restano scartate.
   */
  private fun screenJumps(
    reduced: List<Pair<AggregatedPoint, CleanPoint>>,
    rejected: MutableList<RejectedPoint>,
  ): List<CleanPoint> {
    val kept = mutableListOf<CleanPoint>()
    val pending = mutableListOf<Pair<AggregatedPoint, CleanPoint>>()

    fun dropPending() {
      pending.forEach { rejected += RejectedPoint(it.first, RejectionReason.NON_WEATHER_JUMP) }
      pending.clear()
    }

    for (candidate in reduced) {
      val (_, clean) = candidate
      val previous = kept.lastOrNull()
      if (previous == null) {
        kept += clean
        continue
      }
      if (elapsedMillis(previous, clean) <= 0L) continue // duplicato temporale: non porta informazione
      val delta = abs(clean.seaLevelPressureHpa - previous.seaLevelPressureHpa)

      // Un gradino gia' annunciato dalla quota di riduzione non e' una sorpresa da giudicare.
      if (clean.levelStep || !isTooMuchForWeather(previous, clean)) {
        // Riagganciarsi lontano dall'ultimo punto tenuto, dopo aver scartato qualcosa, e' un
        // gradino anche quando il tempo trascorso ha rimesso il tasso sotto soglia: la serie
        // ha traslato, e il filtro deve saperlo invece di leggere il dislivello come tendenza.
        val relatched = pending.isNotEmpty() && delta >= minJumpHpa
        dropPending()
        kept += if (relatched) clean.copy(levelStep = true) else clean
        continue
      }

      pending += candidate
      val persisted = pending.last().second.timestampMillis -
        pending.first().second.timestampMillis >= stepPersistenceMillis
      if (pending.size >= stepPointsToConfirm && persisted && agree(pending.map { it.second.seaLevelPressureHpa })) {
        // I punti che hanno costruito la prova restano scartati (erano in transizione); quello
        // che chiude la prova entra, e porta con se' il cartello "qui la serie ha traslato".
        val last = pending.removeAt(pending.size - 1)
        dropPending()
        kept += last.second.copy(levelStep = true)
      }
    }
    dropPending()
    return kept
  }

  private fun elapsedMillis(previous: CleanPoint, clean: CleanPoint): Long = MonotonicTime.effectiveDeltaMillis(
    previousWallMillis = previous.timestampMillis,
    currentWallMillis = clean.timestampMillis,
    previousMonoNanos = previous.elapsedRealtimeNanos,
    currentMonoNanos = clean.elapsedRealtimeNanos,
    previousBootCount = previous.bootCount,
    currentBootCount = clean.bootCount,
  )

  private fun isTooMuchForWeather(previous: CleanPoint, clean: CleanPoint): Boolean {
    val dtMillis = elapsedMillis(previous, clean)
    val delta = abs(clean.seaLevelPressureHpa - previous.seaLevelPressureHpa)
    val tooFast = delta >= minJumpHpa && delta / (dtMillis / 3_600_000.0) > maxWeatherRateHpaPerHour
    return tooFast || (delta > maxStepHpa && dtMillis <= maxStepWindowMillis)
  }

  /**
   * Un dislivello che le posizioni non spiegano ha un righello suo, o le scale sembrerebbero un temporale. Finisce quando si
   * torna al livello di prima. Da fermi deve essere un salto troppo grande per essere tempo: un derecho ne fa di sette hPa in
   * mezz'ora, e chi non si muove deve vederlo. Chi si muove invece non sa se sale o se peggiora: basta che la pressione
   * cambi molto piu' in fretta di quanto dice la previsione.
   */
  private fun markLeaps(cleaned: List<CleanPoint>, moving: TreeSet<Long>, passing: Set<Long>, forecast: (Long) -> Double?): List<CleanPoint> {
    val marked = ArrayList<CleanPoint>(cleaned.size)
    var leap: Int? = null
    var leaps = 0
    // L'ultimo punto nel suo righello, e l'ultimo da fermi: da li' si conta il dislivello di chi si muove.
    var level = cleaned.firstOrNull() ?: return cleaned
    var rest = level
    var restAt = 0
    var previous = level

    /** Cio' che la previsione non spiega. */
    fun beyond(from: CleanPoint, to: CleanPoint): Double {
      val weather = forecast(from.timestampMillis)?.let { start -> forecast(to.timestampMillis)?.minus(start) } ?: 0.0
      return abs(to.seaLevelPressureHpa - from.seaLevelPressureHpa - weather)
    }
    fun CleanPoint.on(own: Int): CleanPoint = copy(ruler = own, levelStep = levelStep || own != (marked.lastOrNull() ?: this).ruler)
    cleaned.forEachIndexed { index, point ->
      if (point.timestampMillis in passing) {
        marked += point.on(--leaps)
        return@forEachIndexed
      }
      val elsewhere = previous.stay != point.stay
      val walked = moving.ceiling(rest.timestampMillis)?.let { it <= point.timestampMillis } == true
      val jumped = isTooMuchForWeather(previous, point)
      val before = leap
      var settled = elsewhere || point.timestampMillis !in moving
      when {
        previous.ruler != point.ruler -> leap = null
        !elsewhere && !point.levelStep && !walked -> Unit
        leap != null && beyond(level, point) <= minOf(MIN_LEAP_HPA, beyond(previous, point) / 2) -> {
          leap = null
          settled = true
        }
        !elsewhere && walked && isHill(rest, point, beyond(rest, point)) -> {
          // Saliva gia' prima che si capisse.
          if (!point.isStillAt(rest)) for (i in restAt + 1 until index) marked[i] = marked[i].copy(ruler = --leaps, levelStep = true)
          leap = --leaps
          settled = true
        }
        jumped && (elsewhere || leap != null || isLeap(previous, point)) -> {
          leap = --leaps
          settled = true
        }
      }
      if (leap == null) level = point
      if (settled) {
        rest = point
        restAt = index
      }
      val step = !elsewhere && (leap != before || jumped || point.levelStep && point.reductionAltitudeMeters == previous.reductionAltitudeMeters)
      marked += point.on(leap ?: point.ruler).copy(unexplained = step)
      previous = point
    }
    return marked
  }

  /** Anche le letture prese in viaggio, che la pulizia ha scartato. Se tacciono sia i sensori sia la posizione, fermo non si sa. */
  private fun movingIn(all: List<AggregatedPoint>): TreeSet<Long> =
    all.filter { it.activity != ActivityKind.STILL && (it.activityConfidence != null || it.latitude == null) }.mapTo(TreeSet()) { it.timestampMillis }

  /**
   * Chi arriva in un posto e non s'e' ancora fermato sta ancora salendo o scendendo: quelle letture non dicono niente, ne' del
   * tempo ne' del posto. Se dopo [PASSING_MILLIS] e' ancora li', e' il telefono di chi ci lavora con le mani.
   */
  private fun passing(cleaned: List<CleanPoint>, moving: Set<Long>): Set<Long> = cleaned.groupBy { it.stay }.values.drop(1).flatMap { stay ->
    val arriving = stay.takeWhile { it.timestampMillis in moving && !it.fromGps }
    val settled = stay.getOrNull(arriving.size) ?: stay.last()
    if (settled.timestampMillis - stay.first().timestampMillis < PASSING_MILLIS) arriving else emptyList()
  }.map { it.timestampMillis }.toSet()

  /** Da fermi: deve saltare anche il barometro, non solo la quota con cui lo si riduce, e il GPS non deve dire «sei sempre li'». */
  private fun isLeap(previous: CleanPoint, point: CleanPoint): Boolean =
    abs(point.seaLevelPressureHpa - previous.seaLevelPressureHpa) >= MIN_LEAP_HPA &&
      abs(point.stationPressureHpa - previous.stationPressureHpa) >= MIN_LEAP_HPA && !point.staysAt(previous)

  /**
   * Chi si e' mosso da [rest]: trenta metri di salita l'ora, o un temporale che nessuno ha previsto. E' piu' facile la salita. Se
   * nel frattempo si sono scartati dei salti il ritmo lo dicono loro, non il tempo passato fermi dopo.
   */
  private fun isHill(rest: CleanPoint, point: CleanPoint, gapHpa: Double): Boolean {
    val still = point.isStillAt(rest)
    val fast = gapHpa / (elapsedMillis(rest, point) / 3_600_000.0) >= HILL_HPA_PER_HOUR || point.levelStep && !still
    return gapHpa >= (if (still) FLOOR_HPA else HILL_HPA) && fast && !point.staysAt(rest)
  }

  /**
   * La posizione non si e' mossa: puo' essere un altro piano, non una passeggiata. Col telefono in mano durante un temporale si
   * va piu' cauti a chiamarlo salita.
   */
  private fun CleanPoint.isStillAt(other: CleanPoint): Boolean = located && other.located && stay == other.stay

  /** Il GPS dice che la quota e' ancora quella di [other]. */
  private fun CleanPoint.staysAt(other: CleanPoint): Boolean = fromGps && abs(altitudeMeters!! - other.reductionAltitudeMeters) < SAME_FLOOR_METERS

  private fun agree(values: List<Double>): Boolean =
    values.isNotEmpty() && (values.max() - values.min()) <= stepAgreementHpa

  private fun medianAltitude(points: List<AggregatedPoint>): Double = CalibrationMath.median(points.mapNotNull { usableAltitude(it) }) ?: 0.0

  companion object {
    /** Oltre 25 m di errore verticale dichiarato il fix non deve spostare la quota di riduzione. */
    const val MAX_USABLE_VERTICAL_ACCURACY_METERS = 25.0

    /** MAD -> sigma per rumore gaussiano. */
    private const val MAD_TO_SIGMA = 1.4826

    /** Sotto quattro campioni il MAD non e' stato nemmeno calcolato (vedi BurstAggregator). */
    private const val MIN_BURST_SAMPLES = 4

    /** Il rumore tipico di un barometro MEMS su una mediana da decine di campioni. */
    private const val BURST_SIGMA_FLOOR_HPA = 0.05

    /** Una lettura sola: nessuna mediana la difende, e vale tre volte meno. */
    private const val SINGLE_SIGMA_FLOOR_HPA = 0.15

    /** Centoventi metri. Il tempo piu' violento misurato, l'occhio dell'uragano Milton, in un'ora ne muove altrettanti. */
    private const val MIN_LEAP_HPA = 15.0

    /** Diciassette metri: cio' che resta di una salita quando non si sa dove si e'. */
    private const val HILL_HPA = 2.0
    private const val HILL_HPA_PER_HOUR = 4.0

    /** Otto piani, per chi non ha cambiato posto. Con due hPa il telefono in mano perdeva qualche burrasca che nessuno aveva previsto. */
    private const val FLOOR_HPA = 3.0

    private const val PASSING_MILLIS = 30 * 60_000L

    /** Una sosta, non una lettura di passaggio. */
    private const val MIN_FLOOR_POINTS = 3

    /** Meta' di [MIN_LEAP_HPA]: il GPS non sbaglia tanto. */
    private const val SAME_FLOOR_METERS = 60.0
  }
}
