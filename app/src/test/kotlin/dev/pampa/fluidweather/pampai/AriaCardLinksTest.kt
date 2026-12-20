package dev.pampa.fluidweather.pampai

import android.net.Uri
import android.os.Bundle
import dev.antigravity.fluidengine.ai.bridge.BridgeProtocol
import dev.antigravity.fluidengine.ai.bridge.RemoteCall
import dev.antigravity.fluidengine.ai.bridge.RemoteResult
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.tools.WeatherCardLinks
import dev.pampa.fluidweather.core.ai.tools.WeatherCardPage
import dev.pampa.fluidweather.core.ai.tools.WeatherToolCards
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.AppScreen
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Ondata 2c-4b · R36 FW-05 · Il tocco su una scheda meteo in PampAI arriva all'app come gli altri ingressi F8.12. Qui si
 * verifica che il ponte mantenga la pagina e il posto. Per il GPS la scheda porta `placeId=gps` ai clienti che lo
 * conoscono; a R36 e R37 arriva la sola pagina (FW-23). Le 16 pagine ammesse sono tutte raggiungibili.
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

  @Test fun `il provider v2 annuncia le nove viste e trasporta la scheda della posizione attuale`() {
    val provider = WeatherToolHostProvider().apply { attachInfo(RuntimeEnvironment.getApplication(), null) }
    val request = Bundle().apply {
      putString(BridgeProtocol.KEY_JSON, BridgeProtocol.negotiationRequest().toString())
    }
    val reply = provider.call(BridgeProtocol.METHOD_NEGOTIATE, null, request)
    val agreement = BridgeProtocol.agreementOf(BridgeProtocol.parse(reply.getString(BridgeProtocol.KEY_JSON)))
    assertEquals(2, agreement.protocol)
    assertTrue(agreement.hasCardViews)
    val cards = requireNotNull(agreement.cardViews)
    for (view in listOf("now", "hours", "day", "week", "alert", "window", "trip", "nowcast")) {
      assertTrue(view, cards.supportsView("weather", view))
      assertTrue(view, cards.supportsOpen("weather", view, WeatherCardLinks.PREFIX))
    }
    assertTrue(cards.supportsView("places", "place"))
    assertFalse(cards.supportsOpen("places", "place"))

    val open = WeatherCardLinks.open(WeatherCardPage.HOME, gps)
    val card = requireNotNull(WeatherToolCards.weatherNow("Qui", "Sereno", WeatherKind.CLEAR, 12.0, 0L, ZoneOffset.UTC, open = open))
    val output = ToolOutput("Sereno", result = ToolResultDetails(ToolOutcome.COMPLETED, card = card))
    val wire = BridgeProtocol.withResult(BridgeProtocol.resultResponse(output.text, false, emptyList()), output, agreement.toJson())
    val result = BridgeProtocol.resultOf(wire) as RemoteResult.Done
    assertEquals(card, result.result?.card)
    assertEquals("fluidweather://open/home?placeId=gps", result.result?.card?.open)
  }

  @Test fun `il provider sceglie l'indirizzo GPS dalle capacita' di chi ritira la scheda`() {
    val provider = WeatherToolHostProvider()
    fun opened(place: ResolvedPlace, capabilities: Set<String>): String? {
      val open = WeatherCardLinks.open(WeatherCardPage.HOURLY, place)
      val card = requireNotNull(WeatherToolCards.weatherNow("Qui", "Sereno", WeatherKind.CLEAR, 12.0, 0L, ZoneOffset.UTC, open = open))
      return provider.cardForClient(RemoteCall("cliente", "it", false, "1", capabilities), card).open
    }
    val r37 = BridgeProtocol.CAPABILITIES - BridgeProtocol.CAP_CARD_VIEWS
    assertEquals("fluidweather://open/hourly?placeId=gps", opened(gps, BridgeProtocol.CAPABILITIES))
    for (older in listOf(r37, emptySet())) {
      assertEquals("fluidweather://open/hourly", opened(gps, older))
      assertEquals("fluidweather://open/hourly?placeId=7", opened(saved, older))
    }
  }

  @Test fun `il GPS canonico e il vecchio id numerico portano entrambi alla posizione attuale`() {
    for (id in listOf("gps", "-1")) {
      val address = "fluidweather://open/hourly?placeId=$id"
      val hourly = AppDestination.Widget(HomeWidget.HOURLY, Place.GPS_ID)
      assertEquals(hourly, AppDeepLink.parse(Uri.parse(address)))
      assertEquals(hourly, AppDeepLink.parseUrl(address))
    }
  }

  @Test fun `gli intent interni usano gps e il contesto pagina di PampAI conserva il formato precedente`() {
    for (page in WeatherCardPage.entries) {
      val destination = expected(page, Place.GPS_ID)
      val address = "fluidweather://open/${page.id}"
      assertEquals("$address?placeId=gps", AppDeepLink.uri(destination).toString())
      assertEquals("$address?placeId=-1", AppDeepLink.ariaPageAddress(destination))
      assertEquals("$address?placeId=7", AppDeepLink.ariaPageAddress(expected(page, 7L)))
      assertEquals(address, AppDeepLink.ariaPageAddress(expected(page, null)))
    }
  }

  @Test fun `le schede aprono la pagina sul loro posto`() {
    for (page in WeatherCardPage.entries) {
      for ((place, placeId) in listOf(saved to 7L, gps to Place.GPS_ID)) {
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
