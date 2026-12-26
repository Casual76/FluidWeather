package dev.pampa.fluidweather.feature.home.pages

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import dev.pampa.fluidweather.core.ui.icons.Air
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.strings.TimeFormats
import java.time.Instant
import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidChartBand
import dev.antigravity.fluidengine.ui.fluid.FluidChartRangeHighlight
import dev.antigravity.fluidengine.ui.fluid.FluidChartSeries
import dev.antigravity.fluidengine.ui.fluid.FluidLineChart
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.fluidweather.core.ui.icons.Navigation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitMath
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.overlapping
import dev.pampa.fluidweather.core.ui.LiveSkyTimeline
import dev.pampa.fluidweather.core.ui.WeatherColors
import dev.pampa.fluidweather.core.ui.rememberUnitFormatter
import dev.pampa.fluidweather.core.ui.BlackSheetLazy
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.providerMessageRes
import dev.pampa.fluidweather.feature.home.LocalHomeNow
import dev.pampa.fluidweather.feature.home.rememberHomeNow
import dev.pampa.fluidweather.feature.home.DetailClockNote
import dev.pampa.fluidweather.feature.home.WeatherKindIcon
import dev.pampa.fluidweather.feature.home.isNightAt
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.formatNumber
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.strings.spokenWindFrom
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Una riga oraria **gia' scritta**: qui non c'e' niente da calcolare, solo da disporre.
 *
 * Prima ogni riga formattava per conto suo — orario, temperatura, probabilita', millimetri, vento,
 * punto cardinale — e ogni ora scritta costruiva un `DateTimeFormatter` nuovo passando per ICU. Con
 * 246 righe erano 246 formattatori e 246 letture di risorse per ogni composizione della pagina.
 */
internal class HourlyRow(
  val timestampMillis: Long,
  val hour: String,
  val kind: WeatherKind?,
  /** Di notte il sereno ha la luna, non il sole coi raggi. */
  val night: Boolean,
  val temperature: String,
  val probability: String,
  val precipitation: String,
  val wind: String,
  val windDirectionDeg: Double?,
  val humidity: String,
  /** La riga detta da una persona: «Ore 15, Temporale, 3°, pioggia 100%, 12,4 mm, vento 14 km/h da nord-est, umidita' 87%». */
  val spoken: String,
)

/** Un giorno dell'orizzonte, col titolo gia' deciso. */
internal class HourlyDay(val label: String, val rows: List<HourlyRow>)

/**
 * L'orario, precalcolato una volta per ora invece che a ogni ricomposizione. Il filtro, il
 * raggruppamento per giorno e tutte le stringhe si fanno qui, fuori dalla composizione.
 */
