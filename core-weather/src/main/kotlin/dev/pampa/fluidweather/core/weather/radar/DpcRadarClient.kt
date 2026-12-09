package dev.pampa.fluidweather.core.weather.radar

import dev.pampa.fluidweather.core.weather.Coverage
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.RadarFrame
import dev.pampa.fluidweather.core.weather.RadarFrames
import dev.pampa.fluidweather.core.weather.RadarTileScheme
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.asArray
import dev.pampa.fluidweather.core.weather.double
import dev.pampa.fluidweather.core.weather.get
import dev.pampa.fluidweather.core.weather.string
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Client per il composito radar nazionale del Dipartimento della Protezione Civile (Italia,
 * prodotto `VMI` a cadenza **5 minuti**, licenza CC BY 4.0):
 * - attivo SOLO entro il dominio geografico italiano ([ITALY_BOX]);
 * - scarica la lista dei timestamp ufficiali a 5 minuti (`radar-api.protezionecivile.it`) e
 *   genera tile WMS EPSG:3857 on-demand per ogni fotogramma;
 * - fail-open: fuori dall'Italia o su qualunque errore HTTP/parsing restituisce `null` cosi'
 *   [CompositeRadarFramesSource] ripiega automaticamente su RainViewer.
 */
class DpcRadarClient(
  private val http: ProviderHttp,
  private val clock: () -> Long = System::currentTimeMillis,
) {

  fun covers(latitude: Double, longitude: Double): Boolean =
    latitude.isFinite() && longitude.isFinite() && ITALY_BOX.contains(latitude, longitude)

  suspend fun frames(latitude: Double, longitude: Double): RadarFrames? {
    if (!covers(latitude, longitude)) return null
    val response = try {
      http.readJsonTimed(
        url = LAST_PRODUCTS_URL,
        maxAgeMillis = FRAMES_TTL_MILLIS,
        headers = mapOf(
          "origin" to PORTAL_ORIGIN,
          "referer" to "$PORTAL_ORIGIN/",
        ),
      )
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    }
    val now = clock()
    val rawTimestamps = parseTimestamps(response.value)
      .distinct()
      .sorted()
      .filter { ts ->
        ts > 0L &&
          ts <= now + RadarSafety.FUTURE_TOLERANCE_MILLIS &&
          now - ts <= MAX_HISTORY_MILLIS
      }
      .takeLast(MAX_PAST_FRAMES)

    if (rawTimestamps.isEmpty()) return null
    val newest = rawTimestamps.last()
    if (now - newest > RadarSafety.MAX_FRAME_AGE_MILLIS) return null

    val pastFrames = rawTimestamps.map { ts ->
      RadarFrame(timeMillis = ts, path = ISO_UTC.format(Instant.ofEpochMilli(ts)))
    }
    return RadarFrames(
      host = WMS_BASE_URL,
      generatedMillis = newest,
      past = pastFrames,
      nowcast = emptyList(),
      downloadedAtMillis = response.downloadedAtMillis,
      cadenceMillis = CADENCE_MILLIS,
      sourceAttribution = ATTRIBUTION,
      tileScheme = RadarTileScheme.DPC_WMS,
    )
  }

  private fun parseTimestamps(root: kotlinx.serialization.json.JsonElement): List<Long> {
    val result = mutableListOf<Long>()
    // Formato DPC `findLastProductByType`: oggetto singolo con `time` (epoch ms o ISO) oppure array `lastProducts`.
    fun tryExtract(element: kotlinx.serialization.json.JsonElement) {
      val asLong = element["time"].double()?.takeIf { it.isFinite() && it > 0.0 }?.toLong()
      if (asLong != null) {
        result += if (asLong < 10_000_000_000L) asLong * 1_000L else asLong
        return
      }
      val asIso = element["time"].string() ?: element["timestamp"].string()
      if (asIso != null) {
        runCatching { Instant.parse(asIso).toEpochMilli() }.getOrNull()?.let { result += it }
      }
    }
    val products = runCatching { root["lastProducts"].asArray() }.getOrDefault(emptyList())
    if (products.isNotEmpty()) {
      products.forEach(::tryExtract)
    } else {
      val arr = runCatching { root.asArray() }.getOrDefault(emptyList())
      if (arr.isNotEmpty()) {
        arr.forEach(::tryExtract)
      } else {
        tryExtract(root)
      }
    }
    // L'API reale DPC (`findLastProductByType?type=VMI`) risponde spesso con un solo elemento
    // (`{"total":1,"lastProducts":[{"productType":"VMI","time":<ms>,"period":"PT5M"}]}`):
    // ricostruisce sempre gli ultimi fotogrammi 5-min all'indietro quando arriva un solo timestamp.
    if (result.size == 1) {
      val latest = result.first()
      result.clear()
      for (i in (MAX_PAST_FRAMES - 1) downTo 0) {
        result += latest - i * CADENCE_MILLIS
      }
    }
    return result
  }

  companion object {
    val ITALY_BOX: Coverage.Box = Coverage.Box(35.5, 47.5, 6.5, 19.0)
    const val CADENCE_MILLIS: Long = 5 * 60_000L
    const val FRAMES_TTL_MILLIS: Long = 2 * 60_000L
    const val MAX_HISTORY_MILLIS: Long = 2 * 3_600_000L
    const val MAX_PAST_FRAMES: Int = 12
    const val LAST_PRODUCTS_URL: String = "https://radar-api.protezionecivile.it/findLastProductByType?type=VMI"
    const val PORTAL_ORIGIN: String = "https://radar.protezionecivile.it"
    const val WMS_BASE_URL: String = "https://radar-geowebcache.protezionecivile.it/service/wms"
    const val WMS_LAYER_VMI: String = "radar:vmi"
    const val ATTRIBUTION: String = "Radar © Dipartimento della Protezione Civile"
    private const val WEB_MERCATOR_HALF_WORLD: Double = 20_037_508.342789244
    private val ISO_UTC: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)

    /** Converte un tile XYZ WebMercator `(z, x, y)` nel `BBOX` metrico EPSG:3857 per WMS 1.3.0. */
    fun tileBbox3857(zoom: Int, x: Int, y: Int): DoubleArray {
      val n = (1 shl zoom.coerceIn(0, 18)).toDouble()
      val span = (2.0 * WEB_MERCATOR_HALF_WORLD) / n
      val minX = -WEB_MERCATOR_HALF_WORLD + x * span
      val maxX = minX + span
      val maxY = WEB_MERCATOR_HALF_WORLD - y * span
      val minY = maxY - span
      return doubleArrayOf(minX, minY, maxX, maxY)
    }

    /**
     * Ondata 2c-1 · L'indirizzo WMS di un fotogramma come lo vuole una sorgente raster di MapLibre: lo stesso di
     * [wmsTileUrl], col riquadro lasciato al segnaposto `{bbox-epsg-3857}` che MapLibre riempie tessera per tessera.
     */
    fun wmsTileTemplate(isoTime: String, size: Int = 256): String =
      "$WMS_BASE_URL?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&TILED=true" +
        "&LAYERS=$WMS_LAYER_VMI&STYLES=&FORMAT=image/png&TRANSPARENT=true&CRS=EPSG:3857" +
        "&WIDTH=$size&HEIGHT=$size&BBOX=$BBOX_TOKEN&TIME=$isoTime"

    /** Il segnaposto del riquadro EPSG:3857 che MapLibre riempie da se' nelle sorgenti raster. */
    const val BBOX_TOKEN: String = "{bbox-epsg-3857}"

    fun wmsTileUrl(isoTime: String, zoom: Int, x: Int, y: Int, size: Int = 256): String {
      val bbox = tileBbox3857(zoom, x, y)
      val bboxStr = String.format(Locale.ROOT, "%.2f,%.2f,%.2f,%.2f", bbox[0], bbox[1], bbox[2], bbox[3])
      return wmsTileTemplate(isoTime, size).replace(BBOX_TOKEN, bboxStr)
    }
  }
}

/**
 * Sorgente composita dei fotogrammi radar per la mappa: usa DPC Italia a 5 minuti quando il punto
 * cade nel dominio italiano e il servizio e' raggiungibile e fresco, altrimenti ripiega senza
 * errori su RainViewer globale.
 */
class CompositeRadarFramesSource(
  private val dpc: DpcRadarClient,
  private val rainViewer: RainViewerClient,
) {
  suspend fun framesFor(latitude: Double, longitude: Double): RadarFrames? {
    if (dpc.covers(latitude, longitude)) {
      dpc.frames(latitude, longitude)?.let { return it }
    }
    return rainViewer.frames()
  }
}
