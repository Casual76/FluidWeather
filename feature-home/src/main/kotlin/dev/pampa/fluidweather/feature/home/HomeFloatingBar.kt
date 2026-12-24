package dev.pampa.fluidweather.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.contentDescription
import dev.antigravity.fluidengine.ui.fluid.FluidButtonSizing
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSize
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.LocationOn
import dev.antigravity.fluidengine.ui.fluid.icons.Menu
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Share
import dev.pampa.fluidweather.core.ui.icons.Radar
import dev.pampa.fluidweather.core.ui.icons.RateReview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuButton
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuState
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.strings.R
import kotlin.math.pow
import kotlin.math.sqrt
import androidx.compose.ui.res.stringResource

/**
 * Lo slot di «Chiedi ad Aria» nella Home (D-01 PampAI-first): `feature-home` non dipende da
 * `engine-ai-ui`, quindi `:app` fornisce qui il tasto della Perla (`FluidAskAriaHome`), il
 * modificatore per chiudere al tocco sulla pagina (`Modifier.fluidAskAriaPage`) e il margine in
 * basso occupato dalla superficie aperta (`occupiedHeightPx`).
 */
@Stable
class HomeAssistantSlot(
  /** Vero se la goccia di Aria va mostrata nella barra (flag remoto `ai_assistant`). */
  val visible: Boolean,
  /** Vero mentre Aria e' aperta sopra la Home: i tasti fratelli e la barra compatta si ritirano. */
  val active: Boolean = false,
  /** Applicato alla griglia della Home per rimpicciolire Aria al tocco (mai allo scorrere, F9.16d). */
  val pageModifier: Modifier = Modifier,
  /** Spazio occupato in basso dalla superficie aperta, usato dal contentPadding della griglia. */
  val extraBottomPadding: Dp = 0.dp,
  /** Azione del foglio «Riepilogo rapido» per aprire direttamente «Chiedi ad Aria». */
  val onAskFromSummary: (() -> Unit)? = null,
  /** Il tasto della Perla (`FluidAskAriaHome`) montato nella barra con il backdrop della chrome. */
  val barButton: @Composable (backdrop: GlassBackdropState, modifier: Modifier) -> Unit,
)

/** L'altezza della barra e dei tasti tondi (decisione 2026-09-02: piu' grandi, a tutta larghezza). */
val HomeBarHeight = 54.dp
private val BarIconSize = 22.dp
private val BarGap = 10.dp

private val PillIconSize = 16.dp

/** Il posto che l'icona si prende nel tasto di vetro, con lo spazio prima del nome. */
private val PillIconRoom = 30.dp

/**
 * Fin dove il nome rimpicciolisce per starci: da 16 a 14 sp col testo normale, fino a 16 col testo grande. Coi puntini a una
 * scala piu' alta il tasto dell'engine crede che la scritta vada a capo, allarga i margini e restano sette lettere (FW-32).
 */
private const val PillMinFontScale = 0.875f
private const val PillLargeMinFontScale = 1f

/** La barra non si allarga oltre un telefono grande: su tablet resta centrata. */
private val BarMaxWidth = 560.dp

/**
 * La barra flottante a tutta larghezza: radar a sinistra, pillola della localita' elastica al
 * centro, la goccia di Aria (`FluidAskAriaHome`, solo se attiva) e il menu' a destra. Quando Aria
 * e' aperta, i tasti fratelli sfumano e si disattivano, mentre il posto della Perla resta montato
 * cosi' mantiene le sue coordinate per il volo di rientro (F9.16d).
 */
