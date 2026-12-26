package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.model.Contribution
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.MinutePoint
import dev.pampa.fluidweather.core.model.WeatherKind
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import dev.pampa.fluidweather.core.data.DataWipeGuard
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** L'esito di un provider in un giro, ridotto a quello che serve ricordare. */
data class ProviderFetchSummary(
  val providerId: String,
  val hours: Int,
  val error: String?,
) {
  val ok: Boolean get() = error == null
}

/**
 * L'istantanea di un giro meteo per un posto: e' cio' che il ciclo in background salva e che la
 * home legge SUBITO all'apertura, invece di rifare il giro dei provider davanti all'utente
 * (feedback sul telefono, 2026-09-02). Porta con se' anche l'opinione piu' completa
 * ([context], Open-Meteo con le ore passate) perche' e' il contesto del verdetto locale.
 */
data class WeatherSnapshot(
  /** "gps" per la posizione del telefono, "place-<id>" per una localita' salvata. */
  val placeKey: String,
  val latitude: Double,
  val longitude: Double,
  val fetchedAtMillis: Long,
  val fetches: List<ProviderFetchSummary>,
  val fused: FusedForecast,
  val context: ForecastBundle?,
  /**
   * Da quando viene il [context], se e' stato riportato avanti da un giro precedente.
   *
   * Null quando il contesto e' di questo giro (il caso normale). Serve a non far finta che
   * un'analisi di due ore fa sia di adesso: chi la legge puo' dirlo, e la Diagnostica lo mostra.
   */
  val contextCarriedFromMillis: Long? = null,
  /** L'ultima volta che questo giro ha seminato previsioni da verificare (vedi il refresher). */
  val predictionsRegisteredAtMillis: Long? = null,
  /** Optional IANA zone, independent of the round/download timestamps. */
  val zoneId: String? = null,
  /**
   * Ondata 2c-4a · Le ore passate degli ultimi tre giorni (72 ore di temperatura e pioggia), dello stesso posto
   * ([DayArchive]): «ieri contro oggi» e lo sbalzo termico del benessere.
   *
   * **Sempre attivo**, anche con le funzioni del Laboratorio spente: così «ieri» è già pronto il giorno in cui l'utente le
   * accende (decisione dalla review della 2c-4a). Per questo è dichiarato nella pagina «Dati e privacy»
   * (`data_day_archive_note`): resta sul telefono, non va nei backup né nella sincronizzazione, e sparisce con
   * l'istantanea (anche con «Cancella tutti i dati»). Null finche' non c'e' un'ora passata.
   */
  val dayArchive: DayArchive? = null,
  /** Che cosa aggiungono radar e barometro di qui: lo scrive [WeatherSnapshotStore.correctRain], in un file suo. */
  val rain: RainCorrection? = null,
) {
  val providersResponding: Int get() = fetches.count { it.ok }

  /**
   * **Le ore di questo posto, per chiunque le mostri o decida qualcosa**: quelle fuse, con la pioggia corretta da radar e
   * barometro finche' le loro letture valgono. [fused] resta com'e' uscita dai modelli: serve a chi li giudica.
   */
  fun hoursAt(nowMillis: Long): List<FusedHour> = rain?.applyTo(fused.hours, nowMillis) ?: fused.hours

  /** Le prossime due ore a passi, con le stesse percentuali di [hoursAt]. */
  fun nextHoursAt(nowMillis: Long): NextHoursTimeline? =
    NextHoursTimelineModel.build(nowMillis, fused.hours, fetchedAtMillis, rain)

  fun ageMillis(nowMillis: Long): Long = nowMillis - fetchedAtMillis

  /** Distanza in km dal punto dell'istantanea: un'istantanea di un altro posto non vale. */
  fun distanceKmTo(latitude: Double, longitude: Double): Double =
    haversineKm(this.latitude, this.longitude, latitude, longitude)

  companion object {
    const val GPS_KEY = "gps"

    fun keyFor(placeId: Long): String = "place-$placeId"

    fun from(placeKey: String, latitude: Double, longitude: Double, round: WeatherRound, fetchedAtMillis: Long) =
      WeatherSnapshot(
        placeKey = placeKey,
        latitude = latitude,
        longitude = longitude,
        fetchedAtMillis = fetchedAtMillis,
        fetches = round.fetches.map {
          ProviderFetchSummary(it.descriptor.id, it.bundle?.hourly?.size ?: 0, it.error)
        },
        fused = round.fused,
        zoneId = round.fetches.firstNotNullOfOrNull { WeatherZones.validId(it.bundle?.zoneId) },
        // Il contesto e' il bundle GREZZO con le ore passate (analisi), da cui il nowcast prende
        // 7 delle 16 feature. Prima veniva solo da `open-meteo`: se falliva quello, il contesto
        // spariva anche con altre cinque varianti Open-Meteo che avevano risposto. Passano tutte
        // dallo stesso client, con lo stesso `past_hours` e le stesse variabili — cambia solo
        // il modello — quindi una vale l'altra.
        context = round.fetches.firstOrNull { it.descriptor.id == ProviderRegistry.OPEN_METEO }?.bundle
          ?: round.fetches.firstOrNull { it.descriptor.id.startsWith(ProviderRegistry.OPEN_METEO) && it.bundle != null }?.bundle,
      )
  }
}

fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
  val r = 6371.0
  val dLat = Math.toRadians(lat2 - lat1)
  val dLon = Math.toRadians(lon2 - lon1)
  val a = sin(dLat / 2) * sin(dLat / 2) +
    cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
  return 2 * r * asin(sqrt(a))
}

/**
 * L'istantanea in JSON, a mano con gli elementi di kotlinx: niente plugin di serializzazione
 * nel progetto (i client leggono JsonElement puro) e nessun modello di dominio annotato. Il
 * formato e' versionato: una versione sconosciuta si scarta e si rifa' il giro, senza migrazioni.
 */
object WeatherSnapshotCodec {

  private const val VERSION = 1

  /**
   * Di quale ora parla la pioggia di `hours` e `dayArchive`: «starts» = dall'ora T all'ora dopo ([FusedHour]). I file di
   * prima non hanno la chiave e scrivevano nell'ora T la pioggia caduta **prima** di T.
   */
  private const val RAIN_HOUR = "rainHour"
  private const val RAIN_HOUR_STARTS = "starts"

