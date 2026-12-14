package dev.pampa.fluidweather.feature.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.LocationOn
import dev.antigravity.fluidengine.ui.fluid.icons.Menu
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Share
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPressState
import dev.pampa.fluidweather.core.ui.icons.Radar
import dev.pampa.fluidweather.core.ui.icons.RateReview
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.glassControlSurface
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuButton
import dev.antigravity.fluidengine.ui.fluidphysics.FluidMorphMenuState
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import kotlinx.coroutines.launch
import dev.pampa.fluidweather.strings.R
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

/** Il nome segue il dito, ma con un elastico: un terzo dello spostamento, e torna al rilascio. */
private const val LABEL_FOLLOW = 0.35f

/**
 * La pillola della localita': una capsula di vetro (lo stesso [glassControlSurface] dei tasti
 * della barra) coi due gesti del piano, tocco per espandersi e trascinamento laterale per
 * scorrere i posti. Il rilevatore del trascinamento sta FUORI dal tocco nella catena dei
 * modificatori, cosi' il tocco parte, ma al superamento della soglia il trascinamento lo
 * consuma e il tasto si arrende. Riempie lo spazio fra i tasti tondi (weight dal chiamante).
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
  val scope = rememberCoroutineScope()
  val drag = remember { Animatable(0f) }
  // La pressione condivisa collega il tocco al rigonfiamento e al bagliore della lente 4.0.
  val press = rememberFluidPressState(FluidPressFeedback.Expand)
  // La direzione dell'ultimo swipe: il nome nuovo entra dal lato da cui il dito e' partito.
  var forward by remember { mutableStateOf(true) }
  // `pointerInput(enabled)` mantiene sempre l'ultima lambda `onSwipe` tramite `rememberUpdatedState`
  // e ignora il trascinamento mentre Aria occupa la barra.
  val currentSwipe = rememberUpdatedState(onSwipe)

  Box(
    modifier = modifier
      .fluidExpandOrigin(open = { expanded }, onMeasured = onBounds)
      .pointerInput(enabled) {
        if (!enabled) return@pointerInput
        detectHorizontalDragGestures(
          // Il gesto riparte da zero: se il rientro elastico del precedente e' ancora in volo, il
          // suo residuo si sommava a questo e la soglia scattava prima, o dalla parte sbagliata.
          onDragStart = { scope.launch { drag.snapTo(0f) } },
          onHorizontalDrag = { change, delta ->
            change.consume()
            scope.launch { drag.snapTo(drag.value + delta) }
          },
          onDragEnd = {
            val total = drag.value
            when {
              total < -SWIPE_THRESHOLD_PX -> {
                forward = true
                haptics.play(FluidHapticEvent.Threshold)
                currentSwipe.value(true)
              }
              total > SWIPE_THRESHOLD_PX -> {
                forward = false
                haptics.play(FluidHapticEvent.Threshold)
                currentSwipe.value(false)
              }
            }
            scope.launch {
              drag.animateTo(
                0f,
                FluidMotion.snappy(),
              )
            }
          },
          onDragCancel = { scope.launch { drag.animateTo(0f) } },
        )
      }
      .glassControlSurface(
        backdrop = backdrop,
        shape = FluidCapsuleShape,
        interactive = enabled,
        pressState = press,
      )
      // Niente feedback aptico qui: il pannello di vetro che si apre dice Open da solo, e due
      // aperture per un tocco solo si sentono come un difetto.
      .fluidPressable(
        onClick = onTap,
        enabled = enabled,
        role = Role.Button,
        haptic = null,
        focusShape = FluidCapsuleShape,
        pressState = press,
        grip = FluidPressGrip.YieldsToScroll,
      )
      .height(HomeBarHeight)
      .padding(horizontal = 16.dp),
    contentAlignment = Alignment.Center,
  ) {
    AnimatedContent(
      targetState = name to isGps,
      transitionSpec = {
        val sign = if (forward) 1 else -1
        val enter = slideInHorizontally(
          animationSpec = FluidMotion.intOffset(
            dampingRatio = FluidMotion.DampingChrome,
            stiffness = FluidMotion.ResponseSnappy,
          ),
        ) { width -> sign * width / 2 } + fadeIn(FluidMotion.fadeIn(140))
        val exit = slideOutHorizontally(
          animationSpec = FluidMotion.intOffset(
            dampingRatio = FluidMotion.DampingChrome,
            stiffness = FluidMotion.ResponseSnappy,
          ),
        ) { width -> -sign * width / 2 } + fadeOut(FluidMotion.fadeOut(120))
        enter.togetherWith(exit)
      },
      label = "localita",
    ) { (label, gps) ->
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.graphicsLayer { translationX = drag.value * LABEL_FOLLOW },
      ) {
        FluidIcon(
          imageVector = if (gps) FluidIcons.MyLocation else FluidIcons.LocationOn,
          contentDescription = null,
          tint = LocalContentColor.current.copy(alpha = 0.78f),
          size = 16.dp,
        )
        Text(
          text = label,
          style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
          color = LocalContentColor.current,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
  }
}
