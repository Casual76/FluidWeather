package dev.pampa.fluidweather

import android.app.Application
import android.location.Address
import android.location.Geocoder
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.sensor.PhoneGeocoder
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** PRIV1 · Il geocoder del telefono e' un servizio in rete: riceve il punto arrotondato a cento metri, come gli altri. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, shadows = [PhoneGeocoderTest.RecordingGeocoder::class])
class PhoneGeocoderTest {

  @Implements(Geocoder::class)
  class RecordingGeocoder {
    @Implementation fun getFromLocation(latitude: Double, longitude: Double, maxResults: Int): List<Address> {
      asked += latitude to longitude
      return listOf(Address(Locale.ITALY).apply { locality = "Firenze" })
    }

    companion object {
      val asked = mutableListOf<Pair<Double, Double>>()
    }
  }

  @Test fun `il geocoder riceve tre decimali, mai la posizione piena`() {
    RecordingGeocoder.asked.clear()
    val context = ApplicationProvider.getApplicationContext<Application>()
    assertEquals("Firenze", PhoneGeocoder.placeName(context, 43.7695604, 11.2558136))
    assertEquals("Firenze", PhoneGeocoder.address(context, -33.8688197, 151.2092955, Locale.ENGLISH)?.locality)
    assertEquals(listOf(43.77 to 11.256, -33.869 to 151.209), RecordingGeocoder.asked)
  }
}