internal class HourlyModel(
  val days: List<HourlyDay>,
  val providers: Int,
  val chartTemps: List<Float?> = emptyList(),
  val chartLabels: List<String> = emptyList(),
  /** Ondata 2c-2 · L'istante di ogni punto dei grafici (le stesse 24 ore): lo scrub lo passa al cielo della Home. */
  val chartTimes: List<Long> = emptyList(),
  /** Le stesse ore in gradi Celsius, per i colori della scala: non cambiano con l'unita' dell'app. */
  val chartCelsius: List<Double?> = emptyList(),
  /** Ondata 2c-1 · FW-08 · La fascia P10–P90 della temperatura sulle stesse 24 ore; null dove i dati non la danno. */
  val chartTempBand: ForecastBand? = null,
  /** Ondata 2c-1 · La pioggia fusa delle 24 ore, nell'unita' dell'app; vuota se non c'e' niente da mostrare. */
  val chartPrecip: List<Float?> = emptyList(),
  /** Ondata 2c-1 · FW-08 · La fascia P10–P90 della pioggia. */
  val chartPrecipBand: ForecastBand? = null,
  /** Ondata 2c-1 · L'accordo fra le fonti sulla temperatura, per il chip sopra il grafico. */
  val agreement: SourceAgreement? = null,
  /** L'unita' della temperatura con cui e' scritto [agreement]. */
  val temperatureUnit: TemperatureUnit = TemperatureUnit.CELSIUS,
) {
  /** Le colonne gia' misurate, e con che testo e che unita'. */
  internal var measured: Pair<Any, HourlyColumns>? = null

  companion object {
    fun of(
      state: HomeUiState,
      nowMillis: Long,
      units: UnitFormatter,
      resources: Resources,
      todayLabel: String,
    ): HourlyModel? {
      val zone = state.placeZone
      fun localDate(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
      val hours = state.fusedHours.overlapping(nowMillis)
      if (hours.isEmpty()) return null
      val next24 = hours.take(24)
      val chartCelsius = next24.map { h -> h.values[FusionVariables.TEMPERATURE]?.value?.takeIf { it.isFinite() } }
      val chartTemps = chartCelsius.map { celsius -> celsius?.let { UnitMath.temperature(it, units.units.temperature).toFloat() } }
      // «11 PM» non va a capo sotto il grafico.
      val chartLabels = next24.map { TimeFormats.hour(it.timestampMillis, zone).replace(' ', '\u00A0') }
      val temperatureUnit = units.units.temperature
      val precipitationUnit = units.units.precipitation
      // FW-08: le fasce dai dati che la fusione ha gia' (Ondata 2a); dove non ci sono, un buco e non una fascia inventata.
      val tempBand = ForecastBands.of(next24, FusionVariables.TEMPERATURE) { UnitMath.temperature(it, temperatureUnit) }
      val chartPrecip = next24.map { h ->
        h.values[FusionVariables.PRECIPITATION]?.value
          ?.takeIf { it.isFinite() && it >= 0.0 }
          ?.let { UnitMath.precipitation(it, precipitationUnit).toFloat() }
      }
      val precipBand = ForecastBands.of(next24, FusionVariables.PRECIPITATION) {
        UnitMath.precipitation(it.coerceAtLeast(0.0), precipitationUnit)
      }
      // Un grafico della pioggia tutto a zero, senza nemmeno una fascia sopra lo zero, non dice niente in piu' delle righe.
      val precipWorthDrawing = chartPrecip.count { it != null } >= 2 &&
        (chartPrecip.any { (it ?: 0f) > 0f } || precipBand?.upper?.any { it.isFinite() && it > 0f } == true)
      val today = localDate(nowMillis)
      val days = hours
        .groupBy { localDate(it.timestampMillis) }
        .toSortedMap()
        .map { (date, list) ->
          HourlyDay(
            label = if (date == today) todayLabel else fmtDate(date),
            rows = list.map { hour ->
              fun value(variable: String): Double? = hour.values[variable]?.value
              val pop = value(FusionVariables.PRECIP_PROBABILITY)
              val mm = value(FusionVariables.PRECIPITATION)
              val direction = hour.windDirectionDeg
              val hourLabel = TimeFormats.hour(hour.timestampMillis, zone)
              val temperature = value(FusionVariables.TEMPERATURE)?.let { units.degrees(it) }
              val wind = value(FusionVariables.WIND_SPEED)?.let { units.wind(it) }
              val humidity = value(FusionVariables.HUMIDITY)?.let { "${it.toInt()}%" }
              HourlyRow(
                timestampMillis = hour.timestampMillis,
                hour = hourLabel,
                kind = hour.kind,
                night = isNightAt(hour.timestampMillis, state.latitude, state.longitude, zone),
                temperature = temperature ?: "—",
                probability = precipitationProbability(pop),
                precipitation = precipitationSampleValue(mm, units),
                wind = wind ?: "—",
                windDirectionDeg = direction,
                humidity = humidity ?: "",
                spoken = listOfNotNull(
                  resources.getString(R.string.a11y_hour, hourLabel),
                  hour.kind?.labelRes()?.let(resources::getString),
                  temperature,
                  pop?.let { resources.getString(R.string.daily_rain, it.roundToInt()) },
                  mm?.takeIf { it > 0.0 }?.let { units.precipitation(it) },
                  // "da NE": la freccia punta dove va il vento, il nome cardinale dice da dove viene, e senza la
                  // preposizione le due cose si contraddicono.
                  wind?.let { speed ->
                    listOfNotNull(resources.getString(R.string.daily_wind, speed),
                      direction?.let { spokenWindFrom(resources, it) }).joinToString(" ")
                  },
                  humidity?.let { resources.getString(R.string.common_humidity).lowercase() + " " + it },
                ).joinToString(", "),
              )
            },
          )
        }
      val tempChart = chartTemps.count { it != null } >= 2
      return HourlyModel(
        days = days,
        providers = state.providersResponding,
        chartTemps = if (tempChart) chartTemps else emptyList(),
        chartLabels = if (tempChart || precipWorthDrawing) chartLabels else emptyList(),
        chartTimes = if (tempChart || precipWorthDrawing) next24.map { it.timestampMillis } else emptyList(),
        chartCelsius = if (tempChart) chartCelsius else emptyList(),
        chartTempBand = if (tempChart) tempBand else null,
        chartPrecip = if (precipWorthDrawing) chartPrecip else emptyList(),
        chartPrecipBand = if (precipWorthDrawing) precipBand else null,
        // Il chip parla della fascia: senza fascia disegnata, niente chip.
        agreement = if (tempChart) SourceAgreementRule.forChart(next24, temperatureUnit, tempBand) else null,
        temperatureUnit = temperatureUnit,
      )
    }
  }
}

/**
 * Ora per ora su tutto l'orizzonte fuso, raggruppato per giorno: temperatura, probabilita' e
 * accumulo di pioggia, vento con direzione, umidita'. Ogni riga e' la fusione pesata dei
 * provider che coprono il punto.
 *
 * E' una **lista pigra** e non una colonna, a differenza delle altre pagine, perche' e' l'unica
 * lunga: fino a 246 ore per una decina di nodi l'una. In una `Column` con `verticalScroll` quei
 * ~2.400 nodi si componevano tutti all'apertura e venivano ri-posizionati tutti a ogni fotogramma
 * di scorrimento — misurato su un Galaxy S25, 89 ms per fotogramma in apertura e 85 scorrendo.
 */
internal fun LazyListScope.hourlyPage(
  model: HourlyModel?,
  onSkyHour: (Long?) -> Unit = {},
  emptyMessage: Int = R.string.common_providers_unavailable,
) {
  // Ondata 2c-2 · «Il cielo nel tempo»: il punto sotto il dito (con due dita il secondo) diventa l'ora che il cielo
  // della Home mostra; al rilascio null, e il cielo torna adesso. Per TalkBack non cambia niente: il cielo e' decorativo.
  val onScrub: (IntRange?) -> Unit = { range -> onSkyHour(LiveSkyTimeline.scrubbedInstant(range, model?.chartTimes.orEmpty())) }
  if (model == null) {
    item(key = "hourly-empty") { PageNote(stringResource(emptyMessage)) }
    return
  }
  if (model.chartTemps.size >= 2 && model.chartTemps.size == model.chartLabels.size) {
    item(key = "hourly-temp-chart") {
      val title = stringResource(R.string.hourly_chart_title)
      PageSection(title)
      model.agreement?.let { SourceAgreementChip(it) }
      val band = model.chartTempBand
      HourChart(
        regular = RegularChartSeries(model.chartTemps, model.chartTimes, model.chartLabels, hasGaps = false),
        series = FluidChartSeries(label = stringResource(R.string.common_temperature), color = White),
        height = 136.dp,
        valueText = { v -> formatNumber(v.toDouble(), 0, Locale.getDefault()) + "°" },
        deltaText = { from, to -> formatSignedNumber(to - from, 1, "°") },
        rangeHighlight = FluidChartRangeHighlight.Band,
        onScrub = onScrub,
        contentDescription = if (band != null) stringResource(R.string.hourly_chart_band_a11y, title) else title,
        axis = steadyAxis(model.chartTemps.mapNotNull { it?.toDouble() }, UnitMath.temperatureDelta(TemperatureAxisC, model.temperatureUnit)),
        // FW-08: sotto, tenue, la fascia P10–P90; sopra, sottile, il colore di ogni ora nella scala della temperatura.
        bands = listOfNotNull(band?.let { FluidChartBand(it.lower, it.upper) }),
        colorOf = remember(model) { temperatureSteps(model.chartCelsius) },
      )
    }
  }
  if (model.chartPrecip.size >= 2 && model.chartPrecip.size == model.chartLabels.size) {
    item(key = "hourly-precip-chart") {
      val title = stringResource(R.string.hourly_precip_chart_title)
      val units = rememberUnitFormatter()
      val symbol = units.precipitationSymbol()
      // I pollici con due decimali: «0.0 in» per una pioggia debole non direbbe niente.
      val decimals = UnitMath.precipitationDecimals(units.units.precipitation, 1)
      val compact = hourlyFitsTable()
      PageSection(title)
      val band = model.chartPrecipBand
      FluidLineChart(
        series = listOf(FluidChartSeries(label = stringResource(R.string.widget_precipitation), color = PageBlue)),
        points = listOf(model.chartPrecip),
        xLabels = model.chartLabels,
        fill = true,
        startAtZero = true,
        showLegend = false,
        height = 112.dp,
        valueText = { v ->
          if (compact) formatNumber(v.toDouble(), decimals, Locale.getDefault()) + "\u00A0" + symbol
          else formatNumber(v.toDouble(), if (v % 1f == 0f) 0 else decimals, Locale.getDefault())
        },
        // Col testo grande l'unita' va sotto il grafico, una volta sola: accanto ai numeri toccava le ore.
        scaleLabel = symbol.takeUnless { compact },
        onScrub = onScrub,
        contentDescription = if (band != null) stringResource(R.string.hourly_chart_band_a11y, title) else title,
        bands = band?.let { listOf(FluidChartBand(lower = it.lower, upper = it.upper)) } ?: emptyList(),
      )
    }
  }
  model.days.forEach { day ->
    item(key = "hourly-day-${day.label}") {
      PageSection(day.label)
      if (hourlyFitsTable()) HeaderRow(model.columns())
    }
    itemsIndexed(day.rows, key = { _, row -> row.timestampMillis }) { index, row ->
      HourRow(row, model, alternate = index % 2 == 1)
    }
  }
  item(key = "hourly-note") {
    PageDisclosure {
      PageNote(stringResource(R.string.hourly_note, model.providers))
      if (model.chartTempBand != null || model.chartPrecipBand != null) PageNote(stringResource(R.string.hourly_band_note))
    }
  }
}

/**
 * Ondata 2c-1 · Il chip d'accordo fra le fonti sopra il grafico della temperatura: «4 fonti d'accordo» o «±3° fra le
 * fonti». Per TalkBack una frase intera, senza simboli da leggere lettera per lettera.
 */
@Composable
private fun SourceAgreementChip(agreement: SourceAgreement) {
  val (text, description) = when (agreement) {
    is SourceAgreement.Agree ->
      stringResource(R.string.hourly_agreement_agree, agreement.sources) to
        stringResource(R.string.hourly_agreement_agree_a11y, agreement.sources)
    is SourceAgreement.Spread -> {
      val degrees = kotlin.math.max(1, kotlin.math.round(agreement.halfSpread).toInt())
      stringResource(R.string.hourly_agreement_spread, "$degrees°") to
        stringResource(R.string.hourly_agreement_spread_a11y, agreement.sources, degrees.toString())
    }
  }
  val dotColor = if (agreement is SourceAgreement.Agree) WeatherColors.Positive else WeatherColors.Warning
  Row(
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(7.dp),
    modifier = Modifier
      .padding(bottom = 8.dp)
      // Angoli fissi e non la capsula: col testo al 200% il chip va su due righe e la capsula taglierebbe le lettere.
      .clip(ContinuousCornerShape(FluidRadius.Control))
      .background(dotColor.copy(alpha = 0.14f))
      .padding(horizontal = 10.dp, vertical = 5.dp)
      .testTag("hourly_source_agreement")
      .clearAndSetSemantics { contentDescription = description },
  ) {
    Box(Modifier.size(7.dp).clip(FluidCapsuleShape).background(dotColor))
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
      color = White,
    )
  }
}

