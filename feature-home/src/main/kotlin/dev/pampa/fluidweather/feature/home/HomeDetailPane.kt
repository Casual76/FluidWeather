package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.GlassRole
import dev.antigravity.fluidengine.ui.fluid.GlassTint
import dev.antigravity.fluidengine.ui.fluid.GlassTintMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.glassSurface
import dev.antigravity.fluidengine.ui.theme.AccentPreset
import dev.antigravity.fluidengine.ui.theme.fluidColorScheme
import dev.pampa.fluidweather.core.ui.BlackSheetColor
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.feature.home.pages.LabPageBody
import dev.pampa.fluidweather.feature.home.pages.hourlyPage
import dev.pampa.fluidweather.feature.home.pages.rememberHourlyModel
import dev.pampa.fluidweather.strings.R

/**
 * Ondata 2c-3 · Il vetro del pannello di destra: la stessa stanza buia dei fogli di dettaglio ([BlackSheetColor]) come
 * pellicola fissa sopra il cielo rifratto. Densa abbastanza da tenere il testo bianco sopra 4,5:1 anche su un cielo
 * bianco di nuvole (la prova e' in `HomePanesTest`); sotto API 31, dove il vetro non sfoca, il ripiego e' quasi opaco.
 */
internal val DetailPaneTint: GlassTint = GlassTint(
  overlay = BlackSheetColor.copy(alpha = 0.78f),
  fallback = BlackSheetColor.copy(alpha = 0.94f),
  hairline = Color.White.copy(alpha = 0.10f),
  mode = GlassTintMode.Fixed,
)

private val DetailPaneShape: Shape = ContinuousCornerShape(FluidRadius.Sheet)

/**
 * Ondata 2c-3 · Il pannello di destra della Home sul tablet: la pagina di dettaglio che sul telefono apre il foglio in
 * basso, ferma accanto alla Home di oggi. Un vetro solo (sopra il cielo condiviso, mai un secondo cielo), il titolo della
 * pagina, il contenuto che scorre. Le pagine dentro non fanno vetro su vetro: il canvas per loro e' spento, e i loro
 * componenti prendono il ripiego opaco.
 *
 * L'orario resta pigro (fino a 246 ore) e scrive l'ora sotto il dito con [onSkyHour]: «Il cielo nel tempo» funziona da
 * qui come dal foglio.
 */
@Composable
internal fun HomeDetailPane(
  page: HomeWidget,
  state: HomeUiState,
  deps: HomeDependencies,
  onSkyHour: (Long?) -> Unit,
  modifier: Modifier = Modifier,
  /** Ondata 2c-4a · Una pagina del Laboratorio a destra: copre [page], che resta ricordata sotto. */
  labPage: HomeLabPage? = null,
  labModel: HomeLabModel? = null,
) {
  val title = stringResource(labPage?.titleRes ?: page.titleRes)
  val paneLabel = stringResource(R.string.home_pane_detail_a11y, title)
  val canvas = LocalFluidCanvasBackdrop.current
  val surface = if (canvas != null) {
    Modifier.glassSurface(
      state = canvas,
      tint = DetailPaneTint,
      shape = DetailPaneShape,
      role = GlassRole.Content,
      // Il pannello di destra porta un velo nero al 78%: campionare una sola volta risparmia
      // fino a nove replay GPU per fotogramma senza perdita visiva percepibile.
      sampleOnce = true,
    )
  } else {
    Modifier.background(DetailPaneTint.fallback, DetailPaneShape)
  }
  val accent = MaterialTheme.colorScheme.primary
  val palette = remember(accent) {
    fluidColorScheme(
      settings = EngineSettings(),
      isDark = true,
      brand = AccentPreset("pane", "pane", light = accent, dark = accent),
    ).copy(background = BlackSheetColor, surface = BlackSheetColor)
  }
  Box(
    modifier
      .fillMaxSize()
      .statusBarsPadding()
      .navigationBarsPadding()
      .padding(start = 4.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
  ) {
    Column(
      Modifier
        .fillMaxSize()
        .clip(DetailPaneShape)
        .then(surface)
        .semantics { paneTitle = paneLabel }
        .testTag("home_detail_pane"),
    ) {
      MaterialTheme(colorScheme = palette) {
        CompositionLocalProvider(
          LocalContentColor provides Color.White,
          LocalFluidSurfaceSide provides true,
          // Niente vetro su vetro: dentro il pannello i componenti usano il loro ripiego opaco.
          LocalFluidCanvasBackdrop provides null,
          LocalGlassBackdrop provides null,
        ) {
          Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
              .fillMaxWidth()
              .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
              .semantics { heading() },
          )
          Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            // Una pagina nuova riparte dall'alto: lo stato dello scorrimento e' della pagina, non del pannello.
            key(page, labPage) {
              val readable = Modifier.widthIn(max = FluidScreenDefaults.ContentMaxWidth).fillMaxSize().padding(horizontal = 20.dp)
              if (labPage != null && labModel != null) {
                Column(readable.verticalScroll(rememberScrollState())) {
                  LabPageBody(labPage, labModel)
                  Spacer(Modifier.height(28.dp))
                }
              } else if (page == HomeWidget.HOURLY) {
                val model = rememberHourlyModel(state)
                LazyColumn(readable, state = rememberLazyListState()) {
                  item(key = "hourly-clock-zone") { DetailClockNote(state) }
                  hourlyPage(model, onSkyHour, state.providerMessageRes)
                  item(key = "home-detail-pane-tail") { Spacer(Modifier.height(28.dp)) }
                }
              } else {
                Column(readable.verticalScroll(rememberScrollState())) {
                  WidgetPageBody(page, state, deps)
                  Spacer(Modifier.height(28.dp))
                }
              }
            }
          }
        }
      }
    }
  }
}
