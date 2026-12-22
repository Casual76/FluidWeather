package dev.pampa.fluidweather.feature.appwidget

import dev.pampa.fluidweather.core.data.SavedLocationEntity
import dev.pampa.fluidweather.core.data.SavedLocationsDao
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotStore
import java.nio.file.Files
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** C14 · Il posto del widget e' quello che il ciclo sta aggiornando. */
class WidgetPlaceTest {

  private val now = System.currentTimeMillis()
  private val hours = FusedForecast(
    listOf(FusedHour(now, mapOf(FusionVariables.TEMPERATURE to FusedValue(20.0, emptyList())), WeatherKind.CLEAR)), emptyMap(),
  )
  private val store = WeatherSnapshotStore(Files.createTempDirectory("widget-place").toFile())

  private fun places(vararg rows: SavedLocationEntity): SavedLocationsRepository {
    val dao = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SavedLocationsDao::class.java)) { _, method, _ ->
      if (method.name == "all") flowOf(rows.toList()) else error(method.name)
    } as SavedLocationsDao
    return SavedLocationsRepository(dao)
  }

  private val milano = SavedLocationEntity(7, "Milano", null, 45.46, 9.19, 0, "Europe/Rome")

  private fun snapshots() = runBlocking {
    store.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now - 48 * 3_600_000L, emptyList(), hours, null))
    store.write(WeatherSnapshot(WeatherSnapshot.keyFor(7), 45.46, 9.19, now - 10 * 60_000L, emptyList(), hours, null))
  }

  @Test fun `con una posizione vecchia mostra la localita' che il ciclo aggiorna, col suo nome`() = runBlocking {
    snapshots()
    val got = resolveWidgetPlace(store, places(milano)) { false }!!
    assertEquals("Milano", got.place.name)
    assertEquals(WeatherSnapshot.keyFor(7), got.snapshot?.placeKey)
  }

  @Test fun `finche' la posizione vale mostra il posto in cui sei`() = runBlocking {
    snapshots()
    assertTrue(resolveWidgetPlace(store, places(milano)) { true }!!.place.isGps)
  }

  /** Tre ore senza rete: la localita' non e' mai stata scaricata, ma un meteo di qui c'e'. */
  @Test fun `una localita' mai scaricata non svuota il widget`() = runBlocking {
    store.write(WeatherSnapshot(WeatherSnapshot.GPS_KEY, 43.8, 11.2, now - 4 * 3_600_000L, emptyList(), hours, null))
    val got = resolveWidgetPlace(store, places(milano)) { false }!!
    assertTrue(got.place.isGps)
    assertEquals(now - 4 * 3_600_000L, got.snapshot?.fetchedAtMillis)
    // Senza meteo da nessuna parte resta il nome del posto che il ciclo sta per scaricare.
    val empty = WeatherSnapshotStore(Files.createTempDirectory("widget-empty").toFile())
    assertEquals("Milano", resolveWidgetPlace(empty, places(milano)) { false }!!.place.name)
  }

  @Test fun `senza localita' salvate resta l'ultimo meteo di qui`() = runBlocking {
    snapshots()
    assertTrue(resolveWidgetPlace(store, places()) { false }!!.place.isGps)
  }
}
