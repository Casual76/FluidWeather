package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.model.ForecastBundle
import java.nio.file.Files
import dev.pampa.fluidweather.core.model.ForecastVerification
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HorizonBucket
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.RainBoardIds
import dev.pampa.fluidweather.core.model.RainEventPending
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.VerificationStore
import dev.pampa.fluidweather.core.model.WeatherEvidenceType
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.radar.CompositeRadarFramesSource
import dev.pampa.fluidweather.core.weather.radar.DpcRadarClient
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.nowcast.truth.RainWindows
import dev.pampa.fluidweather.nowcast.truth.TruthPanel
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.ModelVersions
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ondata2aMeteoFusionTest {

  private val now = 1_781_517_600_000L
  private val day = 86_400_000L
  private val hour = 3_600_000L

  private fun fakeHttp(routes: (String) -> String): ProviderHttp {
    val cacheDir = Files.createTempDirectory("ondata2a-http").toFile()
    val engine = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String = routes(url)
    }
    return ProviderHttp(engine, UrlCache(cacheDir) { now }, clock = { now })
  }

  @Test
  fun `nuovi modelli ICON-2I ICON-D2 ECMWF AIFS coprono le regioni giuste e restano fuori dal TruthPanel`() {
    val florenceIds = ProviderRegistry.available(43.77, 11.25, emptyMap()).map { it.id }.toSet()
    assertTrue("Firenze deve includere ICON-2I", ProviderRegistry.OPEN_METEO_ICON_2I in florenceIds)
    assertTrue("Firenze (43.77N) deve includere ICON-D2", ProviderRegistry.OPEN_METEO_ICON_D2 in florenceIds)
    assertTrue("Firenze deve includere ECMWF AIFS", ProviderRegistry.OPEN_METEO_ECMWF_AIFS in florenceIds)

    val palermoIds = ProviderRegistry.available(38.12, 13.36, emptyMap()).map { it.id }.toSet()
    assertTrue("Palermo deve includere ICON-2I", ProviderRegistry.OPEN_METEO_ICON_2I in palermoIds)
    assertFalse("Palermo (38.12N) e' fuori dal dominio ICON-D2", ProviderRegistry.OPEN_METEO_ICON_D2 in palermoIds)

    val nycIds = ProviderRegistry.available(40.71, -74.0, emptyMap()).map { it.id }.toSet()
    assertFalse("New York fuori da ICON-2I", ProviderRegistry.OPEN_METEO_ICON_2I in nycIds)
    assertFalse("New York fuori da ICON-D2", ProviderRegistry.OPEN_METEO_ICON_D2 in nycIds)
    assertTrue("ECMWF AIFS e' globale", ProviderRegistry.OPEN_METEO_ECMWF_AIFS in nycIds)

    // Invariante di indipendenza: nessun nuovo modello coincide con un giudice del TruthPanel.
    val clients = buildWeatherClients(fakeHttp { error("no network") })
    val newIds = listOf(
      ProviderRegistry.OPEN_METEO_ICON_2I,
      ProviderRegistry.OPEN_METEO_ICON_D2,
      ProviderRegistry.OPEN_METEO_ECMWF_AIFS,
    )
    newIds.forEach { id ->
      val client = clients[id] as OpenMeteoClient
      assertFalse("$id non deve essere nei giudici TruthPanel", client.model in TruthPanel.MODELS)
      assertFalse("$id non deve essere in JUDGE_PROVIDER_IDS", id in ProviderWindowPop.JUDGE_PROVIDER_IDS)
    }
  }

  @Test
  fun `PairedBrierSkill premia abilita reale sui giri comuni e non si fa ingannare dai giorni di sole`() {
    val rows = mutableListOf<RainEventVerification>()
    // 25 giri comuni su 6 giorni con pioggia mista: icon-2i batte gfs su ogni giro comune.
    for (i in 0 until 25) {
      val issued = now - (6 - i / 5) * day + (i % 5) * hour
      val rained = i % 2 == 0
      fun row(providerId: String, prob: Double) = RainEventVerification(
        prediction = RainEventPending(
          placeKey = "gps",
          latitude = 43.77,
          longitude = 11.25,
          roundId = i.toLong(),
          providerId = providerId,
          window = RainWindows.ONE_THREE.label,
          issuedAtMillis = issued,
          probability = prob,
          modelVersion = ModelVersions.TAG,
          tier = null,
        ),
        rained = rained,
        truthSumMm = if (rained) 2.0 else 0.0,
        truthVoters = 3,
        truthSource = TruthPanel.VERSION,
        settledAtMillis = issued + day,
      )
      rows += row(ProviderRegistry.OPEN_METEO_ICON_2I, if (rained) 0.85 else 0.10)
      rows += row(ProviderRegistry.OPEN_METEO_GFS, if (rained) 0.45 else 0.55)
      // Giudice AROME, meta-aggregatore best_match e barometro devono essere ignorati.
      rows += row(ProviderRegistry.OPEN_METEO_AROME, if (rained) 1.0 else 0.0)
      rows += row(ProviderRegistry.OPEN_METEO, if (rained) 0.95 else 0.05)
      rows += row(RainBoardIds.BAROMETER, if (rained) 0.9 else 0.05)
    }

    val weights = PairedBrierSkill.weights(
      verifications = rows,
      bucket = HorizonBucket.SHORT,
      latitude = 43.77,
      longitude = 11.25,
      providerIds = listOf(
        ProviderRegistry.OPEN_METEO_ICON_2I,
        ProviderRegistry.OPEN_METEO_GFS,
        ProviderRegistry.OPEN_METEO_AROME,
        ProviderRegistry.OPEN_METEO,
      ),
      nowMillis = now,
    )
    val icon2i = weights.getValue(ProviderRegistry.OPEN_METEO_ICON_2I)
    val gfs = weights.getValue(ProviderRegistry.OPEN_METEO_GFS)
    val arome = weights.getValue(ProviderRegistry.OPEN_METEO_AROME)
    val bestMatch = weights.getValue(ProviderRegistry.OPEN_METEO)
    assertEquals(WeightSource.LEARNED, icon2i.source)
    assertEquals(WeightSource.LEARNED, gfs.source)
    assertEquals("Il giudice AROME non deve mai diventare LEARNED", WeightSource.PRIOR, arome.source)
    assertEquals("Il meta-aggregatore best_match non deve mai diventare LEARNED", WeightSource.PRIOR, bestMatch.source)
    assertTrue("ICON-2I (${icon2i.weight}) deve pesare nettamente piu' di GFS (${gfs.weight})", icon2i.weight > gfs.weight * 1.4)

    // Per MEDIUM (6-24 h) le finestre 0-6 h non vengono riutilizzate: tutti restano PRIOR.
    val medium = PairedBrierSkill.weights(
      verifications = rows,
      bucket = HorizonBucket.MEDIUM,
      latitude = 43.77,
      longitude = 11.25,
      providerIds = listOf(ProviderRegistry.OPEN_METEO_ICON_2I, ProviderRegistry.OPEN_METEO_GFS),
      nowMillis = now,
    )
    assertTrue(medium.values.all { it.source == WeightSource.PRIOR })
  }

  @Test
  fun `ForecastFusion genera bande P10-P50-P90, calcola bulbo umido e WeatherSnapshotCodec li conserva`() = runBlocking {
    val emptyStore = object : VerificationStore {
      override suspend fun addPending(predictions: List<PendingPrediction>) = Unit
      override suspend fun duePending(nowMillis: Long) = emptyList<PendingPrediction>()
      override suspend fun removePending(predictions: List<PendingPrediction>) = Unit
      override suspend fun addVerifications(verifications: List<ForecastVerification>) = Unit
      override suspend fun verificationsFor(variable: String, bucket: HorizonBucket) = emptyList<ForecastVerification>()
      override suspend fun allVerifications(sinceMillis: Long) = emptyList<ForecastVerification>()
    }
    val fusion = ForecastFusion(ProviderScoreboard(emptyStore))

    fun fetch(id: String, temp: Double, rh: Double, fl: Double?): ProviderFetch {
      val desc = ProviderRegistry.all.first { it.id == id }
      return ProviderFetch(
        descriptor = desc,
        bundle = ForecastBundle(
          providerId = id,
          fetchedAtMillis = now,
          latitude = 43.77,
          longitude = 11.25,
          hourly = listOf(
            HourlyPoint(
              timestampMillis = now + hour,
              temperatureC = temp,
              relativeHumidityPercent = rh,
              precipitationMm = 1.0,
              precipitationProbabilityPercent = 60.0,
              kind = WeatherKind.RAIN,
              freezingLevelMeters = fl,
            ),
          ),
        ),
        error = null,
      )
    }

    val fused = fusion.fuse(
      fetches = listOf(
        fetch(ProviderRegistry.OPEN_METEO_ICON_2I, temp = 12.0, rh = 80.0, fl = 1800.0),
        fetch(ProviderRegistry.OPEN_METEO_ECMWF, temp = 15.0, rh = 70.0, fl = 2100.0),
        fetch(ProviderRegistry.MET_NORWAY, temp = 18.0, rh = 60.0, fl = null),
      ),
      latitude = 43.77,
      longitude = 11.25,
      nowMillis = now,
    )

    val h1 = fused.hours.single()
    val tempVal = h1.values[FusionVariables.TEMPERATURE]!!
    assertNotNull("Deve avere banda P10-P50-P90 da 3 modelli", tempVal.band)
    assertEquals(3, tempVal.band!!.sourceCount)
    assertTrue(tempVal.band!!.p10 < tempVal.band!!.p50 && tempVal.band!!.p50 < tempVal.band!!.p90)
    assertNotNull("Bulbo umido derivato da Stull anche per MET Norway", h1.values[FusionVariables.WET_BULB])
    assertEquals(3, h1.values[FusionVariables.WET_BULB]!!.contributions.size)
    assertNotNull("Zero termico fuso dai modelli che lo espongono", h1.values[FusionVariables.FREEZING_LEVEL])

    val snap = WeatherSnapshot("place-1", 43.77, 11.25, now, emptyList(), fused, context = null)
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(snap))!!
    val decodedBand = decoded.fused.hours.single().values[FusionVariables.TEMPERATURE]!!.band
    assertNotNull(decodedBand)
    assertEquals(tempVal.band!!.p10, decodedBand!!.p10, 1e-6)
    assertEquals(tempVal.band!!.p90, decodedBand.p90, 1e-6)
  }

  @Test
  fun `DpcRadarClient usa cadenza 5 min in Italia e CompositeRadarFramesSource ripiega su RainViewer`() = runBlocking {
    val dpcTs = now - 5 * 60_000L
    val rvTs = (now - 10 * 60_000L) / 1_000L
    val http = fakeHttp { url ->
      when {
        url.contains("protezionecivile") -> """{"total":1,"lastProducts":[{"productType":"VMI","time":$dpcTs,"period":"PT5M"}]}"""
        url.contains("rainviewer") -> """{"host":"https://tilecache.rainviewer.com","generated":$rvTs,"radar":{"past":[{"time":$rvTs,"path":"/v2/radar/$rvTs"}],"nowcast":[]}}"""
        else -> error("unexpected url $url")
      }
    }
    val dpc = DpcRadarClient(http, clock = { now })
    val rv = RainViewerClient(http)
    val composite = CompositeRadarFramesSource(dpc, rv)

    // In Italia -> DPC 5 minuti con 12 fotogrammi ricostruiti e WMS GeoWebCache EPSG:3857 valido.
    val italy = composite.framesFor(43.77, 11.25)!!
    assertEquals(DpcRadarClient.MAX_PAST_FRAMES, italy.past.size)
    assertEquals(DpcRadarClient.CADENCE_MILLIS, italy.cadenceMillis)
    assertEquals(DpcRadarClient.ATTRIBUTION, italy.sourceAttribution)
    assertEquals(RadarTileScheme.DPC_WMS, italy.tileScheme)
    assertFalse(italy.supportsRainViewerCoverage)
    val tileUrl = italy.tileUrl(italy.past.last(), zoom = 7, x = 68, y = 46)
    assertTrue(tileUrl.contains("radar-geowebcache.protezionecivile.it/service/wms"))
    assertTrue(tileUrl.contains("CRS=EPSG:3857"))
    assertTrue(tileUrl.contains("LAYERS=radar:vmi"))
    assertTrue(tileUrl.contains("TILED=true"))
    // Verifica equals strutturale (Compose/StateFlow-safe).
    assertEquals(italy, composite.framesFor(43.77, 11.25))

    // Fuori dall'Italia (New York) -> DPC non interrogato, ripiega subito su RainViewer 10 minuti.
    val outside = composite.framesFor(40.71, -74.0)!!
    assertEquals(600_000L, outside.cadenceMillis)
    assertEquals(RainViewerClient.ATTRIBUTION, outside.sourceAttribution)
    assertTrue(outside.supportsRainViewerCoverage)
    assertNull(dpc.frames(40.71, -74.0))
  }

  @Test
  fun `ForecastFusion deduplica ICON-D2 vs icon_seamless e best_match nella media e nelle bande`() = runBlocking {
    val emptyStore = object : VerificationStore {
      override suspend fun addPending(predictions: List<PendingPrediction>) = Unit
      override suspend fun duePending(nowMillis: Long) = emptyList<PendingPrediction>()
      override suspend fun removePending(predictions: List<PendingPrediction>) = Unit
      override suspend fun addVerifications(verifications: List<ForecastVerification>) = Unit
      override suspend fun verificationsFor(variable: String, bucket: HorizonBucket) = emptyList<ForecastVerification>()
      override suspend fun allVerifications(sinceMillis: Long) = emptyList<ForecastVerification>()
    }
    val fusion = ForecastFusion(ProviderScoreboard(emptyStore))

    fun fetch(id: String, hoursList: List<Pair<Long, Double>>): ProviderFetch {
      val desc = ProviderRegistry.all.first { it.id == id }
      return ProviderFetch(
        descriptor = desc,
        bundle = ForecastBundle(
          providerId = id,
          fetchedAtMillis = now,
          latitude = 45.5,
          longitude = 11.0,
          hourly = hoursList.map { (ts, temp) -> HourlyPoint(ts, temperatureC = temp, kind = WeatherKind.CLEAR) },
        ),
        error = null,
      )
    }

    val h1Ts = now + hour
    val h60Ts = now + 60 * hour
    val fused = fusion.fuse(
      fetches = listOf(
        fetch(ProviderRegistry.OPEN_METEO, listOf(h1Ts to 10.0, h60Ts to 14.0)),
        fetch(ProviderRegistry.OPEN_METEO_ICON_D2, listOf(h1Ts to 10.0)), // 0-48h
        fetch(ProviderRegistry.OPEN_METEO_ICON, listOf(h1Ts to 10.0, h60Ts to 14.0)), // duplicato di D2 a +1h, utile a +60h
        fetch(ProviderRegistry.OPEN_METEO_ECMWF, listOf(h1Ts to 18.0, h60Ts to 18.0)),
        fetch(ProviderRegistry.MET_NORWAY, listOf(h1Ts to 18.0, h60Ts to 18.0)),
      ),
      latitude = 45.5,
      longitude = 11.0,
      nowMillis = now,
    )

    // A +1h: ICON-D2 sopprime icon_seamless e >=2 modelli espliciti escludono best_match -> solo 3 fonti indipendenti!
    val h1Temp = fused.hours.first { it.timestampMillis == h1Ts }.values[FusionVariables.TEMPERATURE]!!
    val h1Ids = h1Temp.contributions.map { it.providerId }.toSet()
    assertEquals(setOf(ProviderRegistry.OPEN_METEO_ICON_D2, ProviderRegistry.OPEN_METEO_ECMWF, ProviderRegistry.MET_NORWAY), h1Ids)
    assertEquals(3, h1Temp.band!!.sourceCount)
    assertTrue("Senza doppio/triplo conteggio di ICON-D2 (10 °C), la media deve stare sopra 14.5 °C (era ${h1Temp.value})", h1Temp.value > 14.5)

    // A +60h: ICON-D2 ha finito il suo orizzonte -> icon_seamless subentra normalmente senza buchi!
    val h60Temp = fused.hours.first { it.timestampMillis == h60Ts }.values[FusionVariables.TEMPERATURE]!!
    val h60Ids = h60Temp.contributions.map { it.providerId }.toSet()
    assertTrue(ProviderRegistry.OPEN_METEO_ICON in h60Ids)
    assertFalse(ProviderRegistry.OPEN_METEO in h60Ids)
  }

  @Test
  fun `OpenMeteoEnsembleClient legge control run multi-modello e bilancia i pesi per modello`() = runBlocking {
    val tSec = (now + hour) / 1_000L
    val http = fakeHttp {
      """
      {
        "hourly": {
          "time": [$tSec],
          "temperature_2m_icon_seamless": [10.0],
          "temperature_2m_member01_icon_seamless": [10.0],
          "temperature_2m_ecmwf_ifs025": [20.0],
          "temperature_2m_member01_ecmwf_ifs025": [20.0],
          "temperature_2m_member02_ecmwf_ifs025": [20.0],
          "temperature_2m_member03_ecmwf_ifs025": [20.0],
          "temperature_2m_member04_ecmwf_ifs025": [20.0],
          "temperature_2m_member05_ecmwf_ifs025": [20.0]
        }
      }
      """.trimIndent()
    }
    val client = OpenMeteoEnsembleClient(http, models = "icon_seamless,ecmwf_ifs025")
    val forecast = client.fetch(43.77, 11.25)!!
    val band = forecast.hours.single().temperatureC!!
    // 2 membri ICON (10 °C) + 6 membri ECMWF (20 °C), ma bilanciati 50/50 per modello -> P50 = 15 °C (non 20 °C)!
    assertEquals(8, band.sourceCount)
    assertEquals(15.0, band.p50, 0.5)
  }

  @Test
  fun `ShortRangeRainFusion fonde advezione radar, barometro e NWP con pesi normalizzati per orizzonte`() {
    val radar = RadarReading(
      frameTimeMillis = now - 5 * 60_000L,
      frameAgeMin = 5,
      boxKm = 30,
      atPointDbz = 35,
      nearest = null,
      searchedKm = 30.0,
      areaRainingPct = 40,
      maxDbz = 40,
      trend = RadarTrend.STEADY,
      trendDbzPer10Min = 0.0,
      motion = null,
      eta = null,
      nowcastAtPoint = emptyList(),
      coverage = 1.0,
      confidence = 0.85,
      notes = emptyList(),
      geographicCoverage = GeographicCoverage.SUPPORTED,
      sampledAtMillis = now,
      temporalResolutionMillis = 300_000L,
      complete = true,
    )
    val verdict = NowcastVerdict(
      windows = listOf(
        WindowVerdict(RainWindows.ZERO_ONE.label, 0.70, 0.55, 0.85, emptyList()),
        WindowVerdict(RainWindows.ONE_THREE.label, 0.60, 0.45, 0.75, emptyList()),
        WindowVerdict(RainWindows.THREE_SIX.label, 0.25, 0.15, 0.40, emptyList()),
      ),
      level = AlertLevel.SORVEGLIANZA,
    )
    val nwpHours = (0..6).map { h ->
      dev.pampa.fluidweather.core.model.FusedHour(
        timestampMillis = now + h * hour,
        values = mapOf(
          FusionVariables.PRECIP_PROBABILITY to dev.pampa.fluidweather.core.model.FusedValue(20.0, emptyList()),
          FusionVariables.PRECIPITATION to dev.pampa.fluidweather.core.model.FusedValue(0.2, emptyList()),
        ),
        kind = WeatherKind.CLOUDY,
      )
    }

    val steps = ShortRangeRainFusion.fuse(
      nowMillis = now,
      fusedHours = nwpHours,
      radar = radar,
      verdict = verdict,
      barometerHistoryHours = 12.0,
      stepMinutes = 30,
      horizonMinutes = 300,
    )
    assertTrue(steps.isNotEmpty())
    val t0Step = steps.first()
    val t4hStep = steps.first { it.leadMinutes == 240 }

    // A t=0 il radar domina; a +4h il radar e' spento e domina l'NWP.
    assertTrue("A t=0 il peso radar (${t0Step.weights.radar}) deve superare NWP (${t0Step.weights.nwp})", t0Step.weights.radar > t0Step.weights.nwp)
    assertEquals(0.0, t4hStep.weights.radar, 1e-9)
    assertTrue("A +4h NWP deve superare il barometro", t4hStep.weights.nwp > t4hStep.weights.barometer)
    assertTrue(WeatherEvidenceType.RADAR_ESTIMATE in t0Step.evidence)
    assertTrue(WeatherEvidenceType.MEASUREMENT in t0Step.evidence)
    assertTrue(WeatherEvidenceType.MODEL in t0Step.evidence)

    // Somma dei pesi sempre = 1.0.
    steps.forEach { s ->
      assertEquals(1.0, s.weights.radar + s.weights.barometer + s.weights.nwp, 1e-6)
    }

    // Nessuna sorgente -> lista vuota onesta.
    assertTrue(ShortRangeRainFusion.fuse(nowMillis = now, fusedHours = emptyList()).isEmpty())
  }
}