private class HourlyModelCache {
  var last: HourlyModel? = null
}

/** The real lazy detail surface, shared by Home and integration tests. */
@Composable
fun HourlyWeatherSheet(
  state: HomeUiState,
  onDismiss: () -> Unit,
  visible: Boolean = true,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
  contentMaxWidth: Dp = dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults.ContentMaxWidth,
  /** Ondata 2c-2 · L'ora sotto il dito sui grafici (null al rilascio), per «Il cielo nel tempo» della Home. */
  onSkyHour: (Long?) -> Unit = {},
) {
  // Evita di precalcolare fino a 246 ore sul thread principale quando il foglio Orario e' chiuso;
  // conserva l'ultimo modello solo mentre il foglio scorre fuori in uscita.
  val cache = remember { HourlyModelCache() }
  val model = if (visible) {
    rememberHourlyModel(state).also { cache.last = it }
  } else {
    cache.last
  }
  BlackSheetLazy(
    title = stringResource(R.string.widget_hourly),
    onDismiss = onDismiss,
    visible = visible,
    onDetentChange = onDetentChange,
    contentMaxWidth = contentMaxWidth,
  ) {
    item(key = "hourly-clock-zone") { DetailClockNote(state) }
    hourlyPage(model, onSkyHour, state.providerMessageRes)
  }
}

