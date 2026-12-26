package dev.pampa.fluidweather.feature.radar

import android.app.Application
import android.util.Log
import dev.antigravity.fluidengine.net.EngineHttp
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.pampa.fluidweather.core.data.ProviderKeysStore
import dev.pampa.fluidweather.core.data.SavedLocationEntity
import dev.pampa.fluidweather.core.data.SavedLocationsDao
import dev.pampa.fluidweather.core.data.SavedLocationsRepository
import dev.pampa.fluidweather.core.data.SelectedPlaceStore
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.weather.PointWeatherClient
import dev.pampa.fluidweather.core.weather.ProviderHttp
import dev.pampa.fluidweather.core.weather.RainViewerClient
import dev.pampa.fluidweather.core.weather.UrlCache
import java.lang.reflect.Proxy
import java.net.UnknownHostException
import java.nio.file.Files
import kotlin.math.abs
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.http.HttpLogger
import org.maplibre.android.module.http.HttpRequestUtil
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLog
import org.robolectric.annotation.Config

/** La schermata vera coi suoi collegamenti: le prove della schermata usano una sorgente finta e non li vedono. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RadarDataSourceTest {
  private val app = RuntimeEnvironment.getApplication()
  private var service: Long? = null

  private fun source(answer: () -> String): RadarDataSource {
    val http = ProviderHttp(object : EngineHttp() {
      override suspend fun readText(url: String, headers: Map<String, String>) = answer()
    }, UrlCache(Files.createTempDirectory("radar").toFile()))
    val dao = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SavedLocationsDao::class.java)) { _, method, _ ->
      if (method.name == "all") flowOf(emptyList<SavedLocationEntity>()) else error(method.name)
    } as SavedLocationsDao
    return RadarDataSource.from(RadarDependencies(
      engineSettings = EngineSettingsStore(app), rainViewer = RainViewerClient(http), pointWeather = PointWeatherClient(http),
      savedLocations = SavedLocationsRepository(dao), selectedPlaceStore = SelectedPlaceStore(),
      locationProvider = LocationProvider(app), providerKeys = ProviderKeysStore(app), serviceNow = { service },
    ))
  }

  /** 2.2.1 · MapLibre scrive nel registro di Android gli indirizzi delle tessere annullate, chiave API compresa. */
  @Test fun laMappaNonScriveGliIndirizziNelRegistro() {
    HttpRequestUtil.setLogEnabled(true)
    ShadowLog.clear()
    source { "" }
    HttpLogger.log(Log.DEBUG, "https://tile.example/{z}/{x}/{y}.png?appid=chiave-finta")
    assertEquals(emptyList<String>(), ShadowLog.getLogs().map { it.msg }.filter { "chiave-finta" in it })
  }

  /** Senza l'errore vero la schermata direbbe «il servizio non risponde» a chi non ha la rete. */
  @Test fun senzaReteArrivaLErroreDellaRete() = runBlocking {
    try {
      source { throw UnknownHostException() }.loadFrames()
      fail("nessun errore")
    } catch (_: UnknownHostException) {
    }
  }

  /** Telefono avanti di mezz'ora: un radar sano sembrerebbe vecchio. Indietro di tre: uno vecchio sembrerebbe di adesso. */
  @Test fun lEtaDeiFotogrammiSiMisuraConLOraDelServizio() {
    val radar = source { "" }
    for (error in listOf(30 * 60_000L, -3 * 3_600_000L)) {
      service = System.currentTimeMillis() - error
      assertEquals(service, radar.nowMillis())
    }
    // Prima di ogni risposta non c'e' che quella del telefono.
    service = null
    assertTrue(abs(radar.nowMillis() - System.currentTimeMillis()) < 60_000L)
  }
}
