package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.model.DaySummary
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-4b · R36 FW-05, FW-06 · I costruttori puri delle schede: l'`open` canonico di ogni scheda meteo e le tre viste
 * nuove (`weather/window`, `weather/trip`, `weather/nowcast`) dentro i limiti dell'engine. Ogni scheda passa dalla
 * validazione dell'engine stesso ([ToolCard.validate] e [ToolCard.validated]): niente regole copiate a mano.
 */
class WeatherCardsR36Test {

  private val rome = ZoneId.of("Europe/Rome")
  private val london = ZoneId.of("Europe/London")

  private val saved = ResolvedPlace("Firenze", "Toscana", 43.7696, 11.2558, "place-7", 7L, false, true, false, zoneId = "Europe/Rome")
  private val gps = ResolvedPlace("Sesto", null, 43.83, 11.19, WeatherSnapshot.GPS_KEY, Place.GPS_ID, true, false, true)
  private val adHoc = ResolvedPlace("Tokyo", null, 35.68, 139.69, "ai-1", null, false, false, false)

  private fun at(date: String, time: String, zone: ZoneId = rome): Long =
    LocalDateTime.parse("${date}T$time").atZone(zone).toInstant().toEpochMilli()

  private fun ToolCard.text(key: String): String? = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

  private fun ToolCard.number(key: String): Double? = (fields[key] as? JsonPrimitive)?.takeUnless { it.isString }?.double

  /** La scheda c'e' ed e' valida per l'engine, cosi' com'e'. */
  private fun valid(card: ToolCard?): ToolCard {
    assertNotNull("scheda attesa", card)
    assertTrue("l'engine la rifiuta: $card", card!!.validate())
    assertEquals(card, card.validated())
    return card
  }

  // ── FW-05 · l'indirizzo canonico ──────────────────────────────────────────────────────────────────────

  @Test fun `open con id per i salvati, gps per la posizione attuale e nessun link per i posti al volo`() {
    assertEquals("fluidweather://open/hourly?placeId=7", WeatherCardLinks.open(WeatherCardPage.HOURLY, saved))
    assertEquals("fluidweather://open/home?placeId=7", WeatherCardLinks.open(WeatherCardPage.HOME, saved))
    assertEquals("fluidweather://open/home?placeId=gps", WeatherCardLinks.open(WeatherCardPage.HOME, gps))
    assertEquals("fluidweather://open/precipitation?placeId=gps", WeatherCardLinks.open(WeatherCardPage.PRECIPITATION, gps))
    // Un posto cercato al volo non ha una pagina in FluidWeather: niente tocco, invece del posto sbagliato.
    assertNull(WeatherCardLinks.open(WeatherCardPage.DAILY, adHoc))
    assertNull(WeatherCardLinks.open(WeatherCardPage.DAILY, null))
    // Un posto salvato con un id che non e' positivo non ha una forma canonica.
    assertNull(WeatherCardLinks.open(WeatherCardPage.DAILY, saved.copy(placeId = 0L)))
    assertEquals(
      "fluidweather://open/daily?placeId=9223372036854775807",
      WeatherCardLinks.open(WeatherCardPage.DAILY, saved.copy(placeId = Long.MAX_VALUE)),
    )
  }

  /** FW-23 · R36 e R37 scartano la scheda intera se il link contiene placeId=gps. */
  @Test fun `per un client precedente la scheda GPS perde il posto, le altre restano intatte`() {
    fun card(place: ResolvedPlace?) = valid(
      WeatherToolCards.weatherNow("Qui", "Sereno", WeatherKind.CLEAR, 12.0, 0L, rome, open = WeatherCardLinks.open(WeatherCardPage.HOME, place)),
    )
    val here = card(gps)
    assertEquals("fluidweather://open/home?placeId=gps", here.open)
    assertEquals(here.copy(open = "fluidweather://open/home"), valid(WeatherCardLinks.withoutGps(here)))
    for (place in listOf(saved, adHoc, null)) assertEquals(card(place), WeatherCardLinks.withoutGps(card(place)))
    assertFalse(here.copy(open = "fluidweather://open/home?placeId=-1").validate())
  }

  @Test fun `ogni pagina delle schede e' un indirizzo che l'engine accetta`() {
    for (page in WeatherCardPage.entries) {
      for ((place, query) in listOf(saved to "?placeId=7", gps to "?placeId=gps")) {
        val open = WeatherCardLinks.open(page, place)
        assertEquals("fluidweather://open/${page.id}$query", open)
        val card = valid(WeatherToolCards.weatherDay("Firenze", LocalDate.of(2026, 12, 10), "Nuvoloso", WeatherKind.CLOUDY, 4.0, 11.0, 20.0, open = open))
        assertEquals(open, card.open)
      }
    }
  }

