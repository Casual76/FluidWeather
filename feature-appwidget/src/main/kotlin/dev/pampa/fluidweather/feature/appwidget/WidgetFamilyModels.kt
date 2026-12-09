package dev.pampa.fluidweather.feature.appwidget

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.PrecipitationState
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.LocalPrecipitationEvaluator
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.NextHoursOutlook
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.nowcast.cleaning.CleaningResult
import dev.pampa.fluidweather.nowcast.truth.RainWindows
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.strings.R
import kotlin.math.abs

// Ondata 2c-3 · I modelli puri della famiglia Widget 4.0: «Pioggia prossima ora», «Barometro», «Adesso» (1×1) e
// «Pioggia sì/no» (2×1). Niente Glance, niente Android, niente orologio globale: decidono qui, le composable scrivono.

/**
 * Una frase gia' scelta: la risorsa e gli istanti da scrivere come orari (le composable li formattano nel fuso giusto),
 * oppure la frase del brief di adesso ([headline]), la stessa che scrive la Home (`WidgetSharedRainFormatter`).
 */
data class WidgetLine(
  @param:StringRes val res: Int,
  val times: List<Long> = emptyList(),
  val headline: BriefRainHeadline? = null,
)

/**
 * Ondata 2c-3 · R1 · Cosa dice il brief della prossima ora (i suoi periodi previsti, `NextHoursRainPolicy`), per quando la
 * timeline a 5 minuti non si mostra: mancano i dati, o il brief la contraddice e la Home mostra la sua barra. Senza
 * questo il widget rispondeva con lo stato di adesso («niente pioggia in vista» con la pioggia prevista fra 25 minuti).
 */
data class RainForecastHint(
  val kind: RainForecastKind,
  /** Il primo istante con un periodo bagnato. */
  val firstWetAtMillis: Long?,
  /** Fin dove la previsione e' nota senza buchi da adesso; null con un buco proprio adesso. */
  val knownUntilMillis: Long?,
) {
  companion object {
    val None: RainForecastHint = RainForecastHint(RainForecastKind.NONE, null, null)

    fun of(brief: WeatherBrief?, nowMillis: Long): RainForecastHint {
      if (brief == null) return None
      val kind = NextHoursRainPolicy.forecast(brief, nowMillis).kind
      if (kind == RainForecastKind.NONE) return None
      val parts = NextHoursRainPolicy.timeline(brief, nowMillis)
      val firstWet = parts.firstOrNull { it.period?.state == PrecipitationState.WET }?.interval?.startMillis
      // R2-1 · L'evaluator scrive i periodi solo per i quarti d'ora interi da adesso in poi: il pezzo fino al prossimo
      // quarto e' sempre un buco, e non vuol dire «non so». Si salta (al piu' un quarto d'ora); un buco piu' lungo no.
      var knownUntil: Long? = null
      var index = 0
      while (index < parts.size && parts[index].period == null &&
        parts[index].interval.endMillis - nowMillis <= LocalPrecipitationEvaluator.QUARTER) index++
      while (index < parts.size && parts[index].period != null) {
        knownUntil = parts[index].interval.endMillis
        index++
      }
      return RainForecastHint(kind, firstWet, knownUntil)
    }
  }
}

/** I quattro widget della famiglia. */
enum class FamilyWidget { RAIN, BAROMETER, NOW, RAIN_ANSWER }

/**
 * Dove porta il tocco: i due della pioggia alla pagina della pioggia, il barometro a quella della pressione, «Adesso»
 * alla Home. Sempre sul posto che il widget mostra.
 */
internal fun familyTapTarget(widget: FamilyWidget): HomeWidget? = when (widget) {
  FamilyWidget.RAIN, FamilyWidget.RAIN_ANSWER -> HomeWidget.PRECIPITATION
  FamilyWidget.BAROMETER -> HomeWidget.PRESSURE
  FamilyWidget.NOW -> null
}

