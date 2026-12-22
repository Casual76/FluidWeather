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
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.strings.UnitFormatter
import java.io.File
import java.time.ZoneId
import java.util.Locale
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
      val sp = view.textSize / metrics.scaledDensity
      listOfNotNull(
        // Un nome lungo puo' finire coi puntini solo se ha gia' tutta la riga.
        "tagliata".takeIf { dots && !(view.text.toString() == place && view.width >= shown.root.width * 0.5f && whole > view.width) },
        "in uno spazio troppo basso (${view.height} px per ${layout.height})".takeIf { layout.height > view.height + 1 },
        "esce dal widget".takeIf { !dots && whole > view.width + 1 && layout.lineCount == 1 },
        "esce dal fondo".takeIf { bottomOf(shown.root, view) > shown.root.height + 1 },
        "piccola: $sp sp".takeIf { sp < 10.99f },
      ).map { "$where: «${view.text}» $it" }
    }
  }

  private fun bottomOf(root: View, view: View): Int = generateSequence(view) { (it.parent as? View)?.takeIf { up -> up !== root } }.sumOf { it.top } + view.height

  private val languages = listOf(Locale.ITALY, Locale.US)
  private val scales = listOf(1f, 1.3f, 2f)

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

  private fun shoot(name: String, shown: List<Shown>) {
    val dir = System.getenv("FLUIDWEATHER_SHOTS")?.let(::File) ?: return
    val gap = 24
    val width = 1700
    var x = gap
    var y = gap
    var row = 0
    val spots = shown.map {
      if (x + it.root.width + gap > width) { x = gap; y += row + gap; row = 0 }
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
