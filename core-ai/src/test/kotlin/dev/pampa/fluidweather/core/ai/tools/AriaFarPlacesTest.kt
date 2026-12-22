package dev.pampa.fluidweather.core.ai.tools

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
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.core.weather.GeocodingClient
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.UrlCache
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import java.lang.reflect.Proxy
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

  private fun ctx(selected: ResolvedPlace? = roma): ToolContext {
    val res = RuntimeEnvironment.getApplication().resources
    return ToolContext(
      sourcesProvider = { error("sources") },
      unitsProvider = { UnitFormatter(res, UnitPreferences.METRIC, Locale.ITALIAN) },
      resourcesProvider = { res }, locale = Locale.ITALIAN, zone = ZoneId.of("Europe/Rome"), nowMillis = now,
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
  private fun realResolver(saved: List<SavedLocationEntity>, found: String?, asked: MutableList<String> = mutableListOf()): PlaceResolver {
    val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SavedLocationsDao::class.java)) { _, method, _ ->
      when (method.name) { "all" -> flowOf(saved); "listAll" -> saved; else -> error(method.name) }
    } as SavedLocationsDao
    val http = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String {
        asked += url
        return found?.let {
          """{"results":[{"id":99,"name":"$it","latitude":44.28,"longitude":12.35,"admin1":"Emilia-Romagna","timezone":"Europe/Rome"}]}"""
        } ?: """{"generationtime_ms":0.1}"""
      }
    }
    val unsafe = Class.forName("sun.misc.Unsafe").let { type -> type to type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) }
    val sources = unsafe.first.getMethod("allocateInstance", Class::class.java).invoke(unsafe.second, AiDataSources::class.java) as AiDataSources
    fun set(name: String, value: Any) = AiDataSources::class.java.getDeclaredField(name).apply { isAccessible = true }.set(sources, value)
    set("savedLocations", SavedLocationsRepository(dao))
    set("selectedPlaceStore", SelectedPlaceStore())
    set("geocodingClient", GeocodingClient(ProviderHttp(http, UrlCache(Files.createTempDirectory("geo").toFile()), conditionalRequests = false)))
    return PlaceResolver(sources)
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
    val alert = OfficialAlert(
      id = "jma-1", source = OfficialAlertSource.METEOALARM, event = "Tifone", severity = "Red", headline = null, description = null,
      instruction = null, areaDescription = null, sender = null, onsetMillis = now, expiresMillis = now + 6 * hour, link = null,
    )
    val tool = OfficialAlertsTool(Resolver(tokyo)) { _, _, _ -> "JP" to CapResolution(listOf(alert), coverage = AlertCoverage.COVERED) }
    val out: ToolOutput = tool.run(where("Tokyo"), ctx())
    assertTrue(out.text, line(out.text, "  da").contains("19:00"))
    assertTrue(out.text, line(out.text, "  fino a").contains("01:00"))
    assertTrue(out.text, line(out.text, "fuso orario").contains("Asia/Tokyo"))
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
