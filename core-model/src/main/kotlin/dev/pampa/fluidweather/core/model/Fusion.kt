package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Le variabili su cui la fusione pesa i provider. Stringhe stabili, non enum: finiscono nel
 * database delle verifiche e devono sopravvivere ai refactor.
 */
object FusionVariables {
  const val TEMPERATURE = "temperature"
  const val PRESSURE_MSL = "pressure_msl"
  const val PRECIPITATION = "precipitation"
  const val CLOUD_COVER = "cloud_cover"
  const val WIND_SPEED = "wind_speed"
  const val HUMIDITY = "humidity"
  const val DEW_POINT = "dew_point"
  const val PRECIP_PROBABILITY = "precip_probability"
  const val UV_INDEX = "uv_index"
  const val VISIBILITY = "visibility"
  const val WIND_GUST = "wind_gust"
  const val FREEZING_LEVEL = "freezing_level"
  const val WET_BULB = "wet_bulb"

  /**
   * Le variabili che si VERIFICANO: osservabili fisiche con una verita' misurabile. Una
   * probabilita' non ce l'ha (verificarla contro la mediana premierebbe il conformismo, non
   * l'accuratezza), e UV/visibilita' non hanno analisi affidabili nella costellazione.
   */
  val verified: List<String> = listOf(TEMPERATURE, PRESSURE_MSL, PRECIPITATION, CLOUD_COVER, WIND_SPEED)

  /** Le variabili che si FONDONO: tutte quelle lineari. La direzione del vento e' circolare
   * e viaggia a parte (la dice il provider col peso maggiore, come la condizione). */
  val all: List<String> = verified +
    listOf(HUMIDITY, DEW_POINT, PRECIP_PROBABILITY, UV_INDEX, VISIBILITY, WIND_GUST, FREEZING_LEVEL, WET_BULB)

  fun of(point: HourlyPoint, variable: String): Double? = when (variable) {
    TEMPERATURE -> point.temperatureC
    PRESSURE_MSL -> point.pressureMslHpa
    PRECIPITATION -> point.precipitationMm
    CLOUD_COVER -> point.cloudCoverPercent
    WIND_SPEED -> point.windSpeedKmh
    HUMIDITY -> point.relativeHumidityPercent
    DEW_POINT -> point.dewPointC
    PRECIP_PROBABILITY -> point.precipitationProbabilityPercent
    UV_INDEX -> point.uvIndex
    VISIBILITY -> point.visibilityMeters
    WIND_GUST -> point.windGustKmh
    FREEZING_LEVEL -> point.freezingLevelMeters
    WET_BULB -> point.wetBulbTemperatureC
    else -> null
  }
}

/** Gli orizzonti si pesano a fasce: un provider bravo a +3h puo' essere mediocre a +24h. */
enum class HorizonBucket(val label: String) {
  SHORT("0-6h"),
  MEDIUM("6-24h");

  companion object {
    fun of(horizonHours: Int): HorizonBucket = if (horizonHours <= 6) SHORT else MEDIUM
  }
}

/**
 * Una previsione in attesa di giudizio: cosa ha detto chi, per quando, detto quando.
 *
 * [latitude] e [longitude] sono il punto del bundle che l'ha prodotta: chi giudica una variabile
 * verificata usa solo i bundle entro 3 km da li', perche' la mediana di un altro posto non e' la
 * verita' di questo. Null nelle righe scritte prima che il punto si registrasse: quelle si
 * giudicano come prima finche' non scadono.
 */
data class PendingPrediction(
  val providerId: String,
  val variable: String,
  val targetTimestampMillis: Long,
  val predictedValue: Double,
  val issuedAtMillis: Long,
  val latitude: Double? = null,
  val longitude: Double? = null,
  val placeKey: String = "legacy",
  val semanticsVersion: String = "legacy",
) {
  val horizonHours: Int
    get() = ((targetTimestampMillis - issuedAtMillis) / 3_600_000L).toInt()
}

