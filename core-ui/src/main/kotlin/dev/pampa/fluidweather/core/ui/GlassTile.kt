package dev.pampa.fluidweather.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.GlassOptics
import dev.antigravity.fluidengine.ui.fluid.GlassRole
import dev.antigravity.fluidengine.ui.fluid.GlassTint
import dev.antigravity.fluidengine.ui.fluid.GlassTintMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasIsGlass
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.forSystemContrast
import dev.antigravity.fluidengine.ui.fluid.glassSurface
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPressState
import dev.pampa.fluidweather.core.model.GlassLevel

/**
 * La tessera della griglia: vero vetro liquido Fluid Engine 4.0 a piena risoluzione e aggiornamento
 * continuo su `GlassLevel.FULL`, e cattura adattiva a mezza risoluzione su `GlassLevel.REDUCED`
 * (fascia media / risparmio energetico), oppure superficie scura pulita quando il vetro e' spento
 * o dentro un foglio opaco.
 *
 * Sul cielo il testo e' sempre bianco, indipendentemente dal tema chiaro/scuro dell'app:
 * dichiarare `LocalFluidSurfaceSide provides true` prima di `glassSurface` garantisce che il
 * materiale 4.0 renda sempre il vetro sul lato scuro (riflesso luminoso + velo scuro adattivo
 * con protezione sopra le nuvole bianche) invece di una lastra lattea chiara sotto testo bianco.
 */
@Composable
fun GlassTile(
  modifier: Modifier = Modifier,
  onClick: (() -> Unit)? = null,
  /** Cosa fa il tocco, per TalkBack: "tocca due volte per Apri Nowcast". */
  onClickLabel: String? = null,
  /** Ruolo semantico quando la tessera e' interattiva (es. `Role.RadioButton` nell'onboarding). */
  role: Role = Role.Button,
  /** Stato abilitato: quando `false` preserva fusione dei figli, ruolo e stato disabilitato per TalkBack. */
  enabled: Boolean = true,
  /** Tinta semantica opzionale (es. allerte meteo): tinge il vetro 4.0 con `GlassTintMode.Colored`. */
  accent: Color? = null,
  /** Un'altra tinta al posto di quella delle tessere, per un vetro sottile che deve restare scuro sopra le nuvole. */
  tint: GlassTint? = null,
  /** Evidenzia la tessera selezionata (es. pannello attivo sul tablet a due pannelli). */
  highlighted: Boolean = false,
  content: @Composable ColumnScope.() -> Unit,
) {
  val canvas = LocalFluidCanvasBackdrop.current
  val glassLevel = LocalWeatherGlassLevel.current
  val palette = MaterialTheme.colorScheme
  val interactive = onClick != null && enabled
  val usesLayerBlock = weatherTileUsesLayerBlock(glassLevel, interactive)
  // Su FULL (con `layerBlock`) e senza vetro (`canvas == null`) condividiamo lo stato di pressione
  // con la superficie; su REDUCED con vetro lasciamo `pressState = null` a `fluidPressable`, cosi'
  // mantiene il feedback elastico al tocco senza imporre `layerBlock` (e quindi preservando `0.5f`).
  val sharesPressState = interactive && (usesLayerBlock || canvas == null)
  val press = if (sharesPressState) {
    rememberFluidPressState(FluidPressFeedback.yielding(WeatherTilePressedScale))
  } else {
    null
  }

  // Un solo punto di composizione per `LocalFluidSurfaceSide`: cambiare vetro OFF <-> ON
  // (es. risparmio energetico) non resetta lo stato ricordato dentro le tessere.
  CompositionLocalProvider(
    LocalFluidSurfaceSide provides if (canvas != null) true else LocalFluidSurfaceSide.current,
  ) {
    val baseTint = tint ?: remember(accent) {
      if (accent != null) {
        GlassTint(
          // Sotto una scritta bianca: un giallo pieno schiarirebbe il vetro.
          overlay = TextOnSky.atLuminance(accent, minOf(accent.luminance(), ACCENT_LUMINANCE)).copy(alpha = 0.38f),
          fallback = WeatherTileFallbackColor,
          hairline = accent.copy(alpha = 0.45f),
          mode = GlassTintMode.Colored,
        )
      } else {
        WeatherTileTint
      }
    }
    val tileTint = baseTint.forSystemContrast()
    val fullGlass = glassLevel == GlassLevel.FULL
    val tileOptics = if (fullGlass) WeatherTileOptics else WeatherTileReducedOptics
    val tileResampleMillis = if (fullGlass) WeatherTileResampleIntervalMillis else WeatherTileReducedResampleIntervalMillis

    val surface = if (canvas != null) {
      Modifier.glassSurface(
        state = canvas,
        tint = tileTint,
        shape = TileShape,
        role = GlassRole.Content,
        optics = tileOptics,
        pressed = if (press != null) { { press.progress } } else { { 0f } },
        // In Engine 4.0 R37 un `layerBlock` non nullo forza la cattura a piena risoluzione (1f):
        // lo passiamo solo su `GlassLevel.FULL`, cosi' `REDUCED` rispetta `backdropResolution = 0.5f`.
        layerBlock = if (usesLayerBlock && press != null) {
          {
            val s = 1f - (1f - WeatherTilePressedScale) * press.progress
            scaleX = s
            scaleY = s
          }
        } else {
          null
        },
        sampleOnce = false,
        resampleIntervalMillis = tileResampleMillis,
      )
    } else {
      val fallbackPressScale = if (press != null) {
        Modifier.graphicsLayer {
          val s = 1f - (1f - WeatherTilePressedScale) * press.progress
          scaleX = s
          scaleY = s
        }
      } else {
        Modifier
      }
      fallbackPressScale
        .clip(TileShape)
        .background(
          palette.surfaceContainerLow.copy(alpha = 0.92f),
          TileShape,
        )
        .then(
          if (accent != null) {
            Modifier.border(1.dp, accent.copy(alpha = 0.42f), TileShape)
          } else {
            Modifier
          },
        )
    }

    val highlightRim = if (highlighted) {
      Modifier.border(1.25.dp, palette.primary.copy(alpha = 0.65f), TileShape)
    } else {
      Modifier
    }

    val semanticsAndPress = when {
      onClick != null && enabled -> {
        // Un solo nodo per TalkBack: la tessera si legge intera, poi il suo gesto con etichetta dedicata.
        // Muta di proposito (`haptic = null`): il foglio dettaglio che si apre suona il suo `Open`.
        Modifier
          .semantics(mergeDescendants = true) {
            this.role = role
            if (onClickLabel != null) {
              this.onClick(label = onClickLabel) {
                onClick()
                true
              }
            }
          }
          .fluidPressable(
            onClick = onClick,
            enabled = true,
            pressedScale = WeatherTilePressedScale,
            role = role,
            haptic = null,
            focusShape = TileShape,
            pressState = press,
            grip = FluidPressGrip.YieldsToScroll,
          )
      }
      onClick != null && !enabled -> {
        Modifier.semantics(mergeDescendants = true) {
          this.role = role
          disabled()
        }
      }
      !enabled -> {
        Modifier.semantics(mergeDescendants = true) {
          disabled()
        }
      }
      else -> Modifier
    }

    MaterialTheme(
      colorScheme = if (canvas != null) {
        palette.copy(
          onSurface = Color.White,
          // Col cielo chiaro dietro un grigio non arriva a 4,5:1: le scritte secondarie le distingue la taglia.
          onSurfaceVariant = Color.White,
        )
      } else {
        palette
      },
    ) {
      CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
        LocalFluidCanvasIsGlass provides (canvas != null),
        LocalGlassBackdrop provides (canvas ?: LocalGlassBackdrop.current),
      ) {
        Column(
          modifier = modifier
            .fillMaxWidth()
            .then(semanticsAndPress)
            .then(surface)
            .then(highlightRim)
            .padding(16.dp),
          content = content,
        )
      }
    }
  }
}

