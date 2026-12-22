package dev.pampa.fluidweather.core.weather

import dev.antigravity.fluidengine.net.EngineHttp
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.nowcast.truth.RainWindows
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Un'ora fusa va dall'ora T all'ora dopo, qualunque convenzione usi il fornitore, e la previsione tiene il giorno intero:
 * fusione, verifica, istantanee vecchie, giri senza Open-Meteo, grafico delle prossime due ore. Il barometro (v3) invece
 * continua a leggere le righe grezze di Open-Meteo, identiche a prima.
 */
class RainHourFusionTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val day = LocalDate.of(2026, 7, 10)
  private val midnight = day.atStartOfDay(rome).toInstant().toEpochMilli()
  private val latitude = 43.77
  private val longitude = 11.25

  private fun at(h: Int, minute: Int = 0) = midnight + h * hour + minute * 60_000L
  private fun fetch(bundle: ForecastBundle) = ProviderFetch(ProviderRegistry.all.first { it.id == bundle.providerId }, bundle, null)
  private suspend fun fuse(now: Long, vararg bundles: ForecastBundle) =
    ForecastFusion(ProviderScoreboard(InMemoryVerificationStore(), clock = { now })).fuse(bundles.map(::fetch), latitude, longitude, now)

  /** Piove 4 mm solo fra le 14 e le 15; ogni fornitore lo scrive a modo suo. */
  private fun openMeteo(id: String = ProviderRegistry.OPEN_METEO, hours: IntRange = -24..48) = ForecastBundle(id, at(12), latitude, longitude,
    hours.map { h ->
      HourlyPoint(at(h), temperatureC = temperature(h), precipitationMm = if (h == 15) 4.0 else 0.0,
        precipitationProbabilityPercent = if (h == 15) 90.0 else 5.0, kind = if (h == 15) WeatherKind.RAIN else WeatherKind.CLOUDY)
    }, zoneId = rome.id, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING))

  private fun metNorway(hours: IntRange) = ForecastBundle(ProviderRegistry.MET_NORWAY, at(12), latitude, longitude,
    hours.map { h ->
      HourlyPoint(at(h), temperatureC = temperature(h), precipitationMm = if (h == 14) 4.0 else 0.0,
        kind = if (h == 14) WeatherKind.RAIN else WeatherKind.CLOUDY)
    }, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING))

  /** 33 gradi alle 15, 18 a mezzanotte. */
  private fun temperature(h: Int): Double = Math.floorMod(h, 24).let { if (it <= 15) 18.0 + it else 48.0 - it }

  private fun FusedForecast.mm(h: Int) = hours.first { it.timestampMillis == at(h) }.values[FusionVariables.PRECIPITATION]?.value
  private fun FusedForecast.pop(h: Int) = hours.first { it.timestampMillis == at(h) }.values[FusionVariables.PRECIP_PROBABILITY]?.value

  @Test
  fun `due fonti concordi sulla stessa ora di pioggia restano una sola ora`() = runTest {
    val fused = fuse(at(12), openMeteo(), metNorway(12..48))
    assertEquals(listOf(0.0, 4.0, 0.0), listOf(13, 14, 15).map { fused.mm(it)!! })
    assertEquals(listOf(5.0, 90.0, 5.0), listOf(13, 14, 15).map { fused.pop(it)!! })
    assertEquals(listOf(WeatherKind.CLOUDY, WeatherKind.RAIN, WeatherKind.CLOUDY),
      listOf(13, 14, 15).map { h -> fused.hours.first { it.timestampMillis == at(h) }.kind })
  }

  @Test
  fun `NWS conta dall'inizio del periodo e OpenWeatherMap dalle tre ore prima`() = runTest {
    val nws = ForecastBundle(ProviderRegistry.NWS, at(12), latitude, longitude,
      (12..20).map { HourlyPoint(at(it), temperatureC = 20.0, precipitationProbabilityPercent = if (it == 14) 80.0 else 0.0) },
      hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING))
    assertEquals(listOf(0.0, 80.0, 0.0), fuse(at(12), nws).let { f -> listOf(13, 14, 15).map { f.pop(it)!! } })
    val owm = ForecastBundle(ProviderRegistry.OPENWEATHERMAP, at(12), latitude, longitude,
      listOf(12, 15, 18, 21).map { HourlyPoint(at(it), temperatureC = 20.0, precipitationMm = if (it == 18) 6.0 else 0.0,
        precipitationProbabilityPercent = if (it == 18) 70.0 else 0.0) },
      hourlyPrecipitation = PrecipitationAccumulation(3 * hour, AccumulationAnchor.PRECEDING))
    val fused = fuse(at(12), owm)
    assertEquals(listOf(0.0, 2.0, 0.0), listOf(12, 15, 18).map { fused.mm(it)!! })
    assertEquals(listOf(0.0, 70.0, 0.0), listOf(12, 15, 18).map { fused.pop(it)!! })
  }

  @Test
  fun `i client dichiarano la convenzione della loro documentazione`() = runTest {
    fun http(vararg routes: Pair<String, String>) = ProviderHttp(object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>) =
        this@RainHourFusionTest.javaClass.getResource("/" + routes.first { url.contains(it.first) }.second)!!.readText()
    }, UrlCache(Files.createTempDirectory("cache").toFile()))
    fun descriptor(id: String) = ProviderRegistry.all.first { it.id == id }
    val following = PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING)
    assertEquals(following, MetNorwayClient(descriptor(ProviderRegistry.MET_NORWAY), http("api.met.no" to "metno.json")).fetch(43.83, 11.2, null).hourlyPrecipitation)
    assertEquals(following, NwsClient(descriptor(ProviderRegistry.NWS), http("api.weather.gov/points" to "nws-points.json", "forecast/hourly" to "nws-hourly.json")).fetch(40.7, -74.0, null).hourlyPrecipitation)
    assertEquals(following, MeteosourceClient(descriptor(ProviderRegistry.METEOSOURCE), http("meteosource" to "meteosource.json")).fetch(43.83, 11.2, "k").hourlyPrecipitation)
    assertEquals(PrecipitationAccumulation(3 * hour, AccumulationAnchor.PRECEDING),
      OpenWeatherMapClient(descriptor(ProviderRegistry.OPENWEATHERMAP), http("openweathermap" to "owm.json")).fetch(43.83, 11.2, "k").hourlyPrecipitation)
    assertEquals(PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING),
      OpenMeteoClient(descriptor(ProviderRegistry.OPEN_METEO), http("open-meteo" to "openmeteo.json")).fetch(43.83, 11.2, null).hourlyPrecipitation)
  }

  @Test
  fun `la classifica della pioggia legge la stessa riga della fusione`() {
    val issued = at(12, 20)
    for (bundle in listOf(openMeteo(), metNorway(12..48).copy(providerId = ProviderRegistry.NWS,
      hourly = metNorway(12..48).hourly.map { it.copy(precipitationProbabilityPercent = if (it.timestampMillis == at(14)) 90.0 else 5.0) }))) {
      val slot = RainWindows.slotEnds(RainWindows.anchorOf(issued), RainWindows.ONE_THREE)
      val fromRows = slot.maxOf { bundle.rainRowAt(it - hour)!!.precipitationProbabilityPercent!! } / 100
      assertEquals(bundle.providerId, fromRows, ProviderWindowPop.of(bundle, ProviderWindowPop.conventionOf(bundle.providerId), issued, RainWindows.ONE_THREE)!!, 0.0)
    }
  }

  // --------------------------------------------------------------------- il giorno intero

  @Test
  fun `la massima vista alle 21 e' quella del giorno, con o senza il fuso del pacchetto`() = runTest {
    for (bundle in listOf(openMeteo(), openMeteo().copy(zoneId = null))) for (h in listOf(1, 9, 21, 23)) {
      val fused = fuse(at(h, 5), bundle)
      assertEquals("alle $h", 18.0 to 33.0, fused.todayRange(at(h, 5), rome))
      val today = DailyAggregate.of(fused.hours, rome, null, null, day).first()
      assertEquals(day, today.date)
      assertEquals(18.0 to 33.0, today.minC to today.maxC)
      assertEquals(WeatherKind.RAIN, today.kind)
    }
    // Chi va avanti da adesso comincia dall'ora in corso.
    assertEquals(at(21), fuse(at(21, 5), openMeteo()).hours.overlapping(at(21, 5)).first().timestampMillis)
  }

  @Test
  fun `le ore passate non cambiano i pesi dichiarati dei servizi`() = runTest {
    val weights = fuse(at(21, 5), openMeteo(), metNorway(21..48)).providerWeights
    assertEquals(fuse(at(21, 5), openMeteo(hours = 21..48), metNorway(21..48)).providerWeights.getValue(ProviderRegistry.MET_NORWAY),
      weights.getValue(ProviderRegistry.MET_NORWAY), 1e-9)
  }

  private fun refresher(store: WeatherSnapshotStore, now: () -> Long, round: () -> Array<ForecastBundle>) =
    WeatherSnapshotRefresher(object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean): WeatherRound {
        val bundles = round().map { it.copy(latitude = latitude, longitude = longitude) }
        return WeatherRound(bundles.map(::fetch), fuse(now(), *bundles.toTypedArray()))
      }
    }, store, now)

  @Test
  fun `senza Open-Meteo la mattina e il fuso vengono dal giro di prima, nello stesso posto`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var now = at(20)
    var round = arrayOf(openMeteo())
    val refresher = refresher(store, { now }) { round }
    refresher.refresh("gps", latitude, longitude)
    now = at(21, 5)
    round = arrayOf(metNorway(21..60))
    val here = refresher.refresh("gps", latitude, longitude)
    assertEquals(rome.id, here.zoneId)
    assertEquals(18.0 to 33.0, here.fused.todayRange(now, rome))
    assertEquals("un'ora per istante", here.fused.hours.size, here.fused.hours.distinctBy { it.timestampMillis }.size)
    // Di un altro posto non si prende niente: meglio nessuna massima che quella di un'altra citta'.
    val away = refresher.refresh("gps", latitude + 1.0, longitude)
    assertNull(away.zoneId)
    assertEquals(null to null, away.fused.todayRange(now, rome))
  }

  // -------------------------------------------------------------- le istantanee di prima

  @Test
  fun `un'istantanea scritta con la convenzione vecchia si legge spostata, una nuova no`() {
    fun fused(h: Int, mm: Double, kind: WeatherKind) = FusedHour(at(h), mapOf(
      FusionVariables.TEMPERATURE to FusedValue(10.0 + h, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(mm, emptyList()),
      FusionVariables.PRECIP_PROBABILITY to FusedValue(if (mm > 0) 90.0 else 5.0, emptyList())), kind)
    // Nel file vecchio la pioggia caduta fra le 14 e le 15 stava nella riga delle 15.
    val hours = listOf(fused(13, 0.0, WeatherKind.CLEAR), fused(14, 0.0, WeatherKind.CLEAR), fused(15, 4.0, WeatherKind.RAIN), fused(16, 0.0, WeatherKind.CLOUDY))
    val archive = DayArchive(latitude, longitude, listOf(ArchivedHour(at(11), 20.0, 0.0), ArchivedHour(at(12), 21.0, 1.5)))
    val snapshot = WeatherSnapshot("gps", latitude, longitude, at(13), emptyList(), FusedForecast(hours, emptyMap()), openMeteo(), dayArchive = archive)
    val text = WeatherSnapshotCodec.encode(snapshot)
    assertEquals(snapshot.fused, WeatherSnapshotCodec.decode(text)!!.fused)

    val old = WeatherSnapshotCodec.decode(JsonObject(Json.parseToJsonElement(text).let { it as JsonObject }.filterKeys { it != "rainHour" }).toString())!!
    assertEquals(listOf(0.0, 4.0, 0.0, null), old.fused.hours.map { it.values[FusionVariables.PRECIPITATION]?.value })
    assertEquals(listOf(5.0, 90.0, 5.0, null), old.fused.hours.map { it.values[FusionVariables.PRECIP_PROBABILITY]?.value })
    assertEquals(listOf(WeatherKind.CLEAR, WeatherKind.RAIN, WeatherKind.CLOUDY, WeatherKind.CLOUDY), old.fused.hours.map { it.kind })
    assertEquals(listOf(23.0, 24.0, 25.0, 26.0), old.fused.hours.map { it.values.getValue(FusionVariables.TEMPERATURE).value })
    assertEquals(listOf(1.5, null), old.dayArchive!!.hours.map { it.precipitationMm })
    // Riscritta, e' nuova: non si sposta due volte. Il pacchetto grezzo non si tocca mai.
    assertEquals(old.fused, WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(old))!!.fused)
    assertEquals(snapshot.context, old.context)
  }

  // ------------------------------------------------------------------- verifica dei fornitori

  @Test
  fun `chi ha previsto l'ora giusta non e' giudicato in ritardo di un'ora`() = runTest {
    val store = InMemoryVerificationStore()
    var now = at(12)
    val verifier = ForecastVerifier(store, minTruthOpinions = 2, clock = { now })
    val round = listOf(openMeteo(), openMeteo(ProviderRegistry.OPEN_METEO_ICON), metNorway(12..60)).map(::fetch)
    verifier.registerPending(round)
    now = at(15)
    // MET Norway non da' ore passate: la verita' la fanno le altre due.
    verifier.settle(round.dropLast(1) + fetch(metNorway(15..60)))
    val rain = store.verifications.filter { it.variable == FusionVariables.PRECIPITATION }
    assertEquals(setOf(ProviderRegistry.OPEN_METEO, ProviderRegistry.OPEN_METEO_ICON, ProviderRegistry.MET_NORWAY), rain.map { it.providerId }.toSet())
    rain.forEach { assertEquals(it.providerId, 0.0, it.absoluteError, 1e-9) }
    assertTrue(rain.all { it.semanticsVersion == VerificationSemantics.RAIN_INTERVAL })
    assertTrue(store.verifications.filter { it.variable == FusionVariables.TEMPERATURE }.all { it.semanticsVersion == VerificationSemantics.LEGACY })
  }

  @Test
  fun `una previsione di pioggia registrata prima si toglie senza giudizio`() = runTest {
    val store = InMemoryVerificationStore()
    fun old(variable: String) = PendingPrediction(ProviderRegistry.OPEN_METEO, variable, at(14), 1.0, at(13), latitude, longitude)
    store.addPending(listOf(old(FusionVariables.PRECIPITATION), old(FusionVariables.TEMPERATURE)))
    ForecastVerifier(store, minTruthOpinions = 1, clock = { at(15) }).settle(listOf(fetch(openMeteo())))
    assertTrue(store.pending.isEmpty())
    assertEquals(listOf(FusionVariables.TEMPERATURE), store.verifications.map { it.variable })
  }

  // ------------------------------------------------------------------- il barometro (v3)

  @Test
  fun `il contesto del barometro e' quello delle righe grezze, con sei o con ventiquattro ore di passato`() = runTest {
    // Risposta vera di Open-Meteo (Galway, 21/12/2026) con past_hours=24, accorciata alle prime 48 righe.
    val text = javaClass.getResource("/openmeteo-past24.json")!!.readText()
    suspend fun parsed(body: String) = OpenMeteoClient(ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }, ProviderHttp(
      object : EngineHttp() { override suspend fun readText(url: String, headers: Map<String, String>) = body },
      UrlCache(Files.createTempDirectory("cache").toFile()))).fetch(53.27, -9.05, null)
    val root = Json.parseToJsonElement(text) as JsonObject
    // La richiesta di prima, past_hours=6: le stesse righe senza le prime diciotto.
    val six = JsonObject(root + ("hourly" to JsonObject((root.getValue("hourly") as JsonObject).mapValues { JsonArray((it.value as JsonArray).drop(18)) })))
    val downloaded = SLOT + 47 * 60_000L
    val before = parsed(six.toString()).contextAsOf(downloaded)!!
    val after = parsed(text).contextAsOf(downloaded)!!
    assertEquals(before, after)
    // I numeri del file, riga per riga: S e' l'ultima ora chiusa, e la sua pioggia e' quella caduta nell'ora prima.
    assertEquals(SLOT, after.slotEndMillis)
    assertEquals(6.5, after.temperatureC!!, 0.0)
    assertEquals(1004.3, after.pressureMslHpa!!, 0.0)
    assertEquals(listOf(0.0, 0.4, 0.1, 0.0, 2.1, 0.0, 0.7), after.rainSlotsMm)
    // Anche dopo il disco, e anche se le ore fuse raccontano la pioggia dall'ora in poi.
    val snapshot = WeatherSnapshot("gps", 53.27, -9.05, downloaded, emptyList(), FusedForecast(emptyList(), emptyMap()), parsed(text))
    assertEquals(after, WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(snapshot))!!.context!!.contextAsOf(downloaded))
  }

  // ------------------------------------------------------------- fusi a mezz'ora e fornitore scelto

  /** Piove [mm] solo fra le 14 e le 15 locali. Open-Meteo conta le ore del posto, MET Norway quelle UTC. */
  private fun local(zone: ZoneId, mm: Double, pop: Double, kind: WeatherKind): Triple<Long, ForecastBundle, ForecastBundle> {
    val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    fun fallen(from: Long) = mm * (minOf(from + hour, start + 15 * hour) - maxOf(from, start + 14 * hour)).coerceAtLeast(0) / hour
    fun row(t: Long, rain: Double) = HourlyPoint(t, temperatureC = 25.0, precipitationMm = rain, kind = if (rain > 0) kind else WeatherKind.PARTLY_CLOUDY)
    val openMeteo = ForecastBundle(ProviderRegistry.OPEN_METEO, start, latitude, longitude, (-24..72).map { i ->
      val rain = fallen(start + (i - 1) * hour)
      row(start + i * hour, rain).copy(precipitationProbabilityPercent = if (rain > 0) pop else 5.0)
    }, zoneId = zone.id, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING))
    val utc = start - Math.floorMod(start, hour)
    val metNorway = ForecastBundle(ProviderRegistry.MET_NORWAY, start, latitude, longitude, (0..72).map { i -> row(utc + i * hour, fallen(utc + i * hour)) },
      hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING))
    return Triple(start, openMeteo, metNorway)
  }

  @Test
  fun `a Delhi e a Kathmandu la giornata ha ventiquattro ore e la stessa pioggia di Roma`() = runTest {
    for (id in listOf("Europe/Rome", "Asia/Kolkata", "Asia/Kathmandu")) {
      val zone = ZoneId.of(id)
      suspend fun today(mm: Double, pop: Double, kind: WeatherKind) = local(zone, mm, pop, kind).let { (start, openMeteo, metNorway) ->
        DailyAggregate.of(fuse(start, openMeteo, metNorway).hours, zone, null, null, day).first()
      }
      val rain = today(1.5, 45.0, WeatherKind.RAIN)
      assertEquals(id, 24, rain.hours.size)
      assertTrue(id, rain.hours.all { java.time.Instant.ofEpochMilli(it.timestampMillis).atZone(zone).minute == 0 })
      assertEquals(id, 1.5, rain.precipitationMm, 1e-6)
      // Sotto i due millimetri il giorno resta poco nuvoloso, e un temporale solo possibile per un'ora non lo cambia.
      assertEquals(id, WeatherKind.PARTLY_CLOUDY, rain.kind)
      assertEquals(id, WeatherKind.PARTLY_CLOUDY, today(0.3, 30.0, WeatherKind.THUNDERSTORM).kind)
    }
  }

  @Test
  fun `il grafico comincia a bagnarsi alle 14 in ogni fuso`() = runTest {
    for (id in listOf("Europe/Rome", "Asia/Kolkata", "Asia/Kathmandu")) {
      val (start, openMeteo, metNorway) = local(ZoneId.of(id), 4.0, 90.0, WeatherKind.RAIN)
      val now = start + 13 * hour + 10 * 60_000L
      val timeline = NextHoursTimelineModel.build(now, fuse(start, openMeteo, metNorway).hours, now, null)!!
      assertEquals(id, start + 14 * hour, timeline.steps[timeline.firstWetIndex!!].timestampMillis)
      assertEquals(id, listOf(start + 14 * hour, start + 15 * hour), timeline.blocks.map { timeline.endMillis(it.last) }.take(2))
    }
  }

  @Test
  fun `con un solo fornitore scelto l'icona di oggi resta anche quando le ore passate le danno gli altri`() = runTest {
    for (evening in listOf(17, 21, 23)) {
      val now = at(evening, 5)
      fun storm(h: Int) = if (h in 15..16) WeatherKind.THUNDERSTORM else WeatherKind.PARTLY_CLOUDY
      val openMeteo = openMeteo(hours = -3..48).let { b -> b.copy(hourly = b.hourly.mapIndexed { i, p ->
        val h = i - 4
        p.copy(precipitationMm = if (h in 15..16) 8.0 else 0.0, precipitationProbabilityPercent = if (h in 15..16) 90.0 else 5.0, kind = storm(h))
      }) }
      val chosen = metNorway(evening..48).let { b -> b.copy(hourly = b.hourly.map { it.copy(precipitationMm = 0.0, kind = WeatherKind.PARTLY_CLOUDY) }) }
      val fused = ForecastFusion(ProviderScoreboard(InMemoryVerificationStore(), clock = { now }))
        .fuse(listOf(openMeteo, chosen).map(::fetch), latitude, longitude, now, onlyProviderId = ProviderRegistry.MET_NORWAY)
      val today = DailyAggregate.of(fused.hours, rome, null, null, day).first()
      assertEquals("alle $evening", WeatherKind.THUNDERSTORM, today.kind)
      assertEquals("alle $evening", 16.0, today.precipitationMm, 1e-9)
    }
  }

  @Test
  fun `a Open-Meteo si chiedono ventiquattro ore di passato, la mattina di chi guarda la sera`() = runTest {
    val asked = mutableListOf<String>()
    val http = object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>): String { asked += url; error("basta la richiesta") }
    }
    runCatching { OpenMeteoClient(ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }, ProviderHttp(http, UrlCache(Files.createTempDirectory("cache").toFile()))).fetch(53.27, -9.05, null) }
    assertTrue("$asked", asked.any { "past_hours=24" in it })
  }

  // ------------------------------------------------------------- il grafico delle prossime due ore

  @Test
  fun `la fusione breve usa l'ora in corso, non la piu' vicina`() = runTest {
    val hours = fuse(at(13), openMeteo()).hours
    val steps = ShortRangeRainFusion.fuse(at(13, 40), hours, stepMinutes = 5, horizonMinutes = 120)
    assertEquals("13:55 asciutto", 5.0, steps.first { it.timestampMillis == at(13, 55) }.probabilityPercent, 1e-9)
    assertEquals("14:00 pioggia", 90.0, steps.first { it.timestampMillis == at(14) }.probabilityPercent, 1e-9)
    assertEquals("15:00 asciutto", 5.0, steps.first { it.timestampMillis == at(15) }.probabilityPercent, 1e-9)
  }

  @Test
  fun `il grafico ha un tratto per ora e gli orari dell'orologio`() = runTest {
    val hours = fuse(at(13), openMeteo()).hours
    val timeline = NextHoursTimelineModel.build(at(13, 42), hours, at(13), null)!!
    val spans = timeline.blocks.map { timeline.steps[it.first].timestampMillis to timeline.endMillis(it.last) }
    assertEquals(listOf(at(13, 40) to at(14), at(14) to at(15), at(15) to at(15, 40)), spans)
    assertEquals(NextHoursOutlook.RAIN_LATER, timeline.outlook)
    assertEquals(at(14), timeline.steps[timeline.firstWetIndex!!].timestampMillis)
    assertEquals(90.0, timeline.peakPercent!!, 1e-9)
  }

  @Test
  fun `dentro l'ora il barometro sposta il valore, non lo fa a gradini`() = runTest {
    val hours = fuse(at(9), openMeteo()).hours.map { h ->
      h.copy(values = h.values + (FusionVariables.PRECIP_PROBABILITY to FusedValue(55.0, emptyList())))
    }
    val verdict = NowcastVerdict(listOf(WindowVerdict("0-1h", 0.1, 0.1, 0.1, emptyList()), WindowVerdict("1-3h", 0.1, 0.1, 0.1, emptyList())), AlertLevel.QUIETE)
    val raw = ShortRangeRainFusion.fuse(at(9, 10), hours, null, verdict, 24.0, 5, 120)
    assertTrue("la fusione cambia a ogni passo", raw.map { it.probabilityPercent }.distinct().size > 10)
    val correction = RainCorrection(at(9), GeoPoint(43.8, 11.2)).withBarometer(at(9, 10), verdict, 24.0)
    val timeline = NextHoursTimelineModel.build(at(9, 10), hours, at(9), correction)!!
    assertEquals(3, timeline.blocks.size)
    timeline.blocks.forEach { block -> assertEquals(1, block.map { timeline.steps[it].probabilityPercent }.distinct().size) }
    // La stessa ora ha la stessa percentuale nel grafico e nelle ore accanto.
    val refined = correction.applyTo(hours)
    val nine = refined.first { it.timestampMillis == at(9) }.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
    assertEquals(timeline.steps.first().probabilityPercent, nine, 0.0)
    assertNotEquals(55.0, nine, 1.0)
    assertEquals(55.0, refined.first { it.timestampMillis == at(13) }.values.getValue(FusionVariables.PRECIP_PROBABILITY).value, 0.0)
  }

  private companion object {
    /** 2026-12-21T22:00Z. */
    const val SLOT = 1_797_890_400_000L
  }
}
