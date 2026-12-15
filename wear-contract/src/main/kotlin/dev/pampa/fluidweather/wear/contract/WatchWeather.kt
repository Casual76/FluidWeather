package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import java.security.MessageDigest
import java.time.LocalDate

/**
 * La v1 porta solo il posto GPS del telefono. Con [location] assente resta, se si sa,
 * l'ora dell'ultimo giro GPS. Le misure restano metriche fino alla presentazione.
 */
data class WatchWeather(
  val generatedAtMillis: Long,
  val fetchedAtMillis: Long?,
  val units: UnitPreferences,
  val languageTag: String,
  val location: WatchLocation?,
) {
  val locationAvailable: Boolean get() = location != null

  /** Scadenza assoluta come in FluidWearStatus. Ripubblicare non ringiovanisce il dato. */
  val staleAfterMillis: Long? get() = fetchedAtMillis?.plus(MAX_AGE_MILLIS)

  /** SHA-256 dei byte che arrivano al polso, neutralizzata solo l'ora di invio. */
  fun fingerprint(): String = MessageDigest.getInstance("SHA-256")
    .digest(WatchWeatherCodec.encode(copy(generatedAtMillis = 0))).toHexString()

  companion object {
    /** Dopo tre ore senza un giro GPS si dichiara la posizione non disponibile. */
    const val MAX_AGE_MILLIS = 3 * 3_600_000L
    /** L'ora in corso e le successive. Dopo tre cambi d'ora ne restano ancora dodici. */
    const val MAX_HOURS = 12 + 3
    const val MAX_DAYS = 7
    const val MAX_ALERTS = 5
  }
}

data class WatchLocation(
  val name: String?,
  val zoneId: String,
  val current: WatchCurrent,
  val hours: List<WatchHour>,
  val days: List<WatchDay>,
  val nowcast: WatchNowcast?,
  val alerts: List<WatchAlert>,
)

data class WatchCurrent(
  val temperatureC: Double?,
  val apparentC: Double?,
  val kind: WeatherKind?,
  val night: Boolean,
  val minC: Double?,
  val maxC: Double?,
  val windKmh: Double?,
  val humidityPercent: Double?,
)

data class WatchHour(
  val timestampMillis: Long,
  val kind: WeatherKind?,
  val night: Boolean,
  val temperatureC: Double?,
  val rainPercent: Double?,
)

data class WatchDay(
  val date: LocalDate,
  val kind: WeatherKind?,
  val minC: Double?,
  val maxC: Double?,
  val rainPercent: Double?,
)

/** Le tre finestre del verdetto del telefono sono 0–1, 1–3 e 3–6 ore. */
data class WatchNowcast(
  val atMillis: Long,
  val percent01: Int?,
  val percent13: Int?,
  val percent36: Int?,
  val observed: Boolean,
  val arrivalAtMillis: Long?,
  val endAtMillis: Long?,
)

enum class WatchSeverity(val rank: Int) {
  UNKNOWN(0), MINOR(1), MODERATE(2), SEVERE(3), EXTREME(4);

  companion object {
    /** Il rango CAP di OfficialAlert.severityRank(), indipendente dalla lingua dell'ente. */
    fun fromRank(rank: Int): WatchSeverity = entries.firstOrNull { it.rank == rank } ?: UNKNOWN
  }
}

data class WatchAlert(
  val event: String,
  val severity: WatchSeverity,
  val onsetMillis: Long?,
  val expiresMillis: Long?,
  val area: String?,
  val source: String,
  val description: String?,
  val instruction: String?,
)
