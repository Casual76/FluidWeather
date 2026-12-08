package dev.pampa.fluidweather.account

import android.content.Intent
import dev.antigravity.fluidengine.account.Place as PampaSharedPlace
import dev.antigravity.fluidengine.account.PlacesAccess
import dev.antigravity.fluidengine.account.PlacesResult
import dev.pampa.fluidweather.core.model.Place
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PampaPlacesMapperTest {

  @Test
  fun `deterministicPlaceId is stable, strictly negative below -1000, and never GPS_ID`() {
    val idHome1 = PampaPlacesMapper.deterministicPlaceId("home")
    val idHome2 = PampaPlacesMapper.deterministicPlaceId("home")
    val idWork = PampaPlacesMapper.deterministicPlaceId("work")

    assertEquals(idHome1, idHome2)
    assertNotEquals(idHome1, idWork)
    assertTrue(idHome1 <= -1_000L)
    assertTrue(idWork <= -1_000L)
    assertNotEquals(Place.GPS_ID, idHome1)
    assertNotEquals(Place.GPS_ID, idWork)
  }

  @Test
  fun `toHomeSharedPlace keeps street address out of Place region so Aria never receives civic addresses`() {
    val valid = PampaPlacesMapper.toHomeSharedPlace(
      PampaSharedPlace(
        id = "place-home",
        name = "  Casa  ",
        kind = "HOME",
        latitude = 43.7696,
        longitude = 11.2558,
        address = "  Via Roma 14, int. 3  ",
      ),
    )
    assertNotNull(valid)
    assertEquals("Casa", valid!!.place.name)
    assertNull("Street address must never be copied into Place.region", valid.place.region)
    assertEquals("Via Roma 14, int. 3", valid.subtitle)
    assertEquals(PampaSharedPlace.HOME, valid.kind)
    assertFalse(valid.place.isGps)

    val unknownKind = PampaPlacesMapper.toHomeSharedPlace(
      PampaSharedPlace("id-2", "Palestra", "gym", 45.4642, 9.1900, null),
    )
    assertEquals(PampaSharedPlace.OTHER, unknownKind!!.kind)

    // Invalid coordinates & blank names are rejected cleanly.
    assertNull(PampaPlacesMapper.toHomeSharedPlace(PampaSharedPlace("id-3", "NullIsland", "other", 0.0, 0.0)))
    assertNull(PampaPlacesMapper.toHomeSharedPlace(PampaSharedPlace("id-4", "NaN", "other", Double.NaN, 11.0)))
    assertNull(PampaPlacesMapper.toHomeSharedPlace(PampaSharedPlace("id-5", "OutOfRange", "other", 95.0, 11.0)))
    assertNull(PampaPlacesMapper.toHomeSharedPlace(PampaSharedPlace("id-6", "   ", "home", 43.7, 11.2)))
    assertNull(PampaPlacesMapper.toHomeSharedPlace(PampaSharedPlace("   ", "Casa", "home", 43.7, 11.2)))
  }

  @Test
  fun `PampaPlacesLoader always refreshes access and places together and blocks stale consent launch on external revocation`() = runTest {
    var access = PlacesAccess.NOT_ASKED
    var list: PlacesResult = PlacesResult.NotAllowed
    val dummyIntent = Intent("dev.pampa.account.OPEN")

    // 1. NOT_ASKED exposes request prompt.
    val initial = PampaPlacesLoader.loadFresh({ access }, { list }, { dummyIntent })
    assertTrue(initial.hasRequestIntent)
    assertTrue(initial.places.isEmpty())

    // 2. External denial before tap: pre-launch recheck blocks stale intent launch!
    access = PlacesAccess.DENIED
    val resolvedAfterDeny = PampaPlacesLoader.resolveRequestIntentIfStillNotAsked({ access }, { dummyIntent })
    assertNull("Stale consent intent must not launch once externally denied", resolvedAfterDeny)
    val afterDeny = PampaPlacesLoader.loadFresh({ access }, { list }, { dummyIntent })
    assertFalse(afterDeny.hasRequestIntent)
    assertTrue(afterDeny.places.isEmpty())

    // 3. Granted later -> fresh list fetched; subsequent update replaces old list (never stale Ok).
    access = PlacesAccess.READ
    list = PlacesResult.Ok(listOf(PampaSharedPlace("h1", "Casa", "home", 43.77, 11.25)), canWrite = false)
    val firstOk = PampaPlacesLoader.loadFresh({ access }, { list }, { dummyIntent })
    assertEquals(listOf("Casa"), firstOk.places.map { it.place.name })

    list = PlacesResult.Ok(
      listOf(
        PampaSharedPlace("h1", "Casa", "home", 43.77, 11.25),
        PampaSharedPlace("w1", "Ufficio", "work", 45.46, 9.19),
      ),
      canWrite = false,
    )
    val updatedOk = PampaPlacesLoader.loadFresh({ access }, { list }, { dummyIntent })
    assertEquals(listOf("Casa", "Ufficio"), updatedOk.places.map { it.place.name })

    // 4. External revocation clears places immediately and blocks pre-save tap re-verification.
    access = PlacesAccess.DENIED
    val revoked = PampaPlacesLoader.loadFresh({ access }, { list }, { dummyIntent })
    assertTrue(revoked.places.isEmpty())
    assertFalse(revoked.hasRequestIntent)

    val homeShared = firstOk.places.first()
    assertNull(
      "Tap on stale shared place must be blocked once consent is revoked",
      PampaPlacesLoader.resolvePlaceIfAccessGranted(homeShared, readAccess = { PlacesAccess.DENIED }),
    )
    assertEquals(
      homeShared.place,
      PampaPlacesLoader.resolvePlaceIfAccessGranted(homeShared, readAccess = { PlacesAccess.READ }),
    )
    assertEquals(
      homeShared.place,
      PampaPlacesLoader.resolvePlaceIfAccessGranted(homeShared, readAccess = { PlacesAccess.READ_WRITE }),
    )
    // Even if READ is still granted, a place removed from the fresh list must not be saved.
    assertNull(
      "Removed shared place must be rejected even when access is still READ",
      PampaPlacesLoader.resolvePlaceIfAccessGranted(
        shared = homeShared,
        readAccess = { PlacesAccess.READ },
        readPlaces = { PlacesResult.Ok(emptyList(), canWrite = false) },
      ),
    )
  }
}
