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

  /** La licenza di Google si scrive solo se la sua libreria e' dentro. */
  @Test fun licenzaDataLayer() {
    assertTrue(aboutLicenses(watch = false).none { "play-services" in it.name })
    val item = aboutLicenses(watch = true).single { it.name == "play-services-wearable" }
    assertTrue(item.licence.contains("Android Software Development Kit License"))
    assertTrue(item.licence.contains("§ 7"))
  }

  @Test
  fun `le licenze includono tutte le FluidMapLicenses senza duplicati`() {
    for (watch in listOf(false, true)) {
      val licences = aboutLicenses(watch)
      assertEquals("BSD-3-Clause", licences.single { it.name == "datastore-preferences-external-protobuf" }.licence)
      val names = licences.map { it.name }
      assertEquals("Nomi licenza duplicati: $names", names.size, names.toSet().size)
      for (license in FluidMapLicenses) {
        assertTrue("Manca la licenza canonica ${license.name}", license in licences)
      }
    }
  }
}
