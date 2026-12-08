package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.VerificationStore
import kotlin.math.pow
import kotlinx.coroutines.CancellationException

/** Da dove arriva il peso di un provider: la classifica lo dichiara sempre. */
enum class WeightSource { LEARNED, PRIOR }

data class ProviderWeight(
  val providerId: String,
  val weight: Double,
  val source: WeightSource,
  /** MAE decaduto quando il peso e' appreso; NaN quando e' un prior. */
  val decayedMae: Double,
  val verificationCount: Int,
)

/**
 * La cascata dei pesi promessa dal piano, per variabile e fascia di orizzonte:
 *
 *  1. APPRESO — con almeno [minVerifications] giudizi locali, il peso e' 1/(MAE+eps)²: chi
 *     sbaglia il doppio pesa (circa) un quarto. Il MAE e' decaduto esponenzialmente
 *     (dimezzamento a [halfLifeDays] giorni): il provider che era bravo l'anno scorso e ora
 *     sbanda viene raggiunto dai fatti in fretta.
 *  2. PRIOR — sotto soglia si usa l'editoriale per macro-regione ([RegionalPriors]).
 *
 * Il "provider predefinito" del piano e' il gradino zero: anche senza priori nominati, il
 * floor dei priori garantisce che open-meteo (e chiunque altro) abbia un peso non nullo.
 */
class ProviderScoreboard(
  private val store: VerificationStore,
  private val minVerifications: Int = 20,
  private val halfLifeDays: Double = 14.0,
  private val clock: () -> Long = System::currentTimeMillis,
  /**
   * Sorgente opzionale dei giudizi indipendenti sulla pioggia ([RainEventVerification]):
   * abilita i pesi dinamici per abilita' tramite Brier appaiato ([PairedBrierSkill]) per `PRECIP_PROBABILITY`.
   */
  private val rainVerifications: (suspend (sinceMillis: Long) -> List<RainEventVerification>)? = null,
) {

  suspend fun weights(
    variable: String,
    bucket: HorizonBucket,
    latitude: Double,
    longitude: Double,
    providerIds: List<String>,
  ): Map<String, ProviderWeight> {
    val region = MacroRegion.of(latitude, longitude)
    val verifications = store.verificationsFor(variable, bucket).groupBy { it.providerId }

    return providerIds.associateWith { providerId ->
      val own = verifications[providerId].orEmpty()
      val decayedCount = own.sumOf { decay(it) }
      if (own.size >= minVerifications && decayedCount > 1.0) {
        val mae = own.sumOf { decay(it) * it.absoluteError } / decayedCount
        ProviderWeight(
          providerId = providerId,
          weight = 1.0 / (mae + MAE_EPSILON).pow(2),
          source = WeightSource.LEARNED,
          decayedMae = mae,
          verificationCount = own.size,
        )
      } else {
        ProviderWeight(
          providerId = providerId,
          weight = RegionalPriors.prior(region, providerId),
          source = WeightSource.PRIOR,
          decayedMae = Double.NaN,
          verificationCount = own.size,
        )
      }
    }
  }

  /**
   * Pesi specifici per la probabilita' di pioggia (`PRECIP_PROBABILITY`) basati sul Brier appaiato
   * contro il pannello di verita' indipendente; `null` se la sorgente pioggia non e' collegata o
   * fallisce (in tal caso [ForecastFusion] ripiega sulla media dei pesi verificati).
   */
  suspend fun precipProbabilityWeights(
    bucket: HorizonBucket,
    latitude: Double,
    longitude: Double,
    providerIds: List<String>,
  ): Map<String, ProviderWeight>? {
    val loader = rainVerifications ?: return null
    val now = clock()
    val rows = try {
      loader(now - PairedBrierSkill.WINDOW_MILLIS)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    }
    if (rows.isEmpty()) return null
    val paired = PairedBrierSkill.weights(
      verifications = rows,
      bucket = bucket,
      latitude = latitude,
      longitude = longitude,
      providerIds = providerIds,
      nowMillis = now,
    )
    return if (paired.values.any { it.source == WeightSource.LEARNED }) paired else null
  }

  private fun decay(verification: ForecastVerification): Double {
    val ageDays = (clock() - verification.verifiedAtMillis) / 86_400_000.0
    return 0.5.pow(ageDays / halfLifeDays)
  }

  private companion object {
    /**
     * Evita il peso infinito del provider perfetto e fissa la scala: con eps pari al rumore
     * tipico della variabile piu' fine (0,3), un MAE nullo vale ~11 e un MAE di 1,0 vale ~0,6.
     */
    const val MAE_EPSILON = 0.3
  }
}
