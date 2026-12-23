package dev.pampa.fluidweather.feature.appwidget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.TemperatureColors
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.WidgetSharedRainFormatter
import java.io.File
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I widget si leggono a ogni taglia, col testo normale, grande e doppio, in italiano e in inglese: niente coi puntini
 * (salvo un nome di luogo che non sta nemmeno in tutta la riga), niente sotto gli 11 sp, e la temperatura non diventa mai
 * piu' piccola di com'e' col testo normale. Con `FLUIDWEATHER_SHOTS` salva i fogli da guardare.
 */
@RunWith(RobolectricTestRunner::class)
// Android 13: li' il testo doppio cresce davvero il doppio, anche nei titoli.
@Config(sdk = [33], qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetReadabilityTest {
  private val app: Context = RuntimeEnvironment.getApplication()
  private val zone = ZoneId.of("Europe/Rome")
  /** Mercoledi' 2 settembre 2026, le 15:40: la pioggia del campione comincia alle 16:15. */
  private val now = 1_788_356_400_000L
  private val place = "Castellammare di Stabia"

  private class Shown(val name: String, val size: DpSize, val root: View, val texts: List<TextView>)

  private val target = Intent(Intent.ACTION_VIEW).setComponent(ComponentName(app.packageName, "dev.pampa.fluidweather.MainActivity"))

  private fun context(locale: Locale, scale: Float): Context {
    // Come sul telefono: la virgola dei decimali la decide la lingua di sistema.
    Locale.setDefault(locale)
    return configured(app, locale, scale, Configuration.UI_MODE_NIGHT_NO)
  }

  private val language = Locale.getDefault()
  @After fun restore() = Locale.setDefault(language)

  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  private fun show(context: Context, name: String, size: DpSize, content: @Composable () -> Unit): Shown {
    val views = runBlocking { GlanceRemoteViews().compose(context, size, content = content).remoteViews }
    val host = FrameLayout(context)
    host.addView(views.apply(context, host))
    val density = context.resources.displayMetrics.density
    val (width, height) = (size.width.value * density).toInt() to (size.height.value * density).toInt()
    host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
    host.layout(0, 0, width, height)
    val texts = mutableListOf<TextView>()
    walk(host) { if (it is TextView && it.visibility == View.VISIBLE && it.text.isNotBlank()) texts += it }
    return Shown(name, size, host, texts)
  }

  /** Il meteo a tutte le sue taglie, fresco e vecchio, e la famiglia. */
  private fun everything(context: Context, style: WidgetStyle, stale: Boolean): List<Shown> {
    val at = if (stale) now + 5 * 3_600_000L else now
    val weather = WidgetShowcaseSample.models(place, now, zone).mapValues { (_, model) ->
      model.copy(temperatureC = -12.0, todayMinC = -14.0, todayMaxC = -8.0, usesHourlyForecast = stale, forecastAtMillis = if (stale) now else null,
        days = model.days.map { it.copy(minC = -14.0, maxC = -8.0) }, hours = model.hours.map { it.copy(temperatureC = -12.0) })
    }
    val surfaces = widgetFamilySurfaces(context, style, EngineSettings(), null, weather.getValue(AppWidgetTier.SMALL), AppWidgetTier.entries.toSet(), now, zone)
    val units = UnitFormatter(context.resources, UnitPreferences.METRIC, context.resources.configuration.locales[0])
    val family = WidgetFamilyShowcaseSample.models(place, now).let { it.copy(compactNow = it.compactNow.copy(temperatureC = -12.0)) }.let { if (stale) it.old() else it }
    val bundle = WidgetFamilyBundle(family, surfaces, UnitPreferences.METRIC, at, zone, 7L, target, zoneFallback = false)
    return AppWidgetSizes.ResponsiveSet.map { size ->
      show(context, "meteo", size) { WeatherWidgetContent(weather.getValue(tierFor(size)), units, at, target, surfaces.getValue(tierFor(size)), size) }
    } + WidgetFamilySizes.Rain.map { size -> show(context, "pioggia", size) { RainNextHourContent(bundle, size) } } +
      WidgetFamilySizes.Barometer.map { size -> show(context, "barometro", size) { BarometerContent(bundle, size) } } +
      WidgetFamilySizes.Now.map { size -> show(context, "adesso", size) { CompactNowContent(bundle, size) } } +
      WidgetFamilySizes.RainAnswer.map { size -> show(context, "pioggia sì o no", size) { CompactRainContent(bundle, size) } }
  }

  private fun WidgetFamilyModels.old() = copy(
    rain = rain.mapValues { it.value.copy(stale = true, ageMinutes = 95) }, compactRain = compactRain.copy(stale = true, ageMinutes = 95),
    compactNow = compactNow.copy(stale = true, ageMinutes = 95), barometer = barometer.copy(stale = true, ageMinutes = 95),
  )

  private fun problems(shown: Shown): List<String> {
    val metrics = shown.root.resources.displayMetrics
    val where = "${shown.name} ${shown.size.width.value.toInt()}x${shown.size.height.value.toInt()}"
    return shown.texts.flatMap { view ->
      val layout = view.layout
      val dots = (0 until layout.lineCount).any { layout.getEllipsisCount(it) > 0 }
      val whole = view.paint.measureText(view.text.toString())
      val drawn = (0 until layout.lineCount).maxOf(layout::getLineMax)
      val sp = view.textSize / metrics.scaledDensity
      listOfNotNull(
        // Un nome lungo puo' finire coi puntini solo se ha gia' tutta la riga.
        "tagliata".takeIf { dots && !(view.text.toString() == place && view.width >= shown.root.width * 0.5f && whole > view.width) },
        "in uno spazio troppo basso (${view.height} px per ${layout.height})".takeIf { layout.height > view.height + 1 },
        "esce dal widget".takeIf { !dots && drawn > view.width + 1 },
        "esce dal fondo".takeIf { bottomOf(shown.root, view) > shown.root.height + 1 },
        "piccola: $sp sp".takeIf { sp < 10.99f },
        "con l'ora spezzata".takeIf { (1 until layout.lineCount).any { line -> view.text.startsWith("PM", layout.getLineStart(line)) } },
      ).map { "$where: «${view.text}» $it" }
    }
  }

  private fun bottomOf(root: View, view: View): Int = generateSequence(view) { (it.parent as? View)?.takeIf { up -> up !== root } }.sumOf { it.top } + view.height

  private val languages = listOf(Locale.ITALY, Locale.US)
  private val scales = listOf(1f, 1.15f, 1.3f, 2f)

  @Test
  fun `a ogni taglia si legge tutto`() {
    val found = mutableListOf<String>()
    for (style in WidgetStyle.entries) for (locale in languages) for (scale in scales) for (stale in listOf(false, true)) {
      val shown = everything(context(locale, scale), style, stale)
      val name = "widget-${style.name.lowercase()}-${locale.language}-${(scale * 100).toInt()}${if (stale) "-vecchi" else ""}"
      shoot(name, shown)
      found += shown.flatMap(::problems).map { "$name · $it" }
    }
    assertEquals("Scritte che non si leggono intere", "", found.distinct().joinToString("\n"))
  }

  /** «10 PM», «11 PM», «12 AM»: le etichette piu' larghe, dove l'orologio e' a dodici ore. */
  @Test
  fun `le ore della sera si leggono intere e non si toccano`() {
    val found = mutableListOf<String>()
    val evening = java.time.LocalDate.of(2026, 9, 2).atTime(21, 10).atZone(zone).toInstant().toEpochMilli()
    for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) {
      val context = context(Locale.US, scale)
      val weather = WidgetShowcaseSample.models("Pisa", evening, zone)
      val surfaces = widgetFamilySurfaces(context, WidgetStyle.SKY, EngineSettings(), null, weather.getValue(AppWidgetTier.SMALL), AppWidgetTier.entries.toSet(), evening, zone)
      val units = UnitFormatter(context.resources, UnitPreferences.forCountry("US"), Locale.US)
      val shown = AppWidgetSizes.ResponsiveSet.map { size ->
        show(context, "meteo", size) { WeatherWidgetContent(weather.getValue(tierFor(size)), units, evening, target, surfaces.getValue(tierFor(size)), size) }
      }
      shoot("sera-us-${(scale * 100).toInt()}", shown)
      shown.forEach { widget ->
        found += problems(widget).map { "$scale · $it" }
        val hours = widget.texts.filter { Regex("\\d+\\s[AP]M").matches(it.text) }
        hours.zipWithNext { a, b ->
          fun edge(view: TextView, side: Int) = IntArray(2).also(view::getLocationInWindow)[0] + (view.width + side * view.layout.getLineWidth(0)) / 2f
          if (edge(b, -1) - edge(a, 1) < 3f * context.resources.displayMetrics.density) found += "$scale · ${widget.size}: «${a.text}» e «${b.text}» si toccano"
        }
      }
      // Dove c'e' posto le ore restano, anche col testo doppio.
      assertTrue("$scale", shown.any { widget -> widget.texts.any { it.text.endsWith("AM") } })
    }
    assertEquals("", found.distinct().joinToString("\n"))
  }

  @Test
  fun `col testo grande la temperatura non si rimpicciolisce`() {
    fun degrees(scale: Float) = everything(context(Locale.ITALY, scale), WidgetStyle.SKY, stale = false).filter { it.name in setOf("meteo", "adesso") }
      .associate { shown -> "${shown.name} ${shown.size}" to shown.texts.filter { it.text.startsWith("-12") }.maxOf { it.textSize } }
    val normal = degrees(1f)
    for (scale in listOf(1.15f, 1.3f, 1.6f, 2f)) {
      degrees(scale).forEach { (where, px) -> assertTrue("$where a $scale: $px px, al 100% ${normal.getValue(where)}", px >= normal.getValue(where) - 0.5f) }
    }
  }

  @Test
  fun `i giorni si distinguono`() {
    for (locale in languages) for (scale in scales) {
      val shown = everything(context(locale, scale), WidgetStyle.SKY, stale = false).single { it.name == "meteo" && it.size == AppWidgetSizes.Expanded }
      val names = (1L..5L).map { java.time.LocalDate.of(2026, 9, 2).plusDays(it).format(java.time.format.DateTimeFormatter.ofPattern("EEE", locale)) }
      val seen = shown.texts.map { it.text.toString() }.filter { it in names }
      assertTrue("$locale $scale: $seen", seen.size >= 2 && seen.distinct().size == seen.size)
    }
  }

  @Test
  fun `la barra di un giorno ha i colori dei suoi gradi`() {
    val context = context(Locale.ITALY, 1f)
    val size = AppWidgetSizes.Expanded
    val weather = WidgetShowcaseSample.models(place, now, zone).mapValues { (_, model) -> model.copy(days = model.days.map { it.copy(minC = -24.0, maxC = -20.0) }) }
    val surfaces = widgetFamilySurfaces(context, WidgetStyle.SKY, EngineSettings(), null, weather.getValue(AppWidgetTier.SMALL), AppWidgetTier.entries.toSet(), now, zone)
    val units = UnitFormatter(context.resources, UnitPreferences.METRIC, Locale.ITALY)
    val shown = show(context, "meteo", size) { WeatherWidgetContent(weather.getValue(tierFor(size)), units, now, target, surfaces.getValue(tierFor(size)), size) }
    val image = Bitmap.createBitmap(shown.root.width, shown.root.height, Bitmap.Config.ARGB_8888).also { shown.root.draw(Canvas(it)) }
    val cold = TemperatureColors.at(-22.25)
    fun near(argb: Int) = Color(argb).let { maxOf(abs(it.red - cold.red), abs(it.green - cold.green), abs(it.blue - cold.blue)) < 0.02f }
    val seen = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }.count(::near)
    assertTrue("punti del colore di 22 gradi sotto zero: $seen", seen > 100)
  }

  /** Coi colori che ha, dal gelo al caldo, e con ogni cielo di mezzogiorno dietro: almeno 3:1 con quello che ha subito sopra e subito sotto. */
  @Test
  fun `la barra di un giorno si stacca dal fondo`() {
    val context = context(Locale.ITALY, 1f)
    val noon = now - 160 * 60_000L
    val size = AppWidgetSizes.Expanded
    val units = UnitFormatter(context.resources, UnitPreferences.METRIC, Locale.ITALY)
    val ranges = listOf(-34.0 to -18.0, -12.0 to -2.0, 6.0 to 16.0, 24.0 to 34.0, 36.0 to 42.0)
    val poor = mutableListOf<String>()
    for (style in WidgetStyle.entries) for (kind in WeatherKind.entries) {
      val weather = WidgetShowcaseSample.models(place, noon, zone).mapValues { (_, model) ->
        model.copy(kind = kind, cloudCover = null, days = model.days.mapIndexed { i, day -> day.copy(minC = ranges[i].first, maxC = ranges[i].second) })
      }
      val model = weather.getValue(tierFor(size))
      val surface = when (style) {
        // Il cielo del widget meteo: quello di `widgetFamilySurfaces` e' piu' scuro.
        WidgetStyle.SKY -> WeatherWidgetSurface.PaintedSky(SkyScene.of(tierFor(size), model.skyKind, null, model.latitude, model.longitude, noon, zone))
        WidgetStyle.APP_THEME -> appThemeWidgetSurface(context, EngineSettings(), null)
      }
      val shown = show(context, "meteo", size) { WeatherWidgetContent(model, units, noon, target, surface, size) }
      shoot("barre-${style.name.lowercase()}-${kind.name.lowercase()}", listOf(shown))
      val image = Bitmap.createBitmap(shown.root.width, shown.root.height, Bitmap.Config.ARGB_8888).also { shown.root.draw(Canvas(it)) }
      for ((low, high) in ranges) {
        val (left, right) = listOf(low, high).map { degrees -> shown.texts.last { it.text.toString() == "${degrees.toInt()}°" } }
        fun start(view: View) = generateSequence(view) { (it.parent as? View)?.takeIf { up -> up !== shown.root } }.sumOf { it.left }
        val y = bottomOf(shown.root, left) - left.height / 2
        val scale = (low.toInt()..high.toInt()).map { TemperatureColors.at(it.toDouble()) }
        fun drawn(argb: Int) = Color(argb).let { seen -> scale.any { maxOf(abs(it.red - seen.red), abs(it.green - seen.green), abs(it.blue - seen.blue)) < 0.03f } }
        val seen = (start(left) + left.width until start(right)).filter { drawn(image.getPixel(it, y)) }.map { x ->
          val bar = Color(image.getPixel(x, y)).luminance() + 0.05f
          listOf(-1, 1).minOf { step ->
            val out = generateSequence(y) { it + step }.first { !drawn(image.getPixel(x, it)) }
            (0..1).maxOf { (Color(image.getPixel(x, out + it * step)).luminance() + 0.05f).let { back -> maxOf(bar, back) / minOf(bar, back) } }
          }
        }
        val name = "$style $kind ${low.toInt()}..${high.toInt()}°"
        assertTrue("$name: la barra non c'e'", seen.isNotEmpty())
        // Le punte tonde toccano il fondo di sbieco.
        val worst = seen.subList(seen.size / 3, seen.size - seen.size / 3).min()
        println("$name: $worst")
        if (worst < 3f) poor += "$name: $worst"
      }
    }
    assertEquals("Barre che si perdono nel fondo", "", poor.joinToString("\n"))
  }

  /** Quanto e' certa la pioggia di una risposta; [MIXED] se nelle due ore cambia, e la frase dice quando. */
  private enum class Sure { SEEN, LIKELY, POSSIBLE, DRY, UNKNOWN, MIXED }

  private class Answer(val name: String, val sure: Sure, val rain: Map<RainBarSpan, RainWidgetModel>, val compact: CompactRainModel)

  /** Tutto quello che i widget sanno rispondere sulla pioggia, col grafico e senza. */
  private val answers: List<Answer> by lazy {
    fun chart(name: String, sure: Sure, minutes: Int = 120, percent: (Int) -> Double): Answer {
      val timeline = NextHoursTimelineModel.of((0..minutes step 5).map { lead ->
        ShortRangeRainStep(now + lead * 60_000L, lead, percent(lead), null, null, ShortRangeSourceWeights(0.5, 0.0, 0.5), setOf(WeatherEvidenceType.MODEL))
      })
      return Answer(name, sure, RainBarSpan.entries.associateWith { RainWidgetModels.of(timeline, it, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now, now) },
        RainWidgetModels.compact(timeline, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now, now))
    }
    fun brief(name: String, sure: Sure, headline: BriefRainHeadline, hint: RainForecastHint = RainForecastHint.None) =
      Answer(name, sure, RainBarSpan.entries.associateWith { RainWidgetModels.of(null, it, hint, headline, now, now) }, RainWidgetModels.compact(null, hint, headline, now, now))
    listOf(
      chart("piu' tardi", Sure.LIKELY) { if (it < 35) 10.0 else 80.0 },
      chart("adesso", Sure.LIKELY) { if (it < 40) 80.0 else 40.0 },
      chart("fino a", Sure.LIKELY) { if (it < 40) 80.0 else 5.0 },
      chart("sempre", Sure.LIKELY) { 80.0 },
      chart("finestra asciutta", Sure.MIXED) { if (it in 30..75) 10.0 else 80.0 },
      chart("asciutto, poi forse", Sure.MIXED) { if (it < 55) 10.0 else 40.0 },
      chart("forse", Sure.POSSIBLE) { 40.0 },
      chart("asciutto", Sure.DRY) { 5.0 },
      chart("asciutto fino a", Sure.DRY, minutes = 60) { 5.0 },
      brief("prevista", Sure.LIKELY, BriefRainHeadline.MODEL_DRY, RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L)),
      brief("non prevista", Sure.DRY, BriefRainHeadline.MODEL_DRY, RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L)),
      brief("prevista a buchi", Sure.DRY, BriefRainHeadline.MODEL_DRY, RainForecastHint(RainForecastKind.DRY, null, null)),
      brief("vista", Sure.SEEN, BriefRainHeadline.RADAR_WET), brief("vista e prevista", Sure.SEEN, BriefRainHeadline.WET),
      brief("dai modelli", Sure.LIKELY, BriefRainHeadline.MODEL_WET), brief("possibile", Sure.POSSIBLE, BriefRainHeadline.POSSIBLE),
      brief("discordi", Sure.POSSIBLE, BriefRainHeadline.CONFLICT), brief("non si sa se", Sure.POSSIBLE, BriefRainHeadline.UNCERTAIN),
      brief("non piove", Sure.DRY, BriefRainHeadline.DRY), brief("senza dati", Sure.UNKNOWN, BriefRainHeadline.UNAVAILABLE),
    )
  }

  private fun rainWidgets(context: Context, surfaces: Map<AppWidgetTier, WeatherWidgetSurface>, answer: Answer, stale: Boolean): List<Shown> {
    val sample = WidgetFamilyShowcaseSample.models("Pisa", now).copy(rain = answer.rain, compactRain = answer.compact).let { if (stale) it.old() else it }
    val bundle = WidgetFamilyBundle(sample, surfaces, UnitPreferences.METRIC, now, zone, 7L, target)
    return WidgetFamilySizes.Rain.map { size -> show(context, "pioggia", size) { RainNextHourContent(bundle, size) } } +
      WidgetFamilySizes.RainAnswer.filter { it != WidgetFamilySizes.Tiny }.map { size -> show(context, "pioggia sì o no", size) { CompactRainContent(bundle, size) } }
  }

  @Test
  fun `ogni risposta sulla pioggia e' intera, dice quanto e' certa e non si ripete`() {
    val found = mutableListOf<String>()
    for (locale in languages) for (scale in scales) for (stale in listOf(false, true)) {
      val context = context(locale, scale)
      val name = "pioggia-${locale.language}-${(scale * 100).toInt()}${if (stale) "-vecchi" else ""}"
      val sky = AppWidgetModelBuilder.of(null, "Pisa", null, now, AppWidgetTier.SMALL, zone)
      val surfaces = widgetFamilySurfaces(context, WidgetStyle.SKY, EngineSettings(), null, sky, AppWidgetTier.entries.toSet(), now, zone)
      val shown = answers.associateWith { rainWidgets(context, surfaces, it, stale) }
      shoot(name, *shown.values.toTypedArray())
      shown.forEach { (answer, widgets) -> found += widgets.flatMap(::problems).map { "$name · ${answer.name} · $it" } }
      val dry = context.getString(R.string.widget_dry)
      val likely = context.getString(R.string.widget_likely)
      val chrome = setOf("Pisa", widgetAgeText(context.resources, 95), widgetAgeText(context.resources, 0))
      shown.values.first().indices.forEach { index ->
        val size = shown.values.first()[index].let { "${it.name} ${it.size.width.value.toInt()}x${it.size.height.value.toInt()}" }
        fun words(answer: Answer) = shown.getValue(answer)[index].texts.map { it.text.toString() }.filter { it !in chrome }
        // La stessa scritta non puo' voler dire due certezze diverse.
        for (one in answers) for (other in answers) if (one.sure < other.sure && other.sure != Sure.MIXED) {
          val same = words(one).firstOrNull() ?: continue
          if (same == words(other).firstOrNull()) found += "$name · $size: «$same» vale per «${one.name}» e per «${other.name}»"
        }
        // Fino al 130%, e nei widget larghi come sui telefoni anche al 200%, «probabile» e' scritto.
        val broad = shown.values.first()[index].size.width.value >= 150f
        if (scale < 2f || broad && !stale) answers.filter { it.sure == Sure.LIKELY }.forEach { answer ->
          val said = words(answer)
          // «Prevista adesso» e' la frase della Home per la pioggia dei soli modelli.
          val home = answer.rain.values.first().headline?.let { WidgetSharedRainFormatter.headline(context.resources, it) }
          // «Pioggia 16:15»: un'ora che deve ancora venire dice da sola che e' una previsione.
          val ahead = Regex("^${context.getString(R.string.kind_rain)}\\s\\d.*")
          if (said.none { it.contains(likely, ignoreCase = true) || it == home || ahead.matches(it) }) found += "$name · $size · ${answer.name}: $said non dice «$likely»"
        }
        words(answers.first { it.name == "finestra asciutta" }).filter { it == dry }.forEach { found += "$name · $size: dice «$it», e adesso piove" }
        // Nella striscia di 40 dp col testo doppio di righe ce ne sta una sola.
        if (stale && !(scale == 2f && shown.values.first()[index].size == WidgetFamilySizes.Strip)) shown.forEach { (answer, widgets) ->
          if (widgets[index].texts.none { it.text.toString() == widgetAgeText(context.resources, 95) }) found += "$name · $size · ${answer.name}: non dice quanto sono vecchi i dati"
        }
        // Vista dal radar: «piove» nel piccolo come nel grande.
        answers.filter { it.sure == Sure.SEEN }.forEach { answer ->
          if (words(answer).none { it.startsWith(context.getString(R.string.widget_raining)) }) found += "$name · $size · ${answer.name}: ${words(answer)} non dice che piove"
        }
        if (index >= WidgetFamilySizes.Rain.size) answers.forEach { answer ->
          val said = words(answer).flatMap { it.split(' ', '\u00A0', '–') }.filter { it.length > 4 || it == dry }
          said.groupBy { it.lowercase() }.filter { it.value.size > 1 }.keys.forEach { found += "$name · $size · ${answer.name}: ripete «$it»" }
        }
      }
    }
    assertEquals("Risposte sulla pioggia da rivedere", "", found.distinct().joinToString("\n"))
  }

  /** Un foglio coi widget in fila; ogni elenco comincia una riga nuova. */
  private fun shoot(name: String, vararg rows: List<Shown>) {
    val dir = System.getenv("FLUIDWEATHER_SHOTS")?.let(::File) ?: return
    val gap = 24
    val width = if (rows.size > 1) 2600 else 1700
    var x = gap
    var y = gap
    var row = 0
    val shown = rows.toList().flatten()
    val spots = shown.map {
      if (x + it.root.width + gap > width || rows.size > 1 && rows.any { line -> line.first() === it }) { x = gap; y += row + gap; row = 0 }
      (x to y).also { _ -> x += it.root.width + gap; row = maxOf(row, it.root.height) }
    }
    val image = Bitmap.createBitmap(width, y + row + gap, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image).apply { drawColor(0xFF8A94A3.toInt()) }
    shown.zip(spots).forEach { (widget, spot) ->
      canvas.save()
      canvas.translate(spot.first.toFloat(), spot.second.toFloat())
      canvas.clipRect(0, 0, widget.root.width, widget.root.height)
      widget.root.draw(canvas)
      canvas.restore()
    }
    File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }
}