/** Il giudizio: errore assoluto contro la verita' di riferimento, con quando e' stato emesso. */
data class ForecastVerification(
  val providerId: String,
  val variable: String,
  val horizonBucket: HorizonBucket,
  val absoluteError: Double,
  val verifiedAtMillis: Long,
  val semanticsVersion: String = VerificationSemantics.LEGACY,
)

/**
 * Con quale definizione della variabile e' nata una verifica. Le verifiche sulla pioggia scritte prima di [RAIN_INTERVAL]
 * confrontavano fornitori sfasati di un'ora, e OpenWeatherMap con tre ore contro una: restano nel database ma non pesano
 * piu'. Le altre variabili sono istantanee e non cambiano.
 */
object VerificationSemantics {
  const val LEGACY: String = "legacy"
  const val RAIN_INTERVAL: String = "rain-interval-1"

  fun of(variable: String): String = if (variable == FusionVariables.PRECIPITATION) RAIN_INTERVAL else LEGACY

  fun isCurrent(variable: String, semanticsVersion: String): Boolean =
    variable != FusionVariables.PRECIPITATION || semanticsVersion == RAIN_INTERVAL
}

/**
 * Il magazzino delle verifiche, come interfaccia: Room la implementa sul telefono, una mappa
 * in memoria nei test — e' cio' che rende la matematica dei pesi collaudabile sul computer.
 */
interface VerificationStore {
  suspend fun addPending(predictions: List<PendingPrediction>)
  suspend fun duePending(nowMillis: Long): List<PendingPrediction>
  suspend fun removePending(predictions: List<PendingPrediction>)
  suspend fun addVerifications(verifications: List<ForecastVerification>)
  suspend fun verificationsFor(variable: String, bucket: HorizonBucket): List<ForecastVerification>

  /** Tutte le verifiche da [sinceMillis]: la pagella del Benchmark le legge in un colpo solo. */
  suspend fun allVerifications(sinceMillis: Long): List<ForecastVerification>
}

// ------------------------------------------------------------------------- il risultato fuso

/** Da dove viene un numero fuso: la tracciabilita' promessa dal piano, valore per valore. */
data class Contribution(
  val providerId: String,
  val weight: Double,
  val value: Double,
)

data class FusedValue(
  val value: Double,
  val contributions: List<Contribution>,
  /** Banda di accordo/incertezza P10-P50-P90 quando ci sono almeno 2 fonti indipendenti. */
  val band: QuantileBand? = null,
) {
  /** Ritorna la banda persistita o, per snapshot precedenti, la deriva dai contributi. */
  fun effectiveBand(): QuantileBand? = band ?: WeightedQuantiles.fromContributions(contributions)
}

/**
 * Un'ora fusa: **da [timestampMillis] all'ora dopo** per pioggia, probabilita', condizione, raffica massima e UV, qualunque
 * convenzione usi il fornitore ([ForecastBundle.rainRowAt]); le altre variabili sono dell'istante [timestampMillis].
 */
data class FusedHour(
  val timestampMillis: Long,
  val values: Map<String, FusedValue>,
  val kind: WeatherKind?,
  /** Circolare: non si media — la dice il provider col peso maggiore, come [kind]. */
  val windDirectionDeg: Double? = null,
  /** Il livello di pioggia di modelli e radar, se il barometro di qui l'ha corretto; altrimenti null. */
  val levelWithoutBarometer: RainLevel? = null,
  /**
   * L'ora com'era per i modelli, se radar e barometro l'hanno corretta. Null anche quando il radar vede una pioggia che i
   * modelli non davano: allora quest'ora conta com'e'. Ci si decide l'icona del giorno, che non cambia con l'orologio.
   */
  val beforeSensors: FusedHour? = null,
  /**
   * L'ora in corso con la pioggia che il radar ci ha gia' visto cadere, millimetri compresi. Conta nella giornata
   * ([DailyAggregate]); i valori qui sopra restano quelli di adesso, che puo' essere gia' asciutto. Finita l'ora, sono questi.
   */
  val soFar: FusedHour? = null,
)

