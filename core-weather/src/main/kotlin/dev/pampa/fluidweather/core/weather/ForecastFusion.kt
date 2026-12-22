package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WeightedQuantiles
import dev.pampa.fluidweather.core.model.WetBulbTemperature
import dev.pampa.fluidweather.core.model.fusedHoursStart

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
      val pairedPop = if (bucket == HorizonBucket.SHORT) {
        scoreboard.precipProbabilityWeights(bucket, latitude, longitude, providerIds)
      } else {
        null
      }
      FusionVariables.all.associateWith { variable ->
        when {
          variable == FusionVariables.PRECIP_PROBABILITY && pairedPop != null -> pairedPop
          else -> verifiedWeights[variable] ?: aggregate
        }
      }
    }

    // Una riga sola per ogni ora, l'intera se c'e': accanto alle altre un fornitore con le ore a mezz'ora (Meteosource in
    // India) farebbe contare due volte la pioggia.
    val timeline = bundles.flatMap { bundle -> bundle.hourly.map { it.timestampMillis } }
      .filter { it >= fusedHoursStart(nowMillis) }
      .sorted()
      .distinctBy { Math.floorDiv(it, HOUR_MILLIS) }

    val usedWeights = mutableMapOf<String, MutableList<Double>>()

    val hours = timeline.map { timestamp ->
      val bucket = HorizonBucket.of(((timestamp - nowMillis) / 3_600_000L).toInt().coerceAtLeast(0))
      val values = mutableMapOf<String, FusedValue>()
      var kind: WeatherKind? = null
      var kindWeight = -1.0

      for (variable in FusionVariables.all) {
        val weights = weightTable.getValue(bucket).getValue(variable)
        val rawContributions = bundles.mapNotNull { bundle ->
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
        val contributions = deduplicateContributions(rawContributions, onlyProviderId)

        val totalWeight = contributions.sumOf { it.weight }
        if (contributions.isEmpty() || totalWeight <= 0.0) continue

        val normalized = contributions.map { it.copy(weight = it.weight / totalWeight) }
        values[variable] = FusedValue(
          value = normalized.sumOf { it.weight * it.value },
          contributions = normalized.sortedByDescending { it.weight },
          band = WeightedQuantiles.fromContributions(normalized),
        )
        // I pesi mostrati sono quelli della previsione: nelle ore passate mancano i fornitori che non le danno.
        if (timestamp >= nowMillis - HOUR_MILLIS) {
          normalized.forEach { usedWeights.getOrPut(it.providerId) { mutableListOf() } += it.weight }
        }
      }

      // Condizione e direzione del vento non si mediano: parla il provider col peso maggiore.
      var windDirection: Double? = null
      var windWeight = -1.0
      for (bundle in bundles) {
        if (onlyProviderId != null && bundle.providerId != onlyProviderId) continue
        val weight = weightTable.getValue(bucket)
          .getValue(FusionVariables.PRECIPITATION)[bundle.providerId]?.weight ?: 0.0
        val bundleKind = bundle.kindFrom(timestamp)
        if (bundleKind != null && weight > kindWeight) {
          kindWeight = weight
          kind = bundleKind
        }
        val direction = bundle.at(timestamp)?.windDirectionDeg
        if (direction != null && weight > windWeight) {
          windWeight = weight
          windDirection = direction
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
   * Legge la variabile [variable] per l'ora che comincia a [timestampMillis]. Pioggia e probabilita' vengono dalla riga
   * che copre quell'ora ([ForecastBundle.rainRowAt]), i millimetri gia' riportati a un'ora: cosi' una fonte che etichetta
   * per inizio e una per fine intervallo, o un passo di 3 ore (OpenWeatherMap), dicono la stessa cosa sulla stessa ora.
   * Raffica massima e UV medio di Open-Meteo sono anch'essi dell'ora prima dell'etichetta («preceding hour» nella sua
   * documentazione); gli altri fornitori non lo dicono e restano all'istante.
   */
  private fun valueFor(bundle: ForecastBundle, timestampMillis: Long, variable: String): Double? = when (variable) {
    FusionVariables.PRECIPITATION -> bundle.rainMmFrom(timestampMillis)
    FusionVariables.PRECIP_PROBABILITY -> bundle.rainRowAt(timestampMillis)?.precipitationProbabilityPercent
    FusionVariables.WIND_GUST, FusionVariables.UV_INDEX -> {
      val precedingHour = bundle.providerId.startsWith(ProviderRegistry.OPEN_METEO)
      (if (precedingHour) bundle.rainRowAt(timestampMillis) else bundle.at(timestampMillis))?.let { FusionVariables.of(it, variable) }
    }
    FusionVariables.WET_BULB -> bundle.at(timestampMillis)?.let { point ->
      point.wetBulbTemperatureC?.takeIf { it.isFinite() } ?: point.temperatureC?.let { t ->
        point.relativeHumidityPercent?.let { rh -> WetBulbTemperature.celsius(t, rh) }
      }
    }
    else -> bundle.at(timestampMillis)?.let { FusionVariables.of(it, variable) }
  }

  /**
   * Evita doppi/tripli conteggi nella media e nelle bande di accordo P10-P90:
   * 1. rimuove i seamless duplicati esatti quando il modello regionale esplicito copre la stessa ora
   *    (es. `icon_seamless` soppresso quando `icon_d2` risponde nelle prime 48 h);
   * 2. esclude il meta-aggregatore `open-meteo` (`best_match`) quando ci sono almeno 2 modelli
   *    fisici espliciti per quest'ora (evita di contare due volte il modello scelto da `best_match`);
   * 3. attenua leggermente (`0,75x`) i membri della stessa famiglia correlata (es. ECMWF IFS + AIFS)
   *    quando entrambi sono presenti, preservando entrambi i valori distinti nella banda.
   */
  private fun deduplicateContributions(
    contributions: List<Contribution>,
    onlyProviderId: String?,
  ): List<Contribution> {
    if (onlyProviderId != null || contributions.size < 2) return contributions
    val presentIds = contributions.mapTo(mutableSetOf()) { it.providerId }
    val withoutSuperseded = contributions.filter { c ->
      val superseder = ProviderRegistry.supersededByWhenPresent(c.providerId)
      superseder == null || superseder !in presentIds
    }
    val explicitModels = withoutSuperseded.filterNot { ProviderRegistry.isMetaAggregator(it.providerId) }
    val independent = if (explicitModels.size >= 2) explicitModels else withoutSuperseded

    val familyCounts = independent
      .mapNotNull { ProviderRegistry.correlatedFamily(it.providerId) }
      .groupingBy { it }
      .eachCount()

    return independent.map { c ->
      val family = ProviderRegistry.correlatedFamily(c.providerId)
      val count = if (family != null) familyCounts[family] ?: 1 else 1
      if (count > 1) c.copy(weight = c.weight * CORRELATED_FAMILY_FACTOR) else c
    }
  }

  private companion object {
    const val HOUR_MILLIS = 3_600_000L
    const val CORRELATED_FAMILY_FACTOR = 0.75
  }
}
