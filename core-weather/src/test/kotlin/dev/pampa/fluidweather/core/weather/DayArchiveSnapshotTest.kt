package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.ArchivedHour
import dev.pampa.fluidweather.core.model.DayArchive
import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HourlyPoint
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ondata 2c-4a · L'archivio corto delle ore passate viaggia dentro l'istantanea: sopravvive al disco, si allunga a ogni
 * giro dello stesso posto, e un'istantanea scritta prima della 2c-4a si legge ancora (senza archivio).
 */
class DayArchiveSnapshotTest {

  private val now = 1_781_431_200_000L
  private val hour = 3_600_000L

  private fun fusedHour(t: Long, temp: Double) = FusedHour(
    t,
    mapOf(
      FusionVariables.TEMPERATURE to FusedValue(temp, emptyList()),
      FusionVariables.PRECIPITATION to FusedValue(0.4, emptyList()),
    ),
    null,
  )

  private fun round(at: Long, latitude: Double = 43.8, longitude: Double = 11.2) = WeatherRound(
    listOf(
      ProviderFetch(
        ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO },
        ForecastBundle(ProviderRegistry.OPEN_METEO, at, latitude, longitude, listOf(HourlyPoint(at, temperatureC = 20.0))),
        null,
      ),
    ),
    FusedForecast((-3..3).map { fusedHour(at + it * hour, 15.0 + it) }, emptyMap()),
  )

  @Test
  fun `l'archivio torna dal disco uguale`() {
    val archive = DayArchive(43.8, 11.2, listOf(ArchivedHour(now - 2 * hour, 14.5, 0.2), ArchivedHour(now - hour, null, 0.0)))
    val snapshot = WeatherSnapshot("gps", 43.8, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), null, dayArchive = archive)
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(snapshot))
    assertEquals(archive, decoded!!.dayArchive)
  }

  @Test
  fun `un'istantanea di prima si legge ancora, senza archivio`() {
    val snapshot = WeatherSnapshot("gps", 43.8, 11.2, now, emptyList(), FusedForecast(emptyList(), emptyMap()), null)
    val decoded = WeatherSnapshotCodec.decode(WeatherSnapshotCodec.encode(snapshot))
    assertNotNull(decoded)
    assertNull(decoded!!.dayArchive)
  }

  @Test
  fun `a ogni giro dello stesso posto l'archivio si allunga`() = runTest {
    val store = WeatherSnapshotStore(Files.createTempDirectory("snapshots").toFile())
    var clock = now
    val source = object : RoundSource {
      override suspend fun refresh(latitude: Double, longitude: Double, registerPredictions: Boolean) = round(clock, latitude, longitude)
    }
    val refresher = WeatherSnapshotRefresher(source, store) { clock }

    val first = refresher.refresh("gps", 43.8, 11.2)
    // Le ore passate (e l'ora in corso) del primo giro: -3h..0.
    assertEquals((-3..0).map { now + it * hour }, first.dayArchive!!.hours.map { it.timestampMillis })

    clock += 5 * hour
    val second = refresher.refresh("gps", 43.8, 11.2)
    // Il secondo giro porta le ore da +2h: quella di +1h non l'ha mai vista nessuno, e non si inventa.
    assertEquals(((-3..0) + (2..5)).map { now + it * hour }, second.dayArchive!!.hours.map { it.timestampMillis })
    assertEquals(second.dayArchive, store.read("gps")!!.dayArchive)

    // Un giro a 40 km: l'archivio ricomincia dal posto nuovo.
    clock += hour
    val moved = refresher.refresh("gps", 44.16, 11.2)
    assertEquals(44.16, moved.dayArchive!!.latitude, 0.0)
    assertEquals((3..6).map { now + it * hour }, moved.dayArchive!!.hours.map { it.timestampMillis })
  }
}