  @Test fun `le schede di prima portano l'open che ricevono`() {
    val open = "fluidweather://open/hourly?placeId=7"
    val now = at("2026-12-10", "10:00")
    assertEquals(open, valid(WeatherToolCards.weatherNow("Firenze", "Sereno", WeatherKind.CLEAR, 12.0, now, rome, open = open)).open)
    val hours = (0 until 3).map { hour(now + it * HOUR, 10.0 + it, WeatherKind.CLOUDY) }
    assertEquals(open, valid(WeatherToolCards.weatherHours("Firenze", hours, rome, open = open)).open)
    val days = (0 until 3).map { day(LocalDate.of(2026, 12, 10).plusDays(it.toLong())) }
    assertEquals(open, valid(WeatherToolCards.weatherWeek("Firenze", days, open = open) { "Nuvoloso" }).open)
    val alert = OfficialAlert(
      id = "a", source = OfficialAlertSource.METEOALARM, event = "Pioggia", severity = "Orange", headline = null,
      description = null, instruction = null, areaDescription = null, sender = null, onsetMillis = null,
      expiresMillis = null, link = null,
    )
    assertEquals(open, valid(WeatherToolCards.weatherAlert("Firenze", listOf(alert), rome, open = open)).open)
    // Senza open la scheda resta valida e senza tocco.
    assertNull(valid(WeatherToolCards.weatherNow("Firenze", "Sereno", WeatherKind.CLEAR, 12.0, now, rome)).open)
  }

  // ── FW-06 · weather/window ─────────────────────────────────────────────────────────────────────────────

  @Test fun `finestra nello stesso giorno con tutti i campi`() {
    val card = valid(
      WeatherToolCards.weatherWindow(
        place = "Firenze, Toscana", activity = "Bici",
        startMillis = at("2026-12-10", "09:00"), endMillis = at("2026-12-10", "12:00"), zone = rome,
        condition = "Sereno", kind = WeatherKind.CLEAR, temperatureC = 9.46, rainProbabilityPercent = 4.6,
        note = "asciutto, vento debole", open = "fluidweather://open/hourly?placeId=7",
      ),
    )
    assertEquals("weather", card.domain)
    assertEquals("window", card.view)
    assertEquals("Firenze, Toscana", card.text("place"))
    assertEquals("Bici", card.text("activity"))
    assertEquals("2026-12-10", card.text("date"))
    assertEquals("09:00", card.text("from"))
    assertEquals("12:00", card.text("to"))
    assertFalse("endDate solo oltre la mezzanotte", "endDate" in card.fields)
    assertEquals("clear", card.text("conditionCode"))
    assertEquals("Sereno", card.text("condition"))
    assertEquals(9.5, card.number("temperatureC")!!, 0.0)
    assertEquals(5.0, card.number("rainProbability")!!, 0.0)
    assertEquals("asciutto, vento debole", card.text("note"))
    assertEquals("fluidweather://open/hourly?placeId=7", card.open)
  }

  @Test fun `una finestra che passa la mezzanotte dice il giorno in cui finisce`() {
    val stars = valid(
      WeatherToolCards.weatherWindow("Firenze", "Stelle", at("2026-12-10", "22:30"), at("2026-12-11", "01:00"), rome),
    )
    assertEquals("2026-12-10", stars.text("date"))
    assertEquals("22:30", stars.text("from"))
    assertEquals("01:00", stars.text("to"))
    assertEquals("2026-12-11", stars.text("endDate"))
    // Finisce proprio a mezzanotte: «00:00» del giorno dopo.
    val late = valid(WeatherToolCards.weatherWindow("Firenze", "Corsa", at("2026-12-10", "21:00"), at("2026-12-11", "00:00"), rome))
    assertEquals("00:00", late.text("to"))
    assertEquals("2026-12-11", late.text("endDate"))
  }

  @Test fun `una finestra vuota o rovesciata non diventa scheda`() {
    val start = at("2026-12-10", "17:00")
    assertNull(WeatherToolCards.weatherWindow("Firenze", "Corsa", start, start, rome))
    assertNull(WeatherToolCards.weatherWindow("Firenze", "Corsa", start, start - HOUR, rome))
    // Stesso minuto, secondi diversi: «17:00»–«17:00» non e' una finestra.
    assertNull(WeatherToolCards.weatherWindow("Firenze", "Corsa", start + 5_000L, start + 40_000L, rome))
    assertNull(WeatherToolCards.weatherWindow("  ", "Corsa", start, start + HOUR, rome))
    assertNull(WeatherToolCards.weatherWindow("Firenze", "\u0000", start, start + HOUR, rome))
  }