/**
 * L'ampiezza delle barre della pioggia: l'ora a passi di 5 minuti o le 2 ore a passi di 10. Dodici barre in tutti e due
 * i casi, ognuna per i suoi minuti (`[lead, lead + barMinutes)`): quante ne stanno in una cella senza diventare fili, e
 * divisibili in due gruppi da sei, perche' un contenitore di Glance 1.1.1 tiene al piu' dieci figli.
 */
enum class RainBarSpan(val horizonMinutes: Int, val barMinutes: Int) {
  NEXT_HOUR(60, 5),
  NEXT_TWO_HOURS(120, 10);

  companion object {
    /** Da qui in su (4×2 e oltre) c'e' posto per le due ore della Home; sotto, l'ora che conta di piu'. */
    const val WIDE_MIN_WIDTH_DP: Float = 220f

    fun forWidth(widthDp: Float): RainBarSpan = if (widthDp >= WIDE_MIN_WIDTH_DP) NEXT_TWO_HOURS else NEXT_HOUR
  }
}

/** Una barra: il passo piu' piovoso dentro i suoi minuti, e se tutta la barra sta nella finestra asciutta. */
data class RainBar(
  val leadMinutes: Int,
  val timestampMillis: Long,
  val probabilityPercent: Double,
  val rateMmPerHour: Double?,
  val state: NextHoursState,
  val inDryWindow: Boolean,
) {
  /** L'altezza (0..1) e' la probabilita', con un minimo: un passo asciutto e' un segno basso, non un buco. */
  val heightFraction: Float
    get() = (probabilityPercent / 100.0).toFloat().coerceIn(RainWidgetModels.MIN_BAR_FRACTION, 1f)
}

/** Il widget «Pioggia prossima ora» per un'ampiezza di barre. */
data class RainWidgetModel(
  val span: RainBarSpan,
  /** Vuote quando non c'e' una timeline da mostrare: allora parla solo [line]. */
  val bars: List<RainBar>,
  /** La frase in una riga: il riassunto della Home, o il brief, o «nessun dato». */
  val line: WidgetLine,
  /** La stessa frase per TalkBack (la finestra asciutta si dice «dalle… alle…»). */
  val spokenLine: WidgetLine,
  /** Il brief quando la timeline non c'e' (la frase allora e' sua). */
  val headline: BriefRainHeadline?,
  val dataAtMillis: Long?,
  val ageMinutes: Long?,
  /** I dati sono vecchi: l'eta' si scrive in vista, non solo per TalkBack. */
  val stale: Boolean,
) {
  val available: Boolean get() = bars.isNotEmpty()
}

/** La risposta in una parola del widget «Pioggia sì/no». */
enum class RainAnswer { YES, NO, MAYBE, UNKNOWN }

/** Il widget «Pioggia sì/no» (2×1): la risposta, l'orario che la accompagna, e la frase lunga quando c'e' posto. */
data class CompactRainModel(
  val answer: RainAnswer,
  /** YES: da quando (null = adesso). NO: fino a quando. */
  val atMillis: Long?,
  val line: WidgetLine,
  val detail: WidgetLine?,
  val ageMinutes: Long?,
  val stale: Boolean,
)

/** Il widget «Adesso» (1×1): temperatura e icona, con l'eta' quando i dati sono vecchi. */
data class CompactNowModel(
  val temperatureC: Double?,
  @param:DrawableRes val iconRes: Int,
  val kind: WeatherKind?,
  /** La temperatura viene dall'ora prevista e non da un'osservazione: lo si dice. */
  val forecastAtMillis: Long?,
  val ageMinutes: Long?,
  val stale: Boolean,
) {
  val isEmpty: Boolean get() = temperatureC == null && kind == null
}

/** Da dove viene la pressione: il sensore di questo telefono, o i provider (fuori casa, o senza barometro). */
enum class PressureSource { SENSOR, PROVIDERS }

