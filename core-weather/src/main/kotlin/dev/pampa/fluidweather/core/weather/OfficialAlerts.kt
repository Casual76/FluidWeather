package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import java.io.StringReader
import java.time.OffsetDateTime
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** Senza paese non si sa nemmeno se ci sia un servizio per il punto. */
enum class AlertCoverage { COVERED, UNKNOWN, NOT_COVERED, OFF }

/**
 * Risultato della risoluzione CAP 1.2: allerte attive ordinate per gravita', ID cancellati e
 * famiglie ([OfficialAlert.lineageKey]) cancellate, da cui il ciclo ritira la notifica gia' in tendina.
 */
data class CapResolution(
  val active: List<OfficialAlert>,
  val cancelledIds: Set<String> = emptySet(),
  val cancelledLineages: Set<String> = emptySet(),
  val coverage: AlertCoverage = AlertCoverage.UNKNOWN,
  /** Download o riconvalida del feed, mai l'istante di lettura della cache. */
  val downloadedAtMillis: Long? = null,
  /** L'area cercata nel feed, uguale finche' il punto ci resta dentro; null se il feed non si e' potuto leggere. */
  val area: String? = null,
  /** Il servizio del paese; null se non c'e' o se il paese non si sa. */
  val source: OfficialAlertSource? = null,
)

/**
 * Le allerte ufficiali, dal servizio che ha giurisdizione sul punto: NWS negli Stati Uniti
 * (per coordinate esatte), Meteoalarm in Europa (per paese, poi per area). Il testo arriva
 * cosi' com'e': il canale lo dice, e il piano lo pretende — "testo non reinterpretato, fonte in
 * chiaro".
 *
 * Meteoalarm nel feed ATOM "legacy" non porta poligoni ma nomi di area (regioni in Italia,
 * dipartimenti in Francia, Landkreise in Germania): il punto si abbina per NOME, coi nomi
 * amministrativi che il geocoder da' nella lingua del paese ([MeteoalarmAreas]). Chi non si
 * riconosce e' [AlertCoverage.UNKNOWN], mai «nessuna allerta». Se una voce porta un
 * `<cap:polygon>`, vince il poligono.
 *
 * Perche' non l'API EDR di Meteoalarm (`api.meteoalarm.org/edr/v1`): verificato il 2026-12-08,
 * risponde solo con autenticazione (401) e solo alla query `locations` (la `position` e' 404).
 * Una chiave non si mette in un'app: il feed ATOM pubblico resta la fonte.
 *
 * Sopra i due parser lavora il risolutore CAP 1.2 ([CapLifecycleResolver]): `Cancel`, `Update`
 * (`references`), scadenze e ordinamento per gravita'.
 */
