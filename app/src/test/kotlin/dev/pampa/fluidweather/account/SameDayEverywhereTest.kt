package dev.pampa.fluidweather.account

import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.tools.ActionSink
import dev.pampa.fluidweather.core.ai.tools.DailyForecastTool
import dev.pampa.fluidweather.core.ai.tools.ToolContext
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.cycle.DailySummary
import dev.pampa.fluidweather.core.cycle.resolveStoredGps
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.CelestialBody
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.feature.appwidget.AppWidgetModelBuilder
import dev.pampa.fluidweather.feature.appwidget.AppWidgetTier
import dev.pampa.fluidweather.feature.appwidget.appWidgetIconRes
import dev.pampa.fluidweather.feature.home.HomeUiState
import dev.pampa.fluidweather.feature.home.atTime
import dev.pampa.fluidweather.feature.home.withSnapshot
import dev.pampa.fluidweather.strings.UnitFormatter
import dev.pampa.fluidweather.strings.labelRes
import dev.pampa.fluidweather.wear.WatchAlerts
import dev.pampa.fluidweather.wear.WatchWeatherComposer
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * La stessa previsione, guardata al mattino, alle 21 e quasi a mezzanotte, con il telefono nel fuso del posto o in un altro,
 * da' la stessa massima, la stessa minima, la stessa icona del giorno e la stessa pioggia in ogni posto dell'app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "it-rIT")
class SameDayEverywhereTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val day = LocalDate.of(2026, 7, 10)
  private val midnight = day.atStartOfDay(rome).toInstant().toEpochMilli()
  private val latitude = 43.77
  private val longitude = 11.25
  private val app get() = RuntimeEnvironment.getApplication()
  private val units get() = UnitFormatter(app.resources, UnitPreferences.METRIC, Locale.ITALIAN)
  private val device = TimeZone.getDefault()

  @After fun restoreZone() = TimeZone.setDefault(device)

  /**
   * 18° a mezzanotte, 33° alle 15, due gradi in piu' ogni giorno; temporale fra le 15 e le 18 di oggi e di dopodomani;
   * domani sole con una pioviggine all'alba.
   */
  private fun temperature(h: Int) = 2.0 * Math.floorDiv(h, 24) + Math.floorMod(h, 24).let { if (it <= 15) 18.0 + it else 48.0 - it }
  private fun stormy(h: Int) = h in 15..17 || h in 63..65
  private fun mm(h: Int) = if (stormy(h)) 6.0 else if (h == 29) 0.3 else 0.0
  private fun pop(h: Int) = if (stormy(h)) 88.0 else if (h == 29) 45.0 else if (h == 22) 31.6 else 4.0
  private fun kind(h: Int) = when {
    stormy(h) -> WeatherKind.THUNDERSTORM
    h == 29 -> WeatherKind.DRIZZLE
    Math.floorMod(h, 24) in 7..20 -> WeatherKind.PARTLY_CLOUDY
    else -> WeatherKind.CLEAR
  }

  private val noVerifications = object : VerificationStore {
    override suspend fun addPending(predictions: List<PendingPrediction>) = Unit
    override suspend fun duePending(nowMillis: Long) = emptyList<PendingPrediction>()
    override suspend fun removePending(predictions: List<PendingPrediction>) = Unit
    override suspend fun addVerifications(verifications: List<ForecastVerification>) = Unit
    override suspend fun verificationsFor(variable: String, bucket: HorizonBucket) = emptyList<ForecastVerification>()
    override suspend fun allVerifications(sinceMillis: Long) = emptyList<ForecastVerification>()
  }

  /** Il giro vero: Open-Meteo (pioggia dell'ora prima, 24 ore di passato) e MET Norway (pioggia dell'ora dopo, da adesso). */
  private fun snapshot(now: Long, currentC: Double): WeatherSnapshot {
    val floor = Math.floorDiv(now - midnight, hour).toInt()
    fun at(h: Int) = midnight + h * hour
    val openMeteo = ForecastBundle(ProviderRegistry.OPEN_METEO, now - 60_000L, latitude, longitude, (floor - 24..floor + 240).map { h ->
      HourlyPoint(at(h), temperatureC = temperature(h), precipitationMm = mm(h - 1), precipitationProbabilityPercent = pop(h - 1),
        relativeHumidityPercent = 50.0, windSpeedKmh = 8.0,
        kind = if (kind(h - 1).isPrecipitation) kind(h - 1) else if (kind(h).isPrecipitation) WeatherKind.PARTLY_CLOUDY else kind(h))
    }, zoneId = rome.id, current = ProviderCurrent(now - 120_000L, temperatureC = currentC, kind = WeatherKind.PARTLY_CLOUDY, downloadedAtMillis = now - 60_000L),
      hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING))
    val metNorway = ForecastBundle(ProviderRegistry.MET_NORWAY, now - 60_000L, latitude, longitude, (floor..floor + 56).map { h ->
      HourlyPoint(at(h), temperatureC = temperature(h), precipitationMm = mm(h), relativeHumidityPercent = 50.0, windSpeedKmh = 8.0, kind = kind(h))
    }, hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.FOLLOWING))
    val fetches = listOf(openMeteo, metNorway).map { b -> ProviderFetch(ProviderRegistry.all.first { it.id == b.providerId }, b, null) }
    val fused = runBlocking { ForecastFusion(ProviderScoreboard(noVerifications)).fuse(fetches, latitude, longitude, now) }
    return WeatherSnapshot.from(WeatherSnapshot.GPS_KEY, latitude, longitude, WeatherRound(fetches, fused), now)
  }

  private fun degrees(value: Double?) = value?.let { units.degrees(it) }

  private fun check(now: Long, currentC: Double, min: String, max: String) {
    val snapshot = snapshot(now, currentC)
    val place = Place.gps().copy(latitude = latitude, longitude = longitude)
    val brief = LocalPrecipitationEvaluator().evaluate(place, GeoPoint(latitude, longitude), snapshot, null, now)
    val where = "ore ${(now - midnight) / hour}, telefono in ${TimeZone.getDefault().id}"

    // Home: testata, tessera e pagina dei giorni, cartolina condivisa.
    val home = HomeUiState(latitude = latitude, longitude = longitude, weatherBrief = brief).withSnapshot(snapshot, now).atTime(now)
    assertEquals("$where, testata", min to max, degrees(home.minC) to degrees(home.maxC))
    val days = DailyAggregate.of(home.fusedHours, home.placeZone, latitude, longitude, day, 10, home.providerCurrent)
    assertEquals("$where, giornaliero", min to max, degrees(days.first().minC) to degrees(days.first().maxC))
    assertEquals(where, day, days.first().date)
    assertEquals(where, listOf(WeatherKind.THUNDERSTORM, WeatherKind.PARTLY_CLOUDY, WeatherKind.THUNDERSTORM), days.take(3).map { it.kind })
    val card = SharedWeatherPayload.fromHomeState(home, place, "Firenze", null, now)
    assertEquals("$where, cartolina", min to max, degrees(card.minC) to degrees(card.maxC))
    assertTrue("$where: ${card.tempC} fuori da ${card.minC}–${card.maxC}", card.tempC!! in card.minC!!..card.maxC!!)

    // Widget.
    val widget = AppWidgetModelBuilder.of(snapshot, "Firenze", null, now, AppWidgetTier.MEDIUM, rome, brief)
    assertEquals("$where, widget", min to max, degrees(widget.minC) to degrees(widget.maxC))
    val large = AppWidgetModelBuilder.of(snapshot, "Firenze", null, now, AppWidgetTier.LARGE, rome, brief)
    assertEquals("$where, giorni del widget", days.drop(1).take(5).map { listOf(it.date, degrees(it.minC), degrees(it.maxC), it.kind.appWidgetIconRes()) },
      large.days.map { listOf(it.date, degrees(it.minC), degrees(it.maxC), it.iconRes) })

    // Orologio.
    val watch = WatchWeatherComposer.compose(snapshot, null, WatchAlerts.Off, UnitPreferences.METRIC, "Firenze", now, ZoneId.systemDefault(),
      "it-IT", resolveStoredGps(now, true, LastFix(latitude, longitude, now), null), brief).location!!
    assertEquals("$where, orologio", min to max, degrees(watch.current!!.minC) to degrees(watch.current!!.maxC))
    assertEquals("$where, giorni dell'orologio", days.take(watch.days.size).map { listOf(it.date, it.kind, degrees(it.minC), degrees(it.maxC), it.precipitationProbabilityMaxPercent) },
      watch.days.map { listOf(it.date, it.kind, degrees(it.minC), degrees(it.maxC), it.rainPercent) })

    // Aria.
    val text = aria(snapshot, now)
    assertTrue("$where, Aria: $text", text.contains("min ${units.temperature(days.first().minC!!)} max ${units.temperature(days.first().maxC!!)}"))
    assertTrue("$where, Aria: $text", text.lines().first { it.contains("(oggi)") }.contains("pioggia fino a ${days.first().precipitationProbabilityMaxPercent!!.roundToInt()}%"))
    assertTrue("$where, Aria: $text", text.lines().first { it.contains("(oggi)") }.contains(app.getString(WeatherKind.THUNDERSTORM.labelRes()!!)))

    // Riepilogo del mattino (o della sera).
    val summary = DailySummary.compose(now, rome, snapshot.fused.hours, null, null, null, ResourceNotificationTexts(app) { units }, current = snapshot.context?.current)!!
    assertTrue("$where, riepilogo: ${summary.text}", summary.text.contains(app.getString(dev.pampa.fluidweather.strings.R.string.summary_temps, max, min)))
    assertTrue("$where, riepilogo: ${summary.text}", summary.text.startsWith(app.getString(WeatherKind.THUNDERSTORM.labelRes()!!)))

    // La pioggia: la stessa ora ha la stessa percentuale, e le prossime sei ore lo stesso massimo.
    val hours = home.fusedHours.overlapping(now).associate { it.timestampMillis to it.values[FusionVariables.PRECIP_PROBABILITY]?.value }
    watch.hours.filter { it.timestampMillis in hours }.forEach { assertEquals("$where, ${it.timestampMillis}", hours[it.timestampMillis]!!, it.rainPercent!!, 1e-9) }
    assertEquals("$where, pioggia del widget", hours.values.take(RAIN_OUTLOOK_HOURS).maxOf { it!! }.roundToInt(), widget.rainProbabilityPercent)
  }

  private fun aria(snapshot: WeatherSnapshot, now: Long): String {
    val place = ResolvedPlace("Firenze", null, latitude, longitude, WeatherSnapshot.GPS_KEY, Place.GPS_ID, true, false, true, zoneId = rome.id)
    val resolver = object : WeatherPlaceResolver {
      override suspend fun resolve(query: String?, selected: ResolvedPlace?) = place
      override suspend fun search(query: String, limit: Int) = emptyList<Place>()
      override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snapshot
    }
    val context = ToolContext({ error("niente rete") }, { units }, { app.resources }, Locale.ITALIAN, ZoneId.systemDefault(), now, place, false, ActionSink.Disabled)
    return runBlocking { DailyForecastTool(resolver).run(JsonObject(emptyMap()), context).text }
  }

  @Test
  fun `stessa massima, minima, icona e pioggia ovunque, a ogni ora e con ogni fuso del telefono`() {
    for (zone in listOf("Europe/Rome", "Asia/Tokyo", "America/Los_Angeles")) {
      TimeZone.setDefault(TimeZone.getTimeZone(zone))
      for ((h, current) in listOf(8 to 26.0, 15 to 32.0, 21 to 26.8, 23 to 25.0)) check(midnight + h * hour + 5 * 60_000L, current, "18°", "33°")
      check(midnight + 23 * hour + 50 * 60_000L, 24.6, "18°", "33°")
    }
  }

  @Test
  fun `il valore attuale rientra in massima e minima ovunque`() {
    TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
    check(midnight + 15 * hour + 20 * 60_000L, 34.6, "18°", "35°")
    check(midnight + 5 * hour, 16.4, "16°", "33°")
  }

  /** Una regola sola, quella del cielo della Home: dove c'e' il sole l'icona e' di giorno, e la luna arriva ovunque nello stesso minuto. */
  @Test
  fun `la luna prende il posto del sole nello stesso minuto ovunque`() {
    val noon = midnight + 12 * hour
    val snapshot = snapshot(noon, 30.0)
    val kinds = snapshot.fused.hours.associate { it.timestampMillis to it.kind }
    val changes = (0 until 24 * 60 step 5).filter { minute ->
      val now = noon + minute * 60_000L
      fun day(at: Long) = Celestial.sunUp(at, latitude, longitude, rome)
      val where = java.time.Instant.ofEpochMilli(now).atZone(rome).toLocalTime().toString()
      assertEquals("$where, astro in cielo", day(now), Celestial.at(now, latitude, longitude, rome)?.kind == CelestialBody.Kind.SUN)
      assertEquals("$where, testata", !day(now), HomeUiState(latitude = latitude, longitude = longitude).withSnapshot(snapshot, now).atTime(now).night)
      val widget = AppWidgetModelBuilder.of(snapshot, "Firenze", null, now, AppWidgetTier.LARGE, rome)
      assertEquals("$where, widget", widget.kind.appWidgetIconRes(!day(now)), widget.iconRes)
      assertEquals("$where, ore del widget", widget.hours.map { kinds[it.timestampMillis].appWidgetIconRes(!day(it.timestampMillis)) }, widget.hours.map { it.iconRes })
      val watch = WatchWeatherComposer.compose(snapshot, null, WatchAlerts.Off, UnitPreferences.METRIC, "Firenze", now, rome, "it-IT",
        resolveStoredGps(now, true, LastFix(latitude, longitude, now), null), null).location!!
      assertEquals("$where, orologio", !day(now), watch.current!!.night)
      assertEquals("$where, ore dell'orologio", watch.hours.map { !day(it.timestampMillis) }, watch.hours.map { it.night })
      day(now) != day(now - 5 * 60_000L)
    }
    assertEquals("Un tramonto e un'alba", 2, changes.size)
  }

  @Test
  fun `se il giorno non e' coperto nessuno inventa la massima`() {
    val now = midnight + 21 * hour + 5 * 60_000L
    val partial = snapshot(now, 26.8).let { s -> s.copy(fused = s.fused.copy(hours = s.fused.hours.filter { it.timestampMillis >= now - hour })) }
    val home = HomeUiState(latitude = latitude, longitude = longitude).withSnapshot(partial, now).atTime(now)
    assertNull(home.maxC)
    assertNull(AppWidgetModelBuilder.of(partial, "Firenze", null, now, AppWidgetTier.MEDIUM, rome).maxC)
    val watch = WatchWeatherComposer.compose(partial, null, WatchAlerts.Off, UnitPreferences.METRIC, "Firenze", now, rome, "it-IT",
      resolveStoredGps(now, true, LastFix(latitude, longitude, now), null), null).location!!
    assertNull(watch.current!!.maxC)
    assertNull(watch.days.first().maxC)
    assertTrue(aria(partial, now).contains("sconosciute"))
    val summary = DailySummary.compose(now, rome, partial.fused.hours, null, null, null, ResourceNotificationTexts(app) { units })!!
    assertTrue(summary.text, !summary.text.contains("°"))
  }
}
