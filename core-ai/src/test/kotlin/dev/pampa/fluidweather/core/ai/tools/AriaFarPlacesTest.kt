package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.data.SavedLocationEntity
import dev.pampa.fluidweather.core.data.SavedLocationsDao
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.AirQualityClient
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.GeocodingClient
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.RoundSource
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import dev.pampa.fluidweather.strings.UnitFormatter
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.URLDecoder
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A1, A2, A4 · Aria trova il posto giusto, parla con l'orologio di quel posto e non chiede conferme per leggere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AriaFarPlacesTest {

  /** Le 12 a Roma, le 19 a Tokyo, le 15:45 a Kathmandu. */
  private val now = Instant.parse("2026-06-15T10:00:00Z").toEpochMilli()
  private val hour = 3_600_000L

  private val tokyo = ResolvedPlace("Tokyo", null, 35.68, 139.69, "place-1", 1L, false, true, false, zoneId = "Asia/Tokyo")
  private val roma = ResolvedPlace("Roma", null, 41.9, 12.5, "place-2", 2L, true, true, false, zoneId = "Europe/Rome")

  private fun ctx(selected: ResolvedPlace? = roma, sources: () -> AiDataSources = { error("sources") }, locale: Locale = Locale.ITALIAN): ToolContext {
    val res = RuntimeEnvironment.getApplication().resources
    return ToolContext(
      sourcesProvider = sources,
      unitsProvider = { UnitFormatter(res, UnitPreferences.METRIC, Locale.ITALIAN) },
      resourcesProvider = { res }, locale = locale, zone = ZoneId.of("Europe/Rome"), nowMillis = now,
      selected = selected, actionsEnabled = false, actions = ActionSink.Disabled,
    )
  }

  private fun snapshot(place: ResolvedPlace, zoneId: String?) = WeatherSnapshot(
    placeKey = place.snapshotKey, latitude = place.latitude, longitude = place.longitude, fetchedAtMillis = now,
    fetches = emptyList(),
    fused = FusedForecast((0..6).map { h ->
      FusedHour(now + h * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(20.0 + h, listOf(Contribution("open-meteo", 1.0, 20.0 + h)))), WeatherKind.CLEAR)
    }, mapOf("open-meteo" to 1.0)),
    context = null, zoneId = zoneId,
  )

  private inner class Resolver(private vararg val places: ResolvedPlace, private val zoneOf: (ResolvedPlace) -> String? = { it.zoneId }) : WeatherPlaceResolver {
    var downloads = 0
    override suspend fun resolve(query: String?, selected: ResolvedPlace?) = places.firstOrNull { it.name.equals(query, ignoreCase = true) } ?: selected
    override suspend fun search(query: String, limit: Int) = emptyList<Place>()
    override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long): WeatherSnapshot { downloads++; return snapshot(place, zoneOf(place)) }
  }

  private fun where(name: String, vararg more: Pair<String, String>) = buildJsonObject {
    put("luogo", name)
    more.forEach { (key, value) -> put(key, value) }
  }

  private fun line(text: String, key: String): String = text.lines().first { it.startsWith(key) }

  /** [PlaceResolver] vero, con le sole parti che servono a trovare un posto: le salvate e la ricerca, che risponde [found]. */
  private fun realResolver(saved: List<SavedLocationEntity>, found: String?, asked: MutableList<String> = mutableListOf()) =
    searchingResolver(saved, asked) { found }

  /** Come [realResolver], con la risposta che dipende dal nome cercato; [search] puo' anche lanciare. */
  private fun searchingResolver(
    saved: List<SavedLocationEntity>,
    asked: MutableList<String> = mutableListOf(),
    search: (String) -> String?,
  ): PlaceResolver {
    val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SavedLocationsDao::class.java)) { _, method, _ ->
      when (method.name) { "all" -> flowOf(saved); "listAll" -> saved; else -> error(method.name) }
    } as SavedLocationsDao
    val http = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String {
        asked += url
        val name = URLDecoder.decode(url.substringAfter("name=").substringBefore('&'), "UTF-8")
        return search(name)?.let {
          """{"results":[{"id":99,"name":"$it","latitude":44.28,"longitude":12.35,"admin1":"Emilia-Romagna","timezone":"Europe/Rome",
            "feature_code":"PPL","population":${inhabitants[it]}}]}"""
        } ?: """{"generationtime_ms":0.1}"""
      }
    }
    return PlaceResolver(sourcesWith(
      "savedLocations" to SavedLocationsRepository(dao),
      "selectedPlaceStore" to SelectedPlaceStore(),
      "geocodingClient" to GeocodingClient(providerHttp(http)),
      "snapshotRefresher" to refresher,
    ))
  }

  /** Gli abitanti delle citta' vere; degli altri il servizio ne dice pochi o nessuno. */
  private val inhabitants = mapOf(
    "Milano" to 1_371_498, "Porto" to 249_633, "Rome" to 36_323, "Mexico City" to 12_294_193, "Mexico" to 154_624, "Atlantic City" to 37_743,
    "L'Aia" to 474_292, "L'Aquila" to 33_691, "Il Cairo" to 9_606_916, "La Spezia" to 78_425, "Bolzano" to 106_107, "Campagna" to 16_183,
  )

  private fun providerHttp(http: EngineHttp) = ProviderHttp(http, UrlCache(Files.createTempDirectory("aria").toFile()), conditionalRequests = false)

  /** Le previsioni salvate, senza rete per farne altre. */
  private val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
  private val refresher = WeatherSnapshotRefresher(object : RoundSource {
    override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean) = throw IOException("senza rete")
  }, store) { now }

  /** Le dipendenze vere sono trenta: qui solo quelle che la prova tocca. */
  private fun sourcesWith(vararg parts: Pair<String, Any>): AiDataSources {
    val unsafe = Class.forName("sun.misc.Unsafe").let { type -> type to type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) }
    val sources = unsafe.first.getMethod("allocateInstance", Class::class.java).invoke(unsafe.second, AiDataSources::class.java) as AiDataSources
    for ((name, value) in parts) AiDataSources::class.java.getDeclaredField(name).apply { isAccessible = true }.set(sources, value)
    return sources
  }

  private fun saved(id: Long, name: String, region: String?) = SavedLocationEntity(id, name, region, 45.46, 9.19, 0, "Europe/Rome")

  // ── A1 ─────────────────────────────────────────────────────────────────────────────────────────────────

  @Test fun `Milano Marittima non e' la Milano salvata, si cerca davvero`() = runTest {
    val asked = mutableListOf<String>()
    val got = realResolver(listOf(saved(1, "Milano", "Lombardia, Italia")), "Milano Marittima", asked).resolve("Milano Marittima", null)!!
    assertEquals("Milano Marittima", got.name)
    assertFalse(got.isSaved)
    assertEquals(1, asked.size)
  }

  @Test fun `e nemmeno il contrario, la Milano chiesta non e' la Milano Marittima salvata`() = runTest {
    val got = realResolver(listOf(saved(1, "Milano Marittima", "Emilia-Romagna, Italia")), "Milano").resolve("Milano", null)!!
    assertEquals("Milano", got.name)
    assertFalse(got.isSaved)
  }

  @Test fun `un nome salvato si riconosce senza rete, anche con la regione, le maiuscole o gli accenti`() = runTest {
    val asked = mutableListOf<String>()
    val resolver = realResolver(listOf(saved(1, "Milano", "Lombardia, Italia"), saved(2, "Forlì", "Emilia-Romagna, Italia")), null, asked)
    for (text in listOf("milano", "Milano, Lombardia", "Milano, Lombardia, Italia", " MILANO ")) {
      assertEquals(text, 1L, resolver.resolve(text, null)?.placeId)
    }
    assertEquals(2L, resolver.resolve("forli", null)?.placeId)
    assertTrue("nessuna ricerca: $asked", asked.isEmpty())
  }

  @Test fun `un pezzo di nome vale solo a parole intere e se il posto e' uno`() = runTest {
    val persiceto = saved(1, "San Giovanni in Persiceto", null)
    assertEquals(1L, realResolver(listOf(persiceto), null).resolve("Persiceto", null)?.placeId)
    // «Roma» non e' dentro «Romano»: non e' una parola intera.
    assertNull(realResolver(listOf(saved(1, "Romano di Lombardia", null)), null).resolve("Roma", null))
    // Due candidati: non si tira a indovinare.
    assertNull(realResolver(listOf(saved(1, "Reggio Emilia", null), saved(2, "Reggio Calabria", null)), null).resolve("Reggio", null))
  }

  @Test fun `un posto salvato detto con parole di contorno e' quello salvato, anche senza rete`() = runTest {
    val offline = searchingResolver(listOf(saved(1, "Milano", "Lombardia, Italia"), saved(2, "Casa", null), saved(3, "La Spezia", "Liguria, Italia"), saved(4, "Milano Marittima", "Emilia-Romagna, Italia"))) {
      throw IOException("senza rete")
    }
    val ids = mapOf(
      1L to listOf("Milano centro", "a Milano", "Milano città", "Milano Italia", "to Milano"),
      2L to listOf("casa", "a casa", "casa mia", "a casa mia", "la mia casa", "my casa"),
      3L to listOf("la spezia", "a La Spezia", "La Spezia centro"),
      4L to listOf("a Milano Marittima"),
    )
    ids.forEach { (id, names) -> names.forEach { assertEquals(it, id, offline.resolve(it, null)?.placeId) } }
  }

  @Test fun `senza il posto salvato si cerca il nome spoglio, e Milano Marittima resta un altro posto`() = runTest {
    val known = listOf("Milano", "Milano Marittima", "Città di Castello", "Mỹ Tho", "Al Ain")
    fun resolver(vararg places: SavedLocationEntity, asked: MutableList<String> = mutableListOf()) =
      searchingResolver(places.toList(), asked) { name -> known.firstOrNull { it.equals(name, ignoreCase = true) || it == "Mỹ Tho" && name == "My Tho" } }
    val marittima = saved(4, "Milano Marittima", "Emilia-Romagna, Italia")
    for (text in listOf("Milano centro", "a Milano", "Milano")) {
      assertEquals(text, "Milano", resolver(marittima).resolve(text, null)?.name)
    }
    assertEquals("Milano Marittima", resolver(saved(1, "Milano", null)).resolve("a Milano Marittima", null)?.name)
    // Solo contorno: «in» non e' un pezzo di «San Giovanni in Persiceto».
    assertNull(resolver(saved(6, "San Giovanni in Persiceto", null)).resolve("in centro", null))
    // Le parole di contorno possono essere un nome: per intero vincono loro.
    for (text in listOf("Città di Castello", "Mỹ Tho", "My Tho", "Al Ain")) {
      val asked = mutableListOf<String>()
      assertFalse(text, resolver(saved(5, "Castello", null), asked = asked).resolve(text, null)!!.isSaved)
      assertEquals(text, 1, asked.size)
    }
  }

  @Test fun `casa mia non e' mai un posto qualsiasi`() = runTest {
    // Il servizio risponde «Casablanca» a «casa» e «Casa Mia Mobile Home Park», in California, a «casa mia».
    val asked = mutableListOf<String>()
    val resolver = searchingResolver(emptyList(), asked) { if (it == "casa") "Casablanca" else "Casa Mia Mobile Home Park" }
    for (text in listOf("casa", "a casa", "casa mia", "home", "my home")) assertNull(text, resolver.resolve(text, null))
    assertTrue(asked.toString(), asked.isEmpty())
    assertNull(resolver.resolve("il mio ufficio", null))
  }

  /**
   * La prima risposta vera del servizio il 22/12/2026. Con una preposizione davanti non trova niente, e il nome senza l'articolo
   * e' quasi sempre un altro posto.
   */
  private val live = mapOf(
    "Milano" to "Milano", "mare" to "Mare", "campagna" to "Campagna", "montagna" to "Montagna", "porto" to "Porto",
    "aquila" to "Aquila", "l'aquila" to "L'Aquila", "The Hague" to "L'Aia", "hague" to "Hague", "aia" to "Aia", "l'aia" to "L'Aia",
    "il cairo" to "Il Cairo", "cairo" to "Cairo", "la spezia" to "La Spezia", "spezia" to "La Spezia", "canea" to "Canea",
    "Marittima" to "Marittima Alta", "rome" to "Rome", "Rome city" to "Rome City", "Mexico City" to "Mexico City", "mexico" to "Mexico",
    "atlantic" to "Atlantic", "atlantic city" to "Atlantic City", "cortina" to "Cortina", "san benedetto" to "San Benedetto",
    "nonna" to "Nonnamgi", "garda" to "Garda", "lido" to "Lido", "del mar" to "Del Mar", "Bolzano" to "Bolzano", "St. Moritz" to "Sankt Moritz",
  )

  /** Che cosa e' salvato, che cosa si chiede, il posto giusto; «salvato» se e' quello dell'utente, null se non si trova. */
  private fun places(vararg cases: Triple<String?, String, String?>) = runTest {
    val found = cases.map { (saved, asked, _) ->
      val resolver = searchingResolver(listOfNotNull(saved?.let { saved(1, it, null) })) { live.entries.firstOrNull { known -> known.key.equals(it, true) }?.value }
      asked to resolver.resolve(asked, null)?.let { it.name + if (it.isSaved) " salvato" else "" }
    }
    assertEquals(cases.map { it.second to it.third }, found)
  }

  @Test fun `la frase intera, prima fra i posti salvati`() = places(
    Triple("Casa al mare", "al mare", "Casa al mare salvato"),
    Triple("Casa in campagna", "in campagna", "Casa in campagna salvato"),
    Triple("Casa in montagna", "in montagna", "Casa in montagna salvato"),
    Triple("L'Aquila", "all'Aquila", "L'Aquila salvato"),
    Triple("L'Aquila", "aquila", "L'Aquila salvato"),
    Triple("Milano Marittima", "a Marittima", "Milano Marittima salvato"),
    Triple("Milano Marittima", "Milano", "Milano"),
  )

  @Test fun `poi la ricerca della frase intera, e il nome spoglio per ultimo`() = places(
    Triple("Roma", "The Hague", "L'Aia"),
    Triple(null, "in The Hague", "L'Aia"),
    Triple(null, "all'Aquila", "L'Aquila"),
    Triple(null, "all'Aia", "L'Aia"),
    Triple(null, "al Cairo", "Il Cairo"),
    Triple(null, "alla Spezia", "La Spezia"),
    Triple(null, "al porto", "Porto"),
    // Il servizio non la conosce: meglio dirlo che dare Canea, in Angola.
    Triple(null, "La Canea", null),
    Triple(null, "Rome city centre", "Rome"),
    Triple(null, "Mexico City center", "Mexico City"),
    Triple(null, "atlantic city center", "Atlantic City"),
    Triple(null, "sul Garda", "Garda"),
    Triple(null, "a Bolzano/Bozen", "Bolzano"),
    Triple(null, "St. Moritz", "Sankt Moritz"),
  )

  /** Contro un posto salvato che ha quel nome dentro vince solo una citta' vera, non un paesino della Spagna. */
  @Test fun `Cortina e' la Cortina d'Ampezzo salvata`() = places(
    Triple("Cortina d'Ampezzo", "Cortina", "Cortina d'Ampezzo salvato"),
    Triple("Cortina d'Ampezzo", "a Cortina", "Cortina d'Ampezzo salvato"),
    Triple("San Benedetto del Tronto", "a San Benedetto", "San Benedetto del Tronto salvato"),
    Triple("Lido di Camaiore", "al Lido", "Lido di Camaiore salvato"),
    Triple("Porto San Giorgio", "a Porto", "Porto"),
    // Il nome intero e' un paese vero: «Mar» da solo non basta a dire Mar del Plata.
    Triple("Mar del Plata", "Del Mar", "Del Mar"),
  )

  @Test fun `le parole comuni sono dell'utente, o di nessuno`() = places(
    Triple("Casa mare", "al mare", "Casa mare salvato"),
    Triple("Casa montagna", "in montagna", "Casa montagna salvato"),
    Triple("Casa mare", "mare", "Casa mare salvato"),
    Triple("Nonna", "dalla nonna", "Nonna salvato"),
    Triple("Casa dei nonni", "dai nonni", "Casa dei nonni salvato"),
    Triple("Le Eolie", "alle Eolie", "Le Eolie salvato"),
    Triple(null, "al mare", null),
    Triple(null, "dal mare", null),
    Triple(null, "mare", null),
    Triple(null, "in montagna", null),
    Triple(null, "at the beach", null),
    // Un nome che comincia soltanto cosi': Nonnamgi e' in Corea.
    Triple(null, "dalla nonna", null),
    // Questi pero' sono due paesi.
    Triple(null, "a Montagna", "Montagna"),
    Triple(null, "Campagna", "Campagna"),
  )

  @Test fun `si riprova in inglese solo se in italiano non c'e' niente, e dopo aver tolto le parole di contorno`() = runTest {
    val asked = mutableListOf<String>()
    fun languages() = asked.map { it.substringAfter("language=").substringBefore('&') }
    val resolver = searchingResolver(emptyList(), asked) { name ->
      if (name.equals("Milano", true)) "Milano" else "Reggio Emilia".takeIf { name.equals(it, true) && languages().last() == "en" }
    }
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.ITALY)
      assertEquals("Milano", resolver.resolve("a Milano", null)?.name)
      assertEquals(listOf("it", "it"), languages())
      asked.clear()
      assertEquals("Reggio Emilia", resolver.resolve("a Reggio Emilia", null)?.name)
      assertEquals(listOf("it", "it", "en", "en"), languages())
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test fun `una domanda senza nome non e' un posto`() = runTest {
    assertNull(realResolver(listOf(saved(1, "Milano", null)), null).resolve("?", null))
  }

  /** Trovata la frase intera, anche con un altro nome, non si chiede altro alla rete. */
  @Test fun `un nome in un'altra lingua si cerca una volta sola`() = runTest {
    for (text in listOf("The Hague" to "L'Aia", "Al Qahirah" to "Il Cairo")) {
      val asked = mutableListOf<String>()
      assertEquals(text.second, searchingResolver(emptyList(), asked) { text.second }.resolve(text.first, null)?.name)
      assertEquals("$asked", 1, asked.size)
    }
  }

  @Test fun `senza rete un pezzo del nome basta a trovare il posto salvato`() = runTest {
    val offline = searchingResolver(listOf(saved(1, "Milano Marittima", null), saved(2, "Casa al mare", null))) { throw IOException("senza rete") }
    for ((asked, place) in listOf("Marittima" to 1L, "a Marittima" to 1L, "al mare" to 2L, "mare" to 2L)) {
      assertEquals(asked, place, offline.resolve(asked, null)?.placeId)
    }
  }

  // ── Senza rete ─────────────────────────────────────────────────────────────────────────────────────────

  @Test fun `senza rete si dice che manca la rete, non che il posto non esiste`() = runTest {
    val offline = searchingResolver(listOf(saved(1, "Milano", null))) { throw IOException("senza rete") }
    val broken = searchingResolver(emptyList()) { throw IllegalStateException("HTTP 503") }
    val gone = "Manca la rete: adesso non posso cercare questa località."
    assertEquals(gone, SunTool(offline).run(where("Oslo"), ctx()).text.removePrefix("errore: "))
    assertEquals("La ricerca delle località non risponde. Riprova fra poco.", SunTool(broken).run(where("Oslo"), ctx()).text.removePrefix("errore: "))
    assertEquals("You're offline: I can't look up this place now.", SunTool(offline).run(where("Oslo"), ctx(locale = Locale.ENGLISH)).text.removePrefix("errore: "))
    assertEquals(ToolOutcome.ERROR, SunTool(offline).run(where("Oslo"), ctx()).result?.outcome)

    val search = SearchPlaceTool(offline).run(buildJsonObject { put("nome", "Oslo") }, ctx())
    assertTrue(search.text, gone in search.text)
    // Prima di salvare si chiede conferma: anche li' si dice perche' non si puo'.
    val save = SavePlaceTool(offline) { emptyList() }.describe(buildJsonObject { put("nome", "Oslo") }, ctx())
    assertEquals(gone, save.detail)
    val agenda = AgendaWeatherTool(offline).run(buildJsonObject {
      put("eventi", buildJsonArray { add(buildJsonObject { put("titolo", "Cena"); put("inizio_iso", "2026-06-15T20:00:00"); put("luogo", "Oslo") }) })
    }, ctx())
    assertTrue(agenda.text, "Cena: $gone" in agenda.text)
    // In un confronto quello salvato risponde, e solo l'altro dice che manca la rete.
    store.write(snapshot(ResolvedPlace("Milano", null, 45.46, 9.19, WeatherSnapshot.keyFor(1), 1L, false, true, false), "Europe/Rome"))
    val compared = ComparePlacesTool(offline).run(buildJsonObject { put("luoghi", buildJsonArray { add("Milano"); add("Oslo") }) }, ctx()).text
    assertTrue(compared, "20 °C" in line(compared, "Milano") && gone in compared)

    // Con la rete, un nome che non esiste resta «non trovato».
    assertTrue("non trovata" in SunTool(realResolver(emptyList(), null)).run(where("Xyzzy"), ctx()).text)
  }

  // ── Le schede ──────────────────────────────────────────────────────────────────────────────────────────

  @Test fun `la scheda di un luogo Pampa, che ha il numero negativo, si tocca come le altre`() {
    val casa = ResolvedPlace("Casa", null, 43.77, 11.25, "place--27677101141097583", -27677101141097583L, false, true, false)
    val open = WeatherCardLinks.open(WeatherCardPage.HOURLY, casa)!!
    assertEquals("fluidweather://open/hourly?placeId=${Place.linkId(casa.placeId!!)}", open)
    // L'engine butta le schede con un indirizzo che non gli piace.
    assertTrue(open, Regex("[1-9][0-9]{0,18}").matches(open.substringAfter("placeId=")))
    val card = WeatherToolCards.weatherAlert("Casa", listOf(storm), ZoneId.of("Europe/Rome"), open)
    assertEquals(open, card?.open)
  }

  // ── A2 ─────────────────────────────────────────────────────────────────────────────────────────────────

  @Test fun `il sole di Tokyo e' nell'ora di Tokyo, e il giorno dura quello che deve`() = runTest {
    val out = SunTool(resolverForSky(tokyo)).answer(where("Tokyo"), ctx())
    assertTrue(out, line(out, "alba / tramonto").contains("04:25 / 18:5"))
    assertTrue(out, line(out, "durata del giorno").contains("14 h 3"))
    assertTrue(out, line(out, "fuso orario").contains("Asia/Tokyo"))
  }

  @Test fun `domani a Tokyo e' il domani di Tokyo`() = runTest {
    // Le 18 a Roma del 15 giugno sono gia' l'una di notte del 16 a Tokyo: «domani» la' e' il 17.
    val evening = Instant.parse("2026-06-15T16:00:00Z").toEpochMilli()
    val res = RuntimeEnvironment.getApplication().resources
    val late = ToolContext({ error("sources") }, { UnitFormatter(res, UnitPreferences.METRIC, Locale.ITALIAN) }, { res }, Locale.ITALIAN,
      ZoneId.of("Europe/Rome"), evening, roma, false, ActionSink.Disabled)
    val sun = SunTool(resolverForSky(tokyo)).answer(where("Tokyo", "data" to "domani"), late)
    assertTrue(sun, line(sun, "giorno").contains("17"))
    val moon = MoonTool(resolverForSky(tokyo)).answer(where("Tokyo", "data" to "oggi"), late)
    assertTrue(moon, line(moon, "giorno").contains("16"))
    assertTrue(moon, line(moon, "fuso orario").contains("Asia/Tokyo"))
  }

  @Test fun `un'allerta di Tokyo dice le ore di Tokyo, nel testo e nella scheda`() = runTest {
    val tool = OfficialAlertsTool(Resolver(tokyo)) { _, _, _ -> "JP" to CapResolution(listOf(storm), coverage = AlertCoverage.COVERED) }
    val out: ToolOutput = tool.run(where("Tokyo"), ctx())
    assertTrue(out.text, line(out.text, "  da").contains("19:00"))
    assertTrue(out.text, line(out.text, "  fino a").contains("01:00"))
    assertTrue(out.text, line(out.text, "fuso orario").contains("Asia/Tokyo"))
    val card = out.result?.card!!
    assertTrue("$card", "T19:00" in card.fields["from"].toString() && "+09:00" in card.fields["from"].toString())
  }

  private val storm get() = OfficialAlert(
    id = "jma-1", source = OfficialAlertSource.METEOALARM, event = "Tifone", severity = "Red", headline = null, description = null,
    instruction = null, areaDescription = null, sender = null, onsetMillis = now, expiresMillis = now + 6 * hour, link = null,
  )

  @Test fun `la qualita' dell'aria di Tokyo nell'ora di Tokyo`() = runTest {
    val seconds = now / 1_000
    val air = """{"current":{"european_aqi":30,"pm10":12.0},"hourly":{"time":[${(1..3).joinToString { "${seconds + it * 3_600}" }}],"european_aqi":[20,40,60]}}"""
    val http = object : EngineHttp() { override suspend fun readText(url: String, headers: Map<String, String>) = air }
    val sources = sourcesWith("airQualityClient" to AirQualityClient(providerHttp(http)) { now })
    val out = AirQualityTool(resolverForSky(tokyo)).answer(where("Tokyo"), ctx(sources = { sources }))
    assertTrue(out, "20 (20:00) a 60 (22:00)" in line(out, "prossime 12 ore"))
  }

  @Test fun `i servizi a confronto su Tokyo nell'ora di Tokyo`() = runTest {
    store.write(snapshot(tokyo.copy(snapshotKey = WeatherSnapshot.keyFor(tokyo.placeId!!)), tokyo.zoneId))
    val compared = ProviderComparisonTool(resolverForSky(tokyo)).answer(where("Tokyo", "variabile" to "temperatura"), ctx())
    assertTrue(compared, compared.lines().any { it.startsWith("19:00 fuso 20") })
  }

  @Test fun `il confronto fra i servizi e quello fra i posti usano l'ora di ogni posto`() = runTest {
    val out = ComparePlacesTool(Resolver(tokyo, roma)).answer(buildJsonObject {
      put("luoghi", buildJsonArray { add("Roma"); add("Tokyo") })
      put("fra_ore", 3)
    }, ctx())
    assertTrue(out, line(out, "Roma").contains("15:00"))
    assertTrue(out, line(out, "Tokyo").contains("22:00"))
    assertFalse("l'ora del telefono non vale per tutti: $out", line(out, "momento").contains(":00"))
  }

  @Test fun `un posto senza fuso salvato lo prende dalla sua previsione`() = runTest {
    val kathmandu = tokyo.copy(name = "Kathmandu", latitude = 27.72, longitude = 85.32, zoneId = null)
    val resolver = Resolver(kathmandu, zoneOf = { "Asia/Kathmandu" })
    val local = resolver.contextAt(kathmandu, ctx())
    assertEquals(ZoneId.of("Asia/Kathmandu"), local.zone)
    assertEquals(1, resolver.downloads)
    // Con il fuso gia' noto non serve nessun giro di rete.
    val known = Resolver(tokyo)
    assertEquals(ZoneId.of("Asia/Tokyo"), known.contextAt(tokyo, ctx()).zone)
    assertEquals(0, known.downloads)
  }

  /** SunTool e MoonTool vogliono il risolutore vero: basta un posto salvato, senza rete. */
  private fun resolverForSky(place: ResolvedPlace): PlaceResolver =
    realResolver(listOf(SavedLocationEntity(place.placeId!!, place.name, null, place.latitude, place.longitude, 0, place.zoneId)), null)

  // ── A4 ─────────────────────────────────────────────────────────────────────────────────────────────────

  @Test fun `chiedere lo stato della taratura non pretende conferma, avviarla si'`() = runTest {
    val state = CalibrationStateTool { null to null }
    assertFalse(state.needsConfirmation)
    assertFalse(state.isAction)
    // Un cliente che manda ancora «avvia» riceve lo stato, e niente parte.
    val out = state.run(JsonObject(mapOf("avvia" to JsonPrimitive("si"))), ctx())
    assertTrue(out.text, out.text.contains("mai fatta"))
    assertTrue(out.text, out.text.contains("avvia_taratura"))
    val start = StartCalibrationTool { null }
    assertTrue(start.needsConfirmation)
    assertTrue(start.isAction)
  }
}