class OfficialAlertsClient(
  private val http: ProviderHttp,
  private val clock: () -> Long = System::currentTimeMillis,
) {

  suspend fun forPoint(
    latitude: Double,
    longitude: Double,
    countryCode: String?,
    areaCandidates: List<String>,
  ): List<OfficialAlert> = forPointResolved(latitude, longitude, countryCode, areaCandidates).active

  suspend fun forPointResolved(
    latitude: Double,
    longitude: Double,
    countryCode: String?,
    areaCandidates: List<String>,
  ): CapResolution = when {
    countryCode.isNullOrBlank() -> CapResolution(emptyList(), coverage = AlertCoverage.UNKNOWN)
    countryCode.uppercase() in NWS_COUNTRIES -> {
      val feed = nwsTimed(latitude, longitude)
      CapLifecycleResolver.resolve(feed.value, clock()).copy(
        coverage = AlertCoverage.COVERED, downloadedAtMillis = feed.downloadedAtMillis,
        area = MeteoalarmAreas.areaOf(countryCode, areaCandidates), source = OfficialAlertSource.NWS,
      )
    }
    else -> meteoalarmFeed(countryCode, areaCandidates, latitude, longitude)?.let { feed ->
      CapLifecycleResolver.resolve(feed.alerts, clock()).copy(
        coverage = feed.coverage, downloadedAtMillis = feed.downloadedAtMillis,
        area = MeteoalarmAreas.areaOf(countryCode, areaCandidates), source = OfficialAlertSource.METEOALARM,
      )
    } ?: CapResolution(emptyList(), coverage = AlertCoverage.NOT_COVERED)
  }

  suspend fun nws(latitude: Double, longitude: Double): List<OfficialAlert> = nwsTimed(latitude, longitude).value

  private suspend fun nwsTimed(latitude: Double, longitude: Double): Downloaded<List<OfficialAlert>> {
    val (lat, lon) = WeatherPoint.round(latitude, longitude)
    val url = "https://api.weather.gov/alerts/active?point=$lat,$lon"
    val feed = http.readJsonTimed(url, ALERTS_TTL_MILLIS, mapOf("Accept" to "application/geo+json"))
    require(feed.value["features"] is JsonArray)
    return Downloaded(NwsAlertsParser.parse(feed.value), feed.downloadedAtMillis)
  }

  suspend fun meteoalarm(
    countryCode: String,
    areaCandidates: List<String>,
    latitude: Double? = null,
    longitude: Double? = null,
  ): List<OfficialAlert> = meteoalarmFeed(countryCode, areaCandidates, latitude, longitude)?.alerts.orEmpty()

  private data class AreaFeed(
    val alerts: List<OfficialAlert>,
    val coverage: AlertCoverage,
    val downloadedAtMillis: Long,
  )

  private suspend fun meteoalarmFeed(
    countryCode: String,
    areaCandidates: List<String>,
    latitude: Double?,
    longitude: Double?,
  ): AreaFeed? {
    val slug = MeteoalarmFeeds.slugFor(countryCode) ?: return null
    // Meteoalarm restituisce Atom ma risponde 406 sia al JSON predefinito sia ad Atom da solo.
    val xml = http.readTextTimed(
      "https://feeds.meteoalarm.org/feeds/meteoalarm-legacy-atom-$slug",
      ALERTS_TTL_MILLIS,
      headers = mapOf("Accept" to "*/*"),
    )
    val point = if (latitude != null && longitude != null && latitude.isFinite() && longitude.isFinite()) latitude to longitude else null
    val entries = MeteoalarmFeedParser.parse(xml.value, latitude = point?.first, longitude = point?.second)
    val here = entries.filter { it.polygonMatched ?: MeteoalarmAreas.matches(countryCode, it.alert.areaDescription, areaCandidates) }
    val warnings = entries.filter { it.alert.isWarning(clock()) }
    // Il silenzio del feed vale solo se si sa dov'e' il punto: nessuna voce per tutto il paese, un'area
    // riconosciuta, o un nome che si sa escludere. Un'area mai vista resta un dubbio, non un «no».
    val located = here.any { it in warnings } || MeteoalarmAreas.canRuleOut(
      countryCode, warnings.filter { it.polygonMatched == null }.map { it.alert.areaDescription }, areaCandidates,
    ) || warnings.all { it.polygonMatched != null }
    // Un `Cancel` passa sempre al risolutore, che ne ricava cosa ritirare.
    val alerts = entries.filter { it in here || it.alert.isCancel() }.map { it.alert }
    return AreaFeed(alerts, if (located) AlertCoverage.COVERED else AlertCoverage.UNKNOWN, xml.downloadedAtMillis)
  }

  private fun OfficialAlert.isCancel() = msgType.equals("Cancel", ignoreCase = true)

  private fun OfficialAlert.isWarning(nowMillis: Long) =
    !isCancel() && level != OfficialAlertLevel.GREEN && isActive(nowMillis)

  companion object {
    private val NWS_COUNTRIES = setOf("US", "PR", "GU", "VI", "AS", "MP")
    /** Dieci minuti: un'allerta nuova deve arrivare in fretta, e i feed reggono il ritmo. */
    const val ALERTS_TTL_MILLIS = 10 * 60_000L
  }
}

/**
 * Risolutore del ciclo di vita CAP 1.2 (`msgType`, `references`, scadenze):
 * - un `Cancel` cancella tutti gli ID citati in `references` e non entra mai tra le allerte attive;
 * - una voce verde di Meteoalarm («niente da temere») vale come un `Cancel` della sua famiglia;
 * - un `Update` sostituisce gli ID citati in `references` cosi' l'utente vede solo l'ultima versione;
 * - le allerte gia' scadute (`expiresMillis <= nowMillis`) vengono filtrate;
 * - ordina le allerte attive per gravita' decrescente (`Extreme > Severe > Moderate > Minor`).
 */
object CapLifecycleResolver {

