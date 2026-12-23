package dev.pampa.fluidweather

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import dev.antigravity.fluidengine.foundation.live.FluidLiveOutcome
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdate
import dev.antigravity.fluidengine.foundation.live.FluidLiveUpdateSink
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.net.EngineHttpResponse
import dev.pampa.fluidweather.account.SharedWeatherPayload
import dev.pampa.fluidweather.core.ai.grounding.sharedWeatherFacts
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.cycle.CycleTrigger
import dev.pampa.fluidweather.core.cycle.NotificationExpiryReceiver
import dev.pampa.fluidweather.core.cycle.RainFollowController
import dev.pampa.fluidweather.core.cycle.RainFollowSnapshot
import dev.pampa.fluidweather.core.cycle.RainFollowStage
import dev.pampa.fluidweather.core.data.LatestActivity
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.WeatherBriefService
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.radar.Eta
import dev.pampa.fluidweather.core.weather.radar.GeographicCoverage
import dev.pampa.fluidweather.core.weather.radar.Motion
import dev.pampa.fluidweather.core.weather.radar.NearestEcho
import dev.pampa.fluidweather.core.weather.radar.RadarObservations
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.pampa.fluidweather.feature.appwidget.AppWidgetModelBuilder
import dev.pampa.fluidweather.feature.appwidget.AppWidgetTier
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.atTime
import dev.pampa.fluidweather.feature.home.withSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.WeatherBriefFormatter
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.wear.WatchAlerts
import dev.pampa.fluidweather.wear.WatchWeatherComposer
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

