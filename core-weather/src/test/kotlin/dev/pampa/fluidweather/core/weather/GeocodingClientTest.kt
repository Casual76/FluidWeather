package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeocodingClientTest {

  private class FakeHttp(private val body: String) : EngineHttp() {
    override suspend fun readText(url: String, headers: Map<String, String>): String = body
  }

  private fun client(body: String): GeocodingClient {
    val cacheDir = Files.createTempDirectory("cache").toFile()
    return GeocodingClient(ProviderHttp(FakeHttp(body), UrlCache(cacheDir)))
  }

  @Test
  fun `la risposta vera del geocoder diventa un Place completo`() = runTest {
    val fixture = javaClass.getResource("/geocoding.json")!!.readText()
    val results = client(fixture).search("Sesto Fiorentino")

    assertEquals(1, results.size)
    val place = results.single()
    assertEquals("Europe/Rome", place.zoneId)
    assertEquals(3166601L, place.id)
    assertEquals("Sesto Fiorentino", place.name)
    assertEquals("Toscana, Italia", place.region)
    assertEquals(43.83193, place.latitude, 1e-6)
    assertEquals(11.19924, place.longitude, 1e-6)
  }

  @Test
  fun `missing and invalid zones remain unknown`() = runTest {
    val fixture = javaClass.getResource("/geocoding.json")!!.readText()
    assertEquals(null, client(fixture.replace("Europe/Rome", "invalid")).search("Rome").single().zoneId)
    assertEquals(null, client(fixture.replace("\"timezone\":\"Europe/Rome\",", "")).search("Rome").single().zoneId)
  }

  @Test
  fun `query vuota, nessuna chiamata e nessun risultato`() = runTest {
    assertTrue(client("{}").search("  ").isEmpty())
  }

  @Test
  fun `una risposta senza risultati non e' un errore`() = runTest {
    assertTrue(client("""{"generationtime_ms":0.1}""").search("Xyzzy").isEmpty())
  }

  /** Le prime risposte vere del servizio il 22/12/2026, nel suo ordine: nome, regione, paese, tipo, abitanti. */
  private fun answer(vararg rows: String): String = rows.withIndex().joinToString(",", """{"results":[""", "]}") { (index, row) ->
    val (name, region, country, kind, people) = row.split("|")
    """{"id":${index + 1},"name":"$name","latitude":45.0,"longitude":9.0,"admin1":"$region","country_code":"$country","feature_code":"$kind"${if (people.isEmpty()) "" else ""","population":$people"""}}"""
  }

  private suspend fun first(query: String, vararg rows: String, locale: Locale = Locale.ITALY): String {
    Locale.setDefault(locale)
    return client(answer(*rows)).search(query).first().let { "${it.name}, ${it.region}" }
  }

  private val phoneLocale = Locale.getDefault()
  @After fun backToItalian() = Locale.setDefault(phoneLocale)

  @Test
  fun `a parita' di nome conta la grandezza, non l'ordine del servizio`() = runTest {
    assertEquals("Reggio Calabria, Calabria", first("Reggio", "Reggio|Piemonte|IT|PPL|19", "Reggio|Louisiana|US|PPL|", "Reggio Calabria|Calabria|IT|PPLA2|182455"))
    assertEquals("Cortina d'Ampezzo, Veneto", first("Cortina", "Cortina|Asturie|ES|PPL|", "Cortina|Emilia-Romagna|IT|PPL|150", "Cortina d'Ampezzo|Veneto|IT|PPLA3|5423"))
    // Un quartiere di Madrid e un monte della Tasmania non sono citta'.
    assertEquals("Latina, Lazio", first("Latina", "Latina|Madrid|ES|PPLX|256644", "Latina|Lazio|IT|PPLA2|76305"))
    assertEquals("Stromboli, Sicilia", first("Stromboli", "Stromboli|Tasmania|AU|MT|", "Stromboli|Sicilia|IT|PPL|639"))
    // Uno Stato e un'isola si', ma di Lussemburgo si vuole la citta'.
    assertEquals("Malta, null", first("Malta", "Malta||MT|PCLI|579704", "Malta|Montana|US|PPLA2|1963"))
    assertEquals("Creta, Creta", first("Creta", "Creta|Creta|GR|ISL|623065", "Creta|Veneto|IT|PPL|29"))
    assertEquals("Lussemburgo, Luxembourg", first("Lussemburgo", "Lussemburgo||LU|PCLI|672050", "Lussemburgo|Luxembourg|LU|PPLC|76684"))
  }

  @Test
  fun `fra due citta' con lo stesso nome vince quella del paese del telefono`() = runTest {
    val lodi = arrayOf("Lodi|California|US|PPL|64596", "Lodi|New Jersey|US|PPL|24604", "Lodi|Lombardia|IT|PPLA2|40767")
    assertEquals("Lodi, Lombardia", first("Lodi", *lodi))
    assertEquals("Lodi, California", first("Lodi", *lodi, locale = Locale.US))
    // Chi si chiama proprio cosi' vince su una metropoli che ha un pezzo di nome in piu', e fra due uguali decide il servizio.
    assertEquals("Alessandria, Piemonte", first("Alessandria", "Alessandria|Piemonte|IT|PPLA2|92104", "Alessandria d'Egitto|Governatorato di Alessandria|EG|PPLA|5263542"))
    assertEquals("Valencia, Valenza", first("Valencia", "Valencia|Valenza|ES|PPLA|824340", "Valencia|Estado Carabobo|VE|PPLA|1619470"))
    // Ma non basta a far vincere un paesino su una capitale.
    assertEquals("Parigi, Île-de-France", first("Parigi", "Parigi|Île-de-France|FR|PPLC|2138551", "Parigi|Veneto|IT|PPL|120"))
  }

  @Test
  fun `il primo del servizio puo' avere un altro nome, un nome che comincia soltanto uguale no`() = runTest {
    assertEquals("Londra, Inghilterra", first("London", "Londra|Inghilterra|GB|PPLC|8961989", "London|Ontario|CA|PPL|422324"))
    // Dopo il primo un altro nome non vuol dire niente: a «Venice» il servizio risponde anche Dayton, nell'Ohio.
    val venice = client(answer("Venezia|Veneto|IT|PPLA|51298", "Dayton|Ohio|US|PPLA2|135512", "Venice|Florida|US|PPL|22211")).search("Venice")
    assertEquals(listOf("Venezia", "Venice", "Dayton"), venice.map { it.name })
    assertEquals("Bolzano, Trentino-Alto Adige", first("Bozen", "Bolzano|Trentino-Alto Adige|IT|PPLA2|106107", "Bozen|provincia di Balıkesir|TR|PPL|313"))
    assertEquals("Como, Lombardia", first("Como", "Comore||KM|PCLI|882847", "Como|Lombardia|IT|PPLA2|84808"))
    assertEquals("Rio de Janeiro, Rio de Janeiro", first("Rio", "Riobamba|provincia del Chimborazo|EC|PPLA|264048", "Rio Cuarto|Córdoba|AR|PPLA2|153757", "Rio de Janeiro|Rio de Janeiro|BR|PPLA|6747815"))
  }

  @Test
  fun `Monaco resta ambiguo, si vedono Monaco di Baviera e il Principato`() = runTest {
    Locale.setDefault(Locale.ITALY)
    val found = client(answer("Monaco|Commune de Monaco|MC|PPLC|32965", "Monaco|Calabria|IT|PPL|", "Monaco di Baviera|Baviera|DE|PPLA|1505005")).search("Monaco")
    assertEquals(listOf("Baviera", "Commune de Monaco"), found.take(2).map { it.region })
  }

  /** La lingua di ogni richiesta e il nome cercato; risponde [found] solo in quelle lingue. */
  private fun asking(asked: MutableList<Pair<String, String>>, vararg found: String) = GeocodingClient(ProviderHttp(object : EngineHttp() {
    override suspend fun readText(url: String, headers: Map<String, String>): String {
      fun parameter(name: String) = URLDecoder.decode(url.substringAfter("$name=").substringBefore('&'), "UTF-8")
      asked += parameter("language") to parameter("name")
      return if (parameter("language") in found) answer("Reggio Emilia|Emilia-Romagna|IT|PPLA2|171944") else """{"generationtime_ms":0.1}"""
    }
  }, UrlCache(Files.createTempDirectory("cache").toFile())))

  @Test
  fun `si cerca nella lingua del telefono, e in inglese solo se li' non c'e' niente`() = runTest {
    val asked = mutableListOf<Pair<String, String>>()
    Locale.setDefault(Locale.ITALY)
    assertEquals(1, asking(asked, "it", "en").search("Reggio Emilia").size)
    assertEquals(listOf("it"), asked.map { it.first })
    asked.clear()
    assertEquals("Reggio Emilia", asking(asked, "en").search("Reggio Emilia").single().name)
    assertEquals(listOf("it", "en"), asked.map { it.first })
    asked.clear()
    Locale.setDefault(Locale.UK)
    assertTrue(asking(asked).search("Xyzzy").isEmpty())
    assertEquals(listOf("en"), asked.map { it.first })
  }

  @Test
  fun `di due nomi con la sbarra se ne cerca uno`() = runTest {
    val asked = mutableListOf<Pair<String, String>>()
    asking(asked, "it").search("Bolzano/Bozen")
    assertEquals(listOf("Bolzano"), asked.map { it.second })
    asked.clear()
    assertTrue(asking(asked).search("?").isEmpty())
    assertTrue("$asked", asked.isEmpty())
  }

  @Test
  fun `si guarda in tutte le risposte e se ne mostrano otto`() = runTest {
    Locale.setDefault(Locale.ITALY)
    val many = (1..23).map { "San Benedetto|Regione $it|IT|PPL|$it" } + "San Benedetto del Tronto|Marche|IT|PPLA3|45873"
    val urls = mutableListOf<String>()
    val http = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String { urls += url; return answer(*many.toTypedArray()) }
    }
    val found = GeocodingClient(ProviderHttp(http, UrlCache(Files.createTempDirectory("cache").toFile()))).search("San Benedetto")
    assertEquals("San Benedetto del Tronto", found.first().name)
    assertEquals(8, found.size)
    assertTrue("$urls", "count=100" in urls.single())
  }
}
