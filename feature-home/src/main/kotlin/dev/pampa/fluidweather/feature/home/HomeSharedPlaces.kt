package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.Immutable
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.haversineKm

/**
 * Un luogo condiviso da Pampa Store (Casa, Lavoro, Scuola o altro), gia' validato come [Place]
 * di dominio e pronto per essere salvato e selezionato in [LocationPane].
 *
 * [subtitle] porta l'eventuale indirizzo solo per il selettore locale: **non** entra in
 * [Place.region], cosi' il tool federato `localita_salvate` non espone indirizzi civici ad Aria.
 */
@Immutable
data class HomeSharedPlace(
  val place: Place,
  /** `home`, `work`, `school`, o `other` (dal protocollo `engine-account`). */
  val kind: String,
  /** Indirizzo visibile solo nella riga del selettore, mai salvato in `Place.region`. */
  val subtitle: String? = null,
  /** Generazione del `DataWipeGuard` catturata quando questa riga e' stata caricata dallo Store. */
  val loadedWipeGeneration: Long? = null,
)

/**
 * Slot disaccoppiato per i Luoghi comuni di Pampa Store (`Places.ASK`, F10.8): mantiene
 * `:feature-home` indipendente da `:engine-account` e facilmente verificabile nei test.
 */
@Immutable
data class HomeSharedPlacesSlot(
  /** Vero solo quando il permesso e' `NOT_ASKED` e Pampa Store espone l'intent di richiesta. */
  val canRequestAccess: Boolean = false,
  /** Vero quando il permesso e' `READ_WRITE` e l'app puo' salvare luoghi in Pampa Store (`putPlace`). */
  val canWrite: Boolean = false,
  /** Vero quando il permesso e' `READ` e lo Store permette di chiedere l'estensione in scrittura. */
  val canRequestWriteAccess: Boolean = false,
  /** Luoghi condivisi validi letti dallo Store (quando il permesso e' `READ` o `READ_WRITE`). */
  val places: List<HomeSharedPlace> = emptyList(),
  /** Apre la richiesta permesso luoghi dello Store con `StartActivityForResult`. */
  val onRequestAccess: (() -> Unit)? = null,
  /** Rilegge permesso e lista quando si apre `LocationPane`. */
  val onPaneOpened: (() -> Unit)? = null,
  /**
   * Ricontrolla il consenso ai Luoghi comuni prima di salvare e selezionare il luogo condiviso;
   * invoca `onAllowed(place, observedWipeGeneration)` solo se l'accesso e' ancora `READ` o `READ_WRITE`,
   * portando con se' la generazione del `DataWipeGuard` fotografata prima della verifica.
   */
  val onSelectPlace: ((HomeSharedPlace, onAllowed: (Place, Long?) -> Unit) -> Unit)? = null,
  /**
   * Salva una localita' di FluidWeather nei Luoghi comuni Pampa (`PampaAccount.putPlace`) se
   * `canWrite`, oppure apre `placesRequestIntent(write = true)` se `canRequestWriteAccess`.
   */
  val onShareToPampa: ((Place) -> Unit)? = null,
)

/** Raggio massimo di deduplica tra un luogo salvato locale e un Luogo comune Pampa (0,5 km). */
const val PAMPA_PLACE_DEDUP_KM: Double = 0.5

/** Vero se [saved] coincide con almeno un luogo condiviso Pampa (stesso id o entro [thresholdKm]). */
internal fun isMatchingPampaPlace(
  saved: Place,
  shared: List<HomeSharedPlace>,
  thresholdKm: Double = PAMPA_PLACE_DEDUP_KM,
): Boolean {
  if (saved.isGps || shared.isEmpty() || !saved.latitude.isFinite() || !saved.longitude.isFinite()) return false
  return shared.any { candidate ->
    !candidate.place.isGps && (
      candidate.place.id == saved.id ||
        (candidate.place.latitude.isFinite() && candidate.place.longitude.isFinite() &&
          haversineKm(candidate.place.latitude, candidate.place.longitude, saved.latitude, saved.longitude) <= thresholdKm)
      )
  }
}

/**
 * Scarta dai luoghi condivisi quelli gia' presenti tra le localita' salvate dell'utente (stesso id
 * deterministico oppure coordinate entro [thresholdKm]), preservando l'ordine originale.
 */
internal fun filterUnsavedSharedPlaces(
  shared: List<HomeSharedPlace>,
  saved: List<Place>,
  thresholdKm: Double = PAMPA_PLACE_DEDUP_KM,
): List<HomeSharedPlace> {
  if (shared.isEmpty()) return emptyList()
  val savedNonGps = saved.filterNot { it.isGps }
  val savedIds = savedNonGps.map { it.id }.toSet()
  return shared.filter { candidate ->
    if (candidate.place.isGps) return@filter false
    if (candidate.place.id in savedIds) return@filter false
    savedNonGps.none { existing ->
      existing.latitude.isFinite() && existing.longitude.isFinite() &&
        haversineKm(candidate.place.latitude, candidate.place.longitude, existing.latitude, existing.longitude) <= thresholdKm
    }
  }
}
