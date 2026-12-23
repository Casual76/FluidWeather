package dev.pampa.fluidweather.core.data

import dev.pampa.fluidweather.core.model.GlassLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppearanceSettingsStoreTest {
  @Test fun `scegliere un livello del vetro spegne la scelta automatica`() = runBlocking {
    val store = AppearanceSettingsStore(RuntimeEnvironment.getApplication())
    store.setAutoGlass(true)
    store.setManualLevel(GlassLevel.REDUCED)
    assertEquals(false to GlassLevel.REDUCED, store.current().let { it.autoGlass to it.manualLevel })
  }
}