data class FusedForecast(
  val hours: List<FusedHour>,
  /** providerId -> peso normalizzato usato (mediato sulle variabili): per la diagnostica. */
  val providerWeights: Map<String, Double>,
)

/**
 * Un'ora e mezza: la distanza oltre la quale un'ora prevista non e' piu' "adesso" per chi deve
 * decidere qualcosa da solo — una notifica di pioggia, una transizione. Chi invece mostra e
 * dichiara l'eta' del dato (la testata della home) non ha bisogno di questo tetto.
 */
const val NOW_WINDOW_MILLIS: Long = 90 * 60_000L

/**
 * L'ora piu' vicina a [nowMillis], e **quanto dista**. Null se non c'e' nessuna ora.
 *
 * Era scritta a mano in otto punti, e in tre di quegli otto c'era un tetto di 90 minuti e negli
 * altri cinque no: la stessa schermata poteva scrivere "—" al posto della temperatura (tagliata dal
 * tetto) e "Sereno" appena sotto (non tagliato), leggendo la stessa istantanea.
 *
 * La distanza torna insieme al valore proprio perche' la decisione "e' ancora attuale?" e' di chi
 * guarda, non di chi cerca: una notifica di pioggia non puo' nascere da un'ora di ieri, ma una
 * testata che dichiara l'eta' dei dati puo' benissimo mostrarla.
 */
fun List<FusedHour>.nearestHour(nowMillis: Long): Pair<FusedHour, Long>? =
  minByOrNull { kotlin.math.abs(it.timestampMillis - nowMillis) }
    ?.let { it to kotlin.math.abs(it.timestampMillis - nowMillis) }

/** L'ora piu' vicina, solo se dista meno di [withinMillis]: per chi non puo' sbagliare ora. */
fun List<FusedHour>.hourAround(nowMillis: Long, withinMillis: Long = NOW_WINDOW_MILLIS): FusedHour? =
  nearestHour(nowMillis)?.takeIf { it.second <= withinMillis }?.first

fun FusedForecast.nearestHour(nowMillis: Long): Pair<FusedHour, Long>? = hours.nearestHour(nowMillis)

fun FusedForecast.hourAround(nowMillis: Long, withinMillis: Long = NOW_WINDOW_MILLIS): FusedHour? =
  hours.hourAround(nowMillis, withinMillis)

/** Quanto dura un'ora fusa. */
const val FUSED_HOUR_MILLIS: Long = 3_600_000L

/**
 * Da dove comincia una previsione fusa: ventiquattro ore prima dell'ora in corso, che comprendono la mezzanotte di
 * qualunque posto. Massima, minima e icona di oggi sono di tutto il giorno; chi disegna il futuro parte da adesso per conto
 * suo ([overlapping]).
 */
fun fusedHoursStart(nowMillis: Long): Long =
  nowMillis - Math.floorMod(nowMillis, FUSED_HOUR_MILLIS) - 24 * FUSED_HOUR_MILLIS

/** Falso per le righe a mezz'ora che l'app salvava in India e in Nepal: accanto alle ore giuste conterebbero la pioggia due volte. */
fun Long.isWholeHour(): Boolean = Math.floorMod(this, FUSED_HOUR_MILLIS) == 0L

/**
 * L'ora in cui cade [instantMillis]: per pioggia, raffiche e UV vale questa, non la piu' vicina (alle 14:40 piove dalle 14
 * alle 15).
 */
fun List<FusedHour>.hourContaining(instantMillis: Long): FusedHour? =
  filter { it.timestampMillis <= instantMillis && instantMillis < it.timestampMillis + FUSED_HOUR_MILLIS }
    .maxByOrNull { it.timestampMillis }