/** Quanto cambia in tre ore, con le soglie della pagina Pressione (Zambretti 1,6 hPa, stazioni da polso 3 hPa). */
enum class PressureTendency { NORMAL, CHANGE, STORM }

/** Il verso della tendenza: sotto mezzo hPa in tre ore e' stabile. */
enum class PressureDirection { FALLING, STEADY, RISING }

/** Il widget «Barometro»: la pressione al livello del mare e la tendenza a 3 ore. */
data class BarometerWidgetModel(
  val source: PressureSource?,
  val pressureHpa: Double?,
  val delta3hHpa: Double?,
  val direction: PressureDirection?,
  val tendency: PressureTendency?,
  val observedAtMillis: Long?,
  val ageMinutes: Long?,
  val stale: Boolean,
) {
  val isEmpty: Boolean get() = pressureHpa == null

  companion object {
    /** L'arco del quadrante: copre quasi tutte le pressioni al livello del mare (record a parte). */
    val GaugeRange: ClosedFloatingPointRange<Float> = 960f..1050f
  }
}

/** I quattro modelli insieme, letti una volta dalla cache e condivisi da tutti i widget nuovi e dal riquadro rapido. */
data class WidgetFamilyModels(
  val placeName: String?,
  val rain: Map<RainBarSpan, RainWidgetModel>,
  val compactRain: CompactRainModel,
  val compactNow: CompactNowModel,
  val barometer: BarometerWidgetModel,
)

/** La pioggia dei widget: barre, frase, eta'. */
object RainWidgetModels {

  /** L'altezza minima di una barra (frazione della traccia). */
  const val MIN_BAR_FRACTION: Float = 0.08f

  /** Quante barre al piu': dodici, in due gruppi da sei (il tetto di dieci figli di un contenitore Glance). */
  const val BAR_COUNT: Int = 12

  /**
   * Da quanti minuti la pioggia dei prossimi minuti e' «vecchia» e si dichiara. Mezz'ora: una timeline a passi di 5
   * minuti calcolata su dati di un'ora fa e' gia' a meta' nel passato.
   */
  const val STALE_AFTER_MINUTES: Long = 30L

  /**
   * Le barre di [timeline] per [span]: per ogni barra il passo piu' piovoso dei suoi minuti (per la pioggia conta il
   * peggio), e la barra e' nella finestra asciutta solo se lo sono tutti i suoi passi. Si ferma dove finisce la
   * timeline: nessuna barra inventata.
   */
  fun bars(timeline: NextHoursTimeline, span: RainBarSpan): List<RainBar> {
    val window = timeline.dryWindow
    val bars = ArrayList<RainBar>(BAR_COUNT)
    var lead = 0
    while (lead < span.horizonMinutes) {
      val indices = timeline.steps.indices.filter { timeline.steps[it].leadMinutes in lead until lead + span.barMinutes }
      if (indices.isEmpty()) break
      val worst = indices.maxBy { timeline.steps[it].probabilityPercent }
      val step = timeline.steps[worst]
      bars += RainBar(
        leadMinutes = lead,
        timestampMillis = timeline.steps[indices.first()].timestampMillis,
        probabilityPercent = step.probabilityPercent,
        rateMmPerHour = indices.mapNotNull { timeline.steps[it].rateMmPerHour }.maxOrNull(),
        state = step.state,
        inDryWindow = window != null && indices.all { it in window },
      )
      lead += span.barMinutes
    }
    return bars
  }

