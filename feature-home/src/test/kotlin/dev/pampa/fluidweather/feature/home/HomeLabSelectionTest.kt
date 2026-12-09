package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.ui.HomeWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4a · Le pagine del Laboratorio dentro la Home: si aprono come le pagine delle tessere (foglio sul telefono,
 * pannello di destra sul tablet), cambiano posto con la rotazione come loro, e spariscono quando la funzione si spegne.
 */
class HomeLabSelectionTest {

  private val closed = HomeDetailState(sheet = null, pane = HomeDetailSelection.DefaultPane)

  @Test
  fun `col pannello solo una scheda del Laboratorio apre il suo foglio, coi due va a destra`() {
    val phone = HomeLabSelection.open(closed, HomeLabPage.ACTIVITIES, twoPane = false)
    assertEquals(HomeLabPage.ACTIVITIES, phone.labSheet)
    assertNull(phone.sheet)
    assertNull(phone.labPane)
    assertEquals(HomeWidget.HOURLY, phone.pane)

    val tablet = HomeLabSelection.open(closed, HomeLabPage.DIARY, twoPane = true)
    assertEquals(HomeLabPage.DIARY, tablet.labPane)
    assertNull(tablet.labSheet)
    assertNull(tablet.sheet)
    // La pagina della tessera resta ricordata sotto.
    assertEquals(HomeWidget.HOURLY, tablet.pane)
  }

  @Test
  fun `una tessera dopo una pagina del Laboratorio prende il suo posto, e viceversa`() {
    val lab = HomeLabSelection.open(closed, HomeLabPage.WELLBEING, twoPane = true)
    val widget = HomeDetailSelection.open(lab, HomeWidget.DAILY, twoPane = true)
    assertNull(widget.labPane)
    assertEquals(HomeWidget.DAILY, widget.pane)

    val sheet = HomeDetailSelection.open(closed, HomeWidget.SUN, twoPane = false)
    val labSheet = HomeLabSelection.open(sheet, HomeLabPage.YESTERDAY, twoPane = false)
    assertNull("un foglio solo alla volta", labSheet.sheet)
    assertEquals(HomeLabPage.YESTERDAY, labSheet.labSheet)
    val back = HomeDetailSelection.open(labSheet, HomeWidget.MOON, twoPane = false)
    assertNull(back.labSheet)
    assertEquals(HomeWidget.MOON, back.sheet)
  }

  @Test
  fun `chiudere il foglio chiude anche quello del Laboratorio`() {
    val open = HomeLabSelection.open(closed, HomeLabPage.DIARY, twoPane = false)
    val dismissed = HomeDetailSelection.dismiss(open)
    assertNull(dismissed.labSheet)
    assertNull(dismissed.sheet)
  }

  @Test
  fun `ruotando il foglio del Laboratorio diventa la pagina di destra, e tornando indietro nessun foglio si apre`() {
    val phone = HomeLabSelection.open(closed, HomeLabPage.ACTIVITIES, twoPane = false)
    val rotated = HomeDetailSelection.adapt(phone, twoPane = true)
    assertEquals(HomeLabPage.ACTIVITIES, rotated.labPane)
    assertNull(rotated.labSheet)
    assertNull(rotated.sheet)

    val back = HomeDetailSelection.adapt(rotated, twoPane = false)
    assertNull(back.labSheet)
    assertNull(back.sheet)
    // La pagina di destra resta ricordata per quando i pannelli tornano.
    assertEquals(HomeLabPage.ACTIVITIES, back.labPane)

    // Un foglio di tessera aperto ruotando copre la pagina del Laboratorio ricordata.
    val widgetSheet = HomeDetailSelection.open(back, HomeWidget.PRESSURE, twoPane = false)
    val again = HomeDetailSelection.adapt(widgetSheet, twoPane = true)
    assertEquals(HomeWidget.PRESSURE, again.pane)
    assertNull(again.labPane)
  }

  @Test
  fun `il cielo nel tempo non segue l'orario coperto da una pagina del Laboratorio`() {
    val tablet = HomeLabSelection.open(closed, HomeLabPage.WELLBEING, twoPane = true)
    assertEquals(HomeWidget.HOURLY, tablet.pane)
    assertFalse(HomeDetailSelection.hourlyVisible(tablet, twoPane = true))
    assertTrue(HomeDetailSelection.hourlyVisible(closed, twoPane = true))
  }

  @Test
  fun `spegnendo una funzione la sua pagina si chiude e a destra torna la pagina di prima`() {
    val sheet = HomeLabSelection.open(closed, HomeLabPage.DIARY, twoPane = false)
    assertNull(HomeLabSelection.restrictTo(sheet, setOf(HomeLabPage.ACTIVITIES)).labSheet)
    assertEquals(sheet, HomeLabSelection.restrictTo(sheet, setOf(HomeLabPage.DIARY)))

    val pane = HomeLabSelection.open(closed.copy(pane = HomeWidget.DAILY), HomeLabPage.YESTERDAY, twoPane = true)
    val off = HomeLabSelection.restrictTo(pane, emptySet())
    assertNull(off.labPane)
    assertEquals(HomeWidget.DAILY, off.pane)
  }

  @Test
  fun `gli id delle pagine del Laboratorio sono stabili e non si confondono con le tessere`() {
    HomeLabPage.entries.forEach { page ->
      assertEquals(page, HomeLabPage.of(page.id))
      assertNull("${page.id} non e' una tessera", HomeDetailSelection.sheetOf(page.id))
    }
    assertNull(HomeLabPage.of("hourly"))
    assertNull(HomeLabPage.of(null))
    assertEquals(HomeLabPage.entries.size, HomeLabPage.entries.map { it.id }.toSet().size)
  }
}