@Composable
internal fun HomeFloatingBar(
  locationName: String?,
  backdrop: GlassBackdropState,
  menuState: FluidMorphMenuState,
  /** Vero mentre il pannello delle localita' e' in scena: la pillola si nasconde, il pannello e' lei. */
  locationExpanded: Boolean,
  /** I limiti della pillola in coordinate della radice: l'origine da cui il pannello nasce. */
  onLocationBounds: (Rect) -> Unit,
  onOpenRadar: () -> Unit,
  onOpenBenchmark: () -> Unit,
  onOpenSettings: () -> Unit,
  onOpenReport: () -> Unit,
  onLocationTap: () -> Unit,
  /** true = avanti nell'elenco, false = indietro: lo swipe laterale sulla pillola. */
  onLocationSwipe: (forward: Boolean) -> Unit,
  assistant: HomeAssistantSlot?,
  /** Voce «Account Pampa» (`rememberPampaAccountMenuAction`, F8.71) in testa al menu Home. */
  accountMenuAction: (() -> FluidContextAction)? = null,
  /** «Invia previsione» (`FluidShareSheet` + `PampaPeople`): null se disabilitato. */
  onShareForecast: (() -> Unit)? = null,
  /** Vero quando la localita' attiva e' il GPS corrente: mostra il glifo di posizione nella pillola. */
  isGps: Boolean = false,
  modifier: Modifier = Modifier,
) {
  // Le voci del menu' si leggono qui, nel composable: la lambda che le costruisce non lo e'.
  val shareLabel = stringResource(R.string.share_forecast_action)
  val benchmarkLabel = stringResource(R.string.bench_title)
  val reportLabel = stringResource(R.string.report_title)
  val settingsLabel = stringResource(R.string.settings_title)
  val menuLabel = stringResource(R.string.home_menu)
  val menuActions = {
    buildList {
      val hasAccount = accountMenuAction != null
      if (accountMenuAction != null) {
        add(accountMenuAction())
      }
      if (onShareForecast != null) {
        add(
          FluidContextAction(
            label = shareLabel,
            icon = FluidIcons.Share,
            startsSection = hasAccount,
          ) { onShareForecast() },
        )
      }
      add(
        FluidContextAction(
          label = benchmarkLabel,
          icon = FluidIcons.Insights,
          startsSection = hasAccount && onShareForecast == null,
        ) { onOpenBenchmark() },
      )
      add(FluidContextAction(reportLabel, FluidIcons.RateReview) { onOpenReport() })
      add(FluidContextAction(settingsLabel, FluidIcons.Settings) { onOpenSettings() })
    }
  }

  val ariaActive = assistant?.active == true
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val siblingsAlpha by animateFloatAsState(
    targetValue = if (ariaActive) 0f else 1f,
    animationSpec = if (reducedMotion) FluidMotion.reducedFade() else FluidMotion.standard(),
    label = "homeBarSiblingsAlpha",
  )
  val siblingModifier = Modifier
    .graphicsLayer { alpha = siblingsAlpha }
    .then(if (ariaActive) Modifier.semantics { hideFromAccessibility() } else Modifier)

  Row(
    // Su un tablet la barra non attraversa lo schermo: resta della misura di un telefono,
    // centrata, con la pillola del posto che non diventa lunga un metro (2026-09-26).
    modifier = modifier.widthIn(max = BarMaxWidth).padding(horizontal = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(BarGap),
  ) {
    BarIconButton(
      icon = FluidIcons.Radar,
      contentDescription = stringResource(R.string.radar_title),
      backdrop = backdrop,
      enabled = !ariaActive,
      onClick = onOpenRadar,
      modifier = Modifier
        .fluidTutorialAnchor("home_radar")
        .then(siblingModifier),
    )

    LocationPill(
      name = locationName ?: stringResource(R.string.place_my_location),
      isGps = isGps,
      backdrop = backdrop,
      expanded = locationExpanded,
      enabled = !ariaActive,
      onBounds = onLocationBounds,
      onTap = onLocationTap,
      onSwipe = onLocationSwipe,
      modifier = Modifier
        .weight(1f)
        .fluidTutorialAnchor("home_pill")
        .then(siblingModifier),
    )

    AnimatedVisibility(
      visible = assistant?.visible == true,
      enter = expandHorizontally(FluidMotion.intSize(FluidMotion.DampingChrome, FluidMotion.ResponseSnappy)) + fadeIn(FluidMotion.fadeIn(160)),
      exit = shrinkHorizontally(FluidMotion.intSize(FluidMotion.DampingChrome, FluidMotion.ResponseSnappy)) + fadeOut(FluidMotion.fadeOut(120)),
    ) {
      assistant?.barButton?.invoke(
        backdrop,
        Modifier.fluidTutorialAnchor("home_ai"),
      )
    }

    // Engine 4.0 R37: `opensOnTap = true` lascia che il tasto stesso si trasformi nel menu liquido
    // sia al tocco singolo sia al tenuto-premuto con trascinamento diretto sulle voci.
    FluidMorphMenuButton(
      state = menuState,
      actions = menuActions,
      enabled = !ariaActive,
      opensOnTap = true,
      onClick = {},
      icon = FluidIcons.Menu,
      backdrop = backdrop,
      modifier = Modifier
        .then(siblingModifier)
        .size(HomeBarHeight)
        .semantics { contentDescription = menuLabel }
        .fluidTutorialAnchor("home_menu"),
    )
  }
}

/**
 * Un tasto tondo di vetro da 54 dp: e' `FluidGlassIconButton(size = ...)` dell'engine, con la sua
 * pressione (cresce sotto il dito col tetto dei tondi: da 54 a 78 dp, dodici per lato), la sua lente
 * e la sua aptica. Prima era una copia della stessa ricetta, perche' l'engine non aveva misure libere.
 */
@Composable
private fun BarIconButton(
  icon: ImageVector,
  contentDescription: String,
  backdrop: GlassBackdropState,
  onClick: () -> Unit,
  enabled: Boolean = true,
  onLongClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
  /** Cosa si sente al click; null per un tasto la cui azione parla gia' da sola. */
  haptic: FluidHapticEvent? = FluidHapticEvent.Tap,
  content: (@Composable () -> Unit)? = null,
) {
  FluidGlassIconButton(
    onClick = onClick,
    size = HomeBarHeight,
    modifier = modifier,
    backdrop = backdrop,
    enabled = enabled,
    onLongClick = onLongClick,
    haptic = haptic,
  ) {
    if (content != null) {
      content()
    } else {
      FluidIcon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = LocalContentColor.current,
        size = BarIconSize,
      )
    }
  }
}