  /**
   * La frase del riassunto, la stessa della Home (`NextHoursRainTimeline`): «per le prossime 2 ore» solo se i passi le
   * coprono davvero, altrimenti l'orizzonte vero.
   */
  fun summary(timeline: NextHoursTimeline): Pair<WidgetLine, WidgetLine> {
    val steps = timeline.steps
    val last = steps.last().timestampMillis
    fun same(line: WidgetLine) = line to line
    return when (timeline.outlook) {
      NextHoursOutlook.ALL_DRY -> same(
        if (timeline.coversFullHorizon) WidgetLine(R.string.next_hours_all_dry) else WidgetLine(R.string.next_hours_dry_until, listOf(last)),
      )
      NextHoursOutlook.ALL_WET -> same(
        if (timeline.coversFullHorizon) WidgetLine(R.string.next_hours_all_wet) else WidgetLine(R.string.next_hours_wet_until, listOf(last)),
      )
      NextHoursOutlook.UNCERTAIN -> same(WidgetLine(R.string.next_hours_uncertain))
      NextHoursOutlook.RAIN_NOW -> same(WidgetLine(R.string.next_hours_rain_now))
      NextHoursOutlook.RAIN_LATER -> same(
        WidgetLine(R.string.next_hours_rain_later, listOf(steps[timeline.firstWetIndex ?: 0].timestampMillis)),
      )
      NextHoursOutlook.DRY_WINDOW -> {
        val window = timeline.dryWindow!!
        val times = listOf(window.startMillis, window.endMillis)
        WidgetLine(R.string.next_hours_dry_window, times) to WidgetLine(R.string.next_hours_dry_window_a11y, times)
      }
    }
  }

  /**
   * Il modello del widget. [timeline] e' gia' passata dalla politica della Home (`NextHoursRainPolicy.shown`): se il
   * brief la contraddice qui arriva null, e allora parla il brief ([headline]), o «nessun dato».
   */
  fun of(
    timeline: NextHoursTimeline?,
    span: RainBarSpan,
    hint: RainForecastHint,
    headline: BriefRainHeadline,
    dataAtMillis: Long?,
    nowMillis: Long,
  ): RainWidgetModel {
    val age = widgetAgeMinutes(dataAtMillis, nowMillis)
    val stale = dataAtMillis != null && (age == null || age >= STALE_AFTER_MINUTES)
    if (timeline != null) {
      val (line, spoken) = summary(timeline)
      return RainWidgetModel(span, bars(timeline, span), line, spoken, null, dataAtMillis, age, stale)
    }
    // R1-3 · Timeline nascosta: parla la previsione del brief, come la barra della Home, prima dello stato di adesso; ma se
    // piove adesso (R2-1) parla il brief di adesso, e la previsione non lo scavalca.
    if (headline !in WetHeadlines) {
      forecastLine(hint, nowMillis)?.let { line ->
        return RainWidgetModel(span, emptyList(), line, line, null, dataAtMillis, age, stale)
      }
    }
    val fallback = if (headline == BriefRainHeadline.UNAVAILABLE) WidgetLine(R.string.widget_rain_no_data) else null
    return RainWidgetModel(
      span = span,
      bars = emptyList(),
      line = fallback ?: WidgetLine(R.string.widget_rain_brief_only),
      spokenLine = fallback ?: WidgetLine(R.string.widget_rain_brief_only),
      headline = headline.takeIf { it != BriefRainHeadline.UNAVAILABLE },
      dataAtMillis = dataAtMillis,
      ageMinutes = age,
      stale = stale,
    )
  }

