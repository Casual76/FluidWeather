package dev.pampa.fluidweather.core.ui

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinksTest {

  @Test
  fun parsesAllNotificationAndLiveUpdateDeepLinks() {
    assertEquals(
      AppDestination.Widget(HomeWidget.NOWCAST, placeId = null),
      AppDeepLink.parseUrl("fluidweather://open/nowcast"),
    )
    assertEquals(
      AppDestination.Widget(HomeWidget.PRECIPITATION, placeId = null),
      AppDeepLink.parseUrl("fluidweather://open/precipitation"),
    )
    assertEquals(
      AppDestination.Widget(HomeWidget.DAILY, placeId = null),
      AppDeepLink.parseUrl("fluidweather://open/daily"),
    )
    assertEquals(
      AppDestination.Home(placeId = null),
      AppDeepLink.parseUrl("fluidweather://open/home"),
    )
    assertEquals(
      AppDestination.Screen(AppScreen.ENGINE),
      AppDeepLink.parseUrl("fluidweather://open/settings-engine"),
    )
  }

  @Test
  fun preservesLegacyWidgetSchemeAndPlaceIdQuery() {
    assertEquals(
      AppDestination.Widget(HomeWidget.HOURLY, placeId = 42L),
      AppDeepLink.parseUrl("fluidweather://widget/hourly?placeId=42"),
    )
    assertEquals(
      AppDestination.Home(placeId = 7L),
      AppDeepLink.parseUrl("fluidweather://open/home?placeId=7"),
    )
  }

  @Test
  fun rejectsUnknownSchemesAndSegments() {
    assertNull(AppDeepLink.parseUrl("https://example.com/nowcast"))
    assertNull(AppDeepLink.parseUrl("fluidweather://open/unknown-target"))
    assertNull(AppDeepLink.parseUrl(null))
    assertNull(AppDeepLink.parseUrl(""))
  }

  @Test
  fun launchIntentOnlyConsumedOnFreshNonHistoryCreate() {
    assertTrue(AppDeepLink.shouldConsumeLaunchIntent(isFreshCreate = true, intentFlags = 0))
    assertFalse(AppDeepLink.shouldConsumeLaunchIntent(isFreshCreate = false, intentFlags = 0))
    assertFalse(
      AppDeepLink.shouldConsumeLaunchIntent(
        isFreshCreate = true,
        intentFlags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY,
      ),
    )
    assertFalse(
      AppDeepLink.shouldConsumeLaunchIntent(
        isFreshCreate = false,
        intentFlags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY,
      ),
    )
  }
}