  fun resolve(alerts: List<OfficialAlert>, nowMillis: Long): CapResolution {
    if (alerts.isEmpty()) return CapResolution(emptyList())
    val cancelledRawIds = mutableSetOf<String>()
    val supersededRawIds = mutableSetOf<String>()

    for (alert in alerts) {
      val type = alert.msgType?.trim()?.lowercase()
      if (type == "cancel") {
        cancelledRawIds += alert.id
        cancelledRawIds += baseIdentifier(alert.id)
        alert.references.forEach { ref ->
          cancelledRawIds += ref
          cancelledRawIds += baseIdentifier(ref)
        }
      } else if (type == "update") {
        alert.references.forEach { ref ->
          supersededRawIds += ref
          supersededRawIds += baseIdentifier(ref)
        }
      }
    }

    val cancelledAlertIds = mutableSetOf<String>()
    val cancelledLineages = mutableSetOf<String>()
    val active = mutableListOf<OfficialAlert>()
    for (alert in alerts) {
      val baseId = baseIdentifier(alert.id)
      val type = alert.msgType?.trim()?.lowercase()
      // Tutte le chiavi candidate: una catena NWS puo' essere nota sotto un qualsiasi suo anello.
      if (type == "cancel" || alert.level == OfficialAlertLevel.GREEN) {
        cancelledAlertIds += alert.id
        cancelledLineages += alert.lineageKeyCandidates()
        continue
      }
      if (alert.id in cancelledRawIds || baseId in cancelledRawIds) {
        cancelledAlertIds += alert.id
        cancelledLineages += alert.lineageKeyCandidates()
        continue
      }
      if (alert.id in supersededRawIds || baseId in supersededRawIds) {
        continue
      }
      if (alert.expiresMillis != null && alert.expiresMillis!! <= nowMillis) {
        continue
      }
      active += alert
    }

    val deduped = active
      .distinctBy { it.id }
      .sortedWith(
        compareByDescending<OfficialAlert> { it.severityRank() }
          .thenBy { it.onsetMillis ?: Long.MAX_VALUE }
          .thenBy { it.id },
      )
    // Una famiglia ancora viva in un'altra voce (es. Cancel di un'area e Update nella stessa) non si ritira.
    val stillActive = deduped.flatMapTo(mutableSetOf()) { it.lineageKeyCandidates() }
    return CapResolution(
      active = deduped,
      cancelledIds = cancelledAlertIds + cancelledRawIds,
      cancelledLineages = cancelledLineages - stillActive,
    )
  }

  /** Estrae l'identificativo CAP puro da un id composito `identifier@area` o tripla CAP `sender,id,sent`. */
  fun baseIdentifier(idOrRef: String): String {
    val trimmed = idOrRef.trim()
    // Formato CAP 1.2 `<references>`: `sender,identifier,sent` separato da virgole. Prima la tripla: il
    // mittente e' spesso un indirizzo (`w-nws.webmaster@noaa.gov`) e il taglio a `@` lo prenderebbe per l'id.
    // E' una tripla solo con tre parti e un `sent` vero: un id composito `identificativo@area` con le
    // virgole nel nome dell'area («Cumbria, Lancashire, Merseyside») non lo e'.
    val commaParts = trimmed.split(',')
    if (commaParts.size == 3 && commaParts[1].isNotBlank() && parseSentMillis(commaParts[2]) != null) {
      return commaParts[1].trim()
    }
    return trimmed.substringBefore('@').trim()
  }

  /**
   * Parsa il campo CAP `<references>` (elenco separato da spazi di `sender,identifier,sent` o ID), dal
   * riferimento piu' vecchio: la radice della catena fa da chiave di famiglia ([OfficialAlert.lineageKey]).
   * Senza `sent` leggibile l'ordine resta quello della fonte, in coda.
   */
  fun parseReferences(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.trim()
      .split(Regex("\\s+"))
      .mapNotNull { token -> baseIdentifier(token).takeIf { it.isNotEmpty() }?.let { it to referenceSentMillis(token) } }
      .oldestFirst()
  }

  /** L'istante `sent` di un riferimento CAP `sender,identifier,sent`, se c'e' ed e' leggibile. */
  internal fun referenceSentMillis(token: String): Long? =
    token.trim().split(',').takeIf { it.size >= 3 }?.get(2)?.let { parseSentMillis(it) }