/** Le ore che toccano l'intervallo da [startMillis] a [endMillis]: quella in corso e' dentro, quelle gia' finite no. */
fun List<FusedHour>.overlapping(startMillis: Long, endMillis: Long = Long.MAX_VALUE): List<FusedHour> =
  filter { it.timestampMillis + FUSED_HOUR_MILLIS > startMillis && it.timestampMillis < endMillis }

/**
 * L'ora che fa da «temperatura di adesso» quando manca il dato attuale: la piu' vicina **di oggi**. Alle 23:40 la piu'
 * vicina in assoluto e' la mezzanotte di domani, che puo' stare fuori da massima e minima di oggi.
 */
fun List<FusedHour>.nearestHourToday(nowMillis: Long, zone: ZoneId): FusedHour? {
  val today = localDate(nowMillis, zone)
  return (filter { localDate(it.timestampMillis, zone) == today }.nearestHour(nowMillis) ?: nearestHour(nowMillis))?.first
}

/**
 * Minima e massima di un giorno locale intero, da mezzanotte a mezzanotte, con la temperatura attuale [current] se e' di
 * quel giorno: sta scritta accanto, e non puo' starne fuori.
 *
 * Null se le ore non coprono tutto il giorno senza buchi: il massimo delle sole ore rimaste non e' la massima di oggi.
 */
fun List<FusedHour>.dayRange(date: LocalDate, zone: ZoneId, current: ProviderCurrent? = null): Pair<Double?, Double?> {
  val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
  val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
  val day = filter { it.timestampMillis in start until end }.sortedBy { it.timestampMillis }
  val temperatures = day.mapNotNull { it.values[FusionVariables.TEMPERATURE]?.value?.takeIf(Double::isFinite) }
  val covered = day.isNotEmpty() && temperatures.size == day.size &&
    day.first().timestampMillis - start < FUSED_HOUR_MILLIS && end - day.last().timestampMillis <= FUSED_HOUR_MILLIS &&
    day.zipWithNext().all { (a, b) -> b.timestampMillis - a.timestampMillis in 1..FUSED_HOUR_MILLIS }
  if (!covered) return null to null
  val all = temperatures + listOfNotNull(current?.temperatureC?.takeIf { current.timestampMillis in start until end })
  return all.min() to all.max()
}

/** [dayRange] del giorno locale di adesso, nel fuso del posto. */
fun List<FusedHour>.todayRange(nowMillis: Long, zone: ZoneId, current: ProviderCurrent? = null): Pair<Double?, Double?> =
  dayRange(localDate(nowMillis, zone), zone, current)

fun FusedForecast.todayRange(nowMillis: Long, zone: ZoneId, current: ProviderCurrent? = null): Pair<Double?, Double?> =
  hours.todayRange(nowMillis, zone, current)

internal fun localDate(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

/**
 * Quante ore avanti guarda la probabilita' di pioggia riassunta in un numero solo: sei.
 *
 * E' la stessa finestra della tessera Precipitazioni dentro l'app, e non e' un caso: due superfici
 * che dicono "40%" e "70%" nello stesso momento sono peggio di una che non lo dice affatto.
 */
const val RAIN_OUTLOOK_HOURS: Int = 6

/**
 * La probabilita' di pioggia piu' alta nelle prossime [withinHours] ore, o null se non si sa.
 *
 * Il massimo e non la media: quello che serve sapere e' se **a un certo punto** conviene prendere
 * l'ombrello, e una media di sei ore annacqua un temporale di un'ora fino a farlo sparire.
 */
fun List<FusedHour>.rainProbabilityPercent(nowMillis: Long, withinHours: Int = RAIN_OUTLOOK_HOURS): Int? = this
  .overlapping(nowMillis)
  .take(withinHours)
  .mapNotNull { it.values[FusionVariables.PRECIP_PROBABILITY]?.value }
  .maxOrNull()
  ?.roundToInt()
