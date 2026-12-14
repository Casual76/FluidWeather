package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.GlassTint
import dev.antigravity.fluidengine.ui.fluid.GlassTintMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.forSystemContrast
import dev.antigravity.fluidengine.ui.fluid.glassControlSurface
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPressState
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.Instant
import java.time.ZoneId

enum class DecisionChipTone { RAIN, POSITIVE, WARNING, DANGER }

/** Chip decisionale puro e deterministico per la testata Home: nessuna IA, nessuna I/O. */
sealed interface DecisionChipSpec {
  val targetWidget: HomeWidget
  val tone: DecisionChipTone
  val tag: String

  data class UmbrellaFrom(val atMillis: Long) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.RAIN
    override val tag: String = "decision_chip_umbrella"
  }

  data object RainNow : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.RAIN
    override val tag: String = "decision_chip_rain_now"
  }

  data class DryWindow(val startMillis: Long, val endMillis: Long) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.POSITIVE
    override val tag: String = "decision_chip_dry_window"
  }

  data class JacketFeels(val apparentC: Double) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.DETAILS
    override val tone: DecisionChipTone = DecisionChipTone.WARNING
    override val tag: String = "decision_chip_jacket"
  }

  data class HeatFeels(val apparentC: Double) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.DETAILS
    override val tone: DecisionChipTone = DecisionChipTone.DANGER
    override val tag: String = "decision_chip_heat"
  }

  data class WindGusts(val gustKmh: Double) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.DETAILS
    override val tone: DecisionChipTone = DecisionChipTone.WARNING
    override val tag: String = "decision_chip_wind"
  }

  data class HighUv(val startMillis: Long, val endMillis: Long) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.DETAILS
    override val tone: DecisionChipTone = DecisionChipTone.WARNING
    override val tag: String = "decision_chip_uv"
  }

  data class PoorAir(val eaqi: Int) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.AIR_QUALITY
    override val tone: DecisionChipTone = DecisionChipTone.DANGER
    override val tag: String = "decision_chip_aqi"
  }
}

/**
 * Estrae al piu' 3 chip azionabili dai dati gia' presenti in [HomeUiState]:
 * - Ombrello / pioggia in corso / finestra asciutta nelle prossime 6 ore (rispettando `DataAge` e
 *   lo stato di bagnato a 3 valori: dati mancanti non diventano mai "asciutto");
 * - Giacca (percepiti <= 10 °C o wind chill >= 3° sotto i 15 °C), afa (>= 31 °C) o raffiche (>= 45 km/h);
 * - Finestra UV alto (>= 6) nelle ore rimanenti di oggi;
 * - Qualita' dell'aria scarsa (`AqiBand.POOR` o peggiore, EAQI >= 61).
 *
 * In una giornata calma e mite restituisce una lista vuota: zero rumore visivo.
 */
object HomeDecisionChips {

  const val MAX_CHIPS: Int = 3
  private const val HOUR_MILLIS: Long = 3_600_000L
  private const val RAIN_HORIZON_MILLIS: Long = 6 * HOUR_MILLIS
  private const val WET_POP_THRESHOLD: Double = 60.0
  private const val WET_MM_THRESHOLD: Double = 0.3
  private const val JACKET_APPARENT_MAX_C: Double = 10.0
  private const val CHILL_TEMP_CEILING_C: Double = 15.0
  private const val CHILL_DELTA_C: Double = 3.0
  private const val HEAT_APPARENT_MIN_C: Double = 31.0
  private const val GUST_THRESHOLD_KMH: Double = 45.0
  private const val HIGH_UV_THRESHOLD: Double = 6.0

  private enum class HourWet { WET, DRY, UNKNOWN }