/**
 * In Engine 4.0 R37 un `layerBlock` non nullo su `glassSurface` impone `backdropScale = 1f`
 * ignorando `optics.backdropResolution`: va abilitato solo su `GlassLevel.FULL`.
 */
internal fun weatherTileUsesLayerBlock(glassLevel: GlassLevel, interactive: Boolean): Boolean =
  glassLevel == GlassLevel.FULL && interactive

private const val WeatherTilePressedScale: Float = 0.976f

/** Su `GlassLevel.FULL` nessun throttling: il vetro rifrange il cielo in tempo reale. */
internal const val WeatherTileResampleIntervalMillis: Long = 0L

/** Su `GlassLevel.REDUCED` (fascia media / risparmio) ricampiona a 20 Hz mantenendo la fluidita'. */
internal const val WeatherTileReducedResampleIntervalMillis: Long = 50L

/**
 * Ottica delle tessere meteo 4.0 su `GlassLevel.FULL`: piena risoluzione della cattura
 * (`backdropResolution = 1f`) e bordo rifrangente nitido.
 */
internal val WeatherTileOptics: GlassOptics = GlassDefaults.optics(GlassRole.Content).copy(
  backdropResolution = 1f,
  refractionHeight = 16.dp,
  refractionAmount = 22.dp,
  highlightWidth = 0.9.dp,
  highlightAlpha = 0.62f,
  pressedDepthBoost = 0.35f,
)

/**
 * Ottica delle tessere meteo 4.0 su `GlassLevel.REDUCED`: mantiene la risoluzione di serie del
 * ruolo Content (`0.5f`, 4× meno pixel per tessera) preservando il bordo rifrangente.
 */
internal val WeatherTileReducedOptics: GlassOptics = WeatherTileOptics.copy(
  backdropResolution = 0.5f,
)

/** Quanto puo' essere chiara la tinta di un'allerta: abbastanza da restare gialla, non da coprire il bianco. */
private const val ACCENT_LUMINANCE = 0.22f

private val WeatherTileFallbackColor: Color = Color(0xFF141822).copy(alpha = 0.90f)

/** Il colore di ogni vetro sopra il cielo: tessere, etichette della testata, tasti. */
val SkyGlass: Color = Color(0xFF181E2A)

/**
 * Tinta neutra 4.0 per il vetro sopra il cielo: in `Liquid` (API 33+) lascia al motore il velo
 * adattivo scuro di serie (`GlassTintMode.Neutral`), mentre in `Classic` / API < 31 / trasparenza
 * ridotta garantisce una base scura pulita con pieno contrasto per il testo bianco.
 */
internal val WeatherTileTint: GlassTint = GlassTint(
  overlay = SkyGlass.copy(alpha = 0.42f),
  fallback = WeatherTileFallbackColor,
  hairline = Color.White.copy(alpha = 0.14f),
  mode = GlassTintMode.Neutral,
)

/**
 * La forma delle tessere, allocata una volta sola. Dentro la composizione era un oggetto nuovo a
 * ogni ricomposizione, e bastava quello a far ricostruire la catena di `RenderEffect` del vetro.
 */
private val TileShape: Shape = ContinuousCornerShape(FluidRadius.Group)