  fun encode(snapshot: WeatherSnapshot): String = buildJsonObject {
    put("version", VERSION)
    put(RAIN_HOUR, RAIN_HOUR_STARTS)
    put("placeKey", snapshot.placeKey)
    put("latitude", snapshot.latitude)
    put("longitude", snapshot.longitude)
    put("fetchedAtMillis", snapshot.fetchedAtMillis)
    WeatherZones.validId(snapshot.zoneId)?.let { put("zoneId", it) }
    snapshot.predictionsRegisteredAtMillis?.let { put("predictionsRegisteredAtMillis", it) }
    put(
      "fetches",
      buildJsonArray {
        snapshot.fetches.forEach { fetch ->
          add(
            buildJsonObject {
              put("id", fetch.providerId)
              put("hours", fetch.hours)
              fetch.error?.let { put("error", it) }
            },
          )
        }
      },
    )
    put(
      "weights",
      buildJsonObject { snapshot.fused.providerWeights.forEach { (id, weight) -> put(id, weight) } },
    )
    put("hours", buildJsonArray { snapshot.fused.hours.forEach { add(encodeHour(it)) } })
    snapshot.context?.let { put("context", encodeBundle(it)) }
    // Chiave opzionale, scritta solo quando c'e': un file vecchio si legge nelle build nuove e
    // uno nuovo nelle vecchie. Alzare VERSION butterebbe la cache di tutti all'aggiornamento,
    // che e' esattamente il difetto che questa fase chiude.
    snapshot.contextCarriedFromMillis?.let { put("contextCarriedFromMillis", it) }
    // Ondata 2c-4a · Anche l'archivio delle ore passate e' una chiave opzionale: niente VERSION nuova.
    snapshot.dayArchive?.let { put("dayArchive", encodeArchive(it)) }
  }.toString()

  fun decode(text: String): WeatherSnapshot? {
    val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() ?: return null
    if (root["version"].double()?.toInt() != VERSION) return null
    val placeKey = root["placeKey"].string() ?: return null
    val latitude = root["latitude"].double() ?: return null
    val longitude = root["longitude"].double() ?: return null
    val fetchedAt = root["fetchedAtMillis"].double()?.toLong() ?: return null
    val fetches = root["fetches"].asArray().mapNotNull { fetch ->
      ProviderFetchSummary(
        providerId = fetch["id"].string() ?: return@mapNotNull null,
        hours = fetch["hours"].double()?.toInt() ?: 0,
        // Anche le istantanee delle versioni precedenti possono contenere un indirizzo.
        error = fetch["error"].string()?.let { withoutRequest(it).ifBlank { "…" } },
      )
    }
    val weights = (root["weights"] as? JsonObject)?.mapNotNull { (id, value) ->
      value.double()?.let { id to it }
    }?.toMap() ?: emptyMap()
    val decoded = root["hours"].asArray().mapNotNull { decodeHour(it) }
    val archive = decodeArchive(root["dayArchive"])
    val current = root[RAIN_HOUR].string() == RAIN_HOUR_STARTS
    return WeatherSnapshot(
      placeKey = placeKey,
      latitude = latitude,
      longitude = longitude,
      fetchedAtMillis = fetchedAt,
      fetches = fetches,
      fused = FusedForecast(hours = if (current) decoded else rainFromHourStart(decoded), providerWeights = weights),
      context = root["context"]?.let { decodeBundle(it) },
      contextCarriedFromMillis = root["contextCarriedFromMillis"].double()?.toLong(),
      predictionsRegisteredAtMillis = root["predictionsRegisteredAtMillis"].double()?.toLong(),
      zoneId = WeatherZones.validId(root["zoneId"].string()),
      dayArchive = if (current) archive else archive?.rainFromHourStart(),
    )
  }

  // ------------------------------------------------------------------- pioggia dei file vecchi

  private val RAIN_VARIABLES = setOf(FusionVariables.PRECIPITATION, FusionVariables.PRECIP_PROBABILITY)

  /**
   * Una previsione scritta prima di [RAIN_HOUR]: la pioggia dell'ora T stava nella riga dell'ora dopo. Si sposta, invece
   * di buttare la cache, perche' senza rete e' l'unica che c'e'. L'ultima ora resta senza pioggia, non asciutta.
   */
  private fun rainFromHourStart(hours: List<FusedHour>): List<FusedHour> {
    val byTime = hours.associateBy { it.timestampMillis }
    return hours.map { hour ->
      val next = byTime[hour.timestampMillis + FUSED_HOUR_MILLIS]
      hour.copy(
        values = hour.values - RAIN_VARIABLES + next?.values.orEmpty().filterKeys { it in RAIN_VARIABLES },
        kind = if (next?.kind?.isPrecipitation == true || hour.kind?.isPrecipitation == true) next?.kind else hour.kind,
      )
    }
  }

  private fun DayArchive.rainFromHourStart(): DayArchive {
    val byTime = hours.associateBy { it.timestampMillis }
    return copy(hours = hours.map { it.copy(precipitationMm = byTime[it.timestampMillis + FUSED_HOUR_MILLIS]?.precipitationMm) })
  }

  // ------------------------------------------------------------------- archivio delle ore (2c-4a)

