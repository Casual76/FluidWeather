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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.GlassTint
import dev.antigravity.fluidengine.ui.fluid.GlassTintMode
import dev.antigravity.fluidengine.ui.fluid.LocalFluidCanvasBackdrop
import dev.antigravity.fluidengine.ui.fluid.LocalFluidSurfaceSide
import dev.antigravity.fluidengine.ui.fluid.LocalGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidGlassId
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.forSystemContrast
import dev.antigravity.fluidengine.ui.fluid.glassControlSurface
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.rememberFluidPressState
import dev.pampa.fluidweather.core.model.ApparentTemperature
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.nearestHour
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.model.rainStart
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.Thermostat
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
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

  /** Il posto nella riga: i chip della pioggia si danno il cambio sullo stesso vetro, che cambia scritta. */
  val slot: String get() = tag

  /** Pioggia probabile da [atMillis]. */
  data class UmbrellaFrom(val atMillis: Long) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.RAIN
    override val tag: String = "decision_chip_umbrella"
    override val slot: String = RAIN_SLOT
  }

  /** La zona in mezzo: ne' asciutto ne' pioggia probabile, da [atMillis] o gia' adesso (null). */
  data class RainPossible(val atMillis: Long?) : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.RAIN
    override val tag: String = "decision_chip_rain_possible"
    override val slot: String = RAIN_SLOT
  }

  data object RainNow : DecisionChipSpec {
    override val targetWidget: HomeWidget = HomeWidget.PRECIPITATION
    override val tone: DecisionChipTone = DecisionChipTone.RAIN
    override val tag: String = "decision_chip_rain_now"
    override val slot: String = RAIN_SLOT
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

private const val RAIN_SLOT = "decision_chip_rain"

/**
 * Estrae al piu' 3 chip azionabili dai dati gia' presenti in [HomeUiState]:
 * - Ombrello / pioggia possibile / pioggia in corso / finestra asciutta nelle prossime 6 ore, dalla stessa fonte e con le
 *   stesse soglie del riquadro ([RainLevels]; dati mancanti non diventano mai "asciutto");
 * - Giacca (percepiti <= 10 °C o wind chill >= 3° sotto i 15 °C), afa (>= 31 °C) o raffiche (>= 45 km/h);
 * - Finestra UV alto (>= 6) nelle ore rimanenti di oggi;
 * - Qualita' dell'aria scarsa (`AqiBand.POOR` o peggiore, EAQI >= 61).
 *
 * In una giornata calma e mite restituisce una lista vuota: zero rumore visivo.
 */
object HomeDecisionChips {

  const val MAX_CHIPS: Int = 3
  private const val HOUR_MILLIS: Long = 3_600_000L
  private const val STEP_MILLIS: Long = NextHoursTimelineModel.STEP_MINUTES * 60_000L
  private const val RAIN_HORIZON_MILLIS: Long = 6 * HOUR_MILLIS
  private const val JACKET_APPARENT_MAX_C: Double = 10.0
  private const val CHILL_TEMP_CEILING_C: Double = 15.0
  private const val CHILL_DELTA_C: Double = 3.0
  private const val HEAT_APPARENT_MIN_C: Double = 31.0
  private const val GUST_THRESHOLD_KMH: Double = 45.0
  private const val HIGH_UV_THRESHOLD: Double = 6.0

  /** Un tratto delle prossime ore con una risposta sola sulla pioggia. */
  private data class RainStretch(val startMillis: Long, val endMillis: Long, val level: RainLevel)

  fun evaluate(
    state: HomeUiState,
    nowMillis: Long,
    zone: ZoneId,
  ): List<DecisionChipSpec> {
    val chips = mutableListOf<DecisionChipSpec>()
    val usableHours = if (state.dataAtMillis != null) {
      DataAge.hoursForDecisions(state.fusedHours, state.dataAtMillis, nowMillis)
    } else {
      state.fusedHours
    }.sortedBy { it.timestampMillis }

    // 1. Pioggia / Ombrello / Finestra asciutta (prossime 6 ore), dalla stessa risposta del riquadro: «adesso» e' il suo primo
    // tratto. Senza grafico lo dicono l'ora in corso e il brief, messi d'accordo allo stesso modo ([NextHoursRainPolicy.now]).
    // - UNCERTAIN (radar e modelli in disaccordo): nessun chip di pioggia, lo dice il titolo.
    // - UNAVAILABLE senza grafico: nessun "Piove adesso" o "Finestra asciutta", al piu' la pioggia prevista piu' avanti.
    val assessment = state.weatherBrief?.precipitation?.state
    val stretches = rainStretches(state, usableHours, nowMillis)
    val now = stretches.firstOrNull()?.takeIf { it.startMillis <= nowMillis }?.level
    val ahead = stretches.filter { it.startMillis > nowMillis }
    when {
      assessment == PrecipitationState.UNCERTAIN -> Unit
      assessment == PrecipitationState.UNAVAILABLE && state.nextHours == null ->
        rainAhead(state, usableHours, ahead, nowMillis)?.let { chips += it }
      now == RainLevel.LIKELY -> {
        chips += DecisionChipSpec.RainNow
        // Se dopo la pioggia attuale si apre una finestra asciutta entro 6 h, segnalala!
        dryWindow(ahead.dropWhile { it.level != RainLevel.DRY })?.let { chips += it }
      }
      now == RainLevel.POSSIBLE || now == RainLevel.DRY -> rainAhead(state, usableHours, stretches, nowMillis)?.let { rain ->
        chips += rain
        dryWindow(stretches)?.let { chips += it }
      }
    }

    // 2. Comfort termico (percepiti) o raffiche forti.
    val currentHour = usableHours.nearestHour(nowMillis)?.first
    if (currentHour != null) {
      val temp = currentHour.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() }
      val humidity = currentHour.values[FusionVariables.HUMIDITY]?.value?.takeIf { it.isFinite() }
      val wind = currentHour.values[FusionVariables.WIND_SPEED]?.value?.takeIf { it.isFinite() }
      val gust = usableHours.hourContaining(nowMillis)?.values?.get(FusionVariables.WIND_GUST)?.value?.takeIf { it.isFinite() }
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
    val remainingToday = usableHours.overlapping(nowMillis).filter {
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

  /** Le prossime sei ore a tratti: il grafico delle prossime due ore fin dove arriva, poi le ore, che hanno gli stessi numeri. */
  private fun rainStretches(state: HomeUiState, hours: List<FusedHour>, nowMillis: Long): List<RainStretch> {
    val near = state.nextHours?.let { timeline ->
      timeline.blocks.map { RainStretch(timeline.steps[it.first].timestampMillis, timeline.endMillis(it.last), levelOf(timeline.steps[it.first].state)) }
    }.orEmpty().filter { it.endMillis > it.startMillis }
    // Come il grafico: si parte dai cinque minuti tondi, non dalle 14:22.
    val from = near.lastOrNull()?.endMillis ?: (nowMillis - Math.floorMod(nowMillis, STEP_MILLIS))
    val later = hours.overlapping(from, nowMillis + RAIN_HORIZON_MILLIS)
      .map { RainStretch(maxOf(it.timestampMillis, from), it.timestampMillis + HOUR_MILLIS, it.rainLevel) }
    if (near.isNotEmpty()) return near + later
    return later.mapIndexed { i, stretch ->
      if (i > 0 || stretch.startMillis > nowMillis || stretch.level == RainLevel.UNKNOWN) stretch
      else stretch.copy(level = levelOf(NextHoursRainPolicy.now(state.weatherBrief, NextHoursTimelineModel.state(stretch.level))))
    }
  }

  private fun levelOf(state: NextHoursState): RainLevel = when (state) {
    NextHoursState.DRY -> RainLevel.DRY
    NextHoursState.UNCERTAIN -> RainLevel.POSSIBLE
    NextHoursState.WET -> RainLevel.LIKELY
  }

  /** La pioggia probabile, da quando comincia davvero ([rainStart]); se non c'e' o non si sa da quando, quella possibile. */
  private fun rainAhead(state: HomeUiState, hours: List<FusedHour>, stretches: List<RainStretch>, nowMillis: Long): DecisionChipSpec? {
    val likely = stretches.firstOrNull { it.level == RainLevel.LIKELY && it.startMillis > nowMillis }
    if (likely != null) {
      val chart = state.nextHours
      val inChart = chart != null && likely.startMillis < chart.steps.last().timestampMillis
      val start = if (inChart && chart?.firstWetIndex != null) likely.startMillis
        else hours.firstOrNull { it.timestampMillis + HOUR_MILLIS > likely.startMillis }?.let(hours::rainStart)
      if (start != null && start > nowMillis) return DecisionChipSpec.UmbrellaFrom(start)
    }
    return stretches.firstOrNull { it.level == RainLevel.POSSIBLE }
      ?.let { possible -> DecisionChipSpec.RainPossible(possible.startMillis.takeIf { it > nowMillis }) }
  }

  /** Le ore asciutte in fila dalla prima di [stretches], se sono almeno una: un buco nei dati la chiude senza prometterla. */
  private fun dryWindow(stretches: List<RainStretch>): DecisionChipSpec.DryWindow? {
    val dry = stretches.takeWhile { it.level == RainLevel.DRY }
    if (dry.isEmpty() || dry.zipWithNext().any { (a, b) -> a.endMillis != b.startMillis }) return null
    val next = stretches.getOrNull(dry.size)
    if (next != null && (next.level == RainLevel.UNKNOWN || next.startMillis != dry.last().endMillis)) return null
    return DecisionChipSpec.DryWindow(dry.first().startMillis, dry.last().endMillis).takeIf { it.endMillis - it.startMillis >= HOUR_MILLIS }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeDecisionChipRow(
  chips: List<DecisionChipSpec>,
  onOpenWidget: (HomeWidget) -> Unit,
  zone: ZoneId,
  modifier: Modifier = Modifier,
) {
  if (chips.isEmpty()) return
  val units = rememberUnitFormatter()
  val backdrop = LocalFluidCanvasBackdrop.current ?: LocalGlassBackdrop.current
  val glass = rememberFluidGlassNamespace()
  CompositionLocalProvider(LocalFluidSurfaceSide provides true) {
    // I chip vanno e vengono coi dati: nel contenitore dell'engine uno nuovo nasce dal vetro accanto e ci rientra.
    FluidGlassContainer(modifier.fillMaxWidth()) { FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
      // Fino a 48 dp il chip ha gia' la sua aria, quella del bersaglio del dito; col testo grande il vetro la riempie tutta.
      verticalArrangement = Arrangement.spacedBy(if (LocalDensity.current.fontScale > 1.2f) 8.dp else 4.dp),
      modifier = Modifier.fillMaxWidth(),
    ) {
      chips.forEach { spec ->
        key(spec.slot) {
        val accent = when (spec.tone) {
          DecisionChipTone.RAIN -> WeatherColors.RainLight
          DecisionChipTone.POSITIVE -> WeatherColors.Positive
          DecisionChipTone.WARNING -> WeatherColors.Warning
          DecisionChipTone.DANGER -> WeatherColors.Danger
        }
        val icon: ImageVector = when (spec) {
          is DecisionChipSpec.UmbrellaFrom, is DecisionChipSpec.RainPossible, DecisionChipSpec.RainNow -> FluidIcons.WaterDrop
          is DecisionChipSpec.DryWindow, is DecisionChipSpec.HighUv -> FluidIcons.WbSunny
          is DecisionChipSpec.JacketFeels, is DecisionChipSpec.HeatFeels -> FluidIcons.Thermostat
          is DecisionChipSpec.WindGusts, is DecisionChipSpec.PoorAir -> FluidIcons.Air
        }
        val label = when (spec) {
          is DecisionChipSpec.UmbrellaFrom -> stringResource(R.string.chip_umbrella_from, TimeFormats.time(spec.atMillis, zone))
          is DecisionChipSpec.RainPossible -> spec.atMillis
            ?.let { stringResource(R.string.chip_rain_possible_from, TimeFormats.time(it, zone)) }
            ?: stringResource(R.string.chip_rain_possible)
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
          Modifier.fluidGlassId(spec.slot, glass).glassControlSurface(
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
    } }
  }
}
