package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.ForecastPressure
import dev.pampa.fluidweather.core.model.GroundPoint
import java.util.TreeMap
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** I due numeri lenti del barometro: dove sei, e quanto e' la tua pressione normale. */
data class BarometerBaseline(
  /** La quota con cui ridurre al mare, stabile fra un giro e l'altro. Null = ancora ignota. */
  val referenceAltitudeMeters: Double? = null,
  /** Dove l'ha misurata: altrove non vale. Null se non si sa. */
  val referencePlace: Pair<Double, Double>? = null,
  /** La media del livello sui 30 giorni: il metro dell'anomalia. Null = storia troppo corta. */
  val normalHpa: Double? = null,
  val normalUpdatedAtMillis: Long = 0L,
  /**
   * L'ultima temperatura e l'ultimo posto noti.
   *
   * Servono a non cambiare righello quando la rete manca. La riduzione al mare usa la
   * temperatura: senza, si ripiegava sui 15 gradi dell'atmosfera standard, e a cinquecento metri
   * sono tre hPa di traslazione istantanea di tutta la curva — offline e online mostravano due
   * pressioni diverse per gli stessi dati. Le coordinate servono allo stadio 3: senza, la marea
   * atmosferica passava dal prior climatologico a zero, che e' un altro gradino di un hPa e mezzo.
   */
  val lastTemperatureC: Double? = null,
  val latitude: Double? = null,
  val longitude: Double? = null,
  /** Coefficienti armonici locali S1/S2 stimati sull'archivio multi-giorno (null = prior climatologico). */
  val tideLongitude: Double? = null,
  val tideA1: Double? = null,
  val tideB1: Double? = null,
  val tideA2: Double? = null,
  val tideB2: Double? = null,
  val tideUpdatedAtMillis: Long = 0L,
  /** Ultimo tentativo di stima marea (riuscito o fallito): impedisce di ripetere il fit a ogni chiamata. */
  val tideAttemptedAtMillis: Long = 0L,
  /** Terreno e quota dei posti dove si e' chiesta la previsione stando li', da quello visto da piu' tempo. */
  val grounds: List<GroundPoint> = emptyList(),
  val forecast: ForecastPressure = ForecastPressure(),
) {
  private fun placeAt(latitude: Double, longitude: Double): GroundPoint? =
    grounds.filter { it.isPrecise && it.isNear(latitude, longitude) }.minByOrNull { it.metersFrom(latitude, longitude) }

  /** La quota misurata li' le altre volte, anche quando i campioni di allora non ci sono piu'. */
  fun altitudeAt(latitude: Double, longitude: Double): Double? = placeAt(latitude, longitude)?.altitudeMeters

  /** La quota che si sa gia' entro [meters]: quella di casa, o quella misurata le altre volte nel posto piu' vicino. */
  fun altitudeWithin(meters: Double, latitude: Double, longitude: Double): Double? {
    val atHome = referencePlace?.let { GroundPoint.distanceMeters(latitude, longitude, it.first, it.second) <= meters } == true
    return referenceAltitudeMeters.takeIf { atHome }
      ?: grounds.filter { it.isPrecise && it.altitudeMeters != null && it.metersFrom(latitude, longitude) <= meters }.minByOrNull { it.metersFrom(latitude, longitude) }?.altitudeMeters
  }

  /**
   * Se il terreno di quel posto basta a non cercarne la quota col GPS: serve un posto misurato da cui contare il dislivello, o
   * chi ha tarato al chiuso resterebbe senza quota per sempre, e il motore ci deve credere. Lui lo conta dall'ultimo posto
   * misurato o da casa: devono andare bene tutti e due.
   */
  fun knowsGroundAt(latitude: Double, longitude: Double): Boolean {
    val here = placeAt(latitude, longitude) ?: return false
    val measured = grounds.filter { it.isPrecise && it.altitudeMeters != null }.maxByOrNull { it.seenAtMillis } ?: return false
    val home = referencePlace?.let { placeAt(it.first, it.second) }
    return listOfNotNull(measured, home).all(here::reachesFrom)
  }
}

