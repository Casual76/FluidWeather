package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.data.DataWipeGuard
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.weather.radar.DpcRadarClient
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ondata 2c-1 · I dati che l'app ha gia', resi visibili senza rete: la lettura del radar in cache per la timeline
 * «prossime 2 ore» della home, e l'indirizzo WMS del DPC come lo vuole una sorgente raster di `engine-map`.
 */
class Ondata2c1CachedRadarTest {
  @get:Rule val temporary = TemporaryFolder()
  private val f = AssessmentFixture()

  @Test(timeout = 10_000)
  fun `la lettura radar gia' fatta dal brief torna senza un secondo caricamento`() = runBlocking {
    val guard = DataWipeGuard()
    var loads = 0
    val cache = RadarAssessmentCache(temporary.newFolder(), guard) { f.noon }
    val service = WeatherBriefService(this, { _, _ -> loads++; f.radar(30) }, { f.noon }, radarCache = cache, wipeGuard = guard)
    service.brief(f.place, f.point, null)
    assertEquals(1, loads)
    assertEquals(f.radar(30), service.cachedRadarSample(f.point))
    assertEquals("la cache non chiede mai la rete", 1, loads)
  }

  @Test(timeout = 10_000)
  fun `senza una lettura in cache non c'e' niente, e la rete non parte`() = runBlocking {
    val guard = DataWipeGuard()
    val cache = RadarAssessmentCache(temporary.newFolder(), guard) { f.noon }
    val service = WeatherBriefService(this, { _, _ -> error("la cache non deve caricare") }, { f.noon },
      radarCache = cache, wipeGuard = guard)
    assertNull(service.cachedRadarSample(f.point))
    assertNull(service.cachedRadarSample(GeoPoint(45.0, 9.0)))
  }

  @Test(timeout = 10_000)
  fun `dopo la cancellazione dei dati la lettura in cache non c'e' piu'`() = runBlocking {
    val guard = DataWipeGuard()
    val cache = RadarAssessmentCache(temporary.newFolder(), guard) { f.noon }
    val service = WeatherBriefService(this, { _, _ -> f.radar(30) }, { f.noon }, radarCache = cache, wipeGuard = guard)
    service.brief(f.place, f.point, null)
    guard.wipe { service.clear() }
    assertNull(service.cachedRadarSample(f.point))
  }

  @Test(timeout = 10_000)
  fun `senza cache su disco vale la memoria, finche' la lettura non scade`() = runBlocking {
    var now = f.noon
    val service = WeatherBriefService(this, { _, _ -> f.radar(30) }, { now }, inputTtlMillis = 60_000L)
    service.brief(f.place, f.point, null)
    assertEquals(f.radar(30), service.cachedRadarSample(f.point))
    now += 60_001L
    assertNull(service.cachedRadarSample(f.point))
  }

  @Test(timeout = 10_000)
  fun `una lettura vecchia dal disco torna com'e', e la fusione a breve termine la scarta da se'`() = runBlocking {
    var now = f.noon
    val guard = DataWipeGuard()
    val cache = RadarAssessmentCache(temporary.newFolder(), guard) { now }
    val service = WeatherBriefService(this, { _, _ -> error("la cache non deve caricare") }, { now },
      radarCache = cache, wipeGuard = guard)
    cache.put(f.point, f.radar(30), cache.epoch())
    val hours = (0..3).map {
      FusedHour(f.noon + it * 3_600_000L, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(20.0, emptyList())), null)
    }
    // Fresca: il radar pesa sui passi vicini.
    val fresh = (service.cachedRadarSample(f.point) as RadarSample.Ok).reading
    assertTrue(ShortRangeRainFusion.fuse(now, hours, radar = fresh).any { WeatherEvidenceType.RADAR_ESTIMATE in it.evidence })
    // Sei ore dopo il disco la ridà uguale (non ha scadenza), ma la fusione non la usa piu'.
    now += 6 * 3_600_000L
    val old = (service.cachedRadarSample(f.point) as RadarSample.Ok).reading
    assertEquals(fresh, old)
    val later = (0..3).map {
      FusedHour(now + it * 3_600_000L, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(20.0, emptyList())), null)
    }
    val steps = ShortRangeRainFusion.fuse(now, later, radar = old)
    assertTrue(steps.isNotEmpty())
    assertTrue(steps.none { WeatherEvidenceType.RADAR_ESTIMATE in it.evidence })
  }

  @Test
  fun `l'indirizzo WMS del DPC lascia il riquadro a MapLibre e tiene tempo, strato e trasparenza`() {
    val template = DpcRadarClient.wmsTileTemplate("2026-12-09T10:05:00Z")
    assertTrue(template, template.startsWith(DpcRadarClient.WMS_BASE_URL + "?"))
    assertTrue(template, "BBOX={bbox-epsg-3857}" in template)
    assertTrue(template, "TIME=2026-12-09T10:05:00Z" in template)
    assertTrue(template, "LAYERS=${DpcRadarClient.WMS_LAYER_VMI}" in template)
    assertTrue(template, "CRS=EPSG:3857" in template && "TRANSPARENT=true" in template)
    assertTrue(template, "WIDTH=256&HEIGHT=256" in template)
    assertFalse("nessuno spazio: la mappa rifiuterebbe l'indirizzo", template.any { it.isWhitespace() })
    // Riempito a mano, e' lo stesso indirizzo di una tessera singola.
    val bbox = DpcRadarClient.tileBbox3857(5, 17, 11)
    val filled = template.replace(
      "{bbox-epsg-3857}",
      String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f,%.2f", bbox[0], bbox[1], bbox[2], bbox[3]),
    )
    assertEquals(DpcRadarClient.wmsTileUrl("2026-12-09T10:05:00Z", 5, 17, 11), filled)
  }
}
