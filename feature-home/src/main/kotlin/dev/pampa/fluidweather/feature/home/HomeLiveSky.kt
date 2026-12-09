package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.ui.LiveSkyTimeline
import dev.pampa.fluidweather.core.ui.SceneBudget
import dev.pampa.fluidweather.core.ui.SkyState
import dev.pampa.fluidweather.core.ui.WeatherScene
import dev.pampa.fluidweather.feature.home.pages.celestialZone

/**
 * Ondata 2c-2 · Il cielo della Home, col cielo vivo e «Il cielo nel tempo».
 *
 * Sta in un composable suo perche' l'ora sotto il dito ([skyHour]) cambia a ogni passo dello scrub: letta qui, ricompone
 * solo il cielo e non tutta la Home (la griglia, la testata, i fogli). Per la stessa ragione qui si legge anche se la
 * griglia e' scorsa. Chi scrive l'ora (il grafico orario) non la legge mai.
 *
 * Il vento di adesso viene dall'ora fusa piu' vicina; il cielo dell'ora scelta da [LiveSkyTimeline.at]; il giorno
 * dell'astro (quale alba, quale tramonto) nel fuso della localita', come le pagine Sole e Luna.
 */
@Composable
internal fun HomeSkyScene(
  state: HomeUiState,
  deps: HomeDependencies,
  place: Place,
  sceneBudget: SceneBudget,
  /** Un foglio opaco o una pagina sopra la Home: il cielo non si vede. */
  covered: Boolean,
  gridState: LazyGridState,
  /** L'ora sotto il dito sul grafico orario, null = adesso. */
  skyHour: State<Long?>,
  modifier: Modifier = Modifier,
) {
  val running = !covered && gridState.firstVisibleItemIndex == 0
  val zone = celestialZone(state)
  // La chiave all'ora: fra due giri dei provider l'ora piu' vicina cambia una volta l'ora, non a ogni composizione.
  val windHour = System.currentTimeMillis() / 3_600_000L
  val wind = remember(state.fusedHours, windHour) {
    LiveSkyTimeline.windNow(state.fusedHours, System.currentTimeMillis())
  }
  val hour = skyHour.value
  val preview = remember(hour, state.fusedHours, state.latitude, state.longitude, zone) {
    hour?.let { LiveSkyTimeline.at(it, state.fusedHours, state.latitude, state.longitude, zone) }
  }
  WeatherScene(
    state = SkyState(
      state.phase, state.weatherBrief?.current?.kind ?: state.kind, state.cloudCover, state.latitude, state.longitude,
      precipitation = state.weatherBrief?.precipitation?.state, assessmentKnown = true,
      atmosphere = homeSkyAtmosphere(state, deps, place, active = running),
    ),
    quality = sceneBudget.quality,
    running = running,
    frameIntervalMillis = sceneBudget.frameIntervalMillis,
    // Il cielo vivo in AGSL dove c'e' (Android 13+), il Canvas di sempre altrove. Col foglio opaco sopra niente
    // anteprima: il cielo non si vede, e ritingerlo sarebbe lavoro per nessuno.
    liveSky = true,
    wind = wind,
    preview = preview.takeIf { !covered },
    zone = zone,
    modifier = modifier,
  )
}
