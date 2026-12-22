package dev.pampa.fluidweather.feature.appwidget

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.glance.text.FontWeight
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.feature.appwidget.R as WidgetR
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.WidgetSharedRainFormatter
import java.time.ZoneId
import java.util.Locale

/** Un modo di dire una frase sulla pioggia. */
internal data class RainPhrase(
  val text: String,
  /** «Probabile dalle 14:00» non dice di che cosa parla: davanti ci vuole questa goccia. Null se la frase si regge da sola. */
  @param:DrawableRes val drop: Int? = null,
  /** L'ora sola: accanto all'eta' dei dati si leggerebbe come una seconda ora. */
  val clockOnly: Boolean = false,
)

/**
 * La stessa frase in modi sempre piu' corti: la prima e' quella della Home, e in un widget si scrive la prima che ci sta
 * intera. Accorciando si perde il superfluo (la goccia dice gia' «pioggia»), poi quando, mai quanto e' certo: «Piove» si vede,
 * «Probabile» e «Pioggia 14:00» si prevedono, «Possibile» e «Forse» non si sa, «Asciutto» e «No» non piove.
 */
internal fun WidgetLine.phrases(
  resources: Resources,
  zone: ZoneId,
  locale: Locale,
  /** Dice se la finestra asciutta e' gia' cominciata; le altre frasi non la guardano. */
  nowMillis: Long = Long.MIN_VALUE,
): List<RainPhrase> {
  val clock = times.map { TimeFormats.time(it, zone, locale).replace(' ', NBSP) }.toTypedArray()
  // Andando a capo restano insieme «dalle 16:15», «4:15 PM» e «2 ore».
  fun words(@StringRes res: Int): String = clock.fold(resources.getString(res, *clock)) { text, time ->
    if (res in TimeOnItsOwn) text else text.replace(" $time", "$NBSP$time")
  }.replace(Regex("(?<=\\d) "), "$NBSP")
  fun say(@StringRes res: Int) = RainPhrase(words(res))
  fun likely(@StringRes res: Int) = RainPhrase(words(res), WidgetR.drawable.ic_drop_filled)
  fun unsure(@StringRes res: Int) = RainPhrase(words(res), WidgetR.drawable.ic_drop)
  val likelyNow = listOf(likely(R.string.widget_likely_now), likely(R.string.widget_likely), say(R.string.kind_rain))
  val possible = listOf(say(R.string.next_hours_uncertain), unsure(R.string.widget_possible), say(R.string.widget_rain_short_maybe))
  val notNow = listOf(say(R.string.widget_rain_not_now), say(R.string.widget_not_raining), say(R.string.widget_rain_short_no))
  val noData = listOf(
    say(R.string.widget_rain_no_data), unsure(R.string.widget_no_recent_data), unsure(R.string.widget_no_data), say(R.string.widget_no_data), RainPhrase("—"),
  )
  val dry = listOf(say(R.string.widget_dry), say(R.string.widget_rain_short_no))
  headline?.let { now ->
    val home = listOf(RainPhrase(WidgetSharedRainFormatter.headline(resources, now)))
    return when (now) {
      // Come il chip della Home: chi la vede dice «piove», i modelli dicono «probabile».
      BriefRainHeadline.WET, BriefRainHeadline.RADAR_WET -> listOf(say(R.string.chip_rain_now), say(R.string.widget_raining))
      BriefRainHeadline.MODEL_WET -> home + say(R.string.next_hours_rain_now) + likelyNow
      BriefRainHeadline.POSSIBLE -> home + possible
      BriefRainHeadline.CONFLICT, BriefRainHeadline.UNCERTAIN ->
        home + say(R.string.widget_rain_uncertain) + unsure(R.string.widget_uncertain) + say(R.string.widget_rain_short_maybe)
      BriefRainHeadline.DRY, BriefRainHeadline.MODEL_DRY, BriefRainHeadline.RADAR_NO_ECHO -> home + notNow
      BriefRainHeadline.UNAVAILABLE -> home + noData
    }
  }
  return when (res) {
    R.string.next_hours_rain_later, R.string.widget_rain_yes_at -> listOf(
      say(R.string.next_hours_rain_later), likely(R.string.widget_likely_from), likely(R.string.widget_likely_at), say(R.string.widget_rain_at),
      RainPhrase(clock[0], WidgetR.drawable.ic_drop_filled, clockOnly = true), likely(R.string.widget_likely), say(R.string.kind_rain),
    )
    R.string.next_hours_rain_now -> listOf(say(res)) + likelyNow
    R.string.next_hours_wet_until -> listOf(say(res), likely(R.string.widget_likely_until)) + likelyNow
    R.string.next_hours_all_wet -> listOf(say(res), say(R.string.widget_rain_two_hours), likely(R.string.widget_likely_two_hours)) + likelyNow
    R.string.next_hours_all_dry -> listOf(say(res), say(R.string.widget_dry_two_hours)) + dry
    R.string.next_hours_dry_until, R.string.widget_rain_no_until -> listOf(say(R.string.next_hours_dry_until)) + dry
    R.string.next_hours_dry_window, R.string.next_hours_dry_window_a11y ->
      listOf(say(R.string.next_hours_dry_window), say(R.string.widget_dry_between)) + if (times[0] <= nowMillis) {
        WidgetLine(R.string.next_hours_dry_until, listOf(times[1])).phrases(resources, zone, locale, nowMillis)
      } else {
        // Mai «Asciutto» senza l'ora: adesso non lo e'.
        listOf(say(R.string.widget_dry_from), say(R.string.widget_dry_at), say(R.string.widget_at_times))
      }
    R.string.next_hours_uncertain, R.string.widget_rain_maybe -> possible
    R.string.widget_rain_not_now -> notNow
    R.string.rain_quality_forecast_partial_dry ->
      listOf(say(res), say(R.string.widget_dry_partial), say(R.string.widget_partial_data), say(R.string.widget_rain_short_no))
    R.string.widget_rain_no_data, R.string.widget_rain_unknown -> noData
    R.string.widget_rain_brief_only -> listOf(say(res), say(R.string.widget_no_chart))
    else -> listOf(say(res))
  }
}