/** Il modello della pagina, ricalcolato quando cambiano le ore, le unita' o l'ora corrente. */
@Composable
internal fun rememberHourlyModel(state: HomeUiState): HourlyModel? {
  val units = rememberUnitFormatter()
  val resources = LocalContext.current.resources
  val todayLabel = stringResource(R.string.common_today)
  // L'ora del posto, non quella di Greenwich: a Delhi il giorno comincia a meta' della sua.
  val now = LocalHomeNow.current ?: rememberHomeNow(state)
  val hourStart = Instant.ofEpochMilli(now).atZone(state.placeZone).truncatedTo(ChronoUnit.HOURS).toInstant().toEpochMilli()
  return remember(state.fusedHours, state.providersResponding, state.placeZone, units, hourStart, todayLabel) {
    HourlyModel.of(state, hourStart, units, resources, todayLabel)
  }
}

/** Le sette colonne della tabella ci stanno: testo quasi normale, e una finestra larga abbastanza per quel testo. */
@Composable
private fun hourlyFitsTable(): Boolean {
  val density = LocalDensity.current
  return density.fontScale <= 1.15f && LocalWindowInfo.current.containerSize.width >= 300 * density.density * density.fontScale
}

/**
 * Le colonne della tabella, ognuna larga quanto la sua scritta piu' lunga; lo spazio che avanza si divide fra loro. A 360 dp
 * «pioggia», «112 km/h» con la freccia e «100%» stanno interi.
 */