  /** La risposta «sì/no» dalla stessa timeline: piove (e da quando), non piove (e fino a quando), forse, non si sa. */
  fun compact(
    timeline: NextHoursTimeline?,
    hint: RainForecastHint,
    headline: BriefRainHeadline,
    dataAtMillis: Long?,
    nowMillis: Long,
  ): CompactRainModel {
    val age = widgetAgeMinutes(dataAtMillis, nowMillis)
    val stale = dataAtMillis != null && (age == null || age >= STALE_AFTER_MINUTES)
    if (timeline == null) {
      // Timeline nascosta, nell'ordine: la pioggia osservata adesso (R2-1: «adesso» vince su «dalle 14:15» e su
      // «forse»); la pioggia prevista dal brief; l'incertezza di adesso; la previsione incerta; quella asciutta (fino a
      // dove arriva, o «nei periodi coperti» come la Home); infine lo stato di adesso, che dice «adesso», mai «in vista».
      val wetAt = hint.firstWetAtMillis
      val until = hint.knownUntilMillis
      val (answer, at, line) = when {
        headline in WetHeadlines -> Triple(RainAnswer.YES, null, WidgetLine(R.string.next_hours_rain_now))
        hint.kind == RainForecastKind.WET && (wetAt == null || wetAt <= nowMillis) ->
          Triple(RainAnswer.YES, null, WidgetLine(R.string.next_hours_rain_now))
        hint.kind == RainForecastKind.WET -> Triple(RainAnswer.YES, wetAt, WidgetLine(R.string.widget_rain_yes_at, listOf(wetAt!!)))
        headline in UnsureHeadlines -> Triple(RainAnswer.MAYBE, null, WidgetLine(0, headline = headline))
        hint.kind == RainForecastKind.UNCERTAIN -> Triple(RainAnswer.MAYBE, null, WidgetLine(R.string.widget_rain_maybe))
        hint.kind == RainForecastKind.DRY && until != null ->
          Triple(RainAnswer.NO, until, WidgetLine(R.string.widget_rain_no_until, listOf(until)))
        hint.kind == RainForecastKind.DRY -> Triple(RainAnswer.NO, null, WidgetLine(R.string.rain_quality_forecast_partial_dry))
        else -> nowAnswer(headline)
      }
      return CompactRainModel(answer, at, line, null, age, stale)
    }
    val steps = timeline.steps
    val firstWet = timeline.firstWetIndex
    val (answer, at) = when {
      firstWet == 0 -> RainAnswer.YES to null
      firstWet != null -> RainAnswer.YES to steps[firstWet].timestampMillis
      steps.all { it.state == NextHoursState.DRY } -> RainAnswer.NO to steps.last().timestampMillis
      else -> RainAnswer.MAYBE to null
    }
    val line = when (answer) {
      // La stessa frase della Home: dalla timeline futura la pioggia di adesso e' «probabile», non un fatto.
      RainAnswer.YES -> if (at == null) WidgetLine(R.string.next_hours_rain_now) else WidgetLine(R.string.widget_rain_yes_at, listOf(at))
      RainAnswer.NO -> WidgetLine(R.string.widget_rain_no_until, listOf(at!!))
      RainAnswer.MAYBE -> WidgetLine(R.string.widget_rain_maybe)
      RainAnswer.UNKNOWN -> WidgetLine(R.string.widget_rain_unknown)
    }
    return CompactRainModel(answer, at, line, summary(timeline).first, age, stale)
  }

  /** La frase della previsione del brief per il widget della pioggia, o null se il brief non ne ha una. */
  private fun forecastLine(hint: RainForecastHint, nowMillis: Long): WidgetLine? {
    val wetAt = hint.firstWetAtMillis
    val until = hint.knownUntilMillis
    return when {
      hint.kind == RainForecastKind.WET && (wetAt == null || wetAt <= nowMillis) -> WidgetLine(R.string.next_hours_rain_now)
      hint.kind == RainForecastKind.WET -> WidgetLine(R.string.next_hours_rain_later, listOf(wetAt!!))
      hint.kind == RainForecastKind.UNCERTAIN -> WidgetLine(R.string.next_hours_uncertain)
      hint.kind == RainForecastKind.DRY && until != null -> WidgetLine(R.string.next_hours_dry_until, listOf(until))
      hint.kind == RainForecastKind.DRY -> WidgetLine(R.string.rain_quality_forecast_partial_dry)
      else -> null
    }
  }

  /** Il brief dice che piove adesso. */
  private val WetHeadlines = setOf(BriefRainHeadline.WET, BriefRainHeadline.MODEL_WET, BriefRainHeadline.RADAR_WET)

  /** Il brief non sa dire se piove adesso. */
  private val UnsureHeadlines = setOf(BriefRainHeadline.UNCERTAIN, BriefRainHeadline.CONFLICT)

