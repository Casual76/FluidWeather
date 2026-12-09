package dev.pampa.fluidweather.core.ai.data

import dev.pampa.fluidweather.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4b · La logica vera di `PlaceResolver.resolveCoordinates`, usata dalle tappe del viaggio con `lat`/`lon`: un
 * posto salvato entro 500 m vince, poi il posto selezionato entro 500 m, poi un posto al volo col nome dato, o quello
 * del geocoding inverso, o le coordinate arrotondate a due decimali.
 */
class PlaceResolverCoordinatesTest {

  private val firenze = Place(7L, "Firenze", "Toscana", 43.7696, 11.2558, "Europe/Rome")
  private val prato = Place(8L, "Prato", "Toscana", 43.8777, 11.1022, "Europe/Rome")
  private val gpsEntry = Place.gps()
  private val selectedHere = ResolvedPlace("Sesto", null, 43.83, 11.19, "gps", Place.GPS_ID, true, false, true)

  private var reverseCalls = 0
  private val savedResolved = mutableListOf<Pair<Place, Boolean>>()

  private suspend fun resolve(
    latitude: Double,
    longitude: Double,
    hint: String? = null,
    selected: ResolvedPlace? = null,
    selectedId: Long? = null,
    reverse: String? = "Località",
  ): ResolvedPlace? = PlaceResolver.resolveCoordinatesIn(
    labelHint = hint,
    latitude = latitude,
    longitude = longitude,
    selected = selected,
    places = listOf(gpsEntry, firenze, prato),
    selectedId = selectedId,
    resolveSaved = { place, isSelected ->
      savedResolved += place to isSelected
      ResolvedPlace(place.name, place.region, place.latitude, place.longitude, "place-${place.id}", place.id, isSelected, true, false, zoneId = place.zoneId)
    },
    nameFor = { _, _ -> reverseCalls++; reverse },
  )

  @Test fun `un posto salvato entro 500 metri vince, anche sul nome dato`() = runTest {
    // 0,003° di latitudine sono circa 330 m.
    val place = resolve(firenze.latitude + 0.003, firenze.longitude, hint = "Duomo", selectedId = 7L)!!
    assertEquals(7L, place.placeId)
    assertTrue(place.isSaved)
    assertEquals(listOf(firenze to true), savedResolved)
    assertEquals("il geocoding inverso non serve", 0, reverseCalls)
    // Oltre i 500 m (0,006° sono circa 670 m) non e' piu' Firenze.
    val far = resolve(firenze.latitude + 0.006, firenze.longitude)!!
    assertNull(far.placeId)
    assertFalse(far.isSaved)
  }

  @Test fun `poi il posto selezionato entro 500 metri`() = runTest {
    val place = resolve(selectedHere.latitude + 0.002, selectedHere.longitude, selected = selectedHere)
    assertSame(selectedHere, place)
  }

  @Test fun `un posto al volo col nome dato, o del geocoding inverso, o le coordinate arrotondate`() = runTest {
    val hinted = resolve(45.0, 9.0, hint = "  Rifugio\n Alto  ")!!
    assertEquals("Rifugio Alto", hinted.name)
    assertEquals(0, reverseCalls)
    val reversed = resolve(45.0, 9.0, reverse = "Pavia")!!
    assertEquals("Pavia", reversed.name)
    assertEquals(1, reverseCalls)
    val bare = resolve(45.123456, 9.987654, reverse = null)!!
    assertEquals("45.12, 9.99", bare.name)
    assertEquals(PlaceResolver.adHocKey(45.123456, 9.987654), bare.snapshotKey)
    assertFalse(bare.isSelected || bare.isSaved || bare.isGps)
  }

  @Test fun `coordinate fuori scala o non finite non diventano un posto`() = runTest {
    assertNull(resolve(91.0, 9.0))
    assertNull(resolve(45.0, Double.NaN))
    assertEquals(0, reverseCalls)
  }
}
