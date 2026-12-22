package dev.pampa.fluidweather.core.ui

import dev.pampa.fluidweather.core.model.Place
import org.junit.Assert.*
import org.junit.Test

class WidgetPlaceTargetTest {
  private val saved = Place(42, "Saved", null, 44.0, 11.0)
  @Test fun savedIdentityMustExistInRepository() {
    assertEquals(42L, WidgetPlaceTarget.resolve(42, listOf(Place.gps(), saved)))
    assertEquals(Place.GPS_ID, WidgetPlaceTarget.resolve(42, listOf(Place.gps())))
    assertEquals(Place.GPS_ID, WidgetPlaceTarget.resolve(Long.MAX_VALUE, emptyList()))
  }
  /** I luoghi Pampa hanno il numero negativo, che nell'indirizzo di una scheda di Aria non puo' avere il segno. */
  @Test fun aPampaPlaceOpensFromBothItsNumbers() {
    val casa = Place(-27677101141097583L, "Casa", null, 43.77, 11.25)
    assertEquals(casa.id, WidgetPlaceTarget.resolve(casa.id, listOf(saved, casa)))
    assertEquals(casa.id, WidgetPlaceTarget.resolve(Place.linkId(casa.id), listOf(saved, casa)))
    assertTrue(Place.linkId(casa.id) > 0)
    assertEquals("il numero vero vince", 42L, WidgetPlaceTarget.resolve(Place.linkId(saved.id), listOf(saved.copy(id = 42L or Long.MIN_VALUE), saved)))
  }
  @Test fun explicitGpsAndLegacyHaveDifferentMeaning() {
    assertEquals(Place.GPS_ID, WidgetPlaceTarget.resolve(Place.GPS_ID, listOf(saved)))
    assertNull(WidgetPlaceTarget.resolve(null, listOf(saved)))
  }
}