/** Quanto bisogna trascinare la pillola perche' il gesto conti come "cambia posto". */
private const val SWIPE_THRESHOLD_PX = 56f

/**
 * La pillola della localita': un vero [FluidGlassButton] `Large` (54 dp) con inchiostro adattivo
 * 4.0 (`GlassInkContent`, bianco sul vetro scuro e nero sul vetro chiaro in sintonia coi tasti
 * fratelli) e i due gesti del piano: tocco per espandersi e trascinamento laterale per scorrere
 * i posti. Riempie lo spazio fra i tasti tondi (`weight` dal chiamante).
 */
@Composable
private fun LocationPill(
  name: String,
  isGps: Boolean,
  backdrop: GlassBackdropState,
  expanded: Boolean,
  enabled: Boolean = true,
  onBounds: (Rect) -> Unit,
  onTap: () -> Unit,
  onSwipe: (forward: Boolean) -> Unit,
  modifier: Modifier = Modifier,
) {
  val haptics = rememberFluidHaptics()
  // `pointerInput(enabled)` mantiene sempre l'ultima lambda `onSwipe` tramite `rememberUpdatedState`
  // e ignora il trascinamento mentre Aria occupa la barra.
  val currentSwipe = rememberUpdatedState(onSwipe)

  BoxWithConstraints(modifier) {
    val fit = rememberPillFit(name, maxWidth)
    CompositionLocalProvider(LocalDensity provides fit.density) {
      FluidGlassButton(
        text = name,
        onClick = onTap,
        backdrop = backdrop,
        enabled = enabled,
        size = FluidGlassSize.Large,
        sizing = FluidButtonSizing.Flexible,
        // Niente feedback aptico qui: il pannello di vetro che si apre dice Open da solo, e due
        // aperture per un tocco solo si sentono come un difetto.
        haptic = null,
        grip = FluidPressGrip.YieldsToScroll,
        maxLines = 1,
        leading = if (!fit.icon) null else {
          {
            FluidIcon(
              imageVector = if (isGps) FluidIcons.MyLocation else FluidIcons.LocationOn,
              contentDescription = null,
              tint = LocalContentColor.current.copy(alpha = 0.78f),
              size = PillIconSize,
            )
          }
        },
        modifier = Modifier
          .fluidExpandOrigin(open = { expanded }, onMeasured = onBounds)
          .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            var totalDrag = 0f
            detectHorizontalDragGestures(
              onDragStart = { totalDrag = 0f },
              onHorizontalDrag = { change, delta ->
                change.consume()
                totalDrag += delta
              },
              onDragEnd = {
                when {
                  totalDrag < -SWIPE_THRESHOLD_PX -> {
                    haptics.play(FluidHapticEvent.Threshold)
                    currentSwipe.value(true)
                  }
                  totalDrag > SWIPE_THRESHOLD_PX -> {
                    haptics.play(FluidHapticEvent.Threshold)
                    currentSwipe.value(false)
                  }
                }
                totalDrag = 0f
              },
              onDragCancel = { totalDrag = 0f },
            )
          },
      )
    }
  }
}

private class PillFit(val icon: Boolean, val density: Density)

/**
 * Come il nome del posto sta nella pillola. Fra i tre tasti tondi, su un telefono largo 360 dp, ha un centinaio di dp: con
 * l'icona e il testo grande restava «M…». Quando non ci sta tutto cede prima l'icona, che e' un ornamento, poi il testo
 * rimpicciolisce fino a starci; un nome ancora piu' lungo prende i puntini.
 */
@Composable
private fun rememberPillFit(name: String, width: Dp): PillFit {
  val density = LocalDensity.current
  // Lo stile di un tasto di vetro alto quanto la barra.
  val style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
  val measurer = rememberTextMeasurer()
  return remember(name, width, density, style) {
    fun needs(at: Density) = with(at) {
      val text = measurer.measure(name, style, softWrap = false, maxLines = 1, density = at).size
      // Il margine del tasto di vetro: quanto la curva della capsula entra all'altezza della scritta, e cinque dp.
      val radius = HomeBarHeight / 2
      val curve = radius - sqrt((radius.value * radius.value - (text.height.toDp() / 2).value.pow(2)).coerceAtLeast(0f)).dp
      text.width.toDp() + (curve + 5.dp) * 2
    }
    val floor = minOf(density.fontScale, if (density.fontScale > PillLargeMinFontScale) PillLargeMinFontScale else PillMinFontScale)
    when {
      needs(density) + PillIconRoom <= width -> PillFit(icon = true, density)
      needs(density) <= width || density.fontScale <= floor -> PillFit(icon = false, density)
      else -> (generateSequence(density.fontScale - 0.025f) { it - 0.025f }.takeWhile { it > floor } + floor).map { Density(density.density, it) }
        .let { sizes -> PillFit(icon = false, sizes.firstOrNull { needs(it) <= width } ?: sizes.last()) }
    }
  }
}
