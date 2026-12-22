package dev.pampa.fluidweather.feature.appwidget

import android.content.res.Configuration
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.WidgetStyle
import dev.pampa.fluidweather.core.ui.WeatherAccent
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppWidgetPreviewAndThemeTest {

  private val remoteViewsSafeClasses = setOf(
    FrameLayout::class.java,
    LinearLayout::class.java,
    TextView::class.java,
    ImageView::class.java,
  )

  @Test
  fun previewLayoutFitsMinimum110dpCellInDayNightEnItAndEnlargedFontWithOnlyRemoteViewsClasses() {
    val app = RuntimeEnvironment.getApplication()
    val locales = listOf(Locale.ENGLISH, Locale.ITALIAN)
    val nightModes = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)
    val fontScales = listOf(1.0f, 1.3f)

    for (locale in locales) {
      for (nightMode in nightModes) {
        for (scale in fontScales) {
          val config = Configuration(app.resources.configuration).apply {
            setLocale(locale)
            fontScale = scale
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
          }
          val themed = app.createConfigurationContext(config)
          val density = themed.resources.displayMetrics.density
          val sizePx = (110f * density).toInt()

          // 1. Inflazione XML + RemoteViews.apply (stesso percorso del launcher).
          assertNotNull(LayoutInflater.from(themed).inflate(R.layout.appwidget_preview, null))
          val applied = RemoteViews(themed.packageName, R.layout.appwidget_preview)
            .apply(themed, FrameLayout(themed))
          assertNotNull(applied)

          // 2. Verifica classi RemoteViews-safe e maxLines/ellipsize.
          val textViews = mutableListOf<TextView>()
          walkViews(applied) { view ->
            assertTrue(
              "Vista non ammessa in RemoteViews: ${view.javaClass.name}",
              remoteViewsSafeClasses.any { it.isAssignableFrom(view.javaClass) },
            )
            assertFalse("Tag <View> nudo vietato in RemoteViews", view.javaClass == View::class.java)
            if (view is TextView) {
              textViews += view
              assertEquals("Ogni TextView della preview deve avere maxLines=1", 1, view.maxLines)
              assertEquals(
                "Ogni TextView della preview deve troncare con ellissi finale",
                TextUtils.TruncateAt.END,
                view.ellipsize,
              )
            }
          }
          assertEquals(4, textViews.size)

          // 3a. Altezza NATURALE (UNSPECIFIED): nessuna riga puo' venire compressa in 110x110 dp.
          applied.measure(
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
          )
          val naturalHeight = applied.measuredHeight
          val naturalHeights = textViews.associate { it.id to it.measuredHeight }
          assertTrue(
            "Altezza naturale della preview supera 110dp (natural=${naturalHeight}px > ${sizePx}px, heights=${textViews.map { "${it.text}=${it.measuredHeight}px" }}, locale=$locale, fontScale=$scale)",
            naturalHeight <= sizePx,
          )

          // 3b. Layout vincolato a 110x110 dp: ogni TextView conserva tutta la propria altezza naturale.
          applied.measure(
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY),
          )
          applied.layout(0, 0, sizePx, sizePx)
          val maxBottom = sizePx - applied.paddingBottom
          for (tv in textViews) {
            val expectedH = naturalHeights.getValue(tv.id)
            assertTrue(
              "Riga compressa (${tv.text}): height=${tv.height}px < natural=${expectedH}px (locale=$locale, fontScale=$scale)",
              tv.height >= expectedH && expectedH > 0,
            )
            assertTrue(
              "Riga fuori dal fondo (${tv.text}): bottom=${tv.bottom}px > $maxBottom px",
              tv.bottom <= maxBottom,
            )
          }
          val tempView = applied.findViewById<TextView>(R.id.preview_temp)
          assertNotNull(tempView)
          assertTrue("La temperatura deve ricevere quasi tutta la larghezza della cella", tempView.width >= sizePx * 3 / 4)
        }
      }
    }
  }

  @Test
  fun initialLayoutAndPreviewImageAndShapeMasksLoadOnApi26Through34() {
    val app = RuntimeEnvironment.getApplication()
    val applied = RemoteViews(app.packageName, R.layout.appwidget_initial)
      .apply(app, FrameLayout(app))
    assertNotNull(applied)
    walkViews(applied) { view ->
      assertFalse("Tag <View> vietato in appwidget_initial", view.javaClass == View::class.java)
      if (view is TextView) {
        assertEquals(1, view.maxLines)
        assertEquals(TextUtils.TruncateAt.END, view.ellipsize)
      }
    }
    assertNotNull(ContextCompat.getDrawable(app, R.drawable.appwidget_preview_image))
    assertNotNull(ContextCompat.getDrawable(app, R.drawable.widget_badge_circle))
    assertNotNull(ContextCompat.getDrawable(app, R.drawable.widget_pill_mask))
  }

  @Test
  fun appThemeMeetsContrastAcrossAllThemesAndPresetsIncludingLegacyHex() {
    val app = RuntimeEnvironment.getApplication()
    val presetsToCheck = WeatherAccent.palettes.map { it.name } + listOf("#8C52D9", "#FF9500", "#34C759")
    val weatherAccent = WeatherAccent.presetFor(WeatherKind.CLEAR, DayPhase.DAY)

    for (mode in ThemeMode.entries) {
      for (accentName in presetsToCheck) {
        val settings = EngineSettings(
          themeMode = mode,
          accentMode = AccentMode.CUSTOM_PRESET,
          customAccentName = accentName,
          amoledEnabled = mode == ThemeMode.AMOLED,
        )
        val surface = appThemeWidgetSurface(app, settings, weatherAccent)
        val c = surface.resolvedColors

        // Contrasto testo primario >= 4.5:1 su entrambi i lati.
        assertTrue(
          "Testo giorno illeggibile per $mode/$accentName",
          contrastRatio(c.dayOnSurface, c.dayBackground) >= 4.5,
        )
        assertTrue(
          "Testo notte illeggibile per $mode/$accentName",
          contrastRatio(c.nightOnSurface, c.nightBackground) >= 4.5,
        )
        // Contrasto badge icone >= 4.5:1 contro TUTTI i colori chiave dei vettori meteo (incluso sole giallo e pioggia).
        IconHighlightSamples.forEach { sample ->
          assertTrue(
            "Badge giorno sotto 4.5:1 per $mode/$accentName",
            contrastRatio(sample, c.dayIconBadge) >= 4.5,
          )
          assertTrue(
            "Badge notte sotto 4.5:1 per $mode/$accentName",
            contrastRatio(sample, c.nightIconBadge) >= 4.5,
          )
        }
        // Contrasto barra temperatura >= 3.0:1 contro traccia e sfondo.
        assertTrue(
          "Barra giorno sotto 3:1 contro traccia per $mode/$accentName",
          contrastRatio(c.dayRangeFill, c.dayRangeTrack) >= 3.0,
        )
        assertTrue(
          "Barra notte sotto 3:1 contro traccia per $mode/$accentName",
          contrastRatio(c.nightRangeFill, c.nightRangeTrack) >= 3.0,
        )
      }
    }

    // Verifica che SYSTEM distingua davvero giorno e notte mentre DARK/LIGHT restano fissi.
    val systemSurface = appThemeWidgetSurface(app, EngineSettings(themeMode = ThemeMode.SYSTEM), weatherAccent)
    assertNotEquals(systemSurface.resolvedColors.dayBackground, systemSurface.resolvedColors.nightBackground)
    val darkSurface = appThemeWidgetSurface(app, EngineSettings(themeMode = ThemeMode.DARK), weatherAccent)
    assertEquals(darkSurface.resolvedColors.dayBackground, darkSurface.resolvedColors.nightBackground)
    val amoledSurface = appThemeWidgetSurface(app, EngineSettings(themeMode = ThemeMode.AMOLED, amoledEnabled = true), weatherAccent)
    assertEquals(0xFF000000.toInt(), amoledSurface.resolvedColors.dayBackground.value.shr(32).toInt())
  }

  @Test
  fun legacyAmethystHexResolvesIdenticallyToAmethystPreset() {
    val app = RuntimeEnvironment.getApplication()
    val byName = appThemeWidgetSurface(
      app,
      EngineSettings(themeMode = ThemeMode.LIGHT, accentMode = AccentMode.CUSTOM_PRESET, customAccentName = "amethyst"),
    )
    val byHex = appThemeWidgetSurface(
      app,
      EngineSettings(themeMode = ThemeMode.LIGHT, accentMode = AccentMode.CUSTOM_PRESET, customAccentName = "#8C52D9"),
    )
    assertEquals(byName.resolvedColors, byHex.resolvedColors)
  }

  @Test
  fun responsiveBucketMatchesLauncherSelectionForShowcaseSizes() {
    assertEquals(AppWidgetSizes.Small, AppWidgetSizes.responsiveBucketFor(DpSize(158.dp, 158.dp)))
    assertEquals(AppWidgetTier.SMALL, tierFor(AppWidgetSizes.responsiveBucketFor(DpSize(158.dp, 158.dp))))

    // 338x158 nella vetrina deve usare lo stesso bucket Medium (250x110) scelto dal launcher.
    assertEquals(AppWidgetSizes.Medium, AppWidgetSizes.responsiveBucketFor(DpSize(338.dp, 158.dp)))
    assertEquals(AppWidgetTier.MEDIUM, tierFor(AppWidgetSizes.responsiveBucketFor(DpSize(338.dp, 158.dp))))

    assertEquals(AppWidgetSizes.Expanded, AppWidgetSizes.responsiveBucketFor(DpSize(338.dp, 354.dp)))
    assertEquals(AppWidgetTier.LARGE, tierFor(AppWidgetSizes.responsiveBucketFor(DpSize(338.dp, 354.dp))))

    // AOSP RemoteViews.findBestSize a 500x340 sceglie Wide (350x180, distanza 219.3) e non Expanded (250x340, distanza 250.0).
    assertEquals(AppWidgetSizes.Wide, AppWidgetSizes.responsiveBucketFor(DpSize(500.dp, 340.dp)))
    // Regola AOSP/Glance 1.1.1: ceil(lato) + 1 > dichiarato -> 249.4 e 249.5 scelgono Medium (250x110), 249.0 sceglie Small.
    assertEquals(AppWidgetSizes.Medium, AppWidgetSizes.responsiveBucketFor(DpSize(249.5.dp, 150.dp)))
    assertEquals(AppWidgetSizes.Medium, AppWidgetSizes.responsiveBucketFor(DpSize(249.4.dp, 150.dp)))
    assertEquals(AppWidgetSizes.Small, AppWidgetSizes.responsiveBucketFor(DpSize(249.0.dp, 150.dp)))
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun revisionCollectorSurvivesWipeCancellationAndAppliesSubsequentUpdates() = runTest {
    val revisions = MutableStateFlow(0L)
    val received = mutableListOf<String>()
    var calls = 0
    val job = launch {
      collectWidgetRevisions(
        revisions = revisions,
        startRevision = 0L,
        build = {
          calls++
          if (calls <= 3) throw CancellationException("Weather request invalidated by data wipe")
          "bundle-$calls"
        },
        onBundle = { received += it },
      )
    }
    advanceUntilIdle()
    // Rev 1: tutti e 3 i tentativi vengono invalidati da wipe — il collettore resta vivo!
    revisions.value = 1L
    advanceUntilIdle()
    assertTrue(received.isEmpty())
    assertTrue("Il collettore della sessione attiva non deve morire su wipe", job.isActive)

    // Rev 2: il dato post-wipe riesce e aggiorna lo stato della sessione.
    revisions.value = 2L
    advanceUntilIdle()
    assertEquals(listOf("bundle-4"), received)
    job.cancel()
  }

  @Test
  fun refreshBusDoesNotDropFirstChangeAcrossMultipleActiveSessions() {
    AppWidgetRefreshBus.resetForTesting()
    val sky = AppWidgetRenderKey.of(WidgetStyle.SKY, EngineSettings(), null, UnitPreferences.METRIC)
    val themed = AppWidgetRenderKey.of(WidgetStyle.APP_THEME, EngineSettings(), null, UnitPreferences.METRIC)

    // Scenario multi-sessione: la sessione A registra gia' SKY e B registra APP_THEME prima
    // della prima emissione di combine -> onObserved(null, APP_THEME) emette comunque per allineare A!
    assertFalse(AppWidgetRefreshBus.recordRendered("widget-A", sky))
    assertFalse(AppWidgetRefreshBus.recordRendered("widget-B", themed))
    assertTrue(AppWidgetRefreshBus.onObserved(previous = null, key = themed))

    // Se una sessione termina con SKY dopo che combine ha gia' osservato APP_THEME, invalida una volta sola.
    val revBefore = AppWidgetRefreshBus.revision.value
    assertTrue(AppWidgetRefreshBus.recordRendered("widget-A", sky))
    assertEquals(revBefore + 1L, AppWidgetRefreshBus.revision.value)
    assertFalse(AppWidgetRefreshBus.recordRendered("widget-A", sky))

    // Il render riallineato registra APP_THEME: nessuna invalidazione ulteriore.
    assertFalse(AppWidgetRefreshBus.recordRendered("widget-A", themed))
    // Emissione duplicata dello stesso key non emette; un vero cambio si'.
    assertFalse(AppWidgetRefreshBus.onObserved(previous = themed, key = themed))
    assertTrue(AppWidgetRefreshBus.onObserved(previous = themed, key = sky))
    AppWidgetRefreshBus.resetForTesting()
  }

  @Test
  fun renderKeyFiltersThemeChangesInSkyModeAndKeepsThemInAppThemeMode() {
    val light = EngineSettings(themeMode = ThemeMode.LIGHT)
    val dark = EngineSettings(themeMode = ThemeMode.DARK)
    val accent = WeatherAccent.presetFor(WeatherKind.RAIN, DayPhase.DAY)

    assertEquals(
      AppWidgetRenderKey.of(WidgetStyle.SKY, light, accent, UnitPreferences.METRIC),
      AppWidgetRenderKey.of(WidgetStyle.SKY, dark, null, UnitPreferences.METRIC),
    )
    assertNotEquals(
      AppWidgetRenderKey.of(WidgetStyle.APP_THEME, light, accent, UnitPreferences.METRIC),
      AppWidgetRenderKey.of(WidgetStyle.APP_THEME, dark, accent, UnitPreferences.METRIC),
    )
    assertNotEquals(
      AppWidgetRenderKey.of(WidgetStyle.SKY, light, accent, UnitPreferences.METRIC),
      AppWidgetRenderKey.of(WidgetStyle.APP_THEME, light, accent, UnitPreferences.METRIC),
    )
  }

  @Test
  fun showcaseSampleProducesPopulatedModelsForAllTiers() {
    val models = WidgetShowcaseSample.models("Milano", nowMillis = 1_781_517_600_000L, zone = java.time.ZoneId.of("Europe/Rome"))
    assertEquals(AppWidgetTier.entries.toSet(), models.keys)
    models.values.forEach { assertFalse(it.isEmpty) }
    val large = models.getValue(AppWidgetTier.LARGE)
    assertEquals(6, large.hours.size)
    assertEquals(5, large.days.size)
  }

  private fun walkViews(root: View, visit: (View) -> Unit) {
    visit(root)
    if (root is ViewGroup) {
      for (i in 0 until root.childCount) {
        walkViews(root.getChildAt(i), visit)
      }
    }
  }
}