  @Test fun `testi della finestra tagliati ai limiti e valori fuori scala omessi`() {
    val card = valid(
      WeatherToolCards.weatherWindow(
        place = "F".repeat(200), activity = "A".repeat(100), startMillis = at("2026-12-10", "09:00"),
        endMillis = at("2026-12-10", "10:00"), zone = rome, condition = "C".repeat(90), kind = WeatherKind.UNKNOWN,
        temperatureC = 80.0, rainProbabilityPercent = 150.0, note = "n".repeat(300),
      ),
    )
    assertEquals(120, card.text("place")!!.length)
    assertEquals(80, card.text("activity")!!.length)
    assertEquals(80, card.text("condition")!!.length)
    assertTrue(card.text("note")!!.length <= 160)
    assertFalse("codice sconosciuto omesso", "conditionCode" in card.fields)
    assertFalse("temperatura fuori scala omessa", "temperatureC" in card.fields)
    assertFalse("probabilita' fuori scala omessa", "rainProbability" in card.fields)
  }

  // ── FW-06 · weather/trip ──────────────────────────────────────────────────────────────────────────────

  private fun leg(place: String, time: String, kind: WeatherKind? = WeatherKind.CLOUDY, zone: ZoneId = rome, temperatureC: Double? = 6.0) =
    TripLeg(place, at("2026-12-10", time, zone), zone, kind, condition = "Nuvoloso", temperatureC = temperatureC, rainProbabilityPercent = 20.4)

  @Test fun `viaggio con le tappe in ordine, l'ora di ogni tappa nel suo fuso`() {
    val card = valid(
      WeatherToolCards.weatherTrip(
        legs = listOf(leg("Firenze", "08:00"), leg("Barberino", "08:40", WeatherKind.FOG), leg("Londra", "15:30", WeatherKind.RAIN, london)),
        title = "Firenze → Londra", date = LocalDate.of(2026, 12, 10), open = "fluidweather://open/hourly?placeId=7",
      ),
    )
    assertEquals("trip", card.view)
    assertEquals("Firenze → Londra", card.text("title"))
    assertEquals("2026-12-10", card.text("date"))
    val legs = card.fields["legs"] as JsonArray
    assertEquals(3, legs.size)
    val first = legs[0] as JsonObject
    assertEquals("Firenze", first["place"]!!.jsonPrimitive.content)
    assertEquals("08:00", first["time"]!!.jsonPrimitive.content)
    assertEquals("cloudy", first["conditionCode"]!!.jsonPrimitive.content)
    assertEquals(20.0, first["rainProbability"]!!.jsonPrimitive.double, 0.0)
    assertEquals("fog", (legs[1] as JsonObject)["conditionCode"]!!.jsonPrimitive.content)
    assertEquals("15:30", (legs[2] as JsonObject)["time"]!!.jsonPrimitive.content)
    assertEquals("fluidweather://open/hourly?placeId=7", card.open)
  }

  @Test fun `viaggio da 2 a 12 tappe, e nessuna tappa senza condizione`() {
    assertNull(WeatherToolCards.weatherTrip(listOf(leg("Firenze", "08:00"))))
    valid(WeatherToolCards.weatherTrip(listOf(leg("Firenze", "08:00"), leg("Bologna", "09:30"))))
    valid(WeatherToolCards.weatherTrip(List(12) { leg("Tappa $it", "08:00") }))
    assertNull(WeatherToolCards.weatherTrip(List(13) { leg("Tappa $it", "08:00") }))
    // Una tappa senza condizione riconosciuta non si inventa: la scheda non c'e' (lo strumento decide cosa mostrare).
    assertNull(WeatherToolCards.weatherTrip(listOf(leg("Firenze", "08:00"), leg("Bologna", "09:30", WeatherKind.UNKNOWN))))
    assertNull(WeatherToolCards.weatherTrip(listOf(leg("Firenze", "08:00"), leg(" ", "09:30"))))
  }

  @Test fun `testi del viaggio tagliati e temperature fuori scala omesse`() {
    val card = valid(
      WeatherToolCards.weatherTrip(
        legs = listOf(leg("P".repeat(200), "08:00", temperatureC = 99.0), leg("Bologna", "09:30")),
        title = "T".repeat(200),
      ),
    )
    assertEquals(120, card.text("title")!!.length)
    val first = (card.fields["legs"] as JsonArray)[0] as JsonObject
    assertEquals(120, first["place"]!!.jsonPrimitive.content.length)
    assertFalse("temperatureC" in first)
  }

