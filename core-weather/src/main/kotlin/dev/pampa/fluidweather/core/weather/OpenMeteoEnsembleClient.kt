package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.QuantileBand
import dev.pampa.fluidweather.core.model.WeatherPoint
import dev.pampa.fluidweather.core.model.WeightedQuantiles
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * Un'ora della distribuzione ensemble NWP (membri indipendenti di ICON/ECMWF EPS):
 * espone le bande reali P10/P50/P90 di temperatura e precipitazione per la verifica CRPS/pinball
 * e per mostrare l'incertezza meteorologica reale nei grafici.
 */
data class EnsembleHour(
  val timestampMillis: Long,
  val temperatureC: QuantileBand?,
  val precipitationMm: QuantileBand?,
)

data class EnsembleForecast(
  val latitude: Double,
  val longitude: Double,
  val fetchedAtMillis: Long,
  val hours: List<EnsembleHour>,
)

/**
 * Client opzionale per l'API Open-Meteo Ensemble (`ensemble-api.open-meteo.com`, CC BY 4.0,
 * senza chiave): estrae tutti i membri `temperature_2m_member*` e `precipitation_member*` di
 * `icon_seamless` ed `ecmwf_ifs025`, calcolando direttamente i quantili P10/P50/P90 per ogni ora.
 * Fail-open: un errore di rete o un JSON parziale restituisce `null` senza mai bloccare la Home.
 */
class OpenMeteoEnsembleClient(
  private val http: ProviderHttp,
  private val models: String = DEFAULT_MODELS,
  private val forecastDays: Int = 5,
) {

  suspend fun fetch(latitude: Double, longitude: Double): EnsembleForecast? {
    if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
      return null
    }
    val (lat, lon) = WeatherPoint.round(latitude, longitude)
    val url = buildString {
      append("https://ensemble-api.open-meteo.com/v1/ensemble")
      append("?latitude=$lat&longitude=$lon")
      append("&hourly=temperature_2m,precipitation")
      append("&models=$models")
      append("&forecast_days=${forecastDays.coerceIn(1, 10)}")
      append("&timeformat=unixtime&timezone=UTC")
    }
    val response = try {
      http.readJsonTimed(url, ENSEMBLE_TTL_MILLIS)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    }
    val hourly = response.value["hourly"] as? JsonObject ?: return null
    val times = hourly["time"].asArray().map { element ->
      element.double()?.takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE / 1000.0 && it % 1.0 == 0.0 }
        ?.toLong()?.times(1_000L)
    }
    if (times.isEmpty()) return null

    val modelNames = models.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("default") }

    // Raggruppa per modello: riconosce sia il formato singolo modello (`prefix` / `prefix_memberNN`)
    // sia il formato multi-modello di Open-Meteo (`prefix_<model>` control run + `prefix_memberNN_<model>`).
    fun groupedSeries(prefix: String): Map<String, List<List<Double?>>> {
      val byModel = linkedMapOf<String, MutableList<List<Double?>>>()
      for ((key, element) in hourly.entries) {
        if (key != prefix && !key.startsWith("${prefix}_")) continue
        val suffix = key.removePrefix(prefix).removePrefix("_")
        val matchedModel = modelNames.firstOrNull { m ->
          suffix == m || suffix.endsWith("_$m")
        }
        val isMember = suffix.isEmpty() || suffix.startsWith("member") || matchedModel != null
        if (!isMember) continue
        val bucket = matchedModel ?: modelNames.first()
        val series = element.asArray().map { it.double()?.takeIf(Double::isFinite) }
        byModel.getOrPut(bucket) { mutableListOf() } += series
      }
      return byModel
    }

    // Pesa ogni modello in modo equo (1 / numero_membri_del_modello) cosi' i 50 membri ECMWF non
    // schiacciano i 40 membri ICON, e gestisce eventuali passi a 3 h con null su un modello.
    fun weightedValuesAt(
      grouped: Map<String, List<List<Double?>>>,
      idx: Int,
      nonNegative: Boolean = false,
    ): List<Pair<Double, Double>> {
      val weighted = mutableListOf<Pair<Double, Double>>()
      for ((_, memberList) in grouped) {
        val values = memberList.mapNotNull { series ->
          series.getOrNull(idx)?.takeIf { !nonNegative || it >= 0.0 }
        }
        if (values.isEmpty()) continue
        val perMemberWeight = 1.0 / values.size.toDouble()
        values.forEach { v -> weighted += v to perMemberWeight }
      }
      return weighted
    }

    val tempMembers = groupedSeries("temperature_2m")
    val precipMembers = groupedSeries("precipitation")
    if (tempMembers.isEmpty() && precipMembers.isEmpty()) return null

    val hours = times.mapIndexedNotNull { idx, ts ->
      val timestamp = ts ?: return@mapIndexedNotNull null
      val tempBand = WeightedQuantiles.compute(weightedValuesAt(tempMembers, idx, nonNegative = false))
      val precipBand = WeightedQuantiles.compute(weightedValuesAt(precipMembers, idx, nonNegative = true))
      if (tempBand == null && precipBand == null) null else EnsembleHour(timestamp, tempBand, precipBand)
    }
    if (hours.isEmpty()) return null
    return EnsembleForecast(
      latitude = lat,
      longitude = lon,
      fetchedAtMillis = response.downloadedAtMillis,
      hours = hours,
    )
  }

  companion object {
    const val DEFAULT_MODELS: String = "icon_seamless,ecmwf_ifs025"
    const val ENSEMBLE_TTL_MILLIS: Long = 30 * 60_000L
    const val ATTRIBUTION: String = "Ensemble data by Open-Meteo.com (CC BY 4.0)"
  }
}