  internal fun parseSentMillis(text: String): Long? =
    runCatching { java.time.OffsetDateTime.parse(text.trim()).toInstant().toEpochMilli() }.getOrNull()

  /** Ordinamento stabile per `sent`: chi non lo dichiara resta nell'ordine della fonte, dopo gli altri. */
  internal fun List<Pair<String, Long?>>.oldestFirst(): List<String> =
    sortedBy { it.second ?: Long.MAX_VALUE }.map { it.first }.distinct()
}

/** Geometria pura point-in-polygon (ray-casting 2D) per i poligoni CAP (`lat,lon lat,lon ...`). */
object CapPolygonMath {

  fun parseCapRing(capPolygon: String): List<Pair<Double, Double>> {
    val pts = capPolygon.trim().split(Regex("\\s+")).mapNotNull { pair ->
      val parts = pair.split(',')
      if (parts.size != 2) return@mapNotNull null
      val lat = parts[0].toDoubleOrNull()?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return@mapNotNull null
      val lon = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return@mapNotNull null
      lat to lon
    }
    return if (pts.size >= 3) pts else emptyList()
  }

  fun pointInRing(latitude: Double, longitude: Double, ring: List<Pair<Double, Double>>): Boolean {
    if (ring.size < 3 || !latitude.isFinite() || !longitude.isFinite()) return false
    var inside = false
    var j = ring.size - 1
    for (i in ring.indices) {
      val (yi, xi) = ring[i]
      val (yj, xj) = ring[j]
      val intersects = ((yi > latitude) != (yj > latitude)) &&
        (longitude < (xj - xi) * (latitude - yi) / (yj - yi) + xi)
      if (intersects) inside = !inside
      j = i
    }
    return inside
  }
}

/** Il parser delle allerte NWS (`/alerts/active?point=`): GeoJSON, `features[].properties`. */
object NwsAlertsParser {

  fun parse(root: JsonElement): List<OfficialAlert> =
    root["features"].asArray().mapNotNull { feature ->
      val p = feature["properties"] ?: return@mapNotNull null
      // Solo gli avvisi reali: i test e gli esercizi del servizio non sono meteo.
      if (p["status"].string()?.equals("Actual", ignoreCase = true) == false) return@mapNotNull null
      OfficialAlert(
        id = p["id"].string() ?: feature["id"].string() ?: return@mapNotNull null,
        source = OfficialAlertSource.NWS,
        event = p["event"].string() ?: return@mapNotNull null,
        severity = p["severity"].string(),
        headline = p["headline"].string(),
        description = p["description"].string(),
        instruction = p["instruction"].string(),
        areaDescription = p["areaDesc"].string(),
        sender = p["senderName"].string(),
        onsetMillis = parseIsoMillis(p["onset"].string() ?: p["effective"].string()),
        expiresMillis = parseIsoMillis(p["ends"].string() ?: p["expires"].string()),
        link = p["@id"].string() ?: feature["id"].string(),
        msgType = p["messageType"].string() ?: p["msgType"].string(),
        references = parseJsonReferences(p["references"]),
        geocodes = parseJsonGeocodes(p["geocode"]),
        sentMillis = parseIsoMillis(p["sent"].string()),
      )
    }
}

private fun parseJsonReferences(element: JsonElement?): List<String> {
  if (element == null) return emptyList()
  element.string()?.let { return CapLifecycleResolver.parseReferences(it) }
  return with(CapLifecycleResolver) {
    element.asArray().mapNotNull { item ->
      val raw = item.string() ?: item["identifier"].string() ?: item["@id"].string()
      val id = raw?.let { baseIdentifier(it) }?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
      id to (item["sent"].string()?.let { parseSentMillis(it) } ?: referenceSentMillis(raw))
    }.oldestFirst()
  }
}

private fun parseJsonGeocodes(element: JsonElement?): Map<String, String> {
  val obj = element as? JsonObject ?: return emptyMap()
  val map = linkedMapOf<String, String>()
  for ((k, v) in obj.entries) {
    val single = v.string()
    if (single != null) {
      map[k] = single
    } else {
      val joined = v.asArray().mapNotNull { it.string() }.joinToString(",")
      if (joined.isNotEmpty()) map[k] = joined
    }
  }
  return map
}