  /** Senza previsione: lo stato di adesso, con la frase del brief (bagnato, incerto) o «Non piove adesso». */
  private fun nowAnswer(headline: BriefRainHeadline): Triple<RainAnswer, Long?, WidgetLine> = when (headline) {
    BriefRainHeadline.WET, BriefRainHeadline.MODEL_WET, BriefRainHeadline.RADAR_WET ->
      Triple(RainAnswer.YES, null, WidgetLine(0, headline = headline))
    BriefRainHeadline.DRY, BriefRainHeadline.MODEL_DRY, BriefRainHeadline.RADAR_NO_ECHO ->
      Triple(RainAnswer.NO, null, WidgetLine(R.string.widget_rain_not_now))
    BriefRainHeadline.UNCERTAIN, BriefRainHeadline.CONFLICT -> Triple(RainAnswer.MAYBE, null, WidgetLine(0, headline = headline))
    BriefRainHeadline.UNAVAILABLE -> Triple(RainAnswer.UNKNOWN, null, WidgetLine(R.string.widget_rain_unknown))
  }
}

/** Il widget «Adesso»: lo stesso modello del widget di oggi nella taglia piccola, ridotto all'essenziale. */
object CompactNowModels {
  fun of(model: AppWidgetModel, nowMillis: Long): CompactNowModel {
    val age = widgetAgeMinutes(model.dataAtMillis, nowMillis)
    return CompactNowModel(
      temperatureC = model.temperatureC?.takeIf { it.isFinite() },
      iconRes = model.iconRes,
      kind = model.kind,
      forecastAtMillis = model.forecastAtMillis.takeIf { model.usesHourlyForecast },
      ageMinutes = age,
      // La stessa soglia del widget di oggi (90 minuti): un'eta' ignota e' vecchia.
      stale = !model.isEmpty && (age == null || age * 60_000L >= DataAge.STALE_AFTER_MILLIS),
    )
  }
}

/** Il barometro dei widget, con gli stessi conti della pagina Pressione. */
object BarometerWidgetModels {

  /** Sotto questo cambio in tre ore la pressione e' stabile. */
  const val STEADY_HPA: Double = 0.5

  /** La soglia di Zambretti: un cambio di tempo in vista. */
  const val CHANGE_HPA: Double = 1.6

  /** La soglia delle stazioni da polso: aria di tempesta. */
  const val STORM_HPA: Double = 3.0

  /** Quanto lontano da «tre ore fa» si accetta un punto per la differenza (come la pagina Pressione). */
  private const val THREE_HOURS_TOLERANCE_MILLIS: Long = 45 * 60_000L

  fun tendency(delta3hHpa: Double): PressureTendency = when {
    abs(delta3hHpa) >= STORM_HPA -> PressureTendency.STORM
    abs(delta3hHpa) >= CHANGE_HPA -> PressureTendency.CHANGE
    else -> PressureTendency.NORMAL
  }

  fun direction(delta3hHpa: Double): PressureDirection = when {
    delta3hHpa <= -STEADY_HPA -> PressureDirection.FALLING
    delta3hHpa >= STEADY_HPA -> PressureDirection.RISING
    else -> PressureDirection.STEADY
  }

  /** Dal barometro di qui: il livello filtrato al livello del mare e la differenza col punto di tre ore prima. */
  fun fromSensor(cleaning: CleaningResult?, nowMillis: Long): BarometerWidgetModel? {
    val latest = cleaning?.latest ?: return null
    if (!latest.levelHpa.isFinite()) return null
    val target = latest.timestampMillis - 3 * 3_600_000L
    val before = cleaning.filtered
      .minByOrNull { abs(it.timestampMillis - target) }
      ?.takeIf { abs(it.timestampMillis - target) <= THREE_HOURS_TOLERANCE_MILLIS && it.levelHpa.isFinite() }
    val delta = before?.let { latest.levelHpa - it.levelHpa }
    return model(PressureSource.SENSOR, latest.levelHpa, delta, latest.timestampMillis, nowMillis)
  }