internal class HourlyColumns(val hour: Dp, val temperature: Dp, val probability: Dp, val amount: Dp, val wind: Dp, val humidity: Dp)

@Composable
private fun HourlyModel.columns(): HourlyColumns {
  val density = LocalDensity.current
  val head = MaterialTheme.typography.labelSmall
  val body = MaterialTheme.typography.bodySmall
  val strong = MaterialTheme.typography.titleSmall
  val units = rememberUnitFormatter()
  val names = listOf(
    stringResource(R.string.hourly_col_hour), units.temperatureSymbol(), stringResource(R.string.hourly_col_rain),
    units.precipitationSymbol(), stringResource(R.string.hourly_col_wind), stringResource(R.string.hourly_humidity_short),
  )
  val key = listOf(density, head, body, strong, names)
  // Una volta per modello: le righe sono fino a 246, e le misure sempre le stesse.
  measured?.takeIf { it.first == key }?.let { return it.second }
  val measurer = rememberTextMeasurer()
  fun width(name: Int, style: TextStyle, extra: Dp = 0.dp, text: (HourlyRow) -> String): Dp = with(density) {
    val longest = days.flatMap { it.rows }.map(text).distinct().sortedByDescending { it.length }.take(4)
    val cell = longest.maxOfOrNull { measurer.measure(it, style.copy(fontFeatureSettings = "tnum"), maxLines = 1, softWrap = false).size.width } ?: 0
    maxOf(cell.toDp() + extra, measurer.measure(names[name], head, maxLines = 1, softWrap = false).size.width.toDp()) + 1.dp
  }
  return HourlyColumns(
    hour = width(0, body) { it.hour }, temperature = width(1, strong.copy(fontWeight = FontWeight.SemiBold)) { it.temperature },
    probability = width(2, body) { it.probability }, amount = width(3, body) { it.precipitation },
    wind = width(4, body, extra = 15.dp) { it.wind }, humidity = width(5, body) { it.humidity },
  ).also { measured = key to it }
}

