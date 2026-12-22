package dev.pampa.fluidweather.feature.home

import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.forRendering
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeBriefControllerTest {
  private val noon = 1_794_052_800_000L
  private val place = Place(1, "A", null, 44.0, 11.0)
  private val point = GeoPoint(44.0, 11.0)
  private val evaluator = LocalPrecipitationEvaluator()
  private fun snapshot(mm: Double = 1.0) = WeatherSnapshot("place-1", 44.0, 11.0, noon,
    emptyList(), FusedForecast(emptyList(), emptyMap()),
    ForecastBundle("open-meteo", noon, 44.0, 11.0, emptyList(),
      current = ProviderCurrent(noon, 10.0, WeatherKind.CLOUDY, mm, 900_000L, noon, true)))
  private fun model(p: Place, g: GeoPoint?, s: WeatherSnapshot?, now: Long = noon) =
    evaluator.evaluate(p, g, s, null, now)

  /** Col quarto d'ora asciutto: se piovesse la condizione seguirebbe il titolo della pioggia. */
  private fun headerState() = HomeUiState(
    latitude = point.latitude, longitude = point.longitude,
    temperatureC = 7.0, kind = WeatherKind.CLEAR,
    weatherBrief = model(place, point, snapshot(0.0)),
  )

  @Test fun `a wet GPS brief cannot leak into the sky or Aria after moving`() {
    val gps = Place.gps()
    val wet = model(gps, point, snapshot().copy(placeKey = WeatherSnapshot.GPS_KEY))
    val before = headerState().copy(weatherBrief = wet)
    val local = before.forPlace(gps.id, noon)
    assertEquals(WeatherKind.RAIN, local.skyState(local.headerWeather(noon), null).forRendering().kind)
    assertSame(wet, local.ariaContext(gps.id, "GPS", local.headerWeather(noon), null).brief)
    val moved = before.copy(latitude = 45.0).forPlace(gps.id, noon)
    val header = moved.headerWeather(noon)
    assertEquals(WeatherKind.CLEAR, moved.skyState(header, null).forRendering().kind)
    assertNull(moved.ariaContext(gps.id, "GPS", header, null).brief)
    assertNull(before.forPlace(place.id, noon).weatherBrief)
  }

  /** H2, H7 · Guardando Tokyo dal telefono italiano: il sole e l'ora passati ad Aria sono di Tokyo. */
  @Test fun `Aria gets the clock of the place`() {
    val state = HomeUiState(snapshotZoneId = "Asia/Tokyo")
    assertEquals(ZoneId.of("Asia/Tokyo"), state.ariaContext(9, "Tokyo", state.headerWeather(noon), null).zone)
  }

  @Test fun `the sun follows the day of the place`() {
    val zone = ZoneId.of("Asia/Tokyo")
    val tokyo = Place(9, "Tokyo", null, 35.68, 139.69, zone.id)
    // Le 20 UTC del 15 giugno a Tokyo sono gia' le 5 di mattina del 16.
    val evening = Instant.parse("2026-06-15T20:00:00Z").toEpochMilli()
    val sun = SunTimes.forDay(LocalDate.parse("2026-06-16"), zone, tokyo.latitude, tokyo.longitude)
    assertEquals(sun, HomeUiState().withSunOf(tokyo, null, tokyo.latitude, tokyo.longitude, evening).sunTimesToday)
    // Un posto salvato prima dei fusi lo prende dalla sua previsione.
    val old = tokyo.copy(zoneId = null)
    assertEquals(sun, HomeUiState().withSunOf(old, snapshot().copy(zoneId = zone.id), old.latitude, old.longitude, evening).sunTimesToday)
  }

  @Test fun `fallback uses the hour closest to display time without changing sensor inputs`() {
    fun hour(at: Long, degrees: Double, kind: WeatherKind) = FusedHour(
      at, mapOf(FusionVariables.TEMPERATURE to FusedValue(degrees, emptyList())), kind,
    )
    val state = headerState().copy(fusedHours = listOf(
      hour(noon, 7.0, WeatherKind.CLEAR), hour(noon + 3_600_000, 14.0, WeatherKind.RAIN),
    ))
    // La temperatura e' dell'istante piu' vicino; la pioggia delle 13 comincia alle 13, alle 12:30 non piove ancora.
    assertEquals(HomeHeaderWeather(14.0, WeatherKind.CLEAR), state.forPlace(place.id, noon + 1_800_001).headerWeather(noon + 1_800_001))
    assertEquals(7.0, state.temperatureC!!, 0.0)
  }

  /** A ogni rilettura il brief esce due volte, subito e col radar: se la lettura di prima vale ancora dicono la stessa cosa. */
  @Test fun `rereading keeps the last valid radar on screen`() = runTest {
    val clock = { noon + testScheduler.currentTime }
    fun seen(frameAt: Long) = RadarSample.Ok(RadarReading(frameTimeMillis = frameAt, frameAgeMin = 5, boxKm = 30, atPointDbz = 40, nearest = NearestEcho(0.0, 0, 40),
      searchedKm = 30.0, areaRainingPct = 60, maxDbz = 40, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = null, eta = null, nowcastAtPoint = emptyList(),
      coverage = 1.0, confidence = 0.9, notes = emptyList(), geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = noon, manifestDownloadedAtMillis = noon,
      tilesDownloadedAtMillis = noon, coverageDownloadedAtMillis = noon, complete = true))
    fun titles(cached: RadarSample?): List<BriefRainHeadline> {
      val values = mutableListOf<WeatherBrief?>()
      val controller = HomeBriefController({ p, g, s -> delay(800); evaluator.evaluate(p, g, s, seen(clock() - 300_000L), clock()) }, clock,
        StandardTestDispatcher(testScheduler), cachedRadar = { cached })
      val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, snapshot(0.0)), { snapshot(0.0) }, values::add) }
      runCurrent(); advanceTimeBy(130_000L); runCurrent(); job.cancel()
      return values.map { WeatherBriefPresentation.headline(it) }
    }
    assertEquals(1, titles(seen(noon - 300_000L)).distinct().size)
    // Un fotogramma troppo vecchio non si usa: subito si dice cio' che dicono i modelli.
    assertEquals(2, titles(seen(noon - 30 * 60_000L)).distinct().size)
  }

  @Test fun `immediate current expires while the radar request is still in flight`() = runTest {
    val clock = { noon + 1_799_500L + testScheduler.currentTime }
    val values = mutableListOf<WeatherBrief?>()
    val controller = HomeBriefController({ location, coordinates, source ->
      delay(2_500)
      model(location, coordinates, source, clock()).copy(revision = "radar")
    }, clock, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch {
      controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }, values::add)
    }
    runCurrent()
    assertNotNull(values.single()!!.current)
    advanceTimeBy(500)
    runCurrent()
    assertNull(values.last()!!.current)
    assertEquals(values.first()!!.precipitation, values.last()!!.precipitation)
    advanceTimeBy(2_000)
    runCurrent()
    assertEquals("radar", values.last()!!.revision)
    assertNull(values.last()!!.current)
    job.cancel()
  }

  @Test fun `brief consumer wakes at current evidence expiry before the next minute`() = runTest {
    val start = noon + 1_790_000L
    val clock = { start + testScheduler.currentTime }
    val times = mutableListOf<Long>()
    val controller = HomeBriefController({ location, coordinates, source -> model(location, coordinates, source, clock()) },
      clock, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch {
      controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }) { times += clock() }
    }
    runCurrent()
    advanceTimeBy(9_999L)
    runCurrent()
    assertEquals(start, times.last())
    advanceTimeBy(1L)
    runCurrent()
    assertEquals(start + 10_000L, times.last())
    job.cancel()
  }

  @Test fun `both Home headers prefer current conditions over the nearest forecast hour`() {
    val state = headerState()
    assertEquals(HomeHeaderWeather(10.0, WeatherKind.CLOUDY), state.forPlace(place.id, noon).headerWeather(noon))
    assertEquals(7.0, state.temperatureC!!, 0.0)
    assertEquals(WeatherKind.CLEAR, state.kind)
  }

  @Test fun `current conditions can populate the header without any fused value`() {
    val state = headerState().copy(temperatureC = null, kind = null)
    assertEquals(HomeHeaderWeather(10.0, WeatherKind.CLOUDY), state.forPlace(place.id, noon).headerWeather(noon))
    assertEquals(HomeHeaderWeather(null, null), state.copy(weatherBrief = null).forPlace(place.id, noon).headerWeather(noon))
  }

  @Test fun `header falls back field by field when current conditions are partial`() {
    val state = headerState()
    val brief = state.weatherBrief!!
    val current = brief.current!!
    val kindOnly = state.copy(weatherBrief = brief.copy(current = current.copy(temperatureC = null)))
    val temperatureOnly = state.copy(weatherBrief = brief.copy(current = current.copy(kind = null)))
    assertEquals(HomeHeaderWeather(7.0, WeatherKind.CLOUDY), kindOnly.forPlace(place.id, noon).headerWeather(noon))
    assertEquals(HomeHeaderWeather(10.0, WeatherKind.CLEAR), temperatureOnly.forPlace(place.id, noon).headerWeather(noon))
  }

  @Test fun `header rejects expired future and foreign current conditions even after a GPS move`() {
    val state = headerState()
    val forecast = HomeHeaderWeather(7.0, WeatherKind.CLEAR)
    assertEquals(forecast, state.forPlace(place.id, noon + 1_800_000L).headerWeather(noon + 1_800_000L))
    assertEquals(forecast, state.forPlace(place.id, noon - 1).headerWeather(noon - 1))
    assertEquals(forecast, state.forPlace(place.id + 1, noon).headerWeather(noon))
    val gps = state.copy(weatherBrief = model(Place.gps(), point, snapshot(0.0).copy(placeKey = WeatherSnapshot.GPS_KEY)))
    assertEquals(HomeHeaderWeather(10.0, WeatherKind.CLOUDY), gps.forPlace(Place.GPS_ID, noon).headerWeather(noon))
    assertEquals(forecast, gps.copy(latitude = 45.0).forPlace(Place.GPS_ID, noon).headerWeather(noon))
    assertEquals(forecast, gps.copy(latitude = null).forPlace(Place.GPS_ID, noon).headerWeather(noon))
  }

  @Test fun `known local snapshot zone reaches presentation without using another places zone`() = runTest {
    for ((source, expected) in listOf(
      snapshot().copy(zoneId = "America/New_York") to "America/New_York",
      snapshot().copy(zoneId = "America/New_York", placeKey = "place-99") to null,
    )) {
      val values = mutableListOf<WeatherBrief?>()
      val controller = HomeBriefController({ p, g, s -> model(p, g, s) }, { noon }, StandardTestDispatcher(testScheduler))
      val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, source), { source }, values::add) }
      runCurrent()
      assertTrue(values.isNotEmpty())
      assertTrue(values.all { it?.precipitation?.place?.zoneId == expected })
      job.cancelAndJoin()
    }
  }

  @Test fun `cached current works with no fused hours and appears before bounded service`() = runTest {
    val values = mutableListOf<WeatherBrief?>()
    val service = WeatherBriefService(backgroundScope, { _, _ -> delay(10_000); RadarSample.Unavailable("offline") },
      { noon + testScheduler.currentTime }, loadTimeoutMillis = 100)
    val controller = HomeBriefController(service::brief, { noon + testScheduler.currentTime }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }, values::add) }
    runCurrent()
    assertEquals(1, values.size)
    assertEquals(10.0, values.single()!!.current!!.temperatureC!!, 0.0)
    assertEquals(PrecipitationState.WET, values.single()!!.precipitation.state)
    advanceTimeBy(101); runCurrent()
    assertEquals(2, values.size)
    assertTrue(WeatherEvidenceLimit.MODEL_ONLY in values.last()!!.precipitation.limits)
    job.cancel()
  }

  @Test fun `shared radar assessment replaces immediate model without reinterpretation`() = runTest {
    val initial = model(place, point, snapshot())
    val radarEvidence = WeatherEvidence("radar", WeatherEvidenceType.RADAR_ESTIMATE,
      precipitationState = PrecipitationState.DRY)
    val shared = initial.copy(precipitation = initial.precipitation.copy(
      state = PrecipitationState.UNCERTAIN,
      evidence = initial.precipitation.evidence + radarEvidence,
      limits = setOf(WeatherEvidenceLimit.CONFLICTING_SIGNALS),
      radarAvailability = RadarAvailability.AVAILABLE), revision = "shared-radar")
    val values = mutableListOf<WeatherBrief?>()
    val controller = HomeBriefController({ _, _, _ -> delay(50); shared },
      { noon }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }, values::add) }
    runCurrent(); assertEquals(PrecipitationState.WET, values.single()!!.precipitation.state)
    advanceTimeBy(51); runCurrent()
    assertSame(shared, values.last())
    job.cancel()
  }

  @Test fun `city switch cancels slow old request and never emits old context afterwards`() = runTest {
    val values = mutableListOf<WeatherBrief?>()
    val other = place.copy(id = 2, name = "B", latitude = 45.0)
    val inputs = MutableStateFlow(HomeBriefInput(place, point, snapshot()))
    val controller = HomeBriefController({ p, g, s -> delay(if (p.id == 1L) 5_000 else 10); model(p, g, s) },
      { noon }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { inputs.collectLatest { controller.consume(it, { it.snapshot }, values::add) } }
    runCurrent()
    values.clear()
    inputs.value = HomeBriefInput(other, GeoPoint(45.0, 11.0), null)
    runCurrent(); advanceTimeBy(6_000); runCurrent()
    assertTrue(values.isNotEmpty())
    assertTrue(values.all { it!!.precipitation.place == other })
    job.cancel()
  }

  @Test fun `content change at same fetched timestamp cancels old revision`() = runTest {
    val values = mutableListOf<WeatherBrief?>()
    val inputs = MutableStateFlow(HomeBriefInput(place, point, snapshot(1.0)))
    val controller = HomeBriefController({ p, g, s -> delay(100); model(p, g, s) }, { noon }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { inputs.collectLatest { controller.consume(it, { it.snapshot }, values::add) } }
    runCurrent(); val wetRevision = values.last()!!.revision
    inputs.value = inputs.value.copy(snapshot = snapshot(0.0))
    runCurrent(); advanceTimeBy(101); runCurrent()
    assertEquals(PrecipitationState.DRY, values.last()!!.precipitation.state)
    assertNotEquals(wetRevision, values.last()!!.revision)
    job.cancel()
  }

  @Test fun `same timestamp content written during radar work discards its late result`() = runTest {
    var stored = snapshot(1.0)
    val values = mutableListOf<WeatherBrief?>()
    val controller = HomeBriefController({ p, g, s -> delay(100); model(p, g, s) },
      { noon }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, stored), { stored }, values::add) }
    runCurrent(); stored = snapshot(0.0)
    advanceTimeBy(201); runCurrent()
    assertEquals(PrecipitationState.WET, values.first()!!.precipitation.state)
    assertTrue(values.drop(1).all { it!!.precipitation.state == PrecipitationState.DRY })
    job.cancel()
  }

  @Test fun `periodic reread finds same timestamp change despite conflated store event`() = runTest {
    var stored = snapshot(1.0)
    val values = mutableListOf<WeatherBrief?>()
    val controller = HomeBriefController({ p, g, s -> model(p, g, s) }, { noon }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, stored), { stored }, values::add) }
    runCurrent(); stored = snapshot(0.0)
    advanceTimeBy(60_000); runCurrent()
    assertEquals(PrecipitationState.DRY, values.last()!!.precipitation.state)
    job.cancel()
  }

  @Test fun `missing GPS invalid coordinates and wrong key never imply dry`() = runTest {
    assertNull(homePoint(Place.gps().latitude, Place.gps().longitude))
    assertNull(homePoint(Double.POSITIVE_INFINITY, 0.0))
    assertEquals(GeoPoint(0.0, 0.0), homePoint(0.0, 0.0))
    assertFalse(homeSnapshotMatches(place, point, snapshot().copy(placeKey = "gps")))
    assertFalse(homeSnapshotMatches(place, GeoPoint(0.0, 0.0), snapshot()))
    for (input in listOf(HomeBriefInput(Place.gps(), null, snapshot()),
      HomeBriefInput(place, point, snapshot().copy(placeKey = "gps")))) {
      val values = mutableListOf<WeatherBrief?>()
      val controller = HomeBriefController({ p, g, s -> model(p, g, s) }, { noon }, StandardTestDispatcher(testScheduler))
      val job = backgroundScope.launch { controller.consume(input, { input.snapshot }, values::add) }
      runCurrent()
      assertEquals(PrecipitationState.UNAVAILABLE, values.last()!!.precipitation.state)
      job.cancel()
    }
  }

  @Test fun `ETA boundary is reconsumed before next minute and is removed`() = runTest {
    val values = mutableListOf<WeatherBrief?>()
    var calls = 0
    val eta = noon + 10_000
    val controller = HomeBriefController({ p, g, s ->
      calls++
      val b = model(p, g, s, noon + testScheduler.currentTime)
      if (testScheduler.currentTime < 10_000) b.copy(precipitation = b.precipitation.copy(
        horizon = WeatherInterval(noon, noon + 3_600_000), arrivalAtMillis = eta)) else b
    }, { noon + testScheduler.currentTime }, StandardTestDispatcher(testScheduler))
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }, values::add) }
    runCurrent(); assertEquals(eta, values.last()!!.precipitation.arrivalAtMillis)
    advanceTimeBy(10_000); runCurrent()
    assertEquals(2, calls)
    assertNull(values.last()!!.precipitation.arrivalAtMillis)
    job.cancel()
  }

  @Test fun `pause cancels consumption inactive time does no work resume consumes immediately`() = runTest {
    var calls = 0
    val controller = HomeBriefController({ p, g, s -> calls++; delay(100); model(p, g, s) },
      { noon }, StandardTestDispatcher(testScheduler))
    val values = mutableListOf<WeatherBrief?>()
    suspend fun consume() = controller.consume(HomeBriefInput(place, point, snapshot()), { snapshot() }, values::add)
    val job = backgroundScope.launch { consume() }
    runCurrent(); job.cancelAndJoin()
    val count = values.size
    advanceTimeBy(120_000); runCurrent()
    assertEquals(1, calls); assertEquals(count, values.size)
    val resumed = backgroundScope.launch { consume() }
    runCurrent(); assertEquals(2, calls); assertEquals(count + 1, values.size)
    resumed.cancel()
  }

  @Test fun `wipe generation rejects noncancellable late result and deleted snapshot stops reconsume`() = runTest {
    var generation = 0L
    val gate = CompletableDeferred<Unit>()
    val values = mutableListOf<WeatherBrief?>()
    val controller = HomeBriefController({ p, g, s -> withContext(NonCancellable) { gate.await() }; model(p, g, s) },
      { noon }, StandardTestDispatcher(testScheduler), generation = { generation })
    val job = backgroundScope.launch { controller.consume(HomeBriefInput(place, point, snapshot()), { null }, values::add) }
    runCurrent(); generation++; gate.complete(Unit); runCurrent()
    assertNull(values.last()); assertEquals(2, values.size); assertTrue(job.isCompleted)
    val normal = HomeBriefController({ p, g, s -> model(p, g, s) }, { noon }, StandardTestDispatcher(testScheduler))
    val next = backgroundScope.launch { normal.consume(HomeBriefInput(place, point, snapshot()), { null }, values::add) }
    runCurrent(); advanceTimeBy(60_000); runCurrent()
    assertNull(values.last()); assertTrue(next.isCompleted)
  }
}
