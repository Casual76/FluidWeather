package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import dev.pampa.fluidweather.core.ui.HeaderCollapse
import dev.pampa.fluidweather.core.ui.SkyText

/**
 * Quanto e' alta la testata grande, misurata dal layout: e' il viaggio del collasso. Finche'
 * non e' misurata vale il default di [HeaderCollapse]; poi la testata la aggiorna a ogni
 * cambio di taglia (font scale, lingua, riga di allerta).
 */
@Stable
internal class HeaderCollapseState {

  var travelPx by mutableFloatStateOf(HeaderCollapse.DEFAULT_TRAVEL_PX)

  /** Quanto sono alte, dalla cima, la testata con l'allerta e le etichette che le stanno sotto. */
  var labelsPx by mutableFloatStateOf(HeaderCollapse.DEFAULT_TRAVEL_PX)

  /** Dove stanno le scritte bianche della testata sul cielo. */
  val text = SkyText(bottomPx = 0f)

  /** Quanto e' scorsa la pagina rispetto alla testata: infinito se la testata e' gia' passata. */
  fun scrolledPx(gridState: LazyGridState): Float =
    if (gridState.firstVisibleItemIndex > 0) {
      Float.POSITIVE_INFINITY
    } else {
      gridState.firstVisibleItemScrollOffset.toFloat()
    }
}
