package dev.pampa.fluidweather.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.antigravity.fluidengine.ui.theme.fluidColorScheme
import dev.pampa.fluidweather.strings.R

/** Il nero delle pagine di dettaglio a tutta altezza: una stanza buia sopra il cielo. */
val BlackSheetColor: Color = Color(0xFF0B0B0E)

/** Quanto il contenuto di un foglio dettaglio sta lontano dai suoi lati. */
val BlackSheetMargin: Dp = 20.dp

/** I detent di serie dei fogli dettaglio 4.0 (D-04): vetro liquido a meta', opaco scuro in cima. */
val DetailSheetDetents: Set<FluidSheetDetent> = setOf(FluidSheetDetent.Medium, FluidSheetDetent.Large)

/**
 * Foglio di dettaglio **pigro** (Fluid Engine 4.0 [FluidGlassSheet] a detent): parte a mezza
 * altezza in vetro liquido che rifrange il cielo animato e diventa scuro opaco trascinando fino
 * in cima. Usato dalle pagine lunghe come Orario (fino a 246 ore).
 */
@Composable
fun BlackSheetLazy(
  title: String,
  onDismiss: () -> Unit,
  visible: Boolean = true,
  detents: Set<FluidSheetDetent> = DetailSheetDetents,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
  contentMaxWidth: Dp = FluidScreenDefaults.ContentMaxWidth,
  content: LazyListScope.() -> Unit,
) {
  BlackSheetChrome(
    title = title,
    visible = visible,
    detents = detents,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
    contentMaxWidth = contentMaxWidth,
  ) { dismiss, header ->
    Column(Modifier.fillMaxSize()) {
      header(dismiss)
      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = BlackSheetMargin),
      ) {
        content()
        item(key = "black-sheet-tail") { Spacer(Modifier.height(28.dp)) }
      }
    }
  }
}

/**
 * Foglio di dettaglio Fluid Engine 4.0 ([FluidGlassSheet] a detent): sostituisce il vecchio
 * `ModalBottomSheet` M3 (D-04). A [FluidSheetDetent.Medium] e' vetro liquido fumé staccato dai
 * bordi sopra il cielo della Home; salendo a [FluidSheetDetent.Large] sfuma in continuo verso la
 * pagina scura opaca del tema. Ospita le pagine dei widget, Benchmark e Segnalazione.
 */
@Composable
fun BlackSheet(
  title: String,
  onDismiss: () -> Unit,
  visible: Boolean = true,
  detents: Set<FluidSheetDetent> = DetailSheetDetents,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
  contentMaxWidth: Dp = FluidScreenDefaults.ContentMaxWidth,
  content: @Composable ColumnScope.() -> Unit,
) {
  BlackSheetChrome(
    title = title,
    visible = visible,
    detents = detents,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
    contentMaxWidth = contentMaxWidth,
  ) { dismiss, header ->
    Column(Modifier.fillMaxSize()) {
      header(dismiss)
      Column(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth()
          .padding(horizontal = BlackSheetMargin)
          .verticalScroll(rememberScrollState()),
      ) {
        content()
        Spacer(Modifier.height(28.dp))
      }
    }
  }
}

/** Il titolo di sezione dentro un foglio dettaglio. */
@Composable
fun BlackSheetSectionTitle(text: String, heading: Boolean = true) {
  Text(
    text = text.uppercase(),
    style = MaterialTheme.typography.labelMedium,
    color = Color.White.copy(alpha = 0.55f),
    modifier = Modifier
      .padding(top = 14.dp, bottom = 6.dp)
      // Un titolo di sezione: TalkBack lo annuncia come intestazione e ci salta sopra. Non dentro un blocco letto tutto
      // insieme, che diventerebbe per intero un'intestazione.
      .semantics { if (heading) heading() },
  )
}

/** Una nota di testo dentro un foglio dettaglio. */
@Composable
fun BlackSheetNote(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = Color.White.copy(alpha = 0.7f),
  )
}

/**
 * Il guscio condiviso su [FluidGlassSheet]: gestisce detent, aptica di apertura (silenzioso alla
 * chiusura), testata col titolo e chiusura (`FluidIcons.Close`), palette scura coerente anche se
 * chiamato da un contesto in tema chiaro, e un host locale di ripiego per chiamate isolate (es. test).
 */
