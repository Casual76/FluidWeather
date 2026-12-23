package dev.pampa.fluidweather.feature.appwidget

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.XmlResourceParser
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.weather.RainForecastKind
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

/**
 * Ondata 2c-3 · La famiglia Widget 4.0 come la vede il launcher, con la grafica nativa di Robolectric su API 26/30/34:
 * le anteprime (`previewLayout`) alla taglia di serie in chiaro e scuro, italiano e inglese, carattere a 1 e 1,3× (solo
 * viste ammesse in RemoteViews, testi su una riga coi puntini, altezza naturale dentro la cella); i descrittori
 * `appwidget-provider` completi; il contrasto WCAG di barre e quadrante su ogni tema e accento dello stile «Tema app» e
 * sul cielo dipinto.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetFamilyPreviewAndThemeTest {

  private val remoteViewsSafeClasses = setOf(FrameLayout::class.java, LinearLayout::class.java, TextView::class.java, ImageView::class.java)

  /** Le quattro anteprime, ognuna alla taglia di serie del suo `targetCell`. */
  private val previews = listOf(
    Triple(R.layout.widget_rain_preview, 250f, 110f),
    Triple(R.layout.widget_barometer_preview, 110f, 110f),
    Triple(R.layout.widget_now_preview, 57f, 60f),
    Triple(R.layout.widget_rain_answer_preview, 110f, 40f),
  )

  @Test
  fun `le anteprime stanno nella taglia di serie in chiaro e scuro, in due lingue e col carattere grande`() {
    val app = RuntimeEnvironment.getApplication()
    for (locale in listOf(Locale.ENGLISH, Locale.ITALIAN)) {
      for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
        for (scale in listOf(1.0f, 1.3f)) {
          val themed = configured(app, locale, scale, night)
          val density = themed.resources.displayMetrics.density
          for ((layout, widthDp, heightDp) in previews) {
            val name = themed.resources.getResourceEntryName(layout)
            val widthPx = (widthDp * density).toInt()
            val heightPx = (heightDp * density).toInt()
            val applied = RemoteViews(themed.packageName, layout).apply(themed, FrameLayout(themed))
            val texts = mutableListOf<TextView>()
            walk(applied) { view ->
              assertTrue("$name: vista non ammessa ${view.javaClass.name}", remoteViewsSafeClasses.any { it.isAssignableFrom(view.javaClass) })
              assertFalse("$name: <View> nudo", view.javaClass == View::class.java)
              if (view is TextView) {
                texts += view
                assertEquals("$name: maxLines", 1, view.maxLines)
                assertEquals("$name: ellipsize", TextUtils.TruncateAt.END, view.ellipsize)
              }
            }
            assertTrue("$name: nessun testo", texts.isNotEmpty())
            applied.measure(
              View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
              View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            assertTrue(
              "$name: altezza naturale ${applied.measuredHeight}px > ${heightPx}px ($locale, $scale, notte=$night)",
              applied.measuredHeight <= heightPx,
            )
            assertNoCompressedText(name, applied, widthPx, heightPx)
          }
        }
      }
    }
  }

  @Test
  fun `ogni widget nuovo ha anteprima, immagine, descrizione, taglia di serie e ridimensionamento`() {
    val app = RuntimeEnvironment.getApplication()
    val expected = mapOf(
      R.xml.widget_rain_info to (4 to 2),
      R.xml.widget_barometer_info to (2 to 2),
      R.xml.widget_now_info to (1 to 1),
      R.xml.widget_rain_answer_info to (2 to 1),
    )
    for ((xml, cells) in expected) {
      val attributes = providerAttributes(app.resources.getXml(xml))
      val name = app.resources.getResourceEntryName(xml)
      for (key in listOf("previewLayout", "previewImage", "description", "initialLayout", "minWidth", "minHeight", "minResizeWidth", "minResizeHeight", "maxResizeWidth", "maxResizeHeight", "updatePeriodMillis")) {
        assertTrue("$name: manca android:$key", attributes.containsKey(key))
      }
      assertEquals("$name: targetCellWidth", cells.first.toString(), attributes["targetCellWidth"])
      assertEquals("$name: targetCellHeight", cells.second.toString(), attributes["targetCellHeight"])
      assertEquals("$name: resizeMode", 3, flags(attributes["resizeMode"]))
      assertEquals("$name: widgetCategory", 1, flags(attributes["widgetCategory"]))
    }
    for (drawable in listOf(
      R.drawable.widget_rain_preview_image, R.drawable.widget_barometer_preview_image, R.drawable.widget_now_preview_image,
      R.drawable.widget_rain_answer_preview_image, R.drawable.ic_drop_filled, R.drawable.ic_tile_rain,
      R.drawable.widget_rain_bars_preview, R.drawable.widget_gauge_preview,
    )) {
      assertNotNull(ContextCompat.getDrawable(app, drawable))
    }
    val initial = RemoteViews(app.packageName, R.layout.widget_family_initial).apply(app, FrameLayout(app))
    walk(initial) { assertFalse(it.javaClass == View::class.java) }
  }

  @Test
  fun `stile Tema app - barre, quadrante e testi leggibili su ogni tema e accento`() {
    val app = RuntimeEnvironment.getApplication()
    val accents = WeatherAccent.palettes.map { it.name } + listOf("#8C52D9", "#FF9500", "#34C759")
    val weather = WeatherAccent.presetFor(WeatherKind.CLEAR, DayPhase.DAY)
    for (mode in ThemeMode.entries) {
      for (accent in accents) {
        val settings = EngineSettings(themeMode = mode, accentMode = AccentMode.CUSTOM_PRESET, customAccentName = accent, amoledEnabled = mode == ThemeMode.AMOLED)
        val c = appThemeWidgetSurface(app, settings, weather).resolvedColors
        // Le barre bagnate e il valore del quadrante (rangeFill): contrasto grafico >= 3:1 sul fondo.
        assertTrue("barra giorno $mode/$accent", contrastRatio(c.dayRangeFill, c.dayBackground) >= 3.0)
        assertTrue("barra notte $mode/$accent", contrastRatio(c.nightRangeFill, c.nightBackground) >= 3.0)
        // Le barre asciutte e i testi secondari (onSurfaceVariant): almeno 3:1, come ogni segno che porta un dato.
        for (night in listOf(false, true)) {
          val scheme = resolveWidgetColorScheme(app, settings, weather, launcherIsDark = night)
          assertTrue("secondario $mode/$accent notte=$night", contrastRatio(scheme.onSurfaceVariant, scheme.background) >= 3.0)
          assertTrue("testo $mode/$accent notte=$night", contrastRatio(scheme.onSurface, scheme.background) >= 4.5)
        }
      }
    }
  }

  @Test
  fun `cielo dipinto - il bianco delle barre e dei testi si legge sul velo anche sopra un cielo bianco`() {
    // I veli di SkyScene (giorno sereno, nuvoloso, notte, in alto e in basso) col velo in piu' della famiglia, sopra il
    // caso peggiore: un cielo tutto bianco. Senza il velo in piu' il basso del sereno scendeva a 3,3:1 (2,9:1 il secondario).
    val veils = listOf(Color(0xE61B5288), Color(0xD93E78AD), Color(0xE6475E77), Color(0xD9647C92), Color(0xE60C2046), Color(0xD92C4770))
    val deepen = Color.Black.copy(alpha = FAMILY_SKY_DEEPEN)
    for (veil in veils) {
      val ground = deepen.compositeOver(veil.compositeOver(Color.White))
      assertTrue("testo bianco su $veil", contrastRatio(Color.White, ground) >= 4.5)
      val soft = Color.White.copy(alpha = 0.62f).compositeOver(ground)
      assertTrue("barra asciutta su $veil", contrastRatio(soft, ground) >= 3.0)
      val secondary = Color.White.copy(alpha = 0.85f).compositeOver(ground)
      assertTrue("testo secondario su $veil", contrastRatio(secondary, ground) >= 4.5)
    }
  }

  private fun assertNoCompressedText(name: String, root: View, widthPx: Int, heightPx: Int) {
    root.measure(
      View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, widthPx, heightPx)
    val texts = mutableListOf<TextView>()
    walk(root) { if (it is TextView && it.visibility == View.VISIBLE) texts += it }
    val laidOut = texts.associateWith { it.height to bottomIn(root, it) }
    for ((text, pair) in laidOut) {
      val (height, bottom) = pair
      text.measure(
        View.MeasureSpec.makeMeasureSpec(text.width.coerceAtLeast(1), View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
      )
      assertTrue("$name: «${text.text}» compresso ($height < ${text.measuredHeight}px)", height >= text.measuredHeight)
      assertTrue("$name: «${text.text}» esce dal fondo ($bottom > $heightPx)", bottom <= heightPx)
    }
  }

  private fun bottomIn(root: View, view: View): Int {
    var y = view.bottom
    var parent = view.parent
    while (parent is View && parent !== root) {
      y += parent.top
      parent = parent.parent
    }
    return y
  }

  /** I flag compilati arrivano come «0x3» o «3» secondo la piattaforma. */
  private fun flags(value: String?): Int? = value?.let { if (it.startsWith("0x")) it.substring(2).toInt(16) else it.toIntOrNull() }

  private fun providerAttributes(parser: XmlResourceParser): Map<String, String> {
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
      if (parser.eventType == XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
        return (0 until parser.attributeCount).associate { parser.getAttributeName(it) to parser.getAttributeValue(it) }
      }
    }
    return emptyMap()
  }
}