  fun evaluate(
    state: HomeUiState,
    nowMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
  ): List<DecisionChipSpec> {
    val chips = mutableListOf<DecisionChipSpec>()
    val usableHours = if (state.dataAtMillis != null) {
      DataAge.hoursForDecisions(state.fusedHours, state.dataAtMillis, nowMillis)
    } else {
      state.fusedHours
    }.sortedBy { it.timestampMillis }

    // 1. Pioggia / Ombrello / Finestra asciutta (prossime 6 ore).
    // Con `weatherBrief` presente rispettiamo il suo stato a 4 valori:
    // - UNCERTAIN (radar e modelli in disaccordo): nessun chip pioggia/asciutto per non contraddire il riepilogo.
    // - UNAVAILABLE: nessun "Piove adesso" o "Finestra asciutta", al piu' "Ombrello dalle ..." da previsione futura.
    // Solo se `weatherBrief == null` ripieghiamo sull'ora piu' vicina del modello.
    val next6h = usableHours.filter {
      it.timestampMillis >= nowMillis - 30 * 60_000L && it.timestampMillis <= nowMillis + RAIN_HORIZON_MILLIS
    }
    val briefState = state.weatherBrief?.precipitation?.state
    val currentHour = usableHours.nearestHour(nowMillis)?.first
    val upcoming = next6h.filter { it.timestampMillis > nowMillis }
    when (briefState) {
      PrecipitationState.UNCERTAIN -> Unit
      PrecipitationState.UNAVAILABLE -> {
        val firstWet = upcoming.firstOrNull { wetnessOf(it) == HourWet.WET }
        if (firstWet != null) {
          chips += DecisionChipSpec.UmbrellaFrom(firstWet.timestampMillis)
        }
      }
      else -> {
        val currentWet = when (briefState) {
          PrecipitationState.WET -> HourWet.WET
          PrecipitationState.DRY -> HourWet.DRY
          else -> currentHour?.let(::wetnessOf) ?: HourWet.UNKNOWN
        }
        if (currentWet == HourWet.WET) {
          chips += DecisionChipSpec.RainNow
          // Se dopo la pioggia attuale si apre una finestra asciutta entro 6 h, segnalala!
          val dryStartIdx = upcoming.indexOfFirst { wetnessOf(it) == HourWet.DRY }
          if (dryStartIdx >= 0) {
            val start = upcoming[dryStartIdx].timestampMillis
            var end = start + HOUR_MILLIS
            var idx = dryStartIdx + 1
            while (idx < upcoming.size && wetnessOf(upcoming[idx]) == HourWet.DRY) {
              end = upcoming[idx].timestampMillis + HOUR_MILLIS
              idx++
            }
            chips += DecisionChipSpec.DryWindow(startMillis = start, endMillis = end)
          }
        } else if (currentWet == HourWet.DRY) {
          val firstWet = upcoming.firstOrNull { wetnessOf(it) == HourWet.WET }
          if (firstWet != null) {
            chips += DecisionChipSpec.UmbrellaFrom(firstWet.timestampMillis)
            if (firstWet.timestampMillis - nowMillis >= HOUR_MILLIS) {
              // C'e' almeno un'ora asciutta prima dell'arrivo: finestra utile per uscire.
              val anyUnknownBefore = upcoming.any { it.timestampMillis < firstWet.timestampMillis && wetnessOf(it) == HourWet.UNKNOWN }
              if (!anyUnknownBefore) {
                chips += DecisionChipSpec.DryWindow(startMillis = nowMillis, endMillis = firstWet.timestampMillis)
              }
            }
          }
        }
      }
    }

    // 2. Comfort termico (percepiti) o raffiche forti.
    if (currentHour != null) {
      val temp = currentHour.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() }
      val humidity = currentHour.values[FusionVariables.HUMIDITY]?.value?.takeIf { it.isFinite() }
      val wind = currentHour.values[FusionVariables.WIND_SPEED]?.value?.takeIf { it.isFinite() }
      val gust = currentHour.values[FusionVariables.WIND_GUST]?.value?.takeIf { it.isFinite() }
      val apparent = if (temp != null && humidity != null && wind != null) {
        ApparentTemperature.celsius(temp, humidity, wind).takeIf { it.isFinite() }
      } else {
        null
      }
      when {
        apparent != null && (apparent <= JACKET_APPARENT_MAX_C || (temp != null && temp <= CHILL_TEMP_CEILING_C && temp - apparent >= CHILL_DELTA_C)) ->
          chips += DecisionChipSpec.JacketFeels(apparent)
        apparent != null && apparent >= HEAT_APPARENT_MIN_C ->
          chips += DecisionChipSpec.HeatFeels(apparent)
        gust != null && gust >= GUST_THRESHOLD_KMH ->
          chips += DecisionChipSpec.WindGusts(gust)
      }
    }

    // 3. Finestra UV alto (>= 6) nelle ore rimanenti di oggi.
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val remainingToday = usableHours.filter {
      it.timestampMillis >= nowMillis - 30 * 60_000L &&
        Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == today
    }
    val highUvHours = remainingToday.filter { hour ->
      val uv = hour.values[FusionVariables.UV_INDEX]?.value
      uv != null && uv.isFinite() && uv >= HIGH_UV_THRESHOLD
    }
    if (highUvHours.isNotEmpty()) {
      val firstUv = highUvHours.first().timestampMillis
      var lastUv = firstUv
      for (h in highUvHours.drop(1)) {
        if (h.timestampMillis - lastUv <= HOUR_MILLIS) {
          lastUv = h.timestampMillis
        } else {
          break
        }
      }
      chips += DecisionChipSpec.HighUv(startMillis = firstUv, endMillis = lastUv + HOUR_MILLIS)
    }

    // 4. Qualita' aria scarsa (`AqiBand.POOR` o peggiore, EAQI >= 61).
    val air = state.airQuality
    if (air != null && air.band >= AqiBand.POOR) {
      chips += DecisionChipSpec.PoorAir(air.europeanAqi)
    }