/**
 * Quattro giornate vere, da mezzanotte a mezzanotte, con l'app vera: le previsioni di quattro modelli che cambiano da una corsa
 * all'altra, la pressione di quel giorno sotto il barometro, i bollettini dell'aeroporto al posto del radar. Un giro ogni quarto
 * d'ora con le impostazioni di serie, e a ogni minuto si confrontano schermo, widget, orologio, cartolina, tendina e Aria.
 *
 * Serve a cio' che le prove costruite non vedono: le contraddizioni che nascono col passare del tempo. I dati sono in
 * `real-rain-days.json`: Open-Meteo (CC BY 4.0) e METAR (Iowa Environmental Mesonet), ottobre e novembre 2026.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-rIT")
class RealRainDaysTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val minute = 60_000L
  private val hour = 60 * minute
  private var now = 0L

  /** Una giornata del file. Le serie orarie cominciano ventisei ore prima di mezzanotte, i quarti d'ora tre. */
  private inner class Day(json: JsonObject) {
    private fun JsonElement?.numbers() = this?.jsonArray?.map { it.jsonPrimitive.doubleOrNull }.orEmpty()
    val name = json.getValue("city").jsonPrimitive.content
    val zone: ZoneId = ZoneId.of(json.getValue("zone").jsonPrimitive.content)
    val point = GeoPoint(json.getValue("latitude").jsonPrimitive.double, json.getValue("longitude").jsonPrimitive.double)
    val elevation = json.getValue("elevation").jsonPrimitive.double
    val midnight = json.getValue("midnight").jsonPrimitive.long * 1_000
    private val start = midnight - 26 * hour
    private val surface = json["surface"].numbers()
    private val quarters = json["quarters"].numbers()
    private val models = json.getValue("models").jsonObject.mapValues { (_, series) -> series.jsonObject.mapValues { it.value.numbers() } }
    private val reports = json.getValue("reports").jsonArray.map { it.jsonArray.let { (at, dbz) -> midnight + at.jsonPrimitive.long * minute to dbz.jsonPrimitive.int } }

    /** La pressione alla stazione, che il barometro misura. */
    fun pressure(at: Long): Double {
      val x = (at - start).toDouble() / hour
      return surface[x.toInt()]!! + (x - x.toInt()) * (surface[x.toInt() + 1]!! - surface[x.toInt()]!!)
    }

    /** Il bollettino piu' vicino, in dBZ: 0 se asciutto. */
    fun dbz(at: Long): Int = reports.minBy { abs(it.first - at) }.second

    /** Un fotogramma ogni dieci minuti, che arriva dopo sei; uno su tre sa dire quando comincia o finisce. */
    fun radar(at: Long): RadarReading {
      val frame = Math.floorDiv(at - 6 * minute, 10 * minute) * 10 * minute
      val here = dbz(frame)
      val soon = (1..8).firstOrNull { dbz(frame + it * 5 * minute) > 0 }
      val ends = (1..8).firstOrNull { dbz(frame + it * 5 * minute) == 0 }
      val eta = if (Math.floorMod(frame / (10 * minute), 3L) != 0L) null else if (here > 0) ends?.let { Eta(null, null, it * 5, 60) } else soon?.let { Eta(it * 5, 24, null, 60) }
      val near = if (here > 0) 0.0 else soon?.let { it * 2.5 }
      return RadarReading(
        frameTimeMillis = frame, frameAgeMin = ((at - frame) / minute).toInt(), boxKm = 30, atPointDbz = here, nearest = near?.let { NearestEcho(it, 270, maxOf(here, 24)) },
        searchedKm = 30.0, areaRainingPct = if (here > 0) 60 else if (soon != null) 15 else 0, maxDbz = if (here > 0) here else if (soon != null) 24 else 0,
        trend = RadarTrend.STEADY, trendDbzPer10Min = 0.0, eta = eta, nowcastAtPoint = emptyList(), coverage = 1.0, confidence = 0.9, notes = emptyList(),
        motion = eta?.let { Motion(30.0, 270.0, 90.0, 4, 20.0, agreement = true, atSearchEdge = false, dxPxPer10Min = 1.0, dyPxPer10Min = 0.0) },
        geographicCoverage = GeographicCoverage.SUPPORTED, sampledAtMillis = at, manifestDownloadedAtMillis = at, tilesDownloadedAtMillis = at,
        coverageDownloadedAtMillis = at, complete = true,
      )
    }

    /** Quanta ne ha vista cadere il radar in quell'ora, minuto per minuto. */
    fun fallen(hourAt: Long) = (0 until 60).sumOf { m -> dbz(hourAt + m * minute).let { if (it >= 10) RadarObservations.millimetresPerHour(it) / 60 else 0.0 } }

    /**
     * Cio' che Open-Meteo risponde adesso: le corse escono ogni sei ore con cinque di ritardo, e un'ora lontana da quella corsa ha
     * i numeri che dava il giorno prima.
     */
    fun forecast(model: String): String? {
      val series = models[model] ?: return null
      fun at(name: String, k: Int) = series[name]?.getOrNull(k)
      val run = Math.floorDiv(now - 5 * hour, 6 * hour) * 6 * hour
      fun old(k: Int) = ((start + k * hour - run - 6 * hour).toDouble() / (12 * hour)).coerceIn(0.0, 1.0)
      fun wet(k: Int) = models.values.mapNotNull { it["mm1"]?.getOrNull(k) }.let { mm -> if (mm.isEmpty()) 0.0 else 100.0 * mm.count { it >= 0.1 } / mm.size }
      val current = ((now - start) / hour).toInt()
      val hours = current - 24..current + 37
      fun row(value: (Int) -> Any?) = hours.joinToString(",", "[", "]") { "${value(it)}" }
      val quarter = Math.floorDiv(now, 15 * minute) * 15 * minute
      val j = ((quarter - midnight) / (15 * minute)).toInt() + 12
      val code = at("code", current)?.toInt() ?: 3
      val falling = (quarters.getOrNull(j) ?: 0.0) > 0.0
      return """{"timezone":"$zone","utc_offset_seconds":${zone.rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds},"elevation":$elevation,
        "current":{"time":${quarter / 1_000},"interval":900,"temperature_2m":${at("t", current)},"precipitation":${quarters.getOrNull(j)},
          "weather_code":${if (falling && code < 51) 61 else if (!falling && code >= 51) 3 else code}},
        "minutely_15":{"time":${(j - 12..j + 12).map { (midnight + (it - 12) * 15 * minute) / 1_000 }},"precipitation":${(j - 12..j + 12).map { quarters.getOrNull(it) }}},
        "hourly":{"time":${row { (start + it * hour) / 1_000 }},"temperature_2m":${row { at("t", it) }},"pressure_msl":${row { at("p", it) }},
          "precipitation":${row { k -> at("mm", k)?.let { mm -> (1 - old(k)) * mm + old(k) * (at("mm1", k) ?: mm) } }},
          "precipitation_probability":${row { k -> at("pop", k)?.let { (1 - old(k)) * it + old(k) * (wet(k - 1) + 2 * wet(k) + wet(k + 1)) / 4 } }},
          "weather_code":${row { k -> (if (old(k) > 0.5) at("code1", k) else null) ?: at("code", k) }}}}"""
    }
  }

  private lateinit var day: Day
  private val service = object : EngineHttp() {
    override suspend fun get(url: String, headers: Map<String, String>, ifNoneMatch: String?, ifModifiedSince: String?): EngineHttpResponse {
      val body = if ("api.open-meteo.com/v1/forecast" in url) day.forecast(Regex("models=([^&]+)").find(url)?.groupValues?.get(1) ?: "best_match") else null
      val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(now).atOffset(ZoneOffset.UTC))
      return EngineHttpResponse(200, mapOf("Date" to listOf(date)), body ?: "{}", null, null, false)
    }
    override suspend fun readText(url: String, headers: Map<String, String>): String = throw IOException("senza rete")
    override suspend fun download(url: String, target: File, expectedBytes: Long, headers: Map<String, String>, onProgress: (Float, Long, Long) -> Unit): File =
      throw IOException("senza rete")
  }

  private val graph: AppGraph
  private val followed = mutableListOf<String>()

  init {
    WorkManagerTestInitHelper.initializeTestWorkManager(app)
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)
    val locations = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    locations.allProviders.forEach { shadowOf(locations).setProviderEnabled(it, false) }
    shadowOf(app.getSystemService(Context.SENSOR_SERVICE) as SensorManager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_PRESSURE))
    Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 7)
    graph = AppGraph(app, null, service) { now }
    // Al posto delle tile della rete; il resto della strada e' quello di produzione.
    val loader: suspend (Double, Double) -> RadarSample = { _, _ -> RadarSample.Ok(day.radar(now)) }
    WeatherBriefService::class.java.getDeclaredField("radarLoader").apply { isAccessible = true }.set(graph.weatherBriefService, loader)
    val sink = object : FluidLiveUpdateSink {
      override fun publish(update: FluidLiveUpdate) { followed += update.text.toString() }
      override fun finish(id: String, outcome: FluidLiveOutcome) = Unit
      override fun remove(id: String) = Unit
      override val outside: StateFlow<Boolean> = MutableStateFlow(true)
      override val sampleMillis: Long = 1_000L
    }
    RainFollowController::class.java.getDeclaredField("sinkProvider").apply { isAccessible = true }.set(graph.rainFollowController, { sink })
  }

  /** Gli archivi vivono quanto il processo delle prove: chi viene dopo non deve trovarci queste giornate. */
  @After fun stop() {
    runBlocking { graph.wipeAllData() }
    graph.applicationScope.cancel()
  }

  private val notifications = app.getSystemService(NotificationManager::class.java)
  private val alarms = app.getSystemService(AlarmManager::class.java)

  /** L'avviso di pioggia che c'e' in tendina. */
  private fun tray(): String? = notifications.activeNotifications.firstOrNull { it.tag.orEmpty().endsWith("fw-200") }?.notification?.extras
    ?.let { "${it.getCharSequence("android.title")} · ${it.getCharSequence("android.text")}" }

  /** Un minuto passa per tutti: il telefono, la coda dell'app e le sveglie che tolgono gli avvisi. */
  private fun passMinute() {
    now += minute
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1))
    shadowOf(alarms).scheduledAlarms.filter { it.triggerAtMs <= if (it.type == AlarmManager.RTC) now else SystemClock.elapsedRealtime() }
      .forEach { NotificationExpiryReceiver().onReceive(app, shadowOf(it.operation).savedIntent) }
  }

  private fun clock(at: Long) = Instant.ofEpochMilli(at).atZone(day.zone).toLocalTime().toString().take(5)
  private fun FusedHour.number(variable: String) = values[variable]?.value ?: 0.0
  private val units = UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN)

  /** Tutto cio' che si guarda in questo minuto. */
  private inner class Glance(val snapshot: WeatherSnapshot) {
    val brief = runBlocking { graph.weatherBriefService.cachedBrief(Place.gps(), day.point, snapshot) }
    val home = HomeUiState(weatherBrief = brief).withSnapshot(snapshot, now).atTime(now)
    val title = WeatherBriefPresentation.headline(home.weatherBrief)
    val screen: RainOutlook = home.rainOutlook!!
    val condition = home.weatherBrief?.current?.kind ?: home.kind
    val today = DailyAggregate.of(home.fusedHours, day.zone, null, null, Instant.ofEpochMilli(now).atZone(day.zone).toLocalDate(), 1).single()

    /** Dove due punti dell'app non dicono la stessa cosa. */
    fun disagreements(): List<String> = buildList {
      fun same(what: String, expected: Any?, actual: Any?) { if (expected != actual) add("$what: $actual, la Home $expected") }
      val percent = home.fusedHours.hourContaining(now)!!.number(FusionVariables.PRECIP_PROBABILITY)
      val widget = AppWidgetModelBuilder.of(snapshot, day.name, null, now, AppWidgetTier.MEDIUM, day.zone, brief)
      same("titolo del widget", title, widget.headline)
      same("condizione del widget", condition, widget.kind)
      same("pioggia in vista sul widget", home.fusedHours.overlapping(now).take(RAIN_OUTLOOK_HOURS).maxOf { it.number(FusionVariables.PRECIP_PROBABILITY) }.roundToInt(), widget.rainProbabilityPercent)
      val watch = WatchWeatherComposer.compose(snapshot, null, WatchAlerts.Off, UnitPreferences.METRIC, day.name, now, day.zone, "it-IT",
        runBlocking { graph.storedGps(now) }, brief).location!!
      same("condizione dell'orologio", condition, watch.current!!.kind)
      same("oggi sull'orologio", today.kind to today.precipitationProbabilityMaxPercent?.roundToInt(), watch.days.first().let { it.kind to it.rainPercent?.roundToInt() })
      if (abs(watch.hours.first().rainPercent!! - percent) > 0.51) add("percentuale dell'orologio: ${watch.hours.first().rainPercent}, la Home $percent")
      val card = SharedWeatherPayload.fromHomeState(home, Place.gps(), day.name, null, now)
      same("condizione della cartolina", condition, card.kind)
      if (abs(card.precipPct!! - percent) > 0.51) add("percentuale della cartolina: ${card.precipPct}, la Home $percent")
      val summary = WeatherBriefFormatter.document(app.resources, home.weatherBrief, day.name, units, Locale.ITALIAN, now).facts.first { it.id == "current" }.text
      if (home.weatherBrief?.current != null && app.getString(condition!!.labelRes()!!).lowercase() !in summary.lowercase()) add("riepilogo: «$summary», la Home $condition")
      if (title.isWet != condition!!.isPrecipitation && !(title == BriefRainHeadline.POSSIBLE || title == BriefRainHeadline.CONFLICT)) add("titolo $title sopra $condition")
    }

    /** Dove la tendina e lo schermo di questo minuto non vanno d'accordo. */
    fun clash(): String? {
      val said = tray() ?: return null
      val time = Regex("(?:verso|tra) le (\\d\\d:\\d\\d)", RegexOption.IGNORE_CASE).find(said)?.groupValues?.get(1)
      val next = screen.likely
      return when {
        "in arrivo" in said && next == null -> "lo schermo dice ${screen.now}, senza un inizio"
        "in arrivo" in said && screen.now != RainLevel.LIKELY && time != clock(next!!.startMillis) -> "lo schermo dice dalle ${clock(next.startMillis)}"
        "possibile" in said && (screen.now == RainLevel.LIKELY || next?.sure == true && next.startMillis <= now + 2 * hour) -> "lo schermo dice che e' probabile"
        "smesso" in said && screen.now == RainLevel.LIKELY -> "lo schermo dice che piove"
        else -> null
      }?.let { "«$said», $it" }
    }
  }

  private fun aria(): String = runBlocking {
    val assistant = graph.aiAssistant
    val context = ToolContext({ assistant.dataSources }, { units }, { app.resources }, Locale.ITALIAN, day.zone, now, null, false, ActionSink.Disabled)
    sharedWeatherFacts(assistant.resolver.resolve(null, null)!!, assistant.resolver, context)
  }

  private suspend fun sample(at: Long) = graph.pressureRepository.record(listOf(PressureSample(at, day.pressure(at), SampleSource.PERIODIC, altitudeMeters = day.elevation,
    latitude = day.point.latitude, longitude = day.point.longitude, activity = ActivityKind.STILL, activityConfidence = 100)))

  /** Che cosa ha suonato, e tutto cio' che non torna. */
  private class Lived(val sounds: List<Pair<Long, String>>, val wrong: List<String>)

  /** [following]: tutto il giorno con «Segui la pioggia» accesa, che fa leggere il radar a ogni giro. */
  private fun live(city: String, following: Boolean = false): Lived = runBlocking {
    val all = Json.parseToJsonElement(javaClass.classLoader!!.getResource("real-rain-days.json")!!.readText()).jsonArray
    day = Day(all.single { it.jsonObject.getValue("city").jsonPrimitive.content == city }.jsonObject)
    // Mai allo scoccare di un minuto tondo: un dato che scade in quell'istante per uno vale ancora e per l'altro no.
    now = day.midnight + 4 * minute + 20_000L
    graph.wipeAllData()
    graph.notificationSettingsStore.replace(NotificationSettings(officialAlerts = false))
    for (i in 96 downTo 1) sample(now - i * 15 * minute)
    val sounds = mutableListOf<Pair<Long, String>>()
    val wrong = linkedMapOf<String, String>()
    fun note(what: String) { wrong.putIfAbsent(what.filterNot(Char::isDigit), "${clock(now)} $what") }
    val store = graph.weatherSnapshotStore
    var staleMinutes = 0
    var onsets = 0
    var ends = 0
    var raining = false
    val strong = mutableListOf<Long>()
    while (now < day.midnight + 24 * hour - 16 * minute) {
      passMinute()
      // Chi vede cominciare la pioggia apre l'app: la Home legge il radar e lo scrive, poi si chiude.
      val wet = day.dbz(now - 5 * minute) > 0
      if (wet && !raining && store.read(WeatherSnapshot.GPS_KEY) != null) store.correctRain(WeatherSnapshot.GPS_KEY, day.point) { it.withRadar(now, day.radar(now)) }
      raining = wet
      val round = (now - day.midnight) / minute % 15 == 5L
      if (round) {
        sample(now)
        graph.lastFixStore.record(LastFix(day.point.latitude, day.point.longitude, now))
        graph.latestActivityStore.store(LatestActivity(ActivityKind.STILL, 100, now))
        if (following && !graph.rainFollowController.isFollowing()) graph.rainFollowController.start(RainFollowSnapshot(RainFollowStage.EXPECTED, null, 0.35f))
        val seen = store.read(WeatherSnapshot.GPS_KEY)?.rain?.radarSeesRain(now) == true
        followed.clear()
        for (notification in graph.backgroundCycle.run(CycleTrigger.SAMPLING_PASS).delivered) {
          val said = "${notification.title} · ${notification.text}"
          sounds += now to said
          if ("in arrivo" in said || "possibile" in said) onsets++
          if ("esaurimento" in said) ends++
          if (seen && "adesso" in said) note("annunciata una pioggia che il radar vedeva gia': «$said»")
          if (ends > onsets) note("la fine di una pioggia mai annunciata: «$said»")
          val next = Glance(store.read(WeatherSnapshot.GPS_KEY)!!).screen.likely
          if ("smesso" in said && next != null && next.startMillis <= now + hour) note("«$said», e lo schermo ne da' altra dalle ${clock(next.startMillis)}")
        }
        shadowOf(Looper.getMainLooper()).idle()
      }
      val glance = Glance(store.read(WeatherSnapshot.GPS_KEY) ?: continue)
      glance.disagreements().forEach(::note)
      if (round) glance.clash()?.let(::note)
      if (round && following) followed.lastOrNull()?.let {
        if (("Piove" in it || "Sta piovendo" in it) != glance.title.seen && !("esaurimento" in it && glance.title.seen)) note("«$it», e la Home ${glance.title}")
        // In quest'ora, o nel quarto d'ora in cui valeva ancora l'ultima lettura di quella prima.
        if ("esaurimento" in it && (0..75).none { ago -> day.dbz(now - ago * minute) > 0 }) note("«$it», e nessuno l'ha vista")
      }
      Regex("(?:arrivo|possibile) · .*\\((\\d+)%\\)").find(tray().orEmpty())?.let { if (it.groupValues[1].toInt() < 60) note("«${it.value}»") }
      if ((now - day.midnight) / minute % 15 == 11L && glance.home.weatherBrief?.current != null) aria().let { told ->
        val condition = app.getString(glance.condition!!.labelRes()!!)
        if (condition.lowercase() !in told.lowercase()) note("Aria non dice «$condition»: ${told.lines().filter { "°" in it }}")
      }
      // Finito il rovescio lo si sa al giro dopo: i modelli non lo davano, e il radar non lo vede piu'.
      val hours = glance.snapshot.fused.hours
      staleMinutes = if (glance.title.isWet && hours.hourContaining(now)!!.rainLevel != RainLevel.LIKELY && !day.radar(now).rainingNow) staleMinutes + 1 else 0
      if (staleMinutes > 15) note("${glance.title} da $staleMinutes minuti, e non piove piu'")
      // Una pioggia forte che comincia fra cinque minuti, dopo un'ora che non lo era: deve aver suonato, o si vede gia' piovere.
      if ((now - day.midnight) / minute % 60 == 55L) {
        val coming = hours.hourContaining(now + 5 * minute)!!
        if (coming.number(FusionVariables.PRECIPITATION) >= RainLevels.STRONG_MM && coming.number(FusionVariables.PRECIP_PROBABILITY) >= RainLevels.LIKELY_PERCENT &&
          hours.hourContaining(now)!!.number(FusionVariables.PRECIPITATION) < RainLevels.SURE_MM && !raining) {
          strong += now + 5 * minute
          if (sounds.none { (at, said) -> "in arrivo" in said && at >= now - 3 * hour }) note("pioggia forte alle ${clock(now + 5 * minute)}, e non ha suonato niente")
        }
      }
    }
    val last = Glance(store.read(WeatherSnapshot.GPS_KEY)!!)
    val most = last.snapshot.fused.hours.filter { it.timestampMillis in day.midnight until day.midnight + 24 * hour }
      .sumOf { maxOf(it.number(FusionVariables.PRECIPITATION), day.fallen(it.timestampMillis)) }
    if (last.today.precipitationMm > most + 1.5) note("oggi %.1f mm, caduti o previsti %.1f".format(last.today.precipitationMm, most))
    println("$city, ${sounds.size} avvisi, piogge forti ${strong.map(::clock)}:\n  " + sounds.joinToString("\n  ") { clock(it.first) + " " + it.second } + "\n" + wrong.values.joinToString("\n") { "  NO $it" })
    Lived(sounds, wrong.values.toList())
  }

  @Test fun firenzeIlRovescioCheIModelliDavanoAMeta() = assertEquals(emptyList<String>(), live("Firenze").wrong)

  @Test fun parigiUnaGiornataDiRovesciConSeguiLaPioggia() = assertEquals(emptyList<String>(), live("Parigi", following = true).wrong)

  /** Le piogge della mattina spendono i due avvisi del giorno; quella forte della sera suona lo stesso. */
  @Test fun bergenLaPioggiaForteSuonaAncheATettoPieno() {
    val lived = live("Bergen")
    assertEquals(emptyList<String>(), lived.wrong)
    assertTrue("${lived.sounds.map { it.second }}", lived.sounds.any { (at, said) -> at > day.midnight + 17 * hour && "Pioggia in arrivo" in said })
  }

  @Test fun romaIlTemporaleCheDiconoIMillimetriENonLaPercentuale() = assertEquals(emptyList<String>(), live("Roma").wrong)
}
