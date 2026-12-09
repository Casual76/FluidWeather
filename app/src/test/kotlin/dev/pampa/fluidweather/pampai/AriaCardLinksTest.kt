package dev.pampa.fluidweather.pampai

import android.net.Uri
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.tools.WeatherCardLinks
import dev.pampa.fluidweather.core.ai.tools.WeatherCardPage
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Ondata 2c-4b · R36 FW-05 · Il tocco su una scheda meteo in PampAI arriva all'app come gli altri ingressi F8.12. Qui si
 * prova il giro intero: l'indirizzo che scrivono gli strumenti (`core-ai`) e' quello che `AppDeepLink` (`core-ui`) scrive
 * e legge, sul posto giusto; e le 16 pagine che l'engine ammette per le schede meteo sono tutte pagine vere dell'app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriaCardLinksTest {

  private val saved = ResolvedPlace("Firenze", "Toscana", 43.77, 11.25, "place-7", 7L, false, true, false)
  private val gps = ResolvedPlace("Qui", null, 43.8, 11.2, WeatherSnapshot.GPS_KEY, Place.GPS_ID, true, false, true)

  /** Le 16 pagine di `ToolCard.open` per le viste meteo (R36, FW-05), come le scrive l'engine. */
  private val enginePages = listOf(
    "home", "nowcast", "hourly", "daily", "precipitation", "pressure", "air-quality", "sun", "moon", "details", "radar",
    "benchmark", "report", "settings", "settings-ai", "settings-engine",
  )

  private fun expected(page: WeatherCardPage, placeId: Long?): AppDestination = when (page) {
    WeatherCardPage.HOME -> AppDestination.Home(placeId)
    WeatherCardPage.HOURLY -> AppDestination.Widget(HomeWidget.HOURLY, placeId)
    WeatherCardPage.DAILY -> AppDestination.Widget(HomeWidget.DAILY, placeId)
    WeatherCardPage.PRECIPITATION -> AppDestination.Widget(HomeWidget.PRECIPITATION, placeId)
    WeatherCardPage.SUN -> AppDestination.Widget(HomeWidget.SUN, placeId)
    WeatherCardPage.MOON -> AppDestination.Widget(HomeWidget.MOON, placeId)
  }

  @Test fun `l'indirizzo delle schede e' quello dell'app, sul posto e sulla pagina giusti`() {
    for (page in WeatherCardPage.entries) {
      for ((place, placeId) in listOf(saved to 7L, gps to null)) {
        val open = WeatherCardLinks.open(page, place)
        assertNotNull("$page", open)
        val destination = expected(page, placeId)
        assertEquals(open, destination, AppDeepLink.parseUrl(open))
        assertEquals(open, destination, AppDeepLink.parse(Uri.parse(open)))
        // L'app stessa scriverebbe lo stesso indirizzo per quella pagina: un vocabolario solo.
        assertEquals(open, AppDeepLink.uri(destination).toString())
      }
    }
  }

  @Test fun `le 16 pagine che l'engine ammette sono tutte pagine dell'app, e tornano canoniche`() {
    val weather = ToolCard("weather", "now", 1, buildJsonObject {
      put("place", "Firenze")
      put("condition", "Sereno")
      put("conditionCode", "clear")
      put("temperatureC", 12)
      put("observedAt", "10:00")
    })
    val screens = AppScreen.entries.map { it.id }.toSet()
    val widgets = HomeWidget.entries.map { it.id }.toSet()
    assertEquals("l'app e l'engine conoscono le stesse pagine", enginePages.toSet(), setOf("home") + widgets + screens)
    for (id in enginePages) {
      val address = "fluidweather://open/$id"
      val destination = AppDeepLink.parseUrl(address)
      assertNotNull(id, destination)
      assertEquals(address, AppDeepLink.uri(destination!!).toString())
      assertTrue(id, weather.copy(open = address).validate())
      if (destination !is AppDestination.Screen) {
        // Le pagine della Home tengono il posto; le schermate (radar, impostazioni) non ne hanno uno.
        val withPlace = "$address?placeId=42"
        assertEquals(withPlace, AppDeepLink.uri(AppDeepLink.parseUrl(withPlace)!!).toString())
        assertTrue(id, weather.copy(open = withPlace).validate())
      }
    }
  }
}
