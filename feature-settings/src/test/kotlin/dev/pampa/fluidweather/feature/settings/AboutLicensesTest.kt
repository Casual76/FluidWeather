package dev.pampa.fluidweather.feature.settings

import dev.antigravity.fluidengine.map.FluidMapLicenses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifica che la pagina Informazioni esponga tutte le licenze canoniche di `engine-map`
 * (`FluidMapLicenses`: MapLibre Native, OpenStreetMap ODbL, OpenFreeMap, OpenMapTiles) senza
 * duplicati.
 */
class AboutLicensesTest {

  @Test fun licenzaDataLayer() {
    val item = AboutAllLicenses.single { it.name == "play-services-wearable" }
    assertTrue(item.licence.contains("Android Software Development Kit License"))
    assertTrue(item.licence.contains("§ 7"))
  }

  @Test
  fun `AboutAllLicenses include tutte le FluidMapLicenses senza duplicati`() {
    val names = AboutAllLicenses.map { it.name }
    assertEquals("Nomi licenza duplicati in AboutAllLicenses: $names", names.size, names.toSet().size)
    for (license in FluidMapLicenses) {
      assertTrue("Manca la licenza canonica ${license.name}", license in AboutAllLicenses)
    }
  }
}