/** Voce parsata dal feed ATOM CAP di Meteoalarm con eventuale esito del controllo poligono. */
data class ParsedAtomAlert(
  val alert: OfficialAlert,
  /** `true` se il punto cade nel `<cap:polygon>`, `false` se fuori, `null` se il poligono non c'e'. */
  val polygonMatched: Boolean? = null,
)

/**
 * Il parser del feed ATOM di Meteoalarm: un `entry` per area, coi campi CAP in namespace
 * `urn:oasis:names:tc:emergency:cap:1.2`. Supporta anche `<cap:msgType>`, `<cap:references>`,
 * `<cap:geocode>` e `<cap:polygon>` quando presenti nel feed.
 */
object MeteoalarmFeedParser {

  private const val ATOM = "http://www.w3.org/2005/Atom"
  private const val CAP = "urn:oasis:names:tc:emergency:cap:1.2"

  fun parse(xml: String): List<OfficialAlert> = parse(xml, latitude = null, longitude = null).map { it.alert }

  fun parse(xml: String, latitude: Double?, longitude: Double?): List<ParsedAtomAlert> {
    val factory = DocumentBuilderFactory.newInstance().apply {
      isNamespaceAware = true
      // Niente entita' esterne: un feed e' dati, non un programma.
      runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
      runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
      runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }
    val document = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    require(document.documentElement.namespaceURI == ATOM && document.documentElement.localName == "feed")

    val entries = document.getElementsByTagNameNS(ATOM, "entry")
    return (0 until entries.length).mapNotNull { index ->
      val entry = entries.item(index) as? Element ?: return@mapNotNull null
      if (entry.cap("status")?.equals("Actual", ignoreCase = true) == false) return@mapNotNull null
      val identifier = entry.cap("identifier") ?: entry.atom("id") ?: return@mapNotNull null
      val area = entry.cap("areaDesc")
      val polygons = entry.capAll("polygon").map(CapPolygonMath::parseCapRing).filter { it.isNotEmpty() }
      val polyMatch = if (polygons.isNotEmpty() && latitude != null && longitude != null) {
        polygons.any { ring -> CapPolygonMath.pointInRing(latitude, longitude, ring) }
      } else {
        null
      }
      val geocodes = entry.capGeocodes()
      // Il feed legacy scrive `<cap:message_type>` (verificato sul feed italiano, 2026-12-08); il CAP puro `msgType`.
      val msgType = entry.cap("message_type") ?: entry.cap("msgType")
      val references = CapLifecycleResolver.parseReferences(entry.cap("references"))
      // L'id del feed e' per (avviso, area): lo stesso avviso su due regioni sono due voci.
      val alert = OfficialAlert(
        id = if (area != null) "$identifier@$area" else identifier,
        source = OfficialAlertSource.METEOALARM,
        event = entry.cap("event") ?: entry.atom("title") ?: return@mapNotNull null,
        severity = entry.cap("severity"),
        headline = entry.atom("title"),
        description = entry.cap("description"),
        instruction = entry.cap("instruction"),
        areaDescription = area,
        sender = entry.cap("senderName") ?: "meteoalarm.org",
        onsetMillis = parseIsoMillis(entry.cap("onset") ?: entry.cap("effective")),
        expiresMillis = parseIsoMillis(entry.cap("expires")),
        link = entry.htmlLink(),
        msgType = msgType,
        references = references,
        geocodes = geocodes,
        sentMillis = parseIsoMillis(entry.cap("sent")),
      )
      ParsedAtomAlert(alert = alert, polygonMatched = polyMatch)
    }
  }