/**
 * Ondata 2c-3 · Il contenuto Glance **vero** dei quattro widget, composto in RemoteViews (come fa la vetrina) e applicato
 * come fa il launcher, a ogni taglia responsive, col carattere a 1 e 1,3×, nei due stili e in due lingue, coi dati
 * pieni, vecchi e assenti: ogni testo intero in altezza e dentro la cella, e una descrizione per TalkBack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidgetFamilyGlanceContentTest {

  private val now = 1_788_330_000_000L
  private val zone = ZoneId.of("Europe/Rome")

  private fun stale(models: WidgetFamilyModels) = models.copy(
    rain = models.rain.mapValues { it.value.copy(stale = true, ageMinutes = 95) },
    compactRain = models.compactRain.copy(stale = true, ageMinutes = 95),
    compactNow = models.compactNow.copy(stale = true, ageMinutes = 95),
    barometer = models.barometer.copy(stale = true, ageMinutes = 95),
  )

  private fun surfaces(context: Context, style: WidgetStyle): Map<AppWidgetTier, WeatherWidgetSurface> {
    val sky = AppWidgetModelBuilder.of(null, "Milano", null, now, AppWidgetTier.SMALL, zone)
    return widgetFamilySurfaces(context, style, EngineSettings(), null, sky, AppWidgetTier.entries.toSet(), now, zone)
  }

  /**
   * Le RemoteViews applicate come fa il launcher: dentro un contenitore (l'`AppWidgetHostView`) con la direzione della
   * configurazione, da cui il widget la eredita. Senza genitore una vista resta da sinistra a destra anche in ebraico.
   */
  @OptIn(ExperimentalGlanceRemoteViewsApi::class)
  private fun render(context: Context, size: DpSize, rtl: Boolean = false, content: @Composable () -> Unit): View {
    val views = runBlocking { GlanceRemoteViews().compose(context, size, content = content).remoteViews }
    val host = FrameLayout(context).apply {
      layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else context.resources.configuration.layoutDirection
    }
    // Si misura il contenitore, come il launcher: e' lui a risolvere la direzione per primo, e il widget la eredita.
    host.addView(views.apply(context, host))
    return host
  }

  private val widgets = listOf(
    WidgetCase("pioggia", WidgetFamilySizes.Rain) { b, s -> RainNextHourContent(b, s) },
    WidgetCase("barometro", WidgetFamilySizes.Barometer) { b, s -> BarometerContent(b, s) },
    WidgetCase("adesso", WidgetFamilySizes.Now) { b, s -> CompactNowContent(b, s) },
    WidgetCase("pioggia sì/no", WidgetFamilySizes.RainAnswer) { b, s -> CompactRainContent(b, s) },
  )

  private fun bundle(
    app: Context,
    models: WidgetFamilyModels,
    surfaces: Map<AppWidgetTier, WeatherWidgetSurface>,
    units: UnitPreferences = UnitPreferences.METRIC,
    zoneFallback: Boolean = false,
  ) = WidgetFamilyBundle(
    models = models,
    surfaces = surfaces,
    units = units,
    nowMillis = now,
    zone = zone,
    placeId = 7L,
    home = Intent(Intent.ACTION_VIEW).setComponent(ComponentName(app.packageName, "dev.pampa.fluidweather.MainActivity")),
    zoneFallback = zoneFallback,
  )

  /** Una taglia disegnata come dal launcher: i testi visibili, le descrizioni, e ogni testo intero e dentro la cella. */
  private class Rendered(val root: View, val texts: List<TextView>, val descriptions: List<String>, val violations: List<String>)

  private fun check(
    context: Context,
    case: WidgetCase,
    bundle: WidgetFamilyBundle,
    size: DpSize,
    where: String,
    rtl: Boolean = false,
  ): Rendered {
    val density = context.resources.displayMetrics.density
    val root = render(context, size, rtl) { case.content(bundle, size) }
    val widthPx = (size.width.value * density).toInt()
    val heightPx = (size.height.value * density).toInt()
    root.measure(
      View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, widthPx, heightPx)
    val texts = mutableListOf<TextView>()
    val descriptions = mutableListOf<String>()
    walk(root) { view ->
      if (view is TextView && view.visibility == View.VISIBLE && view.text.isNotEmpty()) texts += view
      view.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(descriptions::add)
    }
    val violations = mutableListOf<String>()
    if (texts.isEmpty() && case.name != "pioggia sì/no") violations += "$where: nessun testo"
    if (descriptions.none { it.length > 10 }) violations += "$where: nessuna descrizione per TalkBack"
    val laidOut = texts.associateWith { it.height to bottomOf(root, it) }
    for ((text, pair) in laidOut) {
      val (height, bottom) = pair
      text.measure(
        View.MeasureSpec.makeMeasureSpec(text.width.coerceAtLeast(1), View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
      )
      if (height + 1 < text.measuredHeight) violations += "$where: «${text.text}» compresso ($height < ${text.measuredHeight}px)"
      if (bottom > heightPx + 1) violations += "$where: «${text.text}» esce dal fondo ($bottom > $heightPx)"
    }
    // R2-5 · Un orario non finisce mai nei puntini: le parole intorno si possono tagliare, l'ora no.
    root.measure(
      View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
      View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, widthPx, heightPx)
    for (text in texts) {
      val full = text.text.toString()
      val time = TimePattern.find(full) ?: continue
      val visible = visibleText(text)
      if (time.range.last >= visible.length) violations += "$where: l'orario di «$full» finisce nei puntini («$visible»)"
    }
    return Rendered(root, texts, descriptions, violations)
  }

  @Test
  fun `ogni widget sta in ogni sua taglia col carattere grande e al 200 per cento, nei due stili, e si descrive a TalkBack`() {
    val app = RuntimeEnvironment.getApplication()
    val sample = WidgetFamilyShowcaseSample.models("Reggio nell'Emilia", now)
    val empty = WidgetFamily.models(WidgetFamilyInputs.empty(now, zone)).first
    // Senza barre, con la frase della previsione del brief (R2-5): la piu' lunga, con l'orario in fondo.
    val forecast = sample.copy(
      rain = RainBarSpan.entries.associateWith {
        RainWidgetModels.of(null, it, RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L), BriefRainHeadline.RADAR_NO_ECHO, now, now)
      },
      compactRain = RainWidgetModels.compact(null, RainForecastHint(RainForecastKind.DRY, null, now + 60 * 60_000L), BriefRainHeadline.RADAR_NO_ECHO, now, now),
    )
    val modelSets = listOf("pieni" to sample, "vecchi" to stale(sample), "assenti" to empty, "previsione" to forecast)
    val violations = mutableListOf<String>()
    for (style in WidgetStyle.entries) {
      val styleSurfaces = surfaces(app, style)
      for (locale in listOf(Locale.ITALIAN, Locale.ENGLISH)) {
        for (scale in listOf(1.0f, 1.3f, 2.0f)) {
          val context = configured(app, locale, scale, Configuration.UI_MODE_NIGHT_NO)
          for ((label, models) in modelSets) {
            if (scale == 1.0f && label != "pieni") continue
            val bundle = bundle(app, models, styleSurfaces)
            for (case in widgets) {
              for (size in case.sizes) {
                val where = "${case.name} $label ${size.width.value}x${size.height.value} $style $locale $scale"
                violations += check(context, case, bundle, size, where).violations
              }
            }
          }
        }
      }
    }
    assertTrue(violations.joinToString("\n", prefix = "${violations.size} violazioni:\n"), violations.isEmpty())
  }

  @Test
  fun `con una lingua da destra a sinistra le barre e gli orari si specchiano`() {
    // I layout di Glance chiedono la direzione «della lingua» (layoutDirection=locale), cioe' quella predefinita del
    // processo: su un telefono in ebraico e' l'ebraico. La prova gira con l'italiano (JAVA_TOOL_OPTIONS), e la cambia.
    val previous = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("he"))
    try {
      mirrored()
    } finally {
      Locale.setDefault(previous)
    }
  }

  private fun mirrored() {
    val app = RuntimeEnvironment.getApplication()
    val context = configured(app, Locale.forLanguageTag("he"), 1.0f, Configuration.UI_MODE_NIGHT_NO)
    val models = WidgetFamilyShowcaseSample.models("Haifa", now)
    val bars = models.rain.getValue(RainBarSpan.NEXT_TWO_HOURS).bars
    val locale = context.resources.configuration.locales[0]
    val first = dev.pampa.fluidweather.strings.TimeFormats.time(bars.first().timestampMillis, zone, locale)
    val last = dev.pampa.fluidweather.strings.TimeFormats.time(bars.first().timestampMillis + 120 * 60_000L, zone, locale)
    // Il launcher in una lingua da destra a sinistra: il contenitore del widget e' RTL, e il widget lo eredita.
    val rendered = check(context, widgets[0], bundle(app, models, surfaces(app, WidgetStyle.APP_THEME)), WidgetFamilySizes.Wide, "pioggia RTL", rtl = true)
    assertTrue(rendered.violations.joinToString("\n"), rendered.violations.isEmpty())
    val start = rendered.texts.single { it.text.toString() == first }
    val end = rendered.texts.single { it.text.toString() == last }
    assertTrue("in RTL l'adesso sta a destra (${xOf(rendered.root, start)} <= ${xOf(rendered.root, end)})", xOf(rendered.root, start) > xOf(rendered.root, end))
  }

  @Test
  fun `in pollici di mercurio, millimetri e Fahrenheit i numeri ci stanno e dicono l'unita'`() {
    val app = RuntimeEnvironment.getApplication()
    val models = WidgetFamilyShowcaseSample.models("Boston", now)
    val imperial = UnitPreferences(TemperatureUnit.FAHRENHEIT, WindUnit.MPH, PressureUnit.INHG, PrecipitationUnit.INCH, DistanceUnit.MILES)
    val mmHg = UnitPreferences.METRIC.copy(pressure = PressureUnit.MMHG)
    val violations = mutableListOf<String>()
    for ((units, symbol) in listOf(imperial to "inHg", mmHg to "mmHg")) {
      for (scale in listOf(1.0f, 1.3f)) {
        val context = configured(app, Locale.ENGLISH, scale, Configuration.UI_MODE_NIGHT_NO)
        val bundle = bundle(app, models, surfaces(app, WidgetStyle.SKY), units)
        for (size in WidgetFamilySizes.Barometer) {
          val rendered = check(context, widgets[1], bundle, size, "barometro $symbol $scale ${size.width.value}")
          violations += rendered.violations
          assertTrue("$symbol detto", rendered.descriptions.any { symbol in it })
        }
        val strip = check(context, widgets[2], bundle, WidgetFamilySizes.Strip, "adesso $symbol $scale")
        violations += strip.violations
        if (units == imperial) assertTrue("21 °C sono 70 °F", strip.texts.any { it.text.toString() == "70°" })
      }
    }
    val baro = check(configured(app, Locale.ENGLISH, 1f, Configuration.UI_MODE_NIGHT_NO), widgets[1], bundle(app, models, surfaces(app, WidgetStyle.SKY), imperial), WidgetFamilySizes.Square, "inHg")
    assertTrue(baro.texts.joinToString { it.text }, baro.texts.any { it.text.toString().startsWith("30.0") })
    assertTrue(violations.joinToString("\n"), violations.isEmpty())
  }

  @Test
  fun `quando gli orari sono nel fuso del telefono il widget lo dice`() {
    val app = RuntimeEnvironment.getApplication()
    val context = configured(app, Locale.ITALIAN, 1.0f, Configuration.UI_MODE_NIGHT_NO)
    val models = WidgetFamilyShowcaseSample.models("Milano", now)
    val note = context.getString(dev.pampa.fluidweather.strings.R.string.home_rain_zone_fallback, zone.id)
    val fallback = bundle(app, models, surfaces(app, WidgetStyle.SKY), zoneFallback = true)
    val tall = check(context, widgets[0], fallback, WidgetFamilySizes.WideTall, "pioggia fuso")
    assertTrue(tall.violations.joinToString("\n"), tall.violations.isEmpty())
    assertTrue("nota in vista", tall.texts.any { it.text.toString() == note })
    for (case in listOf(widgets[0], widgets[3])) {
      for (size in case.sizes) {
        val rendered = check(context, case, fallback, size, "${case.name} fuso")
        assertTrue("${case.name} ${size.width.value}x${size.height.value}: nota per TalkBack", rendered.descriptions.any { note in it })
      }
    }
    val local = check(context, widgets[0], bundle(app, models, surfaces(app, WidgetStyle.SKY)), WidgetFamilySizes.WideTall, "pioggia fuso giusto")
    assertTrue(local.descriptions.none { note in it })
  }

  /** Senza la quota del posto il numero puo' sbagliare di decine di hPa: chi lo guarda, o lo ascolta, deve saperlo. */
  @Test
  fun `il barometro che non sa la quota lo dice in ogni taglia`() {
    val app = RuntimeEnvironment.getApplication()
    val sample = WidgetFamilyShowcaseSample.models("Milano", now)
    val sensor = sample.barometer.copy(source = PressureSource.SENSOR, stale = false)
    for (locale in listOf(Locale.ITALIAN, Locale.ENGLISH)) for (scale in listOf(1f, 2f)) for (unknown in listOf(true, false)) {
      val context = configured(app, locale, scale, Configuration.UI_MODE_NIGHT_NO)
      val note = context.getString(dev.pampa.fluidweather.strings.R.string.widget_baro_source_no_altitude)
      val short = context.getString(dev.pampa.fluidweather.strings.R.string.widget_baro_no_altitude)
      val bundle = bundle(app, sample.copy(barometer = sensor.copy(altitudeUnknown = unknown)), surfaces(app, WidgetStyle.SKY))
      for (size in WidgetFamilySizes.Barometer) {
        val label = "$locale $scale ${size.width.value}"
        val rendered = check(context, widgets[1], bundle, size, "barometro $label")
        assertTrue(rendered.violations.joinToString("\n"), rendered.violations.isEmpty())
        assertEquals("$label: TalkBack", unknown, rendered.descriptions.any { note in it })
        // Col carattere grande le parole non ci stanno: il numero e' un «circa».
        assertEquals("$label: in vista", unknown, rendered.texts.any { it.text.toString().let { text -> text in listOf(note, short) || text.startsWith("≈") } })
      }
    }
  }

  private fun xOf(root: View, view: View): Int {
    var x = view.left
    var parent = view.parent
    while (parent is View && parent !== root) {
      x += parent.left
      parent = parent.parent
    }
    return x
  }

  private fun bottomOf(root: View, view: View): Int {
    var y = view.bottom
    var parent = view.parent
    while (parent is View && parent !== root) {
      y += parent.top
      parent = parent.parent
    }
    return y
  }
}

