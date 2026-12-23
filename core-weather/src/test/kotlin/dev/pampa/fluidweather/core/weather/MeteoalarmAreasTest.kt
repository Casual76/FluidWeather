package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.model.OfficialAlertHazard
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.OfficialAlertSource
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
      // Il circondario di oggi comprende anche un'altra area, quella di Osterode.
      "DE" to listOf("Landkreis Göttingen"),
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
    val centres = mapOf(
      "München" to (48.14 to 11.58), "Augsburg" to (48.37 to 10.9), "Hof" to (50.31 to 11.91), "Leipzig" to (51.34 to 12.37),
      "Heilbronn" to (49.14 to 9.22),
    )
    suspend fun at(region: String, province: String?, municipality: String?): CapResolution {
      // L'altra Hof sta nel Westerwald.
      val (lat, lon) = if (region == "Rheinland-Pfalz") 50.68 to 8.01 else centres[municipality] ?: (50.0 to 10.0)
      return check("DE", *MeteoalarmFeeds.areaCandidates("DE", region, province, municipality, lat, lon).toTypedArray(), xml = feed("citta' tedesche"))
    }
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
    // Il distretto di Stoccarda e' cento volte la citta', il Land Brandeburgo non e' la citta' di Brandeburgo, il
    // circondario di Lipsia le sta intorno e non la contiene: quelle allerte non valgono qui, e queste citta' non ne hanno.
    for (place in listOf(
      Triple("Baden-Württemberg", "Stuttgart", "Heilbronn"), Triple("Brandenburg", null, "Cottbus"), Triple("Sachsen", "Leipzig", "Leipzig"),
      // Un paese che si chiama come una citta' di un altro Land.
      Triple("Rheinland-Pfalz", "Westerwaldkreis", "Hof"),
    )) {
      val found = at(place.first, place.second, place.third)
      assertTrue("$place -> ${found.areas()}", found.active.isEmpty())
      assertEquals("$place", AlertCoverage.COVERED, found.coverage)
    }
    // Osterode e' un'area a se' dentro il circondario di Göttingen: le allerte dell'altra non la riguardano.
    val harz = german("Kreis Göttingen", "Kreis Osterode am Harz")
    fun near(municipality: String) = MeteoalarmFeeds.areaCandidates("DE", "Niedersachsen", "Landkreis Göttingen", municipality, 51.73, 10.24).toTypedArray()
    for (town in listOf("Osterode am Harz", "Herzberg am Harz", "Bad Lauterberg im Harz", "Bad Grund (Harz)", "Hörden am Harz", "Walkenried")) {
      assertEquals(town, listOf("Kreis Osterode am Harz"), check("DE", *near(town), xml = harz).areas())
    }
    assertEquals("quella del Brandeburgo", listOf("Landkreis Elbe-Elster", "Stadt Herzberg"), MeteoalarmFeeds.areaCandidates("DE", "Brandenburg", "Landkreis Elbe-Elster", "Herzberg", 51.69, 13.24))
    assertEquals(listOf("Kreis Göttingen"), check("DE", *near("Duderstadt"), xml = harz).areas())
    // Del distretto da solo non si sa niente: potrebbe essere una qualunque delle sue venti aree.
    val bavaria = at("Bayern", "Oberbayern", null)
    assertTrue(bavaria.active.isEmpty())
    assertEquals(AlertCoverage.UNKNOWN, bavaria.coverage)
    // Altrove il comune resta fuori: Venezia non e' il Friuli Venezia Giulia, Vienne e' in Isère.
    assertEquals(listOf("Veneto", "Venezia"), MeteoalarmFeeds.areaCandidates("IT", "Veneto", "Venezia", "Venezia", 45.44, 12.33))
    assertEquals(listOf("Auvergne-Rhône-Alpes", "Isère"), MeteoalarmFeeds.areaCandidates("FR", "Auvergne-Rhône-Alpes", "Isère", "Vienne", 45.52, 4.87))
  }

  private fun german(vararg areas: String) = areas.joinToString(
    "", """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2">""", "</feed>",
  ) {
    """<entry><id>$it</id><title>Orange Wind Warning issued for Germany - $it</title><cap:identifier>$it</cap:identifier>
      <cap:areaDesc>$it</cap:areaDesc><cap:event>gale-force gusts</cap:event><cap:severity>Severe</cap:severity>
      <cap:status>Actual</cap:status><cap:message_type>Alert</cap:message_type><cap:sent>2026-12-19T21:00:00Z</cap:sent>
      <cap:onset>2026-12-19T21:00:00Z</cap:onset><cap:expires>2026-12-22T21:00:00Z</cap:expires></entry>"""
  }

  private suspend fun inGermany(xml: String, region: String, district: String?, town: String, at: Pair<Double, Double>) =
    check("DE", *MeteoalarmFeeds.areaCandidates("DE", region, district, town, at.first, at.second).toTypedArray(), at = at, xml = xml)

  /** I nomi d'area che portano anche altri comuni (GeoNames contro l'elenco ufficiale), con le coordinate degli omonimi. */
  @Test fun `un comune che si chiama come un'altra citta' non ne prende le allerte`() = runTest {
    val twins = listOf(
      listOf("Stadt Münster", "Munster", 52.99, 10.09), listOf("Stadt Münster", "Münster", 49.92, 8.86),
      listOf("Kreis Neunkirchen", "Neunkirchen", 50.8, 8.0), listOf("Kreis und Stadt Fürth", "Furth", 48.6, 12.02),
      listOf("Kreis und Stadt Fürth", "Fürth", 49.65, 8.78), listOf("Kreis Birkenfeld", "Birkenfeld", 48.87, 8.63),
      listOf("Kreis Lichtenfels", "Lichtenfels", 51.15, 8.8), listOf("Kreis Biberach", "Biberach", 48.34, 8.03),
      listOf("Stadt Oberhausen", "Oberhausen", 48.75, 11.1), listOf("Kreis Steinburg", "Steinburg", 53.73, 10.43),
      listOf("Kreis Roth", "Roth", 50.76, 7.68), listOf("Stadt Amberg", "Amberg", 48.08, 10.7), listOf("Kreis Lindau", "Lindau", 54.4, 9.9),
      listOf("Kreis Altenkirchen", "Altenkirchen", 49.45, 7.36), listOf("Kreis Forchheim", "Forchheim", 48.17, 7.7),
      listOf("Kreis und Stadt Hof", "Hof", 50.68, 8.01), listOf("Stadt Frankenthal", "Frankenthal", 51.13, 14.1),
      listOf("Stadt Schwerin", "Schwerin", 52.16, 13.63), listOf("Kreis und Stadt Rosenheim", "Rosenheim", 50.72, 7.8),
      listOf("Kreis Kleve", "Kleve", 54.32, 9.2), listOf("Stadt Eisenach", "Eisenach", 49.87, 6.53), listOf("Stadt Hagen", "Hagen", 53.93, 9.8),
      listOf("Kreis Hamm", "Hamm", 49.97, 6.4),
    )
    for ((area, town, lat, lon) in twins) {
      // In Baviera e in Assia il geocoder da' il distretto governativo, non il circondario: il comune resta solo.
      for (district in listOf(null, "Oberbayern")) {
        val found = inGermany(german(area as String), "Bayern", district, town as String, (lat as Double) to (lon as Double))
        assertTrue("$town a $lat,$lon -> ${found.active.map { it.areaDescription }}", found.active.isEmpty())
      }
    }
    // La citta' vera si riconosce, anche dalla periferia, e anche se il circondario di oggi si chiama in un altro modo.
    for ((area, district, town, at) in listOf(
      Quad("Stadt Münster", null, "Münster", 51.88 to 7.62), Quad("Kreis Neunkirchen", "Landkreis Neunkirchen", "Neunkirchen", 49.35 to 7.18),
      Quad("Kreis und Stadt Fürth", "Mittelfranken", "Fürth", 49.48 to 10.99), Quad("Kreis Biberach", "Landkreis Biberach", "Biberach", 48.1 to 9.79),
      Quad("Stadt Eisenach", "Wartburgkreis", "Eisenach", 50.98 to 10.32), Quad("Stadt Amberg", "Oberpfalz", "Amberg", 49.44 to 11.86),
    )) {
      assertEquals(listOf(area), inGermany(german(area), "Land", district, town, at).areas())
    }
    // Il circondario noto vince: il comune omonimo non aggiunge niente.
    val siegen = inGermany(german("Kreis Neunkirchen", "Kreis Siegen-Wittgenstein"), "Nordrhein-Westfalen", "Kreis Siegen-Wittgenstein", "Neunkirchen", 50.8 to 8.0)
    assertEquals(listOf("Kreis Siegen-Wittgenstein"), siegen.areas())
    // Rostock citta' e il circondario che le sta intorno sono due aree.
    val rostock = german("Hansestadt Rostock")
    assertEquals(1, inGermany(rostock, "Mecklenburg-Vorpommern", null, "Rostock", 54.09 to 12.1).active.size)
    assertTrue(inGermany(rostock, "Mecklenburg-Vorpommern", "Landkreis Rostock", "Güstrow", 53.8 to 12.17).active.isEmpty())
  }

  private data class Quad(val area: String, val district: String?, val town: String, val at: Pair<Double, Double>)

  @Test fun `Monaco senza allerte e' tranquilla anche se ce n'e' una a Dresda`() = runTest {
    val dresden = german("Stadt Dresden", "Kreis Mainz-Bingen und Stadt Mainz", "Kreis Bautzen - Tiefland")
    for ((district, town, at) in listOf(
      Triple("Oberbayern", "München", 48.14 to 11.58), Triple("Landkreis Rosenheim", "Bad Aibling", 47.86 to 12.0),
    )) {
      val found = inGermany(dresden, "Bayern", district, town, at)
      assertTrue(found.active.isEmpty())
      assertEquals(town, AlertCoverage.COVERED, found.coverage)
    }
    // Chi non si riconosce resta un dubbio, e cosi' chi sta in un circondario diviso in piu' aree.
    assertEquals(AlertCoverage.UNKNOWN, inGermany(dresden, "Bayern", "Oberbayern", "Dachau-Süd", 48.2 to 11.4).coverage)
    assertEquals(AlertCoverage.UNKNOWN, inGermany(german("Stadt Dresden"), "Sachsen", "Landkreis Görlitz", "Zittau", 50.9 to 14.8).coverage)
    // Un'area mai vista rimette in dubbio tutto.
    assertEquals(AlertCoverage.UNKNOWN, inGermany(german("Kreis Nuovo"), "Bayern", "Oberbayern", "München", 48.14 to 11.58).coverage)
    // Ogni area del feed vero e' fra quelle note.
    val real = MeteoalarmFeedParser.parse(feed("citta' tedesche")).map { it.areaDescription }
    assertTrue(MeteoalarmAreas.canRuleOut("DE", real, listOf("Stadt Stuttgart")))
  }

  /** L'area controllata: finche' e' la stessa, un'allerta che non c'e' piu' e' stata ritirata. */
  @Test fun `l'area controllata non cambia spostandosi al suo interno`() = runTest {
    val florence = check("IT", "Toscana", "Firenze")
    assertEquals(florence.area, check("IT", "Toscana", "Siena").area)
    assertTrue(florence.area != check("IT", "Umbria", "Perugia").area)
    assertEquals(OfficialAlertSource.METEOALARM, florence.source)
    assertNull("senza paese non si e' controllato niente", check("", xml = feed("IT")).area)
    assertNull(check("", xml = feed("IT")).source)
    // In Spagna il silenzio non basta a dire «nessuna allerta», ma l'area cercata si sa.
    assertEquals("ES andalucia/andalucia cadiz/cadiz", check("ES", "Andalucía", "Cádiz", xml = feed("aggravamento in Spagna")).area)
  }

  /** Tutti i nomi d'evento dei 36 feed del 2026-12-21 (trenta paesi avevano avvisi): chi e' lo stesso pericolo e chi no. */
  @Test fun `in tutti i paesi un aggravamento resta nella sua famiglia e pericoli diversi no`() {
    val different = mapOf(
      "finland Snow-ice" to setOf(setOf("Pedestrian weather warning"), setOf("Traffic weather warning")),
      "germany Snow-ice" to setOf(setOf("icy surfaces", "significant icy surfaces"), setOf("light snowfall")),
      "switzerland Snow-ice" to setOf(setOf("Danger of road icing"), setOf("Snowfall")),
      "ukraine Fog" to setOf(setOf("Fog warning"), setOf("Visibility warning")),
      "bulgaria Wind" to setOf(setOf("Strong wind!"), setOf("Heavy precipitation and strong wind!")),
    )
    val sample = MeteoalarmFeedParser.parse(feed("IT")).first()
    val rows = javaClass.getResource("/meteoalarm-2026-12-21/events.tsv")!!.readText().trim().lines().map { it.split('\t') }
    assertTrue(rows.map { it[0] }.distinct().size >= 25)
    val groups = rows.groupBy { (country, title) -> "$country ${title.split(' ')[1]}" }
    for ((group, events) in groups) {
      val families = events.groupBy({ (_, title, event) -> sample.copy(event = event, headline = "$title issued for X").lineageKey() }, { it[2] })
        .values.map { it.toSet() }.toSet()
      assertEquals(group, different[group] ?: setOf(events.map { it[2] }.toSet()), families)
    }
    assertTrue(groups.keys.containsAll(different.keys))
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