@Composable
private fun HeaderRow(columns: HourlyColumns) {
  val units = rememberUnitFormatter()
  @Composable
  fun Name(text: String, width: Dp) =
    Text(text, style = MaterialTheme.typography.labelSmall, color = Faint, maxLines = 1, softWrap = false, modifier = Modifier.width(width))
  Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth().padding(4.dp)) {
    Name(stringResource(R.string.hourly_col_hour), columns.hour)
    Spacer(Modifier.width(20.dp))
    Name(units.temperatureSymbol(), columns.temperature)
    Name(stringResource(R.string.hourly_col_rain), columns.probability)
    Name(units.precipitationSymbol(), columns.amount)
    Name(stringResource(R.string.hourly_col_wind), columns.wind)
    Name(stringResource(R.string.hourly_humidity_short), columns.humidity)
  }
}

private val HourlyRowShape = ContinuousCornerShape(FluidRadius.Small)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HourRow(row: HourlyRow, model: HourlyModel, alternate: Boolean) {
  val rowBg = if (alternate) White.copy(alpha = 0.04f) else androidx.compose.ui.graphics.Color.Transparent
  val compact = hourlyFitsTable()
  if (compact) {
    val columns = model.columns()
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
      modifier = Modifier
        .fillMaxWidth()
        .clip(HourlyRowShape)
        .background(rowBg)
        .padding(horizontal = 4.dp, vertical = 6.dp)
        .semantics(mergeDescendants = true) { contentDescription = row.spoken },
    ) {
      Text(
        row.hour,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = Dim,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(columns.hour),
      )
      WeatherKindIcon(row.kind, size = 20.dp, night = row.night)
      Text(
        row.temperature,
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
        color = White,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(columns.temperature),
      )
      Text(
        row.probability,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = PageBlue,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(columns.probability).testTag("hourly_probability_${row.timestampMillis}"),
      )
      Text(
        row.precipitation,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = Dim,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(columns.amount).testTag("hourly_amount_${row.timestampMillis}"),
      )
      Row(Modifier.width(columns.wind), verticalAlignment = Alignment.CenterVertically) {
        Text(
          row.wind,
          style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
          color = Dim,
          maxLines = 1,
          softWrap = false,
        )
        if (row.windDirectionDeg != null) {
          Spacer(Modifier.width(3.dp))
          FluidIcon(
            imageVector = FluidIcons.Navigation,
            contentDescription = null,
            tint = Faint,
            size = 12.dp,
            modifier = Modifier.rotate((row.windDirectionDeg + 180).toFloat()),
          )
        }
      }
      Text(
        row.humidity,
        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        color = Dim,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(columns.humidity),
      )
    }
  } else {
    // Al 140%..200% di fontScale: layout su due righe ariose per evitare collisioni e orari spezzati (ESITI #6).
    Column(
      verticalArrangement = Arrangement.spacedBy(4.dp),
      modifier = Modifier
        .fillMaxWidth()
        .clip(HourlyRowShape)
        .background(rowBg)
        .padding(horizontal = 8.dp, vertical = 8.dp)
        .semantics(mergeDescendants = true) { contentDescription = row.spoken },
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
      ) {
        Text(row.hour, style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"), color = Dim)
        WeatherKindIcon(row.kind, size = 22.dp, night = row.night)
        Text(row.temperature, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = White)
      }
      // Senza l'intestazione della tabella ogni numero porta il suo nome: un'icona, la sua unita' o la parola.
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
      ) {
        val units = rememberUnitFormatter()
        val style = MaterialTheme.typography.bodySmall
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          FluidIcon(FluidIcons.WaterDrop, contentDescription = null, tint = PageBlue, size = 14.dp)
          Text(row.probability, style = style, color = PageBlue, modifier = Modifier.testTag("hourly_probability_${row.timestampMillis}"))
        }
        Text("${row.precipitation} ${units.precipitationSymbol()}", style = style, color = Dim,
          modifier = Modifier.testTag("hourly_amount_${row.timestampMillis}"))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          FluidIcon(FluidIcons.Air, contentDescription = null, tint = Dim, size = 14.dp)
          Text(row.wind, style = style, color = Dim, softWrap = false)
          if (row.windDirectionDeg != null) {
            FluidIcon(
              imageVector = FluidIcons.Navigation,
              contentDescription = null,
              tint = Faint,
              size = 14.dp,
              modifier = Modifier.rotate((row.windDirectionDeg + 180).toFloat()),
            )
          }
        }
        if (row.humidity.isNotEmpty()) Text("${stringResource(R.string.hourly_humidity_short)} ${row.humidity}", style = style, color = Dim)
      }
    }
  }
}
