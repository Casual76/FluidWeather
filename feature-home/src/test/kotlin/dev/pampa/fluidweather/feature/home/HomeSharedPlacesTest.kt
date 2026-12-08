package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSharedPlacesTest {

  @Test
  fun `filterUnsavedSharedPlaces deduplicates by deterministic id and 500m proximity`() {
    val home = HomeSharedPlace(Place(-5001L, "Casa", "Firenze", 43.7696, 11.2558), "home")
    val workNearSaved = HomeSharedPlace(Place(-5002L, "Lavoro", "Centro", 43.7705, 11.2562), "work")
    val schoolFar = HomeSharedPlace(Place(-5003L, "Scuola", "Bologna", 44.4949, 11.3426), "school")

    val saved = listOf(
      Place.gps(),
      Place(-5001L, "Casa", "Firenze", 43.7696, 11.2558),
      Place(3176959L, "Firenze", "Toscana", 43.7704, 11.2560),
    )

    val unsaved = filterUnsavedSharedPlaces(listOf(home, workNearSaved, schoolFar), saved)
    assertEquals(listOf(schoolFar), unsaved)
  }

  @Test
  fun `filterUnsavedSharedPlaces ignores GPS placeholder and keeps valid distant places`() {
    val school = HomeSharedPlace(Place(-5003L, "Scuola", null, 44.4949, 11.3426), "school")
    val gpsOnly = listOf(Place.gps())
    assertEquals(listOf(school), filterUnsavedSharedPlaces(listOf(school), gpsOnly))
    assertTrue(filterUnsavedSharedPlaces(emptyList(), gpsOnly).isEmpty())
  }
}
