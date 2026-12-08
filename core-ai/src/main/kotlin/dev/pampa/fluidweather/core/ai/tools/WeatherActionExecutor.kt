package dev.pampa.fluidweather.core.ai.tools

import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.pampa.fluidweather.core.model.DistanceUnit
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
 */
class WeatherActionExecutor(
  private val sources: AiDataSources,
  private val resolver: PlaceResolver,
  private val clock: () -> Long = System::currentTimeMillis,
  private val onOpen: (OpenTarget) -> Unit = {},
) {

  suspend fun performPreConfirmed(action: AssistantAction): ActionOutcome = try {
    execute(action)
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    ActionOutcome.UNAVAILABLE
  }

  private suspend fun execute(action: AssistantAction): ActionOutcome = when (action) {
    is AssistantAction.Open -> {
      onOpen(action.target)
      ActionOutcome.DONE
    }
    is AssistantAction.SelectPlace -> {
      sources.selectedPlaceStore.select(action.place.id)
      ActionOutcome.DONE
    }
    AssistantAction.StartBurst -> {
      sources.manualBurst.start()
      ActionOutcome.DONE
    }
    is AssistantAction.RecordObservation -> {
      val observedGen = sources.observations.snapshotWipeGeneration()
      val here = try {
        sources.locationProvider.snapshot(timeoutMillis = 5_000, observedWipeGeneration = observedGen)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      val placeName = try {
        resolver.selected()?.name
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      val recorded = sources.observations.recordIfUnchanged(
        condition = action.condition,
        timestampMillis = clock(),
        latitude = here?.latitude,
        longitude = here?.longitude,
        placeName = placeName,
        expectedWipeGeneration = observedGen,
      )
      if (recorded != null) ActionOutcome.DONE else ActionOutcome.UNAVAILABLE
    }
    is AssistantAction.SavePlace -> {
      sources.savedLocations.save(action.place)
      ActionOutcome.DONE
    }
    is AssistantAction.SetUnit -> {
      val store = sources.unitsStore
      when (action.kind) {
        "temperatura" -> store.setTemperature(action.unitName?.let { name -> TemperatureUnit.entries.first { it.name == name } })
        "vento" -> store.setWind(action.unitName?.let { name -> WindUnit.entries.first { it.name == name } })
        "pressione" -> store.setPressure(action.unitName?.let { name -> PressureUnit.entries.first { it.name == name } })
        "pioggia" -> store.setPrecipitation(action.unitName?.let { name -> PrecipitationUnit.entries.first { it.name == name } })
        "distanza" -> store.setDistance(action.unitName?.let { name -> DistanceUnit.entries.first { it.name == name } })
      }
      ActionOutcome.DONE
    }
    is AssistantAction.RemovePlace -> {
      sources.savedLocations.remove(action.placeId)
      ActionOutcome.DONE
    }
    is AssistantAction.DeleteObservation -> {
      sources.observations.delete(action.observationId)
      ActionOutcome.DONE
    }
    AssistantAction.StartCalibration -> {
      sources.calibrationController.start()
      ActionOutcome.DONE
    }
  }
}