  /** `{"lat":…,"lon":…,"h":[[t, temperatura|null, pioggia|null], …]}`: compatto, un'ora per riga. */
  private fun encodeArchive(archive: DayArchive): JsonObject = buildJsonObject {
    put("lat", archive.latitude)
    put("lon", archive.longitude)
    put(
      "h",
      buildJsonArray {
        archive.hours.forEach { hour ->
          add(
            buildJsonArray {
              add(JsonPrimitive(hour.timestampMillis))
              add(hour.temperatureC?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } ?: JsonNull)
              add(hour.precipitationMm?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } ?: JsonNull)
            },
          )
        }
      },
    )
  }

  /** Un archivio rovinato si scarta (null): si ricostruisce dai giri successivi, l'istantanea resta buona. */
  private fun decodeArchive(element: JsonElement?): DayArchive? {
    if (element !is JsonObject) return null
    val latitude = element["lat"].double()?.takeIf { it.isFinite() } ?: return null
    val longitude = element["lon"].double()?.takeIf { it.isFinite() } ?: return null
    val hours = element["h"].asArray().mapNotNull { row ->
      val t = (row.at(0) as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
      ArchivedHour(t, row.at(1).double()?.takeIf { it.isFinite() }, row.at(2).double()?.takeIf { it.isFinite() })
    }.sortedBy { it.timestampMillis }.distinctBy { it.timestampMillis }
    if (hours.isEmpty()) return null
    return DayArchive(latitude, longitude, hours)
  }

  // ----------------------------------------------------------------------------- ore fuse

  private fun encodeHour(hour: FusedHour): JsonObject = buildJsonObject {
    put("t", hour.timestampMillis)
    hour.kind?.let { put("kind", it.name) }
    hour.windDirectionDeg?.let { put("wd", it) }
    put(
      "v",
      buildJsonObject {
        hour.values.forEach { (variable, fused) ->
          put(
            variable,
            buildJsonObject {
              put("value", fused.value)
              put(
                "c",
                buildJsonArray {
                  fused.contributions.forEach { c ->
                    add(
                      buildJsonArray {
                        add(JsonPrimitive(c.providerId))
                        add(JsonPrimitive(c.weight))
                        add(JsonPrimitive(c.value))
                      },
                    )
                  }
                },
              )
              fused.band?.let { band ->
                put(
                  "b",
                  buildJsonArray {
                    add(JsonPrimitive(band.p10))
                    add(JsonPrimitive(band.p50))
                    add(JsonPrimitive(band.p90))
                    add(JsonPrimitive(band.sourceCount))
                  },
                )
              }
            },
          )
        }
      },
    )
  }

  private fun decodeHour(element: JsonElement): FusedHour? {
    val timestamp = element["t"].double()?.toLong() ?: return null
    val values = (element["v"] as? JsonObject)?.mapNotNull { (variable, fused) ->
      val value = fused["value"].double() ?: return@mapNotNull null
      val contributions = fused["c"].asArray().mapNotNull { c ->
        Contribution(
          providerId = c.at(0).string() ?: return@mapNotNull null,
          weight = c.at(1).double() ?: return@mapNotNull null,
          value = c.at(2).double() ?: return@mapNotNull null,
        )
      }
      val bandArr = fused["b"] as? JsonArray
      val band = if (bandArr != null && bandArr.size >= 4) {
        val p10 = bandArr.at(0).double()
        val p50 = bandArr.at(1).double()
        val p90 = bandArr.at(2).double()
        val cnt = bandArr.at(3).double()?.toInt()
        if (p10 != null && p50 != null && p90 != null && cnt != null &&
          p10.isFinite() && p50.isFinite() && p90.isFinite() &&
          p10 <= p50 + 1e-9 && p50 <= p90 + 1e-9 && cnt >= 1
        ) {
          QuantileBand(p10, p50, p90, cnt)
        } else {
          null
        }
      } else {
        null
      }
      variable to FusedValue(value, contributions, band)
    }?.toMap() ?: emptyMap()
    return FusedHour(
      timestampMillis = timestamp,
      values = values,
      kind = element["kind"].string()?.let { name -> WeatherKind.entries.firstOrNull { it.name == name } },
      windDirectionDeg = element["wd"].double(),
    )
  }

  // ----------------------------------------------------------------------- il contesto

  private fun encodeBundle(bundle: ForecastBundle): JsonObject = buildJsonObject {
    put("providerId", bundle.providerId)
    bundle.current?.let { c ->
      put("current", buildJsonObject {
        put("t", c.timestampMillis)
        putNullable("temp", c.temperatureC)
        c.kind?.let { put("kind", it.name) }
        putNullable("pr", c.precipitationMm)
        c.accumulationIntervalMillis?.let { put("intervalMillis", it) }
        c.downloadedAtMillis?.let { put("downloadedAtMillis", it) }
        c.possiblyInterpolated?.let { put("possiblyInterpolated", it) }
      })
    }
    bundle.hourlyPrecipitation?.let { put("hourlyPrecipitation", encodeAccumulation(it)) }
    bundle.minutelyPrecipitation?.let { put("minutelyPrecipitation", encodeAccumulation(it)) }
    bundle.minutelyPossiblyInterpolated?.let { put("minutelyPossiblyInterpolated", it) }

    WeatherZones.validId(bundle.zoneId)?.let { put("zoneId", it) }
    put("fetchedAtMillis", bundle.fetchedAtMillis)
    put("latitude", bundle.latitude)
    put("longitude", bundle.longitude)
    bundle.elevationMeters?.let { put("elevation", it) }
    put(
      "hourly",
      buildJsonArray {
        bundle.hourly.forEach { p ->
          add(
            buildJsonObject {
              put("t", p.timestampMillis)
              putNullable("temp", p.temperatureC)
              putNullable("rh", p.relativeHumidityPercent)
              putNullable("dew", p.dewPointC)
              putNullable("msl", p.pressureMslHpa)
              putNullable("pr", p.precipitationMm)
              putNullable("pop", p.precipitationProbabilityPercent)
              putNullable("cc", p.cloudCoverPercent)
              putNullable("ws", p.windSpeedKmh)
              putNullable("wd", p.windDirectionDeg)
              putNullable("wg", p.windGustKmh)
              putNullable("cape", p.capeJkg)
              putNullable("uv", p.uvIndex)
              putNullable("vis", p.visibilityMeters)
              putNullable("fl", p.freezingLevelMeters)
              putNullable("wb", p.wetBulbTemperatureC)
              p.kind?.let { put("kind", it.name) }
            },
          )
        }
      },
    )
    // Chiave opzionale come le altre: un'istantanea scritta prima che il quarto d'ora esistesse
    // si legge lo stesso, e una scritta adesso si legge anche da una build vecchia. Alzare la
    // versione avrebbe svuotato la home di tutti all'aggiornamento.
    if (bundle.minutely.isNotEmpty()) {
      put(
        "minutely",
        buildJsonArray {
          bundle.minutely.forEach { m ->
            add(
              buildJsonObject {
                put("t", m.timestampMillis)
                putNullable("pr", m.precipitationMm)
                putNullable("pop", m.precipitationProbabilityPercent)
              },
            )
          }
        },
      )
    }
  }

  private fun decodeBundle(element: JsonElement): ForecastBundle? {
    val providerId = element["providerId"].string() ?: return null
    val points = element["hourly"].asArray().mapNotNull { p ->
      HourlyPoint(
        timestampMillis = p["t"].double()?.toLong() ?: return@mapNotNull null,
        temperatureC = p["temp"].double(),
        relativeHumidityPercent = p["rh"].double(),
        dewPointC = p["dew"].double(),
        pressureMslHpa = p["msl"].double(),
        precipitationMm = p["pr"].double()?.takeIf { it.isFinite() && it >= 0 },
        precipitationProbabilityPercent = p["pop"].double(),
        cloudCoverPercent = p["cc"].double(),
        windSpeedKmh = p["ws"].double(),
        windDirectionDeg = p["wd"].double(),
        windGustKmh = p["wg"].double(),
        capeJkg = p["cape"].double(),
        uvIndex = p["uv"].double(),
        visibilityMeters = p["vis"].double(),
        freezingLevelMeters = p["fl"].double()?.takeIf { it.isFinite() && it in -500.0..12_000.0 },
        wetBulbTemperatureC = p["wb"].double()?.takeIf { it.isFinite() },
        kind = p["kind"].string()?.let { name -> WeatherKind.entries.firstOrNull { it.name == name } },
      )
    }
    val minutes = element["minutely"].asArray().mapNotNull { m ->
      MinutePoint(
        timestampMillis = m["t"].double()?.toLong() ?: return@mapNotNull null,
        precipitationMm = m["pr"].double()?.takeIf { it.isFinite() && it >= 0 },
        precipitationProbabilityPercent = m["pop"].double(),
      )
    }
    return ForecastBundle(
      providerId = providerId,
      fetchedAtMillis = element["fetchedAtMillis"].double()?.toLong() ?: return null,
      latitude = element["latitude"].double() ?: return null,
      longitude = element["longitude"].double() ?: return null,
      hourly = points,
      minutely = minutes,
      zoneId = WeatherZones.validId(element["zoneId"].string()),
      current = decodeCurrent(element["current"]),
      hourlyPrecipitation = decodeAccumulation(element["hourlyPrecipitation"]),
      minutelyPrecipitation = decodeAccumulation(element["minutelyPrecipitation"]),
      minutelyPossiblyInterpolated = (element["minutelyPossiblyInterpolated"] as? JsonPrimitive)?.booleanOrNull,
      elevationMeters = element["elevation"].double()?.takeIf { it.isFinite() },
    )
  }

  private fun encodeAccumulation(value: PrecipitationAccumulation): JsonObject = buildJsonObject {
    value.durationMillis?.let { put("durationMillis", it) }
    put("anchor", value.anchor.name)
  }

  private fun decodeAccumulation(element: JsonElement?): PrecipitationAccumulation? {
    if (element !is JsonObject) return null
    return PrecipitationAccumulation(
      (element["durationMillis"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 },
      AccumulationAnchor.entries.firstOrNull { it.name == element["anchor"].string() } ?: AccumulationAnchor.UNKNOWN,
    )
  }

  private fun decodeCurrent(element: JsonElement?): ProviderCurrent? {
    val timestamp = (element["t"] as? JsonPrimitive)?.longOrNull ?: return null
    val temperature = element["temp"].double()?.takeIf { it.isFinite() }
    val kind = WeatherKind.entries.firstOrNull { it.name == element["kind"].string() }
    val rain = element["pr"].double()?.takeIf { it.isFinite() && it >= 0 }
    if (temperature == null && kind == null && rain == null) return null
    return runCatching { ProviderCurrent(
      timestampMillis = timestamp,
      temperatureC = temperature,
      kind = kind,
      precipitationMm = rain,
      accumulationIntervalMillis = (element["intervalMillis"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 },
      downloadedAtMillis = (element["downloadedAtMillis"] as? JsonPrimitive)?.longOrNull,
      possiblyInterpolated = (element["possiblyInterpolated"] as? JsonPrimitive)?.booleanOrNull,
    ) }.getOrNull()
  }

  private fun kotlinx.serialization.json.JsonObjectBuilder.putNullable(key: String, value: Double?) {
    if (value != null) put(key, value) else put(key, JsonNull)
  }
}

/**
 * Un file per posto nella cartella dei dati dell'app, piu' una copia in memoria: chi legge
 * spesso (la home) non paga il disco, chi osserva ([updates]) sa quando un posto e' cambiato.
 */
class WeatherSnapshotStore(
  private val directory: File,
  private val wipeGuard: DataWipeGuard? = null,
  private val ioContext: CoroutineContext = Dispatchers.IO,
) {

  private val memory = mutableMapOf<String, WeatherSnapshot>()
  private val lock = Mutex()
  private val clearEpoch = AtomicLong()
  private var diskReadable = true
  private var revision = 0L
  private val updatesState = MutableStateFlow<Map<String, Long>>(emptyMap())
  private val changesState = MutableStateFlow<Map<String, Long>>(emptyMap())
  /** Content revision tokens; independent of source/download timestamps. Fermo se cambia solo quanto vale una lettura. */
  val changes: StateFlow<Map<String, Long>> = changesState
  private val revisionsState = MutableStateFlow<Map<String, Long>>(emptyMap())
  /** Come [changes], ma scatta anche quando una lettura uguale allunga la correzione: per chi tiene una copia dell'istantanea. */
  val revisions: StateFlow<Map<String, Long>> = revisionsState
  /** Quando si e' scritta l'ultima volta la correzione di un posto. */
  private val rainWrittenAt = mutableMapOf<String, Long>()

  /** placeKey -> fetchedAtMillis dell'ultima istantanea scritta, per chi vuole reagire. */
  val updates: StateFlow<Map<String, Long>> = updatesState

  suspend fun read(placeKey: String): WeatherSnapshot? {
    val epoch = clearEpoch.get()
    val generation = weatherWipeEpoch(wipeGuard)
    return withContext(ioContext) {
      val decoded = lock.withLock {
        if (epoch != clearEpoch.get() || !diskReadable) return@withLock null
        generation?.checkCurrent()
        stored(placeKey)
      }
      // Wait for an in-progress wipe only AFTER disk IO, without holding the store lock.
      suspend fun publish(): WeatherSnapshot? = lock.withLock {
        currentCoroutineContext().ensureActive()
        if (epoch != clearEpoch.get() || !diskReadable) return@withLock null
        // Mentre si leggeva puo' essere arrivato un giro o una correzione della pioggia: vale quello, non la lettura di prima.
        memory[placeKey] ?: decoded?.also { memory[placeKey] = it }
      }
      if (generation == null) publish() else generation.guard.writeIfUnchanged(generation.observed) { publish() }
    }
  }

  /** Mette via il giro e lo rende com'e' adesso nel magazzino: la correzione della pioggia di prima vale anche sul giro nuovo. */
  suspend fun write(snapshot: WeatherSnapshot): WeatherSnapshot {
    val encoded = WeatherSnapshotCodec.encode(snapshot)
    return committing {
      replace(fileFor(snapshot.placeKey), encoded.toByteArray())
      snapshot.copy(rain = stored(snapshot.placeKey)?.rain?.takeIf { it.isNear(snapshot) }).also {
        memory[snapshot.placeKey] = it
        updatesState.value = updatesState.value + (snapshot.placeKey to snapshot.fetchedAtMillis)
        changed(snapshot.placeKey)
      }
    }
  }

  /**
   * **L'unico punto dove la lettura di radar e barometro entra nelle ore** ([WeatherSnapshot.hoursAt]): lo chiamano il ciclo
   * e la Home, quando ne hanno una nuova per [point]. [change] parte dalla correzione che vale ancora. Rende l'istantanea
   * aggiornata, o null se il posto non ne ha una.
   */
  suspend fun correctRain(placeKey: String, point: GeoPoint, change: (RainCorrection) -> RainCorrection): WeatherSnapshot? = committing {
    val snapshot = stored(placeKey) ?: return@committing null
    val previous = snapshot.rain
    val held = previous?.copy(point = point) ?: RainCorrection(0L, point)
    val changed = change(held)
    // Un giro che non ha letto niente non conferma niente.
    if (changed == held || !changed.isNear(snapshot)) return@committing snapshot
    val next = (if (previous == null) changed else changed.after(previous, snapshot.fused.hours))
      .takeIf { it.radar != null || it.verdict != null || it.past.isNotEmpty() }
    if (next == previous) return@committing snapshot
    val confirmed = next?.confirmedBy != null
    // Una conferma cambia solo la scadenza: sul disco basta che non resti troppo indietro.
    if (!confirmed || changed.atMillis - (rainWrittenAt[placeKey] ?: 0L) >= CONFIRM_WRITE_MILLIS) {
      if (next == null) rainFileFor(placeKey).delete() else replace(rainFileFor(placeKey), next.encode())
      rainWrittenAt[placeKey] = changed.atMillis
    }
    snapshot.copy(rain = next).also {
      memory[placeKey] = it
      changed(placeKey, sameNumbers = confirmed)
    }
  }

  private fun changed(placeKey: String, sameNumbers: Boolean = false) {
    val token = placeKey to ++revision
    revisionsState.value += token
    if (!sameNumbers) changesState.value += token
  }

  /** L'istantanea in memoria o sul disco, con la sua correzione. Si chiama col lucchetto in mano. */
  private fun stored(placeKey: String): WeatherSnapshot? = memory[placeKey] ?: runCatching {
    WeatherSnapshotCodec.decode(fileFor(placeKey).readText())
  }.getOrNull()?.takeIf { it.placeKey == placeKey }?.let { snapshot ->
    val rain = runCatching { RainCorrection.decode(rainFileFor(placeKey).readBytes()) }.getOrNull()
    snapshot.copy(rain = rain?.takeIf { it.isNear(snapshot) })
  }

  /** Dove vale l'istantanea valgono anche radar e barometro: lo stesso raggio di [WeatherSnapshotRefresher]. */
  private fun RainCorrection.isNear(snapshot: WeatherSnapshot): Boolean =
    snapshot.distanceKmTo(point.latitude, point.longitude) <= WeatherSnapshotRefresher.MAX_DISTANCE_KM

  /** Never truncate the last valid file when replacement fails. */
  private suspend fun replace(target: File, bytes: ByteArray) {
    directory.mkdirs()
    val temp = File.createTempFile(target.name, ".tmp", directory)
    try {
      temp.writeBytes(bytes)
      currentCoroutineContext().ensureActive()
      Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
      temp.delete()
    }
  }

  private suspend fun <T> committing(block: suspend () -> T): T {
    val epoch = clearEpoch.get()
    val generation = weatherWipeEpoch(wipeGuard)
    return withContext(ioContext) {
      suspend fun commit(): T = lock.withLock {
        currentCoroutineContext().ensureActive()
        if (epoch != clearEpoch.get()) throw CancellationException("Snapshot store cleared")
        check(diskReadable) { "Snapshot clear failed; refusing to repopulate" }
        block()
      }
      if (generation == null) commit() else generation.write { listOf(commit()) }.single()
    }
  }

  /**
   * La pulizia di ogni giorno: via i posti che nessuno mostra piu' (cercati al volo da Aria, localita' tolte), con la loro
   * correzione della pioggia, e in quelli che restano via le ore passate oltre le 72 promesse in «Dati e privacy», che senza
   * giri nuovi non uscirebbero mai. Chi osserva non lo sa: una Home aperta prenderebbe un posto sparito per una
   * cancellazione.
   */
  suspend fun prune(nowMillis: Long) {
    val generation = weatherWipeEpoch(wipeGuard)
    withContext(ioContext) {
      // Una correzione senza la sua previsione non la legge nessuno: si passa anche da lei.
      val keys = directory.listFiles { file -> file.extension == "json" || file.extension == "rain" }.orEmpty()
        .map { it.nameWithoutExtension }.distinct()
      for (key in keys) {
        suspend fun sweep() = lock.withLock {
          val snapshot = stored(key)
          // La data del giro e' quella del telefono, che allora poteva essere indietro; le ore vengono dai servizi, e le prime
          // sono di quel giorno.
          fun madeAt(of: WeatherSnapshot) = maxOf(of.fetchedAtMillis, of.fused.hours.firstOrNull()?.timestampMillis ?: 0L)
          if (snapshot == null || nowMillis - madeAt(snapshot) > DataAge.SHOWABLE_AGE_MILLIS) {
            memory.remove(key)
            fileFor(key).delete()
            rainFileFor(key).delete()
            return@withLock
          }
          val archive = snapshot.dayArchive?.trimmed(nowMillis)
          if (archive != snapshot.dayArchive) {
            val kept = snapshot.copy(dayArchive = archive)
            replace(fileFor(key), WeatherSnapshotCodec.encode(kept).toByteArray())
            memory[key] = kept
          }
        }
        if (generation == null) sweep() else generation.write { sweep() }
      }
    }
  }

  /** Dati e privacy: memoria e file, e chi osserva vede il vuoto. */
  suspend fun clear() {
    clearEpoch.incrementAndGet()
    // Once invalidated, finish the local deletion even if the wipe caller is cancelled.
    withContext(ioContext + NonCancellable) {
      lock.withLock {
        memory.clear()
        updatesState.value = emptyMap()
        changesState.value = emptyMap()
        revisionsState.value = emptyMap()
        rainWrittenAt.clear()
        diskReadable = false
        check(directory.deleteRecursively()) { "Could not clear snapshot directory" }
        diskReadable = true
      }
    }
    currentCoroutineContext().ensureActive()
  }

  private fun fileFor(placeKey: String): File = File(directory, "$placeKey.json")

  /** Un file a parte: in sorveglianza la correzione cambia ogni pochi minuti, e l'istantanea pesa centinaia di volte di piu'. */
  private fun rainFileFor(placeKey: String): File = File(directory, "$placeKey.rain")

  private companion object {
    /** Meno di [RainCorrection.VERDICT_VALID_MILLIS]: chi riparte dal disco trova una correzione che vale ancora. */
    const val CONFIRM_WRITE_MILLIS: Long = 30 * 60_000L
  }
}

/**
 * Chi fa il giro e lo mette via. E' l'unico punto che chiama il coordinatore, cosi' la regola
 * sulla semina delle verifiche vive in un posto solo: una passata ogni quarto d'ora seminerebbe
 * quattro volte le stesse previsioni, e le tabelle crescerebbero senza dire niente di nuovo.
 */
/**
 * Nessun provider ha risposto.
 *
 * E' l'eccezione che quattro `runCatching { refresh(...) }.getOrNull() ?: cached` aspettavano da
 * sempre: finche' [WeatherSnapshotRefresher.refresh] restituiva un'istantanea VUOTA invece di
 * fallire, quei ripieghi erano codice morto e il giro a vuoto cancellava la cache.
 */
class EmptyRoundException(val attempts: List<ProviderFetchSummary>) :
  Exception("nessun provider ha risposto (${attempts.size} tentativi)")

/**
 * Un giro del posto del telefono che ha seminato le verifiche: e' l'istante in cui il barometro, i
 * provider e i riferimenti si iscrivono alla classifica pioggia, tutti con lo stesso [roundId].
 */
data class RegisteredRound(
  /** L'istante del giro: lo stesso `fetchedAtMillis` e `predictionsRegisteredAtMillis` dell'istantanea. */
  val roundId: Long,
  val snapshot: WeatherSnapshot,
  /** I bundle grezzi del giro, con le PoP orarie che l'istantanea non conserva. */
  val fetches: List<ProviderFetch>,
  /** Epoch of the originating refresh, captured before waiting or fetching. */
  val originatingWipeGeneration: Long? = null,
)

class WeatherSnapshotRefresher(
  private val coordinator: RoundSource,
  private val store: WeatherSnapshotStore,
  /**
   * Chiamato dopo la scrittura di ogni giro del posto del telefono che ha seminato: e' il gancio del
   * registratore della classifica pioggia. Gira dentro il lucchetto del posto, prima che [refresh]
   * restituisca, cosi' chi chiede un giro sa che quando l'ha avuto il giro e' anche iscritto. Un suo
   * errore non fa fallire il giro.
   */
  private val onGpsRoundRegistered: suspend (RegisteredRound) -> Unit = {},
  private val clock: () -> Long = System::currentTimeMillis,
  private val wipeGuard: DataWipeGuard? = null,
  /** L'ora con cui le ore passate escono dall'archivio; null = non si sa, restano. */
  private val expiryNow: () -> Long? = clock,
) {
  // Preserve historical trailing-clock lambda call sites.
  constructor(coordinator: RoundSource, store: WeatherSnapshotStore, clock: () -> Long) :
    this(coordinator, store, {}, clock, null)
  constructor(coordinator: RoundSource, store: WeatherSnapshotStore,
    onGpsRoundRegistered: suspend (RegisteredRound) -> Unit, clock: () -> Long) :
    this(coordinator, store, onGpsRoundRegistered, clock, null)

  /**
   * Un lucchetto per posto. La home e il ciclo in background possono chiedere lo stesso posto
   * insieme: senza, entrambi leggevano "ultima semina un'ora fa", entrambi seminavano, e lo stesso
   * giro finiva due volte in classifica con due istanti diversi. Posti diversi non si aspettano.
   */
  private val locks = ConcurrentHashMap<String, Mutex>()
  private val inFlightLock = Any()
  private val inFlight = HashMap<String, InFlightRefresh>()

  private class InFlightRefresh(
    val latitude: Double,
    val longitude: Double,
    val wipeGeneration: Long?,
    val registerRequested: Boolean?,
    val deferred: CompletableDeferred<WeatherSnapshot>,
  ) {
    fun canJoin(lat: Double, lon: Double, wipeGen: Long?, register: Boolean?): Boolean {
      if (wipeGeneration != wipeGen) return false
      // Raggio piu' stretto di qualunque consumatore (HomeBriefController e LocalPrecipitationEvaluator
      // accettano fino a 2 km): un follower non riceve mai un'istantanea scartata come LOCATION_MISMATCH.
      if (haversineKm(latitude, longitude, lat, lon) > COALESCE_MAX_DISTANCE_KM) return false
      // Regole di registrazione conservative: chi chiede registrazione esplicita (`true`) si aggancia
      // solo a un leader `true`; chi usa la politica automatica (`null`, es. BackgroundCycle) non si
      // aggancia a un leader `false` (es. AI / taratura / fix stantio) per non perdere semina e taratura.
      if (register == true && registerRequested != true) return false
      if (register == null && registerRequested == false) return false
      return true
    }
  }

  /**
   * L'ultima istantanea salvata per quel posto, **senza condizioni**.
   *
   * [fresh] risponde a una domanda diversa: "posso saltare il giro di rete?". Confonderle e' stato
   * il difetto dell'offline — una sola funzione decideva sia se rinunciare alla rete sia se
   * mostrare qualcosa, quindi quattro chilometri di spostamento o dodici ore di aereo svuotavano
   * la schermata mentre sul disco c'era un'istantanea perfettamente leggibile. Cosa vale la pena
   * mostrare lo decide l'eta' dichiarata, non un taglio muto.
   */
  suspend fun lastKnown(placeKey: String): WeatherSnapshot? = store.read(placeKey)

  /** La pulizia quotidiana delle istantanee: vedi [WeatherSnapshotStore.prune]. */
  suspend fun prune(nowMillis: Long) = store.prune(nowMillis)

  /** Vedi [WeatherSnapshotStore.correctRain]. */
  suspend fun correctRain(placeKey: String, point: GeoPoint, change: (RainCorrection) -> RainCorrection): WeatherSnapshot? =
    store.correctRain(placeKey, point, change)

  /** L'istantanea se e' abbastanza recente e abbastanza vicina; altrimenti null. */
  suspend fun fresh(
    placeKey: String,
    latitude: Double,
    longitude: Double,
    maxAgeMillis: Long,
    maxDistanceKm: Double = MAX_DISTANCE_KM,
  ): WeatherSnapshot? {
    val snapshot = store.read(placeKey) ?: return null
    // Un giro "di domani" e' di quando il telefono era avanti: senza questo limite resterebbe fresco fino a domani.
    if (snapshot.ageMillis(clock()) !in -CLOCK_SKEW_MILLIS..maxAgeMillis) return null
    if (snapshot.distanceKmTo(latitude, longitude) > maxDistanceKm) return null
    return snapshot
  }

  /**
   * Il giro completo, poi l'istantanea su disco. Le eccezioni dei provider restano dentro il giro.
   * [registerPredictions] = false salta la semina delle verifiche: per i posti chiesti al volo
   * all'assistente (fase 19), che non devono inquinare la pagella dei provider.
   */
  suspend fun refresh(
    placeKey: String,
    latitude: Double,
    longitude: Double,
    registerPredictions: Boolean? = null,
  ): WeatherSnapshot = withWeatherWipeEpoch(wipeGuard) { generation ->
    val wipeGen = generation?.observed
    while (true) {
      currentCoroutineContext().ensureActive()
      generation?.checkCurrent()
      var joinTarget: InFlightRefresh? = null
      var waitBeforeRetry: InFlightRefresh? = null
      var ownEntry: InFlightRefresh? = null
      synchronized(inFlightLock) {
        val existing = inFlight[placeKey]
        if (existing != null && !existing.deferred.isCompleted) {
          if (existing.canJoin(latitude, longitude, wipeGen, registerPredictions)) {
            joinTarget = existing
          } else {
            waitBeforeRetry = existing
          }
        } else {
          val fresh = InFlightRefresh(latitude, longitude, wipeGen, registerPredictions, CompletableDeferred())
          inFlight[placeKey] = fresh
          ownEntry = fresh
        }
      }
      if (joinTarget != null) {
        try {
          val joined = joinTarget!!.deferred.await()
          generation?.checkCurrent()
          if (joined.distanceKmTo(latitude, longitude) <= COALESCE_MAX_DISTANCE_KM) {
            return@withWeatherWipeEpoch joined
          }
          continue
        } catch (ce: CancellationException) {
          // Se il chiamante leader (es. Home) e' stato cancellato mentre noi siamo ancora attivi
          // e la wipe generation e' ancora valida, riprendiamo noi il giro senza perdere la richiesta.
          currentCoroutineContext().ensureActive()
          generation?.checkCurrent()
          if (ce is WeatherWipeInvalidatedException) throw ce
          continue
        }
      }
      if (waitBeforeRetry != null) {
        waitBeforeRetry!!.deferred.join()
        continue
      }
      val entry = ownEntry!!
      try {
        val snapshot = locks.computeIfAbsent(placeKey) { Mutex() }.withLock {
          generation?.checkCurrent()
          val now = clock()
          val previous = store.read(placeKey)
          val lastRegistration = previous?.predictionsRegisteredAtMillis
          val register = registerPredictions ?: (lastRegistration == null || now - lastRegistration !in 0 until REGISTRATION_INTERVAL_MILLIS)
          val round = coordinator.refresh(latitude, longitude, registerPredictions = register)
          currentCoroutineContext().ensureActive()
          generation?.checkCurrent()
          val fresh = WeatherSnapshot.from(placeKey, latitude, longitude, round, now).copy(
            predictionsRegisteredAtMillis = if (register) now else lastRegistration,
          )
          // Niente risposte, niente scrittura: l'istantanea salvata resta quella buona. Si lancia invece
          // di restituire null perche' i chiamanti sono gia' scritti per il fallimento, e perche' cosi'
          // nemmeno `predictionsRegisteredAtMillis` avanza — su zero fetch non si e' seminato niente.
          // (E il gancio del registratore non parte: un giro a vuoto non si iscrive.)
          if (!round.producedAnything) throw EmptyRoundException(fresh.fetches)
          // Ondata 2c-4a · Le ore passate di questo giro si aggiungono all'archivio dello stesso posto (ieri contro oggi).
          val snap = store.write(fresh.carryingContextFrom(previous, now).keepingSeenHoursOf(previous, now).copy(
            dayArchive = DayArchive.carry(previous?.dayArchive, latitude, longitude, round.fused.hours, now, expiryNow()),
          ))
          if (register && placeKey == WeatherSnapshot.GPS_KEY) {
            try {
              generation?.checkCurrent()
              // Outside the wipe mutex: registrar obtains it only for its final writes.
              onGpsRoundRegistered(RegisteredRound(now, snap, round.fetches, generation?.observed))
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Exception) { /* Registration failure must not discard a valid snapshot. */ }
          }
          generation?.checkCurrent()
          snap
        }
        entry.deferred.complete(snapshot)
        return@withWeatherWipeEpoch snapshot
      } catch (t: Throwable) {
        entry.deferred.completeExceptionally(t)
        throw t
      } finally {
        synchronized(inFlightLock) {
          if (inFlight[placeKey] === entry) inFlight.remove(placeKey)
        }
      }
    }
    error("unreachable")
  }

  /**
   * Il contesto del giro precedente, quando questo giro non ne ha uno.
   *
   * Il contesto non e' fuso con niente, e' un bundle grezzo coi suoi timestamp letto per conto suo
   * dal nowcast e dalle precipitazioni osservate. Le ore FUSE che questo giro porta invece si
   * sostituiscono sempre per intero — innestarci l'ora di un altro giro darebbe un valore i cui
   * contributori non hanno risposto adesso, pesati da una classifica che nel frattempo si e' mossa,
   * e la provenienza diventerebbe una finzione.
   */
  private fun WeatherSnapshot.carryingContextFrom(previous: WeatherSnapshot?, now: Long): WeatherSnapshot {
    if (context != null || previous?.context == null) return this
    val carried = previous.context
    // Dal posto del contesto, non da quello del giro prima: un pezzo alla volta si arriverebbe ovunque.
    if (haversineKm(carried.latitude, carried.longitude, latitude, longitude) > MAX_DISTANCE_KM) return this
    if (now - carried.fetchedAtMillis !in -CLOCK_SKEW_MILLIS..CONTEXT_CARRY_MAX_AGE_MILLIS) return this
    // Se non copre piu' "adesso" non serve a nessuno: `at()` restituirebbe null comunque.
    if (carried.at(now) == null) return this
    return copy(context = carried, contextCarriedFromMillis = carried.fetchedAtMillis)
  }

  /**
   * Le ore gia' passate che questo giro non porta, dal giro precedente nello stesso posto: con Open-Meteo giu' nessun
   * fornitore da' la mattina, e alle 21 massima e minima sarebbero quelle della sera. Col passato viaggia anche il fuso,
   * che gli altri fornitori non dicono e che decide quando comincia «oggi».
   */
  private fun WeatherSnapshot.keepingSeenHoursOf(previous: WeatherSnapshot?, now: Long): WeatherSnapshot {
    if (previous == null || previous.distanceKmTo(latitude, longitude) > MAX_DISTANCE_KM) return this
    val first = minOf(now, fused.hours.minOfOrNull { it.timestampMillis } ?: now)
    val seen = previous.fused.hours.filter { it.timestampMillis in fusedHoursStart(now) until first && it.timestampMillis.isWholeHour() }
    return copy(fused = fused.copy(hours = seen + fused.hours), zoneId = zoneId ?: previous.zoneId)
  }

  companion object {
    /** Le previsioni si seminano al piu' una volta l'ora: gli orizzonti sono a ore intere. */
    const val REGISTRATION_INTERVAL_MILLIS: Long = 55 * 60_000L

    /** Di quanto un giro puo' stare nel futuro per un orologio appena corretto. */
    const val CLOCK_SKEW_MILLIS: Long = DataAge.CLOCK_SKEW_MILLIS

    /** Oltre tre km l'istantanea e' di un altro posto: la scala di un modello e' ~2 km. */
    const val MAX_DISTANCE_KM: Double = 3.0

    /**
     * Raggio massimo per condividere una richiesta gia' in volo: strettamente inferiore al limite
     * piu' restrittivo dei consumatori (2 km di `HomeBriefController` e `LocalPrecipitationEvaluator`).
     */
    const val COALESCE_MAX_DISTANCE_KM: Double = 1.0

    /**
     * Fin dove si riporta avanti il contesto: tre ore.
     *
     * Open-Meteo si chiede con le ore passate proprio perche' porta l'ANALISI recente — pioggia
     * dell'ultima ora, rotazione del vento. Oltre le tre ore quelle feature si leggerebbero da una
     * previsione invece che da un'analisi, e smetterebbero di significare cio' su cui il modello
     * e' stato addestrato.
     */
    const val CONTEXT_CARRY_MAX_AGE_MILLIS: Long = 3 * 3_600_000L
  }
}

/** Inherited by nested stages and repository async children; never renew an originating epoch. */
class WeatherWipeEpoch(val guard: DataWipeGuard, val observed: Long) :
  AbstractCoroutineContextElement(Key) {
  companion object Key : CoroutineContext.Key<WeatherWipeEpoch>
  fun isCurrent(): Boolean = guard.generation() == observed
  fun checkCurrent() {
    if (!isCurrent()) throw WeatherWipeInvalidatedException()
  }
  suspend fun <T : Any> write(block: suspend () -> T): T {
    currentCoroutineContext().ensureActive()
    return guard.writeIfUnchanged(observed) {
      currentCoroutineContext().ensureActive()
      block()
    } ?: throw WeatherWipeInvalidatedException()
  }
}

/** Segnala che una generazione di lavoro meteo e' stata invalidata da un wipe concorrente. */
class WeatherWipeInvalidatedException : CancellationException("Weather request invalidated by data wipe")

suspend fun weatherWipeEpoch(guard: DataWipeGuard?): WeatherWipeEpoch? {
  val inherited = currentCoroutineContext()[WeatherWipeEpoch]
  if (inherited != null) {
    require(guard == null || inherited.guard === guard) { "Weather stages must share DataWipeGuard" }
    return inherited
  }
  return guard?.let { WeatherWipeEpoch(it, it.snapshotGeneration()) }
}

suspend fun <T> withWeatherWipeEpoch(guard: DataWipeGuard?, block: suspend (WeatherWipeEpoch?) -> T): T {
  val epoch = weatherWipeEpoch(guard)
  epoch?.checkCurrent()
  return if (epoch == null) block(null) else withContext(epoch) { block(epoch) }
}
