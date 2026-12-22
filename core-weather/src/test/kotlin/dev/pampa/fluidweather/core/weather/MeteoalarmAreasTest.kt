package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.model.OfficialAlertHazard
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C6 · Le aree di Meteoalarm su pezzi veri dei feed del 2026-12-21. */
class MeteoalarmAreasTest {

  /** Prima della scadenza di tutte le voci: i feed veri tengono anche quelle scadute da un giorno. */
  private val now = Instant.parse("2026-12-20T04:00:00Z").toEpochMilli()
  private val slugs = mapOf(
    "IT" to "italy", "FR" to "france", "BG" to "bulgaria", "HR" to "croatia", "PL" to "poland", "IE" to "ireland",
    "FI" to "finland", "CH" to "switzerland", "GR" to "greece", "CZ" to "czechia", "DE" to "germany",
    "citta' tedesche" to "germany-cities", "aggravamento in Spagna" to "spain-escalation", "aggravamento in Grecia" to "greece-escalation",
  )

  private fun feed(country: String) =
    javaClass.getResource("/meteoalarm-2026-12-21/${slugs.getValue(country)}.xml")!!.readText()

  private suspend fun check(country: String, vararg names: String, at: Pair<Double, Double> = 0.0 to 0.0, xml: String = feed(country)): CapResolution {
    val http = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String = xml
    }
    val cache = UrlCache(Files.createTempDirectory("areas").toFile(), clock = { now })
    return OfficialAlertsClient(ProviderHttp(http, cache, { now }), { now })
      .forPointResolved(at.first, at.second, country, names.toList())
  }

  private fun CapResolution.areas() = active.map { it.areaDescription }.distinct()

  @Test fun `il nome della regione nella lingua del paese trova le sue allerte`() = runTest {
    for ((country, names, area) in listOf(
      Triple("IT", listOf("Toscana", "Provincia di Firenze"), "Toscana"),
      Triple("IT", listOf("Emilia-Romagna", "Città metropolitana di Bologna"), "Emilia e Romagna"),
      Triple("IT", listOf("Trentino-Alto Adige/Südtirol", "Bolzano"), "Trentino Alto Adige"),
      Triple("FR", listOf("Provence-Alpes-Côte d'Azur", "Hautes-Alpes"), "Hautes Alpes"),
      Triple("BG", listOf("Haskovo Province"), "Haskovo"),
      Triple("HR", listOf("Splitsko-dalmatinska županija"), "Splitsko-dalmatinska"),
      Triple("PL", listOf("Województwo śląskie", "Powiat cieszyński"), "Śląskie Province Cieszyński County"),
      Triple("IE", listOf("Munster", "County Cork"), "Cork, Waterford"),
      Triple("FI", listOf("Kanta-Häme"), "Satakunta, Kanta-Häme, Päijät-Häme"),
    )) {
      val found = check(country, *names.toTypedArray())
      assertEquals("$country $names", AlertCoverage.COVERED, found.coverage)
      assertEquals("$country $names", 1, found.areas().size)
      assertTrue("$country $names -> ${found.areas()}", found.areas().single()!!.startsWith(area))
    }
  }

  @Test fun `un pezzo di nome non basta`() = runTest {
    // Il comune di Venezia sta in Veneto, non in Friuli Venezia Giulia.
    assertEquals(listOf("Veneto"), check("IT", "Veneto", "Città metropolitana di Venezia").areas())
    assertFalse("Friuli Venezia Giulia" in check("IT", "Venezia").areas())
    // «Savoie» non e' «Haute-Savoie», e la citta' di Sofia non e' la regione.
    assertEquals(listOf("Savoie"), check("FR", "Auvergne-Rhône-Alpes", "Savoie").areas())
    assertTrue(check("BG", "Sofia City Province").active.isEmpty())
    // In Cechia le virgole fra parentesi restringono l'area: la regione intera non e' in allerta.
    assertTrue(check("CZ", "Olomoucký kraj").active.isEmpty())
  }

  @Test fun `l'area non riconosciuta e' non verificabile, mai nessuna allerta`() = runTest {
    // Il telefono in inglese dava questi nomi: prima voleva dire «nessuna allerta».
    for ((country, names) in listOf(
      "IT" to listOf("Tuscany", "Metropolitan City of Florence"),
      "IT" to emptyList(),
      "BG" to listOf("Хасково"),
      "DE" to listOf("Baden-Württemberg", "Tübingen"),
      "CZ" to listOf("Olomoucký kraj"),
      "IE" to listOf("Leinster", "County Dublin"),
      "HR" to listOf("Istarska županija"),
      "PL" to listOf("Województwo mazowieckie", "Warszawa"),
    )) {
      val found = check(country, *names.toTypedArray())
      assertTrue("$country $names", found.active.isEmpty())
      assertEquals("$country $names", AlertCoverage.UNKNOWN, found.coverage)
    }
  }

  @Test fun `il silenzio vale solo dove tutte le aree sono note`() = runTest {
    assertEquals(AlertCoverage.COVERED, check("IT", "Sardegna").coverage)
    assertEquals(AlertCoverage.COVERED, check("FR", "Bretagne", "Finistère").coverage)
    assertEquals(AlertCoverage.COVERED, check("BG", "Varna").coverage)
    // Un'area mai vista potrebbe contenere il punto.
    val strange = feed("IT").replace(">Lombardia<", ">Arco alpino<")
    assertEquals(AlertCoverage.UNKNOWN, check("IT", "Piemonte", xml = strange).coverage)
    // Una voce scaduta o verde non mette in dubbio niente.
    val expired = strange.replace(Regex("<cap:expires>[^<]+"), "<cap:expires>2026-12-20T03:00:00+00:00")
    assertEquals(AlertCoverage.COVERED, check("IT", "Tuscany", xml = expired).coverage)
  }

  @Test fun `il poligono vince sui nomi`() = runTest {
    val buchs = check("CH", "St. Gallen", at = 47.1675 to 9.478)
    assertEquals(listOf("Werdenberg"), buchs.areas())
    val zurich = check("CH", "Zürich", at = 47.3769 to 8.5417)
    assertTrue(zurich.active.isEmpty())
    assertEquals(AlertCoverage.COVERED, zurich.coverage)
  }

  @Test fun `una voce verde non e' un'allerta e ritira la sua famiglia`() = runTest {
    val green = check("GR", "Ionion Islands")
    assertTrue(green.active.isEmpty())
    val entry = MeteoalarmFeedParser.parse(feed("GR")).first { it.areaDescription == "Ionion Islands" }
    assertEquals("una famiglia sola, col nome di oggi e con quello di prima", entry.lineageKeyCandidates().toSet(), green.cancelledLineages)
  }

  @Test fun `livello e pericolo vengono dal titolo di Meteoalarm`() = runTest {
    val orange = check("IT", "Friuli-Venezia Giulia").active.first()
    assertEquals(OfficialAlertLevel.ORANGE, orange.level)
    assertEquals(OfficialAlertHazard.THUNDERSTORM, orange.hazard)
    // Nei feed veri la gravita' dichiarata puo' essere piu' bassa del colore, o mancare.
    assertEquals(OfficialAlertLevel.ORANGE, orange.copy(severity = "Moderate").level)
    assertEquals(OfficialAlertLevel.ORANGE, orange.copy(severity = null).level)
    assertEquals(OfficialAlertLevel.YELLOW, check("DE", "Kreis Sigmaringen").active.single().level)
    assertNull(orange.copy(headline = "Orange Meteor Warning issued for Italy").hazard)
  }

  /** Le aree tedesche sono citta' e circondari: il tipo si ignora, il comune vale, ma solo a nome intero. */
  @Test fun `in Germania bastano il comune o il circondario`() = runTest {
    suspend fun at(region: String, province: String?, municipality: String?) =
      check("DE", *MeteoalarmFeeds.areaCandidates("DE", region, province, municipality).toTypedArray(), xml = feed("citta' tedesche"))
    for ((place, area) in listOf(
      Triple("Bayern", "Oberbayern", "München") to "Kreis und Stadt München",
      Triple("Bayern", "Kreisfreie Stadt Augsburg", "Augsburg") to "Kreis und Stadt Augsburg",
      Triple("Sachsen", "Dresden", "Dresden") to "Stadt Dresden",
      Triple("Baden-Württemberg", "Stuttgart", "Stuttgart") to "Stadt Stuttgart",
      Triple("Bayern", "Landkreis Rosenheim", "Bad Aibling") to "Kreis und Stadt Rosenheim",
      Triple("Sachsen", "Landkreis Leipzig", "Grimma") to "Kreis Leipzig",
      Triple("Bayern", "Oberfranken", "Hof") to "Kreis und Stadt Hof",
    )) {
      val found = at(place.first, place.second, place.third)
      assertEquals("$place", listOf(area), found.areas())
      assertEquals(AlertCoverage.COVERED, found.coverage)
    }
    for (place in listOf(
      // Il distretto di Stoccarda e' cento volte la citta', il Land Brandeburgo non e' la citta' di Brandeburgo.
      Triple("Baden-Württemberg", "Stuttgart", "Heilbronn"),
      Triple("Brandenburg", null, "Cottbus"),
      // Il circondario di Lipsia le sta intorno, non la contiene.
      Triple("Sachsen", "Leipzig", "Leipzig"),
      // Un paese che si chiama come una citta' di un altro Land.
      Triple("Rheinland-Pfalz", "Westerwaldkreis", "Hof"),
      Triple("Bayern", "Oberbayern", null),
    )) {
      val found = at(place.first, place.second, place.third)
      assertTrue("$place -> ${found.areas()}", found.active.isEmpty())
      assertEquals("$place", AlertCoverage.UNKNOWN, found.coverage)
    }
    // Altrove il comune resta fuori: Venezia non e' il Friuli Venezia Giulia, Vienne e' in Isère.
    assertEquals(listOf("Veneto", "Venezia"), MeteoalarmFeeds.areaCandidates("IT", "Veneto", "Venezia", "Venezia"))
    assertEquals(listOf("Auvergne-Rhône-Alpes", "Isère"), MeteoalarmFeeds.areaCandidates("FR", "Auvergne-Rhône-Alpes", "Isère", "Vienne"))
  }

  @Test fun `l'ora di emissione viene dal feed`() = runTest {
    assertEquals(Instant.parse("2026-12-21T21:12:00Z").toEpochMilli(), check("DE", "Kreis Sigmaringen").active.single().sentMillis)
  }

  /** Voci vere: stesso posto, stesso pericolo, stesso giorno, ma il testo dell'evento cambia col livello. */
  @Test fun `un aggravamento e' la stessa famiglia anche se cambia il nome dell'evento`() {
    for (country in listOf("aggravamento in Spagna", "aggravamento in Grecia")) {
      val (yellow, orange) = MeteoalarmFeedParser.parse(feed(country))
      assertTrue(yellow.event != orange.event)
      assertEquals(country, yellow.lineageKey(), orange.lineageKey())
      // Un pericolo che il titolo non dice resta riconosciuto dal testo, come prima.
      assertTrue(yellow.copy(headline = null).lineageKey() != orange.copy(headline = null).lineageKey())
      assertTrue(yellow.copy(headline = null).lineageKey() in yellow.lineageKeyCandidates())
    }
  }

  @Test fun `la lingua delle aree e' quella del feed`() {
    assertEquals("it", MeteoalarmFeeds.areaLanguage("it"))
    assertEquals("de", MeteoalarmFeeds.areaLanguage("AT"))
    assertEquals("en", MeteoalarmFeeds.areaLanguage("BG"))
    assertNull(MeteoalarmFeeds.areaLanguage("US"))
  }
}
