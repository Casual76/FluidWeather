package dev.pampa.fluidweather.feature.appwidget

import dev.pampa.fluidweather.core.data.SavedLocationsDao
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.*
import dev.pampa.fluidweather.core.weather.*
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** I widget leggono la pioggia dall'istantanea, con radar e barometro gia' dentro: lo stesso archivio e gli stessi numeri della Home. */
class WidgetRainSourceTest {

  private val rome = ZoneId.of("Europe/Rome")
  private val hour = 3_600_000L
  private val midnight = LocalDate.of(2026, 7, 10).atStartOfDay(rome).toInstant().toEpochMilli()
  private val now = midnight + 14 * hour + 20 * 60_000L
  private val point = GeoPoint(43.8, 11.2)

  /** I modelli: 80% dalle 14 alle 17. La previsione si ferma alle 22 del terzo giorno. */
  private fun snapshot(): WeatherSnapshot {
    val hours = (0..70).map { h ->
      FusedHour(midnight + h * hour, mapOf(
        FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(if (h in 14..16) 80.0 else 5.0, emptyList()),
        FusionVariables.PRECIPITATION to FusedValue(if (h in 14..16) 0.3 else 0.0, emptyList()),
      ), WeatherKind.CLOUDY)
    }
    val context = ForecastBundle("open-meteo", now, point.latitude, point.longitude, hours.map { HourlyPoint(it.timestampMillis, precipitationMm = 0.0) },
      minutely = (-4..16).map { MinutePoint(midnight + 14 * hour + it * 900_000L, 0.0, 10.0) }, zoneId = rome.id,
      hourlyPrecipitation = PrecipitationAccumulation(hour, AccumulationAnchor.PRECEDING), minutelyPrecipitation = PrecipitationAccumulation(900_000L, AccumulationAnchor.PRECEDING))
    return WeatherSnapshot(WeatherSnapshot.GPS_KEY, point.latitude, point.longitude, now, emptyList(), FusedForecast(hours, emptyMap()), context, zoneId = rome.id)
  }

  @Test
  fun `le barre, la frase e la percentuale vengono dalle ore corrette`() = runBlocking {
    val store = WeatherSnapshotStore(Files.createTempDirectory("widget-pioggia").toFile())
    store.write(snapshot())
    val calm = NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { WindowVerdict(it, 0.05, 0.05, 0.05, emptyList()) }, AlertLevel.QUIETE)
    val corrected = store.correctRain(WeatherSnapshot.GPS_KEY, point) { it.withBarometer(now, calm, 24.0) }!!
    val shown = corrected.hoursAt(now).hourContaining(now)!!.values.getValue(FusionVariables.PRECIP_PROBABILITY).value
    assertTrue("$shown", shown < 60.0)

