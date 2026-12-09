package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata2bHttpAndCapTest {

  @Test
  fun `ProviderHttp usa ETag e gestisce 304 Not Modified senza riscaricare il corpo`() = runBlocking {
    var clock = 1_781_517_600_000L
    val seenIfNoneMatch = mutableListOf<String?>()
    var getCalls = 0
    val fakeEngine = object : EngineHttp() {
      override suspend fun get(
        url: String,
        headers: Map<String, String>,
        ifNoneMatch: String?,
        ifModifiedSince: String?,
      ): EngineHttpResponse {
        getCalls++
        seenIfNoneMatch += ifNoneMatch
        return if (ifNoneMatch == "\"v1\"") {
          EngineHttpResponse(
            statusCode = 304,
            headers = mapOf("ETag" to listOf("\"v1\"")),
            body = null,
            etag = "\"v1\"",
            lastModified = null,
            notModified = true,
          )
        } else {
          EngineHttpResponse(
            statusCode = 200,
            headers = mapOf("ETag" to listOf("\"v1\"")),
            body = """{"ok":true,"v":1}""",
            etag = "\"v1\"",
            lastModified = null,
            notModified = false,
          )
        }
      }
    }
    val cacheDir = Files.createTempDirectory("ondata2b-etag").toFile()
    val http = ProviderHttp(
      http = fakeEngine,
      cache = UrlCache(cacheDir, clock = { clock }),
      clock = { clock },
      conditionalRequests = true,
    )
    val url = "https://example.test/weather.json"

    // 1) Prima chiamata: 200 OK salva corpo + ETag.
    val first = http.readTextTimed(url, maxAgeMillis = 10 * 60_000L)
    assertEquals("""{"ok":true,"v":1}""", first.value)
    assertEquals(1, getCalls)
    assertEquals(null, seenIfNoneMatch.last())

    // 2) Entro TTL (5 min): cache hit puro, zero rete.
    clock += 5 * 60_000L
    val cached = http.readTextTimed(url, maxAgeMillis = 10 * 60_000L)
    assertEquals(first.value, cached.value)
    assertEquals(1, getCalls)

    // 3) Oltre TTL (20 min): manda If-None-Match: "v1", riceve 304, aggiorna timestamp e riusa il corpo!
    clock += 20 * 60_000L
    val revalidated = http.readTextTimed(url, maxAgeMillis = 10 * 60_000L)
    assertEquals(first.value, revalidated.value)
    assertEquals(2, getCalls)
    assertEquals("\"v1\"", seenIfNoneMatch.last())
    assertEquals(clock, revalidated.downloadedAtMillis)

    // 4) Subito dopo 304: di nuovo fresco in cache senza rete.
    clock += 2 * 60_000L
    val afterTouch = http.readTextTimed(url, maxAgeMillis = 10 * 60_000L)
    assertEquals(first.value, afterTouch.value)
    assertEquals(2, getCalls)
  }

  @Test
  fun `i riferimenti CAP si leggono dal piu' vecchio anche con un mittente email`() {
    val raw = "w-nws.webmaster@noaa.gov,urn:oid:B,2024-05-01T12:00:00-05:00 " +
      "w-nws.webmaster@noaa.gov,urn:oid:A,2024-05-01T10:00:00-05:00 " +
      "w-nws.webmaster@noaa.gov,urn:oid:B,2024-05-01T12:00:00-05:00"
    assertEquals(listOf("urn:oid:A", "urn:oid:B"), CapLifecycleResolver.parseReferences(raw))
    // Senza `sent` resta l'ordine della fonte; gli id compositi della app perdono solo l'area.
    assertEquals(listOf("cap-2", "cap-1"), CapLifecycleResolver.parseReferences("cap-2 cap-1@Toscana"))
    // Un'area con le virgole nel nome non e' una tripla CAP.
    assertEquals("X", CapLifecycleResolver.baseIdentifier("X@Cumbria, Lancashire, Merseyside"))
  }

  @Test
  fun `un Cancel NWS ritira la catena sotto qualunque anello sia nota`() {
    val now = 1_781_517_600_000L
    fun nws(id: String, msgType: String = "Alert", refs: List<String> = emptyList()) = OfficialAlert(
      id, OfficialAlertSource.NWS, "Flood Warning", "Severe", null, null, null, "Calcasieu, LA", "NWS",
      now - 600_000L, now + 3_600_000L, null, msgType = msgType, references = refs,
    )
    val resolved = CapLifecycleResolver.resolve(listOf(nws("urn:D", "Cancel", listOf("urn:A", "urn:B", "urn:C"))), now)
    assertTrue("NWS|urn:A" in resolved.cancelledLineages)
    assertTrue("NWS|urn:C" in resolved.cancelledLineages)
  }

  @Test
  fun `UrlCache scrive il corpo per intero e non lascia temporanei ne' validatori vecchi`() {
    val dir = Files.createTempDirectory("urlcache").toFile()
    val cache = UrlCache(dir) { 1_000_000L }
    val url = "https://example.test/forecast?lat=43.77&lon=11.25"
    cache.write(url, "uno", etag = "\"v1\"")
    assertEquals("\"v1\"", cache.readEntry(url)?.etag)

    cache.write(url, "due")
    val entry = cache.readEntry(url)
    assertEquals("due", entry?.text)
    assertEquals("Un corpo nuovo senza validatori non eredita l'ETag di quello vecchio", null, entry?.etag)
    assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
  }

  @Test
  fun `UrlCache toglie i temporanei lasciati da un processo ucciso ma non quelli recenti`() {
    val dir = Files.createTempDirectory("urlcache-sweep").toFile()
    val now = System.currentTimeMillis()
    val stale = java.io.File(dir, "abc.json123.part").apply { writeText("mezzo"); setLastModified(now - 2 * 3_600_000L) }
    val fresh = java.io.File(dir, "def.json456.part").apply { writeText("in corso") }
    UrlCache(dir).write("https://example.test/b", "corpo")
    assertFalse(stale.exists())
    assertTrue("Puo' essere una scrittura in corso", fresh.exists())
  }

  @Test
  fun `CapPolygonMath riconosce il punto dentro e fuori da un poligono CAP`() {
    val squareCap = CapPolygonMath.parseCapRing("43.0,11.0 43.0,12.0 44.0,12.0 44.0,11.0 43.0,11.0")
    assertTrue(CapPolygonMath.pointInRing(43.5, 11.5, squareCap))
    assertFalse(CapPolygonMath.pointInRing(45.0, 11.5, squareCap))
    // Coordinate fuori dominio o meno di 3 vertici: nessun poligono, nessun match.
    assertTrue(CapPolygonMath.parseCapRing("43.0,11.0 95.0,12.0").isEmpty())
  }

  @Test
  fun `CapLifecycleResolver gestisce Cancel, Update, scadenze e ordinamento per gravita`() {
    val now = 1_781_517_600_000L
    fun alert(
      id: String,
      severity: String,
      msgType: String = "Alert",
      refs: List<String> = emptyList(),
      expires: Long = now + 3_600_000L,
    ) = OfficialAlert(
      id = id,
      source = OfficialAlertSource.METEOALARM,
      event = "Temporale $id",
      severity = severity,
      headline = null,
      description = null,
      instruction = null,
      areaDescription = "Toscana",
      sender = "DPC",
      onsetMillis = now - 600_000L,
      expiresMillis = expires,
      link = null,
      msgType = msgType,
      references = refs,
    )

    val raw = listOf(
      alert("cap-1@Toscana", "Moderate"),
      alert("cap-2@Toscana", "Severe", msgType = "Update", refs = listOf("cap-1")), // sostituisce cap-1
      alert("cap-3@Toscana", "Moderate"),
      alert("cap-cancel-3", "Minor", msgType = "Cancel", refs = listOf("cap-3")), // cancella cap-3
      alert("cap-4@Toscana", "Extreme"),
      alert("cap-expired@Toscana", "Severe", expires = now - 1_000L), // scaduta
    )

    val resolved = CapLifecycleResolver.resolve(raw, now)
    assertEquals(listOf("cap-4@Toscana", "cap-2@Toscana"), resolved.active.map { it.id })
    assertTrue("cap-3" in resolved.cancelledIds || "cap-3@Toscana" in resolved.cancelledIds)
    assertFalse(resolved.active.any { it.msgType.equals("Cancel", ignoreCase = true) })
    // La famiglia cancellata arriva al ciclo, che ritira la notifica gia' in tendina.
    assertTrue(alert("cap-3@Toscana", "Moderate").lineageKey() in resolved.cancelledLineages)
    assertFalse(alert("cap-4@Toscana", "Extreme").lineageKey() in resolved.cancelledLineages)
  }

  @Test
  fun `OfficialAlertsClient legge il feed ATOM reale di Meteoalarm con message_type e geocodici, una sola richiesta`() = runBlocking {
    val now = 1_781_517_600_000L
    // Ricalcato sul feed italiano vero (2026-12-08): `cap:message_type`, geocodici senza prefisso.
    val atomXml = """
      <?xml version="1.0" encoding="UTF-8"?>
      <feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2">
        <entry>
          <cap:geocode>
            <valueName>EMMA_ID</valueName>
            <value>IT009</value>
          </cap:geocode>
          <cap:areaDesc>Toscana</cap:areaDesc>
          <cap:event>Yellow Rain Warning</cap:event>
          <cap:expires>2027-01-01T00:00:00+00:00</cap:expires>
          <cap:onset>2026-06-15T09:00:00+00:00</cap:onset>
          <cap:severity>Moderate</cap:severity>
          <cap:message_type>Update</cap:message_type>
          <cap:status>Actual</cap:status>
          <cap:identifier>2.49.0.0.380.3.IT.1</cap:identifier>
          <id>atom-1</id>
          <title>Yellow Rain Warning issued for Italy - Toscana</title>
        </entry>
        <entry>
          <cap:areaDesc>Sicilia</cap:areaDesc>
          <cap:event>Yellow Wind Warning</cap:event>
          <cap:expires>2027-01-01T00:00:00+00:00</cap:expires>
          <cap:severity>Moderate</cap:severity>
          <cap:message_type>Alert</cap:message_type>
          <cap:status>Actual</cap:status>
          <cap:identifier>2.49.0.0.380.3.IT.2</cap:identifier>
          <id>atom-2</id>
          <title>Yellow Wind Warning issued for Italy - Sicilia</title>
        </entry>
      </feed>
    """.trimIndent()
    val urls = mutableListOf<String>()
    val client = OfficialAlertsClient(
      ProviderHttp(
        http = object : EngineHttp() {
          override suspend fun readText(url: String, headers: Map<String, String>): String {
            urls += url
            return if (url.contains("meteoalarm-legacy-atom-italy")) atomXml else error("unexpected $url")
          }
        },
        cache = UrlCache(Files.createTempDirectory("ondata2b-atom").toFile(), clock = { now }),
        clock = { now },
      ),
      clock = { now },
    )
    val res = client.forPointResolved(43.77, 11.25, "IT", listOf("Toscana"))
    assertEquals("Niente API EDR (chiede autenticazione): solo il feed pubblico", 1, urls.size)
    val alert = res.active.single()
    assertEquals("2.49.0.0.380.3.IT.1@Toscana", alert.id)
    assertEquals("Update", alert.msgType)
    assertEquals("IT009", alert.geocodes["EMMA_ID"])
    assertEquals("METEOALARM|it009|rain warning|20619", alert.lineageKey())
  }
}
