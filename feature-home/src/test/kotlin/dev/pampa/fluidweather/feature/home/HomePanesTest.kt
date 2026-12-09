package dev.pampa.fluidweather.feature.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidPaneRole
import dev.pampa.fluidweather.core.ui.HomeWidget
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-3 · La Home sul tablet: quando ci sono due pannelli (solo sopra la larghezza «expanded» dell'engine, e solo
 * se il dettaglio resta leggibile), quanto sono larghi, e cosa succede alla pagina scelta ruotando, in split-screen e
 * ridimensionando la finestra di DeX. Il telefono e le finestre strette restano a un pannello.
 */
class HomePanesTest {

  @Test
  fun `telefono, tablet in verticale e finestre strette restano a un pannello`() {
    for (width in listOf(320, 360, 411, 600, 800, 840, 999)) {
      val panes = HomePaneLayout.of(width.dp)
      assertFalse("$width dp", panes.twoPane)
      assertEquals(width.dp, panes.homeWidth)
      assertEquals(0.dp, panes.detailWidth)
    }
    assertFalse(HomePaneLayout.of(0.dp).twoPane)
    assertFalse(HomePaneLayout.of(Float.NaN.dp).twoPane)
  }

  @Test
  fun `Tab S9 in orizzontale - due pannelli, la Home a sinistra e il dettaglio largo`() {
    val panes = HomePaneLayout.of(1280.dp)
    assertTrue(panes.twoPane)
    assertEquals(listOf(FluidPaneRole.Side, FluidPaneRole.Detail), panes.layout.panes)
    assertEquals(512.dp, panes.homeWidth)
    assertEquals(768.dp, panes.detailWidth)
    // Nessun posto fantasma largo zero: la Home non ha un elenco separato dal dettaglio.
    assertFalse(panes.layout.splits)
    assertFalse(panes.layout.showRail)
    // Nel pannello la griglia resta quella del telefono: due colonne.
    assertEquals(2, HomeWidget.columnsFor(panes.homeWidth.value - 28f))
  }

  @Test
  fun `da 1000 dp in su due pannelli, la Home fra 400 e 520 dp, il dettaglio mai sotto 480`() {
    val edge = HomePaneLayout.of(1000.dp)
    assertTrue(edge.twoPane)
    assertEquals(400.dp, edge.homeWidth)
    assertEquals(600.dp, edge.detailWidth)
    val dex = HomePaneLayout.of(1920.dp)
    assertEquals(520.dp, dex.homeWidth)
    assertEquals(1400.dp, dex.detailWidth)
    for (width in 1000..2560 step 37) {
      val panes = HomePaneLayout.of(width.dp)
      assertTrue(panes.twoPane)
      assertTrue(panes.homeWidth in HomePaneLayout.HomeMin..HomePaneLayout.HomeMax)
      assertTrue(panes.detailWidth >= HomePaneLayout.DetailMin)
      assertEquals(width.toFloat(), (panes.homeWidth + panes.detailWidth).value, 0.01f)
    }
  }

  @Test
  fun `un tocco apre il foglio col pannello solo e cambia la pagina coi due`() {
    val start = HomeDetailState(sheet = null, pane = HomeDetailSelection.DefaultPane)
    assertEquals(HomeWidget.HOURLY, start.pane)
    val phone = HomeDetailSelection.open(start, HomeWidget.SUN, twoPane = false)
    assertEquals(HomeWidget.SUN, phone.sheet)
    assertEquals(HomeWidget.HOURLY, phone.pane)
    val tablet = HomeDetailSelection.open(start, HomeWidget.SUN, twoPane = true)
    assertNull(tablet.sheet)
    assertEquals(HomeWidget.SUN, tablet.pane)
    assertEquals(HomeDetailState(null, HomeWidget.HOURLY), HomeDetailSelection.dismiss(phone))
  }

  @Test
  fun `ruotando il foglio aperto diventa la pagina di destra, e tornando indietro nessun foglio si apre da solo`() {
    val sheetOpen = HomeDetailState(sheet = HomeWidget.MOON, pane = HomeWidget.HOURLY)
    val landscape = HomeDetailSelection.adapt(sheetOpen, twoPane = true)
    assertEquals(HomeDetailState(null, HomeWidget.MOON), landscape)
    val portrait = HomeDetailSelection.adapt(landscape, twoPane = false)
    assertEquals(landscape, portrait)
    // Gia' a posto: niente da cambiare.
    assertEquals(landscape, HomeDetailSelection.adapt(landscape, twoPane = true))
  }

  @Test
  fun `il cielo nel tempo segue l'orario dove si vede davvero`() {
    val hourlyPane = HomeDetailState(null, HomeWidget.HOURLY)
    assertTrue(HomeDetailSelection.hourlyVisible(hourlyPane, twoPane = true))
    assertFalse(HomeDetailSelection.hourlyVisible(hourlyPane, twoPane = false))
    assertTrue(HomeDetailSelection.hourlyVisible(HomeDetailState(HomeWidget.HOURLY, HomeWidget.SUN), twoPane = false))
    assertFalse(HomeDetailSelection.hourlyVisible(HomeDetailState(HomeWidget.HOURLY, HomeWidget.SUN), twoPane = true))
  }

  @Test
  fun `gli id salvati tornano pagine, e un id ignoto torna alla pagina di serie`() {
    // Il salvataggio vero e' rememberSaveable degli id in HomeShell: qui la lettura che lo ripristina.
    for (widget in HomeWidget.entries) {
      assertEquals(widget, HomeDetailSelection.paneOf(widget.id))
      assertEquals(widget, HomeDetailSelection.sheetOf(widget.id))
    }
    assertEquals(HomeWidget.HOURLY, HomeDetailSelection.paneOf("widget-di-domani"))
    assertEquals(HomeWidget.HOURLY, HomeDetailSelection.paneOf(null))
    assertNull(HomeDetailSelection.sheetOf("widget-di-domani"))
    assertNull(HomeDetailSelection.sheetOf(null))
  }

  @Test
  fun `il vetro del pannello di destra tiene il testo bianco leggibile anche sopra un cielo bianco`() {
    for (sky in listOf(Color.White, Color(0xFFFFE9A8), Color(0xFF9FC6F0), Color.Black)) {
      val glass = DetailPaneTint.overlay.compositeOver(sky)
      assertTrue("vetro su $sky", contrast(Color.White, glass) >= 4.5)
      val fallback = DetailPaneTint.fallback.compositeOver(sky)
      assertTrue("ripiego su $sky", contrast(Color.White, fallback) >= 4.5)
    }
  }

  private fun luminance(c: Color): Double {
    fun ch(v: Float) = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    return 0.2126 * ch(c.red) + 0.7152 * ch(c.green) + 0.0722 * ch(c.blue)
  }

  private fun contrast(a: Color, b: Color): Double {
    val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
    return (hi + 0.05) / (lo + 0.05)
  }
}
