package dev.pampa.fluidweather.account

import android.Manifest
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.pampa.fluidweather.FluidWeatherApp
import dev.pampa.fluidweather.core.ai.grounding.sharedWeatherFacts
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.DailyForecastTool
import dev.pampa.fluidweather.core.ai.tools.HourlyForecastTool
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.RainFollowStage
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.feature.appwidget.AppWidgetModelBuilder
import dev.pampa.fluidweather.feature.appwidget.AppWidgetRefreshBus
import dev.pampa.fluidweather.feature.appwidget.AppWidgetTier
import dev.pampa.fluidweather.feature.home.DecisionChipSpec
import dev.pampa.fluidweather.feature.home.HomeDecisionChips
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.atTime
import dev.pampa.fluidweather.feature.home.rememberHomeState
import dev.pampa.fluidweather.feature.home.withSnapshot
import dev.pampa.fluidweather.navigation.homeDependencies
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import dev.pampa.fluidweather.pampai.StorageGuardToken
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.WeatherBriefFormatter
import dev.pampa.fluidweather.wear.FakeWatchTransport
import dev.pampa.fluidweather.wear.WatchPhone
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

/**
 * La stessa ora ha la stessa percentuale in tutta l'app, con l'app vera: il grafo di produzione, il ciclo in background che
 * misura col barometro, la Home caricata da `rememberHomeState`. Il barometro qui dice il contrario dei modelli, cosi' chi
 * legge i modelli da soli si vede.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-rIT")
class OneRainAnswerEverywhereTest {
  /** La versione 2 riprende gli effetti sul thread principale, come l'app: con la prima due scritture dello stato si pestavano. */
  @get:Rule val compose = createComposeRule()

  private val app get() = RuntimeEnvironment.getApplication() as FluidWeatherApp
  private val graph get() = app.graph
  private val hour = 3_600_000L
  private val rome = ZoneId.of("Europe/Rome")
  private val point = GeoPoint(43.77, 11.25)
  private val units get() = UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN)

  /** I modelli: 45% adesso, 80% nelle due ore dopo, 62% in quella che segue, poi asciutto. */
  private fun models(now: Long): List<FusedHour> {
    val current = now - Math.floorMod(now, hour)
    return (-48..60).map { h ->
      val (pop, mm) = when (h) { 0 -> 45.0 to 0.1; 1, 2 -> 80.0 to 0.3; 3 -> 62.0 to 0.2; else -> 4.0 to 0.0 }
      FusedHour(current + h * hour, mapOf(
        FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList()), FusionVariables.WIND_SPEED to FusedValue(8.0, emptyList()),
        FusionVariables.HUMIDITY to FusedValue(60.0, emptyList()), FusionVariables.PRESSURE_MSL to FusedValue(1024.0, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList()), FusionVariables.PRECIPITATION to FusedValue(mm, emptyList()),
      ), if (pop > 40) WeatherKind.RAIN else WeatherKind.PARTLY_CLOUDY)
    }
  }

  /** L'app vera legge l'orologio vero: se sta per scattare un'ora o un quarto d'ora nuovo si aspetta che cominci. */
  private fun awayFromTheTurn(turn: Long, needed: Long) =
    (turn - Math.floorMod(System.currentTimeMillis(), turn)).let { if (it < needed) Thread.sleep(it) }

  private fun snapshot(now: Long, rain: RainCorrection? = null, hours: List<FusedHour> = models(now)): WeatherSnapshot {
    val quarter = now - Math.floorMod(now, 900_000L)
    val context = ForecastBundle(ProviderRegistry.OPEN_METEO, now, point.latitude, point.longitude,
      hourly = models(now).map { HourlyPoint(it.timestampMillis, temperatureC = 20.0, pressureMslHpa = 1024.0, precipitationMm = 0.0) },
      minutely = (-12..24).map { MinutePoint(quarter + it * 900_000L, 0.0, 10.0) }, zoneId = rome.id,
      hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING),
      minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING))
    return WeatherSnapshot(WeatherSnapshot.GPS_KEY, point.latitude, point.longitude, now, emptyList(), FusedForecast(hours, emptyMap()), context,
      zoneId = rome.id, rain = rain)
  }

  /** Il radar vede piovere qui: al posto delle tile della rete, la lettura passa dalla stessa strada di produzione. */
  private fun radarSeesRain(delayMillis: Long = 0L) {
    val loader: suspend (Double, Double) -> RadarSample = { _, _ ->
      kotlinx.coroutines.delay(delayMillis)
      val now = System.currentTimeMillis()
      RadarSample.Ok(RadarReading(frameTimeMillis = now - 5 * 60_000L, frameAgeMin = 5, boxKm = 30, atPointDbz = 40, nearest = NearestEcho(0.0, 0, 40), searchedKm = 30.0,
        areaRainingPct = 60, maxDbz = 40, trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, motion = null, eta = null, nowcastAtPoint = emptyList(), coverage = 1.0,
        confidence = 0.9, notes = emptyList(), geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = now, manifestDownloadedAtMillis = now,
        tilesDownloadedAtMillis = now, coverageDownloadedAtMillis = now, complete = true))
    }
    WeatherBriefService::class.java.getDeclaredField("radarLoader").apply { isAccessible = true }.set(graph.weatherBriefService, loader)
  }

  @Before fun setUp() = runBlocking {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
    val locations = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    locations.allProviders.forEach { shadowOf(locations).setProviderEnabled(it, false) }
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    assertTrue(graph.recoverStorageOnStartup())
    graph.onboardingStore.setDone(true)
    graph.notificationLedgerStore.update { NotificationLedger() }
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = false, dailySummary = true, dailyOrdinaryBudget = 0))
    // Un giorno e mezzo di pressione alta che sale piano: il barometro non vede pioggia.
    val now = System.currentTimeMillis()
    graph.pressureRepository.record((0..216).map { i ->
      PressureSample(now - i * 600_000L, 1026.0 - i * 0.02, SampleSource.PERIODIC, altitudeMeters = 50.0,
        latitude = point.latitude, longitude = point.longitude, activity = ActivityKind.STILL, activityConfidence = 100)
    })
  }

  private fun HomeUiState.pops() = fusedHours.associate { it.timestampMillis to it.values.getValue(FusionVariables.PRECIP_PROBABILITY).value }

  /** Lo stato della Home aperta, com'e' adesso. */
  private val seen = AtomicReference<HomeUiState>()

  /** La Home vera: stato caricato da `rememberHomeState` con le dipendenze dell'app. */
  private fun home(ready: (HomeUiState) -> Boolean): HomeUiState {
    val deps = homeDependencies(graph)
    compose.setContent {
      val state = rememberHomeState(deps, Place.gps()).state.value
      SideEffect { seen.set(state) }
    }
    compose.waitUntil(30_000) { seen.get()?.let { !it.loading && it.weatherBrief != null && ready(it) } == true }
    return seen.get()
  }

  /** Con la Home aperta non si ferma il thread principale: aspetta il risultato lasciandola girare, come farebbe l'app. */
  @OptIn(DelicateCoroutinesApi::class, ExperimentalCoroutinesApi::class)
  private fun <T> alongside(block: suspend () -> T): T {
    val result = GlobalScope.async(Dispatchers.IO) { block() }
    compose.waitUntil(30_000) { result.isCompleted }
    return result.getCompleted()
  }

  @Test
  fun `la stessa ora ha la stessa percentuale su Home, grafico, widget, orologio, Aria, notifiche e cartolina`() {
    awayFromTheTurn(hour, 45_000L)
    val started = System.currentTimeMillis()
    runBlocking {
      graph.lastFixStore.record(LastFix(point.latitude, point.longitude, started))
      graph.weatherSnapshotStore.write(snapshot(started))
    }
    // Una finestra personale nella prossima ora: per i modelli prenderebbe l'80%.
    val started0 = started - Math.floorMod(started, hour)
    val window = RoutineWindow(id = "w", name = "Palestra", start = time(started0 + hour), end = time(started0 + 2 * hour), daysOfWeek = java.time.DayOfWeek.entries.toSet())
    runBlocking { graph.routineWindowStore.replaceAll(listOf(window)) }
    val outcome = runBlocking { graph.backgroundCycle.run(CycleTrigger.DAILY_SUMMARY) }
    val loaded = home { it.verdict != null && it.rain != null }
    val widgetBrief = alongside { app.cachedWeatherBriefs.cachedBrief(Place.gps(), point, app.snapshotStore.read(WeatherSnapshot.GPS_KEY)) }
    // Da qui in poi tutti guardano allo stesso istante.
    val now = System.currentTimeMillis()
    val current = now - Math.floorMod(now, hour)
    val state = loaded.atTime(now)
    val pops = state.pops()
    fun shown(h: Int) = pops.getValue(current + h * hour)

    // Il barometro pesa davvero, su tutte le ore del grafico; piu' in la' restano i modelli.
    assertTrue("$pops", shown(1) < 75.0)
    assertTrue("$pops", shown(0) != 45.0)
    assertEquals(4.0, shown(8), 0.0)
    assertEquals(state.pops(), graph.weatherSnapshotStore.let { alongside { it.read(WeatherSnapshot.GPS_KEY) } }!!.hoursAt(now)
      .associate { it.timestampMillis to it.values.getValue(FusionVariables.PRECIP_PROBABILITY).value })

    // Il grafico della Home.
    val chart = state.nextHours!!
    chart.steps.groupBy { it.hourMillis!! }.forEach { (start, steps) -> assertEquals(pops.getValue(start), steps.maxOf { it.probabilityPercent }, 1e-9) }

    // Il ciclo che ha scritto il riepilogo e deciso gli avvisi.
    assertEquals(state.pops(), outcome.snapshot!!.hoursAt(now).associate { it.timestampMillis to it.values.getValue(FusionVariables.PRECIP_PROBABILITY).value })
    val summary = outcome.delivered.single { it.channel == NotificationChannelKind.DAILY_SUMMARY }
    val todayMax = state.fusedHours.overlapping(now).filter { dayOf(it.timestampMillis) == dayOf(now) }.maxOf { pops.getValue(it.timestampMillis) }
    if (todayMax >= RainLevels.POSSIBLE_PERCENT) assertTrue("${summary.text} senza $todayMax", "${todayMax.roundToInt()}%" in summary.text)

    // La memoria della pioggia sa in che citta' e'.
    assertEquals("gps@43.77,11.25", runBlocking { graph.notificationLedgerStore.current() }.rainPlaceKey)

    // Il barometro da solo non zittisce l'inizio dei modelli, ma l'avviso dice il livello che si legge sullo schermo. E la
    // finestra personale, che per l'app non e' da pioggia, tace.
    val onset = outcome.delivered.single { it != summary }
    assertEquals(NotificationChannelKind.PRECIPITATION, onset.channel)
    assertTrue(onset.text, "%02d:00".format(time(current + hour).hour) in onset.text)
    val level = state.fusedHours.hourContaining(current + hour)!!.rainLevel
    assertEquals("$pops", if (level == RainLevel.LIKELY) "Pioggia in arrivo" else "Pioggia possibile", onset.title)

    // Widget, dallo stesso archivio che legge il sistema: percentuale e titolo.
    val stored = alongside { app.snapshotStore.read(WeatherSnapshot.GPS_KEY) }
    val widget = AppWidgetModelBuilder.of(stored, "Firenze", null, now, AppWidgetTier.MEDIUM, rome, widgetBrief)
    assertEquals(state.fusedHours.overlapping(now).take(RAIN_OUTLOOK_HOURS).maxOf { pops.getValue(it.timestampMillis) }.roundToInt(), widget.rainProbabilityPercent)
    assertEquals(WeatherBriefPresentation.headline(state.weatherBrief), widget.headline)

    // Orologio, col messaggio vero.
    val sender = FakeWatchTransport()
    val generation = graph.wipeGuard.generation()
    val phone = WatchPhone(app, graph, sender, captureToken = { StorageGuardToken(null, generation, 0, 0) }, validToken = { true })
    alongside { phone.detect(); phone.update(outcome.gps, force = true) }
    val watch = (WatchWeatherCodec.decode(sender.sent.last().encodeToByteArray()) as WatchWeatherCodec.Ok).value.location!!
    assertEquals(current, watch.hours.first().timestampMillis)
    watch.hours.forEach { assertEquals("orologio, ${it.timestampMillis}", pops.getValue(it.timestampMillis), it.rainPercent!!, 0.51) }

    // Aria, con le sue fonti di produzione.
    val hourly = aria(now) { tool, context -> HourlyForecastTool(tool).run(JsonObject(mapOf("a_ore" to JsonPrimitive(4))), context).text }
    val told = Regex("pioggia (\\d+)%").findAll(hourly).map { it.groupValues[1].toInt() }.toList()
    assertEquals(hourly, (0..4).map { shown(it).roundToInt() }, told.take(5))
    val days = DailyAggregate.of(state.fusedHours, state.placeZone, point.latitude, point.longitude, dayOf(now), 10, null)
    val daily = aria(now) { tool, context -> DailyForecastTool(tool).run(JsonObject(emptyMap()), context).text }
    assertTrue(daily, daily.lines().any { "(oggi)" in it && "pioggia fino a ${days.first().precipitationProbabilityMaxPercent!!.roundToInt()}%" in it })
    assertEquals(days.first().precipitationProbabilityMaxPercent!!, watch.days.first().rainPercent!!, 0.51)

    // Cartolina.
    assertEquals(shown(0).roundToInt(), SharedWeatherPayload.fromHomeState(state, Place.gps(), "Firenze", null, now).precipPct)

    // Finestre personali e chip.
    val routine = RoutineWindowEvaluator().evaluate(listOf(window), Place.gps(), point, outcome.snapshot!!, now, rome).single()
    assertEquals(shown(1), routine.maxProbabilityPercent!!, 0.0)
    val chips = HomeDecisionChips.evaluate(state, now, rome)
    chips.filterIsInstance<DecisionChipSpec.UmbrellaFrom>().forEach { assertEquals("$chips", current + hour, it.atMillis) }
  }

  @Test
  fun `anche se misura solo la Home, i suoi numeri sono quelli di tutti`() {
    val started = System.currentTimeMillis()
    runBlocking { graph.weatherSnapshotStore.write(snapshot(started)) }
    val state = home { it.verdict != null && it.rain != null }.let { it.atTime(System.currentTimeMillis()) }
    val stored = alongside { app.snapshotStore.read(WeatherSnapshot.GPS_KEY) }!!.hoursAt(System.currentTimeMillis())
    assertEquals(state.fusedHours, stored)
    assertTrue(stored != models(started))
  }

  @Test
  fun `una lettura uguale si allunga anche nella Home aperta, e i widget non si ridisegnano`() {
    runBlocking { graph.weatherSnapshotStore.write(snapshot(System.currentTimeMillis())) }
    home { it.verdict != null && it.rain != null }
    fun redraws() = AppWidgetRefreshBus.revision.value
    fun correct(probability: Double) = alongside {
      graph.weatherSnapshotStore.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(System.currentTimeMillis(), NowcastVerdict(
        listOf("0-1h", "1-3h", "3-6h").map { w -> WindowVerdict(w, probability, probability, probability, emptyList()) }, AlertLevel.QUIETE), 24.0) }
    }!!.rain!!
    fun pause() { val until = System.currentTimeMillis() + 1_500L; compose.waitUntil(10_000) { System.currentTimeMillis() > until } }
    // Una lettura diversa ridisegna: il collegamento coi widget c'e'.
    val still = redraws()
    correct(0.95)
    compose.waitUntil(30_000) { redraws() > still }
    pause()
    val drawn = redraws()
    val again = correct(0.95)
    compose.waitUntil(30_000) { seen.get().rain?.confirmedBy?.atMillis == again.confirmedBy!!.atMillis }
    pause()
    assertEquals(drawn, redraws())
  }

  @Test
  fun `il radar letto dal ciclo entra nelle ore di tutti`() {
    radarSeesRain()
    val started = System.currentTimeMillis()
    runBlocking {
      graph.lastFixStore.record(LastFix(point.latitude, point.longitude, started))
      graph.weatherSnapshotStore.write(snapshot(started))
      graph.backgroundCycle.run(CycleTrigger.MANUAL)
      val stored = app.snapshotStore.read(WeatherSnapshot.GPS_KEY)!!
      val brief = app.cachedWeatherBriefs.cachedBrief(Place.gps(), point, stored)
      val now = System.currentTimeMillis()
      assertEquals(40, stored.rain!!.radar!!.atPointDbz)
      // Per i modelli e il barometro adesso e' al piu' possibile: a dire «probabile» e' il radar.
      assertEquals(RainLevel.LIKELY, stored.hoursAt(now).hourContaining(now)!!.rainLevel)
      val widget = AppWidgetModelBuilder.of(stored, "Firenze", null, now, AppWidgetTier.MEDIUM, rome, brief)
      assertEquals(BriefRainHeadline.RADAR_WET, widget.headline)
      assertTrue("${widget.rainProbabilityPercent}", widget.rainProbabilityPercent!! >= 60)
    }
  }

  @Test
  fun `il radar letto dalla Home aperta entra nelle ore di tutti`() {
    radarSeesRain()
    val started = System.currentTimeMillis()
    runBlocking { graph.weatherSnapshotStore.write(snapshot(started)) }
    // Il brief arriva due volte, subito e poi col radar: si aspetta il secondo. Il radar e il barometro correggono le ore uno per
    // volta, in un ordine qualunque: anche quelli si aspettano tutti e due.
    val loaded = home { state -> state.verdict != null && state.rain?.radar != null && state.rain?.verdict != null && state.weatherBrief!!.precipitation.evidence.any { it.type == WeatherEvidenceType.RADAR_ESTIMATE } }
    val now = System.currentTimeMillis()
    val stored = alongside { app.snapshotStore.read(WeatherSnapshot.GPS_KEY) }!!
    assertEquals(40, stored.rain!!.radar!!.atPointDbz)
    assertEquals(RainLevel.LIKELY, stored.hoursAt(now).hourContaining(now)!!.rainLevel)
    assertEquals(loaded.atTime(now).fusedHours, stored.hoursAt(now))
    assertEquals(DecisionChipSpec.RainNow(seen = true), HomeDecisionChips.evaluate(loaded.atTime(now), now, rome).first())
  }

  /** Con la Home aperta ogni rilettura mostra prima un brief e poi quello col radar, che risponde dopo un secondo. */
  @Test
  fun `rileggendo il titolo non va avanti e indietro`() {
    radarSeesRain(delayMillis = 1_000L)
    runBlocking { graph.weatherSnapshotStore.write(snapshot(System.currentTimeMillis())) }
    val titles = java.util.Collections.synchronizedList(mutableListOf<BriefRainHeadline>())
    val deps = homeDependencies(graph)
    val fetched = AtomicReference<Long>()
    compose.setContent {
      val state = rememberHomeState(deps, Place.gps()).state.value
      SideEffect { fetched.set(state.dataAtMillis); if (state.weatherBrief != null) titles += WeatherBriefPresentation.headline(state.atTime(System.currentTimeMillis()).weatherBrief) }
    }
    compose.waitUntil(30_000) { BriefRainHeadline.RADAR_WET in titles }
    titles.clear()
    // Un giro nuovo fa ricominciare la lettura da capo.
    val again = System.currentTimeMillis()
    alongside { graph.weatherSnapshotStore.write(snapshot(again)) }
    compose.waitUntil(30_000) { fetched.get() == again && System.currentTimeMillis() > again + 4_000L }
    assertEquals(setOf(BriefRainHeadline.RADAR_WET), titles.toSet())
  }

  /** I modelli sono certi, il quarto d'ora di Open-Meteo dice zero: il titolo di Aria e' quello delle ore, come in Home. */
  @Test
  fun `il titolo di Aria segue le ore`() {
    awayFromTheTurn(hour, 20_000L)
    val now = System.currentTimeMillis()
    val sure = models(now).map { hour ->
      if (now !in hour.timestampMillis until hour.timestampMillis + this.hour) hour
      else hour.copy(values = hour.values + (FusionVariables.PRECIP_PROBABILITY to FusedValue(95.0, emptyList())) + (FusionVariables.PRECIPITATION to FusedValue(2.0, emptyList())))
    }
    runBlocking { graph.weatherSnapshotStore.write(snapshot(now, hours = sure)) }
    compose.setContent { }
    // Aria legge l'orologio dopo aver chiesto il brief: qui il suo istante e' fisso, e si mette poco piu' avanti.
    val told = aria(System.currentTimeMillis() + 10_000L) { resolver, context -> sharedWeatherFacts(resolver.resolve(null, null)!!, resolver, context) }
    assertTrue(told, app.getString(R.string.home_rain_model_wet) in told)
    assertTrue(told, app.getString(R.string.home_rain_model_dry) !in told)
  }

  /** Il fornitore dice «nuvoloso», e per l'app piove: la condizione si aggiusta una volta, e la leggono tutti. */
  @Test
  fun `la condizione di adesso e' una per cartolina, riepilogo, Aria, widget e orologio`() {
    compose.setContent { }
    for (radar in listOf(true, false)) for (provider in listOf(WeatherKind.CLOUDY, null)) {
      // «Adesso» e' poco piu' avanti: a cavallo del quarto d'ora il dato sembrerebbe scaricato prima dell'ora che porta.
      awayFromTheTurn(900_000L, 10_000L)
      val now = System.currentTimeMillis() + 5_000L
      val wet = models(now).map { hour ->
        val rainy = !radar && now in hour.timestampMillis until hour.timestampMillis + this.hour
        hour.copy(kind = if (rainy) WeatherKind.RAIN else WeatherKind.CLOUDY, values = hour.values +
          (FusionVariables.PRECIP_PROBABILITY to FusedValue(if (rainy) 95.0 else 5.0, emptyList())) + (FusionVariables.PRECIPITATION to FusedValue(if (rainy) 2.0 else 0.0, emptyList())))
      }
      if (radar) radarSeesRain()
      val quarter = now - Math.floorMod(now, 900_000L)
      val stored = snapshot(now, hours = wet).let { it.copy(context = it.context!!.copy(current = provider?.let { kind -> ProviderCurrent(quarter, 20.0, kind, null, null, now - 5_000L, false) })) }
      val sample = alongside {
        graph.lastFixStore.record(LastFix(point.latitude, point.longitude, now))
        graph.weatherSnapshotStore.write(stored)
        if (radar) (graph.weatherBriefService.radarSample(point.latitude, point.longitude) as RadarSample.Ok).reading.also { reading ->
          graph.weatherSnapshotStore.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withRadar(now, reading) }
        }.let(RadarSample::Ok) else RadarSample.Unavailable("spento")
      }
      val seen = alongside { app.snapshotStore.read(WeatherSnapshot.GPS_KEY) }!!
      val brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, seen, sample, now)
      val home = HomeUiState(weatherBrief = brief).withSnapshot(seen, now).atTime(now)
      val where = "radar $radar, fornitore $provider, ${WeatherBriefPresentation.headline(home.weatherBrief)}"
      assertTrue(where, WeatherBriefPresentation.headline(home.weatherBrief).isWet)
      val watch = dev.pampa.fluidweather.wear.WatchWeatherComposer.compose(seen, null, dev.pampa.fluidweather.wear.WatchAlerts.Off, UnitPreferences.METRIC, "Firenze", now, rome, "it-IT",
        alongside { graph.storedGps(now) }, brief)
      assertEquals(where, listOf(WeatherKind.RAIN, WeatherKind.RAIN, WeatherKind.RAIN), listOf(
        AppWidgetModelBuilder.of(seen, "Firenze", null, now, AppWidgetTier.MEDIUM, rome, brief).kind, watch.location!!.current!!.kind,
        SharedWeatherPayload.fromHomeState(home, Place.gps(), "Firenze", null, now).kind))
      if (provider == null) continue
      val summary = WeatherBriefFormatter.document(app.resources, home.weatherBrief, "Firenze", units, Locale.ITALIAN, now).facts.first { it.id == "current" }.text
      val told = aria(now) { resolver, context -> sharedWeatherFacts(resolver.resolve(null, null)!!, resolver, context) }
      for (text in listOf(summary, told)) assertTrue("$where: $text", "20" in text && "ioggia" in text && "uvoloso" !in text)
    }
  }

  /** Toccato «Segui la pioggia» sull'avviso: si parte da cio' che diceva, e nessuno dice «piove» senza averla vista. */
  @Test
  fun `Segui la pioggia parte dalle parole dell'avviso`() {
    val now = System.currentTimeMillis()
    fun first(word: OnsetWord?, minutes: Int, episode: Int = 5) = app.rainFollowStartSnapshot(NotificationLedger(rainEpisodeEtaMillis = now + episode * 60_000L,
      rainOnset = word?.let { OnsetNotice(it, now + minutes * 60_000L, null) }), now).let { it.stage to it.etaMinutes }
    assertEquals(RainFollowStage.APPROACHING to 40, first(OnsetWord.LIKELY, 40))
    assertEquals(RainFollowStage.EXPECTED to null, first(OnsetWord.LIKELY, 0))
    assertEquals(RainFollowStage.EXPECTED to null, first(OnsetWord.STRONG, -5))
    assertEquals(RainFollowStage.POSSIBLE to null, first(OnsetWord.POSSIBLE, 0))
    assertEquals("un registro di prima", RainFollowStage.APPROACHING to 5, first(null, 0))
    assertEquals(RainFollowStage.EXPECTED to null, first(null, 0, episode = -5))
  }

  @Test
  fun `senza una correzione valgono per tutti i modelli, anche quando quella di prima e' scaduta`() {
    val now = System.currentTimeMillis()
    val old = now - RainCorrection.VERDICT_VALID_MILLIS - 60_000L
    val models = models(now)
    val verdict = NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, 0.1, 0.1, 0.1, emptyList()) }, AlertLevel.QUIETE)
    val snapshot = snapshot(now, RainCorrection(old, point).withBarometer(old, verdict, 24.0))
    // Di un'ora finita mentre valeva resta il numero di allora: qui contano quelle da adesso in poi.
    assertEquals(models.overlapping(now), snapshot.hoursAt(now).overlapping(now))
    val brief = runBlocking { graph.weatherBriefService.cachedBrief(Place.gps(), point, snapshot) }
    val state = HomeUiState(weatherBrief = brief).withSnapshot(snapshot, now).atTime(now)
    assertEquals(models.overlapping(now), state.fusedHours.overlapping(now))
    state.nextHours!!.steps.forEach { step ->
      val own = models.single { it.timestampMillis == step.hourMillis }.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
      assertTrue(abs(own - step.probabilityPercent) < 1e-9)
    }
  }

  private fun dayOf(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(rome).toLocalDate()
  private fun time(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(rome).toLocalTime()

  private fun aria(now: Long, ask: suspend (dev.pampa.fluidweather.core.ai.data.PlaceResolver, ToolContext) -> String) = alongside {
    val assistant = graph.aiAssistant
    ask(assistant.resolver, ToolContext({ assistant.dataSources }, { units }, { app.resources }, Locale.ITALIAN, rome, now, null, false, ActionSink.Disabled))
  }

  companion object {
    private var before: ProxySelector? = null

    /** Il grafo vero sa andare in rete: qui non deve, e ogni richiesta trova una porta chiusa. */
    @JvmStatic @BeforeClass fun offline() {
      before = ProxySelector.getDefault()
      ProxySelector.setDefault(object : ProxySelector() {
        override fun select(uri: URI?) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 9)))
        override fun connectFailed(uri: URI?, address: SocketAddress?, failure: java.io.IOException?) = Unit
      })
    }

    @JvmStatic @AfterClass fun online() = ProxySelector.setDefault(before)
  }
}
