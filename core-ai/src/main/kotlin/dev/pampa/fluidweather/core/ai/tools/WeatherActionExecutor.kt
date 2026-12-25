package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.WindUnit
import kotlinx.coroutines.CancellationException

/**
 * Esecutore pre-confermato delle azioni dell'app chiamate da Aria tramite `WeatherToolHostProvider`.
 *
 * Non dipende dallo stack BYOK rimosso (D-01): la conferma viene chiesta lato PampAI/Aria prima
 * della chiamata `run(..., confirmed = true)` sul ponte.
 *
 * Ogni mutazione acquisisce [wipeGuard] AL PIU' UNA VOLTA (direttamente nei repository gia'
 * protetti da `DataWipeGuard` oppure qui per gli store DataStore/selezione privi di guard),
 * evitando qualsiasi deadlock su mutex non rientrante e verificando [validateInsideGuard] al
 * confine atomico di mutazione.
 */
class WeatherActionExecutor(
  private val sources: AiDataSources,
  private val clock: () -> Long = System::currentTimeMillis,
  private val onOpen: (OpenTarget) -> Unit = {},
  private val wipeGuard: DataWipeGuard? = null,
) {

  suspend fun performPreConfirmed(
    action: AssistantAction,
    expectedWipeGeneration: Long? = null,
    validateInsideGuard: () -> Boolean = { true },
  ): ActionOutcome = try {
    execute(action, expectedWipeGeneration, validateInsideGuard)
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    ActionOutcome.UNAVAILABLE
  }

  private suspend fun runUnderSingleWipeGuard(
    expectedWipeGeneration: Long?,
    validateInsideGuard: () -> Boolean,
    mutate: suspend () -> Boolean,
  ): ActionOutcome {
    val guard = wipeGuard
    if (guard == null) {
      if (!validateInsideGuard()) return ActionOutcome.UNAVAILABLE
      return if (mutate()) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
    }
    val ok = if (expectedWipeGeneration != null) {
      guard.writeIfUnchanged(expectedWipeGeneration) {
        if (!validateInsideGuard()) return@writeIfUnchanged false
        mutate()
      } == true
    } else {
      guard.withWipeState {
        if (!validateInsideGuard()) return@withWipeState false
        mutate()
      }
    }
    return if (ok) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
  }

  private suspend fun execute(
    action: AssistantAction,
    expectedWipeGeneration: Long?,
    validateInsideGuard: () -> Boolean,
  ): ActionOutcome {
    return when (action) {
      is AssistantAction.Open -> {
        if (!validateInsideGuard()) return ActionOutcome.UNAVAILABLE
        onOpen(action.target)
        ActionOutcome.DONE
      }
      is AssistantAction.SelectPlace -> runUnderSingleWipeGuard(expectedWipeGeneration, validateInsideGuard) {
        sources.selectedPlaceStore.select(action.place.id)
        true
      }
      AssistantAction.StartBurst -> runUnderSingleWipeGuard(expectedWipeGeneration, validateInsideGuard) {
        sources.manualBurst.start(
          expectedWipeGeneration = expectedWipeGeneration,
          validateBeforeStart = validateInsideGuard,
        )
      }
      is AssistantAction.RecordObservation -> {
        // Prepara GPS e nome luogo FUORI da `wipeGuard` (nessun deadlock ne' hold su I/O sensore);
        // l'unica acquisizione del mutex avviene dentro `observations.recordIfUnchanged(...)`.
        val observedGen = expectedWipeGeneration ?: sources.observations.snapshotWipeGeneration()
        if (!validateInsideGuard()) return ActionOutcome.UNAVAILABLE
        val here = try {
          sources.locationProvider.snapshot(timeoutMillis = 5_000, observedWipeGeneration = observedGen)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
        // L'osservazione vale come verita' del posto in cui si guarda: senza sapere dov'e' non si registra, e una
        // posizione di ore fa e' un altro posto.
        if (here == null || !here.isFreshAt(clock()) || !validateInsideGuard()) return ActionOutcome.UNAVAILABLE
        // Il nome e' di quelle coordinate, non della localita' aperta in Home.
        val placeName = try {
          sources.placeContext.resolve(here.latitude, here.longitude)?.locality
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
        if (!validateInsideGuard()) return ActionOutcome.UNAVAILABLE
        val recorded = sources.observations.recordIfUnchanged(
          condition = action.condition,
          timestampMillis = clock(),
          latitude = here.latitude,
          longitude = here.longitude,
          placeName = placeName,
          expectedWipeGeneration = observedGen,
          validateInsideGuard = validateInsideGuard,
        )
        if (recorded != null) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
      }
      is AssistantAction.SavePlace -> {
        val saved = sources.savedLocations.save(
          place = action.place,
          expectedWipeGeneration = expectedWipeGeneration,
          validateInsideGuard = validateInsideGuard,
        )
        if (saved) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
      }
      is AssistantAction.SetUnit -> runUnderSingleWipeGuard(expectedWipeGeneration, validateInsideGuard) {
        val store = sources.unitsStore
        when (action.kind) {
          "temperatura" -> store.setTemperature(action.unitName?.let { name -> TemperatureUnit.entries.first { it.name == name } })
          "vento" -> store.setWind(action.unitName?.let { name -> WindUnit.entries.first { it.name == name } })
          "pressione" -> store.setPressure(action.unitName?.let { name -> PressureUnit.entries.first { it.name == name } })
          "pioggia" -> store.setPrecipitation(action.unitName?.let { name -> PrecipitationUnit.entries.first { it.name == name } })
          "distanza" -> store.setDistance(action.unitName?.let { name -> DistanceUnit.entries.first { it.name == name } })
        }
        true
      }
      is AssistantAction.RemovePlace -> {
        val removed = sources.savedLocations.removeIfValid(
          placeId = action.placeId,
          expectedWipeGeneration = expectedWipeGeneration,
          validateInsideGuard = validateInsideGuard,
        )
        // Se era quella scelta si torna su «La mia posizione», come togliendola dall'elenco dei posti.
        if (removed && sources.selectedPlaceStore.current() == action.placeId) sources.selectedPlaceStore.select(Place.GPS_ID)
        if (removed) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
      }
      is AssistantAction.DeleteObservation -> {
        val deleted = sources.observations.deleteIfValid(
          id = action.observationId,
          expectedWipeGeneration = expectedWipeGeneration,
          validateInsideGuard = validateInsideGuard,
        )
        if (deleted) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
      }
      AssistantAction.StartCalibration -> runUnderSingleWipeGuard(expectedWipeGeneration, validateInsideGuard) {
        sources.calibrationController.start(
          expectedWipeGeneration = expectedWipeGeneration,
          validateBeforeStart = validateInsideGuard,
        )
      }
    }
  }
}