@Composable
private fun BlackSheetChrome(
  title: String,
  visible: Boolean,
  detents: Set<FluidSheetDetent>,
  onDetentChange: (FluidSheetDetent) -> Unit,
  onDismiss: () -> Unit,
  contentMaxWidth: Dp = FluidScreenDefaults.ContentMaxWidth,
  body: @Composable ColumnScope.(dismiss: () -> Unit, header: @Composable (() -> Unit) -> Unit) -> Unit,
) {
  val haptics = rememberFluidHaptics()
  LaunchedEffect(visible) {
    if (visible) haptics.play(FluidHapticEvent.Open)
  }
  val dismiss = onDismiss
  val header: @Composable (() -> Unit) -> Unit = { close ->
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = BlackSheetMargin, end = 16.dp, top = 4.dp, bottom = 8.dp),
    ) {
      Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      FluidGlassIconButton(onClick = close, haptic = null) {
        FluidIcon(
          imageVector = FluidIcons.Close,
          contentDescription = stringResource(R.string.common_close),
          tint = Color.White,
        )
      }
    }
  }

  val accent = MaterialTheme.colorScheme.primary
  val palette = remember(accent) {
    fluidColorScheme(
      settings = EngineSettings(),
      isDark = true,
      brand = AccentPreset("sheet", "sheet", light = accent, dark = accent),
    ).copy(background = BlackSheetColor, surface = BlackSheetColor)
  }

  val sheetContent: @Composable () -> Unit = {
    // Manteniamo la palette scura (sfondo BlackSheetColor a Large, inchiostro bianco a Medium e
    // Large) indipendentemente dal tema del chiamante. `FluidGlassSheet` fornisce gia' il proprio
    // `sheetGlass` in `LocalFluidCanvasBackdrop` (vetro impilato, nessuna auto-cattura).
    // `paneTint = BlackSheetColor` tinge il vetro liquido di scuro fumé (`GlassTintMode.Colored`)
    // cosi' a detent Medium il vetro rifrange il cielo ma non passa mai al lato chiaro sopra nuvole
    // bianche, preservando contrasto >= 4,5:1 per il testo bianco delle pagine di dettaglio.
    FluidGlassSheet(
      visible = visible,
      onDismissRequest = dismiss,
      detents = detents,
      onSelectedDetentChange = onDetentChange,
      dragIndicator = true,
      paneTitle = title,
      paneTint = BlackSheetColor,
    ) {
      val sheetBackdrop = LocalFluidCanvasBackdrop.current ?: rememberGlassBackdrop()
      MaterialTheme(colorScheme = palette) {
        CompositionLocalProvider(
          LocalFluidCanvasBackdrop provides sheetBackdrop,
          LocalGlassBackdrop provides sheetBackdrop,
          LocalFluidSurfaceSide provides true,
          LocalContentColor provides Color.White,
        ) {
          Box(
            modifier = Modifier
              .weight(1f)
              .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
          ) {
            Column(
              modifier = Modifier
                .widthIn(max = contentMaxWidth)
                .fillMaxSize(),
            ) {
              body(dismiss, header)
            }
          }
        }
      }
    }
  }

  // Nella Home il `FluidGlassModalHost` e' gia' montato sopra `chromeBackdrop` (cielo + griglia).
  // Solo per chiamate standalone (es. test Compose isolati) montiamo un host locale di ripiego
  // gia' sul lato scuro, cosi' anche il velo e la maniglia restano coerenti con `BlackSheetColor`.
  if (LocalFluidGlassModalHostState.current != null) {
    sheetContent()
  } else {
    val fallbackHost = rememberFluidGlassModalHostState()
    MaterialTheme(colorScheme = palette) {
      CompositionLocalProvider(
        LocalFluidSurfaceSide provides true,
        LocalFluidGlassModalHostState provides fallbackHost,
      ) {
        Box(Modifier.fillMaxSize()) {
          sheetContent()
          // Senza un backdrop registrato dalla pagina, `backdrop = null` usa il pannello opaco
          // scuro dell'engine invece di campionare un buffer vuoto.
          FluidGlassModalHost(state = fallbackHost, backdrop = null)
        }
      }
    }
  }
}