    val inputs = readWidgetFamilyInputs(runtime(store), now)
    val (family, main) = WidgetFamily.models(inputs)
    val rain = family.rain.getValue(RainBarSpan.NEXT_TWO_HOURS)
    // Dodici posti, ma un tratto per dato: 14–15, 15–16 e l'inizio delle 16.
    assertEquals(12, rain.bars.size)
    assertEquals(3, rain.bars.map { it.block }.distinct().size)
    assertEquals(shown, rain.bars.first().probabilityPercent, 1e-9)
    assertTrue(rain.bars.filter { it.timestampMillis < midnight + 16 * hour }.all { it.state == NextHoursState.UNCERTAIN })
    assertEquals("dove il barometro si attenua non comincia niente", RainAnswer.MAYBE, family.compactRain.answer)
    assertEquals(BriefRainHeadline.POSSIBLE, main.headline)
    assertEquals(corrected.hoursAt(now).rainProbabilityPercent(now), main.rainProbabilityPercent)
    assertTrue(main.rainProbabilityPercent!! < 80)
    // Scaduta la correzione, tornano i modelli per tutti.
    val later = now + RainCorrection.VERDICT_VALID_MILLIS
    assertEquals(80, AppWidgetModelBuilder.of(inputs.snapshot, "Firenze", null, later, AppWidgetTier.MEDIUM, rome).rainProbabilityPercent)
    assertEquals(80.0, inputs.snapshot!!.nextHoursAt(later)!!.steps.first().probabilityPercent, 0.0)
  }

  @Test
  fun `una pioggia certa e' un si', anche se il quarto d'ora dice zero`() {
    val brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, snapshot(), null, now)
    assertEquals(PrecipitationState.DRY, brief.precipitation.state)
    val inputs = WidgetFamilyInputs.empty(now, rome).copy(snapshot = snapshot(), brief = brief)
    assertEquals(RainAnswer.YES to null, WidgetFamily.models(inputs).first.compactRain.let { it.answer to it.atMillis })
    val before = now - hour
    val then = snapshot().let { it.copy(fetchedAtMillis = before, context = it.context!!.copy(fetchedAtMillis = before)) }
    val earlier = WidgetFamilyInputs.empty(before, rome).copy(snapshot = then, brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, then, null, before))
    assertEquals(RainAnswer.YES to midnight + 14 * hour, WidgetFamily.models(earlier).first.compactRain.let { it.answer to it.atMillis })
  }

  /** Pioviggine incerta adesso e temporale certo fra quaranta minuti, col barometro contrario. */
  @Test
  fun `un temporale fra quaranta minuti e' un si', e la condizione va d'accordo col titolo`() {
    val at = midnight + 14 * hour + 20 * 60_000L
    fun models(change: (Int) -> Triple<Double, Double, WeatherKind>?, p: Double?): Pair<WidgetFamilyModels, AppWidgetModel> {
      val base = snapshot()
      val hours = (0..70).map { h -> val (pop, mm, kind) = change(h) ?: Triple(5.0, 0.0, WeatherKind.CLOUDY)
        FusedHour(midnight + h * hour, mapOf(FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList()), FusionVariables.PRECIP_PROBABILITY to FusedValue(pop, emptyList()),
          FusionVariables.PRECIPITATION to FusedValue(mm, emptyList())), kind) }
      val snapshot = base.copy(fetchedAtMillis = at, fused = FusedForecast(hours, emptyMap()),
        context = base.context!!.copy(fetchedAtMillis = at, current = ProviderCurrent(at, 20.0, WeatherKind.CLOUDY, 0.0, 900_000L, at)),
        rain = p?.let { RainCorrection(at, point).withBarometer(at, NowcastVerdict(listOf("0-1h", "1-3h", "3-6h").map { w -> WindowVerdict(w, it, it, it, emptyList()) }, AlertLevel.QUIETE), 24.0) })
      return WidgetFamily.models(WidgetFamilyInputs.empty(at, rome).copy(snapshot = snapshot, brief = LocalPrecipitationEvaluator().evaluate(Place.gps(), point, snapshot, null, at)))
    }
    fun storm(h: Int) = when (h) { 14 -> Triple(65.0, 0.3, WeatherKind.DRIZZLE); in 15..17 -> Triple(95.0, 9.0, WeatherKind.THUNDERSTORM); else -> null }
    for (p in listOf(0.05, 0.3)) {
      val (family, main) = models(::storm, p)
      assertEquals(RainAnswer.YES to midnight + 15 * hour, family.compactRain.let { it.answer to it.atMillis })
      assertEquals(BriefRainHeadline.POSSIBLE, main.headline)
    }
    // Il titolo dice che piove: il «tempo attuale» del fornitore, nuvoloso, non lo contraddice.
    val (_, raining) = models({ h -> if (h in 14..17) Triple(95.0, 2.0, WeatherKind.RAIN) else null }, null)
    assertTrue(raining.headline.isWet)
    assertEquals(WeatherKind.RAIN, raining.kind)
    assertEquals(WeatherKind.CLOUDY, models({ null }, null).second.kind)
  }

  @Test
  fun `l'ultimo giorno a cui manca la sera non si mostra`() {
    val days = AppWidgetModelBuilder.of(snapshot(), "Firenze", null, now, AppWidgetTier.LARGE, rome).days
    assertEquals(listOf(LocalDate.of(2026, 7, 11)), days.map { it.date })
    assertEquals(20, days.single().maxC!!.roundToInt())
  }

  @Test fun ilRiquadroRapidoEIWidgetNonMostranoLaPioggiaDelPostoDiPrima() = runBlocking {
    val store = WeatherSnapshotStore(Files.createTempDirectory("widget-gps").toFile())
    store.write(snapshot())
    val inputs = readWidgetFamilyInputs(runtime(store, GeoPoint(0.0, 0.0)), now)
    val (family, main) = WidgetFamily.models(inputs)
    assertEquals(Place.GPS_ID, inputs.placeId)
    assertEquals(null, inputs.snapshot)
    assertEquals(RainAnswer.UNKNOWN, family.compactRain.answer)
    assertTrue(family.compactNow.isEmpty)
    assertEquals(null, main.temperatureC)
    assertTrue(main.hours.isEmpty())
  }

  private fun runtime(store: WeatherSnapshotStore, gps: GeoPoint = point): AppWidgetRuntime {
    val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SavedLocationsDao::class.java)) { _, method, _ ->
      if (method.name == "all") flowOf(emptyList<Any>()) else error(method.name)
    } as SavedLocationsDao
    val briefs = object : CachedWeatherBriefSource {
      override val cachedInputUpdates = MutableStateFlow(0L)
      override suspend fun cachedBrief(place: Place, coordinates: GeoPoint?, snapshot: WeatherSnapshot?) =
        LocalPrecipitationEvaluator().evaluate(place, coordinates, snapshot, null, now)
    }
    return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppWidgetRuntime::class.java)) { _, method, _ ->
      when (method.name) {
        "getSnapshotStore" -> store
        "getSavedLocations" -> SavedLocationsRepository(dao)
        "getCachedWeatherBriefs" -> briefs
        "widgetGps" -> gps
        "ensureStorageRecovered" -> true
        "getBarometerAvailable" -> false
        else -> error(method.name)
      }
    } as AppWidgetRuntime
  }
}
