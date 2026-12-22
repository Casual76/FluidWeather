package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Con `timezone=auto` Open-Meteo etichetta le ore di chi vive a mezz'ora da UTC spostate dal loro istante vero: misurato dal
 * vivo confrontando le stesse ore chieste in UTC (Kathmandu 45 minuti prima, Delhi e Adelaide 30, St John's 30 dopo). Accanto
 * alle ore intere degli altri fornitori ogni ora di pioggia finiva due volte nella previsione.
 */
class HalfHourZonesTest {

  private val hour = 3_600_000L
  /** Le 10 UTC del 15 giugno 2026. */
  private val ten = 1_781_517_600_000L

  private suspend fun hoursOf(zone: String, offsetSeconds: Int, labels: List<Long>): List<Long> {
    val body = """{"timezone":"$zone","utc_offset_seconds":$offsetSeconds,"hourly":{"time":[${labels.joinToString { (it / 1000).toString() }}]},""" +
      """"minutely_15":{"time":[${ten / 1000}],"precipitation":[0.4]},"current":{"time":${ten / 1000},"interval":900,"temperature_2m":20.0}}"""
    val bundle = OpenMeteoClient(ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }, providerHttpOf(RecordingHttp { body }) { ten })
      .fetch(27.7, 85.3, null)
    // Quarti d'ora e dato attuale sono gia' giusti: non si toccano.
    assertEquals(ten, bundle.minutely.single().timestampMillis)
    assertEquals(ten, bundle.current!!.timestampMillis)
    return bundle.hourly.map { it.timestampMillis }
  }

  @Test fun `le ore tornano al loro istante, che e' un'ora intera UTC`() = runTest {
    val minute = 60_000L
    val expected = listOf(ten, ten + hour)
    assertEquals(expected, hoursOf("Asia/Kathmandu", 20_700, expected.map { it - 45 * minute }))
    assertEquals(expected, hoursOf("Asia/Kolkata", 19_800, expected.map { it - 30 * minute }))
    assertEquals(expected, hoursOf("Australia/Adelaide", 34_200, expected.map { it - 30 * minute }))
    assertEquals(expected, hoursOf("America/St_Johns", -12_600, expected.map { it + 30 * minute }))
    assertEquals(expected, hoursOf("Europe/Rome", 7_200, expected))
    assertEquals(expected, hoursOf("Asia/Tokyo", 32_400, expected))
  }

  private suspend fun fuse(vararg bundles: ForecastBundle) =
    ForecastFusion(ProviderScoreboard(InMemoryVerificationStore(), clock = { ten })).fuse(
      bundles.map { b -> ProviderFetch(ProviderRegistry.all.first { it.id == b.providerId }, b, null) }, 27.7, 85.3, ten,
    )

  private fun rain(provider: String, first: Long, anchor: AccumulationAnchor) = ForecastBundle(provider, ten, 27.7, 85.3,
    (0 until 40).map { HourlyPoint(first + it * hour, temperatureC = 20.0, precipitationMm = 1.0) }, zoneId = "Asia/Kathmandu",
    hourlyPrecipitation = PrecipitationAccumulation(hour, anchor))

  @Test fun `un fornitore con le ore a mezz'ora non raddoppia i millimetri del giorno`() = runTest {
    // Meteosource scrive le date nell'ora del posto: a Kathmandu cadono al quarto.
    val fused = fuse(
      rain(ProviderRegistry.OPEN_METEO, ten, AccumulationAnchor.PRECEDING),
      rain(ProviderRegistry.METEOSOURCE, ten + 15 * 60_000L, AccumulationAnchor.FOLLOWING),
    )
    assertTrue(fused.hours.all { it.timestampMillis.isWholeHour() })
    assertEquals(fused.hours.size, fused.hours.map { it.timestampMillis }.distinct().size)
    // Un millimetro l'ora per sei ore sono sei millimetri.
    val six = fused.hours.filter { it.timestampMillis in ten + hour until ten + 7 * hour }
    assertEquals(6.0, six.sumOf { it.values.getValue(FusionVariables.PRECIPITATION).value }, 1e-9)
  }

  @Test fun `le righe a mezz'ora salvate prima dell'aggiornamento escono dall'archivio di ieri`() {
    val old = DayArchive(27.7, 85.3, (1..10).flatMap { h ->
      listOf(ArchivedHour(ten - h * hour, 20.0, 1.0), ArchivedHour(ten - h * hour + 15 * 60_000L, 20.0, 1.0))
    })
    val kept = DayArchive.carry(old, 27.7, 85.3, emptyList(), ten)!!
    assertEquals(10, kept.hours.size)
    assertTrue(kept.hours.all { it.timestampMillis.isWholeHour() })
  }

  /** Con Open-Meteo giu' la mattina viene dall'istantanea di prima: se e' di una versione vecchia, solo dalle ore intere. */
  @Test fun `le righe a mezz'ora dell'istantanea vecchia non rientrano nel giro nuovo`() = runTest {
    fun hourAt(at: Long) = FusedHour(at, mapOf(FusionVariables.PRECIPITATION to FusedValue(1.0, emptyList())), null)
    val store = WeatherSnapshotStore(java.nio.file.Files.createTempDirectory("mezz-ora").toFile())
    val morning = (1..3).flatMap { listOf(hourAt(ten - it * hour), hourAt(ten - it * hour + 15 * 60_000L)) }
    store.write(WeatherSnapshot("place-1", 27.7, 85.3, ten - hour, emptyList(), FusedForecast(morning, emptyMap()), null, zoneId = "Asia/Kathmandu"))
    val descriptor = ProviderRegistry.all.first { it.id == ProviderRegistry.MET_NORWAY }
    val rounds = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean) = WeatherRound(
        listOf(ProviderFetch(descriptor, ForecastBundle(descriptor.id, ten, latitude, longitude, listOf(HourlyPoint(ten, temperatureC = 20.0))), null)),
        FusedForecast(listOf(hourAt(ten)), emptyMap()),
      )
    }
    val hours = WeatherSnapshotRefresher(rounds, store) { ten }.refresh("place-1", 27.7, 85.3).fused.hours.map { it.timestampMillis }
    assertEquals(listOf(-3, -2, -1, 0).map { ten + it * hour }, hours.sorted())
  }

  @Test fun `la pioggia di un giorno di Kathmandu e' quella caduta`() = runTest {
    val zone = ZoneId.of("Asia/Kathmandu")
    val day = LocalDate.parse("2026-06-16")
    val fused = fuse(rain(ProviderRegistry.OPEN_METEO, ten, AccumulationAnchor.PRECEDING), rain(ProviderRegistry.MET_NORWAY, ten, AccumulationAnchor.FOLLOWING))
    val summary = DailyAggregate.of(fused.hours, zone, 27.7, 85.3, day, 1).single()
    val hours = fused.hours.count { it.values[FusionVariables.PRECIPITATION] != null &&
      java.time.Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() == day }
    assertTrue("ore del giorno: $hours", hours in 23..24)
    assertEquals(hours.toDouble(), summary.precipitationMm, 1e-6)
  }
}