/** Un orario come lo scrive TimeFormats: «14:15», «2:15 PM». */
private val TimePattern = Regex("""\d{1,2}[:.]\d{2}""")

/** Il testo che si vede davvero: senza la parte che il layout ha messo nei puntini. */
private fun visibleText(text: TextView): String {
  val full = text.text.toString()
  val layout = text.layout ?: return if (text.width <= 0) "" else full
  for (line in 0 until layout.lineCount) {
    val count = layout.getEllipsisCount(line)
    if (count > 0) return full.substring(0, (layout.getLineStart(line) + layout.getEllipsisStart(line)).coerceIn(0, full.length))
  }
  return full.substring(0, layout.getLineEnd(layout.lineCount - 1).coerceIn(0, full.length))
}

/** Un widget da provare: il nome, le sue taglie responsive, il suo contenuto Glance. */
private data class WidgetCase(
  val name: String,
  val sizes: Set<DpSize>,
  val content: @Composable (WidgetFamilyBundle, DpSize) -> Unit,
)

internal fun configured(app: Context, locale: Locale, scale: Float, night: Int): Context {
  val config = Configuration(app.resources.configuration).apply {
    setLocale(locale)
    fontScale = scale
    uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
  }
  return app.createConfigurationContext(config)
}

internal fun walk(root: View, visit: (View) -> Unit) {
  visit(root)
  if (root is ViewGroup) for (i in 0 until root.childCount) walk(root.getChildAt(i), visit)
}