    return chips.take(MAX_CHIPS)
  }

  private fun wetnessOf(hour: FusedHour): HourWet {
    val pop = hour.values[FusionVariables.PRECIP_PROBABILITY]?.value?.takeIf { it.isFinite() }
    val mm = hour.values[FusionVariables.PRECIPITATION]?.value?.takeIf { it.isFinite() }
    if (pop == null && mm == null) return HourWet.UNKNOWN
    if ((pop != null && pop >= WET_POP_THRESHOLD) || (mm != null && mm >= WET_MM_THRESHOLD)) return HourWet.WET
    return HourWet.DRY
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeDecisionChipRow(
  chips: List<DecisionChipSpec>,
  onOpenWidget: (HomeWidget) -> Unit,
  zone: ZoneId = ZoneId.systemDefault(),
  modifier: Modifier = Modifier,
) {
  if (chips.isEmpty()) return
  val units = rememberUnitFormatter()
  val backdrop = LocalFluidCanvasBackdrop.current ?: LocalGlassBackdrop.current
  CompositionLocalProvider(LocalFluidSurfaceSide provides true) {
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
      verticalArrangement = Arrangement.spacedBy(4.dp),
      modifier = modifier.fillMaxWidth(),
    ) {
      chips.forEach { spec ->
        key(spec.tag) {
        val accent = when (spec.tone) {
          DecisionChipTone.RAIN -> WeatherColors.RainLight
          DecisionChipTone.POSITIVE -> WeatherColors.Positive
          DecisionChipTone.WARNING -> WeatherColors.Warning
          DecisionChipTone.DANGER -> WeatherColors.Danger
        }
        val icon: ImageVector = when (spec) {
          is DecisionChipSpec.UmbrellaFrom, DecisionChipSpec.RainNow -> FluidIcons.WaterDrop
          is DecisionChipSpec.DryWindow, is DecisionChipSpec.HighUv -> FluidIcons.WbSunny
          is DecisionChipSpec.JacketFeels, is DecisionChipSpec.HeatFeels -> FluidIcons.Thermostat
          is DecisionChipSpec.WindGusts, is DecisionChipSpec.PoorAir -> FluidIcons.Air
        }
        val label = when (spec) {
          is DecisionChipSpec.UmbrellaFrom -> stringResource(R.string.chip_umbrella_from, TimeFormats.time(spec.atMillis, zone))
          DecisionChipSpec.RainNow -> stringResource(R.string.chip_rain_now)
          is DecisionChipSpec.DryWindow -> stringResource(
            R.string.chip_dry_window,
            TimeFormats.time(spec.startMillis, zone),
            TimeFormats.time(spec.endMillis, zone),
          )
          is DecisionChipSpec.JacketFeels -> stringResource(R.string.chip_jacket_feels, units.degrees(spec.apparentC))
          is DecisionChipSpec.HeatFeels -> stringResource(R.string.chip_heat_feels, units.degrees(spec.apparentC))
          is DecisionChipSpec.WindGusts -> stringResource(R.string.chip_wind_gusts, units.wind(spec.gustKmh))
          is DecisionChipSpec.HighUv -> stringResource(
            R.string.chip_uv_high,
            TimeFormats.hour(spec.startMillis, zone),
            TimeFormats.hour(spec.endMillis, zone),
          )
          is DecisionChipSpec.PoorAir -> stringResource(R.string.chip_aqi_poor, spec.eaqi)
        }
        val press = rememberFluidPressState(FluidPressFeedback.Expand)
        val chipTint = remember(accent) {
          GlassTint(
            overlay = accent.copy(alpha = 0.28f),
            fallback = Color(0xFF151923).copy(alpha = 0.88f),
            hairline = accent.copy(alpha = 0.50f),
            mode = GlassTintMode.Colored,
          )
        }.forSystemContrast()
        val pillSurface = if (backdrop != null) {
          Modifier.glassControlSurface(
            backdrop = backdrop,
            shape = FluidCapsuleShape,
            tint = chipTint,
            interactive = true,
            pressState = press,
          )
        } else {
          Modifier
            .clip(FluidCapsuleShape)
            .background(Color(0xFF151923).copy(alpha = 0.85f), FluidCapsuleShape)
            .border(1.dp, accent.copy(alpha = 0.52f), FluidCapsuleShape)
        }
        Box(
          contentAlignment = Alignment.Center,
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .fluidPressable(
              onClick = { onOpenWidget(spec.targetWidget) },
              role = Role.Button,
              focusShape = FluidCapsuleShape,
              pressState = if (backdrop != null) press else null,
              grip = FluidPressGrip.YieldsToScroll,
            )
            .testTag(spec.tag),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
              .heightIn(min = 38.dp)
              .then(pillSurface)
              .padding(horizontal = 14.dp, vertical = 7.dp),
          ) {
            FluidIcon(
              imageVector = icon,
              contentDescription = null,
              tint = accent,
              size = 16.dp,
            )
            Spacer(Modifier.width(7.dp))
            Text(
              text = label,
              style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
              color = Color.White,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
        }
      }
    }
  }
}
