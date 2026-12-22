package dev.pampa.fluidweather.feature.appwidget

import android.os.Build
import dev.pampa.fluidweather.core.model.BriefRainHeadline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainForecastKind
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.core.weather.ShortRangeSourceWeights
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-3 · Il riquadro «Pioggia» delle Impostazioni rapide: dice la stessa cosa del widget «Pioggia sì/no», e' acceso
 * solo quando piove o pioverà, dichiara l'eta' dei dati vecchi, e prima di Android 10 (niente sottotitolo) mette la
 * risposta al posto del titolo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it")
class RainQuickTileTest {

  private val now = 1_788_330_000_000L
  private val zone = ZoneId.of("Europe/Rome")
  private val locale = Locale.ITALIAN

  private fun timeline(probability: (Int) -> Double) = NextHoursTimelineModel.of(
    (0..120 step 5).map { lead ->
      ShortRangeRainStep(now + lead * 60_000L, lead, probability(lead), null, null, ShortRangeSourceWeights(0.0, 0.0, 1.0), emptySet())
    },
  )

  @Test
  fun `pioggia in arrivo - acceso, con l'orario nel sottotitolo`() {
    val resources = RuntimeEnvironment.getApplication().resources
    val model = RainWidgetModels.compact(timeline { if (it < 35) 10.0 else 70.0 }, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now, now)
    val content = RainTileContents.of(resources, model, zone, locale, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    assertEquals("Pioggia", content.label)
    assertEquals("Probabile dalle 08:55", content.subtitle)
    assertTrue(content.active)
    // Prima di Android 10 la risposta e' da sola, e dice di che cosa parla.
    assertEquals("Pioggia probabile dalle 08:55", RainTileContents.of(resources, model, zone, locale, sdk = Build.VERSION_CODES.P).label)
    assertTrue(content.spoken.startsWith("Pioggia. Probabile dalle 08:55"))
  }

  @Test
  fun `asciutto - spento, e coi dati vecchi l'eta' si dice`() {
    val resources = RuntimeEnvironment.getApplication().resources
    val model = RainWidgetModels.compact(timeline { 5.0 }, RainForecastHint.None, BriefRainHeadline.MODEL_DRY, now - 95 * 60_000L, now)
    val content = RainTileContents.of(resources, model, zone, locale, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    assertFalse(content.active)
    assertEquals("Asciutto fino alle 10:20 · 1 h fa", content.subtitle)
    assertTrue(content.spoken.endsWith("Aggiornato 1 h fa"))
  }

  @Test
  fun `a timeline nascosta il riquadro segue la previsione del brief, e non dice mai niente pioggia in vista da adesso`() {
    val resources = RuntimeEnvironment.getApplication().resources
    val wet = RainWidgetModels.compact(
      null,
      RainForecastHint(RainForecastKind.WET, now + 25 * 60_000L, now + 60 * 60_000L),
      BriefRainHeadline.RADAR_NO_ECHO,
      now,
      now,
    )
    val content = RainTileContents.of(resources, wet, zone, locale, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    assertTrue(content.active)
    assertEquals("Probabile dalle 08:45", content.subtitle)
    val dryNow = RainWidgetModels.compact(null, RainForecastHint.None, BriefRainHeadline.RADAR_NO_ECHO, now, now)
    val dry = RainTileContents.of(resources, dryNow, zone, locale, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    assertFalse(dry.active)
    assertEquals("Non piove adesso", dry.subtitle)
    val radarWet = RainWidgetModels.compact(null, RainForecastHint.None, BriefRainHeadline.RADAR_WET, now, now)
    // Vista dal radar o solo prevista: le parole del chip della Home.
    assertEquals("Piove adesso", RainTileContents.of(resources, radarWet, zone, locale).subtitle)
    val modelWet = RainWidgetModels.compact(null, RainForecastHint.None, BriefRainHeadline.MODEL_WET, now, now)
    assertEquals("Probabile adesso", RainTileContents.of(resources, modelWet, zone, locale).subtitle)
    val maybe = RainWidgetModels.compact(timeline { 40.0 }, RainForecastHint.None, BriefRainHeadline.POSSIBLE, now, now)
    assertEquals("Possibile", RainTileContents.of(resources, maybe, zone, locale).subtitle)
  }

  @Test
  fun `senza dati invita ad aprire l'app, e prima di Android 10 la risposta prende il titolo`() {
    val resources = RuntimeEnvironment.getApplication().resources
    val unknown = RainWidgetModels.compact(null, RainForecastHint.None, BriefRainHeadline.UNAVAILABLE, null, now)
    val q = RainTileContents.of(resources, unknown, zone, locale, sdk = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    assertEquals("Apri l'app", q.subtitle)
    assertFalse(q.active)
    val p = RainTileContents.of(resources, unknown, zone, locale, sdk = Build.VERSION_CODES.P)
    assertEquals("Apri l'app", p.label)
    assertNull(p.subtitle)
  }
}