private val Context.baselineStore: DataStore<Preferences> by preferencesDataStore(
  name = "barometer_baseline",
  // Corrotto = si riparte da vuoto. Senza, ogni lettura E ogni scrittura falliscono per
  // sempre, in silenzio (i chiamanti hanno tutti un runCatching), e l'unico rimedio resta
  // cancellare i dati dell'app.
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * La memoria lenta del barometro.
 *
 * **La quota.** Ridurre al livello del mare con la quota GPS del singolo campione voleva dire
 * far entrare nel segnale l'errore verticale del fix: dieci metri sono 1,2 hPa, cioe' piu' del
 * segnale sinottico che si sta cercando di leggere. La quota di riferimento vive qui perche' deve
 * essere *la stessa* fra un refresh e il successivo: la mediana della finestra scorrevole no,
 * cambiava insieme alla finestra e traslava tutta la curva. Si semina con la taratura, si insegue
 * piano, e si aggancia di colpo solo quando il posto e' cambiato davvero.
 *
 * **La normale.** La media del livello sui trenta giorni precedenti — la stessa definizione che
 * il banco usa per addestrare. Prima l'app passava semplicemente null, quindi una delle feature
 * del modello era addestrata su un valore che in produzione non esisteva: il modello se
 * l'aspettava e non la riceveva mai.
 */
class BarometerBaselineStore(private val store: DataStore<Preferences>) {
  constructor(context: Context) : this(context.baselineStore)

  val baseline: Flow<BarometerBaseline> = store.data.map { preferences ->
    BarometerBaseline(
      referenceAltitudeMeters = preferences[Keys.Altitude],
      referencePlace = preferences[Keys.AltitudeLatitude]?.let { latitude -> preferences[Keys.AltitudeLongitude]?.let { latitude to it } },
      normalHpa = preferences[Keys.Normal],
      normalUpdatedAtMillis = preferences[Keys.NormalAt] ?: 0L,
      lastTemperatureC = preferences[Keys.Temperature],
      latitude = preferences[Keys.Latitude],
      longitude = preferences[Keys.Longitude],
      tideLongitude = preferences[Keys.TideLongitude],
      tideA1 = preferences[Keys.TideA1],
      tideB1 = preferences[Keys.TideB1],
      tideA2 = preferences[Keys.TideA2],
      tideB2 = preferences[Keys.TideB2],
      tideUpdatedAtMillis = preferences[Keys.TideAt] ?: 0L,
      tideAttemptedAtMillis = preferences[Keys.TideAttemptedAt] ?: 0L,
      grounds = decodeGrounds(preferences[Keys.Grounds]),
      forecast = decodeForecast(preferences[Keys.Forecast]),
    )
  }

  suspend fun current(): BarometerBaseline = baseline.first()

  /**
   * La quota osservata di recente entra piano se e' vicina a quella che conosciamo, di colpo se
   * e' lontana: un traslocco o una gita non devono essere inseguiti per giorni, e il
   * ballonzolamento del GPS non deve essere inseguito per niente. [place] e' dove la si e' misurata:
   * in un altro posto anche pochi metri sono un'altra quota, non una misura migliore di quella di prima.
   */
  suspend fun observeAltitude(medianMeters: Double, place: Pair<Double, Double>?) {
    store.edit { preferences ->
      val known = preferences[Keys.Altitude]
      val before = preferences[Keys.AltitudeLatitude]?.let { latitude -> preferences[Keys.AltitudeLongitude]?.let { latitude to it } }
      preferences[Keys.Altitude] = when {
        known == null -> medianMeters
        place != null && before != null && GroundPoint.distanceMeters(place.first, place.second, before.first, before.second) > GroundPoint.SPOT_METERS -> medianMeters
        abs(medianMeters - known) > SNAP_METERS -> medianMeters
        else -> known + FOLLOW_RATE * (medianMeters - known)
      }
      if (place != null) {
        preferences[Keys.AltitudeLatitude] = place.first
        preferences[Keys.AltitudeLongitude] = place.second
      }
    }
  }

  /** Dove si e' adesso ([seen]); senza [point] scadono solo i posti vecchi. */
  suspend fun observeGround(point: GroundPoint?, nowMillis: Long) {
    store.edit { preferences ->
      preferences[Keys.Grounds] = decodeGrounds(preferences[Keys.Grounds]).seen(point, nowMillis)
        .joinToString("\n") { "${it.latitude}\t${it.longitude}\t${it.elevationMeters}\t${it.errorMeters}\t${it.altitudeMeters ?: ""}\t${it.seenAtMillis}" }
    }
  }

  /** La previsione del posto dove si e'. */
  suspend fun observeForecast(bundle: ForecastBundle, nowMillis: Long) {
    store.edit { preferences ->
      val forecast = decodeForecast(preferences[Keys.Forecast]).updated(bundle, nowMillis)
      preferences[Keys.Forecast] = "${forecast.takenAtMillis}\n" + forecast.hours.entries.joinToString("\n") { "${it.key}\t${it.value}" }
    }
  }

  /** L'ultimo posto e l'ultima temperatura noti: si aggiornano quando la rete c'e'. */
  suspend fun observePlace(temperatureCelsius: Double?, latitude: Double?, longitude: Double?) {
    if (temperatureCelsius == null && latitude == null) return
    store.edit { preferences ->
      temperatureCelsius?.let { preferences[Keys.Temperature] = it }
      latitude?.let { preferences[Keys.Latitude] = it }
      longitude?.let { preferences[Keys.Longitude] = it }
    }
  }

  suspend fun saveNormal(normalHpa: Double, nowMillis: Long) {
    store.edit {
      it[Keys.Normal] = normalHpa
      it[Keys.NormalAt] = nowMillis
    }
  }

  suspend fun saveFittedTide(
    longitude: Double,
    a1: Double,
    b1: Double,
    a2: Double,
    b2: Double,
    nowMillis: Long,
  ) {
    store.edit {
      it[Keys.TideLongitude] = longitude
      it[Keys.TideA1] = a1
      it[Keys.TideB1] = b1
      it[Keys.TideA2] = a2
      it[Keys.TideB2] = b2
      it[Keys.TideAt] = nowMillis
      it[Keys.TideAttemptedAt] = nowMillis
    }
  }

  /** Registra un tentativo di stima marea fallito o fuori longitudine, senza sovrascrivere un fit di casa. */
  suspend fun saveTideAttempt(nowMillis: Long) {
    store.edit {
      it[Keys.TideAttemptedAt] = nowMillis
    }
  }

  suspend fun clear() {
    store.edit { it.clear() }
  }

  private object Keys {
    val Altitude = doublePreferencesKey("reference_altitude_m")
    val AltitudeLatitude = doublePreferencesKey("reference_altitude_latitude")
    val AltitudeLongitude = doublePreferencesKey("reference_altitude_longitude")
    val Grounds = stringPreferencesKey("grounds")
    val Forecast = stringPreferencesKey("forecast_pressure")
    val Normal = doublePreferencesKey("normal_hpa")
    val NormalAt = longPreferencesKey("normal_at")
    val Temperature = doublePreferencesKey("last_temperature_c")
    val Latitude = doublePreferencesKey("last_latitude")
    val Longitude = doublePreferencesKey("last_longitude")
    val TideLongitude = doublePreferencesKey("tide_longitude")
    val TideA1 = doublePreferencesKey("tide_a1")
    val TideB1 = doublePreferencesKey("tide_b1")
    val TideA2 = doublePreferencesKey("tide_a2")
    val TideB2 = doublePreferencesKey("tide_b2")
    val TideAt = longPreferencesKey("tide_at")
    val TideAttemptedAt = longPreferencesKey("tide_attempted_at")
  }

  companion object {
    /** Oltre quaranta metri non e' rumore del GPS: e' un altro posto. */
    const val SNAP_METERS = 40.0

    /** Un decimo per giro: la quota di casa si corregge in giorni, non in minuti. */
    const val FOLLOW_RATE = 0.1

    /** Sotto quindici giorni di archivio la "normale" e' un'opinione, non una media. */
    const val MIN_NORMAL_DAYS = 15

    /** La finestra della normale, la stessa del banco. */
    const val NORMAL_WINDOW_DAYS = 30

    /** I posti di una settimana di viaggi: la finestra piu' lunga che si guarda. */
    const val MAX_GROUNDS = 48

    /**
     * Con [point], dove si e' stati: uno per punto, col terreno piu' preciso e l'ultima quota misurata. Le quote sopravvivono
     * ai campioni finche' ci si torna, e scadono come loro: trenta giorni dopo l'ultima visita di un posto non resta niente.
     */
    fun List<GroundPoint>.seen(point: GroundPoint?, nowMillis: Long): List<GroundPoint> {
      // Una visita «di domani» e' di quando l'orologio era avanti: terrebbe il posto per sempre.
      val known = map { it.copy(seenAtMillis = minOf(it.seenAtMillis, nowMillis)) }
      val same = point?.let { here -> known.filter { here.isNear(it.latitude, it.longitude) }.minByOrNull { here.metersFrom(it.latitude, it.longitude) } }
      val now = when {
        point == null -> null
        same == null -> point
        // La quota resta dov'e' stata misurata: spostata sulle posizioni prese per strada, passo passo arriverebbe in ufficio.
        else -> (if (same.errorMeters <= point.errorMeters || same.altitudeMeters != null && point.altitudeMeters == null) same else point)
          .copy(altitudeMeters = point.altitudeMeters ?: same.altitudeMeters, seenAtMillis = maxOf(point.seenAtMillis, same.seenAtMillis))
      }
      return (known - listOfNotNull(same).toSet() + listOfNotNull(now))
        .filter { nowMillis - it.seenAtMillis <= PressureRepository.KEEP_MILLIS }.takeLast(MAX_GROUNDS)
    }

    private fun decodeGrounds(text: String?): List<GroundPoint> = text.orEmpty().split('\n').mapNotNull { line ->
      val parts = line.split('\t').map(String::toDoubleOrNull)
      if (parts.size < 4 || parts.take(4).any { it == null }) return@mapNotNull null
      GroundPoint(parts[0]!!, parts[1]!!, parts[2]!!, parts[3]!!, parts.getOrNull(4), parts.getOrNull(5)?.toLong() ?: 0L)
    }

    private fun decodeForecast(text: String?): ForecastPressure {
      val lines = text.orEmpty().split('\n')
      val hours = lines.drop(1).mapNotNull { line ->
        val (hour, hpa) = line.split('\t').takeIf { it.size == 2 } ?: return@mapNotNull null
        (hour.toLongOrNull() ?: return@mapNotNull null) to (hpa.toDoubleOrNull() ?: return@mapNotNull null)
      }
      return ForecastPressure(TreeMap(hours.toMap()), lines.first().toLongOrNull() ?: 0L)
    }
  }
}
