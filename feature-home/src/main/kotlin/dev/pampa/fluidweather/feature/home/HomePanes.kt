package dev.pampa.fluidweather.feature.home

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidPaneLayout
import dev.antigravity.fluidengine.ui.fluid.FluidPaneSizes
import dev.antigravity.fluidengine.ui.fluid.fluidPaneLayout
import dev.pampa.fluidweather.core.ui.HomeWidget

/**
 * Ondata 2c-3 · Come si dispone la Home in una finestra larga [windowWidth]: un pannello solo (telefono, tablet in
 * verticale, split-screen, una finestra stretta di DeX) o due pannelli fissi (tablet in orizzontale, DeX larga).
 *
 * [layout] e' quello dell'engine ([fluidPaneLayout]): la Home di oggi sta nel posto «di lato» (e' da li' che si sceglie
 * il dettaglio, come la barra laterale sceglie la sezione) e le pagine nel dettaglio. Due pannelli al massimo, e il
 * dettaglio non scende mai sotto [HomePaneLayout.DetailMin]: se non ci sta, si torna al pannello solo.
 */
@Immutable
data class HomePanes(
  val twoPane: Boolean,
  val layout: FluidPaneLayout,
  /** La larghezza della Home di oggi: la finestra intera con un pannello, il posto di lato con due. */
  val homeWidth: Dp,
  /** La larghezza del dettaglio; zero con un pannello solo. */
  val detailWidth: Dp,
)

object HomePaneLayout {

  /** La Home a sinistra non scende sotto due colonne di schede comode... */
  val HomeMin: Dp = 400.dp

  /** ...e non cresce oltre: il resto va alle pagine, che hanno grafici larghi. */
  val HomeMax: Dp = 520.dp

  /** La parte di finestra che spetta alla Home quando sta fra [HomeMin] e [HomeMax]. */
  const val HOME_FRACTION: Float = 0.4f

  /** Sotto questa larghezza una pagina di dettaglio (l'orario, il giornaliero) non e' piu' leggibile accanto. */
  val DetailMin: Dp = 480.dp

  fun of(windowWidth: Dp): HomePanes {
    if (!windowWidth.value.isFinite() || windowWidth <= 0.dp) {
      return HomePanes(false, fluidPaneLayout(0.dp), windowWidth.coerceAtLeast(0.dp), 0.dp)
    }
    val side = (windowWidth * HOME_FRACTION).coerceIn(HomeMin, HomeMax)
    val layout = fluidPaneLayout(
      available = windowWidth,
      // La Home non ha un elenco separato dal dettaglio: con `list` grande quanto la finestra l'engine non tiene un
      // posto fantasma largo zero ([FluidPaneLayout.splits] resta falso).
      sizes = FluidPaneSizes(side = side, list = windowWidth, detailMin = DetailMin),
      hasSide = true,
      showDetail = true,
    )
    val twoPane = layout.showSide && layout.showDetail
    return if (twoPane) {
      HomePanes(true, layout, layout.sideWidth, layout.detailWidth)
    } else {
      HomePanes(false, layout, windowWidth, 0.dp)
    }
  }
}

/**
 * Ondata 2c-3 · Cosa e' aperto nella Home: il foglio in basso ([sheet], col pannello solo) e la pagina del pannello di
 * destra ([pane], coi due pannelli). La pagina di destra c'e' sempre: un pannello vuoto non dice niente.
 */
@Immutable
data class HomeDetailState(
  val sheet: HomeWidget?,
  val pane: HomeWidget,
  /** Ondata 2c-4a · Il foglio di una pagina del Laboratorio (col pannello solo); esclude [sheet]. */
  val labSheet: HomeLabPage? = null,
  /** Ondata 2c-4a · La pagina del Laboratorio a destra (coi due pannelli): copre [pane], che resta ricordata. */
  val labPane: HomeLabPage? = null,
)

object HomeDetailSelection {

  /** La pagina di destra di serie: l'orario, quella che si apre di piu' e quella del «cielo nel tempo». */
  val DefaultPane: HomeWidget = HomeWidget.HOURLY

  /**
   * Un tocco su una scheda (o una richiesta da fuori): col pannello solo apre il foglio, coi due cambia la pagina. Ondata
   * 2c-4a · Una pagina del Laboratorio aperta lascia il posto (un foglio solo alla volta, una pagina sola a destra).
   */
  fun open(state: HomeDetailState, widget: HomeWidget, twoPane: Boolean): HomeDetailState =
    if (twoPane) HomeDetailState(sheet = null, pane = widget) else state.copy(sheet = widget, labSheet = null)

  /** Il foglio si chiude (anche quello del Laboratorio); la pagina di destra resta quella scelta. */
  fun dismiss(state: HomeDetailState): HomeDetailState = state.copy(sheet = null, labSheet = null)

  /**
   * La finestra cambia regime (rotazione, split-screen, DeX ridimensionata). Verso i due pannelli il foglio aperto
   * diventa la pagina di destra (la stessa cosa, nel posto nuovo). Verso il pannello solo nessun foglio si apre da solo:
   * la pagina scelta resta ricordata per quando i pannelli tornano.
   */
  fun adapt(state: HomeDetailState, twoPane: Boolean): HomeDetailState = when {
    !twoPane -> state
    state.sheet != null -> HomeDetailState(sheet = null, pane = state.sheet)
    // Ondata 2c-4a · Lo stesso per il foglio di una pagina del Laboratorio: diventa la pagina di destra.
    state.labSheet != null -> state.copy(labSheet = null, labPane = state.labSheet)
    else -> state
  }

  /**
   * La pagina di destra da un id salvato (`rememberSaveable` in HomeShell, che sopravvive a rotazione, DeX e processo
   * ucciso): un id ignoto, di un widget tolto in una versione nuova, torna alla pagina di serie.
   */
  fun paneOf(id: String?): HomeWidget = HomeWidget.entries.firstOrNull { it.id == id } ?: DefaultPane

  /** Il foglio aperto da un id salvato: un id ignoto non apre niente. */
  fun sheetOf(id: String?): HomeWidget? = HomeWidget.entries.firstOrNull { it.id == id }

  /** Vero se l'orario e' in vista: e' l'unica pagina che scrive l'ora del «cielo nel tempo». */
  fun hourlyVisible(state: HomeDetailState, twoPane: Boolean): Boolean =
    if (twoPane) state.labPane == null && state.pane == HomeWidget.HOURLY else state.sheet == HomeWidget.HOURLY

}
