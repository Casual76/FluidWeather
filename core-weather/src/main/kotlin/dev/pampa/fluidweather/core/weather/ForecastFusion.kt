package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.AccumulationAnchor
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.WeatherKind

/**
 * La fusione: per ogni ora e variabile, media pesata delle opinioni disponibili, con i pesi
 * della cascata ([ProviderScoreboard]) e la tracciabilita' completa — ogni valore porta la
 * lista di chi ha contribuito e con che peso, perche' il piano promette che ogni previsione
 * resta riconducibile alla sua fonte.
 *
 * L'override "usa solo questo dove e' supportato" agisce qui: se il provider scelto ha
 * un'opinione per l'ora, e' l'unica che conta; dove non arriva, la cascata riprende il volante
 * (l'override non deve mai trasformarsi in un buco nel forecast).
 */
class ForecastFusion(private val scoreboard: ProviderScoreboard) {

  suspend fun fuse(
    fetches: List<ProviderFetch>,
    latitude: Double,
    longitude: Double,
    nowMillis: Long,
    onlyProviderId: String? = null,
  ): FusedForecast {
    val bundles = fetches.mapNotNull { it.bundle }
    if (bundles.isEmpty()) return FusedForecast(emptyList(), emptyMap())
    val providerIds = bundles.map { it.providerId }

    // Pesi per variabile e fascia, calcolati una volta per fusione. Le variabili verificate
    // hanno la loro classifica; le altre (probabilita', UV, visibilita'...) ereditano la media
    // dei pesi verificati del provider: chi ci prende sul misurabile e' credibile anche li'.
    val weightTable = HorizonBucket.entries.associateWith { bucket ->
      val verifiedWeights = FusionVariables.verified.associateWith { variable ->
        scoreboard.weights(variable, bucket, latitude, longitude, providerIds)
      }
      val aggregate = providerIds.associateWith { providerId ->
        val mean = verifiedWeights.values.mapNotNull { it[providerId]?.weight }.average()
        ProviderWeight(providerId, mean, WeightSource.PRIOR, Double.NaN, 0)
      }
      FusionVariables.all.associateWith { variable ->
        verifiedWeights[variable] ?: aggregate
      }
    }

    val timeline = bundles.flatMap { bundle -> bundle.hourly.map { it.timestampMillis } }
      .filter { it >= nowMillis - 3_600_000L }
      .distinct()
      .sorted()

    val usedWeights = mutableMapOf<String, MutableList<Double>>()

    val hours = timeline.map { timestamp ->
      val bucket = HorizonBucket.of(((timestamp - nowMillis) / 3_600_000L).toInt().coerceAtLeast(0))
      val values = mutableMapOf<String, FusedValue>()
      var kind: WeatherKind? = null
      var kindWeight = -1.0

      for (variable in FusionVariables.all) {
        val weights = weightTable.getValue(bucket).getValue(variable)
        val contributions = bundles.mapNotNull { bundle ->
          val value = valueFor(bundle, timestamp, variable) ?: return@mapNotNull null
          val eligible = onlyProviderId == null || bundle.providerId == onlyProviderId
          if (!eligible) return@mapNotNull null
          Contribution(
            providerId = bundle.providerId,
            weight = weights[bundle.providerId]?.weight ?: 0.0,
            value = value,
          )
        }.ifEmpty {
          // L'override non copre quest'ora: si torna alla cascata piena.
          if (onlyProviderId == null) {
            emptyList()
          } else {
            bundles.mapNotNull { bundle ->
              val value = valueFor(bundle, timestamp, variable) ?: return@mapNotNull null
              Contribution(bundle.providerId, weights[bundle.providerId]?.weight ?: 0.0, value)
            }
          }
        }

        val totalWeight = contributions.sumOf { it.weight }
        if (contributions.isEmpty() || totalWeight <= 0.0) continue

        val normalized = contributions.map { it.copy(weight = it.weight / totalWeight) }
        values[variable] = FusedValue(
          value = normalized.sumOf { it.weight * it.value },
          contributions = normalized.sortedByDescending { it.weight },
        )
        normalized.forEach { usedWeights.getOrPut(it.providerId) { mutableListOf() } += it.weight }
      }

      // Condizione e direzione del vento non si mediano: parla il provider col peso maggiore.
      var windDirection: Double? = null
      var windWeight = -1.0
      for (bundle in bundles) {
        if (onlyProviderId != null && bundle.providerId != onlyProviderId) continue
        val point = bundle.at(timestamp) ?: continue
        val weight = weightTable.getValue(bucket)
          .getValue(FusionVariables.PRECIPITATION)[bundle.providerId]?.weight ?: 0.0
        if (point.kind != null && weight > kindWeight) {
          kindWeight = weight
          kind = point.kind
        }
        if (point.windDirectionDeg != null && weight > windWeight) {
          windWeight = weight
          windDirection = point.windDirectionDeg
        }
      }

      FusedHour(
        timestampMillis = timestamp,
        values = values,
        kind = kind,
        windDirectionDeg = windDirection,
      )
    }.filter { it.values.isNotEmpty() }

    return FusedForecast(
      hours = hours,
      providerWeights = usedWeights.mapValues { (_, list) -> list.average() },
    )
  }

  /**
   * Legge la variabile [variable] al [timestampMillis] normalizzando la precipitazione in mm/h:
   * evita di mediare cumulate da 3 ore (es. OpenWeatherMap) con cumulate da 1 ora (es. Open-Meteo)
   * e rispetta l'ancoraggio dell'intervallo (`PRECEDING`/`FOLLOWING`) sui passi multi-ora.
   */
  private fun valueFor(bundle: ForecastBundle, timestampMillis: Long, variable: String): Double? {
    if (variable != FusionVariables.PRECIPITATION) {
      val point = bundle.at(timestampMillis) ?: return null
      return FusionVariables.of(point, variable)
    }
    val meta = bundle.hourlyPrecipitation
    val duration = meta?.durationMillis
    val point = if (duration != null && duration > HOUR_MILLIS) {
      when (meta.anchor) {
        AccumulationAnchor.PRECEDING ->
          bundle.hourly.firstOrNull { timestampMillis > it.timestampMillis - duration && timestampMillis <= it.timestampMillis }
        AccumulationAnchor.FOLLOWING ->
          bundle.hourly.firstOrNull { timestampMillis >= it.timestampMillis && timestampMillis < it.timestampMillis + duration }
        AccumulationAnchor.UNKNOWN -> bundle.at(timestampMillis)
      }
    } else {
      bundle.at(timestampMillis)
    }
    val raw = point?.precipitationMm ?: return null
    if (!raw.isFinite() || raw < 0.0) return null
    return if (duration != null && duration > 0L && duration != HOUR_MILLIS) {
      raw * (HOUR_MILLIS.toDouble() / duration.toDouble())
    } else {
      raw
    }
  }

  private companion object {
    const val HOUR_MILLIS = 3_600_000L
  }
}