  /** Dai provider: l'ora fusa piu' vicina ad adesso e quella di tre ore prima, se l'istantanea le ha tutte e due. */
  fun fromProviders(hours: List<FusedHour>, fetchedAtMillis: Long?, nowMillis: Long): BarometerWidgetModel? {
    fun pressureNear(at: Long, tolerance: Long): Double? = hours
      .filter { abs(it.timestampMillis - at) <= tolerance }
      .minByOrNull { abs(it.timestampMillis - at) }
      ?.values?.get(FusionVariables.PRESSURE_MSL)?.value?.takeIf { it.isFinite() }
    val now = pressureNear(nowMillis, 90 * 60_000L) ?: return null
    val before = pressureNear(nowMillis - 3 * 3_600_000L, THREE_HOURS_TOLERANCE_MILLIS)
    return model(PressureSource.PROVIDERS, now, before?.let { now - it }, fetchedAtMillis, nowMillis)
  }

  /** Il sensore dove vale (la posizione del telefono, con un barometro), altrimenti i provider; mai i due mescolati. */
  fun of(
    barometerApplies: Boolean,
    cleaning: CleaningResult?,
    hours: List<FusedHour>,
    fetchedAtMillis: Long?,
    nowMillis: Long,
  ): BarometerWidgetModel {
    val sensor = if (barometerApplies) fromSensor(cleaning, nowMillis) else null
    val providers = fromProviders(hours, fetchedAtMillis, nowMillis)
    return when {
      sensor != null && !sensor.stale -> sensor
      // R1 · Un barometro fermo da oltre novanta minuti lascia il posto ai provider freschi; la fonte cambia e si dice.
      sensor != null && providers != null && !providers.stale -> providers
      sensor != null -> sensor
      providers != null -> providers
      else -> BarometerWidgetModel(null, null, null, null, null, null, null, false)
    }
  }

  private fun model(source: PressureSource, pressure: Double, delta: Double?, observedAt: Long?, nowMillis: Long): BarometerWidgetModel {
    val age = widgetAgeMinutes(observedAt, nowMillis)
    return BarometerWidgetModel(
      source = source,
      pressureHpa = pressure,
      delta3hHpa = delta,
      direction = delta?.let(::direction),
      tendency = delta?.let(::tendency),
      observedAtMillis = observedAt,
      ageMinutes = age,
      stale = age == null || age * 60_000L >= DataAge.STALE_AFTER_MILLIS,
    )
  }
}

/**
 * Il verdetto del barometro per la fusione dei widget, dall'ultimo salvato nello storico. Il widget non fa girare il
 * modello: rilegge quello che il ciclo ha scritto, e solo se e' recente (mezz'ora) e indipendente. Le bande non sono
 * nello storico: la probabilita' fa da banda, e la fusione non le usa.
 */
object WidgetVerdicts {
  const val MAX_AGE_MILLIS: Long = 30 * 60_000L

  fun of(record: NowcastVerdictRecord?, nowMillis: Long): NowcastVerdict? {
    if (record == null || record.variant != NowcastVerdictRecord.VARIANT_INDEPENDENT) return null
    if (nowMillis - record.timestampMillis !in 0..MAX_AGE_MILLIS) return null
    val level = AlertLevel.entries.firstOrNull { it.name == record.level } ?: return null
    fun window(label: String, p: Double) = p.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
      ?.let { WindowVerdict(label, it, it, it, emptyList()) }
    val windows = listOfNotNull(
      window(RainWindows.ZERO_ONE.label, record.probability01),
      window(RainWindows.ONE_THREE.label, record.probability13),
      window(RainWindows.THREE_SIX.label, record.probability36),
    )
    return NowcastVerdict(windows, level).takeIf { windows.isNotEmpty() }
  }
}
