package dev.pampa.fluidweather.wear

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataMap
import dev.pampa.fluidweather.BuildConfig
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.WatchProtocol
import dev.pampa.fluidweather.wear.contract.WatchWeather
import dev.pampa.fluidweather.wear.contract.WatchWeatherCodec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WatchDataLayerTest {
  @Test fun ilManifestRiceveSoloGliEventiDelPonteELaCapabilityGiusta() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    fun handles(action: String, path: String): Boolean {
      val intent = Intent(action, Uri.parse("wear://nodo$path")).setPackage(context.packageName)
      @Suppress("DEPRECATION")
      return context.packageManager.queryIntentServices(intent, 0).any {
        it.serviceInfo.exported && it.serviceInfo.name == WatchPhoneService::class.java.name
      }
    }
    assertTrue(handles(DataClient.ACTION_DATA_CHANGED, "/fluid-wear/event/123"))
    assertFalse(handles(DataClient.ACTION_DATA_CHANGED, "/fluid-wear/receipt/123"))
    assertFalse(handles(DataClient.ACTION_DATA_CHANGED, WatchProtocol.PATH))
    assertTrue(handles(CapabilityClient.ACTION_CAPABILITY_CHANGED, "/${WatchProtocol.CAPABILITY}"))
    assertFalse(handles(CapabilityClient.ACTION_CAPABILITY_CHANGED, "/pampa_store_wear"))
  }

  @Test fun ilSoloJsonV1UrgenteSulloStessoIndirizzoDelRitiro() {
    val weather = WatchWeather(123, null, UnitPreferences.METRIC, "it", null, null)
    val bytes = WatchWeatherCodec.encode(weather)
    val request = DataLayerWatchTransport.request(bytes.decodeToString())
    assertEquals("/fluidweather/watch/v1/meteo", request.uri.path)
    assertTrue(request.isUrgent)
    val map = DataMap.fromByteArray(request.data!!)
    assertEquals(setOf("payload"), map.keySet())
    assertArrayEquals(bytes, map.getString(WatchProtocol.FIELD)!!.encodeToByteArray())
    val uri = DataLayerWatchTransport.withdrawUri()
    assertEquals("wear", uri.scheme)
    assertEquals(request.uri.path, uri.path)
    assertTrue(uri.host.isNullOrEmpty())
  }

  @Test fun senzaNodiConLaCapabilityNessunInvio() {
    assertEquals(WatchStatus.NONE, watchStatus(emptySet(), emptySet()))
    assertEquals(WatchStatus.MISSING, watchStatus(setOf("a"), setOf("b")))
    assertEquals(WatchStatus.INSTALLED, watchStatus(setOf("a", "b"), setOf("b")))
  }

  @Test fun collegamentiStoreDebugEReleaseConRipiegoLibero() {
    assertFalse(WATCH_STORE_ENABLED)
    for (debug in listOf(false, true)) {
      val suffix = if (debug) ".debug" else ""
      val intents = mutableListOf<Intent>()
      openWatchStore("dev.pampa.fluidweather$suffix", debug) {
        intents += it
        if (intents.size == 1) throw ActivityNotFoundException()
      }
      assertEquals(2, intents.size)
      assertTrue(intents.all { it.action == Intent.ACTION_VIEW })
      assertEquals("com.pampa.store$suffix", intents.first().`package`)
      assertEquals("pampastore://watch/dev.pampa.fluidweather$suffix", intents.first().dataString)
      assertEquals("https://github.com/Casual76/Pampa-store/releases/latest", intents.last().dataString)
      assertNull(intents.last().`package`)
    }
    openWatchStore { assertEquals("pampastore://watch/${BuildConfig.APPLICATION_ID}", it.dataString) }
  }
}
