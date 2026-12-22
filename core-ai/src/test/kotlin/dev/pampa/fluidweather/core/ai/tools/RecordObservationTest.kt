package dev.pampa.fluidweather.core.ai.tools

import android.Manifest
import android.content.Context
import android.location.Address
import android.location.Location
import android.location.LocationManager
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.cycle.PlaceContextResolver
import dev.pampa.fluidweather.core.data.ObservationDao
import dev.pampa.fluidweather.core.data.ObservationEntity
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A6 · Aria registra un'osservazione solo se sa dov'e' chi guarda, e col nome di quel posto. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordObservationTest {

  private val app = RuntimeEnvironment.getApplication()
  private val manager = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
  private val rows = mutableListOf<ObservationEntity>()
  private val dao = object : ObservationDao {
    override suspend fun insert(observation: ObservationEntity): Long {
      rows += observation
      return 1
    }
    override fun changes() = flowOf(null)
    override suspend fun recent(limit: Int, untilMillis: Long) = rows
    override suspend fun since(sinceMillis: Long, untilMillis: Long) = rows
    override suspend fun delete(id: Long) = Unit
    override suspend fun deleteAll() = Unit
    override suspend fun maxId() = 0L
    override suspend fun deleteByIds(ids: Collection<Long>) = Unit
  }

  /** Le sole fonti che servono: il resto del grafo non si costruisce in una prova. */
  private val sources: AiDataSources = run {
    val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    val empty = Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class::class.java)
      .invoke(unsafe, AiDataSources::class.java) as AiDataSources
    fun set(name: String, value: Any) = AiDataSources::class.java.getDeclaredField(name).apply { isAccessible = true }.set(empty, value)
    set("observations", ObservationRepository(dao))
    set("locationProvider", LocationProvider(app))
    // In Home e' aperta un'altra localita'.
    set("selectedPlaceStore", SelectedPlaceStore().apply { select(7L) })
    set("placeContext", PlaceContextResolver { _, _, locale -> Address(locale).apply { countryCode = "IT"; locality = "Firenze" } })
    empty
  }

  private fun record() = runBlocking {
    WeatherActionExecutor(sources).performPreConfirmed(AssistantAction.RecordObservation(ObservedCondition.RAIN))
  }

  private fun lastFix(ageMillis: Long) = shadowOf(manager).setLastKnownLocation(
    LocationManager.GPS_PROVIDER,
    Location(LocationManager.GPS_PROVIDER).apply {
      latitude = 43.77
      longitude = 11.25
      time = System.currentTimeMillis() - ageMillis
    },
  )

  @Before fun setUp() = manager.allProviders.forEach { shadowOf(manager).setProviderEnabled(it, false) }

  @Test fun senzaPosizioneNonSiRegistra() {
    assertEquals(ActionOutcome.UNAVAILABLE, record())
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    lastFix(ageMillis = 3 * 3_600_000L)
    assertEquals("una posizione di ore fa e' un altro posto", ActionOutcome.UNAVAILABLE, record())
    assertTrue(rows.isEmpty())
  }

  @Test fun ilNomeEQuelloDelPostoInCuiSiGuarda() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    lastFix(ageMillis = 60_000L)
    assertEquals(ActionOutcome.DONE, record())
    assertEquals("Firenze", rows.single().placeName)
    assertEquals(43.77, rows.single().latitude!!, 1e-6)
  }
}