  // ── FW-06 · weather/nowcast ───────────────────────────────────────────────────────────────────────────

  @Test fun `pioggia a passi di 5 minuti sulle due ore della timeline`() {
    val rates = List(25) { if (it in 6..12) 1.234 else 0.0 }
    val card = valid(
      WeatherToolCards.weatherNowcast(
        "Firenze", at("2026-12-10", "10:05") + 31_000L, 5, rates, rome,
        summary = "Pioggia probabile dalle 10:35", open = "fluidweather://open/precipitation?placeId=7",
      ),
    )
    assertEquals("nowcast", card.view)
    assertEquals("10:05", card.text("from"))
    assertEquals(5.0, card.number("stepMinutes")!!, 0.0)
    val values = card.fields["rainMmH"] as JsonArray
    assertEquals(25, values.size)
    assertEquals(1.23, values[6].jsonPrimitive.double, 1e-9)
    assertEquals("Pioggia probabile dalle 10:35", card.text("summary"))
    assertEquals("fluidweather://open/precipitation?placeId=7", card.open)
  }

  @Test fun `al piu' 180 valori e al piu' tre ore`() {
    val from = at("2026-12-10", "10:00")
    assertEquals(180, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 1, List(200) { 0.1 }, rome))))
    assertEquals(37, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, List(40) { 0.1 }, rome))))
    assertEquals(13, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 15, List(20) { 0.1 }, rome))))
    assertEquals(2, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 15, listOf(0.0, 0.0), rome))))
    assertNull(WeatherToolCards.weatherNowcast("Firenze", from, 0, List(10) { 0.1 }, rome))
    assertNull(WeatherToolCards.weatherNowcast("Firenze", from, 16, List(10) { 0.1 }, rome))
    assertNull(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.1), rome))
  }

  @Test fun `un buco o un valore impossibile ferma la serie, non si inventa`() {
    val from = at("2026-12-10", "10:00")
    assertNull("niente al primo passo", WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(null, 0.1, 0.2), rome))
    assertEquals(3, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, 0.1, 0.2, null, 0.4), rome))))
    assertEquals(2, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, 0.1, -0.2, 0.4), rome))))
    assertEquals(2, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, 0.1, 600.0, 0.4), rome))))
    assertEquals(2, valuesOf(valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, 0.1, Double.NaN), rome))))
    assertNull(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, null), rome))
    // Il riassunto troppo lungo si taglia ai suoi 160 caratteri.
    val long = valid(WeatherToolCards.weatherNowcast("Firenze", from, 5, listOf(0.0, 0.1), rome, summary = "s".repeat(300)))
    assertTrue(long.text("summary")!!.length <= 160)
  }

  // ── le pagine delle attivita' ────────────────────────────────────────────────────────────────────────

  @Test fun `ogni attivita' apre la sua pagina della Home`() {
    assertEquals(WeatherCardPage.HOURLY, ActivityWindowTool.pageFor(OutdoorActivity.RUN))
    assertEquals(WeatherCardPage.HOURLY, ActivityWindowTool.pageFor(OutdoorActivity.BIKE))
    assertEquals(WeatherCardPage.HOURLY, ActivityWindowTool.pageFor(OutdoorActivity.LAUNDRY))
    assertEquals(WeatherCardPage.SUN, ActivityWindowTool.pageFor(OutdoorActivity.GOLDEN_HOUR))
    assertEquals(WeatherCardPage.MOON, ActivityWindowTool.pageFor(OutdoorActivity.STARS))
  }

  private fun valuesOf(card: ToolCard): Int = (card.fields["rainMmH"] as JsonArray).size

  private fun hour(millis: Long, tempC: Double, kind: WeatherKind) = FusedHour(
    timestampMillis = millis,
    values = mapOf(FusionVariables.TEMPERATURE to FusedValue(tempC, emptyList())),
    kind = kind,
  )

  private fun day(date: LocalDate) = DaySummary(
    date = date, kind = WeatherKind.CLOUDY, minC = 4.0, maxC = 11.0, precipitationProbabilityMaxPercent = 20.0,
    precipitationMm = 0.0, windMaxKmh = null, windGustMaxKmh = null, sunriseMillis = null, sunsetMillis = null,
    hours = emptyList(),
  )

  private companion object {
    const val HOUR = 3_600_000L
  }
}