internal const val NBSP = '\u00A0'

/** «Probabile 16:15», «Asciutto 16:10–17:00»: qui l'ora puo' stare da sola nella riga sotto. */
private val TimeOnItsOwn = setOf(
  R.string.widget_likely_at, R.string.widget_rain_at, R.string.widget_dry_at, R.string.widget_dry_between, R.string.next_hours_dry_window,
)

/**
 * Nel 2×1 una frase sola: quella della Home, che dice quanto e' certo e fino a quando; se e' asciutto quella con l'ora, che non
 * invecchia come «per 2 ore». La finestra asciutta risponde a un'altra domanda: sta in [after].
 */
internal val CompactRainModel.answerLine: WidgetLine get() = detail?.takeIf { answer != RainAnswer.NO && after == null } ?: line

/** Quando smette di piovere: non ripete la risposta, e segue se c'e' posto. */
internal val CompactRainModel.after: WidgetLine? get() = detail?.takeIf { it.res == R.string.next_hours_dry_window }

/** Una frase che ha trovato il suo posto. */
internal data class FittedPhrase(val phrase: RainPhrase, val sp: Float, val lines: Int)

/** La goccia davanti a una scritta di [sp], e lo spazio che la segue. */
internal const val DROP_GAP = 3f
internal fun WidgetRuler.drop(sp: Float): Float = physical(sp) * 0.9f

/**
 * La prima delle frasi che sta intera in [room] dp, in non piu' di [rows] righe. Prima di passare alla frase piu' corta si
 * rimpicciolisce al piu' di un punto e mezzo, o col testo grande finche' si vede come col testo normale; se non basta per
 * nessuna si arriva agli 11 sp. Null se non ce ne sta nessuna.
 * [aged]: sotto c'e' l'eta' dei dati, e l'ora sola viene per ultima.
 */
internal fun WidgetRuler.fit(
  phrases: List<RainPhrase>,
  from: Float,
  weight: FontWeight,
  room: Float,
  /** La goccia c'e' gia', accanto alla frase. */
  dropShown: Boolean = false,
  aged: Boolean = false,
  rows: (Float) -> Int,
): FittedPhrase? = listOf(maxOf(minOf(from - 1.5f, asAtNormalScale(from)), WIDGET_LEAST_SP), WIDGET_LEAST_SP).distinct().firstNotNullOfOrNull { least ->
  phrases.sortedBy { aged && it.clockOnly }.firstNotNullOfOrNull { phrase ->
    steps(from, least).firstNotNullOfOrNull { sp ->
      val left = room - if (phrase.drop == null || dropShown) 0f else drop(sp) + DROP_GAP
      lines(phrase.text, sp, weight, left)?.takeIf { it <= rows(sp) }?.let { FittedPhrase(phrase, sp, it) }
    }
  }
}
