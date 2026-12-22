package dev.pampa.fluidweather.feature.settings

import dev.pampa.fluidweather.strings.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LocationWhenClosedTest {
  /** Su Android 8 e 9 «Consenti sempre» non esiste: dire che serve sarebbe falso. */
  @Test fun soloDaAndroidDieciCEConsentiSempre() {
    for (sdk in listOf(26, 28)) assertEquals(R.string.data_privacy_location_old_android, locationWhenClosed(sdk))
    for (sdk in listOf(29, 35)) assertEquals(R.string.data_privacy_location, locationWhenClosed(sdk))
  }

  @Config(sdk = [28])
  @Test fun laVersioneEQuellaDelTelefono() = assertEquals(R.string.data_privacy_location_old_android, locationWhenClosed())

  @Config(sdk = [35])
  @Test fun laVersioneEQuellaDelTelefonoNuovo() = assertEquals(R.string.data_privacy_location, locationWhenClosed())
}
