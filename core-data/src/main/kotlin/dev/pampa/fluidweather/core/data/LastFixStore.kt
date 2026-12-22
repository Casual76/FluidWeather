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
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.LastFix
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.lastFixDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "last_fix",
  // Corrotto = si riparte da vuoto: un ultimo fix perso costa un giro del barometro, non l'app.
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * L'ultimo fix GPS fresco, su un file suo (`last_fix`).
 *
 * File a parte e non chiavi dentro `fluidweather`: e' un dato di posizione, e "Dati e privacy" lo
 * deve poter cancellare da solo e verificare che sia sparito, senza toccare le impostazioni che
 * restano. Vive su disco e non in memoria perche' i worker in background nascono in processi nuovi
 * e l'ultimo fix e' proprio cio' che serve quando il fix nuovo non arriva. Le date oltre adesso non si leggono: vedi
 * [DataAge.CLOCK_SKEW_MILLIS].
 */
class LastFixStore(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {

  val fixes: Flow<LastFix?> = context.lastFixDataStore.data.map { preferences ->
    val latitude = preferences[Latitude] ?: return@map null
    val longitude = preferences[Longitude] ?: return@map null
    val fixedAt = preferences[FixedAt] ?: return@map null
    LastFix(latitude, longitude, fixedAt, preferences[Accuracy]).takeIf { fixedAt <= until() }
  }.distinctUntilChanged()

  suspend fun current(): LastFix? = fixes.first()

  /**
   * Tiene solo il piu' recente, per l'istante del fix e non per l'ordine d'arrivo: due giri che
   * finiscono fuori ordine (uno col fix vecchio di un quarto d'ora, arrivato dopo) non devono far
   * tornare indietro il punto. Uno «di domani» invece cede a qualunque altro: e' di quando il telefono era avanti.
   */
  suspend fun record(fix: LastFix) {
    context.lastFixDataStore.edit { preferences ->
      val stored = preferences[FixedAt]
      if (stored != null && stored > fix.fixedAtMillis && stored <= until()) return@edit
      if (!sameSpot(preferences[Latitude], preferences[Longitude], fix) || (preferences[SpotSince] ?: 0L) > until()) {
        preferences[SpotSince] = fix.fixedAtMillis
      }
      preferences[Latitude] = fix.latitude
      preferences[Longitude] = fix.longitude
      preferences[FixedAt] = fix.fixedAtMillis
      if (stored != fix.fixedAtMillis) {
        preferences -= StillAt
        preferences -= Accuracy
      }
      fix.accuracyMeters?.let { preferences[Accuracy] = it }
    }
  }

  /** Le domande gia' fatte ad Android: chi gira da solo non ne fa un'altra troppo presto, nemmeno a processo nuovo. */
  suspend fun asks(): LocationAsks = context.lastFixDataStore.data.first().let {
    fun past(key: Preferences.Key<Long>) = it[key]?.takeIf { at -> at <= until() }
    val gpsAsks = it[GpsAt].orEmpty().split(',').mapNotNull(String::toLongOrNull).filter { at -> at <= until() }
    LocationAsks(past(AskedAt), gpsAsks, past(StillAt), past(SpotSince))
  }

  private fun until() = clock() + DataAge.CLOCK_SKEW_MILLIS

  suspend fun asked(atMillis: Long, gps: Boolean) {
    context.lastFixDataStore.edit { preferences ->
      preferences[AskedAt] = atMillis
      if (gps) preferences[GpsAt] = (preferences[GpsAt].orEmpty().split(',').filter(String::isNotEmpty) + "$atMillis").takeLast(MAX_GPS_ASKS).joinToString(",")
    }
  }

  /** Il telefono e' stato visto fermo dove dice l'ultimo fix. */
  suspend fun stillAt(atMillis: Long) {
    context.lastFixDataStore.edit { it[StillAt] = atMillis }
  }

  suspend fun clear() {
    context.lastFixDataStore.edit { it.clear() }
  }

  private fun sameSpot(latitude: Double?, longitude: Double?, fix: LastFix): Boolean {
    if (latitude == null || longitude == null) return false
    val north = (fix.latitude - latitude) * METERS_PER_DEGREE
    val east = (fix.longitude - longitude) * METERS_PER_DEGREE * cos(Math.toRadians(latitude))
    return hypot(north, east) <= SAME_SPOT_METERS
  }

  private companion object {
    /** Quanto ballano le posizioni di Wi-Fi e celle a telefono fermo. */
    const val SAME_SPOT_METERS = 500.0
    const val METERS_PER_DEGREE = 111_195.0
    /** Piu' di quante se ne possano fare in un giorno. */
    const val MAX_GPS_ASKS = 32
    val Latitude = doublePreferencesKey("last_fix_latitude")
    val Longitude = doublePreferencesKey("last_fix_longitude")
    val FixedAt = longPreferencesKey("last_fix_at")
    val Accuracy = doublePreferencesKey("last_fix_accuracy")
    val AskedAt = longPreferencesKey("last_fix_asked_at")
    val GpsAt = stringPreferencesKey("last_fix_gps_asks")
    val StillAt = longPreferencesKey("last_fix_still_at")
    val SpotSince = longPreferencesKey("last_fix_spot_since")
  }
}

/**
 * Quando si e' chiesta la posizione l'ultima volta, quando col GPS (dalla piu' vecchia), quando si e' visto il telefono
 * fermo li', e da quando le posizioni dicono quello stesso punto.
 */
data class LocationAsks(
  val atMillis: Long?,
  val gpsAtMillis: List<Long>,
  val stillAtMillis: Long?,
  val sameSpotSinceMillis: Long?,
)
