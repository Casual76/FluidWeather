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
  /** Scadenza assoluta scelta dal telefono, indipendente dall’ora di invio. */
  val staleAfterMillis: Long?,
  /**
   * La risposta a un «Aggiorna» per cui il telefono non ha trovato la posizione: il meteo è quello di prima. Un polso
   * che non conosce il campo lo ignora e mostra lo stesso meteo, con la sua ora.
   */
  val positionMissed: Boolean = false,
) {
  init {
    require(if (fetchedAtMillis == null) staleAfterMillis == null && location?.weatherAvailable != true
      else staleAfterMillis != null && staleAfterMillis >= fetchedAtMillis)
  }

  val locationAvailable: Boolean get() = location != null

  /** SHA-256 dei byte che arrivano al polso, neutralizzata solo l'ora di invio. */
  fun fingerprint(): String = MessageDigest.getInstance("SHA-256")
    .digest(WatchWeatherCodec.encode(copy(generatedAtMillis = 0))).toHexString()

  companion object {
    /** L'ora in corso e le successive. Dopo tre cambi d'ora ne restano ancora dodici. */
    const val MAX_HOURS = 12 + 3
    const val MAX_DAYS = 7
    const val MAX_ALERTS = 5
  }
}

enum class WatchAlertsStatus { OK, UNAVAILABLE, NOT_COVERED, OFF }

/**
 * L'assenza del meteo non cancella il fix, il verdetto locale o le allerte.
 * [hours] è in ordine cronologico senza doppioni, [alerts] per gravità decrescente
 * (a parità vale l'ordine del servizio). Gli avvisi futuri mantengono il loro inizio.
 */
data class WatchLocation(
  val name: String?,
  val zoneId: String,
  val current: WatchCurrent?,
  val hours: List<WatchHour>,
  val days: List<WatchDay>,
  val nowcast: WatchNowcast?,
  val alerts: List<WatchAlert>,
  val alertsStatus: WatchAlertsStatus,
  val alertsCheckedAtMillis: Long?,
  /** La cadenza del ciclo è nota solo sul telefono. */
  val alertsValidUntilMillis: Long?,
) {
  val weatherAvailable: Boolean get() = current?.let {
    it.temperatureC?.isFinite() == true || (it.kind != null && it.kind != WeatherKind.UNKNOWN)
  } == true
}

data class WatchCurrent(
  val temperatureC: Double?,
  val apparentC: Double?,
  val kind: WeatherKind?,
  val night: Boolean,
  val minC: Double?,
  val maxC: Double?,
  val windKmh: Double?,
  val humidityPercent: Double?,
  /** Se la testata viene dalle osservazioni, può scadere prima della previsione. */
  val staleAfterMillis: Long? = null,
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
) {
  companion object {
    /** Dopo un'ora è già trascorsa tutta la prima finestra del verdetto. */
    const val VALID_MILLIS = 3_600_000L
  }
}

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
) {
  init { require(event.isNotBlank()) }

  fun inForce(nowMillis: Long): Boolean =
    (onsetMillis == null || onsetMillis <= nowMillis) && (expiresMillis == null || nowMillis < expiresMillis)
}
