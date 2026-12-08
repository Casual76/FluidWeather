package dev.pampa.fluidweather.core.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.transform

/**
 * Sospende le emissioni pubbliche di un [Flow] verso UI e widget finche' [provisionalGate] e' `true`
 * (ripristino backup provvisorio, apply/switch sync o conferma account a freddo in corso):
 * usa `flatMapLatest` + `transform` (preserva valori `null` legittimi come `onlyProviderId == null`)
 * con controllo sincrono su ogni emissione cosi' nessuna riga provvisoria puo' mai raggiungere la UI.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> Flow<T>.gatedByProvisional(provisionalGate: StateFlow<Boolean>?): Flow<T> =
  if (provisionalGate == null) {
    this
  } else {
    provisionalGate.flatMapLatest { provisional ->
      if (provisional) {
        emptyFlow()
      } else {
        transform { value ->
          if (!provisionalGate.value) emit(value)
        }
      }
    }
  }
