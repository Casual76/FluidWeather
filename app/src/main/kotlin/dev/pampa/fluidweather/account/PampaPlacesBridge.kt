package dev.pampa.fluidweather.account

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.antigravity.fluidengine.account.AccountProtocol
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.Place as PampaSharedPlace
import dev.antigravity.fluidengine.account.PlacesAccess
import dev.antigravity.fluidengine.account.PlacesResult
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.feature.home.HomeSharedPlace
import dev.pampa.fluidweather.feature.home.HomeSharedPlacesSlot
import dev.pampa.fluidweather.feature.home.PAMPA_PLACE_DEDUP_KM
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Converte i Luoghi comuni di Pampa Store (`engine-account`) nei [Place] di dominio di
 * FluidWeather con id deterministico negativo (<= -1000L, mai in collisione con [Place.GPS_ID]
 * ne' con gli id positivi del geocoder Open-Meteo).
 *
 * L'indirizzo civico (`shared.address`) resta confinato in [HomeSharedPlace.subtitle] per il solo
 * selettore locale e **non** viene copiato in [Place.region], evitando di esporlo al tool federato
 * `localita_salvate` verso Aria/PampAI.
 */
internal object PampaPlacesMapper {

  private const val MIN_SHARED_ID_MAGNITUDE = 1_000L

  fun deterministicPlaceId(sharedId: String): Long {
    val digest = MessageDigest.getInstance("SHA-256")
      .digest("pampa-shared-place:$sharedId".toByteArray(Charsets.UTF_8))
    val raw = ByteBuffer.wrap(digest, 0, 8).long
    val positive = raw and Long.MAX_VALUE
    val bounded = if (positive < MIN_SHARED_ID_MAGNITUDE) positive + MIN_SHARED_ID_MAGNITUDE else positive
    return -bounded
  }

  fun isValidCoordinate(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() &&
      longitude.isFinite() &&
      latitude in -90.0..90.0 &&
      longitude in -180.0..180.0 &&
      !(latitude == 0.0 && longitude == 0.0)

  fun toHomeSharedPlace(shared: PampaSharedPlace): HomeSharedPlace? {
    val cleanId = shared.id.trim()
    val cleanName = shared.name.trim()
    if (cleanId.isEmpty() || cleanName.isEmpty()) return null
    if (!isValidCoordinate(shared.latitude, shared.longitude)) return null
    val address = shared.address?.trim()?.takeIf { it.isNotEmpty() }
    val kind = when (shared.kind.trim().lowercase()) {
      PampaSharedPlace.HOME -> PampaSharedPlace.HOME
      PampaSharedPlace.WORK -> PampaSharedPlace.WORK
      PampaSharedPlace.SCHOOL -> PampaSharedPlace.SCHOOL
      else -> PampaSharedPlace.OTHER
    }
    return HomeSharedPlace(
      place = Place(
        id = deterministicPlaceId(cleanId),
        name = cleanName,
        region = null,
        latitude = shared.latitude,
        longitude = shared.longitude,
        zoneId = null,
      ),
      kind = kind,
      subtitle = address,
    )
  }

  fun mapAll(shared: List<PampaSharedPlace>): List<HomeSharedPlace> =
    shared.mapNotNull(::toHomeSharedPlace).distinctBy { it.place.id }

  /** Converte una localita' salvata di FluidWeather in un [PampaSharedPlace] pronto per `putPlace`. */
  fun toPampaSharedPlace(
    place: Place,
    kind: String = PampaSharedPlace.OTHER,
  ): PampaSharedPlace? {
    if (place.isGps) return null
    val cleanName = place.name.trim()
    if (cleanName.isEmpty() || !isValidCoordinate(place.latitude, place.longitude)) return null
    val normalizedKind = when (kind.trim().lowercase()) {
      PampaSharedPlace.HOME -> PampaSharedPlace.HOME
      PampaSharedPlace.WORK -> PampaSharedPlace.WORK
      PampaSharedPlace.SCHOOL -> PampaSharedPlace.SCHOOL
      else -> PampaSharedPlace.OTHER
    }
    return PampaSharedPlace(
      id = "fluidweather:${place.id}",
      name = cleanName,
      kind = normalizedKind,
      latitude = place.latitude,
      longitude = place.longitude,
      address = place.region?.trim()?.takeIf { it.isNotEmpty() },
    )
  }
}

internal enum class PutPlaceOutcome { Saved, AlreadyPresent, NeedsWriteConsent, InvalidPlace, Unavailable }

internal data class SharedPlacesSnapshot(
  val access: PlacesAccess = PlacesAccess.NO_STORE,
  val places: List<HomeSharedPlace> = emptyList(),
  val hasRequestIntent: Boolean = false,
  val canRequestWrite: Boolean = false,
  /** Generazione del `DataWipeGuard` al momento in cui questa lista e' stata letta dallo Store. */
  val loadedWipeGeneration: Long? = null,
  val accountKey: String? = null,
  val wipeEpoch: Long = 0L,
) {
  val canWrite: Boolean get() = access == PlacesAccess.READ_WRITE
}

/**
 * Rilegge insieme permesso e lista dallo Store (mai riusando una cache `Ok` stantia), e prima di
 * lanciare la richiesta consenso ricontrolla che lo stato sia ancora `NOT_ASKED`.
 */
internal object PampaPlacesLoader {

  suspend fun loadFresh(
    readAccess: suspend () -> PlacesAccess,
    readPlaces: suspend () -> PlacesResult,
    requestIntent: () -> Intent?,
    requestWriteIntent: () -> Intent? = requestIntent,
  ): SharedPlacesSnapshot {
    val access = try {
      readAccess()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      PlacesAccess.NO_STORE
    }
    val mapped = if (access == PlacesAccess.READ || access == PlacesAccess.READ_WRITE) {
      val result = try {
        readPlaces()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        PlacesResult.NoStore
      }
      when (result) {
        is PlacesResult.Ok -> PampaPlacesMapper.mapAll(result.places)
        else -> emptyList()
      }
    } else {
      emptyList()
    }
    val canRequest = access == PlacesAccess.NOT_ASKED && requestIntent() != null
    val canRequestWrite = access == PlacesAccess.READ && requestWriteIntent() != null
    return SharedPlacesSnapshot(
      access = access,
      places = mapped,
      hasRequestIntent = canRequest,
      canRequestWrite = canRequestWrite,
    )
  }

  /**
   * Salva [place] nei Luoghi comuni Pampa solo se il permesso live e' ancora `READ_WRITE` e nessun
   * luogo gia' presente si trova entro [PAMPA_PLACE_DEDUP_KM]; se il permesso e' `READ`, segnala
   * di richiedere la scrittura.
   */
  suspend fun putPlaceIfWriteGranted(
    place: Place,
    readAccess: suspend () -> PlacesAccess,
    putPlace: suspend (PampaSharedPlace) -> PlacesResult,
    readPlaces: (suspend () -> PlacesResult)? = null,
    isContextValid: () -> Boolean = { true },
    kind: String = PampaSharedPlace.OTHER,
  ): PutPlaceOutcome {
    val mapped = PampaPlacesMapper.toPampaSharedPlace(place, kind) ?: return PutPlaceOutcome.InvalidPlace
    if (!isContextValid()) return PutPlaceOutcome.Unavailable
    val access = try {
      readAccess()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return PutPlaceOutcome.Unavailable
    }
    if (!isContextValid()) return PutPlaceOutcome.Unavailable
    return when (access) {
      PlacesAccess.READ_WRITE -> {
        if (readPlaces != null) {
          val existingResult = try {
            readPlaces()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            return PutPlaceOutcome.Unavailable
          }
          val existing = (existingResult as? PlacesResult.Ok)?.places ?: return PutPlaceOutcome.Unavailable
          val duplicate = existing.any {
            it.id == mapped.id || (
              PampaPlacesMapper.isValidCoordinate(it.latitude, it.longitude) &&
                haversineKm(it.latitude, it.longitude, mapped.latitude, mapped.longitude) <= PAMPA_PLACE_DEDUP_KM
              )
          }
          if (duplicate) return PutPlaceOutcome.AlreadyPresent
        }
        if (!isContextValid()) return PutPlaceOutcome.Unavailable
        val result = try {
          putPlace(mapped)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          PlacesResult.NoStore
        }
        when (result) {
          is PlacesResult.Ok -> PutPlaceOutcome.Saved
          PlacesResult.NotAllowed -> if (isContextValid()) PutPlaceOutcome.NeedsWriteConsent else PutPlaceOutcome.Unavailable
          PlacesResult.NoStore -> PutPlaceOutcome.Unavailable
        }
      }
      PlacesAccess.READ, PlacesAccess.NOT_ASKED -> if (isContextValid()) PutPlaceOutcome.NeedsWriteConsent else PutPlaceOutcome.Unavailable
      else -> PutPlaceOutcome.Unavailable
    }
  }

  /**
   * Ricontrolla `NOT_ASKED` al momento del tocco: se il permesso e' stato negato o concesso
   * esternamente nello Store mentre il pannello era aperto, non lancia una richiesta stantia.
   */
  suspend fun resolveRequestIntentIfStillNotAsked(
    readAccess: suspend () -> PlacesAccess,
    requestIntent: () -> Intent?,
  ): Intent? {
    val access = try {
      readAccess()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    }
    if (access != PlacesAccess.NOT_ASKED) return null
    return requestIntent()
  }

  /**
   * Ricontrolla permesso (e, se fornito, presenza nella lista fresca) prima di salvare un luogo
   * condiviso toccato dall'utente: se il consenso e' stato revocato o il luogo rimosso dallo Store
   * mentre il pannello era aperto, impedisce il salvataggio.
   */
  suspend fun resolvePlaceIfAccessGranted(
    shared: HomeSharedPlace,
    readAccess: suspend () -> PlacesAccess,
    readPlaces: (suspend () -> PlacesResult)? = null,
  ): Place? {
    val access = try {
      readAccess()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    }
    if (access != PlacesAccess.READ && access != PlacesAccess.READ_WRITE) return null
    if (readPlaces != null) {
      val current = try {
        readPlaces()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        return null
      }
      val freshList = (current as? PlacesResult.Ok)?.places ?: return null
      return PampaPlacesMapper.mapAll(freshList).firstOrNull { it.place.id == shared.place.id }?.place
    }
    return shared.place
  }
}

/**
 * Canale unico di processo per gli avvisi `CHANGED` dello Store relativi a luoghi/stato/wipe:
 * registrato una sola volta su `PampaAccountClient` (zero leak su ricomposizioni e zero scritture
 * Compose da thread background, F7.21).
 */
private object PampaPlacesSignals {
  private val registered = AtomicBoolean(false)
  private val _events = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
  val events: SharedFlow<Unit> = _events

  fun ensureRegistered(context: android.content.Context) {
    if (!registered.compareAndSet(false, true)) return
    PampaAccount.client(context.applicationContext).addChangeListener { what ->
      if (what.isEmpty() || what.any {
          it == AccountProtocol.What.PLACES ||
            it == AccountProtocol.What.STATE ||
            it == AccountProtocol.What.WIPED
        }
      ) {
        _events.tryEmit(Unit)
      }
    }
  }
}

/**
 * Collega `LocationPane` ai Luoghi comuni di Pampa Store (`Places.ASK`, F10.8):
 * - `NOT_ASKED`: espone una riga discreta che ricontrolla `NOT_ASKED` al tocco e apre
 *   `placesRequestIntent` con `StartActivityForResult`.
 * - `READ` / `READ_WRITE`: rilegge permesso e lista fresca ad ogni avviso `CHANGED`, al ritorno in
 *   primo piano (`ON_RESUME`) e ad ogni apertura del pannello.
 * - `DENIED` / `NEVER` / `NO_STORE`: non mostra nulla, zero insistenza.
 */
@Composable
internal fun rememberHomeSharedPlaces(
  wipeGuard: DataWipeGuard? = null,
  remoteWipeEpoch: StateFlow<Long>? = null,
): HomeSharedPlacesSlot {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val client = remember(context) {
    PampaPlacesSignals.ensureRegistered(context)
    PampaAccount.client(context)
  }
  val livePlaces by remember(context) { PampaAccount.places(context) }
    .collectAsState(initial = PlacesResult.NoStore)
  val accountStateFlow = remember(context) { PampaAccount.state(context) }
  val accountState by accountStateFlow.collectAsState()
  val currentAccountKey = (accountState as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
  val wipeEpoch = remoteWipeEpoch?.collectAsState()?.value ?: 0L
  var reloadNonce by remember { mutableIntStateOf(0) }

  LaunchedEffect(Unit) {
    PampaPlacesSignals.events.collect { reloadNonce++ }
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        reloadNonce++
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    scope.launch {
      try {
        // NonCancellable: se il refresh dello Store innesca `onWiped` (uscita da remoto), la
        // navigazione fuori schermata non deve mai annullare la pulizia a meta'.
        withContext(NonCancellable) {
          PampaAccount.refresh(context)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Rileggiamo comunque sotto; senza Store resta NO_STORE.
      }
      reloadNonce++
    }
  }

  val snapshot by produceState(
    initialValue = SharedPlacesSnapshot(),
    context,
    livePlaces,
    accountState,
    wipeEpoch,
    reloadNonce,
  ) {
    // Nasconde subito eventuali luoghi stantii mentre si ri-verifica il consenso nello Store.
    value = SharedPlacesSnapshot()
    val loadedGen = wipeGuard?.snapshotGeneration()
    val loaded = PampaPlacesLoader.loadFresh(
      readAccess = { PampaAccount.placesAccess(context) },
      readPlaces = { client.places() },
      requestIntent = { PampaAccount.placesRequestIntent(context, write = false) },
      requestWriteIntent = { PampaAccount.placesRequestIntent(context, write = true) },
    )
    value = if (wipeGuard == null || loadedGen == null || wipeGuard.generation() == loadedGen) {
      loaded.copy(
        places = loaded.places.map { it.copy(loadedWipeGeneration = loadedGen) },
        loadedWipeGeneration = loadedGen,
        accountKey = currentAccountKey,
        wipeEpoch = wipeEpoch,
      )
    } else {
      SharedPlacesSnapshot(accountKey = currentAccountKey, wipeEpoch = wipeEpoch)
    }
  }
  val visibleSnapshot = if (snapshot.accountKey == currentAccountKey && snapshot.wipeEpoch == wipeEpoch) {
    snapshot
  } else {
    SharedPlacesSnapshot(accountKey = currentAccountKey, wipeEpoch = wipeEpoch)
  }

  return HomeSharedPlacesSlot(
    canRequestAccess = visibleSnapshot.hasRequestIntent,
    canWrite = visibleSnapshot.canWrite,
    canRequestWriteAccess = visibleSnapshot.canRequestWrite,
    places = visibleSnapshot.places,
    onRequestAccess = if (visibleSnapshot.hasRequestIntent) {
      {
        scope.launch {
          val intent = PampaPlacesLoader.resolveRequestIntentIfStillNotAsked(
            readAccess = { PampaAccount.placesAccess(context) },
            requestIntent = { PampaAccount.placesRequestIntent(context, write = false) },
          )
          if (intent != null) {
            runCatching { launcher.launch(intent) }
          } else {
            reloadNonce++
          }
        }
      }
    } else {
      null
    },
    onPaneOpened = { reloadNonce++ },
    onSelectPlace = { shared, onAllowed ->
      // Legge la generazione immutabile legata a QUESTA riga renderizzata (`shared.loadedWipeGeneration`),
      // mai dallo stato Compose mutabile `snapshot` che potrebbe gia' avere una lista post-wipe.
      val loadedWipeGen = shared.loadedWipeGeneration
      val expectedAccountKey = currentAccountKey
      scope.launch {
        val liveKeyBefore = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
        if (liveKeyBefore != expectedAccountKey ||
          (wipeGuard != null && (loadedWipeGen == null || wipeGuard.generation() != loadedWipeGen))
        ) {
          reloadNonce++
          return@launch
        }
        val allowed = PampaPlacesLoader.resolvePlaceIfAccessGranted(
          shared = shared,
          readAccess = { PampaAccount.placesAccess(context) },
          readPlaces = { client.places() },
        )
        val liveKeyAfter = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
        if (allowed != null &&
          liveKeyAfter == expectedAccountKey &&
          (wipeGuard == null || wipeGuard.generation() == loadedWipeGen)
        ) {
          onAllowed(allowed, loadedWipeGen)
        } else {
          reloadNonce++
        }
      }
    },
    onShareToPampa = if (visibleSnapshot.canWrite || visibleSnapshot.canRequestWrite) {
      { place ->
        val expectedAccountKey = currentAccountKey
        val expectedGen = visibleSnapshot.loadedWipeGeneration
        fun isStillValid(): Boolean {
          val liveKey = (accountStateFlow.value as? AccountState.SignedIn)?.profile?.id?.takeIf { it.isNotBlank() }
          return liveKey == expectedAccountKey &&
            (wipeGuard == null || (expectedGen != null && wipeGuard.generation() == expectedGen))
        }
        scope.launch {
          if (!isStillValid()) {
            reloadNonce++
            return@launch
          }
          val outcome = PampaPlacesLoader.putPlaceIfWriteGranted(
            place = place,
            readAccess = { PampaAccount.placesAccess(context) },
            readPlaces = { client.places() },
            isContextValid = ::isStillValid,
            putPlace = { pampaPlace ->
              if (!isStillValid()) {
                PlacesResult.NoStore
              } else {
                PampaAccount.putPlace(context, pampaPlace)
              }
            },
          )
          when (outcome) {
            PutPlaceOutcome.Saved, PutPlaceOutcome.AlreadyPresent -> reloadNonce++
            PutPlaceOutcome.NeedsWriteConsent -> {
              if (!isStillValid()) {
                reloadNonce++
                return@launch
              }
              val writeIntent = PampaAccount.placesRequestIntent(context, write = true)
              if (writeIntent != null && isStillValid()) runCatching { launcher.launch(writeIntent) }
              else reloadNonce++
            }
            PutPlaceOutcome.InvalidPlace, PutPlaceOutcome.Unavailable -> reloadNonce++
          }
        }
      }
    } else {
      null
    },
  )
}