  private fun Element.cap(name: String): String? =
    getElementsByTagNameNS(CAP, name).item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }

  private fun Element.capAll(name: String): List<String> {
    val nodes = getElementsByTagNameNS(CAP, name)
    return (0 until nodes.length).mapNotNull { i ->
      nodes.item(i)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }
  }

  private fun Element.capGeocodes(): Map<String, String> {
    val nodes = getElementsByTagNameNS(CAP, "geocode")
    val map = linkedMapOf<String, String>()
    for (i in 0 until nodes.length) {
      val geo = nodes.item(i) as? Element ?: continue
      val key = geo.getElementsByTagNameNS(CAP, "valueName").item(0)?.textContent?.trim()
        ?: geo.getElementsByTagName("valueName").item(0)?.textContent?.trim()
      val value = geo.getElementsByTagNameNS(CAP, "value").item(0)?.textContent?.trim()
        ?: geo.getElementsByTagName("value").item(0)?.textContent?.trim()
      if (!key.isNullOrEmpty() && !value.isNullOrEmpty()) {
        map[key] = value
      }
    }
    return map
  }

  private fun Element.atom(name: String): String? {
    val nodes = getElementsByTagNameNS(ATOM, name)
    for (i in 0 until nodes.length) {
      val node = nodes.item(i) as? Element ?: continue
      // Solo i figli diretti: un entry ha dentro anche l'author, con il suo <name>.
      if (node.parentNode === this) return node.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }
    return null
  }

  private fun Element.htmlLink(): String? {
    val links = getElementsByTagNameNS(ATOM, "link")
    var fallback: String? = null
    for (i in 0 until links.length) {
      val link = links.item(i) as? Element ?: continue
      if (link.parentNode !== this) continue
      val href = link.getAttribute("href").takeIf { it.isNotBlank() } ?: continue
      val type = link.getAttribute("type")
      val rel = link.getAttribute("rel")
      if (href.contains("geocode=") && type.isBlank()) return href
      if (fallback == null && rel != "related") fallback = href
    }
    return fallback
  }
}

/**
 * I feed nazionali di Meteoalarm, per codice ISO del paese. Gli slug sono quelli del sito
 * (verificati il 2026-09-02 per IT, FR, DE, ES, GB, AT, CH, NL); i paesi assenti non hanno un
 * servizio membro o non hanno ancora uno slug verificato: meglio nessuna allerta che un 404.
 */
object MeteoalarmFeeds {

  private val slugs = mapOf(
    "IT" to "italy",
    "FR" to "france",
    "DE" to "germany",
    "ES" to "spain",
    "GB" to "united-kingdom",
    "AT" to "austria",
    "CH" to "switzerland",
    "NL" to "netherlands",
    "BE" to "belgium",
    "PT" to "portugal",
    "GR" to "greece",
    "HR" to "croatia",
    "SI" to "slovenia",
    "IE" to "ireland",
    "DK" to "denmark",
    "FI" to "finland",
    "IS" to "iceland",
    "NO" to "norway",
    "SE" to "sweden",
    "PL" to "poland",
    "CZ" to "czechia",
    "SK" to "slovakia",
    "HU" to "hungary",
    "RO" to "romania",
    "BG" to "bulgaria",
    "RS" to "serbia",
    "LU" to "luxembourg",
    "MT" to "malta",
    "CY" to "cyprus",
    "EE" to "estonia",
    "LV" to "latvia",
    "LT" to "lithuania",
    "ME" to "montenegro",
    "MK" to "republic-of-north-macedonia",
    "BA" to "bosnia-herzegovina",
    "MD" to "moldova",
    "IL" to "israel",
    "UA" to "ukraine",
  )

  fun slugFor(countryCode: String): String? = slugs[countryCode.uppercase()]

  /** La lingua in cui il feed del paese scrive i nomi delle aree; null dove Meteoalarm non arriva. */
  fun areaLanguage(countryCode: String): String? =
    slugFor(countryCode)?.let { MeteoalarmAreas.languageFor(countryCode) }

  /** I nomi amministrativi, nella lingua di [areaLanguage], con cui cercare il punto fra le aree del paese. */
  fun areaCandidates(
    countryCode: String?,
    region: String?,
    province: String?,
    municipality: String?,
    latitude: Double,
    longitude: Double,
  ): List<String> = MeteoalarmAreas.candidates(countryCode, region, province, municipality, latitude, longitude)
}

/** ISO-8601 con offset ("2026-09-02T00:58:00-05:00", "…Z") -> epoch millis; altrimenti null. */
internal fun parseIsoMillis(text: String?): Long? =
  text?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }

/**
 * Le coordinate di un punto meteo, arrotondate al millesimo di grado (~100 m). Un fix GPS che
 * balla di qualche metro non deve valere un URL nuovo: la cache per-URL vive di questo.
 */
object WeatherPoint {
  fun round(latitude: Double, longitude: Double): Pair<Double, Double> =
    Math.round(latitude * 1000.0) / 1000.0 to Math.round(longitude * 1000.0) / 1000.0
}
